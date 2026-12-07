// Lu Labs — Consolu 1.2.10, lane fix66 (C43-B): JVM tests for the vc56 test phone crash fix and the rev-vc56b follow-ups.
// Pure rules (no android.*; tools/fix66_test.sh gates that): ui/kit/SwipeMath.kt + core/model; plus the code shapes of the
// Android call sites and the strings, read by path:
//   -Dfix66.src=app/src/main/java  -Dfix66.res=app/src/main/res
// The restore note's count (NIT-2) runs against real stores in test/jvm/power/BackupIoTest.kt (power suite),
// fix66_nit2_* + the extra asserts in fix65_must1_aHiddenMarkUser…
// Groups: swipe (SwipeMath, the crash maths) · shape (SwipeRow / HostsTab / audit sites) · nit1 (inline Remove) ·
//         nit2 (restore note) · strings
// rev-vc57 (lane C43-C) adds: peek (PeekGate driven with a fake animator + message queue: drag / detach / rebuild during
//         every peek stage — behavioural, plus a legacy-wiring control that must show the SHOULD-1 fight) ·
//         scan (the ui/** division→view-property scan now follows a value through vals/vars across lines within a
//         function; positive controls: the vc56 setOffset and a multi-line variant must be caught) · rev57 (NIT-2/3/4/7 pins)
// rev-vc57b (lane C43-D): peek adds the HostsTab nudge vs a quick swipe (VPA same-property override modelled; C43-C
//         wiring control must lose the action) and the mid-peek finger re-base (C43-C control must snap); shape + rev57 pins.
package com.lulabs.consolu.fix66

import com.lulabs.consolu.ui.kit.PeekGate
import com.lulabs.consolu.ui.kit.SwipeMath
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

/** Code without // line comments (so a pin can't match its own comment). */
private fun code(t: String): String = t.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }

private fun before(t: String, a: String, b: String): Boolean { val i = t.indexOf(a); val j = t.indexOf(b); return i >= 0 && j >= 0 && i < j }

private fun strings(dir: File): Map<String, String> {
    val out = HashMap<String, String>()
    val re = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    dir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { f -> for (m in re.findAll(f.readText())) out[m.groupValues[1]] = m.groupValues[2] }
    return out
}

/** plurals name → (quantity → text). */
private fun plurals(dir: File): Map<String, Map<String, String>> {
    val out = HashMap<String, Map<String, String>>()
    val re = Regex("<plurals name=\"([^\"]+)\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL)
    val item = Regex("<item quantity=\"([a-z]+)\">(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    dir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { f ->
        for (m in re.findAll(f.readText())) out[m.groupValues[1]] = item.findAll(m.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
    }
    return out
}

private fun finite(f: Float) = !f.isNaN() && !f.isInfinite()

// ------------------------------------------------------------------------------------------------ swipe (the crash maths)
private fun swipeCases() {
    group = "swipe"
    // The cause, reproduced: the old expression is NaN at width 0 / dx 0, and coerceIn passes NaN through.
    val w0 = 0
    val old = (Math.abs(0f) / (w0 * 0.30f)).coerceIn(0f, 1f)
    check("old formula: 0/0 is NaN after coerceIn (the test-phone crash)", old.isNaN())
    check("old scaleX would be NaN", (0.9f + 0.1f * old).isNaN())
    // The new maths at the crash point.
    eq("progress(dx 0, width 0) = 0", SwipeMath.progress(0f, 0), 0f)
    eq("progress(dx 56dp-ish, width 0) = 0", SwipeMath.progress(154f, 0), 0f)
    eq("progress(dx 0, width 1080) = 0", SwipeMath.progress(0f, 1080), 0f)
    eq("progress(NaN, 1080) = 0", SwipeMath.progress(Float.NaN, 1080), 0f)
    eq("progress(+Inf, 1080) = 0 (non-finite offset = no offset)", SwipeMath.progress(Float.POSITIVE_INFINITY, 1080), 0f)
    eq("progress(-Inf, 1080) = 0", SwipeMath.progress(Float.NEGATIVE_INFINITY, 1080), 0f)
    eq("progress(NaN, 0) = 0", SwipeMath.progress(Float.NaN, 0), 0f)
    eq("progress(x, negative width) = 0", SwipeMath.progress(50f, -10), 0f)
    eq("progress(x, Int.MIN_VALUE) = 0", SwipeMath.progress(50f, Int.MIN_VALUE), 0f)
    eq("progress at exactly 30 % = 1", SwipeMath.progress(300f, 1000), 1f)
    eq("progress at 15 % = 0.5", SwipeMath.progress(150f, 1000), 0.5f)
    eq("progress negative dx = |dx| (left swipe)", SwipeMath.progress(-150f, 1000), 0.5f)
    eq("progress far past = 1", SwipeMath.progress(1e30f, 1000), 1f)
    eq("progress(Float.MAX, 1) = 1", SwipeMath.progress(Float.MAX_VALUE, 1), 1f)
    eq("progress(tiny, Int.MAX) finite ≥ 0", finite(SwipeMath.progress(Float.MIN_VALUE, Int.MAX_VALUE)) && SwipeMath.progress(Float.MIN_VALUE, Int.MAX_VALUE) >= 0f, true)
    // armed
    check("armed false at width 0, dx 0", !SwipeMath.armed(0f, 0))
    check("armed false at width 0, dx > 0 (no width yet = never fire)", !SwipeMath.armed(500f, 0))
    check("armed false for NaN / Inf", !SwipeMath.armed(Float.NaN, 1000) && !SwipeMath.armed(Float.POSITIVE_INFINITY, 1000) && !SwipeMath.armed(Float.NEGATIVE_INFINITY, 1000))
    check("armed: 301 of 1000 yes, 300 no (strictly past, as before)", SwipeMath.armed(301f, 1000) && !SwipeMath.armed(300f, 1000))
    check("armed both directions", SwipeMath.armed(-301f, 1000))
    // same results as the old code wherever the old code was finite (no behaviour change for laid-out rows)
    var same = 0; var diff = 0
    for (w in listOf(1, 2, 7, 100, 360, 720, 1080, 1440, 4096)) for (k in -200..200) {
        val dx = k * w / 100f
        val oldP = (Math.abs(dx) / (w * 0.30f)).coerceIn(0f, 1f)
        val oldA = Math.abs(dx) > w * 0.30f
        if (oldP == SwipeMath.progress(dx, w) && oldA == SwipeMath.armed(dx, w)) same++ else diff++
    }
    eq("laid-out rows: progress + armed identical to the old code (3609 cases)", "$same/$diff", "3609/0")
    // safeOffset
    eq("safeOffset NaN = 0", SwipeMath.safeOffset(Float.NaN), 0f)
    eq("safeOffset +Inf = 0", SwipeMath.safeOffset(Float.POSITIVE_INFINITY), 0f)
    eq("safeOffset -Inf = 0", SwipeMath.safeOffset(Float.NEGATIVE_INFINITY), 0f)
    eq("safeOffset keeps finite", SwipeMath.safeOffset(-42.5f), -42.5f)
    // alpha / scale stay finite and in range for any progress, even a bad one
    val ps = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 0f, 0.5f, 1f, 2f, Float.MAX_VALUE, -Float.MAX_VALUE)
    check("iconAlpha finite in 0.4..1 for $ps", ps.all { val a = SwipeMath.iconAlpha(it); finite(a) && a >= 0.4f && a <= 1f })
    check("iconScale finite in 0.9..1 for $ps", ps.all { val s = SwipeMath.iconScale(it); finite(s) && s >= 0.9f && s <= 1f })
    eq("iconAlpha(0) 0.4 / (1) 1.0", SwipeMath.iconAlpha(0f) to SwipeMath.iconAlpha(1f), 0.4f to 1f)
    eq("iconScale(0) 0.9 / (1) 1.0", SwipeMath.iconScale(0f) to SwipeMath.iconScale(1f), 0.9f to 1f)
    // Whole grid: every (dx, width) gives finite values (what setOffset writes to translationX / alpha / scaleX / scaleY).
    val dxs = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -Float.MAX_VALUE, -1e9f, -500f, -1f, -0f, 0f,
        Float.MIN_VALUE, 0.3f, 1f, 154f, 500f, 1e9f, Float.MAX_VALUE)
    val ws = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 3, 360, 1080, Int.MAX_VALUE)
    var bad = 0; var n = 0
    for (dx in dxs) for (w in ws) {
        n++
        val off = SwipeMath.safeOffset(dx); val p = SwipeMath.progress(dx, w)
        if (!finite(off) || !finite(p) || p < 0f || p > 1f || !finite(SwipeMath.iconAlpha(p)) || !finite(SwipeMath.iconScale(p))) bad++
    }
    eq("grid ${dxs.size}×${ws.size}: every written value finite, progress in 0..1", "$n/$bad", "${dxs.size * ws.size}/0")
    // ratio01 / clamp01 (shared guard)
    eq("ratio01 0/0 = 0", SwipeMath.ratio01(0f, 0f), 0f)
    eq("ratio01 x/0 = 0", SwipeMath.ratio01(5f, 0f), 0f)
    eq("ratio01 x/negative = 0", SwipeMath.ratio01(5f, -2f), 0f)
    eq("ratio01 NaN = 0", SwipeMath.ratio01(Float.NaN, 3f), 0f)
    eq("ratio01 Inf den = 0", SwipeMath.ratio01(3f, Float.POSITIVE_INFINITY), 0f)
    eq("ratio01 1/4", SwipeMath.ratio01(1f, 4f), 0.25f)
    eq("ratio01 clamps", SwipeMath.ratio01(9f, 4f) to SwipeMath.ratio01(-9f, 4f), 1f to 0f)
    eq("clamp01 NaN = 0", SwipeMath.clamp01(Float.NaN), 0f)
    // canPeek
    check("canPeek only attached + laid out + width > 0", SwipeMath.canPeek(true, true, 1) &&
        !SwipeMath.canPeek(false, true, 1080) && !SwipeMath.canPeek(true, false, 1080) && !SwipeMath.canPeek(true, true, 0) &&
        !SwipeMath.canPeek(true, true, -5))
}

