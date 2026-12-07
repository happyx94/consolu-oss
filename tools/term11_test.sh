#!/usr/bin/env bash
# Consolu 1.1 lane term11 — scrollback budget (SEC39-1) + terminal search (UX10-18) unit tests and benches (JVM, no device).
#   tools/term11_test.sh               FULL mode when android-36 android.jar is here: builds build-term/term-all.jar
#                                      (TERM_SKIP_DEX=1 tools/term_build.sh) and runs every test in test/jvm/term11
#   TERM11_PURE=1 tools/term11_test.sh PURE mode (also automatic without android.jar, e.g. on a build host via a lean copy):
#                                      the pure engine (terminal-emulator + CellMarks + ScrollbackBudget, TermSearch,
#                                      TermPalette, …) against term10's compile-only android.os stubs; the FULL_ONLY
#                                      tests (TerminalSession + TermTheme) are skipped
#   TERM11_BENCH=1                     also: term10's FloodBenchTest on an older base engine ($TERM11_BASE_DIR,
#                                      default build/term11-base, an extracted older tree) and on this tree, PURE-compiled
#                                      both, so build-term11/bench.md holds before / after flood numbers (local only)
# Output: build-term11/report.txt, build-term11/bench.md.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ -z "${CONSOLU_ANDROID_JAR:-}" ] && [ -f "$ROOT/build-manual/term-sdk/android.jar" ]; then
  export CONSOLU_ANDROID_JAR="$ROOT/build-manual/term-sdk/android.jar"
fi
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
PURE=0
if [ ! -f "$ANDROID_JAR" ] || [ "${TERM11_PURE:-0}" = "1" ]; then
  PURE=1
  echo "PURE mode (pure-Java engine + compile-only android.os stubs; FULL_ONLY tests skipped)"
fi
OUT="$ROOT/build-term11"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
FULL_ONLY='TermSessionsBudgetTest|TermSearchBarColorsTest'
T10="$ROOT/test/jvm/term10/java/com/lulabs/consolu/term10"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
fi
rm -rf "$OUT/engine" "$OUT/test" "$OUT/bench-base" "$OUT/bench-tree" "$OUT/bench-test-base" "$OUT/bench-test-tree"
mkdir -p "$OUT/engine" "$OUT/test"
rm -f "$OUT/bench.md" "$OUT/report.txt"

javac_() { # $1 = out dir, $2 = classpath, rest = javac args
  local d="$1" cp="$2"; shift 2
  (
    flock -w 600 9 || { echo "lock /tmp/consolu-kotlinc.lock busy" >&2; exit 3; }
    "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 -nowarn -Xlint:-options -g -cp "$cp" -d "$d" "$@"
  ) 9>/tmp/consolu-kotlinc.lock
}

pure_sources() { # $1 = root holding third_party/termux + app/src/main/java/com/lulabs/consolu/term
  find "$1/third_party/termux/terminal-emulator/src/main/java" -name '*.java'
  for f in third_party/termux/terminal-view/src/main/java/com/termux/view/{A11yTextPacer,A11yScrollLabel,CellMarks}.java \
    app/src/main/java/com/lulabs/consolu/term/{TerminalTransport,TerminalExit,BytePipe,WorkingDirectory,PromptParser,KeyBarModel,TermTextScale,ScrollbackBudget,TermSearch,TermPalette}.java; do
    [ -f "$1/$f" ] && echo "$1/$f"
  done
  find "$ROOT/test/jvm/term10/stub-android" -name '*.java'
}

T0=$(date +%s)
if [ "$PURE" = "1" ]; then
  pure_sources "$ROOT" | sort > "$OUT/engine-sources.txt"
  javac_ "$OUT/engine" "$LIB/junit-4.13.2.jar" --release 8 @"$OUT/engine-sources.txt"
  ENGINE_CP="$OUT/engine"
  { find "$ROOT/test/jvm/term11/java" -name '*.java' | grep -Ev "/($FULL_ONLY)\.java$"; echo "$T10/FloodBench.java"; } | sort > "$OUT/test-sources.txt"
  javac_ "$OUT/test" "$ENGINE_CP:$CP_TEST" @"$OUT/test-sources.txt"
  RUN_CP="$ENGINE_CP:$OUT/test:$CP_TEST"
else
  TERM_SKIP_DEX=1 bash "$ROOT/tools/term_build.sh"
  ENGINE_CP="$ROOT/build-term/term-all.jar"
  { find "$ROOT/test/jvm/term11/java" -name '*.java'; echo "$T10/FloodBench.java"; } | sort > "$OUT/test-sources.txt"
  javac_ "$OUT/test" "$ENGINE_CP:$CP_TEST:$ANDROID_JAR" @"$OUT/test-sources.txt"
  RUN_CP="$ENGINE_CP:$OUT/test:$CP_TEST"
