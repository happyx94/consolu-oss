package com.lulabs.consolu.ui.glance

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.core.ws.GlanceLine
import com.lulabs.consolu.ui.edit.SelLog
import com.lulabs.consolu.ui.edit.recent.RecentRules
import java.io.File
import java.lang.Character.UnicodeBlock

/*
 * Consolu 1.2.37 lane C72-B — fix99. No JUnit; tools/fix99_test.sh.
 *  A. rev-vc83 NIT-3: HostLine.pickFit picks by the width AS DRAWN (cjkGaps spaces scaled by GAP_SCALE). Width model: the
 *     card's mono face, ASCII = 0.60 em, a CJK / full-width char = 1.00 em (the CJK fallback face), a scaled gap =
 *     0.60 × GAP_SCALE em (tools/fix98_monogap.py's numbers). Checked on every shipped EN + zh-TW variant (p5g XML) at
 *     every available width 1..1200 px (em = 34.375 px: 12.5 sp × 2.75 on the test phone-class screen).
 *  B. rev-vc83 NIT-4: HostLine's CJK test after the duplicate range went, against an oracle built from Java's own
 *     Unicode block names (not from production's ranges), over all 65,536 BMP chars through cjkGaps(" " + c).
 *  C. phone report 1.2.36 row 12: SelLog's `sel:` lines (format, never text, rate cap, skipped count).
 *  D. dev-emu-vc42 N-2: RecentRules.noteOpen keeps a listed file's time on a restored tab's open.
 *  E. 1.2.37 C72-F (rev-vc84 NIT-1): EditorActivity.kt source rows (-Dfix99.editor): the process-death launch tab is
 *     marked restored; the two restore paths and onOpened's read-and-clear are unchanged.
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun res(dir: String, name: String): String {
    val f = File(System.getProperty("p5g.res"), "$dir/p5g_strings.xml").readText()
    val m = Regex("<string name=\"$name\">(.*?)</string>").find(f) ?: error("no $name in $dir")
    var v = m.groupValues[1]
    if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
    return v.replace("\\'", "'")
}

private fun words(dir: String) = GlanceWords(
    res(dir, "p5g_line_load"), res(dir, "p5g_line_mem"), res(dir, "p5g_line_disk"), res(dir, "p5g_line_up"),
    res(dir, "p5g_line_sep"), res(dir, "p5g_line_failed"), res(dir, "p5g_line_disk_full"), res(dir, "p5g_line_pct"),
    res(dir, "p5g_line_days"), res(dir, "p5g_line_hours"), res(dir, "p5g_line_mins"), res(dir, "p5g_line_secs"), "—")

/** Blocks CJK text is drawn from (the line's words, units and full-width marks). Names, not code point ranges. */
private val CJK_BLOCKS = setOf(
    UnicodeBlock.CJK_RADICALS_SUPPLEMENT, UnicodeBlock.KANGXI_RADICALS, UnicodeBlock.IDEOGRAPHIC_DESCRIPTION_CHARACTERS,
    UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION, UnicodeBlock.HIRAGANA, UnicodeBlock.KATAKANA, UnicodeBlock.BOPOMOFO,
    UnicodeBlock.HANGUL_COMPATIBILITY_JAMO, UnicodeBlock.KANBUN, UnicodeBlock.BOPOMOFO_EXTENDED, UnicodeBlock.CJK_STROKES,
    UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS, UnicodeBlock.ENCLOSED_CJK_LETTERS_AND_MONTHS, UnicodeBlock.CJK_COMPATIBILITY,
    UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A, UnicodeBlock.YIJING_HEXAGRAM_SYMBOLS, UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
    UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS, UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS,
)

private const val EM = 34.375f
private fun wide(c: Char) = UnicodeBlock.of(c) in CJK_BLOCKS && !(c in '\uFF61'..'\uFFDC') // half-width forms stay narrow

/** Width as drawn: gaps scaled (what the view now measures). */
private fun drawn(s: String): Float {
    val gaps = HostLine.cjkGaps(s).toHashSet()
    var w = 0f
    for ((i, c) in s.withIndex()) w += when { i in gaps -> 0.60f * HostLine.GAP_SCALE; wide(c) -> 1.0f; else -> 0.60f } * EM
    return w
}
/** Width of the plain text (what vc83 measured). */
private fun plain(s: String): Float = s.sumOf { (if (wide(it)) 1.0 else 0.60) * EM.toDouble() }.toFloat()

