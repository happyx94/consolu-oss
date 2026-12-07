#!/bin/bash
# bed10.sh — Consolu 1.0 test-bed fixtures, the part that runs INSIDE consolu-testbed-sshd as user consolu (lane testbed10,
# Sun Nov 15, 2026). Never run by hand: tools/testbed_fixtures10.sh ships it (with the aux10/bed payload) over the bed's own sshd
# and runs `bash bed10.sh <apply|status|reset> <piece>` with TB10_PAYLOAD=<extracted payload dir>. No docker, no systemd.
# Pieces: big bidi git logs ticker users (see tools/testbed_image/README.md).
# Writes only: /home/consolu/samples/1.0/, /home/consolu/ws10/, /home/consolu/.tb10/, /usr/local/lib/consolu-tb10/,
# /usr/local/bin/git (link), and for `users`: users glance2 + nosession, /etc/ssh/sshd_config (backup in /root/testbed10-pre/).
set -u
export LC_ALL=C TZ=UTC
H=/home/consolu; S10=$H/samples/1.0; W10=$H/ws10; T10=$H/.tb10; ST=$H/ws-fixtures/shim-state; LIB=/usr/local/lib/consolu-tb10
GIT=/usr/bin/git
P=${TB10_PAYLOAD:?payload dir}
cmd=${1:?cmd}; piece=${2:?piece}
RLO=$'\xe2\x80\xae'; PDF=$'\xe2\x80\xac'
BASE_SHA=07c621ea6907b183695d64153f0c394ded4538cab00e39975057a49cb500f304
say() { printf '%s\n' "$*"; }
esc() { local s=${1//$RLO/<U+202E>}; printf '%s' "${s//$PDF/<U+202C>}"; }
die() { say "ABORT: $*"; exit 1; }
safe_rm() {
  local p
  for p in "$@"; do
    case $p in
      "$S10"/?*|"$W10"/?*|"$T10"/?*) rm -rf -- "$p" ;;
      "$LIB"|"$LIB"/?*) sudo -n rm -rf -- "$p" ;;
      *) die "refused to remove $p (outside the 1.0 fixture roots)" ;;
    esac
  done
}
# manifest DIR -> one line per entry: type|mode|size|sha256-or-link|relative path (sorted, C locale); names with U+202E stay raw
manifest() {
  ( cd "$1" || exit 1
    find . -mindepth 1 -print0 | sort -z | xargs -0 -r stat -c '%F|%a|%s|%n' | awk -F'|' 'BEGIN { OFS = "|" } $1 == "directory" { $3 = "-" } { print }' > /tmp/tb10.m1.$$
    find . -mindepth 1 -type f -print0 | sort -z | xargs -0 -r sha256sum > /tmp/tb10.m2.$$
    cat /tmp/tb10.m1.$$; echo '--- sha256'; cat /tmp/tb10.m2.$$; rm -f /tmp/tb10.m1.$$ /tmp/tb10.m2.$$ )
}
piece_sha() { # piece_sha PIECE -> sha256 of the piece's manifest (empty when the piece's root is missing)
  case $1 in
    big)  [ -d "$S10/2000" ] && big_manifest | sha256sum | cut -c1-64 ;;
    bidi) [ -d "$S10/bidi" ] && manifest "$S10/bidi" | sha256sum | cut -c1-64 ;;
    git)  [ -d "$W10/git/proj-history/.git" ] && manifest "$W10/git" | sha256sum | cut -c1-64 ;;
  esac
}
stamp_ok() { local s; s=$(piece_sha "$1"); [ -n "$s" ] && [ -s "$T10/$1.stamp" ] && [ "$s" = "$(cut -d' ' -f1 "$T10/$1.stamp")" ]; }
stamp() { local s; s=$(piece_sha "$1"); echo "$s $(date -u +%FT%TZ)" > "$T10/$1.stamp"; say "  stamp $1 manifest sha256 $s"; }
filler='abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-'
mkdir -p "$T10"

