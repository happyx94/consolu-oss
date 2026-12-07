#!/usr/bin/env bash
# Consolu 1.2.12 lane fix68 (C45-B): en + zhTW text pairs (Fmt.isZh, FilesUi.lang, TermSearchBar count unit) follow
# the fx67_text_lang marker (the language the app's resources resolve to), not locales[0] == "zh" (zh-CN phones).
#   Phase 1 - Fix68Test (Kotlin, no android.*): ui/settings/AppLocaleRule.kt, plus the code shapes of the call sites by
#     path. (d04 one-drop-one-shell checks: core suite, Fix68ReconnectTest.)
#   Phase 2 - string parity.
# Remote (lean copy): bash tools/fix68_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix68-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix68 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix68/Fix68Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
PURE+=("$APP/ui/settings/AppLocaleRule.kt")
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
echo "== 1 Fix68Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix68.src="$ROOT/app/src/main/java" -Dfix68.res="$ROOT/app/src/main/res" -Dfix68.root="$ROOT" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.fix68.Fix68TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX68 TESTS rc=$rc"
exit $rc
