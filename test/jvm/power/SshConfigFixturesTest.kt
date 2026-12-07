package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.power.ImportPlan
import com.lulabs.consolu.core.power.ImportWarning
import com.lulabs.consolu.core.power.SshConfigImport
import com.lulabs.consolu.core.power.SshConfigParser
import com.lulabs.consolu.core.power.SshIncludeResolver
import com.lulabs.consolu.core.power.SshIncludedFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected import plans for the synthetic configs in test/fixtures/power/ssh_config/ (P-7). */
class SshConfigFixturesTest {
    private fun plan(
        name: String, hosts: List<Host> = emptyList(), keys: List<KeyEntry> = emptyList(), resolver: SshIncludeResolver? = null,
    ): ImportPlan = SshConfigImport.plan(SshConfigParser.parse(PowerFixtures.sshConfig(name), name, resolver), hosts, keys, PowerFixtures.counter())

    private fun ImportPlan.h(alias: String): Host = (item(alias) ?: error("no item $alias in ${items.map { it.alias }}")).host
    private fun ImportPlan.codes(alias: String): List<String> = item(alias)!!.warnings.map { it.code }
    private fun ImportPlan.aliases(): List<String> = items.map { it.alias }
    private fun ImportPlan.planCodes(): List<String> = warnings.map { it.code }
    /** Jump hops of [alias] as aliases of plan items (or the raw id for an existing host). */
    private fun ImportPlan.via(alias: String): List<String> {
        val r = h(alias).route
        assertTrue("$alias route is $r", r is Route.Jump)
        return (r as Route.Jump).via.map { id -> items.firstOrNull { it.host.id == id }?.alias ?: id }
    }

    private fun key(id: String, name: String) = KeyEntry(
        id = id, name = name, type = KeyType.ED25519, bits = 256, publicKeyOpenSsh = "ssh-ed25519 AAAA test", fingerprint = "SHA256:$id",
        createdAt = 0L, vaultRef = "v_$id",
    )

    @Test fun fixtureCountAndNames() {
        val names = PowerFixtures.sshConfigNames()
        assertTrue("≥ 30 fixtures, found ${names.size}", names.size >= 30)
        // Only reserved example names: every dotted name must end in example.com / example.net / .invalid (or be a doc IP).
        val dotted = Regex("""(?<![A-Za-z0-9_.-])([A-Za-z0-9_-]+\.)+[A-Za-z][A-Za-z0-9-]*(?![A-Za-z0-9_-])""")
        val allowedFiles = setOf("conf", "pem", "exe", "sock", "d") // file names: x.conf, id_work.pem, cloudflared.exe, config.d
        for (n in names) {
            val text = PowerFixtures.sshConfig(n)
            for (m in dotted.findAll(text)) {
                val v = m.value.lowercase()
                val tld = v.substringAfterLast('.')
                val ok = v.endsWith("example.com") || v.endsWith("example.net") || v.endsWith(".invalid") || tld in allowedFiles
                assertTrue("$n uses a non-reserved name '$v'", ok)
            }
        }
    }

    @Test fun everyFixtureParsesAndPlans() {
        for (n in PowerFixtures.sshConfigNames()) {
            val p = plan(n)
            for (it in p.items) assertTrue("$n ${it.alias} has an id", it.host.id.isNotEmpty())
        }
    }

    @Test fun f01_basic() {
        val p = plan("01-basic.conf")
        assertEquals(listOf("web"), p.aliases())
        val h = p.h("web")
        assertEquals("web.example.com", h.hostname)
        assertEquals(2222, h.port)
        assertEquals("alice", h.username)
        assertEquals("web", h.name)
        assertEquals(Route.Direct, h.route)
        assertEquals(HostAuth.AskEveryTime, h.auth)
        assertFalse(p.item("web")!!.needsUser)
        assertTrue(p.item("web")!!.valid)
        assertEquals(emptyList<String>(), p.codes("web"))
        assertTrue(p.ignoredKeywords.isEmpty())
        assertTrue(p.warnings.isEmpty())
    }

