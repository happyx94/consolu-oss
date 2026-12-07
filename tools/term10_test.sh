#!/usr/bin/env bash
# Consolu 1.0 lane term10 — P-3 flood benchmark + term10 unit tests (pure JVM, no device).
#   tools/term10_test.sh              compile the terminal engine (third_party/termux + term/**) and test/jvm/term10, run
#                                     every *Test class; benchmark tables -> build-term10/bench.md (+ stdout)
#   TERM10_BASE=1 tools/term10_test.sh  also compile an older baseline engine from $TERM10_BASE_DIR (default build/term10-base,
#                                     an extracted older source tree) and run FloodBenchTest against it first,
#                                     so bench.md holds before (engine vc38) and after (engine tree) tables
#   TERM10_QUICK=1                    fewer benchmark repetitions (smoke)
# Remote (C19 addendum R1, 23:25 UTC Nov 15: lean copy only, nothing large pushed): a build host has no android-36 platform jar,
# so without one this script runs in PURE mode: it compiles only the pure-Java engine (terminal-emulator + the few term/**
# and terminal-view classes the tests use) against two compile-only android.os stubs (test/jvm/term10/stub-android) and
# runs the same tests. The baseline (TERM10_BASE=1) needs that extracted tree, which a lean copy doesn't carry: local.
#   (run on a build host)
#     -- bash tools/term10_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ -z "${CONSOLU_ANDROID_JAR:-}" ] && [ -f "$ROOT/build-manual/term-sdk/android.jar" ]; then
  export CONSOLU_ANDROID_JAR="$ROOT/build-manual/term-sdk/android.jar"
fi
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
PURE=0
if [ ! -f "$ANDROID_JAR" ] || [ "${TERM10_PURE:-0}" = "1" ]; then # TERM10_PURE=1 forces it (local check)
  PURE=1
  echo "no android-36 android.jar here: PURE mode (pure-Java engine + compile-only android.os stubs)"
fi
OUT="$ROOT/build-term10"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
fi
rm -rf "$OUT/tree-classes" "$OUT/base-classes" "$OUT/test-tree" "$OUT/test-base"
mkdir -p "$OUT/tree-classes" "$OUT/test-tree"
rm -f "$OUT/bench.md" "$OUT/report.txt"

engine_sources() { # $1 = root holding third_party/termux + app/src/main/java/com/lulabs/consolu/term
  if [ "$PURE" = "1" ]; then
    find "$1/third_party/termux/terminal-emulator/src/main/java" -name '*.java'
    for f in third_party/termux/terminal-view/src/main/java/com/termux/view/{A11yTextPacer,A11yScrollLabel}.java \
      app/src/main/java/com/lulabs/consolu/term/{TerminalTransport,TerminalExit,BytePipe,WorkingDirectory,PromptParser,KeyBarModel,TermTextScale}.java; do
      [ -f "$1/$f" ] && echo "$1/$f"
    done
    find "$ROOT/test/jvm/term10/stub-android" -name '*.java'
    return 0
  fi
  find "$1/third_party/termux/terminal-emulator/src/main/java" "$1/third_party/termux/terminal-view/src/main/java" -name '*.java'
  find "$1/app/src/main/java/com/lulabs/consolu/term" -name '*.java' -not -path '*/term/ssh/*' -not -name UiBinding.java
}
AJ_CP="$ANDROID_JAR"; [ "$PURE" = "1" ] && AJ_CP="$ROOT/test/jvm/term/lib/junit-4.13.2.jar" # any existing jar; unused
javac_() { # $1 = out dir, $2 = classpath, rest = @file
  local d="$1" cp="$2"; shift 2
  (
    flock -w 600 9 || { echo "lock /tmp/consolu-kotlinc.lock busy" >&2; exit 3; }
    "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 -nowarn -Xlint:-options -g -cp "$cp" -d "$d" "$@"
  ) 9>/tmp/consolu-kotlinc.lock
}

