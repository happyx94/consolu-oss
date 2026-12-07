#!/usr/bin/env bash
# Consolu lane ime05 (0.5, NEXT_0.5 P02-W): JVM test of the editor's InputConnection guard core (ui/edit/web/ImeGuard.kt)
# plus structural "seal" checks of ui/edit/web/SealedWebView.kt (the Android wrapper can't run on the JVM: its shape is
# checked here instead) and the Android constants the core mirrors (javap on the SDK's android.jar).
# Small: on a build host under /tmp/pg-heavy.lock; locally under /tmp/consolu-kotlinc.lock with -J-Xmx700m.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="${IME05_OUT:-$ROOT/build-ime05}" # IME05_OUT=<dir> to keep the output elsewhere
SRC="$ROOT/app/src/main/java/$PKG_PATH"
GUARD="$SRC/ui/edit/web/ImeGuard.kt"
SWV="$SRC/ui/edit/web/SealedWebView.kt"
BEFORE="$ROOT/test/fixtures/ime05/SealedWebView.before.kt"
BEFORE_SHA="ff8f404d9f9166cf3cead5075e772ee10d62ebaf5237e0a4af2fcaed8de503f6"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== ime05 JVM test on $(hostname) $(uname -m)"
echo "ImeGuard.kt sha256 $(sha256sum "$GUARD" | cut -c1-64)"
echo "SealedWebView.kt sha256 $(sha256sum "$SWV" | cut -c1-64)"

SP=0; SF=0
sc() { if eval "$2"; then SP=$((SP+1)); echo "[PASS] struct: $1"; else SF=$((SF+1)); echo "[FAIL] struct: $1"; fi; }
cnt() { grep -c -E -- "$1" "$2" || true; }

# ---- the pure core
sc "ImeGuard.kt imports no android.*" '[ "$(cnt "^import android\." "$GUARD")" = 0 ]'
sc "ImeGuard.kt: the only function taking text is isEnterText (yes/no)" \
   '[ "$(cnt "fun [A-Za-z]+\([^)]*(CharSequence|String)" "$GUARD")" = 1 ] && grep -q "fun isEnterText(text: CharSequence?): Boolean" "$GUARD"'

# ---- the seal (EDITOR_CONTRACT D-2/D-3): vc31's SealedWebView.kt kept byte-for-byte, ime05 only ADDS lines
if [ -f "$BEFORE" ]; then
  BSHA=$(sha256sum "$BEFORE" | cut -c1-64)
  sc "before-copy = vc31's SealedWebView.kt (sha256 ${BSHA:0:12}…)" '[ "$BSHA" = "$BEFORE_SHA" ]'
  diff "$BEFORE" "$SWV" > "$OUT/seal.diff" || true
  REMOVED=$(grep -c '^<' "$OUT/seal.diff" || true); ADDED=$(grep -c '^>' "$OUT/seal.diff" || true)
  echo "seal diff vs vc31: removed/changed $REMOVED, added $ADDED (full diff: $OUT/seal.diff)"
  sc "seal: 0 lines of vc31's SealedWebView.kt removed or changed" '[ "$REMOVED" = 0 ]'
  sc "seal: no added line touches settings, clients, JS, messages or loading" \
     '[ "$(grep "^>" "$OUT/seal.diff" | grep -c -E "evaluateJavascript|postWebMessage|createWebMessageChannel|WebMessage\(|loadUrl|loadData|addJavascriptInterface\(|settings\.|^> +s\.[A-Za-z]+ *=|webViewClient|webChromeClient|setWebContentsDebuggingEnabled" || true)" = 0 ]'
  BR=$(grep -c '"[a-zA-Z]*=[^"]*",' "$BEFORE" || true); AR=$(grep -c '"[a-zA-Z]*=[^"]*",' "$SWV" || true)
  echo "SETTINGS_REPORT-style entries: before $BR, after $AR"
else
  SF=$((SF+1)); echo "[FAIL] struct: before-copy $BEFORE missing"
fi
sc "app tree: no addJavascriptInterface( call anywhere" '[ "$(grep -rn "addJavascriptInterface(" "$SRC" | wc -l)" = 0 ]'
sc "SealedWebView: exactly 1 onCreateInputConnection override" '[ "$(cnt "override fun onCreateInputConnection\(" "$SWV")" = 1 ]'
sc "SealedWebView: a null connection is returned as is (never wrapped)" \
   'grep -q "if (ic == null) { imeTotals.connection(false); return null }" "$SWV"'
sc "SealedWebView: EditorInfo is never written (no outAttrs.<field> =)" '[ "$(cnt "outAttrs\??\.[A-Za-z]+ *[-+|&]?=[^=]" "$SWV")" = 0 ]'
sc "SealedWebView: wrapper is InputConnectionWrapper(target, false) (not mutable), declared once" \
   '[ "$(cnt "private class GuardedConnection\(target: InputConnection, private val guard: ImeGuard\) : InputConnectionWrapper\(target, false\)" "$SWV")" = 1 ]'
sc "SealedWebView: the guard's finish appears exactly on the 4 Enter paths (key, commit x2, action)" \
   '[ "$(grep -c "== ImeGuard.Act.FINISH_FIRST) super.finishComposingText()" "$SWV")" = 4 ]'
