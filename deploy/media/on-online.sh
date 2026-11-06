#!/bin/sh
# MediaMTX runOnOnline hook: writes the master playlist, then becomes the FFmpeg
# process that turns this stream into multi-quality HLS under /hls/<id>/.
# MTX_PATH is live/<id>_<token>.

API_INTERNAL_URL=${API_INTERNAL_URL:-http://api:3000}
LADDER=${LADDER:-480:1200 360:700}
PASSTHROUGH_KBPS=${PASSTHROUGH_KBPS:-2500}
SRC=rtmp://127.0.0.1:1935/$MTX_PATH

ID=${MTX_PATH#live/}
ID=${ID%%_*}

# The RTMP port is public and the id becomes a directory name.
case $ID in
  '' | *[!A-Za-z0-9-]*)
    echo "on-online: bad stream id in $MTX_PATH" >&2
    exit 1
    ;;
esac

DIR=/hls/$ID
mkdir -p "$DIR"
touch "$DIR/.started"

# An API outage must never stop video, so failures are ignored.
post_hook() {
  wget -q -T 3 -O /dev/null --header 'Content-Type: application/json' \
    --post-data "{\"path\":\"$MTX_PATH\"}" "$API_INTERNAL_URL/internal/media/$1" >/dev/null 2>&1 || true
}

post_hook online

SIZE=$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=s=x:p=0 "$SRC" | head -n 1)
WIDTH=${SIZE%x*}
HEIGHT=${SIZE#*x}
case $WIDTH$HEIGHT in
  '' | *[!0-9]*)
    echo "on-online: could not read video size of $MTX_PATH: '$SIZE'" >&2
    exit 1
    ;;
esac
if [ "$WIDTH" -gt "$HEIGHT" ]; then SHORT=$HEIGHT; LONG=$WIDTH; else SHORT=$WIDTH; LONG=$HEIGHT; fi

MASTER_TMP=$DIR/.master.m3u8.tmp
printf '#EXTM3U\n#EXT-X-VERSION:3\n' >"$MASTER_TMP"

LABELS=
STREAM_MAP=

# add_variant <short side> <kbps> <FFmpeg stream index>
add_variant() {
  # Long side rounded to an even number, the way FFmpeg's scale=-2 does it.
  scaled_long=$((($1 * LONG + SHORT) / (2 * SHORT) * 2))
  if [ "$WIDTH" -gt "$HEIGHT" ]; then res=${scaled_long}x$1; else res=$1x$scaled_long; fi
  printf '#EXT-X-STREAM-INF:BANDWIDTH=%d,RESOLUTION=%s\n%sp/index.m3u8\n' \
    "$((($2 + 128) * 1000))" "$res" "$1" >>"$MASTER_TMP"
  LABELS="$LABELS ${1}p"
  STREAM_MAP="$STREAM_MAP v:$3,a:$3,name:${1}p"
}

add_variant "$SHORT" "$PASSTHROUGH_KBPS" 0

RUNGS=
RUNG_COUNT=0
for rung in $LADDER; do
  if [ "${rung%%:*}" -lt "$SHORT" ]; then
    RUNGS="$RUNGS $rung"
    RUNG_COUNT=$((RUNG_COUNT + 1))
    add_variant "${rung%%:*}" "${rung#*:}" "$RUNG_COUNT"
  fi
done

mv "$MASTER_TMP" "$DIR/master.m3u8"

# Tell the API once every variant has a segment from this session. The retry cap
# stops this loop outliving a stream that ends before producing any segment.
(
  tries=0
  while [ "$tries" -lt 120 ]; do
    ready=1
    for label in $LABELS; do
      [ -n "$(find "$DIR/$label" -name '*.ts' -newer "$DIR/.started" 2>/dev/null)" ] || ready=0
    done
    if [ "$ready" = 1 ]; then
      post_hook hls-ready
      exit 0
    fi
    tries=$((tries + 1))
    sleep 1
  done
) &

set -- -nostdin -hide_banner -loglevel warning -i "$SRC" -map 0:v:0 -c:v:0 copy

if [ "$RUNG_COUNT" -gt 0 ]; then
  FILTER="[0:v:0]split=$RUNG_COUNT"
  n=1
  while [ "$n" -le "$RUNG_COUNT" ]; do
    FILTER="$FILTER[s$n]"
    n=$((n + 1))
  done
  n=1
  for rung in $RUNGS; do
    S=${rung%%:*}
    KBPS=${rung#*:}
    FILTER="$FILTER;[s$n]scale='if(gt(iw,ih),-2,$S)':'if(gt(iw,ih),$S,-2)'[v$n]"
    set -- "$@" -map "[v$n]" -c:v:$n libx264 -preset veryfast -b:v:$n "${KBPS}k" -maxrate:v:$n "${KBPS}k" \
      -bufsize:v:$n "$((2 * KBPS))k" -force_key_frames:v:$n source -sc_threshold:v:$n 0 -fps_mode:v:$n passthrough
    n=$((n + 1))
  done
  set -- -filter_complex "$FILTER" "$@"
fi

n=0
while [ "$n" -le "$RUNG_COUNT" ]; do
  set -- "$@" -map 0:a:0
  n=$((n + 1))
done

# omit_endlist: when the publisher drops, the playlist must not claim the stream is over,
# or players treat it as finished video and replay its old segments.
exec ffmpeg "$@" -c:a copy \
  -f hls -hls_time 2 -hls_list_size 6 -hls_delete_threshold 2 \
  -hls_start_number_source epoch \
  -hls_flags delete_segments+append_list+discont_start+independent_segments+temp_file+omit_endlist \
  -hls_segment_filename "$DIR/%v/seg_%d.ts" \
  -var_stream_map "${STREAM_MAP# }" "$DIR/%v/index.m3u8"
