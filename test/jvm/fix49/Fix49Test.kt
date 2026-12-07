// Lu Labs — Consolu 1.1, lane fix49 (coordinator C30): JVM tests for review-ux-vc45b UX45B-1/-2/-4/-5/-6 (the Kotlin half;
// the pure TermTextScale rules are java/com/lulabs/consolu/term/Fix49TermTest.java).
// Pure rules (no android.*; tools/fix49_test.sh gates that): core/model/* (QuickConnect.looksConnectable); plus the code
// shapes of every call site and the string resources, read by path:
//   -Dfix49.src=app/src/main/java  -Dfix49.res=app/src/main/res  -Dfix49.test=test/jvm
// Groups: qc (UX45B-2) · bar (UX45B-1 source shapes) · guard (UX45B-1 key guard wiring) · fwd (UX45B-4/-5/-6) · strings · fixtures
package com.lulabs.consolu.fix49

import com.lulabs.consolu.core.model.QuickConnect
import java.io.File

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the block whose header line contains [header] (its braces, balanced). */
private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header)
    if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) {
        when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }
        j++
    }
    return text.substring(start)
}

/** Code lines only (drops // comments and KDoc / block-comment lines). */
private fun code(text: String): String = text.lines().filterNot {
    val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
}.joinToString("\n") { it.substringBefore(" // ") }

private fun str(res: File, file: String, name: String): String? =
    Regex("""<string name="$name">([^<]*)</string>""").find(File(res, file).readText())?.groupValues?.get(1)

// ------------------------------------------------------------------------------------------------ qc (UX45B-2)
private fun qcCases(src: File) {
    group = "qc"
    val none: (String) -> Boolean = { false }
    check("connectable(\"root＠192．168．1．20\") (full-width)", QuickConnect.looksConnectable("root＠192．168．1．20", none))
    check("connectable(\"root@192.168.1.20\") (ASCII, as before)", QuickConnect.looksConnectable("root@192.168.1.20", none))
    check("full-width port 「：2222」", QuickConnect.looksConnectable("ｒｏｏｔ＠ｅｘａｍｐｌｅ．ｏｒｇ：２２２２", none))
    check("ideographic space after ssh", QuickConnect.looksConnectable("ssh\u3000root＠host．lan", none))
    check("plain word → not connectable", !QuickConnect.looksConnectable("nas", none))
    check("Chinese group name → not connectable", !QuickConnect.looksConnectable("家裡", none))
    check("blank → not", !QuickConnect.looksConnectable("  ", none) && !QuickConnect.looksConnectable("\u3000", none))
    check("trailing spaces trimmed", QuickConnect.looksConnectable("  root＠10．0．0．2  ", none))
    // the saved-name check sees the folded text
    var seen: String? = null
    val saved: (String) -> Boolean = { f -> seen = f; f.equals("db.example.org", true) }
    check("a saved display name (typed full-width) → not connectable", !QuickConnect.looksConnectable("ｄｂ．example．org", saved))
    eq("saved-name check gets the folded, trimmed text", seen, "db.example.org")
    check("an unsaved name → connectable", QuickConnect.looksConnectable("web．example．org", saved))
    // same answer as the ASCII spelling for a set of destinations (the pill + Enter now agree with parse)
    for (a in listOf("root@10.0.0.1", "user@host:2222", "example.org", "10.0.0.5:22", "ssh -p 2222 root@h.lan", "foo", "a@", "@b")) {
        val fw = a.map { ch -> if (ch in '!'..'~') (ch.code + 0xFEE0).toChar() else if (ch == ' ') '\u3000' else ch }.joinToString("")
        eq("full-width ≡ ASCII: $a", QuickConnect.looksConnectable(fw, none), QuickConnect.looksConnectable(a, none))
    }
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    val cn = code(fnBody(hosts, "private fun connectable(q: String)"))
    check("HostsTab.connectable → QuickConnect.looksConnectable", cn.contains("QuickConnect.looksConnectable(q)"))
    check("HostsTab.connectable: no raw-text looks left", !cn.contains("q.contains('@')"))
    val qc = code(fnBody(hosts, "private fun qcNow("))
    check("qcNow folds before parse", qc.contains("val q = QuickConnect.foldFullWidth(raw).trim()") && qc.indexOf("foldFullWidth(raw)") < qc.indexOf("QuickConnect.parse(q)"))
    // imeConnects already folds through HostSearch.keyConnects → matches → fold (NFKC), so it's unchanged
    val hs = read(src, "ui/hosts/HostSearch.kt")
    check("HostSearch folds NFKC (imeConnects path needs no change)", hs.contains("Normalizer.normalize(s, Normalizer.Form.NFKC)"))
}

