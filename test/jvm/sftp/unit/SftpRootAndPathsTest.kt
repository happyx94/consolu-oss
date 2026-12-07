package com.lulabs.consolu.sftptest

import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.sftp.SftpRoot
import com.lulabs.consolu.core.ssh.RawChannelRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** SftpRoot's command line + error mapping, and the path codec. No sudo is ever granted here (the IT does root). */
class SftpRootAndPathsTest {
    private fun rootErr(cmd: String): FsException {
        try { SftpRoot.start(ProcessRawChannel(listOf("sh", "-c", cmd))).close(); fail("expected ROOT_UNAVAILABLE") } catch (e: FsException) {
            assertEquals(e.message, FsError.ROOT_UNAVAILABLE, e.error); return e
        }
        throw IllegalStateException()
    }

    @Test fun commandShape() {
        val c = SftpRoot.command()
        assertTrue(c, c.startsWith("sh -c '") && c.endsWith("'"))
        for (p in SftpRoot.SERVER_PATHS) assertTrue(p, c.contains(p))
        assertTrue(c.contains("sudo -n true")); assertTrue(c.contains("exec sudo -n \"\$p\""))
        val r = SftpRoot.request()
        assertTrue(r is RawChannelRequest.Exec); assertEquals(c, r.command)
        try { SftpRoot.command(listOf("/x; rm -rf /")); fail() } catch (_: IllegalArgumentException) { }
        Metrics.num("unit.root_command_len", c.length)
    }

    @Test fun commandRunsUnderPosixShellWithNoServer() {
        // The real command with a path that doesn't exist: exit 97 (sudo refused) or 98 (no server), never a prompt.
        val sudoOk = try { sh("sudo -n true 2>/dev/null; echo \$?").trim() == "0" } catch (_: Exception) { false }
        val e = rootErr(SftpRoot.command(listOf("/nonexistent/sftp-server"))) // run as sshd would: $SHELL -c "<command>"
        if (sudoOk) assertTrue(e.message!!, e.message!!.contains("No sftp-server"))
        else assertTrue(e.message!!, e.message!!.contains("passwordless sudo"))
        Metrics.num("unit.root_probe_box_sudo_n", if (sudoOk) "yes" else "no")
    }

    @Test fun rootErrorMapping() {
        assertTrue(rootErr("echo '${SftpRoot.MARK_SUDO}' >&2; exit 97").message!!.contains("passwordless sudo"))
        // sudo's own line comes first on stderr and is passed through
        val m = rootErr("echo 'sudo: a password is required' >&2; echo '${SftpRoot.MARK_SUDO}' >&2; exit 97").message!!
        assertTrue(m, m.contains("passwordless sudo") && m.contains("(server said: sudo: a password is required)"))
        assertTrue(rootErr("echo '${SftpRoot.MARK_NO_SERVER}' >&2; exit 98").message!!.contains("No sftp-server"))
        assertTrue(rootErr("echo 'sudo: a terminal is required' >&2; exit 1").message!!.contains("exit 1"))
    }

    @Test fun rootFlagAndHome() {
        // An unprivileged sftp-server through the root entry point: isRoot is set, home() uses expand-path "~".
        val c = SftpRoot.start(ProcessRawChannel(listOf(SFTP_SERVER)))
        try {
            assertTrue(c.isRoot)
            assertEquals(System.getProperty("user.home"), c.home()) // root mode: expand-path "~" = the server user's own home (/root when run as root), not the start directory
        } finally { c.close() }
        val n = SftpClient.start(ProcessRawChannel(listOf(SFTP_SERVER)))
        try { assertFalse(n.isRoot); assertEquals(java.io.File(".").canonicalPath, n.home()) } finally { n.close() }
    }

    @Test fun shellQuote() {
        for (s in listOf("plain", "it's", "a'b'c", "\$HOME", "`id`", "two words", "'", "",
            "a\\b", "trail\\", "\\", "\\\\", "\\'", "'\\", "C:\\path\\x'y", "\\n\\t",
            "a!b", "!", "!!", "!\$", "x!'\\y", "trail!")) {
            assertEquals(s, sh("printf %s ${SftpPaths.shellQuote(s)}"))
        }
        // 0.4 net04 (fish-safe): exact forms — plain text unchanged inside one pair of quotes; \ and ' leave the quotes.
        assertEquals("'plain'", SftpPaths.shellQuote("plain"))
        assertEquals("'a'\\\\'b'", SftpPaths.shellQuote("a\\b"))            // 'a'\\'b'
        assertEquals("'trail'\\\\''", SftpPaths.shellQuote("trail\\"))     // 'trail'\\''
        assertEquals("'it'\\''s'", SftpPaths.shellQuote("it's"))           // 'it'\''s'
        // review sec-0.4 Q-1 (= Validators.quote): ! leaves the quotes too (csh/tcsh history expansion inside '…').
        assertEquals("'a'\\!'b'", SftpPaths.shellQuote("a!b"))              // 'a'\!'b'
        assertEquals("''\\!''", SftpPaths.shellQuote("!"))                  // ''\!''
        // The same mapping as core/edit Validators.quote (' → '\'' , \ → '\\' , ! → '\!'), written out: one mixed case.
        assertEquals("'x'\\!''\\'''\\\\'y'", SftpPaths.shellQuote("x!'\\y")) // 'x'\!''\'''\\'y'
        // No backslash or ! is left inside any '…' run (what fish / csh would read specially): walk the quoting state.
        for (s in listOf("a\\b", "x'y\\z", "\\'\\'", "trail\\", "a!b", "!x!'\\!")) {
            val q = SftpPaths.shellQuote(s)
            var inQ = false
            var i = 0
            while (i < q.length) {
                val ch = q[i]
                when {
                    inQ && ch == '\'' -> inQ = false
                    inQ -> assertTrue("backslash or ! inside quotes: $q", ch != '\\' && ch != '!')
                    ch == '\'' -> inQ = true
                    ch == '\\' -> i++ // outside quotes: escapes the next char
                }
                i++
            }
            assertFalse(q, inQ)
        }
    }

