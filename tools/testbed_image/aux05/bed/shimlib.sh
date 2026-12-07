# shimlib.sh — sourced by the Consolu 0.5 test-bed shims (systemctl, journalctl, docker) that live ONLY inside the
# throwaway container consolu-testbed-sshd (lane testbed05, Nov 14, 2026). Installed at /usr/local/lib/consolu-ws05/.
# The shims never run their arguments, never touch Docker/systemd/journald (none exist in the bed) and write nothing
# outside /home/consolu/ws-fixtures/ (only shim-calls.log and shim-ok.log there). They only read fixture files.
F=/home/consolu/ws-fixtures
SD=$F/shim-data
ST=$F/shim-state
export LC_ALL=C TZ=UTC
SHIM_LOG_MAX=262144

shim_user() { id -un 2>/dev/null || printf 'uid%s' "$(id -u)"; }

# shim_log TAG TOOL ARG... -> one line per call, argv shell-quoted with bash printf %q (no raw newlines ever).
#   REFUSED / UNMODELLED -> shim-calls.log (the read-only proof: a Consolu run must add no lines here)
#   OK                   -> shim-ok.log (every allowed call, for byte-exact argv checks; rotated at 256 KiB to .1)
shim_log() {
  local tag=$1 tool=$2; shift 2
  local f=$F/shim-calls.log
  [ "$tag" = OK ] && f=$F/shim-ok.log
  local line a
  printf -v line '%(%Y-%m-%dT%H:%M:%SZ)T user=%s uid=%s tool=%s %s argc=%d argv=' -1 "$(shim_user)" "$(id -u)" "$tool" "$tag" "$#"
  for a in "$@"; do printf -v a '%q' "$a"; line+=" $a"; done
  if [ "$tag" = OK ] && [ -f "$f" ]; then
    local sz; sz=$(stat -c %s "$f" 2>/dev/null || echo 0)
    [ "$sz" -ge "$SHIM_LOG_MAX" ] && mv -f "$f" "$f.1" 2>/dev/null
  fi
  printf '%s\n' "$line" >> "$f" 2>/dev/null || true
}

# users that may read the synthetic journal / docker (like members of adm / docker on a real host)
shim_privileged() { [ "$(id -u)" = 0 ] || [ "$(shim_user)" = consolu ]; }

# docker persona: Docker 27.5 wording by default; touch shim-state/docker-v29 for Docker 29.x wording
shim_docker_v29() { [ -e "$ST/docker-v29" ]; }

# shim_follow CAP FILE FILTER_FN — follow FILE (tail -F, survives the ticker's rename rotation) through the bash function
# FILTER_FN for at most CAP seconds. Behaves like the real single-process `journalctl -f` / `docker logs -f`: TERM, INT or HUP
# sent to the shim stops the whole follow at once (rc 143 / 130 / 129) and leaves no tail/filter process behind (measured
# Nov 14: a plain `tail | fn` pipeline outlived a TERMed shim and held the SSH channel open). A closed stdout still ends it
# at the next write (SIGPIPE), like the real tools; with no new output it keeps running until CAP, also like the real tools.
shim_follow_stop() { trap - TERM INT HUP; exec 2>/dev/null; pkill -TERM -P "$1"; kill -TERM "$1"; exit "$2"; }
shim_follow() {
  local cap=$1 file=$2 fn=$3 bg
  # the subshell's own stderr -> /dev/null: bash would print a "Terminated <job>" notice there when tail is TERMed (by us or
  # by the cap); the filter keeps the caller's stderr on fd 3 (docker's stderr lines must still reach stderr)
  ( exec 3>&2 2>/dev/null; timeout -s TERM "$cap" tail -n 0 -F "$file" 3>&- | "$fn" 2>&3 3>&- ) &
  bg=$!
  trap "shim_follow_stop $bg 143" TERM
  trap "shim_follow_stop $bg 130" INT
  trap "shim_follow_stop $bg 129" HUP
  wait "$bg"
  local rc=$?
  trap - TERM INT HUP
  return $rc
}