    @Test fun f02_equalsSyntax() {
        val p = plan("02-equals-syntax.conf")
        assertEquals(listOf("eq1", "eq2"), p.aliases())
        assertEquals("eq1.example.com", p.h("eq1").hostname)
        assertEquals("bob", p.h("eq1").username)
        assertEquals(2200, p.h("eq1").port)
        assertEquals("eq2.example.net", p.h("eq2").hostname)
        assertEquals("carol", p.h("eq2").username)
        assertEquals(22, p.h("eq2").port)
    }

    @Test fun f03_caseInsensitiveKeywords() {
        val p = plan("03-case-insensitive.conf")
        assertEquals(listOf("CaseHost"), p.aliases())
        assertEquals("case.example.com", p.h("CaseHost").hostname)
        assertEquals("dave", p.h("CaseHost").username)
        assertEquals(2022, p.h("CaseHost").port)
    }

    @Test fun f04_commentsAndQuotes() {
        val p = plan("04-comments-quotes.conf")
        assertEquals(listOf("quoted"), p.aliases())
        assertEquals("quoted.example.com", p.h("quoted").hostname)
        assertEquals("eve", p.h("quoted").username)
        val kf = p.item("quoted")!!.warnings.single { it.code == ImportWarning.KEY_FILE }
        assertEquals("~/.ssh/my key", kf.detail)
    }

    @Test fun f05_firstValueWins() {
        val p = plan("05-first-value-wins.conf")
        assertEquals(listOf("fv"), p.aliases())
        assertEquals("first.example.com", p.h("fv").hostname)
        assertEquals("first", p.h("fv").username)
        assertEquals(2201, p.h("fv").port)
    }

    @Test fun f06_hostStarDefaults() {
        val p = plan("06-host-star-defaults.conf")
        assertEquals(listOf("a1", "a2"), p.aliases())
        assertEquals("shared", p.h("a1").username)
        assertEquals("own", p.h("a2").username)
        assertEquals(15, p.h("a1").keepAliveSec)
        assertEquals(15, p.h("a2").keepAliveSec)
    }

    @Test fun f07_topLevelOptionsComeFirst() {
        val p = plan("07-top-level-defaults.conf")
        assertEquals("topuser", p.h("t1").username)
        assertEquals(2203, p.h("t1").port)
        // Top-level lines are obtained before any Host block: t2's own "Port 22" comes later and loses (OpenSSH rule).
        assertEquals(2203, p.h("t2").port)
    }

    @Test fun f08_multiplePatterns() {
        val p = plan("08-multiple-patterns.conf")
        assertEquals(listOf("m1", "m2", "m3"), p.aliases())
        for (a in listOf("m1", "m2", "m3")) {
            assertEquals("shared.example.com", p.h(a).hostname)
            assertEquals("multi", p.h(a).username)
        }
        assertEquals(3, p.items.map { it.host.id }.toSet().size)
    }

    @Test fun f09_wildcardsCreateNoHosts() {
        val p = plan("09-wildcards.conf")
        assertEquals(listOf("db1.example.net", "app.example.com"), p.aliases())
        val db = p.item("db1.example.net")!!
        assertEquals("db1.example.net", db.host.hostname)
        assertEquals(5022, db.host.port)
        assertTrue(db.needsUser)
        assertEquals(30, db.host.keepAliveSec)
        assertEquals("wild", p.h("app.example.com").username)
        assertEquals(22, p.h("app.example.com").port)
    }

    @Test fun f10_negation() {
        val p = plan("10-negation.conf")
        assertEquals(listOf("bastion", "app"), p.aliases())
        assertTrue(p.item("bastion")!!.needsUser)
        assertEquals("", p.h("bastion").username)
        assertEquals("everyone", p.h("app").username)
    }

    @Test fun f11_negationOnly() {
        val p = plan("11-negation-only.conf")
        assertEquals(listOf("real"), p.aliases())
        assertTrue(p.item("real")!!.needsUser)
        assertTrue(p.item("real")!!.valid) // a missing user is asked inline, not an error
    }

    @Test fun f12_matchSkipped() {
        val p = plan("12-match-skipped.conf")
        assertEquals(listOf("m", "n"), p.aliases())
        assertTrue(ImportWarning.MATCH_SKIPPED in p.planCodes())
        assertTrue(p.item("m")!!.needsUser)
        assertEquals("nuser", p.h("n").username)
    }

