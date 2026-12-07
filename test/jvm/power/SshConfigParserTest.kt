package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.power.GlobBudget
import com.lulabs.consolu.core.power.GlobBudgetExceeded
import com.lulabs.consolu.core.power.ImportPlan
import com.lulabs.consolu.core.power.ImportWarning
import com.lulabs.consolu.core.power.SshConfigBlock
import com.lulabs.consolu.core.power.SshConfigImport
import com.lulabs.consolu.core.power.SshConfigParser
import com.lulabs.consolu.core.power.SshIncludeResolver
import com.lulabs.consolu.core.power.SshIncludedFile
import com.lulabs.consolu.core.power.SshPatterns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ssh_config(5) tokenising, patterns, limits and include handling (P-7), built from inline synthetic text. */
class SshConfigParserTest {
    private fun tok(s: String) = SshConfigParser.tokenize(s)
    private fun plan(text: String) = SshConfigImport.plan(SshConfigParser.parse(text), emptyList(), emptyList(), PowerFixtures.counter())

    @Test fun tokenizer() {
        assertEquals(listOf("Host", "a", "b"), tok("Host a b"))
        assertEquals(listOf("Host", "a"), tok("Host=a"))
        assertEquals(listOf("Port", "22"), tok("Port = 22"))
        assertEquals(listOf("Port", "22"), tok("Port= 22"))
        assertEquals(listOf("User", "two words"), tok("User \"two words\""))
        assertEquals(listOf("User", "it's"), tok("User \"it's\""))
        assertEquals(listOf("User", "say \"hi\""), tok("User 'say \"hi\"'"))
        assertEquals(listOf("IdentityFile", "a b"), tok("IdentityFile a\\ b"))
        assertEquals(listOf("IdentityFile", "C:\\keys\\id"), tok("IdentityFile C:\\keys\\id"))
        assertEquals(listOf("IdentityFile", "q\"x"), tok("IdentityFile q\\\"x"))
        assertEquals(listOf("Host", "x"), tok("Host x # comment"))
        assertEquals(listOf("Host", "x#y"), tok("Host x#y"))
        assertEquals(listOf("User", ""), tok("User \"\""))
        assertNull(tok("User \"open"))
        assertNull(tok("User 'open"))
        assertEquals(listOf("User", "ab"), tok("User a\"\"b"))
    }

    @Test fun patterns() {
        assertTrue(SshPatterns.glob("web1.example.com", "web?.example.com"))
        assertTrue(SshPatterns.glob("a.b.example.com", "*.example.com"))
        assertFalse(SshPatterns.glob("example.com", "*.example.com"))
        assertTrue(SshPatterns.glob("anything", "*"))
        assertTrue(SshPatterns.glob("Web", "web"))
        assertTrue(SshPatterns.glob("abc", "a*c"))
        assertTrue(SshPatterns.glob("ac", "a*c"))
        assertFalse(SshPatterns.glob("ab", "a*c"))
        assertTrue(SshPatterns.glob("aXbXc", "a*b*c"))
        assertTrue(SshPatterns.matchesList("app", listOf("*", "!bastion")))
        assertFalse(SshPatterns.matchesList("bastion", listOf("*", "!bastion")))
        assertFalse(SshPatterns.matchesList("x", listOf("!y")))
        assertFalse(SshPatterns.matchesList("x", emptyList()))
    }

    @Test fun crlfBomAndBlankLines() {
        val text = "\uFEFFHost w\r\n  HostName w.example.com\r\n\r\n  User u\r\n"
        val p = plan(text)
        assertEquals(listOf("w"), p.items.map { it.alias })
        assertEquals("w.example.com", p.items[0].host.hostname)
        assertEquals("u", p.items[0].host.username)
    }

