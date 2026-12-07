package com.lulabs.consolu.ui.glance

import com.lulabs.consolu.core.ws.GlanceLine
import java.io.File
import java.util.Locale

/*
 * Consolu 1.2.36 lane C71-B — fix98 (NEXT_POST_1.0 vc43b observation 「2  個失敗」 / 「磁碟  85%」 wide gaps on the Hosts card's
 * mono line). No JUnit; tools/fix98_test.sh. HostLine.cjkGaps(s) = the spaces the view shrinks (ScaleXSpan GAP_SCALE):
 * exactly the spaces that touch a CJK character, on every variant of the shipped zh-TW line (p5g XML), none on the EN line,
 * never an ASCII–ASCII space; the line text itself (what TalkBack and the fit measure read) is unchanged.
 * The font-model numbers (0.60 em → 0.24 em vs 0.22 em proportional) are tools/fix98_monogap.py's.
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

private fun cjk(c: Char) = c in '\u2E80'..'\u9FFF' || c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF' || c in '\uF900'..'\uFAFF'

/** Independent oracle: every space with a CJK neighbour. */
private fun oracle(s: String): List<Int> = s.indices.filter { i ->
    s[i] == ' ' && ((i > 0 && cjk(s[i - 1])) || (i + 1 < s.length && cjk(s[i + 1])))
}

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
    // [new] the exact gaps on the vc43b line
    val f2 = HostLine.full(lines[1].second, zh)
    check("[new] vc43b line text unchanged", f2 == "2 個失敗・負載 1.50・記憶體 40%・磁碟 85%・運作 2 小時") { f2 }
    val g = HostLine.cjkGaps(f2).toList()
    check("[new] vc43b gaps = the 6 CJK-side spaces", g == listOf(1, 8, 17, 24, 31, 33)) { "$g in <$f2>" }
    check("[new] every gap is a space", g.all { f2[it] == ' ' })
    var zhVariants = 0
    var zhGaps = 0
    for ((name, l) in lines) {
        for (v in HostLine.variants(l, zh)) {
            zhVariants++
            val got = HostLine.cjkGaps(v).toList()
            zhGaps += got.size
            check("[new] zh $name <$v>: gaps = oracle", got == oracle(v)) { "$got vs ${oracle(v)}" }
            check("[new] zh $name <$v>: every space is CJK-side", got.size == v.count { it == ' ' }) { "$got" }
        }
        for (v in HostLine.variants(l, en)) {
            check("[new] en $name <$v>: no gap scaled", HostLine.cjkGaps(v).isEmpty())
        }
    }
    check("[new] zh variants covered", zhVariants >= 10 && zhGaps >= 20) { "variants=$zhVariants gaps=$zhGaps" }
    // edge cases
    check("[new] ASCII-ASCII space never scaled", HostLine.cjkGaps("load 0.42 · mem 61%").isEmpty())
    check("[new] mixed: only the CJK side", HostLine.cjkGaps("a b 碟 9 c").toList() == listOf(3, 5))
    check("[new] start / end / empty", HostLine.cjkGaps(" 碟 ").toList() == listOf(0, 2) && HostLine.cjkGaps("").isEmpty())
    check("[new] full-width separator has no space", HostLine.cjkGaps("61%・磁碟").isEmpty())
    check("[new] GAP_SCALE = 0.4 (tools/fix98_monogap.py's model)", HostLine.GAP_SCALE == 0.4f)
    // carried: the warn span still covers the warn words (home10 N7) on the vc43b line
    val warn = HostLine.warnSpan(lines[1].second, zh, f2)
    check("warn span unchanged: 「2 個失敗」", warn == String.format(Locale.ROOT, zh.failed, 2).length) { "$warn" }
    println("SUMMARY fix98 $passed passed, $failed failed")
    if (failed > 0) System.exit(1)
}
