package com.lulabs.consolu.data

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostKeyCheck
import com.lulabs.consolu.core.model.ModelJson
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.model.Theme
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** JVM stand-in for KeystoreVaultCipher: same AES-256-GCM, random 12-byte IV, 128-bit tag, AAD. */
class SoftwareVaultCipher : VaultCipher {
    override val keyAlias = "test_software_key"
    private var key: SecretKey = newKey()
    var opens = 0
    var seals = 0

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun seal(plain: ByteArray, aad: ByteArray): Sealed {
        seals++
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return Sealed(iv, c.doFinal(plain))
    }

    override fun open(sealed: Sealed, aad: ByteArray): ByteArray {
        opens++
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.iv))
        c.updateAAD(aad)
        return c.doFinal(sealed.ciphertext)
    }

    override fun destroyKey() { key = newKey() }
}

abstract class TempDirTest {
    lateinit var dir: File
    val direct = Notifier { it.run() }
    var now = 1_000_000L
    val clock = { now }

    @Before fun mk() { dir = Files.createTempDirectory("consolu-core-test").toFile() }
    @After fun rm() { dir.deleteRecursively() }
}

class VaultTest : TempDirTest() {
    @Test
    fun putUseReplaceDeleteAndPersist() {
        val cipher = SoftwareVaultCipher()
        val v = Vault(File(dir, "vault.json"), cipher, direct, clock)
        val secret = "hunter2-ü".toByteArray()
        val ref = v.put(VaultKind.PASSWORD, secret.copyOf(), label = "box")
        assertTrue(ref.startsWith("v_"))
        assertArrayEquals(secret, v.use(ref) { it.copyOf() })
        // Plaintext never on disk
        val disk = File(dir, "vault.json").readText()
        assertFalse(disk.contains("hunter2"))
        assertTrue(disk.contains("\"key_alias\": \"test_software_key\""))
        // Reload from disk with the same cipher
        val v2 = Vault(File(dir, "vault.json"), cipher, direct, clock)
        assertEquals(VaultKind.PASSWORD, v2.info(ref)!!.kind)
        assertEquals("hunter2-ü", String(v2.useChars(ref) { it.copyOf() }))
        now += 5
        v2.replace(ref, "new".toByteArray())
        assertEquals("new", v2.use(ref) { String(it) })
        assertEquals(1_000_000L, v2.info(ref)!!.createdAt)
        assertEquals(1_000_005L, v2.info(ref)!!.updatedAt)
        assertTrue(v2.delete(ref))
        assertFalse(v2.contains(ref))
        assertFalse(v2.delete(ref))
    }

    @Test
    fun zeroesBuffers() {
        val v = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val input = "abc".toByteArray()
        val ref = v.put(VaultKind.PRIVATE_KEY, input, zeroInput = true)
        assertTrue(input.all { it == 0.toByte() })
        var seen: ByteArray? = null
        v.use(ref) { seen = it }
        assertTrue("plaintext buffer zeroed after use", seen!!.all { it == 0.toByte() })
        val chars = "pw".toCharArray()
        v.putChars(VaultKind.PASSWORD, chars, zeroInput = true)
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test
    fun aadBindsRefAndKind() {
        val cipher = SoftwareVaultCipher()
        val f = File(dir, "vault.json")
        val v = Vault(f, cipher, direct, clock)
        val a = v.put(VaultKind.PASSWORD, "one".toByteArray())
        val b = v.put(VaultKind.PASSWORD, "two".toByteArray())
        // Swap the two ciphertexts on disk: each must now fail to open (AAD = ref|kind).
        val root = com.lulabs.consolu.core.model.Json.parseObject(f.readText())
        @Suppress("UNCHECKED_CAST")
        val items = (root["items"] as List<Map<String, Any?>>).map { LinkedHashMap(it) }
        val ctA = items[0]["ct"]; val ivA = items[0]["iv"]
        items[0]["ct"] = items[1]["ct"]; items[0]["iv"] = items[1]["iv"]
        items[1]["ct"] = ctA; items[1]["iv"] = ivA
        f.writeText(com.lulabs.consolu.core.model.Json.write(LinkedHashMap(root).apply { put("items", items) }))
        val v2 = Vault(f, cipher, direct, clock)
        for (ref in listOf(a, b)) {
            try { v2.use(ref) { it }; fail("swapped item opened") } catch (e: VaultUnreadableException) { assertEquals(ref, e.ref) }
        }
    }

    @Test
    fun wipeDestroysKeyAndItems() {
        val cipher = SoftwareVaultCipher()
        val f = File(dir, "vault.json")
        val v = Vault(f, cipher, direct, clock)
        val ref = v.put(VaultKind.SERVICE_TOKEN, "x".toByteArray())
        val before = f.readText()
        v.wipe()
        assertTrue(v.list().isEmpty())
        // Even the old ciphertext can't be opened with the new key.
        f.writeText(before)
        val v2 = Vault(f, cipher, direct, clock)
        try { v2.use(ref) { it }; fail() } catch (e: VaultUnreadableException) { /* ok */ }
    }

    @Test
    fun corruptVaultMovedAside() {
        val f = File(dir, "vault.json")
        f.writeText("{not json")
        val v = Vault(f, SoftwareVaultCipher(), direct, clock)
        assertTrue(v.list().isEmpty())
        assertNotNull(v.lastLoadProblem)
        assertTrue(dir.list()!!.any { it.startsWith("vault.json.corrupt-") })
    }
}

class HostStoreTest : TempDirTest() {
    private fun h(id: String, name: String, host: String = "box", user: String = "u", port: Int = 22) = Host(id = id, name = name, hostname = host, port = port, username = user)

