// Lu Labs — Consolu 1.2.29 vc76, lane C64-B: fix92 `rules` + `shape`.
//   handle : the test phone 1.2.28 "editor ignored ← Back" (09:14–09:16 UTC Nov 25). A ⋮ sheet stayed open (the harness's
//            "Go to line" row tap missed: g10 n4 "no dialog field"); the editor ⋮ (13 rows) is taller than Sheet's cap, so
//            the panel top sits 24 dp under the status bar and its 22 dp drag handle covers the app bar's ←. A tap there
//            went to the handle, which took it and did nothing. 1.2.29: a no-drag tap on the handle closes the sheet
//            (cancelable, not the 2nd tap of the opening double tap), and its TalkBack click closes it too.
//   logs   : EditorActivity says why ← / Back did nothing ("app-bar back ignored because an overlay is up: …").
// Every 1.2.29 API is reached by REFLECTION, so the CONTROL (vc75 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.29 behaviour: the vc75 CONTROL must fail it) or [keep] (unchanged: both pass).
// C64-B2 (rev-vc76 SHOULD-2): [b2] rows = only a real tap closes (SheetHandle.isTap); the 4f98601e CONTROL
// (an older source tree) must fail exactly them; the vc75 CONTROL fails [new] and [b2].
// Geometry: test phone 1080×2340 px, density 2.8125 (48 dp icon = 135 px in the dumps; 56 dp row = 158 px; 22 dp handle = 62 px),
// status bar 100 px, nav bar 135 px, app-bar ← at y 111–246 (centre 178) — from the QA captures.
package com.lulabs.consolu.fix92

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

private fun obj(cls: String): Pair<Class<*>, Any?>? = try {
    val c = Class.forName(cls); c to (try { c.getField("INSTANCE").get(null) } catch (_: Throwable) { null })
} catch (_: Throwable) { null }

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}

private val sh = obj("com.lulabs.consolu.ui.kit.SheetHandle")

// test phone numbers (px)
private const val H = 2340
private const val STATUS = 100
private const val NAV = 135
private const val DP24 = 68   // Ui.dp: (24 × 2.8125 + 0.5).toInt()
private const val DP10 = 28
private const val HANDLE = 62 // 22 dp
private const val ROW = 158   // 56 dp
private const val BACK_TOP = 111
private const val BACK_BOTTOM = 246
private const val BACK_CY = 178

