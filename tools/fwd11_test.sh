#!/usr/bin/env bash
# Consolu 1.1 lane fwd11 (coordinator C29): Settings › Port forwards — the global port-forwards list (UX10-12 remainder).
#   Phase 1 — Fwd11Test (JVM, no android.*): ForwardListRules (grouping, state/control mapping, held hosts, labels, signature,
#     summary, empty states) + Names + core/model, and the call-site shapes of ForwardListActivity / SettingsActivity /
#     ForwardsSheet / the manifest element (server safety: start/stop only from the switch, connect only through flow.connect).
#   Phase 2 — string parity (tools/parity_check.py).
#   bash tools/fwd11_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fwd11-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fwd11 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fwd11/Fwd11Test.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
PURE=("$APP/ui/forwards/ForwardListRules.kt" "$APP/ui/files/model/Names.kt")
for f in "$APP"/core/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in the test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$APP/ui/forwards/ForwardListRules.kt"; then echo "GATE FAIL: android reference in ForwardListRules"; exit 1; fi
echo "gate: the test and its ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fwd11Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfwd11.src="$ROOT/app/src/main/java" -Dfwd11.res="$ROOT/app/src/main/res" \
  -Dfwd11.manifest="$ROOT/app/src/main/AndroidManifest.xml" -Dfwd11.test="$ROOT/test/jvm" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fwd11.Fwd11TestKt || rc=1
echo "== 2 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FWD11 TESTS rc=$rc"
exit $rc
