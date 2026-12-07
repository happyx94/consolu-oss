#!/usr/bin/env bash
# Consolu 0.5 lane ws-core05 — live IT for core/ws against the throwaway test bed (tools/testbed_image/README.md, testbed05 fixtures):
#   bed = consolu-testbed-sshd at 127.0.0.1:2222 as consolu (bash; busybox tail/grep/timeout; git 2.54.1; rg 15.1.0; shims for
#   systemctl / journalctl / docker), hop users hopper (sh) / hopfish (fish) / hopzsh (zsh) on consolu-testbed-aux via the bed.
# Opt-in (CONSOLU_IT=1); runs where the test bed is reachable:
# Test credentials are read at run time from the bed host's ~/consolu-testbed/secrets/ BY PATH (never copied into the tree, never printed).
# Read-only on the bed except the IT's own temp files (/tmp/ws-it-<run>* on the bed + hop; the canary positive control's own hit
# file), which it removes; prints NUM ws.it.cleanup_left (must be 0). Captured outputs → build-ws-it/fixtures/<bed|hop>/.
set -euo pipefail
if [ "${CONSOLU_IT:-}" != 1 ] && [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then echo "SKIP: live test-bed IT (set CONSOLU_IT=1, see tools/testbed_image/README.md)"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-ws-it"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/fixtures"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8

SECRETS="${CONSOLU_TESTBED_SECRETS:-$HOME/consolu-testbed/secrets}"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then  # bed checks (skipped for a compile-only run)
for f in id_ed25519 id_ed25519_hop; do [ -r "$SECRETS/$f" ] || { echo "testbed file missing: $f"; exit 2; }; done
RUN="${CONSOLU_RUN_ID:-local$(date +%s)}"
echo "== ws-core05 IT on $(hostname) $(date -u +%FT%TZ) run=$RUN"
B=$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/2222; head -c 21 <&3' 2>/dev/null | tr -d '\r\n' || true)
echo "testbed banner: ${B:-NO ANSWER}"
[ -n "$B" ] || { echo "test bed not answering on 127.0.0.1:2222"; exit 2; }
if grep -rn -E '^import android\.' "$SRC/core/ws"; then echo "GATE FAIL: android.* import under core/ws/"; exit 1; fi
fi

exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
echo "pg-heavy lock after $(( $(date +%s) - T )) s"

T=$(date +%s)
mapfile -t KT < <(
  find "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/sftp" "$SRC/core/ws" -name '*.kt'
  find "$ROOT/test/jvm/ws" -maxdepth 1 -name '*.kt'
  echo "$ROOT/test/jvm/ws/unit/WsCorpus.kt"
  find "$ROOT/test/jvm/ws/it" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn \
  -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" = 1 ]; then echo "COMPILE ONLY OK (CONSOLU_IT_COMPILE_ONLY=1: nothing run)"; exit 0; fi
if [ "${WS_COMPILE_ONLY:-0}" = 1 ]; then echo "COMPILE ONLY OK"; exit 0; fi

T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${WS_IT_TIMEOUT:-1500} "$JAVA_HOME/bin/java" -Xmx${WS_IT_HEAP:-512m} -Djdk.util.jar.enableMultiRelease=false \
  -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 \
  -Dws.it.secrets="$SECRETS" -Dws.it.out="$OUT" -Dws.it.run="$RUN" -Dws.it.flagprobe="$ROOT/test/fixtures/ws/flagprobe.sh" \
  ${1:+-Dws.test.filter=$1} \
  -cp "$OUT/classes:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.wstest.WsTestMain com.lulabs.consolu.wstest.it.WsLiveIT com.lulabs.consolu.wstest.it.WsBundleIT
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
echo "fixtures captured: $(find "$OUT/fixtures" -type f | wc -l) files, $(du -sk "$OUT/fixtures" | cut -f1) KiB"
echo "bed host disk after: $(df -h "$HOME" | tail -1 | awk '{print $4" free"}')"
exit $RC
