#!/usr/bin/env bash
# Consolu 0.4 lane data04 — JVM tests for the "Power" model + data layer: core/model (Route.Jump, ForwardSpec, Snippet,
# Settings lock fields), core/power (SnippetTemplate, SshConfig parser/import, BackupCodec), data/ (SnippetStore,
# HostStore 0.4 additions, BackupIo export/preview/apply) against synthetic fixtures in test/fixtures/power.
# Runs on a build host (heavy: kotlinc) under /tmp/pg-heavy.lock. Pure JVM: no Android jar, no device, no network, no
# real keys or configs (keys are generated at test time; every ssh_config fixture uses example.com/.net/.invalid).
# Test-only jars come from test/jvm/term/lib (JUnit 4.13.2 EPL-1.0, Hamcrest-core 1.3 BSD-3) and never ship in the APK.
# Output: build-power-test/report.txt (per-class counts, METRIC lines: Argon2id time for the shipped KDF params and
# the backup tamper sweep, "TOTAL run= failed=", "RESULT OK|FAILED").
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
cd "$ROOT"
OUT="$ROOT/build-power-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1

echo "== data04 power JVM tests on $(hostname) $(uname -m), $(nproc) cpu, $("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
DATA_FILES=("$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" "$SRC/data/SnippetStore.kt" "$SRC/data/BackupIo.kt")
# Gate: core/** and the data files compiled here are pure JVM.
if grep -rn -E '^import android\.' "$SRC/core" "${DATA_FILES[@]}" ; then echo "GATE FAIL: android.* import in pure-JVM code"; exit 1; fi
echo "gate: no android.* import under core/ ($(find "$SRC/core" -name '*.kt' -o -name '*.java' | wc -l) files) or in ${#DATA_FILES[@]} data files"
FIX="$ROOT/test/fixtures/power"
NFIX=$(find "$FIX/ssh_config" -maxdepth 1 -type f | wc -l)
NEMPTY=$(find "$FIX" -type f -size 0 | wc -l)
echo "fixtures: $NFIX ssh_config files, $NEMPTY empty"
if [ "$NEMPTY" != 0 ]; then find "$FIX" -type f -size 0; echo "FIXTURE FAIL: 0-byte fixture(s)"; exit 1; fi

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi

T=$(date +%s)
mapfile -t KT < <(
  find "$SRC/core/model" "$SRC/core/keys" "$SRC/core/power" -name '*.kt'
  printf '%s\n' "${DATA_FILES[@]}"
  find "$ROOT/test/jvm/power" -name '*.kt'
  printf '%s\n' "$ROOT/test/jvm/core/CoreTestMain.kt"
)
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
grep -E "^(error|warning)" "$OUT/kotlinc.log" | head -20 || true
echo "compile: $(( $(date +%s) - T )) s"

CLASSES="com.lulabs.consolu.power.ModelPowerTest com.lulabs.consolu.power.SnippetTemplateTest
com.lulabs.consolu.power.SshConfigParserTest com.lulabs.consolu.power.SshConfigFixturesTest
com.lulabs.consolu.power.BackupCodecTest com.lulabs.consolu.power.BackupIoTest com.lulabs.consolu.power.BackupSettingsSecurityTest
com.lulabs.consolu.power.BackupTextSizeTest"
T=$(date +%s)
set +e
"$JAVA_HOME/bin/java" -Xmx${POWER_TEST_HEAP:-512m} -Dconsolu.fixtures="$FIX" \
  -cp "$OUT/classes:$JARS:$CP_TEST:$KSTDLIB" com.lulabs.consolu.coretest.CoreTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