# ------------------------------------------------------------------------------------------------------------------- big
build_big() {
  local d=$S10/big.tmp i j n name base=1761984000   # 2025-11-01T08:00:00Z
  safe_rm "$d"; mkdir -p "$d/2000"
  # 2000/: exactly 2,000 entries = 1,700 files + 300 dirs; names with CJK and spaces; no hidden entries
  for ((j = 1; j <= 300; j++)); do
    case $((j % 3)) in 0) printf -v name 'dir-%03d' $j ;; 1) printf -v name '資料夾 %03d' $j ;; *) printf -v name 'Project Files %03d' $j ;; esac
    mkdir "$d/2000/$name"
    [ $((j % 10)) = 0 ] && printf 'Consolu 1.0 fixture: folder %d of 300\n' $j > "$d/2000/$name/readme.txt"
  done
  for ((i = 1; i <= 1700; i++)); do
    case $((i % 4)) in
      0) printf -v name 'file-%04d.txt' $i ;; 1) printf -v name '報告 %04d.md' $i ;;
      2) printf -v name 'my notes %04d.log' $i ;; *) printf -v name '設定 備份 %04d.conf' $i ;;
    esac
    n=$((i % 37 + 1)); : > "$d/2000/$name"
    for ((k = 0; k < n; k++)); do printf 'Consolu 1.0 fixture file %d, line %d\n' $i $((k + 1)); done > "$d/2000/$name"
  done
  # spread the mtimes (one minute apart, sorted by name order of creation) so Sort by date is meaningful
  i=0; find "$d/2000" -mindepth 1 -maxdepth 1 -print0 | sort -z | while IFS= read -r -d '' f; do
    i=$((i + 1)); touch -d "@$((base + i * 60))" "$f"; done
  # big-5MiB.txt: 40,960 lines x 128 B = 5,242,880 B
  awk -v F="$filler" 'BEGIN { for (i = 1; i <= 40960; i++) { t = (i - 1) % 86400;
      l = sprintf("2026-11-14T%02d:%02d:%02dZ INFO  [big] seq=%06d offset=%07d msg=\"Consolu 1.0 big text fixture\" pad=", int(t/3600), int(t%3600/60), t%60, i, (i-1)*128);
      while (length(l) < 127) l = l F; print substr(l, 1, 127) } }' > "$d/big-5MiB.txt"
  # config-20000-lines.ini: 2,000 sections x 10 lines = 20,000 lines (< 1 MiB, so the editor opens it)
  awk 'BEGIN { for (s = 1; s <= 2000; s++) {
      printf "[service-%04d]\n", s; printf "name = service-%04d\n", s; printf "host = 10.%d.%d.%d\n", int(s/250)%250, s%250, (s*7)%250;
      printf "port = %d\n", 8000 + s % 1000; printf "enabled = %s\n", (s % 5 ? "true" : "false"); printf "timeout_ms = %d\n", 250 * (s % 12 + 1);
      printf "retries = %d\n", s % 6; printf "tags = edge, %s, tier-%d\n", (s % 2 ? "blue" : "green"), s % 4;
      printf "comment = \"service %d of 2000\"\n", s; printf "\n" } }' > "$d/config-20000-lines.ini"
  # edit-1MiB.txt: 8,192 lines x 128 B = 1,048,576 B = TextCodec.EDIT_LIMIT (editable); edit-1MiB-plus1.txt: 1,048,577 B (refused)
  awk -v F="$filler" 'BEGIN { for (i = 1; i <= 8192; i++) { l = sprintf("line %05d: Consolu editor budget fixture, exactly 128 bytes per line ", i);
      while (length(l) < 127) l = l F; print substr(l, 1, 127) } }' > "$d/edit-1MiB.txt"
  { head -n 8191 "$d/edit-1MiB.txt"; l=$(tail -n 1 "$d/edit-1MiB.txt"); printf '%s+\n' "$l"; } > "$d/edit-1MiB-plus1.txt"
  touch -d "@$((base + 200000))" "$d/big-5MiB.txt" "$d/config-20000-lines.ini" "$d/edit-1MiB.txt" "$d/edit-1MiB-plus1.txt"
  [ "$(find "$d/2000" -mindepth 1 -maxdepth 1 | wc -l)" = 2000 ] || die "big: 2000/ has $(find "$d/2000" -mindepth 1 -maxdepth 1 | wc -l) entries"
  [ "$(stat -c %s "$d/big-5MiB.txt")" = 5242880 ] || die "big: big-5MiB.txt size $(stat -c %s "$d/big-5MiB.txt")"
  [ "$(wc -l < "$d/config-20000-lines.ini")" = 20000 ] || die "big: config lines $(wc -l < "$d/config-20000-lines.ini")"
  [ "$(stat -c %s "$d/edit-1MiB.txt")" = 1048576 ] || die "big: edit-1MiB.txt size"
  [ "$(stat -c %s "$d/edit-1MiB-plus1.txt")" = 1048577 ] || die "big: edit-1MiB-plus1.txt size"
  for n in 2000 big-5MiB.txt config-20000-lines.ini edit-1MiB.txt edit-1MiB-plus1.txt; do
    [ -e "$S10/$n" ] && safe_rm "$S10/$n"; mv "$d/$n" "$S10/$n"
  done
  rmdir "$d"
}
big_paths() { echo "$S10/2000 $S10/big-5MiB.txt $S10/config-20000-lines.ini $S10/edit-1MiB.txt $S10/edit-1MiB-plus1.txt"; }
big_manifest() { ( cd "$S10" && { manifest 2000; for f in big-5MiB.txt config-20000-lines.ini edit-1MiB.txt edit-1MiB-plus1.txt; do
  printf '%s %s %s\n' "$(stat -c %s "$f")" "$(sha256sum < "$f" | cut -c1-64)" "$f"; done; } ) }
