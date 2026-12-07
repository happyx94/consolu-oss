#!/usr/bin/env bash
# Consolu 1.1.1 lane fix50 (coordinator C30): E45-1 — Add host can pick a service token already saved in the Vault.
#   Phase 1 — Fix50Test (Kotlin, no android.*): ui/hosts/HostTokenChoice.kt against the real data layer (StoreBase, Vault,
#     Stores + core/model/*), plus the code shapes of HostEditActivity and the fx50_* string resources, read by path.
#   Phase 2 — string parity.
#   bash tools/fix50_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on the boxes under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix50-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix50 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix50/Fix50Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=()
for f in "$APP"/core/model/*.kt "$APP"/core/keys/*.kt; do PURE+=("$f"); done
PURE+=("$APP/data/StoreBase.kt" "$APP/data/Vault.kt" "$APP/data/Stores.kt" "$APP/ui/hosts/HostTokenChoice.kt")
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
echo "== 1 Fix50Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix50.src="$ROOT/app/src/main/java" -Dfix50.res="$ROOT/app/src/main/res" -Dfix50.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$JARS:$KSTDLIB" com.lulabs.consolu.fix50.Fix50TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX50 TESTS rc=$rc"
exit $rc
