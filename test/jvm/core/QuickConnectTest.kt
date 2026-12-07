package com.lulabs.consolu.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Quick-connect parser: one JUnit test per case. `ok` cases give the expected user / host / ascii host / port /
 * portExplicit / kind; `bad` cases give the expected error code.
 */
@RunWith(Parameterized::class)
class QuickConnectCasesTest(private val name: String, private val input: String, private val expect: Expect) {

    sealed class Expect {
        data class Ok(val user: String?, val host: String, val ascii: String, val port: Int, val explicit: Boolean, val kind: HostKind) : Expect()
        data class Bad(val code: ParseErrorCode) : Expect()
    }

    companion object {
        private fun ok(input: String, user: String?, host: String, port: Int = 22, explicit: Boolean = port != 22, kind: HostKind = HostKind.NAME, ascii: String = host) =
            arrayOf<Any>(input, input, Expect.Ok(user, host, ascii, port, explicit, kind))

        private fun bad(input: String, code: ParseErrorCode) = arrayOf<Any>("bad: $input", input, Expect.Bad(code))

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf(
            // ---- valid
            ok("server", null, "server"),
            ok("user@server", "user", "server"),
            ok("user@server:2222", "user", "server", 2222),
            ok("user@server:22", "user", "server", 22, explicit = true),
            ok("  alice@web-1.example.com  ", "alice", "web-1.example.com"),
            ok("Root@Example.COM", "Root", "example.com"),
            ok("ssh://user@host", "user", "host"),
            ok("ssh://user@host:2200", "user", "host", 2200),
            ok("ssh://user@host:2200/", "user", "host", 2200),
            ok("SSH://user@host", "user", "host"),
            ok("ssh://host", null, "host"),
            ok("ssh://us%65r@host", "user", "host"),
            ok("ssh://user;fingerprint=SHA256-abc@host", "user", "host"),
            ok("10.0.0.5", null, "10.0.0.5", kind = HostKind.IPV4),
            // Documentation address (RFC 5737 TEST-NET-3): fixtures never use real hosts (review-sec-0.4 H-1).
            ok("ubuntu@203.0.113.7:22", "ubuntu", "203.0.113.7", 22, explicit = true, kind = HostKind.IPV4),
            ok("[2001:db8::1]:2222", null, "2001:db8::1", 2222, kind = HostKind.IPV6),
            ok("user@[2001:DB8::1]", "user", "2001:db8::1", kind = HostKind.IPV6),
            ok("2001:db8::1", null, "2001:db8::1", kind = HostKind.IPV6),
            ok("::1", null, "::1", kind = HostKind.IPV6),
            ok("user@[fe80::1%wlan0]:22", "user", "fe80::1%wlan0", 22, explicit = true, kind = HostKind.IPV6),
            ok("[::ffff:192.0.2.1]:22", null, "::ffff:192.0.2.1", 22, explicit = true, kind = HostKind.IPV6),
            ok("例子.台灣", null, "例子.台灣", ascii = "xn--fsqu00a.xn--kpry57d"),
            ok("me@bücher.example", "me", "bücher.example", ascii = "xn--bcher-kva.example"),
            ok("host.local.", null, "host.local"),
            ok("my_host.lan", null, "my_host.lan"),
            ok("me@corp@host", "me@corp", "host"),
            ok("ssh -p 2222 user@host", "user", "host", 2222),
            ok("ssh user@host -p 2022", "user", "host", 2022),
            ok("ssh -l admin host", "admin", "host"),
            ok("ssh -l admin other@host", "admin", "host"),
            ok("-p2222 host", null, "host", 2222),
            ok("ssh -p 22 user@host:2222", "user", "host", 22, explicit = true),
            ok("user@host:02222", "user", "host", 2222),
            ok("a", null, "a"),
            // ---- invalid
            bad("", ParseErrorCode.EMPTY),
            bad("   ", ParseErrorCode.EMPTY),
            bad("@host", ParseErrorCode.MISSING_USER),
            bad("user@", ParseErrorCode.MISSING_HOST),
            bad("user@host:", ParseErrorCode.MISSING_PORT),
            bad("user@host:abc", ParseErrorCode.PORT_NOT_NUMBER),
            bad("user@host:0", ParseErrorCode.PORT_RANGE),
            bad("user@host:65536", ParseErrorCode.PORT_RANGE),
            bad("user@host:99999999999", ParseErrorCode.PORT_RANGE),
            bad("[2001:db8::1", ParseErrorCode.UNCLOSED_BRACKET),
            bad("[2001:db8::1]x", ParseErrorCode.BAD_IPV6),
            bad("[host]", ParseErrorCode.BAD_IPV6),
            bad("2001:db8:::1", ParseErrorCode.BAD_IPV6),
            bad("1:2:3:4:5:6:7:8:9", ParseErrorCode.BAD_IPV6),
            bad("12345::1", ParseErrorCode.BAD_IPV6),
            bad("256.1.1.1", ParseErrorCode.BAD_IPV4),
            bad("1.2.3", ParseErrorCode.BAD_IPV4),
            bad("ho st", ParseErrorCode.EXTRA_ARGS),
            bad("user@ho\tst", ParseErrorCode.EXTRA_ARGS),
            bad("host..example", ParseErrorCode.EMPTY_LABEL),
            bad(".host", ParseErrorCode.EMPTY_LABEL),
            bad("-host.example", ParseErrorCode.LABEL_HYPHEN),
            bad("host-.example", ParseErrorCode.LABEL_HYPHEN),
            bad("ho\$t", ParseErrorCode.BAD_HOSTNAME_CHAR),
            bad("a".repeat(64) + ".com", ParseErrorCode.LABEL_TOO_LONG),
            bad(List(60) { "abcd" }.joinToString("."), ParseErrorCode.HOST_TOO_LONG),
            bad("http://host", ParseErrorCode.BAD_SCHEME),
            bad("sftp://user@host", ParseErrorCode.BAD_SCHEME),
            bad("ssh://user@host/path", ParseErrorCode.URI_HAS_PATH),
            bad("ssh://user@host?x=1", ParseErrorCode.URI_HAS_QUERY),
            bad("ssh://user:pw@host", ParseErrorCode.PASSWORD_IN_URI),
            bad("ssh://us%zzer@host", ParseErrorCode.BAD_PERCENT),
            bad("ssh -i key host", ParseErrorCode.UNSUPPORTED_OPTION),
            bad("ssh -p", ParseErrorCode.MISSING_OPTION_VALUE),
            bad("ssh -p 70000 host", ParseErrorCode.PORT_RANGE),
            bad("ssh -l admin", ParseErrorCode.MISSING_HOST),
            bad("ssh host1 host2", ParseErrorCode.EXTRA_ARGS),
            bad("us\u0001er@host", ParseErrorCode.BAD_USER),
            bad("u".repeat(300) + "@host", ParseErrorCode.USER_TOO_LONG),
        )
    }

