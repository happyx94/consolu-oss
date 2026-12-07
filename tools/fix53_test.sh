#!/usr/bin/env bash
# Consolu 1.2 lane fix53 (coordinator C31): rev-vc47b review fixes (MUST-A, SHOULD-1, SHOULD-2, NIT-1, NIT-3, NIT-5, NIT-7).
#   Phase 1 — Fix53Test (Kotlin, no android.*): core/cf/AccessHost.kt, core/model (QuickConnect, Model), core/keys, plus
#     the code shapes of the call sites and the strings, read by path. Includes a sweep of every code point (~1.1 M names).
#   Phase 2 — string parity.
#   bash tools/fix53_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix53-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix53 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix53/Fix53Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt "$APP"/core/keys/*.kt; do PURE+=("$f"); done
PURE+=("$APP/core/cf/AccessHost.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
"$KOTLINC" -J-Xmx700m -cp "$JARS" "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
rc=0
echo "== 1 Fix53Test"
"$JAVA_HOME/bin/java" -Xmx384m -Dfix53.src="$ROOT/app/src/main/java" -Dfix53.res="$ROOT/app/src/main/res" \
  -cp "$OUT/classes:$JARS:$KSTDLIB" com.lulabs.consolu.fix53.Fix53TestKt || rc=1
exec 7>&-
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX53 TESTS rc=$rc"
exit $rc