    @Test
    fun saveSortPinListenersPersist() {
        val f = File(dir, "hosts.json")
        val s = HostStore(f, direct, clock)
        var changes = 0
        s.addListener(StoreListener { changes++ })
        val a = s.save(h("a", "zeta"))
        assertEquals(1_000_000L, a.createdAt)
        s.save(h("b", "alpha"))
        s.save(h("c", "Mid"))
        assertEquals(listOf("b", "c", "a"), s.sorted().map { it.id })
        now += 10; s.markConnected("a")
        assertEquals(listOf("a", "b", "c"), s.sorted().map { it.id })
        s.setPinned("c", true)
        assertEquals("c", s.sorted().first().id)
        s.setPinned("c", true) // no change, no write
        assertEquals(5, changes)
        val reloaded = HostStore(f, direct, clock)
        assertEquals(s.all(), reloaded.all())
        assertTrue(reloaded.remove("b"))
        assertNull(reloaded.get("b"))
    }

    @Test
    fun queries() {
        val s = HostStore(File(dir, "hosts.json"), direct, clock)
        s.save(h("a", "", host = "Web-1.example.com", user = "ubuntu").copy(group = "Cloud", auth = HostAuth.Key("k1")))
        s.save(h("b", "", host = "例子.台灣", port = 2222).copy(group = "home", route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken("cf9"))))
        assertEquals(listOf("Cloud", "home"), s.groups())
        assertEquals(listOf("a"), s.usingKey("k1").map { it.id })
        assertEquals(listOf("b"), s.usingServiceToken("cf9").map { it.id })
        assertEquals("a", s.findSame("ubuntu", "web-1.EXAMPLE.com", 22)?.id)
        assertEquals("a", s.findSame(null, "web-1.example.com", 22)?.id)
        assertNull(s.findSame("root", "web-1.example.com", 22))
        assertNull(s.findSame("ubuntu", "web-1.example.com", 2222))
        assertNull("Access hosts aren't quick-connect matches", s.findSame("u", "xn--fsqu00a.xn--kpry57d", 2222))
    }

    @Test
    fun atomicWriteLeavesNoTempAndCorruptIsMovedAside() {
        val f = File(dir, "hosts.json")
        val s = HostStore(f, direct, clock)
        s.save(h("a", "x"))
        assertEquals(listOf("hosts.json"), dir.list()!!.toList())
        f.writeText("{\"schema\":1,\"kind\":\"consolu.hosts\",\"items\":[{\"id\":5}]}")
        val s2 = HostStore(f, direct, clock)
        assertTrue(s2.all().isEmpty())
        assertNotNull(s2.lastLoadProblem)
        assertTrue(dir.list()!!.any { it.startsWith("hosts.json.corrupt-") })
        s2.save(h("n", "new")) // usable again
        assertEquals(1, HostStore(f, direct, clock).all().size)
    }

    @Test
    fun newerSchemaIsReadOnlyAndUntouched() {
        val f = File(dir, "hosts.json")
        val text = "{\"schema\":9,\"kind\":\"consolu.hosts\",\"items\":[]}"
        f.writeText(text)
        val s = HostStore(f, direct, clock)
        assertTrue(s.all().isEmpty())
        assertNotNull(s.readOnlyReason)
        try { s.save(h("a", "x")); fail() } catch (e: StoreReadOnlyException) { /* ok */ }
        assertEquals(text, f.readText())
    }

