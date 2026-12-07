#!/usr/bin/env bash
# Lane sftp-core — JVM unit tests for core/sftp (SftpClient, SftpRoot, Transfers, SftpPaths) against the host's own
# OpenSSH sftp-server over process pipes (no network, no secrets). Runs on a build host via a build host (a build host preferred: the
# tests write ~200 MiB peak under build-sftp-test/fs on disk, deleted at the end):
# Test-only jars: test/jvm/term/lib (JUnit 4.13.2 EPL-1.0, Hamcrest-core 1.3 BSD-3); never shipped.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-sftp-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/fs"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8   # UTF-8 file names for the Java side of the tests
echo "== sftp-core unit tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}; $(ssh -V 2>&1)"
[ -x /usr/lib/openssh/sftp-server ] || { echo "no /usr/lib/openssh/sftp-server"; exit 2; }
if grep -rn -E '^import android\.' "$SRC/core/sftp" "$SRC/core/ssh/RawChannel.kt"; then echo "GATE FAIL: android.* import"; exit 1; fi
echo "gate: no android.* import under core/sftp ($(ls "$SRC/core/sftp"/*.kt | wc -l) files)"
echo "disk before: $(df -h "$OUT" | tail -1 | awk '{print $4" free"}')"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi

T=$(date +%s)
mapfile -t KT < <(find "$SRC/core/sftp" -name '*.kt'; echo "$SRC/core/ssh/RawChannel.kt"; echo "$ROOT/test/jvm/sftp/SftpTestMain.kt"; find "$ROOT/test/jvm/sftp/unit" -name '*.kt')
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1000m} "${KT[@]}" -classpath "$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn \
  -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s, $(find "$OUT/classes" -name '*.class' | wc -l) classes"

CLASSES="com.lulabs.consolu.sftptest.SftpRootAndPathsTest com.lulabs.consolu.sftptest.SftpClientTest
com.lulabs.consolu.sftptest.TransfersTest com.lulabs.consolu.sftptest.SftpBigTest"
T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${SFTP_TEST_TIMEOUT:-1500} "$JAVA_HOME/bin/java" -Xmx${SFTP_TEST_HEAP:-512m} -Dsftp.test.root="$OUT/fs" ${1:+-Dsftp.test.filter=$1} \
  -cp "$OUT/classes:$CP_TEST:$KSTDLIB" com.lulabs.consolu.sftptest.SftpTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
chmod -R u+rwx "$OUT/fs" 2>/dev/null || true
echo "test files left: $(du -sh "$OUT/fs" 2>/dev/null | cut -f1)"; rm -rf "$OUT/fs"
echo "disk after: $(df -h "$OUT" | tail -1 | awk '{print $4" free"}')"
exit $RC
