package com.lulabs.consolu.ui.edit.drafts

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Arrays
import javax.crypto.AEADBadTagException

// Lane editux03 (UX S12): unsaved changes survive the app being killed. Pure (java.* only) so the rules and the file
// format are JVM-tested (test/jvm/editux03/); the Android side (Drafts.kt) adds the Keystore cipher and the IO thread.
//
// One file per (host, path) under the app-private filesDir/drafts/: name = a 64-bit hash prefix of the host id + a
// 128-bit hash of host id + path (nothing readable in the name; the prefix lets a removed host's drafts go with it),
// content = magic + version + GCM IV + AES-256-GCM ciphertext whose AAD binds the file name (a draft can't be moved
// onto another file's name). Plaintext = version, saved-at, the opened file's SHA-256 (a changed server file is told
// apart), the text. Kept 7 days at most; never logged, never in backups (allowBackup false + data-extraction rules
// exclude every domain).
//
// drafts03 (review-r3 NIT-1/2/3): only a draft that can never be read is removed (bad tag / key gone / other format);
// a draft that couldn't be read RIGHT NOW (storage or Keystore hiccup) is kept ([DraftLoad.Unavailable]). The size cap
// is the text's UTF-8 byte count, the same bound the reader uses, and a too-big text leaves the older draft alone.
// Names carry a host prefix so [DraftStore.forgetHost] removes a deleted host's drafts.

