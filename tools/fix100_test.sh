#!/usr/bin/env bash
# Consolu 1.2.38 vc85, lane C73-B: fix100 — phone report 1.2.37 B2 (Files viewer failure screen: ViewerFail + FileViewer
# source rows), the Recent touch for an already-open file (RecentRules.noteSwitch + EditorActivity source row) and P2's pull
# diagnostics (PullRules.declined + PullRefresh source row). Same layout as tools/fix99_test.sh.
#   FIX100_VIEWERFAIL=<ViewerFail.kt>  CONTROL: vc84 has none (pass a stub path that doesn't exist -> must fail).
#   FIX100_RECENT=<RecentRules.kt>     CONTROL: vc84's has no noteSwitch, so it must not compile.
#   FIX100_PULL=<PullRules.kt>         CONTROL: vc84's has no declined, so it must not compile.
#   FIX100_VIEWER / FIX100_EDITOR / FIX100_FILESUI = the source-row files (CONTROL: the vc84 copies must fail those rows).
# Remote (lean copy): bash tools/fix100_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX100_OUT:-$ROOT/build-fix100-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix100 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
VF="${FIX100_VIEWERFAIL:-$SRC/ui/files/model/ViewerFail.kt}"
RR="${FIX100_RECENT:-$SRC/ui/edit/recent/RecentRules.kt}"
PR="${FIX100_PULL:-$SRC/ui/files/PullRules.kt}"
FV="${FIX100_VIEWER:-$SRC/ui/files/FileViewer.kt}"
ED="${FIX100_EDITOR:-$SRC/ui/edit/EditorActivity.kt}"
FU="${FIX100_FILESUI:-$SRC/ui/files/FilesUi.kt}"
for f in "$VF" "$RR" "$PR" "$FV" "$ED" "$FU"; do
  if [ ! -f "$f" ]; then echo "MISSING $f"; echo "COMPILE FAILED (missing source)"; exit 1; fi
  echo "$(basename "$f"): $f"; echo "  sha256 $(sha256sum "$f" | cut -c1-16)…"
done
FILES=("$VF" "$RR" "$PR" "$SRC/core/edit/RecentFiles.kt")
for f in "${FILES[@]}" "$ROOT/test/jvm/fix100/Fix100Test.kt"; do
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
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix100/Fix100Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix100.viewer="$FV" -Dfix100.editor="$ED" -Dfix100.filesui="$FU" -cp "$OUT/classes:$KSTDLIB" \
  com.lulabs.consolu.ui.files.Fix100TestKt
