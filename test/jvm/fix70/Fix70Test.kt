// Lu Labs — Consolu 1.2.14, lane fix70 (C47-B): JVM tests for the vc61 fixes.
// Pure rule (no android.*; tools/fix70_test.sh gates that): ui/settings/AppLocaleRule.kt (pluralNeedsWrap, dateLocaleTag,
// dayTimeSkeleton); plus the code shapes of the Android call sites, read by path (-Dfix70.src=app/src/main/java), and the
// strings (-Dfix70.res).
// Groups:
//   rule    — pluralNeedsWrap + dayTimeSkeleton.
//   model   — per phone / app-language scenario, the plural category ("one" / "other") English and 繁體 quantity strings
//             get: vc60 (the screen configuration's first locale picks the rule) vs fix70 (Fmt.plural: a twin set to the
//             text language when the first locale differs). TEST-ONLY MODEL of Android's PluralRules for en / zh / ja;
//             not a device result. The control must show "1 hosts" on a zh-CN / ja phone with the English UI.
//   shape   — Fmt.plural / pluralRes / the cached twin; SessionService notification counts through Fmt.plural; the
//             Diagnostics header passes the cap; the draft stamp uses dayTimeSkeleton.
//   audit   — no getQuantityString / getQuantityText call left in app code outside Fmt.plural.
//   strings — the Diagnostics header says "Up to %d …" / 「最多顯示…%d 次…」; plural items present.
package com.lulabs.consolu.fix70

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

private fun code(t: String): String {
    val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(t, "")
    return noBlocks.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }
}

private fun ruleCases() {
    group = "rule"
    check("zh-CN screen, English text → wrap", AppLocaleRule.pluralNeedsWrap("zh-CN", "en-US"))
    check("zh-Hans-CN screen, English text → wrap", AppLocaleRule.pluralNeedsWrap("zh-Hans-CN", "en-US"))
    check("ja-JP screen, English text → wrap", AppLocaleRule.pluralNeedsWrap("ja-JP", "en-US"))
    check("en-US screen, in-app 繁體 (API 31–32 config not switched) → wrap", AppLocaleRule.pluralNeedsWrap("en-US", "zh-TW"))
    check("en-US = en-US → no wrap", !AppLocaleRule.pluralNeedsWrap("en-US", "en-US"))
    check("en-GB kept → no wrap", !AppLocaleRule.pluralNeedsWrap("en-GB", "en-GB"))
    check("zh-TW = zh-TW → no wrap", !AppLocaleRule.pluralNeedsWrap("zh-TW", "zh-TW"))
    check("zh-HK kept → no wrap", !AppLocaleRule.pluralNeedsWrap("zh-HK", "zh-HK"))
    check("case / underscore ignored", !AppLocaleRule.pluralNeedsWrap("en_us", "en-US"))
    check("unicode extension kept on both → no wrap", !AppLocaleRule.pluralNeedsWrap("en-US-u-fw-mon", "en-US-u-fw-mon"))
    check("null first tag, English text → wrap", AppLocaleRule.pluralNeedsWrap(null, "en-US"))
    check("blank text tag → never wrap (keep the screen's)", !AppLocaleRule.pluralNeedsWrap("zh-CN", ""))
    check("null text tag → never wrap", !AppLocaleRule.pluralNeedsWrap("zh-CN", null))
    // Through the real text-locale rule (Fmt.pluralRes passes dateLocaleTag(marker, first) as the text tag).
    fun wraps(first: String, marker: String) = AppLocaleRule.pluralNeedsWrap(first, AppLocaleRule.dateLocaleTag(marker, first))
    check("zh-CN phone, app English → wrap", wraps("zh-CN", "en"))
    check("en-US phone, app English → no wrap", !wraps("en-US", "en"))
    check("en-AU phone, app English → no wrap", !wraps("en-AU", "en"))
    check("zh-TW phone, app 繁體 → no wrap", !wraps("zh-TW", "zh-TW"))
    check("zh-Hant-HK phone, app 繁體 → no wrap", !wraps("zh-Hant-HK", "zh-TW"))
    check("de-DE phone, app English → wrap (digits in English text too)", wraps("de-DE", "en"))
    // dayTimeSkeleton (rev-vc60 NIT-2)
    eq("today → hm", AppLocaleRule.dayTimeSkeleton(today = true, sameYear = true), "hm")
    eq("this year → MMMdhm", AppLocaleRule.dayTimeSkeleton(today = false, sameYear = true), "MMMdhm")
    eq("older year → yMMMdhm", AppLocaleRule.dayTimeSkeleton(today = false, sameYear = false), "yMMMdhm")
}

