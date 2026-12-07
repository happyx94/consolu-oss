#!/usr/bin/env bash
# Consolu lane nav03 (RC14-E03): JVM test of ui/edit/recent/RecentRules.kt with core/edit/RecentFiles.kt (pure Kotlin).
# Small (3 files): locally it runs under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-nav03-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== nav03 JVM test on $(hostname) $(uname -m)"
for f in "$SRC/ui/edit/recent/RecentRules.kt" "$SRC/core/edit/RecentFiles.kt"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: RecentRules.kt + RecentFiles.kt have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "$SRC/ui/edit/recent/RecentRules.kt" "$SRC/core/edit/RecentFiles.kt" "$ROOT/test/jvm/nav03/RecentRulesTest.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.edit.recent.RecentRulesTestKt