fi
echo "javac: $(wc -l < "$OUT/test-sources.txt") test sources in $(( $(date +%s) - T0 )) s"

JOPTS=(-Xmx${TERM11_HEAP:-768m} -Dconsolu.root="$ROOT" -Dterm10.out="$OUT/bench.md")
{
  echo "# term11 benches ($(date -u +%Y-%m-%dT%H:%MZ), host $(hostname), run ${CONSOLU_RUN_ID:-local}, $([ "$PURE" = 1 ] && echo PURE || echo FULL) mode)"
  echo
  echo "JVM/headless numbers (not phone numbers)."
  echo
  echo "## Scrollback budget (TermSessionsBudgetTest; model MB = FloodBench.rowBytesModel(200) per held row)"
  echo
  echo "| case | rows held (1.1) | MB (1.1, model) | rows if every session kept 10,000 (vc44) | MB (vc44, model) |"
  echo "|---|---|---|---|---|"
} > "$OUT/bench.md"
CLASSES=$(cd "$OUT/test" && find . -name '*Test.class' -path './com/lulabs/consolu/term/*' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort)
RC=0
set +e
"$JAVA_HOME/bin/java" "${JOPTS[@]}" -cp "$RUN_CP" org.junit.runner.JUnitCore $CLASSES > "$OUT/report.txt" 2>&1
RCT=$?
set -e
[ $RCT -eq 0 ] || RC=1
# The budget rows were appended as "<!-- budget -->" blocks: fold them into the table.
python3 - "$OUT/bench.md" <<'PY'
import sys, re
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
rows = re.findall(r"\n<!-- budget -->\n(\|[^\n]*\|) allocated rows (\d+)\n", s)
s = re.sub(r"\n<!-- budget -->\n[^\n]*\n", "\n", s)
head, sep, tail = s.partition("|---|---|---|---|---|\n")
body = "".join(r[0] + "\n" for r in rows) or "| (FULL mode only) | | | | |\n"
open(p + ".tmp", "w", encoding="utf-8").write(head + sep + body + tail)
PY
mv -f "$OUT/bench.md.tmp" "$OUT/bench.md"

if [ "${TERM11_BENCH:-0}" = "1" ]; then
  B="${TERM11_BASE_DIR:-$ROOT/build/term11-base}"
  [ -d "$B/third_party/termux" ] || { echo "no vc44 base under $B" >&2; exit 1; }
  for side in base tree; do
    R="$ROOT"; [ "$side" = base ] && R="$B"
    mkdir -p "$OUT/bench-$side" "$OUT/bench-test-$side"
    pure_sources "$R" | sort > "$OUT/bench-$side-sources.txt"
    javac_ "$OUT/bench-$side" "$LIB/junit-4.13.2.jar" --release 8 @"$OUT/bench-$side-sources.txt"
    javac_ "$OUT/bench-test-$side" "$OUT/bench-$side:$CP_TEST" "$T10/FloodBench.java" "$T10/PipelineSim.java" "$T10/FloodBenchTest.java"
    echo >> "$OUT/bench.md"; echo "# FloodBench — engine $([ "$side" = base ] && echo vc44 || echo 'tree (1.1)')" >> "$OUT/bench.md"
    set +e
    "$JAVA_HOME/bin/java" -Xmx512m -Dconsolu.root="$R" -Dterm10.out="$OUT/bench.md" -Dterm10.engine="$side" \
      -cp "$OUT/bench-$side:$OUT/bench-test-$side:$CP_TEST" org.junit.runner.JUnitCore com.lulabs.consolu.term10.FloodBenchTest \
      > "$OUT/report-bench-$side.txt" 2>&1
    RCB=$?
    set -e
    echo "== FloodBench $side: $(grep -E '^(OK|Tests run)' "$OUT/report-bench-$side.txt" | tail -1) (exit $RCB)"
    [ $RCB -eq 0 ] || RC=1
  done
fi

echo "== classes run: $(echo "$CLASSES" | wc -l)"
echo "$CLASSES" | sed 's/^/   /'
grep -E "^(OK|Tests run|FAILURES)" "$OUT/report.txt" || true
grep -E "^[0-9]+\) " -A6 "$OUT/report.txt" | head -80 || true
echo "--- bench.md"
cat "$OUT/bench.md"
echo "report: $OUT/report.txt (exit $RC)"
exit $RC
