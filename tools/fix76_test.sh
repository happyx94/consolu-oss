#!/usr/bin/env bash
# Consolu 1.2.16 vc63 rebuild, lane C49-B2: rev-vc63 SHOULD-1 + NIT-1/2/3/4/5/7 pins on EditorActivity + strings (by path).
#   Phase 1 - Fix76Test (Kotlin, test file only, no app sources compiled).   Phase 2 - string parity.
# Controls: FIX76_SRC=/path/to/older/tree FIX76_RES=/path/to/older/tree   (every group must fail).
# Remote (lean copy): bash tools/fix76_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX76_OUT:-$ROOT/build-fix76-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix76 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix76/Fix76Test.kt"
echo "shape source: ${FIX76_SRC:-$ROOT/app/src/main/java}; res: ${FIX76_RES:-$ROOT/app/src/main/res}"
if grep -n -E '^import android\.' "$TEST"; then echo "GATE FAIL: android.* import in the test"; exit 1; fi
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-700m} "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix76Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix76.src="${FIX76_SRC:-$ROOT/app/src/main/java}" -Dfix76.res="${FIX76_RES:-$ROOT/app/src/main/res}" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix76.Fix76TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX76 TESTS rc=$rc"
exit $rc
