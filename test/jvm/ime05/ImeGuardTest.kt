package com.lulabs.consolu.ui.edit.web.ime05

import com.lulabs.consolu.ui.edit.web.ImeGuard
import com.lulabs.consolu.ui.edit.web.ImeGuard.Act

// Lane ime05 (Consolu 0.5, NEXT_0.5 P02-W): JVM test of the editor's InputConnection guard core (ui/edit/web/ImeGuard.kt).
// No JUnit; run by tools/ime05_test.sh: main → "IME05 JVM: N/N passed", exit 1 on any failure.
//
// [Conn] mirrors SealedWebView.GuardedConnection call for call (same classification helpers, same "ask the guard, maybe
// finish first, then forward unchanged" shape; tools/ime05_test.sh checks the Android file's shape structurally). [Page]
// models the editor side as P02-W behaves on the test phone — a MODEL, not the device:
//   H1 (default): an Enter key press is dropped while a composition is open (what the vc31 shots show after a tap ON a word);
//   H0 (dropOnlyAfterChange): CodeMirror 6.43.15's literal rule — dropped only once the open composition has had a change
//       (InputState.ignoreDuringComposition, composing > 0).
// In both, Chromium turns commitText("\n") and every editor action but NEXT/PREVIOUS into that Enter key press; a text commit
// replaces the composing span (caret after it); finishComposingText keeps the text and ends the span. Which IME sequence
// Sogou really sends is what the device round's ConsoluIme lines will show.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val DOWN = 0
private const val UP = 1
private const val MULTIPLE = 2
private const val KEY_ENTER = 66
private const val KEY_NUMPAD_ENTER = 160
private const val KEY_A = 29
private const val KEY_DEL = 67
private const val ACTION_UNSPECIFIED = 0
private const val ACTION_NONE = 1
private const val ACTION_GO = 2
private const val ACTION_SEARCH = 3
private const val ACTION_SEND = 4
private const val ACTION_NEXT = 5
private const val ACTION_DONE = 6
private const val ACTION_PREVIOUS = 7

/** The editor side (Chromium + the page), see the header. Positions are plain string indexes. */
private class Page(text: String, caret: Int, val dropOnlyAfterChange: Boolean = false) {
    val sb = StringBuilder(text)
    var caret = caret
    var spanFrom = -1
    var spanTo = -1
    var changed = false
    var newlines = 0
    var dropped = 0
    var finishes = 0
    /** Re-entrancy hook: runs inside finishComposingText (a synchronous callback a real Chromium connection never makes). */
    var onFinish: (() -> Unit)? = null

    val text: String get() = sb.toString()
    val composing: Boolean get() = spanFrom >= 0

    fun region(from: Int, to: Int) {
        if (from == to) { spanFrom = -1; spanTo = -1 } else { spanFrom = minOf(from, to); spanTo = maxOf(from, to) }
        changed = false
    }

    fun composeText(t: String) {
        val f = if (composing) spanFrom else caret
        val e = if (composing) spanTo else caret
        if (sb.substring(f, e) != t) changed = true
        sb.replace(f, e, t)
        caret = f + t.length
        if (t.isEmpty()) { spanFrom = -1; spanTo = -1 } else { spanFrom = f; spanTo = f + t.length }
    }

    fun finish() {
        finishes++
        spanFrom = -1; spanTo = -1; changed = false
        val h = onFinish
        onFinish = null
        h?.invoke()
    }

    fun commit(t: String?) {
        if (t == null) return
        if (t == "\n") { enterPress(); return } // Chromium: a "\n" commit is a synthetic Enter key press, composition untouched
        val f = if (composing) spanFrom else caret
        val e = if (composing) spanTo else caret
        sb.replace(f, e, t)
        caret = f + t.length
        spanFrom = -1; spanTo = -1; changed = false
    }

    fun replace(from: Int, to: Int, t: String) {
        sb.replace(from, to, t); caret = from + t.length; spanFrom = -1; spanTo = -1; changed = false
    }

    fun deleteBefore(n: Int) {
        val f = maxOf(0, caret - n)
        if (f == caret) return
        sb.delete(f, caret)
        val d = caret - f
        if (composing) {
            // shift / clip the span like Android does (it stays a composing span, maybe empty)
            spanFrom = if (spanFrom >= caret) spanFrom - d else minOf(spanFrom, f)
            spanTo = if (spanTo >= caret) spanTo - d else minOf(spanTo, f)
            if (spanTo < spanFrom) spanTo = spanFrom
        }
        caret = f
    }

