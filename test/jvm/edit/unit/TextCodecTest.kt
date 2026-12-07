package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.Encoding
import com.lulabs.consolu.core.edit.Eol
import com.lulabs.consolu.core.edit.Refusal
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

fun b(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)
fun text(d: Decoded): Decoded.Text = d as? Decoded.Text ?: throw AssertionError("refused: ${(d as Decoded.Refused).reason} ${d.detail}")

class TextCodecTest {
    private fun rt(bytes: ByteArray) {
        val d = text(TextCodec.decode(bytes))
        assertFalse("text has CR", d.text.contains('\r'))
        assertArrayEquals("round trip", bytes, TextCodec.encode(d.text, d))
    }

    @Test fun decodeBasics() {
        val d = text(TextCodec.decode(b("a\r\nb\r\n")))
        assertEquals("a\nb\n", d.text); assertEquals(Eol.CRLF, d.meta.dominant); assertFalse(d.meta.mixed); assertTrue(d.meta.finalNewline)
        assertEquals(2, d.lineCount); assertEquals(Encoding.UTF8, d.meta.encoding)
        val e = text(TextCodec.decode(ByteArray(0)))
        assertEquals("", e.text); assertEquals(0, e.lineCount); assertFalse(e.meta.finalNewline); assertEquals(Eol.LF, e.meta.dominant)
        val m = text(TextCodec.decode(b("a\nb\r\nc\rd")))
        assertEquals("a\nb\nc\nd", m.text); assertTrue(m.meta.mixed); assertFalse(m.meta.finalNewline); assertEquals(4, m.lineCount)
        assertEquals(1, m.meta.lfCount); assertEquals(1, m.meta.crlfCount); assertEquals(1, m.meta.crCount)
        val cr = text(TextCodec.decode(b("x\ry\r")))
        assertEquals(Eol.CR, cr.meta.dominant); assertEquals("x\ny\n", cr.text)
        val lone = text(TextCodec.decode(b("abc\r")))
        assertEquals("abc\n", lone.text); assertTrue(lone.meta.finalNewline); assertEquals(Eol.CR, lone.meta.dominant)
        val bom = text(TextCodec.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b("k=v\n")))
        assertEquals(Encoding.UTF8_BOM, bom.meta.encoding); assertEquals("k=v\n", bom.text)
        // dominant tie → LF
        assertEquals(Eol.LF, text(TextCodec.decode(b("a\r\nb\n"))).meta.dominant)
        assertEquals(Eol.CRLF, text(TextCodec.decode(b("a\r\nb\r\nc\n"))).meta.dominant)
    }

    @Test fun refusals() {
        val bin = TextCodec.decode(b("abc") + byteArrayOf(0) + b("def"))
        assertEquals(Refusal.BINARY, (bin as Decoded.Refused).reason)
        // NUL after the first 8 KiB is text
        val late = ByteArray(9000) { 'a'.code.toByte() }.also { it[8500] = 0 }
        assertTrue(TextCodec.decode(late) is Decoded.Text)
        val nul8191 = ByteArray(9000) { 'a'.code.toByte() }.also { it[8191] = 0 }
        assertEquals(Refusal.BINARY, (TextCodec.decode(nul8191) as Decoded.Refused).reason)
        val bad = TextCodec.decode(b("ok ") + byteArrayOf(0xC3.toByte(), 0x28))
        assertEquals(Refusal.NOT_UTF8, (bad as Decoded.Refused).reason)
        assertTrue(bad.detail, bad.detail.contains("offset 3"))
        val latin1 = TextCodec.decode(byteArrayOf('c'.code.toByte(), 0xE9.toByte(), 'f'.code.toByte()))
        assertEquals(Refusal.NOT_UTF8, (latin1 as Decoded.Refused).reason)
        val surrogate = TextCodec.decode(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))
        assertEquals(Refusal.NOT_UTF8, (surrogate as Decoded.Refused).reason)
        val overlong = TextCodec.decode(byteArrayOf(0xC0.toByte(), 0xAF.toByte()))
        assertEquals(Refusal.NOT_UTF8, (overlong as Decoded.Refused).reason)
        val truncated = TextCodec.decode(b("a") + byteArrayOf(0xE4.toByte(), 0xB8.toByte()))
        assertEquals(Refusal.NOT_UTF8, (truncated as Decoded.Refused).reason)
        val big = TextCodec.decode(ByteArray(TextCodec.EDIT_LIMIT + 1) { 'x'.code.toByte() })
        assertEquals(Refusal.TOO_BIG, (big as Decoded.Refused).reason)
        assertTrue(TextCodec.decode(ByteArray(TextCodec.EDIT_LIMIT) { 'x'.code.toByte() }) is Decoded.Text)
        assertEquals(1 shl 20, TextCodec.EDIT_LIMIT)
    }

    @Test fun roundTripFixedCases() {
        val cases = listOf("", "\n", "\r", "\r\n", "\n\n\n", "\r\r\n\n", "a", "a\n", "a\r\n", "a\r", "a\nb", "a\r\nb", "a\rb\r",
            "中文\r\n設定\r\n", "emoji 😀\nx", "😀", "\uFEFFinner bom\n", "trail \r", "\r\n\r\n", "x\r\r\r\n",
            "tab\tsep\r\n", "a\n\r\n\rb", "no newline at all")
        for (c in cases) {
            rt(b(c))
            rt(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b(c))
        }
        Metrics.num("edit.codec.fixed_cases", cases.size * 2)
    }

    /** Property: random mixes of endings / content / BOM / final newline round-trip byte-identically. */
    @Test fun roundTripProperty() {
        val r = Random(20261112)
        val atoms = listOf("a", "server {", "  listen 80;", "中文", "設定值", "😀", "é", " ", "\t", "#", "=", "\\", "'", "\"", "\$x", "\uFEFF")
        val eols = listOf("\n", "\r\n", "\r")
        var n = 0
        repeat(3000) {
            val sb = StringBuilder()
            val lines = r.nextInt(12)
            val mixed = r.nextInt(3) == 0
            val e0 = eols[r.nextInt(3)]
            for (i in 0 until lines) {
                repeat(r.nextInt(5)) { sb.append(atoms[r.nextInt(atoms.size)]) }
                val last = i == lines - 1
                if (!last || r.nextBoolean()) sb.append(if (mixed) eols[r.nextInt(3)] else e0)
            }
            var bytes = b(sb.toString())
            if (r.nextInt(4) == 0) bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes
            rt(bytes); n++
        }
        Metrics.num("edit.codec.property_roundtrips", n)
    }

    private fun enc(orig: String, edited: String): String {
        val d = text(TextCodec.decode(b(orig)))
        return String(TextCodec.encode(edited, d), Charsets.UTF_8)
    }

    @Test fun editsKeepEndings() {
        // CRLF file: a changed line + a new line take CRLF
        assertEquals("a\r\nB\r\nnew\r\nc\r\n", enc("a\r\nb\r\nc\r\n", "a\nB\nnew\nc\n"))
        // mixed file: unchanged lines keep their own ending; a replaced line keeps the old line's ending; new = dominant (LF)
        assertEquals("one\ntwo\r\nTHREE\rfour\nadded\n", enc("one\ntwo\r\nthree\rfour\n", "one\ntwo\nTHREE\nfour\nadded\n"))
        // no final newline kept when the text has none; appending a line gives the old last line the dominant ending
        assertEquals("a\r\nb", enc("a\r\nb", "a\nb"))
        assertEquals("a\r\nb\r\nc", enc("a\r\nb", "a\nb\nc"))
        // text decides the final newline (shown in the diff)
        assertEquals("a\r\nb\r\n", enc("a\r\nb", "a\nb\n"))
        assertEquals("a\r\nb", enc("a\r\nb\r\n", "a\nb"))
        // lone trailing CR kept for an unchanged last line
        assertEquals("x\ny\r", enc("x\ny\r", "x\ny\n"))
        assertEquals("X\ny\r", enc("x\ny\r", "X\ny\n"))
        // empty file → typed text takes LF
        assertEquals("k=v\n", enc("", "k=v\n"))
        // CR in the edited text (paste) is normalised
        assertEquals("a\r\nb\r\nc\r\n", enc("a\r\nb\r\n", "a\r\nb\rc\n"))
        // deletion
        assertEquals("a\r\nc\r\n", enc("a\r\nb\r\nc\r\n", "a\nc\n"))
        // BOM kept on edit
        val bomD = text(TextCodec.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b("a\r\n")))
        val out = TextCodec.encode("a\nb\n", bomD)
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b("a\r\nb\r\n"), out)
        // moved block: identical lines elsewhere keep endings
        assertEquals("x\r\ny\nz\r\n", enc("z\r\nx\r\ny\n", "x\ny\nz\n"))
    }

    /** Property: random edits never lose an unchanged line's ending and always produce valid UTF-8 the decoder takes back. */
    @Test fun editProperty() {
        val r = Random(7)
        var checked = 0
        repeat(1500) {
            val eols = listOf("\n", "\r\n", "\r")
            val lines = (0 until 1 + r.nextInt(15)).map { "L$it-" + "x".repeat(r.nextInt(4)) }
            val endings = lines.map { eols[r.nextInt(3)] }
            val orig = lines.indices.joinToString("") { lines[it] + endings[it] }
            val d = text(TextCodec.decode(b(orig)))
            // edit: change some lines, insert some
            val newLines = ArrayList<String>()
            val keptIdx = ArrayList<Int>()
            for (i in lines.indices) {
                when (r.nextInt(6)) {
                    0 -> newLines.add(lines[i] + "!")                 // changed
                    1 -> {}                                           // deleted
                    2 -> { newLines.add("ins"); newLines.add(lines[i]); keptIdx.add(i) }
                    else -> { newLines.add(lines[i]); keptIdx.add(i) }
                }
            }
            val edited = newLines.joinToString("\n") + "\n"
            val out = String(TextCodec.encode(edited, d), Charsets.UTF_8)
            // every kept line appears followed by its original ending (unique line names make this checkable)
            for (i in keptIdx) {
                val at = out.indexOf(lines[i] + endings[i])
                if (at < 0 || (at > 0 && out[at - 1] != '\n' && out[at - 1] != '\r')) fail("line $i lost its ending: orig=${orig.replace("\r", "\\r").replace("\n", "\\n")} out=${out.replace("\r", "\\r").replace("\n", "\\n")}")
            }
            assertEquals(edited, text(TextCodec.decode(b(out))).text)
            checked++
        }
        Metrics.num("edit.codec.edit_property_cases", checked)
    }

    @Test fun sha256Hex() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", TextCodec.sha256(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", TextCodec.sha256(b("abc")))
    }

    @Test fun bigFileTiming() {
        val sb = StringBuilder()
        var i = 0
        while (sb.length < 1_000_000) { sb.append("    location /api/").append(i).append(" { proxy_pass http://127.0.0.1:").append(8000 + i % 100).append("; }\r\n"); i++ }
        val bytes = b(sb.toString())
        val t0 = System.nanoTime()
        val d = text(TextCodec.decode(bytes))
        val t1 = System.nanoTime()
        val out = TextCodec.encode(d.text, d)
        val t2 = System.nanoTime()
        assertArrayEquals(bytes, out)
        val edited = d.text.replaceFirst("/api/5 ", "/api/five ")
        val t3 = System.nanoTime()
        val out2 = TextCodec.encode(edited, d)
        val t4 = System.nanoTime()
        assertEquals(bytes.size + 3, out2.size)
        Metrics.num("edit.codec.1mb_decode_ms", (t1 - t0) / 1_000_000)
        Metrics.num("edit.codec.1mb_encode_unchanged_ms", (t2 - t1) / 1_000_000)
        Metrics.num("edit.codec.1mb_encode_one_edit_ms", (t4 - t3) / 1_000_000)
        Metrics.num("edit.codec.1mb_lines", d.lineCount)
    }

    // secfix03 (sec-0.3 NIT-5): a lone UTF-16 surrogate is refused, never silently written as '?'.
    @Test fun loneSurrogateRefusedNotReplaced() {
        val d = text(TextCodec.decode(b("ok\r\nline two\r\n")))
        assertEquals(null, TextCodec.unpairedSurrogate("plain 中文 \uD83D\uDE00 emoji\nline\n"))
        assertEquals(Pair(2, 3), TextCodec.unpairedSurrogate("ok\nab\uD83Dx\n"))      // high without low
        assertEquals(Pair(1, 2), TextCodec.unpairedSurrogate("a\uDE00"))              // low alone
        assertEquals(Pair(1, 2), TextCodec.unpairedSurrogate("a\uD83D"))              // high at the very end
        assertEquals(Pair(1, 4), TextCodec.unpairedSurrogate("\uD83D\uDE00a\uDE00\uD83D")) // a pair counts 2 columns
        var refused = 0
        for (bad in listOf("ok\nab\uD83Dx\n", "a\uDE00\n", "x\uD83D")) {
            try { TextCodec.encode(bad, d); fail("encoded a lone surrogate: ${bad.length}") } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("surrogate")); refused++
            }
        }
        // a real emoji (a surrogate pair) still encodes byte-exact, endings kept
        assertArrayEquals(b("ok\r\n\uD83D\uDE00 two\r\n"), TextCodec.encode("ok\n\uD83D\uDE00 two\n", d))
        Metrics.num("edit.codec.lone_surrogate_refused", refused)
    }
}
