// Lu Labs — Consolu 1.0, lane kit10: JVM tests of the shared kit's pure rules (ui/common/KitRules.kt) + the p10k resources
// + source-level checks of the TextSizePrefs contract. No android.* (tools/kit10_test.sh gates that); run by kit10_test.sh.
package com.lulabs.consolu.ui.common

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name ${if (detail.isNotEmpty()) "— $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun feq(name: String, got: Float?, want: Float?) =
    check(name, (got == null && want == null) || (got != null && want != null && Math.abs(got - want) < 1e-6f), "got <$got> want <$want>")

// ---------------------------------------------------------------------------------------------------------- P-1 scale
private fun scaleCases() {
    // TextSizePrefs.floor(): FOLLOW imposes no minimum (KitRules.NO_FLOOR), LARGE 1.3, LARGEST 2.0
    val follow = KitRules.NO_FLOOR; val large = 1.3f; val largest = 2.0f
    // effectiveScale = max(sane(system), in-app)
    feq("eff 1.0/FOLLOW", KitRules.effectiveScale(1.0f, follow), 1.0f)
    feq("eff 1.0/LARGE", KitRules.effectiveScale(1.0f, large), 1.3f)
    feq("eff 1.0/LARGEST", KitRules.effectiveScale(1.0f, largest), 2.0f)
    feq("eff 0.85/FOLLOW keeps a small system scale", KitRules.effectiveScale(0.85f, follow), 0.85f)
    feq("eff 0.85/LARGE", KitRules.effectiveScale(0.85f, large), 1.3f)
    feq("eff 1.3/LARGE (equal)", KitRules.effectiveScale(1.3f, large), 1.3f)
    feq("eff 1.5/LARGE never smaller than system", KitRules.effectiveScale(1.5f, large), 1.5f)
    feq("eff 2.0/LARGEST", KitRules.effectiveScale(2.0f, largest), 2.0f)
    feq("eff 2.5/LARGEST system above Largest wins", KitRules.effectiveScale(2.5f, largest), 2.5f)
    feq("eff 1.15/LARGEST", KitRules.effectiveScale(1.15f, largest), 2.0f)
    // insane system values count as 1.0
    feq("eff 0 (undefined)/FOLLOW", KitRules.effectiveScale(0f, follow), 1.0f)
    feq("eff 0/LARGE", KitRules.effectiveScale(0f, large), 1.3f)
    feq("eff -1/FOLLOW", KitRules.effectiveScale(-1f, follow), 1.0f)
    feq("eff NaN/FOLLOW", KitRules.effectiveScale(Float.NaN, follow), 1.0f)
    feq("eff NaN/LARGEST", KitRules.effectiveScale(Float.NaN, largest), 2.0f)
    feq("eff +inf/FOLLOW", KitRules.effectiveScale(Float.POSITIVE_INFINITY, follow), 1.0f)
    feq("eff 1.0/NaN min ignored", KitRules.effectiveScale(1.0f, Float.NaN), 1.0f)
    feq("eff 1.0/inf min ignored", KitRules.effectiveScale(1.0f, Float.POSITIVE_INFINITY), 1.0f)
    feq("sane 0", KitRules.sane(0f), 1.0f); feq("sane 1.7", KitRules.sane(1.7f), 1.7f)
    // overrideScale: null when the system already meets the choice (no override written)
    feq("ovr 1.0/FOLLOW = none", KitRules.overrideScale(1.0f, follow), null)
    feq("ovr 1.0/LARGE", KitRules.overrideScale(1.0f, large), 1.3f)
    feq("ovr 1.0/LARGEST", KitRules.overrideScale(1.0f, largest), 2.0f)
    feq("ovr 1.3/LARGE = none", KitRules.overrideScale(1.3f, large), null)
    feq("ovr 1.5/LARGE = none", KitRules.overrideScale(1.5f, large), null)
    feq("ovr 2.5/LARGEST = none", KitRules.overrideScale(2.5f, largest), null)
    feq("ovr 0/LARGE", KitRules.overrideScale(0f, large), 1.3f)
    feq("ovr NaN/FOLLOW = none", KitRules.overrideScale(Float.NaN, follow), null)
    feq("ovr 0.85/FOLLOW = none (Follow system keeps Small)", KitRules.overrideScale(0.85f, follow), null)
    feq("ovr 0.85/LARGE", KitRules.overrideScale(0.85f, large), 1.3f)
    feq("eff 0.9/FOLLOW", KitRules.effectiveScale(0.9f, follow), 0.9f)
    // the result is never below the system scale (sweep)
    var never = true
    var s = 0.5f
    while (s <= 3.0f) {
        for (m in floatArrayOf(follow, large, largest)) {
            val e = KitRules.effectiveScale(s, m)
            if (e < s || e < m) never = false
            val o = KitRules.overrideScale(s, m)
            if (o != null && o <= s) never = false
        }
        s += 0.05f
    }
    check("eff never below system or choice (sweep 0.5..3.0 × 3 sizes)", never)
    // large / huge thresholds
    check("isLarge 1.0 false", !KitRules.isLarge(1.0f)); check("isLarge 1.15 false", !KitRules.isLarge(1.15f))
    check("isLarge 1.3 true", KitRules.isLarge(1.3f)); check("isLarge 1.2999 true (float noise)", KitRules.isLarge(1.2999f))
    check("isLarge 2.0 true", KitRules.isLarge(2.0f)); check("isLarge NaN false", !KitRules.isLarge(Float.NaN))
    check("isHuge 1.3 false", !KitRules.isHuge(1.3f)); check("isHuge 1.5 true", KitRules.isHuge(1.5f))
    check("isHuge 2.0 true", KitRules.isHuge(2.0f)); check("isHuge 0 false", !KitRules.isHuge(0f))
}

// ---------------------------------------------------------------------------------------------------------- P-2 join
private fun joinCases() {
    val en = ", "; val zh = "，"
    eq("join EN 2", KitRules.join(en, listOf("Delete", "Can't be undone")), "Delete, Can't be undone")
    eq("join zh 2", KitRules.join(zh, listOf("刪除", "無法復原")), "刪除，無法復原")
    eq("join EN 3", KitRules.join(en, listOf("web-01", "Connected", "2 min ago")), "web-01, Connected, 2 min ago")
    eq("join zh 3", KitRules.join(zh, listOf("web-01", "已連線", "2 分鐘前")), "web-01，已連線，2 分鐘前")
    eq("join skips null", KitRules.join(en, listOf("Hosts", null, "3")), "Hosts, 3")
    eq("join skips blank", KitRules.join(zh, listOf("主機", "  ", "", "3")), "主機，3")
    eq("join single", KitRules.join(en, listOf("Only")), "Only")
    eq("join none", KitRules.join(en, listOf(null, " ")), "")
    eq("join empty list", KitRules.join(zh, emptyList()), "")
    eq("join trims trailing comma", KitRules.join(en, listOf("Saved,", "Backup kept")), "Saved, Backup kept")
    eq("join trims zh comma", KitRules.join(zh, listOf("已儲存，", "，已保留備份")), "已儲存，已保留備份")
    eq("join trims 、", KitRules.join(zh, listOf("檔案、", "資料夾")), "檔案，資料夾")
    eq("join trims spaces / nbsp / ideographic space", KitRules.join(en, listOf(" a\u00A0", "\u3000b ")), "a, b")
    eq("join keeps inner commas", KitRules.join(en, listOf("1,024 files", "2 folders")), "1,024 files, 2 folders")
    eq("join only separators = blank", KitRules.join(en, listOf(", ", "、", "x")), "x")
    eq("join CharSequence parts", KitRules.join(en, listOf(StringBuilder("a"), "b")), "a, b")
    check("join zh has no ASCII comma", !KitRules.join(zh, listOf("甲", "乙", "丙")).contains(","))
}

// ---------------------------------------------------------------------------------------------------------- dialog / N16
private fun layoutCases() {
    check("stack: 1 action never", !KitRules.stackActions(100, 500, true, 1))
    check("stack: fits side by side", !KitRules.stackActions(300, 280, false, 2))
    check("stack: exact fit stays side by side", !KitRules.stackActions(300, 300, false, 2))
    check("stack: overflow", KitRules.stackActions(300, 301, false, 2))
    check("stack: a cut label", KitRules.stackActions(300, 200, true, 3))
    check("stack: 0 actions", !KitRules.stackActions(0, 10, true, 0))
    eq("N16 centred max", KitRules.CENTRED_MAX_LINES, 3)
    check("N16 1 line centred", !KitRules.emptyBodyStart(1)); check("N16 3 lines centred", !KitRules.emptyBodyStart(3))
    check("N16 4 lines start", KitRules.emptyBodyStart(4)); check("N16 0 lines centred", !KitRules.emptyBodyStart(0))
}

// ---------------------------------------------------------------------------------------------------------- N3 buckets
private fun bucketCases() {
    val s = 1000L; val m = 60 * s; val h = 60 * m; val d = 24 * h
    eq("ago 0 = now", KitRules.agoBucket(0), null)
    eq("ago 59 s = now", KitRules.agoBucket(59 * s), null)
    eq("ago -5 min (skew) = now", KitRules.agoBucket(-5 * m), null)
    eq("ago 1 min", KitRules.agoBucket(m), KitRules.Rel(1, KitRules.RelUnit.MINUTE))
    eq("ago 59 min", KitRules.agoBucket(59 * m + 59 * s), KitRules.Rel(59, KitRules.RelUnit.MINUTE))
    eq("ago 60 min = 1 h", KitRules.agoBucket(60 * m), KitRules.Rel(1, KitRules.RelUnit.HOUR))
    eq("ago 23 h 59", KitRules.agoBucket(24 * h - m), KitRules.Rel(23, KitRules.RelUnit.HOUR))
    eq("ago 24 h = 1 d", KitRules.agoBucket(24 * h), KitRules.Rel(1, KitRules.RelUnit.DAY))
    eq("ago 13 d", KitRules.agoBucket(13 * d + 5 * h), KitRules.Rel(13, KitRules.RelUnit.DAY))
    eq("ago 14 d = 2 wk", KitRules.agoBucket(14 * d), KitRules.Rel(2, KitRules.RelUnit.WEEK))
    eq("ago 20 d = 2 wk", KitRules.agoBucket(20 * d), KitRules.Rel(2, KitRules.RelUnit.WEEK))
    eq("ago 21 d = 3 wk", KitRules.agoBucket(21 * d), KitRules.Rel(3, KitRules.RelUnit.WEEK))
    eq("ago 400 d = 57 wk", KitRules.agoBucket(400 * d), KitRules.Rel(57, KitRules.RelUnit.WEEK))
    eq("span 0", KitRules.spanBucket(0), KitRules.Rel(0, KitRules.RelUnit.SECOND))
    eq("span -3 s", KitRules.spanBucket(-3 * s), KitRules.Rel(0, KitRules.RelUnit.SECOND))
    eq("span 45 s", KitRules.spanBucket(45 * s), KitRules.Rel(45, KitRules.RelUnit.SECOND))
    eq("span 1 min", KitRules.spanBucket(m), KitRules.Rel(1, KitRules.RelUnit.MINUTE))
    eq("span 40 min", KitRules.spanBucket(40 * m), KitRules.Rel(40, KitRules.RelUnit.MINUTE))
    eq("span 60 min = 1 h", KitRules.spanBucket(60 * m), KitRules.Rel(1, KitRules.RelUnit.HOUR))
    eq("span 23 h", KitRules.spanBucket(23 * h + 30 * m), KitRules.Rel(23, KitRules.RelUnit.HOUR))
    eq("span 47 h 59", KitRules.spanBucket(48 * h - m), KitRules.Rel(47, KitRules.RelUnit.HOUR))
    eq("span 48 h = 2 d", KitRules.spanBucket(48 * h), KitRules.Rel(2, KitRules.RelUnit.DAY))
    // RelUnit mirrors GitRelTime.Unit names (core/ws/Git.kt) so tools10 can map with valueOf(name)
    eq("RelUnit names", KitRules.RelUnit.values().map { it.name },
        listOf("SECOND", "MINUTE", "HOUR", "DAY", "WEEK", "MONTH", "YEAR", "FUTURE"))
}

// ---------------------------------------------------------------------------------------------------------- resources
private class Res(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

private fun loadRes(dir: File): Res {
    val f = File(dir, "p10k_strings.xml")
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val strings = HashMap<String, String>(); val plurals = HashMap<String, Map<String, String>>()
    val root = doc.documentElement
    val kids = root.childNodes
    for (i in 0 until kids.length) {
        val n = kids.item(i)
        if (n !is org.w3c.dom.Element) continue
        when (n.tagName) {
            "string" -> strings[n.getAttribute("name")] = n.textContent
            "plurals" -> {
                val q = HashMap<String, String>()
                val items = n.getElementsByTagName("item")
                for (j in 0 until items.length) {
                    val it = items.item(j) as org.w3c.dom.Element
                    q[it.getAttribute("quantity")] = it.textContent
                }
                plurals[n.getAttribute("name")] = q
            }
        }
    }
    return Res(strings, plurals)
}

/** Mirrors Android's selection for EN (one / other) and zh (other only), then Fmt.unitWords / relWords' composition. */
private fun unit(r: Res, key: String, n: Int, en: Boolean): String {
    val q = r.plurals[key] ?: return "<missing $key>"
    val item = if (en && n == 1 && q.containsKey("one")) q["one"]!! else q["other"] ?: return "<no other $key>"
    return String.format(item, n)
}

private fun resourceCases(resRoot: File) {
    val en = loadRes(File(resRoot, "values")); val zh = loadRes(File(resRoot, "values-zh-rTW"))
    eq("p10k string keys EN = zh", en.strings.keys.sorted(), zh.strings.keys.sorted())
    eq("p10k plural keys EN = zh", en.plurals.keys.sorted(), zh.plurals.keys.sorted())
    eq("p10k 7 unit plurals", en.plurals.size, 7)
    for ((k, q) in en.plurals) {
        check("EN $k has one + other", q.keys == setOf("one", "other"), "${q.keys}")
        check("EN $k other has %d", q["other"]?.contains("%d") == true)
    }
    for ((k, q) in zh.plurals) {
        check("zh $k has only other", q.keys == setOf("other"), "${q.keys}")
        check("zh $k other has %d", q["other"]?.contains("%d") == true)
    }
    val fmtRx = Regex("%(\\d+\\$)?[sd]")
    for (k in en.strings.keys) eq("fmt args $k EN = zh", fmtRx.findAll(en.strings[k]!!).map { it.value }.toList().sorted(),
        fmtRx.findAll(zh.strings[k] ?: "").map { it.value }.toList().sorted())
    // N3 composition, EN and zh-TW
    fun ago(r: Res, words: String) = String.format(r.strings["p10k_rel_ago"]!!, words)
    eq("EN 13 days ago", ago(en, unit(en, "p10k_unit_d", 13, true)), "13 days ago")
    eq("EN 1 day ago", ago(en, unit(en, "p10k_unit_d", 1, true)), "1 day ago")
    eq("EN 2 weeks ago", ago(en, unit(en, "p10k_unit_wk", 2, true)), "2 weeks ago")
    eq("EN 1 minute ago", ago(en, unit(en, "p10k_unit_min", 1, true)), "1 minute ago")
    eq("EN 1 year, 2 months ago", ago(en, String.format(en.strings["p10k_rel_two"]!!, unit(en, "p10k_unit_y", 1, true),
        unit(en, "p10k_unit_mo", 2, true))), "1 year, 2 months ago")
    eq("zh 13 天前", ago(zh, unit(zh, "p10k_unit_d", 13, false)), "13 天前")
    eq("zh 1 天前", ago(zh, unit(zh, "p10k_unit_d", 1, false)), "1 天前")
    eq("zh 2 週前", ago(zh, unit(zh, "p10k_unit_wk", 2, false)), "2 週前")
    eq("zh 1 年 2 個月前", ago(zh, String.format(zh.strings["p10k_rel_two"]!!, unit(zh, "p10k_unit_y", 1, false),
        unit(zh, "p10k_unit_mo", 2, false))), "1 年 2 個月前")
    eq("EN span 23 hours", unit(en, "p10k_unit_h", 23, true), "23 hours")
    eq("zh span 23 小時", unit(zh, "p10k_unit_h", 23, false), "23 小時")
    eq("EN just now", en.strings["p10k_rel_now"], "just now"); eq("zh 剛剛", zh.strings["p10k_rel_now"], "剛剛")
    eq("EN future", en.strings["p10k_rel_future"], "in the future"); eq("zh 時間在未來", zh.strings["p10k_rel_future"], "時間在未來")
    for ((k, q) in en.plurals) check("EN $k is full words (no 'd'/'wk'/'h' abbreviations)",
        !Regex("%d\\s*(d|wk|h|min|s|mo|y)\\b").containsMatchIn(q["other"]!!), q["other"]!!)
    // cl_a11y_join values (the A11y.join separator)
    fun a11yJoin(dir: String): String? {
        val t = File(resRoot, "$dir/strings.xml").readText()
        return Regex("<string name=\"cl_a11y_join\">([^<]*)</string>").find(t)?.groupValues?.get(1)
    }
    eq("cl_a11y_join EN", a11yJoin("values")?.removeSurrounding("\""), ", ")
    eq("cl_a11y_join zh", a11yJoin("values-zh-rTW"), "，")
}

// ---------------------------------------------------------------------------------------------------------- source checks
private fun sourceCases(src: File) {
    val tsp = File(src, "ui/common/TextSizePrefs.kt").readText()
    check("TextSizePrefs Size enum = contract",
        tsp.contains("enum class Size(val scale: Float) { FOLLOW(1.0f), LARGE(1.3f), LARGEST(2.0f) }"))
    for (sig in listOf("fun get(ctx: Context): Size", "fun set(ctx: Context, size: Size)",
            "fun effectiveScale(ctx: Context, systemScale: Float): Float", "fun generation(ctx: Context): Int"))
        check("TextSizePrefs has `$sig`", tsp.contains(sig))
    check("TextSizePrefs.effective → KitRules.effectiveScale(floor)", tsp.contains("KitRules.effectiveScale(systemScale, floor(size))"))
    check("TextSizePrefs.overrideScale → KitRules.overrideScale(floor)", tsp.contains("KitRules.overrideScale(systemScale, floor(size))"))
    check("TextSizePrefs FOLLOW = no floor", tsp.contains("if (size == Size.FOLLOW) KitRules.NO_FLOOR else size.scale"))
    check("TextSizePrefs.effectiveScale(ctx) → effective(get(ctx))", tsp.contains("effective(systemScale, get(ctx))"))
    check("TextSizePrefs private prefs", tsp.contains("Context.MODE_PRIVATE"))
    val base = File(src, "ui/common/BaseActivity.kt").readText()
    check("BaseActivity applies the override fontScale", Regex("fontScale\\s*=").containsMatchIn(base) && base.contains("TextSizePrefs"))
    check("BaseActivity recreates on a Text size generation change", base.contains("TextSizePrefs.generation"))
    val fmt = File(src, "ui/common/Fmt.kt").readText()
    // Fmt.ago's thresholds = KitRules.agoBucket's (the twin must say the same time as the visible text)
    val agoBody = fmt.substringAfter("fun ago(").substringBefore("fun agoA11y(")
    for (t in listOf("m < 1 ->", "m < 60 ->", "m < 60 * 24 ->", "m < 60 * 24 * 14 ->"))
        check("Fmt.ago bucket `$t` (= KitRules.agoBucket)", agoBody.contains(t))
    check("Fmt.agoWords uses KitRules.agoBucket", fmt.contains("KitRules.agoBucket(now - atMs)"))
    check("Fmt.spanWords uses KitRules.spanBucket", fmt.contains("KitRules.spanBucket(ms)"))
    val a11y = File(src, "ui/common/A11y.kt").readText()
    check("A11y.join uses cl_a11y_join", a11y.contains("R.string.cl_a11y_join") && a11y.contains("KitRules.join("))
    val stage = File(src, "ui/kit/Stage.kt").readText()
    check("ActionRow stacks via KitRules.stackActions", stage.contains("KitRules.stackActions("))
    val nav = File(src, "ui/kit/Nav.kt").readText()
    check("EmptyState N16 via KitRules.emptyBodyStart", nav.contains("KitRules.emptyBodyStart("))
    check("EmptyState NIT 1 scroller z", nav.contains("sv.translationZ"))
}

// ---------------------------------------------------------------------------------------------------------- home10-R1
/**
 * home10-R1 (applied by kit10 15:42, check by kit10b): the CHANNEL_REFUSED connect card says the server refused the
 * terminal after sign-in (p10h_err_channel_refused_connect_b); Test-route rows keep Files' cn_err_channel_refused.
 */
private fun channelRefusedCases(resRoot: File, src: File) {
    val fmt = File(src, "ui/common/Fmt.kt").readText()
    val arm = fmt.substringAfter("ErrorCard.CHANNEL_REFUSED ->", "").substringBefore("ErrorAction.RETRY)")
    check("R1 Fmt CHANNEL_REFUSED arm found", arm.isNotEmpty())
    check("R1 connect body = p10h_err_channel_refused_connect_b, Test-route row = cn_err_channel_refused",
        arm.contains("if (testRow) R.string.cn_err_channel_refused else R.string.p10h_err_channel_refused_connect_b"), arm.trim())
    check("R1 title unchanged (cl_err_channel_refused_t)", arm.contains("R.string.cl_err_channel_refused_t"))
    check("R1 connect path passes testRow = false", fmt.contains("cardText(ctx, it, h, testRow = false)"))
    check("R1 Test-route path passes testRow = true", fmt.contains("cardText(ctx, it, h, testRow = true)"))
    fun rx(k: String) = Regex("<string name=\"$k\"[^>]*>([^<]+)</string>")
    for (dir in listOf("values", "values-zh-rTW")) {
        val all = File(resRoot, dir).listFiles { f -> f.name.endsWith(".xml") }!!.joinToString("\n") { it.readText() }
        for (k in listOf("p10h_err_channel_refused_connect_b", "cn_err_channel_refused", "cl_err_channel_refused_t"))
            eq("R1 $dir $k defined once", rx(k).findAll(all).count(), 1)
        val body = rx("p10h_err_channel_refused_connect_b").find(all)?.groupValues?.get(1) ?: ""
        check("R1 $dir connect body has no format args", body.isNotBlank() && !body.contains("%"), body)
        check("R1 $dir connect body names MaxSessions", body.contains("MaxSessions"), body)
    }
}

fun main() {
    val res = File(System.getProperty("kit10.res") ?: "app/src/main/res")
    val src = File(System.getProperty("kit10.src") ?: "app/src/main/java/com/lulabs/consolu")
    val groups = listOf<Pair<String, () -> Unit>>("scale" to ::scaleCases, "join" to ::joinCases, "layout" to ::layoutCases,
        "buckets" to ::bucketCases, "resources" to { resourceCases(res) }, "source" to { sourceCases(src) },
        "home10-R1" to { channelRefusedCases(res, src) })
    for ((name, f) in groups) {
        val p0 = pass; val f0 = fail
        try { f() } catch (t: Throwable) { fail++; failures.add("$name threw ${t.javaClass.simpleName}: ${t.message}") }
        println("  $name: ${pass - p0} pass, ${fail - f0} fail")
    }
    for (x in failures) println("FAIL $x")
    println("KitRulesTest: ${pass + fail} checks, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