    fun select(at: Int) { caret = at.coerceIn(0, sb.length) }

    fun key(keyCode: Int, action: Int) {
        if ((keyCode == KEY_ENTER || keyCode == KEY_NUMPAD_ENTER) && action == DOWN) enterPress()
        // other keys: no text effect in this model
    }

    fun action(code: Int) { if (code != ACTION_NEXT && code != ACTION_PREVIOUS) enterPress() }

    private fun enterPress() {
        val dead = composing && (!dropOnlyAfterChange || changed)
        if (dead) { dropped++; return }
        sb.insert(caret, '\n')
        // an insert inside an open span grows it (EditText-like); the model keeps it simple: the span ends after it
        if (composing) { spanFrom = -1; spanTo = -1; changed = false }
        caret++
        newlines++
    }
}

/** Mirrors SealedWebView.GuardedConnection: ask the guard, maybe finish first ([guardOn]), then forward unchanged. */
private class Conn(val page: Page, val guardOn: Boolean = true, perKey: Boolean = true) {
    val lines = ArrayList<String>()
    val totals = ImeGuard.Totals()
    val g = ImeGuard(totals, perKey) { lines.add(it) }
    /** Enters the IME sent (key DOWN, line-break commit, Enter-type action) and Enters forwarded to the page. */
    var enterIn = 0
    var enterOut = 0
    var guardFinishes = 0

    init { g.opened(0x20001, 0x40000006) }

    private fun superFinish() { guardFinishes++; page.finish() }

    fun sendKeyEvent(keyCode: Int, action: Int) {
        val enterDown = ImeGuard.isEnterKeyCode(keyCode) && action == DOWN
        if (enterDown) enterIn++
        if (ImeGuard.isEnterKeyCode(keyCode) && (action == DOWN || action == UP)) {
            if (g.enterKey(action == DOWN) == Act.FINISH_FIRST && guardOn) superFinish()
        } else g.otherKey()
        if (enterDown) enterOut++
        page.key(keyCode, action)
    }

    fun commitText(text: String?) {
        val enter = ImeGuard.isEnterText(text)
        if (enter) enterIn++
        if (!enter) g.commit()
        else if (g.enterCommit() == Act.FINISH_FIRST && guardOn) superFinish()
        if (enter) enterOut++
        page.commit(text)
    }

    fun performEditorAction(code: Int) {
        val enter = ImeGuard.isEnterAction(code)
        if (enter) enterIn++
        if (enter && g.enterAction() == Act.FINISH_FIRST && guardOn) superFinish()
        if (enter) enterOut++
        page.action(code)
    }

    fun setComposingText(text: String?) { g.composingText(text.isNullOrEmpty()); page.composeText(text ?: "") }
    fun setComposingRegion(start: Int, end: Int) { g.composingRegion(start == end); page.region(start, end) }
    fun finishComposingText() { g.finish(); page.finish() }
    fun replaceText(start: Int, end: Int, text: String) { g.replace(); page.replace(start, end, text) }
    fun deleteSurroundingText(before: Int) { g.delete(); page.deleteBefore(before) }
    fun setSelection(at: Int) { g.selection(); page.select(at) }
    fun closeConnection() { g.close() }

    fun enterPair() { sendKeyEvent(KEY_ENTER, DOWN); sendKeyEvent(KEY_ENTER, UP) }
    fun enterLines(): List<String> = lines.filter { it.startsWith("enter ") }
}

// ---- the log grammar (content-free by construction): every line must match one of these, nothing else
private val KIND = "(none|compose|region|finish|commit|replace|del|sel|key|enter|empty|close)"
private val GRAMMAR = listOf(
    Regex("^ic on inputType=0x[0-9a-f]{1,8} imeOptions=0x[0-9a-f]{1,8}$"),
    Regex("^enter path=(key|commit|action) composing=(true|false) last=$KIND guard=(finish|none) n=[0-9]+ guarded=[0-9]+ " +
        "since=$KIND(\\+$KIND)*$"),
    Regex("^region start$"),
    Regex("^region end via=(empty|finish|commit|replace|close)$"),
    Regex("^after guard: $KIND$"),
    Regex("^totals ics=[0-9]+ noIc=[0-9]+ enters=[0-9]+ guarded=[0-9]+ key=[0-9]+ commit=[0-9]+ action=[0-9]+ up=[0-9]+ " +
        "orphanUp=[0-9]+ regions=[0-9]+$"),
)
private val USER_WORDS = listOf("CRLF", "RLF", "here", "nihao", "你好", "你", "x C", "line", "word", "alpha", "xyz")
private var grammarLines = 0

