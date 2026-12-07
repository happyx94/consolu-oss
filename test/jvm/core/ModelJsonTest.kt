package com.lulabs.consolu.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonCodecTest {
    @Test
    fun roundTripsValues() {
        val v = linkedMapOf<String, Any?>(
            "s" to "a\"b\\c\n\t\u0001 例子 😀", "i" to 42L, "neg" to -7L, "big" to 9_007_199_254_740_993L, "d" to 1.5, "t" to true, "f" to false,
            "n" to null, "list" to listOf(1L, "x", listOf<Any?>(), mapOf<String, Any?>()), "obj" to linkedMapOf("k" to "v"),
        )
        for (pretty in listOf(false, true)) {
            val text = Json.write(v, pretty)
            assertEquals(v, Json.parse(text))
        }
        assertEquals("{\"a\":[1,2],\"b\":{}}", Json.write(linkedMapOf("a" to listOf(1L, 2L), "b" to emptyMap<String, Any?>())))
    }

    @Test
    fun parsesEscapesAndNumbers() {
        assertEquals("é😀", Json.parse("\"\\u00e9\\ud83d\\ude00\""))
        assertEquals(1e3, Json.parse("1e3"))
        assertEquals(0L, Json.parse("0"))
        assertEquals(-0.25, Json.parse("-0.25"))
        assertEquals(listOf(true, false, null), Json.parse(" [ true , false , null ] "))
    }

    @Test
    fun rejectsBadJson() {
        val bad = listOf("", "{", "[1,]", "{\"a\":1,}", "01", "1.", "-", "\"\\x\"", "\"abc", "tru", "{\"a\" 1}", "[1] 2", "{'a':1}", "\"a\u0001\"", "[".repeat(100) + "]".repeat(100))
        for (b in bad) {
            try {
                Json.parse(b); fail("accepted [$b]")
            } catch (e: Json.ParseException) { /* ok */ }
        }
    }

    @Test
    fun typedReaderErrorsNameThePath() {
        val o = JsonObj(Json.parseObject("{\"a\":{\"b\":\"x\"},\"n\":1.5}"))
        try { o.obj("a").int("b"); fail() } catch (e: JsonObj.SchemaException) { assertTrue(e.message!!, e.message!!.contains("a.b")) }
        try { o.long("n"); fail() } catch (e: JsonObj.SchemaException) { /* not an integer */ }
        assertEquals(7, o.int("missing", 7))
        assertNull(o.strOrNull("missing"))
    }
}

