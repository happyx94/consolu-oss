#!/bin/bash
# ticker10.sh — Consolu 1.0 test bed (lane testbed10, Sun Nov 15, 2026). Installed at /usr/local/lib/consolu-tb10/ticker10.sh and
# started as user consolu inside consolu-testbed-sshd by `tools/testbed_fixtures10.sh apply ticker` (over the bed's own sshd,
# nohup + setsid; no docker). One iteration every ~1 s:
#   1. appends one app-log line to /home/consolu/ws10/logs/endable.log (rotated BY RENAME to .1 at 256 KiB; <= 512 KiB total);
#   2. if /home/consolu/ws-fixtures/shim-state/follow-end exists, ends Consolu's log follows that are at least secs= old
#      (default 30): user-consolu processes `tail … -F … <path>` whose path starts with path= (default /home/consolu/);
#      kinds=all also matches the journalctl / docker shims' follows (-f / --follow). mode=end (default) sends TERM to the
#      follow process itself (tail exits 143 -> the channel ends -> the Logs screen shows its ended state); mode=drop sends TERM
#      to the follow's own sshd-session process (same uid) -> the whole SSH connection drops (the tools05 #10/#11 drop case).
#      once=1 removes the toggle after the first action. Each action -> one line in /home/consolu/.tb10/events.log.
# Ends after TICKER10_HOURS (default 168) or when shim-state/ticker10-stop exists. Single instance (pid file). Listens on nothing;
# writes only ws10/logs/endable.log(.1), ~/.tb10/{ticker10.pid,ticker10.seq,events.log}.
set -u
export LC_ALL=C TZ=UTC
H=/home/consolu; ST=$H/ws-fixtures/shim-state; L=$H/ws10/logs; T=$H/.tb10
MAX=${TICKER10_MAX_BYTES:-262144}; HOURS=${TICKER10_HOURS:-168}
pidf=$T/ticker10.pid
mkdir -p "$L" "$T"
if [ -s "$pidf" ]; then
  op=$(cat "$pidf")
  if [ -r "/proc/$op/cmdline" ] && tr '\0' ' ' < "/proc/$op/cmdline" | grep -q 'ticker10\.sh'; then
    echo "ticker10: already running (pid $op)"; exit 0
  fi
fi
echo $$ > "$pidf"
trap 'rm -f "$pidf"; exit 0' EXIT TERM INT HUP
n=$(cat "$T/ticker10.seq" 2>/dev/null); [[ $n =~ ^[0-9]+$ ]] || n=0
end=$((SECONDS + HOURS * 3600))
HZ=100
msgs=('request served' 'cache hit ratio 0.93' 'worker heartbeat' 'queue depth 3' 'slow query 812 ms' 'retrying upstream (2/5)'
      'disk usage 63%' 'config reloaded' 'token refreshed' 'upstream refused connection')
event() {
  local f=$T/events.log sz
  sz=$(stat -c %s "$f" 2>/dev/null || echo 0); [ "$sz" -ge 262144 ] && mv -f "$f" "$f.1" 2>/dev/null
  printf '%(%Y-%m-%dT%H:%M:%SZ)T user=consolu tool=ticker10 toggle=follow-end %s\n' -1 "$*" >> "$f"
}
opt() { local w v=$2; for w in $(head -c 512 "$ST/follow-end" 2>/dev/null); do case $w in "$1="*) v=${w#*=} ;; esac; done; printf '%s' "$v"; }
session_of() { # session_of PID -> the nearest ancestor sshd-session process with uid 1000
  local p=$1 u
  while [ -n "$p" ] && [ "$p" -gt 1 ]; do
    p=$(awk '/^PPid:/ {print $2}' /proc/$p/status 2>/dev/null)
    [ -n "$p" ] && [ "$p" -gt 1 ] || return 1
    u=$(awk '/^Uid:/ {print $2}' /proc/$p/status 2>/dev/null)
    if [ "$u" = 1000 ] && tr '\0' ' ' < /proc/$p/cmdline 2>/dev/null | grep -q '^sshd-session'; then echo "$p"; return 0; fi
  done
  return 1
}
end_follows() {
  local secs path kinds mode once up now pid u args a0 st start age is hit=0 s
  secs=$(opt secs 30); [[ $secs =~ ^[0-9]+$ ]] || secs=30
  path=$(opt path /home/consolu/); kinds=$(opt kinds file); mode=$(opt mode end); once=$(opt once 0)
  read -r up _ < /proc/uptime; now=${up%.*}
  for st in /proc/[0-9]*/status; do
    pid=${st#/proc/}; pid=${pid%/status}
    [ "$pid" = $$ ] && continue
    u=$(awk '/^Uid:/ {print $2; exit}' "$st" 2>/dev/null); [ "$u" = 1000 ] || continue
    args=$(tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null) || continue
    is=0
    case " $args" in
      " tail "*" -F "*|" /usr/bin/tail "*" -F "*|" /bin/tail "*" -F "*) case $args in *" $path"*) is=1 ;; esac ;;
    esac
    if [ $is = 0 ] && [ "$kinds" = all ]; then
      case " $args " in
        *journalctl*" -f "*|*journalctl*" --follow "*|*docker" logs "*" -f "*|*docker" logs "*" --follow "*|*docker" logs -f "*) is=1 ;;
      esac
    fi
    [ $is = 1 ] || continue
    s=$(cat /proc/$pid/stat 2>/dev/null) || continue
    s=${s##*) }; set -- $s; start=${20}
    age=$((now - start / HZ))
    [ "$age" -ge "$secs" ] || continue
    if [ "$mode" = drop ]; then
      local sp; sp=$(session_of "$pid") || { event "mode=drop pid=$pid age=${age}s no-session-found"; continue; }
      kill -TERM "$sp" 2>/dev/null && event "mode=drop pid=$pid age=${age}s kill-TERM-sshd-session-$sp args=${args:0:120}"
    else
      kill -TERM "$pid" 2>/dev/null && event "mode=end pid=$pid age=${age}s kill-TERM args=${args:0:120}"
    fi
    hit=1
  done
  [ $hit = 1 ] && [ "$once" = 1 ] && rm -f "$ST/follow-end"
  return 0
}
echo "ticker10: started pid $$ seq $n (1 line/s to $L/endable.log, rotate at $MAX B, stops after ${HOURS} h or shim-state/ticker10-stop)"
while [ $SECONDS -lt $end ] && [ ! -e "$ST/ticker10-stop" ]; do
  n=$((n + 1)); now=$EPOCHREALTIME; s=${now%.*}; ms=${now#*.}; ms=${ms}000; ms=${ms:0:3}
  printf -v iso '%(%Y-%m-%dT%H:%M:%S)T' "$s"
  case $((n % 10)) in 0) lv=ERROR ;; 1|2) lv=WARN ;; 8|9) lv=DEBUG ;; *) lv=INFO ;; esac
  sz=$(stat -c %s "$L/endable.log" 2>/dev/null || echo 0)
  [ "$sz" -ge "$MAX" ] && mv -f "$L/endable.log" "$L/endable.log.1"
  printf '%s.%sZ %-5s [endable] seq=%d msg="%s"\n' "$iso" "$ms" "$lv" "$n" "${msgs[$((n % 10))]}" >> "$L/endable.log"
  [ -e "$ST/follow-end" ] && end_follows
  [ $((n % 30)) = 0 ] && echo "$n" > "$T/ticker10.seq"
  sleep 1
done
echo "$n" > "$T/ticker10.seq"
echo "ticker10: stopped at seq $n"