/** TEST-ONLY MODEL of CLDR cardinal rules for the languages that matter here (not Android code). */
private fun category(tag: String, n: Int): String = when (tag.split('-')[0].lowercase()) {
    "en", "de" -> if (n == 1) "one" else "other"
    "zh", "ja", "ko" -> "other"
    else -> if (n == 1) "one" else "other"
}

private fun modelCases() {
    group = "model"
    // first = configuration.locales[0] of the screen; marker = the folder the text came from ("en" / "zh-TW").
    data class Sc(val name: String, val first: String, val marker: String)
    val scs = listOf(
        Sc("zh-CN only, app English", "zh-CN", "en"),
        Sc("zh-Hans-CN only, app English", "zh-Hans-CN", "en"),
        Sc("zh-SG only, app English", "zh-SG", "en"),
        Sc("ja-JP only, app English", "ja-JP", "en"),
        Sc("en-US, app English", "en-US", "en"),
        Sc("en-GB, app English", "en-GB", "en"),
        Sc("zh-TW, app 繁體", "zh-TW", "zh-TW"),
        Sc("zh-HK, app 繁體", "zh-HK", "zh-TW"),
        Sc("en-US phone, in-app 繁體 (screen config still en)", "en-US", "zh-TW"),
    )
    var vc60Wrong = 0
    var fixWrong = 0
    // The item Android shows: the text language's folder has "one" + "other" (values) or only "other" (values-zh-rTW);
    // a category the folder lacks falls back to "other".
    fun item(marker: String, cat: String) = if (marker == "zh-TW") "other" else cat
    for (s in scs) for (n in listOf(0, 1, 2, 5, 21)) {
        // The right item: the text's own language rule (English text → en rule; 繁體 text → zh rule).
        val want = item(s.marker, category(if (s.marker == "zh-TW") "zh" else "en", n))
        val vc60 = item(s.marker, category(s.first, n))
        val textTag = AppLocaleRule.dateLocaleTag(s.marker, s.first)
        val fixed = item(s.marker, category(if (AppLocaleRule.pluralNeedsWrap(s.first, textTag)) textTag else s.first, n))
        if (vc60 != want) vc60Wrong++
        if (fixed != want) fixWrong++
        eq("fix70 ${s.name} n=$n", fixed, want)
    }
    // The control: vc60's model must show the bug (English "1 hosts" on zh-CN / zh-Hans / zh-SG / ja) — 4 scenarios × n=1.
    eq("control: vc60 model wrong cases (English n=1 on the 4 other-only phones)", vc60Wrong, 4)
    eq("fix70 model wrong cases", fixWrong, 0)
}

