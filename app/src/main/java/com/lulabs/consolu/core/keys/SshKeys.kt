package com.lulabs.consolu.core.keys

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import com.lulabs.consolu.core.model.KeyType
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * SSH key operations for Consolu (pure Kotlin/JVM, no android.*): generate, import, export, fingerprint.
 * Crypto = JSch 2.28.8 (mwiede) KeyPair + Bouncy Castle 1.86 lightweight API, per the design notes LIBRARY DECISION.
 *
 * The Vault always stores the private key as an UNENCRYPTED OpenSSH `openssh-key-v1` file ([KeyMaterial.privateOpenSsh]);
 * the Vault itself encrypts it with the AndroidKeyStore key. A passphrase-protected import is decrypted once here.
 */
class KeyMaterial internal constructor(
    val type: KeyType,
    val bits: Int,
    /** SSH wire-format public key blob (what servers see; the fingerprint input). */
    val publicBlob: ByteArray,
    /** Unencrypted openssh-key-v1 private key file bytes. Secret: zero with [wipe] once stored in the Vault. */
    val privateOpenSsh: ByteArray,
    val comment: String,
) {
    val fingerprint: String get() = SshKeys.fingerprint(publicBlob)
    val publicLine: String get() = SshKeys.publicLine(publicBlob, comment)

    fun wipe() = privateOpenSsh.fill(0)
}

/** Why an import was refused; [en]/[zhTW] are the user-facing sentences. */
enum class KeyImportError(val en: String, val zhTW: String) {
    EMPTY("The file is empty", "檔案是空的"),
    PUBLIC_KEY_ONLY("This is a public key. Import the private key file (usually the one without .pub)", "這是公鑰。請匯入私鑰檔（通常是沒有 .pub 的那個）"),
    PUTTY_LATER("PuTTY .ppk keys aren't supported yet. Convert it with PuTTYgen → Conversions → Export OpenSSH key", "目前還不支援 PuTTY .ppk 金鑰。請用 PuTTYgen →「Conversions」→「Export OpenSSH key」轉換"),
    DSA_UNSUPPORTED("DSA keys are obsolete and OpenSSH no longer accepts them. Use an Ed25519 key", "DSA 金鑰已過時，OpenSSH 也不再接受。請改用 Ed25519 金鑰"),
    UNSUPPORTED_TYPE("This key type isn't supported (Ed25519, ECDSA and RSA are)", "不支援這種金鑰類型（支援 Ed25519、ECDSA 和 RSA）"),
    RSA_TOO_SHORT("RSA keys shorter than 2048 bits aren't safe and are refused", "短於 2048 位元的 RSA 金鑰不安全，因此拒絕匯入"),
    UNKNOWN_FORMAT("This doesn't look like an SSH private key (OpenSSH or PEM)", "這看起來不像 SSH 私鑰（OpenSSH 或 PEM 格式）"),
    UNSUPPORTED_ENCRYPTION("This key's encryption isn't supported. Re-save it with: ssh-keygen -p -f <file>", "不支援這個金鑰的加密方式。請用 ssh-keygen -p -f <檔案> 重新存檔"),
    CORRUPT("The key file is damaged or incomplete", "金鑰檔已損毀或不完整"),
}

sealed class KeyImportResult {
    /** [hadPassphrase] = the file was passphrase-protected (now decrypted in [material]). */
    class Ok(val material: KeyMaterial, val hadPassphrase: Boolean, val format: String) : KeyImportResult()

    /** Encrypted key and no passphrase given: ask for it, then call import again. */
    class NeedsPassphrase(val format: String) : KeyImportResult()

    object WrongPassphrase : KeyImportResult()

    class Unsupported(val error: KeyImportError, val detail: String = "") : KeyImportResult()
}

object SshKeys {
    /** Sizes offered by the generator UI. Ed25519 is the default. */
    val RSA_SIZES = intArrayOf(3072, 4096)

    // ---------------------------------------------------------------------------------------------- generate

