#!/usr/bin/env bash
# Consolu 1.0 lane files10 — JVM tests for the files10 changes (test/jvm/files10/**): the P-3 listing benchmark (printed
# table, JVM/headless), sort / longname equivalence with the vc38 code, the ended-state host label, the Back-history jump.
# The benchmark lists folders through the host's own OpenSSH sftp-server (process pipes, no network, no secrets).
# Heavy (kotlinc) → a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock (700m heap).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-files10-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/fs"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8   # UTF-8 file names (zh / NBSP) for the benchmark folders

echo "== files10 JVM tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}"
[ -x /usr/lib/openssh/sftp-server ] || { echo "no /usr/lib/openssh/sftp-server"; exit 2; }
if grep -rn -E '^import android\.' "$SRC/ui/files/model" "$SRC/core/sftp"; then echo "GATE FAIL: android.* import"; exit 1; fi
echo "gate: no android.* import under ui/files/model/ + core/sftp/"
echo "disk before: $(df -h "$OUT" | tail -1 | awk '{print $4" free"}')"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"; HEAP="${KOTLIN_HEAP:-1000m}"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }; HEAP=700m
fi

mapfile -t KT < <(
  find "$SRC/ui/files/model" -name '*.kt'
  find "$SRC/core/sftp" -name '*.kt'
  printf '%s\n' "$SRC/core/ssh/RawChannel.kt" "$ROOT/test/jvm/sftp/unit/SftpTestKit.kt"
  find "$ROOT/test/jvm/files10" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
T=$(date +%s)
"$KOTLINC" -J-Xmx$HEAP "${KT[@]}" -classpath "$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" \
  > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"

P=com.lulabs.consolu.files10test
CLASSES="$P.SortKeysTest $P.LongnameTest $P.EndedLabelTest $P.NavJumpTest $P.SheetTapsTest $P.StringsTest $P.ListingBenchTest"
T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${FILES10_TEST_TIMEOUT:-900} "$JAVA_HOME/bin/java" -Xmx${FILES10_TEST_HEAP:-512m} -Dsftp.test.root="$OUT/fs" -Dfiles10.root="$ROOT" \
  -cp "$OUT/classes:$CP_TEST:$KSTDLIB" $P.Files10Main $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
echo "test files left: $(du -sh "$OUT/fs" 2>/dev/null | cut -f1)"; rm -rf "$OUT/fs"
echo "disk after: $(df -h "$OUT" | tail -1 | awk '{print $4" free"}')"
exit $RC
