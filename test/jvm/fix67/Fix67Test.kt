// Lu Labs — Consolu 1.2.11, lane fix67 (C44-B): JVM tests for the vc58 fixes.
// Pure rules (no android.*; tools/fix67_test.sh gates that): ui/settings/AppLocaleRule.kt + ui/kit/SwipeMath.kt; plus the
// code shapes of the Android call sites, read by path (-Dfix67.src=app/src/main/java).
// The divider's write-time behaviour itself runs in the term suite: TermSessionsTest.testDividerSourceIsReadAtWriteTime
// (the real term/TermSessions.java + Termux emulator).
// Groups:
//   locale — AppLocaleRule table (which language text written outside a screen uses).
//   flow   — the workspace / Settings / reconnect flow modelled with both wirings: copy-at-create (1.2.8 fix61, control)
//            vs read-at-write (fix67). The control must write the stale language when the drop lands before a new
//            workspace create; fix67 never does.
//   shape  — the Android wiring pinned by source (install sets a source; carryOver asks dividerNow(); application-context
//            strings go through AppText; the audit scan finds no app-context getString left).
//   nit1   — rev-vc57c NIT-1: fling distance from the takeover point (SwipeMath.takeoverDx / flingFires + a swipe sim;
//            control = vc57's |dx| rule fires with ~1 px of travel).
//   nit2   — rev-vc57c NIT-2: no new drag while firing (SwipeMath.dragBlocked + the sim with ViewPropertyAnimator's
//            same-property override; control = vc57 loses the first swipe's action).
//   swshape — Nav.kt wiring pins for nit1/nit2.
//   zh     — rev-vc58 SHOULD-1 (C44-C): key-import errors (en + zhTW pairs) follow the CURRENT app language via the
//            fx67_text_lang resource read through AppText, not Locale.getDefault(); model control = the vc58 C44-B wiring.
//   svc    — rev-vc58 NIT-3/NIT-4 (C44-C): one AppText lookup per notification rebuild, one immutable cache pair, and the
//            channel (re)created in the current language on every goForeground.
// Test-only: no device can re-grab within 120 ms or flick during the 280 ms nudge (UI automation acts ≥ ~1.2 s apart).
package com.lulabs.consolu.fix67

import com.lulabs.consolu.ui.kit.SwipeMath
import com.lulabs.consolu.ui.settings.AppLocaleRule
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

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").let { if (it.isFile) it.readText() else "" }

private fun fnBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val open = text.indexOf('{', s); if (open < 0) return ""
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(s, i + 1)
        i++
    }
    return text.substring(s)
}

/** Code without // line comments and /* */ blocks (so a pin can't match its own comment). */
private fun code(t: String): String {
    val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(t, "")
    return noBlocks.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }
}

private fun before(t: String, a: String, b: String): Boolean { val i = t.indexOf(a); val j = t.indexOf(b); return i >= 0 && j >= 0 && i < j }

// ------------------------------------------------------------------------------------------------ locale
private fun localeCases() {
    group = "locale"
    val sys = "en-US"
    eq("33+: per-app zh-TW", AppLocaleRule.tags(34, "zh-TW", null, sys), "zh-TW")
    eq("33+: per-app en", AppLocaleRule.tags(34, "en", null, "zh-TW"), "en")
    eq("33+: per-app empty = system", AppLocaleRule.tags(34, "", null, sys), sys)
    eq("33+: per-app null = system", AppLocaleRule.tags(34, null, null, "zh-TW,en-US"), "zh-TW,en-US")
    eq("33+: per-app 'und' = system", AppLocaleRule.tags(33, "und", null, sys), sys)
    eq("33+: per-app blank = system", AppLocaleRule.tags(35, "  ", null, sys), sys)
    eq("33+: a stored 31–32 choice is ignored", AppLocaleRule.tags(34, "", "zh-TW", sys), sys)
    eq("31–32: stored zh-TW", AppLocaleRule.tags(32, null, "zh-TW", sys), "zh-TW")
    eq("31–32: stored en over a zh system", AppLocaleRule.tags(31, null, "en", "zh-TW"), "en")
    eq("31–32: stored '' = system", AppLocaleRule.tags(32, null, "", "zh-TW"), "zh-TW")
    eq("31–32: per-app tags ignored", AppLocaleRule.tags(32, "zh-TW", "", sys), sys)
    eq("trimmed", AppLocaleRule.tags(34, " zh-TW ", null, sys), "zh-TW")
}

// ------------------------------------------------------------------------------------------------ flow
/**
 * The app's language flow, as read in LanguagePrefs / BaseActivity / WorkspaceActivity / TermSessions:
 *  - set(lang): Settings switch (API 33+: the system recreates VISIBLE screens now, a workspace behind / not open
 *    only when it is shown next);
 *  - openWorkspace(): a workspace onCreate (TermSessions.install(this));
 *  - reconnect(): SessionManager hands a new transport to the process-wide listener (installed once per process,
 *    works with no screen at all) → TermStore.obtain → carryOver writes the divider.
 * [legacy] = 1.2.8 fix61: install copies the divider string; else fix67: install sets a source read at write time.
 */
