package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.power.BackupCodec
import com.lulabs.consolu.core.power.BackupError
import com.lulabs.consolu.core.power.BackupKdfParams
import com.lulabs.consolu.core.power.PassphraseStrength
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

/** P-8 encrypted backup file: Argon2id + AES-256-GCM, header as AAD, strict bounds, one error for wrong/damaged. */
class BackupCodecTest {
    private val rnd = SecureRandom()
    private val small = BackupKdfParams(memoryKiB = 64, iterations = 1, parallelism = 1)
    private val pass = "correct horse battery".toCharArray()
    private val payload = """{"v":1,"kind":"consolu.backup","hosts":[{"id":"h1","name":"web"}],"note":"中文 ✓"}""".toByteArray(Charsets.UTF_8)
    private val magic = "consolu-backup\n".toByteArray(Charsets.US_ASCII)

    private fun enc(p: ByteArray = payload, pw: CharArray = pass, kdf: BackupKdfParams = small, now: Long = 1_763_000_000L) =
        BackupCodec.encryptWith(p, pw, now, "0.4.0", rnd, kdf)

    private fun code(block: () -> Unit): BackupError.Code {
        try {
            block()
        } catch (e: BackupError) {
            return e.code
        }
        fail("expected a BackupError")
        throw IllegalStateException()
    }

    /** A file with a hand-made header (values as given) and a random 48-byte "body". */
    private fun craft(header: Map<String, Any?>, body: ByteArray = ByteArray(48).also { rnd.nextBytes(it) }): ByteArray =
        craftRaw(Json.write(header).toByteArray(Charsets.UTF_8), body)

    private fun craftRaw(h: ByteArray, body: ByteArray = ByteArray(48), len: Int = h.size): ByteArray {
        val out = ByteArray(magic.size + 2 + h.size + body.size)
        System.arraycopy(magic, 0, out, 0, magic.size)
        out[magic.size] = (len ushr 8).toByte()
        out[magic.size + 1] = len.toByte()
        System.arraycopy(h, 0, out, magic.size + 2, h.size)
        System.arraycopy(body, 0, out, magic.size + 2 + h.size, body.size)
        return out
    }

    private fun header(vararg over: Pair<String, Any?>): Map<String, Any?> {
        val b64 = Base64.getEncoder()
        val m = linkedMapOf<String, Any?>(
            "v" to 1L, "kdf" to "argon2id", "m" to 64L, "t" to 1L, "p" to 1L, "salt" to b64.encodeToString(ByteArray(16)),
            "cipher" to "aes-256-gcm", "nonce" to b64.encodeToString(ByteArray(12)), "created" to 1L, "app" to "x",
        )
        for ((k, v) in over) if (v == null) m.remove(k) else m[k] = v
        return m
    }

    @Test fun roundTripAndHeader() {
        val file = enc()
        assertArrayEquals(payload, BackupCodec.decrypt(file, pass.copyOf()))
        val h = BackupCodec.peekHeader(file)
        assertEquals(1, h.version)
        assertEquals(1_763_000_000L, h.created)
        assertEquals("0.4.0", h.app)
        assertEquals(small, h.kdf)
        // Starts with the magic; the payload text never appears in the file (14-char marker: no chance match).
        for (i in magic.indices) assertEquals(magic[i], file[i])
        assertFalse(String(file, Charsets.ISO_8859_1).contains("consolu.backup"))
    }

    @Test fun freshSaltAndNonceEachTime() {
        val a = enc()
        val b = enc()
        assertFalse(a.contentEquals(b))
        val ha = String(a, Charsets.ISO_8859_1)
        val hb = String(b, Charsets.ISO_8859_1)
        val salt = Regex("\"salt\":\"([^\"]+)\"")
        val nonce = Regex("\"nonce\":\"([^\"]+)\"")
        assertTrue(salt.find(ha)!!.groupValues[1] != salt.find(hb)!!.groupValues[1])
        assertTrue(nonce.find(ha)!!.groupValues[1] != nonce.find(hb)!!.groupValues[1])
    }

    @Test fun emptyAndLargePayloads() {
        assertArrayEquals(ByteArray(0), BackupCodec.decrypt(enc(ByteArray(0)), pass))
        val big = ByteArray(3 * 1024 * 1024).also { rnd.nextBytes(it) }
        assertArrayEquals(big, BackupCodec.decrypt(enc(big), pass))
    }

