#!/usr/bin/env bash
# Consolu 1.1 lane fix47 (coordinator C29): NIT polish for 1.1.0 vc45 — N44-1/2/3, UX44-1/2, UX43-4/7, fix45 R1, fix43 R2/R3,
# UX39-9.
#   Phase 1 — Fix47Test (JVM, no android.*): ui/kit/Rules11.kt (AsciiImeRule, PairRules, StackRules), ui/kit/HeaderRules.kt
#     (+ FitRules.kt), ui/sessions/SessionCardRules.kt (EndedShell.headerCounts, recordsResult, oldSettingsHint); plus the code
#     shapes of every call site and the string resources, read by path.
#   Phase 2 — Fix47NetTest: core/net Dialer.classify / rank / dial (loopback only), compiled like tools/net_unit.sh.
#   Phase 3 — string parity.
#   bash tools/fix47_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix47-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/nclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix47 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix47/Fix47Test.kt"
NTEST="$ROOT/test/jvm/fix47/net/Fix47NetTest.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/kit/Rules11.kt" "$APP/ui/kit/HeaderRules.kt" "$APP/ui/kit/FitRules.kt" "$APP/ui/sessions/SessionCardRules.kt")
if grep -n -E '^import android\.' "$TEST" "$NTEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in a test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$APP/ui/kit/Rules11.kt" "$APP/ui/sessions/SessionCardRules.kt"; then
  echo "GATE FAIL: android reference in a pure source"; exit 1
fi
echo "gate: the tests and their ${#PURE[@]} pure sources have no android.* import"
NET="$APP/core"
if grep -rn -E '^import android\.' "$NET/net" "$NET/cf" "$NET/ssh"; then echo "GATE FAIL: android.* import in core/{net,cf,ssh}"; exit 1; fi
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
T=$(date +%s)
"$KOTLINC" ${KJ:-} -nowarn -jvm-target 1.8 -classpath "$JARS:${ANNOT:-}" -d "$OUT/nclasses" \
  "$NET"/net/*.kt "$NET"/cf/*.kt "$NET"/ssh/*.kt "$NTEST" > "$OUT/kotlinc2.log" 2>&1 \
  || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile phase 2: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix47Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix47.src="$ROOT/app/src/main/java" -Dfix47.res="$ROOT/app/src/main/res" -Dfix47.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix47.Fix47TestKt || rc=1
echo "== 2 Fix47NetTest"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/nclasses:$KSTDLIB:$JARS" com.lulabs.consolu.fix47net.Fix47NetTestKt || rc=1
echo "== 3 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX47 TESTS rc=$rc"
exit $rc