    @Test fun f13_includePaste() {
        val cfg = SshConfigParser.parse(PowerFixtures.sshConfig("13-include-paste.conf"))
        assertEquals(listOf("~/.ssh/config.d/*"), cfg.includes)
        val p = plan("13-include-paste.conf")
        val w = p.warnings.single { it.code == ImportWarning.INCLUDE_PASTE }
        assertEquals("~/.ssh/config.d/*", w.detail)
        assertEquals(listOf("inc"), p.aliases())
    }

    @Test fun f14_includeResolved() {
        val calls = ArrayList<String>()
        val resolver = SshIncludeResolver { pattern, from ->
            calls.add("$pattern<$from")
            if (pattern == "parts/*.conf") listOf(SshIncludedFile("parts/14.conf", PowerFixtures.sshConfig("14-include-part.conf"))) else emptyList()
        }
        val p = plan("14-include-main.conf", resolver = resolver)
        assertEquals(listOf("parts/*.conf<14-include-main.conf"), calls)
        assertEquals(listOf("inpart", "after"), p.aliases())
        assertEquals(2204, p.h("inpart").port)
        assertEquals("p", p.h("inpart").username)
        assertEquals(2204, p.h("after").port) // the included `Host *` comes first in file order
        assertFalse(ImportWarning.INCLUDE_PASTE in p.planCodes())
        // Paste mode: the include is only reported.
        val paste = plan("14-include-main.conf")
        assertEquals(listOf("after"), paste.aliases())
        assertEquals(22, paste.h("after").port)
        assertTrue(ImportWarning.INCLUDE_PASTE in paste.planCodes())
    }

    @Test fun f15_includeInsideHostIsConditional() {
        val resolver = SshIncludeResolver { pattern, _ ->
            if (pattern == "gated.conf") listOf(SshIncludedFile("gated.conf", PowerFixtures.sshConfig("15-include-in-host-part.conf"))) else emptyList()
        }
        val p = plan("15-include-in-host.conf", resolver = resolver)
        assertEquals(listOf("gated", "other"), p.aliases())
        assertEquals("gateduser", p.h("gated").username)
        assertTrue(p.item("other")!!.needsUser)
        assertNull(p.item("sub")) // a Host inside an include under `Host gated` only matches when gated does
    }

    @Test fun f16_proxyJumpAlias() {
        val p = plan("16-proxyjump-alias.conf")
        assertEquals(listOf("bastion", "internal"), p.aliases())
        assertEquals(listOf("bastion"), p.via("internal"))
        assertEquals(listOf("bastion"), p.item("internal")!!.viaAliases)
        assertEquals(Route.Direct, p.h("bastion").route)
        assertTrue(p.item("internal")!!.valid)
        // With the plan's own hosts as lookup, the chain is valid under P-5 (hop is Direct).
        val byId = p.items.associate { it.host.id to it.host }
        assertTrue(p.h("internal").validate { byId[it] }.isEmpty())
    }

    @Test fun f17_proxyJumpChain() {
        val p = plan("17-proxyjump-chain.conf")
        assertEquals(listOf("j1", "j2"), p.via("target"))
        assertEquals(listOf("j1", "j2"), p.item("target")!!.viaAliases)
    }

    @Test fun f18_proxyJumpUserHostPort() {
        val p = plan("18-proxyjump-userhostport.conf")
        val hopAlias = "admin@gw.example.com:2222"
        assertEquals(listOf("deep", hopAlias), p.aliases())
        val hop = p.item(hopAlias)!!
        assertTrue(hop.fromProxyJump)
        assertEquals("gw.example.com", hop.host.hostname)
        assertEquals(2222, hop.host.port)
        assertEquals("admin", hop.host.username)
        assertFalse(hop.needsUser)
        assertTrue(ImportWarning.JUMP_UNKNOWN_HOP in p.codes(hopAlias))
        assertTrue(ImportWarning.JUMP_UNKNOWN_HOP in p.codes("deep"))
        assertEquals(listOf(hopAlias), p.via("deep"))
        // resolve() adds the hop even when only `deep` is kept.
        val sel = p.resolve(listOf("deep"))
        assertEquals(listOf("deep", hopAlias), sel.hosts.map { it.name })
        assertEquals(listOf(hopAlias), sel.autoAdded)
    }

