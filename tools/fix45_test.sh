#!/usr/bin/env bash
# Consolu 1.0 round-7 lane fix45 (coordinator C22): dev-emu-vc42 fixes (N-3 header stacking, header audit, N-4 search field,
# N-5 duplicate check, N-1 segmented height) for vc43.
#   Fix45Test (JVM, no android.*): HeaderRules (+ FitRules), core/model (QuickConnect flip count; Host / Route / KnownHost
#   duplicate check), the code shapes of every call site. Compiled with those pure sources only.
#   bash tools/fix45_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix45-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix45 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix45/Fix45Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/kit/HeaderRules.kt" "$APP/ui/kit/FitRules.kt")
for f in "$APP"/core/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$APP/ui/kit/HeaderRules.kt" "$APP/ui/kit/FitRules.kt"; then echo "GATE FAIL: android reference in a pure ui/kit source"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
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
echo "== 1 Fix45Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix45.src="$ROOT/app/src/main/java" -Dfix45.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix45.Fix45TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX45 TESTS rc=$rc"
exit $rc
