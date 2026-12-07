#!/bin/sh
# Lane ws-core05 flag probe (Consolu 0.5): which grep / tail / timeout / df / git / rg forms work on THIS host.
# POSIX sh. Read-only except its own temp dir ($TMPDIR or /tmp)/ws-core05-fp.<pid>, removed at the end.
# Output: "FP <name> rc=<rc> out=<first 240 bytes, LF→| NUL→@>" lines, then "FP done".
D="${TMPDIR:-/tmp}/ws-core05-fp.$$"
rm -rf "$D"; mkdir -p "$D/t/sub" "$D/t/.hid/deep" "$D/t/.git" "$D/r" || { echo "FP mkdir FAIL"; exit 1; }
cd "$D/t" || exit 1
printf 'needle a\nneedle b\nneedle c\n' > a.txt
printf 'needle log\n' > b.log
printf 'Needle UP\n' > sub/c.txt
printf 'needles needle_x xneedle\n' > sub/w.txt
printf 'needle hidden\n' > .hid/h.txt
printf 'needle deep\n' > .hid/deep/d.txt
printf 'needle git\n' > .git/g.txt
printf 'needle\000bin\n' > bin.dat
r() {
  name=$1; shift
  "$@" > "$D/o" 2>&1 < /dev/null; rc=$?
  printf 'FP %-26s rc=%s out=%s\n' "$name" "$rc" "$(tr '\n\000' '|@' < "$D/o" | cut -c1-240)"
}
r busybox            sh -c 'command -v busybox && busybox 2>&1 | head -n 1'
r grep_version       sh -c 'grep --version 2>&1 | head -n 1'
r tail_version       sh -c 'tail --version 2>&1 | head -n 1'
r timeout_path       sh -c 'command -v timeout; ls -l "$(command -v timeout)" 2>&1 | cut -c1-120'
r grep_qZ            sh -c "printf 'a\n' | grep -qZ a"
r grep_rnIZ_m_dot    grep -rnIZ -m 2 -F -e needle -- .
r grep_rnI_dot       grep -rnI -F -e needle -- .
r grep_noop_stdin    sh -c "printf 'needle from stdin\n' | grep -rn needle"
r grep_m2            grep -n -m 2 needle a.txt
r grep_include       grep -rn '--include=*.txt' -e needle -- .
r grep_excl_dotq     grep -rn '--exclude=.?*' '--exclude-dir=.?*' --exclude-dir=.git -e needle -- .
r grep_excl_dotstar  grep -rn '--exclude=.*' '--exclude-dir=.*' -e needle -- .
r grep_exdir_git     grep -rn --exclude-dir=.git -e needle -- .
r grep_w             grep -rnw -e needle -- sub
r grep_i             grep -rni -e needle -- sub
r grep_E             grep -rnE -e 'need(le)?s' -- sub
r grep_hidroot_cd    sh -c "cd .hid && grep -rn '--exclude=.?*' '--exclude-dir=.?*' -e needle -- ."
r grep_hidroot_opnd  grep -rn '--exclude=.*' '--exclude-dir=.*' -e needle -- "$D/t/.hid"
r tail_F_wait        sh -c 'timeout 0.3 tail -n 0 -F -- /dev/null; echo "rc=$?"'
r tail_f_wait        sh -c 'timeout 0.3 tail -n 0 -f -- /dev/null; echo "rc=$?"'
r tail_badopt        sh -c 'tail -Z -- /dev/null; echo "rc=$?"'
r tail_n2            tail -n 2 -- a.txt
r tail_n0            tail -n 0 -- a.txt
r timeout_frac       sh -c 'timeout 0.2 sleep 2; echo "rc=$?"'
r timeout_int        sh -c 'timeout 1 sleep 3; echo "rc=$?"'
r head_c             head -c 5 -- a.txt
r df_Pk              sh -c 'df -P -k | head -n 2'
r nproc              nproc
r getconf            getconf _NPROCESSORS_ONLN
r uname_sr           uname -sr
r rg_version         sh -c 'rg --version 2>&1 | head -n 1'
r rg_flags           rg --no-config --null --line-number --column --no-heading --with-filename --color never --max-count 200 --max-columns 1000 --max-columns-preview -F -S -g '!.git' -e needle -- .
r git_version        git --version
# a throwaway repo in the temp dir: fsmonitor '' vs 'false', autoRefreshIndex, porcelain v2 -z
if command -v git >/dev/null 2>&1; then
  ( cd "$D/r" && git init -q . && printf 'one\n' > f.txt && git add f.txt && \
    git -c user.email=fp@lulabs.invalid -c user.name=fp -c commit.gpgsign=false commit -qm init ) > "$D/o" 2>&1
  printf 'FP %-26s rc=%s\n' git_setup "$?"
  sleep 1; touch "$D/r/f.txt"
  r git_fsm_empty    env GIT_OPTIONAL_LOCKS=0 git --no-pager -c core.fsmonitor= -C "$D/r" status --porcelain=v2 --branch
  r git_fsm_false    env GIT_OPTIONAL_LOCKS=0 git --no-pager -c core.fsmonitor=false -C "$D/r" status --porcelain=v2 --branch
  sleep 1; touch "$D/r/f.txt"
  I0=$(cksum < "$D/r/.git/index")
  r git_diff_noref   git --no-pager -c diff.autoRefreshIndex=false -C "$D/r" diff --no-color --no-ext-diff --no-textconv
  I1=$(cksum < "$D/r/.git/index")
  r git_diff_plain   git --no-pager -C "$D/r" diff --no-color --no-ext-diff --no-textconv
  I2=$(cksum < "$D/r/.git/index")
  printf 'FP %-26s noref=%s plain=%s\n' git_index_rewritten "$([ "$I0" = "$I1" ] && echo no || echo YES)" "$([ "$I1" = "$I2" ] && echo no || echo YES)"
  r git_quotepath    git --no-pager -c core.quotePath=false -C "$D/r" log -1 --no-show-signature --format=%s
fi
cd / && rm -rf "$D"
echo "FP done"