big_status() {
  say "  $S10/2000: $(find "$S10/2000" -mindepth 1 -maxdepth 1 2>/dev/null | wc -l) entries ($(find "$S10/2000" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | wc -l) dirs, $(find "$S10/2000" -mindepth 1 -maxdepth 1 -type f 2>/dev/null | wc -l) files)"
  local f; for f in big-5MiB.txt config-20000-lines.ini edit-1MiB.txt edit-1MiB-plus1.txt; do
    [ -f "$S10/$f" ] && say "  $S10/$f: $(stat -c %s "$S10/$f") B, $(wc -l < "$S10/$f") lines, sha256 $(sha256sum < "$S10/$f" | cut -c1-64)" || say "  $S10/$f: MISSING"; done
  [ -d "$S10/2000" ] && say "  big manifest sha256 $(big_manifest | sha256sum | cut -c1-64)"
}

# ------------------------------------------------------------------------------------------------------------------ bidi
build_bidi() {
  local d=$S10/bidi.tmp base=1762070400   # 2025-11-02T08:00:00Z
  safe_rm "$d"; mkdir -p "$d"
  local txt='Harmless Consolu test-bed file (lane testbed10). Its NAME holds U+202E RIGHT-TO-LEFT OVERRIDE (bytes e2 80 ae), the
classic file-name spoofing character (files05 #5). Consolu must show the name safely (the override visible/neutralised, never
reordering the rest of the row). View it only; never copy it to the clipboard. Mode 644, not executable, not a script.'
  printf '%s\n' "$txt" > "$d/photo${RLO}gnp.sh"            # renders as "photohs.png" in a bidi-naive UI
  printf '%s\n' "$txt" > "$d/${RLO}leading-override.txt"   # the override is the first character
  printf '%s\n' "$txt" > "$d/balanced ${RLO}ab${PDF} cd.txt"  # override closed again by U+202C POP DIRECTIONAL FORMATTING
  mkdir "$d/archive${RLO}piz.d"                              # a folder: renders as "archived.zip"
  printf '%s\n' "$txt" > "$d/archive${RLO}piz.d/inside.txt"
  printf 'Plain control file without any direction characters (compare its row with the others).\n' > "$d/plain-name.txt"
  printf 'README for this folder: 4 of the 5 entries next to this file have U+202E in their names (see tools/testbed_image/README.md).\n' > "$d/README-bidi.txt"
  find "$d" -type f -exec chmod 644 {} +; find "$d" -type d -exec chmod 755 {} +
  find "$d" -mindepth 1 -print0 | sort -z | xargs -0 touch -d "@$base"
  [ -e "$S10/bidi" ] && safe_rm "$S10/bidi"; mv "$d" "$S10/bidi"
}
bidi_status() {
  [ -d "$S10/bidi" ] || { say "  $S10/bidi: MISSING"; return; }
  say "  $S10/bidi: $(find "$S10/bidi" -mindepth 1 -maxdepth 1 | wc -l) entries, $(find "$S10/bidi" -mindepth 1 -name "*${RLO}*" | wc -l) names with U+202E:"
  find "$S10/bidi" -mindepth 1 -print0 | sort -z | while IFS= read -r -d '' f; do say "    $(esc "${f#$S10/}") ($(stat -c %F "$f"), name bytes $(printf '%s' "${f##*/}" | wc -c))"; done
}

# ------------------------------------------------------------------------------------------------------------------- git
gc() { # gc N MSG -> commit N with a fixed author/committer date
  local ts=$((1759309200 + $1 * 5400))   # 2025-10-01T09:00:00Z + N x 90 min
  GIT_AUTHOR_DATE="@$ts +0000" GIT_COMMITTER_DATE="@$ts +0000" "$GIT" -c core.hooksPath=/dev/null commit -q --no-gpg-sign -m "$2"
}
build_git() {
  local g=$W10/git d i msg
  mkdir -p "$g"; d=$g/proj-history.tmp; safe_rm "$d"; mkdir -p "$d"
  ( cd "$d" || exit 1
    export GIT_AUTHOR_NAME='Lu Labs Fixture' GIT_AUTHOR_EMAIL='fixture@lulabs.invalid' GIT_COMMITTER_NAME='Lu Labs Fixture' \
           GIT_COMMITTER_EMAIL='fixture@lulabs.invalid' GIT_CONFIG_NOSYSTEM=1 HOME=$T10/githome
    mkdir -p "$HOME"
    "$GIT" -c init.defaultBranch=main init -q .
    mkdir -p src docs
    printf '# proj-history\n\nConsolu 1.0 test-bed repo (lane testbed10): 62 commits for History, one with a > 1 MiB patch (cut show page).\n' > README.md
    printf '[server]\nport = 8080\n' > src/app.conf; printf 'GET /healthz\n' > src/routes.txt; printf '# Changelog\n' > docs/CHANGELOG.md
    "$GIT" add -A; gc 1 'Initial commit'
    for ((i = 2; i <= 62; i++)); do
      case $((i % 6)) in
        0) printf 'timeout_ms = %d\n' $((i * 50)) >> src/app.conf; msg="Tune timeout to $((i * 50)) ms" ;;
        1) printf 'GET /api/v1/items/%d\n' $i >> src/routes.txt; msg="Add route /api/v1/items/$i" ;;
        2) printf -- '- %d: 修正設定檔的錯字\n' $i >> docs/CHANGELOG.md; msg="更新變更紀錄 #$i（修正設定檔的錯字）" ;;
        3) printf 'cache_mb = %d\n' $((i * 4)) >> src/app.conf; msg="Raise the cache to $((i * 4)) MB so the nightly report job stops evicting the hot set before the morning peak" ;;
        4) printf 'POST /api/v1/jobs/%d\n' $i >> src/routes.txt; msg="Route jobs/$i" ;;
        *) printf -- '- %d: minor cleanup\n' $i >> docs/CHANGELOG.md; msg="Docs: changelog entry $i" ;;
      esac
      if [ $i = 57 ]; then
        mkdir -p data
        awk 'BEGIN { print "id,host,region,latency_ms,status,note"; for (r = 1; r <= 20000; r++)
          printf "%05d,node-%05d.example.invalid,%s,%d,%s,row %d of the lookup table\n", r, r, (r % 3 ? "us-west" : "ap-east"), (r * 37) % 900, (r % 11 ? "ok" : "degraded"), r }' > data/lookup-table.csv
        msg="Import the lookup table (20,001 lines: git show > 1 MiB = cut show page)"
      fi
      "$GIT" add -A; gc $i "$msg"
    done
    "$GIT" gc -q --prune=now 2>/dev/null; "$GIT" config core.fsmonitor false )
  [ -e "$g/proj-history" ] && safe_rm "$g/proj-history"; mv "$d" "$g/proj-history"
  # non-repo Git routes: Files shows "Git status" for a folder with a .git entry; git then says "not a git repository"
  safe_rm "$g/nonrepo-emptydotgit" "$g/nonrepo-dotgitfile" 2>/dev/null
  mkdir -p "$g/nonrepo-emptydotgit/.git"; printf 'A plain folder with an EMPTY .git directory: not a repository (tools05 #7).\n' > "$g/nonrepo-emptydotgit/notes.txt"
  mkdir -p "$g/nonrepo-dotgitfile"; printf 'gitdir: %s\n' "$g/.missing-gitdir" > "$g/nonrepo-dotgitfile/.git"
  printf 'A plain folder whose .git FILE points at a gitdir that does not exist: not a repository (tools05 #7).\n' > "$g/nonrepo-dotgitfile/notes.txt"
  touch -d @1762070400 "$g/nonrepo-emptydotgit/notes.txt" "$g/nonrepo-dotgitfile/notes.txt" "$g/nonrepo-dotgitfile/.git"
}
install_lib() { # the git wrapper + ticker + glance2 shims, root-owned
  sudo -n install -d -m 755 -o root -g root "$LIB" "$LIB/g2bin" || die "install -d $LIB"
  sudo -n install -m 755 -o root -g root "$P/bed/git" "$P/bed/ticker10.sh" "$LIB/" || die "install lib"
  sudo -n install -m 755 -o root -g root "$P/bed/g2bin/systemctl" "$P/bed/g2bin/docker" "$P/bed/g2bin/df" "$LIB/g2bin/" || die "install g2bin"
}
git_status() {
  local r=$W10/git/proj-history
  if [ -d "$r/.git" ]; then
    say "  $r: HEAD $("$GIT" -C "$r" rev-parse HEAD), $("$GIT" -C "$r" rev-list --count HEAD) commits, big commit $("$GIT" -C "$r" log --format=%h --grep='lookup table' -1)"
    say "  cut show page: git show <big commit> = $("$GIT" -C "$r" show --no-color --stat --patch "$("$GIT" -C "$r" log --format=%H --grep='lookup table' -1)" -- | wc -c) B (Consolu MAX_SHOW 1,048,576)"
  else say "  $r: MISSING"; fi
  for d in nonrepo-emptydotgit nonrepo-dotgitfile; do
    [ -e "$W10/git/$d/.git" ] && say "  $W10/git/$d: git says: $(cd "$W10/git/$d" && "$GIT" rev-parse --show-toplevel 2>&1 | head -1)" || say "  $W10/git/$d: MISSING"
  done
  say "  wrapper: /usr/local/bin/git -> $(readlink /usr/local/bin/git 2>/dev/null || echo MISSING); consolu's command -v git = $(command -v git)"
  say "  toggles on: $(cd "$ST" && ls -A | grep -E '^(git-delay|git-fail|git-drop)$' | tr '\n' ' ')"
}