// ------------------------------------------------------------------------------------------------ bar (UX45B-1)
private fun barCases(src: File) {
    group = "bar"
    val b = read(src, "term/TermSearchBar.java"); val c = code(b)
    val ar = code(fnBody(b, "private void arrange(boolean stacked)"))
    check("arrange found", ar.length > 300, "len=${ar.length}")
    check("arrange never removeAllViews (bar or mTop)", !ar.contains("removeAllViews"))
    check("arrange never detaches the field", !Regex("""remove\w*\(\s*mField""").containsMatchIn(ar) && !ar.contains("detach(mField)"))
    check("arrange never removes mTop", !Regex("""removeView\(\s*mTop""").containsMatchIn(ar))
    check("arrange never re-adds the field", !ar.contains("addView(mField"))
    check("arrange moves only the controls", ar.contains("new View[]{mCount, mCase, mOlder, mNewer, mClose}") && ar.contains("detach(v)"))
    check("mControls added / removed as the second child", ar.contains("if (mControls.getParent() == null) addView(mControls") && ar.contains("if (mControls.getParent() != null) removeView(mControls)"))
    check("field + mTop added once, in the constructor", count(c, "mTop.addView(mField") == 1 && count(c, "addView(mTop,") == 1 &&
        fnBody(b, "TermSearchBar(Context c, TermTheme theme)").contains("mTop.addView(mField"))
    check("no removeAllViews anywhere in the bar", !c.contains("removeAllViews"))
    check("no onMeasure override (no hierarchy change in measure)", !c.contains("onMeasure("))
    check("width change → posted prepare (onSizeChanged)", fnBody(b, "protected void onSizeChanged(").contains("post(mResize)") && c.contains("mResize = () -> prepare(getWidth())"))
    val pr = code(fnBody(b, "void prepare(int widthPx)"))
    check("prepare: measured room + flip-only", pr.contains("TermTextScale.stackSearchBar(") && pr.contains("TermTextScale.searchBarRearrange(mArranged, mStacked, st)"))
    check("prepare ignores an unmeasured width", pr.contains("if (widthPx <= 0) return;"))
    check("belt + braces: focus restored + IME re-shown", ar.contains("View focused = findFocus();") && ar.contains("focused.requestFocus();") && ar.contains("imm.showSoftInput(mField, 0)"))
    check("field focus → listener (re-arms the guard)", c.contains("mListener.onFieldFocused()"))
    check("detach helper never used on the field", !c.contains("detach(mField)"))
    // the count-width logic (UX45B-3 named gap) is unchanged
    check("UX45B-3 unchanged: one-row count minWidth = widest", ar.contains("mCount.setMinWidth(Math.round(widestCountPx()));") && ar.contains("mCount.setMinWidth(0);"))
    val ts = read(src, "term/TerminalScreen.java")
    val os = code(fnBody(ts, "public void openSearch(String initial)"))
    check("openSearch: prepare before VISIBLE and before focusField", os.indexOf("mSearchBar.prepare(bw)") in 0 until os.indexOf("mSearchBar.setVisibility(VISIBLE)") &&
        os.indexOf("mSearchBar.prepare(bw)") < os.indexOf("mSearchBar.focusField("))
    check("openSearch: guard armed (terminal not chosen)", os.contains("mSearchTerminalChosen = false;"))
}

