// Lu Labs — Consolu 1.2, lane misc12 (coordinator C31): JVM tests for the 1.2 LATER items + private-network hints (→ 1.2.0 vc47).
// Phase 1 (this file, run by tools/misc12_test.sh): pure rules (no android.*; the script gates that), compiled with
// core/net/PrivateNetHint.kt, ui/sessions/SessionCardRules.kt, core/sftp/{RemoteFs,SftpPaths}.kt and ui/files/model/*.kt;
// plus code shapes of the call sites and the strings, read by path:
//   -Dmisc12.src=app/src/main/java   -Dmisc12.res=app/src/main/res   -Dmisc12.test=test/jvm
// Groups: 1 classify · 2 hint · 3 failure · 4 o1 (O-1 rule) · 5 count (UX10-15) · 6 shapes · 7 strings · 8 closed (Step 0 items)
// Phase 2 (registry/Misc12RegistryTest.kt): the core_test flake on a real SessionRegistry.
package com.lulabs.consolu.misc12

import com.lulabs.consolu.core.net.PrivateNetHint
import com.lulabs.consolu.core.net.PrivateNetHint.Failure
import com.lulabs.consolu.core.net.PrivateNetHint.Hint
import com.lulabs.consolu.core.net.PrivateNetHint.Kind
import com.lulabs.consolu.core.net.PrivateNetHint.Link
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.ui.files.model.Listing
import com.lulabs.consolu.ui.files.model.SortSpec
import com.lulabs.consolu.ui.sessions.SessionCardRules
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

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

private fun entry(name: String, type: EntryType = EntryType.FILE, linkTo: EntryType? = null) =
    RemoteEntry(name, "/d/$name", type, 1, 0, 0, 0, 0, linkTargetType = linkTo)

private fun strings(res: File, dir: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val re = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    File(res, "$dir/strings.xml").readText().let { t -> re.findAll(t).forEach { out[it.groupValues[1]] = it.groupValues[2] } }
    return out
}

