#!/usr/bin/env bash
# Consolu 0.5 lane ws-core05 — JVM tests for core/ws (Glance / Find / Git / Logs builders + parsers, WsQuote, WsTyped):
#   AllowListTest (every builder × the adversarial corpus, §3.0 / W-2), parser tests on captured fixtures (test/fixtures/ws/
#   gnu = a GNU/Linux dev VM; bed / hop when tools/ws_it.sh has captured them), real-shell round trips (sh/dash/bash/zsh/busybox/fish
#   when present), plus a flag probe of this host's grep/tail/timeout (test/fixtures/ws/flagprobe.sh).
# Heavy (kotlinc) → a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock (700m heap).
# Gate first: core/ws has no android.* import (it must stay JVM-testable).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-ws-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
LIB="$ROOT/test/jvm/term/lib"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
REPORT="$OUT/report.txt"
exec > >(tee "$REPORT") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8

echo "== ws-core05 unit tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}"
if grep -rn -E '^import android\.' "$SRC/core/ws"; then echo "GATE FAIL: android.* import under core/ws/"; exit 1; fi
echo "gate: no android.* import under core/ws/ ($(find "$SRC/core/ws" -name '*.kt' | wc -l) files)"
for s in sh dash bash busybox zsh fish ksh mksh; do printf 'shell %s=%s\n' "$s" "$(command -v "$s" || echo -)"; done
echo "== flag probe (this host)"
sh "$ROOT/test/fixtures/ws/flagprobe.sh" </dev/null 2>&1 | sed 's/^/   /' || echo "   flagprobe exit $?"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"; HEAP="${KOTLIN_HEAP:-1200m}"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }; HEAP=700m
fi

mapfile -t KT < <(
  find "$SRC/core/ws" -name '*.kt'
  echo "$SRC/core/sftp/SftpPaths.kt"
  find "$ROOT/test/jvm/ws" -maxdepth 1 -name '*.kt'
  find "$ROOT/test/jvm/ws/unit" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
T=$(date +%s)
"$KOTLINC" -J-Xmx$HEAP "${KT[@]}" -classpath "$CP_TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" \
  > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
grep -E "^(error|warning)" "$OUT/kotlinc.log" | head -20 || true
echo "compile: $(( $(date +%s) - T )) s"
if [ "${WS_COMPILE_ONLY:-0}" = 1 ]; then echo "COMPILE ONLY OK"; exit 0; fi

P=com.lulabs.consolu.wstest
CLASSES="$P.unit.AllowListTest $P.unit.QuoteTest $P.unit.GlanceParserTest $P.unit.FindParserTest $P.unit.GitParserTest $P.unit.LogsTest"
T=$(date +%s)
set +e
timeout -s QUIT -k 20 ${WS_TEST_TIMEOUT:-1500} "$JAVA_HOME/bin/java" -Xmx${WS_TEST_HEAP:-768m} -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 \
  -Dws.fixtures="$ROOT/test/fixtures/ws" ${1:+-Dws.test.filter=$1} \
  -cp "$OUT/classes:$CP_TEST:$KSTDLIB" $P.WsTestMain $CLASSES
RC=$?
set -e
echo "run: $(( $(date +%s) - T )) s, exit $RC"
exit $RC
