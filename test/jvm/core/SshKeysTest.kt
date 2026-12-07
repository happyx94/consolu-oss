package com.lulabs.consolu.core.keys

import com.lulabs.consolu.core.model.KeyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/** Runs ssh-keygen (OpenSSH on the test host) — the reference implementation every vector is checked against. */
object KeygenTool {
    val dir: File by lazy {
        Files.createTempDirectory("consolu-keyvec").toFile().also { d -> Runtime.getRuntime().addShutdownHook(Thread { d.deleteRecursively() }) }
    }
    const val PASS = "vector-Pass-123"

    fun run(vararg args: String, env: Map<String, String> = emptyMap(), stdin: String? = null): Pair<Int, String> {
        val pb = ProcessBuilder(*args).redirectErrorStream(true)
        pb.environment().putAll(env)
        val p = pb.start()
        if (stdin != null) p.outputStream.use { it.write(stdin.toByteArray()) } else p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(120, TimeUnit.SECONDS)) { "timeout: ${args.joinToString(" ")}" }
        return p.exitValue() to out
    }

    fun version(): String = run("ssh", "-V").second.trim()

    /** `ssh-keygen -l -E sha256 -f f` → (bits, "SHA256:…"). */
    fun fingerprint(f: File): Pair<Int, String> {
        val (rc, out) = run("ssh-keygen", "-l", "-E", "sha256", "-f", f.path)
        check(rc == 0) { "ssh-keygen -l failed: $out" }
        val t = out.trim().split(Regex("\\s+"))
        return t[0].toInt() to t[1]
    }

    /** Public line (type + base64) ssh-keygen derives from a private key file. */
    fun publicOf(privateFile: File, pass: String = ""): String {
        val (rc, out) = run("ssh-keygen", "-y", "-P", pass, "-f", privateFile.path)
        check(rc == 0) { "ssh-keygen -y failed: $out" }
        return out.trim().split(Regex("\\s+")).take(2).joinToString(" ")
    }

    fun writePrivate(name: String, bytes: ByteArray): File {
        val f = File(dir, name)
        f.writeBytes(bytes)
        Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------"))
        return f
    }
}

/** One ssh-keygen-made private key file per case; Consolu must import it and agree on fingerprint / public key. */
@RunWith(Parameterized::class)
class SshKeygenVectorTest(private val name: String, private val spec: Spec) {

    data class Spec(val file: String, val type: KeyType, val keygenType: String, val bits: Int?, val encrypted: Boolean, val format: String?, val cipher: String?, val expectFormat: String)

