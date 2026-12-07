// Lu Labs — Consolu 1.2.15, lane fix71 (C48-B): JVM tests for rev-vc61 NIT-3 / NIT-4 / NIT-7.
// Pure: ui/common/TwinCache.kt (no android.*; tools/fix71_test.sh gates that); plus the code shapes of Fmt.kt read by path
// (-Dfix71.src=app/src/main/java) and the strings (-Dfix71.res).
// Groups:
//   cache  — TwinCache: made values cached per tag, a null / throwing factory remembered (negative cache, NIT-4), ≤ cap
//            each, cleared when full, tags independent. Runs the real class (both runs compile the NEW TwinCache.kt).
//   shape  — Fmt.kt: ONE twin mechanism (NIT-3: one createConfigurationContext, textContext and pluralRes both through
//            langTwin, no per-call Activity-configuration copy), no `applicationContext ?: ctx` fallback (NIT-4), the
//            decision in both is AppLocaleRule.pluralNeedsWrap, relative() still uses textContext (fix69 behaviour kept).
//   nit7   — the Diagnostics header plural carries the "always called with DropLog.CAPACITY" note.
// Control: FIX71_SRC/FIX71_RES = the vc61 copy (an older source tree) → shape + nit7 fail (what this pins);
// cache passes on both by design (the class is new; the control can only show the old shape had no negative cache).
package com.lulabs.consolu.fix71

import com.lulabs.consolu.ui.common.TwinCache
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

private fun code(t: String): String {
    val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(t, "")
    return noBlocks.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }
}

private fun cacheCases() {
    group = "cache"
    run {
        val c = TwinCache<String>(4); var made = 0
        val a = c.get("en-US") { made++; "twin-en" }
        val b = c.get("en-US") { made++; "other" }
        eq("same tag → the first made value", b, a)
        eq("same tag → factory called once", made, 1)
        eq("sizes after one made", c.sizes(), 1 to 0)
    }
    run {
        val c = TwinCache<String>(4); var calls = 0
        repeat(5) { eq("failing factory → null (call ${it + 1})", c.get("zh-TW") { calls++; null }, null) }
        eq("NIT-4: a null factory is called once for 5 gets (negative cache)", calls, 1)
        eq("sizes: 0 made, 1 failed", c.sizes(), 0 to 1)
    }
    run {
        val c = TwinCache<String>(4); var calls = 0
        repeat(3) { eq("throwing factory → null (call ${it + 1})", c.get("ja-JP") { calls++; throw IllegalStateException("x") }, null) }
        eq("NIT-4: a throwing factory (RuntimeException) is called once for 3 gets", calls, 1)
    }
    run {
        val c = TwinCache<String>(4)
        c.get("a") { null }
        eq("a failed tag doesn't block another tag", c.get("b") { "B" }, "B")
        eq("…and the failed one stays failed", c.get("a") { "A" }, null)
    }
    run {
        val c = TwinCache<String>(4); var made = 0
        for (t in listOf("t1", "t2", "t3", "t4")) c.get(t) { made++; t }
        eq("4 tags held", c.sizes().first, 4)
        c.get("t5") { made++; "t5" }
        eq("5th tag: full cache cleared first, then holds the new one", c.sizes().first, 1)
        c.get("t1") { made++; "t1b" }
        eq("t1 rebuilt after the clear", made, 6)
    }
    run {
        val c = TwinCache<String>(2)
        for (t in listOf("f1", "f2", "f3")) c.get(t) { null }
        eq("failed tags bounded too (cap 2 → cleared at the 3rd)", c.sizes().second, 1)
    }
    run {
        // many threads, one tag: the factory runs once (one lock)
        val c = TwinCache<String>(4); val made = java.util.concurrent.atomic.AtomicInteger()
        val ts = (1..8).map { Thread { repeat(200) { c.get("en-US") { made.incrementAndGet(); Thread.sleep(1); "x" } } } }
        ts.forEach { it.start() }; ts.forEach { it.join() }
        eq("8 threads × 200 gets → factory once", made.get(), 1)
    }
}

private fun shapeCases(src: File) {
    group = "shape"
    val fmt = code(read(src, "ui/common/Fmt.kt"))
    check("Fmt.kt read", fmt.isNotEmpty())
    eq("NIT-3: one createConfigurationContext in Fmt.kt (one twin mechanism)", Regex("createConfigurationContext\\(").findAll(fmt).count(), 1)
    check("NIT-4: no `applicationContext ?: ctx` fallback", !fmt.contains("applicationContext ?: ctx"))
    val lt = fnBody(fmt, "private fun langTwin(")
    check("langTwin: no application context → null (caller keeps the screen's)", lt.contains("val app = ctx.applicationContext ?: return null"))
    check("langTwin: from the application context, locale only", lt.contains("app.createConfigurationContext(c)") &&
        lt.contains("android.content.res.Configuration()") && lt.contains("c.setLocale(loc)"))
    check("langTwin: through the shared TwinCache (negative cache included)", fmt.contains("private val langTwins = TwinCache<Context>(4)") &&
        lt.contains("langTwins.get(loc.toLanguageTag())"))
    val tc = fnBody(fmt, "fun textContext(ctx: Context): Context")
    check("textContext: the same decision as pluralRes (pluralNeedsWrap)", tc.contains("AppLocaleRule.pluralNeedsWrap(first, loc.toLanguageTag())") && tc.contains("return ctx"))
    check("textContext: the shared twin, else the screen's own", tc.contains("return langTwin(ctx, loc) ?: ctx"))
    check("textContext: no per-call Activity-configuration copy", !tc.contains("Configuration(cfg)") && !tc.contains("createConfigurationContext"))
    val pr = fnBody(fmt, "fun pluralRes(ctx: Context)")
    check("pluralRes: the shared twin's resources, else the screen's", pr.contains("return langTwin(ctx, loc)?.resources ?: res"))
    check("no second twin map left (pluralTwins)", !fmt.contains("pluralTwins"))
    check("relative() still words through textContext (fix69)", fnBody(fmt, "fun relative(ctx: Context, atMs: Long, now: Long").contains("val tc = textContext(ctx)"))
    check("Fmt.plural unchanged", fmt.contains("fun plural(ctx: Context, id: Int, n: Int, vararg args: Any?): String = pluralRes(ctx).getQuantityString(id, n, *args)"))
}

private fun nit7Cases(res: File) {
    group = "nit7"
    val en = File(res, "values/p3_strings.xml").let { if (it.isFile) it.readText() else "" }
    val i = en.indexOf("<plurals name=\"p3_diag_sheet_sub\">")
    check("EN p3_diag_sheet_sub present", i > 0)
    val before = if (i > 0) en.substring(maxOf(0, i - 400), i) else ""
    check("NIT-7: comment above it says it is always called with DropLog.CAPACITY", before.contains("always called with DropLog.CAPACITY"))
    val diag = code(read(File(res.parentFile, "java"), "ui/settings/DiagnosticsSheet.kt"))
    check("DiagnosticsSheet still passes the cap (what the comment states)",
        diag.contains("Fmt.plural(act, R.plurals.p3_diag_sheet_sub, DropLog.CAPACITY, DropLog.CAPACITY)"))
}

fun main() {
    val src = File(System.getProperty("fix71.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix71.res") ?: "app/src/main/res")
    cacheCases(); shapeCases(src); nit7Cases(res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX71 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
