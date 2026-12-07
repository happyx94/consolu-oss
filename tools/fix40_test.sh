#!/usr/bin/env bash
# Consolu 1.0 round-2 lane fix40 (coordinator C21): ux-vc39 UX39-1/-2/-3/-5/-6/-7/-8 checks.
#   Fix40Test (JVM, no android.*): the spoken-cl_sep source scan of app/src/main/java (must be 0; fixtures prove it fires:
#   7 bad / 0 good), source shapes of the UX39-1/-2/-3/-5 fixes, and the three zh strings (+ EN twins unchanged).
#   C21 addendum A1: "sec39-3" (Names.visible on link target / owner) and "sec39-2" (tab set bound to its endpoint),
#   compiled with the pure ui/files/model/Names.kt + core/edit/TabSet.kt.
#   bash tools/fix40_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix40-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix40 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix40/Fix40Test.kt"
# A1 (SEC39-3 / SEC39-2): the two pure app files the sec groups call, compiled with the test
PURE=("$ROOT/app/src/main/java/com/lulabs/consolu/ui/files/model/Names.kt" "$ROOT/app/src/main/java/com/lulabs/consolu/core/edit/TabSet.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its 2 pure sources have no android.* import"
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
echo "== 1 Fix40Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix40.src="$ROOT/app/src/main/java" -Dfix40.res="$ROOT/app/src/main/res" \
  -Dfix40.fixture="$ROOT/test/jvm/fix40/fixture" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix40.Fix40TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX40 TESTS rc=$rc"
exit $rc
