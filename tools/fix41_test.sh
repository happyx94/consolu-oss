#!/usr/bin/env bash
# Consolu 1.0 round-3 lane fix41 (coordinator C21): vc39 device findings fixed for vc40 (items 1–17 + addendum A1 18–22).
#   Fix41Test (JVM, no android.*): FitRules (fitted labels), SessionCardRules (A1-18), TabSet save-on-Back → restore
#   (A1-21), the code shapes of the fixes, the p10x strings (EN = zh-TW) and item 14's two test lines.
#   Compiled with the pure ui/kit/FitRules.kt + ui/sessions/SessionCardRules.kt + core/edit/TabSet.kt.
#   bash tools/fix41_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix41-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix41 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix41/Fix41Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/kit/FitRules.kt" "$APP/ui/sessions/SessionCardRules.kt" "$APP/core/edit/TabSet.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its 3 pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix41Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix41.src="$ROOT/app/src/main/java" -Dfix41.res="$ROOT/app/src/main/res" \
  -Dfix41.test="$ROOT/test/jvm" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix41.Fix41TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX41 TESTS rc=$rc"
exit $rc
