package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardField
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.ModelJson
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.model.SnippetProblem
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SnippetStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** 0.4 model additions (POWER_CONTRACT §2) and store APIs (§3): JSON, validation, 0.3 compatibility, stores. */
class ModelPowerTest : PowerTempDir() {
    private fun host(id: String, route: Route = Route.Direct, forwards: List<ForwardSpec> = emptyList(), hostname: String = "$id.example.com") =
        Host(id = id, name = id, hostname = hostname, username = "ops", route = route, forwards = forwards)

    private fun codes(h: Host, lookup: ((String) -> Host?)? = null) = h.validate(lookup).map { it.field to it.error.code }

    // ------------------------------------------------------------------------------------------ JSON

    @Test fun jumpRouteJson() {
        assertEquals("""{"type":"jump","via":["a","b"]}""", Json.write(ModelJson.routeToJson(Route.Jump(listOf("a", "b")))))
        val hosts = listOf(
            host("t", Route.Jump(listOf("a", "b", "c"))),
            host("cf", Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken("tok1"))),
            host("d"),
        )
        assertEquals(hosts, ModelJson.decodeHosts(ModelJson.encodeHosts(hosts)))
        // An empty chain survives the round trip (validate reports it; loading never fails on it).
        assertEquals(Route.Jump(emptyList()), ModelJson.decodeHosts(ModelJson.encodeHosts(listOf(host("e", Route.Jump(emptyList()))))).single().route)
    }

    @Test fun forwardsJson() {
        val fw = listOf(
            ForwardSpec("f1", ForwardKind.LOCAL, 8080, "localhost", 80, "web ui", autoStart = true),
            ForwardSpec("f2", ForwardKind.DYNAMIC, 1080),
            ForwardSpec("f3", ForwardKind.LOCAL, 5433, "db.internal.invalid", 5432),
        )
        val h = host("h", forwards = fw)
        assertEquals(h, ModelJson.decodeHosts(ModelJson.encodeHosts(listOf(h))).single())
        val f2 = Json.write(ModelJson.forwardToJson(fw[1]))
        assertEquals("""{"id":"f2","kind":"dynamic","bind_port":1080}""", f2) // no dest fields for SOCKS
        // No forwards = no key at all (what a 0.3 build writes and reads).
        assertFalse(Json.write(ModelJson.hostToJson(host("plain"))).contains("forwards"))
        // A forward kind from a newer build is skipped, never fatal.
        val text = """{"schema":1,"kind":"consolu.hosts","items":[{"id":"x","hostname":"x.example.com","username":"u",
            "forwards":[{"id":"r","kind":"remote","bind_port":2000},{"id":"l","kind":"local","bind_port":2001,"dest_host":"localhost","dest_port":22}]}]}"""
        assertEquals(listOf(ForwardSpec("l", ForwardKind.LOCAL, 2001, "localhost", 22)), ModelJson.decodeHosts(text).single().forwards)
    }

    @Test fun settingsJsonAndNormalized() {
        val s = Settings(theme = Theme.LIGHT, appLock = true, lockAfterSec = 300, hideInRecents = true)
        assertEquals(s, ModelJson.decodeSettings(ModelJson.encodeSettings(s)))
        val o = ModelJson.settingsToJson(s)
        assertEquals(true, o["app_lock"]); assertEquals(300, o["lock_after_sec"]); assertEquals(true, o["hide_in_recents"])
        // Off-list lock delays snap to the nearest choice (ties → shorter).
        val snaps = mapOf(-5 to 0, 0 to 0, 29 to 0, 31 to 60, 100 to 60, 180 to 60, 181 to 300, 200 to 300, 600 to 300, 601 to 900, 100_000 to 900)
        for ((inp, want) in snaps) {
            assertEquals("snap $inp", want, Settings.snapLockAfter(inp))
            assertEquals("normalized $inp", want, Settings(lockAfterSec = inp).normalized().lockAfterSec)
        }
        for (c in Settings.LOCK_AFTER_CHOICES) assertEquals(c, Settings(lockAfterSec = c).normalized().lockAfterSec)
        val odd = """{"schema":1,"kind":"consolu.settings","value":{"lock_after_sec":100,"app_lock":true}}"""
        assertEquals(Settings(appLock = true, lockAfterSec = 60), ModelJson.decodeSettings(odd))
        // Defaults: lock off, 1 min, Recents not hidden.
        assertEquals(false, Settings().appLock); assertEquals(60, Settings().lockAfterSec); assertEquals(false, Settings().hideInRecents)
    }

    @Test fun snippetJson() {
        val s = listOf(
            Snippet("s1", "logs", "journalctl -u {{svc}} -f", listOf("h1", "h2"), sendEnter = true, createdAt = 1, updatedAt = 2, lastUsedAt = 3, useCount = 4),
            Snippet("s2", "多行", "cd /etc\nls -la", createdAt = 5, updatedAt = 6),
        )
        assertEquals(s, ModelJson.decodeSnippets(ModelJson.encodeSnippets(s)))
        val neg = """{"schema":1,"kind":"consolu.snippets","items":[{"id":"n","name":"n","body":"b","use_count":-3}]}"""
        assertEquals(0, ModelJson.decodeSnippets(neg).single().useCount)
    }

    /** Files exactly as a 0.3 build writes them (no forwards, no snippets file, no 0.4 settings keys) still load. */
    @Test fun files03Load() {
        val hostsFile = File(dir, "hosts.json")
        hostsFile.writeText("""{
  "schema": 1,
  "kind": "consolu.hosts",
  "items": [
    {"id": "h1", "name": "web", "hostname": "web.example.com", "port": 22, "username": "alice",
     "route": {"type": "direct"}, "auth": {"type": "ask"}, "created_at": 10, "updated_at": 11},
    {"id": "h2", "name": "cf", "hostname": "internal.example.com", "port": 2222, "username": "bob", "group": "lab",
     "route": {"type": "cloudflare_access", "access_hostname": "ssh.example.com", "auth": {"type": "browser"}},
     "auth": {"type": "key", "key_id": "k1"}, "keepalive_sec": 15, "created_at": 12, "updated_at": 13}
  ]
}
""")
        val hs = HostStore(hostsFile, direct).all()
        assertEquals(2, hs.size)
        assertTrue(hs.all { it.forwards.isEmpty() })
        assertEquals(Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn), hs[1].route)
        assertEquals(HostAuth.Key("k1"), hs[1].auth)

        val settingsFile = File(dir, "settings.json")
        settingsFile.writeText("""{"schema": 1, "kind": "consolu.settings", "value": {"theme": "dark", "terminal_font_size_sp": 14,
            "key_bar_layout": [], "bell": "haptic", "keepalive_sec_default": 20, "tmux_default": true, "confirm_on_exit": false, "keep_screen_on": true}}""")
        val st = SettingsStore(settingsFile, direct)
        val s = st.get()
        assertNull(st.lastLoadProblem)
        assertEquals(Theme.DARK, s.theme); assertEquals(20, s.keepAliveSecDefault)
        assertEquals(false, s.appLock); assertEquals(60, s.lockAfterSec); assertEquals(false, s.hideInRecents)

        // No snippets.json yet = empty list, and the first save creates it.
        val sn = SnippetStore(File(dir, "snippets.json"), direct)
        assertTrue(sn.all().isEmpty())
        sn.save(Snippet("s", "uptime", "uptime"))
        assertEquals(1, SnippetStore(File(dir, "snippets.json"), direct).all().size)
    }

    // ------------------------------------------------------------------------------------------ validation

    @Test fun jumpValidation() {
        val a = host("a")
        val b = host("b", Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn))
        val c = host("c")
        val j = host("j", Route.Jump(listOf("a")))
        val saved = listOf(a, b, c, j).associateBy { it.id }
        val lookup: (String) -> Host? = { saved[it] }

        assertEquals(emptyList<Any>(), codes(host("t", Route.Jump(listOf("b", "a", "c"))), lookup)) // 3 hops, hop 1 via Access: fine
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_NO_HOPS), codes(host("t", Route.Jump(emptyList()))))
        assertTrue(codes(host("t", Route.Jump(listOf("a", "b", "c", "x"))), lookup).contains(HostField.ROUTE to ParseErrorCode.JUMP_TOO_MANY))
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_SELF), codes(host("t", Route.Jump(listOf("a", "t"))), lookup))
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_DUPLICATE), codes(host("t", Route.Jump(listOf("a", "a"))), lookup))
        // Without a lookup only the structural checks run.
        assertEquals(emptyList<Any>(), codes(host("t", Route.Jump(listOf("gone")))))
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_UNKNOWN_HOP), codes(host("t", Route.Jump(listOf("gone"))), lookup))
        // Strict on EVERY hop (C08 13:36): a Jump host as hop 1 and as hop 2 are both refused.
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_HOP_IS_JUMP), codes(host("t", Route.Jump(listOf("j"))), lookup))
        assertEquals(listOf(HostField.ROUTE to ParseErrorCode.JUMP_HOP_IS_JUMP), codes(host("t", Route.Jump(listOf("a", "j"))), lookup))
        val detail = host("t", Route.Jump(listOf("a", "j"))).validate(lookup).single().error.detail
        assertEquals("j", detail)
        assertTrue(ParseErrorCode.JUMP_HOP_IS_JUMP.en.contains("put its hops in this chain instead"))
        assertTrue(ParseErrorCode.JUMP_HOP_IS_JUMP.zhTW.contains("跳板主機"))
        // Ordinary field checks still run on a Jump host (hostname can be a private address the last hop reaches).
        assertEquals(emptyList<Any>(), codes(host("t", Route.Jump(listOf("a")), hostname = "10.0.0.5"), lookup))
        assertTrue(codes(host("t", Route.Jump(listOf("a")), hostname = ""), lookup).any { it.first == HostField.HOSTNAME })
    }

    @Test fun forwardValidation() {
        fun fc(f: ForwardSpec) = f.validate().map { it.field to it.error.code }
        assertEquals(emptyList<Any>(), fc(ForwardSpec("f", ForwardKind.LOCAL, 1024, "localhost", 1)))
        assertEquals(emptyList<Any>(), fc(ForwardSpec("f", ForwardKind.LOCAL, 65535, "2001:db8::1", 65535)))
        assertEquals(listOf(ForwardField.BIND_PORT to ParseErrorCode.FORWARD_PORT_RANGE), fc(ForwardSpec("f", ForwardKind.DYNAMIC, 1023)))
        assertEquals(listOf(ForwardField.BIND_PORT to ParseErrorCode.FORWARD_PORT_RANGE), fc(ForwardSpec("f", ForwardKind.DYNAMIC, 65536)))
        assertEquals(listOf(ForwardField.BIND_PORT to ParseErrorCode.FORWARD_PORT_RANGE), fc(ForwardSpec("f", ForwardKind.LOCAL, 80, "localhost", 80)))
        assertEquals(listOf(ForwardField.DEST_HOST to ParseErrorCode.MISSING_HOST), fc(ForwardSpec("f", ForwardKind.LOCAL, 8080, " ", 80)))
        assertEquals(listOf(ForwardField.DEST_PORT to ParseErrorCode.PORT_RANGE), fc(ForwardSpec("f", ForwardKind.LOCAL, 8080, "localhost", 0)))
        assertTrue(fc(ForwardSpec("f", ForwardKind.LOCAL, 8080, "bad host!", 80)).single().first == ForwardField.DEST_HOST)
        // DYNAMIC ignores dest fields entirely.
        assertEquals(emptyList<Any>(), fc(ForwardSpec("f", ForwardKind.DYNAMIC, 1080, "", 0)))

        assertEquals("127.0.0.1:8080 → localhost:80", ForwardSpec("f", ForwardKind.LOCAL, 8080, "localhost", 80).summary())
        assertEquals("127.0.0.1:8080 → [2001:db8::1]:80", ForwardSpec("f", ForwardKind.LOCAL, 8080, "2001:db8::1", 80).summary())
        assertEquals("127.0.0.1:1080 (SOCKS)", ForwardSpec("f", ForwardKind.DYNAMIC, 1080).summary())

        // Host level: one error per bad forward, duplicate local ports, the 16 cap.
        val dup = host("h", forwards = listOf(ForwardSpec("a", ForwardKind.DYNAMIC, 1080), ForwardSpec("b", ForwardKind.LOCAL, 1080, "localhost", 22)))
        assertEquals(listOf(HostField.FORWARDS to ParseErrorCode.FORWARD_DUP_PORT), codes(dup))
        val bad = host("h", forwards = listOf(ForwardSpec("a", ForwardKind.LOCAL, 80, "", 0)))
        assertEquals(listOf(HostField.FORWARDS to ParseErrorCode.FORWARD_PORT_RANGE), codes(bad))
        val max = host("h", forwards = (0 until 16).map { ForwardSpec("f$it", ForwardKind.DYNAMIC, 2000 + it) })
        assertEquals(emptyList<Any>(), codes(max))
        val over = host("h", forwards = (0 until 17).map { ForwardSpec("f$it", ForwardKind.DYNAMIC, 2000 + it) })
        assertEquals(listOf(HostField.FORWARDS to ParseErrorCode.FORWARD_TOO_MANY), codes(over))
    }

    @Test fun errorTextsForNewCodes() {
        val fresh = listOf(
            ParseErrorCode.JUMP_NO_HOPS, ParseErrorCode.JUMP_TOO_MANY, ParseErrorCode.JUMP_SELF, ParseErrorCode.JUMP_DUPLICATE,
            ParseErrorCode.JUMP_UNKNOWN_HOP, ParseErrorCode.JUMP_HOP_IS_JUMP, ParseErrorCode.FORWARD_PORT_RANGE,
            ParseErrorCode.FORWARD_DUP_PORT, ParseErrorCode.FORWARD_TOO_MANY,
        )
        assertEquals(9, fresh.size)
        for (c in fresh) {
            assertTrue("$c en", c.en.isNotBlank() && !c.en.endsWith("."))
            assertTrue("$c zh", c.zhTW.isNotBlank() && c.zhTW.any { it.code > 0x2E80 })
        }
        assertTrue(ParseErrorCode.JUMP_TOO_MANY.en.contains(Route.Jump.MAX_HOPS.toString()))
        assertTrue(ParseErrorCode.FORWARD_TOO_MANY.en.contains(ForwardSpec.MAX_PER_HOST.toString()))
        assertTrue(ParseErrorCode.FORWARD_PORT_RANGE.en.contains(ForwardSpec.MIN_BIND_PORT.toString()))
    }

    @Test fun knownHostIdForJump() {
        assertEquals("web.example.com:2222", KnownHost.idFor(host("t", Route.Jump(listOf("a")), hostname = "Web.Example.com").copy(port = 2222)))
        assertEquals("[2001:db8::1]:22", KnownHost.idFor(host("t", Route.Jump(listOf("a")), hostname = "2001:db8::1")))
        assertEquals(KnownHost.idFor(host("t", hostname = "10.0.0.5")), KnownHost.idFor(host("t", Route.Jump(listOf("a")), hostname = "10.0.0.5")))
        assertEquals("cf:ssh.example.com", KnownHost.idFor(host("t", Route.CloudflareAccess("SSH.example.com", AccessAuth.BrowserSignIn))))
    }

    @Test fun snippetValidation() {
        assertEquals(emptyList<SnippetProblem>(), Snippet("s", "n", "b").validate())
        assertEquals(listOf(SnippetProblem.NAME_EMPTY, SnippetProblem.BODY_EMPTY), Snippet("s", " ", "\n").validate())
        assertEquals(listOf(SnippetProblem.NAME_TOO_LONG), Snippet("s", "x".repeat(81), "b").validate())
        assertEquals(emptyList<SnippetProblem>(), Snippet("s", "x".repeat(80), "b".repeat(Snippet.MAX_BODY_BYTES)).validate())
        assertEquals(listOf(SnippetProblem.BODY_TOO_LONG), Snippet("s", "n", "b".repeat(Snippet.MAX_BODY_BYTES + 1)).validate())
        assertEquals(listOf(SnippetProblem.BODY_TOO_LONG), Snippet("s", "n", "中".repeat(Snippet.MAX_BODY_BYTES / 3 + 1)).validate()) // bytes, not chars
        val g = Snippet("s", "n", "b")
        assertTrue(g.isGlobal && g.appliesTo(null) && g.appliesTo("h1"))
        val own = g.copy(hostIds = listOf("h1"))
        assertTrue(own.appliesTo("h1")); assertFalse(own.appliesTo("h2")); assertFalse(own.appliesTo(null))
    }

    // ------------------------------------------------------------------------------------------ stores

    @Test fun snippetStore() {
        var now = 1000L
        val f = File(dir, "snippets.json")
        val st = SnippetStore(f, direct) { now }
        val g1 = st.save(Snippet("g1", "  disk  ", "df -h"))
        assertEquals("disk", g1.name); assertEquals(1000L, g1.createdAt); assertEquals(1000L, g1.updatedAt)
        now = 2000L
        st.save(Snippet("g2", "mem", "free -m"))
        st.save(Snippet("o1", "web logs", "tail -f /var/log/nginx/error.log", listOf("h1", "h1", "h2")))
        assertEquals(listOf("h1", "h2"), st.get("o1")!!.hostIds) // duplicates dropped
        now = 3000L
        val again = st.save(st.get("g1")!!.copy(body = "df -hT", createdAt = 0L))
        assertEquals(1000L, again.createdAt); assertEquals(3000L, again.updatedAt) // createdAt kept on edit

        try { st.save(Snippet("bad", "", "x")); fail("saved an unnamed snippet") } catch (e: IllegalArgumentException) { /* expected */ }
        assertNull(st.get("bad"))

        // forHost: own first, then global; each by lastUsedAt desc (never used last), then name.
        now = 4000L; st.markUsed("g2")
        now = 5000L; st.markUsed("g2")
        assertEquals(2, st.get("g2")!!.useCount); assertEquals(5000L, st.get("g2")!!.lastUsedAt)
        st.markUsed("nope") // no-op
        assertEquals(listOf("o1", "g2", "g1"), st.forHost("h1").map { it.id })
        assertEquals(listOf("g2", "g1"), st.forHost("h9").map { it.id })
        assertEquals(listOf("g2", "g1"), st.forHost(null).map { it.id })

        val copy = st.duplicate("g2")!!
        assertEquals("mem (copy)", copy.name); assertEquals(0, copy.useCount); assertNull(copy.lastUsedAt)
        assertTrue(copy.id != "g2")
        assertNull(st.duplicate("nope"))

        // Deleting host h1: o1 keeps h2; a snippet only for h1 becomes global, never lost.
        st.save(Snippet("o2", "only h1", "whoami", listOf("h1")))
        assertEquals(2, st.dropHost("h1"))
        assertEquals(listOf("h2"), st.get("o1")!!.hostIds)
        assertTrue(st.get("o2")!!.isGlobal)
        assertEquals(0, st.dropHost("h1"))

        assertTrue(st.delete(copy.id)); assertFalse(st.delete(copy.id))
        // Persisted: a fresh store on the same file sees the same list.
        assertEquals(st.all(), SnippetStore(f, direct).all())
    }

    @Test fun hostStoreAdditions() {
        var now = 100L
        val f = File(dir, "hosts.json")
        val st = HostStore(f, direct) { now }
        val saved = st.saveAll(listOf(
            host("a").copy(group = "lab", tags = listOf("Prod", "db")),
            host("b").copy(group = "lab", tags = listOf("prod", " web ")),
            host("c").copy(group = "home", createdAt = 7L),
            host("t", Route.Jump(listOf("a", "b"))),
            host("u", Route.Jump(listOf("b"))),
        ))
        assertEquals(5, saved.size)
        assertEquals(100L, st.get("a")!!.createdAt); assertEquals(7L, st.get("c")!!.createdAt); assertEquals(100L, st.get("c")!!.updatedAt)
        assertTrue(st.saveAll(emptyList()).isEmpty())

        assertEquals(listOf("db", "Prod", "web"), st.tags()) // trimmed, case-insensitive distinct, first spelling wins

        assertEquals(listOf("t"), st.usingAsHop("a").map { it.id })
        assertEquals(listOf("t", "u"), st.usingAsHop("b").map { it.id }.sorted())
        assertTrue(st.usingAsHop("c").isEmpty())

        now = 200L
        assertEquals(2, st.renameGroup("lab", " servers "))
        assertEquals("servers", st.get("a")!!.group); assertEquals(200L, st.get("a")!!.updatedAt)
        assertEquals(0, st.renameGroup("lab", "x"))
        assertEquals(1, st.renameGroup("home", "  "))
        assertNull(st.get("c")!!.group)
        assertEquals(listOf("servers"), st.groups())

        assertEquals(2, st.removeAll(listOf("t", "u", "nope")))
        assertEquals(0, st.removeAll(emptyList()))
        assertEquals(listOf("a", "b", "c"), HostStore(f, direct).all().map { it.id }) // persisted
        // findSame still matches Direct hosts only (an imported Jump target is never "the same" as a Direct one).
        assertEquals("a", st.findSame("ops", "A.EXAMPLE.COM", 22)?.id)
    }
}
