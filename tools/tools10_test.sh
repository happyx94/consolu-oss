#!/usr/bin/env bash
# Consolu 1.0 lane tools10: JVM tests of the Find / Git / Logs 1.0 changes (M9 combined diff, N-1 symlink display, NIT 1/2 logs)
# over the same sources as tools05_test.sh (ui/{find,git,logs}/model + core/ws + their deps). Tests: test/jvm/tools10/*.kt.
# Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-tools10-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== tools10 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
FILES=()
for f in "$SRC"/ui/find/model/*.kt "$SRC"/ui/git/model/*.kt "$SRC"/ui/logs/model/*.kt; do FILES+=("$f"); done
for f in "${FILES[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} model files, no android.* import"
DEPS=("$SRC"/core/ws/*.kt "$SRC/core/sftp/SftpPaths.kt" "$SRC/core/sftp/RemoteFs.kt"
      "$SRC/core/edit/LineDiff.kt" "$SRC/core/edit/TextCodec.kt" "$SRC/core/edit/EditTypes.kt" "$SRC/core/edit/Validators.kt")
for f in "${DEPS[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "DEP FAIL: android.* import in $f"; exit 1; fi
done
TESTS=("$ROOT"/test/jvm/tools10/*.kt)
echo "tests: $(for f in "${TESTS[@]}"; do basename "$f"; done | tr '\n' ' ')"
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
echo "== tools10 rc=$RC"
exit $RC
