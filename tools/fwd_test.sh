#!/usr/bin/env bash
# Lu Labs (Consolu 0.4, lane net04) — port forwarding + jump-chain unit tests (loopback only; no secrets, no internet):
# core/fwd (SOCKS5 parser, LOCAL/DYNAMIC engine, limits, teardown), service/ForwardManager over the real SessionRegistry with a
# scripted connector, service/JumpChain + core/ssh HopTransport.legError, the exec output cap.
# Heavy (kotlinc) → a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock with a 700m heap.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fwd-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
rm -rf "$OUT"; mkdir -p "$OUT/jclasses" "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== net04 fwd tests: build on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
if grep -rn -E '^import android\.' "$SRC/core/fwd" "$SRC/service/ForwardManager.kt" "$SRC/service/ForwardControl.kt" "$SRC/service/JumpChain.kt"; then
  echo "GATE FAIL: android.* import in core/fwd or the pure service files"; exit 1
fi
echo "gate: no android.* import in core/fwd, ForwardManager, ForwardControl, JumpChain"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" \
  "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
mapfile -t KT < <(
  find "$SRC/core/model" "$SRC/core/keys" "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/fwd" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/service/SshConnector.kt" "$SRC/service/SessionRegistry.kt" "$SRC/service/JumpChain.kt" \
    "$SRC/service/ForwardControl.kt" "$SRC/service/ForwardManager.kt"
  find "$ROOT/test/jvm/fwd" -maxdepth 1 -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$OUT/jclasses:$JARS:$ANNOT" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "kotlinc ok in $(( $(date +%s) - T )) s ($(find "$OUT/classes" -name '*.class' | wc -l) classes)"
bash "$ROOT/tools/net_bytecode_check.sh" "$OUT/classes" com/lulabs/consolu/core
exec 7>&-   # release the compile lock before running tests
set +e
"$JAVA_HOME/bin/java" -Xmx384m -Djdk.util.jar.enableMultiRelease=false \
  -cp "$OUT/classes:$OUT/jclasses:$KSTDLIB:$JARS" com.lulabs.consolu.fwdtest.FwdTestMainKt "${1:--}"
RC=$?
# review sec-0.4 F-1: the bind-address check again in a JVM that prefers IPv6 — getLoopbackAddress() is then ::1 (as on
# Android's libcore); every forward must still bind IPv4 127.0.0.1. Only when no filter was given.
RC6=0
if [ "${1:--}" = "-" ]; then
  echo "== IPv6-preferred JVM (-Djava.net.preferIPv6Addresses=true): forward bind address"
  "$JAVA_HOME/bin/java" -Xmx384m -Djdk.util.jar.enableMultiRelease=false -Djava.net.preferIPv6Addresses=true \
    -cp "$OUT/classes:$OUT/jclasses:$KSTDLIB:$JARS" com.lulabs.consolu.fwdtest.FwdTestMainKt "fwd.bindsIPv4Loopback"
  RC6=$?
fi
set -e
echo "exit $RC (IPv6-preferred pass: $RC6)"
[ "$RC" -eq 0 ] && [ "$RC6" -eq 0 ] || exit 1
exit 0
