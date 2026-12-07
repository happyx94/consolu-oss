#!/usr/bin/env bash
# Consolu lane term — compile term/ssh/ShellChannelTransport against lane net's REAL core/net + core/ssh (Kotlin), not
# the stubs. No android.jar needed (core/** is Android-free; the three term files involved are pure Java), so it runs
# on a build host:
# Writes build-term/bridge-check.txt; exit 0 = compiled.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-term/bridge-real"
REPORT="$ROOT/build-term/bridge-check.txt"
mkdir -p "$ROOT/build-term"
rm -rf "$OUT"; mkdir -p "$OUT/core" "$OUT/term"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
fi
J="$ROOT/app/src/main/java/com/lulabs/consolu"
LIBCP="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
{
  echo "term bridge check $(date -u +%FT%TZ) on $(hostname)"
  T=$(date +%s)
  "$KOTLINC" $KJ $(find "$J/core/net" "$J/core/ssh" -name '*.kt' | sort) -classpath "$LIBCP" -jvm-target 1.8 -no-reflect \
    -d "$OUT/core" 2>&1 | grep -E "error:|warning: unre" | head -40 || true
  NK=$(find "$OUT/core" -name '*.class' | wc -l)
  echo "kotlinc core/net + core/ssh: $NK classes in $(( $(date +%s) - T )) s"
  [ "$NK" -gt 0 ] || { echo "RESULT: core did not compile"; exit 1; }
  "$JAVA_HOME/bin/javac" -J-Xmx256m --release 8 -encoding UTF-8 -nowarn -classpath "$OUT/core:$KSTDLIB" -d "$OUT/term" \
    "$J/term/TerminalTransport.java" "$J/term/TerminalExit.java" $(find "$J/term/ssh" -name '*.java' | sort)
  echo "javac term/ssh against real core/ssh: $(find "$OUT/term" -name '*.class' | wc -l) classes"
  echo "RESULT: OK"
} > "$REPORT" 2>&1 || { cat "$REPORT"; exit 1; }
cat "$REPORT"