private fun grammarOk(name: String, lines: List<String>) {
    val bad = lines.filter { l -> GRAMMAR.none { it.matches(l) } || USER_WORDS.any { w -> l.contains(w) } }
    grammarLines += lines.size
    check("$name: all ${lines.size} log lines match the content-free grammar", bad.isEmpty()) { "bad=$bad" }
}

// The document of the device repro: line "x CRLF y", tap ON the word = caret C|RLF (index 3), Sogou re-composes "CRLF" (2..6).
private const val DOC = "x CRLF y"
private const val W_FROM = 2
private const val W_TO = 6
private const val TAP = 3
private const val SPLIT = "x C\nRLF y" // one Enter at the caret

private fun fresh(guardOn: Boolean = true, h0: Boolean = false) = Conn(Page(DOC, TAP, dropOnlyAfterChange = h0), guardOn)

private fun classifiers() {
    check("isEnterText(\"\\n\")", ImeGuard.isEnterText("\n"))
    check("isEnterText(\"\\r\\n\") and (\"\\r\")", ImeGuard.isEnterText("\r\n") && ImeGuard.isEnterText("\r"))
    check("isEnterText(\"\\n\\n\") (only line breaks)", ImeGuard.isEnterText("\n\n"))
    check("isEnterText: null / \"\" / \"a\\n\" / \" \" / \"\\u2028\" / \"\\nb\" are not Enters",
        !ImeGuard.isEnterText(null) && !ImeGuard.isEnterText("") && !ImeGuard.isEnterText("a\n") && !ImeGuard.isEnterText(" ") &&
            !ImeGuard.isEnterText("\u2028") && !ImeGuard.isEnterText("\nb"))
    check("isEnterKeyCode: 66 + 160 yes; 29 / 67 / 0 no",
        ImeGuard.isEnterKeyCode(KEY_ENTER) && ImeGuard.isEnterKeyCode(KEY_NUMPAD_ENTER) && !ImeGuard.isEnterKeyCode(KEY_A) &&
            !ImeGuard.isEnterKeyCode(KEY_DEL) && !ImeGuard.isEnterKeyCode(0))
    val enterActs = listOf(ACTION_UNSPECIFIED, ACTION_NONE, ACTION_GO, ACTION_SEARCH, ACTION_SEND, ACTION_DONE).all { ImeGuard.isEnterAction(it) }
    check("isEnterAction: UNSPECIFIED/NONE/GO/SEARCH/SEND/DONE yes; NEXT/PREVIOUS no",
        enterActs && !ImeGuard.isEnterAction(ACTION_NEXT) && !ImeGuard.isEnterAction(ACTION_PREVIOUS))
    check("core constants mirror Android's (66, 160, 5, 7; ime05_test.sh re-checks them against android.jar)",
        ImeGuard.KEYCODE_ENTER == 66 && ImeGuard.KEYCODE_NUMPAD_ENTER == 160 && ImeGuard.IME_ACTION_NEXT == 5 && ImeGuard.IME_ACTION_PREVIOUS == 7)
}

/** Runs [script] unguarded and guarded (H1 and H0) and checks the guarded text; returns the guarded H1 connection. */
private fun both(name: String, expectGuarded: String, expectUnguardedH1: String?, script: (Conn) -> Unit): Conn {
    val off = fresh(guardOn = false); script(off)
    val on = fresh(guardOn = true); script(on)
    val on0 = fresh(guardOn = true, h0 = true); script(on0)
    val off0 = fresh(guardOn = false, h0 = true); script(off0)
    if (expectUnguardedH1 != null)
        check("$name: unguarded (vc31) H1 → ${show(expectUnguardedH1)} [newlines ${off.page.newlines}, dropped ${off.page.dropped}]",
            off.page.text == expectUnguardedH1) { "got ${show(off.page.text)}" }
    check("$name: guarded H1 → ${show(expectGuarded)} [newlines ${on.page.newlines}, finishes ${on.guardFinishes}]",
        on.page.text == expectGuarded) { "got ${show(on.page.text)}" }
    check("$name: guarded H0 → same text [unguarded H0 ${show(off0.page.text)}]", on0.page.text == expectGuarded) { "got ${show(on0.page.text)}" }
    check("$name: Enters in = Enters out (${on.enterIn} = ${on.enterOut}), page dropped 0", on.enterIn == on.enterOut && on.page.dropped == 0) {
        "in=${on.enterIn} out=${on.enterOut} dropped=${on.page.dropped}" }
    grammarOk(name, on.lines + off.lines + on0.lines)
    return on
}