    @Test fun f19_proxyJumpNone() {
        val p = plan("19-proxyjump-none.conf")
        assertEquals(listOf("nj"), p.aliases())
        assertEquals(Route.Direct, p.h("nj").route)
    }

    @Test fun f20_nestedJumpIsRefused() {
        val p = plan("20-proxyjump-nested.conf")
        assertEquals(listOf("outer", "middle", "inner"), p.aliases())
        assertEquals(listOf("outer"), p.via("middle"))
        // P-5 (strict, C08 13:36): a hop may not itself use Jump → inner connects directly, with a warning.
        assertEquals(Route.Direct, p.h("inner").route)
        assertTrue(ImportWarning.JUMP_NESTED in p.codes("inner"))
        assertTrue(p.item("inner")!!.viaAliases.isEmpty())
    }

    @Test fun f21_proxyJumpLoop() {
        val p = plan("21-proxyjump-loop.conf")
        assertEquals(listOf("la", "lb"), p.aliases())
        assertEquals(Route.Direct, p.h("lb").route)
        assertTrue(ImportWarning.JUMP_LOOP in p.codes("lb"))
        assertEquals(listOf("lb"), p.via("la"))
    }

    @Test fun f22_tooManyHops() {
        val p = plan("22-proxyjump-too-many.conf")
        assertEquals(Route.Direct, p.h("far").route)
        assertTrue(ImportWarning.JUMP_TOO_MANY in p.codes("far"))
        assertTrue(p.item("far")!!.viaAliases.isEmpty())
        assertEquals(5, p.items.size)
    }

    @Test fun f23_aliasHopWithOtherUserBecomesItsOwnHost() {
        val p = plan("23-proxyjump-alias-override.conf")
        val hopAlias = "root@bastion:2200"
        assertEquals(listOf("bastion", "svc", hopAlias), p.aliases())
        val v = p.item(hopAlias)!!
        assertEquals("bastion.example.com", v.host.hostname)
        assertEquals("root", v.host.username)
        assertEquals(2200, v.host.port)
        assertTrue(v.fromProxyJump)
        assertEquals(listOf(hopAlias), p.via("svc"))
        assertEquals("jump", p.h("bastion").username) // the alias itself is untouched
    }

    @Test fun f24_hopMatchesExistingHost() {
        val existing = Host(id = "ex-gw", name = "gw", hostname = "gw.example.com", username = "ops")
        val p = plan("24-proxyjump-existing-host.conf", hosts = listOf(existing))
        assertEquals(listOf("app"), p.aliases())
        assertEquals(listOf("ex-gw"), p.via("app"))
        assertFalse(ImportWarning.JUMP_UNKNOWN_HOP in p.codes("app"))
        assertTrue(p.item("app")!!.viaAliases.isEmpty())
    }

    @Test fun f25_cloudflaredPercentH() {
        val p = plan("25-cloudflared-percent-h.conf")
        assertEquals(Route.CloudflareAccess("ssh1.example.com", AccessAuth.BrowserSignIn), p.h("cf1").route)
        assertTrue(p.codes("cf1").isEmpty())
    }

    @Test fun f26_cloudflaredPathsAndTokens() {
        val p = plan("26-cloudflared-paths.conf")
        assertEquals(Route.CloudflareAccess("access2.example.com", AccessAuth.BrowserSignIn), p.h("cf2").route)
        assertEquals(Route.CloudflareAccess("cf3.example.com", AccessAuth.BrowserSignIn), p.h("cf3").route)
        assertEquals(Route.CloudflareAccess("cf4.example.net", AccessAuth.BrowserSignIn), p.h("cf4").route)
        assertTrue(ImportWarning.SERVICE_TOKEN_IN_CONFIG in p.codes("cf4"))
        // The token values never reach a warning detail or the host.
        for (it in p.items) for (w in it.warnings) assertFalse(w.detail.contains("FAKE"))
        assertFalse(p.h("cf4").toString().contains("FAKE"))
    }

    @Test fun f27_otherProxyCommand() {
        val p = plan("27-proxycommand-other.conf")
        assertEquals(Route.Direct, p.h("nc").route)
        val w = p.item("nc")!!.warnings.single { it.code == ImportWarning.PROXYCOMMAND_UNSUPPORTED }
        assertEquals("nc", w.detail) // the program name only
    }

