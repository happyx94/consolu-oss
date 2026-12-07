#!/usr/bin/env bash
# Consolu 1.2.34 vc81, lane C69-B: fix97 — rev-vc80 NIT-1 (a drop before the CONNECTED update uses the connection's own up
# time), NIT-2 (fix96 windows + drop ages on an injectable monotonic clock; Android SystemClock.elapsedRealtime), NIT-6
# (offline during the 300 ms wait; a network callback during it) and d04 tracing (epoch on drop / remote-close lines, a later
# end of an old connection logged as "end ignored (stale) epoch=N"). Copy of tools/fix96_test.sh (C68-B), same layout.
#   reg   - the REAL SessionRegistry (FIX97_REG_SRC, default the tree's) + the core suite's sources and fakes (test/jvm/core,
#           not it/) + test/jvm/fix97/reg/Fix97Reg.kt (split, window, offwait, netwait, d04, shape).
#           Control: the vc80 sources (FIX97_REG_SRC=<ctl>/java/com/lulabs/consolu/service/SessionRegistry.kt,
#           FIX97_MGR=<ctl>/…/SessionManager.kt, FIX97_CORE_TEST=<ctl>/test/core): must fail exactly the [new] rows.
# Remote (lean copy): bash tools/fix97_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX97_OUT:-$ROOT/build-fix97-test}"
rm -rf "$OUT"; mkdir -p "$OUT/c1" "$OUT/j"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix97 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
REG_SRC="${FIX97_REG_SRC:-$APP/service/SessionRegistry.kt}"
MGR_SRC="${FIX97_MGR:-$APP/service/SessionManager.kt}"
echo "reg: $REG_SRC"; echo "  sha256 $(sha256sum "$REG_SRC" | cut -c1-16)…"
echo "mgr: $MGR_SRC"; echo "  sha256 $(sha256sum "$MGR_SRC" | cut -c1-16)…"
if grep -n -E '^import android\.' "$ROOT"/test/jvm/fix97/reg/*.kt; then echo "GATE FAIL: android.* import in the fix97 tests"; exit 1; fi
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
mapfile -t KT1 < <(
  find "$SRC/core/model" "$SRC/core/keys" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/core/ssh/RawChannel.kt" "$SRC/service/SshConnector.kt" "$REG_SRC" "$SRC/ui/kit/OverlayKeys.kt" \
    "$SRC/ui/hosts/HostStatus.kt" "$SRC/ui/common/BatteryHint.kt" "$SRC/ui/connect/PromptQueue.kt" "$SRC/service/PauseDetector.kt" "$SRC/service/BackgroundHold.kt"
  find "${FIX97_CORE_TEST:-$ROOT/test/jvm/core}" -name '*.kt' -not -path '*/it/*'
  printf '%s\n' "$ROOT/test/jvm/fix97/reg/Fix97Reg.kt"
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
echo "== reg (split, window, offwait, netwait, d04, shape)"
timeout 900 "$JAVA_HOME/bin/java" -Xmx384m -Dfix97.reg="$REG_SRC" -Dfix97.mgr="$MGR_SRC" -Dfix97.ed="${FIX97_ED:-$APP/ui/edit/EditorActivity.kt}" -cp "$OUT/c1:$OUT/j:$JARS:$CP_TEST:$KSTDLIB" \
  com.lulabs.consolu.service.Fix97RegKt </dev/null || rc=1
echo "FIX97 TESTS rc=$rc"
exit $rc
