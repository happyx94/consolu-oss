#!/usr/bin/env bash
# Consolu 1.0 round-6 lane fix44 (coordinator C22): vc42 review fixes (UX42-1..4, SEC42-1..5, fix43 R1 + R4) for vc43.
#   Fix44Test (JVM, no android.*): HostGoneGuard (SEC42-1 maySaveBack, SEC42-4 holdThenRemove; the REAL `object
#   HostGoneGuard` block, extracted below from service/SessionRegistry.kt — it stays there), SessionCardRules (UX42-1
#   connectionChanged / oldSettingsHint, UX42-3 goneStep / goneSnack) + EndedShell (UX42-2 / SEC42-2 / R4), EditorChecks
#   (SEC42-3 endpointMoved), the code shapes of every call site, the p10x strings. Compiled with those pure sources only.
#   bash tools/fix44_test.sh
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix44-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/gen"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix44 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix44/Fix44Test.kt"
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
for fn in 'fun maySaveBack(' 'fun holdThenRemove(' 'fun firstNotice('; do
  grep -q "$fn" "$GUARD" || { echo "GATE FAIL: extracted HostGoneGuard has no $fn"; exit 1; }
done
echo "extracted object HostGoneGuard from service/SessionRegistry.kt: $GL lines"
PURE=("$GUARD" "$APP/ui/sessions/SessionCardRules.kt" "$APP/ui/edit/drafts/EditorChecks.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$GUARD" "$APP/ui/sessions/SessionCardRules.kt" "$APP/ui/edit/drafts/EditorChecks.kt"; then echo "GATE FAIL: android reference in a pure source"; exit 1; fi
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
echo "== 1 Fix44Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix44.src="$ROOT/app/src/main/java" -Dfix44.res="$ROOT/app/src/main/res" \
  -Dfix44.test="$ROOT/test/jvm" -Dfix44.tools="$ROOT/tools" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix44.Fix44TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX44 TESTS rc=$rc"
exit $rc