class ModelJsonTest {
    private val fullHost = Host(
        id = "h1", name = "Home server", hostname = "例子.台灣", port = 2222, username = "alice", group = "Home", tags = listOf("nas", "prod"),
        color = HostColor.TEAL, pinned = true, route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken("cf1")),
        auth = HostAuth.Key("k1"), tmuxAutoAttach = true, keepAliveSec = 45, lastConnectedAt = 1_731_300_000_000L, notes = "line1\nline2 \"q\"",
        createdAt = 1L, updatedAt = 2L,
    )

    @Test
    fun hostsRoundTrip() {
        val hosts = listOf(
            fullHost,
            Host(id = "h2", name = "", hostname = "10.0.0.1", username = "root"),
            Host(id = "h3", name = "b", hostname = "2001:db8::1", username = "u", route = Route.CloudflareAccess("a.example", AccessAuth.BrowserSignIn), auth = HostAuth.Password("v_x")),
        )
        val text = ModelJson.encodeHosts(hosts)
        assertEquals(hosts, ModelJson.decodeHosts(text))
        assertEquals(1, ModelJson.schemaOf(text))
        assertTrue(text.contains("\"kind\": \"consolu.hosts\""))
    }

    @Test
    fun keysCfKnownSettingsRoundTrip() {
        val keys = listOf(KeyEntry("k1", "Pixel", KeyType.ED25519, 256, "ssh-ed25519 AAAA consolu@pixel", "SHA256:abc", 5L, true, "v_1", "imported"))
        assertEquals(keys, ModelJson.decodeKeys(ModelJson.encodeKeys(keys)))
        val cf = listOf(
            CfIdentity("c1", "ssh.example.com", CfIdentityKind.BROWSER, "", "me@example.com", null, 1_800_000_000_000L, "v_2", 1L, 2L),
            CfIdentity("c2", "ssh.example.com", CfIdentityKind.SERVICE_TOKEN, "CI token", null, "abcd1234…", null, "v_3", 1L, 2L),
        )
        assertEquals(cf, ModelJson.decodeCfIdentities(ModelJson.encodeCfIdentities(cf)))
        val kh = listOf(KnownHost("box:22", "ssh-ed25519", "SHA256:x", "AAAA", 10L, 20L, "box"))
        assertEquals(kh, ModelJson.decodeKnownHosts(ModelJson.encodeKnownHosts(kh)))
        val s = Settings(Theme.DARK, 15.5f, listOf("esc", "tab", "ctrl"), Bell.HAPTIC, 60, true, false)
        assertEquals(s, ModelJson.decodeSettings(ModelJson.encodeSettings(s)))
        val s2 = s.copy(keepScreenOn = false)
        assertEquals(s2, ModelJson.decodeSettings(ModelJson.encodeSettings(s2)))
        assertTrue("keepScreenOn defaults on (ui's UiPrefs default)", Settings().keepScreenOn)
    }

    @Test
    fun settingsDefaultsAndNormalize() {
        assertEquals(Settings(), ModelJson.decodeSettings("{\"schema\":1,\"kind\":\"consolu.settings\"}"))
        val s = ModelJson.decodeSettings("{\"schema\":1,\"kind\":\"consolu.settings\",\"value\":{\"theme\":\"weird\",\"bell\":\"haptic\"}}")
        assertEquals(Theme.SYSTEM, s.theme); assertEquals(Bell.HAPTIC, s.bell)
        val n = Settings(terminalFontSizeSp = 99f, keepAliveSecDefault = -5).normalized()
        assertEquals(32f, n.terminalFontSizeSp, 0f); assertEquals(0, n.keepAliveSecDefault)
    }

    @Test
    fun migratesSchema0() {
        val v0 = """{"hosts":[{"id":"a","name":"","hostname":"box","user":"ubuntu","route":"direct","auth":"ask"}]}"""
        val hosts = ModelJson.decodeHosts(v0)
        assertEquals(1, hosts.size)
        assertEquals("ubuntu", hosts[0].username)
        assertEquals(Route.Direct, hosts[0].route)
        assertEquals(HostAuth.AskEveryTime, hosts[0].auth)
        assertEquals(22, hosts[0].port)
        val bare = ModelJson.wrapLegacyArray(ModelJson.KIND_HOSTS, """[{"id":"b","hostname":"h","username":"u"}]""")
        assertEquals("b", ModelJson.decodeHosts(bare).single().id)
    }

    @Test
    fun refusesNewerSchemaAndWrongKind() {
        try {
            ModelJson.decodeHosts("{\"schema\":2,\"kind\":\"consolu.hosts\",\"items\":[]}"); fail()
        } catch (e: ModelJson.NewerSchemaException) {
            assertEquals(2, e.found)
        }
        try {
            ModelJson.decodeHosts(ModelJson.encodeKeys(emptyList())); fail()
        } catch (e: ModelJson.WrongKindException) {
            assertEquals("consolu.keys", e.found)
        }
    }

    @Test
    fun unknownFieldsIgnoredMissingRequiredFail() {
        val t = "{\"schema\":1,\"kind\":\"consolu.hosts\",\"items\":[{\"id\":\"a\",\"hostname\":\"h\",\"username\":\"u\",\"future\":{\"x\":1}}]}"
        assertEquals("a", ModelJson.decodeHosts(t).single().id)
        try {
            ModelJson.decodeHosts("{\"schema\":1,\"kind\":\"consolu.hosts\",\"items\":[{\"hostname\":\"h\"}]}"); fail()
        } catch (e: JsonObj.SchemaException) { /* id missing */ }
    }
}
