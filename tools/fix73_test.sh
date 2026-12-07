#!/usr/bin/env bash
# Consolu 1.2.16 lane fix73 (C49-B): language chip / colours under nginx folders (rev-vc62b NIT-1/2) — INI_NAMES stay INI,
# .gitignore / .dockerignore stay Plain text, extensionless Dockerfile / Containerfile / Caddyfile keep their own language.
#   Phase 1 - Fix73Test (Kotlin, no android.*): ui/edit/EditLang.kt.   Phase 2 - string parity.
# Controls: FIX73_LANG=/path/to/older/tree bash tools/fix73_test.sh
#   (vc62: ini + ignore + own must fail; keep passes).
# Remote (lean copy): bash tools/fix73_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX73_OUT:-$ROOT/build-fix73-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix73 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix73/Fix73Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("${FIX73_LANG:-$APP/ui/edit/EditLang.kt}")
echo "lang source: ${PURE[0]}"
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" ; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure source has no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix73Test"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix73.Fix73TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX73 TESTS rc=$rc"
exit $rc
