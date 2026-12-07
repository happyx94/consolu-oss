#!/usr/bin/env bash
# Consolu 1.2.16 lane fix75 (C49-B): "Changed on the server since you opened it" when the editor comes back — pure
# core/edit/ServerDrift + SaveEngine.peek/readNow on the edit suite's fake server, EditorActivity wiring by shape, strings.
#   Phase 1 - Fix75Test (Kotlin, no android.*): core/{net,cf,ssh,sftp,edit} + test/jvm/edit/unit/FakeRemote.kt.   Phase 2 - parity.
# Controls: FIX75_SRC=/path/to/older/tree FIX75_RES=/path/to/older/tree   (shape + strings must fail); FIX75_CORE=<vc62 java> compiles core from the vc62 copy (fails: no ServerDrift / peek).
# Remote (lean copy): bash tools/fix75_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX75_OUT:-$ROOT/build-fix75-test}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix75 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix75/Fix75Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
CORE="${FIX75_CORE:-$ROOT/app/src/main/java}/com/lulabs/consolu/core"
mapfile -t PURE < <(find "$CORE/net" "$CORE/cf" "$CORE/ssh" "$CORE/sftp" "$CORE/edit" -name '*.kt'; echo "$ROOT/test/jvm/edit/unit/FakeRemote.kt")
echo "core: $CORE (${#PURE[@]} files incl. FakeRemote.kt); shape source: ${FIX75_SRC:-$ROOT/app/src/main/java}; res: ${FIX75_RES:-$ROOT/app/src/main/res}"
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
echo "== 1 Fix75Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix75.src="${FIX75_SRC:-$ROOT/app/src/main/java}" -Dfix75.res="${FIX75_RES:-$ROOT/app/src/main/res}" -cp "$OUT/classes:$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar:$KSTDLIB" com.lulabs.consolu.fix75.Fix75TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX75 TESTS rc=$rc"
exit $rc
