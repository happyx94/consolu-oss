#!/usr/bin/env bash
# Consolu lane app-core — JVM tests for core/model, core/keys, data/ (pure-JVM parts) and service/ (SessionRegistry),
# plus ui/kit/OverlayKeys.kt (pure JVM: the overlay key guard, fix4-rf) and ui/hosts/HostStatus.kt (pure JVM: the
# Hosts row's last-connect status, fix5).
# Runs on a build host (heavy: kotlinc) under /tmp/pg-heavy.lock. Needs ssh-keygen on PATH (the key vectors are generated
# by OpenSSH at test time into a temp dir; no key material is stored in the repo). Test-only jars come from
# test/jvm/term/lib (JUnit 4.13.2 EPL-1.0, Hamcrest-core 1.3 BSD-3) and never ship in the APK.
# Android-only files (data/AppStores.kt, data/KeystoreVaultCipher.kt, service/SessionManager.kt,
# service/SessionService.kt) are not compiled here; the gate below proves core/** has no android.* import.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-core-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/jclasses" "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1

echo "== app-core JVM tests on $(hostname) $(uname -m), $(ssh -V 2>&1)"
# Gate: core/** is pure JVM (any lane's code under core/ must not import android.*).
if grep -rn -E '^import android\.' "$SRC/core" ; then echo "GATE FAIL: android.* import under core/"; exit 1; fi
echo "gate: no android.* import under core/ ($(find "$SRC/core" -name '*.kt' -o -name '*.java' | wc -l) files)"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi

T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" \
  "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
mapfile -t KT < <(
  find "$SRC/core/model" "$SRC/core/keys" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/core/ssh/RawChannel.kt" "$SRC/service/SshConnector.kt" "$SRC/service/SessionRegistry.kt" "$SRC/ui/kit/OverlayKeys.kt" \
    "$SRC/ui/hosts/HostStatus.kt" "$SRC/ui/common/BatteryHint.kt" "$SRC/ui/connect/PromptQueue.kt" "$SRC/service/PauseDetector.kt" "$SRC/service/BackgroundHold.kt"
  find "$ROOT/test/jvm/core" -name '*.kt' -not -path '*/it/*'
)
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$OUT/jclasses:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
grep -E "^(error|warning)" "$OUT/kotlinc.log" | head -20 || true
echo "compile: $(( $(date +%s) - T )) s"

CLASSES="com.lulabs.consolu.core.model.QuickConnectCasesTest com.lulabs.consolu.core.model.QuickConnectMiscTest
com.lulabs.consolu.core.model.JsonCodecTest com.lulabs.consolu.core.model.ModelJsonTest
com.lulabs.consolu.data.VaultTest com.lulabs.consolu.data.HostStoreTest com.lulabs.consolu.data.KnownHostsStoreTest
com.lulabs.consolu.data.SettingsAndCfStoreTest com.lulabs.consolu.service.SessionRegistryTest com.lulabs.consolu.service.SessionLeaseTest
com.lulabs.consolu.core.keys.SshKeygenVectorTest com.lulabs.consolu.core.keys.SshKeysTest
com.lulabs.consolu.core.keys.WrongPassphraseFuzzTest com.lulabs.consolu.ui.kit.OverlayKeysTest
com.lulabs.consolu.ui.hosts.HostStatusTest
com.lulabs.consolu.ui.common.BatteryHintTest com.lulabs.consolu.ui.connect.PromptQueueTest com.lulabs.consolu.service.PauseDetectorTest com.lulabs.consolu.service.BackgroundHoldTest
com.lulabs.consolu.service.Fix68ReconnectTest"
T=$(date +%s)
set +e
"$JAVA_HOME/bin/java" -Xmx${CORE_TEST_HEAP:-384m} -cp "$OUT/classes:$OUT/jclasses:$JARS:$CP_TEST:$KSTDLIB" \
  com.lulabs.consolu.coretest.CoreTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
