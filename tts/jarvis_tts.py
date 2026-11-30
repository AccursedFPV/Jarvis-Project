#!/usr/bin/env python3
"""Text-to-speech worker for the phone server: Kokoro-82M on the CPU.

Runs in its own virtualenv (kokoro-onnx, onnxruntime, soundfile), one JSON
object per line:

    in   {"text": "...", "voice": "bm_george", "speed": 1.0, "out": "/tmp/x.wav",
          "format": "wav" or "opus"}
    out  {"ok": true, "seconds": 3.2}      or      {"ok": false, "error": "..."}

The first line written is {"ready": true, "voices": [...]} once the model is
loaded. Kokoro-82M is Apache-2.0; the British male voices are bm_george,
bm_fable, bm_daniel and bm_lewis.
"""

import json
import os
import sys

PROTOCOL = sys.stdout
sys.stdout = sys.stderr  # keep library chatter off the protocol stream


def emit(payload):
    PROTOCOL.write(json.dumps(payload) + "\n")
    PROTOCOL.flush()


def trim(audio, rate, keep=0.05, threshold=0.01):
    """Cut silence at both ends down to ``keep`` seconds. The phone plays the
    pieces of a reply back to back, so each piece's own lead-in and tail
    (~0.1-0.15 s) added up to an audible pause at every join."""
    import numpy

    loud = numpy.nonzero(numpy.abs(audio) > threshold)[0]
    if len(loud) == 0:
        return audio
    pad = int(keep * rate)
    return audio[max(0, loud[0] - pad): min(len(audio), loud[-1] + pad)]


def main() -> int:
    model_dir = os.environ.get("JARVIS_TTS_MODEL_DIR", "/opt/jarvis-tts/models")
    try:
        import soundfile
        from kokoro_onnx import Kokoro

        kokoro = Kokoro(os.path.join(model_dir, "kokoro-v1.0.onnx"), os.path.join(model_dir, "voices-v1.0.bin"))
        voices = sorted(kokoro.get_voices())
    except Exception as exc:  # report, then exit: the server falls back to the phone's voice
        emit({"ready": False, "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1
    emit({"ready": True, "voices": voices})
    for line in sys.stdin:
        try:
            req = json.loads(line)
            text = str(req.get("text") or "").strip()[:4000]
            voice = str(req.get("voice") or "bm_george")
            if voice not in voices:
                voice = "bm_george"
            speed = min(1.5, max(0.6, float(req.get("speed") or 1.0)))
            lang = "en-gb" if voice.startswith("b") else "en-us"
            audio, rate = kokoro.create(text or ".", voice=voice, speed=speed, lang=lang)
            audio = trim(audio, rate)
            if req.get("format") == "opus":
                # ~10x smaller than WAV: the phone reaches this server over a
                # long mobile path, and WAV arrived barely faster than it plays.
                soundfile.write(str(req["out"]), audio, rate, format="OGG", subtype="OPUS")
            else:
                soundfile.write(str(req["out"]), audio, rate, subtype="PCM_16")
            emit({"ok": True, "seconds": round(len(audio) / rate, 2)})
        except Exception as exc:
            emit({"ok": False, "error": "%s: %s" % (type(exc).__name__, exc)})
    return 0


if __name__ == "__main__":
    sys.exit(main())