// ------------------------------------------------------------------------------------------------ guard (UX45B-1)
private fun guardCases(src: File) {
    group = "guard"
    val ts = read(src, "term/TerminalScreen.java")
    val kd = code(fnBody(ts, "public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session)"))
    val route = "TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, e.isSystem()) == TermTextScale.SEARCH_KEY_TO_FIELD"
    check("onKeyDown: guard present", kd.contains(route))
    check("onKeyDown: guard after the closed-input gate, before any session path", kd.indexOf("return InputGate.consumeKeyWhileClosed(sys);") in 0 until kd.indexOf(route) &&
        kd.indexOf(route) < kd.indexOf("if (isHolding(mCurrent)) return holdKey(keyCode, e);") && kd.indexOf(route) < kd.indexOf("paste();") &&
        kd.indexOf(route) < kd.indexOf("beforeEnter(mCurrent)"))
    check("onKeyDown: stray key consumed", Regex("""strayToSearch\(e\.getUnicodeChar\(e\.getMetaState\(\)\), [^;]+\);\s+return true;""").containsMatchIn(kd))
    val cp = code(fnBody(ts, "public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session)"))
    val r2 = "TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, false) == TermTextScale.SEARCH_KEY_TO_FIELD"
    check("onCodePoint: guard before the session paths", cp.contains(r2) && cp.indexOf(r2) < cp.indexOf("isHolding(mCurrent)") && cp.indexOf(r2) < cp.indexOf("beforeEnter(mCurrent)"))
    check("onCodePoint: stray consumed", Regex("""strayToSearch\(codePoint, ctrlDown\);\s+return true;""").containsMatchIn(cp))
    val st = code(fnBody(ts, "private void strayToSearch(int codePoint, boolean ctrlOrAlt)"))
    check("strayToSearch: printable → field, then focus + keyboard", st.contains("if (TermTextScale.searchFieldTakes(codePoint, ctrlOrAlt)) mSearchBar.typeIntoField(codePoint);") &&
        st.contains("mSearchBar.focusField(true)"))
    check("strayToSearch never writes to a session", !st.contains("write(") && !st.contains("session"))
    // the explicit "terminal chosen" sources
    check("tap on the terminal = chosen", code(fnBody(ts, "public void onSingleTapUp(MotionEvent e)")).contains("mSearchTerminalChosen = true;"))
    check("key-bar key / chip (reclaimFocus) = chosen", code(fnBody(ts, "private void reclaimFocus()")).contains("mSearchTerminalChosen = true;"))
    check("keyboard button (toggleKeyboard) = chosen", code(fnBody(ts, "public void toggleKeyboard()")).contains("mSearchTerminalChosen = true;"))
    check("field focus re-arms", code(fnBody(ts, "public void onFieldFocused()")).contains("mSearchTerminalChosen = false;"))
    check("SEC45B-2 kept: detach removes mSearchAnnounce", fnBody(ts, "protected void onDetachedFromWindow()").contains("removeCallbacks(mSearchAnnounce)"))
    val fields = read(src, "ui/kit/Fields.kt")
    check("SEC45B-1 kept: plainText() has NO_PERSONALIZED_LEARNING", fnBody(fields, "fun plainText(): FieldRow").contains("IME_FLAG_NO_PERSONALIZED_LEARNING"))
    // 1.1 C30 (ux-vc45c UX45C-1): explicit shell-writing app actions count as choosing the terminal; typed input never does
    for (h in listOf("public void sendText(String text)", "public void pasteText(final String text)", "public boolean pasteHeldLine(String id)"))
        check("UX45C-1: $h = chosen (first statement)", code(fnBody(ts, h)).trimStart('{').trimStart().startsWith("chooseTerminalForInput();"))
    check("UX45C-1: chooseTerminalForInput only sets the flag", code(fnBody(ts, "private void chooseTerminalForInput()")).replace(Regex("\\s+"), "") == "{mSearchTerminalChosen=true;}")
    check("UX45C-1: never from typed keys / keyboard text", !kd.contains("chooseTerminalForInput") && !cp.contains("chooseTerminalForInput") && !st.contains("chooseTerminalForInput"))
    check("UX45C-1: onKeyDown's guard still before its paste()", kd.indexOf(route) in 0 until kd.indexOf("paste();"))
    val bar = read(src, "term/TermSearchBar.java")
    check("SEC45C-1: bar detach removes mResize", code(fnBody(bar, "protected void onDetachedFromWindow()")).contains("removeCallbacks(mResize);"))
}

