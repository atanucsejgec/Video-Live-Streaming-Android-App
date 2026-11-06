#!/bin/sh
# MediaMTX runOnOffline hook: tells the API the stream stopped. An API outage must
# never affect video, so failures are ignored. HLS files stay in place so that a
# reconnect can continue the same playlists.
API_INTERNAL_URL=${API_INTERNAL_URL:-http://api:3000}

wget -q -T 3 -O /dev/null --header 'Content-Type: application/json' \
  --post-data "{\"path\":\"$MTX_PATH\"}" "$API_INTERNAL_URL/internal/media/offline" >/dev/null 2>&1 || true