    /**
     * New key pair. [bits]: RSA 3072 (default) or 4096; ignored for Ed25519 / ECDSA P-256. Slow for RSA 4096
     * (seconds) → call off the main thread.
     */
    fun generate(type: KeyType = KeyType.ED25519, comment: String, bits: Int? = null): KeyMaterial {
        val jsch = JSch()
        val kp = when (type) {
            KeyType.ED25519 -> KeyPair.genKeyPair(jsch, KeyPair.ED25519)
            KeyType.ECDSA_P256 -> KeyPair.genKeyPair(jsch, KeyPair.ECDSA, 256)
            KeyType.RSA -> {
                val b = bits ?: 3072
                require(b in RSA_SIZES) { "RSA size must be 3072 or 4096" }
                KeyPair.genKeyPair(jsch, KeyPair.RSA, b)
            }
            else -> throw IllegalArgumentException("Consolu generates Ed25519, ECDSA P-256 and RSA keys")
        }
        try {
            val c = sanitizeComment(comment)
            kp.setPublicKeyComment(c)
            return materialFrom(kp, c)
        } finally {
            kp.dispose()
        }
    }

    // ---------------------------------------------------------------------------------------------- import

    /**
     * Import a private key file: OpenSSH `openssh-key-v1` (unencrypted, or bcrypt-pbkdf + aes256-ctr / aes256-gcm /
     * chacha20-poly1305), PEM PKCS#1 RSA (`BEGIN RSA PRIVATE KEY`, incl. legacy Proc-Type encryption), SEC1 EC
     * (`BEGIN EC PRIVATE KEY`), PKCS#8 (`BEGIN PRIVATE KEY` / `BEGIN ENCRYPTED PRIVATE KEY`).
     * [passphrase] is not kept (zero your copy afterwards).
     */
    fun import(file: ByteArray, passphrase: CharArray? = null): KeyImportResult {
        val text = String(file, Charsets.ISO_8859_1).trim()
        if (text.isEmpty()) return KeyImportResult.Unsupported(KeyImportError.EMPTY)
        val format = detectFormat(text) ?: return classifyUnknown(text)
        if (format == "dsa-pem") return KeyImportResult.Unsupported(KeyImportError.DSA_UNSUPPORTED)
        val jsch = JSch()
        val kp: KeyPair = try {
            KeyPair.load(jsch, file, null)
        } catch (e: JSchException) {
            return mapLoadError(e, format)
        } catch (e: Exception) {
            return KeyImportResult.Unsupported(KeyImportError.CORRUPT, e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            // A garbage length field asking for a huge array (refused at once, nothing allocated).
            return KeyImportResult.Unsupported(KeyImportError.CORRUPT, "bad length")
        }
        try {
            val encrypted = kp.isEncrypted
            if (encrypted) {
                if (passphrase == null || passphrase.isEmpty()) return KeyImportResult.NeedsPassphrase(format)
                if ((format == "pkcs1-rsa-enc" || format == "sec1-ec-enc") && legacyPemPassphraseOk(text, passphrase) == false) {
                    return KeyImportResult.WrongPassphrase
                }
                val pb = utf8(passphrase)
                val ok = try {
                    kp.decrypt(pb)
                } catch (e: Exception) {
                    false // AEAD tag / padding failure = wrong passphrase
                } catch (e: OutOfMemoryError) {
                    false // unauthenticated CBC (PKCS#8 PBES2): a wrong passphrase can decrypt to a garbage huge length
                } finally {
                    pb.fill(0)
                }
                if (!ok) return KeyImportResult.WrongPassphrase
            }
            val blob = kp.publicKeyBlob ?: return KeyImportResult.Unsupported(KeyImportError.CORRUPT, "no public key")
            val typeName = blobType(blob)
            val type = KeyType.fromSshName(typeName) ?: return KeyImportResult.Unsupported(
                if (typeName == "ssh-dss") KeyImportError.DSA_UNSUPPORTED else KeyImportError.UNSUPPORTED_TYPE, typeName,
            )
            if (type == KeyType.RSA && rsaBits(blob) < 2048) return KeyImportResult.Unsupported(KeyImportError.RSA_TOO_SHORT, rsaBits(blob).toString())
            val comment = sanitizeComment(kp.publicKeyComment ?: "")
            val m = materialFrom(kp, comment)
            return KeyImportResult.Ok(m, encrypted, format)
        } catch (e: Exception) {
            return KeyImportResult.Unsupported(KeyImportError.CORRUPT, e.javaClass.simpleName + ": " + (e.message ?: ""))
        } catch (e: OutOfMemoryError) {
            return KeyImportResult.Unsupported(KeyImportError.CORRUPT, "bad length")
        } finally {
            kp.dispose()
        }
    }

    /**
     * Legacy OpenSSL PEM encryption (`Proc-Type: 4,ENCRYPTED` + `DEK-Info`) has no integrity check: a wrong passphrase
     * passes the CBC padding check about 1 time in 256, and JSch then parses garbage DER (seen in a test run: an
     * OutOfMemoryError from a garbage length). So decrypt it here first and require a DER `SEQUENCE { INTEGER … }` that
     * spans the whole padded-off plaintext. true = passphrase right; false = wrong; null = cipher not checked here.
     */
    internal fun legacyPemPassphraseOk(text: String, passphrase: CharArray): Boolean? {
        val dek = Regex("DEK-Info:\\s*([A-Za-z0-9-]+)\\s*,\\s*([0-9A-Fa-f]+)").find(text) ?: return null
        val alg = dek.groupValues[1].uppercase()
        val (transform, keyLen, ivLen) = when (alg) {
            "AES-128-CBC" -> Triple("AES/CBC/NoPadding", 16, 16)
            "AES-192-CBC" -> Triple("AES/CBC/NoPadding", 24, 16)
            "AES-256-CBC" -> Triple("AES/CBC/NoPadding", 32, 16)
            "DES-EDE3-CBC" -> Triple("DESede/CBC/NoPadding", 24, 8)
            else -> return null
        }
        val ivHex = dek.groupValues[2]
        if (ivHex.length != ivLen * 2) return null
        val iv = ByteArray(ivLen) { ivHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val body = text.substringAfter(dek.value).substringBefore("-----END").lineSequence().joinToString("") { it.trim() }
        val ct = try {
            Base64.getDecoder().decode(body)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (ct.isEmpty() || ct.size % ivLen != 0) return false
        val pass = utf8(passphrase)
        val key = evpBytesToKey(pass, iv.copyOf(8), keyLen)
        pass.fill(0)
        val pt = try {
            val c = Cipher.getInstance(transform)
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, if (alg.startsWith("AES")) "AES" else "DESede"), IvParameterSpec(iv))
            c.doFinal(ct)
        } catch (e: GeneralSecurityException) {
            return null
        } finally {
            key.fill(0)
        }
        try {
            val pad = pt.last().toInt() and 0xff
            if (pad < 1 || pad > ivLen || pad > pt.size) return false
            for (i in pt.size - pad until pt.size) if ((pt[i].toInt() and 0xff) != pad) return false
            return derSequenceSpans(pt, pt.size - pad)
        } finally {
            pt.fill(0)
        }
    }

    private fun derSequenceSpans(b: ByteArray, n: Int): Boolean {
        if (n < 5 || (b[0].toInt() and 0xff) != 0x30) return false
        val l0 = b[1].toInt() and 0xff
        val hdr: Int
        val len: Int
        when {
            l0 < 0x80 -> { hdr = 2; len = l0 }
            l0 == 0x81 -> { hdr = 3; len = b[2].toInt() and 0xff }
            l0 == 0x82 -> { hdr = 4; len = ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff) }
            else -> return false
        }
        return hdr + len == n && (b[hdr].toInt() and 0xff) == 0x02
    }