// ------------------------------------------------------------------------------------------------ shape (call sites)
private fun shapeCases(src: File) {
    group = "shape"
    val nav = read(src, "ui/kit/Nav.kt")
    val sw = nav.substring(nav.indexOf("class SwipeRow(").coerceAtLeast(0))
    val swc = code(sw.substring(0, sw.indexOf("\nfun spinner(").let { if (it < 0) sw.length else it }))
    val so = fnBody(swc, "private fun setOffset(")
    check("setOffset found", so.isNotEmpty())
    check("setOffset: no raw division by the width left", !so.contains("/ (width") && !so.contains("/(width"))
    check("setOffset: dx made finite first", so.contains("val dx = SwipeMath.safeOffset(rawDx)") && before(so, "SwipeMath.safeOffset(rawDx)", "child.translationX = dx"))
    check("setOffset: armed + progress via SwipeMath", so.contains("SwipeMath.armed(dx, width)") && so.contains("SwipeMath.progress(dx, width)"))
    check("setOffset: alpha/scale from SwipeMath", so.contains("SwipeMath.iconAlpha(p)") && so.contains("SwipeMath.iconScale(p)") &&
        so.contains("c.alpha = a; c.scaleX = s; c.scaleY = s"))
    check("no coerceIn on a ratio left in SwipeRow", !swc.contains("coerceIn(0f, 1f)"))
    val pk = fnBody(swc, "fun peek(onInterrupted: (() -> Unit)? = null): Boolean")
    check("peek returns Boolean", pk.isNotEmpty())
    check("peek: canPeek gate before any post", before(pk, "SwipeMath.canPeek(isAttachedToWindow, height > 0, width)) return false", "post(start)"))
    check("peek: the queued step checks canPeek again before animating (skipped → gate.skipped)", Regex("Runnable \\{[\\s\\S]*?canPeek\\(isAttachedToWindow, height > 0, width\\)\\) \\{ gate.skipped\\(\\); return@Runnable \\}[\\s\\S]*?gate.started\\(\\)[\\s\\S]*?child.animate\\(\\)").containsMatchIn(pk))
    check("peek: a row not at rest (drag / fire / offset) ends the queued nudge (no retry) (rev-vc57b SHOULD-1)",
        before(pk, "if (!SwipeMath.rowAtRest(dragging, firing, child.translationX)) { gate.finished(); return@Runnable }", "gate.started()"))
    check("peek: a busy row at call time = tip learned, before the gate begins (rev-vc57b SHOULD-1)",
        before(pk, "if (!SwipeMath.rowAtRest(dragging, firing, child.translationX)) return true", "gate.begin(onInterrupted)"))
    check("peek: the settle after the hold finishes the gate", pk.contains("val s = Runnable { peekSettle = null; settle { gate.finished() } }"))
    check("peek: both queued steps held", pk.contains("peekStart = start") && pk.contains("peekSettle = s") && pk.contains("postDelayed(s, 380)"))
    check("peek: cancels an earlier peek first (gate.begin)", before(pk, "gate.begin(onInterrupted)", "post(start)"))
    check("no View.isLaidOut call (its dex name contains rc_gates' literal-name word; laid out = height > 0 here)", !swc.contains("isLaidOut"))
    val cp = fnBody(swc, "fun cancelPeek()")
    check("cancelPeek = gate.cancel()", cp.contains("gate.cancel()"))
    val rq = fnBody(swc, "override fun removeQueued()")
    check("gate ops: removeQueued removes both runnables", rq.contains("peekStart?.let { removeCallbacks(it) }") && rq.contains("peekSettle?.let { removeCallbacks(it) }"))
    val sa = fnBody(swc, "override fun stopAnimation()")
    check("gate ops: stopAnimation = listener null, then cancel", before(sa, "child.animate().setUpdateListener(null)", "child.animate().cancel()"))
    check("gate ops: rest = setOffset(0f)", swc.contains("override fun rest() { setOffset(0f) }"))
    check("no peeking flag left (the gate owns the state)", !swc.contains("peeking"))
    val det = fnBody(swc, "override fun onDetachedFromWindow()")
    check("onDetachedFromWindow → cancelPeek before super (handler still reachable)", before(det, "cancelPeek()", "super.onDetachedFromWindow()"))
    val ic = fnBody(swc, "override fun onInterceptTouchEvent(")
    check("a finger drag takes over from the peek (rev-vc57 SHOULD-1: gate.onDragStart right when the drag starts)",
        before(ic, "dragging = true", "gate.onDragStart()") && before(ic, "gate.onDragStart()", "return true"))
    val ot = fnBody(swc, "override fun onTouchEvent(")
    check("fire animation unchanged (its end action runs the action)", ot.contains("a.run()") && ot.contains("withEndAction {"))
    check("fire: firing set before the fire animation, cleared first in its end action (rev-vc57b SHOULD-1)",
        before(ot, "firing = true", "child.animate().translationX(Math.signum(dx) * width * 0.4f)") && Regex("withEndAction \\{\\s*firing = false\\s*a.run\\(\\)").containsMatchIn(ot))
    check("drag start: onSwipeStart after gate.onDragStart, before return (rev-vc57b SHOULD-1)",
        before(ic, "val stoppedPeek = gate.onDragStart()", "onSwipeStart?.invoke()") && before(ic, "onSwipeStart?.invoke()", "return true"))
    check("drag start: downX via SwipeMath.dragDownX with the stopped peek's offset (rev-vc57b NIT-1)",
        ic.contains("downX = SwipeMath.dragDownX(e.x, if (dx > 0) 1f else -1f, stoppedPeek, child.translationX)") && !ic.contains("downX = e.x - (if (dx > 0) 1 else -1) * 1f"))

    val ht = read(src, "ui/hosts/HostsTab.kt"); val htc = code(ht)
    check("HostsTab: the old anonymous postDelayed peek is gone", !htc.contains("row.postDelayed({ row.peek() }, 600)"))
    check("HostsTab: holds the Runnable + row", htc.contains("private var peekRun: Runnable? = null") && htc.contains("private var peekRow: SwipeRow? = null"))
    val rl = fnBody(htc, "private fun renderList()")
    check("renderList: pending peek removed before the rows are removed", before(rl, "cancelPendingPeek()", "listBox.removeAllViews()"))
    check("renderList: schedules via schedulePeek", rl.contains("if (first && !prefs.swipeTipSeen && !peeked) schedulePeek(row)"))
    val sp = fnBody(htc, "private fun schedulePeek(row: SwipeRow)")
    check("schedulePeek: a skipped peek lets the next render retry", sp.contains("if (started) nudgeRow = row else peeked = false") && sp.contains("row.postDelayed(r, 600)"))
    check("schedulePeek: an interrupted nudge (its row's onInterrupted) lets the next render retry, for that row only (rev-vc57 NIT-1)",
        sp.contains("val started = row.peek { if (nudgeRow === row) { nudgeRow = null; peeked = false } }"))
    check("HostsTab: holds the running nudge's row", htc.contains("private var nudgeRow: SwipeRow? = null"))
    check("schedulePeek: the row's swipe drops the pending nudge, counts as learned, before it is posted (rev-vc57b SHOULD-1)",
        sp.contains("row.onSwipeStart = { if (peekRow === row) { cancelPendingPeek(); peeked = true } }") && before(sp, "row.onSwipeStart =", "row.postDelayed(r, 600)"))
    val cpp = fnBody(htc, "private fun cancelPendingPeek()")
    check("cancelPendingPeek: removeCallbacks on the row + reset", cpp.contains("peekRow?.removeCallbacks(r)") && cpp.contains("peeked = false"))

    // Audit sites (fix66 c)
    val fa = code(read(src, "ui/files/FilesActivity.kt"))
    check("FilesActivity.computeCols ≥ 1 (grid rows divide by it)", fa.contains("private fun computeCols(): Int = ((Ui.widthDp(this) - 16) / 112).coerceAtLeast(1)"))
    val st = code(read(src, "ui/kit/Stage.kt"))
    check("Stage drag scrim divides by height.coerceAtLeast(1) (audited OK)", st.contains("(panel.translationY / panel.height.coerceAtLeast(1)).coerceIn(0f, 0.8f)"))
    val fu = code(read(src, "ui/files/FilesUi.kt"))
    check("pull-to-refresh trigger is a positive constant (audited OK)", fu.contains("private val trigger = dp(ctx, 72).toFloat()"))
    check("shrinkToFit divides only when w > avail > 0 (audited OK)", fu.contains("if (avail > 0 && w > avail) {"))
    val ga = code(read(src, "ui/glance/GlanceActivity.kt"))
    check("glance minRatio guarded base > 0 (audited OK)", before(ga, "if (base <= 0f) return", "card.trail.textSize / base"))
    val dv = code(read(src, "ui/edit/save/DiffView.kt"))
    check("DiffView charW ≥ 1 (audited OK)", dv.contains("measureText(\"0\").coerceAtLeast(1f)"))
    // Every ui/** source: no `/ (width` or `/ width` division feeding a view property without a guard (only SwipeMath divides now).
    val uiDir = File(src, "com/lulabs/consolu/ui")
    val hits = ArrayList<String>()
    uiDir.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.forEach { f ->
        code(f.readText()).lines().forEachIndexed { i, l ->
            if (Regex("\\.(alpha|scaleX|scaleY|translationX|translationY|rotation)\\s*=.*/\\s*\\(?\\s*(width|height)\\b").containsMatchIn(l) &&
                !l.contains("coerceAtLeast")) hits.add("${f.name}:${i + 1}")
        }
    }
    eq("ui/**: view property = …/width|height without a guard", hits, emptyList<String>())
}

