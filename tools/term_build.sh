#!/usr/bin/env bash
# Consolu lane term — build the terminal engine jar (vendored Termux emulator + view, Apache-2.0) against android.jar,
# compile-check Consolu's com.lulabs.consolu.term package with it, and prove both dex at --min-api 31.
#
#   tools/term_build.sh                   -> build-term/termux.jar (+ dex size check)
#   TERM_SKIP_DEX=1 tools/term_build.sh   jar + compile check only
#
# CONTRACT with tools/build_apk.sh / the remote compile step (lane app-core) — revised 06:55 UTC Nov 11 to match
# the remote compile step, which compiles EVERY .java/.kt under app/src/main/java:
#   * build-term/termux.jar contains ONLY com/termux/** classes (third_party/termux main sources), Java 8 bytecode,
#     no resources, no R references. It goes on the kotlinc/javac classpath and into R8 as a runtime jar
#     (core_runtime_jars already does this).
#   * app/src/main/java/com/lulabs/consolu/term/** is compiled by the APP build like any other app source (javac
#     --release 8 with termux.jar on the classpath). termux.jar refers back to com.lulabs.consolu.term.TerminalTransport
#     / TerminalExit; R8 resolves them from the app classes. No duplicate classes.
#   * This script ALSO compiles term/** (together with the Termux sources) into build-term/classes purely as a compile
#     check and for tools/term_test.sh; those classes are not packaged into termux.jar.
#   * Resources: term code looks up res/font/jetbrains_mono_*.ttf, res/values*/term_*.xml and lane ui's cl_ws_* colours
#     by name (Resources.getIdentifier) with built-in fallbacks, so it needs no R class. aapt2 must not strip resources
#     (no resource shrinking). tools/term_res_check.sh verifies every looked-up name exists.
#   * R8 keep rules: none needed (no reflection; resource names are strings).
#   * Bridge classes need other lanes' Kotlin APIs and kotlin-stdlib: term/ssh/ShellChannelTransport (net core/ssh
#     ShellChannel -> TerminalTransport) and term/UiBinding (installs the screen into ui/port Backend.terminals). The
#     APP build compiles them with everything else. This script compile-checks them against Java mirrors of those APIs
#     (test/jvm/term/stub-core + stub-ui, never packaged), or against TERM_CORE_CP=<real compiled classes> if set.
# Local javac takes /tmp/consolu-kotlinc.lock (shared with other lanes' small compiles); heap capped.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-term"
die() { echo "TERM BUILD FAILED: $*" >&2; exit 1; }
# 1.0 term10: d8 is only needed for the dex check (TERM_SKIP_DEX=1 runs without build-tools, e.g. on a box).
NEED=("$JAVA_HOME/bin/javac" "$JAVA_HOME/bin/jar" "$ANDROID_JAR")
[ "${TERM_SKIP_DEX:-0}" = "1" ] || NEED+=("$BT/d8")
for f in "${NEED[@]}"; do [ -e "$f" ] || die "missing $f"; done

# 1.0 term10 (C19 addendum R1): build-term/termux.jar is never removed or half-written: lean copies
# (tools/lean_tree_check.sh, a lean copy of the tree) read it at any time. It is built as termux.jar.tmp and moved into place.
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/dex-all" "$OUT/term-all.jar" "$OUT/sources.txt" "$OUT/termux.jar.tmp"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/dex-all"

{
  find "$ROOT/third_party/termux/terminal-emulator/src/main/java" "$ROOT/third_party/termux/terminal-view/src/main/java" -name '*.java'
  find "$ROOT/app/src/main/java/com/lulabs/consolu/term" -name '*.java' -not -path '*/term/ssh/*' -not -name UiBinding.java
} | sort > "$OUT/sources.txt"
N=$(wc -l < "$OUT/sources.txt")
[ "$N" -gt 0 ] || die "no sources"
if find "$ROOT/app/src/main/java/com/lulabs/consolu/term" -name '*.kt' | grep -q .; then
  die "term/** must stay Java (this script compiles it with javac)"
fi