private fun shapeCases(src: File) {
    group = "shape"
    val fmt = code(read(src, "ui/common/Fmt.kt"))
    check("Fmt.kt read", fmt.isNotEmpty())
    check("Fmt.plural = pluralRes(ctx).getQuantityString(id, n, *args)",
        fmt.contains("fun plural(ctx: Context, id: Int, n: Int, vararg args: Any?): String = pluralRes(ctx).getQuantityString(id, n, *args)"))
    val pr = fnBody(fmt, "fun pluralRes(ctx: Context)")
    check("pluralRes: text locale from textLocale(ctx)", pr.contains("val loc = textLocale(ctx)"))
    check("pluralRes: decides with AppLocaleRule.pluralNeedsWrap(first, loc.toLanguageTag())",
        pr.contains("AppLocaleRule.pluralNeedsWrap(first, loc.toLanguageTag())") && pr.contains("locales[0]?.toLanguageTag()"))
    check("pluralRes: same locale → the screen's own resources", pr.contains("return res"))
    check("pluralRes: else the twin, falling back to the screen's", pr.contains("langTwin(ctx, loc)?.resources ?: res"))
    // 1.2.15 fix71 (rev-vc61 NIT-3 + NIT-4): pluralTwin became the shared langTwin over a TwinCache; same four pins, plus the
    // dropped `?: ctx` (no application context → null → the screen's own; never an Activity-derived twin in the cache).
    val tw = fnBody(fmt, "private fun langTwin(")
    check("twin: only the locale overridden (empty Configuration + setLocale)",
        tw.contains("android.content.res.Configuration()") && tw.contains("c.setLocale(loc)"))
    check("twin: from the application context (no Activity kept in the cache)",
        tw.contains("val app = ctx.applicationContext ?: return null") && tw.contains("app.createConfigurationContext(c)") && !fmt.contains("applicationContext ?: ctx"))
    check("twin: cached per tag, bounded (≤ 4), under a lock",
        fmt.contains("private val langTwins = TwinCache<Context>(4)") && tw.contains("langTwins.get(loc.toLanguageTag())"))
    check("twin: a failing createConfigurationContext → null (caller keeps the screen's)", code(read(src, "ui/common/TwinCache.kt")).let {
        it.contains("catch (_: RuntimeException) { null }") && it.contains("if (tag in failed) return null") })
    check("Fmt.unitWords → plural(ctx, …)", fnBody(fmt, "fun unitWords(").contains("plural(ctx, R.plurals.p10k_unit_min, n, n)"))
    check("Fmt.agoA11y → plural(ctx, …)", fnBody(fmt, "fun agoA11y(").contains("plural(ctx, R.plurals.cl_ago_min_a11y, m.toInt(), m.toInt())"))
    val dt = fnBody(fmt, "fun dayTime(ctx: Context")
    check("Fmt.dayTime → AppLocaleRule.dayTimeSkeleton(today, sameYear) (NIT-2: older drafts name the year)",
        dt.contains("skeleton(ctx, AppLocaleRule.dayTimeSkeleton(today, sameYear), ms)"))

    val svc = code(read(src, "service/SessionService.kt"))
    for (id in listOf("p10x_notif_title_ended", "p10x_notif_title_some_ended", "cn_notif_forwards", "cn_notif_reconnecting_n"))
        check("SessionService notification $id → Fmt.plural(tx, …)", svc.contains("Fmt.plural(tx, R.plurals.$id,"))
    val diag = code(read(src, "ui/settings/DiagnosticsSheet.kt"))
    check("Diagnostics header: the cap (DropLog.CAPACITY), not the row count",
        diag.contains("Fmt.plural(act, R.plurals.p3_diag_sheet_sub, DropLog.CAPACITY, DropLog.CAPACITY)") &&
            !diag.contains("p3_diag_sheet_sub, records.size"))
    // A few call sites by name (the audit covers all of them).
    check("HostsTab count → Fmt.plural(act, R.plurals.cl_hosts_count, …)", code(read(src, "ui/hosts/HostsTab.kt")).contains("Fmt.plural(act, R.plurals.cl_hosts_count, all.size, all.size)"))
    check("FilesActivity items → Fmt.plural(this@FilesActivity, …)", code(read(src, "ui/files/FilesActivity.kt")).contains("Fmt.plural(this@FilesActivity, R.plurals.fl_items, counts.shown, counts.shown)"))
    check("EditorActivity changes → Fmt.plural(this@EditorActivity, …)", code(read(src, "ui/edit/EditorActivity.kt")).contains("Fmt.plural(this@EditorActivity, R.plurals.ed_changes, ui.changes, ui.changes)"))
    check("DiffView → Fmt.plural(ctx, …)", code(read(src, "ui/edit/save/DiffView.kt")).contains("Fmt.plural(ctx, R.plurals.ed_sv_show_more, changed, changed)"))
}

