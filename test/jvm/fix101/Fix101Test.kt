package com.lulabs.consolu.ui.files

import java.io.File

/*
 * Consolu 1.2.39 lane C74-B — fix101. No JUnit; tools/fix101_test.sh. The NEW functions are reached by reflection, so the
 * vc85 CONTROL compiles and FAILS row by row (a missing class / method is a [FAIL], not a compile error).
 *  A. item 1 (test phone 1.2.38 P2k: the 「Nothing matches」 card gave no pull line at all after a D1 drop, keyboard up or down):
 *     PullRules.filterPullable (a no-match / only-hidden card pulls on any open connection, whatever the load state),
 *     PullRules.downDeclined (why an unclaimed DOWN wasn't claimed), and a gesture model proving that every pull-shaped
 *     drag on the card now logs at least one `pull:` line for every gate state (P2k's silence can't come back).
 *     Source rows: FilesActivity's card gate ORs filterPullable with the kept statePullable literal and logs the gate on
 *     change; PullRefresh notes downDeclined right after the claimDown branch, inside the DOWN case.
 *  B. item 2 (test phone 1.2.38 cleanup: a long-press on a Hosts row sometimes connected): HoldRules.threshold / isHold, and an
 *     Android click model (long-press callback runs only if timeout + main-thread lag ≤ hold) over holds × lags × timeouts:
 *     a hold ≥ the device's long-press time never connects; a short tap still connects. Source row: HostsTab.hostRow's card
 *     click asks HoldRules.isHold with the events' own hold time and opens actions(h, live) for a hold.
 *  C. item 4 (rev-vc85 NIT-3): TabRules.rootUpgrade truth table; source row: EditorActivity.openFile's existing-tab branch
 *     calls openAsRootNow() when TabRules.rootUpgrade(asRoot, ui.rootOffer, session.isOpened), before its return.
 *  C74-F (rev-vc86): S. src() strips comments first (SHOULD-2: a source row can't pass on a comment; mutant M1 must fail);
 *     B adds SHOULD-1 rows: HoldRules.freshHold model (a stale hold → a later click connects; a fresh slow tap → sheet;
 *     long-press never connects) + a source row for the UP's upAt and the click's fresh read.
 *  C75-B (1.2.40 vc87): rev-vc86b NIT-A — the fresh-read row is anchored inside the click listener and needs `val held =
 *     …freshHold(…)` and `upAt = ev.eventTime` ending its statement (mutants M2 / M3 fail); item 1 — HoldRules.clickLine
 *     format, the click's one ConsoluConn `hold:` line, and the test phone judgement row (lp 500 → thr 375: 320 ms connects).
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

/** Reflection call on a Kotlin `object` (INSTANCE); null + a note when the class or method is missing (vc85 CONTROL). */
private fun obj(cls: String, name: String, vararg args: Any?): Any? {
    return try {
        val c = Class.forName(cls)
        val inst = c.getField("INSTANCE").get(null)
        val m = c.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
            ?: throw NoSuchMethodException("$cls.$name/${args.size}")
        m.invoke(inst, *args)
    } catch (t: Throwable) {
        val r = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        missing.add("${r.javaClass.simpleName}: ${r.message}"); null
    }
}
private val missing = LinkedHashSet<String>()

private const val PR = "com.lulabs.consolu.ui.files.PullRules"
private const val HR = "com.lulabs.consolu.ui.kit.HoldRules"
private const val TR = "com.lulabs.consolu.ui.edit.TabRules"

private fun src(prop: String): String {
    val p = System.getProperty(prop) ?: return ""
    val f = File(p)
    return if (f.isFile) stripComments(f.readText()) else ""
}

/**
 * 1.2.39 C74-F (rev-vc86 SHOULD-2): Kotlin source with every comment removed (`//` line comments and nested block
 * comments → one space / kept newlines), so a source row can't be met by code that only appears in a comment. String
 * aware: `//` and block-comment openers inside "…", """…""" and '…' literals (URLs, regexes) stay, including inside `${…}` templates.
 */