// ------------------------------------------------------------------------------------------------ NIT-1 inline Remove
private fun nit1Cases(src: File, res: File) {
    group = "nit1"
    val fields = code(read(src, "ui/kit/Fields.kt"))
    val fr = fields.substring(fields.indexOf("class FieldRow(").coerceAtLeast(0), fields.indexOf("class PickerRow(").coerceAtLeast(0))
    val e1 = fnBody(fr, "fun error(msg: CharSequence?)")
    check("error(msg) removes the action with the error", e1.contains("errorActionV?.let { col.removeView(it) }; errorActionV = null"))
    val e2 = fnBody(fr, "fun error(msg: CharSequence, actionLabel: CharSequence, onAction: () -> Unit)")
    check("error(msg, action): sets the message first", before(e2, "error(msg)", "Controls.textButton("))
    check("error(msg, action): button right under the message", e2.contains("col.addView(b, col.indexOfChild(errorV) + 1,"))
    check("typing still clears the error (and so the button)", fr.contains("override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (errored) error(null) }"))
    val act = code(read(src, "ui/hosts/HostEditActivity.kt"))
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    check("editor: inline Remove on the User field when it has the marks",
        sv.contains("if (userMarks) errors[user]?.let { user.error(it, getString(R.string.fx64_user_marks_remove)) { removeUserMarks() } }"))
    check("editor: inline action set after the plain errors", before(sv, "for ((v, msg) in errors) when (v)", "if (userMarks) errors[user]?.let"))
    check("editor: the snack has no action any more", sv.contains("stage.snack(fixMsg)") && !sv.contains("onAction = { removeUserMarks() }") &&
        !sv.contains("getString(R.string.fx64_user_marks_remove), durationMs"))
    val rm = fnBody(act, "private fun removeUserMarks()")
    check("removeUserMarks clears the error (removes the button)", rm.contains("user.error(null)"))
    val en = strings(File(res, "values")); val zh = strings(File(res, "values-zh-rTW"))
    val btnEn = en["fx64_user_marks_remove"] ?: "?"; val btnZh = zh["fx64_user_marks_remove"] ?: "?"
    check("EN editor line names the inline button by its label", en["fx65_user_marks_error"]?.contains("Tap $btnEn") == true)
    check("zh editor line names the inline button by its label", zh["fx65_user_marks_error"]?.contains("「$btnZh」") == true)
}