    @Test
    fun failedWriteRollsBack() {
        val sub = File(dir, "sub").apply { mkdirs() }
        val f = File(sub, "hosts.json")
        val s = HostStore(f, direct, clock)
        s.save(h("a", "x"))
        sub.setWritable(false)
        try {
            if (sub.canWrite()) return // running as root: permission can't be revoked, skip
            try { s.save(h("b", "y")); fail() } catch (e: Exception) { /* ok */ }
            assertEquals(listOf("a"), s.all().map { it.id })
        } finally {
            sub.setWritable(true)
        }
    }
}

class KnownHostsStoreTest : TempDirTest() {
    private val blobA = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { it.toByte() }
    private val blobB = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { (it * 3).toByte() }

    @Test
    fun newMatchChanged() {
        val s = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        assertEquals(HostKeyCheck.New, s.check("box:22", "ssh-ed25519", blobA))
        val k = s.trust("box:22", "ssh-ed25519", blobA, "box")
        assertEquals(KnownHostsStore.fingerprintOf(blobA), k.fingerprint)
        assertTrue(s.check("box:22", "ssh-ed25519", blobA) is HostKeyCheck.Match)
        val c = s.check("box:22", "ssh-ed25519", blobB)
        assertTrue(c is HostKeyCheck.Changed)
        c as HostKeyCheck.Changed
        assertEquals(KnownHostsStore.fingerprintOf(blobB), c.presentedFingerprint)
        assertEquals(k, c.known)
        // Different port = different identity
        assertEquals(HostKeyCheck.New, s.check("box:2222", "ssh-ed25519", blobA))
    }

    @Test
    fun fingerprintFormat() {
        val fp = KnownHostsStore.fingerprintOf(blobA)
        assertTrue(fp.startsWith("SHA256:"))
        assertEquals(7 + 43, fp.length) // 32 bytes → 43 base64 chars, no '=' padding
        assertFalse(fp.contains("="))
    }

    @Test
    fun touchThrottledTrustKeepsFirstSeenReplaceResets() {
        val f = File(dir, "known_hosts.json")
        val s = KnownHostsStore(f, direct, clock)
        s.trust("box:22", "ssh-ed25519", blobA, "box")
        now += 60_000; s.touch("box:22")
        assertEquals(1_000_000L, s.get("box:22")!!.lastSeen)
        now += 3_600_000; s.touch("box:22")
        assertEquals(now, s.get("box:22")!!.lastSeen)
        s.trust("box:22", "ssh-ed25519", blobA, "box")
        assertEquals(1_000_000L, s.get("box:22")!!.firstSeen)
        s.trust("box:22", "ssh-ed25519", blobB, "box")
        assertEquals(now, s.get("box:22")!!.firstSeen)
        assertEquals(s.all(), KnownHostsStore(f, direct, clock).all())
        assertTrue(s.forget("box:22"))
        assertEquals(HostKeyCheck.New, s.check("box:22", "ssh-ed25519", blobB))
    }
}

class SettingsAndCfStoreTest : TempDirTest() {
    @Test
    fun settingsUpdateNormalizePersist() {
        val f = File(dir, "settings.json")
        val s = SettingsStore(f, direct)
        var n = 0
        s.addListener(StoreListener { n++ })
        assertEquals(Theme.SYSTEM, s.get().theme)
        s.update { it.copy(theme = Theme.DARK, terminalFontSizeSp = 100f) }
        assertEquals(32f, s.get().terminalFontSizeSp, 0f)
        s.update { it } // no-op
        assertEquals(1, n)
        assertEquals(Theme.DARK, SettingsStore(f, direct).get().theme)
        f.writeText("garbage")
        val bad = SettingsStore(f, direct)
        assertEquals(Theme.SYSTEM, bad.get().theme)
        assertNotNull(bad.lastLoadProblem)
    }

