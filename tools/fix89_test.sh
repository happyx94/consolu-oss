#!/usr/bin/env bash
# Consolu 1.2.26 vc73, lane C61-B: fix89 — the owner's one-tap Disconnect ask (item 1), phone report 1.2.25 BUG-A (notification
# revoke recorded as REASON_OTHER) + BUG-B (raw host id on the restored editor card; card stays after Reconnect),
# rev-vc72b NIT-2/NIT-3 (ExitNote record pick + marker cap; since across a short empty gap), item 5 (Undo of a restored
# draft), carried string removals. (NIT-1 is page side: tools/trim_js_test.mjs.)
#   rules+shape - Fix89Test against FIX89_PURE_DIR (a java package root: service/ExitNote.kt, ui/edit/drafts/DraftFlow.kt +
#                 DraftStore.kt, and — when present — ui/workspace/DisconnectRules.kt, ui/edit/HostLabels.kt); shape reads
#                 FIX89_SRC (java root) + FIX89_RES (res root) + FIX89_TOOLS (tools dir: ui_contrast.py, fix89_barfit.py).
#                 Control: the vc72 copies (an older source tree), which must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix89_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX89_OUT:-$ROOT/build-fix89-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c2"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix89 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE="${FIX89_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX89_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX89_RES:-$ROOT/app/src/main/res}"
TOOLS_DIR="${FIX89_TOOLS:-$ROOT/tools}"
PURE2=("$PURE/service/ExitNote.kt" "$PURE/ui/edit/drafts/DraftFlow.kt" "$PURE/ui/edit/drafts/DraftStore.kt")
for f in ui/workspace/DisconnectRules.kt ui/edit/HostLabels.kt ui/edit/UnsavedNames.kt ui/files/model/Names.kt; do
  [ -f "$PURE/$f" ] && PURE2+=("$PURE/$f") || echo "note: no $f under $PURE (CONTROL?)"
done
echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"; echo "res: $SHAPE_RES"; echo "tools: $TOOLS_DIR"
for f in "${PURE2[@]}"; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix89/*.kt; then
  echo "GATE FAIL: android.* import in fix89's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix89 test"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix89/Fix89Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== rules + shape (disconnect, exit, label, drafts, strings, shape)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix89.src="$SHAPE_SRC" -Dfix89.res="$SHAPE_RES" -Dfix89.tools="$TOOLS_DIR" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix89.Fix89TestKt </dev/null || rc=1
echo "FIX89 TESTS rc=$rc"
exit $rc
