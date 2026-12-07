#!/usr/bin/env bash
# Consolu lane settings10 (1.0 "Polish"): JVM test of ui/settings/SettingsText.kt (pure Kotlin, no android.*) + source
# gates for the Text size row / backup key, the p10s strings and the 1.0 literals; settings10r2 adds KeyCapTest.kt (the
# Settings › Key bar caps, ux-1.0a UX10-8: runs term10's pure-Java TermTextScale + KeyBarModel, read-only) + gates 10-15;
# settings10r2b adds gates 16-17 (UX10-12 wiring in ui/workspace/ForwardsSheet.kt + ui/hosts/HostEditActivity.kt; source only).
#   bash tools/settings10_test.sh
# Small (3 kt + 2 java): locally it runs under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-settings10-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
RES="$ROOT/app/src/main/res"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== settings10 JVM test on $(hostname) $(uname -m)"
gates=0; gfail=0
gate() { gates=$((gates + 1)); if eval "$2"; then echo "[GATE PASS] $1"; else echo "[GATE FAIL] $1"; gfail=$((gfail + 1)); fi; }

# 1. SettingsText.kt stays pure Kotlin (JVM-testable).
gate "SettingsText.kt has no android.* import" "! grep -q -E '^import android\.' '$SRC/ui/settings/SettingsText.kt'"
# 2. One list of Text size names in three places: kit10's enum, the row order, the backup's accepted values.
names_enum=$(sed -n 's/.*enum class Size([^)]*) *{ *\(.*\) *}.*/\1/p' "$SRC/ui/common/TextSizePrefs.kt" | sed 's/([^)]*)//g; s/[ ]//g')
names_row=$(sed -n 's/.*val TEXT_SIZE_ORDER = listOf(\(.*\)).*/\1/p' "$SRC/ui/settings/SettingsText.kt" | tr -d '" ')
names_bak=$(sed -n 's/.*val TEXT_SIZES = listOf(\(.*\)).*/\1/p' "$SRC/data/BackupIo.kt" | tr -d '" ')
echo "text size names: enum=[$names_enum] row=[$names_row] backup=[$names_bak]"
gate "TextSizePrefs.Size == SettingsText.TEXT_SIZE_ORDER == BackupIo.TEXT_SIZES" \
  "[ -n '$names_enum' ] && [ '$names_enum' = '$names_row' ] && [ '$names_row' = '$names_bak' ]"
# 3. The row calls kit10's set() and recreates Settings; the store itself is not duplicated in lane paths.
gate "SettingsActivity calls TextSizePrefs.set + recreate()" \
  "grep -q 'TextSizePrefs.set(' '$SRC/ui/settings/SettingsActivity.kt' && grep -q 'recreate()' '$SRC/ui/settings/SettingsActivity.kt'"
gate "no second Text size store (consolu_text_size only in ui/common)" \
  "[ -z \"\$(grep -rl 'consolu_text_size' '$SRC' | grep -v '/ui/common/')\" ]"
# 4. p10s strings: the same keys in EN and zh-TW, and no ASCII ', ' / '. ' joins in the zh file.
keys() { grep -o -E '<(string|plurals) name="[^"]+"' "$1" | sed 's/.*name="//; s/"$//' | LC_ALL=C sort; }
gate "p10s_strings.xml: same keys EN / zh-TW" "diff <(keys '$RES/values/p10s_strings.xml') <(keys '$RES/values-zh-rTW/p10s_strings.xml') >/dev/null"
echo "p10s keys: $(keys "$RES/values/p10s_strings.xml" | wc -l)"
gate "zh p10s strings: no ASCII ', ' or '. ' joins" \
  "! sed -n 's/.*>\(.*\)<\/\(string\|item\)>.*/\1/p' '$RES/values-zh-rTW/p10s_strings.xml' | grep -q -E ', |\. '"
