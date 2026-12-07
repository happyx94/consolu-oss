#!/usr/bin/env bash
# Consolu 1.2.7 lane fix60 (coordinator C40): Shift+Tab inside the find bar, read-error narrowing, test-row proxy wording, NetCodes agreement.
# JVM only, PURE: TermSearchRules + TermTextScale (and the term12 engine set, compile only) against term10's compile-only
# android stubs; the shape test reads the sources by path. Modelled on tools/term12_test.sh.
# Gate: no android.* import in the pure sources / tests.
#   bash tools/fix60_test.sh
# Output: build-fix60/report.txt
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix60"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/engine" "$OUT/test"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix60 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "javac lock busy" >&2; exit 3; }
fi
PURE_T=(KeyRouting TerminalTransport TerminalExit BytePipe WorkingDirectory PromptParser KeyBarModel TermTextScale TermSearchRules ScrollbackBudget TermSearch TermPalette)
{
  find "$ROOT/third_party/termux/terminal-emulator/src/main/java" -name '*.java'
  for f in A11yTextPacer A11yScrollLabel CellMarks OverlayRows; do
    p="$ROOT/third_party/termux/terminal-view/src/main/java/com/termux/view/$f.java"; [ -f "$p" ] && echo "$p"
  done
  for f in "${PURE_T[@]}"; do p="$ROOT/app/src/main/java/com/lulabs/consolu/term/$f.java"; [ -f "$p" ] && echo "$p"; done
  find "$ROOT/test/jvm/term10/stub-android" -name '*.java'
} | sort > "$OUT/engine-sources.txt"
GATE_FILES=("$ROOT/app/src/main/java/com/lulabs/consolu/term/TermSearchRules.java" "$ROOT/app/src/main/java/com/lulabs/consolu/term/TermSearch.java" "$ROOT/app/src/main/java/com/lulabs/consolu/term/KeyRouting.java")
while IFS= read -r f; do GATE_FILES+=("$f"); done < <(find "$ROOT/test/jvm/fix60" -name '*.java')
if grep -n -E '^import android\.' "${GATE_FILES[@]}"; then echo "GATE FAIL: android.* import in a pure fix60 source / test"; exit 1; fi
echo "gate: ${#GATE_FILES[@]} pure sources / tests, no android.* import"
T0=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx512m -encoding UTF-8 -nowarn -Xlint:-options -g -cp "$LIB/junit-4.13.2.jar" -d "$OUT/engine" --release 8 @"$OUT/engine-sources.txt"
find "$ROOT/test/jvm/fix60/java" -name '*.java' | sort > "$OUT/test-sources.txt"
"$JAVA_HOME/bin/javac" -J-Xmx512m -encoding UTF-8 -nowarn -g -cp "$OUT/engine:$CP_TEST" -d "$OUT/test" @"$OUT/test-sources.txt"
echo "javac: $(wc -l < "$OUT/engine-sources.txt") engine + $(wc -l < "$OUT/test-sources.txt") test sources in $(( $(date +%s) - T0 )) s"
CLASSES=$(cd "$OUT/test" && find . -name 'Fix60*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort)
set +e
"$JAVA_HOME/bin/java" -Xmx512m -Dconsolu.root="$ROOT" -cp "$OUT/engine:$OUT/test:$CP_TEST" org.junit.runner.JUnitCore $CLASSES
RC=$?
set -e
echo "== fix60: classes $(echo $CLASSES | wc -w), exit $RC"
exit $RC
