#!/usr/bin/env bash
# Creates a stream through the API and publishes a 720p test source to it until
# you press Ctrl+C. Needs curl, ffmpeg and python3.
#
#   ./fake_stream.sh BASE_URL NAME
#   ./fake_stream.sh http://203.0.113.10 loadtest1
#
# It prints the hls_url. Give that to hls_viewers.py as --master. Run it from
# any machine that can reach the server; keep it open for the whole test.
set -u

usage() {
  sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'
}

case "${1:-}" in -h | --help) usage; exit 0 ;; esac
if [ $# -ne 2 ]; then
  usage >&2
  exit 2
fi
for tool in curl ffmpeg python3; do
  command -v "$tool" >/dev/null 2>&1 || { echo "error: $tool is required" >&2; exit 2; }
done

BASE=${1%/}
NAME=$2

payload=$(python3 -I -c 'import json,sys; print(json.dumps({"name": sys.argv[1], "title": "Load test", "orientation": "landscape"}))' "$NAME")
body=$(curl -fsS --max-time 10 -X POST -H 'Content-Type: application/json' -d "$payload" "$BASE/v1/streams") || {
  echo "error: could not create a stream at $BASE/v1/streams" >&2
  exit 1
}
field() { printf '%s' "$body" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
RTMP_URL=$(field rtmp_url) && HLS_URL=$(field hls_url) || {
  echo "error: unexpected API answer: $body" >&2
  exit 1
}

echo "hls_url: $HLS_URL"
echo "Publishing a 720p test source. Press Ctrl+C to stop."

# A keyframe every 2 s (60 frames at 30 fps).
ffmpeg -nostdin -loglevel error -re \
  -f lavfi -i "testsrc2=size=1280x720:rate=30" \
  -f lavfi -i "sine=frequency=440:sample_rate=48000" \
  -c:v libx264 -preset veryfast -pix_fmt yuv420p -b:v 2500k -maxrate 2500k -bufsize 5000k \
  -g 60 -keyint_min 60 -sc_threshold 0 \
  -c:a aac -b:a 128k \
  -f flv "$RTMP_URL"
status=$?
echo "Stream stopped (ffmpeg exit $status)."
exit "$status"