/** The encryption under the drafts. Android: AES-256-GCM with a non-exportable AndroidKeyStore key; tests: software. */
interface DraftCipher {
    /** Encrypts [plain] with [aad]; returns the IV and the ciphertext (tag appended). */
    fun seal(plain: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray>
    /**
     * Throws [AEADBadTagException] if the data was changed, the key is another one, or [aad] doesn't match;
     * [DraftKeyGone] if the key is known to be gone for good; anything else = couldn't decrypt right now.
     */
    fun open(iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray
}

/** Thrown by a [DraftCipher] that knows its key is gone for good: the draft can never be read (it is removed). */
class DraftKeyGone(cause: Throwable? = null) : Exception("draft key gone", cause)

/** A kept draft. [savedAt] = wall clock ms; [baseSha] = SHA-256 of the file as opened when the draft was written. */
class Draft(val savedAt: Long, val baseSha: String, val text: String)

sealed class DraftLoad {
    /** No draft (or an expired one, now removed). */
    object None : DraftLoad()
    class Found(val draft: Draft) : DraftLoad()
    /** A draft was there but can never be read (changed bytes, key gone after a reset, other format): removed. */
    object Bad : DraftLoad()
    /** drafts03 (NIT-1): a draft is there but couldn't be read right now (storage / Keystore error): kept as it is. */
    object Unavailable : DraftLoad()
}

object DraftRules {
    const val VERSION = 1
    const val MAX_AGE_MS = 7L * 24 * 3600_000
    /** A saved-at further ahead than this (clock moved back) counts as expired, not as fresh forever. */
    const val FUTURE_SLACK_MS = 24L * 3600_000
    /** At most one write per 5 s while typing (the screen's onStop writes at once). */
    const val MIN_WRITE_GAP_MS = 5_000L
    /** The editor opens files up to 1 MiB; a draft may grow past that, not without bound. UTF-8 bytes of the text. */
    const val MAX_TEXT_BYTES = 4 shl 20
    const val SUFFIX = ".draft"
    const val TMP_SUFFIX = ".draft.tmp"
    /** Keystore AES-GCM IVs are 12 bytes (KeystoreVaultCipher checks it); the tag is 16. */
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BYTES = 16
    /** Hex chars of the host part of a name (64 bits: a different host's prefix never matches in practice). */
    const val HOST_HEX = 16
    /** Hex chars of the (host, path) part of a name (128 bits, the vc17 name). */
    const val PATH_HEX = 32
    private const val MAGIC = 0x43444654 // "CDFT"
    private const val TAG = "consolu-draft-v1"
    private const val HOST_TAG = "consolu-draft-host-v1"
    private val NAME_RE = Regex("^[0-9a-f]{${HOST_HEX + PATH_HEX}}\\.draft$")

    private fun hex(s: String, chars: Int): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(chars)
        for (i in 0 until chars / 2) sb.append(String.format("%02x", d[i].toInt() and 0xff))
        return sb.toString()
    }

    /** The first [HOST_HEX] chars of every draft name of [hostId] (drafts03 NIT-3: host removal finds them by it). */
    fun hostPrefix(hostId: String): String = hex("$HOST_TAG\u0000$hostId", HOST_HEX)

    fun name(hostId: String, path: String): String =
        hostPrefix(hostId) + hex("$TAG\u0000$hostId\u0000$path", PATH_HEX) + SUFFIX

    /** A current-format draft name (48 hex + .draft). vc17 names (32 hex) aren't: they are left to the age sweep. */
    fun isName(n: String): Boolean = NAME_RE.matches(n)

    /** [fileName] is one of [hostId]'s drafts (or a temp file of one). */
    fun ownedBy(fileName: String, hostId: String): Boolean {
        val base = when {
            fileName.endsWith(TMP_SUFFIX) -> fileName.removeSuffix(".tmp")
            else -> fileName
        }
        return isName(base) && base.startsWith(hostPrefix(hostId))
    }

    fun aad(name: String): ByteArray = "$TAG|$name".toByteArray(Charsets.UTF_8)

    fun expired(savedAt: Long, now: Long): Boolean = now - savedAt > MAX_AGE_MS || savedAt - now > FUTURE_SLACK_MS

    /** How long the next (debounced) write waits: 0 = now. */
    fun writeDelay(lastWriteAt: Long?, now: Long): Long =
        if (lastWriteAt == null) 0L else maxOf(0L, lastWriteAt + MIN_WRITE_GAP_MS - now)

    /** drafts03 (NIT-2): the cap the reader applies ([decodePlain]'s n), on the text's UTF-8 bytes. */
    fun tooBig(textUtf8Bytes: Int): Boolean = textUtf8Bytes > MAX_TEXT_BYTES

    fun encodePlain(d: Draft): ByteArray = encodePlain(d.savedAt, d.baseSha, d.text.toByteArray(Charsets.UTF_8))

    /** [text] = the UTF-8 bytes; wiped here. */
    fun encodePlain(savedAt: Long, baseSha: String, text: ByteArray): ByteArray {
        val bo = ByteArrayOutputStream(text.size + 96)
        try {
            DataOutputStream(bo).use { o ->
                o.writeByte(VERSION)
                o.writeLong(savedAt)
                o.writeUTF(baseSha)
                o.writeInt(text.size)
                o.write(text)
            }
        } finally {
            Arrays.fill(text, 0)
        }
        return bo.toByteArray()
    }

    /** null = not this format / version, or malformed. */
    fun decodePlain(b: ByteArray): Draft? = try {
        DataInputStream(ByteArrayInputStream(b)).use { i ->
            if (i.readUnsignedByte() != VERSION) return null
            val at = i.readLong()
            val sha = i.readUTF()
            val n = i.readInt()
            if (n < 0 || n > MAX_TEXT_BYTES || n != i.available()) return null
            val t = ByteArray(n)
            i.readFully(t)
            val s = String(t, Charsets.UTF_8)
            Arrays.fill(t, 0)
            Draft(at, sha, s)
        }
    } catch (_: Exception) { null }

    fun encodeFile(iv: ByteArray, ct: ByteArray): ByteArray {
        require(iv.size == GCM_IV_BYTES) { "GCM IV ${iv.size}" }
        val bo = ByteArrayOutputStream(ct.size + iv.size + 8)
        DataOutputStream(bo).use { o ->
            o.writeInt(MAGIC); o.writeByte(VERSION); o.writeByte(iv.size); o.write(iv); o.write(ct)
        }
        return bo.toByteArray()
    }

    /** null = not this format (magic / version / IV length / too short for a GCM tag). */
    fun decodeFile(b: ByteArray): Pair<ByteArray, ByteArray>? = try {
        DataInputStream(ByteArrayInputStream(b)).use { i ->
            if (i.readInt() != MAGIC || i.readUnsignedByte() != VERSION) return null
            val ivLen = i.readUnsignedByte()
            if (ivLen != GCM_IV_BYTES) return null
            val iv = ByteArray(ivLen); i.readFully(iv)
            val ct = ByteArray(i.available())
            if (ct.size <= GCM_TAG_BYTES) return null
            i.readFully(ct)
            Pair(iv, ct)
        }
    } catch (_: Exception) { null }
}

/**
 * The draft files. Not thread-safe by itself: the Android side runs every call on one background thread, in order
 * (a delete queued after a save wins). Writes go to a temp file in the same folder, then rename (no half drafts).
 */
class DraftStore(private val dir: File, private val cipher: DraftCipher) {

