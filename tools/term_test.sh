#!/usr/bin/env bash
# Consolu lane term — JVM tests for the terminal engine (no device needed).
#   tools/term_test.sh            build termux.jar (jar only), compile upstream Termux emulator tests + Consolu tests,
#                                 run them with JUnit 4.13.2, print per-class counts; exit 1 on any failure.
# Runs locally (small) or on a build host via a build host:
# Test-only jars live in test/jvm/term/lib/ (JUnit 4.13.2 EPL-1.0, Hamcrest-core 1.3 BSD-3) and never ship in the APK.
# android.jar is on the COMPILE classpath only: if the emulator touches an android.* class at runtime the run fails
# loudly (the emulator is meant to be Android-free; only TerminalSession's default main-thread executor uses Handler).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
# R1: hold the tree lock while build-term/ is rewritten, so no a build host upload (ui_compile.sh / lanes) runs meanwhile.
exec 8>/tmp/consolu-tree.lock; flock -w 900 8 || { echo "tree lock busy (an remote build host upload is running)"; exit 3; }
OUT="$ROOT/build-term"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"

# On a shared box, serialize heavy JVM work like other projects do.
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
fi

TERM_SKIP_DEX=1 bash "$ROOT/tools/term_build.sh"

rm -rf "$OUT/test-classes"; mkdir -p "$OUT/test-classes"
# term/ssh (ShellChannelTransport) is tested against test/jvm/term/stub-core (Java mirror of lane net's draft-1 API)
# with kotlin-stdlib for kotlin.Unit / Function1; the real core/ssh is only compiled by the app build.
{
  find "$ROOT/third_party/termux/terminal-emulator/src/test/java" -name '*.java'
  find "$ROOT/test/jvm/term/java" -name '*.java'
  find "$ROOT/test/jvm/term/stub-core" "$ROOT/test/jvm/term/java-ssh" "$ROOT/app/src/main/java/com/lulabs/consolu/term/ssh" -name '*.java'
} | sort > "$OUT/test-sources.txt"
[ -f "$KSTDLIB" ] || { echo "missing kotlin-stdlib $KSTDLIB" >&2; exit 1; }
(
  flock -w 600 9 || { echo "lock busy" >&2; exit 3; }
  "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 -nowarn -Xlint:-options \
    -cp "$OUT/term-all.jar:$CP_TEST:$KSTDLIB:$ANDROID_JAR" -d "$OUT/test-classes" @"$OUT/test-sources.txt"
) 9>/tmp/consolu-kotlinc.lock

# Test classes = concrete *Test classes.
CLASSES=$(cd "$OUT/test-classes" && find . -name '*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort)
REPORT="$OUT/test-report.txt"
set +e
"$JAVA_HOME/bin/java" -Xmx${TERM_TEST_HEAP:-384m} -Dconsolu.root="$ROOT" -cp "$OUT/term-all.jar:$OUT/test-classes:$CP_TEST:$KSTDLIB" \
  org.junit.runner.JUnitCore $CLASSES > "$REPORT" 2>&1
RC=$?
set -e
# Per-class counts (JUnit3-style classes: count test* methods via javap is heavy; use the runner's summary + failures).
echo "== classes run: $(echo "$CLASSES" | wc -l)"
echo "$CLASSES" | sed 's/^/   /'
grep -E "^(OK|Tests run|FAILURES)" "$REPORT" || true
grep -E "^[0-9]+\) " "$REPORT" | head -50 || true
grep -E "StreamSessionTest:|^CONTRAST .*(worst|palette|resources/|skipped)" "$REPORT" || true
echo "report: $REPORT (exit $RC)"
exit $RC