    @Test fun f28_proxyCommandBeforeProxyJumpWins() {
        val p = plan("28-proxy-first-wins.conf")
        assertEquals(listOf("pw"), p.aliases())
        assertEquals(Route.CloudflareAccess("pw.example.com", AccessAuth.BrowserSignIn), p.h("pw").route)
    }

    @Test fun f29_identityFile() {
        val keys = listOf(key("k-work", "id_work"), key("k-other", "laptop"))
        val p = plan("29-identityfile.conf", keys = keys)
        assertEquals(HostAuth.Key("k-work"), p.h("k1").auth)
        assertEquals(listOf(ImportWarning.KEY_FILE, ImportWarning.KEY_MATCHED), p.codes("k1"))
        assertEquals(HostAuth.AskEveryTime, p.h("k2").auth)
        assertEquals(listOf(ImportWarning.KEY_FILE), p.codes("k2"))
        assertEquals(1, p.ignoredKeywords["identitiesonly"])
        assertEquals(HostAuth.Key("k-work"), p.h("k3").auth) // id_work.pem ↔ key "id_work"
        assertEquals(2, p.codes("k3").count { it == ImportWarning.KEY_FILE })
        assertEquals(1, p.codes("k3").count { it == ImportWarning.KEY_MATCHED })
        // Without Vault keys nothing matches.
        assertEquals(HostAuth.AskEveryTime, plan("29-identityfile.conf").h("k1").auth)
    }

    @Test fun f30_forwards() {
        val p = plan("30-forwards.conf")
        val f = p.h("fw").forwards
        assertEquals(4, f.size)
        assertEquals(ForwardKind.LOCAL, f[0].kind); assertEquals(8080, f[0].bindPort); assertEquals("localhost", f[0].destHost); assertEquals(80, f[0].destPort)
        assertEquals(5432, f[1].bindPort); assertEquals("db.internal.invalid", f[1].destHost); assertEquals(5432, f[1].destPort)
        assertEquals(9000, f[2].bindPort); assertEquals("192.0.2.10", f[2].destHost)
        assertEquals(ForwardKind.DYNAMIC, f[3].kind); assertEquals(1080, f[3].bindPort)
        val c = p.codes("fw")
        assertEquals(1, c.count { it == ImportWarning.BIND_FORCED_LOOPBACK })
        assertEquals(1, c.count { it == ImportWarning.REMOTE_FORWARD_UNSUPPORTED })
        assertEquals(2, c.count { it == ImportWarning.FORWARD_INVALID }) // duplicate 8080, port 80 < 1024
        assertEquals(1, c.count { it == ImportWarning.FORWARD_UNSUPPORTED }) // socket file
        assertEquals(4, f.map { it.id }.toSet().size)
        assertTrue(p.item("fw")!!.valid)
    }

    @Test fun f31_serverAlive() {
        val p = plan("31-serveralive.conf")
        assertEquals(45, p.h("sa1").keepAliveSec)
        assertEquals(3600, p.h("sa2").keepAliveSec)
        assertNull(p.h("sa3").keepAliveSec)
        assertTrue(ImportWarning.BAD_VALUE in p.codes("sa3"))
    }

    @Test fun f32_duplicates() {
        val existing = listOf(
            Host(id = "ex-1", name = "dup", hostname = "dup.example.com", username = "alice"),
            Host(id = "ex-cf", name = "cf", hostname = "cfdup.example.com", username = "bob",
                route = Route.CloudflareAccess("cfdup.example.com", AccessAuth.BrowserSignIn)),
        )
        val p = plan("32-duplicates.conf", hosts = existing)
        assertEquals("ex-1", p.item("d1")!!.duplicateOf)
        assertEquals("ex-1", p.item("d2")!!.duplicateOf) // no user in the config matches any user
        assertTrue(p.item("d2")!!.needsUser)
        assertNull(p.item("d3")!!.duplicateOf) // other user
        assertNull(p.item("d4")!!.duplicateOf) // other port
        assertEquals("ex-cf", p.item("d5")!!.duplicateOf)
    }

