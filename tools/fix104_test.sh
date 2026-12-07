#!/usr/bin/env bash
# Consolu 1.2.44 vc91, lane C79-B: fix104 — phone report 1.2.43 R5 (re-opening an already-open file did not re-stamp it at the
# top of Recent, root tab after the editor was closed by ← Back). Model rows over the real RecentFiles / RecentRules / TabRules /
# TabSet + truth tables of the two new rules (reflection) + EditorActivity / EditorLauncher / WorkspaceNav source rows.
#   FIX104_RECENT=<RecentRules.kt>   (CONTROL: the vc90 copy)
#   FIX104_TABRULES=<TabRules.kt>    (CONTROL: the vc90 copy)
#   FIX104_EDITOR=<EditorActivity.kt>, FIX104_LAUNCHER=<EditorLauncher.kt>, FIX104_NAV=<WorkspaceNav.kt> (source rows)
# No socket, no android.* import (gate below). Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX104_OUT:-$ROOT/build-fix104-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix104 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
RR="${FIX104_RECENT:-$SRC/ui/edit/recent/RecentRules.kt}"
TR="${FIX104_TABRULES:-$SRC/ui/edit/TabRules.kt}"
ED="${FIX104_EDITOR:-$SRC/ui/edit/EditorActivity.kt}"
LA="${FIX104_LAUNCHER:-$SRC/ui/edit/EditorLauncher.kt}"
NV="${FIX104_NAV:-$SRC/ui/workspace/WorkspaceNav.kt}"
FILES=("$SRC/core/edit/RecentFiles.kt" "$SRC/core/edit/TabSet.kt" "$RR" "$TR")
for f in "$RR" "$TR" "$ED" "$LA" "$NV"; do echo "$(basename "$f"): $f"; echo "  sha256 $(sha256sum "$f" | cut -c1-16)…"; done
for f in "${FILES[@]}" "$ROOT/test/jvm/fix104/Fix104Test.kt"; do
  if grep -n -E '^import android\.|ServerSocket|Socket\(|127\.0\.0\.1|localhost|getLoopbackAddress|::1' "$f"; then echo "GATE FAIL: android.* import or socket text in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source files + the test have no android.* import and no socket text"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix104/Fix104Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix104.editor="$ED" -Dfix104.launcher="$LA" -Dfix104.nav="$NV" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.edit.Fix104TestKt
