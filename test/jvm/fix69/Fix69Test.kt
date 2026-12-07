// Lu Labs — Consolu 1.2.13, lane fix69 (C46-B): JVM tests for the vc60 fixes.
// Pure rule (no android.*; tools/fix69_test.sh gates that): ui/settings/AppLocaleRule.kt (dateLocaleTag, relTime); plus
// the code shapes of the Android call sites, read by path (-Dfix69.src=app/src/main/java), and the strings used.
// Groups:
//   model — per scenario, the language dates / relative times come out in, vc59 (locales[0] for DateFormat; the SYSTEM
//           locale for DateUtils' relative text) vs fix69 (the fx67_text_lang marker). The control must show Chinese
//           dates in English screens on zh-CN / zh-Hans / zh-SG phones, and English relative text in 繁體 screens after an
//           in-app switch on API 31–32; fix69 never does.
//   rule  — dateLocaleTag + relTime boundaries.
//   shape — Fmt.date / textLocale / relative / dateTime / time / dayTime wired to the marker; every date call site goes
//           through Fmt; no DateUtils relative/format call and no framework DateFormat factory left outside Fmt.kt.
//   strings — the relative-time strings exist in EN and zh-TW.
//   nit2  — rev-vc58 NIT-2 "settle re-grab": SwipeMath.settleBlocked + a timeline sim (fire 120 ms, then the 200 ms
//           settle) with the real dragBlocked / settleBlocked; vc59 let a re-grab in the settle start a drag.
//   d04   — TermSessions carry-over replaces an untouched trailing divider (behaviour: term suite TermSessionsTest
//           testD04*; here the code shape only).
package com.lulabs.consolu.fix69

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

private fun exprBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val e = text.indexOf("\n\n", s)
    return if (e < 0) text.substring(s) else text.substring(s, e)
}

private fun code(t: String): String {
    val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(t, "")
    return noBlocks.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }
}

/** TEST-ONLY MODEL (same as Fix67Test/Fix68Test): the folder the app's resources resolve to. Not a device result. */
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

/** The script a locale tag writes dates in: "en", "zh-TW" (繁體) or "zh-Hans" (簡體), "other". */
private fun script(tag: String): String {
    val p = tag.split('-')
    return when {
        p[0] == "en" -> "en"
        p[0] == "zh" -> if (p.any { it == "Hans" || it == "CN" || it == "SG" } || p.size == 1) "zh-Hans" else "zh-TW"
        else -> "other"
    }
}

