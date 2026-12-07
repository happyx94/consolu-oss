package com.lulabs.consolu.core.power

import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.JsonObj
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Encrypted backup file codec (0.4 lane data04, POWER_CONTRACT P-8). Pure JVM: BouncyCastle Argon2id + javax.crypto
 * AES-256-GCM; no android.*. The caller (data/BackupIo + the UI) never writes the plaintext anywhere: payload bytes in,
 * file bytes out (the UI saves them through the system picker), and the reverse.
 *
 * File layout (all of it authenticated):
 *   MAGIC ("consolu-backup\n", 15 bytes) | header length (2 bytes, big-endian, 1..4096) | header JSON (UTF-8) | ciphertext+tag
 * Header JSON: {"v":1,"kdf":"argon2id","m":65536,"t":3,"p":1,"salt":"<b64, 16 B>","cipher":"aes-256-gcm",
 *               "nonce":"<b64, 12 B>","created":<epoch s>,"app":"<versionName>"}
 * Key = Argon2id(passphrase UTF-8, salt, m KiB, t passes, p lanes) → 32 bytes. Ciphertext = AES-256-GCM(key, nonce,
 * AAD = MAGIC + length + header bytes, tag 128 bits) of gzip(payload JSON).
 *
 * Reading is bounded before any work: file ≤ 16 MiB; header ≤ 4 KiB, strict UTF-8 + strict JSON; m ≤ 131,072 KiB
 * (secfix04 B-3, revised P-8; and m·1024·1.25 must fit in the free heap right now, else OUT_OF_MEMORY before Argon2 runs),
 * t ≤ 10, p ≤ 4 (checked BEFORE the KDF runs, so a hostile header can't make the phone spend minutes or 4 GB);
 * gunzip ≤ 64 MiB. A wrong passphrase, a flipped byte in the body or header (the header is AAD) and a truncated file
 * all give WRONG_OR_DAMAGED — one message, no oracle. Call off the main thread: the KDF takes ~64 MiB and ~0.5–2 s.
 *
 * Zeroing: the passphrase's UTF-8 copy, the derived key, the gzip buffers and the decrypted gzip bytes are filled with 0
 * when done. Not zeroable from here: the caller's CharArray (the caller zeroes it), the AES key copy inside
 * SecretKeySpec / the Cipher, Argon2's internal memory blocks, and the Deflater/Inflater's native window.
 */

/** Argon2id cost. [DEFAULT] = P-8; the reader refuses anything above the MAX_* limits. */
data class BackupKdfParams(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    companion object {
        val DEFAULT = BackupKdfParams(memoryKiB = 65_536, iterations = 3, parallelism = 1)
        /** secfix04 B-3 (revised P-8): 128 MiB — twice the default, and within what a phone app's heap can spare. */
        const val MAX_MEMORY_KIB = 131_072
        const val MAX_ITERATIONS = 10
        const val MAX_PARALLELISM = 4
    }

    /** Within the reader's limits and Argon2's own minimums (m ≥ 8·p). */
    fun inRange(): Boolean = parallelism in 1..MAX_PARALLELISM && iterations in 1..MAX_ITERATIONS &&
        memoryKiB >= 8 * parallelism && memoryKiB <= MAX_MEMORY_KIB
}

/** What [BackupCodec.peekHeader] reads without the passphrase. */
data class BackupHeader(
    val version: Int,
    /** Epoch seconds (exporting phone's clock). */
    val created: Long,
    /** Exporting app's versionName. */
    val app: String,
    val kdf: BackupKdfParams,
)

class BackupError(val code: Code) : Exception(code.name) {
    enum class Code(val en: String, val zhTW: String) {
        BAD_MAGIC("This isn't a Consolu backup file", "這不是 Consolu 備份檔"),
        TOO_BIG("The backup file is too big", "備份檔太大"),
        BAD_HEADER("The backup file is damaged", "備份檔已損壞"),
        PARAMS_OUT_OF_RANGE("This backup asks for more memory or time than Consolu allows", "這個備份需要的記憶體或時間超過 Consolu 的上限"),
        WRONG_OR_DAMAGED("Wrong passphrase, or the file is damaged", "密碼錯誤，或檔案已損壞"),
        NEWER_VERSION("This backup was made by a newer Consolu; update the app", "這個備份來自較新版的 Consolu，請更新 App"),
        PASSPHRASE_TOO_SHORT("Use at least 12 characters", "請至少使用 12 個字元"),
        OUT_OF_MEMORY("Not enough memory to open the backup; close other apps and try again", "記憶體不足，請關閉其他 App 後再試一次"),
    }

    fun message(zhTW: Boolean = false) = if (zhTW) code.zhTW else code.en
}

/** Rough passphrase strength for the export sheet's hint (not a guarantee). */
enum class PassphraseStrength(val en: String, val zhTW: String) {
    TOO_SHORT("Too short (12 characters minimum)", "太短（至少 12 個字元）"),
    WEAK("Weak", "弱"),
    FAIR("Fair", "普通"),
    STRONG("Strong", "強"),
}

object BackupCodec {
    const val VERSION = 1
    const val MIN_PASSPHRASE_CHARS = 12
    const val MAX_FILE_BYTES = 16 * 1024 * 1024
    const val MAX_HEADER_BYTES = 4096
    const val MAX_PAYLOAD_BYTES = 64 * 1024 * 1024
    const val SALT_BYTES = 16
    const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val TAG_BITS = 128
    private val MAGIC = "consolu-backup\n".toByteArray(Charsets.US_ASCII)

    /** Suggested file name: consolu-backup-YYYYMMDD-HHMM.consolu (the UI formats the local time). */
    const val FILE_EXTENSION = ".consolu"

    fun encrypt(payloadJson: ByteArray, passphrase: CharArray, nowSec: Long, appVersion: String, rnd: SecureRandom): ByteArray =
        encryptWith(payloadJson, passphrase, nowSec, appVersion, rnd, BackupKdfParams.DEFAULT)

    /** [encrypt] with explicit KDF cost (tests use small params; the app always uses DEFAULT). */
    internal fun encryptWith(
        payloadJson: ByteArray, passphrase: CharArray, nowSec: Long, appVersion: String, rnd: SecureRandom, kdf: BackupKdfParams,
    ): ByteArray {
        if (codePoints(passphrase) < MIN_PASSPHRASE_CHARS) throw BackupError(BackupError.Code.PASSPHRASE_TOO_SHORT)
        require(kdf.inRange()) { "KDF params out of range" }
        val salt = ByteArray(SALT_BYTES).also { rnd.nextBytes(it) }
        val nonce = ByteArray(NONCE_BYTES).also { rnd.nextBytes(it) }
        val b64 = Base64.getEncoder()
        val header = Json.write(linkedMapOf<String, Any?>(
            "v" to VERSION.toLong(), "kdf" to "argon2id", "m" to kdf.memoryKiB.toLong(), "t" to kdf.iterations.toLong(),
            "p" to kdf.parallelism.toLong(), "salt" to b64.encodeToString(salt), "cipher" to "aes-256-gcm",
            "nonce" to b64.encodeToString(nonce), "created" to nowSec, "app" to appVersion.take(64),
        )).toByteArray(Charsets.UTF_8)
        check(header.size <= MAX_HEADER_BYTES)
        val prefix = ByteArray(MAGIC.size + 2 + header.size)
        System.arraycopy(MAGIC, 0, prefix, 0, MAGIC.size)
        prefix[MAGIC.size] = (header.size ushr 8).toByte()
        prefix[MAGIC.size + 1] = header.size.toByte()
        System.arraycopy(header, 0, prefix, MAGIC.size + 2, header.size)

        val gz = gzip(payloadJson)
        val key = deriveKey(passphrase, salt, kdf)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            c.updateAAD(prefix)
            val body = c.doFinal(gz)
            val out = ByteArray(prefix.size + body.size)
            System.arraycopy(prefix, 0, out, 0, prefix.size)
            System.arraycopy(body, 0, out, prefix.size, body.size)
            if (out.size > MAX_FILE_BYTES) throw BackupError(BackupError.Code.TOO_BIG)
            return out
        } finally {
            key.fill(0)
            gz.fill(0)
        }
    }

    /** The payload JSON bytes (UTF-8). The caller zeroes them (`fill(0)`) when done; it holds secrets. */
    fun decrypt(file: ByteArray, passphrase: CharArray): ByteArray = decrypt(file, passphrase) { freeHeapBytes() }

    /**
     * [decrypt] with the free-heap reading injectable (tests). secfix04 B-3: Argon2 needs m KiB in one go; when that
     * (+ 25 % headroom) isn't free right now, say OUT_OF_MEMORY before allocating instead of risking the whole app.
     */
    internal fun decrypt(file: ByteArray, passphrase: CharArray, freeBytes: () -> Long): ByteArray {
        val h = readHeader(file)
        if (!memoryFits(h.header.kdf.memoryKiB, freeBytes())) throw BackupError(BackupError.Code.OUT_OF_MEMORY)
        val key = try {
            deriveKey(passphrase, h.salt, h.header.kdf)
        } catch (e: OutOfMemoryError) {
            throw BackupError(BackupError.Code.OUT_OF_MEMORY)
        }
        val gz: ByteArray = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, h.nonce))
            c.updateAAD(file, 0, h.bodyOffset)
            c.doFinal(file, h.bodyOffset, file.size - h.bodyOffset)
        } catch (e: AEADBadTagException) {
            throw BackupError(BackupError.Code.WRONG_OR_DAMAGED)
        } catch (e: GeneralSecurityException) {
            throw BackupError(BackupError.Code.WRONG_OR_DAMAGED)
        } finally {
            key.fill(0)
        }
        try {
            return gunzip(gz)
        } finally {
            gz.fill(0)
        }
    }

    /** Version, created, app and KDF cost, without the passphrase (the import sheet shows "Made on … with Consolu x"). */
    fun peekHeader(file: ByteArray): BackupHeader = readHeader(file).header

    /** secfix04 B-3: heap this process could still allocate: maxMemory − (totalMemory − freeMemory). */
    fun freeHeapBytes(): Long {
        val r = Runtime.getRuntime()
        return r.maxMemory() - (r.totalMemory() - r.freeMemory())
    }

    /** secfix04 B-3: Argon2's m KiB block memory + 25 % headroom fits in [freeBytes]. */
    fun memoryFits(memoryKiB: Int, freeBytes: Long): Boolean = memoryKiB.toLong() * 1024L * 5L / 4L <= freeBytes

    /** Rough strength for the hint under the passphrase field. */
    fun passphraseStrength(passphrase: CharArray): PassphraseStrength {
        val n = codePoints(passphrase)
        if (n < MIN_PASSPHRASE_CHARS) return PassphraseStrength.TOO_SHORT
        var lower = false; var upper = false; var digit = false; var symbol = false; var other = false
        var effective = 0
        var prev = '\u0000'
        for (c in passphrase) {
            if (Character.isLowSurrogate(c)) continue
            when {
                c in 'a'..'z' -> lower = true
                c in 'A'..'Z' -> upper = true
                c in '0'..'9' -> digit = true
                c.code in 0x20..0x7e -> symbol = true
                else -> other = true
            }
            if (c != prev) effective++
            prev = c
        }
        val pool = (if (lower) 26 else 0) + (if (upper) 26 else 0) + (if (digit) 10 else 0) + (if (symbol) 33 else 0) + (if (other) 100 else 0)
        val bits = effective * (Math.log(pool.coerceAtLeast(2).toDouble()) / Math.log(2.0))
        return when {
            bits < 50 -> PassphraseStrength.WEAK
            bits < 80 -> PassphraseStrength.FAIR
            else -> PassphraseStrength.STRONG
        }
    }

    // ---- internals ----

    private class Parsed(val header: BackupHeader, val salt: ByteArray, val nonce: ByteArray, val bodyOffset: Int)

    private fun readHeader(file: ByteArray): Parsed {
        if (file.size > MAX_FILE_BYTES) throw BackupError(BackupError.Code.TOO_BIG)
        if (file.size < MAGIC.size) throw BackupError(BackupError.Code.BAD_MAGIC)
        for (i in MAGIC.indices) if (file[i] != MAGIC[i]) throw BackupError(BackupError.Code.BAD_MAGIC)
        if (file.size < MAGIC.size + 2) throw BackupError(BackupError.Code.BAD_HEADER)
        val len = ((file[MAGIC.size].toInt() and 0xff) shl 8) or (file[MAGIC.size + 1].toInt() and 0xff)
        if (len < 2 || len > MAX_HEADER_BYTES) throw BackupError(BackupError.Code.BAD_HEADER)
        val start = MAGIC.size + 2
        if (file.size < start + len) throw BackupError(BackupError.Code.BAD_HEADER)
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file, start, len)).toString()
        } catch (e: CharacterCodingException) {
            throw BackupError(BackupError.Code.BAD_HEADER)
        }
        val o = try {
            JsonObj(Json.parseObject(text))
        } catch (e: Exception) {
            throw BackupError(BackupError.Code.BAD_HEADER)
        }
        try {
            val v = o.int("v")
            if (v > VERSION) throw BackupError(BackupError.Code.NEWER_VERSION)
            if (v < 1) throw BackupError(BackupError.Code.BAD_HEADER)
            if (o.str("kdf") != "argon2id" || o.str("cipher") != "aes-256-gcm") throw BackupError(BackupError.Code.BAD_HEADER)
            val m = o.long("m")
            val t = o.long("t")
            val p = o.long("p")
            val big = Int.MAX_VALUE.toLong()
            if (m !in 0..big || t !in 0..big || p !in 0..big) throw BackupError(BackupError.Code.PARAMS_OUT_OF_RANGE)
            val kdf = BackupKdfParams(m.toInt(), t.toInt(), p.toInt())
            if (!kdf.inRange()) throw BackupError(BackupError.Code.PARAMS_OUT_OF_RANGE)
            val salt = b64(o.str("salt"))
            val nonce = b64(o.str("nonce"))
            if (salt.size !in 16..64 || nonce.size != NONCE_BYTES) throw BackupError(BackupError.Code.BAD_HEADER)
            val body = start + len
            if (file.size - body < TAG_BITS / 8) throw BackupError(BackupError.Code.WRONG_OR_DAMAGED)
            val header = BackupHeader(v, o.long("created"), o.str("app", "?").take(64), kdf)
            return Parsed(header, salt, nonce, body)
        } catch (e: BackupError) {
            throw e
        } catch (e: Exception) {
            throw BackupError(BackupError.Code.BAD_HEADER)
        }
    }

    private fun b64(s: String): ByteArray = try {
        Base64.getDecoder().decode(s)
    } catch (e: IllegalArgumentException) {
        throw BackupError(BackupError.Code.BAD_HEADER)
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, kdf: BackupKdfParams): ByteArray {
        val pw = utf8(passphrase)
        try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(kdf.memoryKiB)
                .withIterations(kdf.iterations)
                .withParallelism(kdf.parallelism)
                .withSalt(salt)
                .build()
            val gen = Argon2BytesGenerator()
            gen.init(params)
            val key = ByteArray(KEY_BYTES)
            gen.generateBytes(pw, key)
            return key
        } finally {
            pw.fill(0)
        }
    }

    /** UTF-8 of a CharArray without making a String (unpaired surrogates → '?'). */
    internal fun utf8(c: CharArray): ByteArray {
        val buf = SecretBuffer(c.size * 3 + 4)
        try {
            var i = 0
            while (i < c.size) {
                val ch = c[i]
                val cp: Int
                if (Character.isHighSurrogate(ch) && i + 1 < c.size && Character.isLowSurrogate(c[i + 1])) {
                    cp = Character.toCodePoint(ch, c[i + 1]); i += 2
                } else if (Character.isSurrogate(ch)) {
                    cp = '?'.code; i++
                } else {
                    cp = ch.code; i++
                }
                when {
                    cp < 0x80 -> buf.write(cp)
                    cp < 0x800 -> { buf.write(0xC0 or (cp shr 6)); buf.write(0x80 or (cp and 0x3F)) }
                    cp < 0x10000 -> { buf.write(0xE0 or (cp shr 12)); buf.write(0x80 or ((cp shr 6) and 0x3F)); buf.write(0x80 or (cp and 0x3F)) }
                    else -> {
                        buf.write(0xF0 or (cp shr 18)); buf.write(0x80 or ((cp shr 12) and 0x3F))
                        buf.write(0x80 or ((cp shr 6) and 0x3F)); buf.write(0x80 or (cp and 0x3F))
                    }
                }
            }
            return buf.toByteArray()
        } finally {
            buf.wipe()
        }
    }

    private fun codePoints(c: CharArray): Int {
        var n = 0
        for (i in c.indices) if (!(Character.isLowSurrogate(c[i]) && i > 0 && Character.isHighSurrogate(c[i - 1]))) n++
        return n
    }

    private fun gzip(data: ByteArray): ByteArray {
        val buf = SecretBuffer(data.size / 3 + 64)
        try {
            GZIPOutputStream(buf).use { it.write(data) }
            return buf.toByteArray()
        } finally {
            buf.wipe()
        }
    }

    private fun gunzip(gz: ByteArray): ByteArray {
        val buf = SecretBuffer(gz.size * 4 + 64)
        val chunk = ByteArray(8192)
        try {
            GZIPInputStream(ByteArrayInputStream(gz)).use { inp ->
                while (true) {
                    val n = inp.read(chunk)
                    if (n < 0) break
                    if (buf.size + n > MAX_PAYLOAD_BYTES) throw BackupError(BackupError.Code.TOO_BIG)
                    buf.write(chunk, 0, n)
                }
            }
            return buf.toByteArray()
        } catch (e: ZipException) {
            throw BackupError(BackupError.Code.WRONG_OR_DAMAGED)
        } catch (e: java.io.EOFException) {
            throw BackupError(BackupError.Code.WRONG_OR_DAMAGED)
        } finally {
            chunk.fill(0)
            buf.wipe()
        }
    }
}

/** A growable byte buffer that zeroes every array it lets go of (ByteArrayOutputStream leaves copies behind). */
internal class SecretBuffer(initial: Int) : OutputStream() {
    private var buf = ByteArray(initial.coerceIn(16, 1 shl 20))
    var size = 0
        private set

    private fun ensure(extra: Int) {
        val need = size + extra
        if (need <= buf.size) return
        var cap = buf.size
        while (cap < need) cap = if (cap > Int.MAX_VALUE / 2) need else cap * 2
        val next = buf.copyOf(cap)
        buf.fill(0)
        buf = next
    }

    override fun write(b: Int) {
        ensure(1)
        buf[size++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        ensure(len)
        System.arraycopy(b, off, buf, size, len)
        size += len
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)

    fun wipe() {
        buf.fill(0)
        size = 0
    }
}