private fun show(s: String) = "\"" + s.replace("\n", "\\n") + "\""

private fun gboardStyle() {
    // G1: LatinIME commitTyped: commit the composing word, then the key (caret after the word)
    val g1 = both("G1 Gboard on-word: region → commitText(word) → Enter key", "x CRLF\n y", "x CRLF\n y") { c ->
        c.setComposingRegion(W_FROM, W_TO); c.commitText("CRLF"); c.enterPair()
    }
    check("G1: guard=none (composition already ended by the commit), 0 finishes",
        g1.guardFinishes == 0 && g1.enterLines().single().contains("composing=false last=commit guard=none"))
    // G2: resumed suggestions: finishComposingText (caret stays), then the key
    val g2 = both("G2 Gboard on-word: region → finishComposingText → Enter key", SPLIT, SPLIT) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.finishComposingText(); c.enterPair()
    }
    check("G2: guard=none, 0 finishes, region end via=finish logged",
        g2.guardFinishes == 0 && g2.lines.contains("region end via=finish") && g2.enterLines().single().contains("guard=none"))
    // G3: ordinary typing: compose letters, commit word + space, Enter
    val g3 = both("G3 Gboard typing: compose → commit(word+space) → Enter", "x Cab \nRLF y", "x Cab \nRLF y") { c ->
        c.setComposingText("a"); c.setComposingText("ab"); c.commitText("ab "); c.enterPair()
    }
    check("G3: guard=none and no region lines for normal typing", g3.guardFinishes == 0 && g3.lines.none { it.startsWith("region") })
}

private fun sogouStyle() {
    val s1 = both("S1 Sogou-style: region (tap ON word) → Enter key DOWN/UP", SPLIT, DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.enterPair()
    }
    check("S1: exactly 1 guard finish, log `enter path=key composing=true last=region guard=finish n=1 guarded=1 since=region`",
        s1.guardFinishes == 1 && s1.enterLines() == listOf("enter path=key composing=true last=region guard=finish n=1 guarded=1 since=region")) {
        "${s1.enterLines()}" }
    check("S1: `region start` logged at the tap, no `region end` (the guard's Enter line covers it)",
        s1.lines.count { it == "region start" } == 1 && s1.lines.none { it.startsWith("region end") })
    val s2 = both("S2 Sogou-style: region → commitText(\"\\n\")", SPLIT, DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.commitText("\n")
    }
    check("S2: path=commit guard=finish, 1 finish", s2.guardFinishes == 1 && s2.enterLines().single().startsWith("enter path=commit composing=true"))
    val s3 = both("S3 Sogou-style: region → setComposingText(word again; caret after it) → Enter key", "x CRLF\n y", DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.setComposingText("CRLF"); c.enterPair()
    }
    check("S3: since=compose+region, last=compose", s3.enterLines().single().contains("last=compose guard=finish") &&
        s3.enterLines().single().endsWith("since=compose+region"))
    for (a in listOf(ACTION_DONE, ACTION_UNSPECIFIED, ACTION_NONE, ACTION_GO, ACTION_SEND, ACTION_SEARCH)) {
        val s4 = both("S4 Sogou-style: region → performEditorAction($a)", SPLIT, DOC) { c ->
            c.setComposingRegion(W_FROM, W_TO); c.performEditorAction(a)
        }
        check("S4($a): path=action guard=finish", s4.guardFinishes == 1 && s4.enterLines().single().startsWith("enter path=action composing=true"))
    }
    val s4n = both("S4n: region → performEditorAction(NEXT) is a focus move, not an Enter", DOC, DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.performEditorAction(ACTION_NEXT)
    }
    check("S4n: no enter line, no finish, still composing", s4n.enterLines().isEmpty() && s4n.guardFinishes == 0 && s4n.g.isComposing)
    val s5 = both("S5 numpad Enter: region → KEYCODE_NUMPAD_ENTER DOWN/UP", SPLIT, DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.sendKeyEvent(KEY_NUMPAD_ENTER, DOWN); c.sendKeyEvent(KEY_NUMPAD_ENTER, UP)
    }
    check("S5: guarded once", s5.guardFinishes == 1)
}

