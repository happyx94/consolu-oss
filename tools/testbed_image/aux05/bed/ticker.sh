#!/bin/bash
# ticker.sh — Consolu 0.5 test bed (lane testbed05, Nov 14, 2026). Installed at /usr/local/lib/consolu-ws05/ticker.sh and
# started as user consolu inside consolu-testbed-sshd by the bed tooling (docker exec -d). One iteration
# every ~2 s appends:
#   ~consolu/ws-fixtures/logs/ticker.log                       one app-log line (levels cycle ERROR/WARN/INFO/DEBUG)
#   ~consolu/ws-fixtures/shim-data/live/journal.tsv            ticker.service + one of 5 units in turn (journalctl shim -f)
#   ~consolu/ws-fixtures/shim-data/live/docker-web.log         web access line (docker shim logs -f)
#   ~consolu/ws-fixtures/shim-data/live/docker-worker_queue.1.log   worker line (every 5th on stderr)
# Bounded: each file is rotated BY RENAME to <file>.1 at 256 KiB (one generation kept -> <= 512 KiB per file), or at once when
# ws-fixtures/shim-state/rotate-now exists (removed after; lets a test exercise `tail -F` across a rename in seconds); the
# loop ends after TICKER_HOURS (default 168) or when shim-state/ticker-stop exists. Single instance (pid file check).
# Writes nothing else; listens on nothing.
set -u
export LC_ALL=C TZ=UTC
F=/home/consolu/ws-fixtures; L=$F/logs; LV=$F/shim-data/live; ST=$F/shim-state
MAX=${TICKER_MAX_BYTES:-262144}; HOURS=${TICKER_HOURS:-168}
pidf=$F/.ticker.pid
if [ -s "$pidf" ]; then
  op=$(cat "$pidf")
  if [ -r "/proc/$op/cmdline" ] && tr '\0' ' ' < "/proc/$op/cmdline" | grep -q 'ticker\.sh'; then
    echo "ticker: already running (pid $op)"; exit 0
  fi
fi
mkdir -p "$L" "$LV" "$ST"
echo $$ > "$pidf"
trap 'rm -f "$pidf"; exit 0' EXIT TERM INT HUP
n=$(cat "$F/.ticker.seq" 2>/dev/null); [[ $n =~ ^[0-9]+$ ]] || n=0
end=$((SECONDS + HOURS * 3600))
units=('demo-api.service' 'backup@nas\x2d01.service' 'sshd.service' 'cron.service' 'nginx.service')
umsg=('demo-api[4242]: GET /healthz 503 (upstream not ready)'
      'restic[5150]: repository locked by PID 77 on nas-01, retrying'
      'sshd[901]: Connection closed by 172.30.77.10 port 52044 [preauth]'
      'CRON[1310]: (consolu) CMD (/usr/local/bin/rotate-reports --dry-run)'
      'nginx[812]: 2026/11/14 upstream timed out (110: Connection timed out) while reading response header')
imsg=('cache warm' 'flushed 12 metrics' 'heartbeat ok' 'session pool 4/16' 'gc pause 3ms')
wmsg=('slow consumer on queue "mail"' 'retrying webhook (attempt 2/5)')
emsg=('upstream api.home.lan:443 refused connection' )
dmsg=('poll cycle done' 'cursor=tick')
echo "ticker: started pid $$ seq $n (rotate at $MAX B, stops after ${HOURS} h or shim-state/ticker-stop)"
rot() {
  local f sz force=0
  [ -e "$ST/rotate-now" ] && force=1
  for f in "$L/ticker.log" "$LV/journal.tsv" "$LV/docker-web.log" "$LV/docker-worker_queue.1.log"; do
    sz=$(stat -c %s "$f" 2>/dev/null || echo 0)
    if [ "$force" = 1 ] || [ "$sz" -ge "$MAX" ]; then [ -e "$f" ] && mv -f "$f" "$f.1"; fi
  done
  [ "$force" = 1 ] && rm -f "$ST/rotate-now"
}
while [ $SECONDS -lt $end ] && [ ! -e "$ST/ticker-stop" ]; do
  n=$((n + 1)); now=$EPOCHREALTIME; s=${now%.*}; us=${now#*.}; us=${us}000000; us=${us:0:6}
  printf -v iso '%(%Y-%m-%dT%H:%M:%S)T' "$s"
  case $((n % 10)) in
    0) lv=ERROR; m=${emsg[0]} ;;
    1|2) lv=WARN; m=${wmsg[$((n % 2))]} ;;
    8|9) lv=DEBUG; m=${dmsg[$((n % 2))]} ;;
    *) lv=INFO; m=${imsg[$((n % 5))]} ;;
  esac
  rot
  printf '%s.%sZ %-5s [ticker] tick=%d queue=%d latency_ms=%d msg="%s"\n' "$iso" "${us:0:3}" "$lv" "$n" $((n * 7 % 50)) $((n * 13 % 400)) "$m" >> "$L/ticker.log"
  i=$((n % 5))
  printf 'ticker.service\t%s+00:00 consolu-testbed ticker[%d]: tick %d %s\n%s\t%s+00:00 consolu-testbed %s\n' \
    "$iso" "$$" "$n" "$lv" "${units[$i]}" "$iso" "${umsg[$i]}" >> "$LV/journal.tsv"
  printf 'O\t%s.%s000Z\t172.30.77.1 - - [%s +0000] "GET /health HTTP/1.1" 200 2 "-" "probe/1.0" tick=%d\n' "$iso" "$us" "$iso" "$n" >> "$LV/docker-web.log"
  if [ $((n % 5)) = 0 ]; then
    printf 'E\t%s.%s000Z\tWARNING queue lag %ss (tick %d)\n' "$iso" "$us" $((n % 7)) "$n" >> "$LV/docker-worker_queue.1.log"
  else
    printf 'O\t%s.%s000Z\tINFO processed job #%d in %dms\n' "$iso" "$us" "$n" $((n * 17 % 900)) >> "$LV/docker-worker_queue.1.log"
  fi
  [ $((n % 10)) = 0 ] && echo "$n" > "$F/.ticker.seq"
  sleep 2
done
echo "$n" > "$F/.ticker.seq"
echo "ticker: stopped at seq $n"
