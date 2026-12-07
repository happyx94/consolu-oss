#!/usr/bin/env bash
# Consolu 1.1 lane fix48b (coordinator C29): review-sec-vc45 SEC45-1..9 + review-ux-vc45 UX45-1..8/-11/-12.
#   Phase 1 — Fix48Test (Kotlin, no android.*): ui/forwards/ForwardListRules.kt (+ Names.kt, core/model/* incl. QuickConnect),
#     ui/connect/ConnectRoute.kt; plus the code shapes of every call site and the string resources, read by path.
#   Phase 2 — Fix48NetTest: core/net Dialer.classify (SEC45-6), compiled like tools/net_unit.sh (no sockets).
#   Phase 3 — Fix48TermTest (Java, no android.*): the pure termux engine (+ term10's compile-only android.os stubs), OverlayRows,
#     TermTextScale, ScrollbackBudget, TermSearch and the 1.1 RC TermSearch as the oracle (test/jvm/fix48/java/…/OldTermSearch.java).
#   Phase 4 — string parity.
# The multi-screen trim / rebalance tests (SEC45-1 b) live in term11's FULL TermSessionsBudgetTest (needs android.jar).
#   bash tools/fix48_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix48-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/nclasses" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix48 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix48/Fix48Test.kt"
NTEST="$ROOT/test/jvm/fix48/net/Fix48NetTest.kt"
JTEST="$ROOT/test/jvm/fix48/java"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/forwards/ForwardListRules.kt" "$APP/ui/files/model/Names.kt" "$APP/ui/connect/ConnectRoute.kt")
for f in "$APP"/core/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "$NTEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in a test or its pure sources"; exit 1; fi
if grep -rn -E '^import android\.' "$JTEST"; then echo "GATE FAIL: android.* import in the Java tests"; exit 1; fi
TV="$ROOT/third_party/termux/terminal-view/src/main/java/com/termux/view"
JPURE=("$TV/OverlayRows.java" "$TV/CellMarks.java" "$TV/A11yTextPacer.java" "$TV/A11yScrollLabel.java")
# the term/ helpers the engine needs (term11's pure_sources list) + the ones under test
for f in TerminalTransport TerminalExit BytePipe WorkingDirectory PromptParser KeyBarModel TermTextScale ScrollbackBudget TermSearch TermPalette; do
  if [ -f "$APP/term/$f.java" ]; then JPURE+=("$APP/term/$f.java"); fi
done
if grep -n -E '^import android\.' "${JPURE[@]}"; then echo "GATE FAIL: android.* import in a pure Java source"; exit 1; fi
echo "gate: the tests and their ${#PURE[@]} + ${#JPURE[@]} pure sources have no android.* import"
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
T=$(date +%s)
{
  find "$ROOT/third_party/termux/terminal-emulator/src/main/java" -name '*.java'
  printf '%s\n' "${JPURE[@]}"
  find "$ROOT/test/jvm/term10/stub-android" -name '*.java'
  echo "$ROOT/test/jvm/term10/java/com/lulabs/consolu/term10/FloodBench.java"
  find "$JTEST" -name '*.java'
} | sort > "$OUT/java-sources.txt"
"$JAVA_HOME/bin/javac" -J-Xmx512m -encoding UTF-8 -nowarn -Xlint:-options --release 8 -d "$OUT/jclasses" @"$OUT/java-sources.txt" \
  > "$OUT/javac.log" 2>&1 || { cat "$OUT/javac.log"; echo "COMPILE FAILED (phase 3)"; exit 1; }
echo "compile phase 3: $(wc -l < "$OUT/java-sources.txt") sources in $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix48Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix48.src="$ROOT/app/src/main/java" -Dfix48.res="$ROOT/app/src/main/res" -Dfix48.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix48.Fix48TestKt || rc=1
echo "== 2 Fix48NetTest"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/nclasses:$KSTDLIB:$JARS" com.lulabs.consolu.fix48net.Fix48NetTestKt || rc=1
echo "== 3 Fix48TermTest"
"$JAVA_HOME/bin/java" -Xmx512m -cp "$OUT/jclasses" com.lulabs.consolu.term.Fix48TermTest || rc=1
echo "== 4 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX48 TESTS rc=$rc"
exit $rc