    @Test fun blocksKeepLineNumbersAndSource() {
        val cfg = SshConfigParser.parse("User top\nHost a\n  Port 2200\nMatch all\n  Port 1\n", "src.conf")
        assertEquals(listOf(SshConfigBlock.Kind.TOP, SshConfigBlock.Kind.HOST, SshConfigBlock.Kind.MATCH), cfg.blocks.map { it.kind })
        assertEquals(2, cfg.blocks[1].line)
        assertEquals(3, cfg.blocks[1].options[0].line)
        assertEquals("src.conf", cfg.blocks[1].options[0].source)
        assertEquals("port", cfg.blocks[1].options[0].keyword)
        assertTrue(cfg.warnings.any { it.code == ImportWarning.MATCH_SKIPPED && it.detail == "src.conf:4" })
    }

    @Test fun tooBigParsesNothing() {
        val sb = StringBuilder()
        var i = 0
        while (sb.length <= SshConfigParser.MAX_BYTES) sb.append("Host h${i++}\n  HostName h.example.com\n")
        val cfg = SshConfigParser.parse(sb.toString())
        assertTrue(cfg.blocks.isEmpty())
        assertEquals(listOf(ImportWarning.TOO_BIG), cfg.warnings.map { it.code })
        // Multi-byte text is measured in UTF-8 bytes, not chars.
        assertEquals(3, SshConfigParser.utf8Size("中"))
        assertEquals(4, SshConfigParser.utf8Size("\uD83D\uDE00"))
    }

    @Test fun atMost500Hosts() {
        val sb = StringBuilder()
        for (i in 1..520) sb.append("Host h$i\n  HostName h$i.example.com\n  User u\n")
        val p = plan(sb.toString())
        assertEquals(SshConfigImport.MAX_HOSTS, p.items.size)
        assertEquals("h500", p.items.last().alias)
        assertTrue(p.warnings.any { it.code == ImportWarning.TOO_MANY_HOSTS })
        val ok = plan("Host one\n  User u\n")
        assertFalse(ok.warnings.any { it.code == ImportWarning.TOO_MANY_HOSTS })
    }

