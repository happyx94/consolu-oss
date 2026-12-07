#!/usr/bin/env bash
# Consolu 1.2.19 vc66, lane C53-B: fix81 — phone F1 (stale SFTP opens after a reconnect storm), rev-vc65b NIT-2 (Recent
# files pruned after a damaged hosts.json), zh-TW parser detail, Reconnect feedback, the blocked-save Go to line, and
# Comment / uncomment lines.
#   Phase 1 hub    - the REAL FilesHub connection code (tools/fix81_extract.py of FIX81_HUB_SRC, default the tree's
#                    FilesHub.kt) against test/jvm/fix81/hub/Stubs.kt; replays the storm.        Control: the vc65 FilesHub.kt.
#   Phase 2 recent - Fix81Recent against FIX81_RECENT_PURE (default the tree's RecentRules.kt).   Control: the vc65 copy.
#   Phase 3 rules+shape - the tree's pure files; shape reads FIX81_SRC / FIX81_RES (default the tree). Control: vc65 copies.
#   Phase 4 comment-js - node tools/comment_js_test.mjs on FIX81_COMMENT_JS (default editor-src/src/comment.js); skipped
#                    with a notice when node is missing (then run it locally).
#   Phase 5 parity.
# Remote (lean copy): bash tools/fix81_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX81_OUT:-$ROOT/build-fix81-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/c3" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix81 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX81_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
RECENT_PURE="${FIX81_RECENT_PURE:-$APP/ui/edit/recent/RecentRules.kt}"
SHAPE_SRC="${FIX81_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX81_RES:-$ROOT/app/src/main/res}"
CHECKJS="${FIX81_CHECKJS:-$ROOT/editor-src/src/check.js}"
COMMENT_JS="${FIX81_COMMENT_JS:-$ROOT/editor-src/src/comment.js}"
PURE3=("$APP/ui/edit/CheckText.kt" "$APP/ui/edit/CommentRules.kt" "$APP/ui/edit/EditorBannerRules.kt" "$APP/ui/edit/ReconnectFeedback.kt"
       "$APP/ui/edit/save/SaveTapRule.kt" "$APP/ui/files/FilesOpenGen.kt")
# 1.2.20 C54-B: CommentRules reads ConfSniff (new in 1.2.20)
[ -f "$APP/ui/edit/ConfSniff.kt" ] && PURE3+=("$APP/ui/edit/ConfSniff.kt")
echo "hub: $HUB_SRC"; echo "recent: $RECENT_PURE"; echo "shape: $SHAPE_SRC / $SHAPE_RES"; echo "check.js: $CHECKJS"; echo "comment.js: $COMMENT_JS"
if grep -n -E '^import android\.' "${PURE3[@]}" "$RECENT_PURE" "$APP/core/edit/RecentFiles.kt" "$APP/ui/files/FilesPrefsRules.kt" "$ROOT"/test/jvm/fix81/*.kt "$ROOT"/test/jvm/fix81/*/*.kt; then
  echo "GATE FAIL: android.* import in fix81's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE3[@]}+3 pure sources and the fix81 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix81/hub/Fix81Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$RECENT_PURE" "$APP/core/edit/RecentFiles.kt" "$APP/ui/files/FilesPrefsRules.kt" "$ROOT/test/jvm/fix81/recent/Fix81Recent.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE3[@]}" "$ROOT/test/jvm/fix81/Fix81Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c3" > "$OUT/kotlinc3.log" 2>&1 || { cat "$OUT/kotlinc3.log"; echo "COMPILE FAILED (phase 3)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (phone F1)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix81HubKt || rc=1
echo "== 2 recent (rev-vc65b NIT-2)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix81r.Fix81RecentKt || rc=1
echo "== 3 rules + shape"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix81.src="$SHAPE_SRC" -Dfix81.res="$SHAPE_RES" -Dfix81.checkjs="$CHECKJS" -cp "$OUT/c3:$KSTDLIB" com.lulabs.consolu.fix81.Fix81TestKt || rc=1
echo "== 4 comment-js"
if command -v node >/dev/null 2>&1; then node "$ROOT/tools/comment_js_test.mjs" "$COMMENT_JS" || rc=1
else echo "comment-js: SKIPPED (no node on $(hostname)) — run it locally: node tools/comment_js_test.mjs"; fi
echo "== 5 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX81 TESTS rc=$rc"
exit $rc
