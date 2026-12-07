#!/usr/bin/env bash
# Consolu 1.2.37 vc84, lane C72-B: fix99 — rev-vc83 NIT-3 (Hosts glance line picks by its drawn width, HostLine.pickFit),
# NIT-4 (HostLine's CJK test vs a Unicode-block oracle over every BMP char), phone report 1.2.36 row 12 (SelLog `sel:` lines)
# and dev-emu-vc42 N-2 (RecentRules.noteOpen). Same layout as tools/fix98_test.sh.
#   FIX99_SRC=<GlanceLogic.kt> runs the suite against another copy (CONTROL: vc83's has no pickFit, so it must not compile).
#   FIX99_RECENT=<RecentRules.kt> likewise for the Recent rule.
# Remote (lean copy): bash tools/fix99_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX99_OUT:-$ROOT/build-fix99-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix99 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
GL="${FIX99_SRC:-$SRC/ui/glance/GlanceLogic.kt}"
RR="${FIX99_RECENT:-$SRC/ui/edit/recent/RecentRules.kt}"
ED="${FIX99_EDITOR:-$SRC/ui/edit/EditorActivity.kt}" # C72-F: group E reads it as text (rev-vc84 NIT-1)
echo "editor: $ED"; echo "  sha256 $(sha256sum "$ED" | cut -c1-16)…"
echo "glance: $GL"; echo "  sha256 $(sha256sum "$GL" | cut -c1-16)…"
echo "recent: $RR"; echo "  sha256 $(sha256sum "$RR" | cut -c1-16)…"
FILES=("$GL" "$RR" "$SRC/core/edit/RecentFiles.kt" "$SRC/ui/edit/SelLog.kt" "$SRC/core/sftp/SftpPaths.kt")
for f in "$SRC"/core/model/*.kt "$SRC"/core/ws/*.kt; do FILES+=("$f"); done
for f in "${FILES[@]}" "$ROOT/test/jvm/fix99/Fix99Test.kt"; do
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
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix99/Fix99Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dp5g.res="$ROOT/app/src/main/res" -Dfix99.editor="$ED" -cp "$OUT/classes:$KSTDLIB" \
  com.lulabs.consolu.ui.glance.Fix99TestKt