    @Test fun defaultParamsRoundTripWithTiming() {
        val t0 = System.nanoTime()
        val file = BackupCodec.encrypt(payload, pass, 1L, "0.4.0", rnd)
        val t1 = System.nanoTime()
        val out = BackupCodec.decrypt(file, pass)
        val t2 = System.nanoTime()
        assertArrayEquals(payload, out)
        assertEquals(BackupKdfParams.DEFAULT, BackupCodec.peekHeader(file).kdf)
        assertEquals(BackupKdfParams(65_536, 3, 1), BackupKdfParams.DEFAULT)
        // A second decrypt (JIT warm) for a steadier number.
        val t3 = System.nanoTime()
        BackupCodec.decrypt(file, pass)
        val t4 = System.nanoTime()
        println(
            "METRIC argon2id m=65536KiB t=3 p=1: encrypt=${(t1 - t0) / 1_000_000}ms decrypt=${(t2 - t1) / 1_000_000}ms " +
                "decrypt_warm=${(t4 - t3) / 1_000_000}ms cpus=${Runtime.getRuntime().availableProcessors()} " +
                "arch=${System.getProperty("os.arch")} java=${System.getProperty("java.version")}"
        )
    }

    @Test fun wrongPassphrase() {
        val file = enc()
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(file, "correct horse batterz".toCharArray()) })
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(file, "".toCharArray()) })
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(file, "Correct horse battery".toCharArray()) })
    }

    @Test fun everySingleByteFlipFails() {
        val file = enc()
        val headerEnd = magic.size + 2 + (((file[magic.size].toInt() and 0xff) shl 8) or (file[magic.size + 1].toInt() and 0xff))
        val counts = HashMap<String, Int>()
        var successes = 0
        for (mask in intArrayOf(0x01, 0x80, 0xFF)) {
            for (i in file.indices) {
                val t = file.copyOf()
                t[i] = (t[i].toInt() xor mask).toByte()
                try {
                    BackupCodec.decrypt(t, pass)
                    successes++
                } catch (e: BackupError) {
                    val region = if (i < magic.size) "magic" else if (i < headerEnd) "header" else "body"
                    counts["$region:${e.code}"] = (counts["$region:${e.code}"] ?: 0) + 1
                    if (i < magic.size) assertEquals(BackupError.Code.BAD_MAGIC, e.code)
                    if (i >= headerEnd) assertEquals(BackupError.Code.WRONG_OR_DAMAGED, e.code)
                }
            }
        }
        println("METRIC tamper sweep: ${file.size} bytes x 3 masks = ${3 * file.size} flips, successes=$successes, by region/code=$counts")
        assertEquals(0, successes)
        // The header is authenticated: flipping a digit of "created" (still valid JSON) must fail as WRONG_OR_DAMAGED.
        val s = String(file, Charsets.ISO_8859_1)
        val at = s.indexOf("\"created\":") + "\"created\":".length
        val t = file.copyOf()
        t[at] = (if (t[at] == '1'.code.toByte()) '2' else '1').code.toByte()
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(t, pass) })
        val ap = s.indexOf("\"app\":\"") + "\"app\":\"".length
        val t2 = file.copyOf()
        t2[ap] = 'X'.code.toByte()
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(t2, pass) })
    }

    @Test fun everyTruncationFails() {
        val file = enc()
        var successes = 0
        for (n in 0 until file.size) {
            try {
                BackupCodec.decrypt(file.copyOf(n), pass)
                successes++
            } catch (e: BackupError) {
                if (n < magic.size) assertEquals(BackupError.Code.BAD_MAGIC, e.code)
            }
        }
        assertEquals(0, successes)
        // Extra bytes at the end also break the tag.
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(file + byteArrayOf(0), pass) })
    }

    @Test fun badMagic() {
        assertEquals(BackupError.Code.BAD_MAGIC, code { BackupCodec.decrypt(ByteArray(0), pass) })
        assertEquals(BackupError.Code.BAD_MAGIC, code { BackupCodec.decrypt("PK\u0003\u0004 zip file".toByteArray(), pass) })
        assertEquals(BackupError.Code.BAD_MAGIC, code { BackupCodec.peekHeader("consolu-backuX\n{}".toByteArray()) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.peekHeader(magic + byteArrayOf(0)) })
    }

    @Test fun paramsOutOfRangeAreRefusedBeforeTheKdf() {
        val cases = listOf(
            header("m" to 131_073L), header("m" to 262_144L), header("t" to 11L), header("p" to 5L), header("p" to 0L), header("t" to 0L),
            header("m" to 4L), header("m" to 15L, "p" to 2L), header("m" to (1L shl 40)), header("t" to -1L), header("m" to -64L),
        )
        for (h in cases) {
            val t0 = System.nanoTime()
            assertEquals(h.toString(), BackupError.Code.PARAMS_OUT_OF_RANGE, code { BackupCodec.decrypt(craft(h), pass) })
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("refused in ${ms}ms", ms < 1000)
            assertEquals(BackupError.Code.PARAMS_OUT_OF_RANGE, code { BackupCodec.peekHeader(craft(h)) })
        }
        // The maxima themselves are accepted by the header check (then fail on the random body).
        assertTrue(BackupKdfParams(131_072, 10, 4).inRange())
        assertFalse(BackupKdfParams(131_073, 10, 4).inRange())
        assertEquals(131_072, BackupCodec.peekHeader(craft(header("m" to 131_072L, "t" to 10L, "p" to 4L))).kdf.memoryKiB)
        // The writer refuses them too.
        try {
            enc(kdf = BackupKdfParams(64, 0, 1)); fail()
        } catch (e: IllegalArgumentException) { /* expected */ }
    }

    @Test fun secfix04_b3_notEnoughFreeHeapIsRefusedBeforeTheKdf() {
        // Free-heap numbers are injected: nothing near 128 MiB is allocated here.
        val file = enc() // m = 64 KiB (the small test params)
        val need = 64L * 1024 * 5 / 4 // 80 KiB with the 25 % headroom
        assertEquals(BackupError.Code.OUT_OF_MEMORY, code { BackupCodec.decrypt(file, pass) { need - 1 } })
        assertTrue(BackupCodec.decrypt(file, pass) { need }.contentEquals(payload))
        // A header at the new cap on a phone with 150 MiB free: 128 MiB × 1.25 = 160 MiB → refused, quickly, no Argon2.
        val atCap = craft(header("m" to 131_072L, "t" to 10L, "p" to 4L))
        val t0 = System.nanoTime()
        assertEquals(BackupError.Code.OUT_OF_MEMORY, code { BackupCodec.decrypt(atCap, pass) { 150L shl 20 } })
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("refused in ${ms}ms", ms < 1000)
        // The header check still comes first: an over-cap m is PARAMS_OUT_OF_RANGE whatever the free heap.
        assertEquals(BackupError.Code.PARAMS_OUT_OF_RANGE, code { BackupCodec.decrypt(craft(header("m" to 262_144L)), pass) { Long.MAX_VALUE } })
        // The arithmetic: default 64 MiB needs 80 MiB free.
        assertTrue(BackupCodec.memoryFits(65_536, 80L shl 20))
        assertFalse(BackupCodec.memoryFits(65_536, (80L shl 20) - 1))
        assertTrue(BackupCodec.memoryFits(131_072, 160L shl 20))
        assertTrue(BackupCodec.freeHeapBytes() > 0)
    }

    @Test fun newerVersion() {
        assertEquals(BackupError.Code.NEWER_VERSION, code { BackupCodec.peekHeader(craft(header("v" to 2L))) })
        assertEquals(BackupError.Code.NEWER_VERSION, code { BackupCodec.decrypt(craft(header("v" to 2L, "kdf" to "future")), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.peekHeader(craft(header("v" to 0L))) })
    }

    @Test fun badHeaders() {
        val b64 = Base64.getEncoder()
        val bad = listOf(
            header("kdf" to "scrypt"), header("cipher" to "aes-128-cbc"), header("salt" to b64.encodeToString(ByteArray(8))),
            header("salt" to b64.encodeToString(ByteArray(65))), header("nonce" to b64.encodeToString(ByteArray(16))),
            header("salt" to null), header("nonce" to null), header("v" to null), header("m" to "64"), header("salt" to "!!not base64!!"),
            header("created" to "yesterday"),
        )
        for (h in bad) assertEquals(h.toString(), BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craft(h), pass) })
        // Framing: length 0 / 1 / 4097 / longer than the file; not JSON; invalid UTF-8; a JSON array.
        val ok = Json.write(header()).toByteArray(Charsets.UTF_8)
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw(ok, len = 0), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw(ok, len = 1), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw(ok, len = 4097), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw(ok, ByteArray(0), len = ok.size + 1), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw("not json at all".toByteArray()), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw(byteArrayOf(0x7b, 0xC3.toByte(), 0x28, 0x7d)), pass) })
        assertEquals(BackupError.Code.BAD_HEADER, code { BackupCodec.decrypt(craftRaw("[1,2,3]".toByteArray()), pass) })
        // Body shorter than a GCM tag.
        assertEquals(BackupError.Code.WRONG_OR_DAMAGED, code { BackupCodec.decrypt(craft(header(), ByteArray(15)), pass) })
    }

    @Test fun sizeLimits() {
        // Read: over 16 MiB is refused before parsing.
        val huge = ByteArray(BackupCodec.MAX_FILE_BYTES + 1)
        System.arraycopy(magic, 0, huge, 0, magic.size)
        assertEquals(BackupError.Code.TOO_BIG, code { BackupCodec.decrypt(huge, pass) })
        assertEquals(BackupError.Code.TOO_BIG, code { BackupCodec.peekHeader(huge) })
        // Write: an incompressible payload over 16 MiB can't become a file.
        val noise = ByteArray(BackupCodec.MAX_FILE_BYTES + 1024).also { rnd.nextBytes(it) }
        assertEquals(BackupError.Code.TOO_BIG, code { enc(noise) })
        // Decompression bomb: a small file whose payload inflates past 64 MiB is refused while inflating.
        val zeros = ByteArray(BackupCodec.MAX_PAYLOAD_BYTES + 8192)
        val bomb = enc(zeros)
        assertTrue("bomb file ${bomb.size} B", bomb.size < 1024 * 1024)
        assertEquals(BackupError.Code.TOO_BIG, code { BackupCodec.decrypt(bomb, pass) })
    }

    @Test fun passphraseRules() {
        assertEquals(BackupError.Code.PASSPHRASE_TOO_SHORT, code { enc(pw = "elevenchars".toCharArray()) })
        enc(pw = "twelve chars".toCharArray())
        // Counted in code points: 11 emoji (22 UTF-16 units) is too short, 12 CJK characters is enough.
        assertEquals(BackupError.Code.PASSPHRASE_TOO_SHORT, code { enc(pw = "\uD83D\uDE00".repeat(11).toCharArray()) })
        val cjk = "備份密碼一二三四五六七八".toCharArray()
        assertArrayEquals(payload, BackupCodec.decrypt(enc(pw = cjk), cjk))
        assertEquals(12, BackupCodec.MIN_PASSPHRASE_CHARS)
    }

    @Test fun passphraseStrength() {
        assertEquals(PassphraseStrength.TOO_SHORT, BackupCodec.passphraseStrength("".toCharArray()))
        assertEquals(PassphraseStrength.TOO_SHORT, BackupCodec.passphraseStrength("Ab1!Ab1!Ab1".toCharArray()))
        assertEquals(PassphraseStrength.WEAK, BackupCodec.passphraseStrength("aaaaaaaaaaaaaaaaaaaa".toCharArray()))
        assertEquals(PassphraseStrength.WEAK, BackupCodec.passphraseStrength("aaaabbbbccccdddd".toCharArray()))
        // The hint is a rough entropy estimate: 12 distinct lowercase letters already count as FAIR (56 bits).
        assertEquals(PassphraseStrength.FAIR, BackupCodec.passphraseStrength("abcdefghijkl".toCharArray()))
        assertEquals(PassphraseStrength.FAIR, BackupCodec.passphraseStrength("Abcdefgh1234".toCharArray()))
        assertEquals(PassphraseStrength.STRONG, BackupCodec.passphraseStrength("correct horse battery staple 42".toCharArray()))
        for (s in PassphraseStrength.values()) assertTrue(s.en != s.zhTW)
    }

    @Test fun utf8WithoutStrings() {
        for (s in listOf("", "ascii", "é", "中文", "\uD83D\uDE00x", "a\u0000b")) {
            assertArrayEquals(s, s.toByteArray(Charsets.UTF_8), BackupCodec.utf8(s.toCharArray()))
        }
        // Unpaired surrogates become '?'.
        assertArrayEquals("?a?".toByteArray(), BackupCodec.utf8(charArrayOf('\uD83D', 'a', '\uDE00')))
    }

    @Test fun errorTexts() {
        for (c in BackupError.Code.values()) {
            assertTrue(c.name, c.en.isNotBlank() && c.zhTW.isNotBlank() && c.en != c.zhTW)
            assertEquals(c.zhTW, BackupError(c).message(true))
        }
        assertEquals(8, BackupError.Code.values().size)
    }
}
