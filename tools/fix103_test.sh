#!/usr/bin/env bash
# Consolu 1.2.43 vc90, lane C78-B: fix103 — phone report 1.2.42 finding 1 (core/ws/Git.kt MAX_TEXT = 400 cut git's text before
# GitErrorText's 16-line / 1,200-char rule, so the 「…」 never showed) + rev-vc89 NIT-5 (CSI dropped) + NIT-2 (Consolu's own
# fallback words shown as a localized body). End to end: GitParser.errorOf → GitProbe.Error.text → GitErrorText.stateDetail.
#   FIX103_PARSER=<Git.kt>        (CONTROL: the vc89 copy)
#   FIX103_RULES=<GitErrorText.kt> (CONTROL: the vc89 copy)
#   FIX103_ACTIVITY=<GitActivity.kt>, FIX103_EN / FIX103_ZH=<p5t_strings.xml> (source rows; CONTROL: vc89 copies)
# No socket, no android.* import (gate below). Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX103_OUT:-$ROOT/build-fix103-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
RES="$ROOT/app/src/main/res"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix103 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
GP="${FIX103_PARSER:-$SRC/core/ws/Git.kt}"
RU="${FIX103_RULES:-$SRC/ui/git/model/GitErrorText.kt}"
GA="${FIX103_ACTIVITY:-$SRC/ui/git/GitActivity.kt}"
EN="${FIX103_EN:-$RES/values/p5t_strings.xml}"
ZH="${FIX103_ZH:-$RES/values-zh-rTW/p5t_strings.xml}"
FILES=("$GP" "$RU")
for f in "$SRC"/core/ws/*.kt; do [ "$(basename "$f")" = Git.kt ] || FILES+=("$f"); done
FILES+=("$SRC/core/sftp/SftpPaths.kt")
for f in "$GP" "$RU" "$GA" "$EN" "$ZH"; do echo "$(basename "$f"): $f"; echo "  sha256 $(sha256sum "$f" | cut -c1-16)…"; done
for f in "${FILES[@]}" "$ROOT/test/jvm/fix103/Fix103Test.kt"; do
  if grep -n -E '^import android\.|ServerSocket|Socket\(|127\.0\.0\.1|localhost|getLoopbackAddress' "$f"; then echo "GATE FAIL: android.* import or socket text in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source files + the test have no android.* import and no socket text"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix103/Fix103Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix103.parser="$GP" -Dfix103.activity="$GA" -Dfix103.en="$EN" -Dfix103.zh="$ZH" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.git.Fix103TestKt
