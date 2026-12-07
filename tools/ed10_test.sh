#!/usr/bin/env bash
# Consolu lane ed10 (1.0 "Polish", dev-emu-vc36 O1): JVM test of core/edit/TabSet.kt (pure Kotlin) — the tab set Back to
# Hosts keeps per host. Lean submit (C19 addendum R1):
#   bash tools/ed10_test.sh
# (DiffResult.changeBlocks — 「2 處變更」 — is tested in the edit suite: test/jvm/edit/unit/ChangeBlocksTest.kt.)
# Small (2 files): locally it runs under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${ED10_OUT:-$ROOT/build-ed10-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== ed10 JVM test on $(hostname) $(uname -m)"
F="$SRC/core/edit/TabSet.kt"
for g in "$F"; do
  if grep -n -E '^import android\.' "$g"; then echo "GATE FAIL: android.* import in $g"; exit 1; fi
  echo "gate: $(basename "$g") has no android.* import; sha256 $(sha256sum "$g" | cut -c1-12)…"
done
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "$F" "$ROOT/test/jvm/ed10/TabSetTest.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
rc=0
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.core.edit.TabSetTestKt || rc=1
echo "== ed10 exit $rc"
exit $rc