// ------------------------------------------------------------------------------------------------ NIT-2 restore note
private fun nit2Cases(src: File, res: File) {
    group = "nit2"
    val io = code(read(src, "data/BackupIo.kt"))
    check("BackupApplied.hiddenMarkUsers (default 0)", io.contains("val hiddenMarkUsers: Int = 0,"))
    check("apply counts only the hosts it writes", io.contains("hiddenMarkUsers = finalHosts.count { hasUserHiddenMark(it) },"))
    val hm = fnBody(io, "internal fun hasUserHiddenMark(h: Host): Boolean")
    check("hasUserHiddenMark = USERNAME + USER_HIDDEN_MARK", hm.contains("h.validate().any { it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK }"))
    check("restore still doesn't rewrite the host (hosts.upsertAll(finalHosts) unchanged)", io.contains("hosts.upsertAll(finalHosts)"))
    val bs = code(read(src, "ui/settings/BackupSheets.kt"))
    val am = fnBody(bs, "private fun appliedMessage(")
    check("result message gets the note", am.contains("if (a.hiddenMarkUsers > 0) msg += ctx.getString(R.string.cl_sep) + hiddenMarkNote(ctx, a)"))
    val pr = fnBody(bs, "private fun plainResult(")
    check("a note → the result page (not only the 6 s snack) — read in plainResult itself (rev-vc57 NIT-5)", pr.contains("a.hiddenMarkUsers == 0"))
    check("plainResult found", pr.isNotEmpty())
    val sr = fnBody(bs, "private fun showResult(")
    check("result page lists the note", sr.contains("if (a.hiddenMarkUsers > 0) notes.add(hiddenMarkNote(act, a))"))
    val pe = plurals(File(res, "values"))["fx66_imp_hidden_marks"] ?: emptyMap()
    val pz = plurals(File(res, "values-zh-rTW"))["fx66_imp_hidden_marks"] ?: emptyMap()
    eq("EN plural quantities", pe.keys.sorted(), listOf("one", "other"))
    eq("zh plural quantities", pz.keys.sorted(), listOf("other"))
    check("EN one: singular", pe["one"] == "%d host has a hidden mark in its user name — open it to fix")
    check("EN other: plural, open each (rev-vc57 NIT-3)", pe["other"] == "%d hosts have a hidden mark in their user names — open each to fix")
    check("zh: one term 「隱藏標記」 + 台主機", pz["other"]?.contains("隱藏標記") == true && pz["other"]?.contains("%d 台主機") == true)
    check("every form has exactly one %d", (pe.values + pz.values).all { Regex("%d").findAll(it).count() == 1 && !it.contains("%s") })
    check("no form names a button", (pe.values + pz.values).none { it.contains("Tap") || it.contains("點") })
}

// ------------------------------------------------------------------------------------------------ strings / version
private fun stringCases(res: File, root: File) {
    group = "strings"
    val enF = File(res, "values/fx66_strings.xml"); val zhF = File(res, "values-zh-rTW/fx66_strings.xml")
    check("fx66 files both exist", enF.isFile && zhF.isFile)
    check("fx66 files: no real names / hosts", listOf(enF, zhF).all { f -> val t = f.readText(); listOf("example-" + "owner", "example-" + "assistant", "example-" + "handle", "example-" + "domain-b", "example-" + "domain-c", "example-" + "domain-a").none { t.contains(it) } })
    val sw = File(root, "app/src/main/java/com/lulabs/consolu/ui/kit/SwipeMath.kt").readText()
    check("SwipeMath has no android import (pure)", !Regex("^import android\\.", RegexOption.MULTILINE).containsMatchIn(sw))
}

// ------------------------------------------------------------------------------------------------ peek (rev-vc57, behavioural)
/**
 * A fake row for [PeekGate]: a message queue (post / postDelayed / removeCallbacks, 16 ms frames), one
 * ViewPropertyAnimator-like animation (update listener every frame; cancel drops the end action, as AOSP documents for
 * withEndAction; rev-vc57b: starting a new translationX animation cancels the running one, end action dropped, as VPA
 * does for the same property) and a finger. The wiring mirrors SwipeRow (peek / settle / gate ops / the at-rest guards /
 * the drag re-base, pinned in `shape`) and HostsTab's 600 ms nudge ([hostSchedule], with SwipeRow.onSwipeStart).
 * Controls: [legacyDrag] replays the C43-B drag start (queued steps removed, running animation left alone);
 * [legacyStep] the C43-C peek (no at-rest check at call time, the queued step checks `dragging` only, no onSwipeStart
 * hook); [legacyRebase] the C43-C drag start x (the row snaps back to ~1 px under the finger).
 */
