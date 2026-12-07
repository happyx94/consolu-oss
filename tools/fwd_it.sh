#!/usr/bin/env bash
# Lu Labs (Consolu 0.4, lane net04) — jump-host + port-forwarding integration tests against the bed host's test bed
# (tools/testbed_image/README.md: bed sshd 127.0.0.1:2222 + Access ssh-test.example.com; hop consolu-testbed-hop and echo
# consolu-testbed-echo on the bed's Docker network). Opt-in (CONSOLU_IT=1); runs where the test bed is reachable:
# Test credentials are read at run time from the bed host's ~/consolu-testbed/secrets/ (never copied into the tree, never printed).
set -euo pipefail
if [ "${CONSOLU_IT:-}" != 1 ] && [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then echo "SKIP: live test-bed IT (set CONSOLU_IT=1, see tools/testbed_image/README.md)"; exit 0; fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fwd-it"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
rm -rf "$OUT"; mkdir -p "$OUT/jclasses" "$OUT/jclasses2" "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1

SECRETS="${CONSOLU_TESTBED_SECRETS:-$HOME/consolu-testbed/secrets}"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then  # bed checks (skipped for a compile-only run)
n=0
for f in id_ed25519 id_ed25519_hop hoppw.pass cf_service_token.json; do
  [ -r "$SECRETS/$f" ] || { echo "testbed file missing: $f"; exit 2; }
  n=$((n+1))
done
echo "== net04 fwd ITs on $(hostname) $(uname -m) $(date -u +%FT%TZ); testbed files present: $n/4"
B=$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/2222; head -c 21 <&3' 2>/dev/null | tr -d '\r\n' || true)
echo "bed banner: ${B:-NO ANSWER}"
# 1.0 (C20): no docker on the bed host at all (the build brief §9); container status lines removed — the banner above is the bed check.
fi

exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
echo "pg-heavy lock after $(( $(date +%s) - T )) s"
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" \
  "$SRC/term/TerminalTransport.java" "$SRC/term/TerminalExit.java"
mapfile -t KT < <(
  find "$SRC/core/model" "$SRC/core/keys" "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/fwd" "$SRC/core/sftp" -name '*.kt'
  printf '%s\n' "$SRC/data/StoreBase.kt" "$SRC/data/Vault.kt" "$SRC/data/Stores.kt" \
    "$SRC/service/SshConnector.kt" "$SRC/service/SessionRegistry.kt" "$SRC/service/NetSshConnector.kt" \
    "$SRC/service/JumpChain.kt" "$SRC/service/ForwardControl.kt" "$SRC/service/ForwardManager.kt" \
    "$ROOT/test/jvm/fwd/FwdKit.kt"
  find "$ROOT/test/jvm/fwd/it" -name '*.kt'
)
# NetSshConnector's shell channel adapter is Java (term/ssh): kotlinc resolves it from source, then javac compiles it
# against the Kotlin output (same two-step as tools/core_it.sh; run 20261113T225158Z-net04-its-51b9 failed without it).
SHELLT="$SRC/term/ssh/ShellChannelTransport.java"
echo "kotlinc: ${#KT[@]} files (+ $(basename "$SHELLT") for symbols)"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" "$SHELLT" -classpath "$OUT/jclasses:$JARS:$ANNOT" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses2" \
  -classpath "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" "$SHELLT"
echo "compile: $(( $(date +%s) - T )) s ($(find "$OUT/classes" "$OUT/jclasses2" -name '*.class' | wc -l) classes)"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" = 1 ]; then echo "COMPILE ONLY OK (CONSOLU_IT_COMPILE_ONLY=1: nothing run)"; exit 0; fi
exec 7>&-
T=$(date +%s)
set +e
"$JAVA_HOME/bin/java" -Xmx${FWD_IT_HEAP:-384m} -Djdk.util.jar.enableMultiRelease=false \
  -cp "$OUT/classes:$OUT/jclasses:$OUT/jclasses2:$KSTDLIB:$JARS" com.lulabs.consolu.fwdit.FwdITKt "${1:--}"
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
