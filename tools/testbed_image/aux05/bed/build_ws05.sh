#!/bin/bash
# build_ws05.sh — Consolu 0.5 "Workspace" bed fixtures (lane testbed05, Nov 14, 2026). Runs INSIDE consolu-testbed-sshd
# (installed at /usr/local/lib/consolu-ws05/build_ws05.sh, run inside the bed container). Deterministic: no
# randomness, fixed git identities/dates, so every rebuild gives the same bytes and the same commit ids (MANIFEST below).
#   root-pre   (root)      /srv/ws-other/proj-other (dir, consolupw), /var/log/consolu-fixture/{root-only.log 600, readable.log},
#                          /run/systemd/system (empty marker dir, so a "[ -d /run/systemd/system ]" probe sees systemd),
#                          ~consolu/ws-fixtures (consolu 755)
#   consolu    (consolu)   everything under ~consolu/ws-fixtures except the ticker's live files, shim-calls.log/shim-ok.log
#   other      (consolupw) /srv/ws-other/proj-other (a repo consolu sees as "dubious ownership")
#   manifest   (root)      prints the canonical manifest (paths, modes, owners, sizes, sha256, git HEADs + status digests)
set -euo pipefail
export LC_ALL=C TZ=UTC
F=/home/consolu/ws-fixtures
LIB=/usr/local/lib/consolu-ws05
step=${1:?usage: build_ws05.sh root-pre|consolu|other|manifest}

gitenv() {
  export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null HOME=/tmp/ws05-githome.$(id -u) GIT_TERMINAL_PROMPT=0
  export GIT_AUTHOR_NAME='Lu Labs Fixture' GIT_AUTHOR_EMAIL='fixture@lulabs.invalid'
  export GIT_COMMITTER_NAME='Lu Labs Fixture' GIT_COMMITTER_EMAIL='fixture@lulabs.invalid'
  mkdir -p "$HOME"
  T=1793527200   # 2026-11-01T10:00:00Z; every commit/tag = +1 h
}
commit() { T=$((T + 3600)); GIT_AUTHOR_DATE="$T +0000" GIT_COMMITTER_DATE="$T +0000" git commit -q --no-verify --no-gpg-sign -m "$1"; }
tag() { T=$((T + 3600)); GIT_COMMITTER_DATE="$T +0000" git tag -a "$1" -m "$2"; }
lines() { awk -v n="$1" -v p="$2" 'BEGIN { for (i = 1; i <= n; i++) printf "%s %d: the quick brown fox jumps over the lazy dog\n", p, i }'; }
binpat() { printf "$(printf '\\x%02x' $(seq 0 255))"; }   # the 256 byte values 00..ff, once