    @Test
    fun cfIdentities() {
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val s = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val jwt = "aaa.bbb.ccc".toByteArray()
        val b1 = s.saveBrowserToken("SSH.Example.com", jwt, "me@example.com", 2_000_000L)
        assertTrue("jwt input zeroed", jwt.all { it == 0.toByte() })
        assertEquals("ssh.example.com", b1.accessHostname)
        assertEquals(b1.id, s.browserFor("ssh.example.COM")!!.id)
        assertEquals("aaa.bbb.ccc", s.useSecret(b1) { String(it) })
        now += 1
        val b2 = s.saveBrowserToken("ssh.example.com", "ddd.eee.fff".toByteArray(), null, 3_000_000L)
        assertEquals(b1.id, b2.id); assertEquals(b1.vaultRef, b2.vaultRef); assertEquals("me@example.com", b2.email)
        assertEquals("ddd.eee.fff", s.useSecret(b2) { String(it) })
        assertEquals(1, vault.list().size)

        val id = "abcdef0123456789.access".toCharArray()
        val secret = "s3cr3t-Value_ok=".toCharArray()
        val t = s.addServiceToken("CI", "ssh.example.com", id, secret)
        assertTrue(id.all { it == '\u0000' } && secret.all { it == '\u0000' })
        assertEquals(CfIdentityKind.SERVICE_TOKEN, t.kind)
        assertEquals("abcdef01…", t.clientIdHint)
        val json = s.useSecret(t) { String(it) }
        assertEquals("{\"client_id\":\"abcdef0123456789.access\",\"client_secret\":\"s3cr3t-Value_ok=\"}", json)
        assertFalse(File(dir, "cf_identities.json").readText().contains("s3cr3t"))
        assertEquals(listOf(t.id), s.serviceTokens().map { it.id })
        try { s.addServiceToken("bad", "h", "a\"b".toCharArray(), "x".toCharArray()); fail() } catch (e: IllegalArgumentException) { /* ok */ }
        assertTrue(s.delete(t.id))
        assertFalse(vault.contains(t.vaultRef))
        assertTrue(b2.isExpired(3_000_000L))
        assertFalse(b2.isExpired(1_000_000L))
    }