    companion object {
        private val types = listOf(
            Triple(KeyType.ED25519, "ed25519", null as Int?),
            Triple(KeyType.ECDSA_P256, "ecdsa", 256),
            Triple(KeyType.ECDSA_P384, "ecdsa", 384),
            Triple(KeyType.ECDSA_P521, "ecdsa", 521),
            Triple(KeyType.RSA, "rsa", 3072),
        )

        private val specs: List<Spec> by lazy {
            val out = ArrayList<Spec>()
            for ((t, kt, bits) in types) {
                val tag = kt + (bits ?: "")
                out += Spec("v_${tag}_openssh_plain", t, kt, bits, false, null, null, "openssh-v1")
                out += Spec("v_${tag}_openssh_aes256ctr", t, kt, bits, true, null, null, "openssh-v1")
                out += Spec("v_${tag}_openssh_aes256gcm", t, kt, bits, true, null, "aes256-gcm@openssh.com", "openssh-v1")
                out += Spec("v_${tag}_openssh_chacha", t, kt, bits, true, null, "chacha20-poly1305@openssh.com", "openssh-v1")
                if (t != KeyType.ED25519) {
                    val pem = if (t == KeyType.RSA) "pkcs1-rsa" else "sec1-ec"
                    out += Spec("v_${tag}_pem_plain", t, kt, bits, false, "PEM", null, pem)
                    out += Spec("v_${tag}_pem_enc", t, kt, bits, true, "PEM", null, "$pem-enc")
                    out += Spec("v_${tag}_pkcs8_plain", t, kt, bits, false, "PKCS8", null, "pkcs8")
                    out += Spec("v_${tag}_pkcs8_enc", t, kt, bits, true, "PKCS8", null, "pkcs8-enc")
                }
            }
            out
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = specs.map { arrayOf<Any>(it.file, it) }

        @JvmStatic
        @BeforeClass
        fun generate() {
            println("reference: " + KeygenTool.version())
            for (s in specs) {
                val f = File(KeygenTool.dir, s.file)
                if (f.exists()) continue
                val args = arrayListOf("ssh-keygen", "-q", "-t", s.keygenType)
                s.bits?.let { args += listOf("-b", it.toString()) }
                args += listOf("-N", if (s.encrypted) KeygenTool.PASS else "", "-C", "vector@consolu", "-f", f.path)
                s.format?.let { args += listOf("-m", it) }
                s.cipher?.let { args += listOf("-Z", it) }
                val (rc, out) = KeygenTool.run(*args.toTypedArray())
                check(rc == 0) { "ssh-keygen failed for ${s.file}: $out" }
            }
        }
    }

    @Test
    fun importMatchesSshKeygen() {
        val f = File(KeygenTool.dir, spec.file)
        val bytes = f.readBytes()
        assertEquals(spec.expectFormat, SshKeys.detectFormat(String(bytes, Charsets.ISO_8859_1)))
        if (spec.encrypted) {
            val need = SshKeys.import(bytes, null)
            assertTrue("no passphrase → NeedsPassphrase, got $need", need is KeyImportResult.NeedsPassphrase)
            val wrong = SshKeys.import(bytes, "wrong-pass".toCharArray())
            assertTrue("wrong passphrase → WrongPassphrase, got $wrong", wrong === KeyImportResult.WrongPassphrase)
        }
        val r = SshKeys.import(bytes, if (spec.encrypted) KeygenTool.PASS.toCharArray() else null)
        if (r !is KeyImportResult.Ok) fail("import failed: ${(r as? KeyImportResult.Unsupported)?.let { it.error.name + " " + it.detail } ?: r}")
        r as KeyImportResult.Ok
        assertEquals(spec.encrypted, r.hadPassphrase)
        val m = r.material
        assertEquals(spec.type, m.type)
        val (kgBits, kgFp) = KeygenTool.fingerprint(File(f.path + ".pub"))
        assertEquals("fingerprint identical to ssh-keygen -lf", kgFp, m.fingerprint)
        assertEquals("bits", kgBits, m.bits)
        val pubFile = File(f.path + ".pub").readText().trim().split(Regex("\\s+")).take(2).joinToString(" ")
        assertEquals(pubFile, m.publicLine.split(" ").take(2).joinToString(" "))
        // The Vault copy is a valid UNENCRYPTED OpenSSH private key that OpenSSH itself reads back to the same key.
        val stored = KeygenTool.writePrivate(spec.file + ".stored", m.privateOpenSsh)
        assertTrue(String(m.privateOpenSsh).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertEquals(pubFile, KeygenTool.publicOf(stored))
        m.wipe()
        assertTrue(m.privateOpenSsh.all { it == 0.toByte() })
        stored.delete()
    }
}

class SshKeysTest {
    @Test
    fun generatedKeysAreValidForOpenSsh() {
        val cases = listOf(KeyType.ED25519 to null, KeyType.ECDSA_P256 to null, KeyType.RSA to 3072, KeyType.RSA to 4096)
        for ((t, bits) in cases) {
            val m = SshKeys.generate(t, SshKeys.defaultComment("Pixel 9 Pro"), bits)
            assertEquals(t, m.type)
            assertTrue(m.publicLine.endsWith(" consolu@pixel-9-pro"))
            val pub = File(KeygenTool.dir, "gen_${t.name}_$bits.pub").apply { writeText(m.publicLine + "\n") }
            val (kgBits, kgFp) = KeygenTool.fingerprint(pub)
            assertEquals("$t fingerprint", kgFp, m.fingerprint)
            assertEquals("$t bits", kgBits, m.bits)
            assertEquals(bits ?: if (t == KeyType.ED25519) 256 else 256, m.bits)
            val prv = KeygenTool.writePrivate("gen_${t.name}_$bits", m.privateOpenSsh)
            assertEquals(m.publicLine.split(" ").take(2).joinToString(" "), KeygenTool.publicOf(prv))
            // Re-import of our own file
            val back = SshKeys.import(m.privateOpenSsh.copyOf()) as KeyImportResult.Ok
            assertEquals(m.fingerprint, back.material.fingerprint)
            assertFalse(back.hadPassphrase)
        }
        try { SshKeys.generate(KeyType.RSA, "x", 2048); fail() } catch (e: IllegalArgumentException) { /* ok */ }
        try { SshKeys.generate(KeyType.ECDSA_P521, "x"); fail() } catch (e: IllegalArgumentException) { /* ok */ }
    }

    @Test
    fun twoGeneratedKeysDiffer() {
        val a = SshKeys.generate(KeyType.ED25519, "a")
        val b = SshKeys.generate(KeyType.ED25519, "b")
        assertFalse(a.fingerprint == b.fingerprint)
    }

    @Test
    fun unsupportedInputsGiveClearErrors() {
        fun err(bytes: ByteArray) = (SshKeys.import(bytes) as KeyImportResult.Unsupported).error
        assertEquals(KeyImportError.EMPTY, err(ByteArray(0)))
        assertEquals(KeyImportError.EMPTY, err("  \n".toByteArray()))
        val m = SshKeys.generate(KeyType.ED25519, "x")
        assertEquals(KeyImportError.PUBLIC_KEY_ONLY, err(m.publicLine.toByteArray()))
        assertEquals(KeyImportError.PUBLIC_KEY_ONLY, err("---- BEGIN SSH2 PUBLIC KEY ----\nAAAA\n---- END SSH2 PUBLIC KEY ----\n".toByteArray()))
        assertEquals(KeyImportError.PUTTY_LATER, err("PuTTY-User-Key-File-3: ssh-ed25519\nEncryption: none\n".toByteArray()))
        assertEquals(KeyImportError.PUTTY_LATER, err("PuTTY-User-Key-File-2: ssh-rsa\n".toByteArray()))
        assertEquals(KeyImportError.DSA_UNSUPPORTED, err("-----BEGIN DSA PRIVATE KEY-----\nMIIB\n-----END DSA PRIVATE KEY-----\n".toByteArray()))
        assertEquals(KeyImportError.UNKNOWN_FORMAT, err("hello world".toByteArray()))
        assertEquals(KeyImportError.UNKNOWN_FORMAT, err(ByteArray(64) { (it * 7).toByte() }))
        // Truncated OpenSSH body
        val text = String(m.privateOpenSsh)
        val lines = text.lines()
        val cut = (lines.take(3) + lines.last { it.startsWith("-----END") }).joinToString("\n")
        assertEquals(KeyImportError.CORRUPT, err(cut.toByteArray()))
        for (e in KeyImportError.values()) assertTrue(e.name, e.en.isNotBlank() && e.zhTW.isNotBlank())
    }

    @Test
    fun shortRsaRefused() {
        val f = File(KeygenTool.dir, "v_rsa1024")
        val (rc, out) = KeygenTool.run("ssh-keygen", "-q", "-t", "rsa", "-b", "1024", "-N", "", "-f", f.path)
        if (rc != 0) { println("ssh-keygen refuses RSA 1024 here ($out) — skipped"); return }
        val r = SshKeys.import(f.readBytes())
        assertEquals(KeyImportError.RSA_TOO_SHORT, (r as KeyImportResult.Unsupported).error)
    }

    @Test
    fun commentsAndPublicLines() {
        assertEquals("consolu@pixel-9-pro", SshKeys.defaultComment("Pixel 9 Pro"))
        assertEquals("consolu@android", SshKeys.defaultComment(""))
        assertEquals("consolu@android", SshKeys.defaultComment("小米手機"))
        assertEquals("consolu@pixel-8", SshKeys.defaultComment("Pixel 8"))
        assertEquals("a@b.c", SshKeys.sanitizeComment(" a@b.c\n"))
        assertEquals("rm-rf", SshKeys.sanitizeComment("'; rm -rf / #"))
        val m = SshKeys.generate(KeyType.ED25519, "k")
        val p = SshKeys.parsePublicLine(m.publicLine)!!
        assertEquals("ssh-ed25519", p.first)
        assertEquals(m.fingerprint, SshKeys.fingerprint(p.second))
        assertEquals(null, SshKeys.parsePublicLine("ssh-rsa " + m.publicLine.split(" ")[1]))
        assertEquals(null, SshKeys.parsePublicLine("ssh-ed25519 !!!"))
        assertTrue(SshKeys.publicLine(p.second, "").split(" ").size == 2)
    }

    @Test
    fun installCommandIsIdempotentWithRightModes() {
        val home = Files.createTempDirectory("consolu-home").toFile()
        try {
            val m = SshKeys.generate(KeyType.ED25519, "consolu@test")
            val cmd = SshKeys.installCommand(m.publicLine)
            val env = mapOf("HOME" to home.path)
            val (rc1, out1) = KeygenTool.run("sh", "-c", cmd, env = env)
            assertEquals(out1, 0, rc1)
            assertTrue(out1, out1.contains("consolu: key installed"))
            val ak = File(home, ".ssh/authorized_keys")
            assertEquals(m.publicLine + "\n", ak.readText())
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(File(home, ".ssh").toPath())))
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(ak.toPath())))
            val (rc2, out2) = KeygenTool.run("sh", "-c", cmd, env = env)
            assertEquals(0, rc2)
            assertTrue(out2, out2.contains("already installed"))
            assertEquals(1, ak.readLines().size)
            // Existing file without a trailing newline + same key with another comment → no duplicate, newline kept sane.
            val other = SshKeys.generate(KeyType.ECDSA_P256, "other")
            ak.writeText(other.publicLine)
            val (rc3, _) = KeygenTool.run("sh", "-c", cmd, env = env)
            assertEquals(0, rc3)
            assertEquals(listOf(other.publicLine, m.publicLine), ak.readLines())
            val sameKeyNewComment = SshKeys.installCommand(m.publicLine.substringBeforeLast(' ') + " renamed@x")
            KeygenTool.run("sh", "-c", sameKeyNewComment, env = env)
            assertEquals(2, ak.readLines().size)
            // ssh-keygen accepts the resulting file
            val (rc4, out4) = KeygenTool.run("ssh-keygen", "-l", "-f", ak.path)
            assertEquals(out4, 0, rc4)
            assertEquals(2, out4.trim().lines().size)
        } finally {
            home.deleteRecursively()
        }
        try { SshKeys.installCommand("not a key"); fail() } catch (e: IllegalArgumentException) { /* ok */ }
    }
}

