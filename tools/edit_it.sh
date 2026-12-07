#!/usr/bin/env bash
# Consolu lane edit-core — live IT for core/edit against the lane test bed (tools/testbed_image/README.md), Direct (127.0.0.1:2222)
# + Access (ssh-test.example.com via the service token). Opt-in (CONSOLU_IT=1); runs where the test bed is reachable:
# Test credentials are read at run time from the bed host's ~/consolu-testbed/secrets/ (never copied into the tree, never printed).
# Writes under /home/consolu/it-edit-<run>/, /home/consolupw/it-edit-<run>/, /root/consolu-it-edit-<run>-orig/ and the
# backup sub-folders of the files it saves; edits demo-api.service + sites-available/api.conf as root and restores them
# (sha-256 checked). @AfterClass removes everything and prints NUM edit.it.cleanup_left (must be 0). Never prints file content.
set -euo pipefail
if [ "${CONSOLU_IT:-}" != 1 ] && [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then echo "SKIP: live test-bed IT (set CONSOLU_IT=1, see tools/testbed_image/README.md)"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-edit-it"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8

SECRETS="${CONSOLU_TESTBED_SECRETS:-$HOME/consolu-testbed/secrets}"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then  # bed checks (skipped for a compile-only run)
for f in id_ed25519 consolupw.pass cf_service_token.json; do [ -r "$SECRETS/$f" ] || { echo "testbed file missing: $f"; exit 2; }; done
RUN="${CONSOLU_RUN_ID:-local$(date +%s)}"
echo "== edit-core IT on $(hostname) $(date -u +%FT%TZ) run=$RUN routes=${EDIT_IT_ROUTES:-DIRECT,ACCESS}"
B=$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/2222; head -c 21 <&3' 2>/dev/null | tr -d '\r\n' || true)
echo "testbed banner: ${B:-NO ANSWER}"
[ -n "$B" ] || { echo "test bed not answering on 127.0.0.1:2222"; exit 2; }
if grep -rn -E '^import android\.' "$SRC/core/edit"; then echo "GATE FAIL: android.* import under core/edit/"; exit 1; fi
fi

exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
echo "pg-heavy lock after $(( $(date +%s) - T )) s"

T=$(date +%s)
mapfile -t KT < <(
  find "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/sftp" "$SRC/core/edit" -name '*.kt'
  find "$ROOT/test/jvm/edit" -maxdepth 1 -name '*.kt'
  echo "$ROOT/test/jvm/edit/unit/ShellQuoteTest.kt"
  find "$ROOT/test/jvm/edit/it" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn \
  -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" = 1 ]; then echo "COMPILE ONLY OK (CONSOLU_IT_COMPILE_ONLY=1: nothing run)"; exit 0; fi

T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${EDIT_IT_TIMEOUT:-1500} "$JAVA_HOME/bin/java" -Xmx${EDIT_IT_HEAP:-512m} -Djdk.util.jar.enableMultiRelease=false \
  -Dedit.out="$OUT" -Dedit.it.secrets="$SECRETS" -Dedit.it.run="$RUN" -Dedit.it.routes="${EDIT_IT_ROUTES:-DIRECT,ACCESS}" \
  ${1:+-Dedit.test.filter=$1} \
  -cp "$OUT/classes:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.edittest.EditTestMain com.lulabs.consolu.edittest.it.EditLiveIT
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
echo "bed host disk after: $(df -h "$HOME" | tail -1 | awk '{print $4" free"}')"
exit $RC
