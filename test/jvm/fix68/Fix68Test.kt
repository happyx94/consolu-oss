// Lu Labs — Consolu 1.2.12, lane fix68 (C45-B): JVM tests for the vc59 fixes.
// Pure rule (no android.*; tools/fix68_test.sh gates that): ui/settings/AppLocaleRule.kt; plus the code shapes of the
// Android call sites, read by path (-Dfix68.src=app/src/main/java).
// Groups:
//   model — which language an en + zhTW text pair uses, per scenario, with the vc58 rule (`locales[0].language == "zh"`,
//           control) vs fix68 (the fx67_text_lang marker as the screen's resources resolve it). The control must pick
//           繁體 inside an English UI on zh-CN / zh-Hans / zh-SG phones; fix68 never does.
//   shape — Fmt.isZh / Fmt.textLangMarker / FilesUi.lang / TermSearchBar.shortCountText wired to the marker; every pair
//           call site still goes through Fmt.isZh; no `language == "zh"` text decision left in app code (the 3 named
//           keyboard-hint sites are not text: they only ask the IME for an en-US layout).
// The d04 reconnect checks (one drop → one replacement shell) live in the core suite: test/jvm/core/Fix68ReconnectTest.kt.
package com.lulabs.consolu.fix68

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

/** From [sig] to the end of its expression-bodied declaration (next blank line), for `fun x() = ...` forms. */
private fun exprBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val e = text.indexOf("\n\n", s)
    return if (e < 0) text.substring(s) else text.substring(s, e)
}

private fun code(t: String): String {
    val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(t, "")
    return noBlocks.lines().joinToString("\n") { l -> val i = l.indexOf("//"); if (i >= 0) l.substring(0, i) else l }
}

