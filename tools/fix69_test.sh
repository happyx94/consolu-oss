#!/usr/bin/env bash
# Consolu 1.2.13 lane fix69 (C46-B): dates / times / relative times follow the in-app text language (the fx67_text_lang
# marker via AppLocaleRule.dateLocaleTag / relTime + Fmt), not locales[0] / DateUtils (rev-vc59 SHOULD-1); plus the d04
# divider-collapse code shape in TermSessions (behaviour: term suite TermSessionsTest testD04*).
#   Phase 1 - Fix69Test (Kotlin, no android.*): ui/settings/AppLocaleRule.kt, plus the code shapes of the call sites by path.
#   Phase 2 - string parity.
# Remote (lean copy): bash tools/fix69_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix69-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix69 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix69/Fix69Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
PURE+=("$APP/ui/kit/SwipeMath.kt" "$APP/ui/settings/AppLocaleRule.kt")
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
echo "== 1 Fix69Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix69.src="${FIX69_SRC:-$ROOT/app/src/main/java}" -Dfix69.res="$ROOT/app/src/main/res" -Dfix69.root="$ROOT" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.fix69.Fix69TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX69 TESTS rc=$rc"
exit $rc