# 5. 1.0 literals (NEXT_1.0): documentation IPs and no first names in the owned comments.
gate "Ports.kt uses 192.0.2.x (and no other IPv4 sample)" "grep -q '192\.0\.2\.' '$SRC/ui/port/Ports.kt' && ! grep -o -E '\b[0-9]{1,3}(\.[0-9]{1,3}){3}\b' '$SRC/ui/port/Ports.kt' | grep -v -q -E '^(192\.0\.2\.|127\.0\.0\.1$|0\.0\.0\.0$)'"
gate "SnippetText.kt / Ports.kt carry no first names" "! grep -q -E 'example-owner|example-family' '$SRC/ui/snippets/SnippetText.kt' '$SRC/ui/port/Ports.kt'"
# 6. (settings10b, term10's REQUEST) the Settings terminal-font preview is sized in dp like the terminal itself
#    (TermRes.terminalTextPx = density only), so Text size Large / Largest doesn't make the preview bigger than the terminal.
gate "terminal font preview uses COMPLEX_UNIT_DIP (2 sites, no SP) like TermRes.terminalTextPx" \
  "[ \"\$(grep -c -E 'preview[12]\\.setTextSize\\(TypedValue\\.COMPLEX_UNIT_DIP' '$SRC/ui/settings/SettingsActivity.kt')\" = 2 ] && ! grep -q -E 'preview[12]\\.setTextSize\\(TypedValue\\.COMPLEX_UNIT_SP' '$SRC/ui/settings/SettingsActivity.kt' && grep -A2 'static int terminalTextPx' '$SRC/term/TermRes.java' | grep -q 'dp(c, size)'"
# 7. (settings10r2, review ux-1.0a UX10-8) Settings › Key bar caps: labels via term10's capped-sp helper like TermKeyBar
#    (preview + rows), no dp-sized cap text, no hard cut, preview cells with a MIN height (not a fixed 36 dp), the key's
#    full name as each text cap's description; term10's API exists as called (read-only).
KBE="$SRC/ui/settings/KeyBarEditor.kt"
gate "KeyBarEditor: cap labels via TermRes.cappedSpPx(…, TermTextScale.KEY_LABEL_MAX) (preview + rows)" \
  "[ \"\$(grep -c 'TermRes.cappedSpPx(' '$KBE')\" -ge 2 ] && [ \"\$(grep -c 'TermTextScale.KEY_LABEL_MAX' '$KBE')\" -ge 2 ]"
gate "KeyBarEditor: no dp-sized cap text, no hard cut (ellipsize = null / setSingleLine), oneLine on both caps" \
  "! grep -q 'COMPLEX_UNIT_DIP' '$KBE' && ! grep -q 'ellipsize = null' '$KBE' && ! grep -q 'setSingleLine(' '$KBE' && [ \"\$(grep -c 'Ui.oneLine(this)' '$KBE')\" -ge 2 ]"
gate "KeyBarEditor: preview cells use a min height, not a fixed 36 dp" \
  "! grep -q 'cellView(cell), lp(0, dp(act, 36)' '$KBE' && grep -q 'minimumHeight = dp(act, SettingsText.KEYCAP_MIN_H_DP)' '$KBE' && grep -q 'row.addView(cv, lp(0, WRAP, cell.w))' '$KBE'"
gate "KeyBarEditor: text caps keep the key's full name as their description (preview + rows)" \
  "[ \"\$(grep -c 'contentDescription = name(act, ' '$KBE')\" -ge 2 ]"
gate "term10 API as called: TermRes.cappedSpPx(Context, float, float) + TermTextScale.KEY_LABEL_MAX / fit / FIT_MIN_FRACTION" \
  "grep -q 'public static float cappedSpPx(Context c, float sp, float max)' '$SRC/term/TermRes.java' && grep -q 'public static final float KEY_LABEL_MAX' '$SRC/term/TermTextScale.java' && grep -q 'public static float fit(float size, float measured, float maxWidth, float minSize)' '$SRC/term/TermTextScale.java' && grep -q 'public static final float FIT_MIN_FRACTION' '$SRC/term/TermTextScale.java'"
# 8. (settings10r2, UX10-12) the live-sheet link string: EN + zh-TW, one %1$s each (the host's name).
gate "p10s_fwd_edit_host: EN + zh-TW, one %1\$s each" \
  "[ \"\$(grep 'name=\"p10s_fwd_edit_host\"' '$RES/values/p10s_strings.xml' | grep -oF '%1\$s' | wc -l)\" = 1 ] && [ \"\$(grep 'name=\"p10s_fwd_edit_host\"' '$RES/values-zh-rTW/p10s_strings.xml' | grep -oF '%1\$s' | wc -l)\" = 1 ]"
