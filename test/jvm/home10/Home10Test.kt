package com.lulabs.consolu.home10

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.ws.GlanceLine
import com.lulabs.consolu.ui.glance.GlanceFmt
import com.lulabs.consolu.ui.glance.GlanceWords
import com.lulabs.consolu.ui.glance.HostLine
import com.lulabs.consolu.ui.hosts.HostSearch
import com.lulabs.consolu.ui.workspace.ReconnectNote
import com.lulabs.consolu.ui.workspace.ReconnectNote.Kind as K
import com.lulabs.consolu.ui.workspace.ReconnectNote.Step as S
import java.io.File
import java.util.Locale

/*
 * Consolu 1.0 lane home10 — pure-JVM suite (no JUnit; tools/home10_test.sh):
 *  - HostSearch: label / address / user / user@host / group / tag / Access host; case-insensitive, trimmed (ASCII + U+3000),
 *    words AND-ed, NFKC (full-width input), CJK labels, ROOT lowercase under a Turkish default locale; pinHeader rule.
 *  - HostLine.warnSpan (N7): only the warn words are tinted; none when the line is quiet.
 *  - GlanceFmt.captionCommand: `-- 'name'` glued with U+00A0; the plain command is unchanged otherwise.
 *  - ReconnectNote (M12): step() and kind() rules.
 *  - p10h_strings.xml: EN = zh-TW keys + placeholders; zh uses 「・」/「，」, never an ASCII ", ".
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun <T> eq(name: String, want: T, got: T) = check(name, want == got) { "want <$want> got <$got>" }

private fun host(id: String, name: String, hostname: String, user: String, group: String? = null, tags: List<String> = emptyList(),
                 route: Route = Route.Direct, port: Int = 22) =
    Host(id = id, name = name, hostname = hostname, port = port, username = user, group = group, tags = tags, route = route)

private fun searchTests() {
    val web = host("1", "Web prod", "web1.example.com", "ubuntu", group = "Work", tags = listOf("prod", "nginx"))
    val nas = host("2", "家裡的 NAS", "192.0.2.10", "admin", tags = listOf("家用"))
    val bare = host("3", "", "db.example.net", "postgres", port = 2222)
    val all = listOf(web, nas, bare)
    fun ids(q: String) = all.filter { HostSearch.matches(it, q) }.map { it.id }
    eq("search: empty query = all", listOf("1", "2", "3"), ids(""))
    eq("search: blank query = all", listOf("1", "2", "3"), ids("   "))
    eq("search: label, case-insensitive", listOf("1"), ids("WEB PROD"))
    eq("search: host name", listOf("1"), ids("web1.EXAMPLE"))
    eq("search: user", listOf("3"), ids("postgres"))
    eq("search: user@host", listOf("1"), ids("ubuntu@web1"))
    eq("search: address with port", listOf("3"), ids(":2222"))
    eq("search: group", listOf("1"), ids("work"))
    eq("search: tag", listOf("1"), ids("nginx"))
    eq("search: CJK label", listOf("2"), ids("家裡"))
    eq("search: CJK tag", listOf("2"), ids("家用"))
    eq("search: trimmed (ASCII + ideographic spaces)", listOf("2"), ids(" \u3000NAS\u3000 "))
    eq("search: full-width input (NFKC)", listOf("2"), ids("ＮＡＳ"))
    eq("search: full-width digits (NFKC)", listOf("2"), ids("１９２．０"))
    eq("search: words are AND-ed", listOf("1"), ids("prod ubuntu"))
    eq("search: words AND-ed, one misses", emptyList<String>(), ids("prod postgres"))
    eq("search: words split on U+3000 too", listOf("1"), ids("prod\u3000nginx"))
    eq("search: no match", emptyList<String>(), ids("zzz"))
    val cf = host("4", "edge", "localhost", "me", route = Route.CloudflareAccess(accessHostname = "ssh.example.org",
        auth = com.lulabs.consolu.core.model.AccessAuth.BrowserSignIn))
    check("search: Cloudflare Access host name", HostSearch.matches(cf, "ssh.example"))
    val prev = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
        val i = host("5", "IRIS", "iris.example", "root")
        check("search: ROOT lowercase under a Turkish default locale (I → i, not ı)", HostSearch.matches(i, "iris"))
    } finally { Locale.setDefault(prev) }
    // The pin rule (A2 in the lane file).
    check("pin: portrait phone, default text", HostSearch.pinHeader(870, 1.0f))
    check("pin: portrait phone, Largest 2.0x", HostSearch.pinHeader(870, 2.0f))
    check("pin: 360x640 phone, Largest 2.0x", HostSearch.pinHeader(640, 2.0f))
    check("pin: landscape (393 dp tall) → scroll-away", !HostSearch.pinHeader(393, 1.0f))
    check("pin: 500 dp tall at 2.0x → scroll-away", !HostSearch.pinHeader(500, 2.0f))
    check("pin: NaN / <1 font scale treated as 1", HostSearch.pinHeader(700, Float.NaN) && HostSearch.pinHeader(700, 0.85f))
    // UX10-17 (home10b): the OPEN NOW strip only when it adds something.
    check("open-now: 1 host + its connected session → no strip", !HostSearch.openNowCard(listOf("h1"), true, listOf("h1")))
    check("open-now: 3 hosts, 2 connected, all listed → no strip", !HostSearch.openNowCard(listOf("h1", "h3"), true, listOf("h1", "h2", "h3")))
    check("open-now: 4 hosts (rows may be off screen) → strip", HostSearch.openNowCard(listOf("h1"), true, listOf("h1", "h2", "h3", "h4")))
    check("open-now: a reconnecting session → strip (it spells the state out)", HostSearch.openNowCard(listOf("h1"), false, listOf("h1")))
    check("open-now: a quick-connect session (not a row) → strip", HostSearch.openNowCard(listOf("quick-x"), true, listOf("h1")))
    check("open-now: no live session → no strip", !HostSearch.openNowCard(emptyList(), true, listOf("h1")))
}

private val EN_WORDS = GlanceWords("load %s", "mem %s", "disk %s", "up %s", " · ", "%d failed", "disk %d%% full", "%d%%", "%d d", "%d h",
    "%d min", "%d s", "—")
private val ZH_WORDS = GlanceWords("負載 %s", "記憶體 %s", "磁碟 %s", "運作 %s", "・", "%d 個失敗", "磁碟 %d%% 滿", "%d%%", "%d 天", "%d 小時",
    "%d 分", "%d 秒", "—")

private fun spanTests() {
    for ((lang, w) in listOf("en" to EN_WORDS, "zh" to ZH_WORDS)) {
        val quiet = GlanceLine(0.42, 61, 72, 1_036_800, 0)
        for (v in HostLine.variants(quiet, w)) eq("N7 $lang: quiet line has no warn span ($v)", 0, HostLine.warnSpan(quiet, w, v))
        val disk = GlanceLine(0.42, 61, 93, 1_036_800, 0)
        val head = String.format(Locale.ROOT, w.diskFull, 93)
        for (v in HostLine.variants(disk, w)) {
            val n = HostLine.warnSpan(disk, w, v)
            eq("N7 $lang: disk warn span = the warn word only ($v)", head, v.substring(0, n))
            check("N7 $lang: values after the span stay outside it ($v)", n < v.length || v == head) { "n=$n len=${v.length}" }
        }
        val both = GlanceLine(1.5, 40, 95, 3_600, 2)
        val head2 = String.format(Locale.ROOT, w.failed, 2) + w.sep + String.format(Locale.ROOT, w.diskFull, 95)
        for (v in HostLine.variants(both, w)) eq("N7 $lang: failed + disk span ($v)", head2, v.substring(0, HostLine.warnSpan(both, w, v)))
        eq("N7 $lang: a variant without the warn head → no span", 0, HostLine.warnSpan(both, w, "load 1.50"))
    }
}

private fun captionTests() {
    eq("caption: unit", "sudo systemctl restart --\u00A0'nginx.service'", GlanceFmt.captionCommand("sudo systemctl restart -- 'nginx.service'"))
    eq("caption: container", "docker restart --\u00A0'web-1'", GlanceFmt.captionCommand("docker restart -- 'web-1'"))
    eq("caption: no `-- ` → unchanged", "ls -la", GlanceFmt.captionCommand("ls -la"))
    check("caption: no plain space left between -- and the name", !GlanceFmt.captionCommand("docker restart -- 'a'").contains("-- '"))
}

private fun noteTests() {
    eq("M12: first connect (0 reconnects) → nothing", S.NONE, ReconnectNote.step(0, 0, connected = true, shellEnded = false, onScreen = true))
    eq("M12: automatic reconnect, on screen → show", S.SHOW, ReconnectNote.step(1, 0, true, false, true))
    eq("M12: already noted → nothing", S.NONE, ReconnectNote.step(1, 1, true, false, true))
    eq("M12: second reconnect → show again", S.SHOW, ReconnectNote.step(2, 1, true, false, true))
    eq("M12: still reconnecting → wait", S.WAIT, ReconnectNote.step(1, 0, false, false, true))
    eq("M12: screen away (editor in front) → wait for resume", S.WAIT, ReconnectNote.step(1, 0, true, false, false))
    eq("M12: came back without a shell → mark only", S.MARK_ONLY, ReconnectNote.step(1, 0, true, true, true))
    eq("M12: without a shell, away → mark only", S.MARK_ONLY, ReconnectNote.step(1, 0, true, true, false))
    eq("M12: kind new shell", K.NEW_SHELL, ReconnectNote.kind(tmux = false, pathChanged = false))
    eq("M12: kind tmux", K.TMUX, ReconnectNote.kind(tmux = true, pathChanged = false))
    eq("M12: kind path + shell", K.PATH_NEW_SHELL, ReconnectNote.kind(tmux = false, pathChanged = true))
    eq("M12: kind path + tmux", K.PATH_TMUX, ReconnectNote.kind(tmux = true, pathChanged = true))
    check("M12: shown ~3 s before the a11y timeout stretch", ReconnectNote.SHOW_MS in 2_500L..4_000L)
}

private val STRING_RE = Regex("<string name=\"([a-z0-9_]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
private val PH_RE = Regex("%(\\d+\\$)?[sd]")

private fun strings(f: File): Map<String, String> = STRING_RE.findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }

private fun xmlTests(res: File) {
    val en = strings(File(res, "values/p10h_strings.xml"))
    val zh = strings(File(res, "values-zh-rTW/p10h_strings.xml"))
    check("p10h: has strings", en.isNotEmpty()) { "none in ${res.path}" }
    eq("p10h: EN = zh-TW keys", en.keys.sorted(), zh.keys.sorted())
    for ((k, v) in en) eq("p10h: $k placeholders EN = zh", PH_RE.findAll(v).map { it.value }.sorted().toList(),
        PH_RE.findAll(zh[k] ?: "").map { it.value }.sorted().toList())
    for ((k, v) in zh) {
        check("p10h zh: $k has no ASCII \", \" join", !v.contains(", ")) { v }
        check("p10h zh: $k has no ASCII \" · \" separator", !v.contains(" · ")) { v }
    }
    check("p10h: reconnect note EN names the new shell", en["p10h_ws_reconnected_shell"]?.contains("new shell") == true)
    check("p10h: reconnect note zh names the new shell", zh["p10h_ws_reconnected_shell"]?.contains("新的 shell") == true)
}

fun main(args: Array<String>) {
    val res = File(System.getProperty("p10h.res") ?: (args.firstOrNull() ?: "app/src/main/res"))
    Locale.setDefault(Locale.GERMANY)
    searchTests()
    spanTests()
    captionTests()
    noteTests()
    xmlTests(res)
    println("home10: $passed passed, $failed failed")
    if (failed > 0) System.exit(1)
}
