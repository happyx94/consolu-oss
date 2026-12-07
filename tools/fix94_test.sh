#!/usr/bin/env bash
# Consolu 1.2.31 vc78, lane C66-B: fix94 — 「Back to Files」 on a tab's error screen goes through leave() (the unsaved-changes
# question when another tab is dirty; rev-vc77 NIT-3), the Trim snack's Undo can't be hit by a tap meant for 「Review & save」
# (EditorSnack: lift + 600 ms guard; test phone 1.2.30 row 3), and the Discard close log prints the post-drop tab count.
#   rules+paths+shape - Fix94Test against FIX94_PURE_DIR (java package root: ui/edit/EditorSnack.kt + TabCloseRules.kt +
#                 DiscardRules.kt, ui/files/model/LeaveGate.kt, ui/common/KitRules.kt (C66-B2: the snack lift clamp));
#                 shape reads FIX94_SRC (java root). Control: the vc77 copies
#                 (an older source tree), which must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix94_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX94_OUT:-$ROOT/build-fix94-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix94 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX94_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX94_SRC:-$ROOT/app/src/main/java}"
PURE2=()
for f in ui/edit/EditorSnack.kt ui/edit/TabCloseRules.kt ui/edit/DiscardRules.kt ui/files/model/LeaveGate.kt ui/common/KitRules.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"
for f in ${PURE2[@]+"${PURE2[@]}"}; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' ${PURE2[@]+"${PURE2[@]}"} "$ROOT"/test/jvm/fix94/*.kt; then
  echo "GATE FAIL: android.* import in fix94's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix94 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} ${PURE2[@]+"${PURE2[@]}"} "$ROOT/test/jvm/fix94/Fix94Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + paths + shape (rules, paths, shape, hygiene)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix94.src="$SHAPE_SRC" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix94.Fix94TestKt </dev/null || rc=1
echo "FIX94 TESTS rc=$rc"
exit $rc
