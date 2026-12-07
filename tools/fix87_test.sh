#!/usr/bin/env bash
# Consolu 1.2.24 vc71, lane C59-B: fix87 — phone report 1.2.23 items: (1) a refused shell channel (PROTOCOL
# channel_failed) during a reconnect ended the Files session for good → bounded retries; (2) Edit visible during the sudo
# re-check; (3) zh ended card without the reason; (4) Read-only never showed changed-on-server; (5) notification update
# storm ("Shedding notify … rate limit"); (6) shade entry only after Consolu came back; (7) expired queued root snack;
# (8) no-sudo open after Try again; carried rev-vc70b: (9a) follow-log tri-state, (9b) Trim edges (page side: trim_js_test),
# (9c) root re-ask cap, (9d) the 400 ms settle race, (9g) Go to line takes line:column / a pasted error place.
#   Phase 1 reg   - the REAL SessionRegistry (FIX87_REG_SRC, default the tree's) + the core suite's sources and fakes
#                   (test/jvm/core, not it/) + test/jvm/fix87/reg/Fix87Reg.kt. Control: the vc70 SessionRegistry.kt.
#   Phase 2 hub   - the REAL FilesHub (tools/fix81_extract.py of FIX87_HUB_SRC) + the TREE's FilesOpenGen + EditLines +
#                   test/jvm/fix81/hub/Stubs.kt + test/jvm/fix87/hub/Fix87Hub.kt. Control: the vc70 FilesHub.kt.
#   Phase 3 rules+shape - Fix87Test against FIX87_PURE_DIR (a java package root: ui/files/FilesOpenGen.kt, ui/edit/TrimRules.kt,
#                   ui/edit/EditLines.kt, core/edit/ServerDrift.kt + core/sftp/RemoteFs.kt, ui/files/model/WsEntryRules.kt +
#                   FsPath.kt, service/NotifyThrottle.kt when present); shape reads FIX87_SRC (java root) + FIX87_RES (res
#                   root) + FIX87_WEB (editor-src/src). Control: the vc70 copies.
# Remote (lean copy): bash tools/fix87_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX87_OUT:-$ROOT/build-fix87-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/c3" "$OUT/j" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix87 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
REG_SRC="${FIX87_REG_SRC:-$APP/service/SessionRegistry.kt}"
HUB_SRC="${FIX87_HUB_SRC:-$APP/ui/files/FilesHub.kt}"
PURE="${FIX87_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX87_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX87_RES:-$ROOT/app/src/main/res}"
WEB="${FIX87_WEB:-$ROOT/editor-src/src}"
PURE3=("$PURE/ui/files/FilesOpenGen.kt" "$PURE/ui/edit/TrimRules.kt" "$PURE/core/edit/ServerDrift.kt" "$PURE/core/sftp/RemoteFs.kt"
  "$PURE/ui/files/model/WsEntryRules.kt" "$PURE/ui/files/model/FsPath.kt")
[ -f "$PURE/ui/edit/EditLines.kt" ] && PURE3+=("$PURE/ui/edit/EditLines.kt") || echo "note: no ui/edit/EditLines.kt under $PURE"
[ -f "$PURE/service/NotifyThrottle.kt" ] && PURE3+=("$PURE/service/NotifyThrottle.kt") || echo "note: no service/NotifyThrottle.kt under $PURE (CONTROL?)"
echo "reg: $REG_SRC"; echo "hub: $HUB_SRC"; echo "pure: $PURE (${#PURE3[@]} files)"; echo "shape: $SHAPE_SRC"; echo "res: $SHAPE_RES"; echo "web: $WEB"
for f in "$REG_SRC" "$HUB_SRC" "${PURE3[@]}"; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' "${PURE3[@]}" "$ROOT"/test/jvm/fix87/*.kt "$ROOT"/test/jvm/fix87/hub/*.kt "$ROOT"/test/jvm/fix87/reg/*.kt; then
  echo "GATE FAIL: android.* import in fix87's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE3[@]} pure sources and the fix87 tests"
python3 "$ROOT/tools/fix81_extract.py" "$HUB_SRC" "$OUT/gen/FilesHubX.kt"
sed 's/^package com.lulabs.consolu.ui.files$/package com.lulabs.consolu.fix81h/' "$APP/ui/files/FilesOpenGen.kt" > "$OUT/gen/FilesOpenGenX.kt"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
mapfile -t KT1 < <(
  find "$SRC/core/model" "$SRC/core/keys" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/core/ssh/RawChannel.kt" "$SRC/service/SshConnector.kt" "$REG_SRC" "$SRC/ui/kit/OverlayKeys.kt" \
    "$SRC/ui/hosts/HostStatus.kt" "$SRC/ui/common/BatteryHint.kt" "$SRC/ui/connect/PromptQueue.kt" "$SRC/service/PauseDetector.kt" "$SRC/service/BackgroundHold.kt"
  find "$ROOT/test/jvm/core" -name '*.kt' -not -path '*/it/*'
  printf '%s\n' "$ROOT/test/jvm/fix87/reg/Fix87Reg.kt"
)
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/j" "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
echo "kotlinc phase 1: ${#KT1[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT1[@]}" -classpath "$OUT/j:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" \
  > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "$OUT/gen/FilesHubX.kt" "$OUT/gen/FilesOpenGenX.kt" "$APP/ui/edit/OpenRetry.kt" "$APP/ui/edit/EditLines.kt" "$ROOT/test/jvm/fix81/hub/Stubs.kt" "$ROOT/test/jvm/fix87/hub/Fix87Hub.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE3[@]}" "$ROOT/test/jvm/fix87/Fix87Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c3" > "$OUT/kotlinc3.log" 2>&1 || { cat "$OUT/kotlinc3.log"; echo "COMPILE FAILED (phase 3)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 reg (refused shell during a reconnect: retry, give-up, reset, storm, other, rule)"
timeout 600 "$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/c1:$OUT/j:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.service.Fix87RegKt </dev/null || rc=1
echo "== 2 hub (settle race)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix81h.Fix87HubKt </dev/null || rc=1
echo "== 3 rules + shape (edit, goto, drift, notify, files, trim, strings, shape)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix87.src="$SHAPE_SRC" -Dfix87.res="$SHAPE_RES" -Dfix87.web="$WEB" -cp "$OUT/c3:$KSTDLIB" com.lulabs.consolu.fix87.Fix87TestKt </dev/null || rc=1
echo "FIX87 TESTS rc=$rc"
exit $rc
