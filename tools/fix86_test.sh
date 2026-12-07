#!/usr/bin/env bash
# Consolu 1.2.23 vc70, lane C57-B: fix86 — phone report 1.2.22 findings (a) the queued snack never seen, (b) a hung
# sudo probe read as "needs passwordless sudo", (c) Trim's count vs Review's grouping; rev-vc69 NIT-1 (double root entry /
# leaked root channel), NIT-2 timing edges (after onStop, deep-sleep expiry, a probe exec failure caused by a drop), NIT-3
# (Trim: .diff/.patch, YAML block scalars, shell heredocs, `\ `, continuation words), NIT-4 (needle list), scope i (Delete
# lines). 1.2.23 C57-B2: + hub groups closed (rev-vc70 NIT-1: a closed channel with no exit code settles like a failure)
# and edsudo (rev-vc70 SHOULD-1: the editor reads a hang / timeout / signal as no answer; the TREE's EditLines.kt is
# compiled into phase 1), + rules/shape group edsudo. The page side is tools/trim_js_test.mjs + tools/dellines_js_test.mjs + tools/editor_test.py (trim86, dellines).
#   Phase 1 hub   - the REAL FilesHub (tools/fix81_extract.py of FIX86_HUB_SRC, default the tree's) + the TREE's FilesOpenGen
#                   + test/jvm/fix81/hub/Stubs.kt + test/jvm/fix86/hub/Fix86Hub.kt. Control: the vc69 FilesHub.kt.
#   Phase 2 rules+shape - Fix86Test against FIX86_PURE_DIR (ui/files/FilesOpenGen.kt, ui/edit/TrimRules.kt, ui/edit/EditLines.kt
#                   when present); shape reads FIX86_SRC (a java root) + FIX86_RES (a res root) + FIX86_WEB (editor-src/src).
#                   Control: the vc69 copies (build-c57b-ctl in the lean copy).
# Remote (lean copy): bash tools/fix86_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX86_OUT:-$ROOT/build-fix86-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix86 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX86_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX86_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX86_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX86_RES:-$ROOT/app/src/main/res}"
WEB="${FIX86_WEB:-$ROOT/editor-src/src}"
PURE2=("$PURE/ui/files/FilesOpenGen.kt")
[ -f "$PURE/ui/edit/TrimRules.kt" ] && PURE2+=("$PURE/ui/edit/TrimRules.kt") || echo "note: no ui/edit/TrimRules.kt under $PURE"
[ -f "$PURE/ui/edit/EditLines.kt" ] && PURE2+=("$PURE/ui/edit/EditLines.kt") || echo "note: no ui/edit/EditLines.kt under $PURE (CONTROL?)"
echo "hub: $HUB_SRC"; echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"; echo "web: $WEB"
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix86/*.kt "$ROOT"/test/jvm/fix86/hub/*.kt; then
  echo "GATE FAIL: android.* import in fix86's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix86 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$APP/ui/edit/OpenRetry.kt" "$APP/ui/edit/EditLines.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix86/hub/Fix86Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix86/Fix86Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (hang = no answer, dedupe probe + root open, settle, closed, edsudo)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix86HubKt || rc=1
echo "== 2 rules + shape (probe, guard, timing, queued, trim, lines, strings, shape)"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix86.src="$SHAPE_SRC" -Dfix86.res="$SHAPE_RES" -Dfix86.web="$WEB" -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix86.Fix86TestKt || rc=1
echo "FIX86 TESTS rc=$rc"
exit $rc
