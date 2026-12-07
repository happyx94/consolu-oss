#!/usr/bin/env bash
# Consolu lane keys04 (0.4 P-10 + fix19 R-1): JVM test of the hardware-keyboard shortcut rules and tables
# (ui/kit/Chords.kt, ui/kit/ChordSets.kt) and the shared Enter gate (ui/kit/EnterGate.kt, ui/kit/FieldEnter.kt), plus
# structural checks of the Android side (Fields.kt uses only FieldEnter.shared; Stage.kt hooks; label resources).
# Small: locally under flock /tmp/consolu-local-jvm.lock (C08 14:40) with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-keys04-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== keys04 JVM test on $(hostname) $(uname -m)"
FILES=("$SRC/ui/kit/EnterGate.kt" "$SRC/ui/kit/FieldEnter.kt" "$SRC/ui/kit/Chords.kt" "$SRC/ui/kit/ChordSets.kt")
for f in "${FILES[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: ${#FILES[@]} source files, no android.* import: $(for f in "${FILES[@]}"; do basename "$f"; done | tr '\n' ' ')"

# ---- structural checks (grep; counted, any FAIL fails the run)
SP=0; SF=0
sc() { if eval "$2"; then SP=$((SP+1)); echo "[PASS] struct: $1"; else SF=$((SF+1)); echo "[FAIL] struct: $1"; fi; }
FIELDS="$SRC/ui/kit/Fields.kt"; STAGE="$SRC/ui/kit/Stage.kt"; SHORT="$SRC/ui/kit/Shortcuts.kt"
sc "R-1: Fields.kt constructs no EnterGate of its own" '[ "$(grep -c "EnterGate(" "$FIELDS")" = 0 ]'
sc "R-1: Fields.kt uses FieldEnter.shared 3x (default listener, ime(), SearchBar)" '[ "$(grep -c "FieldEnter.shared" "$FIELDS" | tr -d " ")" -ge 3 ]'
sc "R-1: FieldEnter.kt defines one shared gate" '[ "$(grep -c "val shared = EnterGate(repeats = false)" "$SRC/ui/kit/FieldEnter.kt")" = 1 ]'
sc "Stage owns one Shortcuts" 'grep -q "val keys = Shortcuts(this)" "$STAGE"'
sc "Stage pre-IME hook" 'grep -q "if (keys.preIme(event)) return true" "$STAGE"'
sc "Stage dispatchFromActivity hook" 'grep -q "return keys.dispatch(event) { e -> dispatchNormal(e, normal) }" "$STAGE"'
sc "Shortcuts provide() + KeyboardShortcutInfo" 'grep -q "fun provide(data: MutableList<KeyboardShortcutGroup>?)" "$SHORT" && grep -q "KeyboardShortcutInfo(" "$SHORT"'
echo "structural: $SP/$((SP+SF)) passed"

TESTS=("$ROOT"/test/jvm/keys04/*.kt)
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
[ "$SF" = 0 ] || RC=1
for main in $(cd "$OUT/classes" && find . -name '*TestKt.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort); do
  echo "-- $main"
  "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" "$main" "$ROOT" || RC=1
done
echo "== keys04 exit $RC"
exit $RC
