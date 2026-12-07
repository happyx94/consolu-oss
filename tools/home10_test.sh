#!/usr/bin/env bash
# Consolu 1.0 lane home10: pure-JVM test of ui/hosts/HostSearch.kt (search filter + pin rule), ui/glance/GlanceLogic.kt
# (HostLine.warnSpan N7, GlanceFmt.captionCommand), ui/workspace/ReconnectNote.kt (M12) and the p10h strings (EN = zh-TW),
# against core/model + core/ws (+ core/sftp/SftpPaths, as tools/glance05_test.sh).
# Locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-home10-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== home10 JVM test on $(hostname) $(uname -m)"
FILES=("$SRC/ui/hosts/HostSearch.kt" "$SRC/ui/hosts/HostsGlanceRules.kt" "$SRC/ui/glance/GlanceLogic.kt" "$SRC/ui/workspace/ReconnectNote.kt" "$SRC/core/sftp/SftpPaths.kt")
for f in "$SRC"/core/model/*.kt "$SRC"/core/ws/*.kt; do FILES+=("$f"); done
TEST="$ROOT/test/jvm/home10/Home10Test.kt"
for f in "${FILES[@]}" "$TEST"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source files + the test have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$TEST" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dp10h.res="$ROOT/app/src/main/res" -cp "$OUT/classes:$KSTDLIB" \
  com.lulabs.consolu.home10.Home10TestKt