private fun modelCases() {
    group = "model"
    data class Sc(val name: String, val sdk: Int, val perApp: String?, val stored: String?, val system: String)
    val scs = listOf(
        Sc("API 34, System default, system zh-CN", 34, "", null, "zh-CN"),
        Sc("API 34, System default, system zh-Hans-CN", 34, "", null, "zh-Hans-CN"),
        Sc("API 32, System default, system zh-SG", 32, null, "", "zh-SG"),
        Sc("API 31, System default, system zh-CN,en-US", 31, null, "", "zh-CN,en-US"),
        Sc("API 34, System default, system zh-TW", 34, "", null, "zh-TW"),
        Sc("API 34, System default, system zh-HK", 34, "", null, "zh-HK"),
        Sc("API 34, per-app 繁體 on zh-CN", 34, "zh-TW", null, "zh-CN"),
        Sc("API 32, in-app English on zh-TW", 32, null, "en", "zh-TW"),
        Sc("API 32, in-app 繁體 on en-US", 32, null, "zh-TW", "en-US"),
        Sc("API 34, System default, system en-US", 34, "", null, "en-US"),
        Sc("API 34, System default, system en-GB", 34, "", null, "en-GB"),
        Sc("API 34, System default, system fr-FR,zh-TW", 34, "", null, "fr-FR,zh-TW"),
    )
    var dateLegacyWrong = 0; var dateFixedWrong = 0; var relLegacyWrong = 0; var relFixedWrong = 0
    for (c in scs) {
        val tags = AppLocaleRule.tags(c.sdk, c.perApp, c.stored, c.system)  // the screen's configuration
        val ui = resolvedMarker(tags)                                         // what every R.string on it shows
        val first = tags.split(',').first().trim()
        // vc59 DateFormat(…, locales[0]) and Fmt.date
        val legacyDate = script(first)
        // fix69: dateLocaleTag(marker, locales[0])
        val fixedTag = AppLocaleRule.dateLocaleTag(ui, first)
        val fixedDate = script(fixedTag)
        // vc59 DateUtils.getRelativeTimeSpanString: system resources → the system's own first locale; on API 33+ the
        // per-app locale also sets Locale.getDefault(), so its ICU part follows the app: model the worse (system) case.
        val legacyRel = script(c.system.split(',').first().trim())
        // fix69: the app's own strings through the screen's resources → exactly the UI's folder
        val fixedRel = ui
        if (legacyDate != ui) dateLegacyWrong++
        if (fixedDate != ui) dateFixedWrong++
        if (legacyRel != ui) relLegacyWrong++
        if (fixedRel != ui) relFixedWrong++
        eq("fixed date: ${c.name} → date language = UI language ($fixedTag)", fixedDate, ui)
    }
    eq("control (locales[0]): wrong-language dates (zh-CN, zh-Hans-CN, zh-SG, zh-CN+en-US, fr+zh-TW)", dateLegacyWrong, 5)
    eq("fixed: wrong-language dates", dateFixedWrong, 0)
    eq("control (system resources): wrong-language relative times (4 zh-Hans, in-app EN on zh-TW, in-app 繁體 on en-US, per-app 繁體 on zh-CN, fr+zh-TW)", relLegacyWrong, 8)
    eq("fixed: wrong-language relative times", relFixedWrong, 0)
}

private fun ruleCases() {
    group = "rule"
    eq("en marker, zh-CN phone → en-US", AppLocaleRule.dateLocaleTag("en", "zh-CN"), "en-US")
    eq("en marker, zh-Hans-CN → en-US", AppLocaleRule.dateLocaleTag("en", "zh-Hans-CN"), "en-US")
    eq("en marker, en-GB keeps en-GB", AppLocaleRule.dateLocaleTag("en", "en-GB"), "en-GB")
    eq("en marker, en-US keeps en-US", AppLocaleRule.dateLocaleTag("en", "en-US"), "en-US")
    eq("en marker, fr-FR → en-US", AppLocaleRule.dateLocaleTag("en", "fr-FR"), "en-US")
    eq("en marker, null → en-US", AppLocaleRule.dateLocaleTag("en", null), "en-US")
    eq("null marker (unreadable) → English", AppLocaleRule.dateLocaleTag(null, "zh-CN"), "en-US")
    eq("zh-TW marker, zh-TW → zh-TW", AppLocaleRule.dateLocaleTag("zh-TW", "zh-TW"), "zh-TW")
    eq("zh-TW marker, zh-HK keeps zh-HK", AppLocaleRule.dateLocaleTag("zh-TW", "zh-HK"), "zh-HK")
    eq("zh-TW marker, zh-Hant-TW keeps", AppLocaleRule.dateLocaleTag("zh-TW", "zh-Hant-TW"), "zh-Hant-TW")
    eq("zh-TW marker, en-US (in-app 繁體 on 31–32 whose config wasn't the first tag) → zh-TW", AppLocaleRule.dateLocaleTag("zh-TW", "en-US"), "zh-TW")
    eq("zh-TW marker, zh-CN → zh-TW", AppLocaleRule.dateLocaleTag("zh-TW", "zh-CN"), "zh-TW")
    eq("zh-TW marker, fr-FR → zh-TW", AppLocaleRule.dateLocaleTag("zh-TW", "fr-FR"), "zh-TW")
    eq("underscore form zh_HK", AppLocaleRule.dateLocaleTag("zh-TW", "zh_HK"), "zh-HK")
    val now = 1_800_000_000_000L
    val M = 60_000L; val H = 60 * M; val D = 24 * H
    fun r(d: Long) = AppLocaleRule.relTime(now - d, now).let { "${it.kind}:${it.amount}" }
    eq("0 s → just now", r(0), "JUST_NOW:0")
    eq("59.999 s → just now", r(M - 1), "JUST_NOW:0")
    eq("future (clock moved back) → just now", r(-5 * M), "JUST_NOW:0")
    eq("1 min", r(M), "MINUTES:1")
    eq("59 min", r(H - 1), "MINUTES:59")
    eq("1 h", r(H), "HOURS:1")
    eq("23 h", r(D - 1), "HOURS:23")
    eq("1 day", r(D), "DAYS:1")
    eq("6 days", r(7 * D - 1), "DAYS:6")
    eq("7 days → the date", r(7 * D), "DATE:0")
    eq("a year → the date", r(365 * D), "DATE:0")
}

