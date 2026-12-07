#!/usr/bin/env bash
# Lu Labs (Consolu) — lane app-core integration tests: NetSshConnector + SessionRegistry + lane net's core/ssh,
# core/net, core/cf against the lane-testbed server (tools/testbed_image/README.md). Opt-in (CONSOLU_IT=1); runs where the test bed is reachable
# 127.0.0.1:2222 is the testbed sshd; the Access route uses ssh-test.example.com):
# Test credentials are read at run time from the bed host's ~/consolu-testbed/secrets/ (never copied into the tree, never printed).
set -euo pipefail
if [ "${CONSOLU_IT:-}" != 1 ] && [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then echo "SKIP: live test-bed IT (set CONSOLU_IT=1, see tools/testbed_image/README.md)"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-core-it"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/jclasses" "$OUT/classes" "$OUT/jclasses2"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1

SECRETS="${CONSOLU_TESTBED_SECRETS:-$HOME/consolu-testbed/secrets}"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then  # bed checks (skipped for a compile-only run)
for f in id_ed25519 id_rsa4096 id_ecdsa256 consolupw.pass cf_service_token.json; do
  [ -r "$SECRETS/$f" ] || { echo "testbed file missing: $f"; exit 2; }
done
echo "== app-core integration tests on $(hostname) $(uname -m); testbed files present: 5/5"
B=$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/2222; head -c 21 <&3' 2>/dev/null | tr -d '\r\n' || true)
echo "testbed banner: ${B:-NO ANSWER}"
fi

exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
echo "pg-heavy lock after $(( $(date +%s) - T )) s"

T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" \
  "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
SHELLT="$SRC/term/ssh/ShellChannelTransport.java"
mapfile -t KT < <(
  find "$SRC/core/model" "$SRC/core/keys" "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/service/SshConnector.kt" "$SRC/service/SessionRegistry.kt" "$SRC/service/NetSshConnector.kt" \
    "$SRC/service/JumpChain.kt" \
    "$ROOT/test/jvm/core/StoresTest.kt" "$ROOT/test/jvm/core/CoreTestMain.kt"
  find "$ROOT/test/jvm/core/it" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files (+ $(basename "$SHELLT") for symbols)"
# kotlinc resolves the Java adapter from source; javac then compiles it against the Kotlin output.
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" "$SHELLT" -classpath "$OUT/jclasses:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses2" \
  -classpath "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" "$SHELLT"
echo "compile: $(( $(date +%s) - T )) s"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" = 1 ]; then echo "COMPILE ONLY OK (CONSOLU_IT_COMPILE_ONLY=1: nothing run)"; exit 0; fi
# Diagnostic for lane net: bytecode references to JSch's package-private ChannelSession (IllegalAccessError at run time).
REFS=$(for c in "$OUT"/classes/com/lulabs/consolu/core/ssh/*.class; do "$JAVA_HOME/bin/javap" -c -p "$c" | sed "s|^|$(basename "$c"): |"; done 2>/dev/null | grep 'com/jcraft/jsch/ChannelSession' || true)
echo "core/ssh bytecode refs to jsch.ChannelSession: $(printf '%s' "$REFS" | grep -c . || true)"
printf '%s\n' "$REFS" | sed -E 's/ +/ /g' | sort | uniq -c | head -12

CLASSES="com.lulabs.consolu.service.NetSshConnectorIT com.lulabs.consolu.service.RegistryLiveIT com.lulabs.consolu.service.KbdCancelIT"
T=$(date +%s)
set +e
# enableMultiRelease=false: run the same base (Java 8) classes of the multi-release BC jar that d8 dexes for Android.
"$JAVA_HOME/bin/java" -Xmx${CORE_TEST_HEAP:-384m} -Djdk.util.jar.enableMultiRelease=false \
  -cp "$OUT/classes:$OUT/jclasses:$OUT/jclasses2:$JARS:$CP_TEST:$KSTDLIB" \
  com.lulabs.consolu.coretest.CoreTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