sc "SealedWebView: ConsoluIme logging only via the guard lambda (per-input lines gated on debuggable, ed10 N-5) + the totals line (2 Log.i(IME_TAG …))" \
   '[ "$(grep -c "Log.i(IME_TAG" "$SWV")" = 2 ] && grep -q "ImeGuard(imeTotals, perKey = debuggable(context)) { line -> Log.i(IME_TAG, line) }" "$SWV" && grep -q "Log.i(IME_TAG, imeTotals.line())" "$SWV"'
# GuardedConnection's body: every override forwards to the same super method; none reads text back from the editor
awk '/private class GuardedConnection/{p=1} p{print} p && /^    \/\*\* Count \+ log the counters/{exit}' "$SWV" > "$OUT/guarded_connection.kt"
NOV=$(grep -c "override fun " "$OUT/guarded_connection.kt" || true)
MISS=""
for n in $(grep -o "override fun [A-Za-z]*" "$OUT/guarded_connection.kt" | awk '{print $3}' | sort -u); do
  o=$(grep -c "override fun $n(" "$OUT/guarded_connection.kt" || true); s=$(grep -c "super\.$n(" "$OUT/guarded_connection.kt" || true)
  [ "$s" -ge "$o" ] || MISS="$MISS $n"
done
echo "GuardedConnection: $NOV overrides; names without a matching super call:${MISS:- none}"
sc "GuardedConnection: 15 overrides, each forwards to super.<same>" '[ "$NOV" = 15 ] && [ -z "$MISS" ]'
sc "GuardedConnection: overrides no text-reading call (getText*/getExtractedText/getSelectedText/getSurroundingText/takeSnapshot)" \
   '[ "$(grep -c -E "fun (getTextBeforeCursor|getTextAfterCursor|getExtractedText|getSelectedText|getSurroundingText|takeSnapshot)" "$OUT/guarded_connection.kt" || true)" = 0 ]'
sc "GuardedConnection: Enter classification uses the core helpers (isEnterKeyCode, isEnterText x2, isEnterAction)" \
   '[ "$(grep -c "ImeGuard.isEnterKeyCode(event.keyCode)" "$SWV")" = 1 ] && [ "$(grep -c "ImeGuard.isEnterText(text)" "$SWV")" = 2 ] && [ "$(grep -c "ImeGuard.isEnterAction(editorAction)" "$SWV")" = 1 ]'

# ---- the Android constants the core mirrors, read from the SDK
konst() { "$JAVA_HOME/bin/javap" -constants -cp "$ANDROID_JAR" "$1" 2>/dev/null | grep -E " int $2 = " | sed -E 's/.* = (-?[0-9]+);.*/\1/' | head -1; }
# a build host carry only android-34: tree_check.sh's pushed copy of this VM's android-36 jar is used there
#   (submit with --push build-manual/ime05-tc/sdk/android.jar after a `bash tools/tree_check.sh ime05`)
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$ROOT/build-manual/ime05-tc/sdk/android.jar"
if [ -f "$ANDROID_JAR" ]; then
  echo "android.jar ${ANDROID_JAR#"$ROOT"/} sha256 $(sha256sum "$ANDROID_JAR" | cut -c1-12)…"
  KE=$(konst android.view.KeyEvent KEYCODE_ENTER); KN=$(konst android.view.KeyEvent KEYCODE_NUMPAD_ENTER)
  AN=$(konst android.view.inputmethod.EditorInfo IME_ACTION_NEXT); AP=$(konst android.view.inputmethod.EditorInfo IME_ACTION_PREVIOUS)
  echo "android.jar ($PLATFORM): KEYCODE_ENTER=$KE KEYCODE_NUMPAD_ENTER=$KN IME_ACTION_NEXT=$AN IME_ACTION_PREVIOUS=$AP"
  sc "core constants = android.jar (66, 160, 5, 7)" '[ "$KE" = 66 ] && [ "$KN" = 160 ] && [ "$AN" = 5 ] && [ "$AP" = 7 ] && grep -q "const val KEYCODE_ENTER = 66" "$GUARD" && grep -q "const val KEYCODE_NUMPAD_ENTER = 160" "$GUARD" && grep -q "const val IME_ACTION_NEXT = 5" "$GUARD" && grep -q "const val IME_ACTION_PREVIOUS = 7" "$GUARD"'
else
  SF=$((SF+1)); echo "[FAIL] struct: android.jar not found at $ANDROID_JAR"
fi
echo "structural: $SP/$((SP+SF)) passed"

# ---- compile the core + the test, run it
TESTS=("$ROOT"/test/jvm/ime05/*.kt)
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "$GUARD" "${TESTS[@]}" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
RC=0
[ "$SF" = 0 ] || RC=1
for main in $(cd "$OUT/classes" && find . -name '*TestKt.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort); do
  echo "-- $main"
  "$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$KSTDLIB" "$main" "$ROOT" || RC=1
done
echo "== ime05 exit $RC (structural $SP/$((SP+SF)))"
exit $RC