T0=$(date +%s%N)
(
  flock -w 600 9 || die "lock /tmp/consolu-kotlinc.lock busy"
  # --release 8 + android.jar on the classpath = the same platform view as the remote compile step (Java 8 APIs only).
  "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 --release 8 \
    -classpath "$ANDROID_JAR" -nowarn -g \
    -d "$OUT/classes" @"$OUT/sources.txt"
) 9>/tmp/consolu-kotlinc.lock
T1=$(date +%s%N)
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" --create --file "$OUT/termux.jar.tmp" --date=2026-11-11T00:00:00Z com/termux)
[ -s "$OUT/termux.jar.tmp" ] || die "termux.jar.tmp empty"
mv -f "$OUT/termux.jar.tmp" "$OUT/termux.jar"
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" --create --file "$OUT/term-all.jar" --date=2026-11-11T00:00:00Z .)
NT=$(cd "$OUT/classes" && find com/termux -name '*.class' | wc -l)
NA=$(find "$OUT/classes" -name '*.class' | wc -l)
echo "javac: $N sources -> $NA classes ($NT com.termux) in $(( (T1-T0)/1000000 )) ms; termux.jar $(stat -c %s "$OUT/termux.jar") bytes"

# Bridge classes (need other lanes' Kotlin APIs): term/ssh/** (net core/ssh ShellChannel) + term/UiBinding.java (ui's
# ui/port TerminalScreens). Compile-checked here against Java mirrors of those APIs (test/jvm/term/stub-core, stub-ui;
# never packaged) unless TERM_CORE_CP points at real compiled core/ui classes. The app build compiles them for real.
BRIDGE_SRC=$( { find "$ROOT/app/src/main/java/com/lulabs/consolu/term/ssh" -name '*.java' 2>/dev/null;
  ls "$ROOT/app/src/main/java/com/lulabs/consolu/term/UiBinding.java" 2>/dev/null; } | sort)
if [ -n "$BRIDGE_SRC" ] && [ -z "${TERM_CORE_CP:-}" ] && [ ! -d "$ROOT/test/jvm/term/stub-ui" ]; then
  echo "bridge: skipped (no test/jvm/term/stub-* in this tree and no TERM_CORE_CP); the app build compiles term/ssh + UiBinding"
elif [ -n "$BRIDGE_SRC" ]; then
  [ -f "$KSTDLIB" ] || die "missing kotlin-stdlib $KSTDLIB"
  rm -rf "$OUT/classes-bridge" "$OUT/classes-stub"; mkdir -p "$OUT/classes-bridge" "$OUT/classes-stub"
  (
    flock -w 600 9 || die "lock /tmp/consolu-kotlinc.lock busy"
    if [ -n "${TERM_CORE_CP:-}" ]; then
      BCP="$TERM_CORE_CP"; WHAT="TERM_CORE_CP"
    else
      # shellcheck disable=SC2046
      "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 --release 8 -nowarn \
        -classpath "$ANDROID_JAR:$OUT/classes:$KSTDLIB" -d "$OUT/classes-stub" \
        $(find "$ROOT/test/jvm/term/stub-core" "$ROOT/test/jvm/term/stub-ui" -name '*.java' | sort)
      BCP="$OUT/classes-stub"; WHAT="stubs of net draft-1 + ui/port"
    fi
    # shellcheck disable=SC2086
    "$JAVA_HOME/bin/javac" -J-Xmx${TERM_JAVAC_HEAP:-512m} -encoding UTF-8 --release 8 -nowarn -g \
      -classpath "$ANDROID_JAR:$OUT/classes:$BCP:$KSTDLIB" -d "$OUT/classes-bridge" $BRIDGE_SRC
    echo "bridge: $(echo "$BRIDGE_SRC" | wc -l) source(s) (term/ssh + UiBinding) compiled against $WHAT -> build-term/classes-bridge (not packaged)"
  ) 9>/tmp/consolu-kotlinc.lock
fi

if [ "${TERM_SKIP_DEX:-0}" != "1" ]; then
  T2=$(date +%s%N)
  "$BT/d8" --release --min-api 31 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/termux.jar"
  "$BT/d8" --release --min-api 31 --lib "$ANDROID_JAR" --output "$OUT/dex-all" "$OUT/term-all.jar"
  T3=$(date +%s%N)
  echo "d8 --min-api 31 --release: termux.jar -> classes.dex $(stat -c %s "$OUT/dex/classes.dex") bytes; termux + com.lulabs.consolu.term -> $(stat -c %s "$OUT/dex-all/classes.dex") bytes ($(( (T3-T2)/1000000 )) ms, before R8 shrinking)"
fi