    @Test fun f33_missingUserAndBadValues() {
        val p = plan("33-missing-user-bad-values.conf")
        assertTrue(p.item("nu")!!.needsUser)
        assertEquals(22, p.h("badport").port)
        assertTrue(ImportWarning.BAD_VALUE in p.codes("badport"))
        assertEquals("tok.example.com", p.h("tok").hostname) // %h = the alias
        assertTrue(ImportWarning.USER_TOKEN in p.codes("tok"))
        assertTrue(p.item("tok")!!.needsUser)
        assertTrue(ImportWarning.BAD_HOSTNAME in p.codes("badhost"))
        assertFalse(p.item("badhost")!!.valid)
    }

    @Test fun f34_unknownKeywordsCounted() {
        val p = plan("34-unknown-keywords.conf")
        assertEquals(mapOf("compression" to 1, "forwardagent" to 2, "addkeystoagent" to 1, "stricthostkeychecking" to 1), p.ignoredKeywords)
        assertEquals("u", p.h("uk").username)
    }

    @Test fun f35_badLines() {
        val p = plan("35-bad-lines.conf")
        assertEquals(listOf("ok", "after"), p.aliases())
        assertEquals("good", p.h("ok").username)
        assertEquals(2, p.planCodes().count { it == ImportWarning.BAD_LINE })
        val details = p.warnings.filter { it.code == ImportWarning.BAD_LINE }.map { it.detail }
        assertEquals(listOf("35-bad-lines.conf:3", "35-bad-lines.conf:5"), details)
    }

    @Test fun f36_tabsAndSpacing() {
        val p = plan("36-tabs-spacing.conf")
        assertEquals(listOf("tabbed"), p.aliases())
        assertEquals("tabbed.example.com", p.h("tabbed").hostname)
        assertEquals("t", p.h("tabbed").username)
        assertEquals(2205, p.h("tabbed").port)
    }

    @Test fun f37_ipAddresses() {
        val p = plan("37-ip-addresses.conf")
        assertEquals("2001:db8::10", p.h("v6").hostname)
        assertTrue(p.item("v6")!!.valid)
        assertEquals("192.0.2.20", p.h("v4").hostname)
        assertEquals(2206, p.h("v4").port)
    }

    @Test fun f38_globalProxyJump() {
        val p = plan("38-global-proxyjump.conf")
        assertEquals(listOf("bastion", "a", "b"), p.aliases())
        assertEquals(Route.Direct, p.h("bastion").route)
        assertEquals(listOf("bastion"), p.via("a"))
        assertEquals(listOf("bastion"), p.via("b"))
    }

    @Test fun f39_realistic() {
        val p = plan("39-realistic.conf")
        assertEquals(listOf("home-gw", "nas", "web-prod", "web-stage", "pi"), p.aliases())
        for (it in p.items) assertEquals(20, it.host.keepAliveSec)
        assertEquals(2022, p.h("home-gw").port)
        assertTrue(ImportWarning.KEY_FILE in p.codes("home-gw"))
        assertEquals(listOf("home-gw"), p.via("nas"))
        assertEquals(5000, p.h("nas").forwards.single().bindPort)
        assertEquals("web-prod.example.com", p.h("web-prod").hostname)
        assertEquals(Route.CloudflareAccess("web-stage.example.com", AccessAuth.BrowserSignIn), p.h("web-stage").route)
        assertEquals(ForwardKind.DYNAMIC, p.h("pi").forwards.single().kind)
        assertFalse(ImportWarning.BIND_FORCED_LOOPBACK in p.codes("pi"))
        assertEquals(1, p.ignoredKeywords["addkeystoagent"])
        for (it in p.items) assertTrue("${it.alias} valid", it.valid)
    }

    @Test fun f40_noHostName() {
        val p = plan("40-no-hostname.conf")
        assertEquals("nohost", p.h("nohost").hostname)
        assertEquals("onlyuser", p.h("nohost").username)
        assertEquals("emptyalias.example.net", p.h("emptyalias.example.net").hostname)
    }

    @Test fun resolveFillsUsers() {
        val p = plan("10-negation.conf")
        val sel = p.resolve(listOf("bastion", "app"), mapOf("bastion" to " ops "))
        assertEquals(listOf("ops", "everyone"), sel.hosts.map { it.username })
        assertTrue(sel.autoAdded.isEmpty())
        assertNotNull(p.item("bastion"))
    }
}