    /** OpenSSL EVP_BytesToKey(MD5, count 1) — the legacy PEM key derivation. */
    private fun evpBytesToKey(pass: ByteArray, salt: ByteArray, keyLen: Int): ByteArray {
        val md = MessageDigest.getInstance("MD5")
        val out = ByteArray(keyLen)
        var off = 0
        var prev = ByteArray(0)
        while (off < keyLen) {
            md.reset(); md.update(prev); md.update(pass); md.update(salt)
            val d = md.digest()
            prev.fill(0); prev = d
            val k = minOf(d.size, keyLen - off)
            System.arraycopy(d, 0, out, off, k)
            off += k
        }
        prev.fill(0)
        return out
    }

    private fun mapLoadError(e: JSchException, format: String): KeyImportResult {
        val m = (e.message ?: "").lowercase()
        return when {
            "not available" in m || "unknown cipher" in m || "cipher" in m && "support" in m ->
                KeyImportResult.Unsupported(KeyImportError.UNSUPPORTED_ENCRYPTION, e.message ?: "")
            "invalid privatekey" in m && format.startsWith("pkcs8-enc") -> KeyImportResult.Unsupported(KeyImportError.UNSUPPORTED_ENCRYPTION, e.message ?: "")
            else -> KeyImportResult.Unsupported(KeyImportError.CORRUPT, e.message ?: "")
        }
    }