private fun noComposing() {
    val n1 = both("N1 tap past the line end (no span) → Enter key", "x CRLF y\n", "x CRLF y\n") { c -> c.setSelection(8); c.enterPair() }
    check("N1: guard=none, last=sel, since=sel", n1.guardFinishes == 0 &&
        n1.enterLines() == listOf("enter path=key composing=false last=sel guard=none n=1 guarded=0 since=sel")) { "${n1.enterLines()}" }
    val n2 = both("N2 no span → commitText(\"\\n\")", SPLIT, SPLIT) { c -> c.commitText("\n") }
    check("N2: guard=none", n2.guardFinishes == 0)
    val n3 = both("N3 3 Enters in a row, no span", "x C\n\n\nRLF y", "x C\n\n\nRLF y") { c -> c.enterPair(); c.enterPair(); c.enterPair() }
    check("N3: 3 lines n=1..3, guarded=0", n3.enterLines().size == 3 && n3.enterLines()[2].contains("n=3 guarded=0"))
}

private fun doubleEvents() {
    // held Enter: DOWN, DOWN(repeat), UP during a composition → 2 Enters, ONE finish
    val d1 = both("D1 region → Enter DOWN, DOWN (repeat), UP", "x C\n\nRLF y", null) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.sendKeyEvent(KEY_ENTER, DOWN); c.sendKeyEvent(KEY_ENTER, DOWN); c.sendKeyEvent(KEY_ENTER, UP)
    }
    check("D1: 2 Enters forwarded, 1 finish, second line guard=none", d1.enterOut == 2 && d1.guardFinishes == 1 &&
        d1.enterLines()[1].contains("composing=false last=enter guard=none n=2 guarded=1"))
    // an IME that sends BOTH a key and a "\n" commit for one press: 2 Enters in, 2 out — the guard adds or removes none
    val d2 = both("D2 region → Enter DOWN/UP + commitText(\"\\n\") (an IME's double send)", "x C\n\nRLF y", null) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.enterPair(); c.commitText("\n")
    }
    check("D2: 2 in = 2 out, 1 finish, `after guard: enter` logged", d2.enterIn == 2 && d2.enterOut == 2 && d2.guardFinishes == 1 &&
        d2.lines.contains("after guard: enter"))
    // Enter UP without its DOWN: forwarded, nothing inserted, no finish, counted
    val d3 = both("D3 region → Enter UP only (no DOWN)", DOC, DOC) { c -> c.setComposingRegion(W_FROM, W_TO); c.sendKeyEvent(KEY_ENTER, UP) }
    check("D3: orphan UP: no enter line, no finish, still composing, orphanUp=1",
        d3.enterLines().isEmpty() && d3.guardFinishes == 0 && d3.g.isComposing && d3.g.orphanUpCount == 1 && d3.totals.line().contains("orphanUp=1"))
    // ACTION_MULTIPLE Enter = not a DOWN/UP: forwarded as a plain key
    val d4 = both("D4 region → Enter ACTION_MULTIPLE", DOC, DOC) { c -> c.setComposingRegion(W_FROM, W_TO); c.sendKeyEvent(KEY_ENTER, MULTIPLE) }
    check("D4: no enter line, no finish", d4.enterLines().isEmpty() && d4.guardFinishes == 0)
    // two separate on-word taps + Enters: each guarded once
    val d5 = both("D5 twice: region → Enter, region → Enter", "x C\n\nRLF y", null) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.enterPair(); c.setComposingRegion(W_FROM, W_FROM + 1); c.enterPair()
    }
    check("D5: 2 finishes, totals enters=2 guarded=2 regions=2", d5.guardFinishes == 2 &&
        d5.totals.line().contains("enters=2 guarded=2") && d5.totals.line().endsWith("regions=2"))
}

private fun reentrancy() {
    // R1: the finish synchronously triggers an IME re-composition (impossible with Chromium's posted calls; model only)
    val c = fresh()
    c.setComposingRegion(W_FROM, W_TO)
    c.page.onFinish = { c.setComposingRegion(W_FROM, W_TO) }
    c.enterPair()
    check("R1 re-entrant region during the guard's finish: terminates, 1 finish, 1 Enter in = 1 out",
        c.guardFinishes == 1 && c.enterIn == 1 && c.enterOut == 1)
    check("R1: logs `after guard: region` + a new `region start`; guard state = composing (matches the page)",
        c.lines.contains("after guard: region") && c.lines.count { it == "region start" } == 2 && c.g.isComposing == c.page.composing)
    println("    R1 measured: page newlines=${c.page.newlines} dropped=${c.page.dropped} (a synchronous re-compose can't be fixed by a" +
        " pre-Enter finish; Chromium posts every call, so it can't happen there)")
    grammarOk("R1", c.lines)
    // R2: a nested Enter arrives while the guard's finish runs
    val d = fresh()
    d.setComposingRegion(W_FROM, W_TO)
    d.page.onFinish = { d.sendKeyEvent(KEY_ENTER, DOWN) }
    d.sendKeyEvent(KEY_ENTER, DOWN); d.sendKeyEvent(KEY_ENTER, UP)
    check("R2 nested Enter during the finish: 1 finish (nested one sees composing=false), 2 in = 2 out, 2 newlines, 0 dropped",
        d.guardFinishes == 1 && d.enterIn == 2 && d.enterOut == 2 && d.page.newlines == 2 && d.page.dropped == 0) {
        "fin=${d.guardFinishes} in=${d.enterIn} out=${d.enterOut} nl=${d.page.newlines}" }
    check("R2: second line `composing=false … guard=none n=2 guarded=1`",
        d.enterLines().size == 2 && d.enterLines()[1].contains("composing=false") && d.enterLines()[1].contains("guard=none n=2 guarded=1"))
    grammarOk("R2", d.lines)
}

