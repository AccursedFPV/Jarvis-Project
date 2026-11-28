#!/usr/bin/env bash
# Install the server-side voice (Kokoro-82M, Apache-2.0) used by the phone app.
# Called by vps-install-upstream.sh; safe to run again (it skips what is there).
#
#   own virtualenv : /opt/jarvis-tts/.venv   (kokoro-onnx, onnxruntime, soundfile)
#   model files    : /opt/jarvis-tts/models  (~355 MB, downloaded once)
#
# About 700 MB of RAM while speaking. Nothing here is needed for chat to work:
# without it, /health says so and the phone uses its own voice.

set -euo pipefail

TTS_DIR="${JARVIS_TTS_DIR:-/opt/jarvis-tts}"
MODEL_URL="https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0"
KOKORO_VERSION="0.6.1"

echo "==> server voice (Kokoro) in $TTS_DIR"
install -d "$TTS_DIR/models"

if [ ! -x "$TTS_DIR/.venv/bin/python" ]; then
    python3 -m venv "$TTS_DIR/.venv"
fi
if ! "$TTS_DIR/.venv/bin/python" -c "import kokoro_onnx, soundfile" 2>/dev/null; then
    echo "    installing kokoro-onnx $KOKORO_VERSION (first time only)"
    "$TTS_DIR/.venv/bin/pip" install --quiet --upgrade pip
    "$TTS_DIR/.venv/bin/pip" install --quiet "kokoro-onnx==$KOKORO_VERSION" soundfile
fi

for file in kokoro-v1.0.onnx voices-v1.0.bin; do
    if [ ! -s "$TTS_DIR/models/$file" ]; then
        echo "    downloading $file (first time only)"
        curl -fsSL --retry 3 -o "$TTS_DIR/models/$file.part" "$MODEL_URL/$file"
        mv "$TTS_DIR/models/$file.part" "$TTS_DIR/models/$file"
    fi
done

# Prove it speaks before telling the server it can.
if (cd /tmp && JARVIS_TTS_MODEL_DIR="$TTS_DIR/models" "$TTS_DIR/.venv/bin/python" -I -c "
import os, sys
from kokoro_onnx import Kokoro
k = Kokoro(os.path.join(os.environ['JARVIS_TTS_MODEL_DIR'], 'kokoro-v1.0.onnx'), os.path.join(os.environ['JARVIS_TTS_MODEL_DIR'], 'voices-v1.0.bin'))
audio, rate = k.create('Ready.', voice='bm_george', lang='en-gb')
assert len(audio) > rate // 10
print('    voice check: ok')
"); then
    chmod -R a+rX "$TTS_DIR"
else
    echo "warning: the voice model did not run; the phone will use its own voice" >&2
    exit 1
fi