internal fun stripComments(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    val n = s.length
    fun at(k: Int, t: String) = s.startsWith(t, k)
    // forward decl via local funs: code scanner returns the index after it stops (at an unmatched '}' when inTemplate)
    lateinit var code: (Int, Boolean) -> Int
    fun str(start: Int, raw: Boolean): Int { // start = index of the opening quote(s); copies through the closing quote(s)
        var k = start + if (raw) 3 else 1
        out.append(s, start, k)
        while (k < n) {
            if (raw && at(k, "\"\"\"")) { // a raw string may end in more than 3 quotes: the last 3 close it
                var e = k; while (e < n && s[e] == '"') e++
                out.append(s, k, e); return e
            }
            val c = s[k]
            if (!raw && c == '\\' && k + 1 < n) { out.append(s, k, k + 2); k += 2; continue }
            if (!raw && c == '"') { out.append(c); return k + 1 }
            if (!raw && c == '\n') { out.append(c); return k + 1 } // unterminated: stop at the line end
            if (c == '$' && k + 1 < n && s[k + 1] == '{') { out.append("\${"); k = code(k + 2, true); continue }
            out.append(c); k++
        }
        return k
    }
    code = { start, inTemplate ->
        var k = start; var depth = 0; var stop = -1
        while (k < n && stop < 0) {
            when {
                at(k, "//") -> { while (k < n && s[k] != '\n') k++; out.append(' ') }
                at(k, "/*") -> {
                    var d = 0
                    while (k < n) {
                        if (at(k, "/*")) { d++; k += 2 } else if (at(k, "*/")) { d--; k += 2; if (d == 0) break }
                        else { if (s[k] == '\n') out.append('\n'); k++ }
                    }
                    out.append(' ')
                }
                at(k, "\"\"\"") -> k = str(k, true)
                s[k] == '"' -> k = str(k, false)
                s[k] == '\'' -> { // char literal: '\'' / 'x' / '\u0041'; copy to the closing quote on this line
                    var e = k + 1
                    while (e < n && s[e] != '\'' && s[e] != '\n') { if (s[e] == '\\') e++; e++ }
                    e = Math.min(n, e + 1); out.append(s, k, e); k = e
                }
                s[k] == '{' -> { depth++; out.append('{'); k++ }
                s[k] == '}' -> {
                    if (inTemplate && depth == 0) { out.append('}'); stop = k + 1 } else { depth--; out.append('}'); k++ }
                }
                else -> { out.append(s[k]); k++ }
            }
        }
        if (stop >= 0) stop else k
    }
    while (i < n) i = code(i, false).let { if (it <= i) i + 1 else it }
    return out.toString()
}

/** The text of the function whose header starts at [head], up to its matching closing brace. */
private fun fnBody(s: String, head: String): String {
    val i = s.indexOf(head); if (i < 0) return ""
    val b = s.indexOf('{', i); if (b < 0) return ""
    var d = 0
    for (k in b until s.length) { when (s[k]) { '{' -> d++; '}' -> { d--; if (d == 0) return s.substring(i, k + 1) } } }
    return s.substring(i)
}

private fun order(s: String, vararg parts: String): Boolean {
    var at = 0
    for (p in parts) { val k = s.indexOf(p, at); if (k < 0) return false; at = k + p.length }
    return true
}

/** C75-B (rev-vc86b NIT-A): the body of hostRow's `card.setOnClickListener { … }` lambda (rows anchored inside the listener). */
private fun clickBody(hr: String): String = fnBody(hr, "card.setOnClickListener {")

