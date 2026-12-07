#!/usr/bin/env bash
# Consolu 1.2.15 lane fix71 (C48-B): rev-vc61 NIT-3 + NIT-4 + NIT-7 — Fmt's two language twins (fix69 textContext, fix70
# pluralRes) are one cached application-context twin (ui/common/TwinCache.kt, negative cache, no `?: ctx` fallback).
#   Phase 1 - Fix71Test (Kotlin, no android.*): ui/common/TwinCache.kt, plus the code shapes of Fmt.kt by path.
#   Phase 2 - string parity.
# Control: FIX71_SRC=<vc61 copy>/java FIX71_RES=<vc61 copy>/res bash tools/fix71_test.sh  (shape + nit7 must fail there)
# Remote (lean copy): bash tools/fix71_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix71-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix71 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix71/Fix71Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
PURE+=("$APP/ui/common/TwinCache.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" ; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
"$KOTLINC" -J-Xmx700m -cp "$OUT/jclasses:$JARS" "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix71Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix71.src="${FIX71_SRC:-$ROOT/app/src/main/java}" -Dfix71.res="${FIX71_RES:-$ROOT/app/src/main/res}" -Dfix71.root="$ROOT" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.fix71.Fix71TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX71 TESTS rc=$rc"
exit $rc