    @Test fun includeDepthAndFileLimits() {
        // Each file includes the next: depth 1, 2, 3 are read, depth 4 is refused. The Include sits under `Host *` (an
        // Include inside `Host lvN` would make the next file's hosts conditional on matching lvN too, like OpenSSH).
        val resolver = SshIncludeResolver { pattern, _ ->
            val n = pattern.removePrefix("level").toInt()
            listOf(SshIncludedFile("level$n", "Host lv$n\n  User u\nHost *\nInclude level${n + 1}\n"))
        }
        val cfg = SshConfigParser.parse("Include level1\n", "main", resolver)
        val p = SshConfigImport.plan(cfg, emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(listOf("lv1", "lv2", "lv3"), p.items.map { it.alias })
        assertTrue(p.warnings.any { it.code == ImportWarning.INCLUDE_TOO_DEEP })

        // A glob that expands to 20 files: only 16 are read.
        val many = SshIncludeResolver { _, _ -> (1..20).map { SshIncludedFile("f$it", "Host f$it\n  User u\n") } }
        val p2 = SshConfigImport.plan(SshConfigParser.parse("Include *\n", "main", many), emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(SshConfigParser.MAX_INCLUDE_FILES, p2.items.size)
        assertEquals(1, p2.warnings.count { it.code == ImportWarning.INCLUDE_TOO_MANY })

        // A resolver that throws → INCLUDE_FAILED, the rest still parses.
        val broken = SshIncludeResolver { _, _ -> throw java.io.IOException("no such file") }
        val p3 = SshConfigImport.plan(SshConfigParser.parse("Include x\nHost y\n  User u\n", "main", broken), emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(listOf("y"), p3.items.map { it.alias })
        assertTrue(p3.warnings.any { it.code == ImportWarning.INCLUDE_FAILED })
    }

    @Test fun includeUnderMatchIsSkipped() {
        val resolver = SshIncludeResolver { _, _ -> listOf(SshIncludedFile("m.conf", "Host hidden\n  User u\n")) }
        val cfg = SshConfigParser.parse("Match all\n  Include m.conf\nHost shown\n  User u\n", "main", resolver)
        val p = SshConfigImport.plan(cfg, emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(listOf("shown"), p.items.map { it.alias })
    }

    @Test fun includeKeepsTheEnclosingHostBlock() {
        // After `Include` inside `Host a`, the rest of the block still belongs to `a` (OpenSSH).
        val resolver = SshIncludeResolver { _, _ -> listOf(SshIncludedFile("x", "Port 2210\n")) }
        val cfg = SshConfigParser.parse("Host a\n  Include x\n  User ua\nHost b\n  User ub\n", "main", resolver)
        val p = SshConfigImport.plan(cfg, emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals("ua", p.item("a")!!.host.username)
        assertEquals(2210, p.item("a")!!.host.port)
        assertEquals(22, p.item("b")!!.host.port)
        assertEquals("ub", p.item("b")!!.host.username)
    }

    @Test fun expandTokens() {
        assertEquals("a.example.com", SshConfigImport.expandTokens("%h.example.com", "a", "alias"))
        assertEquals("alias-x", SshConfigImport.expandTokens("%n-x", "a", "alias"))
        assertEquals("100%", SshConfigImport.expandTokens("100%%", "a", "alias"))
        assertNull(SshConfigImport.expandTokens("%p", "a", "alias"))
        assertNull(SshConfigImport.expandTokens("trailing%", "a", "alias"))
        assertEquals("plain", SshConfigImport.expandTokens("plain", "a", "alias"))
    }

    @Test fun cloudflaredVariants() {
        fun route(cmd: String) = plan("Host c\n  HostName c.example.com\n  User u\n  ProxyCommand $cmd\n").items[0].host.route
        val cf = Route.CloudflareAccess("c.example.com", com.lulabs.consolu.core.model.AccessAuth.BrowserSignIn)
        assertEquals(cf, route("cloudflared access ssh --hostname %h"))
        assertEquals(cf, route("cloudflared access ssh --hostname=%h"))
        assertEquals(cf, route("cloudflared.exe access ssh --hostname c.example.com"))
        assertEquals(cf, route("CLOUDFLARED access ssh -hostname %h"))
        assertEquals(cf, route("cloudflared access ssh --hostname https://c.example.com/"))
        assertEquals(cf, route("/home/u/bin/cloudflared --loglevel warn access ssh --hostname %h"))
        assertEquals(Route.Direct, route("cloudflared tunnel run"))
        assertEquals(Route.Direct, route("cloudflared access ssh"))
        assertEquals(Route.Direct, route("cloudflared access ssh --hostname 192.0.2.5"))
        assertEquals(Route.Direct, route("ssh -W %h:%p bastion.example.com"))
    }

    @Test fun forwardArgumentForms() {
        fun fw(line: String) = plan("Host f\n  User u\n  $line\n").items[0]
        assertEquals(1081, fw("LocalForward [::1]:1081 localhost:22").host.forwards.single().bindPort)
        assertFalse(fw("LocalForward [::1]:1081 localhost:22").warnings.any { it.code == ImportWarning.BIND_FORCED_LOOPBACK })
        assertTrue(fw("LocalForward *:1082 localhost:22").warnings.any { it.code == ImportWarning.BIND_FORCED_LOOPBACK })
        assertEquals("2001:db8::7", fw("LocalForward 1083 [2001:db8::7]:22").host.forwards.single().destHost)
        assertEquals(22, fw("LocalForward 1084 host.example.com/22").host.forwards.single().destPort)
        assertTrue(fw("LocalForward 1085").warnings.any { it.code == ImportWarning.FORWARD_INVALID })
        assertTrue(fw("LocalForward 1086 nohostport").warnings.any { it.code == ImportWarning.FORWARD_INVALID })
        assertTrue(fw("DynamicForward 99999").warnings.any { it.code == ImportWarning.FORWARD_INVALID })
        assertEquals(1087, fw("DynamicForward localhost:1087").host.forwards.single().bindPort)
        val many = (1..20).joinToString("\n  ") { "DynamicForward ${2000 + it}" }
        val m = fw(many)
        assertEquals(16, m.host.forwards.size)
        assertEquals(4, m.warnings.count { it.code == ImportWarning.FORWARD_INVALID })
    }

    @Test fun warningTextsInBothLanguages() {
        val codes = listOf(
            ImportWarning.TOO_BIG, ImportWarning.TOO_MANY_HOSTS, ImportWarning.BAD_LINE, ImportWarning.MATCH_SKIPPED,
            ImportWarning.INCLUDE_PASTE, ImportWarning.INCLUDE_TOO_DEEP, ImportWarning.INCLUDE_TOO_MANY, ImportWarning.INCLUDE_FAILED,
            ImportWarning.PROXYCOMMAND_UNSUPPORTED, ImportWarning.SERVICE_TOKEN_IN_CONFIG, ImportWarning.KEY_FILE,
            ImportWarning.KEY_MATCHED, ImportWarning.BIND_FORCED_LOOPBACK, ImportWarning.REMOTE_FORWARD_UNSUPPORTED,
            ImportWarning.FORWARD_INVALID, ImportWarning.FORWARD_UNSUPPORTED, ImportWarning.JUMP_UNKNOWN_HOP,
            ImportWarning.JUMP_BAD_HOP, ImportWarning.JUMP_TOO_MANY, ImportWarning.JUMP_LOOP, ImportWarning.JUMP_NESTED,
            ImportWarning.BAD_VALUE, ImportWarning.BAD_HOSTNAME, ImportWarning.HOSTNAME_TOKEN, ImportWarning.USER_TOKEN,
        )
        for (c in codes) {
            val w = ImportWarning(c, null, "")
            assertTrue(c, w.message(false) != c && w.message(true) != c && w.message(false) != w.message(true))
        }
    }

    @Test fun badHopText() {
        val p = plan("Host t\n  User u\n  ProxyJump user@@\n")
        assertEquals(Route.Direct, p.items.single().host.route)
        assertTrue(p.items.single().warnings.any { it.code == ImportWarning.JUMP_BAD_HOP })
    }

    @Test fun selfJump() {
        val p = plan("Host s\n  User u\n  ProxyJump s\n")
        assertEquals(Route.Direct, p.items.single().host.route)
        assertTrue(p.items.single().warnings.any { it.code == ImportWarning.JUMP_LOOP })
    }

    // ---- secfix04: review-sec-0.4 I-1 … I-5 (all fixtures synthetic; addresses RFC 5737 / example.com) ----

    private class Timed(val plan: ImportPlan, val ms: Long)

    private fun timedPlan(label: String, text: String, existing: List<Host> = emptyList()): Timed {
        val t0 = System.nanoTime()
        val p = SshConfigImport.plan(SshConfigParser.parse(text), existing, emptyList(), PowerFixtures.counter())
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("secfix04 perf: $label (${SshConfigParser.utf8Size(text)} B) parse+plan $ms ms, ${p.items.size} items, " +
            "codes=${p.warnings.map { it.code }.distinct()}")
        return Timed(p, ms)
    }

    @Test fun i1_tenThousandPatternsOnOneLineIsSkipped() {
        val text = "Host " + (0 until 10_000).joinToString(" ") { "h$it" } + "\n  User u\nHost ok\n  User u\n"
        val r = timedPlan("Host h0..h9999 on one line", text)
        assertEquals(listOf("ok"), r.plan.items.map { it.alias })
        assertTrue(r.plan.warnings.any { it.code == ImportWarning.BAD_LINE && it.detail == "pasted:1" })
        assertTrue("took ${r.ms} ms", r.ms < 1000)
        // Exactly 256 patterns is still a normal line.
        val ok256 = plan("Host " + (0 until 256).joinToString(" ") { "n$it" } + "\n  User u\n")
        assertEquals(SshConfigParser.MAX_PATTERNS_PER_LINE, ok256.items.size)
        assertFalse(ok256.warnings.any { it.code == ImportWarning.BAD_LINE })
    }

    @Test fun i1_fortyLinesOf256Patterns() {
        val names = StringBuilder()
        for (l in 0 until 40) {
            names.append("Host")
            for (i in 0 until 256) names.append(" n").append(l).append('x').append(i)
            names.append("\n  User u\n")
        }
        val a = timedPlan("40 lines x 256 plain names", names.toString())
        assertEquals(SshConfigImport.MAX_HOSTS, a.plan.items.size)
        assertTrue(a.plan.warnings.any { it.code == ImportWarning.TOO_MANY_HOSTS && it.detail == "500+" })
        assertTrue("took ${a.ms} ms", a.ms < 1000)

        // Wildcards: only the first 16 lines (4,096 patterns) are kept, the other 24 lines are skipped.
        val wild = StringBuilder("Host real\n  HostName real.example.com\n  User u\n")
        for (l in 0 until 40) {
            wild.append("Host")
            for (i in 0 until 256) wild.append(" *w").append(l).append('x').append(i)
            wild.append("\n  Port 2222\n")
        }
        val b = timedPlan("40 lines x 256 wildcards", wild.toString())
        assertEquals(listOf("real"), b.plan.items.map { it.alias })
        assertEquals(22, b.plan.items[0].host.port)
        assertEquals(24, b.plan.warnings.count { it.code == ImportWarning.BAD_LINE })
        assertTrue("took ${b.ms} ms", b.ms < 1000)
    }

    @Test fun i1_worstCasesStayBounded() {
        // (a) 4,096 wildcards that never match × 500 long aliases: more matching work than the budget → TOO_COMPLEX.
        val a = StringBuilder()
        for (l in 0 until 16) { a.append("Host"); repeat(256) { j -> a.append(" *q*q*q*z").append(l).append('_').append(j) }; a.append("\n  Port 2222\n") }
        for (i in 0 until 500) a.append("Host ").append("q".repeat(40)).append(i).append("\n  User u\n")
        val ra = timedPlan("4,096 wildcards x 500 aliases", a.toString())
        assertTrue(ra.plan.items.isEmpty())
        assertTrue(ra.plan.warnings.any { it.code == ImportWarning.TOO_COMPLEX })
        assertTrue("took ${ra.ms} ms", ra.ms < 5000)

        // (b) A big but ordinary file: 500 hosts + 200 wildcard blocks fits the budget easily.
        val b = StringBuilder()
        for (i in 0 until 200) b.append("Host *.zone").append(i).append(".example.com\n  Port 2200\n")
        for (i in 0 until 500) b.append("Host web").append(i).append("\n  HostName web").append(i).append(".example.com\n  User u\n")
        val rb = timedPlan("500 hosts + 200 wildcard blocks", b.toString())
        assertEquals(500, rb.plan.items.size)
        assertFalse(rb.plan.warnings.any { it.code == ImportWarning.TOO_COMPLEX })
        assertTrue("took ${rb.ms} ms", rb.ms < 2000)

        // (c) 18,000 `Host a` blocks (~252 KB): one host, no blow-up.
        val c = StringBuilder()
        repeat(18_000) { c.append("Host a\nUser u\n") }
        val rc = timedPlan("18,000 x Host a", c.toString())
        assertEquals(listOf("a"), rc.plan.items.map { it.alias })
        assertTrue("took ${rc.ms} ms", rc.ms < 2000)

        // (d) A 4,000-char alias against backtracking `*aaa…ab` patterns → TOO_COMPLEX instead of seconds of work.
        val d = StringBuilder("Host ").append("a".repeat(4000)).append("\n  User u\n")
        repeat(30) { d.append("Host *").append("a".repeat(1000)).append("b\n  Port 2200\n") }
        val rd = timedPlan("4,000-char alias x 30 backtracking patterns", d.toString())
        assertTrue(rd.plan.items.isEmpty())
        assertTrue(rd.plan.warnings.any { it.code == ImportWarning.TOO_COMPLEX })
        assertTrue("took ${rd.ms} ms", rd.ms < 5000)

        // (e) 4,000 `Host *` blocks each with an IdentityFile × 500 hosts: at most 100 kept per host (no millions of warnings).
        val e = StringBuilder()
        repeat(4000) { e.append("Host *\n IdentityFile ~/.ssh/k").append(it).append('\n') }
        for (i in 0 until 500) e.append("Host h").append(i).append("\n User u\n")
        val re = timedPlan("4,000 Host * IdentityFile x 500 hosts", e.toString())
        assertEquals(500, re.plan.items.size)
        assertTrue(re.plan.items.all { it.warnings.count { w -> w.code == ImportWarning.KEY_FILE } <= SshConfigImport.MAX_PER_KEYWORD })
        assertTrue("took ${re.ms} ms", re.ms < 5000)
    }

    @Test fun i1_globBudget() {
        val b = GlobBudget(10)
        assertTrue(SshPatterns.globLower("abc", "a*c", b))
        assertTrue(b.left < 10)
        val tiny = GlobBudget(3)
        try {
            SshPatterns.globLower("a".repeat(50), "*b", tiny)
            throw AssertionError("expected GlobBudgetExceeded")
        } catch (e: GlobBudgetExceeded) { /* expected */ }
        assertTrue(SshPatterns.glob("WEB1.example.com", "web?.EXAMPLE.com"))
    }

    @Test fun i2_keyMaterialIncludeIsNeverParsed() {
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAsyntheticNotAKey0123\nAAAAsyntheticNotAKey4567\n-----END OPENSSH PRIVATE KEY-----\n"  // gitleaks:allow (synthetic test value / parser string)
        val pub = "ssh-ed25519 AAAAsyntheticNotAKey test@example\n"
        val files = mapOf("work" to pem, "deploy" to pub, "real.conf" to "Host real\n  User u\n")
        val resolver = SshIncludeResolver { p, _ -> listOf(SshIncludedFile(p, files.getValue(p))) }
        val cfg = SshConfigParser.parse("Include work\nInclude deploy\nInclude real.conf\n", "main", resolver)
        val p = SshConfigImport.plan(cfg, emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(listOf("real"), p.items.map { it.alias })
        assertEquals(2, p.warnings.count { it.code == ImportWarning.INCLUDE_KEY_SKIPPED })
        assertTrue(p.ignoredKeywords.isEmpty())
        assertEquals(0, p.unreadableLines)
        assertTrue(SshConfigParser.looksLikeKeyMaterial("PuTTY-User-Key-File-3: ssh-ed25519\n"))
        assertTrue(SshConfigParser.looksLikeKeyMaterial("---- BEGIN SSH2 PUBLIC KEY ----\n"))
        assertTrue(SshConfigParser.looksLikeKeyMaterial("# keys\n  ecdsa-sha2-nistp256 AAAA x\n"))
        assertFalse(SshConfigParser.looksLikeKeyMaterial("Host a\n  User u\n  IdentityFile ~/.ssh/id_ed25519\n"))
        assertFalse(SshConfigParser.looksLikeKeyMaterial(""))
    }

    @Test fun i2_onlyKeywordShapedWordsAreListed() {
        val p = plan("Host g\n  User u\n  VisualHostKey yes\n  b3BlbnNz+/x= q\n  -----END\n  Not-A-Keyword 1\n  ${"K".repeat(41)} 1\n")
        assertEquals(setOf("visualhostkey"), p.ignoredKeywords.keys)
        assertEquals(4, p.unreadableLines)
        assertTrue(SshConfigImport.keywordShaped("ServerAliveCountMax"))
        assertTrue(SshConfigImport.keywordShaped("X11Forwarding"))
        assertFalse(SshConfigImport.keywordShaped("9lives"))
        assertFalse(SshConfigImport.keywordShaped("AAAA+/"))
        assertFalse(SshConfigImport.keywordShaped(""))
        assertFalse(SshConfigImport.keywordShaped("K".repeat(41)))
    }

    @Test fun i2_includeArgumentsAreCapped() {
        var calls = 0
        val resolver = SshIncludeResolver { _, _ -> calls++; emptyList() }
        val args = (1..100).joinToString(" ") { "f$it" }
        val p = SshConfigImport.plan(SshConfigParser.parse("Include $args\nHost x\n  User u\n", "main", resolver),
            emptyList(), emptyList(), PowerFixtures.counter())
        assertEquals(SshConfigParser.MAX_INCLUDE_ARGS, calls)
        assertEquals(1, p.warnings.count { it.code == ImportWarning.INCLUDE_TOO_MANY })
        assertEquals(listOf("x"), p.items.map { it.alias })
    }

    @Test fun i3_proxyCommandSshWBecomesJump() {
        val base = "Host bastion\n  HostName bastion.example.com\n  User ops\nHost j2\n  HostName j2.example.com\n  User ops\n" +
            "Host inner\n  HostName 192.0.2.10\n  User u\n  ProxyCommand "
        fun p(cmd: String) = plan(base + cmd + "\n")

        val a = p("ssh -W %h:%p bastion")
        val inner = a.item("inner")!!
        assertEquals(Route.Jump(listOf(a.item("bastion")!!.host.id)), inner.host.route)
        assertTrue(inner.warnings.any { it.code == ImportWarning.PROXYCOMMAND_AS_JUMP })
        assertFalse(inner.downgraded)
        assertEquals(listOf("bastion"), inner.viaAliases)

        // Options before/after the destination, quiet flags, [%h]:%p, `-l` / `-p` → a variant of bastion.
        for (cmd in listOf("ssh -q -l admin -p 2200 -W [%h]:%p bastion", "/usr/bin/ssh -W %h:%p bastion -l admin -p2200 -o ServerAliveInterval=30")) {
            val b = p(cmd)
            val hop = b.items.single { it.fromProxyJump }
            assertEquals(cmd, Route.Jump(listOf(hop.host.id)), b.item("inner")!!.host.route)
            assertEquals("admin", hop.host.username)
            assertEquals(2200, hop.host.port)
            assertEquals("bastion.example.com", hop.host.hostname)
        }

        // -J list first, then the destination.
        val c = p("ssh -J bastion -W %h:%p j2")
        assertEquals(Route.Jump(listOf(c.item("bastion")!!.host.id, c.item("j2")!!.host.id)), c.item("inner")!!.host.route)

        // A saved host with that address is reused.
        val saved = Host(id = "saved1", name = "b", hostname = "203.0.113.7", port = 22, username = "ops")
        val d = SshConfigImport.plan(SshConfigParser.parse(base + "ssh -W %h:%p ops@203.0.113.7\n"), listOf(saved), emptyList(), PowerFixtures.counter())
        assertEquals(Route.Jump(listOf("saved1")), d.item("inner")!!.host.route)
    }

    @Test fun i3_unsupportedProxyCommandIsMarkedDirect() {
        val base = "Host bastion\n  HostName bastion.example.com\n  User ops\nHost inner\n  HostName 192.0.2.10\n  User u\n  ProxyCommand "
        fun inner(cmd: String) = plan(base + cmd + "\n").item("inner")!!
        // Hop not in the file and not saved: never invented from a command line.
        val u = inner("ssh -W %h:%p unknown.example.com")
        assertEquals(Route.Direct, u.host.route)
        assertTrue(u.downgraded)
        assertTrue(u.warnings.any { it.code == ImportWarning.PROXYCOMMAND_HOP_UNKNOWN && it.detail == "unknown.example.com" })
        for (cmd in listOf(
            "ssh bastion nc %h %p", "ssh -W %h:%p -G bastion", "ssh -W 192.0.2.9:22 bastion", "nc -X connect -x 192.0.2.1:8080 %h %p",
            "ssh -W %h:%p %r@bastion", "ssh -o ProxyCommand=none -W %h:%p bastion", "ssh -F /tmp/other -W %h:%p bastion",
            "ssh -W %h:%p", "ssh -p 99999 -W %h:%p bastion", "ssh -J %r@bastion -W %h:%p bastion",
        )) {
            val r = inner(cmd)
            assertEquals(cmd, Route.Direct, r.host.route)
            assertTrue(cmd, r.downgraded)
        }
        assertTrue(inner("ssh bastion nc %h %p").warnings.any { it.code == ImportWarning.PROXYCOMMAND_UNSUPPORTED && it.detail == "ssh" })
        // A real Direct host (no proxy) and ProxyJump none are not "downgraded".
        assertFalse(plan("Host d\n  User u\n").items.single().downgraded)
        assertFalse(plan("Host d\n  User u\n  ProxyJump none\n").items.single().downgraded)
        // An unusable ProxyJump is.
        assertTrue(plan("Host t\n  User u\n  ProxyJump user@@\n").items.single().downgraded)
    }

    @Test fun i3_proxyCommandParser() {
        fun h(s: String) = com.lulabs.consolu.core.power.SshProxyCommand.hops(s.split(' '))
        assertEquals(listOf("b"), h("ssh -W %h:%p b"))
        assertEquals(listOf("u@b"), h("ssh.exe -W %h:%p u@b"))
        assertEquals(listOf("x@b"), h("ssh -l x -W %h:%p u@b"))
        assertEquals(listOf("b:2222"), h("ssh -p 2222 -W %h:%p b"))
        assertEquals(listOf("[2001:db8::1]:2222"), h("ssh -p 2222 -W %h:%p 2001:db8::1"))
        assertEquals(listOf("a", "c", "b"), h("ssh -J a,c -W %h:%p b"))
        assertEquals(listOf("b"), h("ssh -4AqT -W %h:%p b"))
        assertEquals(listOf("b"), h("ssh -i ~/.ssh/k -W %h:%p b"))
        assertNull(h("ssh -W %h:%p b uptime"))
        assertNull(h("ssh -W %h:%p"))
        assertNull(h("ssh -Z -W %h:%p b"))
        assertNull(h("sshpass -W %h:%p b"))
        assertNull(h("ssh -W %h b"))
        assertNull(h("ssh -o HostName=x -W %h:%p b"))
    }

    @Test fun i4_hiddenCharactersLeaveTheName() {
        val p = plan("Host pro\u202Ed\n  HostName prod.example.com\n  User u\nHost \u200Bnas\n  User u\nHost plain\n  User u\n")
        val a = p.items[0]
        assertEquals("prod", a.host.name)
        assertTrue(a.warnings.any { it.code == ImportWarning.NAME_HIDDEN_CHARS })
        assertEquals("nas", p.items[1].host.name)
        assertFalse(p.item("plain")!!.warnings.any { it.code == ImportWarning.NAME_HIDDEN_CHARS })
        assertEquals("plain", p.item("plain")!!.host.name)
        assertEquals("a b", SshConfigImport.cleanName("a\u0007 b\u2028"))
        assertEquals("名稱", SshConfigImport.cleanName("名稱"))
        assertEquals("\uD83D\uDE00x", SshConfigImport.cleanName("\uD83D\uDE00x"))
        assertEquals("x", SshConfigImport.cleanName("\uD83Dx"))
        assertEquals("", SshConfigImport.cleanName("\u202E\u200B"))
    }

    @Test fun i5_jumpLimitsAndRecursionDepth() {
        // More than 3 ProxyJump entries: refused before any of them is looked up.
        val many = (1..300).joinToString(",") { "h$it.example.com" }
        val p = plan("Host t\n  User u\n  ProxyJump $many\n")
        assertEquals(listOf("t"), p.items.map { it.alias })
        assertTrue(p.items[0].warnings.any { it.code == ImportWarning.JUMP_TOO_MANY && it.detail == "300" })
        // A chain of 400 hosts, each jumping through the next: bounded depth, every host still planned.
        val sb = StringBuilder()
        for (i in 0 until 400) sb.append("Host c$i\n  HostName c$i.example.com\n  User u\n  ProxyJump c${i + 1}\n")
        sb.append("Host c400\n  HostName c400.example.com\n  User u\n")
        val r = timedPlan("400-host ProxyJump chain", sb.toString())
        assertEquals(401, r.plan.items.size)
        assertTrue(r.plan.items.any { it.warnings.any { w -> w.code == ImportWarning.JUMP_NESTED } })
        assertTrue("took ${r.ms} ms", r.ms < 2000)
    }

    @Test fun secfix04_newWarningTexts() {
        val codes = listOf(ImportWarning.TOO_COMPLEX, ImportWarning.INCLUDE_KEY_SKIPPED, ImportWarning.PROXYCOMMAND_AS_JUMP,
            ImportWarning.PROXYCOMMAND_HOP_UNKNOWN, ImportWarning.NAME_HIDDEN_CHARS)
        for (c in codes) {
            val w = ImportWarning(c, null, "")
            assertTrue(c, w.message(false) != c && w.message(true) != c && w.message(false) != w.message(true))
        }
    }
}