private class LangFlow(val legacy: Boolean) {
    val res = mapOf("en" to "── Reconnected · new shell ──", "zh-TW" to "── 已重新連線・新的 shell ──")
    var appLang = "en"
    private var copied: String = res.getValue("en")
    private var source: (() -> String)? = null
    val written = ArrayList<Pair<String, String>>() // (app language at write, divider written)
    fun set(lang: String) { appLang = lang }
    fun openWorkspace() {
        val now = res.getValue(AppLocaleRule.tags(34, appLang, null, "en"))
        if (legacy) copied = now else source = { res.getValue(AppLocaleRule.tags(34, appLang, null, "en")) }
    }
    fun reconnect() { written.add(appLang to (if (legacy) copied else (source?.invoke() ?: copied))) }
    fun allRight() = written.all { (lang, d) -> d == res.getValue(lang) }
}

private fun flowCases() {
    group = "flow"
    for (legacy in listOf(true, false)) {
        val tag = if (legacy) "control (copy at create)" else "fix67"
        // A: the common path — switch, open the terminal, then the drop (what the emulator / test phone rounds ran).
        LangFlow(legacy).apply {
            openWorkspace(); set("zh-TW"); openWorkspace(); reconnect(); set("en"); openWorkspace(); reconnect()
            check("$tag A: switch → open terminal → drop: right language", allRight(), "$written")
        }
        // B: switch while Hosts / Settings is in front, the session drops + reconnects before the terminal is opened.
        LangFlow(legacy).apply {
            openWorkspace(); set("zh-TW"); reconnect()
            if (legacy) check("$tag B: drop before any new workspace → STALE (the bug fix67 removes)", !allRight() && written.last().second.contains("Reconnected"), "$written")
            else check("$tag B: drop before any new workspace → right language", allRight(), "$written")
        }
        // C: several switches with drops in between, never reopening the terminal.
        LangFlow(legacy).apply {
            openWorkspace()
            for (l in listOf("zh-TW", "en", "zh-TW", "en")) { set(l); reconnect() }
            if (legacy) check("$tag C: 4 switch+drop pairs, no reopen → 2 of 4 stale", written.count { (lg, d) -> d != res.getValue(lg) } == 2, "$written")
            else eq("$tag C: 4 switch+drop pairs, no reopen → 0 stale", written.count { (lg, d) -> d != res.getValue(lg) }, 0)
        }
    }
    // The test phone 1.2.10 row-6 reading: the screenshot's NEWEST divider (bottom) matched the app language both times; the
    // poll read the first 220 chars of the screen text, i.e. the OLDER divider above it. Modelled: dividers keep the
    // language they were written in, and the newest one follows the switch.
    LangFlow(false).apply {
        openWorkspace(); set("zh-TW"); reconnect(); set("en"); reconnect()
        eq("test-phone model: dividers in screen order (old zh, new en)", written.map { it.second.contains("已重新連線") }, listOf(true, false))
    }
}

