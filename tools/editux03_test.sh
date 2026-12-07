#!/usr/bin/env bash
# Consolu lane editux03: JVM test of the editor screen's pure rules (ui/edit/KeyRowLayout.kt, ui/edit/EditorBack.kt,
# and the drafts rules under ui/edit/drafts/ once present).
# Small: locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-editux03-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== editux03 JVM test on $(hostname) $(uname -m)"
FILES=("$SRC/ui/edit/KeyRowLayout.kt" "$SRC/ui/edit/EditorBack.kt")
# fix18 (additive): the pure Enter gate (ui/kit/EnterGate.kt) used by the editor find bar and ui/kit/Fields.kt
if [ -f "$SRC/ui/kit/EnterGate.kt" ]; then FILES+=("$SRC/ui/kit/EnterGate.kt"); fi
# fix19 (additive): the pure FieldRow Enter rules (ui/kit/FieldEnter.kt, uses EnterGate) used by ui/kit/Fields.kt
if [ -f "$SRC/ui/kit/FieldEnter.kt" ]; then FILES+=("$SRC/ui/kit/FieldEnter.kt"); fi
# fix19 (additive): the pure "ended Files screen follows its host's live session" rule (ui/files/model/FilesFollow.kt)
if [ -f "$SRC/ui/files/model/FilesFollow.kt" ]; then FILES+=("$SRC/ui/files/model/FilesFollow.kt"); fi
# fix20-host (additive): the sealed page's integrity flag (review-sec NIT-2) and the open-survives-a-reconnect rule (drops04 F1)
for f in "$SRC/ui/edit/web/BundleCheck.kt" "$SRC/ui/edit/OpenRetry.kt"; do if [ -f "$f" ]; then FILES+=("$f"); fi; done
if [ -d "$SRC/ui/edit/drafts" ]; then
  while IFS= read -r f; do FILES+=("$f"); done < <(grep -L -E '^import android\.' "$SRC"/ui/edit/drafts/*.kt | sort)
fi
for f in "${FILES[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source files, no android.* import: $(for f in "${FILES[@]}"; do basename "$f"; done | tr '\n' ' ')"
TESTS=("$ROOT"/test/jvm/editux03/*.kt)
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${FILES[@]}" "${TESTS[@]}" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
RC=0
for main in $(cd "$OUT/classes" && find . -name '*TestKt.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort); do
  echo "-- $main"
  "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" "$main" || RC=1
done
exit $RC