// ------------------------------------------------------------------------------------------------ model
/**
 * TEST-ONLY MODEL (same as Fix67Test's, single- and multi-tag): the folder the app's resources resolve to for a locale
 * list — English counts as supported, zh Hant / TW / HK / MO → zh-TW, anything else skipped, no match → default "en".
 * My reading of the framework, not a device result.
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

private fun modelCases() {
    group = "model"
    // (name, sdk, per-app tags, stored 31–32 tag, system tags). The screen's configuration = AppLocaleRule.tags(...) (the
    // per-app / in-app choice is applied to the activity), so locales[0] = its first tag.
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
        Sc("API 34, System default, system zh-CN,zh-TW", 34, "", null, "zh-CN,zh-TW"),
    )
    var legacyWrong = 0; var fixedWrong = 0
    for (c in scs) {
        val tags = AppLocaleRule.tags(c.sdk, c.perApp, c.stored, c.system)
        val uiZh = resolvedMarker(tags) == "zh-TW"                        // the language every R.string on the screen shows
        val first = tags.split(',').first().trim().split('-').first()
        val legacy = first == "zh"                                        // vc58 Fmt.isZh / FilesUi.lang / TermSearchBar
        val fixed = AppLocaleRule.pairUsesZhTw(resolvedMarker(tags))      // fix68: the marker through the same resources
        if (legacy != uiZh) legacyWrong++
        if (fixed != uiZh) fixedWrong++
        eq("fixed: ${c.name} → pair language = UI language", fixed, uiZh)
    }
    eq("control (locales[0] == zh): wrong-language scenarios (zh-CN, zh-Hans-CN, zh-SG, zh-CN+en-US)", legacyWrong, 4)
    eq("fixed: wrong-language scenarios", fixedWrong, 0)
}

// ------------------------------------------------------------------------------------------------ shape
private fun shapeCases(src: File) {
    group = "shape"
    val fmt = code(read(src, "ui/common/Fmt.kt"))
    check("Fmt.kt read", fmt.isNotEmpty())
    val isZh = exprBody(fmt, "fun isZh(ctx: Context): Boolean")
    check("Fmt.isZh = AppLocaleRule.pairUsesZhTw(textLangMarker(ctx))", isZh.contains("= AppLocaleRule.pairUsesZhTw(textLangMarker(ctx))"), isZh.take(160))
    check("Fmt.isZh: no locales[0] / language == \"zh\"", !isZh.contains("locales[0]") && !isZh.contains("language == \"zh\""))
    val mk = exprBody(fmt, "fun textLangMarker(ctx: Context): String?")
    check("textLangMarker: a screen context reads ctx.getString(R.string.fx67_text_lang)", mk.contains("else ctx.getString(R.string.fx67_text_lang)"))
    check("textLangMarker: the application context goes through AppText.get", mk.contains("ctx.applicationContext === ctx) AppText.get(ctx, R.string.fx67_text_lang)"))
    check("textLangMarker: never throws (RuntimeException → null → English)", mk.contains("catch (_: RuntimeException) { null }"))
    check("Fmt.kt: no `language == \"zh\"` left", !fmt.contains("language == \"zh\""))
    eq("Fmt.parseError still uses isZh", fmt.contains("fun parseError(ctx: Context, e: ParseError): String = e.message(isZh(ctx))"), true)

    val files = code(read(src, "ui/files/FilesUi.kt"))
    val lang = exprBody(files, "fun lang(ctx: Context): FFmt.Lang")
    check("FilesUi.lang uses Fmt.isZh", lang.contains("com.lulabs.consolu.ui.common.Fmt.isZh(ctx)"), lang.take(160))
    check("FilesUi.lang: no locales[0]", !lang.contains("locales[0]"))

    val tsb = code(read(src, "term/TermSearchBar.java"))
    val sc = fnBody(tsb, "private String shortCountText(int number, int total)")
    check("TermSearchBar.shortCountText: unit from the marker", sc.contains("boolean zh = \"zh-TW\".equals(TermRes.string(c, \"fx67_text_lang\", \"en\").trim());"))
    check("TermSearchBar.shortCountText: no getLanguage()", !sc.contains("getLanguage()"))

    // The pair call sites (each picks EN vs 繁體 of an inline pair) all still go through Fmt.isZh.
    val se = code(read(src, "ui/snippets/SnippetEditor.kt"))
    eq("SnippetEditor: Fmt.isZh(c) uses", Regex("Fmt\\.isZh\\(c\\)").findAll(se).count(), 1)
    val ip = code(read(src, "ui/importer/ImportPreview.kt"))
    eq("ImportPreview: Fmt.isZh(c) uses", Regex("Fmt\\.isZh\\(c\\)").findAll(ip).count(), 3)
    eq("FilesActivity: FilesUi.lang(context) uses", Regex("FilesUi\\.lang\\(context\\)").findAll(code(read(src, "ui/files/FilesActivity.kt"))).count(), 1)

    // Audit: no other text decision on `language == "zh"` / getLanguage() in app code. Allowed (keyboard hints only,
    // never text): ui/kit/AsciiIme.kt (AsciiImeRule.wants), ui/edit/EditorFind.kt imeHintLocales, TermSearchBar's
    // setImeHintLocales line.
    val hits = ArrayList<String>()
    File(src, "com/lulabs/consolu").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.forEach { f ->
        code(f.readText()).lines().forEachIndexed { i, l ->
            val zhTest = l.contains("language == \"zh\"") || l.contains("\"zh\".equals(") || l.contains("language?.equals(\"zh\")")
            if (!zhTest) return@forEachIndexed
            val allowed = (f.name == "EditorFind.kt" && l.contains("imeHintLocales")) || (f.name == "TermSearchBar.java" && l.contains("setImeHintLocales"))
            if (!allowed) hits.add("${f.name}:${i + 1}")
        }
    }
    eq("audit: `zh` language tests left outside the keyboard-hint sites", hits, emptyList<String>())
}

fun main() {
    val src = File(System.getProperty("fix68.src") ?: "app/src/main/java")
    modelCases(); shapeCases(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX68 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
