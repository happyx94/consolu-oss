// Lu Labs — Consolu 1.0, round-8 lane fix46 (coordinator C22): SEC43-1 (review-sec-vc43) on a REAL SessionRegistry.
// JUnit 4, run by tools/fix46_test.sh phase 2 with the same sources as tools/core_test.sh (core/model, core/keys, data/*,
// service/SessionRegistry …) plus test/jvm/core (its FakeConnector / FakeConnection / ManualScheduler are reused; only this
// class is run). A "Remember" answer is saved only onto the host it was answered for:
//   (a) unchanged host → saved with the new password, the user's other edits kept, the stored entry's OLD secret deleted;
//   (b) host edited (user) while the sheet is open → nothing saved, the password still used once, the next connect asks again;
//   (c) jump host re-pointed A → B while its sheet is open → nothing saved on B (control: not re-pointed → saved on the hop);
//   (b') lane fix46b: host switched to a key while the sheet is open → nothing saved, the key stays (control: a key host's
//        password fallback is saved as before).
package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SoftwareVaultCipher
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class Fix46RegistryTest {
    private lateinit var dir: File
    private val direct = Notifier { it.run() }
    private var now = 1_000_000L
    private val clock = { now }
    private val pool = Executors.newCachedThreadPool()
    private lateinit var hosts: HostStore
    private lateinit var known: KnownHostsStore
    private lateinit var vault: Vault
    private lateinit var conn: FakeConnector
    private lateinit var reg: SessionRegistry
    private val prompts = CopyOnWriteArrayList<Prompt>()
    private val got = CopyOnWriteArrayList<String>()

    private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    private val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    private val jump = Host(id = "j1", name = "jump", hostname = "a.example", username = "hop")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("consolu-fix46-test").toFile()
        vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        conn = FakeConnector { _, cb, _ -> accept(cb) }
        reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, ManualScheduler(), clock, promptTimeoutMs = 5_000,
            network = object : NetworkMonitor {
                override fun isOnline() = true
                override fun describe(): String? = null
            }, eventLog = { })
        reg.promptHandler = PromptHandler { prompts.add(it) }
        hosts.save(host)
        known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")
    }

    @After
    fun tearDown() {
        reg.closeAll()
        pool.shutdownNow()
        pool.awaitTermination(5, TimeUnit.SECONDS)
        dir.deleteRecursively()
    }

    private fun accept(cb: ConnectCallbacks): FakeConnection {
        if (cb.verifyHostKey("ssh-ed25519", keyBlob) != HostKeyVerdict.ACCEPT) throw ConnectFailure(FailureCause.UNKNOWN, "host key")
        return FakeConnection()
    }

    /** The server asks for the main host's password ([retry] = true: even when one is saved). */
    private fun askMain(retry: Boolean) {
        conn.script = { _, cb, _ ->
            accept(cb).also { got.add(String(cb.password("Password:", retry) ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled"))) }
        }
    }

    /** Hop 1 of 2 ([hop], as the attempt saw it) asks for its password. */
    private fun askHop(hop: Host) {
        conn.script = { _, cb, _ ->
            accept(cb).also {
                val h = cb.forHop(HopInfo(1, 2, hop, KnownHost.idFor(hop))) ?: throw AssertionError("no hop callbacks")
                got.add(String(h.password("Password:", false) ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled")))
            }
        }
    }

    private fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what; sessions=${reg.sessions()}")
            Thread.sleep(5)
        }
    }

    private fun waitConnected(id: String) = waitFor("$id connected") { reg.session(id)?.state == SessionState.CONNECTED }

    private fun nextPassword(): Prompt.Password {
        waitFor("password prompt") { prompts.any { it is Prompt.Password && !it.isDone } }
        return prompts.first { it is Prompt.Password && !it.isDone } as Prompt.Password
    }

    private fun passwords() = vault.list().filter { it.kind == VaultKind.PASSWORD }

    // (a) ------------------------------------------------------------------------------------------------------------------
    @Test
    fun unchangedHostSavedWithNewAuthAndOldSecretDeleted() {
        val oldRef = vault.putChars(VaultKind.PASSWORD, "old-pw".toCharArray(), label = "box")
        hosts.save(host.copy(auth = HostAuth.Password(oldRef)))
        askMain(retry = true)
        val s = reg.open(hosts.get("h1")!!)
        val p = nextPassword()
        // A non-connection edit while the sheet is open (name, tags): kept by the save (stored.copy(auth)), not reverted.
        hosts.save(hosts.get("h1")!!.copy(name = "renamed box", tags = listOf("edited")))
        p.submit("new-pw".toCharArray(), save = true)
        waitConnected(s.id)
        val stored = hosts.get("h1")!!
        assertEquals("renamed box", stored.name)
        assertEquals(listOf("edited"), stored.tags)
        val ref = (stored.auth as HostAuth.Password).secretRef
        assertNotEquals(oldRef, ref)
        assertEquals("new-pw", vault.useChars(ref) { String(it) })
        assertFalse("the stored entry's old secret is deleted", vault.contains(oldRef))
        assertEquals("no orphaned vault entry", 1, passwords().size)
        assertEquals(listOf("new-pw"), got)
        assertEquals(HostAuth.Password(ref), reg.session(s.id)!!.host.auth)
    }

    // (a') the editor set a password of its own while the sheet was open: that (stored) secret is the one replaced.
    @Test
    fun editorPasswordMeanwhileIsReplacedNotOrphaned() {
        askMain(retry = false)
        val s = reg.open(host)
        val p = nextPassword()
        val editorRef = vault.putChars(VaultKind.PASSWORD, "editor-pw".toCharArray(), label = "box")
        hosts.save(hosts.get("h1")!!.copy(auth = HostAuth.Password(editorRef)))
        p.submit("sheet-pw".toCharArray(), save = true)
        waitConnected(s.id)
        val ref = (hosts.get("h1")!!.auth as HostAuth.Password).secretRef
        assertEquals("sheet-pw", vault.useChars(ref) { String(it) })
        assertFalse(vault.contains(editorRef))
        assertEquals(1, passwords().size)
    }

    // (b) ------------------------------------------------------------------------------------------------------------------
    @Test
    fun hostEditedDuringSheetNotSavedPasswordStillUsed() {
        askMain(retry = false)
        val s = reg.open(host)
        val p = nextPassword()
        hosts.save(hosts.get("h1")!!.copy(username = "admin")) // the user's edit, saved while the sheet is open
        p.submit("pa55".toCharArray(), save = true)
        waitConnected(s.id)
        assertEquals(listOf("pa55"), got)                      // used for this attempt
        val stored = hosts.get("h1")!!
        assertEquals("the edit survives", "admin", stored.username)
        assertEquals("nothing saved", HostAuth.AskEveryTime, stored.auth)
        assertEquals("no vault entry", 0, passwords().size)
        reg.close(s.id)
        val s2 = reg.open(hosts.get("h1")!!)
        val p2 = nextPassword()                                 // the next connect asks again
        p2.submit("pa55".toCharArray(), save = false)
        waitConnected(s2.id)
        assertEquals(2, prompts.count { it is Prompt.Password })
    }

    @Test
    fun portOrAddressEditedDuringSheetNotSaved() {
        for ((i, edit) in listOf<(Host) -> Host>({ it.copy(port = 2222) }, { it.copy(hostname = "box2.example") }).withIndex()) {
            hosts.save(host)
            askMain(retry = false)
            val s = reg.open(host)
            val p = nextPassword()
            hosts.save(edit(hosts.get("h1")!!))
            p.submit("pw$i".toCharArray(), save = true)
            waitConnected(s.id)
            assertEquals(HostAuth.AskEveryTime, hosts.get("h1")!!.auth)
            assertEquals(0, passwords().size)
            reg.close(s.id)
        }
        assertEquals(listOf("pw0", "pw1"), got)
    }

    // (b') lane fix46b (A6 tightening): the host switched to a KEY while the sheet is open → the stale Remember tick is not
    // saved (the key choice stays, no vault entry), the password is still used once. Control: a host that already used a
    // key when the sheet opened (the server fell back to a password prompt) is saved as before.
    @Test
    fun switchedToKeyDuringSheetNotSavedPasswordStillUsed() {
        askMain(retry = false)
        val s = reg.open(host)                                  // Ask every time
        val p = nextPassword()
        hosts.save(hosts.get("h1")!!.copy(auth = HostAuth.Key("key-1"))) // the user's later choice
        p.submit("pa55".toCharArray(), save = true)
        waitConnected(s.id)
        assertEquals(listOf("pa55"), got)                      // used for this attempt
        assertEquals("the key choice stays", HostAuth.Key("key-1"), hosts.get("h1")!!.auth)
        assertEquals("no vault entry", 0, passwords().size)
        assertEquals("the session keeps its own snapshot", HostAuth.AskEveryTime, reg.session(s.id)!!.host.auth)
    }

    @Test
    fun savedPasswordSwitchedToKeyDuringSheetKeepsKeyAndOldSecret() {
        val oldRef = vault.putChars(VaultKind.PASSWORD, "old-pw".toCharArray(), label = "box")
        hosts.save(host.copy(auth = HostAuth.Password(oldRef)))
        askMain(retry = true)
        val s = reg.open(hosts.get("h1")!!)
        val p = nextPassword()
        hosts.save(hosts.get("h1")!!.copy(auth = HostAuth.Key("key-1")))
        p.submit("new-pw".toCharArray(), save = true)
        waitConnected(s.id)
        assertEquals(HostAuth.Key("key-1"), hosts.get("h1")!!.auth)
        assertEquals("nothing new in the vault", 1, passwords().size)
        assertTrue("the old secret is not touched here (the editor owns that choice)", vault.contains(oldRef))
        assertEquals(listOf("new-pw"), got)
    }

    @Test
    fun keyHostPasswordFallbackStillSavedAsBefore() {
        hosts.save(host.copy(auth = HostAuth.Key("key-1")))
        askMain(retry = false)
        val s = reg.open(hosts.get("h1")!!)
        val p = nextPassword()
        p.submit("fallback-pw".toCharArray(), save = true)
        waitConnected(s.id)
        val ref = (hosts.get("h1")!!.auth as HostAuth.Password).secretRef
        assertEquals("fallback-pw", vault.useChars(ref) { String(it) })
        assertEquals(1, passwords().size)
    }

    // (c) ------------------------------------------------------------------------------------------------------------------
    @Test
    fun hopRepointedDuringSheetNotSavedOnB() {
        hosts.save(jump)
        askHop(jump)
        val s = reg.open(host)
        val p = nextPassword()
        assertEquals("j1", p.hop?.host?.id)
        hosts.save(hosts.get("j1")!!.copy(hostname = "b.example")) // J re-pointed A → B while A's sheet is open
        p.submit("a-pw".toCharArray(), save = true)
        waitConnected(s.id)
        assertEquals(listOf("a-pw"), got)
        val j = hosts.get("j1")!!
        assertEquals("b.example", j.hostname)
        assertEquals("B never gets A's password", HostAuth.AskEveryTime, j.auth)
        assertEquals(0, passwords().size)
        assertEquals("the session's host untouched", HostAuth.AskEveryTime, hosts.get("h1")!!.auth)
    }

    @Test
    fun hopNotRepointedIsSavedOnTheHop() {
        hosts.save(jump)
        askHop(jump)
        val s = reg.open(host)
        val p = nextPassword()
        hosts.save(hosts.get("j1")!!.copy(name = "jump renamed")) // a label edit only
        p.submit("a-pw".toCharArray(), save = true)
        waitConnected(s.id)
        val j = hosts.get("j1")!!
        assertEquals("jump renamed", j.name)
        val ref = (j.auth as HostAuth.Password).secretRef
        assertEquals("a-pw", vault.useChars(ref) { String(it) })
        assertEquals(1, passwords().size)
        assertEquals(HostAuth.AskEveryTime, hosts.get("h1")!!.auth)
        assertTrue(reg.session(s.id)!!.host.auth is HostAuth.AskEveryTime)
    }
}