/** For the audit: drop comment lines and trailing line comments outside quotes; unlike [code] it never eats code between
 *  a MIME-wildcard string literal and a later block-comment end (FilesActivity has one). */
private fun auditCode(t: String): String = t.lines().joinToString("\n") { l ->
    val s = l.trim()
    if (s.startsWith("//") || s.startsWith("/*") || s.startsWith("*")) "" else {
        var inStr = false; var cut = l.length; var i = 0
        while (i < l.length - 1) {
            val ch = l[i]
            if (ch == '\\' && inStr) { i += 2; continue }
            if (ch == '"') inStr = !inStr
            if (!inStr && ch == '/' && l[i + 1] == '/') { cut = i; break }
            i++
        }
        l.substring(0, cut)
    }
}

private fun auditCases(src: File) {
    group = "audit"
    val hits = ArrayList<String>()
    var calls = 0
    var files = 0
    File(src, "com/lulabs/consolu").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.forEach { f ->
        val c = auditCode(f.readText())
        var used = false
        c.lines().forEachIndexed { i, l ->
            val bare = Regex("getQuantity(String|Text)\\(").findAll(l).count()
            val allowed = f.name == "Fmt.kt" && l.contains("pluralRes(ctx).getQuantityString(id, n, *args)")
            if (bare > 0 && !allowed) hits.add("${f.name}:${i + 1}")
            val p = if (l.contains("fun plural(")) 0 else
                Regex("(?<![\\w.])(Fmt\\.)?plural\\(").findAll(l).count { m -> f.name == "Fmt.kt" || m.value.startsWith("Fmt.") }
            if (p > 0) used = true
            calls += p
        }
        if (used) files++
    }
    eq("audit: getQuantityString / getQuantityText left outside Fmt.plural", hits, emptyList<String>())
    println("fix70 audit: plural( call sites $calls in $files files (the definition not counted)")
    check("audit: ≥ 129 plural call sites (the 129 getQuantityString calls of vc60)", calls >= 129, "got $calls")
}

private fun stringCases(res: File) {
    group = "strings"
    fun pluralItems(dir: String, name: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        File(res, dir).listFiles { f -> f.name.endsWith(".xml") }.orEmpty().forEach { f ->
            val t = f.readText()
            val m = Regex("<plurals name=\"$name\">(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL).find(t) ?: return@forEach
            Regex("<item quantity=\"(\\w+)\">(.*?)</item>").findAll(m.groupValues[1]).forEach { out[it.groupValues[1]] = it.groupValues[2] }
        }
        return out
    }
    val en = pluralItems("values", "p3_diag_sheet_sub")
    val zh = pluralItems("values-zh-rTW", "p3_diag_sheet_sub")
    check("EN p3_diag_sheet_sub one + other", en.keys.containsAll(listOf("one", "other")), en.keys.toString())
    check("EN other starts \"Up to %d recent connection drops\"", en["other"]?.startsWith("Up to %d recent connection drops") == true, en["other"] ?: "")
    check("EN one starts \"Up to %d recent connection drop\"", en["one"]?.startsWith("Up to %d recent connection drop") == true, en["one"] ?: "")
    check("EN keeps the privacy sentence", en["other"]?.contains("No passwords, keys or file contents.") == true)
    check("zh-TW other present", zh.containsKey("other"))
    check("zh-TW says 「最多」 and %d 次", zh["other"]?.let { it.contains("最多") && it.contains("%d 次") } == true, zh["other"] ?: "")
    check("zh-TW keeps the privacy sentence", zh["other"]?.contains("不含密碼、金鑰或檔案內容。") == true)
}

fun main() {
    val src = File(System.getProperty("fix70.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix70.res") ?: "app/src/main/res")
    ruleCases(); modelCases(); shapeCases(src); auditCases(src); stringCases(res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX70 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
