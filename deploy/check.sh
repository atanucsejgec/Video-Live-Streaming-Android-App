#!/usr/bin/env bash
# Checks that the live-streaming server is up. Read-only: it starts and stops
# nothing. Run it from the deploy folder: bash check.sh
cd "$(dirname "$0")" || exit 1

if [ -f .env ]; then
  # shellcheck disable=SC1091
  set -a && . ./.env && set +a
fi
PORT="${HTTP_PORT:-8080}"
problems=0

ok() { echo "OK    $1"; }
bad() {
  echo "FAIL  $1"
  problems=$((problems + 1))
}

if curl -fsS --max-time 5 "http://127.0.0.1:$PORT/health" 2>/dev/null | grep -q '"ok"'; then
  ok "the server answers on port $PORT (/health)"
else
  bad "the server does not answer on port $PORT (/health)"
fi

for service in media api web; do
  if [ -n "$(docker compose ps --status running -q "$service" 2>/dev/null)" ]; then
    ok "$service is running"
  else
    bad "$service is not running"
  fi
done

echo
if [ "$problems" -eq 0 ]; then
  echo "ALL GOOD"
  exit 0
fi

echo "SOMETHING IS WRONG. Please send back everything below this line."
echo "----------------------------------------------------------------"
docker compose ps 2>&1
for service in media api web; do
  echo "--- last log lines: $service ---"
  docker compose logs --no-log-prefix --tail 30 "$service" 2>&1
done
exit 1