fun main() {
    val src = File(System.getProperty("fix92.src") ?: error("-Dfix92.src"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ handle: the geometry model + the tap rule
    var g = "handle"
    val cap = call(sh, "capPx", H, STATUS, DP24) as? Int
    check(g, "[new] capPx(1080×2340 phone) = 2340 − 100 − 68 = 2172 (Sheet.onMeasure's cap)", cap == 2172, "got $cap")
    // the editor ⋮ in the stuck tree: 13 rows (Go to line … Copy path), no header/footer; panel padding = nav + 10 dp
    val natural13 = HANDLE + 13 * ROW + NAV + DP10 + 1
    val top13 = call(sh, "panelTopPx", H, STATUS, DP24, natural13) as? Int
    check(g, "[new] editor ⋮ (13 rows, $natural13 px) is capped: panel top = 168 px", top13 == 168, "got $top13")
    check(g, "[new] …so the drag handle (168–230 px) covers the app bar's ← centre (y 178)",
        top13 != null && call(sh, "onHandle", BACK_CY, top13, HANDLE) == true)
    check(g, "[new] …and every y of the ← from 168 to 229 lands on the handle, above it (111–167) on the scrim",
        top13 != null && (BACK_TOP until BACK_BOTTOM).all { y -> (call(sh, "onHandle", y, top13, HANDLE) == true) == (y in 168..229) })
    // a short sheet (the Files folder ⋮ of row6i-menu.json: panel top 500) leaves the ← on the scrim (a scrim tap closes)
    val top8 = call(sh, "panelTopPx", H, STATUS, DP24, H - 500) as? Int
    check(g, "[new] a short sheet (top 500 px) leaves the ← on the scrim", top8 == 500 && call(sh, "onHandle", BACK_CY, 500, HANDLE) == false)
    check(g, "[new] tapCloses: no drag, cancelable, 1 s after show → closes", call(sh, "tapCloses", false, true, 1000L, 300L) == true)
    check(g, "[new] tapCloses: a drag → never (the drag rule decides)", call(sh, "tapCloses", true, true, 1000L, 300L) == false)
    check(g, "[new] tapCloses: not cancelable → never", call(sh, "tapCloses", false, false, 1000L, 300L) == false)
    check(g, "[new] tapCloses: 2nd tap of the opening double tap (age < double-tap timeout) → no", call(sh, "tapCloses", false, true, 120L, 300L) == false)
    check(g, "[new] tapCloses: exactly at the timeout → closes (same edge as the scrim's age >= timeout)", call(sh, "tapCloses", false, true, 300L, 300L) == true)
    // 1.2.29 C64-B2 (rev-vc76 SHOULD-2): only a real TAP counts. [b2] rows: the 4f98601e CONTROL (C64-B tree) must fail
    // them. test phone: touch slop 8 dp ≈ 22 px (scaledTouchSlop), long-press timeout 400 ms (Android 14 default).
    val SL = 22f; val LP = 400L
    check(g, "[b2] isTap: a still tap (0/0 px, 90 ms) → tap", call(sh, "isTap", 0f, 0f, SL, 90L, LP) == true)
    check(g, "[b2] isTap: a jittery tap (|dx| 15, |dy| 21 px ≤ slop, 150 ms) → tap", call(sh, "isTap", 15f, 21f, SL, 150L, LP) == true)
    check(g, "[b2] isTap: exactly the slop both ways (22/22) → tap (≤, as the drag rule's dy > slop)", call(sh, "isTap", 22f, 22f, SL, 150L, LP) == true)
    check(g, "[b2] isTap: swipe UP 300 px (scrolling a capped sheet's rows; dragging stays false) → no tap", call(sh, "isTap", 4f, 300f, SL, 220L, LP) == false)
    check(g, "[b2] isTap: a short swipe up 23 px (just past the slop) → no tap", call(sh, "isTap", 0f, 23f, SL, 120L, LP) == false)
    check(g, "[b2] isTap: swipe SIDEWAYS 200 px → no tap", call(sh, "isTap", 200f, 6f, SL, 200L, LP) == false)
    check(g, "[b2] isTap: sideways just past the slop (23 px) → no tap", call(sh, "isTap", 23f, 0f, SL, 120L, LP) == false)
    check(g, "[b2] isTap: LONG press, still (0/0 px, 650 ms) → no tap", call(sh, "isTap", 0f, 0f, SL, 650L, LP) == false)
    check(g, "[b2] isTap: exactly the long-press timeout (400 ms) → no tap (the long press has fired by then)", call(sh, "isTap", 0f, 0f, SL, 400L, LP) == false)
    check(g, "[b2] isTap: 399 ms → still a tap", call(sh, "isTap", 0f, 0f, SL, 399L, LP) == true)
    check(g, "[b2] isTap: a downward drag 300 px → no tap (the drag rule decides by distance / speed)", call(sh, "isTap", 3f, 300f, SL, 250L, LP) == false)
    // the whole ACTION_UP decision as installDrag makes it: tap && tapCloses(...)
    fun upCloses(dx: Float, dy: Float, dur: Long, dragging: Boolean, cancelable: Boolean, age: Long): Boolean? {
        val t = call(sh, "isTap", dx, dy, SL, dur, LP) as? Boolean ?: return null
        val c = call(sh, "tapCloses", dragging, cancelable, age, 300L) as? Boolean ?: return null
        return t && c
    }
    check(g, "[b2] UP: tap, cancelable, 1 s after show → closes", upCloses(0f, 0f, 90L, false, true, 1000L) == true)
    check(g, "[b2] UP: swipe up 300 px on a cancelable sheet (dragging false) → stays open", upCloses(4f, 300f, 220L, false, true, 1000L) == false)
    check(g, "[b2] UP: sideways 200 px → stays open", upCloses(200f, 6f, 200L, false, true, 1000L) == false)
    check(g, "[b2] UP: long press 650 ms → stays open", upCloses(0f, 0f, 650L, false, true, 1000L) == false)
    check(g, "[b2] UP: a tap on a not-cancelable sheet → stays open", upCloses(0f, 0f, 90L, false, false, 1000L) == false)
    check(g, "[b2] UP: a tap 120 ms after show (2nd tap of the opening double tap) → stays open", upCloses(0f, 0f, 90L, false, true, 120L) == false)
    // pure: no android import in SheetHandle
    val shk = rd("com/lulabs/consolu/ui/kit/SheetHandle.kt")
    check(g, "[new] SheetHandle.kt exists and imports no android.*", shk.isNotEmpty() && !shk.contains("import android."))

    // ------------------------------------------------------------------ shape: Stage wires it, and the old rules stay
    g = "shape"
    val st = rd("com/lulabs/consolu/ui/kit/Stage.kt")
    val drag = fnBody(st, "private fun installDrag(handleBox: View)")
    check(g, "[new] installDrag: ACTION_UP with SheetHandle.tapCloses(dragging, cancelable, age, double-tap) → userClose()",
        drag.contains("SheetHandle.tapCloses(dragging, cancelable,") &&
            drag.contains("SystemClock.uptimeMillis() - openedAt, ViewConfiguration.getDoubleTapTimeout().toLong())) userClose()"))
    // 1.2.29 C64-B2: the row above was retargeted (it pinned `ACTION_UP && SheetHandle.tapCloses(` — isTap now stands between)
    check(g, "[b2] installDrag: ACTION_UP && SheetHandle.isTap(maxDx, maxDy, slop, up − down, long-press timeout) && tapCloses",
        drag.contains("else if (e.actionMasked == MotionEvent.ACTION_UP && SheetHandle.isTap(maxDx, maxDy, slop.toFloat(),") &&
            drag.contains("e.eventTime - e.downTime, ViewConfiguration.getLongPressTimeout().toLong()) && SheetHandle.tapCloses(dragging, cancelable,"))
    check(g, "[b2] installDrag: DOWN records x and y and resets the max |dx| / |dy|",
        drag.contains("MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; maxDx = 0f; maxDy = 0f; dragging = false;"))
    check(g, "[b2] installDrag: MOVE and UP both track the max |dx| / |dy| (abs both ways, not only downward)",
        drag.split("maxDx = Math.max(maxDx, Math.abs(e.rawX - downX)); maxDy = Math.max(maxDy, Math.abs(").size == 3)
    check(g, "[keep] installDrag: a drag still starts only on a downward move past the slop",
        drag.contains("if (!dragging && dy > slop) dragging = true"))
    check(g, "[new] installDrag: the handle's click (TalkBack double tap) closes a cancelable sheet",
        drag.contains("handleBox.setOnClickListener { if (cancelable) userClose() }"))
    check(g, "[new] installDrag: the handle is no keyboard stop (clickable ⇒ focusable since API 26)", drag.contains("handleBox.isFocusable = false"))
    check(g, "[new] the tap rule comes AFTER the drag rule (a real drag still decides by distance / speed)",
        drag.indexOf("if (dragging && cancelable && (panel.translationY > panel.height * 0.28f") in 0 until drag.indexOf("SheetHandle.tapCloses("))
    check(g, "[keep] drag-to-close rule unchanged (28 % of the panel or 900 dp/s)",
        drag.contains("if (dragging && cancelable && (panel.translationY > panel.height * 0.28f || vy > dp(ctx, 900))) userClose()"))
    check(g, "[keep] scrim tap: cancelable and not the opening double tap's 2nd tap",
        st.contains("if (cancelable && (openedAt == 0L || age >= android.view.ViewConfiguration.getDoubleTapTimeout())) userClose()"))
    check(g, "[keep] Sheet.onMeasure cap = (h - top) - dp(ctx, 24) (what SheetHandle.capPx mirrors)", st.contains("val cap = (h - top) - dp(ctx, 24)"))
    check(g, "[new] SheetHandle.capPx mirrors it", shk.contains("(stageH - topInset) - dp24"))
    check(g, "[keep] the handle is 22 dp and says \"Drag down to close\" (cl_sheet_drag_handle)",
        st.contains("panel.addView(handleBox, lp(MATCH, dp(ctx, 22)))") && st.contains("contentDescription = ctx.getString(R.string.cl_sheet_drag_handle)"))

    // ------------------------------------------------------------------ logs: why Back / ← did nothing
    g = "logs"
    val ed = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    val step = fnBody(ed, "private fun onBackStep()")
    check(g, "[new] onBackStep: an overlay up → logs \"app-bar back ignored because an overlay is up: <overlayNote>\" then returns",
        step.contains("if (stage.hasOverlay()) { Log.i(SealedWebView.LOG_TAG, \"app-bar back ignored because an overlay is up: \${stage.overlayNote()}\"); return }"))
    check(g, "[new] onSystemBack NONE: no showing overlay to escape → logs \"back ignored because overlays are closing\"",
        ed.contains("EditorBack.Step.NONE -> stage.topShowing()?.escape()\n                ?: Log.i(SealedWebView.LOG_TAG, \"back ignored because overlays are closing: \${stage.overlayNote()}\")"))
    check(g, "[keep] NONE still escapes the top showing overlay (fix42/fix43 pin)", ed.contains("EditorBack.Step.NONE -> stage.topShowing()?.escape()"))
    val note = fnBody(st, "fun overlayNote(): String")
    check(g, "[new] Stage.overlayNote: class names, showing flags and ages only (no text, no paths)",
        note.contains("it.javaClass.simpleName") && note.contains("showing=\${it.isShowing}") && !note.contains("text") && !note.contains("contentDescription"))
    check(g, "[keep] hasOverlay still counts every overlay (closing ones too)", st.contains("fun hasOverlay(): Boolean = overlays.isNotEmpty()"))

    // ------------------------------------------------------------------ hygiene
    g = "hygiene"
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    check(g, "[keep] no personal names in Stage.kt / EditorActivity.kt", listOf(st, ed).all { p -> p.isNotEmpty() && leaks.none { p.contains(it) } })
    check(g, "[new] no personal names in SheetHandle.kt", shk.isNotEmpty() && leaks.none { shk.contains(it) })

    println("== fix92 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix92 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX92 RULES+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
