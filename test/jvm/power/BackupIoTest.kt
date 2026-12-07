package com.lulabs.consolu.power

import com.lulabs.consolu.core.keys.KeyImportResult
import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.core.power.BackupCodec
import com.lulabs.consolu.core.power.BackupKdfParams
import com.lulabs.consolu.data.BackupConflictReason
import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.BackupPayloadException
import com.lulabs.consolu.data.BackupProject
import com.lulabs.consolu.data.BackupProjects
import com.lulabs.consolu.data.BackupRecordKind
import com.lulabs.consolu.data.ProjectsPort
import com.lulabs.consolu.data.SecretFallback
import com.lulabs.consolu.data.VaultKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * data/BackupIo (P-8): payload export / preview / apply against real stores + Vault on two "phones". All values are
 * synthetic (example.com names, made-up passwords / token values); keys are generated fresh.
 */
class BackupIoTest : PowerTempDir() {
    private val password = "hunter2-synthetic-pw"  // gitleaks:allow (synthetic test value / parser string)
    private val clientId = "AbCdEf0123456789.access"
    private val clientSecret = "s3cr3tVALUE0123456789abcdef"
    private val jwt = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJzeW50aGV0aWMtdGVzdCJ9.c3ludGhldGljLXNpZw"  // gitleaks:allow trufflehog:ignore (synthetic test value / parser string)

