"""Server-side voice: replies spoken by Kokoro on the VPS, for the phone app.

The model runs in its own virtualenv (installed by deploy/vps-install-upstream.sh)
behind tts/jarvis_tts.py, kept running between requests so each reply costs a
few seconds of CPU instead of a model load. If it is not installed, /health
says so and the phone uses its own voice.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import time
import tempfile
import threading
from pathlib import Path
from typing import Any, Dict, List, Optional

DEFAULT_VOICE = "bm_george"
# Shown first in the phone's voice list: Kokoro's British male voices.
FEATURED = ["bm_george", "bm_fable", "bm_daniel", "bm_lewis"]


def _setting(name: str, default: str) -> str:
    return os.environ.get(name, "").strip() or default


class Speaker:
    def __init__(self) -> None:
        self.python = _setting("JARVIS_TTS_PYTHON", "/opt/jarvis-tts/.venv/bin/python")
        self.script = _setting("JARVIS_TTS_SCRIPT", str(Path(__file__).resolve().parent.parent / "tts" / "jarvis_tts.py"))
        self.model_dir = _setting("JARVIS_TTS_MODEL_DIR", "/opt/jarvis-tts/models")
        self.voice = _setting("JARVIS_TTS_VOICE", DEFAULT_VOICE)
        self._proc: Optional[subprocess.Popen] = None
        self._lock = threading.Lock()
        self.voices: List[str] = []
        self.error = ""

    def installed(self) -> bool:
        return (
            Path(self.python).is_file()
            and Path(self.script).is_file()
            and (Path(self.model_dir) / "kokoro-v1.0.onnx").is_file()
        )

    def describe(self) -> Dict[str, Any]:
        if not self.installed():
            return {"voice": "phone (server voice not installed)"}
        return {
            "voice": "kokoro %s" % self.voice,
            "voices": [v for v in FEATURED if not self.voices or v in self.voices],
        }

    def _start(self) -> bool:
        if self._proc is not None and self._proc.poll() is None:
            return True
        if not self.installed():
            self.error = "the server voice is not installed"
            return False
        env = dict(os.environ, JARVIS_TTS_MODEL_DIR=self.model_dir, OMP_NUM_THREADS=os.environ.get("JARVIS_TTS_THREADS", "2"))
        self._proc = subprocess.Popen(
            [self.python, "-I", self.script],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            env=env,
        )
        ready = self._read()
        if not ready.get("ready"):
            self.error = str(ready.get("error") or "the voice model did not start")
            self._stop()
            return False
        self.voices = list(ready.get("voices") or [])
        return True

    def _read(self) -> Dict[str, Any]:
        assert self._proc is not None and self._proc.stdout is not None
        line = self._proc.stdout.readline()
        if not line:
            return {"ok": False, "error": "the voice process exited"}
        try:
            return json.loads(line)
        except ValueError:
            return {"ok": False, "error": "bad answer from the voice process"}

    def _stop(self) -> None:
        if self._proc is not None:
            try:
                self._proc.kill()
            except Exception:
                pass
        self._proc = None

    def speak(self, text: str, voice: str = "", fmt: str = "wav") -> bytes:
        """Audio for ``text``: WAV, or Ogg Opus with ``fmt="opus"`` (~10x smaller).
        Raises RuntimeError with a short reason."""
        text = " ".join(str(text or "").split())[:4000]
        if not text:
            raise RuntimeError("nothing to say")
        started = time.monotonic()
        with self._lock:
            waited = time.monotonic() - started
            if not self._start():
                raise RuntimeError(self.error)
            fd, out = tempfile.mkstemp(suffix=".ogg" if fmt == "opus" else ".wav", prefix="jarvis-tts-")
            os.close(fd)
            try:
                assert self._proc is not None and self._proc.stdin is not None
                request = {"text": text, "voice": voice or self.voice, "out": out,
                           "format": "opus" if fmt == "opus" else "wav"}
                try:
                    self._proc.stdin.write(json.dumps(request) + "\n")
                    self._proc.stdin.flush()
                except (BrokenPipeError, OSError):
                    self._stop()
                    raise RuntimeError("the voice process stopped")
                answer = self._read()
                if not answer.get("ok"):
                    if self._proc is not None and self._proc.poll() is not None:
                        self._stop()
                    raise RuntimeError(str(answer.get("error") or "speech failed"))
                audio = Path(out).read_bytes()
                # One line per piece in the service log, to see how much faster
                # than real time this machine voices (gaps mean it is not).
                sys.stderr.write("[  timing  ] speak %d chars: %.1fs of audio in %.1fs (waited %.1fs) %s %d KB\n" % (
                    len(text), float(answer.get("seconds") or 0), time.monotonic() - started - waited, waited,
                    fmt, len(audio) // 1024))
                return audio
            finally:
                try:
                    os.unlink(out)
                except OSError:
                    pass