private class PeekSim(val legacyDrag: Boolean = false, val legacyStep: Boolean = false, val legacyRebase: Boolean = false) {
    var now = 0L
    private val queue = ArrayList<Pair<Long, Runnable>>()
    var offset = 0f
    var animRunning = false; private var from = 0f; private var to = 0f; private var t0 = 0L; private var dur = 1L
    var listener: (() -> Unit)? = null; private var endAction: (() -> Unit)? = null
    var animWrites = 0
    var dragging = false; var finger: Float? = null
    var firing = false
    var interrupted = 0
    var settlesStarted = 0
    var slides = 0
    var fired = 0
    var cancelledByOverride = 0
    /** The row's offset when the finger took over (what the re-base carries). */
    var takeoverAt = 0f
    var peekStart: Runnable? = null; var peekSettle: Runnable? = null
    var hostRun: Runnable? = null; var hostRuns = 0
    var onSwipeStart: (() -> Unit)? = null
    val gate = PeekGate(object : PeekGate.Ops {
        override fun removeQueued() {
            peekStart?.let { remove(it) }; peekStart = null
            peekSettle?.let { remove(it) }; peekSettle = null
        }
        override fun stopAnimation() { listener = null; cancelAnim() }
        override fun rest() { offset = 0f }
    })
    fun post(r: Runnable, delay: Long = 0) { queue.add(now + delay to r) }
    fun remove(r: Runnable) { queue.removeAll { it.second === r } }
    fun queued() = queue.size
    private fun animate(target: Float, ms: Long, end: () -> Unit) {
        if (animRunning) cancelledByOverride++ // VPA: the new translationX animation replaces the running one
        animRunning = true; from = offset; to = target; t0 = now; dur = ms; listener = { animWrites++ }; endAction = end
    }
    private fun cancelAnim() { animRunning = false; endAction = null }
    private fun atRest() = SwipeMath.rowAtRest(dragging, firing, offset)
    /** SwipeRow.peek: true = done (or nothing to do), as the real one returns. */
    fun peek(onInterrupted: (() -> Unit)? = { interrupted++ }): Boolean {
        if (!legacyStep && !atRest()) return true
        gate.begin(onInterrupted)
        val start = Runnable {
            peekStart = null
            if (if (legacyStep) dragging else !atRest()) { gate.finished(); return@Runnable }
            gate.started()
            slides++
            animate(56f, 280) {
                val s = Runnable { peekSettle = null; settle { gate.finished() } }
                peekSettle = s
                post(s, 380)
            }
        }
        peekStart = start
        post(start)
        return true
    }
    /** HostsTab.schedulePeek: the nudge 600 ms after a render; a swipe on the row drops it (onSwipeStart). */
    fun hostSchedule() {
        val r = Runnable { hostRun = null; hostRuns++; peek() }
        hostRun = r
        if (!legacyStep) onSwipeStart = { hostRun?.let { remove(it) }; hostRun = null }
        post(r, 600)
    }
    fun settle(after: (() -> Unit)? = null) { settlesStarted++; animate(0f, 200) { offset = 0f; listener = null; after?.invoke() } }
    /** The finger takes over and then moves [travel] px past the takeover point (1 px past the slop, as in SwipeRow). */
    fun dragStart(travel: Float) {
        dragging = true
        takeoverAt = offset
        val stopped = if (legacyDrag) { peekStart?.let { remove(it) }; peekStart = null; peekSettle?.let { remove(it) }; peekSettle = null; false }
            else gate.onDragStart()
        onSwipeStart?.invoke()
        val fingerX = 500f
        val downX = if (legacyRebase) fingerX - 1f else SwipeMath.dragDownX(fingerX, 1f, stopped, offset)
        finger = fingerX + travel - downX
    }
    /** UP after an armed drag: the fire animation, whose end action runs the action. */
    fun releaseAndFire() { dragging = false; finger = null; firing = true; animate(400f, 150) { firing = false; fired++; settle() } }
    fun detach() { gate.cancel() }
    fun step(ms: Long) {
        val end = now + ms
        while (now < end) {
            now += 16
            while (true) {
                val due = queue.filter { it.first <= now }.minByOrNull { it.first } ?: break
                queue.remove(due); due.second.run()
            }
            if (animRunning) {
                val f = ((now - t0).toFloat() / dur).coerceAtMost(1f)
                offset = from + (to - from) * f; listener?.invoke()
                if (f >= 1f) { animRunning = false; val e = endAction; endAction = null; e?.invoke() }
            }
            finger?.let { offset = it } // the finger writes every frame (setOffset(dx) in onTouchEvent)
        }
    }
}

