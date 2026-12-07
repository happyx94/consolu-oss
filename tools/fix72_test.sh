#!/usr/bin/env bash
# Consolu 1.2.15 lane fix72 (C48-B): config-file editing over SFTP — nginx site files named after their domain get nginx
# colours (EditLang), and the "Replaced N" snackbar after Replace all gets an Undo (EditorBack.replaceUndoOk + EditorActivity).
#   Phase 1 - Fix72Test (Kotlin, no android.*): ui/edit/EditLang.kt + ui/edit/EditorBack.kt, plus code shapes by path.
#   Phase 2 - string parity.
# Control: FIX72_LANG=<vc61 copy>/java/com/lulabs/consolu/ui/edit/EditLang.kt FIX72_SRC=<vc61 copy>/java bash tools/fix72_test.sh
#   (site + shape must fail there; keep + undo pass by design — undo always compiles the new EditorBack).
# Remote (lean copy): bash tools/fix72_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix72-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix72 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix72/Fix72Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
PURE+=("${FIX72_LANG:-$APP/ui/edit/EditLang.kt}")
PURE+=("$APP/ui/edit/EditorBack.kt")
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
echo "== 1 Fix72Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix72.src="${FIX72_SRC:-$ROOT/app/src/main/java}" -Dfix72.res="${FIX72_RES:-$ROOT/app/src/main/res}" -Dfix72.root="$ROOT" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.fix72.Fix72TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX72 TESTS rc=$rc"
exit $rc