private fun imePaths() {
    // P1: pinyin commit (the 前往行 follow-up): compose pinyin, pick a candidate (commit), Enter → guard=none
    val p1 = both("P1 pinyin: compose ni → nihao → commit 你好 → Enter", "x C你好\nRLF y", "x C你好\nRLF y") { c ->
        c.setComposingText("ni"); c.setComposingText("nihao"); c.commitText("你好"); c.enterPair()
    }
    check("P1: guard=none, last=commit, since=compose+commit", p1.guardFinishes == 0 &&
        p1.enterLines().single().contains("composing=false last=commit guard=none") && p1.enterLines().single().endsWith("since=compose+commit"))
    // P2: pinyin + Enter while composing (an IME that sends the key without committing): ends the pinyin as typed, then 1 newline
    both("P2 pinyin composing → Enter key (no commit)", "x Cnihao\nRLF y", "x CnihaoRLF y") { c ->
        c.setComposingText("ni"); c.setComposingText("nihao"); c.enterPair()
    }
    // P3: Chinese-IME convention: Enter = commit the raw letters, NO Enter sent → nothing the guard can see (and nothing to fix)
    val p3 = both("P3 pinyin, Enter = commit raw letters only (no Enter event)", "x CnihaoRLF y", "x CnihaoRLF y") { c ->
        c.setComposingText("ni"); c.setComposingText("nihao"); c.commitText("nihao")
    }
    check("P3: no enter line", p3.enterLines().isEmpty())
}

private fun diagCases() {
    // X1 = P02-W case (d): the IME treats Enter as "confirm the composition" (commit, no Enter) and re-composes the word at
    // the caret again. No Enter ever reaches the connection: the guard can't fix it, the log must show it.
    val x1 = both("X1 case (d): region → commit(word) → region → commit(word) (two dead presses, no Enter sent)", DOC, DOC) { c ->
        c.setComposingRegion(W_FROM, W_TO); c.commitText("CRLF"); c.setSelection(TAP); c.setComposingRegion(W_FROM, W_TO); c.commitText("CRLF")
        c.setSelection(TAP)
    }
    check("X1: diag shows it: region start ×2 + region end via=commit ×2, 0 enter lines",
        x1.lines.count { it == "region start" } == 2 && x1.lines.count { it == "region end via=commit" } == 2 && x1.enterLines().isEmpty())
    // X2 = the guard's known hazard: an IME that sends its Enter key FIRST and commits the word AFTER (key → commit).
    // Unguarded this is also 「尚無變更」; guarded, the commit lands as an insert (the composition is gone) → duplicated letters.
    // Same IME in a plain EditText loses its newline too (the span grows over the "\n" and the commit replaces it), so a
    // shipping IME is unlikely to do this; the device recipe checks the text, and `after guard: commit` names it.
    val off = fresh(guardOn = false)
    val on = fresh(guardOn = true)
    for (c in listOf(off, on)) { c.setComposingRegion(W_FROM, W_TO); c.enterPair(); c.commitText("CRLF") }
    check("X2 hazard (key → commit): unguarded = ${show(DOC)} (dead, as vc31)", off.page.text == DOC)
    check("X2 hazard measured: guarded = ${show(on.page.text)}; `after guard: commit` logged", on.lines.contains("after guard: commit"))
    println("    X2 measured: guarded text ${show(on.page.text)} (duplicated letters = what the device text check must catch)")
    grammarOk("X2", on.lines + off.lines)
}