/**
 * Wrong passphrases on unauthenticated (CBC) encrypted keys: ~1 in 256 passes the padding check, so many tries
 * exercise the "decrypts to garbage" path. Every try must come back WrongPassphrase (legacy PEM, checked by
 * SshKeys.legacyPemPassphraseOk) or at worst CORRUPT (PKCS#8) — never Ok, never an exception or OutOfMemoryError.
 */
class WrongPassphraseFuzzTest {
    companion object {
        val files = listOf(
            Triple("fz_rsa_pem", arrayOf("-t", "rsa", "-b", "2048", "-m", "PEM"), "pkcs1-rsa-enc"),
            Triple("fz_ec_pem", arrayOf("-t", "ecdsa", "-b", "256", "-m", "PEM"), "sec1-ec-enc"),
            Triple("fz_rsa_pkcs8", arrayOf("-t", "rsa", "-b", "2048", "-m", "PKCS8"), "pkcs8-enc"),
        )

        @JvmStatic
        @BeforeClass
        fun generate() {
            for ((name, args, _) in files) {
                val f = File(KeygenTool.dir, name)
                if (f.exists()) continue
                val (rc, out) = KeygenTool.run("ssh-keygen", "-q", *args, "-N", KeygenTool.PASS, "-C", "fuzz@consolu", "-f", f.path)
                check(rc == 0) { "ssh-keygen failed for $name: $out" }
            }
        }
    }

