#!/usr/bin/env bash
# Consolu 1.2.22 vc69, lane C56-B: fix85 — NIT-C (test phone row 6i: the Files ⋮ "Browse as root" row while reconnecting / after
# the probe; a request made while not OPEN is kept and applied after the reconnect), rev-vc68 NIT-2 (the request expires;
# a probe exec failure while OPEN shows the root-failed text), NIT-3 (precise ignored-close words), scope f (Trim trailing
# spaces: TrimRules + the app wiring; the page side is tools/trim_js_test.mjs + tools/editor_test.py).
#   Phase 1 hub   - the REAL FilesHub (tools/fix81_extract.py of FIX85_HUB_SRC, default the tree's) + the TREE's FilesOpenGen
#                   + test/jvm/fix81/hub/Stubs.kt + test/jvm/fix85/hub/Fix85Hub.kt. Control: the vc68 FilesHub.kt.
#   Phase 2 rules+shape - Fix85Test against FIX85_PURE_DIR (ui/files/FilesOpenGen.kt, ui/edit/TrimRules.kt when present);
#                   shape reads FIX85_SRC (a java root) + FIX85_RES (a res root). Control: the vc68 copies.
# Remote (lean copy): bash tools/fix85_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX85_OUT:-$ROOT/build-fix85-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix85 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX85_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX85_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX85_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX85_RES:-$ROOT/app/src/main/res}"
PURE2=("$PURE/ui/files/FilesOpenGen.kt")
[ -f "$PURE/ui/edit/TrimRules.kt" ] && PURE2+=("$PURE/ui/edit/TrimRules.kt") || echo "note: no ui/edit/TrimRules.kt under $PURE (CONTROL?)"
echo "hub: $HUB_SRC"; echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix85/*.kt "$ROOT"/test/jvm/fix85/hub/*.kt; then
  echo "GATE FAIL: android.* import in fix85's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix85 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$APP/ui/edit/OpenRetry.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix85/hub/Fix85Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix85/Fix85Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (NIT-3 log words, NIT-2 probe exec failure, NIT-C open-sheet row across a reconnect)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix85HubKt || rc=1
echo "== 2 rules + shape (row, pending, probe, word, trim, strings, shape)"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix85.src="$SHAPE_SRC" -Dfix85.res="$SHAPE_RES" -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix85.Fix85TestKt || rc=1
echo "FIX85 TESTS rc=$rc"
exit $rc