// ------------------------------------------------------------------------------------------------ shape (locale wiring)
private fun shapeCases(src: File, res: File) {
    group = "shape"
    val ui = read(src, "ui/workspace/TermSessions.kt")
    val inst = code(fnBody(ui, "fun install(ctx: Context)"))
    check("install sets the divider SOURCE, before the once-per-process return",
        before(inst, "TermStore.setReconnectDividerSource {", "if (sm != null) return"))
    check("the source reads term_reconnected_divider through AppText from the application context",
        inst.contains("AppText.byName(app, \"term_reconnected_divider\"") && inst.contains("val app = ctx.applicationContext ?: ctx"))
    check("install no longer copies a string (control wiring gone)", !inst.contains("setReconnectDivider(ctx.getString"))
    val term = read(src, "term/TermSessions.java")
    val carry = code(fnBody(term, "static byte[] carryOver(TerminalSession old)"))
    check("carryOver writes dividerNow() (asked at write time)", carry.contains(".append(dividerNow())") && !carry.contains(".append(sDivider)"))
    val now = code(fnBody(term, "static String dividerNow()"))
    check("dividerNow: source first, fixed text as fallback, RuntimeException caught",
        before(now, "src.get()", "return sDivider") && now.contains("catch (RuntimeException"))
    check("obtain calls carryOver before finishing the old session", before(code(fnBody(term, "public static TerminalSession obtain(")), "carryOver(s.session)", "finishIfRunning()"))
    val at = read(src, "ui/settings/AppText.kt")
    val cur = code(fnBody(at, "fun currentTags(ctx: Context): String"))
    check("AppText.currentTags: LocaleManager (33+), LanguagePrefs.storedTag (31–32), system locales → AppLocaleRule",
        cur.contains("LocaleManager::class.java") && cur.contains("LanguagePrefs.storedTag(app)") &&
            cur.contains("Resources.getSystem().configuration.locales") && cur.contains("AppLocaleRule.tags("))
    val ctxB = code(fnBody(at, "fun context(ctx: Context): Context"))
    check("AppText.context: re-reads the tags on every call; caches only per tag set",
        before(ctxB, "currentTags(app)", "hit.tags == tags") && ctxB.contains("createConfigurationContext"))
    check("LanguagePrefs.storedTag exists", read(src, "ui/settings/LanguagePrefs.kt").contains("fun storedTag(ctx: Context): String"))
    val cb = code(read(src, "ui/port/CoreBinding.kt"))
    eq("CoreBinding: app.getString left", Regex("\\bapp\\.getString\\(").findAll(cb).count(), 0)
    eq("CoreBinding: AppText.get uses (5 fix67 + 1 rev-vc58 SHOULD-1 marker)", Regex("AppText\\.get\\(app, ").findAll(cb).count(), 6)
    val fh = code(read(src, "ui/files/FilesHub.kt"))
    eq("FilesHub: app.getString left", Regex("\\bapp\\.getString\\(").findAll(fh).count(), 0)
    check("FilesHub: channel-refused text via AppText", fh.contains("AppText.get(app, com.lulabs.consolu.R.string.cn_err_channel_refused)"))
    val ss = code(read(src, "service/SessionService.kt"))
    val build = fnBody(ss, "private fun build(all: List<SessionInfo>): Notification") + fnBody(ss, "private fun stateLabel(s: SessionInfo): String")
    eq("SessionService notification: bare getString( left", Regex("(?<![.\\w])getString\\(").findAll(build).count(), 0)
    eq("SessionService notification: bare resources.getQuantityString( left", Regex("(?<![.\\w])resources\\.getQuantityString\\(").findAll(build).count(), 0)
    check("SessionService.tx set from AppText.context(this) in build()", build.contains("tx = com.lulabs.consolu.ui.settings.AppText.context(this)"))
    // Audit scan: no string looked up on an application context anywhere in the app (outside AppText itself).
    val hits = ArrayList<String>()
    val re = Regex("(applicationContext|\\bapp|\\bappCtx)\\??\\.(getString|resources\\??\\.getString|resources\\??\\.getQuantityString|getText)\\(")
    File(src, "com/lulabs/consolu").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) && it.name != "AppText.kt" }.forEach { f ->
        code(f.readText()).lines().forEachIndexed { i, l -> if (re.containsMatchIn(l)) hits.add("${f.name}:${i + 1}") }
    }
    eq("audit: application-context string lookups outside AppText", hits, emptyList<String>())
    // Positive control: the scan catches the vc57 shapes.
    check("audit control catches `app.getString(` and `applicationContext.getString(`",
        re.containsMatchIn("x = app.getString(R.string.a)") && re.containsMatchIn("ctx.applicationContext.getString(1)"))
    // The strings themselves.
    fun str(dir: String, name: String) = Regex("<string name=\"$name\"[^>]*>(.*?)</string>").find(File(res, "$dir/term_strings.xml").readText())?.groupValues?.get(1)
    eq("EN divider", str("values", "term_reconnected_divider"), "── Reconnected · new shell ──")
    eq("zh divider", str("values-zh-rTW", "term_reconnected_divider"), "── 已重新連線・新的 shell ──")
}

// ------------------------------------------------------------------------------------------------ swipe sim
/**
 * A swipe row: finger events, one ViewPropertyAnimator-like animation (a new translationX animation cancels the running
 * one and drops its end action, as VPA does for the same property; withEndAction never runs on cancel) and SwipeRow's
 * intercept / UP rules. [legacyFling] = vc57 (|dx| > 0.12 w), [legacyRegrab] = vc57 (a drag may start while firing).
 */
