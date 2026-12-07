#!/usr/bin/env bash
# Consolu 1.2.28 vc75, lane C63-B: fix91 — rev-vc74b NIT-1b (a recreate inside the last-close wait hands the close on),
# scope 4 title floor 14/17, trim.js SHOULD-1R source presence (page side: tools/trim_js_test.mjs).
#   rules+shape - Fix91Test against FIX91_PURE_DIR (java package root: ui/edit/CloseWait.kt, ui/workspace/BarTitleFit.kt);
#                 shape reads FIX91_SRC (java root) + FIX91_TOOLS (tools dir) + FIX91_TRIM (trim.js).
#                 Control: the vc74 copies (an older source tree), which must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix91_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX91_OUT:-$ROOT/build-fix91-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix91 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX91_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX91_SRC:-$ROOT/app/src/main/java}"
TOOLS_DIR="${FIX91_TOOLS:-$ROOT/tools}"
TRIM="${FIX91_TRIM:-$ROOT/editor-src/src/trim.js}"
PURE2=()
for f in ui/edit/CloseWait.kt ui/workspace/BarTitleFit.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"; echo "tools: $TOOLS_DIR"; echo "trim: $TRIM"
for f in "${PURE2[@]}"; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix91/*.kt; then
  echo "GATE FAIL: android.* import in fix91's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix91 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix91/Fix91Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + shape (close, close-shape, title, trim, hygiene)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix91.src="$SHAPE_SRC" -Dfix91.tools="$TOOLS_DIR" -Dfix91.trim="$TRIM" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix91.Fix91TestKt </dev/null || rc=1
echo "FIX91 TESTS rc=$rc"
exit $rc
