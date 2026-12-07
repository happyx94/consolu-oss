#!/usr/bin/env bash
# Consolu 1.2.21 vc68, lane C55-B: fix84 — BUG-1 (test phone row 6a: a pending editor open given up inside a drop storm and never
# reopened; drops must never count toward the keeps-closing cap; real sftp-server crash loops still go FAILED), rev-vc67
# NIT-4 (seeded storms with the cap able to fire), NIT-A (open text), NIT-B (server chip), rev-vc67 NIT-1/2/3, scope e logs.
#   Phase 1 hub   - the REAL FilesHub connection code (tools/fix81_extract.py of FIX84_HUB_SRC, default the tree's FilesHub.kt)
#                   + the REAL OpenRetry (FIX84_PURE_DIR) + test/jvm/fix81/hub/Stubs.kt + test/jvm/fix84/hub/Fix84Hub.kt.
#                   The hub always gets the TREE's FilesOpenGen (a superset). Control: the vc67 FilesHub.kt + OpenRetry.kt.
#   Phase 2 rules+shape - Fix84Test against FIX84_PURE_DIR (ui/edit/CommentRules.kt, ui/edit/ConfSniff.kt, ui/edit/OpenRetry.kt,
#                   ui/files/FilesOpenGen.kt); shape reads FIX84_SRC (a java root) + FIX84_RES (a res root). Control: the vc67 copies.
# Remote (lean copy): bash tools/fix84_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX84_OUT:-$ROOT/build-fix84-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix84 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
HUB_SRC="${FIX84_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX84_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX84_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX84_RES:-$ROOT/app/src/main/res}"
PURE2=("$PURE/ui/edit/CommentRules.kt" "$PURE/ui/edit/ConfSniff.kt" "$PURE/ui/edit/OpenRetry.kt" "$PURE/ui/files/FilesOpenGen.kt")
echo "hub: $HUB_SRC"; echo "pure: $PURE"; echo "shape: $SHAPE_SRC"
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix84/*.kt "$ROOT"/test/jvm/fix84/hub/*.kt; then
  echo "GATE FAIL: android.* import in fix84's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix84 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
# the hub always uses the TREE's FilesOpenGen (a superset: the vc67 FilesHub calls stale / quietReopenDue / triesAfterClose / quietReopenAllowed)
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$PURE/ui/edit/OpenRetry.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix84/hub/Fix84Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix84/Fix84Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 hub (BUG-1 drop / racy / crash, rev-vc67 NIT-4 seed, scope e log)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$KSTDLIB" com.lulabs.consolu.fix81h.Fix84HubKt || rc=1
echo "== 2 rules + shape (verdict, retry, NIT-B dot, NIT-2 root, NIT-1, keep, strings, shape, corpus)"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix84.src="$SHAPE_SRC" -Dfix84.res="$SHAPE_RES" -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix84.Fix84TestKt || rc=1
echo "FIX84 TESTS rc=$rc"
exit $rc
