#!/usr/bin/env bash
# Consolu 1.2.25 vc72, lane C60-B: fix88 — phone report 1.2.24 + rev-vc71c items: (1) notifications Off ends the process
# → a marker + Android's exit record → a note with Reconnect on the next start (ExitNote) and a ConsoluConn
# "previous exit reason=…" line; (2) refused-shell give-up card names the reason; (3) Edit hidden during the first sudo check;
# (4) reconnect-failed text says "Your changes…" only with changes; (5) the View quick viewer gets the drift banner;
# (6) Go to line ranking (rev-vc71c NIT-1/2/3) on a corpus; (7) trim heredoc false positives (page side: trim_js_test);
# (8) no "Tap to try again" above a Try again button; (9) Read-only drift "Not now", Go to line label mentions line:column;
# (10) notify-throttle summary flushed when a storm ends (quietFlush).
#   Phase 1 card  - the REAL service/SshConnector.kt (FIX88_CONN_SRC, default the tree's) + the app sources it needs +
#                   test/jvm/fix88/card/Fix88Card.kt. Control: the vc71 SshConnector.kt.
#   Phase 2 rules+shape - Fix88Test against FIX88_PURE_DIR (a java package root: service/ExitNote.kt when present,
#                   ui/edit/EditLines.kt, core/edit/ServerDrift.kt + core/sftp/RemoteFs.kt, service/NotifyThrottle.kt,
#                   ui/edit/drafts/DraftStore.kt, and fix87's pure set); shape reads FIX88_SRC (java root) + FIX88_RES (res
#                   root) + FIX88_WEB (editor-src/src); goto corpus FIX88_CORPUS (default test/jvm/fix88/goto_corpus.txt).
#                   Control: the vc71 copies.
# Remote (lean copy): bash tools/fix88_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX88_OUT:-$ROOT/build-fix88-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/c2" "$OUT/j"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix88 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
CONN_SRC="${FIX88_CONN_SRC:-$APP/service/SshConnector.kt}"
PURE="${FIX88_PURE_DIR:-$APP}"
SHAPE_SRC="${FIX88_SRC:-$ROOT/app/src/main/java}"
SHAPE_RES="${FIX88_RES:-$ROOT/app/src/main/res}"
WEB="${FIX88_WEB:-$ROOT/editor-src/src}"
CORPUS="${FIX88_CORPUS:-$ROOT/test/jvm/fix88/goto_corpus.txt}"
PURE2=("$PURE/ui/files/FilesOpenGen.kt" "$PURE/ui/edit/TrimRules.kt" "$PURE/core/edit/ServerDrift.kt" "$PURE/core/sftp/RemoteFs.kt"
  "$PURE/ui/files/model/WsEntryRules.kt" "$PURE/ui/files/model/FsPath.kt" "$PURE/ui/edit/EditLines.kt" "$PURE/service/NotifyThrottle.kt"
  "$PURE/ui/edit/drafts/DraftStore.kt")
[ -f "$PURE/service/ExitNote.kt" ] && PURE2+=("$PURE/service/ExitNote.kt") || echo "note: no service/ExitNote.kt under $PURE (CONTROL?)"
echo "conn: $CONN_SRC"; echo "pure: $PURE (${#PURE2[@]} files)"; echo "shape: $SHAPE_SRC"; echo "res: $SHAPE_RES"; echo "web: $WEB"; echo "corpus: $CORPUS"
for f in "$CONN_SRC" "${PURE2[@]}" "$CORPUS"; do echo "  sha256 $(sha256sum "$f" | cut -c1-16)…  $f"; done
if grep -n -E '^import android\.' "${PURE2[@]}" "$ROOT"/test/jvm/fix88/*.kt "$ROOT"/test/jvm/fix88/card/*.kt; then
  echo "GATE FAIL: android.* import in fix88's pure sources / tests"; exit 1; fi
echo "gate: no android.* import in ${#PURE2[@]} pure sources and the fix88 tests"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
mapfile -t KT1 < <(
  find "$SRC/core/model" "$SRC/core/keys" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/core/ssh/RawChannel.kt" "$CONN_SRC" "$SRC/service/SessionRegistry.kt" "$SRC/ui/kit/OverlayKeys.kt" \
    "$SRC/ui/hosts/HostStatus.kt" "$SRC/ui/common/BatteryHint.kt" "$SRC/ui/connect/PromptQueue.kt" "$SRC/service/PauseDetector.kt" "$SRC/service/BackgroundHold.kt"
  printf '%s\n' "$ROOT/test/jvm/fix88/card/Fix88Card.kt"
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
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE2[@]}" "$ROOT/test/jvm/fix88/Fix88Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 card (a refused shell names itself on the card; ErrorCards.pick unchanged)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c1:$OUT/j:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.service.Fix88CardKt </dev/null || rc=1
echo "== 2 rules + shape (exit, edit, goto, drift, notify, drafts, strings, shape)"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -Dfix88.src="$SHAPE_SRC" -Dfix88.res="$SHAPE_RES" -Dfix88.web="$WEB" -Dfix88.corpus="$CORPUS" \
  -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.fix88.Fix88TestKt </dev/null || rc=1
echo "FIX88 TESTS rc=$rc"
exit $rc