private class SwipeSim(val width: Int = 1080, val legacyFling: Boolean = false, val legacyRegrab: Boolean = false, val c44bRule: Boolean = false) {
    var lastReleaseDx = Float.NaN
    var now = 0L
    var offset = 0f
    var animRunning = false; private var from = 0f; private var to = 0f; private var t0 = 0L; private var dur = 1L
    private var endAction: (() -> Unit)? = null
    var dragging = false; var firing = false; var firingSince = 0L; var armed = false
    var takeover = 0f; private var downX = 0f
    var fired = 0; var overrides = 0; var dragsStarted = 0; var dragsRefused = 0
    private fun animate(target: Float, ms: Long, end: () -> Unit) {
        if (animRunning) overrides++
        animRunning = true; from = offset; to = target; t0 = now; dur = ms; endAction = end
    }
    fun settle() = animate(0f, 200) { offset = 0f }
    /** A nudge left at its 56 dp (154 px at 2.75) hold. */
    fun holdPeekAt(px: Float) { offset = px }
    /** The finger goes down and moves past the slop: SwipeRow's intercept rule. [stoppedPeek] = a peek was running. */
    fun grab(fingerX: Float, dir: Float, stoppedPeek: Boolean): Boolean {
        armed = false
        val blocked = if (legacyRegrab) false else SwipeMath.dragBlocked(firing, firingSince, now, 520)
        if (blocked) { dragsRefused++; return false }
        dragging = true; dragsStarted++
        if (stoppedPeek) animRunning = false // gate.onDragStart stopped the peek (listener nulled, cancelled)
        downX = SwipeMath.dragDownX(fingerX, dir, stoppedPeek, offset)
        takeover = SwipeMath.takeoverDx(stoppedPeek, offset)
        move(fingerX)
        return true
    }
    fun move(fingerX: Float) {
        if (!dragging) return
        offset = SwipeMath.safeOffset(fingerX - downX); armed = SwipeMath.armed(offset, width)
    }
    /** UP with velocity [vx] px/s ([fast] = above the 1100 dp/s fling speed). */
    fun release(vx: Float, fast: Boolean) {
        if (!dragging) return
        dragging = false
        val dx = offset; lastReleaseDx = dx
        val fling = if (legacyFling) fast && Math.signum(vx) == Math.signum(dx) && Math.abs(dx) > width * 0.12f
            else if (c44bRule) c44bFling(fast, vx, dx, takeover, width)
            else SwipeMath.flingFires(fast, vx, dx, takeover, width)
        if (armed || fling) {
            firing = true; firingSince = now
            animate(Math.signum(dx) * width * 0.4f, 120) { firing = false; fired++; settle() }
        } else settle()
    }
    fun step(ms: Long) {
        val end = now + ms
        while (now < end) {
            now += 8
            if (animRunning) {
                val f = ((now - t0).toFloat() / dur).coerceAtMost(1f)
                offset = from + (to - from) * f
                if (f >= 1f) { animRunning = false; val e = endAction; endAction = null; e?.invoke() }
            }
        }
    }
}

/** Control: the vc58 C44-B fling rule (before rev-vc58 NIT-1), copied verbatim from that SwipeMath.flingFires. */
private fun c44bFling(fast: Boolean, vx: Float, dx: Float, takeoverDx: Float, width: Int): Boolean {
    val d = SwipeMath.safeOffset(dx); val t = SwipeMath.safeOffset(takeoverDx)
    return fast && width > 0 && d != 0f && Math.signum(vx) == Math.signum(d) && Math.abs(d - t) > width * SwipeMath.FLING_FRACTION
}

