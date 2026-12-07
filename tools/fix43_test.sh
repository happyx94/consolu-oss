#!/usr/bin/env bash
# Consolu 1.0 round-5 lane fix43 (coordinator C22): vc41 review NITs + vc40c N-1..N-4 + A-N2 fixed for vc42.
#   Fix43Test (JVM, no android.*): HostGoneGuard (SEC41-1; the REAL `object HostGoneGuard` block, extracted below from
#   service/SessionRegistry.kt — it stays there), SessionCardRules (UX41-1), TabRules.fromOrigin / keepForRestore /
#   recentFirst (SEC41-2, N-3), EditorBack (SEC41-5), FitRules (UX41-4 + A-N2), the code shapes and grep gates of every item,
#   the p10x strings (UX41-3). Compiled with those pure sources + Names.kt (TabRules' labels use it).
#   bash tools/fix43_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix43-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix43 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix43/Fix43Test.kt"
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
PURE=("$APP/ui/edit/TabRules.kt" "$APP/ui/files/model/Names.kt" "$GUARD" "$APP/ui/edit/EditorBack.kt" "$APP/ui/kit/FitRules.kt"
      "$APP/ui/sessions/SessionCardRules.kt")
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
echo "== 1 Fix43Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix43.src="$ROOT/app/src/main/java" -Dfix43.res="$ROOT/app/src/main/res" \
  -Dfix43.test="$ROOT/test/jvm" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix43.Fix43TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX43 TESTS rc=$rc"
exit $rc