fun main() {
    val src = File(System.getProperty("misc12.src") ?: "app/src/main/java")
    val res = File(System.getProperty("misc12.res") ?: "app/src/main/res")
    val testDir = File(System.getProperty("misc12.test") ?: "test/jvm")

    // ------------------------------------------------------------------------------------------------ 1 classify
    group = "classify"
    val ts = listOf("100.64.0.1", "100.100.100.100", "100.127.255.254", "100.101.2.3:22", "fd7a:115c:a1e0::1",
        "fd7a:115c:a1e0:ab12:4843:cd96:6258:b240", "[fd7a:115c:a1e0::53]", "[fd7a:115c:a1e0::53]:2222", "box.tail1234.ts.net",
        "BOX.Tail1234.TS.NET", "box.tail1234.ts.net.", " pi.tailnet-abc.ts.net ", "box.tail1234.ts.net:22")
    for (t in ts) eq("tailscale: $t", PrivateNetHint.classify(t), Kind.TAILSCALE)
    val priv = listOf("10.0.0.5", "10.255.255.255", "172.16.0.1", "172.31.255.1", "192.168.1.20", "192.168.1.20:2222",
        "169.254.10.1", "fd00::1", "fc12:3456::9", "fe80::1", "fe80::1%wlan0", "[fe80::abcd%25eth0]", "::ffff:192.168.1.2",
        "nas.local", "router.lan", "pi.home.arpa", "build.internal", "NAS.LOCAL", "fd7a:115c:a1e1::1" /* ULA, not Tailscale's /48 */,
        "fe80::1%")
    for (t in priv) eq("private: $t", PrivateNetHint.classify(t), Kind.PRIVATE)
    val none = listOf("", " ", "8.8.8.8", "100.63.255.255", "100.128.0.1", "172.15.0.1", "172.32.0.1", "192.169.1.1",
        "11.0.0.1", "2001:db8::1", "2606:4700::1111", "example.com", "ssh.example.com", "localhost",
        "ts.net", ".ts.net", "local", ".local", "ts.net.example.com", "mylocal", "evil.local.example.com", "256.1.1.1",
        "1.2.3", "1.2.3.4.5", "01234.1.1.1", "::ffff:8.8.8.8", "1::2::3", "box_1", "a b.local", "[::1", "::1")
    for (t in none) eq("none: <$t>", PrivateNetHint.classify(t), Kind.NONE)
    eq("null target", PrivateNetHint.classify(null), Kind.NONE)
    eq("ipv6 parse :: full", PrivateNetHint.parseIpv6("::")?.toList(), List(8) { 0 })
    eq("ipv6 parse v4 tail", PrivateNetHint.parseIpv6("::ffff:10.0.0.1")?.toList(), listOf(0, 0, 0, 0, 0, 0xffff, 0x0a00, 0x0001))
    eq("ipv6 9 groups rejected", PrivateNetHint.parseIpv6("1:2:3:4:5:6:7:8:9"), null)
    eq("ipv6 7 groups no :: rejected", PrivateNetHint.parseIpv6("1:2:3:4:5:6:7"), null)
    eq("ipv4 leading zeros within 3 digits ok", PrivateNetHint.parseIpv4("010.0.0.1")?.toList(), listOf(10, 0, 0, 1))
    eq("normalize bracket+port", PrivateNetHint.normalize("[FE80::1%eth0]:22"), "fe80::1")

    // ------------------------------------------------------------------------------------------------ 2 hint
    group = "hint"
    for (f in listOf(Failure.CANT_REACH, Failure.TIMEOUT)) for (l in Link.values()) {
        eq("ts ip $f $l", PrivateNetHint.hint("100.88.1.2", f, l), Hint.TAILSCALE)
        eq("ts v6 $f $l", PrivateNetHint.hint("fd7a:115c:a1e0::7", f, l), Hint.TAILSCALE)
        eq("ts name $f $l", PrivateNetHint.hint("box.tail1.ts.net", f, l), Hint.TAILSCALE)
        eq("lan $f $l", PrivateNetHint.hint("192.168.0.9", f, l), if (l == Link.NOT_LOCAL) Hint.PRIVATE_NOT_ON_WIFI else Hint.PRIVATE)
        eq("local name $f $l", PrivateNetHint.hint("nas.local", f, l), if (l == Link.NOT_LOCAL) Hint.PRIVATE_NOT_ON_WIFI else Hint.PRIVATE)
        eq("public $f $l", PrivateNetHint.hint("203.0.113.9", f, l), null)
        eq("public name $f $l", PrivateNetHint.hint("ssh.example.com", f, l), null)
    }
    eq("ts.net DNS failure → tailscale (MagicDNS)", PrivateNetHint.hint("box.tail1.ts.net", Failure.DNS, Link.UNKNOWN), Hint.TAILSCALE)
    eq("ts IP DNS failure → none", PrivateNetHint.hint("100.88.1.2", Failure.DNS, Link.UNKNOWN), null)
    eq(".local DNS failure → none (card already says it)", PrivateNetHint.hint("nas.local", Failure.DNS, Link.NOT_LOCAL), null)
    for (t in listOf("100.88.1.2", "box.tail1.ts.net", "192.168.0.9", "nas.local", "8.8.8.8"))
        for (f in listOf(Failure.REFUSED, Failure.OTHER)) eq("no hint $t $f", PrivateNetHint.hint(t, f, Link.NOT_LOCAL), null)

    // ------------------------------------------------------------------------------------------------ 3 failure
    group = "failure"
    eq("code refused", PrivateNetHint.failureOf("UNREACHABLE", "refused"), Failure.REFUSED)
    eq("code unreachable", PrivateNetHint.failureOf("UNREACHABLE", "unreachable"), Failure.CANT_REACH)
    eq("code timeout", PrivateNetHint.failureOf("TIMEOUT", "timeout"), Failure.TIMEOUT)
    eq("code dns", PrivateNetHint.failureOf("DNS", "dns"), Failure.DNS)
    eq("code proxy → cause", PrivateNetHint.failureOf("UNREACHABLE", "proxy"), Failure.CANT_REACH)
    eq("cause TIMEOUT no code", PrivateNetHint.failureOf("TIMEOUT", null), Failure.TIMEOUT)
    eq("cause UNREACHABLE no code", PrivateNetHint.failureOf("UNREACHABLE", null), Failure.CANT_REACH)
    eq("cause DNS no code", PrivateNetHint.failureOf("DNS", null), Failure.DNS)
    eq("drop after connect with code timeout → other", PrivateNetHint.failureOf("CONNECTION_DROPPED", "timeout"), Failure.OTHER)
    eq("auth failed → other", PrivateNetHint.failureOf("AUTH_FAILED", null), Failure.OTHER)
    eq("network lost → other", PrivateNetHint.failureOf("NETWORK_LOST", "unreachable"), Failure.OTHER)
    eq("route row: no cause, code timeout", PrivateNetHint.failureOf(null, "timeout"), Failure.TIMEOUT)
    eq("route row: no cause, unknown code", PrivateNetHint.failureOf(null, "tls"), Failure.OTHER)
    eq("nothing", PrivateNetHint.failureOf(null, null), Failure.OTHER)
    // the names this maps must exist in FailureCause (service/SshConnector.kt) and the codes in core/net/NetTypes.kt
    val conn = read(src, "service/SshConnector.kt")
    for (n in listOf("TIMEOUT", "UNREACHABLE", "DNS", "CONNECTION_DROPPED")) check("FailureCause.$n exists", Regex("\\b$n\\(").containsMatchIn(conn))
    val types = read(src, "core/net/NetTypes.kt")
    for (c in listOf("\"dns\"", "\"refused\"", "\"unreachable\"", "\"timeout\"")) check("net code $c exists", types.contains("NetError($c"))

    // ------------------------------------------------------------------------------------------------ 4 o1
    group = "o1"
    fun o1(changed: Boolean, state: String, usesOld: Boolean, timer: Boolean) = SessionCardRules.oldSettingsHintFor(changed,
        connected = state == "C", connecting = state == "G", reconnecting = state == "R", attemptUsesOld = usesOld, retryScheduled = timer)
    for (s in listOf("C", "G")) for (u in listOf(true, false)) for (t in listOf(true, false)) {
        eq("old rule kept: $s changed u=$u t=$t", o1(true, s, u, t), SessionCardRules.oldSettingsHint(true, s == "C", s == "G"))
        eq("unchanged never: $s u=$u t=$t", o1(false, s, u, t), false)
    }
    eq("O-1: reconnecting, attempt on old fields, no timer → note", o1(true, "R", true, false), true)
    eq("reconnecting, retry on its timer (re-reads) → no note", o1(true, "R", true, true), false)
    eq("reconnecting, attempt already on new fields → no note", o1(true, "R", false, false), false)
    eq("reconnecting, unchanged → no note", o1(false, "R", true, false), false)
    eq("failed/disconnected → no note", o1(true, "F", true, false), false)

    // ------------------------------------------------------------------------------------------------ 5 count (UX10-15)
    group = "count"
    // The Files meta row counts what SFTP READDIR returned minus "." and ".." (SftpPaths.isSafeEntryName), hides dot
    // entries unless "Show hidden" is on and then appends "· N hidden"; symlinks (to files, folders or dangling) count.
    // That is `ls -A | wc -l` minus dot entries = `ls | wc -l` for ONE folder, hidden reported separately.
    for (n in listOf(".", "..", "", "a/b", "a\u0000b")) eq("READDIR drops <$n>", SftpPaths.isSafeEntryName(n), false)
    for (n in listOf(".vimrc", "...", "..x", "a b", "syntax.vim", "日本語.vim")) eq("READDIR keeps <$n>", SftpPaths.isSafeEntryName(n), true)
    val all = ArrayList<RemoteEntry>()
    for (i in 1..790) all.add(entry("f$i.vim"))
    all.add(entry("shared", EntryType.DIRECTORY))
    all.add(entry("link.vim", EntryType.SYMLINK, EntryType.FILE))
    all.add(entry("dangling.vim", EntryType.SYMLINK, null))
    all.add(entry(".hidden1")); all.add(entry(".hidden2", EntryType.DIRECTORY))
    val shown = Listing.view(all, SortSpec(), "", showHidden = false)
    val c = Listing.counts(all, shown)
    eq("shown = ls (no dot entries), symlinks + folders counted", c.shown, 793)
    eq("hidden reported separately", c.hidden, 2)
    val shownAll = Listing.view(all, SortSpec(), "", showHidden = true)
    eq("show hidden on = ls -A", Listing.counts(all, shownAll).shown, 795)
    eq("show hidden on → no hidden note", Listing.counts(all, shownAll).hidden, 0)
    eq("no dot entries → no hidden note (vim92/syntax case: 793 / 0)", Listing.counts(all.filter { !it.isHidden }, shown).hidden, 0)
    // Code shape: the meta row adds the hidden count, the listing log line is n = everything READDIR returned.
    val files = read(src, "ui/files/FilesActivity.kt")
    check("meta appends fl_hidden_count when hidden > 0", files.contains("if (counts.hidden > 0) sb.append(s).append(Fmt.plural(this@FilesActivity, R.plurals.fl_hidden_count"))
    check("listing log n = all entries", files.contains("\"listing n=\${v.size}"))
    val sftp = read(src, "core/sftp/SftpClient.kt")
    check("READDIR filter is isSafeEntryName only", count(sftp, "if (!SftpPaths.isSafeEntryName(name)) return@repeat") == 1)

    // ------------------------------------------------------------------------------------------------ 6 shapes
    group = "shapes"
    val fmt = read(src, "ui/common/Fmt.kt")
    check("routeError wraps its base with the hint", fmt.contains("withNetHint(ctx, routeErrorBase(ctx, code, cause, h), h, cause, code)"))
    check("error() adds the hint only without a hop", fmt.contains("return if (hop == null) withNetHint(ctx, plain, h, cause, netCode) else plain"))
    check("routeErrorBase falls back to errorPlain (no double hint)", fmt.contains("else -> errorPlain(ctx, cause, h, code?.takeIf { it.startsWith(\"jump_\") }, null)"))
    check("no other error(ctx, cause, h, …) call inside Fmt", !fmt.contains("else -> error(ctx, cause, h"))
    check("Direct routes only", fmt.contains("if (h.route != Route.Direct) return base"))
    check("transport read only for a private address", fmt.contains("if (kind == PrivateNetHint.Kind.PRIVATE) netLink(ctx) else PrivateNetHint.Link.UNKNOWN"))
    check("no hint while offline (the card says so)", fmt.contains("!Connectivity.isOnline(ctx)) return base"))
    check("exactly 3 fx53 strings used", count(fmt, "R.string.fx53_") == 3)
    check("hint is one extra line after the body", fmt.contains("base.body + \"\\n\" + line"))
    val pnh = read(src, "core/net/PrivateNetHint.kt")
    check("classifier is pure (no android import)", !Regex("(?m)^import android\\.").containsMatchIn(pnh))
    check("classifier does no lookups", !pnh.contains("InetAddress") && !pnh.contains("Socket") && !pnh.contains("URL("))
    val manifest = File(src, "../AndroidManifest.xml").takeIf { it.exists() }?.readText() ?: ""
    check("manifest read", manifest.isNotEmpty())
    eq("no new permission (count of uses-permission, = vc46's 7)", count(manifest, "<uses-permission "), 7)
    val reg = File(testDir, "core/SessionRegistryTest.kt").readText()
    check("flake fix: resume until probe i started", reg.contains("waitFor(\"probe \$i started\") { reg.onResumed(\"screen\", 4_000); lines(id, \" probe start \").size == i }"))
    check("flake fix: first back-to-back resume waits for its start", reg.contains("waitFor(\"first back-to-back probe started\")"))
    check("flake fix: exact 50 starts still asserted", reg.contains("assertEquals(50, lines(id, \" probe start src=screen away=4000ms in=-1ms\").size)"))
    check("flake fix: 51..100 bound kept", reg.contains("probes in 51..100"))
    check("no Thread.sleep added to the loop", count(reg.substringAfter("fun fix12ResumeProbesNeverReconnectAHealthySession").substringBefore("@Test"), "Thread.sleep") == 1)

    // ------------------------------------------------------------------------------------------------ 7 strings
    group = "strings"
    val en = strings(res, "values"); val zh = strings(res, "values-zh-rTW")
    val keys = listOf("fx53_hint_tailscale", "fx53_hint_private", "fx53_hint_private_cell")
    for (k in keys) { check("EN $k", !en[k].isNullOrBlank()); check("zh $k", !zh[k].isNullOrBlank()) }
    eq("EN fx53 count", en.keys.count { it.startsWith("fx53_") }, 3)
    eq("zh fx53 count", zh.keys.count { it.startsWith("fx53_") }, 3)
    check("EN Tailscale wording", en["fx53_hint_tailscale"] == "This looks like a Tailscale address. Make sure Tailscale is on and connected on this phone.")
    check("zh Tailscale wording", zh["fx53_hint_tailscale"] == "這看起來是 Tailscale 位址。請確認這支手機已開啟並連上 Tailscale。")
    for (k in keys) {
        check("no format args $k", !en[k]!!.contains('%') && !zh[k]!!.contains('%'))
        check("zh full-width punctuation $k", !zh[k]!!.contains(". ") && zh[k]!!.endsWith("。"))
        check("no person / assistant name $k", listOf("example-" + "owner", "example-" + "assistant", "example-" + "surname").none { en[k]!!.contains(it) || zh[k]!!.contains(it) }) // 1.2 C31: built, never spelled (fix42 item 9)
    }
    val enText = File(res, "values/strings.xml").readText()
    val zhText = File(res, "values-zh-rTW/strings.xml").readText()
    fun contiguous(t: String): Boolean {
        val lines = t.lines(); val idx = lines.indices.filter { lines[it].contains("name=\"fx53_") }
        return idx.isNotEmpty() && idx.last() - idx.first() == idx.size - 1
    }
    check("EN fx53 block contiguous", contiguous(enText))
    check("zh fx53 block contiguous", contiguous(zhText))
    check("EN block right after cl_err_unreach_b", Regex("name=\"cl_err_unreach_b\".*\\n\\s*<!-- 1.2 misc12 \\(fx53\\)").containsMatchIn(enText))
    check("zh block right after cl_err_unreach_b", Regex("name=\"cl_err_unreach_b\".*\\n\\s*<!-- 1.2 misc12 \\(fx53\\)").containsMatchIn(zhText))

    // ------------------------------------------------------------------------------------------------ 8 closed (Step 0)
    group = "closed"
    check("fix43 R2: LastResults uses HostGoneGuard.isQuick", read(src, "ui/common/LastResults.kt").contains("HostGoneGuard.isQuick(id)"))
    check("fix43 R3: FitRow isBaselineAligned = false", read(src, "ui/kit/Fit.kt").contains("isBaselineAligned = false"))
    val allRes = res.walkTopDown().filter { it.isFile && it.name.endsWith(".xml") }.joinToString("\n") { it.readText() }
    for (k in listOf("ed_textsize", "cl_set_font", "cl_ws_duplicate", "cl_ws_duplicate_soon", "p5t_git_stats_a11y"))
        check("UX39-9 $k not defined", !allRes.contains("name=\"$k\""))
    val tcp = read(src, "core/net/TcpTransport.kt")
    check("fix45 R1: ENETUNREACH → Unreachable", tcp.contains("\"ENETUNREACH\", \"EHOSTUNREACH\" -> NetError.Unreachable(host, e)"))
    check("A-N2: Glance head.minRatio from trail size", read(src, "ui/glance/GlanceActivity.kt").contains("card.head.minRatio = maxOf(com.lulabs.consolu.ui.kit.FitRules.MIN_RATIO, minOf(1f, card.trail.textSize / base))"))

    println("== misc12 groups (pass / fail)")
    for ((k, v) in groups) println(String.format("   %-10s %4d %4d", k, v[0], v[1]))
    for (f in failures) println("FAIL $f")
    println("MISC12 PHASE1 passed=$pass failed=$fail")
    if (fail > 0) kotlin.system.exitProcess(1)
}
