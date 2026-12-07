#!/usr/bin/env bash
# Consolu 1.2.27 vc74, lane C62-B: fix90 — Disconnect polish (1a last session closes the whole workspace; 1b/1c one
# unsaved-names formatter, no 「· ….」; 1d title shrink + middle cut), draft hygiene (2: a Discard drops the discarded tabs
# from the kept tab set), trim.js root fix presence (3; page side: tools/trim_js_test.mjs), ConsoluEditor tag (4).
#   rules+shape - Fix90Test against FIX90_PURE_DIR (a java package root: ui/workspace/DisconnectRules.kt and — when present —
#                 ui/edit/UnsavedNames.kt, ui/edit/DiscardRules.kt, ui/workspace/BarTitleFit.kt, ui/files/model/Names.kt);
#                 shape reads FIX90_SRC (java root) + FIX90_RES (res root) + FIX90_TOOLS (tools dir) + FIX90_TRIM (trim.js).
#                 Control: the vc73 copies (an older source tree), which must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix90_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX90_OUT:-$ROOT/build-fix90-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix90 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX90_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX90_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX90_RES:-$ROOT/app/src/main/res}"
TOOLS_DIR="${FIX90_TOOLS:-$ROOT/tools}"
TRIM="${FIX90_TRIM:-$ROOT/editor-src/src/trim.js}"
PURE2=("$PURE/ui/workspace/DisconnectRules.kt")
for f in ui/edit/UnsavedNames.kt ui/edit/DiscardRules.kt ui/workspace/BarTitleFit.kt ui/files/model/Names.kt ui/edit/CloseWait.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE (CONTROL?)"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"; echo "res: $SHAPE_RES"; echo "tools: $TOOLS_DIR"; echo "trim: $TRIM"
for f in "${PURE2[@]}"; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix90/*.kt; then
  echo "GATE FAIL: android.* import in fix90's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix90 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix90/Fix90Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + shape (close, names, discard, title, shape)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix90.src="$SHAPE_SRC" -Dfix90.res="$SHAPE_RES" -Dfix90.tools="$TOOLS_DIR" -Dfix90.trim="$TRIM" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix90.Fix90TestKt </dev/null || rc=1
echo "FIX90 TESTS rc=$rc"
exit $rc
