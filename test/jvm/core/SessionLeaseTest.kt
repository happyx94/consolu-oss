package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import com.lulabs.consolu.core.ssh.RawChannelRequest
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 0.2 lane conn-fix: raw channels through the registry, connection leases (NIT-D6), and the D3 / D4 races.
 * Same fakes as SessionRegistryTest (FakeConnection / FakeConnector / FakeTransport / FakeRaw / ManualScheduler).
 */
class SessionLeaseTest {
    private lateinit var dir: File
    private val direct = Notifier { it.run() }
    private var now = 1_000_000L
    private val clock = { now }
    private val pool = Executors.newCachedThreadPool()
    private lateinit var hosts: HostStore
    private lateinit var known: KnownHostsStore
    private lateinit var sched: ManualScheduler
    private lateinit var conn: FakeConnector
    private lateinit var reg: SessionRegistry
    private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    private val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    private val ready = CopyOnWriteArrayList<Pair<String, TerminalTransport>>()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("consolu-lease-test").toFile()
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        sched = ManualScheduler()
        conn = FakeConnector { _, cb, _ ->
            check(cb.verifyHostKey("ssh-ed25519", keyBlob) == HostKeyVerdict.ACCEPT)
            FakeConnection()
        }
        reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 5_000)
        reg.addListener(object : SessionListener {
            override fun onShellReady(sessionId: String, transport: TerminalTransport) { ready.add(sessionId to transport) }
        })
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
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what; sessions=${reg.sessions()}")
            Thread.sleep(5)
        }
    }

    private fun info(id: String) = reg.session(id)!!
    private fun waitState(id: String, s: SessionState) = waitFor("$id → $s") { reg.session(id)?.state == s }

    private fun connected(): Pair<String, FakeConnection> {
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport") { reg.transport(s.id) != null }
        return s.id to conn.connections.last()
    }

    private fun openRawNow(id: String, req: RawChannelRequest = RawChannelRequest.Subsystem("sftp")): Pair<RawChannel?, ConnectFailure?> {
        val r = AtomicReference<Pair<RawChannel?, ConnectFailure?>?>(null)
        reg.openRaw(id, req) { ch, f -> r.set(ch to f) }
        waitFor("openRaw done") { r.get() != null }
        return r.get()!!
    }

    // fix10b-core: wait for the registry to install its closed listener first (core_test 20261112T123230Z-…-f0df hit
    // `listener!!` = null in FakeTransport.end: connected() can return before the worker calls setClosedListener).
    private fun exitShell(c: FakeConnection, status: Int = 0) {
        waitFor("closed listener") { c.transports.lastOrNull()?.listener != null }
        c.transports.last().end(TerminalExit.exited(status))
    }

    private class Events : LeaseListener {
        val reconnected = CopyOnWriteArrayList<Int>()
        val lost = AtomicInteger()
        val ended = CopyOnWriteArrayList<SessionState?>()
        override fun onReconnected(sessionId: String, epoch: Int) { reconnected.add(epoch) }
        override fun onConnectionLost(sessionId: String) { lost.incrementAndGet() }
        override fun onEnded(sessionId: String, info: SessionInfo?) { ended.add(info?.state) }
    }

    // ------------------------------------------------------------------------------------------------ raw channels

    @Test
    fun openRawOnAConnectedSessionHoldsTheConnectionUntilTheChannelEnds() {
        val (id, c) = connected()
        val (raw, f) = openRawNow(id)
        assertNull(f)
        assertNotNull(raw)
        assertEquals(RawChannelRequest.Subsystem("sftp"), c.raws.single().request)
        assertEquals("an open channel counts as a hold", 1, info(id).leaseCount)
        val ends = CopyOnWriteArrayList<RawChannelEnd>()
        raw!!.setOnClosed { ends.add(it) }
        raw.close()
        waitFor("hold released") { info(id).leaseCount == 0 }
        assertEquals(1, ends.size)
        assertFalse(ends.single().connectionLost)
        assertEquals(1, c.raws.single().closeCalls.get())
        // A listener set after the end hears it at once (contract: "If it already ended, called immediately").
        val late = CopyOnWriteArrayList<RawChannelEnd>()
        raw.setOnClosed { late.add(it) }
        assertEquals(1, late.size)
        raw.close() // idempotent: no second release / event
        assertEquals(0, info(id).leaseCount)
        assertEquals(1, ends.size)
        assertTrue("the connection stays up", c.open)
        assertEquals(SessionState.CONNECTED, info(id).state)
    }

    @Test
    fun openRawOnANotConnectedOrUnknownSessionFailsWithConnectionDropped() {
        val (_, f) = openRawNow("nope")
        assertEquals(FailureCause.CONNECTION_DROPPED, f!!.reason)
        val (id, c) = connected()
        c.rawFailure = ConnectFailure(FailureCause.PROTOCOL, "refused", netCode = "channel_failed")
        val (raw, f2) = openRawNow(id, RawChannelRequest.Exec("sudo -n true"))
        assertNull(raw)
        assertEquals(FailureCause.PROTOCOL, f2!!.reason)
        assertEquals("channel_failed", f2.netCode)
        assertEquals("a refused open releases its hold", 0, info(id).leaseCount)
    }

    @Test
    fun aDropEndsRawChannelsWithConnectionLostAndReleasesTheirHolds() {
        val (id, c) = connected()
        val (raw, _) = openRawNow(id)
        val ends = CopyOnWriteArrayList<RawChannelEnd>()
        raw!!.setOnClosed { ends.add(it) }
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "reset"))
        waitState(id, SessionState.RECONNECTING)
        waitFor("raw ended") { ends.isNotEmpty() }
        assertTrue(ends.single().connectionLost)
        assertEquals(0, info(id).leaseCount)
    }

    // ------------------------------------------------------------------------------------------------ leases (D6)

    @Test
    fun shellExitWithALeaseKeepsTheConnectionAndShowsShellEnded() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        assertEquals(1, info(id).leaseCount)
        assertTrue(lease.isActive)
        assertEquals(1, lease.epoch)
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        assertEquals(SessionState.CONNECTED, info(id).state)
        assertTrue("connection kept for Files", c.open)
        assertNull("no shell transport", reg.transport(id))
        assertTrue("no reconnect", sched.live().isEmpty())
        // Files still works on the kept connection.
        val (raw, f) = openRawNow(id)
        assertNull(f); raw!!.close()
        waitFor("raw hold gone") { info(id).leaseCount == 1 }
        assertEquals(SessionState.CONNECTED, info(id).state)
        // The last release with the shell gone ends the session like a clean exit.
        lease.release()
        waitState(id, SessionState.DISCONNECTED)
        waitFor("connection closed") { !c.open }
        assertFalse(info(id).shellEnded)
        assertEquals(0, info(id).leaseCount)
        assertFalse(lease.isActive)
        lease.release() // idempotent
        assertEquals(1, conn.attempts.get())
    }

    @Test
    fun shellExitWithoutALeaseStillEndsTheSession() {
        val (id, c) = connected()
        exitShell(c, 0)
        waitState(id, SessionState.DISCONNECTED)
        waitFor("closed") { !c.open }
        assertNull("no lease on an ended session", reg.acquireLease(id, "files"))
    }

    @Test
    fun shellExitDuringAnExecDoesNotAbortIt() { // NIT-D6
        val (id, c) = connected()
        val gate = CountDownLatch(1)
        val running = CountDownLatch(1)
        c.execResult = { running.countDown(); gate.await(5, TimeUnit.SECONDS); ExecOutput("ok\n".toByteArray(), ByteArray(0), 0, null, false, false) }
        val result = AtomicReference<Pair<ExecOutput?, ConnectFailure?>?>(null)
        reg.exec(id, "install-key") { o, f -> result.set(o to f) }
        assertTrue(running.await(5, TimeUnit.SECONDS))
        assertEquals(1, info(id).leaseCount)
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        assertTrue("exec's connection kept", c.open)
        gate.countDown()
        waitFor("exec done") { result.get() != null }
        assertNull(result.get()!!.second)
        assertEquals("ok\n", String(result.get()!!.first!!.stdout))
        // The exec was the last hold: the session now ends like the clean exit it was.
        waitState(id, SessionState.DISCONNECTED)
        waitFor("closed") { !c.open }
    }

    @Test
    fun retryAfterShellEndedOpensANewShellOnTheSameConnection() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        exitShell(c, 3)
        waitFor("shellEnded") { info(id).shellEnded }
        val before = ready.size
        reg.retry(id)
        waitFor("new shell") { ready.size == before + 1 }
        assertEquals(id, ready.last().first)
        assertFalse(info(id).shellEnded)
        assertEquals(SessionState.CONNECTED, info(id).state)
        assertEquals("same connection, no new login", 1, conn.attempts.get())
        assertEquals(2, c.shells.size)
        assertSame(ready.last().second, reg.transport(id))
        // That new shell ends with no lease left → DISCONNECTED as before.
        lease.release()
        assertEquals(SessionState.CONNECTED, info(id).state)
        exitShell(c, 0)
        waitState(id, SessionState.DISCONNECTED)
    }

    @Test
    fun openingTheHostAgainAfterShellEndedReopensTheShell() {
        val (id, c) = connected()
        reg.acquireLease(id, "files")!!
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        val again = reg.open(host)
        assertEquals(id, again.id)
        waitFor("shell reopened") { !info(id).shellEnded && reg.transport(id) != null }
        // 1.2.18 C52-B2 (D04_ROOT4): the reopen is logged as a ConsoluConn event (start + ok), once each
        waitFor("reopen logged") { reg.events(id).any { it.contains("shell reopen ok") } }
        assertEquals(1, reg.events(id).count { it.contains("shell reopen start") })
        assertEquals(1, reg.events(id).count { it.contains("shell reopen ok") })
        assertEquals(1, conn.attempts.get())
        // RC9-E17: the subtitle's "shell open N ms" is the new shell's, not the first connect's
        assertEquals("102", info(id).serverInfo[ServerInfoKeys.SHELL_OPEN_MS])
        assertEquals("SSH-2.0-OpenSSH_10.2", info(id).serverInfo["server"])
    }

    @Test
    fun aDropWhileLeasedReconnectsAndTellsTheLeaseholder() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val ev = Events()
        lease.setListener(ev)
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "reset"))
        waitState(id, SessionState.RECONNECTING)
        assertEquals(1, ev.lost.get())
        assertTrue("lease survives the drop", lease.isActive)
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        waitFor("reconnected event") { ev.reconnected.isNotEmpty() }
        assertEquals(listOf(2), ev.reconnected.toList())
        assertEquals(2, lease.epoch)
        assertNotNull("the shell came back too", reg.transport(id))
        assertTrue(ev.ended.isEmpty())
    }

    @Test
    fun aDropAfterShellEndedWhileLeasedReconnectsWithoutAShell() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "reset"))
        waitState(id, SessionState.RECONNECTING)
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        val c2 = conn.connections.last()
        assertTrue(c2 !== c)
        assertTrue("no shell on the reconnect", c2.shells.isEmpty())
        assertTrue(info(id).shellEnded)
        assertNull(reg.transport(id))
        assertEquals(2, lease.epoch)
        // Releasing now ends it.
        lease.release()
        waitState(id, SessionState.DISCONNECTED)
        waitFor("closed") { !c2.open }
    }

    @Test
    fun releasingTheLastLeaseWhileReconnectingAfterShellEndedStopsTheReconnect() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "reset"))
        waitState(id, SessionState.RECONNECTING)
        assertEquals(1, sched.live().size)
        lease.release()
        waitState(id, SessionState.DISCONNECTED)
        assertTrue("timer cancelled", sched.live().isEmpty())
        assertEquals(1, conn.attempts.get())
    }

    @Test
    fun closingTheSessionEndsItsLeases() {
        val (id, _) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val ev = Events()
        lease.setListener(ev)
        reg.close(id)
        waitFor("onEnded") { ev.ended.isNotEmpty() }
        assertFalse(lease.isActive)
        assertNull("removed", ev.ended.single())
        lease.release() // no-op after the end
        assertNull(reg.acquireLease(id, "files"))
    }

    @Test
    fun aCleanRemoteCloseEndsLeases() {
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val ev = Events()
        lease.setListener(ev)
        c.drop(null)
        waitState(id, SessionState.DISCONNECTED)
        waitFor("ended") { ev.ended.isNotEmpty() }
        assertEquals(SessionState.DISCONNECTED, ev.ended.single())
        assertFalse(lease.isActive)
        assertEquals(0, info(id).leaseCount)
    }

    @Test
    fun aLeaseTakenWhileConnectingHearsTheFirstConnect() {
        val gate = CountDownLatch(1)
        conn.script = { _, cb, _ ->
            gate.await(5, TimeUnit.SECONDS)
            check(cb.verifyHostKey("ssh-ed25519", keyBlob) == HostKeyVerdict.ACCEPT)
            FakeConnection()
        }
        val s = reg.open(host)
        val lease = reg.acquireLease(s.id, "files")!!
        val ev = Events()
        lease.setListener(ev)
        assertEquals(0, lease.epoch)
        gate.countDown()
        waitState(s.id, SessionState.CONNECTED)
        waitFor("event") { ev.reconnected.isNotEmpty() }
        assertEquals(listOf(1), ev.reconnected.toList())
    }

    // ------------------------------------------------------------------------------------------------ D3 / D4

    @Test
    fun aStaleDropAfterACleanExitNeverReconnects() { // NIT-D3 (sequential form of the race)
        val (id, c) = connected()
        exitShell(c, 0)
        waitState(id, SessionState.DISCONNECTED)
        c.listener!!.invoke(ConnectFailure(FailureCause.CONNECTION_DROPPED, "late reset"))
        Thread.sleep(50)
        assertEquals(SessionState.DISCONNECTED, info(id).state)
        assertTrue(sched.live().isEmpty())
        assertEquals(1, conn.attempts.get())
    }

    @Test
    fun observeFiresAtOnceWhenTheShellEndedBeforeIt() { // NIT-D4
        val inner = FakeTransport()
        val t = RegistryTransport(inner) { _, _, _, _ -> }
        val heardByScreen = CopyOnWriteArrayList<TerminalExit>()
        t.setClosedListener { heardByScreen.add(it) } // a screen installs it first
        inner.end(TerminalExit.exited(0)) // the one delivery ShellChannelTransport makes
        assertEquals(1, heardByScreen.size)
        val heardByRegistry = AtomicInteger()
        t.observe { heardByRegistry.incrementAndGet() }
        assertEquals("observe() fires for an end that came first", 1, heardByRegistry.get())
        t.observe { heardByRegistry.incrementAndGet() }
        assertEquals("only once", 1, heardByRegistry.get())
        // Normal order still works, once.
        val inner2 = FakeTransport()
        val t2 = RegistryTransport(inner2) { _, _, _, _ -> }
        val n2 = AtomicInteger()
        t2.observe { n2.incrementAndGet() }
        inner2.end(TerminalExit.exited(1))
        assertEquals(1, n2.get())
    }

    @Test
    fun aShellAlreadyGoneWhenObservedStillEndsTheSession() { // NIT-D4 path end-to-end
        conn.script = { _, cb, _ ->
            check(cb.verifyHostKey("ssh-ed25519", keyBlob) == HostKeyVerdict.ACCEPT)
            object : SshConnection by FakeConnection() {
                override fun openShell(request: ShellRequest): TerminalTransport {
                    val ft = FakeTransport()
                    // The shell is already gone when the registry gets it (exit before observe()).
                    return object : TerminalTransport by ft {
                        override fun setClosedListener(listener: TerminalTransport.ClosedListener?) {
                            ft.setClosedListener(listener)
                            listener?.onTransportClosed(TerminalExit.exited(0))
                        }
                    }
                }
            }
        }
        val s = reg.open(host)
        waitState(s.id, SessionState.DISCONNECTED)
        assertTrue(sched.live().isEmpty())
    }

    // ------------------------------------------------------------------------------------------------ fix12: RC10-E04 / E05

    /** fix12: every wake the app sends (screen / pause resume, network) at once; CONNECTED sessions only get a probe. */
    private fun wakeAll() {
        reg.onResumed("screen", 4_000); reg.onResumed("pause", 12_000); reg.onNetworkAvailable(); reg.onResumed("screen", 60_000)
    }

    private fun waitProbesIdle(c: FakeConnection, n: Int) { waitFor("$n probes") { c.probes.get() >= n }; Thread.sleep(30) }

    @Test
    fun fix12E04ServerHupWithFilesLeaseShowsEndedKeepsTheConnectionAndNeverConnects() { // RC10-E04
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val (raw, f) = openRawNow(id) // Files' sftp channel
        assertNull(f)
        // Wakes while CONNECTED first: probes only, the generation (and so the shell's end) stays valid.
        wakeAll(); waitProbesIdle(c, 1)
        assertEquals(1, conn.attempts.get())
        // The server kills bash (kill -HUP): OpenSSH sends exit-signal HUP, the channel ends → TerminalExit EXITED + signal.
        waitFor("closed listener") { c.transports.lastOrNull()?.listener != null }
        c.transports.last().end(TerminalExit.signaled("HUP"))
        waitFor("shellEnded") { info(id).shellEnded }
        assertEquals("the workspace shows the ended card (CONNECTED + shellEnded)", SessionState.CONNECTED, info(id).state)
        assertTrue("connection kept for Files", c.open)
        assertEquals(0, c.closeCalls.get())
        assertTrue("Files' sftp channel still open", raw!!.isOpen)
        assertNull(reg.transport(id))
        assertTrue("no timer", sched.live().isEmpty())
        // Typing into the ended shell: the terminal's old transport is all it has; a write reaches no registry path.
        val typed = ready.last().second
        typed.output.write("ls -la\r".toByteArray()); typed.output.flush()
        // ... and every wake after the end: still probes only.
        val probesBefore = c.probes.get()
        wakeAll(); waitProbesIdle(c, probesBefore + 1)
        Thread.sleep(200)
        assertEquals("0 new attempts after the shell end + typing + wakes", 1, conn.attempts.get())
        assertEquals(1, conn.connections.size)
        assertEquals("no shell reopened by itself", 1, c.shells.size)
        assertTrue(info(id).shellEnded)
        assertTrue(c.open)
        assertTrue(reg.events(id).any { it.contains("shell ended, connection kept (leases=2)") })
        // The ended card's Reconnect = a new shell on the SAME connection.
        val before = ready.size
        reg.retry(id)
        waitFor("new shell") { ready.size == before + 1 }
        assertEquals(1, conn.attempts.get())
        assertEquals(2, c.shells.size)
        assertTrue(raw.isOpen)
        raw.close(); lease.release()
    }

    @Test
    fun fix12E04ServerClosedChannelWithoutStatusWithFilesLeaseEndsAfterTheGraceAndKeepsTheConnection() { // RC10-E04
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        waitFor("closed listener") { c.transports.lastOrNull()?.listener != null }
        c.transports.last().end(TerminalExit.disconnected(null)) // channel closed by the server, no exit status
        assertEquals(listOf(SessionRegistry.SHELL_END_GRACE_MS), sched.live().map { it.delayMs })
        sched.runNext() // the grace: the connection is still up → a shell end, not a drop
        waitFor("shellEnded") { info(id).shellEnded }
        assertEquals(SessionState.CONNECTED, info(id).state)
        assertTrue(c.open)
        assertEquals(0, c.closeCalls.get())
        wakeAll(); waitProbesIdle(c, 1)
        assertEquals(1, conn.attempts.get())
        assertTrue(sched.live().isEmpty())
        lease.release()
        waitState(id, SessionState.DISCONNECTED)
        waitFor("closed (on a worker)") { c.closeCalls.get() >= 1 }; Thread.sleep(50)
        assertEquals("closed exactly once when Files lets go", 1, c.closeCalls.get())
    }

    @Test
    fun fix12E05ExitWithFilesLeaseKeepsTheConnectionAndFilesChannelPastThreeSeconds() { // RC10-E05
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val (raw, _) = openRawNow(id)
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        Thread.sleep(3_500) // the emulator saw the whole connection close ~3 s after `exit`
        now += 60_000
        wakeAll(); waitProbesIdle(c, 1)
        assertEquals(SessionState.CONNECTED, info(id).state)
        assertTrue(info(id).shellEnded)
        assertTrue("connection kept while Files holds its lease", c.open)
        assertEquals(0, c.closeCalls.get())
        assertTrue("Files' sftp channel kept", raw!!.isOpen)
        assertEquals("nobody closed Files' channel", 0, c.raws.single().closeCalls.get())
        assertTrue(sched.live().isEmpty())
        // Reconnect on the ended card reuses the connection (vc9 U5/D6: no new login).
        reg.retry(id)
        waitFor("shell reopened") { !info(id).shellEnded && reg.transport(id) != null }
        assertEquals(1, conn.attempts.get())
        assertEquals(1, conn.connections.size)
        assertEquals(2, c.shells.size)
        assertTrue(raw.isOpen)
        raw.close(); lease.release()
        assertEquals(SessionState.CONNECTED, info(id).state) // the new shell keeps it
    }

    @Test
    fun fix12E05OnlyFilesLettingGoAfterExitClosesTheConnectionExactlyOnce() { // RC10-E05: what the emulator hit
        // FilesHub releases its lease 20 s after its screen is destroyed (queueRelease). With the shell already ended,
        // that is the session's end by design: DISCONNECTED, the connection closed once, nothing reconnects by itself.
        val (id, c) = connected()
        val lease = reg.acquireLease(id, "files")!!
        val (raw, _) = openRawNow(id)
        exitShell(c, 0)
        waitFor("shellEnded") { info(id).shellEnded }
        raw!!.close()
        assertEquals(SessionState.CONNECTED, info(id).state)
        assertEquals(0, c.closeCalls.get())
        lease.release()
        waitState(id, SessionState.DISCONNECTED)
        waitFor("closed (on a worker)") { c.closeCalls.get() >= 1 }; Thread.sleep(50)
        assertEquals(1, c.closeCalls.get())
        assertTrue(reg.events(id).any { it.contains("last lease released after shell end, closing connection") })
        wakeAll(); Thread.sleep(100)
        assertEquals("an ended session never reconnects by itself", 1, conn.attempts.get())
        assertTrue(sched.live().isEmpty())
    }
}
