// Lu Labs — Consolu 1.2.28 vc75, lane C63-B: fix91 `rules` + `shape`.
//   close : rev-vc74b NIT-1b — a configuration recreate inside the ≤1.5 s CloseWait hands the close on (CloseWait.carry /
//           resume; EditorActivity: Retained.closing + savedInstanceState SI_CLOSING; the new instance calls
//           closeForLastSession) — the draft path stays (draftable keeps closingWithLastSession, forced mirror reads)
//   title : scope 4 — BarTitleFit floor 14/17 (was 15/17), FIT_MARGIN unchanged; widths by tools/fix91_barfit.py
//   trim  : rev-vc74b SHOULD-1R + the multi-line backtick item (page side: tools/trim_js_test.mjs; here only that the
//           bundle source has it and the earlier source pins still hold)
// Every 1.2.28 API is reached by REFLECTION, so the CONTROL (vc74 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.28 behaviour: the vc74 CONTROL must fail it) or [keep] (unchanged: both pass).
package com.lulabs.consolu.fix91

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private val tags = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    val tag = if (name.startsWith("[keep]")) "keep" else "new"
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
private fun const(o: Pair<Class<*>, Any?>?, n: String): Any? = try { o?.first?.getField(n)?.get(null) } catch (_: Throwable) { null }

private val fit = obj("com.lulabs.consolu.ui.workspace.BarTitleFit")
/** CloseWait.Companion (carry / resume live there). */
private val cwc: Pair<Class<*>, Any?>? = try {
    val c = Class.forName("com.lulabs.consolu.ui.edit.CloseWait")
    val comp = c.getField("Companion").get(null); comp.javaClass to comp
} catch (_: Throwable) { null }

private class CW(val o: Any, val fired: IntArray) { fun run(m: String) { o.javaClass.getMethod(m).invoke(o) } }
private fun closeWait(pending: Int): CW? = try {
    val c = Class.forName("com.lulabs.consolu.ui.edit.CloseWait")
    val fired = IntArray(1)
    val f: () -> Unit = { fired[0]++ }
    CW(c.getConstructor(Int::class.javaPrimitiveType, kotlin.jvm.functions.Function0::class.java).newInstance(pending, f), fired)
} catch (_: Throwable) { null }