// ------------------------------------------------------------------------------------------------ fwd (UX45B-4/-5/-6)
private fun fwdCases(src: File) {
    group = "fwd"
    val a = read(src, "ui/forwards/ForwardListActivity.kt"); val c = code(a)
    val ev = code(fnBody(a, "private fun emptyView(e: ForwardListRules.Empty)"))
    check("UX45B-6: pill label without the host name", ev.contains("Controls.primary(this, getString(R.string.p11f_fwd_edit))"))
    check("UX45B-6: name kept in the spoken label", ev.contains("contentDescription = getString(R.string.p10s_fwd_edit_host, hostName(only))"))
    check("UX45B-6: old labelled pill gone", !c.contains("Controls.primary(this, getString(R.string.p10s_fwd_edit_host"))
    check("UX45B-6: still opens the host editor at Port forwards", ev.contains("HostEditActivity.intent(this, only.id, focus = HostEditActivity.FOCUS_FORWARDS)"))
    val gc = code(fnBody(a, "private fun groupCard(g: Group)"))
    check("UX45B-4: header tag on the title", gc.contains("trackFocus(title, ForwardListRules.headTag(g.hostId))") && !gc.contains("trackFocus(head,"))
    check("UX45B-4: title still the heading", gc.contains("isAccessibilityHeading = true"))
    check("UX45B-4: tag set after the title exists", gc.indexOf("val title = ") in 0 until gc.indexOf("trackFocus(title,"))
    val sw = code(fnBody(a, "private fun switchFor(g: Group, r: Row)"))
    check("UX45B-5: switch label = spokenLine only", sw.contains("sw.contentDescription = spokenLine(r.spec)") && !sw.contains("p4p_fwd_switch_a11y"))
    check("UX45B-5: stateDescription kept", sw.contains("sw.stateDescription = stateLabel(r.state)"))
    val fs = read(src, "ui/workspace/ForwardsSheet.kt")
    check("UX45B-5: ForwardsSheet keeps p4p_fwd_switch_a11y", fs.contains("R.string.p4p_fwd_switch_a11y"))
}

// ------------------------------------------------------------------------------------------------ strings
private fun stringCases(res: File) {
    group = "strings"
    eq("p11f_fwd_edit EN", str(res, "values/p11f_strings.xml", "p11f_fwd_edit"), "Edit port forwards")
    eq("p11f_fwd_edit zh-TW", str(res, "values-zh-rTW/p11f_strings.xml", "p11f_fwd_edit"), "編輯通訊埠轉送")
    check("p10s_fwd_edit_host still EN + zh", str(res, "values/p10s_strings.xml", "p10s_fwd_edit_host") != null && str(res, "values-zh-rTW/p10s_strings.xml", "p10s_fwd_edit_host") != null)
    check("p4p_fwd_switch_a11y still EN + zh (ForwardsSheet)", str(res, "values/p4p_strings.xml", "p4p_fwd_switch_a11y") != null && str(res, "values-zh-rTW/p4p_strings.xml", "p4p_fwd_switch_a11y") != null)
}

fun main() {
    val src = File(System.getProperty("fix49.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix49.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix49.test") ?: "test/jvm")
    qcCases(src)
    barCases(src)
    guardCases(src)
    fwdCases(src)
    stringCases(res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix49").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix49", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix49Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}
