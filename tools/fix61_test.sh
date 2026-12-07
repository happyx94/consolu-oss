#!/usr/bin/env bash
# Consolu 1.2.8 lane fix61 (C41-B): the vc54 follow-ups (zh reconnect spacing + divider, Esc back to the find-bar control,
# generic Client ID hint, invisible chars stripped on save, no break inside an xn-- label, 8 s typed-undo snack, rev-vc54b
# NIT-1..5).
#   Phase 1 — Fix61Test (Kotlin, no android.*): term/KeyRouting.java (javac), ui/hosts/HostIdn.kt, HostText.kt,
#     BreakText.kt, core/model (QuickConnect for HostIdn), plus the code shapes of the call sites and the strings, by path.
#   Phase 2 — string parity.
#   bash tools/fix61_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix61-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix61 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
TEST="$ROOT/test/jvm/fix61/Fix61Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt "$APP"/core/keys/*.kt; do PURE+=("$f"); done
PURE+=("$APP/ui/hosts/HostIdn.kt" "$APP/ui/hosts/HostText.kt" "$APP/ui/hosts/BreakText.kt")
JPURE=("$APP/term/KeyRouting.java" "$APP/term/KeyFocus.java") # fix63 (C41-D): UpLatch.swallowDown
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}" "${JPURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its $(( ${#PURE[@]} + ${#JPURE[@]} )) pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" "${JPURE[@]}" > "$OUT/javac.log" 2>&1 \
  || { cat "$OUT/javac.log"; echo "COMPILE FAILED (javac)"; exit 1; }
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
"$KOTLINC" -J-Xmx700m -cp "$OUT/jclasses:$JARS" "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix61Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix61.src="$ROOT/app/src/main/java" -Dfix61.res="$ROOT/app/src/main/res" -Dfix61.root="$ROOT" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.fix61.Fix61TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX61 TESTS rc=$rc"
exit $rc
