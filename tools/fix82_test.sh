#!/usr/bin/env bash
# Consolu 1.2.19 vc66, lane C53-B2: fix82 — rev-vc66 SHOULD-1 (Comment token for php-fpm / PHP INI files), NIT-1 (the
# quiet re-open's delayed openFs carries the open generation), NIT-3 (zh-TW for js-yaml "expected ':' after a mapping
# key", pinned against the shipped bundle), NIT-4 (nginx sites-available / sites-enabled files without an extension).
#   Phase 1 hub   - the REAL FilesHub connection code (tools/fix81_extract.py of FIX82_HUB_SRC, default the tree's FilesHub.kt)
#                   + test/jvm/fix81/hub/Stubs.kt + test/jvm/fix82/hub/Fix82Hub.kt.     Control: the pre-B2 vc66 FilesHub.kt.
#   Phase 2 rules+shape - Fix82Test against FIX82_PURE_DIR (a com/lulabs/consolu root holding ui/edit/CommentRules.kt,
#                   ui/edit/CheckText.kt, ui/files/FilesOpenGen.kt; default the tree); shape reads FIX82_SRC (a java root).
#                   Control: the pre-B2 vc66 copies.
# Remote (lean copy): bash tools/fix82_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX82_OUT:-$ROOT/build-fix82-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix82 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX82_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX82_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX82_SRC:-$ROOT/app/src/main/java}"
BUNDLE="${FIX82_BUNDLE:-$ROOT/app/src/main/assets/editor/editor.html}"
PURE2=("$PURE/ui/edit/CommentRules.kt" "$PURE/ui/edit/CheckText.kt" "$PURE/ui/files/FilesOpenGen.kt")
# 1.2.20 C54-B: CommentRules reads ConfSniff (new in 1.2.20) — added when the pure dir has it (the vc66 CONTROL copies don't)
[ -f "$PURE/ui/edit/ConfSniff.kt" ] && PURE2+=("$PURE/ui/edit/ConfSniff.kt")
echo "hub: $HUB_SRC"; echo "pure: $PURE"; echo "shape: $SHAPE_SRC"; echo "bundle: $BUNDLE"
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix82/*.kt "$ROOT"/test/jvm/fix82/hub/*.kt; then
  echo "GATE FAIL: android.* import in fix82's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix82 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
# the hub always uses the TREE's FilesOpenGen (a superset: the pre-B2 FilesHub only calls stale())
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix82/hub/Fix82Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix82/Fix82Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (rev-vc66 NIT-1)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix82HubKt || rc=1
echo "== 2 rules + shape (SHOULD-1, NIT-3, NIT-4, NIT-1 rule)"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix82.src="$SHAPE_SRC" -Dfix82.bundle="$BUNDLE" -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix82.Fix82TestKt || rc=1
echo "FIX82 TESTS rc=$rc"
exit $rc