    @Test fun pathCodec() {
        val cases = listOf("plain", "中文.conf", "emoji 🚀", "\u00e9t\u00e9")
        for (s in cases) { assertEquals(s, SftpPaths.decode(SftpPaths.encode(s))); assertEquals(s, String(SftpPaths.encode(s), Charsets.UTF_8)) }
        // every single byte round-trips
        for (b in 0..255) {
            val arr = byteArrayOf('x'.code.toByte(), b.toByte(), 'y'.code.toByte())
            assertTrue("byte $b", SftpPaths.encode(SftpPaths.decode(arr)).contentEquals(arr))
        }
        // overlong, surrogate and truncated sequences are escaped byte by byte
        for (bad in listOf(byteArrayOf(0xC0.toByte(), 0xAF.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xE4.toByte(), 0xB8.toByte()), byteArrayOf(0xF5.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte()))) {
            val d = SftpPaths.decode(bad)
            assertTrue(SftpPaths.hasEscapes(d)); assertTrue(SftpPaths.encode(d).contentEquals(bad))
            assertFalse(SftpPaths.display(d).any { it in '\uDC80'..'\uDCFF' })
        }
        assertEquals("/a", SftpPaths.parent("/a/b")); assertEquals("/", SftpPaths.parent("/a")); assertEquals("/", SftpPaths.parent("/"))
        assertEquals("b", SftpPaths.name("/a/b/")); assertEquals("/x", SftpPaths.join("/", "x")); assertEquals("/a/x", SftpPaths.join("/a", "x"))
        assertEquals("nginx (1).conf", SftpPaths.keepBothName("nginx.conf", 1))
        assertEquals(".env (2)", SftpPaths.keepBothName(".env", 2))
        assertEquals("archive.tar (1).gz", SftpPaths.keepBothName("archive.tar.gz", 1))
        assertEquals("Makefile (1)", SftpPaths.keepBothName("Makefile", 1))
        assertEquals("conf.d (1)", SftpPaths.keepBothName("conf.d", 1, isDir = true))
        assertEquals("trailing. (1)", SftpPaths.keepBothName("trailing.", 1))
    }

    /** NIT-2-03 (fix10-core): temp / aside names fit 255 bytes on code-point boundaries; short names are unchanged. */
    @Test fun tempNameFitsNameMax() {
        assertEquals(".nginx.conf.consolu-ab12cd34.tmp", SftpPaths.tempName("nginx.conf", "ab12cd34"))
        val tag = "t12abcdefghi" // Transfers' 12-char tag: the longest suffix
        for (name in listOf("n".repeat(255), "設".repeat(85), "🚀".repeat(63), "a" + "🚀".repeat(62), "x".repeat(200) + "\uDCFF\uDCFE" + "y".repeat(53))) {
            val t = SftpPaths.tempName(name, tag)
            val bytes = SftpPaths.encode(t).size
            assertTrue("$bytes bytes", bytes <= 255)
            assertTrue(t.startsWith(".") && t.endsWith(".consolu-$tag.tmp"))
            val part = t.substring(1, t.length - ".consolu-$tag.tmp".length)
            assertTrue(name.startsWith(part)); assertTrue(SftpPaths.encode(part).size > 220)
            assertFalse("split surrogate pair", part.isNotEmpty() && Character.isHighSurrogate(part.last()))
            assertEquals(t, SftpPaths.tempName(name, tag)) // deterministic: a retry finds its own leftover
        }
        val n233 = "m".repeat(233) // 1 + 233 + 9 + 8 + 4 = 255: still whole
        assertEquals(".$n233.consolu-ab12cd34.tmp", SftpPaths.tempName(n233, "ab12cd34"))
        assertEquals(255, SftpPaths.encode(SftpPaths.tempName("m".repeat(234), "ab12cd34")).size)
    }
}