private fun nit1Cases() {
    group = "nit1"
    val w = 1080; val peek = 154f; val bar = w * 0.12f // 129.6 px
    // Ordinary drags (no peek): the new rule equals vc57's on a grid of offsets × velocities × fast.
    var same = 0; var total = 0
    for (dx in listOf(-600f, -200f, -130f, -129f, -60f, -1f, 0f, 1f, 60f, 129f, 130f, 200f, 600f, Float.NaN))
        for (vx in listOf(-5000f, -1f, 0f, 1f, 5000f)) for (fast in listOf(true, false)) {
            total++
            val old = fast && Math.signum(vx) == Math.signum(SwipeMath.safeOffset(dx)) && Math.abs(SwipeMath.safeOffset(dx)) > w * 0.12f && SwipeMath.safeOffset(dx) != 0f
            if (SwipeMath.flingFires(fast, vx, dx, SwipeMath.takeoverDx(false, 999f), w) == old) same++
        }
    eq("no takeover: same verdict as vc57 on the whole grid", same, total)
    eq("takeoverDx: ordinary drag = 0", SwipeMath.takeoverDx(false, 154f), 0f)
    eq("takeoverDx: peek stopped = the offset", SwipeMath.takeoverDx(true, 154f), 154f)
    eq("takeoverDx: NaN offset = 0", SwipeMath.takeoverDx(true, Float.NaN), 0f)
    check("takeover at 154: right flick with 6 px travel does NOT fire", !SwipeMath.flingFires(true, 4000f, 160f, peek, w))
    check("takeover at 154: right flick with 129 px travel does not fire", !SwipeMath.flingFires(true, 4000f, peek + 129f, peek, w))
    check("takeover at 154: right flick with 131 px travel fires", SwipeMath.flingFires(true, 4000f, peek + 131f, peek, w))
    check("takeover at 154: slow (not fast) never fires on the fling rule", !SwipeMath.flingFires(false, 4000f, 600f, peek, w))
    check("takeover at 154: left flick ending at −10 px (164 px travel) fires left", SwipeMath.flingFires(true, -4000f, -10f, peek, w))
    check("takeover at 154: left flick still right of 0 (dx 40) never fires (direction of the offset)", !SwipeMath.flingFires(true, -4000f, 40f, peek, w))
    // rev-vc58 NIT-1 (C44-C): the travel's sign must match the fire direction too.
    check("rev-vc58 NIT-1: takeover 154, drag back to +14, quick RIGHT flick → no fire (travel −140 points left)", !SwipeMath.flingFires(true, 4000f, 14f, peek, w))
    check("rev-vc58 NIT-1: takeover 154, drag back to +20 (travel −134), right flick → no fire", !SwipeMath.flingFires(true, 4000f, 20f, peek, w))
    check("rev-vc58 NIT-1: takeover −154, drag back to −14, quick LEFT flick → no fire (mirror)", !SwipeMath.flingFires(true, -4000f, -14f, -peek, w))
    check("rev-vc58 NIT-1: takeover −154, left flick to −300 (travel −146) still fires", SwipeMath.flingFires(true, -4000f, -300f, -peek, w))
    check("rev-vc58 NIT-1: the C44-B rule (no travel-sign term) DID fire the +14 case (control)",
        c44bFling(true, 4000f, 14f, peek, w))
    check("width 0 never fires", !SwipeMath.flingFires(true, 4000f, 500f, 0f, 0))
    // The sim: the nudge holds at 154 px, the finger takes over and flicks right.
    for (travel in listOf(2f, 20f, 100f)) {
        val fixed = SwipeSim(w).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f + travel); release(4000f, true); step(600) }
        eq("sim: flick with $travel px travel during the nudge → no connect", fixed.fired, 0)
        val ctrl = SwipeSim(w, legacyFling = true).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f + travel); release(4000f, true); step(600) }
        eq("sim control (vc57 |dx| rule): $travel px travel → connect fires", ctrl.fired, 1)
    }
    SwipeSim(w).apply {
        holdPeekAt(peek); grab(500f, 1f, true)
        check("sim: takeover keeps the display offset (no snap)", Math.abs(offset - peek) <= 1.01f, "off=$offset")
        move(500f + 140f); release(4000f, true); step(600)
        eq("sim: flick with 140 px travel during the nudge → connect once", fired, 1)
    }
    // rev-vc58 NIT-1 sim: hold at +154, the finger takes over, drags LEFT 140 px (shown ≈ +14), then flicks right fast.
    val rev = SwipeSim(w).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f - 140f); release(4000f, true); step(600) }
    check("sim rev-vc58 NIT-1: reversal leaves ~14 px shown", Math.abs(rev.lastReleaseDx - 14f) <= 1.01f, "dx=${rev.lastReleaseDx}")
    eq("sim rev-vc58 NIT-1: reversal then right flick → no connect", rev.fired, 0)
    val revB = SwipeSim(w, c44bRule = true).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f - 140f); release(4000f, true); step(600) }
    eq("sim control (C44-B vc58 rule): reversal then right flick → connect FIRES with ~14 px shown", revB.fired, 1)
    val revL = SwipeSim(w, legacyFling = true).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f - 140f); release(4000f, true); step(600) }
    eq("sim control (vc57 |dx| rule): reversal then right flick → no connect (vc57 didn't fire here)", revL.fired, 0)
    SwipeSim(w).apply { grab(500f, 1f, false); move(500f + 140f); release(4000f, true); step(600); eq("sim: ordinary flick 140 px → fires once (unchanged)", fired, 1) }
    SwipeSim(w).apply { grab(500f, 1f, false); move(500f + 100f); release(4000f, true); step(600); eq("sim: ordinary flick 100 px → no fire (unchanged)", fired, 0) }
    SwipeSim(w).apply { holdPeekAt(peek); grab(500f, 1f, true); move(500f + 200f); release(0f, false); step(600)
        eq("sim: slow drag from the nudge to 354 px (armed at 324) fires once (arm uses the shown offset)", fired, 1) }
    check("bar = 129.6 px at 1080", Math.abs(bar - 129.6f) < 0.01f, "bar=$bar")
}