T0=$(date +%s)
engine_sources "$ROOT" | sort > "$OUT/tree-sources.txt"
javac_ "$OUT/tree-classes" "$AJ_CP" --release 8 @"$OUT/tree-sources.txt"
find "$ROOT/test/jvm/term10/java" -name '*.java' | sort > "$OUT/test-sources.txt"
javac_ "$OUT/test-tree" "$OUT/tree-classes:$CP_TEST:$AJ_CP" @"$OUT/test-sources.txt"
echo "javac tree: $(wc -l < "$OUT/tree-sources.txt") engine sources + $(wc -l < "$OUT/test-sources.txt") test sources in $(( $(date +%s) - T0 )) s"

JOPTS=(-Xmx${TERM10_HEAP:-512m} -Dconsolu.root="$ROOT" -Dterm10.out="$OUT/bench.md")
[ "${TERM10_QUICK:-0}" = "1" ] && JOPTS+=(-Dterm10.quick=true)
{
  echo "# term10 flood benchmark ($(date -u +%Y-%m-%dT%H:%MZ), host $(hostname), run ${CONSOLU_RUN_ID:-local})"
  echo
  echo "JVM/headless numbers (not phone numbers). Engine vc38 = baseline tarball, engine tree = this source tree."
  [ "$PURE" = "1" ] && echo "(PURE mode: no android.jar on this host; engine compiled with compile-only android.os stubs)"
} > "$OUT/bench.md"
RC=0
if [ "${TERM10_BASE:-0}" = "1" ]; then
  B="${TERM10_BASE_DIR:-$ROOT/build/term10-base}"
  [ -d "$B/third_party/termux" ] || { echo "no baseline under $B (extract the vc38 tarball there first)" >&2; exit 1; }
  mkdir -p "$OUT/base-classes" "$OUT/test-base"
  engine_sources "$B" | sort > "$OUT/base-sources.txt"
  javac_ "$OUT/base-classes" "$AJ_CP" --release 8 @"$OUT/base-sources.txt"
  # Only the engine-neutral bench classes compile against the baseline.
  grep -E '/term10/(FloodBench|PipelineSim|FloodBenchTest)\.java$' "$OUT/test-sources.txt" > "$OUT/test-base-sources.txt"
  javac_ "$OUT/test-base" "$OUT/base-classes:$CP_TEST:$AJ_CP" @"$OUT/test-base-sources.txt"
  set +e
  "$JAVA_HOME/bin/java" "${JOPTS[@]}" -Dterm10.engine=vc38 -cp "$OUT/base-classes:$OUT/test-base:$CP_TEST" \
    org.junit.runner.JUnitCore com.lulabs.consolu.term10.FloodBenchTest > "$OUT/report-base.txt" 2>&1
  RCB=$?
  set -e
  echo "== engine vc38: $(grep -E '^(OK|Tests run)' "$OUT/report-base.txt" | tail -1) (exit $RCB)"
  [ $RCB -eq 0 ] || { grep -E '^[0-9]+\) ' -A3 "$OUT/report-base.txt" | head -30; RC=1; }
fi
CLASSES=$(cd "$OUT/test-tree" && find . -name '*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort)
set +e
"$JAVA_HOME/bin/java" "${JOPTS[@]}" -Dterm10.engine=tree -cp "$OUT/tree-classes:$OUT/test-tree:$CP_TEST" \
  org.junit.runner.JUnitCore $CLASSES > "$OUT/report.txt" 2>&1
RCT=$?
set -e
echo "== classes run: $(echo "$CLASSES" | wc -l)"
echo "$CLASSES" | sed 's/^/   /'
grep -E "^(OK|Tests run|FAILURES)" "$OUT/report.txt" || true
grep -E "^[0-9]+\) " -A4 "$OUT/report.txt" | head -60 || true
[ $RCT -eq 0 ] || RC=1
echo "--- bench.md"
cat "$OUT/bench.md"
echo "report: $OUT/report.txt (exit $RC)"
exit $RC
