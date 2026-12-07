#!/usr/bin/env bash
# Lane net — unit tests for core/net, core/cf, core/ssh (loopback only; no secrets, no internet).
# Heavy (kotlinc) → runs on a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock with a 700m heap.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-net-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH/core"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== lane net unit tests: build on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
if grep -rn -E '^import android\.' "$SRC/net" "$SRC/cf" "$SRC/ssh"; then echo "GATE FAIL: android.* import in core/{net,cf,ssh}"; exit 1; fi
echo "gate: no android.* import in core/{net,cf,ssh}"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" $KJ -nowarn -jvm-target 1.8 -classpath "$JARS:$ANNOT" -d "$OUT/classes" \
  "$SRC"/net/*.kt "$SRC"/cf/*.kt "$SRC"/ssh/*.kt test/jvm/net/unit/*.kt
echo "kotlinc ok in $(( $(date +%s) - T )) s ($(find "$OUT/classes" -name '*.class' | wc -l) classes)"
bash "$ROOT/tools/net_bytecode_check.sh" "$OUT/classes" com/lulabs/consolu/core
exec 7>&-   # release the compile lock before running tests
"$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/classes:$KSTDLIB:$JARS" com.lulabs.consolu.nettest.NetUnitMainKt "${1:--}" test/jvm/net/vectors