    private fun fuzz(name: String, format: String, tries: Int, allowCorrupt: Boolean) {
        val bytes = File(KeygenTool.dir, name).readBytes()
        assertEquals(format, SshKeys.detectFormat(String(bytes, Charsets.ISO_8859_1)))
        val ok = SshKeys.import(bytes, KeygenTool.PASS.toCharArray())
        assertTrue("right passphrase still imports: $ok", ok is KeyImportResult.Ok)
        (ok as KeyImportResult.Ok).material.wipe()
        var corrupt = 0
        for (i in 0 until tries) {
            val r = SshKeys.import(bytes, "fuzz-wrong-$i".toCharArray())
            when {
                r === KeyImportResult.WrongPassphrase -> Unit
                allowCorrupt && r is KeyImportResult.Unsupported && r.error == KeyImportError.CORRUPT -> corrupt++
                else -> fail("try $i on $name: expected WrongPassphrase, got $r ${(r as? KeyImportResult.Unsupported)?.detail ?: ""}")
            }
        }
        println("   fuzz $name: $tries wrong passphrases → ${tries - corrupt} WrongPassphrase, $corrupt CORRUPT")
    }

    @Test fun legacyPemRsaWrongPassphrases() = fuzz("fz_rsa_pem", "pkcs1-rsa-enc", 1500, allowCorrupt = false)

    @Test fun legacyPemEcWrongPassphrases() = fuzz("fz_ec_pem", "sec1-ec-enc", 1500, allowCorrupt = false)

    @Test fun pkcs8WrongPassphrases() = fuzz("fz_rsa_pkcs8", "pkcs8-enc", 400, allowCorrupt = true)
}