    @Test
    fun parse() {
        val r = QuickConnect.parse(input)
        when (val e = expect) {
            is Expect.Ok -> {
                if (r !is QuickConnect.Result.Ok) fail("expected Ok for [$input], got $r")
                val t = (r as QuickConnect.Result.Ok).target
                assertEquals("user", e.user, t.username)
                assertEquals("host", e.host, t.hostname)
                assertEquals("ascii", e.ascii, t.asciiHostname)
                assertEquals("port", e.port, t.port)
                assertEquals("portExplicit", e.explicit, t.portExplicit)
                assertEquals("kind", e.kind, t.kind)
            }
            is Expect.Bad -> {
                if (r !is QuickConnect.Result.Err) fail("expected ${e.code} for [$input], got $r")
                assertEquals(e.code, (r as QuickConnect.Result.Err).error.code)
            }
        }
    }
}

class QuickConnectMiscTest {
    @Test
    fun everyErrorHasBothLanguages() {
        for (c in ParseErrorCode.values()) {
            assertTrue(c.name, c.en.isNotBlank() && c.zhTW.isNotBlank() && c.en != c.zhTW)
            assertEquals(c.zhTW, ParseError(c).message(zhTW = true))
        }
    }

    @Test
    fun formatRoundTrips() {
        assertEquals("user@host", QuickConnect.format("user", "host", 22))
        assertEquals("user@host:2222", QuickConnect.format("user", "host", 2222))
        assertEquals("[2001:db8::1]:2222", QuickConnect.format(null, "2001:db8::1", 2222))
        for (s in listOf("user@host:2222", "user@[2001:db8::1]:2200", "host", "me@corp@host:2")) {
            val t = (QuickConnect.parse(s) as QuickConnect.Result.Ok).target
            assertEquals(s, t.toString())
            assertEquals(t, (QuickConnect.parse(t.toString()) as QuickConnect.Result.Ok).target)
        }
    }

    @Test
    fun toHostAndValidate() {
        val t = (QuickConnect.parse("ubuntu@web-1:2222") as QuickConnect.Result.Ok).target
        val h = t.toHost("h1", 1000L)
        assertEquals("web-1", h.hostname); assertEquals(2222, h.port); assertEquals("ubuntu", h.username)
        assertEquals("ubuntu@web-1:2222", h.displayName)
        assertTrue(h.validate().isEmpty())
        val bad = h.copy(port = 0, username = "", route = Route.CloudflareAccess("198.51.100.4", AccessAuth.BrowserSignIn), keepAliveSec = -1)
        val fields = bad.validate().map { it.field }.toSet()
        assertEquals(setOf(HostField.PORT, HostField.USERNAME, HostField.ACCESS_HOSTNAME, HostField.KEEPALIVE), fields)
    }

    @Test
    fun knownHostIds() {
        val base = Host(id = "x", name = "", hostname = "Web-1.Example.com", port = 22, username = "u")
        assertEquals("web-1.example.com:22", KnownHost.idFor(base))
        assertEquals("[2001:db8::1]:2222", KnownHost.idFor(base.copy(hostname = "2001:DB8::1", port = 2222)))
        assertEquals("xn--fsqu00a.xn--kpry57d:22", KnownHost.idFor(base.copy(hostname = "例子.台灣")))
        assertEquals("cf:ssh.example.com", KnownHost.idFor(base.copy(route = Route.CloudflareAccess("SSH.example.com", AccessAuth.BrowserSignIn))))
    }
}
