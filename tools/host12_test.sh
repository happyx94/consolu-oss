#!/usr/bin/env bash
# Consolu 1.2 lane host12 (coordinator C31): host editor token titles break-safe at Largest, fx51 review NITs, typed-value
# Undo, sole-token preselect, IDN "Connects as" caption.
#   Phase 1 — Host12Test (Kotlin, no android.*): ui/hosts/BreakText.kt, HostIdn.kt, HostTokenChoice.kt against core/model,
#     plus the code shapes of HostEditActivity / VaultTab and the fx52_* string resources, read by path.
#   Phase 2 — string parity.
#   bash tools/host12_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on the boxes under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-host12-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== host12 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/host12/Host12Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt "$APP"/core/keys/*.kt; do PURE+=("$f"); done
PURE+=("$APP/ui/hosts/HostTokenChoice.kt" "$APP/ui/hosts/BreakText.kt" "$APP/ui/hosts/HostIdn.kt")
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
"$KOTLINC" -J-Xmx700m -cp "$JARS" "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Host12Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dhost12.src="$ROOT/app/src/main/java" -Dhost12.res="$ROOT/app/src/main/res" -Dhost12.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$JARS:$KSTDLIB" com.lulabs.consolu.host12.Host12TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "HOST12 TESTS rc=$rc"
exit $rc
