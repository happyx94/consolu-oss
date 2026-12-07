#!/usr/bin/env bash
# Lane net — fails if compiled classes reference a NON-public class of the JSch / BouncyCastle jars (checkcast, method
# owner, field/descriptor type…). Such references compile fine but throw IllegalAccessError at run time on the JVM and ART
# (e.g. Kotlin inferring the package-private com.jcraft.jsch.ChannelSession as the common type of ChannelShell/ChannelExec).
#   bash tools/net_bytecode_check.sh <classes-dir> [package-subdir=com/lulabs/consolu/core]
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
CLS="$1"; SUB="${2:-com/lulabs/consolu/core}"
JAVAP="$JAVA_HOME/bin/javap"
mapfile -t files < <(find "$CLS/$SUB" -name '*.class' | sort)
[ "${#files[@]}" -gt 0 ] || { echo "bytecode-check: no classes under $CLS/$SUB"; exit 2; }
# Every com/jcraft/jsch/* or org/bouncycastle/* name in the constant pools (Class entries and descriptors).
refs=$("$JAVAP" -v -p "${files[@]}" 2>/dev/null | grep -oE '(com/jcraft/jsch|org/bouncycastle)/[A-Za-z0-9_/$]+' | sort -u)
bad=0; n=0
for r in $refs; do
  n=$((n+1))
  decl=$("$JAVAP" -cp "$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar" "${r//\//.}" 2>/dev/null | grep -m1 -E '(class|interface|enum) ' || true)
  if [ -z "$decl" ]; then continue; fi    # a member name fragment, not a class
  case "$decl" in
    public*) ;;
    *) echo "NON-PUBLIC library class referenced: $r  ($decl)"
       "$JAVAP" -c -p "${files[@]}" 2>/dev/null | grep -n "$r" | head -5
       bad=$((bad+1)) ;;
  esac
done
echo "bytecode-check: ${#files[@]} classes, $n library names referenced, non-public references: $bad"
[ "$bad" -eq 0 ]
