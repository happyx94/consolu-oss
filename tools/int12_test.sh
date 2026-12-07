#!/usr/bin/env bash
# Consolu 1.2 lane int12 (coordinator C31): the cross-lane REQUESTs (misc12 O-1 call sites, term12 N8 find-bar keys,
# host12 R-1 Access hostname IDN → ASCII, R-2 connect-sheet "Connects as", term12 REQUEST 3 keep-IME menu row).
#   Phase 1 — Int12Test (Kotlin, no android.*): term/KeyRouting.java (javac), core/cf/AccessHost.kt, ui/hosts/HostIdn.kt +
#     BreakText.kt against core/model, ui/sessions/SessionCardRules.kt, plus the code shapes of the call sites, read by path.
#   Phase 2 — string parity.
#   bash tools/int12_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-int12-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== int12 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/int12/Int12Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt "$APP"/core/keys/*.kt; do PURE+=("$f"); done
PURE+=("$APP/core/cf/AccessHost.kt" "$APP/ui/hosts/HostIdn.kt" "$APP/ui/hosts/BreakText.kt" "$APP/ui/sessions/SessionCardRules.kt")
JPURE=("$APP/term/KeyRouting.java")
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
echo "== 1 Int12Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dint12.src="$ROOT/app/src/main/java" \
  -cp "$OUT/classes:$OUT/jclasses:$JARS:$KSTDLIB" com.lulabs.consolu.int12.Int12TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "INT12 TESTS rc=$rc"
exit $rc
