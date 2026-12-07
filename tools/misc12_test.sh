#!/usr/bin/env bash
# Consolu 1.2 lane misc12 (coordinator C31): the 1.2 LATER items + private-network connection hints (→ 1.2.0 vc47).
#   Phase 1 — Misc12Test (JVM, no android.*): core/net/PrivateNetHint (classify / failureOf / hint), SessionCardRules
#     (O-1 oldSettingsHintFor), Files counts (UX10-15: ui/files/model + core/sftp RemoteFs + SftpPaths), the code shapes
#     of the Fmt render hook / flake fix / Step-0 closed items, and the fx53 strings (EN + zh-TW).
#   Phase 2 — Misc12RegistryTest (JUnit, real SessionRegistry; tools/core_test.sh's source list + test/jvm/core fakes):
#     the guard + the race behind the core_test flake, then the FIXED SessionRegistryTest
#     .fix12ResumeProbesNeverReconnectAHealthySession re-run MISC12_REPS times (default 20) under MISC12_STRESS CPU
#     spinners (default 2).
#   Phase 3 — string parity.
#   bash tools/misc12_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-misc12-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/rclasses" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== misc12 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/misc12/Misc12Test.kt"
RTEST="$ROOT/test/jvm/misc12/registry/Misc12RegistryTest.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/core/net/PrivateNetHint.kt" "$APP/ui/sessions/SessionCardRules.kt" "$APP/core/sftp/RemoteFs.kt" "$APP/core/sftp/SftpPaths.kt")
for f in "$APP"/core/model/*.kt "$APP"/ui/files/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "$RTEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in a test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$APP/core/net/PrivateNetHint.kt" "$APP/ui/sessions/SessionCardRules.kt"; then
  echo "GATE FAIL: android reference in a pure source"; exit 1
fi
echo "gate: the tests and their ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
# Phase 2 sources = tools/core_test.sh's list (kept in step by hand; see that script) + test/jvm/core (non-it) + the misc12 test.
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" "$APP/term/TerminalTransport.java" "$APP/term/TerminalExit.java"
mapfile -t KT < <(
  find "$APP/core/model" "$APP/core/keys" -name '*.kt'
  printf '%s\n' "$APP/data/StoreBase.kt" "$APP/data/Vault.kt" "$APP/data/Stores.kt" \
    "$APP/core/ssh/RawChannel.kt" "$APP/service/SshConnector.kt" "$APP/service/SessionRegistry.kt" "$APP/ui/kit/OverlayKeys.kt" \
    "$APP/ui/hosts/HostStatus.kt" "$APP/ui/common/BatteryHint.kt" "$APP/ui/connect/PromptQueue.kt" "$APP/service/PauseDetector.kt" "$APP/service/BackgroundHold.kt"
  find "$ROOT/test/jvm/core" -name '*.kt' -not -path '*/it/*'
  echo "$RTEST"
)
echo "kotlinc phase 2: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$OUT/jclasses:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/rclasses" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile phase 2: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Misc12Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dmisc12.src="$ROOT/app/src/main/java" -Dmisc12.res="$ROOT/app/src/main/res" -Dmisc12.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.misc12.Misc12TestKt || rc=1
echo "== 2 Misc12RegistryTest + flake reps"
"$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/rclasses:$OUT/jclasses:$JARS:$CP_TEST:$KSTDLIB" \
  com.lulabs.consolu.service.Misc12RegistryMain "${MISC12_REPS:-20}" "${MISC12_STRESS:-2}" || rc=1
echo "== 3 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "MISC12 TESTS rc=$rc"
exit $rc