fun main() {
    val src = File(System.getProperty("fix91.src") ?: error("-Dfix91.src"))
    val tools = File(System.getProperty("fix91.tools") ?: error("-Dfix91.tools"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ close: NIT-1b rules
    var g = "close"
    check(g, "[new] CloseWait.carry: closing and the wait not fired → carry the close", call(cwc, "carry", true, false) == true)
    check(g, "[new] CloseWait.carry: already fired (finish() ran) → nothing to carry", call(cwc, "carry", true, true) == false)
    check(g, "[new] CloseWait.carry: not closing → nothing to carry (a plain rotation stays open)", call(cwc, "carry", false, false) == false && call(cwc, "carry", false, true) == false)
    check(g, "[new] CloseWait.resume: Retained says so (same-process recreate)", call(cwc, "resume", true, false) == true)
    check(g, "[new] CloseWait.resume: savedInstanceState says so (process recreate)", call(cwc, "resume", false, true) == true)
    check(g, "[new] CloseWait.resume: both / neither", call(cwc, "resume", true, true) == true && call(cwc, "resume", false, false) == false)
    // the wait itself (unchanged): fires once
    val w0 = closeWait(0); w0?.run("start")
    check(g, "[keep] CloseWait(0).start fires at once", w0 != null && w0.fired[0] == 1)
    val w2 = closeWait(2); w2?.run("start"); w2?.run("one"); val mid = w2?.fired?.get(0); w2?.run("one"); w2?.run("timeout"); w2?.run("one")
    check(g, "[keep] CloseWait(2): fires after both answers, once (timeout/late answers ignored)", w2 != null && mid == 0 && w2.fired[0] == 1)
    val w1 = closeWait(1); w1?.run("start"); w1?.run("timeout"); w1?.run("one")
    check(g, "[keep] CloseWait(1): the fallback fires once without the page", w1 != null && w1.fired[0] == 1)
    check(g, "[keep] CloseWait.FALLBACK_MS = 1500", (try { Class.forName("com.lulabs.consolu.ui.edit.CloseWait").getField("FALLBACK_MS").get(null) } catch (_: Throwable) { null }) == 1500L)
    // a simulated recreate inside the wait: the old instance's state → carry → the new instance resumes (pure model)
    val sim = run {
        val old = closeWait(1) ?: return@run false // closeForLastSession started, one dirty tab still reading
        old.run("start")
        val carried = call(cwc, "carry", true, old.fired[0] > 0) == true // onDestroy (!isFinishing) branch
        val resumed = call(cwc, "resume", carried, carried) == true       // onCreate of the next instance
        val nu = closeWait(1) ?: return@run false; nu.run("start"); nu.run("one") // its own closeForLastSession
        carried && resumed && nu.fired[0] == 1
    }
    check(g, "[new] recreate inside the wait: carried, resumed, the new instance's close fires once", sim)
    val simDone = run { val o = closeWait(0) ?: return@run false; o.run("start"); call(cwc, "carry", true, o.fired[0] > 0) == false }
    check(g, "[new] recreate after the close fired: nothing carried (no second close)", simDone)

    // ------------------------------------------------------------------ close: EditorActivity shape
    g = "close-shape"
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "[keep] EditorActivity.kt read", ea.length > 100000)
    check(g, "[new] Retained carries `closing`", Regex("""private class Retained\([^)]*val closing: Boolean""").containsMatchIn(ea))
    val od = fnBody(ea, "override fun onDestroy()")
    check(g, "[new] onDestroy's recreate branch stores CloseWait.carry(closingWithLastSession, lastCloseWait?.fired == true) in Retained",
        od.contains("RETAINED[token] = Retained(") && od.contains("CloseWait.carry(closingWithLastSession, lastCloseWait?.fired == true)"))
    val osi = fnBody(ea, "override fun onSaveInstanceState(outState: Bundle)")
    check(g, "[new] onSaveInstanceState puts SI_CLOSING from CloseWait.carry", osi.contains("outState.putBoolean(SI_CLOSING, CloseWait.carry(closingWithLastSession, lastCloseWait?.fired == true))"))
    check(g, "[new] SI_CLOSING key defined", ea.contains("private const val SI_CLOSING = \"ed_closing_last\""))
    val oc = fnBody(ea, "override fun onCreate(savedInstanceState: Bundle?)")
    check(g, "[new] onCreate resumes via CloseWait.resume(r?.closing, SI_CLOSING) and posts closeForLastSession()",
        oc.contains("CloseWait.resume(r?.closing == true, savedInstanceState?.getBoolean(SI_CLOSING) == true)") &&
            oc.contains("main.post { if (!isFinishing && !isDestroyed) closeForLastSession() }"))
    check(g, "[new] the resume runs after bindChords() (screen + bridge up)", oc.indexOf("bindChords()") in 0 until oc.indexOf("CloseWait.resume("))
    val cl = fnBody(ea, "internal fun closeForLastSession()")
    check(g, "[keep] closeForLastSession: once per instance, tab set kept, dirty tabs read with force = true, CloseWait finish()",
        cl.contains("if (closingWithLastSession) return") && cl.contains("rememberTabsForNav()") && cl.contains("refreshMirror(force = true) { wait.one() }") && cl.contains("finish()"))
    check(g, "[keep] draftable() still writes drafts while closing with the last session", ea.contains("(!isFinishing || closingWithLastSession)"))
    check(g, "[keep] the last-close fallback is still LAST_CLOSE_WAIT_MS = CloseWait.FALLBACK_MS", ea.contains("internal const val LAST_CLOSE_WAIT_MS = CloseWait.FALLBACK_MS") && cl.contains("main.postDelayed(lastCloseTimeout, LAST_CLOSE_WAIT_MS)"))

    // ------------------------------------------------------------------ title
    g = "title"
    check(g, "[new] BarTitleFit.MIN_SCALE = 14/17", (const(fit, "MIN_SCALE") as? Float)?.let { kotlin.math.abs(it - 14f / 17f) < 1e-6f } == true)
    check(g, "[new] scale: much too wide → floor 14/17", (call(fit, "scale", 200f, 100f) as? Float)?.let { kotlin.math.abs(it - 14f / 17f) < 1e-6f } == true)
    check(g, "[new] scale: 15/17 > room/width×0.98 > 14/17 now shrinks to room/width×0.98 (vc74 stopped at 15/17)",
        (call(fit, "scale", 100f, 88f) as? Float)?.let { kotlin.math.abs(it - 0.88f * 0.98f) < 1e-6f } == true)
    check(g, "[keep] the floor stays above the 12.5 sp sub-line (MIN_SCALE × 17 > 12.5)", (const(fit, "MIN_SCALE") as? Float)?.let { it * 17f > 12.5f } == true)
    check(g, "[keep] FIT_MARGIN = 0.98", (const(fit, "FIT_MARGIN") as? Float)?.let { kotlin.math.abs(it - 0.98f) < 1e-6f } == true)
    check(g, "[keep] scale: fits → 1; no room yet → 1", call(fit, "scale", 100f, 120f) == 1f && call(fit, "scale", 100f, 0f) == 1f)
    check(g, "[keep] cut: only when still wider than the room", call(fit, "cut", 101f, 100f) == true && call(fit, "cut", 100f, 100f) == false)
    check(g, "[new] tools/fix91_barfit.py exists (vc74 vs vc75 characters, G1 + G2)", File(tools, "fix91_barfit.py").isFile)
    val wsa = rd("com/lulabs/consolu/ui/workspace/WorkspaceActivity.kt")
    check(g, "[keep] fitTitle still shrinks by BarTitleFit.scale then cuts in the MIDDLE",
        fnBody(wsa, "private fun fitTitle(name: String)").let { it.contains("BarTitleFit.scale(") && it.contains("TextUtils.TruncateAt.MIDDLE") })

    // ------------------------------------------------------------------ trim (source presence; page side in trim_js_test.mjs)
    g = "trim"
    val tj = File(System.getProperty("fix91.trim") ?: error("-Dfix91.trim")).let { if (it.isFile) it.readText() else "" }
    // 1.2.30 C65-B: retargeted (row intent unchanged): heredocsOf now reads the word with hdWord() and pushes
    // `{ dash: w.dash, word: w.word, at: i, … }`; either form records where the << stands
    check(g, "[new] heredocsOf records where the << stands (at)", tj.contains("out.push({ dash, word, at: i })") || tj.contains("word: w.word, at: i, q: w.q"))
    check(g, "[new] openAt(code) (quote + backtick spans per line) and the SHOULD-1R tick rule", tj.contains("function openAt(code)") && tj.contains("h.tick = true") && tj.contains("rev-vc74b SHOULD-1R"))
    // 1.2.28 C63-B2 (rev-vc75 SHOULD-1): codeOf ends a comment inside a backtick at the backtick that closes it on the line
    check(g, "[new] codeOf: a comment inside a closing backtick ends at that backtick (rev-vc75 SHOULD-1)",
        tj.contains("const bqEnd = (u, i) =>") && tj.contains("rev-vc75 SHOULD-1") && tj.contains("t = t.slice(0, i) + \" \".repeat(k - i) + t.slice(k); i = k - 1; continue;"))
    check(g, "[keep] rev-vc74 SHOULD-1 pins (closeOf / openAfter)", tj.contains("function closeOf(t, open)") && tj.contains("function openAfter(code)") && tj.contains("rev-vc74 SHOULD-1"))
    check(g, "[keep] fix88 pins (stripArith(codeOf(…)), heredocsOf(code))", tj.contains("const code = stripArith(codeOf(s, lang === \"dockerfile\"));") && tj.contains("const hs = heredocsOf(code);"))
    check(g, "[keep] the frozen vc72 copy is still there", tj.contains("const V72_YAML_BLOCK = ") && tj.contains("const v72IndentOf = "))

    // ------------------------------------------------------------------ hygiene
    g = "hygiene"
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    val pure = listOf("ui/edit/CloseWait.kt", "ui/workspace/BarTitleFit.kt").map { rd("com/lulabs/consolu/$it") }
    check(g, "[keep] CloseWait.kt / BarTitleFit.kt exist and import no android.*", pure.all { it.isNotEmpty() && !it.contains("import android.") })
    check(g, "[keep] no personal names in the changed pure files", pure.none { p -> leaks.any { p.contains(it) } })

    println("== fix91 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix91 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX91 RULES+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
