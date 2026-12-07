#!/usr/bin/env bash
# Consolu 1.2.39 vc86, lane C74-B: fix101 — test phone 1.2.38 P2k card pull (PullRules.filterPullable / downDeclined + FilesActivity
# and PullRefresh source rows), the Hosts row long-press that connected (HoldRules + HostsTab source row) and rev-vc85
# NIT-3 (TabRules.rootUpgrade + EditorActivity source row). Same layout as tools/fix100_test.sh.
# The test reaches every NEW function by reflection, so a CONTROL with the vc85 copies compiles and FAILS row by row:
#   FIX101_PULL=<PullRules.kt>  FIX101_TABS=<TabRules.kt>  FIX101_HOLD=<HoldRules.kt> (vc85 has none: pass a path that
#   doesn't exist -> that file is left out of the compile and group B fails)
#   FIX101_FILES=<FilesActivity.kt>  FIX101_FILESUI=<FilesUi.kt>  FIX101_HOSTS=<HostsTab.kt>  FIX101_EDITOR=<EditorActivity.kt>
#   (source rows; CONTROL: the vc85 copies must fail them)
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX101_OUT:-$ROOT/build-fix101-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix101 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
PR="${FIX101_PULL:-$SRC/ui/files/PullRules.kt}"
TR="${FIX101_TABS:-$SRC/ui/edit/TabRules.kt}"
HR="${FIX101_HOLD:-$SRC/ui/kit/HoldRules.kt}"
FA="${FIX101_FILES:-$SRC/ui/files/FilesActivity.kt}"
FU="${FIX101_FILESUI:-$SRC/ui/files/FilesUi.kt}"
HT="${FIX101_HOSTS:-$SRC/ui/hosts/HostsTab.kt}"
ED="${FIX101_EDITOR:-$SRC/ui/edit/EditorActivity.kt}"
GV="${FIX101_GLANCE:-$SRC/ui/glance/GlanceViews.kt}"  # 1.2.40 C75-B: group D source row (Glance trail ≤ 2 lines)
FILES=()
for f in "$PR" "$TR" "$HR"; do
  if [ -f "$f" ]; then FILES+=("$f"); echo "$(basename "$f"): $f"; echo "  sha256 $(sha256sum "$f" | cut -c1-16)…"
  else echo "ABSENT (left out of the compile; its rows must fail): $f"; fi
done
for f in "$FA" "$FU" "$HT" "$ED" "$GV"; do
  if [ -f "$f" ]; then echo "$(basename "$f"): $f"; echo "  sha256 $(sha256sum "$f" | cut -c1-16)…"; else echo "ABSENT source-row file: $f"; fi
done
for f in "${FILES[@]}" "$ROOT/test/jvm/fix101/Fix101Test.kt"; do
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
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix101/Fix101Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix101.files="$FA" -Dfix101.filesui="$FU" -Dfix101.hosts="$HT" -Dfix101.editor="$ED" -Dfix101.glance="$GV" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.files.Fix101TestKt
