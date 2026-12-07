#!/usr/bin/env bash
# Consolu 1.2.36 vc83, lane C71-B: fix98 — the Hosts card's mono line shrinks each space that touches a CJK word
# (NEXT_POST_1.0 vc43b 「2  個失敗」 / 「磁碟  85%」 wide gaps): HostLine.cjkGaps + GAP_SCALE in ui/glance/GlanceLogic.kt, checked
# on every variant of the shipped EN + zh-TW line (p5g XML). Same layout as tools/glance05_test.sh.
#   FIX98_SRC=<GlanceLogic.kt> runs the suite against another copy (CONTROL: vc82's has no cjkGaps, so it must not compile).
# Remote (lean copy): bash tools/fix98_test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX98_OUT:-$ROOT/build-fix98-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix98 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
GL="${FIX98_SRC:-$SRC/ui/glance/GlanceLogic.kt}"
echo "glance: $GL"; echo "  sha256 $(sha256sum "$GL" | cut -c1-16)…"
FILES=("$GL" "$SRC/core/sftp/SftpPaths.kt")
for f in "$SRC"/core/model/*.kt "$SRC"/core/ws/*.kt; do FILES+=("$f"); done
for f in "${FILES[@]}" "$ROOT/test/jvm/fix98/Fix98Test.kt"; do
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
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix98/Fix98Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dp5g.res="$ROOT/app/src/main/res" -cp "$OUT/classes:$KSTDLIB" \
  com.lulabs.consolu.ui.glance.Fix98TestKt