private fun peekCases() {
    group = "peek"
    // A peek left alone runs slide (280) → hold (380) → settle (200) and ends at rest, no interruption reported.
    PeekSim().apply {
        peek(); step(60)
        check("alone: slide running after the first frames", animRunning && gate.animating)
        step(2000)
        check("alone: ends at rest, gate idle, nothing queued", offset == 0f && !gate.active && queued() == 0 && !animRunning, "off=$offset q=${queued()}")
        eq("alone: one settle, no interruption", settlesStarted to interrupted, 1 to 0)
        detach(); step(100)
        eq("alone: a detach after it finished does nothing (no callback, row untouched)", interrupted to offset, 0 to 0f)
    }
    // SHOULD-1: a drag starting during the slide stops the animation at once; no fight, no settle mid-drag.
    for (atMs in listOf(16L, 112L, 240L)) PeekSim().apply {
        peek(); step(atMs)
        check("drag at ${atMs} ms: peek slide was running", animRunning)
        dragStart(120f)
        val w = animWrites
        check("drag at ${atMs} ms: animation stopped + listener gone at drag start", !animRunning && listener == null)
        step(1500) // the whole old slide + hold + settle window, finger held
        eq("drag at ${atMs} ms: no animation frame wrote after the drag started", animWrites - w, 0)
        eq("drag at ${atMs} ms: no settle started mid-drag", settlesStarted, 0)
        check("drag at ${atMs} ms: row follows the finger only, from where it was (offset = takeover ${takeoverAt} + 1 + 120)", Math.abs(offset - (takeoverAt + 1f + 120f)) < 0.01f, "off=$offset take=$takeoverAt")
        check("drag at ${atMs} ms: gate idle, nothing queued, no retry asked", !gate.active && queued() == 0 && interrupted == 0)
        releaseAndFire(); step(800)
        eq("drag at ${atMs} ms: the swipe's action still fires once", fired, 1)
    }
    // ... during the 380 ms hold (settle queued): the queued settle is removed.
    PeekSim().apply {
        peek(); step(400)
        check("hold: slide done, settle queued", !animRunning && peekSettle != null && queued() == 1)
        dragStart(90f); step(1500)
        eq("hold: settle never started", settlesStarted, 0)
        check("hold: offset stays the finger's, carried from the hold (56 + 1 + 90)", offset == 56f + 1f + 90f && takeoverAt == 56f, "off=$offset")
        check("hold: gate idle, queue empty", !gate.active && queued() == 0)
    }
    // ... during the settle back: the settle animation is stopped too.
    PeekSim().apply {
        peek(); step(720)
        check("settle: the peek's settle is running", animRunning && settlesStarted == 1 && gate.animating)
        dragStart(70f); val w = animWrites; step(1000)
        eq("settle: no frame after the drag", animWrites - w, 0)
        check("settle: offset = finger from where it was, gate idle", Math.abs(offset - (takeoverAt + 1f + 70f)) < 0.01f && takeoverAt > 0f && !gate.active, "off=$offset")
    }
    // ... while only queued (before the slide): nothing ever animates.
    PeekSim().apply {
        peek(); dragStart(30f); step(1500)
        check("queued: no animation ever started", animWrites == 0 && settlesStarted == 0 && queued() == 0 && interrupted == 0)
    }
    // Control: the C43-B drag start (queued steps only) shows the SHOULD-1 fight — proves the checks above can fail.
    PeekSim(legacyDrag = true).apply {
        peek(); step(112); dragStart(120f); val w = animWrites; step(1500)
        check("control (C43-B wiring): animation kept writing after the drag", animWrites - w > 0, "writes ${animWrites - w}")
        check("control (C43-B wiring): a settle started mid-drag", settlesStarted == 1)
    }
    // NIT-1: a detach / rebuild during any stage rests the row and asks for a retry exactly once.
    for ((label, atMs) in listOf("queued" to 0L, "slide" to 112L, "hold" to 400L, "settle" to 720L)) PeekSim().apply {
        peek(); if (atMs > 0) step(atMs)
        detach()
        check("detach in $label: row at rest, no animation, nothing queued", offset == 0f && !animRunning && queued() == 0, "off=$offset q=${queued()}")
        eq("detach in $label: onInterrupted once", interrupted, 1)
        val s0 = settlesStarted; val w0 = animWrites
        step(1500)
        eq("detach in $label: nothing runs later (no new settle, no frames, still at rest)", Triple(settlesStarted - s0, animWrites - w0, offset), Triple(0, 0, 0f))
        detach(); eq("detach in $label: a second cancel doesn't call back again", interrupted, 1)
    }
    // A detach during a user's fire animation (no peek active) leaves it alone: the action still runs.
    PeekSim().apply {
        peek(); step(2000); dragStart(200f); releaseAndFire(); step(48)
        detach(); step(800)
        eq("detach during a fire: action ran, no callback", fired to interrupted, 1 to 0)
    }
    // A second peek before the first ran: the first is cancelled (its callback once), only one slide happens.
    PeekSim().apply {
        var first = 0
        peek { first++ }; peek(); step(2000)
        eq("re-peek: first nudge reported interrupted once, second ran", first to settlesStarted, 1 to 1)
    }
    // rev-vc57b SHOULD-1: the HostsTab nudge (600 ms after a render) vs a quick swipe on the same row.
    // a) swipe released at 500 ms (its 150 ms fire spans the 600 ms nudge): the action runs exactly once, fire not cancelled.
    PeekSim().apply {
        hostSchedule(); step(400); dragStart(200f); step(96); releaseAndFire(); step(2500)
        eq("swipe then nudge: the action ran exactly once", fired, 1)
        eq("swipe then nudge: the fire animation was never replaced", cancelledByOverride, 0)
        eq("swipe then nudge: the swipe dropped the pending nudge (it never ran, no slide)", hostRuns to slides, 0 to 0)
        check("swipe then nudge: row at rest, gate idle, nothing queued", offset == 0f && !gate.active && queued() == 0 && !firing, "off=$offset q=${queued()}")
    }
    // b) the same with only the row's own guards (HostsTab hook not wired): the nudge arrives mid-fire and is skipped.
    PeekSim().apply {
        hostSchedule(); onSwipeStart = null; step(400); dragStart(200f); step(96); releaseAndFire(); step(2500)
        check("guard only: the nudge arrived during the fire", hostRuns == 1)
        eq("guard only: action once, no slide, fire never replaced", Triple(fired, slides, cancelledByOverride), Triple(1, 0, 0))
        check("guard only: gate never began (no retry asked)", !gate.active && interrupted == 0)
    }
    // b2) ... and arriving during the fire's settle back (offset ≠ 0): skipped too.
    PeekSim().apply {
        hostSchedule(); onSwipeStart = null; step(352); dragStart(200f); step(48); releaseAndFire(); step(2500)
        eq("guard only, nudge during the settle: action once, no slide, nothing replaced", Triple(fired, slides, cancelledByOverride), Triple(1, 0, 0))
    }
    // c) nudge queued (its start step posted), then the drag starts, then release: no slide, action once.
    PeekSim().apply {
        peek(); dragStart(150f); step(64); releaseAndFire(); step(2500)
        eq("queued → drag → release: action once, no slide, fire never replaced", Triple(fired, slides, cancelledByOverride), Triple(1, 0, 0))
        check("queued → drag → release: gate idle, no retry asked", !gate.active && interrupted == 0 && queued() == 0)
    }
    // d) finger held past the 600 ms mark, both wirings: no nudge while the finger is down, action once after release.
    for (hook in listOf(true, false)) PeekSim().apply {
        hostSchedule(); if (!hook) onSwipeStart = null
        step(300); dragStart(220f); step(800)
        eq("held drag past 600 ms (hook=$hook): no slide, finger only", slides to offset, 0 to (takeoverAt + 1f + 220f))
        releaseAndFire(); step(2500)
        eq("held drag past 600 ms (hook=$hook): action once, nothing replaced", fired to cancelledByOverride, 1 to 0)
    }
    // e) the swipe counts as the tip learned: no nudge on that row later (nothing re-queued by the row).
    PeekSim().apply {
        hostSchedule(); step(200); dragStart(200f); step(32); releaseAndFire(); step(5000)
        eq("swipe = tip learned: no nudge ever ran on the row", hostRuns to slides, 0 to 0)
    }
    // Control: the C43-C wiring (no hook, the queued step checks only `dragging`) loses the action — proves a)–b) can fail.
    PeekSim(legacyStep = true).apply {
        hostSchedule(); step(400); dragStart(200f); step(96); releaseAndFire(); step(2500)
        check("control (C43-C wiring): the nudge replaced the fire animation", cancelledByOverride >= 1 && slides == 1, "over=$cancelledByOverride slides=$slides")
        eq("control (C43-C wiring): the swipe's action was lost", fired, 0)
    }
    // rev-vc57b NIT-1: a finger taking over mid-peek starts from the row's offset — no jump back under the finger.
    for ((label, atMs) in listOf("slide" to 160L, "hold" to 400L, "settle" to 720L)) {
        val jumps = listOf(false, true).map { legacy ->
            PeekSim(legacyRebase = legacy).run {
                peek(); step(atMs); val before = offset; dragStart(0f); step(16); Math.abs(offset - before) to before
            }
        }
        check("NIT-1 takeover in $label: row moves ≤ 1 px at takeover (from ${jumps[0].second})", jumps[0].first <= 1.0001f && jumps[0].second > 1f, "jump ${jumps[0].first}")
        check("NIT-1 control (C43-C re-base) in $label: snapped back > 20 px", jumps[1].first > 20f, "jump ${jumps[1].first}")
    }
    // The pure rules behind the guards.
    eq("rowAtRest truth table (rest / drag / fire / offset 3 / offset NaN)",
        listOf(SwipeMath.rowAtRest(false, false, 0f), SwipeMath.rowAtRest(true, false, 0f), SwipeMath.rowAtRest(false, true, 0f),
            SwipeMath.rowAtRest(false, false, 3f), SwipeMath.rowAtRest(false, false, Float.NaN)), listOf(true, false, false, false, false))
    eq("dragDownX: no peek stopped → 1 px past 0, as before", SwipeMath.dragDownX(300f, 1f, false, 40f) to SwipeMath.dragDownX(300f, -1f, false, 40f), 299f to 301f)
    eq("dragDownX: a stopped peek carries the offset", SwipeMath.dragDownX(300f, 1f, true, 40f), 259f)
    eq("dragDownX: a non-finite offset carries 0", SwipeMath.dragDownX(300f, 1f, true, Float.NaN) to SwipeMath.dragDownX(300f, 1f, true, Float.POSITIVE_INFINITY), 299f to 299f)
    // skipped(): the queued step found the row not ready → callback once.
    run {
        var n = 0; var removed = 0
        val g = PeekGate(object : PeekGate.Ops { override fun removeQueued() { removed++ }; override fun stopAnimation() {}; override fun rest() {} })
        g.begin { n++ }; g.skipped(); g.cancel()
        check("skipped: callback once, gate idle", n == 1 && !g.active)
        g.begin { n++ }; g.finished(); g.cancel()
        check("finished: no callback afterwards", n == 1)
        val drag = g.onDragStart()
        check("onDragStart with nothing running: false, removes queued steps", !drag && removed > 0)
    }
}