    /** Phone A with one of everything. */
    private inner class Seeded(val cipher: PowerVaultCipher = PowerVaultCipher()) {
        val s = PowerStores(File(dir, "a"), direct, cipher)
        val privateKey: ByteArray
        val key: KeyEntry
        val pwRef: String
        val token: CfIdentity
        val hosts: List<Host>
        val known = KnownHost("web.example.com:22", "ssh-ed25519", "SHA256:knownhostfp", "AAAAC3NzaC1lZDI1NTE5AAAAIA", 1L, 2L, "web")
        val snippet = Snippet("s1", "restart", "sudo systemctl restart {{svc:nginx}}", listOf("h1"), sendEnter = false, createdAt = 1L, updatedAt = 2L)

        init {
            val m = SshKeys.generate(KeyType.ED25519, "test@consolu")
            privateKey = m.privateOpenSsh.copyOf()
            key = s.keys.add(m, "laptop", "generated", false)
            pwRef = s.vault.putChars(VaultKind.PASSWORD, password.toCharArray(), label = "db password")
            token = s.cfIdentities.addServiceToken("ci token", "ssh.example.com", clientId.toCharArray(), clientSecret.toCharArray())
            s.cfIdentities.saveBrowserToken("browser.example.com", jwt.toByteArray(), "user@example.com", 4_000_000_000L)
            hosts = listOf(
                Host(id = "h1", name = "web", hostname = "web.example.com", username = "alice", auth = HostAuth.Key(key.id),
                    group = "servers", tags = listOf("prod"), keepAliveSec = 30, createdAt = 5L, updatedAt = 6L),
                Host(id = "h2", name = "db", hostname = "db.example.net", port = 2222, username = "bob", auth = HostAuth.Password(pwRef)),
                Host(id = "h3", name = "cf", hostname = "internal.example.com", username = "carol",
                    route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken(token.id))),
                Host(id = "h4", name = "inner", hostname = "192.0.2.5", username = "dave", route = Route.Jump(listOf("h1")),
                    forwards = listOf(ForwardSpec("f1", ForwardKind.LOCAL, 8080, "localhost", 80, "web", true), ForwardSpec("f2", ForwardKind.DYNAMIC, 1080))),
                // A host NAMED like a secret field: the payload scrubber must leave it alone.
                Host(id = "h5", name = "secret_b64", hostname = "browser.example.com", username = "eve",
                    route = Route.CloudflareAccess("browser.example.com", AccessAuth.BrowserSignIn)),
            )
            s.hosts.upsertAll(hosts)
            s.knownHosts.upsertAll(listOf(known))
            s.snippets.upsertAll(listOf(snippet))
            s.settings.update { it.copy(theme = Theme.DARK, keepAliveSecDefault = 45) }
        }
    }

    private fun phone(name: String) = PowerStores(File(dir, name), direct)
    private fun b64(s: String) = Base64.getEncoder().encode(s.toByteArray(Charsets.UTF_8))
    private fun b64(b: ByteArray) = Base64.getEncoder().encode(b)

    private fun has(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        outer@ for (i in 0..hay.size - needle.size) {
            for (k in needle.indices) if (hay[i + k] != needle[k]) continue@outer
            return true
        }
        return false
    }

    private fun bytes(st: PowerStores, ref: String): ByteArray = st.vault.use(ref) { it.copyOf() }

    @Test fun roundTripEveryRecordKindThroughTheEncryptedFile() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = true)
        assertEquals(0, a.s.io.lastExportUnreadable)
        val pass = "a long test passphrase".toCharArray()
        val file = BackupCodec.encryptWith(payload, pass, 1L, "0.4.0", SecureRandom(), BackupKdfParams(64, 1, 1))
        val back = BackupCodec.decrypt(file, pass)
        assertArrayEquals(payload, back)

        val b = phone("b")
        val res = b.io.apply(back, replaceExisting = false)
        assertEquals(5, res.added(BackupRecordKind.HOST))
        assertEquals(1, res.added(BackupRecordKind.KEY))
        assertEquals(1, res.added(BackupRecordKind.PASSWORD))
        assertEquals(1, res.added(BackupRecordKind.SERVICE_TOKEN))
        assertEquals(1, res.added(BackupRecordKind.KNOWN_HOST))
        assertEquals(1, res.added(BackupRecordKind.SNIPPET))
        assertEquals(1, res.replaced(BackupRecordKind.SETTINGS))
        assertTrue(res.settingsApplied)
        assertTrue(res.hostFallbacks.isEmpty())

        // Hosts: identical, except the saved password's Vault ref (always a new ref on this phone).
        for (id in listOf("h1", "h3", "h4", "h5")) assertEquals(id, a.hosts.first { it.id == id }, b.hosts.get(id))
        val h2 = b.hosts.get("h2")!!
        val newPw = (h2.auth as HostAuth.Password).secretRef
        assertEquals(a.hosts[1].copy(auth = HostAuth.Password(newPw)), h2)
        assertEquals(password, String(bytes(b, newPw), Charsets.UTF_8))
        assertEquals(VaultKind.PASSWORD, b.vault.info(newPw)!!.kind)
        // Key: same entry, new Vault ref, identical private bytes.
        val bk = b.keys.get(a.key.id)!!
        assertEquals(a.key.copy(vaultRef = bk.vaultRef), bk)
        assertArrayEquals(a.privateKey, bytes(b, bk.vaultRef))
        // Service token: same identity id, both values in the Vault item.
        val bt = b.cfIdentities.get(a.token.id)!!
        assertEquals(CfIdentityKind.SERVICE_TOKEN, bt.kind)
        assertEquals(a.token.label, bt.label)
        val blob = String(bytes(b, bt.vaultRef), Charsets.UTF_8)
        assertTrue(blob.contains(clientId) && blob.contains(clientSecret))
        assertEquals(bt, b.cfIdentities.findServiceToken(clientId.toCharArray()))
        // The browser sign-in token never travels.
        assertTrue(b.cfIdentities.all().none { it.kind == CfIdentityKind.BROWSER })
        assertTrue(b.vault.list().none { it.kind == VaultKind.ACCESS_APP_TOKEN })
        // The rest.
        assertEquals(listOf(a.known), b.knownHosts.all())
        assertEquals(listOf(a.snippet), b.snippets.all())
        assertEquals(Theme.DARK, b.settings.get().theme)
        assertEquals(45, b.settings.get().keepAliveSecDefault)
        assertEquals(3, b.vault.list().size) // key + password + token, nothing else
    }

    @Test fun withoutSecretsNoSecretBytesAnywhereInThePayload() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = false)
        val needles = mapOf(
            "private key" to a.privateKey, "private key b64" to b64(a.privateKey),
            "password" to password.toByteArray(), "password b64" to b64(password),
            "client id" to clientId.toByteArray(), "client id b64" to b64(clientId),
            "client secret" to clientSecret.toByteArray(), "client secret b64" to b64(clientSecret),
            "jwt" to jwt.toByteArray(), "jwt b64" to b64(jwt),
        )
        for ((what, n) in needles) assertFalse("payload without secrets holds the $what", has(payload, n))
        val text = String(payload, Charsets.UTF_8)
        assertTrue(text.contains("\"secrets\":false"))
        assertTrue(text.contains("\"keys\":[]") && text.contains("\"passwords\":[]") && text.contains("\"service_tokens\":[]"))
        assertEquals(3, a.s.io.summary(includeSecrets = false).hostsWithoutSecret)

        val b = phone("b")
        val pv = b.io.preview(payload)
        assertEquals(5, pv.summary.hosts)
        assertEquals(0, pv.summary.keys + pv.summary.passwords + pv.summary.serviceTokens)
        assertFalse(pv.summary.includesSecrets)
        assertEquals(3, pv.summary.hostsWithoutSecret)
        val res = b.io.apply(payload, replaceExisting = false)
        assertEquals(
            mapOf("h1" to SecretFallback.KEY_MISSING, "h2" to SecretFallback.PASSWORD_MISSING, "h3" to SecretFallback.SERVICE_TOKEN_MISSING),
            res.hostFallbacks,
        )
        assertEquals(HostAuth.AskEveryTime, b.hosts.get("h1")!!.auth)
        assertEquals(HostAuth.AskEveryTime, b.hosts.get("h2")!!.auth)
        assertEquals(Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn), b.hosts.get("h3")!!.route)
        assertEquals(a.hosts[3], b.hosts.get("h4")) // jump route + forwards unchanged
        assertTrue(b.vault.list().isEmpty())
    }

    @Test fun withSecretsCarriesThemOnlyAsBase64AndNeverTheBrowserToken() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = true)
        assertTrue(has(payload, b64(a.privateKey)))
        assertTrue(has(payload, b64(password)))
        assertTrue(has(payload, b64(clientId)) && has(payload, b64(clientSecret)))
        assertFalse(has(payload, password.toByteArray()))
        assertFalse(has(payload, clientSecret.toByteArray()))
        assertFalse(has(payload, jwt.toByteArray()))
        assertFalse(has(payload, b64(jwt)))
        assertFalse(String(payload, Charsets.UTF_8).contains("consolu-secret-")) // every placeholder was spliced
        val sum = a.s.io.summary(includeSecrets = true)
        assertEquals(1, sum.keys); assertEquals(1, sum.passwords); assertEquals(1, sum.serviceTokens)
        assertTrue(sum.includesSecrets)
        assertEquals(0, sum.hostsWithoutSecret)
    }

    @Test fun previewConflicts() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = true)
        val b = phone("b")
        assertTrue(b.io.preview(payload).conflicts.isEmpty())
        b.io.apply(payload, replaceExisting = false)
        val c = b.io.preview(payload).conflicts
        assertEquals(5, c.count { it.kind == BackupRecordKind.HOST && it.reason == BackupConflictReason.SAME_ID })
        assertEquals(1, c.count { it.kind == BackupRecordKind.KEY && it.reason == BackupConflictReason.SAME_FINGERPRINT })
        assertEquals(1, c.count { it.kind == BackupRecordKind.SERVICE_TOKEN && it.reason == BackupConflictReason.SAME_ID })
        assertEquals(1, c.count { it.kind == BackupRecordKind.SNIPPET })
        assertEquals(0, c.count { it.kind == BackupRecordKind.KNOWN_HOST }) // same server key = no conflict
        assertEquals(8, c.size)
        // The same server id with a different key is a conflict.
        b.knownHosts.upsertAll(listOf(a.known.copy(fingerprint = "SHA256:other", publicKeyBase64 = "AAAAother")))
        val c2 = b.io.preview(payload).conflicts.filter { it.kind == BackupRecordKind.KNOWN_HOST }
        assertEquals(listOf(BackupConflictReason.DIFFERENT_HOST_KEY), c2.map { it.reason })
        assertEquals("web", c2.single().label)
        val pv = b.io.preview(payload)
        assertTrue("created is epoch seconds", pv.created in 1_700_000_000L..4_000_000_000L)
        assertEquals("0.4.0-test", pv.app)
    }

    @Test fun replaceExistingFalseKeepsLocalTrueOverwritesWithoutLeakingVaultItems() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = true)
        val b = phone("b")
        b.io.apply(payload, replaceExisting = false)
        b.hosts.upsertAll(listOf(b.hosts.get("h1")!!.copy(name = "renamed")))
        b.snippets.upsertAll(listOf(a.snippet.copy(body = "mine")))

        val keep = b.io.apply(payload, replaceExisting = false)
        assertEquals(5, keep.skipped(BackupRecordKind.HOST))
        assertEquals(0, keep.added(BackupRecordKind.HOST) + keep.replaced(BackupRecordKind.HOST))
        assertEquals("renamed", b.hosts.get("h1")!!.name)
        assertEquals("mine", b.snippets.get("s1")!!.body)
        assertEquals(1, keep.skipped(BackupRecordKind.KEY))
        assertEquals(1, keep.skipped(BackupRecordKind.SERVICE_TOKEN))
        assertEquals(1, keep.skipped(BackupRecordKind.SETTINGS))
        assertFalse(keep.settingsApplied)
        assertEquals(3, b.vault.list().size)
        assertEquals(1, b.keys.all().size)

        val over = b.io.apply(payload, replaceExisting = true)
        assertEquals(5, over.replaced(BackupRecordKind.HOST))
        assertEquals("web", b.hosts.get("h1")!!.name)
        assertEquals(a.snippet, b.snippets.get("s1"))
        assertEquals(1, over.replaced(BackupRecordKind.SERVICE_TOKEN))
        assertEquals(1, over.skipped(BackupRecordKind.KEY)) // same fingerprint: reused, never duplicated
        assertTrue(over.settingsApplied)
        // Old token / password items were deleted; still exactly key + password + token.
        assertEquals(3, b.vault.list().size)
        assertEquals(1, b.keys.all().size)
        assertEquals(1, b.cfIdentities.serviceTokens().size)
        val pwRef = (b.hosts.get("h2")!!.auth as HostAuth.Password).secretRef
        assertEquals(password, String(bytes(b, pwRef), Charsets.UTF_8))
        // Every host reference resolves.
        for (h in b.hosts.all()) {
            (h.auth as? HostAuth.Key)?.let { assertNotNull(b.keys.get(it.keyId)) }
            (h.auth as? HostAuth.Password)?.let { assertNotNull(b.vault.info(it.secretRef)) }
            ((h.route as? Route.CloudflareAccess)?.auth as? AccessAuth.ServiceToken)?.let { assertNotNull(b.cfIdentities.get(it.tokenRef)) }
        }
    }

    @Test fun keyWhosePrivatePartDoesNotMatchItsFingerprintIsSkipped() {
        val a = Seeded()
        val text = String(a.s.io.export(includeSecrets = true), Charsets.UTF_8)
        assertTrue(text.contains(a.key.fingerprint))
        val forged = text.replace(a.key.fingerprint, "SHA256:forgedFingerprintAAAAAAAAAAAAAAAAAAAAAAAAAA").toByteArray(Charsets.UTF_8)
        val b = phone("b")
        val res = b.io.apply(forged, replaceExisting = false)
        assertEquals(1, res.skipped(BackupRecordKind.KEY))
        assertNull(b.keys.get(a.key.id))
        assertEquals(SecretFallback.KEY_MISSING, res.hostFallbacks["h1"])
        assertTrue(b.vault.list().none { it.kind == VaultKind.PRIVATE_KEY })
    }

    @Test fun keyAlreadyOnThePhoneIsReused() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = true)
        val b = phone("b")
        // B already has the same key (same private bytes) under another id.
        val m = (SshKeys.import(a.privateKey.copyOf()) as? KeyImportResult.Ok)?.material
        assertNotNull("SshKeys.import of the generated key", m)
        val mine = b.keys.add(m!!, "already here", "imported", false)
        assertNotEquals(a.key.id, mine.id)
        val res = b.io.apply(payload, replaceExisting = false)
        assertEquals(1, res.skipped(BackupRecordKind.KEY))
        assertEquals(HostAuth.Key(mine.id), b.hosts.get("h1")!!.auth)
        assertEquals(1, b.keys.all().size)
    }

    @Test fun unreadableVaultItemsAreLeftOutAndCounted() {
        val a = Seeded()
        a.cipher.destroyKey() // e.g. the Keystore key was invalidated: every Vault item is unreadable
        val payload = a.s.io.export(includeSecrets = true)
        assertEquals(3, a.s.io.lastExportUnreadable)
        val text = String(payload, Charsets.UTF_8)
        assertTrue(text.contains("\"secrets\":false"))
        assertEquals(3, phone("b").io.preview(payload).summary.hostsWithoutSecret)
    }

    @Test fun badPayloadsAreRejectedBeforeAnyWrite() {
        val a = Seeded()
        val good = String(a.s.io.export(includeSecrets = true), Charsets.UTF_8)
        val b = phone("b")
        fun rejects(p: String, newer: Boolean = false) {
            try {
                b.io.apply(p.toByteArray(Charsets.UTF_8), replaceExisting = true)
                fail("accepted: ${p.take(60)}")
            } catch (e: BackupPayloadException) {
                assertEquals(newer, e.newer)
            }
            assertTrue(b.vault.list().isEmpty())
            assertTrue(b.hosts.all().isEmpty())
        }
        rejects("not json")
        rejects("[]")
        rejects(good.replaceFirst("\"v\":1", "\"v\":2"), newer = true)
        rejects(good.replaceFirst("\"kind\":\"consolu.backup\"", "\"kind\":\"other\""))
        rejects(good.replaceFirst("\"secret_b64\":\"", "\"secret_b64\":\"#0"))   // not base64
        rejects(good.replaceFirst("\"hosts\":[", "\"hosts\":[{\"id\":\"broken\"},"))   // a host without a hostname
        // Truncated JSON (an unterminated secret string).
        rejects(good.substring(0, good.indexOf("\"private_openssh_b64\":\"") + 30))
    }

    @Test fun scrubAndSpliceInternals() {
        val b = phone("b")
        val out = ArrayList<ByteArray>()
        val src = """{"name":"secret_b64","x":{"secret_b64" : "aGk\/"},"note":"\"secret_b64\":\"zz\""}""".toByteArray()
        val scrubbed = String(b.io.scrub(src, out), Charsets.UTF_8)
        assertEquals("""{"name":"secret_b64","x":{"secret_b64" : "#0"},"note":"\"secret_b64\":\"zz\""}""", scrubbed)
        assertEquals(1, out.size)
        assertArrayEquals(Base64.getDecoder().decode("aGk/"), out[0])
        // "P-x" has no index digits, so it is not a placeholder; the other two are replaced in place.
        val spliced = b.io.splice("[\"P-1\",\"P-x\",\"P-0\"]".toByteArray(), "P-".toByteArray(), listOf("AA".toByteArray(), "BBB".toByteArray()))
        assertEquals("[\"BBB\",\"P-x\",\"AA\"]", String(spliced))
        // Placeholder count must equal the secret count (export never emits a stray one).
        try {
            b.io.splice("[\"P-0\"]".toByteArray(), "P-".toByteArray(), listOf("AA".toByteArray(), "BBB".toByteArray()))
            fail("splice accepted 1 placeholder for 2 secrets")
        } catch (e: IllegalStateException) { /* expected */ }
    }

    // ---- secfix04: review-sec-0.4 B-1 / B-2 / B-5 ----

    @Test fun secfix04_b1_aTrustedServerKeyIsNeverReplacedByABackup() {
        val a = Seeded()
        val payload = a.s.io.export(includeSecrets = false)
        val b = phone("b")
        val mine = a.known.copy(fingerprint = "SHA256:other", publicKeyBase64 = "AAAAother")
        b.knownHosts.upsertAll(listOf(mine))
        for (replace in listOf(false, true)) {
            val r = b.io.apply(payload, replaceExisting = replace)
            assertEquals("replace=$replace", 1, r.serverKeysKept)
            assertEquals(0, r.replaced(BackupRecordKind.KNOWN_HOST))
            assertEquals(1, r.skipped(BackupRecordKind.KNOWN_HOST))
            assertEquals(mine, b.knownHosts.get(a.known.id))
        }
        // A server id the phone doesn't know is still added; the same key again is "nothing to do", not "kept".
        val c = phone("c")
        val r2 = c.io.apply(payload, replaceExisting = true)
        assertEquals(1, r2.added(BackupRecordKind.KNOWN_HOST))
        assertEquals(0, r2.serverKeysKept)
        val r3 = c.io.apply(payload, replaceExisting = true)
        assertEquals(0, r3.serverKeysKept)
        assertEquals(1, r3.skipped(BackupRecordKind.KNOWN_HOST))
        assertEquals(a.known, c.knownHosts.get(a.known.id))
    }

    @Test fun secfix04_b2_exportCountsWhatItActuallyWrote() {
        val a = Seeded()
        a.s.io.export(includeSecrets = true)
        val w = a.s.io.lastExportWritten!!
        assertEquals(listOf(5, 1, 1, 1, 1, 1, 0), listOf(w.hosts, w.keys, w.passwords, w.serviceTokens, w.knownHosts, w.snippets, w.hostsWithoutSecret))
        assertTrue(w.includesSecrets)
        // Every Vault item unreadable: the pre-export estimate still promises them; the export says what it really wrote.
        a.cipher.destroyKey()
        assertEquals(1, a.s.io.summary(includeSecrets = true).keys)
        a.s.io.export(includeSecrets = true)
        val w2 = a.s.io.lastExportWritten!!
        assertEquals(listOf(5, 0, 0, 0, 3), listOf(w2.hosts, w2.keys, w2.passwords, w2.serviceTokens, w2.hostsWithoutSecret))
        assertFalse(w2.includesSecrets)
        assertEquals(3, a.s.io.lastExportUnreadable)
        // Without secrets: nothing unreadable, hosts that need a secret are counted as such.
        a.s.io.export(includeSecrets = false)
        assertEquals(0, a.s.io.lastExportUnreadable)
        assertEquals(3, a.s.io.lastExportWritten!!.hostsWithoutSecret)
    }

    @Test fun secfix04_b5_invalidAndDuplicateRecordsAreSkippedAndCounted() {
        val a = phone("a")
        val dupFirst = Host(id = "g1", name = "first", hostname = "good.example.com", username = "u",
            forwards = listOf(
                ForwardSpec("fa", ForwardKind.LOCAL, 8022, "localhost", 22),
                ForwardSpec("fb", ForwardKind.LOCAL, 22, "localhost", 22), // bind port 22: below 1024
                ForwardSpec("fc", ForwardKind.DYNAMIC, 0), // port 0
                ForwardSpec("fd", ForwardKind.DYNAMIC, 8022), // same bind port as fa
            ))
        val dupSecond = dupFirst.copy(name = "second", forwards = emptyList())
        val badName = Host(id = "b1", name = "bad", hostname = "bad host!", username = "u")
        val noUser = Host(id = "b2", name = "nouser", hostname = "x.example.com", username = "")
        val selfJump = Host(id = "b3", name = "self", hostname = "y.example.com", username = "u", route = Route.Jump(listOf("b3")))
        val okSn = Snippet("s1", "ok", "uptime", emptyList(), sendEnter = true, createdAt = 1L, updatedAt = 1L)
        val bigSn = Snippet("s2", "big", "x".repeat(16 * 1024 + 1), emptyList(), sendEnter = true, createdAt = 1L, updatedAt = 1L)
        val emptySn = Snippet("s3", "", "ls", emptyList(), sendEnter = true, createdAt = 1L, updatedAt = 1L)
        var text = String(a.io.export(includeSecrets = false), Charsets.UTF_8)
        fun arr(items: List<Map<String, Any?>>) = items.joinToString(",") { com.lulabs.consolu.core.model.Json.write(it) }
        val hostsJson = arr(listOf(dupFirst, badName, noUser, selfJump, dupSecond).map(com.lulabs.consolu.core.model.ModelJson::hostToJson))
        val snJson = arr(listOf(okSn, bigSn, emptySn, okSn.copy(name = "dup")).map(com.lulabs.consolu.core.model.ModelJson::snippetToJson))
        assertTrue(text.contains("\"hosts\":[]") && text.contains("\"snippets\":[]"))
        text = text.replace("\"hosts\":[]", "\"hosts\":[$hostsJson]").replace("\"snippets\":[]", "\"snippets\":[$snJson]")
        val payload = text.toByteArray(Charsets.UTF_8)

        val b = phone("b")
        val pv = b.io.preview(payload)
        assertEquals(1, pv.summary.hosts)
        assertEquals(1, pv.summary.snippets)
        val r = b.io.apply(payload, replaceExisting = false)
        assertEquals(1, r.added(BackupRecordKind.HOST))
        assertEquals(3, r.invalid(BackupRecordKind.HOST))
        assertEquals(1, r.added(BackupRecordKind.SNIPPET))
        assertEquals(2, r.invalid(BackupRecordKind.SNIPPET))
        assertEquals(5, r.invalidTotal)
        assertEquals(3, r.forwardsDropped)
        val g = b.hosts.get("g1")!!
        assertEquals("first", g.name) // the first record with an id wins
        assertEquals(listOf("fa"), g.forwards.map { it.id })
        assertTrue(g.validate().isEmpty())
        assertNull(b.hosts.get("b1")); assertNull(b.hosts.get("b2")); assertNull(b.hosts.get("b3"))
        assertEquals("ok", b.snippets.get("s1")!!.name)
        assertNull(b.snippets.get("s2")); assertNull(b.snippets.get("s3"))
        // The pure helpers.
        assertEquals(listOf("a1", "b"), com.lulabs.consolu.data.BackupIo.firstPerId(listOf("a1", "b", "a2")) { it.take(1) })
        val (clean, dropped) = com.lulabs.consolu.data.BackupIo.sanitizeHost(dupFirst)
        assertEquals(3, dropped)
        assertEquals(1, clean!!.forwards.size)
        assertNull(com.lulabs.consolu.data.BackupIo.sanitizeHost(noUser).first)
    }

    // --------------------------------------------------------------------------------------------------------------------
    // 0.5 lane backup05 (WORKSPACE_CONTRACT W-11): Files' pinned project folders + labels as the optional "projects" field.
    // Every path and label is synthetic.

    private fun pr(path: String, label: String? = null) = FakeProjectsPort.pr(path, label)
    private fun phoneP(name: String, port: FakeProjectsPort) = PowerStores(File(dir, name), direct, projects = port)
    private val fixedClock: () -> Long = { 1_763_150_000_000L }

    /** A BackupIo over [s]'s stores with [port] (what AppStores builds in 0.5; port null = 0.4's). */
    private fun ioOf(s: PowerStores, port: ProjectsPort?, clock: () -> Long = fixedClock) = BackupIo(
        hosts = s.hosts, keys = s.keys, knownHosts = s.knownHosts, settings = s.settings, cfIdentities = s.cfIdentities,
        snippets = s.snippets, vault = s.vault, appVersion = "0.5.0-test", clock = clock, projects = port,
    )

    /** [payload] (made without secrets) with its "projects" field replaced by the raw JSON [projectsJson] (null = removed). */
    private fun withProjectsField(payload: ByteArray, projectsJson: String?): ByteArray {
        val o = LinkedHashMap(Json.parseObject(String(payload, Charsets.UTF_8)))
        o.remove("projects")
        var text = Json.write(o)
        if (projectsJson != null) text = text.dropLast(1) + ",\"projects\":" + projectsJson + "}"
        return text.toByteArray(Charsets.UTF_8)
    }

    @Test fun w11_1_aV1PayloadWithTheFieldPassesTheReaderWithoutAPort() {
        val a = Seeded()
        val port = FakeProjectsPort(mapOf("h1" to listOf(pr("/srv/app", "app")), "h2" to listOf(pr("/var/lib/db"))))
        val withField = ioOf(a.s, port).export(includeSecrets = true)
        val without = ioOf(a.s, null).export(includeSecrets = true)
        val text = String(withField, Charsets.UTF_8)
        assertTrue(text.startsWith("{\"v\":1,\"kind\":\"consolu.backup\","))
        assertTrue(text.endsWith(",\"projects\":[{\"host_id\":\"h1\",\"path\":\"/srv/app\",\"label\":\"app\"},{\"host_id\":\"h2\",\"path\":\"/var/lib/db\"}]}"))
        // The reader without a port (the 0.4 read path) ignores the field: same preview, same result as the file without it.
        val b1 = phone("b1")
        val b2 = phone("b2")
        val pv1 = b1.io.preview(withField)
        val pv2 = b2.io.preview(without)
        assertEquals(pv2.summary.toString(), pv1.summary.toString())
        assertEquals(0, pv1.summary.projects)
        val r1 = b1.io.apply(withField, replaceExisting = false)
        val r2 = b2.io.apply(without, replaceExisting = false)
        assertEquals(r2.toString(), r1.toString())
        assertEquals(5, r1.added(BackupRecordKind.HOST))
        assertEquals(b2.hosts.all().map { it.id + "/" + it.name }, b1.hosts.all().map { it.id + "/" + it.name })
        // Odd hand-made values of the field never make a v1 payload unreadable, with or without a port.
        val base = ioOf(a.s, null).export(includeSecrets = false)
        for (odd in listOf("42", "\"x\"", "{}", "null", "[]", "[1,\"s\",{\"host_id\":5},{\"path\":\"/x\"}]")) {
            val pl = withProjectsField(base, odd)
            assertEquals(odd, 5, phone("n-${odd.hashCode()}").io.preview(pl).summary.hosts)
            val pp = FakeProjectsPort(mapOf("h1" to listOf(pr("/keep"))))
            val r = phoneP("p-${odd.hashCode()}", pp).io.apply(pl, replaceExisting = false)
            assertEquals(odd, 5, r.added(BackupRecordKind.HOST))
            assertEquals(odd, listOf("/keep|-"), pp.dump("h1"))
            val dropped = when (odd) { "42", "\"x\"", "{}" -> 1; "[1,\"s\",{\"host_id\":5},{\"path\":\"/x\"}]" -> 4; else -> 0 }
            assertEquals(odd, dropped, r.projectsDropped)
            assertTrue(odd, pp.calls.isEmpty()) // nothing usable: new hosts get no merge of nothing
        }
    }

    @Test fun w11_2_aPayloadFromThe04WriterChangesNoPins() {
        val a = Seeded()
        val old = ioOf(a.s, null).export(includeSecrets = false)
        assertFalse(String(old, Charsets.UTF_8).contains("\"projects\""))
        for (replace in listOf(false, true)) {
            val local = mapOf("h1" to listOf(pr("/home/alice", "home"), pr("/etc/nginx")), "h3" to listOf(pr("/srv")), "zz" to listOf(pr("/tmp")))
            val port = FakeProjectsPort(local)
            val b = phoneP("b-$replace", port)
            b.hosts.upsertAll(a.hosts.filter { it.id == "h1" || it.id == "h3" })
            assertEquals(0, b.io.preview(old).summary.projects)
            val r = b.io.apply(old, replaceExisting = replace)
            assertEquals(3, r.added(BackupRecordKind.HOST))
            assertEquals(2, if (replace) r.replaced(BackupRecordKind.HOST) else r.skipped(BackupRecordKind.HOST))
            assertTrue(port.calls.isEmpty())
            assertEquals(local, port.pins)
            assertEquals(0, r.projects)
            assertEquals(0, r.projectsDropped)
            assertEquals(0, r.projectsFailed)
        }
    }

    @Test fun w11_3_roundTripChineseAndEmojiLabelsAndPathsWithSpacesAndTabs() {
        val a = Seeded()
        val portA = FakeProjectsPort(mapOf(
            "h1" to listOf(pr("/srv/my app", "網站 🚀"), pr("/home/alice/tab\there", "設定檔"), pr("/etc/nginx"),
                pr("/opt/emoji 😀 dir/x", "👩‍💻 dev"), pr("/var//www/./site/", "  站台  ")),
            "h4" to listOf(pr("/data/資料夾 二", "資料庫")),
            "gone" to listOf(pr("/not/exported", "x")), // not a host on this phone: never written
        ))
        val io = ioOf(a.s, portA)
        assertEquals(6, io.summary(includeSecrets = true).projects)
        val payload = io.export(includeSecrets = true)
        assertEquals(6, io.lastExportWritten!!.projects)
        val text = String(payload, Charsets.UTF_8)
        assertFalse(text.contains("/not/exported"))
        assertTrue(text.contains("{\"host_id\":\"h1\",\"path\":\"/home/alice/tab\\there\",\"label\":\"設定檔\"}"))
        assertTrue(text.contains("{\"host_id\":\"h1\",\"path\":\"/var/www/site\",\"label\":\"站台\"}"))
        assertTrue(text.contains("{\"host_id\":\"h1\",\"path\":\"/etc/nginx\"}")) // no label → no "label" key
        val pass = "a long test passphrase".toCharArray()
        val file = BackupCodec.encryptWith(payload, pass, 1L, "0.5.0", SecureRandom(), BackupKdfParams(64, 1, 1))
        // Only inside the encrypted payload: not in the plain header, not readable anywhere in the file.
        for (n in listOf("projects", "host_id", "/srv/my app", "網站", "資料夾")) assertFalse(n, has(file, n.toByteArray(Charsets.UTF_8)))
        val back = BackupCodec.decrypt(file, pass)
        assertArrayEquals(payload, back)

        val portB = FakeProjectsPort()
        val b = phoneP("b", portB)
        assertEquals(6, b.io.preview(back).summary.projects)
        val r = b.io.apply(back, replaceExisting = false)
        assertEquals(5, r.added(BackupRecordKind.HOST))
        assertEquals(6, r.projects)
        assertEquals(0, r.projectsDropped)
        assertEquals(0, r.projectsFailed)
        assertEquals(listOf("/srv/my app|網站 🚀", "/home/alice/tab\there|設定檔", "/etc/nginx|-", "/opt/emoji 😀 dir/x|👩‍💻 dev", "/var/www/site|站台"),
            portB.dump("h1"))
        assertEquals(listOf("/data/資料夾 二|資料庫"), portB.dump("h4"))
        assertEquals(setOf("h1", "h4"), portB.pins.keys)
        assertEquals(listOf("h1:false", "h4:false"), portB.calls.map { it.hostId + ":" + it.replace })
        // Out of phone B again: the same entries.
        val again = String(ioOf(b, portB).export(includeSecrets = false), Charsets.UTF_8)
        assertEquals(Json.parseObject(text)["projects"], Json.parseObject(again)["projects"])
    }

    @Test fun w11_4_badLabelRelativePathAndUnknownHostAreDropped() {
        val a = phone("a")
        a.hosts.upsertAll(listOf(Host(id = "g1", name = "good", hostname = "good.example.com", username = "u")))
        val bad = Host(id = "b1", name = "bad", hostname = "bad host!", username = "u") // fails Host.validate: left out on read
        var base = String(ioOf(a, null).export(includeSecrets = false), Charsets.UTF_8)
        assertTrue(base.contains("\"hosts\":[{"))
        base = base.replace("\"hosts\":[{", "\"hosts\":[" + Json.write(com.lulabs.consolu.core.model.ModelJson.hostToJson(bad)) + ",{")
        val long33 = "長".repeat(33)
        val ok32 = "😀".repeat(32)
        val entries = listOf(
            """{"host_id":"g1","path":"etc/nginx","label":"relative"}""",   // dropped: relative path
            """{"host_id":"g1","path":"/srv/ok","label":"evil\u202Etxt"}""", // kept, no label (bidi override)
            """{"host_id":"g1","path":"/srv/long","label":"$long33"}""",     // kept, no label (33 code points)
            """{"host_id":"g1","path":"/srv/exact","label":"$ok32"}""",      // kept with its label (32 code points)
            """{"host_id":"g1","path":"/srv/blank","label":"   "}""",       // kept, no label
            """{"host_id":"g1","path":"/srv/trim","label":"  web  "}""",    // kept, "web"
            """{"host_id":"g9","path":"/srv/x","label":"unknown host"}""",  // dropped: no such host in the backup
            """{"host_id":"b1","path":"/srv/y"}""",                         // dropped: its host was left out as invalid
            """{"host_id":"g1","path":"/srv/ok/"}""",                       // dropped: same path as /srv/ok once normalized
            """{"host_id":"g1","path":"/srv/n\u0000ul"}""",                 // dropped: NUL
            """{"host_id":"g1","path":42}""",                               // dropped: path isn't a string
            """{"host_id":"g1"}""",                                         // dropped: no path
            "\"just a string\"",                                            // dropped: not an object
            """{"host_id":"g1","path":"/srv/num","label":7}""",             // kept, no label (not a string)
            """{"host_id":"g1","path":"/srv/../../etc","label":"etc"}""",   // kept as /etc
            """{"host_id":"g1","path":"/srv/ctl","label":"tab\there"}""",   // kept, no label (control character)
            """{"path":"/srv/nohost"}""",                                   // dropped: no host id
        )
        val payload = withProjectsField(base.toByteArray(Charsets.UTF_8), "[" + entries.joinToString(",") + "]")
        val pb = FakeProjectsPort()
        val b = phoneP("b", pb)
        assertEquals(8, b.io.preview(payload).summary.projects)
        val r = b.io.apply(payload, replaceExisting = false)
        assertEquals(1, r.added(BackupRecordKind.HOST))
        assertEquals(1, r.invalid(BackupRecordKind.HOST))
        assertEquals(8, r.projects)
        assertEquals(9, r.projectsDropped)
        assertEquals(listOf("/srv/ok|-", "/srv/long|-", "/srv/exact|$ok32", "/srv/blank|-", "/srv/trim|web", "/srv/num|-", "/etc|etc", "/srv/ctl|-"),
            pb.dump("g1"))
        assertEquals(setOf("g1"), pb.pins.keys)
    }

    @Test fun w11_5_mergeKeepsLocalPinsAndLabelsReplaceTakesTheBackups() {
        val a = Seeded()
        val portA = FakeProjectsPort(mapOf(
            "h1" to listOf(pr("/a", "A"), pr("/b", "B"), pr("/c")),
            "h2" to listOf(pr("/x", "X")),
            "h4" to listOf(pr("/opt/inner", "inner")),
        ))
        val payload = ioOf(a.s, portA).export(includeSecrets = false)
        fun phoneB(name: String): Pair<PowerStores, FakeProjectsPort> {
            val port = FakeProjectsPort(mapOf("h1" to listOf(pr("/b", "local B"), pr("/z", "Z")), "h3" to listOf(pr("/keep", "keep"))))
            val b = phoneP(name, port)
            b.hosts.upsertAll(a.hosts.filter { it.id != "h4" }) // h1, h2, h3, h5 are here already; h4 is new
            return b to port
        }
        // Merge (replaceExisting = false): a kept host gets the pins it lacks at the end; its local pins + labels stay.
        val (bm, pm) = phoneB("merge")
        val rm = bm.io.apply(payload, replaceExisting = false)
        assertEquals(4, rm.skipped(BackupRecordKind.HOST))
        assertEquals(1, rm.added(BackupRecordKind.HOST))
        assertEquals(listOf("/b|local B", "/z|Z", "/a|A", "/c|-"), pm.dump("h1"))
        assertEquals(listOf("/x|X"), pm.dump("h2"))
        assertEquals(listOf("/keep|keep"), pm.dump("h3")) // no pins for h3 in the backup: untouched, never called
        assertEquals(listOf("/opt/inner|inner"), pm.dump("h4"))
        assertEquals(listOf("h1:false", "h2:false", "h4:false"), pm.calls.map { it.hostId + ":" + it.replace })
        assertEquals(5, rm.projects)
        // Replace (replaceExisting = true): every written host's pins become the backup's, none included.
        val (br, prt) = phoneB("replace")
        val rr = br.io.apply(payload, replaceExisting = true)
        assertEquals(4, rr.replaced(BackupRecordKind.HOST))
        assertEquals(1, rr.added(BackupRecordKind.HOST))
        assertEquals(listOf("/a|A", "/b|B", "/c|-"), prt.dump("h1"))
        assertEquals(listOf("/x|X"), prt.dump("h2"))
        assertEquals(emptyList<String>(), prt.dump("h3")) // the backup's phone had no pins on h3
        assertEquals(listOf("/opt/inner|inner"), prt.dump("h4"))
        assertEquals(listOf("h1:true", "h2:true", "h3:true", "h4:true", "h5:true"), prt.calls.map { it.hostId + ":" + it.replace })
        assertEquals(5, rr.projects)
        // The merge rule itself.
        assertEquals(listOf(pr("/1", "L"), pr("/2"), pr("/3", "new")),
            BackupProjects.merge(listOf(pr("/1", "L"), pr("/2")), listOf(pr("/1", "backup"), pr("/3", "new"), pr("/2", "x"))))
    }

    @Test fun w11_6_moreThanMaxPinsIsCapped() {
        assertEquals(12, BackupProjects.MAX_PINS)
        val a = Seeded()
        val fifteen = (1..15).map { pr("/p$it", "L$it") }
        val io = ioOf(a.s, FakeProjectsPort(mapOf("h1" to fifteen)))
        val payload = io.export(includeSecrets = false)
        assertEquals(12, io.lastExportWritten!!.projects) // the writer keeps the first 12 (pin order)
        assertTrue(String(payload, Charsets.UTF_8).contains("\"path\":\"/p12\"") && !String(payload, Charsets.UTF_8).contains("\"path\":\"/p13\""))
        // A hand-made payload with 15 for one host: the reader keeps the first 12 and counts 3 dropped.
        val crafted = withProjectsField(payload, "[" + fifteen.joinToString(",") { """{"host_id":"h1","path":"${it.path}","label":"${it.label}"}""" } + "]")
        val pb = FakeProjectsPort()
        val b = phoneP("b", pb)
        assertEquals(12, b.io.preview(crafted).summary.projects)
        val r = b.io.apply(crafted, replaceExisting = false)
        assertEquals(3, r.projectsDropped)
        assertEquals(12, r.projects)
        assertEquals((1..12).map { "/p$it|L$it" }, pb.dump("h1"))
        // A merge never goes past the cap: 10 local + 5 new → the 10, then the first 2 new.
        val pc = FakeProjectsPort(mapOf("h1" to (1..10).map { pr("/local$it") }))
        val c = phoneP("c", pc)
        c.hosts.upsertAll(a.hosts)
        val five = withProjectsField(payload, "[" + (1..5).joinToString(",") { """{"host_id":"h1","path":"/new$it"}""" } + "]")
        c.io.apply(five, replaceExisting = false)
        assertEquals((1..10).map { "/local$it|-" } + listOf("/new1|-", "/new2|-"), pc.dump("h1"))
    }

    @Test fun w11_7_withoutAPortTheOutputIsByteIdenticalTo04() {
        val a = Seeded()
        assertNull(a.s.projects) // PowerStores' default = the 0.4 wiring
        for (secrets in listOf(false, true)) {
            val plain = ioOf(a.s, null).export(secrets)
            assertArrayEquals(plain, ioOf(a.s, null).export(secrets)) // deterministic for a fixed clock
            assertEquals(
                listOf("v", "kind", "created", "app", "secrets", "hosts", "keys", "passwords", "service_tokens", "known_hosts", "snippets", "settings"),
                Json.parseObject(String(plain, Charsets.UTF_8)).keys.toList(),
            )
            assertEquals(0, ioOf(a.s, null).summary(secrets).projects)
            // A port changes nothing but the tail: no pins → ,"projects":[] ; pins → their entries.
            val empty = ioOf(a.s, FakeProjectsPort()).export(secrets)
            assertArrayEquals(plain.copyOf(plain.size - 1) + ",\"projects\":[]}".toByteArray(Charsets.UTF_8), empty)
            val pinned = ioOf(a.s, FakeProjectsPort(mapOf("h2" to listOf(pr("/var/lib/db", "db"))))).export(secrets)
            assertArrayEquals(
                plain.copyOf(plain.size - 1) + ",\"projects\":[{\"host_id\":\"h2\",\"path\":\"/var/lib/db\",\"label\":\"db\"}]}".toByteArray(Charsets.UTF_8),
                pinned,
            )
        }
    }

    @Test fun w11_8_aPortFailureCostsOnlyThatHostsPins() {
        val a = Seeded()
        val payload = ioOf(a.s, FakeProjectsPort(mapOf("h1" to listOf(pr("/a")), "h2" to listOf(pr("/b", "B"))))).export(includeSecrets = false)
        val pb = FakeProjectsPort().apply { failFor.add("h1") }
        val b = phoneP("b", pb)
        val r = b.io.apply(payload, replaceExisting = false)
        assertEquals(5, r.added(BackupRecordKind.HOST))
        assertEquals(1, r.projectsFailed)
        assertEquals(1, r.projects)
        assertEquals(listOf("/b|B"), pb.dump("h2"))
        assertTrue(pb.dump("h1").isEmpty())
        assertNotNull(b.hosts.get("h1"))
        assertEquals(1, r.added(BackupRecordKind.SNIPPET))
    }

    @Test fun w11_9_projectRulesAndNoPathOrLabelInToString() {
        val p = BackupProjects
        assertEquals("/a/b/d", p.cleanPath("/a//b/./c/../d/"))
        assertEquals("/", p.cleanPath("/"))
        assertEquals("/", p.cleanPath("/../.."))
        assertEquals("/srv/my app/tab\there", p.cleanPath("/srv/my app/tab\there"))
        assertEquals("/a\uD83D\uDE00", p.cleanPath("/a\uD83D\uDE00"))
        for (bad in listOf(null, "", "srv/x", "~/x", "./x", "/a\u0000b", "/a\uD800", "/a\uDC00b")) assertNull(bad, p.cleanPath(bad))
        assertEquals(4096, p.cleanPath("/" + "x".repeat(4095))!!.length)
        assertNull(p.cleanPath("/" + "x".repeat(4096)))
        assertEquals(1366, p.cleanPath("/" + "中".repeat(1365))!!.length) // 4,096 UTF-8 bytes
        assertNull(p.cleanPath("/" + "中".repeat(1366)))
        assertEquals("web", p.cleanLabel("  web  "))
        assertEquals("全形", p.cleanLabel("\u3000全形\u3000"))
        assertEquals("網站 🚀", p.cleanLabel("網站 🚀"))
        assertEquals("👩‍💻", p.cleanLabel("👩‍💻")) // the ZWJ (U+200D) isn't a hidden character
        assertEquals("😀".repeat(32), p.cleanLabel("😀".repeat(32)))
        for (bad in listOf(null, "", "   ", "😀".repeat(33), "中".repeat(33), "a\uD800", "\uDC00a")) assertNull(bad, p.cleanLabel(bad))
        for (cp in listOf(0x00, 0x09, 0x1F, 0x7F, 0x85, 0x9F, 0x202A, 0x202E, 0x2066, 0x2069, 0x200E, 0x200F, 0x061C, 0x200B, 0x2060, 0xFEFF, 0x2028, 0x2029))
            assertNull(String.format("U+%04X", cp), p.cleanLabel("a" + String(Character.toChars(cp)) + "b"))
        assertEquals(listOf(pr("/a", "A"), pr("/b")), p.sanitize(listOf(pr("/a/", "A"), pr("rel", "R"), pr("/a", "dup"), pr("/b", "\u202E"))))
        assertEquals(12, p.sanitize((1..20).map { pr("/$it") }).size)
        assertEquals((1..3).map { pr("/$it") }, p.sanitize((1..20).map { pr("/$it") }, max = 3))
        val s = pr("/home/alice/secret-project", "my label").toString()
        assertFalse(s, s.contains("alice") || s.contains("secret") || s.contains("my label"))
        assertFalse(FakeProjectsPort.Call("h1", listOf(pr("/home/alice/x", "lbl")), true).toString().contains("alice"))
    }

    // --------------------------------------------------------------------------------------------------------------------
    // 1.2.9 fix65 (C42-C, rev-vc56 MUST-1): fix64 made Host.validate refuse a hidden text-direction mark in a user name
    // (USER_HIDDEN_MARK). A restore must still keep such a host (saved before fix64, or remembered from Quick Connect up to
    // 1.2.8) exactly as stored, with its pinned projects and any Jump host that goes through it. All values synthetic.

    @Test fun fix65_must1_aHiddenMarkUserHostItsPinsAndAJumpChainThroughItSurviveARestore() {
        val a = phone("a")
        val m1 = Host(id = "m1", name = "rlo", hostname = "m1.example.com", username = "ro\u202Eot")
        val m2 = Host(id = "m2", name = "alm", hostname = "m2.example.com", port = 2222, username = "\u061Cdeploy")
        val m3 = Host(id = "m3", name = "lrm", hostname = "m3.example.com", username = "\u200Eops\u200F")
        val jh = Host(id = "j1", name = "inner", hostname = "192.0.2.9", username = "dave", route = Route.Jump(listOf("m1", "m2")))
        val g = Host(id = "g1", name = "plain", hostname = "g.example.com", username = "u")
        a.hosts.upsertAll(listOf(m1, m2, m3, jh, g))
        for (h in listOf(m1, m2, m3)) assertTrue(h.id, h.validate().any { it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK })
        val portA = FakeProjectsPort(mapOf("m1" to listOf(pr("/srv/app", "app"), pr("/etc/nginx")), "j1" to listOf(pr("/opt/inner", "inner"))))
        val payload = ioOf(a, portA).export(includeSecrets = false)
        // The pure rule.
        for (h in listOf(m1, m2, m3)) {
            val (clean, dropped) = BackupIo.sanitizeHost(h)
            assertEquals(h.id, h, clean) // kept, user name unchanged
            assertEquals(0, dropped)
            assertTrue(BackupIo.restoreProblems(h).isEmpty())
        }
        val pb = FakeProjectsPort()
        val b = phoneP("b", pb)
        val pv = b.io.preview(payload)
        assertEquals(5, pv.summary.hosts)
        assertEquals(3, pv.summary.projects)
        val r = b.io.apply(payload, replaceExisting = false)
        assertEquals(5, r.added(BackupRecordKind.HOST))
        assertEquals(0, r.invalid(BackupRecordKind.HOST))
        assertEquals(0, r.invalidTotal)
        assertEquals(3, r.projects)
        assertEquals(0, r.projectsDropped)
        // Stored exactly as in the backup: the user name keeps its mark (the editor refuses it on the next Save).
        assertEquals("ro\u202Eot", b.hosts.get("m1")!!.username)
        assertEquals("\u061Cdeploy", b.hosts.get("m2")!!.username)
        assertEquals(2222, b.hosts.get("m2")!!.port)
        assertEquals("\u200Eops\u200F", b.hosts.get("m3")!!.username)
        assertEquals(ParseErrorCode.USER_HIDDEN_MARK, b.hosts.get("m1")!!.validate().single().error.code)
        // The Jump chain through m1 / m2 is intact: both hops resolve on the new phone.
        val j = b.hosts.get("j1")!!
        assertEquals(Route.Jump(listOf("m1", "m2")), j.route)
        val jErr = j.validate { id -> b.hosts.get(id) }
        assertTrue(jErr.toString(), jErr.none { it.field == HostField.ROUTE })
        // Pins on the marked host and on the Jump host came back.
        assertEquals(listOf("/srv/app|app", "/etc/nginx|-"), pb.dump("m1"))
        assertEquals(listOf("/opt/inner|inner"), pb.dump("j1"))
        assertEquals(setOf("m1", "j1"), pb.pins.keys)
        // 1.2.10 fix66 (rev-vc56b NIT-2): the result counts the 3 restored marked hosts (not the clean Jump / plain ones).
        assertEquals(3, r.hiddenMarkUsers)
        assertTrue(r.toString().contains("hiddenMarkUsers=3"))
        // rev-vc57 NIT-3: the names list matches the count; names stay out of toString (no host names in logs).
        assertEquals(setOf("rlo", "alm", "lrm"), r.hiddenMarkNames.toSet()); assertEquals(3, r.hiddenMarkNames.size)
        for (nm in r.hiddenMarkNames) assertFalse(r.toString(), r.toString().contains(nm))
    }

    // 1.2.10 fix66 (C43-B, rev-vc56b NIT-2): the note counts only hosts this restore wrote; a skipped (kept local) marked
    // host and a clean backup count 0; a replace counts the replaced marked host. Saved data is still not changed.
    @Test fun fix66_nit2_hiddenMarkUsersCountsOnlyWrittenMarkedHosts() {
        val a = phone("a")
        val m1 = Host(id = "m1", name = "rlo", hostname = "m1.example.com", username = "ro\u202Eot")
        val g = Host(id = "g1", name = "plain", hostname = "g.example.com", username = "u")
        a.hosts.upsertAll(listOf(m1, g))
        val payload = ioOf(a, null).export(includeSecrets = false)
        assertTrue(BackupIo.hasUserHiddenMark(m1)); assertFalse(BackupIo.hasUserHiddenMark(g))
        val b = phone("b")
        val r1 = b.io.apply(payload, replaceExisting = false)
        assertEquals(2, r1.added(BackupRecordKind.HOST)); assertEquals(1, r1.hiddenMarkUsers)
        assertEquals(listOf("rlo"), r1.hiddenMarkNames) // rev-vc57 NIT-3: one → named
        assertEquals("ro\u202Eot", b.hosts.get("m1")!!.username) // unchanged
        val r2 = b.io.apply(payload, replaceExisting = false) // both kept as they are → nothing written
        assertEquals(2, r2.skipped(BackupRecordKind.HOST)); assertEquals(0, r2.hiddenMarkUsers)
        assertEquals(emptyList<String>(), r2.hiddenMarkNames)
        val r3 = b.io.apply(payload, replaceExisting = true)
        assertEquals(2, r3.replaced(BackupRecordKind.HOST)); assertEquals(1, r3.hiddenMarkUsers)
        assertEquals(listOf("rlo"), r3.hiddenMarkNames)
        assertEquals("ro\u202Eot", b.hosts.get("m1")!!.username)
        val c = phone("c")
        val clean = phone("d").also { it.hosts.upsertAll(listOf(g)) }
        assertEquals(0, c.io.apply(ioOf(clean, null).export(includeSecrets = false), replaceExisting = false).hiddenMarkUsers)
    }

    @Test fun fix65_must1_otherInvalidHostsAreStillDroppedWithTheirPins() {
        val a = phone("a")
        a.hosts.upsertAll(listOf(Host(id = "m1", name = "rlo", hostname = "m1.example.com", username = "ro\u202Eot")))
        val bad = listOf(
            Host(id = "b1", name = "badhost", hostname = "bad host!", username = "ro\u202Eot"),       // bad hostname (+ a mark)
            Host(id = "b2", name = "space", hostname = "b2.example.com", username = "ro ot\u202E"),   // BAD_USER wins over the mark
            Host(id = "b3", name = "long", hostname = "b3.example.com", username = "\u202E" + "a".repeat(300)), // USER_TOO_LONG wins
            Host(id = "b4", name = "nouser", hostname = "b4.example.com", username = ""),             // MISSING_USER
            Host(id = "b5", name = "port", hostname = "b5.example.com", port = 0, username = "ro\u202Eot"), // bad port (+ a mark)
            Host(id = "b6", name = "self", hostname = "b6.example.com", username = "\u202Eu", route = Route.Jump(listOf("b6"))), // JUMP_SELF
        )
        for (h in bad) assertNull(h.id, BackupIo.sanitizeHost(h).first)
        var base = String(ioOf(a, null).export(includeSecrets = false), Charsets.UTF_8)
        assertTrue(base.contains("\"hosts\":[{"))
        base = base.replace("\"hosts\":[{", "\"hosts\":[" + bad.joinToString(",") { Json.write(com.lulabs.consolu.core.model.ModelJson.hostToJson(it)) } + ",{")
        val entries = listOf("m1", "b1", "b2", "b3", "b4", "b5", "b6").map { """{"host_id":"$it","path":"/srv/$it"}""" }
        val payload = withProjectsField(base.toByteArray(Charsets.UTF_8), "[" + entries.joinToString(",") + "]")
        val pb = FakeProjectsPort()
        val b = phoneP("b", pb)
        val r = b.io.apply(payload, replaceExisting = false)
        assertEquals(1, r.added(BackupRecordKind.HOST))
        assertEquals(6, r.invalid(BackupRecordKind.HOST))
        assertEquals(1, r.projects)
        assertEquals(6, r.projectsDropped)
        assertEquals("ro\u202Eot", b.hosts.get("m1")!!.username)
        for (h in bad) assertNull(h.id, b.hosts.get(h.id))
        assertEquals(listOf("/srv/m1|-"), pb.dump("m1"))
        assertEquals(setOf("m1"), pb.pins.keys)
    }
}