    internal fun detectFormat(text: String): String? = when {
        text.contains("-----BEGIN OPENSSH PRIVATE KEY-----") -> "openssh-v1"  // gitleaks:allow (synthetic test value / parser string)
        text.contains("-----BEGIN RSA PRIVATE KEY-----") -> if (text.contains("Proc-Type: 4,ENCRYPTED")) "pkcs1-rsa-enc" else "pkcs1-rsa"
        text.contains("-----BEGIN EC PRIVATE KEY-----") -> if (text.contains("Proc-Type: 4,ENCRYPTED")) "sec1-ec-enc" else "sec1-ec"  // gitleaks:allow (synthetic test value / parser string)
        text.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----") -> "pkcs8-enc"
        text.contains("-----BEGIN PRIVATE KEY-----") -> "pkcs8"
        text.contains("-----BEGIN DSA PRIVATE KEY-----") -> "dsa-pem"
        else -> null
    }

    private fun classifyUnknown(text: String): KeyImportResult {
        val first = text.lineSequence().firstOrNull()?.trim() ?: ""
        return when {
            first.startsWith("PuTTY-User-Key-File-") -> KeyImportResult.Unsupported(KeyImportError.PUTTY_LATER)
            first.startsWith("---- BEGIN SSH2 PUBLIC KEY ----") || Regex("^(ssh-|ecdsa-sha2-|sk-)[a-z0-9@.-]+ AAAA").containsMatchIn(first) ->
                KeyImportResult.Unsupported(KeyImportError.PUBLIC_KEY_ONLY)
            else -> KeyImportResult.Unsupported(KeyImportError.UNKNOWN_FORMAT)
        }
    }

    private fun materialFrom(kp: KeyPair, comment: String): KeyMaterial {
        val blob = kp.publicKeyBlob
        val type = KeyType.fromSshName(blobType(blob)) ?: throw JSchException("unsupported key type ${blobType(blob)}")
        val out = ByteArrayOutputStream()
        kp.writeOpenSSHv1PrivateKey(out, null)
        val prv = out.toByteArray()
        // Self-check: the stored form loads back to the same public key.
        val back = KeyPair.load(JSch(), prv, null)
        try {
            check(!back.isEncrypted && back.publicKeyBlob.contentEquals(blob)) { "openssh-key-v1 round trip mismatch" }
        } finally {
            back.dispose()
        }
        val bits = when (type) {
            KeyType.ED25519 -> 256
            KeyType.ECDSA_P256 -> 256
            KeyType.ECDSA_P384 -> 384
            KeyType.ECDSA_P521 -> 521
            KeyType.RSA -> rsaBits(blob)
        }
        return KeyMaterial(type, bits, blob, prv, comment)
    }

    /** Re-load a stored (unencrypted openssh-key-v1) private key, e.g. to re-derive the public line. */
    fun publicBlobOfStored(privateOpenSsh: ByteArray): ByteArray {
        val kp = KeyPair.load(JSch(), privateOpenSsh, null)
        try {
            return kp.publicKeyBlob
        } finally {
            kp.dispose()
        }
    }

    // ---------------------------------------------------------------------------------------------- export

    /** `SHA256:<base64 no padding>` of the blob — identical to `ssh-keygen -lf`. */
    fun fingerprint(publicBlob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(publicBlob))

    /** `ssh-ed25519 AAAA… comment` (authorized_keys line, no newline). */
    fun publicLine(publicBlob: ByteArray, comment: String): String {
        val c = sanitizeComment(comment)
        val base = blobType(publicBlob) + " " + Base64.getEncoder().encodeToString(publicBlob)
        return if (c.isEmpty()) base else "$base $c"
    }

