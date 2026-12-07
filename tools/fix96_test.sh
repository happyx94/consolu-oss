#!/usr/bin/env bash
# Consolu 1.2.33 vc80, lane C68-B: fix96 — the first reconnect after a drop waits FIRST_DROP_MS (300 ms) instead of
# BACKOFF_MS[0] (1 s) when it is a FIRST drop (connection up >= 10 s, no drop in the 60 s before); the ladder from attempt 2,
# the 12-attempt give-up, offline waits and storms are unchanged (SHIP_REPORT_1.2.32 backlog "Reconnect taking up to 3.3 s").
#   reg   - the REAL SessionRegistry (FIX96_REG_SRC, default the tree's) + the core suite's sources and fakes (test/jvm/core,
#           not it/) + test/jvm/fix96/reg/Fix96Reg.kt (rule, first, young, redrop, ladder, retry, offline, storm, shape).
#           Control: the vc79 SessionRegistry.kt (FIX96_REG_SRC=<ctl>/java/com/lulabs/consolu/service/SessionRegistry.kt):
#           must fail exactly the [new] rows. FIX96_CORE_TEST = the core fakes' dir (the CONTROL passes vc79's test/jvm/core,
#           whose SessionRegistryTest.kt compiles against the vc79 registry).
# Remote (lean copy): bash tools/fix96_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX96_OUT:-$ROOT/build-fix96-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/j"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix96 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
REG_SRC="${FIX96_REG_SRC:-$APP/service/SessionRegistry.kt}"
echo "reg: $REG_SRC"; echo "  sha256 $(sha256sum "$REG_SRC" | cut -c1-16)…"
if grep -n -E '^import android\.' "$ROOT"/test/jvm/fix96/reg/*.kt; then echo "GATE FAIL: android.* import in the fix96 tests"; exit 1; fi
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
mapfile -t KT1 < <(
  find "$SRC/core/model" "$SRC/core/keys" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/core/ssh/RawChannel.kt" "$SRC/service/SshConnector.kt" "$REG_SRC" "$SRC/ui/kit/OverlayKeys.kt" \
    "$SRC/ui/hosts/HostStatus.kt" "$SRC/ui/common/BatteryHint.kt" "$SRC/ui/connect/PromptQueue.kt" "$SRC/service/PauseDetector.kt" "$SRC/service/BackgroundHold.kt"
  find "${FIX96_CORE_TEST:-$ROOT/test/jvm/core}" -name '*.kt' -not -path '*/it/*'
  printf '%s\n' "$ROOT/test/jvm/fix96/reg/Fix96Reg.kt"
)
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/j" "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
echo "kotlinc: ${#KT1[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT1[@]}" -classpath "$OUT/j:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/c1" \
  > "$OUT/kotlinc1.log" 2>&1 || { cat "$OUT/kotlinc1.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== reg (rule, first, young, redrop, ladder, retry, offline, storm, shape)"
timeout 900 "$JAVA_HOME/bin/java" -Xmx384m -Dfix96.reg="$REG_SRC" -cp "$OUT/c1:$OUT/j:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.service.Fix96RegKt </dev/null || rc=1
echo "FIX96 TESTS reg rc=$rc"
# goto (C68-B scope 3): EditLines (pure Kotlin) + test/jvm/fix96/goto/Fix96Goto.kt, [keep] rows (pass on vc79 too)
mkdir -p "$OUT/c2"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "$SRC/ui/edit/EditLines.kt" "$ROOT/test/jvm/fix96/goto/Fix96Goto.kt" -jvm-target 1.8 -no-reflect -nowarn \
  -d "$OUT/c2" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (goto)"; exit 1; }
echo "== goto"
timeout 300 "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/c2:$KSTDLIB" com.lulabs.consolu.ui.edit.Fix96GotoKt </dev/null || rc=1
echo "FIX96 TESTS rc=$rc"
exit $rc
