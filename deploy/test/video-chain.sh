#!/usr/bin/env bash
# Proves the video chain end to end: publishes FFmpeg test sources over RTMP and
# checks the HLS that `web` serves over HTTP. Exits non-zero on any failure.
# Needs docker, ffmpeg, ffprobe and curl on the host. Ports come from HTTP_PORT
# and RTMP_PORT; the Compose project comes from COMPOSE_PROJECT_NAME (default
# `live-streaming`). It only touches that project, whose
# containers and volumes it removes when it finishes. Never run it on the VPS: it
# deletes the project's volumes.
set -u

DEPLOY_DIR=$(cd "$(dirname "$0")/.." && pwd)
cd "$DEPLOY_DIR" || exit 1

export HTTP_PORT="${HTTP_PORT:-8080}"
export RTMP_PORT="${RTMP_PORT:-1935}"
BASE="http://127.0.0.1:$HTTP_PORT"
RTMP="rtmp://127.0.0.1:$RTMP_PORT"
TIMEOUT=60 # seconds to wait for HLS output to reach an expected state

failures=0
publisher=

pass() { echo "PASS  $1"; }
fail() {
  echo "FAIL  $1"
  failures=$((failures + 1))
}

stop_publisher() {
  [ -n "$publisher" ] || return 0
  kill -9 "$publisher" 2>/dev/null
  wait "$publisher" 2>/dev/null
  publisher=
}

cleanup() {
  stop_publisher
  if [ "$failures" -gt 0 ]; then
    echo "--- media logs ---"
    docker compose logs --no-log-prefix --tail 40 media 2>&1
  fi
  docker compose down -v --remove-orphans >/dev/null 2>&1
}

# Publishing needs a stream made through the API. These make the URLs it hands back
# point at the local test ports.
export PUBLIC_HTTP_URL="$BASE"
export PUBLIC_RTMP_URL="$RTMP"

json_field() { python3 -I -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }

# new_stream: creates a stream through the API, sets CUR_ID and CUR_URL.
new_stream() {
  local body
  body=$(curl -fsS --max-time 5 -X POST -H 'Content-Type: application/json' \
    -d '{"name":"Test","title":"Video chain","orientation":"landscape"}' "$BASE/v1/streams") || return 1
  CUR_ID=$(echo "$body" | json_field id)
  CUR_URL=$(echo "$body" | json_field rtmp_url)
}

# publish <WxH> [rtmp url]: sends a 30 fps, H.264 + AAC test source with a keyframe
# every 2 s. Without a URL it creates a new stream and sets CUR_ID and CUR_URL.
publish() {
  if [ -n "${2:-}" ]; then
    CUR_URL=$2
  elif ! new_stream; then
    fail "could not create a stream through the API"
    return 1
  fi
  ffmpeg -nostdin -loglevel error \
    -re -f lavfi -i "testsrc2=size=$1:rate=30" \
    -re -f lavfi -i "sine=frequency=440:sample_rate=48000" \
    -c:v libx264 -preset veryfast -pix_fmt yuv420p -b:v 2500k -maxrate 2500k -bufsize 5000k \
    -g 60 -keyint_min 60 -sc_threshold 0 \
    -c:a aac -b:a 128k \
    -f flv "$CUR_URL" &
  publisher=$!
}

get() { curl -fsS --max-time 5 "$BASE$1" 2>/dev/null; }

# wait_for <seconds> <command...>: polls until the command succeeds.
wait_for() {
  local deadline=$((SECONDS + $1))
  shift
  until "$@"; do
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 0.5
  done
}

media_sequence() { sed -n 's/^#EXT-X-MEDIA-SEQUENCE://p'; }
durations() { sed -n 's/^#EXTINF:\([0-9.]*\),.*/\1/p'; }
master_resolutions() { sed -n 's/.*RESOLUTION=\([0-9]*x[0-9]*\).*/\1/p' | tr '\n' ' ' | sed 's/ $//'; }
has_segments() { [ "$(get "$1" | durations | wc -l)" -ge "$2" ]; }

probe_size() {
  ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=s=x:p=0 \
    "$BASE$1" 2>/dev/null | head -n 1
}

# check_variants <id> <label:WxH>...: master lists exactly these variants and each one plays at that size.
check_variants() {
  local case_name=$1 id=$2 wanted=() item label size
  shift 2
  for item in "$@"; do
    wanted+=("${item#*:}")
    label=${item%%:*}
    if ! wait_for "$TIMEOUT" has_segments "/hls/$id/$label/index.m3u8" 1; then
      fail "$case_name: $label has no segments after ${TIMEOUT}s"
      return
    fi
  done

  local got
  got=$(get "/hls/$id/master.m3u8" | master_resolutions)
  if [ "$got" = "${wanted[*]}" ]; then
    pass "$case_name: master lists $got"
  else
    fail "$case_name: master lists '$got', wanted '${wanted[*]}'"
  fi

  for item in "$@"; do
    label=${item%%:*}
    size=$(probe_size "/hls/$id/$label/index.m3u8")
    if [ "$size" = "${item#*:}" ]; then
      pass "$case_name: ffprobe $label is $size"
    else
      fail "$case_name: ffprobe $label is '$size', wanted ${item#*:}"
    fi
  done
}