    @Test
    fun serviceTokensDedupeByClientIdAndKeepTheUntypedHalf() {
        // BUG-07 + NIT-12 (lane polish).
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val s = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        fun json(c: com.lulabs.consolu.core.model.CfIdentity) = s.useSecret(c) { String(it) }
        val none: (com.lulabs.consolu.core.model.CfIdentity) -> List<String> = { emptyList() }
        val a = s.saveServiceToken("A", "ssh.example.com", "abcdef0123456789.access".toCharArray(), "first-Secret".toCharArray(), keep = null, otherHosts = none).saved()
        assertEquals("{\"client_id\":\"abcdef0123456789.access\",\"client_secret\":\"first-Secret\"}", json(a))
        assertEquals("abcdef01…", a.clientIdHint)
        // Same Client ID again (a host copy re-typed, or a second host on the same token): reused, no duplicate.
        val typedId = " abcdef0123456789.access\n".toCharArray()
        val typedSecret = "first-Secret".toCharArray()
        val a2 = s.saveServiceToken("A copy", "ssh.example.com", typedId, typedSecret, keep = null, otherHosts = none).saved()
        assertTrue("typed input zeroed", typedId.all { it == '\u0000' } && typedSecret.all { it == '\u0000' })
        assertEquals(a.id, a2.id)
        assertEquals(1, s.serviceTokens().size)
        assertEquals(1, vault.list().size)
        // Only the secret typed (rotation): the ID is kept, the same identity + Vault item get the new secret.
        now += 5
        val a3 = s.saveServiceToken("A", "ssh.example.com", null, "rotated-Secret2".toCharArray(), keep = a2, otherHosts = none).saved()
        assertEquals(a.id, a3.id); assertEquals(a.vaultRef, a3.vaultRef)
        assertEquals("{\"client_id\":\"abcdef0123456789.access\",\"client_secret\":\"rotated-Secret2\"}", json(a3))
        assertEquals(1, s.serviceTokens().size)
        // Nothing typed: the kept token as is.
        assertEquals(a.id, s.saveServiceToken("A", "ssh.example.com", null, "  ".toCharArray(), keep = a3, otherHosts = none).saved().id)
        // NIT-D1 (conn-fix 0.2): only a NEW ID typed → SecretRequired, nothing written (it would have paired the new ID
        // with the old secret). Re-typing the SAME ID (any whitespace) with no secret still keeps the saved token.
        val vaultBefore = vault.list().size
        val newIdOnly = "abcdef01ZZZZ.access".toCharArray()
        try {
            s.saveServiceToken("B", "ssh.example.com", newIdOnly, null, keep = a3, otherHosts = none)
            fail("new Client ID + blank secret must need the secret")
        } catch (_: CfIdentityStore.SecretRequired) {}
        assertTrue("typed input zeroed on refusal", newIdOnly.all { it == '\u0000' })
        assertEquals(1, s.serviceTokens().size); assertEquals(vaultBefore, vault.list().size)
        assertEquals("{\"client_id\":\"abcdef0123456789.access\",\"client_secret\":\"rotated-Secret2\"}", json(a3))
        assertEquals(a.id, s.saveServiceToken("A", "ssh.example.com", "\tabcdef0123456789.access ".toCharArray(), null, keep = a3, otherHosts = none).saved().id)
        assertTrue(s.isSameClientId(a3, " abcdef0123456789.access\n".toCharArray()))
        assertFalse(s.isSameClientId(a3, "abcdef01ZZZZ.access".toCharArray()))
        // A NEW ID with its secret: a new identity; the old one stays (the caller deletes it if unused).
        val b = s.saveServiceToken("B", "ssh.example.com", "abcdef01ZZZZ.access".toCharArray(), "rotated-Secret2".toCharArray(), keep = a3, otherHosts = none).saved()
        assertTrue(b.id != a.id)
        assertEquals("abcdef01…", b.clientIdHint) // same 8-char hint, different token: told apart by the full ID
        assertEquals("{\"client_id\":\"abcdef01ZZZZ.access\",\"client_secret\":\"rotated-Secret2\"}", json(b))
        assertEquals(2, s.serviceTokens().size)
        assertEquals(b.id, s.findServiceToken("abcdef01ZZZZ.access".toCharArray())!!.id)
        assertEquals(a.id, s.findServiceToken("abcdef0123456789.access".toCharArray())!!.id)
        assertNull(s.findServiceToken("abcdef01".toCharArray()))
        val b2 = s.saveServiceToken("B", "ssh.example.com", null, "b-Only-Secret".toCharArray(), keep = b, otherHosts = none).saved()
        assertEquals(b.id, b2.id)
        // NIT-D1 case 2: only another saved identity's ID typed (no secret) → SecretRequired too (Test would have sent
        // B's secret with A's ID). With A's secret typed: A is reused, nothing rewritten, B's secret untouched.
        try {
            s.saveServiceToken("A", "ssh.example.com", "abcdef0123456789.access".toCharArray(), null, keep = b2, otherHosts = none)
            fail("another identity's Client ID + blank secret must need the secret")
        } catch (_: CfIdentityStore.SecretRequired) {}
        val back = s.saveServiceToken("A", "ssh.example.com", "abcdef0123456789.access".toCharArray(), "rotated-Secret2".toCharArray(), keep = b2, otherHosts = none).saved()
        assertEquals(a.id, back.id)
        assertEquals("{\"client_id\":\"abcdef0123456789.access\",\"client_secret\":\"rotated-Secret2\"}", json(back))
        // A new token with a half missing and nothing to keep: refused.
        try { s.saveServiceToken("C", "h", "newid".toCharArray(), null, keep = null, otherHosts = none).saved(); fail() } catch (e: IllegalArgumentException) { /* ok */ }
        try { s.saveServiceToken("C", "h", null, "x".toCharArray(), keep = null, otherHosts = none).saved(); fail() } catch (e: IllegalArgumentException) { /* ok */ }
        assertEquals(2, s.serviceTokens().size)
        assertFalse(File(dir, "cf_identities.json").readText().contains("Secret"))
    }

    private fun ServiceTokenSave.saved() = (this as ServiceTokenSave.Saved).identity