fun main() {
    val zh = words("values-zh-rTW")
    val en = words("values")
    val lines = listOf(
        "quiet" to GlanceLine(0.42, 61, 72, 1_036_800, 0),
        "failed2" to GlanceLine(1.5, 40, 85, 7_200, 2),
        "diskfull" to GlanceLine(0.42, 61, 93, 1_036_800, 0),
        "both" to GlanceLine(3.1, 88, 97, 59, 5),
        "mins" to GlanceLine(null, null, null, 600, null),
    )
    // ---- A. pickFit
    check("[new] empty -> null", HostLine.pickFit(emptyList(), 100) { 0f } == null)
    check("[new] avail <= 0 -> first", HostLine.pickFit(listOf("aaaa", "a"), 0) { 1e9f } == "aaaa" && HostLine.pickFit(listOf("aaaa", "a"), -5) { 1e9f } == "aaaa")
    check("[new] nothing fits -> last", HostLine.pickFit(listOf("aaaa", "aa"), 10) { 100f } == "aa")
    check("[new] exact fit counts", HostLine.pickFit(listOf("aaaa", "aa"), 40) { it.length * 10f } == "aaaa")
    var zhLonger = 0; var zhCases = 0; var enSame = 0; var enCases = 0; var over = 0; var shorter = 0
    for ((name, l) in lines) {
        for ((lang, w) in listOf("zh" to zh, "en" to en)) {
            val vs = HostLine.variants(l, w)
            for (avail in 1..1200) {
                val now = HostLine.pickFit(vs, avail) { drawn(it) }!!
                val old = vs.firstOrNull { plain(it) <= avail } ?: vs.last()
                val iNow = vs.indexOf(now); val iOld = vs.indexOf(old)
                if (drawn(now) > avail && now != vs.last()) over++
                if (iNow > iOld) shorter++
                if (lang == "zh") { zhCases++; if (iNow < iOld) zhLonger++ } else { enCases++; if (now == old) enSame++ }
            }
            check("[new] $lang $name: pick never wider than avail (unless the last, ellipsized)", over == 0) { "over=$over" }
        }
    }
    check("[new] never a shorter variant than vc83 at any width", shorter == 0) { "shorter=$shorter" }
    check("[new] EN picks unchanged at every width (no gaps)", enSame == enCases) { "$enSame/$enCases" }
    check("[new] zh picks a LONGER variant than vc83 at some widths", zhLonger > 0) { "zhLonger=$zhLonger of $zhCases" }
    println("pickFit: zh longer at $zhLonger of $zhCases (line, width) cases; EN same $enSame/$enCases")
    // the vc43b line at a width where only the shrunk text fits
    val f2 = HostLine.variants(lines[1].second, zh)
    val a = Math.ceil(drawn(f2[0]).toDouble()).toInt()
    check("[new] vc43b full line fits by its drawn width (${"%.1f".format(drawn(f2[0]))} <= $a < plain ${"%.1f".format(plain(f2[0]))})",
        HostLine.pickFit(f2, a) { drawn(it) } == f2[0] && plain(f2[0]) > a)
    // ---- B. CJK membership vs the Unicode-block oracle, all BMP chars
    var agree = 0; var unassigned = 0; var differ = 0; val firstDiffs = ArrayList<String>()
    for (cp in 0..0xFFFF) {
        val c = cp.toChar()
        if (c == ' ') continue
        val prod = HostLine.cjkGaps(" $c").isNotEmpty()
        val blk = UnicodeBlock.of(c)
        if (blk == null) { unassigned++; continue } // no block: no oracle answer (e.g. 2FE0–2FEF)
        val want = blk in CJK_BLOCKS
        if (prod == want) agree++ else { differ++; if (firstDiffs.size < 5) firstDiffs.add("U+%04X %s prod=%s".format(cp, blk, prod)) }
    }
    check("[new] cjk membership = Unicode-block oracle on every assigned BMP char", differ == 0) { "differ=$differ $firstDiffs" }
    println("cjk oracle: $agree agree, $differ differ, $unassigned without a block (not judged)")
    check("[new] 3000–303F still CJK (the removed duplicate)", (0x3000..0x303F).all { HostLine.cjkGaps(" " + it.toChar()).isNotEmpty() })
    // ---- C. SelLog
    val s = SelLog()
    val l1 = s.line(6, 10, "dbl", true, false, 1, 3, 1000L)
    check("[new] sel line format", l1 == "sel: from=6 to=10 via=dbl ro=true tab=3") { "$l1" }
    check("[new] sel none", s.line(0, 0, "dbl", true, true, 1, null, 1001L) == "sel: none via=dbl ro=true")
    check("[new] unknown via -> other, negative offsets clamped", s.line(-4, 7, "evil text", false, false, 2, null, 1002L) == "sel: from=0 to=7 via=other ro=false n=2")
    s.line(1, 2, "key", false, false, 1, null, 1003L); s.line(1, 3, "key", false, false, 1, null, 1004L) // 5 in this second
    check("[new] 6th line within a second dropped", s.line(1, 4, "key", false, false, 1, null, 1005L) == null && s.skipped == 1)
    val after = s.line(1, 5, "long", false, false, 1, null, 2001L)
    check("[new] next line after the window says skipped=1", after == "sel: from=1 to=5 via=long ro=false skipped=1" && s.skipped == 0) { "$after" }
    check("[new] sel lines carry only digits / fixed words", listOfNotNull(l1, after).all { Regex("^sel: [a-z0-9=_ ]+$").matches(it) })
    // ---- D. RecentRules.noteOpen
    val r = RecentFiles()
    r.add("h", "/a", 100L); r.add("h", "/b", 200L); r.add("h", "/c", 300L)
    RecentRules.noteOpen(r, "h", "/a", 900L, false, true)
    check("[new] restored open keeps a listed file's time", r.list("h") == listOf("/c" to 300L, "/b" to 200L, "/a" to 100L)) { "${r.list("h")}" }
    RecentRules.noteOpen(r, "h", "/b", 901L, true, true)
    check("[new] restored open updates the root mode only", r.isRoot("h", "/b") && r.list("h")[1] == ("/b" to 200L))
    RecentRules.noteOpen(r, "h", "/new", 902L, false, true)
    check("[new] restored open of an unlisted file adds it now", r.list("h").first() == ("/new" to 902L))
    RecentRules.noteOpen(r, "h", "/a", 950L, false, false)
    check("carried: a user's open moves it to the top", r.list("h").first() == ("/a" to 950L))
    // ---- E. 1.2.37 C72-F (rev-vc84 NIT-1): source rows on EditorActivity.kt (an Activity can't run on the JVM here)
    val edPath = System.getProperty("fix99.editor")
    if (edPath != null) {
        val ed = File(edPath).readLines()
        val i = ed.indexOfFirst { it.contains("val t = newTab(sid, hostId, path, asRoot, line0, col0, len0)") }
        val near = if (i < 0) "" else ed.subList(i, minOf(ed.size, i + 4)).joinToString("\n")
        val listAt = ed.indexOfFirst { it.contains("savedInstanceState?.let { restoreTabList(it) }") }
        check("[new] process-death launch tab is marked restored (no Recent re-stamp)",
            i >= 0 && (Regex("""\.also \{ if \(savedInstanceState != null\) it\.restored = true \}""").containsMatchIn(near)
                // 1.2.45 C80-B (F2): the same process-death signal now goes through RecentRules.launchRestored (fix105 T rows)
                || Regex("""\.also \{ it\.restored = RecentRules\.launchRestored\(savedInstanceState != null, """).containsMatchIn(near))
                && listAt > i) { "launch line ${i + 1}, restoreTabList line ${listAt + 1}" }
        check("carried: restoreTabList + restoreTabSet tabs are marked restored",
            ed.count { it.contains("newTab(") && it.contains("it.restored = true") && it.contains("it.lastUsed = 0L") } == 2)
        val k = ed.indexOfFirst { it.contains("val keepTime = cur.restored") }
        check("carried: onOpened reads + clears restored once", k >= 0 && ed[k + 1].trim() == "cur.restored = false"
            && ed.count { it.contains("keepTime = cur.restored") } == 1)
        println("editor source: ${ed.size} lines, launch newTab at line ${i + 1}")
    } else println("editor source: not given (group E skipped)")
    println("SUMMARY fix99 $passed passed, $failed failed")
    if (failed > 0) System.exit(1)
}