private fun shapeCases(src: File) {
    group = "shape"
    val fmt = code(read(src, "ui/common/Fmt.kt"))
    check("Fmt.kt read", fmt.isNotEmpty())
    val date = exprBody(fmt, "fun date(ctx: Context, ms: Long): String")
    check("Fmt.date uses textLocale(ctx)", date.contains("DateFormat.getDateInstance(DateFormat.MEDIUM, textLocale(ctx))"), date.take(160))
    check("Fmt.date: no locales[0]", date.isNotEmpty() && !date.contains("locales[0]"))
    val tl = fnBody(fmt, "fun textLocale(ctx: Context): Locale")
    check("Fmt.textLocale = AppLocaleRule.dateLocaleTag(textLangMarker(ctx), locales[0])", tl.contains("AppLocaleRule.dateLocaleTag(textLangMarker(ctx), first)") && tl.contains("locales[0]?.toLanguageTag()"))
    val tc = fnBody(fmt, "fun textContext(ctx: Context): Context")
    // 1.2.15 fix71 (rev-vc61 NIT-3): the wrap moved into the shared twin (langTwin); same pin, followed one hop.
    val lt = fnBody(fmt, "private fun langTwin(")
    check("Fmt.textContext wraps the configuration with textLocale", tc.contains("val loc = textLocale(ctx)") && tc.contains("langTwin(ctx, loc)") &&
        lt.contains("c.setLocale(loc)") && lt.contains("createConfigurationContext(c)"))
    val rel = fnBody(fmt, "fun relative(ctx: Context, atMs: Long, now: Long")
    check("Fmt.relative buckets by AppLocaleRule.relTime", rel.contains("AppLocaleRule.relTime(atMs, now)"))
    check("Fmt.relative words from the app's strings (relWords on the text context, nav_just_now)",
        rel.contains("relWords(tc, r.amount, KitRules.RelUnit.MINUTE)") && rel.contains("relWords(tc, r.amount, KitRules.RelUnit.HOUR)") &&
            rel.contains("relWords(tc, r.amount, KitRules.RelUnit.DAY)") && rel.contains("R.string.nav_just_now"))
    check("Fmt.relative: no DateUtils", rel.isNotEmpty() && !rel.contains("DateUtils"))
    check("Fmt.dateTime uses textLocale", exprBody(fmt, "fun dateTime(ctx: Context").contains("textLocale(ctx)"))
    check("Fmt skeleton (time/dayTime) uses textLocale + 24-hour setting", fnBody(fmt, "private fun skeleton(").let { it.contains("textLocale(ctx)") && it.contains("is24HourFormat(ctx)") })

    // Call sites (the six named in rev-vc59 SHOULD-1 + the two getTimeFormat sites found by C46-B).
    check("BackupSheets import file info → Fmt.dateTime", code(read(src, "ui/settings/BackupSheets.kt")).contains("val whenText = Fmt.dateTime(act, ms, DateFormat.MEDIUM, DateFormat.SHORT)"))
    val bs = code(read(src, "ui/edit/save/BackupsSheet.kt"))
    check("BackupsSheet.relative → Fmt.relative", fnBody(bs, "private fun relative(").contains("return Fmt.relative(ctx, ms, now)"))
    check("BackupsSheet.absolute → Fmt.dateTime", fnBody(bs, "private fun absolute(").let { it.contains("Fmt.dateTime(ctx, ms, DateFormat.MEDIUM, DateFormat.MEDIUM)") && !it.contains("locales[0]") })
    check("RecentSheet row → Fmt.relative", code(read(src, "ui/edit/recent/RecentSheet.kt")).contains("com.lulabs.consolu.ui.common.Fmt.relative(ctx, at, now)"))
    check("EditorActivity.draftTime → Fmt.dayTime", code(read(src, "ui/edit/EditorActivity.kt")).contains("private fun draftTime(at: Long): String = com.lulabs.consolu.ui.common.Fmt.dayTime(this, at)"))
    check("TransfersSheet finished time → Fmt.time", code(read(src, "ui/files/TransfersSheet.kt")).contains("com.lulabs.consolu.ui.common.Fmt.time(a, at)"))
    check("LogActivity resumed separator → Fmt.time", code(read(src, "ui/logs/LogActivity.kt")).contains("com.lulabs.consolu.ui.common.Fmt.time(ctx, at)"))

    // Audit: no locale-picking date factory / DateUtils text call left outside Fmt.kt. (Fixed-pattern SimpleDateFormat
    // with Locale.US / Locale.ROOT for file names, stamps and logs is allowed: not shown as words.)
    val bad = Regex("getRelativeTimeSpanString|DateUtils\\.formatDateTime|DateFormat\\.getTimeFormat\\(|DateFormat\\.getDateFormat\\(|getMediumDateFormat|getLongDateFormat|getDateInstance\\(|getDateTimeInstance\\(|getTimeInstance\\(")
    val hits = ArrayList<String>()
    File(src, "com/lulabs/consolu").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) && it.name != "Fmt.kt" }.forEach { f ->
        code(f.readText()).lines().forEachIndexed { i, l -> if (bad.containsMatchIn(l)) hits.add("${f.name}:${i + 1}") }
    }
    eq("audit: framework date text calls left outside Fmt.kt", hits, emptyList<String>())
    val sdf = ArrayList<String>()
    File(src, "com/lulabs/consolu").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) && it.name != "Fmt.kt" }.forEach { f ->
        code(f.readText()).lines().forEachIndexed { i, l -> if (l.contains("SimpleDateFormat(") && !(l.contains("Locale.US") || l.contains("Locale.ROOT"))) sdf.add("${f.name}:${i + 1}") }
    }
    eq("audit: SimpleDateFormat only with a fixed Locale.US / ROOT outside Fmt.kt", sdf, emptyList<String>())
}