# ------------------------------------------------------------------------------------------------ root-pre
if [ "$step" = root-pre ]; then
  [ "$(id -u)" = 0 ] || { echo "root-pre must run as root" >&2; exit 2; }
  install -d -o consolu -g consolu -m 755 "$F"
  install -d -o root -g root -m 755 /srv/ws-other
  install -d -o consolupw -g consolupw -m 755 /srv/ws-other/proj-other
  install -d -o root -g root -m 755 /var/log/consolu-fixture /run/systemd/system
  awk 'BEGIN { split("INFO WARN ERROR INFO DEBUG", L, " ");
    for (i = 1; i <= 40; i++) printf "2026-11-14T07:%02d:%02dZ %-5s [root-only] restricted line %d (root:root 600; read with sudo -n)\n", int(i / 2), (i * 29) % 60, L[(i % 5) + 1], i }' \
    > /var/log/consolu-fixture/root-only.log
  awk 'BEGIN { for (i = 1; i <= 20; i++) printf "2026-11-14T07:%02d:00Z INFO  [readable] world-readable line %d\n", i, i }' \
    > /var/log/consolu-fixture/readable.log
  chown root:root /var/log/consolu-fixture/*.log
  chmod 600 /var/log/consolu-fixture/root-only.log; chmod 644 /var/log/consolu-fixture/readable.log
  echo "root-pre: /srv/ws-other, /var/log/consolu-fixture (root-only.log 600, readable.log 644), /run/systemd/system, $F"
  exit 0
fi

# ------------------------------------------------------------------------------------------------ other (consolupw)
if [ "$step" = other ]; then
  [ "$(id -un)" = consolupw ] || { echo "other must run as consolupw" >&2; exit 2; }
  gitenv
  d=/srv/ws-other/proj-other
  find "$d" -mindepth 1 -maxdepth 1 -exec rm -rf {} +
  cd "$d"; git init -q -b main .
  printf '# proj-other\n\nOwned by consolupw: consolu gets git'"'"'s "dubious ownership" answer here.\n' > README.md
  git add -A; commit 'Initial commit (owned by consolupw)'
  printf 'owner = consolupw\n' > owner.txt; git add -A; commit 'Add owner.txt'
  echo "other: $d HEAD $(git rev-parse HEAD)"
  exit 0
fi

# ------------------------------------------------------------------------------------------------ manifest (root)
if [ "$step" = manifest ]; then
  cd "$F"
  find . \( -path ./logs/ticker.log -o -path './logs/ticker.log.*' -o -path ./shim-data/live -o -name 'shim-calls.log*' \
       -o -name 'shim-ok.log*' -o -path ./canary -o -path ./canary-extra -o -path ./shim-state -o -name MANIFEST.txt \
       -o -name '.ticker.*' -o -name .git -o -name '*.git' \) -prune -o -print0 | sort -z |
  while IFS= read -r -d '' p; do
    if [ -L "$p" ]; then printf 'l %s %s -> %s\n' "$(stat -c '%a %U:%G' "$p")" "$p" "$(readlink "$p")"
    elif [ -d "$p" ]; then printf 'd %s %s\n' "$(stat -c '%a %U:%G' "$p")" "$p"
    else printf 'f %s %s %s\n' "$(stat -c '%a %U:%G %s' "$p")" "$(sha256sum < "$p" | cut -c1-64)" "$p"; fi
  done
  printf 'f %s %s %s\n' "$(stat -c '%a %U:%G %s' ./findme/.git/needle-in-git.txt)" "$(sha256sum < ./findme/.git/needle-in-git.txt | cut -c1-64)" ./findme/.git/needle-in-git.txt
  W4=(env GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0 GIT_PAGER=cat PAGER=cat LC_ALL=C git --no-pager -c core.fsmonitor=false
      -c core.hooksPath=/dev/null -c core.untrackedCache=false -c diff.external= -c color.ui=never)
  for r in proj-clean proj-dirty proj-ahead proj-detached proj-canary proj-canary-filter; do
    h=$(su consolu -s /bin/sh -c "git -C '$F/git/$r' rev-parse HEAD" 2>&1)
    if [ "$r" = proj-canary ] || [ "$r" = proj-canary-filter ]; then st="(not run in the manifest: canary repo)"; else
      st=$(su consolu -s /bin/sh -c "cd '$F/git/$r' && $(printf '%q ' "${W4[@]}") status --porcelain=v2 -z --branch --untracked-files=normal" | sha256sum | cut -c1-64); fi
    printf 'git %s HEAD=%s status-sha=%s\n' "$r" "$h" "$st"
  done
  printf 'git proj-ahead-upstream.git main=%s\n' "$(su consolu -s /bin/sh -c "git --git-dir='$F/git/proj-ahead-upstream.git' rev-parse main")"
  printf 'git /srv/ws-other/proj-other HEAD-ref=%s main=%s owner=%s\n' "$(cat /srv/ws-other/proj-other/.git/HEAD)" \
    "$(cat /srv/ws-other/proj-other/.git/refs/heads/main)" "$(stat -c %U:%G /srv/ws-other/proj-other)"
  for p in /srv/ws-other/proj-other/README.md /srv/ws-other/proj-other/owner.txt /var/log/consolu-fixture/root-only.log /var/log/consolu-fixture/readable.log; do
    printf 'f %s %s %s\n' "$(stat -c '%a %U:%G %s' "$p")" "$(sha256sum < "$p" | cut -c1-64)" "$p"
  done
  printf 'd %s %s\n' "$(stat -c '%a %U:%G' /var/log/consolu-fixture)" /var/log/consolu-fixture
  for p in canary canary-extra shim-state shim-data/live; do printf 'd %s %s\n' "$(stat -c '%a %U:%G' "$p")" "./$p"; done
  for p in shim-calls.log shim-ok.log; do printf 'f %s %s\n' "$(stat -c '%a %U:%G' "$p")" "./$p"; done
  exit 0
fi

# ------------------------------------------------------------------------------------------------ consolu
[ "$step" = consolu ] || { echo "unknown step $step" >&2; exit 64; }
[ "$(id -un)" = consolu ] || { echo "consolu step must run as consolu" >&2; exit 2; }
umask 022
cd "$F"
for d in canary canary-extra; do
  if [ -d "$d" ] && [ -n "$(ls -A "$d" 2>/dev/null)" ]; then
    echo "consolu: WARNING $d/ was not empty before the rebuild: $(ls -A "$d" | tr '\n' ' ') (removed)"; fi
done
chmod -R u+w git findme 2>/dev/null || true
rm -rf git findme shim-data/journal.tsv shim-data/docker-*.log shim-data/docker-ps.tsv canary canary-extra \
       logs/app.log logs/big.log logs/worker.out logs/worker.err logs/empty.log logs/nginx not-a-repo README.txt
mkdir -p git logs/nginx shim-data/live shim-state canary canary-extra
chmod 1777 canary canary-extra
[ -e shim-calls.log ] || : > shim-calls.log
[ -e shim-ok.log ] || : > shim-ok.log
chmod 666 shim-calls.log shim-ok.log
gitenv
G=$F/git

# ---- proj-clean: 4 commits + annotated tag, clean tree, no upstream
mkdir -p "$G/proj-clean"; cd "$G/proj-clean"; git init -q -b main .
printf '# proj-clean\n\nA small clean repository (Consolu 0.5 test bed fixture).\n' > README.md
mkdir -p src config docs
printf 'def main():\n    print("hello from proj-clean")\n\n\nif __name__ == "__main__":\n    main()\n' > src/main.py
printf '__pycache__/\n*.pyc\n' > .gitignore
git add -A; commit 'Initial commit'
printf 'server:\n  port: 8080\n  workers: 4\n' > config/app.yaml; git add -A; commit 'Add app config'
printf '# 說明\n\n這是測試用的專案。\n' > docs/中文說明.md; git add -A; commit 'docs: 加入中文說明'
printf 'server:\n  port: 8080\n  workers: 8\n' > config/app.yaml; git add -A; commit 'config: more workers'
tag v1.0 'proj-clean v1.0'

# ---- proj-dirty: a conflicted merge in progress + every status kind + hostile-looking names + >1 MiB diff + binary
mkdir -p "$G/proj-dirty"; cd "$G/proj-dirty"; git init -q -b main .
printf '# proj-dirty\n\nEvery git status kind at once (Consolu 0.5 test bed fixture).\n' > README.md
printf 'build/\n*.log.tmp\n' > .gitignore
mkdir -p src notes binary big 'dir with spaces'
printf 'listen 8080;\nworkers 2;\nlog_level info;\n' > src/app.conf
printf 'keep me\n' > src/keep.txt
printf -- '- [ ] write tests\n- [ ] ship 0.5\n' > notes/todo.md
printf 'line 1\nline 2\nline 3 base\nline 4\nline 5\n' > conflict.txt
printf 'will be edited on main and deleted on feature\n' > deleted-by-them.txt
printf 'delete me (unstaged)\n' > to-delete.txt
printf 'delete me (staged)\n' > to-delete-staged.txt
printf 'I will be renamed\n' > 'old name.txt'
printf 'staged change goes here\n' > staged-only.txt
printf 'staged then modified again\n' > staged-mod.txt
printf 'regular file, becomes a symlink\n' > typechange.txt
printf 'spaces\n' > 'name with spaces.txt'
printf 'quotes\n' > "it's \"quoted\".txt"
printf 'dollar\n' > '$HOME and $(cmd).txt'
printf 'dash\n' > -leading-dash.txt
printf 'colon\n' > 'colon:name.txt'
printf '中文\n' > 中文檔案.txt
printf 'emoji\n' > emoji-🙂.txt
printf 'inner\n' > 'dir with spaces/inner file.txt'
for i in $(seq 1 16); do binpat; done > binary/logo.bin
awk 'BEGIN { for (i = 1; i <= 10240; i++) printf "%06d alpha %048d\n", i, (i * 7919) % 1000003 }' > big/big-diff.log
git add -A; commit 'Initial import'
git checkout -q -b feature
printf 'line 1\nline 2\nline 3 feature side\nline 4\nline 5\n' > conflict.txt
printf 'both added: feature version\n' > both-added.txt
git rm -q -- deleted-by-them.txt
git add -A; commit 'feature: line 3, add both-added.txt, drop deleted-by-them.txt'
git checkout -q main
printf 'line 1\nline 2\nline 3 main side\nline 4\nline 5\n' > conflict.txt
printf 'both added: main version\n' > both-added.txt
printf 'will be edited on main and deleted on feature\nedited on main\n' > deleted-by-them.txt
git add -A; commit 'main: line 3, add both-added.txt, edit deleted-by-them.txt'
T=$((T + 3600)); GIT_AUTHOR_DATE="$T +0000" GIT_COMMITTER_DATE="$T +0000" git merge -q --no-edit feature > /dev/null 2>&1 || true
[ -f .git/MERGE_HEAD ] || { echo "proj-dirty: merge did not stop with a conflict" >&2; exit 3; }
printf 'listen 8080;\nworkers 4;\nlog_level debug;\n' > src/app.conf                       # .M
printf 'staged change goes here\nand this line is staged\n' > staged-only.txt; git add -- staged-only.txt   # M.
printf 'staged then modified again\nstaged line\n' > staged-mod.txt; git add -- staged-mod.txt
printf 'staged then modified again\nstaged line\nunstaged line\n' > staged-mod.txt                       # MM
printf 'brand new and staged\n' > new-staged.txt; git add -- new-staged.txt                             # A.
rm -f to-delete.txt                                                                                     # .D
git rm -q -- to-delete-staged.txt                                                                       # D.
git mv -- 'old name.txt' 'new: name 中文.txt'                                                           # R.
printf 'dollar (staged edit)\n' > '$HOME and $(cmd).txt'; git add -- '$HOME and $(cmd).txt'            # M.
printf 'spaces edited\n' > 'name with spaces.txt'
printf 'quotes edited\n' > "it's \"quoted\".txt"
printf 'dash edited\n' > -leading-dash.txt
printf 'colon edited\n' > 'colon:name.txt'
printf '中文 已修改\n' > 中文檔案.txt
printf 'emoji edited 🎉\n' > emoji-🙂.txt
printf 'inner edited\n' > 'dir with spaces/inner file.txt'
awk 'BEGIN { for (i = 1; i <= 10240; i++) printf "%06d omega %048d\n", i, (i * 104729) % 999983 }' > big/big-diff.log   # >1 MiB diff
{ printf 'MODIFIED'; for i in $(seq 1 16); do binpat; done; } > binary/logo.bin                      # binary .M
rm -f typechange.txt; ln -s README.md typechange.txt                                                  # .T
printf 'untracked\n' > untracked.txt
mkdir -p 'untracked dir'; printf '未追蹤\n' > 'untracked dir/file 中文.txt'
{ for i in 1 2; do binpat; done; } > untracked.bin
printf 'bad name\n' > $'bad-\xff-name.txt'
printf 'backslash\n' > 'back\slash.txt'
mkdir -p build; printf 'ignored\n' > build/out.o; printf 'ignored\n' > debug.log.tmp
cd "$G"

# ---- proj-ahead: local bare upstream; ahead 2 / behind 1
git init -q --bare -b main "$G/proj-ahead-upstream.git"
mkdir -p "$G/proj-ahead"; cd "$G/proj-ahead"; git init -q -b main .
printf '# proj-ahead\n' > README.md; git add -A; commit 'Initial commit'
printf 'v1\n' > version.txt; git add -A; commit 'Add version.txt'
git remote add origin "$G/proj-ahead-upstream.git"
git push -q -u origin main 2>/dev/null
rm -rf /tmp/ws05-upclone; git clone -q "$G/proj-ahead-upstream.git" /tmp/ws05-upclone 2>/dev/null
( cd /tmp/ws05-upclone && printf 'from upstream\n' > upstream.txt && git add -A && commit 'Upstream-only commit' && git push -q origin main 2>/dev/null )
rm -rf /tmp/ws05-upclone; T=$((T + 3600))     # the subshell's +1 h, so no two commits share a date
printf 'v2\n' > version.txt; git add -A; commit 'Local commit 1 (not pushed)'
printf 'local\n' > local.txt; git add -A; commit 'Local commit 2 (not pushed)'
git fetch -q origin 2>/dev/null
cd "$G"

# ---- proj-detached: clone of proj-clean, HEAD detached at HEAD~1
git clone -q --no-hardlinks "$G/proj-clean" "$G/proj-detached" 2>/dev/null
git -C "$G/proj-detached" checkout -q --detach HEAD~1 2>/dev/null

# ---- not-a-repo
mkdir -p "$F/not-a-repo"; printf 'plain folder, no .git anywhere above it\n' > "$F/not-a-repo/notes.txt"

# ---- proj-canary: hostile .git/config (W-4's list + pagers + hooks); all set AFTER the last git write
mkdir -p "$G/proj-canary"; cd "$G/proj-canary"; git init -q -b main .
printf '* diff=canary\n' > .gitattributes
printf 'alpha\n' > a.txt; printf 'beta\n' > b.txt
git add -A; commit 'Initial commit'
printf 'alpha\nmore\n' > a.txt; git add -A; commit 'Second commit'
printf 'alpha\nmore\nworktree change\n' > a.txt        # unstaged change, so diff has work to do
printf '#!/bin/sh\nexec %s/canary-hit githooks-post-index-change "$@"\n' "$LIB" > .git/hooks/post-index-change
chmod 755 .git/hooks/post-index-change
git config core.fsmonitor "$LIB/canary-bin/fsmonitor"
git config core.hooksPath "$LIB/canary-hooks"
git config core.pager "$LIB/canary-bin/core-pager"
for c in status diff log show; do git config "pager.$c" "$LIB/canary-bin/pager-cmd"; done
git config diff.external "$LIB/canary-bin/diff-external"
git config diff.canary.textconv "$LIB/canary-bin/textconv"
git config diff.canary.command "$LIB/canary-bin/diff-driver-command"
cd "$G"

# ---- proj-canary-filter: config W-4 does NOT name: a clean filter (.gitattributes) on a stat-dirty file, a long-running
#      process filter assigned only in .git/info/attributes (which GIT_ATTR_SOURCE/--attr-source does NOT override) on another
#      stat-dirty file, and log.showSignature + gpg.program on a "signed" commit. Hits land in canary-extra/ (x-* names).
mkdir -p "$G/proj-canary-filter"; cd "$G/proj-canary-filter"; git init -q -b main .
printf '*.txt filter=canary\n' > .gitattributes
printf 'filtered text\n' > a.txt
printf 'key = value\n' > b.cfg
git add -A; commit 'Initial commit'
printf 'filtered text\nsecond line\n' > a.txt; git add -A; commit 'Second commit (signed below)'
new=$(git cat-file commit HEAD | awk 'BEGIN { s = 0 } { print } /^committer / && !s { s = 1
  print "gpgsig -----BEGIN PGP SIGNATURE-----"; print " "; print " iQEzBAABCAAdFiEEQ29uc29sdVRlc3RCZWRGYWtlU2lnbmF0dXJlAAoJEENvbnNvbHVU"
  print " ZXN0QmVkIG5ldmVyIGEgcmVhbCBzaWduYXR1cmUgKGxhbmUgdGVzdGJlZDA1KQ=="; print " =Q29u"; print " -----END PGP SIGNATURE-----" }' |
  git hash-object -t commit -w --stdin)
git update-ref refs/heads/main "$new"
touch -d '2026-11-02 00:00:00' a.txt b.cfg              # stat-dirty: same content, new mtime -> status must re-read them
mkdir -p .git/info; printf '*.cfg filter=canary2\n' > .git/info/attributes
git config filter.canary.clean "$LIB/canary-bin/x-filter-clean"
git config filter.canary2.process "$LIB/canary-bin/x-filter-process"
git config filter.canary.smudge "$LIB/canary-bin/x-filter-smudge"
git config log.showSignature true
git config gpg.program "$LIB/canary-bin/x-gpg"
cd "$F"

# ---- findme/: >= 300 files, nested, .gitignore'd dir, hidden dir, .git dir, binary, long lines, 中文, regex metacharacters
M=$F/findme; mkdir -p "$M"; cd "$M"; git init -q -b main .
printf 'NEEDLE inside .git (must never be found)\n' > .git/needle-in-git.txt
printf 'ignored/\n*.tmp\n' > .gitignore
for m in $(seq 0 19); do mkdir -p "src/mod-$(printf %02d "$m")"; done
awk 'BEGIN { split("txt conf py md yml", E, " ");
  for (i = 0; i < 300; i++) { m = int(i / 15); f = i % 15; fn = sprintf("src/mod-%02d/file-%02d.%s", m, f, E[(f % 5) + 1]);
    n = 16 + (i % 9);
    for (l = 1; l <= n; l++) {
      if (i % 7 == 0 && l == (i % 10) + 6) printf "ERROR NEEDLE found in module %02d (i=%d)\n", m, i > fn;
      else if (i % 11 == 0 && l == 2) printf "lowercase needle here i=%d\n", i > fn;
      else if (i % 13 == 0 && l == 3) printf "Mixed Needle Case i=%d\n", i > fn;
      else if (i % 17 == 0 && l == 4) printf "中文：設定錯誤 錯誤代碼 %d\n", i > fn;
      else if (i % 19 == 0 && l == 5) printf "regex-ish foo.bar and a+b and (x|y) i=%d\n", i > fn;
      else printf "line %d of file %d: lorem token-%d\n", l, i, (i * 31 + l * 7) % 997 > fn;
    }
    close(fn) } }'
mkdir -p many cap long binary i18n regex words crlf 'dir with spaces' odd .hidden ignored
awk 'BEGIN { for (i = 1; i <= 500; i++) printf "NEEDLE many line %d\n", i }' > many/many-matches.txt
for c in $(seq 1 12); do awk -v c="$c" 'BEGIN { for (i = 1; i <= 250; i++) printf "CAPWORD cap file %d line %d\n", c, i }' > "cap/cap-$(printf %02d "$c").txt"; done
awk 'BEGIN { s = ""; for (i = 0; i < 2500; i++) s = s "abcdefghij"; print "short line before";
  printf "%s NEEDLE-LONG-MIDDLE %s LONGTAIL-END\n", s, s; print "short line after NEEDLE" }' > long/long-line.txt
{ printf 'BIN\000\001\002 NEEDLE inside a binary file \000\377\376'; binpat; } > binary/blob.bin
{ printf 'NEEDLE on line 1 before any NUL byte\nline 2\n'; binpat; printf '\nNEEDLE after the NUL\n'; } > binary/match-then-nul.bin
printf '設定錯誤：找不到檔案 NEEDLE\n錯誤代碼 42\n這是第二行 錯誤\n沒有符合的行\n' > i18n/中文.txt
printf '# 混合 name\n\nNEEDLE 與 needle 都在這裡\n' > 'i18n/混合 name.md'
printf '%s\n' 'a.b*c literal' 'axbbbc regex-only match for a.b*c' '[abc] brackets' '(x|y)+ group' '$HOME dollar' '^start caret' \
  'end$ dollar-end' 'back\slash' '{1,3} braces' 'what? question' 'C:\path\to\file' 'foo.bar literal dot' 'fooXbar regex dot' \
  'a+b plus' 'pipe | char' "single ' quote" 'double " quote' > regex/meta.txt
printf '%s\n' 'needle' 'needles' 'haystack-needle-x' 'NEEDLEPOINT' 'a needle.' 'pin_needle_x' > words/whole.txt
printf 'crlf line 1 NEEDLE\r\ncrlf line 2\r\ncrlf line 3 needle\r\n' > crlf/crlf.txt
printf 'NEEDLE in a path with a space and a colon\n' > 'dir with spaces/file:colon.txt'
printf 'NEEDLE in a non-UTF-8 file name\n' > $'odd/latin1-\xe9.txt'
printf 'NEEDLE in a file whose name starts with a dash\n' > odd/-dash.txt
printf 'NEEDLE in a file name with a TAB\n' > $'odd/tab\tname.txt'
printf 'NEEDLE hidden directory\n' > .hidden/hidden.conf
printf 'NEEDLE hidden file\n' > .dotfile.txt
for i in 1 2 3; do printf 'NEEDLE ignored by .gitignore %d\n' "$i" > "ignored/ignored-$i.txt"; done
printf 'NEEDLE in an ignored *.tmp file\n' > scratch.tmp
ln -s src/mod-00/file-00.txt link-to-src.txt
cd "$F"

# ---- logs/
L=$F/logs
awk 'function lvl(i) { if (i % 97 == 5) return "FATAL"; if (i % 101 == 3) return "TRACE"; if (i % 50 == 7) return "WARNING";
       r = i % 20; if (r == 0) return "ERROR"; if (r <= 3) return "WARN"; if (r <= 13) return "INFO"; return "DEBUG" }
     function ts(i) { return sprintf("2026-11-14T08:%02d:%02d.%03dZ", int(i / 60) % 60, i % 60, (i * 37) % 1000) }
     function seg(a, b,   i, l, f) { for (i = a; i <= b; i++) { l = lvl(i); f = i % 4;
       if (f == 0) printf "%s %-5s [api] request %d handled in %dms\n", ts(i), l, i, (i * 13) % 500;
       else if (f == 1) printf "ts=%s level=%s msg=\"job %d\" queue=mail\n", ts(i), tolower(l), i;
       else if (f == 2) printf "{\"ts\":\"%s\",\"level\":\"%s\",\"msg\":\"event %d\"}\n", ts(i), l, i;
       else printf "[%s] [%s] worker-%d: tick %d\n", ts(i), l, i % 3, i } }
     BEGIN { seg(1, 300) }' > "$L/app.log"
{
  printf '2026-11-14T09:00:00.000Z \033[31mERROR\033[0m [ansi] red ERROR word (SGR 31)\n'
  printf '2026-11-14T09:00:00.100Z \033[1;33mWARN\033[0m  [ansi] bold yellow WARN (SGR 1;33)\n'
  printf '2026-11-14T09:00:00.200Z \033[32mINFO\033[0m  [ansi] green INFO, 256-colour \033[38;5;208morange\033[0m, truecolor \033[38;2;255;100;0mrgb\033[0m\n'
  printf '2026-11-14T09:00:00.300Z \033[2mDEBUG\033[0m [ansi] dim DEBUG + OSC title \033]0;consolu-title\007 + erase \033[2K\033[1Gafter-erase\n'
  # exactly 20,480 bytes including its newline (20 KiB line)
  awk 'BEGIN { p = "2026-11-14T09:00:01.000Z INFO  [bulk] payload="; s = ""; while (length(s) < 20480) s = s "0123456789abcdef";
    printf "%s%s\n", p, substr(s, 1, 20480 - 1 - length(p)) }'
  printf '2026-11-14T09:00:02.000Z WARN  [utf8] invalid bytes: \377\376 overlong \300\257 lone continuation \200 truncated \344\270\n'
  printf '2026-11-14T09:00:02.100Z INFO  [utf8] valid 中文：服務已啟動 and emoji 🚀\n'
  for i in $(seq 1 10); do
    case $((i % 4)) in 0) l=ERROR;; 1) l=INFO;; 2) l=WARN;; 3) l=DEBUG;; esac
    printf '2026-11-14T09:00:03.%03dZ %-5s [crlf] windows line %d\r\n' "$i" "$l" "$i"
  done
  printf '2026-11-14T09:00:04.000Z INFO  [cr] progress 10%%\rprogress 55%%\rprogress 100%%\n'
  printf '\n'
  printf '2026-11-14T09:00:05.000Z INFO  [tab]\tcol1\tcol2\n'
  printf '2026-11-14T09:00:06.000Z error: lowercase error prefix (no level column)\n'
  printf '2026-11-14T09:00:07.000Z CRITICAL [disk] /var at 97%%\n'
} >> "$L/app.log"
awk 'function lvl(i) { r = i % 20; if (r == 0) return "ERROR"; if (r <= 3) return "WARN"; if (r <= 13) return "INFO"; return "DEBUG" }
     BEGIN { for (i = 301; i <= 600; i++) printf "2026-11-14T10:%02d:%02d.000Z %-5s [api] request %d handled in %dms\n", int(i / 60) % 60, i % 60, lvl(i), i, (i * 13) % 500 }' >> "$L/app.log"
awk 'BEGIN { for (i = 1; i <= 30000; i++) printf "2026-11-13T%02d:%02d:%02dZ %-5s [big] line %06d payload=%016x\n", int(i / 3600) % 24, int(i / 60) % 60, i % 60, (i % 50 == 0 ? "ERROR" : (i % 7 == 0 ? "WARN" : "INFO")), i, i * 2654435761 }' > "$L/big.log"
awk 'BEGIN { for (i = 1; i <= 20; i++) printf "worker stdout %d: processed batch %d\n", i, i * 3 }' > "$L/worker.out"
awk 'BEGIN { for (i = 1; i <= 8; i++) printf "worker stderr %d: WARN retry %d/3\n", i, i % 3 + 1 }' > "$L/worker.err"
: > "$L/empty.log"
awk 'BEGIN { split("200 200 200 304 404 200 500 200 301 200", S, " ");
  for (i = 1; i <= 50; i++) printf "172.30.77.%d - - [14/Nov/2026:09:%02d:%02d +0000] \"GET /api/item/%d HTTP/1.1\" %s %d \"-\" \"Mozilla/5.0\"\n", (i % 20) + 2, int(i / 6), (i * 7) % 60, i, S[(i % 10) + 1], 100 + i * 13 }' > "$L/nginx/access.log"
awk 'BEGIN { for (i = 1; i <= 10; i++) printf "2026/11/14 09:%02d:00 [%s] 812#812: *%d upstream timed out (110: Connection timed out)\n", i * 3, (i % 3 == 0 ? "error" : "warn"), i * 11 }' > "$L/nginx/error.log"
[ -e "$L/ticker.log" ] || : > "$L/ticker.log"

# ---- shim data (systemctl data is inside the shim)
S=$F/shim-data
awk 'BEGIN { OFS = "\t"; FS = "|";
  n = split("sshd.service|sshd[901]|Accepted publickey for consolu from 172.17.0.1 port 41022 ssh2: ED25519 SHA256:(test key)~" \
    "-|kernel|EXT4-fs (sda1): re-mounted. Quota mode: none.~" \
    "cron.service|CRON[1310]|(consolu) CMD (/usr/local/bin/rotate-reports --dry-run)~" \
    "demo-api.service|demo-api[4242]|Starting Demo API (Consolu sample)...~" \
    "demo-api.service|demo-api[4242]|Error: listen tcp 127.0.0.1:8080: bind: address already in use~" \
    "demo-api.service|systemd[1]|demo-api.service: Main process exited, code=exited, status=1/FAILURE~" \
    "demo-api.service|systemd[1]|demo-api.service: Failed with result '"'"'exit-code'"'"'.~" \
    "nginx.service|nginx[812]|2026/11/14 upstream timed out (110: Connection timed out) while reading response header~" \
    "backup@nas\\x2d01.service|restic[5150]|Fatal: unable to open repository at sftp:nas-01:/backup: connection refused~" \
    "backup@nas\\x2d01.service|systemd[1]|backup@nas\\x2d01.service: Failed with result '"'"'exit-code'"'"'.~" \
    "sshd.service|sshd[903]|Connection closed by authenticating user consolu 172.17.0.1 port 41030 [preauth]~" \
    "-|kernel|audit: type=1400 apparmor=\"ALLOWED\" operation=\"open\" profile=\"fixture\" name=\"/etc/hostname\"~" \
    "nginx.service|nginx[812]|GET /health 200~" \
    "cron.service|CRON[1311]|pam_unix(cron:session): session opened for user root(uid=0) by root(uid=0)", E, "~");
  for (i = 0; i < 140; i++) { split(E[(i % n) + 1], p, "|"); t = 1794643200 + i * 37;
    s = sprintf("%02d:%02d:%02d", int(t % 86400 / 3600), int(t % 3600 / 60), t % 60);
    print p[1], "2026-11-14T" s "+00:00 consolu-testbed " p[2] ": " p[3] } }' > "$S/journal.tsv"
printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
  3f2a9c1b7d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8 'nginx:1.30-alpine' "/docker-entrypoint.sh nginx -g 'daemon off;'" \
  '2026-11-10 09:15:02 +0000 UTC' '4 days ago' '0.0.0.0:8080->80/tcp, [::]:8080->80/tcp' running 'Up 4 days' '1.09kB (virtual 52.4MB)' web \
  'com.docker.compose.project=stack,com.docker.compose.service=web' stack_web-data stack_default \
  8b1e4d2f6a90b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6 'ghcr.io/lulabs/worker:0.5.0' 'python -m worker --queue mail' \
  '2026-11-10 09:15:03 +0000 UTC' '4 days ago' - running 'Up 4 days (healthy)' '0B (virtual 141MB)' worker_queue.1 \
  'com.docker.compose.project=stack,com.docker.compose.service=worker' - stack_default \
  c4d5e6f7a8b90a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f6071829a 'restic/restic:0.18.1' 'restic backup /data' \
  '2026-11-14 02:00:00 +0000 UTC' '18 hours ago' - exited 'Exited (1) 12 hours ago' '0B (virtual 38.9MB)' backup-nightly \
  - stack_backup-cache bridge > "$S/docker-ps.tsv"
awk 'BEGIN { for (i = 1; i <= 120; i++) { s = (i % 15 == 0) ? "E" : "O";
  if (s == "E") m = sprintf("2026/11/10 09:%02d:%02d [error] 29#29: *%d open() \"/usr/share/nginx/html/favicon.ico\" failed (2: No such file or directory)", int(i / 60), i % 60, i);
  else m = sprintf("172.30.77.%d - - [10/Nov/2026:09:%02d:%02d +0000] \"GET / HTTP/1.1\" 200 615 \"-\" \"curl/8.23\"", (i % 9) + 2, int(i / 60), i % 60);
  printf "%s\t2026-11-10T09:%02d:%02d.%09dZ\t%s\n", s, int(i / 60), i % 60, (i * 7919) % 1000000000, m } }' > "$S/docker-web.log"
awk 'BEGIN { for (i = 1; i <= 60; i++) { s = (i % 6 == 0) ? "E" : "O";
  m = (s == "E") ? sprintf("Traceback (most recent call last): job %d failed: TimeoutError", i) : sprintf("INFO processed job #%d in %dms", i, (i * 17) % 900);
  if (i == 30) m = "\033[33mWARNING\033[0m coloured stdout line (ANSI) 中文";
  printf "%s\t2026-11-10T09:16:%02d.%09dZ\t%s\n", s, i % 60, (i * 104729) % 1000000000, m } }' > "$S/docker-worker_queue.1.log"
awk 'BEGIN { split("O|starting backup of /data|O|scanned 1042 files|E|Fatal: unable to save snapshot: repository is already locked by PID 77 on nas-01|E|exit status 1", A, "|");
  for (i = 1; i <= 7; i += 2) printf "%s\t2026-11-14T02:00:%02d.000000000Z\t%s\n", A[i], i * 4, A[i + 1] }' > "$S/docker-backup-nightly.log"
for f in live/journal.tsv live/docker-web.log live/docker-worker_queue.1.log; do [ -e "$S/$f" ] || : > "$S/$f"; done

cat > "$F/README.txt" <<'EOF'
Consolu 0.5 "Workspace" test-bed fixtures (lane testbed05). Synthetic and throwaway. Built by
/usr/local/lib/consolu-ws05/build_ws05.sh (rerun it to reset). Details: tools/testbed_image/README.md in the Consolu
source tree. Nothing here may be modified by Consolu (it is a read-only feature set): the canary/ and
canary-extra/ dirs must stay empty and shim-calls.log must get no new lines from a Consolu run.
EOF
echo "consolu: fixtures built under $F ($(find "$F" -xdev | wc -l) entries, $(du -sk "$F" | cut -f1) KiB)"