private fun lifecycle() {
    val c = fresh()
    c.setComposingRegion(W_FROM, W_TO); c.closeConnection()
    check("L1 closeConnection: composing=false, closed, `region end via=close`", !c.g.isComposing && c.g.isClosed && c.lines.contains("region end via=close"))
    val e = fresh()
    e.setComposingText("ab"); e.setComposingText(""); e.enterPair()
    check("L2 setComposingText(\"\") ends the composition: Enter guard=none", e.guardFinishes == 0 && e.enterLines().single().contains("composing=false last=compose"))
    val r = fresh()
    r.setComposingRegion(W_FROM, W_TO); r.setComposingRegion(4, 4); r.enterPair()
    check("L3 setComposingRegion(x, x) ends it: `region end via=empty`, guard=none", r.guardFinishes == 0 && r.lines.contains("region end via=empty"))
    val p = fresh()
    p.setComposingRegion(W_FROM, W_TO); p.replaceText(0, 1, "z"); p.enterPair()
    check("L4 replaceText ends it: `region end via=replace`, guard=none", p.guardFinishes == 0 && p.lines.contains("region end via=replace"))
    val d = fresh()
    d.setComposingRegion(W_FROM, W_TO); d.deleteSurroundingText(1); d.enterPair()
    check("L5 deleteSurroundingText keeps the span: guarded once, since=region+del", d.guardFinishes == 1 &&
        d.enterLines().single().endsWith("since=region+del") && d.page.dropped == 0)
    val k = fresh()
    k.setComposingRegion(W_FROM, W_TO); k.sendKeyEvent(KEY_DEL, DOWN); k.sendKeyEvent(KEY_DEL, UP); k.enterPair()
    check("L6 a non-Enter key keeps the span: guarded once, since=region+key (no key code anywhere)", k.guardFinishes == 1 &&
        k.enterLines().single().endsWith("since=region+key") && k.lines.none { it.contains("67") })
    val o = fresh()
    check("L7 `ic on` line = the EditorInfo flags as hex", o.lines.firstOrNull() == "ic on inputType=0x20001 imeOptions=0x40000006") { "${o.lines}" }
    val neg = ImeGuard(ImeGuard.Totals()) { line -> check("L8 negative imeOptions (IME_FLAG_FORCE_ASCII) as unsigned hex", line.matches(Regex("^ic on inputType=0x1 imeOptions=0x80000000$"))) }
    neg.opened(1, Int.MIN_VALUE)
    grammarOk("L1-L7", c.lines + e.lines + r.lines + p.lines + d.lines + k.lines + o.lines)
}

/** Seeded random IME call sequences through the guarded model: invariants at every step. */
private fun fuzz(seed: Long, steps: Int, h0: Boolean) {
    val rnd = java.util.Random(seed)
    val c = Conn(Page("alpha beta\ngamma delta\nepsilon", 3, dropOnlyAfterChange = h0), guardOn = true)
    var mismatch = 0
    var firstBad = ""
    for (i in 0 until steps) {
        val len = c.page.sb.length
        when (rnd.nextInt(14)) {
            0 -> { val a = rnd.nextInt(len + 1); val b = (a + rnd.nextInt(6)).coerceAtMost(len); c.setComposingRegion(a, b) }
            1 -> c.setComposingText(listOf("", "a", "ab", "xyz", "你")[rnd.nextInt(5)])
            2 -> c.commitText(listOf("q", "word ", "你好", "")[rnd.nextInt(4)])
            3 -> c.commitText("\n")
            4, 5 -> { c.sendKeyEvent(KEY_ENTER, DOWN); if (rnd.nextInt(4) != 0) c.sendKeyEvent(KEY_ENTER, UP) }
            6 -> c.sendKeyEvent(KEY_ENTER, UP)
            7 -> c.finishComposingText()
            8 -> { c.performEditorAction(listOf(ACTION_DONE, ACTION_NEXT, ACTION_UNSPECIFIED, ACTION_PREVIOUS)[rnd.nextInt(4)]) }
            9 -> c.deleteSurroundingText(rnd.nextInt(3))
            10 -> c.setSelection(rnd.nextInt(len + 1))
            11 -> { c.sendKeyEvent(KEY_A, DOWN); c.sendKeyEvent(KEY_A, UP) }
            12 -> { val a = rnd.nextInt(len + 1); c.replaceText(a, a, "r") }
            else -> c.sendKeyEvent(KEY_NUMPAD_ENTER, DOWN)
        }
        if (c.g.isComposing != c.page.composing) { mismatch++; if (firstBad.isEmpty()) firstBad = "step $i" }
    }
    val tag = if (h0) "H0" else "H1"
    check("F-$tag seed $seed: $steps calls, guard's composing flag = the page's at every step", mismatch == 0) { "mismatch=$mismatch first=$firstBad" }
    check("F-$tag seed $seed: Enters in = out (${c.enterIn} = ${c.enterOut}), every Enter made exactly one newline (${c.page.newlines}), dropped ${c.page.dropped}",
        c.enterIn == c.enterOut && c.page.newlines == c.enterOut && c.page.dropped == 0)
    check("F-$tag seed $seed: guard finishes (${c.guardFinishes}) = guarded count (${c.g.guardedCount}) ≤ Enters (${c.g.enterCount})",
        c.guardFinishes == c.g.guardedCount && c.guardFinishes <= c.g.enterCount && c.g.enterCount == c.enterIn)
    grammarOk("F-$tag seed $seed", c.lines)
    println("    F-$tag seed $seed measured: Enters ${c.enterIn}, guarded ${c.guardFinishes}, newlines ${c.page.newlines}, log lines ${c.lines.size}")
}