private fun nit2Cases() {
    group = "nit2"
    eq("dragBlocked: not firing", SwipeMath.dragBlocked(false, 0, 50, 520), false)
    eq("dragBlocked: firing 60 ms ago", SwipeMath.dragBlocked(true, 1000, 1060, 520), true)
    eq("dragBlocked: firing at 520 ms (edge)", SwipeMath.dragBlocked(true, 1000, 1520, 520), true)
    eq("dragBlocked: stale flag 521 ms → no block (safety valve)", SwipeMath.dragBlocked(true, 1000, 1521, 520), false)
    eq("dragBlocked: clock went backwards → no block", SwipeMath.dragBlocked(true, 1000, 900, 520), false)
    for (regrabAt in listOf(16L, 60L, 112L)) {
        val fixed = SwipeSim().apply {
            grab(500f, 1f, false); move(900f); release(0f, false) // armed (400 > 324) → fire 120 ms
            step(regrabAt)
            val started = grab(500f, 1f, false); if (started) { move(520f); release(0f, false) }
            step(800)
        }
        eq("re-grab at +$regrabAt ms, released un-armed: first action runs once", fixed.fired, 1)
        eq("re-grab at +$regrabAt ms: refused, fire never replaced", fixed.dragsRefused to fixed.overrides, 1 to 0)
        check("re-grab at +$regrabAt ms: row back at rest, not firing", fixed.offset == 0f && !fixed.firing && !fixed.animRunning, "off=${fixed.offset}")
        val ctrl = SwipeSim(legacyRegrab = true).apply {
            grab(500f, 1f, false); move(900f); release(0f, false)
            step(regrabAt); grab(500f, 1f, false); move(520f); release(0f, false); step(800)
        }
        eq("control (vc57) re-grab at +$regrabAt ms: first action LOST, firing stuck", ctrl.fired to ctrl.firing, 0 to true)
    }
    SwipeSim().apply {
        grab(500f, 1f, false); move(900f); release(0f, false); step(200) // fire done (+settle started)
        check("after the fire ended a new drag starts at once", grab(500f, -1f, false) && dragsRefused == 0)
        move(100f); release(0f, false); step(800)
        eq("…and its own action fires: 2 actions total", fired, 2)
    }
    SwipeSim().apply {
        grab(500f, 1f, false); move(900f); release(0f, false); step(60)
        val armedRegrab = grab(500f, 1f, false)
        check("an ARMED re-grab inside the fire is refused too (no double fire)", !armedRegrab)
        step(800); eq("…first action once", fired, 1)
    }
    // Safety valve: a fire whose animation was cancelled from outside (end action never ran) can't lock the row.
    SwipeSim().apply {
        firing = true; firingSince = now
        step(100); check("stuck flag blocks at +100 ms", !grab(500f, 1f, false))
        step(500); check("stuck flag no longer blocks at +600 ms", grab(500f, 1f, false))
    }
}

private fun swShapeCases(src: File) {
    group = "swshape"
    val nav = read(src, "ui/kit/Nav.kt")
    val ic = code(fnBody(nav, "override fun onInterceptTouchEvent(e: MotionEvent): Boolean"))
    check("intercept: dragBlocked(firing, firingSince, uptime, FIRING_STALE_MS) guards the drag start",
        before(ic, "SwipeMath.dragBlocked(firing, firingSince, android.os.SystemClock.uptimeMillis(), FIRING_STALE_MS)", "dragging = true"))
    check("intercept: takeoverDx set from SwipeMath.takeoverDx after the re-base",
        before(ic, "downX = SwipeMath.dragDownX(", "takeoverDx = SwipeMath.takeoverDx(stoppedPeek, child.translationX)") &&
            before(ic, "takeoverDx = SwipeMath.takeoverDx(", "return true"))
    check("ACTION_DOWN resets takeoverDx", Regex("ACTION_DOWN -> \\{[^}]*takeoverDx = 0f").containsMatchIn(ic))
    val ot = code(fnBody(nav, "override fun onTouchEvent(e: MotionEvent): Boolean"))
    check("UP: fling = SwipeMath.flingFires(…, takeoverDx, width); fire = UP && (armed || fling)",
        ot.contains("SwipeMath.flingFires(Math.abs(vx) > dp(context, 1100), vx, dx, takeoverDx, width)") &&
            ot.contains("(armed || fling)") && !ot.contains("width * 0.12f"))
    check("firingSince stamped right after firing = true, before the fire animation",
        before(ot, "firing = true", "firingSince = android.os.SystemClock.uptimeMillis()") &&
            before(ot, "firingSince = android.os.SystemClock.uptimeMillis()", "child.animate().translationX(Math.signum(dx) * width * 0.4f)"))
    check("fire end action still: firing = false, then a.run()", Regex("withEndAction \\{\\s*firing = false\\s*a.run\\(\\)").containsMatchIn(ot))
    check("FIRING_STALE_MS = Motion.FAST + 400L", nav.contains("const val FIRING_STALE_MS = Motion.FAST + 400L"))
}

// ------------------------------------------------------------------------------------------------ zh (rev-vc58 SHOULD-1)
/**
 * TEST-ONLY MODEL of the system's resource matching for this app (folders: default `values` = English, `values-zh-rTW`),
 * for SINGLE- AND MULTI-TAG lists (rev-vc58b NIT-A, 1.2.12 C45-B): walk the tags in order; English counts as supported
 * (LocaleList.getFirstMatchWithEnglishSupported), so an `en-*` tag picks the default folder; a zh tag with Hant script or
 * region TW/HK/MO picks zh-TW; anything else (zh-CN / zh-Hans / zh-SG, fr, ...) is skipped; no match → the default. It
 * stands in for what AppText.get(app, R.string.fx67_text_lang) returns; my reading of the framework, not a device result.
 * (The vc58 model skipped non-zh tags, so it returned zh-TW for "en-US,zh-TW"; no reported number depended on it.)
 */
