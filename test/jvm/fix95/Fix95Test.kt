// Lu Labs — Consolu 1.2.32 vc79, lane C67-B: fix95 `rules` + `sim` + `shape` (Files pull-to-refresh).
//   test phone 1.2.25 (phone report 1.2.25 carried observations): 「Files listing doesn't refresh on pull-down until the folder is
//   re-entered」. 1.2.31 causes: an empty folder / no-match / error card hid the list and with it the only pull; a refresh
//   whose reload returned early (no conn, no folder) left the spinner up, and a spinning pull refuses every later pull.
//   1.2.32: ui/files/PullRules (pure) + PullRefresh asks it + FilesActivity wraps its state card in a second pull.
// Every 1.2.32 API is reached by REFLECTION, so the CONTROL (vc78 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.32 behaviour: the vc78 CONTROL must fail it) or [keep] (unchanged: both pass).
package com.lulabs.consolu.fix95

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private val tags = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    val tag = if (name.startsWith("[keep]")) "keep" else if (name.startsWith("[b2]")) "b2" else "new"
    val t = tags.getOrPut(tag) { IntArray(2) }
    if (ok) { pass++; a[0]++; t[0]++ } else { fail++; a[1]++; t[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun fnBody(src: String, header: String): String {
    val i = src.indexOf(header); if (i < 0) return ""
    var j = src.indexOf('{', i); if (j < 0) return ""
    var d = 0; val st = j
    while (j < src.length) { when (src[j]) { '{' -> d++; '}' -> { d--; if (d == 0) return src.substring(st, j + 1) } }; j++ }
    return ""
}

private fun order(s: String, vararg parts: String): Boolean {
    var at = -1
    for (p in parts) { val i = s.indexOf(p, at + 1); if (i < 0 || i <= at) return false; at = i }
    return true
}

private val pr: Pair<Class<*>, Any?>? = try {
    val c = Class.forName("com.lulabs.consolu.ui.files.PullRules"); c to c.getField("INSTANCE").get(null)
} catch (_: Throwable) { null }

private fun call(name: String, vararg args: Any?): Any? {
    val o = pr ?: return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}

private fun enumOf(inner: String, v: String): Any? = try {
    val c = Class.forName("com.lulabs.consolu.ui.files.PullRules\$$inner")
    c.enumConstants.firstOrNull { (it as Enum<*>).name == v }
} catch (_: Throwable) { null }

private fun starts(dy: Float, dx: Float, slop: Int, top: Boolean, en: Boolean, ref: Boolean, ptr: Int) =
    call("starts", dy, dx, slop, top, en, ref, ptr) == true

/** A tiny model of one gesture through PullRefresh: DOWN at 0, MOVEs by [ys] (dx [xs]), then UP (or CANCEL). */
private class Gesture(val atTopAt: (Int) -> Boolean, val enabled: Boolean = true, val refreshing: Boolean = false) {
    var pulling = false; var armed = false; var refreshed = false; var startedAt = -1; var listScrolled = false
    fun run(ys: List<Float>, xs: List<Float> = ys.map { 0f }, up: Boolean = true, secondFingerAt: Int = -1, slop: Int = 24, trigger: Float = 189f) {
        var downY = 0f; var listOwns = false
        for ((k, y) in ys.withIndex()) {
            val ptr = if (secondFingerAt in 0..k) 2 else 1
            if (pulling && k == secondFingerAt) { pulling = false; armed = false; continue }
            if (!pulling && !listOwns) {
                val dy = y - downY; val dx = xs[k]
                if (starts(dy, dx, slop, atTopAt(k), enabled, refreshing, ptr)) { pulling = true; startedAt = k; downY = y; continue }
                // the ListView claims a gesture past the slop (requestDisallowInterceptTouchEvent): it is a list scroll now
                if (Math.abs(dy) > slop || Math.abs(dx) > slop) { listOwns = true; listScrolled = true }
            } else if (pulling) {
                val t = call("travel", y - downY, trigger) as? Float ?: 0f
                armed = call("armed", t, trigger) == true
            }
        }
        if (pulling) {
            val r = call("release", armed, up, 1)
            refreshed = r == enumOf("Release", "REFRESH")
        }
    }
}

/**
 * 1.2.32 C67-B2 (rev-vc79 MUST-1 / NIT-1): a model of Android's touch dispatch through PullRefresh
 * (ViewGroup.dispatchTouchEvent). DOWN goes to onInterceptTouchEvent (which never intercepts a DOWN), then to the child under
 * the finger. A child that takes DOWN becomes the target; the group's intercept then sees every later event until it
 * intercepts, or until the child disallows it (a ListView does once it scrolls). When NO child takes DOWN, the group's own
 * onTouchEvent(DOWN) decides (PullRules.claimDown; a plain FrameLayout returns false), and when that is false NO later event
 * reaches the group at all (target "dead"). Pointers: each event carries every pointer (id, y, x); the followed finger is
 * re-based with PullRules.track (NIT-1). Where a rule is missing (the CONTROLs) the model does what that build did: no claim,
 * no re-base, and pointer index 0 read against the first DOWN.
 */
private data class P(val id: Int, val y: Float, val x: Float = 0f)
private data class Ev(val act: String, val ps: List<P>, val idx: Int = 0) // DOWN MOVE PDOWN PUP UP CANCEL; idx = actionIndex
private class Disp(val childTakesDown: Boolean, val childIsList: Boolean, val atTop: Boolean = true,
                   val enabled: Boolean = true, val refreshing: Boolean = false, val slop: Int = 24, val trigger: Float = 189f) {
    var target = "none"; var pulling = false; var armed = false; var refreshed = false; var claimed = false
    var claimAsked = 0; var groupEvents = 0; var listScrolled = false; var startDy = Float.NaN; var everPulled = false
    private var disallow = false; private var activeId = -1; private var downY = 0f; private var downX = 0f
    private fun idxOf(ps: List<P>, id: Int) = ps.indexOfFirst { it.id == id }
    private fun rebase(e: Ev) {
        val up = if (e.act == "PUP") e.idx else -1
        val k = call("track", idxOf(e.ps, activeId), up, e.ps.size) as? Int ?: return
        if (k < 0) return
        activeId = e.ps[k].id; downY = e.ps[k].y; downX = e.ps[k].x
    }
    private fun maybeStart(e: Ev): Boolean {
        val k = idxOf(e.ps, activeId).let { if (it < 0) 0 else it }
        val dy = e.ps[k].y - downY; val dx = e.ps[k].x - downX
        if (starts(dy, dx, slop, atTop, enabled, refreshing, e.ps.size)) { pulling = true; everPulled = true; startDy = dy; downY = e.ps[k].y; return true }
        return false
    }
    private fun pullEvent(e: Ev) {
        val k = idxOf(e.ps, activeId).let { if (it < 0) 0 else it }
        when (e.act) {
            "MOVE" -> { val t = call("travel", e.ps[k].y - downY, trigger) as? Float ?: 0f; armed = call("armed", t, trigger) == true }
            "PDOWN" -> { pulling = false; armed = false; target = "dead" }
            "UP", "CANCEL" -> { pulling = false; refreshed = call("release", armed, e.act == "UP", 1) == enumOf("Release", "REFRESH"); armed = false; target = "done" }
        }
    }
    fun run(evs: List<Ev>) {
        for (e in evs) {
            when (target) {
                "none" -> if (e.act == "DOWN") {
                    activeId = e.ps[0].id; downY = e.ps[0].y; downX = e.ps[0].x // intercept(DOWN) records it
                    if (childTakesDown) target = "child"
                    else { claimAsked++; claimed = call("claimDown", enabled, refreshing) == true; target = if (claimed) "self" else "dead"; if (claimed) groupEvents++ }
                }
                "child" -> {
                    if (disallow) continue
                    if (!enabled || refreshing) continue // the intercept returns at once
                    when (e.act) {
                        "PDOWN", "PUP" -> rebase(e)
                        "MOVE" -> if (maybeStart(e)) { target = "self" } else if (childIsList) {
                            val k = idxOf(e.ps, activeId).let { if (it < 0) 0 else it }
                            if (Math.abs(e.ps[k].y - downY) > slop) { disallow = true; listScrolled = true }
                        }
                    }
                }
                "self" -> {
                    groupEvents++
                    if (pulling) pullEvent(e) else when (e.act) {
                        "PDOWN", "PUP" -> rebase(e)
                        "MOVE" -> maybeStart(e)
                        "UP", "CANCEL" -> target = "done"
                    }
                }
                else -> {}
            }
        }
    }
}
private fun downAt(y0: Float = 0f) = Ev("DOWN", listOf(P(0, y0)))
private fun ramp(n: Int, step: Float, y0: Float = 0f, dx: Float = 0f, up: Boolean = true): List<Ev> =
    listOf(downAt(y0)) + (1..n).map { Ev("MOVE", listOf(P(0, y0 + it * step, it * dx))) } + Ev(if (up) "UP" else "CANCEL", listOf(P(0, y0 + n * step, n * dx)))
/** Finger 0 down at 0, finger 1 down at [y1], finger 0 lifts, then finger 1 moves [moves] (absolute ys), then UP. */
private fun handOver(y1: Float, moves: List<Float>): List<Ev> =
    listOf(downAt(0f), Ev("PDOWN", listOf(P(0, 0f), P(1, y1)), 1), Ev("PUP", listOf(P(0, 0f), P(1, y1)), 0)) +
        moves.map { Ev("MOVE", listOf(P(1, it))) } + Ev("UP", listOf(P(1, moves.lastOrNull() ?: y1)))

fun main() {
    val src = File(System.getProperty("fix95.src") ?: error("-Dfix95.src"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ rules
    var g = "rules"
    check(g, "[new] PullRules object exists (ui/files/PullRules)", pr != null)
    check(g, "[new] starts: at top, down 30 > slop 24, straight → pull", starts(30f, 0f, 24, true, true, false, 1))
    check(g, "[new] starts: not at top → no pull (a list scroll)", !starts(30f, 0f, 24, false, true, false, 1) && pr != null)
    check(g, "[new] starts: up (dy < 0) → no pull", !starts(-30f, 0f, 24, true, true, false, 1) && pr != null)
    check(g, "[new] starts: within the slop (24) → no pull yet", !starts(24f, 0f, 24, true, true, false, 1) && pr != null)
    check(g, "[new] starts: sideways-ish (dy 30, dx 20: 30 ≤ 1.5×20) → no pull", !starts(30f, 20f, 24, true, true, false, 1) && pr != null)
    check(g, "[new] starts: sideways left (dx −20) counts the same as right", !starts(30f, -20f, 24, true, true, false, 1) && pr != null)
    check(g, "[new] starts: dy 31, dx 20 (31 > 30) → pull", starts(31f, 20f, 24, true, true, false, 1))
    check(g, "[new] starts: disabled (not OPEN) → no pull", !starts(60f, 0f, 24, true, false, false, 1) && pr != null)
    check(g, "[new] starts: already refreshing → no pull", !starts(60f, 0f, 24, true, true, true, 1) && pr != null)
    check(g, "[new] starts: two fingers → no pull", !starts(60f, 0f, 24, true, true, false, 2) && pr != null)
    check(g, "[new] travel: half the finger (100 → 50)", call("travel", 100f, 189f) == 50f)
    check(g, "[new] travel: never negative (−40 → 0)", call("travel", -40f, 189f) == 0f)
    check(g, "[new] travel: capped at 1.6 triggers (1000 → 302.4)", (call("travel", 1000f, 189f) as? Float)?.let { Math.abs(it - 302.4f) < 0.01f } == true)
    check(g, "[new] armed at exactly the trigger, not just below", call("armed", 189f, 189f) == true && call("armed", 188.9f, 189f) == false)
    check(g, "[new] armed never with a 0 trigger (layout not done)", call("armed", 0f, 0f) == false)
    val R = enumOf("Release", "REFRESH"); val S = enumOf("Release", "SETTLE")
    check(g, "[new] release: armed + UP → REFRESH", R != null && call("release", true, true, 1) == R)
    check(g, "[new] release: armed + CANCEL → SETTLE", S != null && call("release", true, false, 1) == S)
    check(g, "[new] release: not armed + UP → SETTLE", S != null && call("release", false, true, 1) == S)
    check(g, "[new] release: armed + UP with 2 pointers → SETTLE", S != null && call("release", true, true, 2) == S)
    val OK = enumOf("Load", "OK"); val ER = enumOf("Load", "ERROR"); val LD = enumOf("Load", "LOADING"); val ID = enumOf("Load", "IDLE")
    check(g, "[new] statePullable: open + OK (empty folder card) → yes", OK != null && call("statePullable", true, OK) == true)
    check(g, "[new] statePullable: open + ERROR (listing error card) → yes", ER != null && call("statePullable", true, ER) == true)
    check(g, "[new] statePullable: open + LOADING / IDLE (spinner card) → no", LD != null && call("statePullable", true, LD) == false && call("statePullable", true, ID) == false)
    check(g, "[new] statePullable: not open (ENDED / FAILED / LOST card) → no", OK != null && call("statePullable", false, OK) == false && call("statePullable", false, ER) == false)
    check(g, "[new] keepCard: pull refreshing + LOADING + empty → keep the card", LD != null && call("keepCard", true, LD, true) == true)
    check(g, "[new] keepCard: not from a pull / not loading / list not empty → rebuild", LD != null &&
        call("keepCard", false, LD, true) == false && call("keepCard", true, OK, true) == false && call("keepCard", true, LD, false) == false)
    check(g, "[new] endsAtOnce: no conn / no path / no client → the spinner stops", call("endsAtOnce", false, true, true) == true &&
        call("endsAtOnce", true, false, true) == true && call("endsAtOnce", true, true, false) == true && call("endsAtOnce", true, true, true) == false)

    // ------------------------------------------------------------------ sim (one gesture through the rules)
    g = "sim"
    val ramp = (1..30).map { it * 20f } // 20 … 600 px down (travel (600 − start) × 0.5 clears the 72 dp trigger at 2.625)
    Gesture({ true }).also { it.run(ramp) }.let { check(g, "[new] a straight pull at the top refreshes on release (started at move ${it.startedAt})", it.refreshed && it.startedAt == 1) }
    Gesture({ true }).also { it.run(ramp, up = false) }.let { check(g, "[new] the same pull cancelled → no refresh", pr != null && !it.refreshed && it.startedAt == 1) }
    Gesture({ true }).also { it.run((1..8).map { it * 20f }) }.let { check(g, "[new] a short pull (160 px finger = 70 travel < 189) → no refresh", pr != null && !it.refreshed && it.pulling) }
    Gesture({ false }).also { it.run(ramp) }.let { check(g, "[new] mid-list drag down = a list scroll, never a pull", pr != null && !it.refreshed && !it.pulling && it.listScrolled) }
    // the list reaches its top during the scroll: the ListView owns the gesture by then, so it stays a scroll
    Gesture({ k -> k >= 5 }).also { it.run(ramp) }.let { check(g, "[new] a scroll that reaches the top mid-gesture stays a scroll", pr != null && !it.refreshed && !it.pulling && it.listScrolled) }
    Gesture({ true }).also { it.run(ramp, xs = ramp.map { it }) }.let { check(g, "[new] a diagonal (dx = dy) drag → no pull", pr != null && !it.refreshed && !it.pulling) }
    Gesture({ true }).also { it.run(ramp.map { -it }) }.let { check(g, "[new] an upward drag at the top → no pull (list scroll)", pr != null && !it.pulling && it.listScrolled) }
    Gesture({ true }).also { it.run(ramp, secondFingerAt = 10) }.let { check(g, "[new] a second finger mid-pull settles (no refresh)", pr != null && !it.refreshed && !it.pulling) }
    Gesture({ true }, refreshing = true).also { it.run(ramp) }.let { check(g, "[new] while refreshing, a pull doesn't start (one listing at a time)", pr != null && !it.refreshed && !it.pulling) }
    Gesture({ true }, enabled = false).also { it.run(ramp) }.let { check(g, "[new] disabled (reconnecting) → no pull", pr != null && !it.refreshed && !it.pulling) }

    // ------------------------------------------------------------------ 1.2.32 C67-B2 rules (rev-vc79 MUST-1, SHOULD-1, NIT-1)
    g = "rules2"
    check(g, "[b2] claimDown: enabled + not refreshing → claim the DOWN nobody took", call("claimDown", true, false) == true)
    check(g, "[b2] claimDown: disabled or refreshing → no claim", call("claimDown", false, false) == false && call("claimDown", true, true) == false)
    check(g, "[b2] track: a POINTER_DOWN keeps the followed finger (re-based)", call("track", 0, -1, 2) == 0 && call("track", 1, -1, 3) == 1)
    check(g, "[b2] track: the followed finger lifts → the other one", call("track", 0, 0, 2) == 1 && call("track", 1, 1, 2) == 0)
    check(g, "[b2] track: another finger lifts → the followed one stays", call("track", 1, 0, 2) == 1)
    check(g, "[b2] track: unknown finger → the first one not lifting; none left → −1", call("track", -1, 0, 2) == 1 && call("track", -1, -1, 1) == 0 && call("track", 0, 0, 1) == -1)
    check(g, "[b2] keepCard(open): a card pull re-listing on an OPEN connection keeps the card", LD != null && call("keepCard", true, LD, true, true) == true)
    check(g, "[b2] keepCard(open): the connection left OPEN → rebuild (the lost / ended card shows)", LD != null && call("keepCard", true, LD, true, false) == false)
    check(g, "[b2] keepCard(open): the 3 old conditions still hold with open", LD != null && OK != null &&
        call("keepCard", false, LD, true, true) == false && call("keepCard", true, OK, true, true) == false && call("keepCard", true, LD, false, true) == false)
    check(g, "[b2] stopOnPhase: a spinner + a phase that isn't OPEN → stop it", call("stopOnPhase", true, false) == true)
    check(g, "[b2] stopOnPhase: OPEN, or nothing spinning → nothing to do", call("stopOnPhase", true, true) == false && call("stopOnPhase", false, false) == false)

    // ------------------------------------------------------------------ 1.2.32 C67-B2 dispatch (Android's touch dispatch, Disp)
    g = "dispatch"
    val longRamp = 30
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[b2] empty-folder card, swipe starting on the TITLE (no view takes DOWN): claimed, pull starts, refreshes", it.claimed && it.everPulled && it.refreshed) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f, y0 = 600f)) }.let {
        check(g, "[b2] pick mode (Copy/Move into an empty folder: the card has NO button): a pull from where the button would be refreshes", it.claimed && it.refreshed) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f, y0 = 300f)) }.let {
        check(g, "[b2] no-match / error card, swipe starting on the body text: refreshes", it.claimed && it.refreshed) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[b2] the card's pull starts on the first MOVE past the slop, like the intercept (start dy 40 ∈ (24, 44])", it.everPulled && it.startDy > 24f && it.startDy <= 44f, "startDy=${it.startDy}") }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f, dx = 20f)) }.let {
        check(g, "[b2] card, a diagonal drag: claimed (no other view wanted it) but no pull", it.claimed && !it.everPulled && !it.refreshed) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(8, 20f)) }.let {
        check(g, "[b2] card, a short pull (160 px finger): claimed, pull started, no refresh", it.claimed && it.everPulled && !it.refreshed) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(ramp(longRamp, 20f, up = false)) }.let {
        check(g, "[b2] card, the pull cancelled → no refresh", it.claimed && it.everPulled && !it.refreshed) }
    Disp(childTakesDown = false, childIsList = false, enabled = false).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[new] card disabled (not OPEN / finished listing): DOWN not claimed, so the gesture is dead (Android sends nothing more)", pr != null && !it.claimed && it.target == "dead" && it.groupEvents == 0 && !it.refreshed) }
    Disp(childTakesDown = false, childIsList = false, refreshing = true).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[new] card already refreshing: no claim, no second pull", pr != null && !it.claimed && !it.everPulled) }
    Disp(childTakesDown = true, childIsList = false).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[new] card, swipe starting on the Upload button (it takes DOWN): the intercept starts the pull; claimDown not asked", it.refreshed && it.claimAsked == 0) }
    Disp(childTakesDown = true, childIsList = true).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[new] list path unchanged: the ListView takes DOWN, the intercept pulls at the top; claimDown never asked", it.refreshed && it.claimAsked == 0) }
    Disp(childTakesDown = true, childIsList = true, atTop = false).also { it.run(ramp(longRamp, 20f)) }.let {
        check(g, "[new] list path unchanged: mid-list drag = a list scroll, no pull", pr != null && it.listScrolled && !it.everPulled && it.claimAsked == 0) }
    Disp(childTakesDown = true, childIsList = true).also {
        it.run(listOf(downAt()) + (1..10).map { k -> Ev("MOVE", listOf(P(0, k * 20f))) } + Ev("PDOWN", listOf(P(0, 200f), P(1, 600f)), 1) +
            (11..30).map { k -> Ev("MOVE", listOf(P(0, k * 20f), P(1, 600f))) } + Ev("PUP", listOf(P(0, 600f), P(1, 600f)), 1) +
            (31..40).map { k -> Ev("MOVE", listOf(P(0, k * 20f))) } + Ev("UP", listOf(P(0, 800f))))
    }.let { check(g, "[new] a second finger mid-pull settles; lifting it later doesn't bring a pull back", pr != null && it.everPulled && !it.refreshed && !it.pulling) }
    // NIT-1: the finger the pull follows
    Disp(childTakesDown = true, childIsList = false).also { it.run(handOver(500f, listOf(505f, 510f, 515f))) }.let {
        check(g, "[b2] NIT-1 (button path): first finger lifts, the second moves 15 px → no pull (build #1 read 515 − 0: a jump)", pr != null && !it.everPulled, "startDy=${it.startDy}") }
    Disp(childTakesDown = true, childIsList = false).also { it.run(handOver(500f, (1..30).map { 500f + it * 20f })) }.let {
        check(g, "[b2] NIT-1: the second finger's own pull then starts from its own point (start dy 40) and refreshes", it.refreshed && it.startDy > 24f && it.startDy <= 44f, "startDy=${it.startDy}") }
    Disp(childTakesDown = true, childIsList = false).also {
        it.run(listOf(downAt(0f), Ev("PDOWN", listOf(P(0, 0f), P(1, 300f)), 1), Ev("MOVE", listOf(P(0, 100f), P(1, 300f))),
            Ev("PUP", listOf(P(0, 100f), P(1, 300f)), 1), Ev("MOVE", listOf(P(0, 110f))), Ev("UP", listOf(P(0, 110f)))))
    }.let { check(g, "[b2] NIT-1: the other finger lifts → re-based on the followed one (10 px after → no pull; build #1: 110 px → pull)", pr != null && !it.everPulled) }
    Disp(childTakesDown = false, childIsList = false).also { it.run(handOver(500f, listOf(505f, 510f, 515f))) }.let {
        check(g, "[b2] NIT-1 (card path): the same hand-over on the card → claimed, no pull", it.claimed && !it.everPulled) }
    run {
        // SHOULD-1: a card pull re-listing, then the route drops (onConn LOST): the card is rebuilt and the spinner stops
        val keep = call("keepCard", true, LD, true, false); val stop = call("stopOnPhase", true, false)
        check(g, "[b2] SHOULD-1 sim: card pull in flight, connection → LOST: no keepCard (lost card shows) and the spinner stops", keep == false && stop == true)
    }

    // ------------------------------------------------------------------ shape
    g = "shape"
    val ui = rd("com/lulabs/consolu/ui/files/FilesUi.kt")
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    val prk = rd("com/lulabs/consolu/ui/files/PullRules.kt")
    check(g, "[keep] sources found (FilesUi, FilesActivity)", ui.isNotEmpty() && fa.isNotEmpty())
    val cls = ui.substring(ui.indexOf("class PullRefresh").coerceAtLeast(0))
    check(g, "[new] PullRefresh wraps any View (class PullRefresh(ctx: Context, val list: View))", ui.contains("class PullRefresh(ctx: Context, val list: View) : FrameLayout(ctx)"))
    check(g, "[new] PullRefresh's intercept asks PullRules.starts with the pointer count",
        fnBody(cls, "override fun onInterceptTouchEvent").contains("PullRules.starts(dy, dx, slop, atTop(), enabledPull, refreshing, e.pointerCount)") ||
        // 1.2.32 C67-B2: the same check moved into maybeStart (shared with the card path); the intercept calls it
        (fnBody(cls, "override fun onInterceptTouchEvent").contains("maybeStart(e)") &&
            fnBody(cls, "private fun maybeStart(").contains("PullRules.starts(dy, dx, slop, atTop(), enabledPull, refreshing, e.pointerCount)")))
    val te = fnBody(cls, "override fun onTouchEvent")
    check(g, "[new] onTouchEvent: travel/armed/release from PullRules", te.contains("PullRules.travel(") && te.contains("PullRules.armed(") && te.contains("PullRules.release("))
    check(g, "[new] onTouchEvent: ACTION_POINTER_DOWN settles the pull", te.contains("MotionEvent.ACTION_POINTER_DOWN -> { pulling = false; armed = false; settle() }"))
    check(g, "[new] atTop asks the deepest shown scrolling child (canScrollUp)", cls.contains("private fun atTop(): Boolean = !canScrollUp(list)") &&
        fnBody(cls, "private fun canScrollUp(").contains("v.canScrollVertically(-1)"))
    check(g, "[keep] the haptic tick on arming stays", te.contains("Haptics.tick(this)"))
    check(g, "[keep] Glance still wraps its ListView in a PullRefresh", rd("com/lulabs/consolu/ui/glance/GlanceActivity.kt").contains("pull = PullRefresh(this, list)"))
    check(g, "[new] FilesActivity wraps the state card: statePull = PullRefresh(this, stateBox)", fa.contains("statePull = PullRefresh(this, stateBox)"))
    check(g, "[new] the state-card pull re-lists the same folder (statePullPath = path; refresh())", fa.contains("statePull.onRefresh = { statePullPath = path; refresh() }"))
    val rc = fnBody(fa, "private fun renderContent()")
    check(g, "[new] renderContent: the card's pull follows the card and asks statePullable", rc.contains("statePull.visibility = stateBox.visibility") &&
        rc.contains("PullRules.statePullable(c?.phase == FilesHub.Phase.OPEN, pl)"))
    check(g, "[new] renderContent: keepCard for the same folder before the card is rebuilt",
        order(rc, "statePullPath == path && PullRules.keepCard(statePull.refreshing, pl, all.isEmpty()", "stateBox.removeAllViews()"))
    val rl = fnBody(fa, "internal fun reload(keepList: Boolean)")
    check(g, "[new] reload: no conn → pullDone (spinner never stuck)", rl.contains("val c = conn ?: run { pullDone(); return }"))
    check(g, "[new] reload: no folder → pullDone", rl.contains("if (path.isEmpty()) { pullDone(); return }"))
    check(g, "[new] reload: every pull.setRefreshing(false) became pullDone() (2 + 2 early)", !rl.contains("pull.setRefreshing(false)") && Regex("pullDone\\(\\)").findAll(rl).count() == 4)
    check(g, "[new] pullDone stops both pulls", fnBody(fa, "private fun pullDone()").let { it.contains("pull.setRefreshing(false)") && it.contains("statePull.setRefreshing(false)") })
    check(g, "[keep] the list pull still refreshes (pull.onRefresh = { refresh() }) and is on only when OPEN",
        fa.contains("pull.onRefresh = { refresh() }") && rc.contains("pull.enabledPull = c?.phase == FilesHub.Phase.OPEN"))
    check(g, "[keep] ⋮ Refresh and the F5 / chord refresh stay", fa.contains("getString(R.string.fl_refresh)) { refresh() }") && fa.contains("ChordSets.FILES_REFRESH, ChordSets.FILES_REFRESH_F5 -> refresh()"))
    check(g, "[new] PullRules has no android.* import", prk.isNotEmpty() && !prk.contains("import android."))

    // 1.2.32 C67-B2 shape (rev-vc79 MUST-1, SHOULD-1, NIT-1)
    val mst = fnBody(cls, "private fun maybeStart(")
    val ic = fnBody(cls, "override fun onInterceptTouchEvent")
    check(g, "[b2] onTouchEvent claims a DOWN nobody took: PullRules.claimDown(enabledPull, refreshing) → return true (MUST-1)",
        order(te, "if (!pulling) {", "MotionEvent.ACTION_DOWN ->", "PullRules.claimDown(enabledPull, refreshing)", "return true }"))
    check(g, "[b2] the card path's MOVE starts the pull through the same maybeStart (PullRules.starts) as the intercept",
        te.contains("maybeStart(e)") && ic.contains("maybeStart(e)") && Regex("PullRules\\.starts\\(").findAll(cls).count() == 1 &&
            mst.contains("PullRules.starts(dy, dx, slop, atTop(), enabledPull, refreshing, e.pointerCount)"))
    check(g, "[b2] NIT-1: the intercept re-bases on POINTER_DOWN / POINTER_UP (track) and follows activeId (findPointerIndex)",
        ic.contains("MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> track(e)") && fnBody(cls, "private fun track(").contains("PullRules.track(e.findPointerIndex(activeId)") &&
            mst.contains("e.findPointerIndex(activeId)"))
    check(g, "[b2] NIT-1: the pull's MOVE reads the followed finger (e.getY(k)), not pointer 0", te.contains("PullRules.travel(e.getY(k) - downY, trigger)") && !te.contains("PullRules.travel(e.y - downY"))
    check(g, "[b2] SHOULD-1: renderContent's keepCard also needs an OPEN connection and a live session",
        rc.contains("PullRules.keepCard(statePull.refreshing, pl, all.isEmpty(), c?.phase == FilesHub.Phase.OPEN && !dead)"))
    check(g, "[b2] SHOULD-1: onConn stops both spinners when the phase isn't OPEN (stopOnPhase → pullDone), before renderContent",
        order(fnBody(fa, "override fun onConn("), "PullRules.stopOnPhase(pull.refreshing || statePull.refreshing, c.phase == FilesHub.Phase.OPEN)) pullDone()", "renderContent()"))
    check(g, "[keep] the state card is not made clickable (TalkBack would announce an action that isn't there)",
        !fa.contains("stateBox.isClickable = true") && !fa.contains("stateBox.setClickable(true)"))

    // ------------------------------------------------------------------ hygiene
    g = "hygiene"
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    check(g, "[keep] no personal names in FilesActivity.kt / FilesUi.kt", fa.isNotEmpty() && ui.isNotEmpty() && leaks.none { fa.contains(it) || ui.contains(it) })
    check(g, "[new] no personal names in PullRules.kt", prk.isNotEmpty() && leaks.none { prk.contains(it) })

    println("== fix95 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix95 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX95 RULES+SIM+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