// ------------------------------------------------------------------------------------------------ A
private fun groupA() {
    // A1 filterPullable truth table vs an independent statement
    var bad = 0; var n = 0
    for (open in listOf(false, true)) for (listEmpty in listOf(false, true)) for (shownEmpty in listOf(false, true)) {
        n++
        val want = open && !listEmpty && shownEmpty
        val got = obj(PR, "filterPullable", open, listEmpty, shownEmpty)
        if (got != want) { bad++; println("   filterPullable($open,$listEmpty,$shownEmpty)=$got want=$want") }
    }
    check("A.filterPullable_table_${n}", bad == 0 && n == 8) { "bad=$bad $missing" }

    // A2 the card gate as FilesActivity computes it (statePullable || filterPullable), every card × load × phase
    val loads = try { Class.forName("$PR\$Load").enumConstants.toList() } catch (t: Throwable) { emptyList<Any>() }
    bad = 0; n = 0
    data class Card(val name: String, val listEmpty: Boolean, val shownEmpty: Boolean)
    val cards = listOf(Card("empty folder", true, true), Card("no match", false, true), Card("error", true, true))
    for (open in listOf(false, true)) for (ld in loads) for (c in cards) {
        n++
        val ln = ld.toString()
        val sp = obj(PR, "statePullable", open, ld) == true
        val fp = obj(PR, "filterPullable", open, c.listEmpty, c.shownEmpty) == true
        val gate = sp || fp
        val want = open && (ln == "OK" || ln == "ERROR" || (c.name == "no match"))
        if (gate != want) { bad++; println("   gate open=$open load=$ln card=${c.name} got=$gate want=$want") }
    }
    check("A.card_gate_${n}_cases_no_match_pulls_on_any_load", bad == 0 && n == 24) { "bad=$bad n=$n $missing" }
    check("A.statePullable_unchanged_LOADING_IDLE_false",
        loads.size == 4 && loads.filter { it.toString() == "LOADING" || it.toString() == "IDLE" }.all { obj(PR, "statePullable", true, it) == false })

    // A3 downDeclined
    check("A.downDeclined", obj(PR, "downDeclined", false, false) == "disabled" && obj(PR, "downDeclined", false, true) == "disabled"
        && obj(PR, "downDeclined", true, true) == "refreshing" && obj(PR, "downDeclined", true, false) == null && missing.none { it.contains("downDeclined") }) { "$missing" }

    // A4 gesture model on the card (PullRefresh.onTouchEvent): DOWN claimed → the MOVE logs start or declined; unclaimed →
    // the DOWN logs downDeclined. Every pull-shaped drag must give ≥ 1 line in every gate state.
    val slop = 24
    bad = 0; n = 0
    for (en in listOf(false, true)) for (rf in listOf(false, true)) for (p in 1..2) for (dy in listOf(30f, 200f, 880f)) {
        n++
        val lines = ArrayList<String>()
        val claimed = obj(PR, "claimDown", en, rf) == true
        if (claimed) {
            val s = obj(PR, "starts", dy, 0f, slop, true, en, rf, p) == true
            if (s) lines.add("start") else (obj(PR, "declined", dy, 0f, slop, true, en, rf, p) as? String)?.let { lines.add("declined why=$it") }
        } else (obj(PR, "downDeclined", en, rf) as? String)?.let { lines.add("declined why=$it") }
        if (lines.isEmpty()) { bad++; if (bad < 5) println("   silent: en=$en rf=$rf p=$p dy=$dy") }
    }
    check("A.card_drag_never_silent_${n}_cases", bad == 0 && n == 24) { "bad=$bad $missing" }

    // A5 source rows
    val fa = src("fix101.files")
    val rc = fnBody(fa, "private fun renderContent()")
    check("A.src_gate_ors_filterPullable", rc.contains("PullRules.statePullable(c?.phase == FilesHub.Phase.OPEN, pl)")
        && rc.contains("PullRules.filterPullable(c?.phase == FilesHub.Phase.OPEN, all.isEmpty(), shown.isEmpty())")
        && order(rc, "statePull.enabledPull = st != null && !dead &&", "PullRules.statePullable(", "||", "PullRules.filterPullable("))
    check("A.src_gate_logged_on_change", rc.contains("\"pull: card gate on=\${statePull.enabledPull}") && rc.contains("if (gate != cardGateLogged)"))
    val ui = src("fix101.filesui")
    val te = fnBody(ui, "override fun onTouchEvent(e: MotionEvent)")
    check("A.src_down_declined_after_claim", order(te, "MotionEvent.ACTION_DOWN ->", "PullRules.claimDown(enabledPull, refreshing)", "return true }",
        "noteDecline(PullRules.downDeclined(enabledPull, refreshing))", "MotionEvent.ACTION_POINTER_DOWN"))
}