private fun resolvedMarker(tags: String): String {
    for (t in tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        val p = t.split('-')
        if (p[0] == "en") return "en"
        if (p[0] != "zh") continue
        val hans = p.any { it == "Hans" || it == "CN" || it == "SG" }
        val hant = p.any { it == "Hant" || it == "TW" || it == "HK" || it == "MO" }
        if (hant && !hans) return "zh-TW"
    }
    return "en"
}

private fun zhCases(src: File, res: File) {
    group = "zh"
    eq("pairUsesZhTw(zh-TW)", AppLocaleRule.pairUsesZhTw("zh-TW"), true)
    eq("pairUsesZhTw(' zh-TW ')", AppLocaleRule.pairUsesZhTw(" zh-TW "), true)
    eq("pairUsesZhTw(en)", AppLocaleRule.pairUsesZhTw("en"), false)
    eq("pairUsesZhTw(zh-CN)", AppLocaleRule.pairUsesZhTw("zh-CN"), false)
    eq("pairUsesZhTw(null)", AppLocaleRule.pairUsesZhTw(null), false)
    eq("pairUsesZhTw('')", AppLocaleRule.pairUsesZhTw(""), false)
    // Scenarios: (sdk, per-app, stored, system, Locale.getDefault() language as the old flag saw it).
    // 31–32: Locale.getDefault() = the system's (LanguagePrefs only overrides each activity's configuration; no
    // Locale.setDefault in app/). 33+ with a per-app choice: assumed to follow it (framework reading, unverified).
    data class Sc(val name: String, val sdk: Int, val perApp: String?, val stored: String?, val system: String, val defaultLang: String)
    val scs = listOf(
        Sc("API 32, app English, system zh-TW", 32, null, "en", "zh-TW", "zh"),
        Sc("API 32, app 繁體, system en-US", 32, null, "zh-TW", "en-US", "en"),
        Sc("API 34, System default, system zh-CN (UI resolves to English)", 34, "", null, "zh-CN", "zh"),
        Sc("API 31, System default, system zh-CN", 31, null, "", "zh-CN", "zh"),
        Sc("API 34, per-app 繁體", 34, "zh-TW", null, "en-US", "zh"),
        Sc("API 34, per-app English, system zh-TW", 34, "en", null, "zh-TW", "en"),
        Sc("API 31, System default, system zh-HK", 31, null, "", "zh-HK", "zh"),
        Sc("API 32, System default, system en-US", 32, null, "", "en-US", "en"),
    )
    var legacyWrong = 0; var fixedWrong = 0
    for (c in scs) {
        val ui = resolvedMarker(AppLocaleRule.tags(c.sdk, c.perApp, c.stored, c.system)) // the language the UI shows
        val uiZh = ui == "zh-TW"
        val legacy = c.defaultLang == "zh"                                                // vc58 C44-B: Locale.getDefault()
        val fixed = AppLocaleRule.pairUsesZhTw(resolvedMarker(AppLocaleRule.tags(c.sdk, c.perApp, c.stored, c.system)))
        if (legacy != uiZh) legacyWrong++
        if (fixed != uiZh) fixedWrong++
        eq("fixed: ${c.name} → error language = UI language", fixed, uiZh)
    }
    eq("control (Locale.getDefault flag): wrong-language scenarios", legacyWrong, 4)
    eq("fixed: wrong-language scenarios", fixedWrong, 0)
    // rev-vc58b NIT-A (C45-B): the model on multi-tag system lists (English counts as supported).
    eq("model multi-tag: en-US,zh-TW → English", resolvedMarker("en-US,zh-TW"), "en")
    eq("model multi-tag: zh-CN,zh-TW → zh-TW", resolvedMarker("zh-CN,zh-TW"), "zh-TW")
    eq("model multi-tag: zh-CN,en-US → English", resolvedMarker("zh-CN,en-US"), "en")
    eq("model multi-tag: fr-FR,zh-HK → zh-TW", resolvedMarker("fr-FR,zh-HK"), "zh-TW")
    eq("model multi-tag: en-GB,zh-Hant-TW → English", resolvedMarker("en-GB,zh-Hant-TW"), "en")
    eq("model: zh-Hans-CN alone → English", resolvedMarker("zh-Hans-CN"), "en")
    eq("model: API 34 System default, system en-US,zh-TW → English UI, English pair",
        AppLocaleRule.pairUsesZhTw(resolvedMarker(AppLocaleRule.tags(34, "", null, "en-US,zh-TW"))), false)
    // Wiring (the parts that fail on the C44-B vc58 source).
    val cb = code(read(src, "ui/port/CoreBinding.kt"))
    check("CoreBinding: no Locale.getDefault() left", !cb.contains("Locale.getDefault()"))
    check("CoreBinding: the old `zh` property is gone", !Regex("val zh\\s*:\\s*Boolean").containsMatchIn(cb))
    val ko = fnBody(cb, "private class CoreKeyOps(private val app: Context)")
    check("CoreKeyOps.zhTw() = AppLocaleRule.pairUsesZhTw(AppText.get(app, R.string.fx67_text_lang))",
        ko.contains("private fun zhTw(): Boolean = AppLocaleRule.pairUsesZhTw(AppText.get(app, R.string.fx67_text_lang))"))
    check("import: Unsupported → Failed(if (zhTw()) zhTW else en)", ko.contains("ImportResult.Failed(if (zhTw()) res.error.zhTW else res.error.en)"))
    fun marker(dir: String) = Regex("<string name=\"fx67_text_lang\"[^>]*>(.*?)</string>").find(File(res, "$dir/fx67_strings.xml").let { if (it.isFile) it.readText() else "" })?.groupValues?.get(1)
    eq("values/fx67_text_lang = en", marker("values"), "en")
    eq("values-zh-rTW/fx67_text_lang = zh-TW", marker("values-zh-rTW"), "zh-TW")
    // 1.2.12 fix68 (C45-B): Fmt.kt (isZh / textLangMarker) and term/TermSearchBar.java (search count unit) read it too;
    // still never put on screen (fix68's own pins check those two uses).
    check("the marker string is used nowhere else (never shown)", File(src, "com/lulabs/consolu").walkTopDown()
        .filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) && it.name !in setOf("CoreBinding.kt", "Fmt.kt", "TermSearchBar.java") }
        .none { code(it.readText()).contains("fx67_text_lang") })
}

