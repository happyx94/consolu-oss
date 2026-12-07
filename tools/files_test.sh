#!/usr/bin/env bash
# Consolu lane files-ui — JVM tests for the Files screen's pure model (ui/files/model/**) against the core/sftp contract.
# Heavy (kotlinc) → a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock (700m heap).
# Gate first: ui/files/model/** has no android.* import (it must stay JVM-testable).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-files-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1

echo "== files-ui model JVM tests on $(hostname) $(uname -m)"
if grep -rn -E '^import android\.' "$SRC/ui/files/model" ; then echo "GATE FAIL: android.* import under ui/files/model/"; exit 1; fi
echo "gate: no android.* import under ui/files/model/ ($(find "$SRC/ui/files/model" -name '*.kt' | wc -l) files)"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"; HEAP="${KOTLIN_HEAP:-1000m}"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }; HEAP=700m
fi

mapfile -t KT < <(
  find "$SRC/ui/files/model" -name '*.kt'
  printf '%s\n' "$SRC/core/sftp/RemoteFs.kt"
  find "$ROOT/test/jvm/files" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
T=$(date +%s)
"$KOTLINC" -J-Xmx$HEAP "${KT[@]}" -classpath "$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" \
  > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
grep -E "^(error|warning)" "$OUT/kotlinc.log" | head -20 || true
echo "compile: $(( $(date +%s) - T )) s"

P=com.lulabs.consolu.ui.files.model
CLASSES="$P.ListingTest $P.PathAndCrumbTest $P.PermsTest $P.NamesTest $P.KindTest $P.SelectionAndDeleteTest $P.DockerAndPrefsTest $P.FormatTest $P.LeaveGateTest"
# 0.5 lane files05 (Nov 14 2026, per C10's task): workspace entry rules, project labels, prefs 0.4 compatibility
CLASSES="$CLASSES $P.WsEntryRulesTest $P.ProjectLabelTest $P.PrefsCompatTest"
T=$(date +%s)
set +e
"$JAVA_HOME/bin/java" -Xmx${FILES_TEST_HEAP:-384m} -cp "$OUT/classes:$CP_TEST:$KSTDLIB" $P.FilesTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
