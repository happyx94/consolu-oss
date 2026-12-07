#!/usr/bin/env bash
# Lane net — integration tests against the Consolu test bed (tools/testbed_image/README.md): Direct (bed host 127.0.0.1:2222) and
# Cloudflare Access (ssh-test.example.com, service token). Opt-in (CONSOLU_IT=1); runs where the test bed is reachable: it reads the test credentials by PATH
# from ~/consolu-testbed/secrets/ at runtime (never copied, printed or logged).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-net-int"
SRC="$ROOT/app/src/main/java/$PKG_PATH/core"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
SECRETS="${CONSOLU_TESTBED_SECRETS:-$HOME/consolu-testbed/secrets}"
if [ "${CONSOLU_IT:-}" != 1 ] && [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then echo "SKIP: live test-bed IT (set CONSOLU_IT=1, see tools/testbed_image/README.md)"; exit 0; fi
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== lane net integration: build on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" != 1 ]; then  # bed checks (skipped for a compile-only run)
[ -d "$SECRETS" ] || { echo "secrets dir missing: $SECRETS"; exit 2; }
if grep -rn -E '^import android\.' "$SRC/net" "$SRC/cf" "$SRC/ssh"; then echo "GATE FAIL: android.* import"; exit 1; fi
fi
exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
echo "pg-heavy lock after $(( $(date +%s) - T )) s"
T=$(date +%s)
"$KOTLINC" $KJ -nowarn -jvm-target 1.8 -classpath "$JARS:$ANNOT" -d "$OUT/classes" \
  "$SRC"/net/*.kt "$SRC"/cf/*.kt "$SRC"/ssh/*.kt test/jvm/net/unit/TestKit.kt test/jvm/net/integration/*.kt
echo "kotlinc ok in $(( $(date +%s) - T )) s"
if [ "${CONSOLU_IT_COMPILE_ONLY:-}" = 1 ]; then echo "COMPILE ONLY OK (CONSOLU_IT_COMPILE_ONLY=1: nothing run)"; exit 0; fi
bash "$ROOT/tools/net_bytecode_check.sh" "$OUT/classes" com/lulabs/consolu/core
exec 7>&-   # tests run without the heavy lock (mostly idle/network-bound)
# 1.0 (C20): no docker on the bed host at all (the build brief §9) — the bed is checked through its own sshd banner only.
B=$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/2222; head -c 21 <&3' 2>/dev/null | tr -d '\r\n' || true)
echo "testbed sshd banner: ${B:-NO ANSWER}"
"$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/classes:$KSTDLIB:$JARS" com.lulabs.consolu.nettest.integration.NetIntegrationKt --secrets "$SECRETS" "$@"
