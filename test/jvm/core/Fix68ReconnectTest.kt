package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SoftwareVaultCipher
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lu Labs — Consolu 1.2.12 lane fix68 (C45-B), dev-emu-vc58 d04: one emulator drop showed TWO adjacent
 * "Reconnected · new shell" dividers (each divider = one TermSessions.obtain with a new transport = one onShellReady).
 * These pin that ONE end of the session's connection gives exactly ONE replacement shell however the end is reported
 * (twice by the engine, by a resume probe as well, a wake / network callback during the backoff, a late callback of the
 * old connection or shell), and that two dividers need TWO connection ends (control F). Uses SessionRegistryTest's fakes.
 */
class Fix68ReconnectTest {
    private lateinit var dir: File
    private val direct = Notifier { it.run() }
    private var now = 1_000_000L
    private val pool = Executors.newCachedThreadPool()
    private lateinit var hosts: HostStore
    private lateinit var known: KnownHostsStore
    private lateinit var sched: ManualScheduler
    private lateinit var conn: FakeConnector
    private lateinit var reg: SessionRegistry
    private val ready = CopyOnWriteArrayList<TerminalTransport>()
    private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    private val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    private val lost = ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("consolu-fix68-test").toFile()
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct) { now }
        hosts = HostStore(File(dir, "hosts.json"), direct) { now }
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        known = KnownHostsStore(File(dir, "known_hosts.json"), direct) { now }
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault) { now }
        sched = ManualScheduler()
        conn = FakeConnector { _, cb, _ -> cb.verifyHostKey("ssh-ed25519", keyBlob); FakeConnection() }
        reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, { now }, promptTimeoutMs = 5_000,
            network = object : NetworkMonitor {
                override fun isOnline() = true
                override fun describe(): String? = null
            }, eventLog = { })
        reg.addListener(object : SessionListener { override fun onShellReady(sessionId: String, transport: TerminalTransport) { ready.add(transport) } })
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

    private fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what; sessions=${reg.sessions()} ready=${ready.size}")
            Thread.sleep(5)
        }
    }

    private fun state(id: String) = reg.session(id)?.state

    /** Opens the session; returns its id once the first shell is ready (ready = 1). */
    private fun open(): String {
        val id = reg.open(host).id
        waitFor("first shell") { state(id) == SessionState.CONNECTED && ready.size == 1 }
        return id
    }

    /** Runs every live reconnect timer (backoff delays; never the 2 s shell-end grace), one at a time. */
    private fun runReconnectTimers() {
        while (true) {
            val t = sched.live().firstOrNull { it.delayMs in SessionRegistry.BACKOFF_MS } ?: return
            sched.tasks.remove(t); t.r.run()
        }
    }

    /** No attempt in flight and nothing more to run: the registry has settled. */
    private fun settle(id: String) {
        waitFor("settled") { state(id) == SessionState.CONNECTED && reg.transport(id) != null && conn.connections.size == conn.attempts.get() }
        Thread.sleep(60) // a late (wrong) second onShellReady would land here
    }

    @Test
    fun aDropReportedTwiceGivesOneReplacementShell() {
        val id = open()
        val first = conn.connections.single()
        first.drop(lost)
        first.drop(lost) // the engine reports the same end again (read loop + keepalive)
        waitFor("reconnecting") { state(id) == SessionState.RECONNECTING }
        runReconnectTimers()
        settle(id)
        runReconnectTimers()
        Thread.sleep(60)
        assertEquals("connects", 2, conn.attempts.get())
        assertEquals("shells ready (first + one replacement)", 2, ready.size)
        assertSame("the replacement is the live transport", reg.transport(id), ready[1])
        assertEquals("one shell opened on the new connection", 1, conn.connections[1].transports.size)
    }

    @Test
    fun wakeAndNetworkCallbacksDuringTheBackoffGiveOneReplacementShell() {
        val id = open()
        conn.connections.single().drop(lost)
        waitFor("reconnecting") { state(id) == SessionState.RECONNECTING }
        reg.onResumed("screen", 5_000)   // Hosts came back after the Settings language switch
        reg.onNetworkAvailable()
        reg.onResumed("pause", 100)
        runReconnectTimers()
        settle(id)
        reg.onResumed("screen", 50) // CONNECTED now: a probe only
        reg.onNetworkAvailable()
        runReconnectTimers()
        Thread.sleep(100)
        assertEquals("connects", 2, conn.attempts.get())
        assertEquals("shells ready", 2, ready.size)
        assertEquals(SessionState.CONNECTED, state(id))
    }

    @Test
    fun aLateDropOfTheOldConnectionAfterTheReconnectIsIgnored() {
        val id = open()
        val first = conn.connections.single()
        first.drop(lost)
        waitFor("reconnecting") { state(id) == SessionState.RECONNECTING }
        runReconnectTimers()
        settle(id)
        first.drop(lost)                   // the old connection's listener fires once more, late
        first.transports.single().end(TerminalExit.disconnected(null)) // and its shell's end arrives
        for (t in sched.live().filter { it.delayMs == SessionRegistry.SHELL_END_GRACE_MS }) { sched.tasks.remove(t); t.r.run() }
        runReconnectTimers()
        Thread.sleep(100)
        assertEquals("connects", 2, conn.attempts.get())
        assertEquals("shells ready", 2, ready.size)
        assertEquals(SessionState.CONNECTED, state(id))
        assertSame("the live transport is the one replacement", ready[1], reg.transport(id))
        assertEquals("one shell opened on the new connection", 1, conn.connections[1].transports.size)
    }

    @Test
    fun aResumeProbeThatFindsTheDropToo() {
        val id = open()
        val first = conn.connections.single()
        first.alive = false
        reg.onResumed("screen", 5_000)     // the probe finds the socket dead → reports the drop
        waitFor("reconnecting") { state(id) == SessionState.RECONNECTING }
        first.drop(lost)                   // ...and the read loop reports it as well
        runReconnectTimers()
        settle(id)
        runReconnectTimers()
        Thread.sleep(60)
        assertEquals("connects", 2, conn.attempts.get())
        assertEquals("shells ready", 2, ready.size)
    }

    /** Control: the d04 picture (two dividers, no banner between) needs the FIRST replacement to end too. */
    @Test
    fun controlTwoConnectionEndsGiveTwoReplacementShells() {
        val id = open()
        conn.connections.single().drop(lost)
        waitFor("reconnecting 1") { state(id) == SessionState.RECONNECTING }
        runReconnectTimers()
        settle(id)
        conn.connections[1].drop(lost)     // the replacement ends before its shell printed anything
        waitFor("reconnecting 2") { state(id) == SessionState.RECONNECTING }
        runReconnectTimers()
        waitFor("second replacement") { ready.size == 3 }
        settle(id)
        assertEquals("connects", 3, conn.attempts.get())
        assertEquals("shells ready (first + two replacements)", 3, ready.size)
    }
}
