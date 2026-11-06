#!/usr/bin/env bash
# End-to-end test of the whole server: auth, stream lifecycle, API restart
# recovery and what is reachable from outside. Exits non-zero on any failure.
# Needs docker, ffmpeg, curl and python3 on the host. Ports come from HTTP_PORT and
# RTMP_PORT. It only starts, restarts and removes the `live-streaming` Compose
# project (including its volumes). Never run it on the VPS.
set -u

DEPLOY_DIR=$(cd "$(dirname "$0")/.." && pwd)
cd "$DEPLOY_DIR" || exit 1

export HTTP_PORT="${HTTP_PORT:-8080}"
export RTMP_PORT="${RTMP_PORT:-1935}"
BASE="http://127.0.0.1:$HTTP_PORT"
export PUBLIC_HTTP_URL="$BASE"
export PUBLIC_RTMP_URL="rtmp://127.0.0.1:$RTMP_PORT"

failures=0
publisher=
STREAM_ID=
TOKEN=
RTMP_URL=
HLS_URL=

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

# Containers that are not part of the live-streaming project, for step 9.
other_containers() {
  docker ps -aq --no-trunc --filter 'label!=com.docker.compose.project=live-streaming' 2>/dev/null | sort
}

cleanup() {
  stop_publisher
  if [ "$failures" -gt 0 ]; then
    echo "--- api logs ---"
    docker compose logs --no-log-prefix --tail 40 api 2>&1
    echo "--- media logs ---"
    docker compose logs --no-log-prefix --tail 40 media 2>&1
  fi
  docker compose down -v --remove-orphans >/dev/null 2>&1
}

json_field() { python3 -I -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }

# stream_field <field>: the field of this test's stream in the public list, empty if not listed.
stream_field() {
  curl -fsS --max-time 5 "$BASE/v1/streams" 2>/dev/null | python3 -I -c '
import json, sys
for s in json.load(sys.stdin)["streams"]:
    if s["id"] == sys.argv[1]:
        print(s[sys.argv[2]])' "$STREAM_ID" "$1"
}

stream_has() { [ "$(stream_field "$1")" = "$2" ]; }

http_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$@"; }
code_is() { [ "$(http_code "$2")" = "$1" ]; }

# wait_for <seconds> <command...>: polls until the command succeeds.
wait_for() {
  local deadline=$((SECONDS + $1))
  shift
  until "$@"; do
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 0.5
  done
}

# publish <rtmp url> [seconds]: test source, a keyframe every 2 s. Foreground when seconds is given.
publish() {
  local limit=()
  [ -n "${2:-}" ] && limit=(-t "$2")
  ffmpeg -nostdin -loglevel error \
    -re -f lavfi -i "testsrc2=size=1280x720:rate=30" \
    -re -f lavfi -i "sine=frequency=440:sample_rate=48000" \
    "${limit[@]}" \
    -c:v libx264 -preset veryfast -pix_fmt yuv420p -b:v 2500k -maxrate 2500k -bufsize 5000k \
    -g 60 -keyint_min 60 -sc_threshold 0 \
    -c:a aac -b:a 128k \
    -f flv "$1"
}

variant_url="$BASE/hls/__ID__/480p/index.m3u8"
sequence() { curl -fsS --max-time 5 "${variant_url/__ID__/$STREAM_ID}" 2>/dev/null | sed -n 's/^#EXT-X-MEDIA-SEQUENCE://p'; }
sequence_above() { local now; now=$(sequence); [ -n "$now" ] && [ "$now" -gt "$1" ]; }

WORK=$(mktemp -d)
trap 'cleanup; rm -rf "$WORK"' EXIT

docker compose down -v --remove-orphans >/dev/null 2>&1
others_before=$(other_containers)
if ! docker compose up -d --build --quiet-pull >"$WORK/up.log" 2>&1; then
  echo "FAIL  docker compose up"
  tail -n 20 "$WORK/up.log"
  exit 1
fi
api_answers() { curl -fs -o /dev/null --max-time 2 "$BASE/health"; }
if ! wait_for 60 api_answers; then
  fail "api did not answer through web on port $HTTP_PORT"
  exit 1
fi

# 1. Publishing to a path nobody created is refused.
if publish "$PUBLIC_RTMP_URL/live/nosuchstream_nosuchtoken" 5 >"$WORK/unknown.log" 2>&1; then
  fail "1: publishing to an unknown path was accepted"
else
  pass "1: publishing to an unknown path is refused"
fi

# 2. Create a stream and publish to the returned address.
body=$(curl -fsS --max-time 5 -X POST -H 'Content-Type: application/json' \
  -d '{"name":"Test","title":"End to end","orientation":"landscape"}' "$BASE/v1/streams")
STREAM_ID=$(echo "$body" | json_field id)
TOKEN=$(echo "$body" | json_field manage_token)
RTMP_URL=$(echo "$body" | json_field rtmp_url)
HLS_URL=$(echo "$body" | json_field hls_url)
if [ -z "$STREAM_ID" ] || [ -z "$RTMP_URL" ]; then
  fail "2: POST /v1/streams gave '$body'"
  exit 1
