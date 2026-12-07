#!/usr/bin/env bash
# Consolu 1.2.17 vc64, lane C50-B: fix79 Review YAML tab-indent message (pure core/edit/YamlTabs + EditorActivity wiring + strings).
#   Phase 1 - Fix79Test (Kotlin, no android.*): core/{net,cf,ssh,sftp,edit} (+ FakeRemote.kt, unused).   Phase 2 - parity.
# Controls: FIX79_SRC/FIX79_RES = an older source tree,res}_full_vc63 (shape + strings fail); FIX79_CORE=<vc63 java>
#   compiles core from the vc63 copy (YamlTabs is reached by reflection: tabs + explains fail as counts).
# Remote (lean copy): bash tools/fix79_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX79_OUT:-$ROOT/build-fix79-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix79 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix79/Fix79Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
CORE="${FIX79_CORE:-$ROOT/app/src/main/java}/com/lulabs/consolu/core"
mapfile -t PURE < <(find "$CORE/net" "$CORE/cf" "$CORE/ssh" "$CORE/sftp" "$CORE/edit" -name '*.kt'; echo "$ROOT/test/jvm/edit/unit/FakeRemote.kt")
echo "core: $CORE (${#PURE[@]} files incl. FakeRemote.kt); shape source: ${FIX79_SRC:-$ROOT/app/src/main/java}; res: ${FIX79_RES:-$ROOT/app/src/main/res}"
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" ; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure source has no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} -cp "$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar" "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix79Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix79.src="${FIX79_SRC:-$ROOT/app/src/main/java}" -Dfix79.res="${FIX79_RES:-$ROOT/app/src/main/res}" -cp "$OUT/classes:$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar:$KSTDLIB" com.lulabs.consolu.fix79.Fix79TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX79 TESTS rc=$rc"
exit $rc
