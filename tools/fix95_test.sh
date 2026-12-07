#!/usr/bin/env bash
# Consolu 1.2.32 vc79, lane C67-B: fix95 — Files pull-to-refresh (test phone 1.2.25 「listing doesn't refresh on pull-down until
# the folder is re-entered」): the empty-folder / no-match / error card gets its own pull, a reload that starts no listing
# stops the spinner, and the gesture rules move to the pure ui/files/PullRules.
#   rules+sim+shape - Fix95Test against FIX95_PURE_DIR (java package root: ui/files/PullRules.kt); shape reads FIX95_SRC
#                 (java root). Control: the vc78 copies (an older source tree), which must fail
#                 exactly the [new] rows.
# Remote (lean copy): bash tools/fix95_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX95_OUT:-$ROOT/build-fix95-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix95 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX95_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX95_SRC:-$ROOT/app/src/main/java}"
PURE2=()
for f in ui/files/PullRules.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"
for f in ${PURE2[@]+"${PURE2[@]}"}; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' ${PURE2[@]+"${PURE2[@]}"} "$ROOT"/test/jvm/fix95/*.kt; then
  echo "GATE FAIL: android.* import in fix95's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix95 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} ${PURE2[@]+"${PURE2[@]}"} "$ROOT/test/jvm/fix95/Fix95Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + sim + shape (rules, sim, shape, hygiene)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix95.src="$SHAPE_SRC" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix95.Fix95TestKt </dev/null || rc=1
echo "FIX95 TESTS rc=$rc"
exit $rc
