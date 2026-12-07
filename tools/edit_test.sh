#!/usr/bin/env bash
# Consolu lane edit-core — JVM unit tests for core/edit (TextCodec, LineDiff, Validators, SaveEngine on a fake RemoteFs,
# RecentFiles, Execs) + the diff perf measurement + real-shell quoting checks (sh/dash/bash/busybox/zsh/fish if present).
# Heavy (kotlinc) → a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock (700m heap).
# Gate first: core/edit has no android.* import (it must stay JVM-testable).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-edit-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8

echo "== edit-core unit tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}"
if grep -rn -E '^import android\.' "$SRC/core/edit"; then echo "GATE FAIL: android.* import under core/edit/"; exit 1; fi
echo "gate: no android.* import under core/edit/ ($(find "$SRC/core/edit" -name '*.kt' | wc -l) files)"
for s in sh dash bash busybox zsh fish ksh mksh; do printf 'shell %s=%s\n' "$s" "$(command -v "$s" || echo -)"; done

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"; HEAP="${KOTLIN_HEAP:-1200m}"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }; HEAP=700m
fi

mapfile -t KT < <(
  find "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/sftp" "$SRC/core/edit" -name '*.kt'
  find "$ROOT/test/jvm/edit" -maxdepth 1 -name '*.kt'
  find "$ROOT/test/jvm/edit/unit" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
T=$(date +%s)
"$KOTLINC" -J-Xmx$HEAP "${KT[@]}" -classpath "$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" \
  > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
grep -E "^(error|warning)" "$OUT/kotlinc.log" | head -20 || true
echo "compile: $(( $(date +%s) - T )) s"
if [ "${EDIT_COMPILE_ONLY:-0}" = 1 ]; then echo "COMPILE ONLY OK"; exit 0; fi

P=com.lulabs.consolu.edittest
CLASSES="$P.unit.TextCodecTest $P.unit.LineDiffTest $P.unit.ValidatorsTest $P.unit.ShellQuoteTest $P.unit.SaveEngineTest $P.unit.RecentFilesTest $P.unit.ExecsTest $P.unit.DiffPerfTest $P.unit.ConflictKindTest $P.unit.Fix20EditTest $P.unit.ChangeBlocksTest"
T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${EDIT_TEST_TIMEOUT:-1500} "$JAVA_HOME/bin/java" -Xmx${EDIT_TEST_HEAP:-768m} -Dedit.out="$OUT" ${1:+-Dedit.test.filter=$1} \
  -cp "$OUT/classes:$JARS:$CP_TEST:$KSTDLIB" $P.EditTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
