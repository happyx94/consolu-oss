#!/usr/bin/env bash
# Consolu 1.0 lane kit10: the shared kit's tests.
#   1. KitRulesTest (JVM, no android.*): ui/common/KitRules.kt — P-1 effectiveScale / overrideScale / sane / large + huge
#      thresholds, the A11y join rule (EN ", " / zh 「，」), dialog action stacking, N16, N3 buckets — plus the p10k
#      resources (EN = zh keys, plurals, full-word composition) and source-level checks of the TextSizePrefs contract.
#   2. lint_checks.sh self-test on test/jvm/kit10/lint_fixture (every check family fires, expected counts).
#   3. parity_check.py on the tree (EN = zh-TW).
#   bash tools/kit10_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-kit10-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== kit10 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
FILES=("$SRC/ui/common/KitRules.kt")
TEST="$ROOT/test/jvm/kit10/KitRulesTest.kt"
for f in "${FILES[@]}" "$TEST"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source file + the test have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 KitRulesTest"
"$JAVA_HOME/bin/java" -Xmx256m -Dkit10.res="$ROOT/app/src/main/res" -Dkit10.src="$SRC" -cp "$OUT/classes:$KSTDLIB" \
  com.lulabs.consolu.ui.common.KitRulesTestKt || rc=1
echo "== 2 lint_checks self-test (test/jvm/kit10/lint_fixture)"
L=$(bash "$ROOT/tools/lint_checks.sh" "$ROOT/test/jvm/kit10/lint_fixture" || true)
lp=0; lf=0
want() {  # <check> <expected count>
  local got; got=$(echo "$L" | awk -v k="$1" '$1 == k { print $2; exit }')
  if [ "$got" = "$2" ]; then lp=$((lp + 1)); else lf=$((lf + 1)); echo "FAIL lint $1: got ${got:-none} want $2"; fi
}
want L1 1; want L2 2; want L3 2; want L4 1; want R-assertive 1; want L2-report 1; want L5 2; want H 5; want A 3
if echo "$L" | grep -q "^LINT FAIL (15 gating)$"; then lp=$((lp + 1)); else lf=$((lf + 1)); echo "FAIL lint total: $(echo "$L" | tail -1)"; fi
if echo "$L" | grep -q "setSelection(0) .*\[HIGH\]"; then lp=$((lp + 1)); else lf=$((lf + 1)); echo "FAIL lint: index-0 call in an L1 file not HIGH"; fi
if echo "$L" | grep -q "\[waived\]"; then lp=$((lp + 1)); else lf=$((lf + 1)); echo "FAIL lint: waiver not honoured"; fi
echo "lint self-test: $((lp + lf)) checks, $lp pass, $lf fail"
[ "$lf" = 0 ] || rc=1
echo "== 3 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "KIT10 TESTS rc=$rc"
exit $rc