    /**
     * SHOULD-D1 (security delta review, lane sec-fix): reusing a Client ID never silently overwrites the secret other
     * hosts rely on. Same secret → reused, no Vault write; different secret + other hosts → nothing written until the
     * user picks "Update for all" or "Save as a separate identity"; no other host → replaced in place.
     */
    @Test
    fun sharedClientIdNeverSilentlyOverwritesTheSecret() {
        val cipher = SoftwareVaultCipher()
        val vaultFile = File(dir, "vault.json")
        val vault = Vault(vaultFile, cipher, direct, clock)
        val s = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        fun json(c: com.lulabs.consolu.core.model.CfIdentity) = s.useSecret(c) { String(it) }
        val cid = "0123456789abcdef0123456789abcdef.access"
        // Identity X, used by hosts web-1 and db (as HostStore.usingServiceToken would report them).
        val users = HashMap<String, List<String>>()
        val x = s.saveServiceToken("web-1", "ssh.example.com", cid.toCharArray(), "good-Secret1".toCharArray(), keep = null,
            otherHosts = { emptyList() }).saved()
        users[x.id] = listOf("web-1", "db")
        val others: (com.lulabs.consolu.core.model.CfIdentity) -> List<String> = { c -> users[c.id] ?: emptyList() }

        // (1) A new host types the same Client ID + the SAME secret: reused, no Vault write at all.
        now += 10
        var seals = cipher.seals
        val vaultBytes = vaultFile.readBytes()
        val typedId = cid.toCharArray(); val typedSecret = " good-Secret1 ".toCharArray()
        val same = s.saveServiceToken("new", "ssh.example.com", typedId, typedSecret, keep = null, otherHosts = others).saved()
        assertEquals(x.id, same.id)
        assertEquals(x.updatedAt, same.updatedAt)
        assertEquals("no seal", seals, cipher.seals)
        assertArrayEquals("vault file unchanged", vaultBytes, vaultFile.readBytes())
        assertTrue("typed input zeroed", typedId.all { it == '\u0000' } && typedSecret.all { it == '\u0000' })
        assertEquals(1, s.serviceTokens().size)

        // (2) A new host types the same Client ID + a DIFFERENT secret: nothing written, the caller must ask.
        seals = cipher.seals
        val ask = s.saveServiceToken("new", "ssh.example.com", cid.toCharArray(), "typo-Secret2".toCharArray(), keep = null,
            otherHosts = others)
        assertTrue(ask is ServiceTokenSave.NeedsChoice)
        ask as ServiceTokenSave.NeedsChoice
        assertEquals(x.id, ask.identity.id)
        assertEquals(listOf("web-1", "db"), ask.otherHosts)
        assertEquals("no seal on ASK", seals, cipher.seals)
        assertArrayEquals("vault file unchanged on ASK", vaultBytes, vaultFile.readBytes())
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"good-Secret1\"}", json(x))