    private fun file(hostId: String, path: String) = File(dir, DraftRules.name(hostId, path))

    /**
     * false = not kept: the text is over [DraftRules.MAX_TEXT_BYTES] (UTF-8). drafts03 (NIT-2): an older draft of this
     * file is then left as it is (it stays readable; before, it was overwritten or removed).
     */
    fun save(hostId: String, path: String, baseSha: String, text: String, now: Long): Boolean {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        if (DraftRules.tooBig(textBytes.size)) { Arrays.fill(textBytes, 0); return false }
        val f = file(hostId, path)
        val plain = DraftRules.encodePlain(now, baseSha, textBytes)
        try {
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw java.io.IOException("drafts folder")
            val (iv, ct) = cipher.seal(plain, DraftRules.aad(f.name))
            val tmp = File(dir, f.name + ".tmp")
            tmp.outputStream().use { it.write(DraftRules.encodeFile(iv, ct)); it.fd.sync() }
            if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("drafts rename") }
            return true
        } finally {
            Arrays.fill(plain, 0)
        }
    }

    /**
     * drafts03 (NIT-1): [DraftLoad.Bad] (file removed) only for a draft that can never be read: a bad frame, a bad tag
     * (changed bytes, another key, moved onto another name), a key known gone, a bad plaintext. A read or cipher error
     * of any other kind = [DraftLoad.Unavailable], file kept. Errors (out of memory) are left to the caller.
     */
    fun load(hostId: String, path: String, now: Long): DraftLoad {
        val f = file(hostId, path)
        if (!f.isFile) return DraftLoad.None
        val raw = try { f.readBytes() } catch (_: Exception) { return DraftLoad.Unavailable }
        val parts = DraftRules.decodeFile(raw) ?: return bad(f)
        val plain = try {
            cipher.open(parts.first, parts.second, DraftRules.aad(f.name))
        } catch (_: AEADBadTagException) {
            return bad(f)
        } catch (_: DraftKeyGone) {
            return bad(f)
        } catch (_: Exception) {
            return DraftLoad.Unavailable
        }
        val d = DraftRules.decodePlain(plain).also { Arrays.fill(plain, 0) } ?: return bad(f)
        if (DraftRules.expired(d.savedAt, now)) { f.delete(); return DraftLoad.None }
        return DraftLoad.Found(d)
    }

    /** Bad only once the file is really gone; if it can't be removed it is reported as unreadable right now. */
    private fun bad(f: File): DraftLoad = if (f.delete() || !f.exists()) DraftLoad.Bad else DraftLoad.Unavailable

    fun delete(hostId: String, path: String) { file(hostId, path).delete() }

    /** 1.2.25 C60-B (fix88 item 1): how many drafts (not temp files) belong to any of [hostIds] — no file is read. */
    fun countFor(hostIds: Collection<String>): Int = countFor(hostIds, 0L)

    /**
     * 1.2.25 C60-B2 (rev-vc72 N9): only drafts last written at or after [since] (the file's time, 2 s slack) — the text
     * kept while those sessions were live, not older drafts of the same hosts. No file is read.
     */
    fun countFor(hostIds: Collection<String>, since: Long): Int {
        val files = dir.listFiles() ?: return 0
        return files.count { f -> f.isFile && DraftRules.isName(f.name) && hostIds.any { DraftRules.ownedBy(f.name, it) } && f.lastModified() >= since - 2_000L }
    }

    /** drafts03 (NIT-3): removes every draft (and temp file) of [hostId]; returns how many files went. */
    fun forgetHost(hostId: String): Int {
        val files = dir.listFiles() ?: return 0
        var n = 0
        for (f in files) if (f.isFile && DraftRules.ownedBy(f.name, hostId) && f.delete()) n++
        return n
    }

    /** Removes drafts last written more than 7 days ago (by the file's time) and temp files left by a kill mid-write. */
    fun sweep(now: Long): Int {
        val files = dir.listFiles() ?: return 0
        var n = 0
        for (f in files) {
            if (!f.isFile) continue
            val old = now - f.lastModified() > DraftRules.MAX_AGE_MS
            val tmp = f.name.endsWith(".tmp")
            if ((tmp || old) && f.delete()) n++
        }
        return n
    }
}