fi
publish "$RTMP_URL" >"$WORK/publish.log" 2>&1 &
publisher=$!
pass "2: created stream $STREAM_ID and started publishing to its rtmp_url"

# 3. It goes live and the playlist is served.
if wait_for 20 stream_has status live; then
  pass "3: stream is listed as live"
else
  fail "3: stream status is '$(stream_field status)', wanted live within 20s"
fi
if wait_for 20 code_is 200 "$HLS_URL"; then
  pass "3: hls_url returns 200"
else
  fail "3: hls_url returns $(http_code "$HLS_URL"), wanted 200"
fi
ts_path=$(curl -fsS --max-time 5 "${variant_url/__ID__/$STREAM_ID}" | grep -m1 '\.ts$')
ts_type=$(curl -fsS --max-time 5 -o /dev/null -w '%{content_type}' "$BASE/hls/$STREAM_ID/480p/$ts_path")
if [ "$ts_type" = "video/mp2t" ]; then
  pass "3: segments are served as video/mp2t"
else
  fail "3: segment content type is '$ts_type', wanted video/mp2t"
fi

# 4. Viewer heartbeat.
count=$(curl -fsS --max-time 5 -X POST -H 'Content-Type: application/json' \
  -d '{"viewer_id":"viewer-1"}' "$BASE/v1/streams/$STREAM_ID/heartbeat" | json_field viewer_count)
detail=$(curl -fsS --max-time 5 "$BASE/v1/streams/$STREAM_ID" | json_field viewer_count)
if [ "$count" = 1 ] && [ "$detail" = 1 ]; then
  pass "4: heartbeat returns viewer_count 1 and the detail call agrees"
else
  fail "4: heartbeat gave '$count', detail gave '$detail', wanted 1 and 1"
fi

# 5. API restart: video keeps flowing and the stream is found again. This also
# proves the API may call MediaMTX's own API while HTTP auth is on.
before=$(sequence)
docker compose restart api >/dev/null 2>&1
if wait_for 20 sequence_above "$before"; then
  pass "5: playlist kept advancing during the API restart ($before -> $(sequence))"
else
  fail "5: playlist stuck at $before after the API restart"
fi
if wait_for 15 stream_has title "Live stream"; then
  pass "5: stream is listed again with the placeholder title"
else
  fail "5: stream not listed with the placeholder title within 15s"
  docker compose logs --no-log-prefix --tail 15 api 2>&1 | sed 's/^/      /'
fi

# 6. Publisher drops, then comes back inside the grace period.
stop_publisher
if wait_for 10 stream_has status reconnecting; then
  pass "6: status is reconnecting after the publisher was killed"
else
  fail "6: status is '$(stream_field status)', wanted reconnecting within 10s"
fi
publish "$RTMP_URL" >"$WORK/publish2.log" 2>&1 &
publisher=$!
if wait_for 30 stream_has status live; then
  pass "6: status is live again after republishing to the same path"
else
  fail "6: status is '$(stream_field status)', wanted live within 30s"
fi

# 7. End the stream with the manage token.
stop_publisher
end_code=$(http_code -X POST -H "Authorization: Bearer $TOKEN" "$BASE/v1/streams/$STREAM_ID/end")
if [ "$end_code" = 204 ] && [ "$(curl -fsS --max-time 5 "$BASE/v1/streams/$STREAM_ID" | json_field status)" = ended ]; then
  pass "7: end returned 204 and status is ended"
else
  fail "7: end returned $end_code, status '$(curl -s "$BASE/v1/streams/$STREAM_ID")'"
fi
if wait_for 12 code_is 404 "$HLS_URL"; then
  pass "7: hls_url returns 404 after the stream ended"
else
  fail "7: hls_url returns $(http_code "$HLS_URL"), wanted 404 within 12s"
fi

# 8. What the outside world must not reach.
if code_is 404 "$BASE/internal/media/auth"; then
  pass "8: /internal/media/auth through web returns 404"
else
  fail "8: /internal/media/auth through web returns $(http_code "$BASE/internal/media/auth"), wanted 404"
fi
project_ports=$(docker compose ps -q 2>/dev/null | xargs -r docker port 2>/dev/null)
for port in 3000 9997; do
  if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    # Something else on this host holds the port. It only counts against us if it is ours.
    if echo "$project_ports" | grep -q ":$port\$"; then
      fail "8: a live-streaming container publishes host port $port"
    else
      pass "8: host port $port is held by something outside this project; no live-streaming container publishes it"
    fi
  else
    pass "8: host port $port refuses connections"
  fi
done

# 9. Nothing outside the project was started, stopped or removed.
if [ "$(other_containers)" = "$others_before" ]; then
  pass "9: containers outside the live-streaming project are unchanged"
else
  fail "9: the set of containers outside the live-streaming project changed"
fi

if [ "$failures" -gt 0 ]; then
  echo "e2e: $failures check(s) failed"
  exit 1
fi
echo "e2e: all checks passed"