// ------------------------------------------------------------------------------------------------ B
private fun groupB() {
    val t400 = obj(HR, "threshold", 400L); val t500 = obj(HR, "threshold", 500L); val t1000 = obj(HR, "threshold", 1000L)
    val t300 = obj(HR, "threshold", 300L); val t0 = obj(HR, "threshold", 0L)
    check("B.threshold_values", t400 == 300L && t500 == 375L && t1000 == 750L && t300 == 300L && t0 == 300L) { "$t400 $t500 $t1000 $t300 $t0 $missing" }
    check("B.unknown_hold_is_a_tap", obj(HR, "isHold", 0L, 400L) == false && obj(HR, "isHold", -5L, 400L) == false)

    // Android click model: the long-press callback runs (menu, click suppressed) iff timeout + lag ≤ hold; otherwise the click
    // runs our listener. vc85's listener always connected.
    var bad = 0; var n = 0; var connectsOnHold = 0; var tapConnects = 0; var taps = 0
    for (lp in listOf(400L, 500L, 1000L, 1500L)) for (lag in listOf(0L, 50L, 200L, 800L)) {
        var d = 25L
        while (d <= 2500L) {
            n++
            val longRan = lp + lag <= d
            val hold = obj(HR, "isHold", d, lp) == true
            val outcome = if (longRan) "menu" else if (hold) "menu" else "connect"
            if (d >= lp && outcome == "connect") connectsOnHold++
            if (d < 250L) { taps++; if (outcome == "connect") tapConnects++ }
            val th = obj(HR, "threshold", lp) as? Long ?: -1L
            if (hold != (d >= th)) bad++
            d += 25L
        }
    }
    check("B.hold_never_connects_${n}_cases", connectsOnHold == 0 && n > 0 && missing.none { it.contains("HoldRules") }) { "connectsOnHold=$connectsOnHold $missing" }
    check("B.short_tap_connects", taps > 0 && tapConnects == taps) { "$tapConnects/$taps" }
    check("B.isHold_matches_threshold", bad == 0) { "bad=$bad" }

    val ht = src("fix101.hosts")
    val hr = fnBody(ht, "private fun hostRow(")
    // C74-F: widened to the SHOULD-1 shape (the UP branch also stores upAt; the click reads a fresh hold) — same meaning.
    check("B.src_hold_time_from_event_clocks", order(hr, "MotionEvent.ACTION_UP ->", "heldMs = ev.eventTime - ev.downTime")
        && hr.contains("MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL -> heldMs = 0L"))
    // C75-B (item 1): the click reads the timeout once into lpMs (so the logged lp is the judged lp) — same meaning.
    // C75-F (rev-vc87 NIT-1): the vc86 inline `isHold(held, …getLongPressTimeout()…)` alternative is dropped — it let a click
    // that judges with a 2nd timeout read while logging lpMs (mutant V8) pass. The vc86 HostsTab now fails this row (expected).
    check("B.src_click_hold_opens_menu_else_connects", order(clickBody(hr), "val held =", "heldMs = 0L",
            "val lpMs = android.view.ViewConfiguration.getLongPressTimeout().toLong()",
            "val asHold = com.lulabs.consolu.ui.kit.HoldRules.isHold(held, lpMs)", "if (asHold) {", "actions(h, live)", "act.flow.connect(h)")
        && hr.contains("card.setOnLongClickListener { if (OpenGuard.idle(act.stage)) { Haptics.longPress(it); actions(h, live) }; true }"))

    // C74-F (rev-vc86 SHOULD-1): a stale hold (a touch that ended without a click) must not reach a later non-touch click.
    // Model of hostRow's listeners over HoldRules.freshHold: touch(down, up) sets heldMs/upAt; click(now) reads the fresh hold.
    class Row(val lp: Long) {
        var heldMs = 0L; var upAt = 0L
        fun touch(down: Long, up: Long) { heldMs = 0L; heldMs = up - down; upAt = up }
        fun click(now: Long): String {
            val held = (obj(HR, "freshHold", heldMs, upAt, now) as? Long) ?: heldMs // CONTROL (no freshHold): the vc86 read
            heldMs = 0L
            return if (obj(HR, "isHold", held, lp) == true) "sheet" else "connect"
        }
    }
    var staleBad = 0; var staleN = 0
    for (lp in listOf(400L, 500L, 1000L)) for (hold in listOf(lp, lp + 300L, 2000L, 320L)) for (later in listOf(600L, 2000L, 30000L)) {
        staleN++
        val r = Row(lp); r.touch(100_000L, 100_000L + hold) // long-press (or a slide-off): no click follows the UP
        if (r.click(100_000L + hold + later) != "connect") staleBad++ // TalkBack / Enter click later on the same card
    }
    check("B.stale_hold_then_click_2s_later_connects_${staleN}_cases", staleBad == 0 && missing.none { it.contains("freshHold") }) { "bad=$staleBad $missing" }
    var freshBad = 0; var freshN = 0
    for (lp in listOf(400L, 500L, 1000L)) {
        val th = obj(HR, "threshold", lp) as? Long ?: -1L
        for (hold in listOf(th, th + 20L, lp - 1L)) for (gap in listOf(1L, 16L, 120L, 500L)) {
            if (hold < th) continue
            freshN++
            val r = Row(lp); r.touch(50_000L, 50_000L + hold)
            if (r.click(50_000L + hold + gap) != "sheet") freshBad++ // the UP's own PerformClick: a slow tap → sheet
        }
    }
    val r320 = Row(400L); r320.touch(10_000L, 10_320L)
    check("B.fresh_slow_tap_opens_sheet_${freshN}_cases_and_320ms", freshN > 0 && freshBad == 0 && r320.click(10_325L) == "sheet"
        && missing.none { it.contains("freshHold") }) { "bad=$freshBad/$freshN $missing" }
    // long-press: the system long-click runs (menu) and consumes, so no click; if a click ever came fresh it is the sheet too
    var lpBad = 0
    for (lp in listOf(400L, 500L, 1000L)) for (hold in listOf(lp, lp + 50L, 3000L)) {
        val r = Row(lp); r.touch(1_000L, 1_000L + hold)
        if (r.click(1_000L + hold + 5L) == "connect") lpBad++
        if (obj(HR, "freshHold", hold, 1_000L + hold, 1_000L + hold - 1L) != 0L) lpBad++ // a clock that ran backwards: unknown
    }
    check("B.long_press_never_connects_fresh_or_skewed", lpBad == 0 && missing.none { it.contains("freshHold") }) { "bad=$lpBad $missing" }
    // C75-B (rev-vc86b NIT-A): the UP must store the event time itself (M3 `upAt = ev.eventTime * 0` fails), and the click
    // must ASSIGN `held` from freshHold inside the click listener (M2 — freshHold called, result discarded — fails).
    val upIdx = hr.indexOf("MotionEvent.ACTION_UP ->"); val clickIdx = hr.indexOf("card.setOnClickListener {")
    val upOk = upIdx >= 0 && clickIdx > upIdx &&
        (Regex("""upAt = ev\.eventTime\s*[};\n]""").find(hr, upIdx)?.let { it.range.first < clickIdx } == true)
    val cb = clickBody(hr)
    val readOk = (Regex("""val held = [\w.]*HoldRules\.freshHold\(heldMs, upAt, [\w.]*SystemClock\.uptimeMillis\(\)\)""").containsMatchIn(cb)
            && order(cb, "HoldRules.freshHold(", "HoldRules.isHold(held,"))
        || Regex("""val held = if \(\s*[\w.]*SystemClock\.uptimeMillis\(\)\s*-\s*upAt\s*<=\s*500L\s*\)\s*heldMs else 0L""").containsMatchIn(cb)
    check("B.src_click_reads_fresh_hold", upOk && readOk) { "upOk=$upOk readOk=$readOk" }

    // C75-B (item 1): the click logs one ConsoluConn line `hold: lp=… thr=… held=… fresh=… -> sheet|connect` (numbers only).
    val l500 = obj(HR, "clickLine", 500L, 320L, 320L, false); val l400 = obj(HR, "clickLine", 400L, 0L, 0L, true)
    check("B.clickLine_format", l500 == "hold: lp=500 thr=375 held=320 fresh=320 -> connect"
        && l400 == "hold: lp=400 thr=300 held=0 fresh=0 -> sheet") { "$l500 | $l400 $missing" }
    check("B.src_click_logs_hold_line", order(cb, "val rawHeld = heldMs", "val held =", "val asHold =",
        "android.util.Log.i(com.lulabs.consolu.service.SessionManager.CONN_LOG_TAG, com.lulabs.consolu.ui.kit.HoldRules.clickLine(lpMs, rawHeld, held, asHold))",
        "if (asHold) {") && !Regex("""clickLine\([^)]*\bh\.""").containsMatchIn(cb)
        // C75-F (rev-vc87 NIT-1): the timeout is read exactly once in the click and that read is what isHold judges with.
        && Regex("""getLongPressTimeout\(\)""").findAll(cb).count() == 1
        && Regex("""HoldRules\.isHold\(held, lpMs\)""").containsMatchIn(cb)) {
        "lpReads=${Regex("""getLongPressTimeout\(\)""").findAll(cb).count()} isHoldLp=${Regex("""HoldRules\.isHold\(held, lpMs\)""").containsMatchIn(cb)}" }
    // C75-B (item 1 judgement, test phone Touch-and-hold delay "Short (0.5 seconds)" = 500 ms, read by C75-P0): thr 375 ms, so the
    // vc86 phone round's 320 ms tap connecting is by design, and holds ≥ 375 ms (its 400–1000 ms holds) open the sheet.
    val ph = Row(500L); ph.touch(20_000L, 20_320L); val phTap = ph.click(20_325L)
    val phH = Row(500L); phH.touch(30_000L, 30_400L); val phHold = phH.click(30_405L)
    check("B.phone_lp500_320ms_connects_400ms_sheet", obj(HR, "threshold", 500L) == 375L && phTap == "connect" && phHold == "sheet") { "$phTap $phHold" }
}

// ------------------------------------------------------------------------------------------------ C
private fun groupC() {
    var bad = 0; var n = 0
    for (w in listOf(false, true)) for (o in listOf(false, true)) for (op in listOf(false, true)) {
        n++
        val want = w && o && !op
        if (obj(TR, "rootUpgrade", w, o, op) != want) bad++
    }
    check("C.rootUpgrade_table_${n}", bad == 0 && n == 8 && missing.none { it.contains("rootUpgrade") }) { "bad=$bad $missing" }
    val ed = src("fix101.editor")
    val of = fnBody(ed, "private fun openFile(")
    val find = of.indexOf("TabRules.find(infos(), hostId, path)?.let { info ->")
    val up = of.indexOf("inTab(t) { if (TabRules.rootUpgrade(asRoot, ui.rootOffer, session.isOpened)) openAsRootNow() }")
    val ret = if (find < 0) -1 else of.indexOf("\n            return\n", find) // the branch's own final return (not `?: return`)
    check("C.src_openFile_existing_tab_upgrades_to_root", find >= 0 && up > find && ret > up) { "find=$find up=$up ret=$ret" }
    check("C.src_openAsRootNow_still_guards_opened", fnBody(ed, "private fun openAsRootNow()").contains("if (isDestroyed || st.closed || session.isOpened) return"))
}

// ------------------------------------------------------------------------------------------------ S
/** C74-F (rev-vc86 SHOULD-2): the comment stripper behind src() — comments go, literals stay. */
private fun groupS() {
    val q = "\""
    val input = listOf(
        "val u = ${q}https://lulabs.example/a//b${q} // tail comment act.flow.connect(h)",
        "/* block /* nested */ still comment HoldRules.isHold(held, x) */ val k = 1",
        "val t = ${q}a \${f(${q}//x${q})} b /* not a comment */${q}",
        "val c = '/'; val d = '\\''",
        "    // MUTANT: MotionEvent.ACTION_UP -> heldMs = ev.eventTime - ev.downTime",
        "val r = $q$q${q}raw // kept /* kept */$q$q$q // gone").joinToString("\n")
    val out = stripComments(input)
    val ok = out.contains("https://lulabs.example/a//b") && !out.contains("tail comment") && !out.contains("act.flow.connect")
        && !out.contains("nested") && !out.contains("HoldRules") && out.contains("val k = 1")
        && out.contains("\${f(${q}//x${q})} b /* not a comment */") && out.contains("val c = '/'; val d = '\\''")
        && !out.contains("MUTANT") && !out.contains("heldMs") && out.contains("raw // kept /* kept */") && !out.contains("gone")
        && out.count { it == '\n' } == input.count { it == '\n' }
    check("S.src_strips_comments_keeps_literals", ok) { "out=<<$out>>" }
}

// ------------------------------------------------------------------------------------------------ D
/** 1.2.40 C75-B (NEXT_POST A-N2 remainder): the Glance card's trailing text is capped at 2 lines with an end ellipsis. */
private fun groupD() {
    val gv = src("fix101.glance")
    check("D.src_glance_trail_max_2_lines_ellipsized", Regex(
        """val trail: TextView = Ui\.text\(ctx, null, Type\.Style\(13f, 600\), R\.color\.cl_muted\)\.apply \{ maxLines = 2; ellipsize = (android\.text\.)?TextUtils\.TruncateAt\.END \}""")
        .containsMatchIn(gv)) { if (gv.isEmpty()) "no GlanceViews source" else "" }
}

fun main() {
    groupS(); groupA(); groupB(); groupC(); groupD()
    if (missing.isNotEmpty()) println("missing (CONTROL expects these): ${missing.take(6)}")
    println("SUMMARY fix101 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