// ------------------------------------------------------------------------------------------------ scan (rev-vc57 NIT-5)
private val PROP_WRITE = Regex("(?:^|[^\\w])(?:alpha|scaleX|scaleY|translationX|translationY|translationZ|rotation|rotationX|rotationY|pivotX|pivotY|elevation)\\s*=(?!=)" +
    "|\\.(?:x|y)\\s*=(?!=)" +
    "|\\.(?:alpha|scaleX|scaleY|translationX|translationY|translationZ|rotation|rotationX|rotationY|x|y|z|xBy|yBy|alphaBy|scaleXBy|scaleYBy|translationXBy|translationYBy|rotationBy)\\(" +
    "|\\bset(?:Alpha|ScaleX|ScaleY|TranslationX|TranslationY|TranslationZ|Rotation|RotationX|RotationY|PivotX|PivotY|Elevation|X|Y)\\(")
private val DIV_BY_SIZE = Regex("/\\s*\\(*\\s*(?:[\\w.]+\\.)?\\w*(?:width|height|Width|Height)\\w*\\b")
private val GUARDS = listOf("coerceAtLeast", "SwipeMath.", "ratio01(", "isNaN", "isFinite", "isInfinite")
private val DECL = Regex("^(?:(?:private|internal|public|override|lateinit)\\s+)*(?:val|var)\\s+(\\w+)(?:\\s*:\\s*[\\w<>?., ]+)?\\s*=(?!=)(.*)$", RegexOption.DOT_MATCHES_ALL)
private val REASSIGN = Regex("^(\\w+)\\s*(?:=|\\+=|-=|\\*=|/=)(?!=)(.*)$", RegexOption.DOT_MATCHES_ALL)

/** Code → statements: joins continuation lines (open parens, trailing / leading operators), splits on `;`. */
private fun statements(code: String): List<Pair<Int, String>> {
    val out = ArrayList<Pair<Int, String>>()
    val lines = code.lines()
    var i = 0
    while (i < lines.size) {
        val startLine = i + 1
        val sb = StringBuilder(lines[i].trim())
        fun depth(s: String) = s.count { it == '(' } - s.count { it == ')' }
        while (i + 1 < lines.size) {
            val cur = sb.toString(); val next = lines[i + 1].trim()
            val cont = depth(cur) > 0 || Regex("[-+*/(,=]$|\\?:$|&&$|\\|\\|$").containsMatchIn(cur) ||
                Regex("^(?:\\.|\\?\\.|\\?:|[-+*/](?!/)|&&|\\|\\|)").containsMatchIn(next)
            if (!cont || next.isEmpty()) break
            sb.append(' ').append(next); i++
        }
        for (part in sb.toString().split(';')) if (part.isNotBlank()) out.add(startLine to part.trim())
        i++
    }
    return out
}

/** Writes to a view property fed by an unguarded division by a width / height, directly or through vals/vars in the same function. */
private var scanWrites = 0
private var scanDivs = 0
private val scanDivSites = ArrayList<String>()

private fun divScan(code0: String, file: String): List<String> {
    // block comments out (line numbers kept), so KDoc text can neither feed nor hide a statement
    val code = code0.replace(Regex("/\\*[\\s\\S]*?\\*/")) { m -> "\n".repeat(m.value.count { it == '\n' }) }
    val hits = ArrayList<String>()
    val tainted = HashSet<String>()
    fun guarded(s: String) = GUARDS.any { s.contains(it) }
    fun taintedRhs(s: String) = (DIV_BY_SIZE.containsMatchIn(s) && !guarded(s)) ||
        (!guarded(s) && tainted.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(s) })
    for ((ln, st0) in statements(code)) {
        if (Regex("\\bfun\\s").containsMatchIn(st0)) tainted.clear() // a new function scope
        // statements inside one-line blocks: look at the text after the last '{'
        val st = st0.substringAfterLast('{').trim().ifEmpty { st0 }
        val d = DECL.find(st)
        if (d != null) { val (name, rhs) = d.destructured; if (taintedRhs(rhs)) tainted.add(name) else tainted.remove(name) }
        else REASSIGN.find(st)?.let { m -> val (name, rhs) = m.destructured; if (name in tainted || taintedRhs(rhs)) { if (taintedRhs(rhs)) tainted.add(name) else tainted.remove(name) } }
        if (DIV_BY_SIZE.containsMatchIn(st)) { scanDivs++; scanDivSites.add("$file:$ln") }
        if (PROP_WRITE.containsMatchIn(st) && d == null) { scanWrites++; if (taintedRhs(st)) hits.add("$file:$ln") }
    }
    return hits
}

