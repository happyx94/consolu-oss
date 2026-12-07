#!/usr/bin/env bash
# Consolu 1.2.30 vc77, lane C65-B: fix93 — the test phone 1.2.29 "system Back on a clean editor drops the tab set" (the BackHandle
# is off while clean, so Android's own finish() skipped rememberTabsForBack; onStop skipped because isFinishing).
#   rules+paths+shape - Fix93Test against FIX93_PURE_DIR (java package root: ui/edit/TabCloseRules.kt + DiscardRules.kt);
#                 shape reads FIX93_SRC (java root). Control: the vc76 copies (an older source tree),
#                 which must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix93_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX93_OUT:-$ROOT/build-fix93-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix93 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX93_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX93_SRC:-$ROOT/app/src/main/java}"
PURE2=()
for f in ui/edit/TabCloseRules.kt ui/edit/DiscardRules.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"
for f in ${PURE2[@]+"${PURE2[@]}"}; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' ${PURE2[@]+"${PURE2[@]}"} "$ROOT"/test/jvm/fix93/*.kt; then
  echo "GATE FAIL: android.* import in fix93's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix93 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} ${PURE2[@]+"${PURE2[@]}"} "$ROOT/test/jvm/fix93/Fix93Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + paths + shape (rules, paths, shape, hygiene)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix93.src="$SHAPE_SRC" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix93.Fix93TestKt </dev/null || rc=1
echo "FIX93 TESTS rc=$rc"
exit $rc