# ------------------------------------------------------------------------------------------------------------------ logs
build_logs() {
  local l=$W10/logs t
  mkdir -p "$l"
  awk 'BEGIN { for (i = 1; i <= 500; i++) { t = 3600 + i * 7; lv = (i % 10 == 0 ? "ERROR" : (i % 10 < 3 ? "WARN " : "INFO "));
      printf "2026-11-15T%02d:%02d:%02dZ %s [app] req=%05d path=/api/v1/items/%d status=%d\n", int(t/3600), int(t%3600/60), t%60, lv, i, i, (i % 10 == 0 ? 502 : 200) } }' > "$l/app.log"
  awk 'BEGIN { for (i = 1; i <= 500; i++) { t = 3600 + i * 7; printf "2026-11-14T%02d:%02d:%02dZ INFO  [app] req=%05d path=/api/v1/jobs/%d status=200\n", int(t/3600), int(t%3600/60), t%60, i, i } }' > "$l/app.log.1"
  t=$(mktemp)
  awk 'BEGIN { for (i = 1; i <= 2000; i++) { s = i * 40; printf "2026-11-13T%02d:%02d:%02dZ %s [app] req=%05d archived line %d of 2000 (gzip fixture)\n", int(s/3600), int(s%3600/60), s%60, (i % 25 == 0 ? "ERROR" : "INFO "), i, i } }' > "$t"
  gzip -9 -c < "$t" > "$l/app.log.2.gz.tmp" && mv "$l/app.log.2.gz.tmp" "$l/app.log.2.gz"
  say "  app.log.2.gz: $(stat -c %s "$l/app.log.2.gz") B gz, $(wc -c < "$t") B / $(wc -l < "$t") lines unpacked, unpacked sha256 $(sha256sum < "$t" | cut -c1-64)"
  rm -f "$t"
  touch -d @1762156800 "$l/app.log" "$l/app.log.1" "$l/app.log.2.gz"
}
logs_status() {
  local l=$W10/logs f
  for f in app.log app.log.1 app.log.2.gz endable.log endable.log.1; do
    [ -f "$l/$f" ] && say "  $l/$f: $(stat -c %s "$l/$f") B" || say "  $l/$f: absent"; done
  [ -f "$l/app.log.2.gz" ] && say "  app.log.2.gz gzip -t: $(gzip -t "$l/app.log.2.gz" 2>&1 && echo ok); unpacked $(gzip -dc "$l/app.log.2.gz" | wc -l) lines, sha256 $(gzip -dc "$l/app.log.2.gz" | sha256sum | cut -c1-64)"
  say "  follow-end toggle: $([ -e "$ST/follow-end" ] && echo "ON ($(head -c 200 "$ST/follow-end"))" || echo off)"
}

