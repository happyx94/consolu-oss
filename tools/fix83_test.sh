#!/usr/bin/env bash
# Consolu 1.2.20 vc67, lane C54-B: fix83 — rev-vc66c NIT-1/NIT-2 (Comment token: dpkg/rpm leftovers, site-name tails,
# nearest php folder, Asterisk names, content sniffing — every rev-vc66c §1 case pinned), rev-vc66b NIT-2 (FilesHub quiet
# re-open back-off cap), rev-vc66 NIT-2 (superseded root open), rev-vc66 NIT-5 (Review's blocked Save), scope f (zh-TW
# for js-yaml's templated reasons, pinned against the shipped bundle), scope g (failed-reconnect reason kept).
#   Phase 1 hub   - the REAL FilesHub connection code (tools/fix81_extract.py of FIX83_HUB_SRC, default the tree's FilesHub.kt)
#                   + test/jvm/fix81/hub/Stubs.kt + test/jvm/fix83/hub/Fix83Hub.kt.     Control: the vc66 FilesHub.kt.
#   Phase 2 rules+shape - Fix83Test against FIX83_PURE_DIR (a com/lulabs/consolu root holding ui/edit/CommentRules.kt,
#                   [ui/edit/ConfSniff.kt], ui/edit/CheckText.kt, ui/files/FilesOpenGen.kt, ui/edit/save/SaveTapRule.kt;
#                   default the tree); shape reads FIX83_SRC (a java root) + FIX83_RES (a res root). Control: the vc66 copies.
# Remote (lean copy): bash tools/fix83_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX83_OUT:-$ROOT/build-fix83-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix83 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX83_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX83_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX83_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX83_RES:-$ROOT/app/src/main/res}"
BUNDLE="${FIX83_BUNDLE:-$ROOT/app/src/main/assets/editor/editor.html}"
PURE2=("$PURE/ui/edit/CommentRules.kt" "$PURE/ui/edit/CheckText.kt" "$PURE/ui/files/FilesOpenGen.kt" "$PURE/ui/edit/save/SaveTapRule.kt")
# 1.2.20 C54-B: CommentRules reads ConfSniff (new in 1.2.20) — added when the pure dir has it (the vc66 CONTROL copies don't)
[ -f "$PURE/ui/edit/ConfSniff.kt" ] && PURE2+=("$PURE/ui/edit/ConfSniff.kt")
echo "hub: $HUB_SRC"; echo "pure: $PURE"; echo "shape: $SHAPE_SRC"; echo "bundle: $BUNDLE"
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix83/*.kt "$ROOT"/test/jvm/fix83/hub/*.kt; then
  echo "GATE FAIL: android.* import in fix83's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix83 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
# the hub always uses the TREE's FilesOpenGen (a superset: the vc66 FilesHub only calls stale() / quietReopenDue())
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix83/hub/Fix83Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix83/Fix83Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (rev-vc66b NIT-2 cap, rev-vc66 NIT-2 root, scope g)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix83HubKt || rc=1
echo "== 2 rules + shape (rev-vc66c NIT-1/2, scope f, NIT-5, opengen, shape)"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix83.src="$SHAPE_SRC" -Dfix83.res="$SHAPE_RES" -Dfix83.bundle="$BUNDLE" -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix83.Fix83TestKt || rc=1
echo "FIX83 TESTS rc=$rc"
exit $rc