    /** Parses `type base64 [comment]`; null if it isn't a public key line. */
    fun parsePublicLine(line: String): Triple<String, ByteArray, String>? {
        val parts = line.trim().split(Regex("\\s+"), limit = 3)
        if (parts.size < 2) return null
        val blob = try { Base64.getDecoder().decode(parts[1]) } catch (e: IllegalArgumentException) { return null }
        val t = try { blobType(blob) } catch (e: Exception) { return null }
        if (t != parts[0]) return null
        return Triple(t, blob, parts.getOrElse(2) { "" })
    }

    /** `consolu@<device>`: lowercase, spaces → '-', only [a-z0-9._-], ≤ 32 chars; "android" when empty. */
    fun defaultComment(deviceName: String?): String {
        val d = (deviceName ?: "").lowercase().replace(Regex("\\s+"), "-").filter { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' }
            .trim('-', '.').take(32)
        return "consolu@" + d.ifEmpty { "android" }
    }

    /** Comments go into shell commands and authorized_keys: keep them to a safe character set. */
    fun sanitizeComment(c: String): String =
        c.trim().filter { it.isLetterOrDigit() && it.code < 128 || it in "@._-+:" }.take(64)

    /**
     * One shell command (POSIX sh, works whatever the login shell is) that installs [publicLine] for the current user:
     * creates ~/.ssh (700) and authorized_keys (600), adds a newline if the file doesn't end with one, and appends the
     * key only if the same key (type + base64, any comment) isn't there yet. Run it again = no change.
     */
    fun installCommand(publicLine: String): String {
        val p = parsePublicLine(publicLine) ?: throw IllegalArgumentException("not a public key line")
        val key = p.first + " " + Base64.getEncoder().encodeToString(p.second)
        val line = publicLine(p.second, p.third)
        // key/line contain only [A-Za-z0-9+/= @._:-] (sanitized) and the script has no single quote → one '…' for sh -c.
        val script = "umask 077; d=\"\$HOME/.ssh\"; f=\"\$d/authorized_keys\"; " +
            "mkdir -p \"\$d\" && chmod 700 \"\$d\" && touch \"\$f\" && chmod 600 \"\$f\" && " +
            "{ [ ! -s \"\$f\" ] || [ -z \"\$(tail -c 1 \"\$f\")\" ] || echo >> \"\$f\"; } && " +
            "if grep -qF \"$key\" \"\$f\"; then echo \"consolu: key already installed\"; " +
            "else printf \"%s\\n\" \"$line\" >> \"\$f\" && echo \"consolu: key installed\"; fi"
        check(!script.contains('\'')) { "unexpected quote in install script" }
        return "sh -c '$script'"
    }

    // ---------------------------------------------------------------------------------------------- helpers

    /** The first string of an SSH public key blob (its type name). */
    fun blobType(blob: ByteArray): String {
        require(blob.size >= 4) { "short blob" }
        val n = ((blob[0].toInt() and 0xff) shl 24) or ((blob[1].toInt() and 0xff) shl 16) or ((blob[2].toInt() and 0xff) shl 8) or (blob[3].toInt() and 0xff)
        require(n in 1..64 && 4 + n <= blob.size) { "bad blob" }
        return String(blob, 4, n, Charsets.US_ASCII)
    }

    /** Modulus bit length of an ssh-rsa blob (string "ssh-rsa", mpint e, mpint n). */
    internal fun rsaBits(blob: ByteArray): Int {
        var off = 0
        fun readLen(): Int {
            val n = ((blob[off].toInt() and 0xff) shl 24) or ((blob[off + 1].toInt() and 0xff) shl 16) or ((blob[off + 2].toInt() and 0xff) shl 8) or (blob[off + 3].toInt() and 0xff)
            off += 4
            return n
        }
        // NB: `off += readLen()` would read `off` before readLen() advances it — keep the two steps separate.
        val typeLen = readLen(); off += typeLen
        val eLen = readLen(); off += eLen
        val nLen = readLen()
        return java.math.BigInteger(1, blob.copyOfRange(off, off + nLen)).bitLength()
    }

    private fun utf8(c: CharArray): ByteArray {
        val bb = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(c))
        val out = ByteArray(bb.remaining())
        bb.get(out)
        if (bb.hasArray()) java.util.Arrays.fill(bb.array(), 0.toByte())
        return out
    }
}