        // (3) ... and picks "Save as a separate identity": two identities, the shared one intact.
        val sep = s.saveServiceToken("new", "ssh.example.com", cid.toCharArray(), "typo-Secret2".toCharArray(), keep = null,
            otherHosts = others, choice = SharedSecretChoice.SEPARATE).saved()
        assertTrue(sep.id != x.id && sep.vaultRef != x.vaultRef)
        assertEquals(2, s.serviceTokens().size)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"good-Secret1\"}", json(s.get(x.id)!!))
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"typo-Secret2\"}", json(sep))
        // Saving that host again with its own (separate) secret reuses ITS identity, not the shared one.
        assertEquals(sep.id, s.saveServiceToken("new", "ssh.example.com", cid.toCharArray(), "typo-Secret2".toCharArray(), keep = sep,
            otherHosts = others).saved().id)
        // A third host typing the shared secret still gets the shared identity.
        assertEquals(x.id, s.saveServiceToken("third", "ssh.example.com", cid.toCharArray(), "good-Secret1".toCharArray(), keep = null,
            otherHosts = others).saved().id)

        // (4) Different secret + "Update for all N hosts": the shared identity's secret is replaced in place.
        now += 10
        val upd = s.saveServiceToken("new", "ssh.example.com", cid.toCharArray(), "rotated-Secret3".toCharArray(), keep = null,
            otherHosts = others, choice = SharedSecretChoice.UPDATE_ALL).saved()
        assertEquals(x.id, upd.id); assertEquals(x.vaultRef, upd.vaultRef)
        assertEquals(now, upd.updatedAt)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"rotated-Secret3\"}", json(s.get(x.id)!!))
        assertEquals("separate copy untouched", "{\"client_id\":\"$cid\",\"client_secret\":\"typo-Secret2\"}", json(s.get(sep.id)!!))

        // (5) Rotation on a host that shares its identity (editing web-1, only the secret typed): asks too.
        val usersOfX = listOf("db") // web-1 itself is excluded by the caller
        val rot = s.saveServiceToken("web-1", "ssh.example.com", null, "rotated-Secret4".toCharArray(), keep = s.get(x.id),
            otherHosts = { c -> if (c.id == x.id) usersOfX else emptyList() })
        assertTrue(rot is ServiceTokenSave.NeedsChoice)
        assertEquals(listOf("db"), (rot as ServiceTokenSave.NeedsChoice).otherHosts)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"rotated-Secret3\"}", json(s.get(x.id)!!))

        // (6) An identity no other host uses: a different secret replaces it with no question.
        val solo = s.saveServiceToken("solo", "ssh.example.com", "fedcba9876543210.access".toCharArray(), "solo-Secret1".toCharArray(),
            keep = null, otherHosts = others).saved()
        val solo2 = s.saveServiceToken("solo", "ssh.example.com", null, "solo-Secret2".toCharArray(), keep = solo,
            otherHosts = others).saved()
        assertEquals(solo.id, solo2.id); assertEquals(solo.vaultRef, solo2.vaultRef)
        assertEquals("{\"client_id\":\"fedcba9876543210.access\",\"client_secret\":\"solo-Secret2\"}", json(solo2))
        assertEquals(3, s.serviceTokens().size)
        assertFalse(File(dir, "cf_identities.json").readText().contains("Secret"))
    }

    /**
     * RC3-13 (fix4-flow): on RC3 (built before SHOULD-D1) editing host A with ONLY the Client secret typed (Client ID left
     * blank = "keep the stored one") silently changed the identity host B also uses. The blank-ID path must ask exactly
     * like the typed-ID path. Mirrors HostEditActivity.save's token step: keep = the host's current identity, Client ID
     * null, otherHosts = HostStore.usingServiceToken minus the host being saved.
     */
    @Test
    fun secretOnlyEditOfSharedIdentityAsksLikeTypedId() {
        val cipher = SoftwareVaultCipher()
        val vaultFile = File(dir, "vault.json")
        val vault = Vault(vaultFile, cipher, direct, clock)
        val s = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        fun json(id: String) = s.useSecret(s.get(id)!!) { String(it) }
        val cid = "0123456789abcdef0123456789abcdef.access"
        val shared = s.saveServiceToken("Test A", "ssh.example.com", cid.toCharArray(), "first-Secret1".toCharArray(), keep = null,
            otherHosts = { emptyList() }).saved()
        fun onToken(id: String, name: String, tok: String) = hosts.save(Host(id = id, name = name, hostname = "box", username = "u",
            route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken(tok))))
        val a = onToken("a", "Test A access pw", shared.id)
        onToken("b", "Test B access key", shared.id)
        // HostEditActivity.save: users = usingServiceToken(c.id) minus the edited host, as display names.
        fun usersFor(editing: Host) = { c: com.lulabs.consolu.core.model.CfIdentity ->
            hosts.usingServiceToken(c.id).filter { it.id != editing.id }.map { it.displayName } }
        fun keepOf(h: Host) = ((h.route as Route.CloudflareAccess).auth as AccessAuth.ServiceToken).let { s.get(it.tokenRef) }

        // Typed-ID reference: Client ID + a different secret → NeedsChoice naming host B.
        val typed = s.saveServiceToken("Test A access pw", "ssh.example.com", cid.toCharArray(), "second-Secret2".toCharArray(),
            keep = keepOf(a), otherHosts = usersFor(a))
        assertTrue("typed ID asks", typed is ServiceTokenSave.NeedsChoice)

        // (1) Blank ID, secret only, ASK → the same question, nothing written (no seal, vault file byte-equal).
        val seals = cipher.seals
        val bytes = vaultFile.readBytes()
        val secretOnly = "second-Secret2".toCharArray()
        val ask = s.saveServiceToken("Test A access pw", "ssh.example.com", null, secretOnly, keep = keepOf(a), otherHosts = usersFor(a))
        assertTrue("secret-only edit asks", ask is ServiceTokenSave.NeedsChoice)
        ask as ServiceTokenSave.NeedsChoice
        typed as ServiceTokenSave.NeedsChoice
        assertEquals(shared.id, ask.identity.id)
        assertEquals(typed.identity.id, ask.identity.id)
        assertEquals(listOf("Test B access key"), ask.otherHosts)
        assertEquals(typed.otherHosts, ask.otherHosts)
        assertEquals("no seal on ASK", seals, cipher.seals)
        assertArrayEquals("vault file unchanged on ASK", bytes, vaultFile.readBytes())
        assertTrue("typed secret zeroed", secretOnly.all { it == '\u0000' })
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"first-Secret1\"}", json(shared.id))

        // (2) Blank ID + "Save as a separate identity" → a new identity with the KEPT Client ID; host B's untouched.
        val sep = s.saveServiceToken("Test A access pw", "ssh.example.com", null, "second-Secret2".toCharArray(), keep = keepOf(a),
            otherHosts = usersFor(a), choice = SharedSecretChoice.SEPARATE).saved()
        assertTrue(sep.id != shared.id && sep.vaultRef != shared.vaultRef)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"second-Secret2\"}", json(sep.id))
        assertEquals("shared identity untouched", "{\"client_id\":\"$cid\",\"client_secret\":\"first-Secret1\"}", json(shared.id))
        val a2 = onToken("a", "Test A access pw", sep.id)
        assertEquals(listOf("b"), hosts.usingServiceToken(shared.id).map { it.id })
        // Host A again, blank ID + its own new secret: its identity has no other user → replaced in place, no question.
        val again = s.saveServiceToken("Test A access pw", "ssh.example.com", null, "third-Secret3".toCharArray(), keep = keepOf(a2),
            otherHosts = usersFor(a2)).saved()
        assertEquals(sep.id, again.id)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"third-Secret3\"}", json(sep.id))
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"first-Secret1\"}", json(shared.id))

        // (3) Host A back on the shared identity; host B edits it with a blank ID + a new secret and picks "Update for all
        // 2 hosts" (the dialog's choice from the blank-ID path): replaced in place, for both hosts.
        onToken("a", "Test A access pw", shared.id)
        val b = hosts.get("b")!!
        val upd = s.saveServiceToken("Test B access key", "ssh.example.com", null, "rotated-Secret4".toCharArray(), keep = keepOf(b),
            otherHosts = usersFor(b), choice = SharedSecretChoice.UPDATE_ALL).saved()
        assertEquals(shared.id, upd.id); assertEquals(shared.vaultRef, upd.vaultRef)
        assertEquals("{\"client_id\":\"$cid\",\"client_secret\":\"rotated-Secret4\"}", json(shared.id))
        assertEquals(listOf("a", "b"), hosts.usingServiceToken(shared.id).map { it.id }.sorted())

        // (4) Blank ID + the SAME secret as stored → reused, nothing written, no question.
        val seals2 = cipher.seals
        val bytes2 = vaultFile.readBytes()
        val same = s.saveServiceToken("Test B access key", "ssh.example.com", null, "rotated-Secret4".toCharArray(), keep = keepOf(b),
            otherHosts = usersFor(b)).saved()
        assertEquals(shared.id, same.id)
        assertEquals(seals2, cipher.seals)
        assertArrayEquals(bytes2, vaultFile.readBytes())
        // (5) Both halves blank (nothing typed) → the kept identity, nothing written.
        assertEquals(shared.id, s.saveServiceToken("Test B access key", "ssh.example.com", null, null, keep = keepOf(b),
            otherHosts = usersFor(b)).saved().id)
        assertEquals(seals2, cipher.seals)
    }

    /** NIT-D2 (lane sec-fix): token values are ASCII [A-Za-z0-9._-=+/] only — tokenField reads them back as ASCII. */
    @Test
    fun serviceTokenCharactersAreAsciiOnly() {
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val s = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val ok = s.addServiceToken("ok", "h", "AZaz09._-=+/.access".toCharArray(), "AZaz09._-=+/".toCharArray())
        assertEquals("{\"client_id\":\"AZaz09._-=+/.access\",\"client_secret\":\"AZaz09._-=+/\"}", s.useSecret(ok) { String(it) })
        // Letters/digits that Char.isLetterOrDigit accepts but aren't ASCII: refused (no String of the value in the message).
        for (bad in listOf("abc\u00e9def", "abc\u4e2ddef", "12\uff13", "abc\u0430", "a b", "a\"b", "a\\b")) {
            for (asId in listOf(true, false)) {
                val id = (if (asId) bad else "abcdef0123456789.access").toCharArray()
                val sec = (if (asId) "fine-Secret" else bad).toCharArray()
                try {
                    s.addServiceToken("bad", "h", id, sec); fail("accepted ${if (asId) "id" else "secret"} #${bad.length}")
                } catch (e: IllegalArgumentException) {
                    assertFalse(e.message!!.contains(bad))
                }
                try {
                    s.saveServiceToken("bad", "h", (if (asId) bad else "abcdef0123456789.access").toCharArray(),
                        (if (asId) "fine-Secret" else bad).toCharArray(), keep = null, otherHosts = { emptyList() })
                    fail("saveServiceToken accepted #${bad.length}")
                } catch (e: IllegalArgumentException) { /* ok */ }
            }
        }
        assertEquals(1, s.serviceTokens().size)
        assertEquals(1, vault.list().size)
    }

    @Test
    fun jwtClaims() {
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        val payload = enc.encodeToString("{\"email\":\"me@example.com\",\"exp\":1800000000}".toByteArray())
        val c = JwtClaims.read("e30.$payload.sig")!!
        assertEquals("me@example.com", c.email)
        assertEquals(1_800_000_000_000L, c.expiresAtMs)
        assertNull(JwtClaims.read("not-a-jwt"))
    }
}
