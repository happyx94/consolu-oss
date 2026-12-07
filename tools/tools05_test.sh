#!/usr/bin/env bash
# Consolu 0.5 lane tools05: JVM test of the Find / Git / Logs screens' pure logic (ui/find/model, ui/git/model,
# ui/logs/model) over ws-core05's core/ws (+ core/sftp SftpPaths, core/edit LineDiff), with the W-8 perf numbers.
# Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-tools05-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== tools05 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
FILES=()
for f in "$SRC"/ui/find/model/*.kt "$SRC"/ui/git/model/*.kt "$SRC"/ui/logs/model/*.kt; do FILES+=("$f"); done
# the screen models must stay android-free
for f in "${FILES[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} model files, no android.* import: $(for f in "${FILES[@]}"; do basename "$f"; done | tr '\n' ' ')"
# LineDiff → TextCodec → EditTypes (→ core.sftp.RemoteEntry in RemoteFs.kt; ReloadSpec/ValidatorSpec in Validators.kt).
DEPS=("$SRC"/core/ws/*.kt "$SRC/core/sftp/SftpPaths.kt" "$SRC/core/sftp/RemoteFs.kt"
      "$SRC/core/edit/LineDiff.kt" "$SRC/core/edit/TextCodec.kt" "$SRC/core/edit/EditTypes.kt" "$SRC/core/edit/Validators.kt")
for f in "${DEPS[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "DEP FAIL: android.* import in $f"; exit 1; fi
done
echo "deps: $(for f in "${DEPS[@]}"; do basename "$f"; done | tr '\n' ' ')"
TESTS=("$ROOT"/test/jvm/tools05/*.kt)
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "${DEPS[@]}" "${TESTS[@]}" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
RC=0
for main in $(cd "$OUT/classes" && find . -name '*TestKt.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort); do
  echo "-- $main"
  "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" "$main" || RC=1
done
echo "== tools05 rc=$RC"
exit $RC
