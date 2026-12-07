#!/usr/bin/env bash
# Consolu 1.0 round-4 lane fix42 (coordinator C22): vc40 review findings fixed for vc41 (U1–U6 + items 1–7, 9).
#   Fix42Test (JVM, no android.*): HostGoneGuard (SEC40-1; the REAL `object HostGoneGuard` block, extracted below from
#   service/SessionRegistry.kt — it stays there, the registry's own guard), TabRules.onEndpointOfLatest (SEC40-3),
#   TabRules.labels + Names.visible (SEC40-2) and its grep gate, the code shapes of the fixes, the p10x strings and item 9.
#   Compiled with the pure ui/edit/TabRules.kt + ui/files/model/Names.kt + the extracted HostGoneGuard.kt.
#   bash tools/fix42_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix42-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix42 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix42/Fix42Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
REG="$APP/service/SessionRegistry.kt"
GUARD="$OUT/gen/HostGoneGuard.kt"
{
  echo "package com.lulabs.consolu.service"
  echo
  awk '/^object HostGoneGuard \{/{f=1} f{print} f&&/^\}/{exit}' "$REG"
} > "$GUARD"
GL=$(wc -l < "$GUARD")
if [ "$GL" -lt 8 ] || ! tail -1 "$GUARD" | grep -qx '}'; then echo "GATE FAIL: could not extract object HostGoneGuard ($GL lines)"; exit 1; fi
echo "extracted object HostGoneGuard from service/SessionRegistry.kt: $GL lines"
PURE=("$APP/ui/edit/TabRules.kt" "$APP/ui/files/model/Names.kt" "$GUARD" "$APP/ui/edit/EditorBack.kt" "$APP/ui/kit/FitRules.kt") # fix42b: + EditorBack (A-S1), FitRules (A-M1)
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
if grep -n 'android\.' "$GUARD"; then echo "GATE FAIL: android reference in HostGoneGuard"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix42Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix42.src="$ROOT/app/src/main/java" -Dfix42.res="$ROOT/app/src/main/res" \
  -Dfix42.test="$ROOT/test/jvm" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix42.Fix42TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX42 TESTS rc=$rc"
exit $rc
