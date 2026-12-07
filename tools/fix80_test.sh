#!/usr/bin/env bash
# Consolu 1.2.18 vc65, lane C52-B: fix80 (deleted host's Files settings + startup sweep, editor banner pick incl. NIT-3,
# banner fit at the Largest text size, Check syntax + Go to line N from a failed local check).
#   Phase 1 - Fix80Test (Kotlin, no android.*): the four pure files ui/files/FilesPrefsRules.kt, ui/edit/{EditorBannerRules,
#   BannerFit,ErrorJump}.kt from the CURRENT tree.   Phase 2 - parity.
# Control: FIX80_SRC=/path/to/older/tree FIX80_RES=/path/to/older/tree   (behaviour groups still pass on the current pure files; every shape check reads the vc64 copy and fails as counts).
# C52-B2: phase 3 "nit2" (rev-vc65 NIT-2 corrupt-hosts.json sweep) compiles FIX80_NIT2_PURE (default the current
#   FilesPrefsRules.kt); control = the pre-B2 vc65 copy (an older source tree).
# Remote (lean copy): bash tools/fix80_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX80_OUT:-$ROOT/build-fix80-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix80 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix80/Fix80Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/files/FilesPrefsRules.kt" "$APP/ui/edit/EditorBannerRules.kt" "$APP/ui/edit/BannerFit.kt" "$APP/ui/edit/ErrorJump.kt")
echo "pure: ${#PURE[@]} files (current tree); shape source: ${FIX80_SRC:-$ROOT/app/src/main/java}; res: ${FIX80_RES:-$ROOT/app/src/main/res}"
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" ; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure source has no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-900m} "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
# C52-B2 phase 3 (rev-vc65 NIT-2): Fix80Nit2 against FIX80_NIT2_PURE (default: the current FilesPrefsRules.kt; control: the
# pre-B2 copy an older source tree).
NIT2_PURE="${FIX80_NIT2_PURE:-$APP/ui/files/FilesPrefsRules.kt}"
mkdir -p "$OUT/classes3"
echo "nit2 pure: $NIT2_PURE"
# C53-B (rev-vc65b NIT-1): Fix80Nit2 drives the REAL data/StoreBase.kt JsonListStore (HostStore on a temp folder), so the
# data layer compiles in too (the same set power_test.sh compiles: core/model, core/keys, core/power + 5 data files).
NIT2_DATA=("$APP/data/StoreBase.kt" "$APP/data/Vault.kt" "$APP/data/Stores.kt" "$APP/data/SnippetStore.kt" "$APP/data/BackupIo.kt")
mapfile -t NIT2_CORE < <(find "$APP/core/model" "$APP/core/keys" "$APP/core/power" -name '*.kt' | sort)
if grep -n -E '^import android\.' "${NIT2_DATA[@]}" "${NIT2_CORE[@]}"; then echo "GATE FAIL: android.* import in the nit2 data layer"; exit 1; fi
echo "nit2 data layer: ${#NIT2_DATA[@]} data + ${#NIT2_CORE[@]} core files (real JsonListStore)"
NIT2_CP="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "$NIT2_PURE" "${NIT2_DATA[@]}" "${NIT2_CORE[@]}" "$ROOT/test/jvm/fix80/nit2/Fix80Nit2.kt" -classpath "$NIT2_CP" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes3" > "$OUT/kotlinc3.log" 2>&1 \
  || { cat "$OUT/kotlinc3.log"; echo "COMPILE FAILED (phase 3)"; exit 1; }
exec 7>&-
rc=0
echo "== 1 Fix80Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix80.src="${FIX80_SRC:-$ROOT/app/src/main/java}" -Dfix80.res="${FIX80_RES:-$ROOT/app/src/main/res}" -cp "$OUT/classes:$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar:$KSTDLIB" com.lulabs.consolu.fix80.Fix80TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "== 3 nit2 (C52-B2, rev-vc65 NIT-2)"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes3:$NIT2_CP:$KSTDLIB" com.lulabs.consolu.fix80n2.Fix80Nit2Kt || rc=1
echo "FIX80 TESTS rc=$rc"
exit $rc