# Variant playlists update moments apart, so take snapshots until all of them show
# the same full window of segments, then compare that snapshot.
variants_show_same_window() {
  local id=$1 label seq count first=
  shift
  for label in "$@"; do
    get "/hls/$id/$label/index.m3u8" >"$WORK/$label.m3u8" || return 1
    seq=$(media_sequence <"$WORK/$label.m3u8")
    count=$(durations <"$WORK/$label.m3u8" | wc -l)
    [ "$count" -eq 6 ] || return 1
    [ -n "$first" ] || first=$seq
    [ "$seq" = "$first" ] || return 1
  done
}

check_alignment() {
  local case_name=$1 id=$2 label spread
  shift 2
  if ! wait_for "$TIMEOUT" variants_show_same_window "$id" "$@"; then
    fail "$case_name: media sequence never matched across $*"
    for label in "$@"; do
      echo "      $label: sequence $(media_sequence <"$WORK/$label.m3u8") durations $(durations <"$WORK/$label.m3u8" | tr '\n' ' ')"
    done
    return
  fi
  pass "$case_name: media sequence $(media_sequence <"$WORK/$1.m3u8") on $*"

  for label in "$@"; do durations <"$WORK/$label.m3u8" >"$WORK/$label.durations"; done
  spread=$(cd "$WORK" && paste $(printf '%s.durations ' "$@") | awk '{
    lo = hi = $1
    for (i = 2; i <= NF; i++) { if ($i < lo) lo = $i; if ($i > hi) hi = $i }
    if (hi - lo > worst) worst = hi - lo
  } END { printf "%.6f", worst }')
  if awk -v s="$spread" 'BEGIN { exit !(s < 0.1) }'; then
    pass "$case_name: EXTINF differs by at most ${spread}s"
  else
    fail "$case_name: EXTINF differs by ${spread}s"
  fi
}

check_cache_header() {
  local id=$1 path header
  for path in "/hls/$id/master.m3u8" "/hls/$id/720p/index.m3u8"; do
    header=$(curl -fsS --max-time 5 -o /dev/null -D - "$BASE$path" | tr -d '\r' | grep -i '^cache-control:')
    if [ "$(echo "$header" | tr 'A-Z' 'a-z')" = "cache-control: no-store" ]; then
      pass "cache header: $path has '$header'"
    else
      fail "cache header: $path has '$header'"
    fi
  done
}

# A variant has recovered once it shows a discontinuity followed by a new segment
# and its media sequence has moved past the value from before the kill.
variant_recovered() {
  local playlist
  playlist=$(get "$1") || return 1
  [ "$(echo "$playlist" | media_sequence)" -gt "$2" ] &&
    echo "$playlist" | awk '/^#EXT-X-DISCONTINUITY$/ { seen = 1; next } seen && /^#EXTINF:/ { found = 1 } END { exit !found }'
}

check_reconnect() {
  local id=$1 size=$2 label seq
  shift 2
  declare -A before
  for label in "$@"; do
    before[$label]=$(get "/hls/$id/$label/index.m3u8" | media_sequence)
  done

  stop_publisher
  sleep 5
  # A dropped publisher must not end the playlist: players would replay old segments.
  for label in "$@"; do
    if get "/hls/$id/$label/index.m3u8" | grep -q '^#EXT-X-ENDLIST'; then
      fail "reconnect: $label playlist has EXT-X-ENDLIST after the publisher was killed"
    else
      pass "reconnect: $label playlist has no EXT-X-ENDLIST after the publisher was killed"
    fi
  done
  publish "$size" "$CUR_URL"

  for label in "$@"; do
    if wait_for "$TIMEOUT" variant_recovered "/hls/$id/$label/index.m3u8" "${before[$label]}"; then
      seq=$(get "/hls/$id/$label/index.m3u8" | media_sequence)
      pass "reconnect: $label sequence ${before[$label]} -> $seq with EXT-X-DISCONTINUITY"
    else
      fail "reconnect: $label did not recover from sequence ${before[$label]}"
      get "/hls/$id/$label/index.m3u8" | sed 's/^/      /'
    fi
  done
}

WORK=$(mktemp -d)
trap 'cleanup; rm -rf "$WORK"' EXIT

docker compose down -v --remove-orphans >/dev/null 2>&1
if ! docker compose up -d --build --quiet-pull >"$WORK/up.log" 2>&1; then
  echo "FAIL  docker compose up"
  tail -n 20 "$WORK/up.log"
  exit 1
fi

api_answers() { curl -fs -o /dev/null --max-time 2 "$BASE/health"; }
if ! wait_for 30 api_answers; then
  fail "api did not answer through web on port $HTTP_PORT"
  exit 1
fi

# Landscape covers variants, cache header, alignment and reconnect on one stream.
publish 1280x720
landscape=$CUR_ID
check_variants landscape "$landscape" 720p:1280x720 480p:854x480 360p:640x360
check_cache_header "$landscape"
check_alignment alignment "$landscape" 720p 480p 360p
check_reconnect "$landscape" 1280x720 720p 480p 360p
check_alignment "alignment after reconnect" "$landscape" 720p 480p 360p
stop_publisher

publish 720x1280
check_variants portrait "$CUR_ID" 720p:720x1280 480p:480x854 360p:360x640
stop_publisher

publish 640x360
check_variants "below 720p" "$CUR_ID" 360p:640x360
if [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$BASE/hls/$CUR_ID/480p/index.m3u8")" = 404 ]; then
  pass "below 720p: no upscaled 480p rung"
else
  fail "below 720p: an upscaled 480p rung exists"
fi
stop_publisher

if [ "$failures" -gt 0 ]; then
  echo "video-chain: $failures check(s) failed"
  exit 1
fi
echo "video-chain: all checks passed"