private fun stringCases(res: File) {
    group = "strings"
    fun has(dir: String, kind: String, name: String) = File(res, dir).listFiles { f -> f.name.endsWith(".xml") }.orEmpty()
        .any { Regex("<$kind name=\"$name\"").containsMatchIn(it.readText()) }
    for (d in listOf("values", "values-zh-rTW")) {
        check("$d: nav_just_now", has(d, "string", "nav_just_now"))
        check("$d: p10k_rel_ago", has(d, "string", "p10k_rel_ago"))
        for (p in listOf("p10k_unit_min", "p10k_unit_h", "p10k_unit_d")) check("$d: $p", has(d, "plurals", p))
    }
}

private fun nit2Cases(src: File) {
    group = "nit2"
    eq("settleBlocked: no deadline", SwipeMath.settleBlocked(0, 5_000, 240), false)
    eq("settleBlocked: inside", SwipeMath.settleBlocked(1_240, 1_100, 240), true)
    eq("settleBlocked: at the deadline → free", SwipeMath.settleBlocked(1_240, 1_240, 240), false)
    eq("settleBlocked: after", SwipeMath.settleBlocked(1_240, 1_300, 240), false)
    eq("settleBlocked: clock went back (deadline > max ahead) → free", SwipeMath.settleBlocked(1_240, 900, 240), false)
    // Timeline: UP fires at t0 = 10_000 (firing on, 120 ms fire animation), end action at +120 runs the action and starts
    // the 200 ms settle (deadline = +120 + 240). A re-grab is tried every 20 ms from +0 to +400.
    val t0 = 10_000L; val fireMs = 120L; val settleMs = 200L; val block = 240L
    var legacyInSettle = 0; var fixedInSettle = 0; var fixedAfter = 0
    for (dt in 0L..400L step 20L) {
        val now = t0 + dt
        val firing = dt < fireMs
        val until = if (dt >= fireMs) t0 + fireMs + block else 0L
        val legacy = !SwipeMath.dragBlocked(firing, t0, now, 520)
        val fixed = legacy && !SwipeMath.settleBlocked(until, now, block)
        val inSettle = dt >= fireMs && dt < fireMs + settleMs
        if (inSettle && legacy) legacyInSettle++
        if (inSettle && fixed) fixedInSettle++
        if (dt >= fireMs + block && fixed) fixedAfter++
        if (firing) check("fire window +$dt: blocked as before", !legacy)
    }
    eq("control (vc59): re-grabs that start a drag during the settle", legacyInSettle, 10)
    eq("fixed: re-grabs that start a drag during the settle", fixedInSettle, 0)
    eq("fixed: the row takes drags again after the settle (+360..+400)", fixedAfter, 3)
    val nav = code(read(src, "ui/kit/Nav.kt"))
    check("Nav intercept: settleBlocked guards the drag start",
        nav.contains("!SwipeMath.settleBlocked(settleBlockUntil, android.os.SystemClock.uptimeMillis(), SETTLE_BLOCK_MS) &&") &&
            nav.indexOf("SwipeMath.settleBlocked(settleBlockUntil") < nav.indexOf("dragging = true; parent?.requestDisallowInterceptTouchEvent(true)"))
    check("Nav fire end action: deadline set after a.run(), before settle()", Regex("a\\.run\\(\\)\\s*settleBlockUntil = android\\.os\\.SystemClock\\.uptimeMillis\\(\\) \\+ SETTLE_BLOCK_MS\\s*settle\\(\\)").containsMatchIn(nav))
    check("SETTLE_BLOCK_MS = Motion.STD + 40L", nav.contains("const val SETTLE_BLOCK_MS = Motion.STD + 40L"))
}

private fun d04Cases(src: File) {
    group = "d04"
    val ts = code(read(src, "term/TermSessions.java"))
    val carry = fnBody(ts, "static byte[] carryOver(TerminalSession old)")
    check("carryOver drops the old session's own untouched divider (pending)", carry.contains("dropTrailingDivider(new String(pending, StandardCharsets.UTF_8), lastDivider)"))
    check("carryOver drops it on a shown session's transcript too", carry.contains("dropTrailingDividerLine(text, lastDivider)"))
    check("carryOver still writes dividerNow() (current language; fix67 pin)", carry.contains(".append(dividerNow())"))
    check("obtain records the divider the new preamble ends with", fnBody(ts, "public static TerminalSession obtain(").contains("s.divider = dividerOf(carry);"))
}

fun main() {
    val src = File(System.getProperty("fix69.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix69.res") ?: "app/src/main/res")
    modelCases(); ruleCases(); shapeCases(src); stringCases(res); nit2Cases(src); d04Cases(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX69 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
