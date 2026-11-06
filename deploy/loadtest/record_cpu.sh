#!/usr/bin/env bash
# Run on the server during a load test. Read-only: logs overall `vmstat 5` and
# `docker stats --no-stream` for the live-streaming Compose project's containers.
#
#   ./record_cpu.sh SECONDS OUTFILE
#   ./record_cpu.sh 300 cpu.log
set -u

usage() {
  sed -n '2,6p' "$0" | sed 's/^# \{0,1\}//'
}

case "${1:-}" in -h | --help) usage; exit 0 ;; esac
if [ $# -ne 2 ] || ! [ "$1" -gt 0 ] 2>/dev/null; then
  usage >&2
  exit 2
fi
SECONDS_TOTAL=$1
OUT=$2
for tool in vmstat docker; do
  command -v "$tool" >/dev/null 2>&1 || { echo "error: $tool is required" >&2; exit 2; }
done

: >"$OUT" || exit 1
vmstat_pid=
trap '[ -n "$vmstat_pid" ] && kill "$vmstat_pid" 2>/dev/null' EXIT

{ echo "# vmstat 5"; } >>"$OUT"
vmstat 5 >>"$OUT" 2>&1 &
vmstat_pid=$!

end=$((SECONDS + SECONDS_TOTAL))
while [ "$SECONDS" -lt "$end" ]; do
  ids=$(docker ps -q --filter 'label=com.docker.compose.project=live-streaming')
  {
    echo "# docker stats $(date -u +%Y-%m-%dT%H:%M:%SZ)"
    if [ -n "$ids" ]; then
      # shellcheck disable=SC2086
      docker stats --no-stream $ids
    else
      echo "no live-streaming containers running"
    fi
  } >>"$OUT" 2>&1
  sleep 5
done
echo "Wrote $OUT"
