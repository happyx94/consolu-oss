#!/usr/bin/env bash
# Consolu 1.2.42 vc89, lane C77-B: fix102 — NEXT_POST "emu39 forced History error not in the N11 title box": the Git
# Status / History failure card shows the N11 shape (fixed title + "What git said:" + git's words in a selectable mono box).
# A = GitErrorText.stateDetail rules (reached by reflection, so a CONTROL without the file compiles and FAILS row by row).
# B = GitActivity source rows (comments stripped first) + EN / 繁中 string rows.
#   FIX102_RULES=<GitErrorText.kt> (vc88 has none: pass a path that doesn't exist -> left out of the compile, group A fails)
#   FIX102_GIT=<GitActivity.kt> (CONTROL: the vc88 copy must fail group B)
# No socket, no android.* import (gate below).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${FIX102_OUT:-$ROOT/build-fix102-test}"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
RES="$ROOT/app/src/main/res"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix102 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run ${CONSOLU_RUN_ID:-local}"
RU="${FIX102_RULES:-$SRC/ui/git/model/GitErrorText.kt}"
GA="${FIX102_GIT:-$SRC/ui/git/GitActivity.kt}"
FILES=()
if [ -f "$RU" ]; then FILES+=("$RU"); echo "$(basename "$RU"): $RU"; echo "  sha256 $(sha256sum "$RU" | cut -c1-16)…"
  # 1.2.43 C78-B: GitErrorText now reads GitParser's memory bound + fallback words (core/ws → core/sftp SftpPaths)
  if grep -q '^import com.lulabs.consolu.core.ws' "$RU"; then FILES+=("$SRC"/core/ws/*.kt "$SRC/core/sftp/SftpPaths.kt"); echo "  + core/ws deps"; fi
else echo "ABSENT (left out of the compile; its rows must fail): $RU"; fi
if [ -f "$GA" ]; then echo "$(basename "$GA"): $GA"; echo "  sha256 $(sha256sum "$GA" | cut -c1-16)…"; else echo "ABSENT source-row file: $GA"; fi
for f in "${FILES[@]}" "$ROOT/test/jvm/fix102/Fix102Test.kt"; do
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
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "$ROOT/test/jvm/fix102/Fix102Test.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { head -20 "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix102.git="$GA" -Dfix102.en="$RES/values" -Dfix102.zh="$RES/values-zh-rTW" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.git.Fix102TestKt
