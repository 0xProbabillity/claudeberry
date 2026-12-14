#!/usr/bin/env bash
# Install the server half of berryssh's voice input.
#
#   scp tools/voice/transcribe.py tools/voice/install.sh server:/tmp/
#   ssh server 'bash /tmp/install.sh'
#
# Puts faster-whisper in its own virtualenv under /opt/berryssh-voice, so
# nothing system-wide changes, and a `berryssh-transcribe` command on PATH,
# which is what the handset runs. Needs ffmpeg and uv. The first run downloads
# the Whisper model (small: about 500 MB) into ~/.cache/huggingface.
#
# For Moonshine v2 (English only) instead of Whisper:
#   sudo env "PATH=$PATH" BERRYSSH_STT_ENGINE=moonshine bash install.sh
# which downloads its medium model (about 260 MB) into ~/.cache/moonshine_voice.
set -euo pipefail

ENGINE="${BERRYSSH_STT_ENGINE:-whisper}"
case "$ENGINE" in
    whisper) PACKAGE=faster-whisper ;;
    moonshine) PACKAGE=moonshine-voice ;;
    *) echo "BERRYSSH_STT_ENGINE must be whisper or moonshine, not $ENGINE" >&2; exit 1 ;;
esac

DIR=/opt/berryssh-voice
HERE="$(cd "$(dirname "$0")" && pwd)"

command -v ffmpeg >/dev/null || { echo "ffmpeg is needed" >&2; exit 1; }
command -v uv >/dev/null || { echo "uv is needed: https://docs.astral.sh/uv/" >&2; exit 1; }

mkdir -p "$DIR"
# A Python uv downloads goes here, not into root's home: run under sudo, that
# would leave the venv pointing at a Python the phone's login cannot read
export UV_PYTHON_INSTALL_DIR="$DIR/python"
[ -x "$DIR/venv/bin/python" ] || uv venv -q "$DIR/venv" --python 3.10
uv pip install -q --python "$DIR/venv/bin/python" "$PACKAGE"
install -m 644 "$HERE/transcribe.py" "$DIR/transcribe.py"

cat > /usr/local/bin/berryssh-transcribe <<EOF
#!/bin/sh
export BERRYSSH_STT_ENGINE=$ENGINE
exec $DIR/venv/bin/python $DIR/transcribe.py "\$@"
EOF
chmod 755 /usr/local/bin/berryssh-transcribe

# A server still holding the other engine's model would keep answering
pkill -f 'transcribe.py --serve' 2>/dev/null || true

echo "installed: berryssh-transcribe ($ENGINE)"