# ---------------------------------------------------------------------------------------------------------------- ticker
ticker_pid() { local p; p=$(cat "$T10/ticker10.pid" 2>/dev/null) && [ -r "/proc/$p/cmdline" ] && tr '\0' ' ' < "/proc/$p/cmdline" | grep -q 'ticker10\.sh' && echo "$p"; }
ticker_status() {
  local p; p=$(ticker_pid)
  if [ -n "$p" ]; then say "  ticker10: running pid $p, endable.log $(stat -c %s "$W10/logs/endable.log" 2>/dev/null || echo 0) B, seq file $(cat "$T10/ticker10.seq" 2>/dev/null)"
  else say "  ticker10: NOT running"; fi
  [ -e "$ST/ticker10-stop" ] && say "  ticker10-stop toggle present"
}

# ----------------------------------------------------------------------------------------------------------------- users
users_status() {
  local u
  for u in glance2 nosession; do
    getent passwd $u > /dev/null && say "  user $u: $(getent passwd $u | cut -d: -f1,3,6,7), keys $(sudo -n cat /home/$u/.ssh/authorized_keys 2>/dev/null | wc -l)" || say "  user $u: MISSING"
  done
  say "  /etc/ssh/sshd_config: $(wc -c < /etc/ssh/sshd_config) B sha256 $(sha256sum < /etc/ssh/sshd_config | cut -c1-64) (base $BASE_SHA; 1.0 $(sha256sum < "$P/sshd_config.1.0" | cut -c1-64))"
  say "  sshd -T nosession: $(sudo -n /usr/sbin/sshd.pam -T -C user=nosession,host=x,addr=127.0.0.1 2>&1 | grep -E '^(maxsessions|disableforwarding) ' | tr '\n' ' ')"
  say "  sshd -T glance2: $(sudo -n /usr/sbin/sshd.pam -T -C user=glance2,host=x,addr=127.0.0.1 2>&1 | grep -E '^setenv ' | tr '\n' ' ')"
  say "  sshd -T consolu: $(sudo -n /usr/sbin/sshd.pam -T -C user=consolu,host=x,addr=127.0.0.1 2>&1 | grep -E '^maxsessions ' | tr '\n' ' ')"
  say "  PID 1: $(tr '\0' ' ' < /proc/1/cmdline)"
}
add_user() {
  local u=$1
  if ! getent passwd "$u" > /dev/null; then sudo -n adduser -D -s /bin/bash "$u" || die "adduser $u"; say "  created user $u"; fi
  printf '%s:*\n' "$u" | sudo -n chpasswd -e || die "chpasswd $u"
  sudo -n install -d -m 700 -o "$u" -g "$u" "/home/$u/.ssh" || die "ssh dir $u"
  sudo -n install -m 600 -o "$u" -g "$u" "$H/.ssh/authorized_keys" "/home/$u/.ssh/authorized_keys" || die "keys $u"
}
apply_users() {
  local live new=$P/sshd_config.1.0 nsha
  nsha=$(sha256sum < "$new" | cut -c1-64)
  live=$(sudo -n sha256sum < /etc/ssh/sshd_config | cut -c1-64)
  [ "$live" = "$nsha" ] || [ "$live" = "$BASE_SHA" ] || die "live sshd_config sha $live is neither the base nor the 1.0 file — not touching it"
  add_user glance2; add_user nosession
  sudo -n install -m 644 -o glance2 -g glance2 "$P/bed/glance2.bash_profile" /home/glance2/.bash_profile || die "bash_profile"
  if [ "$live" = "$nsha" ]; then say "  sshd_config already the 1.0 file ($nsha) — no reload"; return 0; fi
  sudo -n install -m 644 -o root -g root "$new" /etc/ssh/sshd_config.tb10-new || die "stage config"
  sudo -n /usr/sbin/sshd.pam -t -f /etc/ssh/sshd_config.tb10-new || { sudo -n rm -f /etc/ssh/sshd_config.tb10-new; die "sshd -t failed on the staged file (nothing changed)"; }
  [ "$(sudo -n /usr/sbin/sshd.pam -T -C user=nosession,host=x,addr=127.0.0.1 -f /etc/ssh/sshd_config.tb10-new | grep '^maxsessions ')" = 'maxsessions 0' ] || die "staged: nosession maxsessions != 0"
  [ "$(sudo -n /usr/sbin/sshd.pam -T -C user=consolu,host=x,addr=127.0.0.1 -f /etc/ssh/sshd_config.tb10-new | grep '^maxsessions ')" = 'maxsessions 10' ] || die "staged: consolu maxsessions != 10"
  sudo -n test -e /root/testbed10-pre/sshd_config || sudo -n install -D -m 644 /etc/ssh/sshd_config /root/testbed10-pre/sshd_config || die "backup"
  sudo -n install -m 644 -o root -g root /etc/ssh/sshd_config.tb10-new /etc/ssh/sshd_config || die "install config"
  sudo -n rm -f /etc/ssh/sshd_config.tb10-new
  if ! sudo -n /usr/sbin/sshd.pam -t; then
    sudo -n install -m 644 -o root -g root /root/testbed10-pre/sshd_config /etc/ssh/sshd_config
    die "sshd -t failed on the installed file — base restored, NOT reloaded"
  fi
  say "  open sshd sessions before the reload: $(ps -o args | grep -c '^sshd-session.*@')"
  say "  sshd -t OK on the installed 1.0 file ($nsha); reloading PID 1 with SIGHUP (sshd re-execs in place; open sessions stay)"
  sudo -n kill -HUP 1 || die "kill -HUP 1"
  sleep 2
  say "  PID 1 after reload: $(tr '\0' ' ' < /proc/1/cmdline)"
}
reset_users() {
  local live
  live=$(sudo -n sha256sum < /etc/ssh/sshd_config | cut -c1-64)
  if [ "$live" != "$BASE_SHA" ]; then
    [ "$(sha256sum < "$P/base_sshd_config" | cut -c1-64)" = "$BASE_SHA" ] || die "payload base config sha mismatch"
    sudo -n install -m 644 -o root -g root "$P/base_sshd_config" /etc/ssh/sshd_config.tb10-new || die "stage base"
    sudo -n /usr/sbin/sshd.pam -t -f /etc/ssh/sshd_config.tb10-new || die "sshd -t failed on the base file"
    sudo -n install -m 644 -o root -g root /etc/ssh/sshd_config.tb10-new /etc/ssh/sshd_config && sudo -n rm -f /etc/ssh/sshd_config.tb10-new
    sudo -n /usr/sbin/sshd.pam -t || die "sshd -t failed after restoring the base (left as is, not reloaded)"
    sudo -n kill -HUP 1; sleep 2; say "  base sshd_config restored + reloaded"
  fi
  local u; for u in glance2 nosession; do getent passwd $u > /dev/null && { sudo -n deluser --remove-home $u 2>/dev/null || sudo -n deluser $u; say "  removed user $u"; }; done
}