private fun threads() {
    val totals = ImeGuard.Totals()
    val n = 4; val per = 10_000
    val ts = (0 until n).map { t ->
        Thread {
            val g = ImeGuard(totals) { }
            for (i in 0 until per) {
                g.composingRegion(false)
                if (g.enterKey(true) != Act.FINISH_FIRST) throw IllegalStateException("thread $t step $i")
                g.enterKey(false)
            }
        }
    }
    val t0 = System.nanoTime()
    ts.forEach { it.start() }; ts.forEach { it.join() }
    val ms = (System.nanoTime() - t0) / 1_000_000
    val line = totals.line()
    check("T1 4 threads × 10,000 guarded Enters on shared Totals: enters=40000 guarded=40000 up=40000 regions=40000 ($ms ms)",
        totals.enters() == n * per && totals.guarded() == n * per && line.contains("up=40000") && line.endsWith("regions=40000")) { line }
}

// ed10 (1.0, sec-0.5 N-5): a release build (perKey = false, SealedWebView passes debuggable(context)) logs no per-input
// line — only `ic on` per connection; the guard acts and counts exactly as with perKey = true (same text, finishes, totals).
private fun releaseQuiet() {
    val scripts: List<Pair<String, (Conn) -> Unit>> = listOf(
        "region → Enter key" to { c: Conn -> c.setComposingRegion(W_FROM, W_TO); c.enterPair() },
        "region → commitText(\"\\n\") ×2" to { c: Conn -> c.setComposingRegion(W_FROM, W_TO); c.commitText("\n"); c.commitText("\n") },
        "compose → finish → region → action" to { c: Conn -> c.setComposingText("ab"); c.finishComposingText(); c.setComposingRegion(W_FROM, W_TO); c.performEditorAction(ACTION_DONE) },
        "plain Enter, no composition" to { c: Conn -> c.enterPair() },
    )
    for ((name, script) in scripts) {
        val dbg = Conn(Page(DOC, TAP)).also(script)
        val rel = Conn(Page(DOC, TAP), perKey = false).also(script)
        check("N5 $name: release logs only `ic on` (${rel.lines.size} line), debuggable logs ${dbg.lines.size}",
            rel.lines.size == 1 && rel.lines[0].startsWith("ic on ") && dbg.lines.any { it.startsWith("enter ") }) { "${rel.lines}" }
        check("N5 $name: same text, guard finishes and totals with perKey off",
            rel.page.text == dbg.page.text && rel.guardFinishes == dbg.guardFinishes && rel.totals.line() == dbg.totals.line() &&
                rel.g.enterCount == dbg.g.enterCount && rel.g.guardedCount == dbg.g.guardedCount) {
            "text ${show(rel.page.text)} vs ${show(dbg.page.text)}; ${rel.totals.line()} vs ${dbg.totals.line()}" }
        grammarOk("N5 $name (release)", rel.lines)
    }
}

fun main(args: Array<String>) {
    println("== ime05 ImeGuard JVM test")
    classifiers()
    gboardStyle()
    sogouStyle()
    noComposing()
    doubleEvents()
    reentrancy()
    imePaths()
    diagCases()
    lifecycle()
    releaseQuiet()
    for (s in listOf(1L, 2L, 3L, 20261114L)) { fuzz(s, 20_000, h0 = false); fuzz(s, 20_000, h0 = true) }
    threads()
    println("grammar: $grammarLines log lines checked")
    println("IME05 JVM: $passed/${passed + failed} passed")
    if (failed != 0) System.exit(1)
}
