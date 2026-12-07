#!/usr/bin/env bash
# Consolu 1.2.16 lane fix74 (C49-B): the Replace all Undo takes down only its own snackbar (rev-vc62 NIT-1 / rev-vc62b
# NIT-4), plus failing controls for the 4 pure Undo-staleness checks (rev-vc62b NIT-5).
#   Phase 1 - Fix74Test (Kotlin, no android.*): ui/edit/EditorBack.kt + code shapes by path.   Phase 2 - string parity.
# Controls: FIX74_SRC=/path/to/older/tree (shape must fail);
#   FIX74_BACK=<mutant EditorBack.kt> (an older source tree hide / stale pins must fail per mutant).
# Remote (lean copy): bash tools/fix74_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX74_OUT:-$ROOT/build-fix74-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix74 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix74/Fix74Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("${FIX74_BACK:-$APP/ui/edit/EditorBack.kt}")
echo "EditorBack source: ${PURE[0]}; shape source: ${FIX74_SRC:-$ROOT/app/src/main/java}"
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" ; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure source has no android.* import"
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
exec 7>&-
rc=0
echo "== 1 Fix74Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix74.src="${FIX74_SRC:-$ROOT/app/src/main/java}" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix74.Fix74TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX74 TESTS rc=$rc"
exit $rc