private fun scanCases(src: File) {
    group = "scan"
    // Positive controls: the vc56 setOffset (verbatim shape) and a multi-line variant must be caught.
    val vc56 = """
        private fun setOffset(dx: Float) {
            child.translationX = dx
            val nowArmed = Math.abs(dx) > width * 0.30f
            val layer = if (dx > 0) startLayer else endLayer
            val p = (Math.abs(dx) / (width * 0.30f)).coerceIn(0f, 1f)
            for (i in 0 until layer.childCount) { val c = layer.getChildAt(i); c.alpha = 0.4f + 0.6f * p; c.scaleX = 0.9f + 0.1f * p; c.scaleY = c.scaleX }
        }
    """.trimIndent()
    check("control: the vc56 setOffset is caught (val p = …/(width…) → c.alpha/c.scaleX)", divScan(vc56, "vc56").size >= 2, "${divScan(vc56, "vc56")}")
    val multi = """
        fun f(v: View, dx: Float) {
            val ratio = Math.abs(dx) /
                (v.width * 0.5f)
            val s = 0.9f +
                0.1f * ratio
            v.scaleX = s
            v.animate()
                .alpha(ratio)
                .start()
        }
        fun g(v: View) { v.scaleX = s }
    """.trimIndent()
    val mh = divScan(multi, "multi")
    check("control: a division on its own line, through two vals, into scaleX + animate().alpha() is caught", mh.size == 2, "$mh")
    val guardedFx = """
        fun f(v: View, dx: Float) {
            val p = SwipeMath.progress(dx, v.width)
            v.scaleX = 0.9f + 0.1f * p
            val a = (v.translationY / v.height.coerceAtLeast(1)).coerceIn(0f, 0.8f)
            v.alpha = 1f - a
        }
    """.trimIndent()
    eq("control: guarded forms are not flagged", divScan(guardedFx, "g"), emptyList<String>())
    // The real ui/** tree.
    val uiDir = File(src, "com/lulabs/consolu/ui")
    scanWrites = 0; scanDivs = 0; scanDivSites.clear()
    val hits = ArrayList<String>(); var files = 0
    uiDir.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.forEach { f ->
        files++; hits.addAll(divScan(code(f.readText()), f.name))
    }
    eq("ui/** ($files files): no view property fed by an unguarded width/height division, across lines within a function", hits, emptyList<String>())
    println("  scan: ui/** $files files, $scanWrites view-property write statements, $scanDivs statements dividing by a width/height $scanDivSites")
    check("scan is not vacuous (>= 100 property writes, and it sees SwipeMath's + Stage's guarded size divisions)", scanWrites >= 100 &&
        scanDivSites.any { it.startsWith("SwipeMath.kt:") } && scanDivSites.any { it.startsWith("Stage.kt:") }, "$scanWrites / $scanDivSites")
}

// ------------------------------------------------------------------------------------------------ rev57 pins (NIT-2/3/4/7)
private fun rev57Cases(src: File, res: File) {
    group = "rev57"
    val fields = code(read(src, "ui/kit/Fields.kt"))
    val e2 = fnBody(fields, "fun error(msg: CharSequence, actionLabel: CharSequence, onAction: () -> Unit)")
    check("NIT-2: no negative margin on the inline button", !e2.contains("-12") && !Regex("\\.m\\(context,\\s*-").containsMatchIn(e2))
    check("NIT-2: start padding 0, end 12 (text lines up with the error)", e2.contains("Ui.pad(b, 0, 0, 12, 0)"))
    check("NIT-2: added with plain WRAP params right under the error", e2.contains("col.addView(b, col.indexOfChild(errorV) + 1, lp(WRAP, WRAP))"))
    val ctl = code(read(src, "ui/kit/Controls.kt"))
    val tb = fnBody(ctl, "fun textButton(")
    check("NIT-2: textButton keeps a 48 × 48 dp minimum touch target", tb.contains("minHeight = dp(ctx, 48); minWidth = dp(ctx, 48)"))
    val act = code(read(src, "ui/hosts/HostEditActivity.kt"))
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    check("NIT-7: Remove hidden marks only when the User error shown is the hidden-mark one",
        sv.contains("val userMarks = user in errors && HostText.hasBidiControl(user.value) &&") &&
            sv.contains("errors[user]?.toString() == getString(R.string.fx65_user_marks_error)"))
    check("NIT-7: the gate is set before the button is added", before(sv, "errors[user]?.toString() == getString(R.string.fx65_user_marks_error)", "if (userMarks) errors[user]?.let"))
    val io = code(read(src, "data/BackupIo.kt"))
    check("NIT-3: BackupApplied.hiddenMarkNames (default empty)", io.contains("val hiddenMarkNames: List<String> = emptyList(),"))
    check("NIT-3: names = the same written marked hosts as the count", io.contains("hiddenMarkNames = finalHosts.filter { hasUserHiddenMark(it) }.map { it.displayName })"))
    val ts = fnBody(io, "override fun toString()")
    check("NIT-3: no host names in BackupApplied.toString", ts.isNotEmpty() && !ts.contains("hiddenMarkNames"))
    val bs = code(read(src, "ui/settings/BackupSheets.kt"))
    val hn = fnBody(bs, "private fun hiddenMarkNote(ctx: Context, a: BackupApplied): String")
    check("NIT-3: one → named string, else the plural", hn.contains("if (n == 1) a.hiddenMarkNames.singleOrNull()") &&
        hn.contains("ctx.getString(R.string.fx66_imp_hidden_mark_named, android.text.BidiFormatter.getInstance().unicodeWrap(one))") && hn.contains("Fmt.plural(ctx, R.plurals.fx66_imp_hidden_marks, n, n)"))
    check("rev-vc57b NIT-3: the name is cleaned (shownName) before it is direction-isolated (unicodeWrap), never after",
        before(hn, "shownName(it)", "unicodeWrap(one)") && !hn.contains("shownName(android.text.BidiFormatter"))
    val sn = fnBody(bs, "private fun shownName(s: String): String")
    check("NIT-3: the shown name drops invisible + text-direction characters", sn.contains("HostIdn.isInvisible(it)") && sn.contains("HostIdn.isBidiControl(it)"))
    val en = strings(File(res, "values")); val zh = strings(File(res, "values-zh-rTW"))
    eq("NIT-3 EN named", en["fx66_imp_hidden_mark_named"], "“%1\$s” has a hidden mark in its user name — open it to fix")
    eq("NIT-3/4 zh named (singular: 這台主機)", zh["fx66_imp_hidden_mark_named"], "「%1\$s」的使用者名稱含有隱藏標記，請開啟這台主機修正")
    val pz = plurals(File(res, "values-zh-rTW"))["fx66_imp_hidden_marks"] ?: emptyMap()
    eq("NIT-4 zh plural (逐一 — fits every count)", pz["other"], "有 %d 台主機的使用者名稱含有隱藏標記，請逐一開啟修正")
    check("NIT-4: zh plural no longer says 該主機", pz["other"]?.contains("該主機") == false)
    check("named strings: one %1\$s each, term 「隱藏標記」 in zh", listOf(en, zh).all { Regex("%1\\\$s").findAll(it["fx66_imp_hidden_mark_named"] ?: "").count() == 1 } &&
        zh["fx66_imp_hidden_mark_named"]?.contains("隱藏標記") == true)
}

fun main() {
    val src = File(System.getProperty("fix66.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix66.res") ?: "app/src/main/res")
    val root = File(System.getProperty("fix66.root") ?: ".")
    swipeCases()
    shapeCases(src)
    nit1Cases(src, res)
    nit2Cases(src, res)
    stringCases(res, root)
    peekCases()
    scanCases(src)
    rev57Cases(src, res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX66 TESTS: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
