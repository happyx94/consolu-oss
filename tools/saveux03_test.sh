#!/usr/bin/env bash
# Consolu lane saveux03: JVM test of the save flow's pure rules (ui/edit/save/SaveLogic.kt + SaveRules.kt) against the REAL
# core/edit SaveEngine on the edit suite's fake server (test/jvm/edit/unit/FakeRemote.kt, compiled alongside, not copied):
# every conflict sentence → reason → plan; owner/mode drift → a normal save goes through; Recheck == the engine's
# POST_CHECK (OK / FAILED / not available / sudo refused / timeout / override); RestoreRules; BackupRead gates; statItems /
# checkTiming / serviceName.
# Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-saveux03-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
export LC_ALL=C.UTF-8 LANG=C.UTF-8
echo "== saveux03 JVM test on $(hostname) $(uname -m) $(date -u +%FT%TZ) run=${CONSOLU_RUN_ID:-local}"
PURE=("$SRC/ui/edit/save/SaveLogic.kt" "$SRC/ui/edit/save/SaveRules.kt")
for f in "${PURE[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#PURE[@]} pure save files, no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"; HEAP="${KOTLIN_HEAP:-1200m}"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 900 7 || { echo "kotlinc lock busy" >&2; exit 3; }; HEAP=700m
fi
mapfile -t KT < <(
  find "$SRC/core/net" "$SRC/core/cf" "$SRC/core/ssh" "$SRC/core/sftp" "$SRC/core/edit" -name '*.kt'
  printf '%s\n' "${PURE[@]}" "$ROOT/test/jvm/edit/unit/FakeRemote.kt"
  find "$ROOT/test/jvm/saveux03" -name '*.kt'
)
echo "kotlinc: ${#KT[@]} files"
T=$(date +%s)
"$KOTLINC" -J-Xmx$HEAP "${KT[@]}" -classpath "$JARS" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" \
  > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
RC=0
for main in $(cd "$OUT/classes" && find . -path './com/lulabs/consolu/saveux03test/*' -name '*TestKt.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort); do
  echo "-- $main"
  "$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/classes:$JARS:$KSTDLIB" "$main" || RC=1
done
echo "exit $RC"
exit $RC