# ------------------------------------------------------------------------------------------------------------------ main
case "$cmd:$piece" in
  apply:big)    if stamp_ok big; then say "big: already in place (stamp ok)"; else say "big: building"; mkdir -p "$S10"; build_big; stamp big; fi; big_status ;;
  apply:bidi)   if stamp_ok bidi; then say "bidi: already in place (stamp ok)"; else say "bidi: building"; mkdir -p "$S10"; build_bidi; stamp bidi; fi; bidi_status ;;
  apply:git)    install_lib; sudo -n ln -sfn "$LIB/git" /usr/local/bin/git || die "link git"
                if stamp_ok git; then say "git: repos already in place (stamp ok)"; else say "git: building"; build_git; stamp git; fi; git_status ;;
  apply:logs)   build_logs; logs_status ;;
  apply:ticker) install_lib; p=$(ticker_pid)
                if [ -n "$p" ]; then say "ticker10: already running (pid $p)"; else
                  rm -f "$ST/ticker10-stop"; mkdir -p "$W10/logs"
                  nohup setsid bash "$LIB/ticker10.sh" > "$T10/ticker10.out" 2>&1 < /dev/null &
                  sleep 3; fi; ticker_status ;;
  apply:users)  install_lib; apply_users; users_status ;;
  status:big) big_status ;; status:bidi) bidi_status ;; status:git) git_status ;; status:logs) logs_status ;;
  status:ticker) ticker_status ;; status:users) users_status ;;
  sha:big|sha:bidi|sha:git) piece_sha "$piece" ;;
  reset:big)    safe_rm $(big_paths); rm -f "$T10/big.stamp"; say "big: removed" ;;
  reset:bidi)   safe_rm "$S10/bidi"; rm -f "$T10/bidi.stamp"; say "bidi: removed" ;;
  reset:git)    rm -f "$ST/git-delay" "$ST/git-fail" "$ST/git-drop"; [ "$(readlink /usr/local/bin/git)" = "$LIB/git" ] && sudo -n rm -f /usr/local/bin/git
                safe_rm "$W10/git"; rm -f "$T10/git.stamp"; say "git: wrapper link + toggles + ws10/git removed" ;;
  reset:logs)   rm -f "$ST/follow-end"; safe_rm "$W10/logs/app.log" "$W10/logs/app.log.1" "$W10/logs/app.log.2.gz"; say "logs: static logs + follow-end toggle removed (ticker untouched)" ;;
  reset:ticker) p=$(ticker_pid); touch "$ST/ticker10-stop"; [ -n "$p" ] && { sleep 3; kill "$p" 2>/dev/null; }; rm -f "$ST/ticker10-stop"
                safe_rm "$W10/logs/endable.log" "$W10/logs/endable.log.1"; say "ticker10: stopped, endable logs removed" ;;
  reset:users)  reset_users; users_status ;;
  *) die "unknown $cmd $piece" ;;
esac
