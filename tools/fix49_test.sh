#!/usr/bin/env bash
# Consolu 1.1 lane fix49 (coordinator C30): review-ux-vc45b UX45B-1/-2/-4/-5/-6.
#   Phase 1 — Fix49Test (Kotlin, no android.*): core/model/* (QuickConnect.looksConnectable) + the code shapes of every call
#     site (TermSearchBar, TerminalScreen, HostsTab, ForwardListActivity) and the string resources, read by path.
#   Phase 2 — Fix49TermTest (Java, no android.*): term/TermTextScale (searchBarRearrange, searchKeyRoute, searchFieldTakes).
#   Phase 3 — string parity.
#   bash tools/fix49_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix49-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix49 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix49/Fix49Test.kt"
JTEST="$ROOT/test/jvm/fix49/java"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
if grep -rn -E '^import android\.' "$JTEST" "$APP/term/TermTextScale.java"; then echo "GATE FAIL: android.* import in the Java test / TermTextScale"; exit 1; fi
echo "gate: the tests and their ${#PURE[@]} + 1 pure sources have no android.* import"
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
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -Xlint:-options --release 8 -d "$OUT/jclasses" \
  "$APP/term/TermTextScale.java" $(find "$JTEST" -name '*.java') > "$OUT/javac.log" 2>&1 \
  || { cat "$OUT/javac.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile phase 2: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix49Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix49.src="$ROOT/app/src/main/java" -Dfix49.res="$ROOT/app/src/main/res" -Dfix49.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix49.Fix49TestKt || rc=1
echo "== 2 Fix49TermTest"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/jclasses" com.lulabs.consolu.term.Fix49TermTest || rc=1
echo "== 3 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX49 TESTS rc=$rc"
exit $rc