// ------------------------------------------------------------------------------------------------ svc (rev-vc58 NIT-3/NIT-4)
private fun svcCases(src: File) {
    group = "svc"
    val ss = code(read(src, "service/SessionService.kt"))
    val build = fnBody(ss, "private fun build(all: List<SessionInfo>): Notification")
    val sl = fnBody(ss, "private fun stateLabel(s: SessionInfo): String")
    check("NIT-3a: build() sets tx from AppText.context(this) as its FIRST statement",
        Regex("\\{\\s*tx = com\\.lulabs\\.consolu\\.ui\\.settings\\.AppText\\.context\\(this\\)").containsMatchIn(build))
    eq("NIT-3a: AppText.context( calls in build + stateLabel", Regex("AppText\\.context\\(").findAll(build + sl).count(), 1)
    check("NIT-3a: tx is no longer a getter", !ss.contains("get() = com.lulabs.consolu.ui.settings.AppText.context(this)"))
    check("NIT-3a: tx is a plain field", ss.contains("private var tx: android.content.Context = this"))
    check("NIT-3a: stateLabel still reads tx (same rebuild's context)", sl.contains("tx.getString(R.string.p10x_notif_row_shell_ended)"))
    val at = code(read(src, "ui/settings/AppText.kt"))
    check("NIT-3b: cache = one immutable pair class (two vals)", at.contains("private class Cached(val tags: String, val ctx: Context)"))
    check("NIT-3b: one @Volatile cache field", Regex("@Volatile").findAll(at).count() == 1 && at.contains("@Volatile private var cache: Cached? = null"))
    check("NIT-3b: the two separate fields are gone", !at.contains("cacheTags") && !at.contains("cacheCtx"))
    check("NIT-3b: written in one assignment", at.contains("cache = Cached(tags, made)"))
    val ch = fnBody(ss, "private fun createChannel()")
    check("NIT-4: createChannel no longer returns early when the channel exists", !ch.contains("getNotificationChannel(CHANNEL_ID)"))
    check("NIT-4: channel name + description from AppText (current language)",
        ch.contains("val t = com.lulabs.consolu.ui.settings.AppText.context(this)") &&
            ch.contains("t.getString(R.string.core_channel_sessions)") && ch.contains("description = t.getString(R.string.core_channel_sessions_desc)"))
    check("NIT-4: same id + importance, re-created every time", ch.contains("NotificationChannel(CHANNEL_ID, ") &&
        ch.contains("NotificationManager.IMPORTANCE_LOW") && ch.contains("nm.createNotificationChannel(ch)"))
    val gf = fnBody(ss, "private fun goForeground()")
    check("NIT-4: goForeground re-creates the channel BEFORE the gate and startForeground",
        before(gf, "createChannel()", "if (!gate.onStart()) return") && before(gf, "createChannel()", "startForeground("))
    val oc = fnBody(ss, "override fun onCreate()")
    check("NIT-4: onCreate still reaches the channel first (via goForeground, before listen)",
        before(oc, "goForeground()", "listen(true)") && !oc.contains("createChannel()"))
    eq("NIT-4: createChannel() call sites", Regex("(?<!fun )createChannel\\(\\)").findAll(ss).count(), 1)
}

fun main() {
    val src = File(System.getProperty("fix67.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix67.res") ?: "app/src/main/res")
    localeCases(); flowCases(); shapeCases(src, res); nit1Cases(); nit2Cases(); swShapeCases(src); zhCases(src, res); svcCases(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX67 TOTAL: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