# 9. (settings10r2b, UX10-12 wiring, applied in home10's two files under C19's one-time path exception, Nov 16 ~01:33 UTC):
#    the live Port forwards sheet's empty state links to the host editor only for a SAVED host, opening it at Port forwards;
#    the editor's anchor runs on first create only and puts TalkBack on the section heading. Source checks (no device).
FS="$SRC/ui/workspace/ForwardsSheet.kt"; HEA="$SRC/ui/hosts/HostEditActivity.kt"; FLA="$SRC/ui/forwards/ForwardListActivity.kt"
# fix49 (C30 addendum, Nov 18): the forwards list (fwd11 + fix48b UX45-12c) also uses p10s_fwd_edit_host — since fix49
# (UX45B-6) only as its empty-state pill's spoken label (contentDescription; the pill text is p11f_fwd_edit). Allowed set
# = {ForwardsSheet.kt, ForwardListActivity.kt}; ForwardsSheet's own checks are unchanged.
gate "ForwardsSheet (UX10-12): p10s_fwd_edit_host used once, only in the empty state's saved()?.let (none for an unsaved host), opens HostEditActivity at FOCUS_FORWARDS via OpenGuard; elsewhere only as the forwards list's pill contentDescription" \
  "[ \"\$(grep -c 'R.string.p10s_fwd_edit_host' '$FS')\" = 1 ] && [ \"\$(grep -rl 'p10s_fwd_edit_host' '$SRC' | grep -vxF -e '$FS' -e '$FLA' | wc -l)\" = 0 ] && [ \"\$(grep -c 'R.string.p10s_fwd_edit_host' '$FLA')\" = 1 ] && grep -q 'contentDescription = getString(R.string.p10s_fwd_edit_host, hostName(only))' '$FLA' && grep -B4 'R.string.p10s_fwd_edit_host' '$FS' | grep -q 'saved()?.let { h ->' && grep -B12 'R.string.p10s_fwd_edit_host' '$FS' | grep -q 'if (specs.isEmpty())' && grep -A6 'R.string.p10s_fwd_edit_host' '$FS' | grep -q 'OpenGuard.launch(HostEditActivity::class.java)' && grep -A6 'R.string.p10s_fwd_edit_host' '$FS' | grep -q 'HostEditActivity.intent(act, h.id, focus = HostEditActivity.FOCUS_FORWARDS)'"
gate "HostEditActivity (UX10-12): FOCUS_FORWARDS + EXTRA_FOCUS extra (intent focus param, default null), anchor on first create only, scroll + TalkBack focus on the Port forwards heading" \
  "grep -q 'const val FOCUS_FORWARDS = \"forwards\"' '$HEA' && grep -q 'private const val EXTRA_FOCUS = ' '$HEA' && grep -q 'fun intent(ctx: Context, id: String?, replaceSession: String? = null, focus: String? = null): Intent' '$HEA' && grep -q 'if (focus != null) putExtra(EXTRA_FOCUS, focus)' '$HEA' && grep -q 'groupLabel(this, getString(R.string.p4h_section_forwards)).also { fwdLabel = it }' '$HEA' && grep -q 'if (savedInstanceState == null && intent.getStringExtra(EXTRA_FOCUS) == FOCUS_FORWARDS) fwdLabel?.let' '$HEA' && grep -A4 'FOCUS_FORWARDS) fwdLabel?.let' '$HEA' | grep -q 'ACTION_ACCESSIBILITY_FOCUS'"
echo "gates: $((gates - gfail))/$gates passed"

if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
# settings10r2: KeyCapTest runs term10's pure-Java TermTextScale + KeyBarModel (read-only sources, no android.*): javac first.
TERMJ=("$SRC/term/TermTextScale.java" "$SRC/term/KeyBarModel.java")
! grep -q -E '^import android\.' "${TERMJ[@]}" || { echo "term sources import android.* - KeyCapTest needs them pure"; exit 1; }
"$JAVA_HOME/bin/javac" -J-Xmx256m --release 8 -nowarn -encoding UTF-8 -d "$OUT/jclasses" "${TERMJ[@]}" > "$OUT/javac.log" 2>&1 || { cat "$OUT/javac.log"; echo "JAVAC FAILED"; exit 1; }
"$KOTLINC" -J-Xmx700m "$SRC/ui/settings/SettingsText.kt" "$ROOT/test/jvm/settings10/SettingsTextTest.kt" \
  "$ROOT/test/jvm/settings10/KeyCapTest.kt" -cp "$OUT/jclasses" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
rc=0
"$JAVA_HOME/bin/java" -Xmx256m -cp "$OUT/classes:$OUT/jclasses:$KSTDLIB" com.lulabs.consolu.ui.settings.SettingsTextTestKt "$ROOT" || rc=1
[ "$gfail" -eq 0 ] || rc=1
echo "settings10_test exit $rc"
exit $rc
