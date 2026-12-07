package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostKeyCheck
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SoftwareVaultCipher
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultKind
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FakeTransport : TerminalTransport {
    private val input = ByteArrayInputStream(ByteArray(0))
    private val output = ByteArrayOutputStream()
    @Volatile var closed = false
    /** Every resize the registry passed through (cols, rows, wPx, hPx) — BUG-03. */
    val resizes = CopyOnWriteArrayList<List<Int>>()
    @Volatile var listener: TerminalTransport.ClosedListener? = null
    override fun getInput(): InputStream = input
    override fun getOutput(): OutputStream = output
    override fun resize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) { resizes.add(listOf(columns, rows, widthPixels, heightPixels)) }
    override fun close() { closed = true }
    private var ended: TerminalExit? = null
    // 0.5 fake audit: an end before the listener is kept and delivered when it's set, like ShellChannelTransport.
    override fun setClosedListener(listener: TerminalTransport.ClosedListener?) {
        val e = synchronized(this) { this.listener = listener; ended }
        if (e != null) listener?.onTransportClosed(e)
    }
    /** The remote side ends the shell (BUG-06). The registry sets the listener on its own thread just after the
     *  transport appears, so wait for it (≤ 5 s; C08 Nov 14: a loaded build host hit the gap once → NPE here); past that the
     *  end is kept and delivered when the listener is set (0.5 audit: no NPE path left). */
    fun end(exit: TerminalExit) {
        val until = System.currentTimeMillis() + 5_000
        while (listener == null && System.currentTimeMillis() < until) Thread.sleep(5)
        val l = synchronized(this) { ended = exit; listener }
        l?.onTransportClosed(exit)
    }
}

class FakeConnection : SshConnection {
    @Volatile var open = true
    @Volatile var listener: ((ConnectFailure?) -> Unit)? = null
    val shells = CopyOnWriteArrayList<ShellRequest>()
    override val isOpen get() = open
    /** fix10b-core (RC9-E17): like NetConnection, the latest shell's open time (here 100 + shells opened). */
    override val serverInfo: Map<String, String> get() = mapOf("server" to "SSH-2.0-OpenSSH_10.2") +
        (if (transports.isEmpty()) emptyMap() else mapOf(ServerInfoKeys.SHELL_OPEN_MS to (shellOpenBase + transports.size).toString()))
    /** fix12 (item 4): per-connection base of the SHELL_OPEN_MS figure (default 100 = the RC9-E17 tests' numbers). */
    @Volatile var shellOpenBase = 100
    /** fix12 (RC10-E01): what the engine would report as the end trigger / gap-9 diagnostics of this connection. */
    @Volatile var trigger: String? = null
    @Volatile var diag: String? = null
    override val endTrigger: String? get() = trigger
    override val diagnostics: String? get() = diag
    /** 0.3 (conn03): the engine's raw end detail (WebSocket close reason / read error) + the server's silence at the drop. */
    @Volatile var detail: String? = null
    @Volatile var inboundAge: Long = -1
    override val endDetail: String? get() = detail
    override val inboundAgeMs: Long get() = inboundAge
    val transports = CopyOnWriteArrayList<FakeTransport>()
    override fun openShell(request: ShellRequest): TerminalTransport { shells.add(request); return FakeTransport().also(transports::add) }
    val execs = CopyOnWriteArrayList<String>()
    @Volatile var execResult: (String) -> ExecOutput = { ExecOutput("hi\n".toByteArray(), ByteArray(0), 0, null, false, false) }
    override fun exec(command: String, timeoutMs: Long): ExecOutput { execs.add(command); return execResult(command) }
    /** fix12 (C04 09:10): blocks the attempt inside setDisconnectListener (between "connection up" and CONNECTED). */
    @Volatile var listenerGate: Pair<CountDownLatch, CountDownLatch>? = null
    override fun setDisconnectListener(listener: (ConnectFailure?) -> Unit) {
        this.listener = listener
        listenerGate?.let { (entered, release) -> entered.countDown(); release.await(5, TimeUnit.SECONDS) }
    }
    /** fix12: how often the registry closed this connection (each replaced / dropped connection: exactly once). */
    val closeCalls = AtomicInteger()
    override fun close() { closeCalls.incrementAndGet(); open = false; for (r in raws) r.end(connectionLost = true) }
    fun drop(cause: ConnectFailure?) { open = false; for (r in raws) r.end(connectionLost = true); listener!!.invoke(cause) }
    /** fix12: the engine reports a drop but never closed anything itself (socket / channels still "open" here). */
    fun dropWithoutClosing(cause: ConnectFailure?) { listener!!.invoke(cause) }

    // 0.2 (conn-fix): raw channels (SFTP subsystem / exec). [rawFailure] non-null = the server refuses the open.
    val raws = CopyOnWriteArrayList<FakeRaw>()
    @Volatile var rawFailure: ConnectFailure? = null
    override fun openRaw(request: com.lulabs.consolu.core.ssh.RawChannelRequest): com.lulabs.consolu.core.ssh.RawChannel {
        rawFailure?.let { throw it }
        if (!open) throw ConnectFailure(FailureCause.CONNECTION_DROPPED, "not connected")
        return FakeRaw(request).also(raws::add)
    }

    // Network-change probe (SHOULD-02): counts calls; [alive] = false plays a dead socket (the drop is reported).
    val probes = AtomicInteger()
    @Volatile var alive = true
    @Volatile var probeGate: CountDownLatch? = null
    override fun checkAlive(): Boolean {
        probes.incrementAndGet()
        probeGate?.await(5, TimeUnit.SECONDS)
        if (!alive) drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "keepalive timeout"))
        return alive
    }
}

/** A raw channel of [FakeConnection]: no data; [end] plays the server / the connection ending it. */
class FakeRaw(val request: com.lulabs.consolu.core.ssh.RawChannelRequest) : com.lulabs.consolu.core.ssh.RawChannel {
    private val lock = Any()
    private var listener: ((com.lulabs.consolu.core.ssh.RawChannelEnd) -> Unit)? = null
    @Volatile var ended: com.lulabs.consolu.core.ssh.RawChannelEnd? = null
    val closeCalls = AtomicInteger()
    override val input: InputStream = ByteArrayInputStream(ByteArray(0))
    override val output: OutputStream = ByteArrayOutputStream()
    override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
    override val exitStatus: Int? get() = ended?.exitStatus
    override val isOpen: Boolean get() = ended == null
    override fun setOnClosed(listener: ((com.lulabs.consolu.core.ssh.RawChannelEnd) -> Unit)?) {
        val e = synchronized(lock) { this.listener = listener; ended }
        if (e != null && listener != null) listener(e)
    }
    override fun close() { closeCalls.incrementAndGet(); end(connectionLost = false) }
    fun end(connectionLost: Boolean, status: Int? = null) {
        val l = synchronized(lock) {
            if (ended != null) return
            ended = com.lulabs.consolu.core.ssh.RawChannelEnd(status, null, connectionLost)
            listener.also { listener = null }
        }
        l?.invoke(ended!!)
    }
}

/** Scripted connector: [script] plays the server side for each attempt. */
class FakeConnector(var script: (ConnectRequest, ConnectCallbacks, CancelCheck) -> SshConnection) : SshConnector {
    val attempts = AtomicInteger()
    val connections = CopyOnWriteArrayList<FakeConnection>()
    override fun connect(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection {
        attempts.incrementAndGet()
        return script(request, callbacks, cancel).also { (it as? FakeConnection)?.let(connections::add) }
    }
}

class ManualScheduler : Scheduler {
    class Task(val delayMs: Long, val r: Runnable) { @Volatile var cancelled = false }
    val tasks = CopyOnWriteArrayList<Task>()
    override fun schedule(delayMs: Long, r: Runnable): Cancellable {
        val t = Task(delayMs, r); tasks.add(t); return Cancellable { t.cancelled = true }
    }
    fun live() = tasks.filter { !it.cancelled }
    fun runNext(): Task { val t = live().first(); tasks.remove(t); t.r.run(); return t }
}

class SessionRegistryTest {
    private lateinit var dir: File
    private val direct = Notifier { it.run() }
    private var now = 1_000_000L
    /** What the registry's NetworkMonitor reports (SHOULD-02 seam). */
    @Volatile private var online = true
    /** 0.3 (conn03): what NetworkMonitor.describe reports ("<handle>/<transports>"). */
    @Volatile private var netDesc: String? = null
    private val clock = { now }
    private val pool = Executors.newCachedThreadPool()
    private lateinit var hosts: HostStore
    private lateinit var keys: SshKeyStore
    private lateinit var known: KnownHostsStore
    private lateinit var settings: SettingsStore
    private lateinit var cf: CfIdentityStore
    private lateinit var vault: Vault
    private lateinit var sched: ManualScheduler
    private lateinit var conn: FakeConnector
    private lateinit var reg: SessionRegistry
    private val prompts = CopyOnWriteArrayList<Prompt>()
    /** fix12 (RC10-E01): every line the registry's eventLog hook produced. */
    private val logged = CopyOnWriteArrayList<String>()
    private var onFirst = 0
    private var onEmpty = 0

    private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    private val otherBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 9 }
    private val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("consolu-session-test").toFile()
        vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        settings = SettingsStore(File(dir, "settings.json"), direct)
        cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        sched = ManualScheduler()
        conn = FakeConnector { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 5_000,
            network = object : NetworkMonitor {
                override fun isOnline() = online
                override fun describe(): String? = netDesc
            }, eventLog = { logged.add(it) })
        reg.promptHandler = PromptHandler { prompts.add(it) }
        reg.onFirst = { onFirst++ }
        reg.onEmpty = { onEmpty++ }
        hosts.save(host)
    }

    @After
    fun tearDown() {
        reg.closeAll()
        pool.shutdownNow()
        pool.awaitTermination(5, TimeUnit.SECONDS)
        dir.deleteRecursively()
    }

    private fun acceptKeyThenConnect(cb: ConnectCallbacks, blob: ByteArray = keyBlob): FakeConnection {
        when (cb.verifyHostKey("ssh-ed25519", blob)) {
            HostKeyVerdict.ACCEPT -> {}
            HostKeyVerdict.REJECT -> throw ConnectFailure(FailureCause.UNKNOWN, "rejected")
            HostKeyVerdict.MISMATCH -> throw ConnectFailure(FailureCause.UNKNOWN, "mismatch")
        }
        return FakeConnection()
    }

    private fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what; sessions=${reg.sessions()}")
            Thread.sleep(5)
        }
    }

    private fun state(id: String) = reg.session(id)?.state

    private fun waitState(id: String, s: SessionState) = waitFor("$id → $s") { state(id) == s }

    private inline fun <reified T : Prompt> nextPrompt(): T {
        waitFor("prompt ${T::class.java.simpleName}") { prompts.any { it is T && !it.isDone } }
        return prompts.first { it is T && !it.isDone } as T
    }

    private fun trustKnown() = known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")

    @Test
    fun tofuAcceptThenConnectedAndShellReady() {
        val ready = CopyOnWriteArrayList<String>()
        reg.addListener(object : SessionListener { override fun onShellReady(sessionId: String, transport: TerminalTransport) { ready.add(sessionId) } })
        val s = reg.open(host)
        assertEquals(SessionState.CONNECTING, s.state)
        assertEquals(1, onFirst)
        val p = nextPrompt<Prompt.HostKey>()
        assertEquals("box.example:22", p.knownHostId)
        assertEquals(KnownHostsStore.fingerprintOf(keyBlob), p.fingerprint)
        p.accept()
        waitState(s.id, SessionState.CONNECTED)
        assertTrue(known.check("box.example:22", "ssh-ed25519", keyBlob) is HostKeyCheck.Match)
        assertEquals(now, hosts.get("h1")!!.lastConnectedAt)
        waitFor("shell ready") { ready.contains(s.id) }
        assertNotNull(reg.transport(s.id))
        assertNull("no tmux by default", conn.connections.single().shells.single().command)
        assertEquals("SSH-2.0-OpenSSH_10.2", reg.session(s.id)!!.serverInfo["server"])
        assertEquals("same host → same session", s.id, reg.open(host).id)
        assertEquals(1, conn.attempts.get())
    }

    @Test
    fun execRunsOnTheLiveConnectionAndReportsOnce() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        val got = CopyOnWriteArrayList<Pair<ExecOutput?, ConnectFailure?>>()
        reg.exec(s.id, "echo hi", 5_000) { o, f -> got.add(o to f) }
        waitFor("exec done") { got.size == 1 }
        val (o, f) = got.single()
        assertNull(f); assertTrue(o!!.ok); assertEquals("hi\n", o.stdoutText())
        val c = conn.connections.single()
        assertEquals(listOf("echo hi"), c.execs.toList())
        assertEquals("exec reuses the login: no new connect", 1, conn.attempts.get())
        // remote failure (exit 1) is a result, not a ConnectFailure
        c.execResult = { ExecOutput(ByteArray(0), "nope".toByteArray(), 1, null, false, false) }
        reg.exec(s.id, "false", 5_000) { o2, f2 -> got.add(o2 to f2) }
        waitFor("exec 2 done") { got.size == 2 }
        assertNull(got[1].second); assertEquals(1, got[1].first!!.exitCode); assertFalse(got[1].first!!.ok)
        // engine error → ConnectFailure on the callback, session untouched
        c.execResult = { throw ConnectFailure(FailureCause.CONNECTION_DROPPED, "gone") }
        reg.exec(s.id, "x", 5_000) { o3, f3 -> got.add(o3 to f3) }
        waitFor("exec 3 done") { got.size == 3 }
        assertNull(got[2].first); assertEquals(FailureCause.CONNECTION_DROPPED, got[2].second!!.reason)
        // not connected / unknown session → CONNECTION_DROPPED, nothing runs
        reg.exec("nope", "echo", 5_000) { o4, f4 -> got.add(o4 to f4) }
        waitFor("exec 4 done") { got.size == 4 }
        assertEquals(FailureCause.CONNECTION_DROPPED, got[3].second!!.reason)
        assertEquals(3, c.execs.size)
    }

    @Test
    fun hostKeyRejectedFailsWithoutRetry() {
        val s = reg.open(host)
        nextPrompt<Prompt.HostKey>().cancel()
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.HOST_KEY_REJECTED, reg.session(s.id)!!.failure)
        assertTrue(sched.live().isEmpty())
        assertTrue(known.all().isEmpty())
    }

    @Test
    fun changedHostKeyIsMismatchAndNeverPrompts() {
        trustKnown()
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb, otherBlob) }
        val s = reg.open(host)
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.HOST_KEY_CHANGED, reg.session(s.id)!!.failure)
        assertTrue(prompts.isEmpty())
        assertEquals(KnownHostsStore.fingerprintOf(keyBlob), known.get("box.example:22")!!.fingerprint)
        // ui's mismatch screen reads the presented key from serverInfo
        val si = reg.session(s.id)!!.serverInfo
        assertEquals(KnownHostsStore.fingerprintOf(otherBlob), si[ServerInfoKeys.PRESENTED_FINGERPRINT])
        assertEquals("ssh-ed25519", si[ServerInfoKeys.PRESENTED_TYPE])
    }

    @Test
    fun engineErrorFailsTheCardInsteadOfHanging() {
        conn.script = { _, _, _ -> throw NoClassDefFoundError("simulated engine linkage error") }
        val s = reg.open(host)
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.UNKNOWN, reg.session(s.id)!!.failure)
    }

    @Test
    fun firstConnectFailureIsFinalUserRetryWorks() {
        trustKnown()
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.TIMEOUT, "timed out") }
        val s = reg.open(host)
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.TIMEOUT, reg.session(s.id)!!.failure)
        assertTrue("no auto-retry on the first connect", sched.live().isEmpty())
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.retry(s.id)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(2, conn.attempts.get())
    }

    /** REQUEST 2 plumbing (rc3-fix): ConnectFailure.netCode reaches SessionInfo.netCode and is cleared on CONNECTED. */
    @Test
    fun netCodeReachesSessionInfoAndClearsOnConnect() {
        trustKnown()
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.DNS, "no such name", netCode = "dns") }
        val s = reg.open(host)
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.DNS, reg.session(s.id)!!.failure)
        assertEquals("dns", reg.session(s.id)!!.netCode)
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.ACCESS_BAD_ORIGIN, "HTTP 404", netCode = "access_route_missing") }
        reg.retry(s.id)
        waitFor("second failure") { conn.attempts.get() == 2 && state(s.id) == SessionState.FAILED }
        assertEquals("access_route_missing", reg.session(s.id)!!.netCode)
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.retry(s.id)
        waitState(s.id, SessionState.CONNECTED)
        assertNull("cleared on CONNECTED", reg.session(s.id)!!.netCode)
        assertNull(reg.session(s.id)!!.failure)
    }

    @Test
    fun dropReconnectsWithBackoffThenGivesUp() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        assertEquals(1, reg.session(s.id)!!.attempt)
        assertEquals(now + 1_000, reg.session(s.id)!!.nextRetryAtMs)
        val delays = ArrayList<Long>()
        for (i in 1 until SessionRegistry.MAX_RECONNECT_ATTEMPTS) {
            waitFor("timer $i") { sched.live().isNotEmpty() }
            val before = conn.attempts.get()
            delays.add(sched.runNext().delayMs)
            waitFor("attempt $i ran") { conn.attempts.get() > before && (sched.live().isNotEmpty() || state(s.id) == SessionState.FAILED) }
        }
        waitFor("last timer") { sched.live().isNotEmpty() || state(s.id) == SessionState.FAILED }
        if (state(s.id) != SessionState.FAILED) { delays.add(sched.runNext().delayMs) }
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.UNREACHABLE, reg.session(s.id)!!.failure)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L), delays)
        assertEquals(1 + 12, conn.attempts.get())
    }

    /**
     * 1.0 (home10, M12): SessionInfo.autoReconnects counts only AUTOMATIC reconnects (a drop → timer attempt), never the first
     * connect, never the user's "Retry now" while RECONNECTING, never a Reconnect from the ended card — the workspace's
     * "Reconnected · new shell" note keys on it (dev-phone-vc38: a new shell opened unseen while the editor was in front).
     */
    @Test
    fun autoReconnectsCountsOnlyAutomaticReconnects() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals("first connect", 0, reg.session(s.id)!!.autoReconnects)
        conn.connections[0].drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        assertEquals("still reconnecting", 0, reg.session(s.id)!!.autoReconnects)
        sched.runNext() // the reconnect timer (trigger=drop) → attempt → CONNECTED
        waitState(s.id, SessionState.CONNECTED)
        assertEquals("timer reconnect", 1, reg.session(s.id)!!.autoReconnects)
        assertEquals(2, conn.connections.size)
        // The user's "Retry now" on the reconnecting banner: a user-started attempt → no new note.
        conn.connections[1].drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        reg.retry(s.id)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("third connection") { conn.connections.size == 3 }
        assertEquals("Retry now is user-started", 1, reg.session(s.id)!!.autoReconnects)
        // A resume probe (screen back) after another drop counts again: the service brought it back on its own.
        conn.connections[2].drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        reg.onResumed("screen", 270_000)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals("resume reconnect", 2, reg.session(s.id)!!.autoReconnects)
        val attemptLine = Regex(" attempt (\\d+ trigger=.*)$")
        val attempts = logged.mapNotNull { attemptLine.find(it)?.groupValues?.get(1) }
        assertEquals(listOf("1 trigger=first", "1 trigger=drop", "1 trigger=user", "1 trigger=resume src=screen"), attempts)
    }

    @Test
    fun reconnectSucceedsAndNonRetryableDropFails() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.connections[0].drop(ConnectFailure(FailureCause.NETWORK_LOST, "wifi"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(0, reg.session(s.id)!!.attempt)
        conn.connections[1].drop(ConnectFailure(FailureCause.PROTOCOL, "bad packet"))
        waitState(s.id, SessionState.FAILED)
        assertTrue(sched.live().isEmpty())
    }

    // ---- lane polish: BUG-03 (PTY size survives reconnects) + BUG-06 (shell `exit` ends the session)

    @Test
    fun reconnectReopensTheShellAtTheTerminalsSize() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport") { reg.transport(s.id) != null }
        val first = conn.connections.single().shells.single()
        assertEquals("nothing measured yet → 80x24", listOf(80, 24), listOf(first.cols, first.rows))
        val t = reg.transport(s.id)!!
        t.resize(49, 42, 980, 1260)
        t.resize(60, 20, 1200, 600)
        assertEquals("resizes reach the channel", listOf(listOf(49, 42, 980, 1260), listOf(60, 20, 1200, 600)),
            conn.connections.single().transports.single().resizes.toList())
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext()
        waitState(s.id, SessionState.CONNECTED)
        val again = conn.connections[1].shells.single()
        assertEquals("the reconnect's pty-req carries the last size", listOf(60, 20, 1200, 600),
            listOf(again.cols, again.rows, again.widthPx, again.heightPx))
        // A session opened later starts at the newest size any terminal reported (same view).
        val h2 = host.copy(id = "h2", name = "box2", hostname = "box2.example")
        hosts.save(h2)
        known.trust(KnownHost.idFor(h2), "ssh-ed25519", keyBlob, "box2")
        val s2 = reg.open(h2)
        waitState(s2.id, SessionState.CONNECTED)
        val third = conn.connections[2].shells.single()
        assertEquals(listOf(60, 20), listOf(third.cols, third.rows))
    }

    @Test
    fun shellExitEndsTheSessionAndClosesTheConnection() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport") { reg.transport(s.id) != null }
        val t = reg.transport(s.id)!!
        val c = conn.connections.single()
        c.transports.single().end(TerminalExit.exited(0))
        waitState(s.id, SessionState.DISCONNECTED)
        waitFor("connection closed") { !c.open }
        assertNull(reg.session(s.id)!!.failure)
        assertNull(reg.transport(s.id))
        assertFalse(reg.session(s.id)!!.isLive)
        assertTrue("no auto-reconnect", sched.live().isEmpty())
        assertEquals(1, conn.attempts.get())
        // The terminal's listener, registered after the end, still hears it (pending delivery).
        val heard = CopyOnWriteArrayList<TerminalExit>()
        t.setClosedListener { heard.add(it) }
        assertEquals(TerminalExit.Kind.EXITED, heard.single().kind)
        assertEquals(0, heard.single().exitStatus)
    }

    private fun connectedShell(): Pair<String, FakeConnection> {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport") { reg.transport(s.id) != null }
        return s.id to conn.connections.last()
    }

    @Test
    fun ourOwnShellCloseIsNotAnEnd() {
        val (id, c) = connectedShell()
        // The terminal listens first this time: it hears the end at once.
        val heard = CopyOnWriteArrayList<TerminalExit>()
        reg.transport(id)!!.setClosedListener { heard.add(it) }
        c.transports.single().end(TerminalExit.closedByUser())
        assertEquals(TerminalExit.Kind.CLOSED, heard.single().kind)
        assertTrue(sched.live().isEmpty())
        assertEquals(SessionState.CONNECTED, state(id))
        assertTrue(c.open)
    }

    @Test
    fun shellEndThenConnectionDropStillReconnects() {
        val (id, c) = connectedShell()
        c.transports.single().end(TerminalExit.disconnected(null))
        assertEquals("waits for the connection to speak first", SessionState.CONNECTED, state(id))
        assertEquals(listOf(SessionRegistry.SHELL_END_GRACE_MS), sched.live().map { it.delayMs })
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        sched.runNext() // the grace check: the drop already took over
        assertEquals(SessionState.RECONNECTING, state(id))
        sched.runNext() // the reconnect timer
        waitState(id, SessionState.CONNECTED)
        assertEquals(2, conn.attempts.get())
    }

    @Test
    fun serverClosedChannelOnALiveConnectionEndsAfterTheGrace() {
        val (id, c) = connectedShell()
        c.transports.single().end(TerminalExit.disconnected(null))
        assertEquals(SessionState.CONNECTED, state(id))
        assertTrue(c.open)
        sched.runNext()
        waitState(id, SessionState.DISCONNECTED)
        waitFor("connection closed") { !c.open }
        assertTrue(sched.live().isEmpty())
        assertNull(reg.transport(id))
    }

    @Test
    fun cleanRemoteCloseIsDisconnected() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.connections.single().drop(null)
        waitState(s.id, SessionState.DISCONNECTED)
        assertTrue(sched.live().isEmpty())
        assertFalse(reg.session(s.id)!!.isLive)
        reg.clearEnded()
        assertTrue(reg.sessions().isEmpty())
        assertEquals(1, onEmpty)
    }

    @Test
    fun networkLostPausesTimersAvailableRetriesNow() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        reg.onNetworkLost()
        assertTrue(sched.live().isEmpty())
        assertNull(reg.session(s.id)!!.nextRetryAtMs)
        reg.onNetworkAvailable()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(2, conn.attempts.get())
    }

    @Test
    fun passwordPromptSaveThenReusedWithoutPrompt() {
        trustKnown()
        val got = CopyOnWriteArrayList<String>()
        conn.script = { _, cb, _ ->
            acceptKeyThenConnect(cb).also {
                val pw = cb.password("Password:", false) ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled")
                got.add(String(pw))
            }
        }
        val s = reg.open(host)
        val p = nextPrompt<Prompt.Password>()
        p.submit("pa55".toCharArray(), save = true)
        waitState(s.id, SessionState.CONNECTED)
        val auth = hosts.get("h1")!!.auth
        assertTrue(auth is HostAuth.Password)
        val ref = (auth as HostAuth.Password).secretRef
        assertEquals(VaultKind.PASSWORD, vault.info(ref)!!.kind)
        assertFalse(File(dir, "vault.json").readText().contains("pa55"))
        reg.close(s.id)
        assertEquals(1, onEmpty)
        val s2 = reg.open(hosts.get("h1")!!)
        waitState(s2.id, SessionState.CONNECTED)
        assertEquals(listOf("pa55", "pa55"), got)
        assertEquals(1, prompts.count { it is Prompt.Password })
    }

    @Test
    fun closeWhilePromptingCancelsPrompt() {
        val s = reg.open(host)
        val p = nextPrompt<Prompt.HostKey>()
        reg.close(s.id)
        assertTrue(p.isDone)
        assertNull(reg.session(s.id))
        assertEquals(1, onEmpty)
        waitFor("prompt list empty") { reg.pendingPrompts().isEmpty() }
    }

    @Test
    fun tmuxAutoAttachSendsCommand() {
        trustKnown()
        hosts.save(host.copy(tmuxAutoAttach = true))
        val s = reg.open(hosts.get("h1")!!)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(SessionRegistry.tmuxCommand(), conn.connections.single().shells.single().command)
        assertTrue(reg.session(s.id)!!.tmux)
        val cmd = SessionRegistry.tmuxCommand()
        assertTrue(cmd.contains("tmux new-session -A -s consolu"))
        assertTrue(cmd.startsWith("sh -c '") && cmd.endsWith("'") && cmd.count { it == '\'' } == 2)
    }

    @Test
    fun accessServiceTokenAndBrowserSignIn() {
        val tokenHost = host.copy(id = "h2", route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken("PLACEHOLDER")))
        val t = cf.addServiceToken("CI", "ssh.example.com", "id123.access".toCharArray(), "sec456".toCharArray())
        hosts.save(tokenHost.copy(route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken(t.id))))
        known.trust("cf:ssh.example.com", "ssh-ed25519", keyBlob, "x")
        val seen = CopyOnWriteArrayList<String>()
        conn.script = { req, cb, _ ->
            when (val sec = cb.accessCredential("ssh.example.com", false)) {
                is AccessSecret.ServiceToken -> seen.add(String(sec.clientId) + "/" + String(sec.clientSecret))
                is AccessSecret.AppToken -> seen.add("jwt:" + String(sec.jwt))
                null -> throw ConnectFailure(FailureCause.ACCESS_SIGN_IN_CANCELLED, "no")
            }
            acceptKeyThenConnect(cb)
        }
        val s = reg.open(hosts.get("h2")!!)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(listOf("id123.access/sec456"), seen)

        val browserHost = host.copy(id = "h3", route = Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn))
        hosts.save(browserHost)
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        val jwt = "e30." + enc.encodeToString("{\"email\":\"me@example.com\",\"exp\":${(now / 1000) + 3600}}".toByteArray()) + ".sig"
        val s3 = reg.open(browserHost)
        nextPrompt<Prompt.AccessSignIn>().complete(jwt.toCharArray())
        waitState(s3.id, SessionState.CONNECTED)
        val ident = cf.browserFor("ssh.example.com")!!
        assertEquals("me@example.com", ident.email)
        assertEquals("jwt:$jwt", seen.last())
        // Second connect reuses the saved token, no new prompt.
        reg.close(s3.id)
        val s4 = reg.open(browserHost)
        waitState(s4.id, SessionState.CONNECTED)
        assertEquals(1, prompts.count { it is Prompt.AccessSignIn })
    }

    @Test
    fun pendingEngineFailsClearly() {
        val r = SessionRegistry({ PendingNetConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock)
        val s = r.open(host)
        waitFor("engine missing") { r.session(s.id)?.state == SessionState.FAILED }
        assertEquals(FailureCause.ENGINE_MISSING, r.session(s.id)!!.failure)
        r.closeAll()
    }

    // ------------------------------------------------------------- security review 0.1: SHOULD-02 (offline) / SHOULD-03

    /**
     * SHOULD-02 regression: before the fix a drop while offline ran 12 attempts in 1+2+4+8+15+30×7 = 240 s of backoff,
     * went FAILED and onNetworkAvailable ignored it. Now: no attempt while offline, then reconnect when the network is back.
     */
    @Test
    fun dropWhileOfflineOver240sThenNetworkBackReconnects() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        online = false
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "keepalive timeout"))
        waitState(s.id, SessionState.RECONNECTING)
        assertNull("waiting for the network, no countdown", reg.session(s.id)!!.nextRetryAtMs)
        assertEquals(1, reg.session(s.id)!!.attempt)
        var waited = 0L
        while (waited <= 240_000L) {
            waitFor("offline recheck armed") { sched.live().size == 1 }
            val t = sched.runNext()
            assertEquals(SessionRegistry.OFFLINE_RECHECK_MS, t.delayMs)
            waited += t.delayMs
            now += t.delayMs
        }
        assertTrue("waited ${waited / 1000} s offline", waited > 240_000L)
        assertEquals(SessionState.RECONNECTING, state(s.id))
        assertEquals("no connect attempt while offline", 1, conn.attempts.get())
        assertEquals("no attempt consumed", 1, reg.session(s.id)!!.attempt)
        online = true
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.onNetworkAvailable()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(2, conn.attempts.get())
        assertEquals(0, reg.session(s.id)!!.attempt)
        assertTrue("offline recheck cancelled", sched.live().isEmpty())
    }

    /** Offline during a backoff or during an attempt: the attempt number isn't used up; the 30 s recheck finds the network. */
    @Test
    fun offlineDuringBackoffOrAttemptWaitsWithoutUsingAttempts() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        assertEquals(1_000L, sched.live().single().delayMs)
        // the network goes away during the attempt: the failure doesn't count
        conn.script = { _, _, _ -> online = false; throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        sched.runNext()
        waitFor("attempt 1 failed offline") { conn.attempts.get() == 2 && sched.live().isNotEmpty() }
        assertEquals(1, reg.session(s.id)!!.attempt)
        assertNull(reg.session(s.id)!!.nextRetryAtMs)
        assertEquals(SessionRegistry.OFFLINE_RECHECK_MS, sched.live().single().delayMs)
        sched.runNext() // still offline: re-armed, no attempt
        assertEquals(2, conn.attempts.get())
        assertEquals(SessionRegistry.OFFLINE_RECHECK_MS, sched.live().single().delayMs)
        // the network callback never comes (e.g. registerNetworkCallback failed): the recheck finds it
        online = true
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        sched.runNext()
        waitFor("attempt 1 retried online") { conn.attempts.get() == 3 && sched.live().isNotEmpty() }
        assertEquals("online failure counts", 2, reg.session(s.id)!!.attempt)
        assertEquals(2_000L, sched.live().single().delayMs)
        // offline while the 2 s backoff runs: the timer waits instead of burning attempt 2
        online = false
        sched.runNext()
        assertEquals(3, conn.attempts.get())
        assertEquals(2, reg.session(s.id)!!.attempt)
        assertNull(reg.session(s.id)!!.nextRetryAtMs)
        assertEquals(SessionRegistry.OFFLINE_RECHECK_MS, sched.live().single().delayMs)
        online = true
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.onNetworkAvailable()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(4, conn.attempts.get())
    }

    /** A session that ran out of reconnects (dead path the system called online) or first-connected offline is revived. */
    @Test
    fun networkFailedSessionsAreRevivedOthersAreNot() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        var guard = 0
        while (true) {
            waitFor("timer or failed") { sched.live().isNotEmpty() || state(s.id) == SessionState.FAILED }
            if (state(s.id) == SessionState.FAILED) break
            val before = conn.attempts.get()
            sched.runNext()
            waitFor("attempt ran") { conn.attempts.get() > before && (sched.live().isNotEmpty() || state(s.id) == SessionState.FAILED) }
            assertTrue(++guard < 20)
        }
        assertEquals(1 + SessionRegistry.MAX_RECONNECT_ATTEMPTS, conn.attempts.get())
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.onNetworkAvailable()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(2 + SessionRegistry.MAX_RECONNECT_ATTEMPTS, conn.attempts.get())
        // a non-network failure (protocol error) is not revived
        conn.connections.last().drop(ConnectFailure(FailureCause.PROTOCOL, "bad packet"))
        waitState(s.id, SessionState.FAILED)
        val n = conn.attempts.get()
        reg.onNetworkAvailable()
        Thread.sleep(50)
        assertEquals(SessionState.FAILED, state(s.id))
        assertEquals(n, conn.attempts.get())
        reg.close(s.id)
        // a first connect that failed while offline comes back by itself; one that failed online doesn't
        online = false
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        val s2 = reg.open(host)
        waitState(s2.id, SessionState.FAILED)
        online = true
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.onNetworkAvailable()
        waitState(s2.id, SessionState.CONNECTED)
        reg.close(s2.id)
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "no route") }
        val s3 = reg.open(host)
        waitState(s3.id, SessionState.FAILED)
        val m = conn.attempts.get()
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) }
        reg.onNetworkAvailable()
        Thread.sleep(50)
        assertEquals(SessionState.FAILED, state(s3.id))
        assertEquals(m, conn.attempts.get())
    }

    /** SHOULD-03: onAvailable fires once per network (Wi-Fi joining while cell is up): one attempt in flight, not two. */
    @Test
    fun duplicateNetworkAvailableStartsOneAttempt() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        conn.script = { _, cb, _ -> entered.countDown(); gate.await(5, TimeUnit.SECONDS); acceptKeyThenConnect(cb) }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        reg.onNetworkAvailable() // Wi-Fi
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        reg.onNetworkAvailable() // cell, while the first attempt is still connecting
        reg.onNetworkAvailable()
        assertTrue("backoff timer cancelled", sched.live().isEmpty())
        assertEquals(2, conn.attempts.get())
        gate.countDown()
        waitState(s.id, SessionState.CONNECTED)
        Thread.sleep(100)
        assertEquals("exactly one reconnect attempt", 2, conn.attempts.get())
        assertEquals(2, conn.connections.size)
        assertTrue(conn.connections[1].open)
    }

    /** SHOULD-03: a newer attempt (user Retry) closes the superseded attempt's password sheet; its late answer goes nowhere. */
    @Test
    fun supersededAttemptsPasswordPromptIsCancelled() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        val results = CopyOnWriteArrayList<String>()
        conn.script = { _, cb, _ ->
            val c = acceptKeyThenConnect(cb)
            val pw = cb.password("Password:", false)
            if (pw == null) { results.add("cancelled"); throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled") }
            results.add(String(pw))
            c
        }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext()
        val first = nextPrompt<Prompt.Password>()
        reg.retry(s.id)
        waitFor("old sheet closed") { first.isDone }
        assertTrue(first.cancelled)
        waitFor("old attempt gave up at once (not after the 5 s prompt timeout)", timeoutMs = 2_000) { results.contains("cancelled") }
        val second = nextPrompt<Prompt.Password>()
        assertTrue(second !== first)
        assertEquals(listOf<Prompt>(second), reg.pendingPrompts())
        first.submit("old".toCharArray(), false) // late answer on the closed sheet: ignored
        second.submit("new".toCharArray(), false)
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(listOf("cancelled", "new"), results.toList())
        assertEquals(2, prompts.count { it is Prompt.Password })
    }

    /** SHOULD-03: a superseded attempt that asks only after the newer one started gets false at once and shows nothing. */
    @Test
    fun supersededAttemptNeverShowsALatePrompt() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        val results = CopyOnWriteArrayList<String>()
        conn.script = { _, cb, _ ->
            val n = calls.incrementAndGet()
            if (n == 1) { entered.countDown(); gate.await(5, TimeUnit.SECONDS) }
            val pw = cb.password("Password:", false)
            results.add("$n:" + (pw?.let { String(it) } ?: "null"))
            if (pw == null) throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled")
            acceptKeyThenConnect(cb)
        }
        conn.connections.single().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        reg.retry(s.id) // newer generation while attempt 1 is still before its prompt
        val p2 = nextPrompt<Prompt.Password>()
        gate.countDown()
        waitFor("stale attempt asked", timeoutMs = 2_000) { results.any { it.startsWith("1:") } }
        assertEquals("1:null", results.first { it.startsWith("1:") })
        assertEquals("the stale prompt never reached the UI", 1, prompts.count { it is Prompt.Password })
        p2.submit("pw2".toCharArray(), false)
        waitState(s.id, SessionState.CONNECTED)
        assertTrue(results.toString(), results.contains("2:pw2"))
    }

    /** SHOULD-02: network change while CONNECTED → one keepalive probe; a dead socket is found and reconnects. */
    @Test
    fun networkAvailableWhileConnectedProbesOnce() {
        trustKnown()
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        val c = conn.connections.single()
        val gate = CountDownLatch(1)
        c.probeGate = gate
        reg.onNetworkAvailable()
        waitFor("probe started") { c.probes.get() == 1 }
        reg.onNetworkAvailable() // a second callback while the probe runs: no second probe
        reg.onNetworkAvailable()
        gate.countDown()
        Thread.sleep(100)
        assertEquals(1, c.probes.get())
        assertEquals(SessionState.CONNECTED, state(s.id))
        assertEquals(1, conn.attempts.get())
        c.probeGate = null
        c.alive = false
        reg.onNetworkAvailable()
        waitFor("dead socket found") { state(s.id) == SessionState.RECONNECTING }
        assertEquals(2, c.probes.get())
        // RC13: scheduleReconnect publishes RECONNECTING before scheduler.schedule — wait for the timer, then run it.
        waitFor("reconnect scheduled") { sched.live().isNotEmpty() }
        sched.runNext()
        waitState(s.id, SessionState.CONNECTED)
        assertEquals(2, conn.attempts.get())
    }

    @Test
    fun backoffTableAndNetCodes() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L), (1..7).map { SessionRegistry.backoffMs(it) })
        val m = mapOf(
            "dns" to FailureCause.DNS, "refused" to FailureCause.UNREACHABLE, "unreachable" to FailureCause.UNREACHABLE,
            "timeout" to FailureCause.TIMEOUT, "lost" to FailureCause.CONNECTION_DROPPED, "tls" to FailureCause.ACCESS_BAD_ORIGIN,
            "ws_rejected" to FailureCause.ACCESS_BAD_ORIGIN, "ws_protocol" to FailureCause.PROTOCOL, "access_denied" to FailureCause.ACCESS_DENIED,
            "access_token_rejected" to FailureCause.ACCESS_DENIED, "access_tunnel_down" to FailureCause.UNREACHABLE,
            "access_login_required" to FailureCause.ACCESS_SIGN_IN_CANCELLED, "not_ssh" to FailureCause.PROTOCOL,
            "no_common_algorithm" to FailureCause.PROTOCOL, "host_key_rejected" to FailureCause.HOST_KEY_REJECTED,
            "host_key_mismatch" to FailureCause.HOST_KEY_CHANGED, "auth_failed" to FailureCause.AUTH_FAILED,
            "key_unusable" to FailureCause.KEY_UNUSABLE, "server_closed" to FailureCause.CONNECTION_DROPPED,
            "cancelled" to FailureCause.AUTH_CANCELLED, "something_new" to FailureCause.UNKNOWN,
            // net draft 2 (07:50 UTC Nov 11)
            "proxy" to FailureCause.UNREACHABLE, "access_origin_down" to FailureCause.UNREACHABLE,
            "access_login_cancelled" to FailureCause.ACCESS_SIGN_IN_CANCELLED, "access_login_failed" to FailureCause.ACCESS_SIGN_IN_CANCELLED,
            "access_expired" to FailureCause.ACCESS_SIGN_IN_CANCELLED, "access_login_timeout" to FailureCause.ACCESS_SIGN_IN_CANCELLED,
            "keepalive_timeout" to FailureCause.CONNECTION_DROPPED, "not_connected" to FailureCause.CONNECTION_DROPPED,
            "channel_failed" to FailureCause.PROTOCOL, "access_not_found" to FailureCause.ACCESS_BAD_ORIGIN,
            "channel_refused" to FailureCause.PROTOCOL, // RC9-E16 (fix10b-core)
            "access_unexpected" to FailureCause.ACCESS_BAD_ORIGIN, "protocol" to FailureCause.PROTOCOL,
            // rc3-fix: HTTP 404 from the edge / tunnel catch-all
            "access_route_missing" to FailureCause.ACCESS_BAD_ORIGIN,
        )
        for ((code, cause) in m) assertEquals(code, cause, ConnectFailure.causeForNetCode(code))
        assertEquals(FailureCause.CONNECTION_DROPPED, ConnectFailure.causeForNetCode("timeout", afterConnected = true))
    }

    /** rc3-fix (UX M3): "Copy details" never carries a secret. Secret-shaped values are fakes built at run time. */
    @Test
    fun errorReportRedacts() {
        val hex = "0123456789abcdef".repeat(4)                       // 64 hex chars, shaped like a client secret
        val cid = "0123456789abcdef".repeat(2) + ".access"           // shaped like a service-token client id
        val jwt = "ey" + "JhbGciOiJSUzI1NiJ9" + "." + "ey" + "JzdWIiOiJ4In0" + "." + "c2lnbmF0dXJlLXg"
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----"
        val detail = "HTTP 403 cf-access-client-id: $cid CF-Access-Client-Secret=$hex cookie=CF_Authorization=$jwt " +
            "Authorization: Bearer $jwt password=hunter2x url https://login.example.test/cdn-cgi/access/login?redirect_url=%2Fx&kid=abc " +
            "raw $hex jwt $jwt key $pem b64 " + "QUJD".repeat(12)
        val out = ErrorReport.build("Consolu 0.1.0 (3)", "Title", "Body", "access_denied", "ACCESS_DENIED", "cloudflare-access", detail,
            known = listOf("hunter2x"))
        for (secret in listOf(hex, cid, jwt, "hunter2x", "redirect_url", "kid=abc", "AAAA", "QUJDQUJD")) {
            assertFalse("leaked: $secret in $out", out.contains(secret))
        }
        assertTrue(out.startsWith("Consolu 0.1.0 (3)\nTitle\nBody\ncode: access_denied; cause: ACCESS_DENIED\nroute: cloudflare-access\ndetail: "))
        assertTrue(out.contains("HTTP 403"))
        assertTrue(out.contains("https://login.example.test/cdn-cgi/access/login?[redacted]"))
        // Plain diagnostics survive; no detail → no detail line.
        assertEquals("a\nt\nb\ncode: -; cause: PROTOCOL\nroute: direct", ErrorReport.build("a", "t", "b", null, "PROTOCOL", "direct", " "))
        assertEquals("Algorithm negotiation fail: no matching host key type", ErrorReport.redact("Algorithm negotiation fail: no matching host key type"))
    }

    /** NIT-D7 (lane sec-fix): the Details dialog's "Technical detail" line is redacted like Copy details. */
    @Test
    fun technicalDetailLineIsRedacted() {
        val jwt = "ey" + "JhbGciOiJSUzI1NiJ9" + "." + "ey" + "JzdWIiOiJ4In0" + "." + "c2lnbmF0dXJlLXg"
        val cid = "0123456789abcdef".repeat(2) + ".access"
        val hex = "0123456789abcdef".repeat(4)
        val raw = "  Auth fail: server said \"cf-access-token=$jwt\" for $cid; token: $hex; bearer=Bearer $jwt; raw $jwt  "
        val line = ErrorReport.technicalLine(raw)!!
        for (secret in listOf(jwt, cid, hex, "c2lnbmF0dXJlLXg")) assertFalse("leaked: $secret in $line", line.contains(secret))
        assertTrue(line, line.startsWith("Auth fail: server said"))
        assertTrue(line, line.contains("[jwt]") || line.contains("[redacted]"))
        // Same redaction as Copy details' report.
        assertEquals(ErrorReport.redact(raw.trim()), line)
        // Plain engine text survives; blank → no technical line; long text capped at 2000.
        assertEquals("Connection refused (192.0.2.10:22)", ErrorReport.technicalLine("Connection refused (192.0.2.10:22)\n"))
        assertNull(ErrorReport.technicalLine(null)); assertNull(ErrorReport.technicalLine("  \n "))
        assertEquals(2000, ErrorReport.technicalLine("x ".repeat(3000))!!.length)
        // Values the caller knows (typed by the user) are masked by value too.
        assertEquals("pw [redacted] rejected", ErrorReport.technicalLine("pw hunter2x rejected", known = listOf("hunter2x")))
    }

    /** rc3-fix: the specific error cards (ErrorCards.pick), incl. offline never showing "doesn't exist yet". */
    @Test
    fun errorDetailMapping() {
        // NIT-08: the net code picks the sentence first, then the cause.
        assertEquals(ErrorDetail.DNS, ErrorDetail.of(FailureCause.DNS, "dns"))
        assertEquals(ErrorDetail.DNS, ErrorDetail.of(FailureCause.DNS, null))
        assertEquals(ErrorDetail.REFUSED, ErrorDetail.of(FailureCause.UNREACHABLE, "refused"))
        assertEquals(ErrorDetail.UNREACHABLE, ErrorDetail.of(FailureCause.UNREACHABLE, null))
        assertEquals(ErrorDetail.TIMEOUT, ErrorDetail.of(FailureCause.TIMEOUT, "timeout"))
        assertEquals(ErrorDetail.DROPPED, ErrorDetail.of(FailureCause.CONNECTION_DROPPED, "timeout"))
        assertEquals(ErrorDetail.DROPPED, ErrorDetail.of(FailureCause.CONNECTION_DROPPED, "ws_protocol"))
        assertEquals(ErrorDetail.PROTOCOL, ErrorDetail.of(FailureCause.PROTOCOL, "ws_protocol"))
        assertEquals(ErrorDetail.TLS, ErrorDetail.of(FailureCause.ACCESS_BAD_ORIGIN, "tls"))
        assertEquals(ErrorDetail.ACCESS_ROUTE, ErrorDetail.of(FailureCause.ACCESS_BAD_ORIGIN, "access_route_missing"))
        assertEquals(ErrorDetail.ACCESS_DOWN, ErrorDetail.of(FailureCause.UNREACHABLE, "access_tunnel_down"))
        assertEquals(ErrorDetail.ACCESS_DENIED, ErrorDetail.of(FailureCause.ACCESS_DENIED, "access_token_rejected"))
        assertEquals(ErrorDetail.ACCESS_SIGN_IN, ErrorDetail.of(FailureCause.ACCESS_SIGN_IN_CANCELLED, "access_expired"))
        assertEquals(ErrorDetail.NOT_SSH, ErrorDetail.of(FailureCause.PROTOCOL, "not_ssh"))
        assertEquals(ErrorDetail.NO_ALGORITHM, ErrorDetail.of(FailureCause.PROTOCOL, "no_common_algorithm"))
        assertEquals(ErrorDetail.HOST_KEY, ErrorDetail.of(FailureCause.HOST_KEY_CHANGED, null))
        assertEquals(ErrorDetail.AUTH, ErrorDetail.of(FailureCause.AUTH_NO_METHOD, null))
        assertEquals(ErrorDetail.KEY, ErrorDetail.of(null, "key_unusable"))
        assertEquals(ErrorDetail.CANCELLED, ErrorDetail.of(FailureCause.AUTH_CANCELLED, "cancelled"))
        // fix4-rf: F4-NIT-9 (unanswered prompt ≠ the user's cancel) and F4-NIT-1 / F4-NIT-2 (key check never asks).
        assertEquals(ErrorDetail.PROMPT_TIMEOUT, ErrorDetail.of(FailureCause.AUTH_CANCELLED, ConnectFailure.NET_PROMPT_TIMEOUT))
        assertEquals("prompt_timeout", ConnectFailure.NET_PROMPT_TIMEOUT)
        assertEquals(ErrorDetail.HOST_KEY_NEW, ErrorDetail.of(FailureCause.HOST_KEY_REJECTED, KeyProbeResult.NET_UNTRUSTED_HOST))
        assertEquals(ErrorDetail.ACCESS_NO_SIGN_IN, ErrorDetail.of(FailureCause.ACCESS_SIGN_IN_CANCELLED, KeyProbeResult.NET_NEEDS_SIGN_IN))
        assertEquals(ErrorDetail.HOST_KEY, ErrorDetail.of(FailureCause.HOST_KEY_REJECTED, "host_key_rejected"))
        assertEquals(ErrorDetail.ACCESS_SIGN_IN, ErrorDetail.of(FailureCause.ACCESS_SIGN_IN_CANCELLED, null))
        assertEquals(ErrorDetail.UNKNOWN, ErrorDetail.of(null, null))
        assertEquals(ErrorDetail.UNKNOWN, ErrorDetail.of(FailureCause.UNKNOWN, "weird_new_code"))
        // Every net code the engine maps to a cause has its own sentence (none falls through to UNKNOWN).
        for (code in listOf("dns", "refused", "unreachable", "proxy", "timeout", "lost", "server_closed", "keepalive_timeout",
                "not_connected", "tls", "ws_rejected", "access_not_found", "access_unexpected", "access_route_missing",
                "access_tunnel_down", "access_origin_down", "access_denied", "access_token_rejected", "access_login_required",
                "access_expired", "access_login_timeout", "access_login_cancelled", "access_login_failed", "ws_protocol",
                "not_ssh", "no_common_algorithm", "protocol", "channel_failed", "host_key_rejected", "host_key_mismatch",
                "auth_failed", "key_unusable", "cancelled", "channel_refused")) {
            assertTrue(code, ErrorDetail.of(ConnectFailure.causeForNetCode(code), code) != ErrorDetail.UNKNOWN)
            assertTrue(code, ConnectFailure.causeForNetCode(code) != FailureCause.UNKNOWN)
        }
    }

    @Test
    fun errorCardMapping() {
        val on = { true }
        val off = { false }
        // Name lookup failed: online → "doesn't exist yet" (Access / Direct hints); offline → the offline wording.
        assertEquals(ErrorCard.ADDRESS_MISSING_ACCESS, ErrorCards.pick(FailureCause.DNS, "dns", accessRoute = true, online = on))
        assertEquals(ErrorCard.ADDRESS_MISSING_DIRECT, ErrorCards.pick(FailureCause.DNS, "dns", accessRoute = false, online = on))
        assertEquals(ErrorCard.OFFLINE, ErrorCards.pick(FailureCause.DNS, "dns", accessRoute = true, online = off))
        assertEquals(ErrorCard.OFFLINE, ErrorCards.pick(FailureCause.DNS, "dns", accessRoute = false, online = off))
        // No code (sign-in begin: UnknownHostException → DNS) and code-only (Test route rows pass the code + its cause).
        assertEquals(ErrorCard.ADDRESS_MISSING_ACCESS, ErrorCards.pick(FailureCause.DNS, null, accessRoute = true, online = on))
        assertEquals(ErrorCard.OFFLINE, ErrorCards.pick(FailureCause.DNS, null, accessRoute = false, online = off))
        assertEquals(ErrorCard.ADDRESS_MISSING_DIRECT, ErrorCards.pick(null, "dns", accessRoute = false, online = on))
        // HTTP answers from the edge.
        assertEquals(ErrorCard.ACCESS_ROUTE_MISSING, ErrorCards.pick(FailureCause.ACCESS_BAD_ORIGIN, "access_route_missing", true, on))
        assertEquals(ErrorCard.ACCESS_TUNNEL_DOWN, ErrorCards.pick(FailureCause.UNREACHABLE, "access_tunnel_down", true, on))
        assertEquals(ErrorCard.ACCESS_ORIGIN_DOWN, ErrorCards.pick(FailureCause.UNREACHABLE, "access_origin_down", true, on))
        assertTrue("530 and 502 are different cards", ErrorCard.ACCESS_TUNNEL_DOWN != ErrorCard.ACCESS_ORIGIN_DOWN)
        assertEquals(ErrorCard.REFUSED, ErrorCards.pick(FailureCause.UNREACHABLE, "refused", false, on))
        assertEquals(ErrorCard.ACCESS_ROUTE_MISSING, ErrorCards.pick(ConnectFailure.causeForNetCode("access_route_missing"), "access_route_missing", true, on))
        // Offline only changes lookup failures.
        assertEquals(ErrorCard.ACCESS_TUNNEL_DOWN, ErrorCards.pick(FailureCause.UNREACHABLE, "access_tunnel_down", true, off))
        assertEquals(ErrorCard.REFUSED, ErrorCards.pick(FailureCause.UNREACHABLE, "refused", false, off))
        // The code only refines a cause it agrees with: a host-key verdict / other override keeps its own card.
        assertNull(ErrorCards.pick(FailureCause.HOST_KEY_CHANGED, "dns", false, on))
        assertNull(ErrorCards.pick(FailureCause.AUTH_FAILED, "access_tunnel_down", true, on))
        assertNull(ErrorCards.pick(FailureCause.UNREACHABLE, "access_route_missing", true, on))
        // Codes without a specific card → the cause-based text.
        assertNull(ErrorCards.pick(FailureCause.ACCESS_BAD_ORIGIN, "access_unexpected", true, on))
        assertNull(ErrorCards.pick(FailureCause.ACCESS_BAD_ORIGIN, "ws_rejected", true, on))
        assertNull(ErrorCards.pick(FailureCause.TIMEOUT, "timeout", false, on))
        assertNull(ErrorCards.pick(FailureCause.UNREACHABLE, "unreachable", false, on))
        assertNull(ErrorCards.pick(null, null, false, on))
        assertNull(ErrorCards.pick(FailureCause.UNREACHABLE, null, true, on))
        // 1.2.6 fix59: TLS cards by code — a certificate verdict ("tls") vs a handshake cut off ("tls_handshake", Try
        // again); neither is the cause's "Not a Cloudflare Access host" text any more.
        assertEquals(ErrorCard.TLS_UNTRUSTED, ErrorCards.pick(FailureCause.ACCESS_BAD_ORIGIN, "tls", true, on))
        assertEquals(ErrorCard.TLS_UNTRUSTED, ErrorCards.pick(null, "tls", true, on))
        val hs = ConnectFailure.NET_TLS_HANDSHAKE
        assertEquals(FailureCause.UNREACHABLE, ConnectFailure.causeForNetCode(hs))
        assertEquals(FailureCause.CONNECTION_DROPPED, ConnectFailure.causeForNetCode(hs, afterConnected = true))
        assertTrue(ConnectFailure.causeForNetCode(hs).retryable)
        assertEquals(ErrorCard.TLS_INTERRUPTED, ErrorCards.pick(ConnectFailure.causeForNetCode(hs), hs, true, on))
        assertEquals(ErrorCard.TLS_INTERRUPTED, ErrorCards.pick(FailureCause.CONNECTION_DROPPED, hs, true, off))
        assertEquals(ErrorCard.TLS_INTERRUPTED, ErrorCards.pick(null, hs, true, on))
        assertNull(ErrorCards.pick(FailureCause.AUTH_FAILED, hs, true, on))
        assertEquals(ErrorDetail.TLS_HANDSHAKE, ErrorDetail.of(FailureCause.UNREACHABLE, hs))
        assertTrue(hs in ConnectFailure.NET_CODES)
        // rev-vc53 MUST-2: other handshake failures (plaintext on :443, a handshake_failure alert) keep the old meaning:
        // ACCESS_BAD_ORIGIN, no card (→ "Not a Cloudflare Access host" + Edit host), not retryable, the TLS sentence.
        val rj = ConnectFailure.NET_TLS_REJECTED
        assertEquals(FailureCause.ACCESS_BAD_ORIGIN, ConnectFailure.causeForNetCode(rj))
        assertFalse(ConnectFailure.causeForNetCode(rj).retryable)
        assertNull(ErrorCards.pick(FailureCause.ACCESS_BAD_ORIGIN, rj, true, on))
        assertEquals(ErrorDetail.TLS, ErrorDetail.of(FailureCause.ACCESS_BAD_ORIGIN, rj))
        assertTrue(rj in ConnectFailure.NET_CODES)
        // online is only read for lookup failures.
        var reads = 0
        ErrorCards.pick(FailureCause.UNREACHABLE, "access_origin_down", true) { reads++; true }
        assertEquals(0, reads)
        ErrorCards.pick(FailureCause.DNS, "dns", true) { reads++; true }
        assertEquals(1, reads)
    }

    // --------------------------------------------------------------------------------- RC5-06 (fix7-flow)

    /**
     * RC5-06: a protocol failure's card comes from its net code. The device repro: a Direct host on port 80 → "not_ssh" →
     * the card said 「沒有共同的加密方式」 (the cipher card) with no Edit-host primary while Details said "That port isn't an
     * SSH server". Now: not_ssh → NOT_SSH, no_common_algorithm → the cipher card, anything else → UNEXPECTED_REPLY.
     */
    @Test
    fun protocolFailuresPickTheirCardByNetCodeRC506() {
        val on = { true }
        assertEquals(ErrorCard.NOT_SSH, ErrorCards.pick(FailureCause.PROTOCOL, "not_ssh", accessRoute = false, online = on))
        assertEquals(ErrorCard.NOT_SSH, ErrorCards.pick(FailureCause.PROTOCOL, "not_ssh", accessRoute = true, online = on))
        assertEquals(ErrorCard.NOT_SSH, ErrorCards.pick(null, "not_ssh", accessRoute = false, online = on)) // Test-route row
        assertEquals(ErrorCard.NO_COMMON_ALGORITHM, ErrorCards.pick(FailureCause.PROTOCOL, "no_common_algorithm", false, on))
        assertEquals(ErrorCard.NO_COMMON_ALGORITHM, ErrorCards.pick(null, "no_common_algorithm", false, on))
        for (c in listOf("protocol", "channel_failed", "ws_protocol")) {
            assertEquals(c, ErrorCard.UNEXPECTED_REPLY, ErrorCards.pick(ConnectFailure.causeForNetCode(c), c, false, on))
            assertEquals(c, ErrorCard.UNEXPECTED_REPLY, ErrorCards.pick(null, c, true, on))
        }
        // ux04fix (diag-e16 NIT): a refused channel gets its own plain card, not "unexpected reply / check port and route".
        assertEquals(ErrorCard.CHANNEL_REFUSED, ErrorCards.pick(ConnectFailure.causeForNetCode("channel_refused"), "channel_refused", false, on))
        assertEquals(ErrorCard.CHANNEL_REFUSED, ErrorCards.pick(null, "channel_refused", true, on))
        assertEquals(ErrorCard.CHANNEL_REFUSED, ErrorCards.pick(FailureCause.PROTOCOL, "channel_refused", true, on))
        // No code, or a code that disagrees with the cause: still a protocol card by code, the honest generic one.
        assertEquals(ErrorCard.UNEXPECTED_REPLY, ErrorCards.pick(FailureCause.PROTOCOL, null, false, on))
        assertEquals(ErrorCard.UNEXPECTED_REPLY, ErrorCards.pick(FailureCause.PROTOCOL, "auth_failed", false, on))
        assertEquals(ErrorCard.UNEXPECTED_REPLY, ErrorCards.pick(FailureCause.PROTOCOL, "weird_new_code", true, on))
        // A WebSocket protocol error after the session was up is a drop (the dropped card), not "unexpected reply".
        assertNull(ErrorCards.pick(FailureCause.CONNECTION_DROPPED, "ws_protocol", false, on))
        // Codes of other causes never get a protocol card.
        assertNull(ErrorCards.pick(FailureCause.AUTH_FAILED, "not_ssh", false, on))
        assertNull(ErrorCards.pick(FailureCause.HOST_KEY_CHANGED, "no_common_algorithm", false, on))

        // Walk every net code causeForNetCode knows (plus none and an unknown one) × every cause (and none) × route ×
        // online: only an agreeing "no_common_algorithm" lands on the cipher card; every PROTOCOL failure gets a card
        // (so Fmt.error's cause-only branch never words one); an agreeing "not_ssh" is always NOT_SSH.
        val causes: List<FailureCause?> = FailureCause.values().toList() + listOf(null)
        var walked = 0; var cipher = 0
        for (code in ConnectFailure.NET_CODES + listOf(null, "weird_new_code")) for (cause in causes)
            for (access in listOf(false, true)) for (online in listOf(false, true)) {
                val card = ErrorCards.pick(cause, code, access) { online }
                val agrees = code != null && (cause == null || ConnectFailure.causeForNetCode(code) == cause ||
                    ConnectFailure.causeForNetCode(code, afterConnected = true) == cause)
                val tag = "code=$code cause=$cause access=$access online=$online -> $card"
                walked++
                if (card == ErrorCard.NO_COMMON_ALGORITHM) { cipher++; assertTrue(tag, code == "no_common_algorithm" && agrees) }
                if (code == "no_common_algorithm" && agrees) assertEquals(tag, ErrorCard.NO_COMMON_ALGORITHM, card)
                if (cause == FailureCause.PROTOCOL) assertNotNull(tag, card)
                if (code == "not_ssh" && agrees) assertEquals(tag, ErrorCard.NOT_SSH, card)
                if (card == ErrorCard.NOT_SSH) assertTrue(tag, code == "not_ssh")
                if (card == ErrorCard.UNEXPECTED_REPLY) assertTrue(tag, cause == FailureCause.PROTOCOL || (cause == null &&
                    code in listOf("protocol", "channel_failed", "ws_protocol")))
                if (code == "channel_refused" && agrees) assertEquals(tag, ErrorCard.CHANNEL_REFUSED, card)
                if (card == ErrorCard.CHANNEL_REFUSED) assertTrue(tag, code == "channel_refused" && agrees)
            }
        assertEquals((ConnectFailure.NET_CODES.size + 2) * causes.size * 4, walked)
        assertEquals(8, cipher) // "no_common_algorithm" × {PROTOCOL, null} × route × online
        // Every listed code maps to a real cause, and the list has no duplicates.
        for (code in ConnectFailure.NET_CODES) assertTrue(code, ConnectFailure.causeForNetCode(code) != FailureCause.UNKNOWN)
        assertEquals(ConnectFailure.NET_CODES.size, ConnectFailure.NET_CODES.toSet().size)
    }

    /**
     * RC5-06: the list the walk above uses is complete — every error code the engine (the core package) can raise, and every
     * netCode NetSshConnector sets, is in ConnectFailure.NET_CODES — and the cipher text (R.string.cl_err_algo_t) is
     * worded in exactly one place in the UI: Fmt's ErrorCard.NO_COMMON_ALGORITHM branch. Reads the source tree this test
     * was compiled from (build-core-test/classes → project root).
     */
    @Test
    fun netCodeListIsCompleteAndCipherTextHasOneSourceRC506() {
        val root = sourceRoot()
        val main = File(root, "app/src/main/java/com/lulabs/consolu")
        // 0.5 (C12): core/ws/ throws WsArgError("<argument name>", …) for refused typed arguments (unit, container,
        // commit, folders, path, script, pattern, glob); those are argument names, not connect failures, so the Workspace
        // tool layer is left out of the netCode scan.
        val engine = File(main, "core").walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") && !it.path.replace('\\', '/').contains("/core/ws/") }.toList() +
            listOf(File(main, "service/NetSshConnector.kt"))
        val codeRe = Regex("""(?:Error|netCode\s*=)\(?\s*"([a-z][a-z0-9_]*)"""")
        val found = engine.flatMap { f -> codeRe.findAll(f.readText()).map { it.groupValues[1] }.toList() }.toSet()
        assertTrue("found only ${found.size} engine codes: $found", found.size >= 30)
        val missing = found - ConnectFailure.NET_CODES.toSet()
        assertTrue("engine codes missing from ConnectFailure.NET_CODES: $missing", missing.isEmpty())
        for (code in listOf("not_ssh", "no_common_algorithm", "protocol", "channel_failed", "channel_refused", "ws_protocol", "auth_timeout", "key_unusable"))
            assertTrue(code, code in found)
        // One wording source for the cipher card.
        val uses = File(main, "ui").walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (l.contains("R.string.cl_err_algo_t")) "${f.name}:${i + 1}: ${l.trim()}" else null } }
            .toList()
        assertEquals(uses.toString(), 1, uses.size)
        assertTrue(uses[0], uses[0].startsWith("Fmt.kt:") && uses[0].contains("ErrorCard.NO_COMMON_ALGORITHM ->"))
    }

    private fun sourceRoot(): File {
        // build-core-test/classes (this class's code source) → project root; fall back to the working directory.
        val loc = runCatching { File(javaClass.protectionDomain.codeSource.location.toURI()) }.getOrNull()
        for (start in listOfNotNull(loc, File(".").absoluteFile)) {
            var d: File? = start
            while (d != null) { if (File(d, "app/src/main/java/com/lulabs/consolu/core").isDirectory) return d; d = d.parentFile }
        }
        throw AssertionError("project source tree not found from $loc / ${File(".").absolutePath}")
    }

    // --------------------------------------------------------------------------------- RC3-10 / RC3-11 (fix4-flow)

    /** The connect step is published while CONNECTING (typed + serverInfo mirror), "credentials" while a password prompt is up, and cleared on CONNECTED. */
    @Test
    fun connectStageIsPublishedThenClearedRC310() {
        trustKnown()
        val seen = CopyOnWriteArrayList<String>()
        reg.addListener(object : SessionListener {
            override fun onSessionsChanged(sessions: List<SessionInfo>) {
                val i = sessions.firstOrNull() ?: return
                val st = i.stage ?: return
                assertEquals("mirror", st.key, i.serverInfo[ServerInfoKeys.CONNECT_STAGE])
                val tag = st.key + (if (i.serverInfo[ServerInfoKeys.ACCESS_OK] == "1") "+ok" else "")
                if (seen.lastOrNull() != tag) seen.add(tag)
            }
        })
        conn.script = { _, cb, _ ->
            cb.onStage(ConnectStage.DNS, false)
            cb.onStage(ConnectStage.ACCESS, false)
            cb.onStage(ConnectStage.SSH, true)
            acceptKeyThenConnect(cb)
            cb.onStage(ConnectStage.AUTH, true)
            val pw = cb.password("Password:", false) ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "cancelled")
            pw.fill('\u0000')
            FakeConnection()
        }
        val s = reg.open(host)
        val p = nextPrompt<Prompt.Password>()
        waitFor("credentials stage") { reg.session(s.id)!!.stage == ConnectStage.CREDENTIALS }
        assertEquals("credentials", reg.session(s.id)!!.serverInfo[ServerInfoKeys.CONNECT_STAGE])
        assertEquals("1", reg.session(s.id)!!.serverInfo[ServerInfoKeys.ACCESS_OK])
        p.submit("pw".toCharArray(), save = false)
        waitState(s.id, SessionState.CONNECTED)
        val i = reg.session(s.id)!!
        assertNull("cleared when connected", i.stage)
        assertNull(i.serverInfo[ServerInfoKeys.CONNECT_STAGE])
        assertNull(i.serverInfo[ServerInfoKeys.ACCESS_OK])
        assertEquals(listOf("dns", "access", "ssh+ok", "auth+ok", "credentials+ok", "auth+ok", "shell+ok"), seen.toList())
    }

    /** The engine says the connection died under the open password prompt: the prompt closes, FAILED AUTH_TIMED_OUT, no retry, no second sheet. */
    @Test
    fun deadConnectionUnderPromptClosesItAndFailsTimedOutRC310() {
        trustKnown()
        val cbRef = java.util.concurrent.atomic.AtomicReference<ConnectCallbacks>()
        val again = CopyOnWriteArrayList<Any?>()
        conn.script = { _, cb, _ ->
            cbRef.set(cb)
            acceptKeyThenConnect(cb)
            val pw = cb.password("Password:", false)
            // what NetSshConnector does next: the KI round on the dead socket asks nothing more
            again.add(cb.password("Password:", true))
            if (pw == null) throw ConnectFailure(FailureCause.AUTH_TIMED_OUT, "server closed", netCode = "auth_timeout")
            FakeConnection()
        }
        val s = reg.open(host)
        val p = nextPrompt<Prompt.Password>()
        val changes = AtomicInteger()
        reg.addListener(object : SessionListener { override fun onSessionsChanged(sessions: List<SessionInfo>) { if (p.isDone) changes.incrementAndGet() } })
        cbRef.get().abandonPrompts() // the pump thread saw EOF
        waitState(s.id, SessionState.FAILED)
        assertTrue("the sheet's prompt is closed", p.isDone)
        assertTrue("a change was published after it closed (ConnectFlow drops the sheet)", changes.get() > 0)
        val i = reg.session(s.id)!!
        assertEquals(FailureCause.AUTH_TIMED_OUT, i.failure)
        assertEquals("auth_timeout", i.netCode)
        assertNull(i.stage)
        assertEquals("no second prompt on a dead connection", listOf<Any?>(null), again.toList())
        assertEquals(1, prompts.count { it is Prompt.Password })
        assertTrue("not retried", sched.live().isEmpty())
        assertTrue(reg.pendingPrompts().isEmpty())
        assertEquals(ErrorDetail.AUTH_TIMEOUT, ErrorDetail.of(i.failure, i.netCode))
        assertEquals(FailureCause.AUTH_TIMED_OUT, ConnectFailure.causeForNetCode("auth_timeout"))
        assertFalse(FailureCause.AUTH_TIMED_OUT.retryable)
    }

    /** The connection dies while the NEW host-key sheet is up: that is not the user rejecting the key. */
    @Test
    fun deadConnectionUnderHostKeySheetIsNotARejectionRC310() {
        val cbRef = java.util.concurrent.atomic.AtomicReference<ConnectCallbacks>()
        conn.script = { _, cb, _ ->
            cbRef.set(cb)
            when (cb.verifyHostKey("ssh-ed25519", keyBlob)) {
                HostKeyVerdict.ACCEPT -> FakeConnection()
                else -> throw ConnectFailure(FailureCause.AUTH_TIMED_OUT, "server closed", netCode = "auth_timeout")
            }
        }
        val s = reg.open(host)
        val p = nextPrompt<Prompt.HostKey>()
        cbRef.get().abandonPrompts()
        waitState(s.id, SessionState.FAILED)
        assertTrue(p.isDone)
        assertEquals(FailureCause.AUTH_TIMED_OUT, reg.session(s.id)!!.failure)
        assertTrue("nothing trusted", known.all().isEmpty())
    }

    /** RC3-11: the user's Cancel stays AUTH_CANCELLED (distinct from AUTH_FAILED); an unanswered prompt is the same neutral outcome with netCode prompt_timeout. */
    @Test
    fun userCancelAndUnansweredPromptAreNeutralCancelsRC311() {
        trustKnown()
        conn.script = { _, cb, _ ->
            acceptKeyThenConnect(cb)
            cb.password("Password:", false) ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Cancelled", netCode = "cancelled")
            FakeConnection()
        }
        val s = reg.open(host)
        nextPrompt<Prompt.Password>().cancel()
        waitState(s.id, SessionState.FAILED)
        assertEquals(FailureCause.AUTH_CANCELLED, reg.session(s.id)!!.failure)
        assertEquals(ErrorDetail.CANCELLED, ErrorDetail.of(FailureCause.AUTH_CANCELLED, "cancelled"))
        assertTrue(sched.live().isEmpty())
        reg.closeAll()

        // unanswered host-key sheet: short prompt timeout on a second registry
        val reg2 = SessionRegistry({ FakeConnector { _, cb, _ -> acceptKeyThenConnect(cb, otherBlob.copyOf().also { it[it.size - 1] = 1 }) } },
            hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 150, network = NetworkMonitor { online })
        try {
            val h2 = Host(id = "h2", name = "box2", hostname = "box2.example", username = "ubuntu")
            hosts.save(h2)
            val s2 = reg2.open(h2)
            val end = System.currentTimeMillis() + 5_000
            while (reg2.session(s2.id)?.state != SessionState.FAILED && System.currentTimeMillis() < end) Thread.sleep(5)
            val i = reg2.session(s2.id)!!
            assertEquals(SessionState.FAILED, i.state)
            assertEquals("an unanswered sheet is not the user rejecting the key", FailureCause.AUTH_CANCELLED, i.failure)
            assertEquals("prompt_timeout", i.netCode)
            // F4-NIT-9 (fix4-rf): Details no longer says "The sign-in was cancelled." for a prompt nobody answered.
            assertEquals(ErrorDetail.PROMPT_TIMEOUT, ErrorDetail.of(i.failure, i.netCode))
            assertTrue(known.get("box2.example:22") == null)
        } finally {
            reg2.closeAll()
        }
    }

    // ------------------------------------------------------------------------------------------ RC3-09 (fix4-flow)

    private fun probe(hostId: String, keyId: String, timeoutMs: Long = SessionRegistry.KEY_PROBE_TIMEOUT_MS): KeyProbeResult {
        val got = java.util.concurrent.LinkedBlockingQueue<KeyProbeResult>()
        reg.probeKeyLogin(hostId, keyId, timeoutMs) { got.add(it) }
        return got.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no probe result")
    }

    /** The key check signs in with the key only (no password sent, nothing asked), closes, and changes nothing itself. */
    @Test
    fun keyProbeAcceptedRejectedFailedRC309() {
        trustKnown()
        val k = keys.add(com.lulabs.consolu.core.keys.SshKeys.generate(com.lulabs.consolu.core.model.KeyType.ED25519, "probe"), "probe", "generated", false)
        val pwRef = vault.putChars(VaultKind.PASSWORD, "saved-pw".toCharArray(), label = "box")
        hosts.save(host.copy(auth = HostAuth.Password(pwRef)))
        val seen = CopyOnWriteArrayList<String>()
        conn.script = { req, cb, _ ->
            seen.add("keyOnly=${req.keyOnly} auth=${(req.host.auth as? HostAuth.Key)?.keyId == k.id}")
            assertNull("never asks / sends the password", cb.password("Password:", false))
            assertNull(cb.keyboardInteractive("", "", listOf(KiPrompt("Password:", false))))
            acceptKeyThenConnect(cb)
        }
        val ok = probe("h1", k.id)
        assertEquals(KeyProbe.ACCEPTED, ok.verdict)
        assertEquals(listOf("keyOnly=true auth=true"), seen.toList())
        assertFalse("closed right away", conn.connections.single().open)
        assertTrue("no prompt reached the UI", prompts.isEmpty())
        assertTrue("no session was opened", reg.sessions().isEmpty())
        assertEquals("the probe changes nothing itself", HostAuth.Password(pwRef), hosts.get("h1")!!.auth)
        assertTrue(vault.contains(pwRef))

        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb); throw ConnectFailure(FailureCause.AUTH_FAILED, "Auth fail", netCode = "auth_failed") }
        val no = probe("h1", k.id)
        assertEquals(KeyProbe.REJECTED, no.verdict)
        assertEquals(FailureCause.AUTH_FAILED, no.failure)
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb); throw ConnectFailure(FailureCause.AUTH_NO_METHOD, "publickey not allowed") }
        assertEquals("server doesn't allow keys for this user = refused", KeyProbe.REJECTED, probe("h1", k.id).verdict)
        conn.script = { _, _, _ -> throw ConnectFailure(FailureCause.UNREACHABLE, "down", netCode = "access_origin_down") }
        val down = probe("h1", k.id)
        assertEquals(KeyProbe.FAILED, down.verdict)
        assertEquals(FailureCause.UNREACHABLE, down.failure)
        assertEquals("access_origin_down", down.netCode)
        assertEquals(HostAuth.Password(pwRef), hosts.get("h1")!!.auth)
        assertTrue(vault.contains(pwRef))
        // unknown key / host
        assertEquals(FailureCause.KEY_UNUSABLE, probe("h1", "no-such-key").failure)
        assertEquals(KeyProbe.FAILED, probe("no-such-host", k.id).verdict)
    }

    /** A server whose key isn't trusted yet gets no TOFU sheet from a key check: FAILED, nothing trusted. Times out; a cancel never reports. */
    @Test
    fun keyProbeNeverAsksAndHonoursTimeoutAndCancelRC309() {
        val k = keys.add(com.lulabs.consolu.core.keys.SshKeys.generate(com.lulabs.consolu.core.model.KeyType.ED25519, "probe"), "probe", "generated", false)
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb) } // REJECT on New → UNKNOWN "rejected"
        val r = probe("h1", k.id)
        assertEquals(KeyProbe.FAILED, r.verdict)
        // F4-NIT-1 (fix4-rf): "not trusted yet", never "you didn't trust the host key"
        assertEquals(FailureCause.HOST_KEY_REJECTED, r.failure)
        assertEquals(KeyProbeResult.NET_UNTRUSTED_HOST, r.netCode)
        assertTrue(prompts.isEmpty())
        assertTrue(known.all().isEmpty())
        trustKnown()
        conn.script = { _, cb, cancel ->
            acceptKeyThenConnect(cb)
            while (!cancel.isCancelled()) Thread.sleep(5)
            throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Cancelled")
        }
        val slow = probe("h1", k.id, timeoutMs = 120)
        assertEquals(KeyProbe.FAILED, slow.verdict)
        assertEquals(FailureCause.TIMEOUT, slow.failure)
        val got = CopyOnWriteArrayList<KeyProbeResult>()
        val h = reg.probeKeyLogin("h1", k.id) { got.add(it) }
        Thread.sleep(50)
        h.cancel()
        Thread.sleep(200)
        assertTrue("cancelled: no result", got.isEmpty())
    }

    /**
     * F4-NIT-2 (fix4-rf): on a browser-sign-in Access route a key check never opens the sign-in page, so no saved
     * sign-in, an expired one or one Access refuses all end as FAILED with NET_NEEDS_SIGN_IN (the dialog then offers
     * Connect, not Try again). A valid saved sign-in is used. A refused SERVICE token keeps its own ACCESS_DENIED.
     */
    @Test
    fun keyProbeWithoutBrowserSignInSaysSignInFirstF4NIT2() {
        val k = keys.add(com.lulabs.consolu.core.keys.SshKeys.generate(com.lulabs.consolu.core.model.KeyType.ED25519, "probe"), "probe", "generated", false)
        hosts.save(host.copy(id = "h3", route = Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn)))
        known.trust("cf:ssh.example.com", "ssh-ed25519", keyBlob, "x")
        val accessRefuses = java.util.concurrent.atomic.AtomicBoolean(false)
        val creds = CopyOnWriteArrayList<String>()
        conn.script = { _, cb, _ ->
            val first = cb.accessCredential("ssh.example.com", false)
                ?: throw ConnectFailure(FailureCause.ACCESS_SIGN_IN_CANCELLED, "Sign-in for ssh.example.com was cancelled")
            creds.add(first.javaClass.simpleName)
            if (accessRefuses.get()) cb.accessCredential("ssh.example.com", true)
                ?: throw ConnectFailure(FailureCause.ACCESS_SIGN_IN_CANCELLED, "Sign-in for ssh.example.com was cancelled")
            acceptKeyThenConnect(cb)
        }
        fun assertNeedsSignIn(what: String, r: KeyProbeResult) {
            assertEquals(what, KeyProbe.FAILED, r.verdict)
            assertEquals(what, FailureCause.ACCESS_SIGN_IN_CANCELLED, r.failure)
            assertEquals(what, KeyProbeResult.NET_NEEDS_SIGN_IN, r.netCode)
            assertEquals(what, ErrorDetail.ACCESS_NO_SIGN_IN, ErrorDetail.of(r.failure, r.netCode))
        }
        assertNeedsSignIn("never signed in", probe("h3", k.id))
        cf.saveBrowserToken("ssh.example.com", "e30.e30.sig".toByteArray(), "me@example.com", now - 1_000)
        assertNeedsSignIn("expired sign-in", probe("h3", k.id))
        cf.saveBrowserToken("ssh.example.com", "e30.e30.sig".toByteArray(), "me@example.com", now + 3_600_000)
        assertEquals("a valid saved sign-in is used", KeyProbe.ACCEPTED, probe("h3", k.id).verdict)
        assertEquals(listOf("AppToken"), creds.toList())
        accessRefuses.set(true)
        assertNeedsSignIn("sign-in refused by Access", probe("h3", k.id))
        assertTrue("no sign-in page / prompt from a key check", prompts.isEmpty())
        assertTrue("no session was opened", reg.sessions().isEmpty())

        // a refused service token is not a missing sign-in
        val t = cf.addServiceToken("CI", "ssh.example.com", "id123.access".toCharArray(), "sec456".toCharArray())
        hosts.save(host.copy(id = "h4", route = Route.CloudflareAccess("ssh.example.com", AccessAuth.ServiceToken(t.id))))
        conn.script = { _, cb, _ ->
            cb.accessCredential("ssh.example.com", false) ?: throw AssertionError("service token expected")
            cb.accessCredential("ssh.example.com", true)
                ?: throw ConnectFailure(FailureCause.ACCESS_DENIED, "Cloudflare Access didn't accept the service token for ssh.example.com")
            acceptKeyThenConnect(cb)
        }
        val denied = probe("h4", k.id)
        assertEquals(KeyProbe.FAILED, denied.verdict)
        assertEquals(FailureCause.ACCESS_DENIED, denied.failure)
        assertFalse(denied.netCode == KeyProbeResult.NET_NEEDS_SIGN_IN)
    }

    // ------------------------------------------------------------------------------------------ fix12 (RC10-E01)

    private fun lines(id: String, part: String) = logged.filter { it.startsWith("$id ") && it.contains(part) }

    /** fix13 add-on (C04 11:14): a read error's words reach the drop event + last_drop, scrubbed with the host's names. */
    @Test
    fun fix13DropEndTriggerKeepsReadErrorWordsScrubbed() {
        val (id, c) = connectedShell()
        c.trigger = "read_error:SocketException(Connection_reset_by_ubuntu)"
        now += 370_000
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost", netCode = "lost"))
        waitState(id, SessionState.RECONNECTING)
        val d = lines(id, " drop ").single()
        assertTrue(d, d.startsWith("$id +370.0s drop reason=CONNECTION_DROPPED net=lost end=read_error:SocketException(Connection_reset_by_<x>) age=370.0s "))
        assertEquals("read_error:SocketException(Connection_reset_by_<x>)", reg.connStats(id)!!.lastDropTrigger)
        // the plain forms pass scrubForLog unchanged (consumers that switch on the `read_error:` prefix keep working)
        for (t in listOf("read_error:SocketException(Connection_reset)", "read_error:SocketException", "eof_ws_1006",
                "watchdog_not_connected(read_error:SocketException(Software_caused_connection_abort))", "probe_timeout")) {
            assertEquals(t, SessionRegistry.scrubForLog(t, listOf("box.example", "ubuntu", "box"), 200))
        }
    }

    /** fix12 item 1: a NETWORK drop → exactly one drop event (reason, netCode, end trigger, age, diagnostics), one attempt trigger=drop. */
    @Test
    fun fix12DropLogsOneEventAndReconnectsWithTriggerDrop() {
        val (id, c) = connectedShell()
        c.trigger = "read_error:SocketException"
        c.diag = "keepalives=3 inbound_age=1.0s max_inbound_gap=30.2s raw=0"
        now += 42_000
        c.drop(ConnectFailure(FailureCause.NETWORK_LOST, "Connection to box.example lost (ubuntu)", netCode = "lost"))
        waitState(id, SessionState.RECONNECTING)
        val drops = lines(id, " drop ")
        assertEquals(logged.toString(), 1, drops.size)
        val d = drops.single()
        assertTrue(d, d.startsWith("$id +42.0s drop reason=NETWORK_LOST net=lost end=read_error:SocketException age=42.0s online=true "))
        assertTrue(d, d.contains("diag=[keepalives=3 inbound_age=1.0s max_inbound_gap=30.2s raw=0]"))
        assertTrue(d, d.endsWith("msg=\"Connection to <x> lost (<x>)\""))
        // 1.2.33 fix96: a first drop (up 42 s, no earlier drop) waits FIRST_DROP_MS, not backoffMs(1) (was backoffMs(1) to 1.2.32)
        assertEquals(listOf(SessionRegistry.FIRST_DROP_MS), sched.live().map { it.delayMs })
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        val attempts = lines(id, " attempt ").map { it.substringAfter(" attempt ") }
        assertEquals(listOf("1 trigger=first", "1 trigger=drop"), attempts)
        assertEquals(1, lines(id, " drop ").size)
        assertEquals(2, lines(id, " connected epoch=").size)
        val st = reg.connStats(id)!!
        assertEquals(SessionRegistry.ConnStats(drops = 1, probes = 0, probeFailures = 0, attempts = 2, connects = 2,
            lastDropTrigger = "read_error:SocketException", lastDropAtMs = now), st)
        assertEquals("drops=1 probes=0/0 last_drop=read_error:SocketException 7s", st.line(now + 7_400))
        // The ring holds the same lines (oldest first).
        assertEquals(logged.filter { it.startsWith("$id ") }, reg.events(id))
        // No end trigger from the engine → the netCode, then the cause, names the drop.
        conn.connections.last().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        assertEquals("connection_dropped", reg.connStats(id)!!.lastDropTrigger)
        assertTrue(lines(id, " drop ").last(), lines(id, " drop ").last().contains("end=- "))
    }

    /** fix12 item 1: the health-line part (SessionManager.health appends it after ` | `). */
    @Test
    fun fix12HealthLineFormat() {
        assertEquals("drops=2 probes=7/1 last_drop=probe_timeout 61s",
            SessionRegistry.ConnStats(2, 7, 1, 3, 3, "probe_timeout", 1_000L).line(62_500L))
        assertEquals("drops=0 probes=0/0 last_drop=-", SessionRegistry.ConnStats(0, 0, 0, 1, 1, null, null).line(5L))
        assertEquals("drops=1 probes=0/0 last_drop=unknown 0s", SessionRegistry.ConnStats(1, 0, 0, 2, 1, null, 10L).line(5L))
        val (id, _) = connectedShell()
        assertEquals("drops=0 probes=0/0 last_drop=-", reg.connStats(id)!!.line(now))
        assertNull(reg.connStats("nope"))
        assertTrue(reg.events("nope").isEmpty())
    }

    /**
     * fix12 item 1 (RC10-E01): resume probes on a healthy CONNECTED session never reconnect it — 50 one at a time, then
     * 50 back to back — and every probe is logged with its source + away time. The ring keeps the newest 16 lines.
     */
    @Test
    fun fix12ResumeProbesNeverReconnectAHealthySession() {
        val ready = AtomicInteger()
        reg.addListener(object : SessionListener { override fun onShellReady(sessionId: String, transport: TerminalTransport) { ready.incrementAndGet() } })
        val (id, c) = connectedShell()
        waitFor("shell ready") { ready.get() == 1 }
        val connectedAt = reg.session(id)!!.connectedAtMs
        for (i in 1..50) {
            now += 4_000
            // 1.2 misc12 (core_test flake, "timed out waiting for probe 49" on vc44's tree under box load): the registry
            // logs "probe alive" BEFORE its worker's finally clears the one-at-a-time flag (SessionRegistry.probe), so a
            // resume sent right after the line can land while the flag is still set and is (correctly) ignored — then no
            // probe i ever started. Deterministic now: resume until probe i has STARTED (each call that starts one logs
            // its start line synchronously, so exactly one start per step), then wait for its result. Same 50 starts,
            // same 50 results, same exact counts below; a call the guard ignored proves nothing either way.
            waitFor("probe $i started") { reg.onResumed("screen", 4_000); lines(id, " probe start ").size == i }
            waitFor("probe $i") { lines(id, " probe alive ").size == i }
        }
        assertEquals(50, c.probes.get())
        assertEquals(50, lines(id, " probe start src=screen away=4000ms in=-1ms").size)
        // misc12: the first back-to-back resume, too, must not race probe 50's finally (else all 50 could be ignored).
        waitFor("first back-to-back probe started") { reg.onResumed("pause", 0); lines(id, " probe start ").size == 51 }
        repeat(49) { reg.onResumed(if (it % 2 == 0) "screen" else "pause", (it + 1).toLong()) }
        waitFor("back-to-back probes settle") { lines(id, " probe start ").size == lines(id, " probe alive ").size && c.probes.get() >= 51 }
        Thread.sleep(50)
        waitFor("quiet") { lines(id, " probe start ").size == lines(id, " probe alive ").size }
        val probes = c.probes.get()
        assertTrue("one probe at a time: $probes", probes in 51..100)
        assertEquals(SessionState.CONNECTED, state(id))
        assertEquals("no new connect", 1, conn.attempts.get())
        assertEquals(1, ready.get())
        assertEquals(connectedAt, reg.session(id)!!.connectedAtMs)
        assertTrue(lines(id, " drop ").isEmpty())
        assertEquals(1, lines(id, " attempt ").size)
        val st = reg.connStats(id)!!
        assertEquals(0, st.drops); assertEquals(probes, st.probes); assertEquals(0, st.probeFailures)
        assertEquals(1, st.attempts); assertEquals(1, st.connects)
        val ring = reg.events(id)
        assertEquals(SessionRegistry.EVENT_RING, ring.size)
        assertEquals(logged.filter { it.startsWith("$id ") }.takeLast(SessionRegistry.EVENT_RING), ring)
    }

    /** fix12 item 1: a dead probe is logged with the engine's end trigger, counted as a failure, then the drop + attempt trigger=drop. */
    @Test
    fun fix12DeadProbeIsLoggedWithItsTrigger() {
        val (id, c) = connectedShell()
        c.trigger = "probe_timeout"
        c.alive = false
        reg.onResumed("pause", 125_000)
        waitFor("dead probe logged") { lines(id, " probe dead ").size == 1 }
        waitState(id, SessionState.RECONNECTING)
        assertTrue(lines(id, " probe start src=pause away=125000ms").size == 1)
        assertTrue(lines(id, " probe dead ").single(), lines(id, " probe dead ").single().endsWith("trigger=probe_timeout"))
        assertTrue(lines(id, " drop ").single(), lines(id, " drop ").single().contains("reason=CONNECTION_DROPPED net=- end=probe_timeout"))
        // A resume while RECONNECTING retries now, named as such.
        reg.onResumed("screen", 5_000)
        waitState(id, SessionState.CONNECTED)
        assertEquals(listOf("1 trigger=first", "1 trigger=resume src=screen"), lines(id, " attempt ").map { it.substringAfter(" attempt ") })
        val st = reg.connStats(id)!!
        assertEquals(1, st.drops); assertEquals(1, st.probes); assertEquals(1, st.probeFailures); assertEquals(2, st.attempts)
        assertEquals("probe_timeout", st.lastDropTrigger)
        // network wake-ups keep their own trigger
        conn.connections.last().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        reg.onNetworkAvailable()
        waitState(id, SessionState.CONNECTED)
        assertEquals("1 trigger=network", lines(id, " attempt ").last().substringAfter(" attempt "))
    }

    /** fix12 item 1: shell end / last-lease closes are logged. */
    @Test
    fun fix12ShellEndAndLeaseCloseAreLogged() {
        val (id, c) = connectedShell()
        val lease = reg.acquireLease(id, "files")!!
        c.transports.single().end(TerminalExit.exited(0))
        waitFor("shell ended kept") { lines(id, "shell ended, connection kept (leases=1)").size == 1 }
        lease.release()
        waitFor("closed") { lines(id, "last lease released after shell end, closing connection").size == 1 }
        waitState(id, SessionState.DISCONNECTED)
        val (id2, c2) = run { reg.clearEnded(); connectedShell() }
        c2.transports.single().end(TerminalExit.exited(0))
        waitFor("shell ended closing") { lines(id2, "shell ended, closing connection").size == 1 }
        waitFor("both connections closed") { !c.open && !c2.open }
    }

    /**
     * fix12 item 1 (privacy): event lines carry the session id, reasons, classes and numbers only — never the host's
     * name / hostname / username, an Access hostname, an address, a path, a key name or a command.
     */
    @Test
    fun fix12EventLinesNeverCarryHostUserPathOrCommand() {
        val secret = Host(id = "h9", name = "Secret Box", hostname = "secret-host.example", username = "bob-user",
            route = Route.CloudflareAccess("ssh.secret-host.example", AccessAuth.BrowserSignIn))
        hosts.save(secret)
        known.trust(KnownHost.idFor(secret), "ssh-ed25519", keyBlob, "x")
        cf.saveBrowserToken("ssh.secret-host.example", "e30.e30.sig".toByteArray(), "bob@mail.example", now + 3_600_000)
        val failNext = AtomicInteger(0)
        conn.script = { _, cb, _ ->
            cb.accessCredential("ssh.secret-host.example", false)
            if (failNext.getAndSet(0) == 1) throw ConnectFailure(FailureCause.TIMEOUT,
                "Timed out connecting to secret-host.example:22 as bob-user via ssh.secret-host.example (10.1.2.3)", netCode = "timeout")
            acceptKeyThenConnect(cb)
        }
        val s = reg.open(secret)
        waitState(s.id, SessionState.CONNECTED)
        reg.onResumed("screen", 4_000)
        waitFor("probe") { lines(s.id, " probe alive ").size == 1 }
        failNext.set(1)
        conn.connections.last().diag = "keepalives=1 inbound_age=0.2s"
        conn.connections.last().drop(ConnectFailure(FailureCause.NETWORK_LOST,
            "java.net.SocketException: reset talking to bob-user@secret-host.example [Secret Box] reading /home/bob-user/.ssh/id_ed25519 " +
                "while running 'tail -f /var/log/auth.log' on fe80::1:2:3 and SECRET-HOST.EXAMPLE", netCode = "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext() // attempt 1 fails (timeout) → attempt 2 scheduled
        waitFor("attempt 2 scheduled") { lines(s.id, " failed reason=TIMEOUT").size == 1 && sched.live().isNotEmpty() }
        sched.runNext()
        waitState(s.id, SessionState.CONNECTED)
        reg.logEvent("net available net=1234 transports=wifi online=true")
        reg.close(s.id)
        val all = logged.toList()
        assertTrue(all.toString(), all.size >= 8)
        for (line in all) {
            for (bad in listOf("secret-host", "SECRET-HOST", "bob-user", "bob@", "Secret Box", "10.1.2.3", "fe80", "/home", ".ssh",
                    "id_ed25519", "tail -f", "/var/log", "auth.log", "mail.example")) {
                assertFalse("'$bad' leaked into: $line", line.contains(bad))
            }
        }
        val drop = all.single { it.contains(" drop ") }
        assertTrue(drop, drop.contains("msg=\"SocketException: reset talking to <x> [<x>] reading <path> while running \"…\" on <ip> and <x>\""))
        val failed = all.single { it.contains(" failed reason=TIMEOUT") }
        assertTrue(failed, failed.contains("msg=\"Timed out connecting to <x>:22 as <x> via <x> (<ip>)\""))
    }

    /** fix12 item 1: [SessionRegistry.scrubForLog] on its own (the patterns the privacy test relies on, plus the length cap). */
    @Test
    fun fix12ScrubForLog() {
        val f = { m: String?, e: List<String>, max: Int -> SessionRegistry.scrubForLog(m, e, max) }
        assertEquals("Connection to <x>:22 failed", f("Connection to box.example:22 failed", listOf("box.example"), 100))
        assertEquals("SocketException: Connection reset", f("java.net.SocketException: Connection reset", emptyList(), 100))
        assertEquals("auth as <user@host> failed", f("auth as alice@10.0.0.5 failed", emptyList(), 100))
        assertEquals("cannot read <path>", f("cannot read /etc/ssh/sshd_config", emptyList(), 100))
        assertEquals("Timed out after 12.3s to <host>", f("Timed out after 12.3s to api.example.org", emptyList(), 100))
        assertEquals("WebSocket close 1006", f("WebSocket close 1006", emptyList(), 100))
        assertEquals("HTTP 403 from <host>", f("HTTP 403 from ssh.example.com", emptyList(), 100))
        assertEquals("ping <x> ng", f("ping pi ng", listOf("pi"), 100))
        assertEquals("ping stays: ping", f("ping stays: ping", listOf("pi"), 100))
        assertEquals("a b", f("a\nb", emptyList(), 100))
        assertEquals("", f(null, emptyList(), 100))
        val long = f("x".repeat(300), emptyList(), 100)
        assertEquals(100, long.length)
        assertTrue(long.endsWith("…"))
    }

    /**
     * fix12 (RC10-E01 root cause, C04 09:10): a network / resume / pause wake-up that lands while a reconnect attempt has its
     * connection up but hasn't published CONNECTED yet must not start a second connect. Before the fix the attempt cleared
     * its in-flight mark first, so the session read RECONNECTING + idle → a 2nd attempt connected and replaced the 1st
     * connection without closing it (2 live server logins with shell + sftp for one session).
     */
    @Test
    fun fix12WakeDuringConnectCommitNeverStartsASecondConnection() {
        val (id, c1) = connectedShell()
        c1.drop(ConnectFailure(FailureCause.NETWORK_LOST, "lost"))
        waitState(id, SessionState.RECONNECTING)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val gateNext = java.util.concurrent.atomic.AtomicBoolean(true)
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb).also { if (gateNext.getAndSet(false)) it.listenerGate = entered to release } }
        sched.runNext() // the reconnect timer → attempt (worker) → parks inside setDisconnectListener
        assertTrue("attempt reached the commit window", entered.await(5, TimeUnit.SECONDS))
        assertEquals(SessionState.RECONNECTING, state(id))
        repeat(10) {
            reg.onNetworkAvailable()
            reg.onResumed("screen", 4_000)
            reg.onResumed("pause", 12_000)
        }
        Thread.sleep(150) // a wrongly started attempt would be connecting by now
        assertEquals("no second connect while the first is committing", 2, conn.attempts.get())
        release.countDown()
        waitState(id, SessionState.CONNECTED)
        Thread.sleep(150)
        assertEquals(2, conn.attempts.get())
        assertEquals(2, conn.connections.size)
        assertEquals("exactly one live connection", 1, conn.connections.count { it.open })
        assertTrue(conn.connections.last().open)
        assertEquals("the dropped connection is closed exactly once", 1, c1.closeCalls.get())
        assertEquals(0, conn.connections.last().closeCalls.get())
        assertTrue(lines(id, "replaced a still-held connection").isEmpty())
        assertEquals(listOf("1 trigger=first", "1 trigger=drop"), lines(id, " attempt ").map { it.substringAfter(" attempt ") })
        // and on CONNECTED the same wake-ups only probe
        repeat(10) { reg.onNetworkAvailable(); reg.onResumed("screen", 4_000) }
        waitFor("probes settle") { lines(id, " probe start ").size == lines(id, " probe alive ").size && lines(id, " probe start ").isNotEmpty() }
        Thread.sleep(100)
        waitFor("probes settle 2") { lines(id, " probe start ").size == lines(id, " probe alive ").size }
        assertEquals(2, conn.attempts.get())
        assertEquals(1, conn.connections.count { it.open })
    }

    /**
     * fix12 (C04 09:10 a): a wake-up that read RECONNECTING just before another wake-up's reconnect completed must not start
     * a second attempt on the now-CONNECTED session (startAttempt re-checks the state). Deterministic: wake #1's own
     * publish (between its state check and startAttempt) runs wake #2 to CONNECTED first.
     */
    @Test
    fun fix12WakeThatRacesAReconnectNeverStartsASecondOne() {
        val (id, c1) = connectedShell()
        c1.drop(ConnectFailure(FailureCause.NETWORK_LOST, "lost"))
        waitState(id, SessionState.RECONNECTING)
        val armed = java.util.concurrent.atomic.AtomicBoolean(false)
        val inside = java.util.concurrent.atomic.AtomicBoolean(false)
        reg.addListener(object : SessionListener {
            override fun onSessionsChanged(sessions: List<SessionInfo>) {
                if (!armed.get() || !inside.compareAndSet(false, true)) return
                armed.set(false)
                reg.onNetworkAvailable() // wake #2: reconnects all the way while wake #1 is paused here
                waitFor("wake #2 connected") { state(id) == SessionState.CONNECTED }
                Thread.sleep(50) // its attempt clears the in-flight mark right after publishing CONNECTED
            }
        })
        armed.set(true)
        reg.onResumed("screen", 4_000) // wake #1
        assertTrue(inside.get())
        Thread.sleep(150)
        assertEquals(SessionState.CONNECTED, state(id))
        assertEquals("no third connect", 2, conn.attempts.get())
        assertEquals(1, conn.connections.count { it.open })
        assertEquals(1, lines(id, "attempt_skipped trigger=resume src=screen state=CONNECTED").size)
        assertEquals(listOf("1 trigger=first", "1 trigger=network"), lines(id, " attempt ").map { it.substringAfter(" attempt ") })
    }

    /**
     * fix12 (C04 09:10 b): a drop the engine reports without closing anything itself — the registry closes the dying
     * connection exactly once (its shell + Files' raw channels end with it) and the session ends with ONE open connection.
     */
    @Test
    fun fix12DropClosesTheDyingConnectionOnceWithItsRawChannels() {
        val (id, c1) = connectedShell()
        val lease = reg.acquireLease(id, "files")!!
        val raws = CopyOnWriteArrayList<com.lulabs.consolu.core.ssh.RawChannel?>()
        reg.openRaw(id, com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("sftp")) { r, _ -> raws.add(r) }
        waitFor("raw open") { raws.size == 1 }
        val raw1 = c1.raws.single()
        c1.dropWithoutClosing(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        // 1.2.40 C75-B (rev-vc86b NIT-D): FakeConnection.close() bumps closeCalls BEFORE it sets open = false and ends its raws,
        // so under load the old wait (closeCalls == 1 alone) could return before raw1.ended was set. Wait on the full state.
        waitFor("dying connection closed") { c1.closeCalls.get() == 1 && !c1.open && raw1.ended != null }
        assertFalse(c1.open)
        assertNotNull("its sftp channel ended with it", raw1.ended)
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        Thread.sleep(100)
        assertEquals(1, c1.closeCalls.get())
        assertEquals(1, conn.connections.count { it.open })
        // the lease survives the reconnect and its holder can open a channel on the new connection
        assertTrue(lease.isActive)
        reg.openRaw(id, com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("sftp")) { r, _ -> raws.add(r) }
        waitFor("raw 2 open") { raws.size == 2 }
        assertEquals(1, conn.connections.last().raws.size)
        raws[1]!!.close(); lease.release()
        reg.close(id)
        waitFor("closed on close") { conn.connections.last().closeCalls.get() == 1 }
        assertEquals("closing the session closes the live connection once, never the old one again", 1, c1.closeCalls.get())
    }

    /** fix12 item 4 (E17): after a full reconnect, serverInfo[SHELL_OPEN_MS] is the NEW connection's figure. */
    @Test
    fun fix12ShellOpenMsTakesTheNewConnectionsFigure() {
        trustKnown()
        val n = AtomicInteger(0)
        conn.script = { _, cb, _ -> acceptKeyThenConnect(cb).also { it.shellOpenBase = 1000 * n.incrementAndGet() } }
        val s = reg.open(host)
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport") { reg.transport(s.id) != null }
        assertEquals("1001", reg.session(s.id)!!.serverInfo[ServerInfoKeys.SHELL_OPEN_MS])
        conn.connections.last().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(s.id, SessionState.RECONNECTING)
        sched.runNext()
        waitState(s.id, SessionState.CONNECTED)
        waitFor("transport 2") { reg.transport(s.id) != null }
        assertEquals(2, conn.connections.size)
        assertEquals("the reconnect's own shell figure", "2001", reg.session(s.id)!!.serverInfo[ServerInfoKeys.SHELL_OPEN_MS])
    }

    @Test
    fun unusedTerminalExitFactoriesExist() {
        // Compile-time check that the term lane's TerminalExit API is what NetSshConnector will use.
        assertTrue(TerminalExit.exited(0) != null && TerminalExit.disconnected("x") != null)
    }
    // ------------------------------------------------------------------------------------------ 0.3 conn03 (RC12-X03)

    private fun rec(i: Int, sid: String = "s$i", host: String = "h1") = DropRecord(
        atMs = 1_763_000_000_000L + i * 1_000L, sessionId = sid, hostId = host, ageMs = 360_000L + i, layer = "tcp",
        trigger = "read_error:SocketException(Connection_reset)", reason = "CONNECTION_DROPPED", netCode = "lost",
        message = "SocketException: Connection reset", detail = if (i % 2 == 0) "Connection reset" else null, inboundAgeMs = 1_200L,
        netAtConnect = "432/wifi", netAtDrop = if (i % 3 == 0) "433/cellular" else "432/wifi", online = true,
        diag = "keepalives=3 my_pings=14 pongs=14 rtt=41ms", app = if (i % 2 == 0) "fgs=fg visible=true screen=on" else null,
    )

    /** The drop ring keeps the newest 20, newest last; forHost is newest first; line() is one line without the host id. */
    @Test
    fun conn03DropLogRingKeepsTheNewest20() {
        val log = DropLog()
        for (i in 1..25) log.add(rec(i, host = if (i % 5 == 0) "h2" else "h1"))
        val all = log.records()
        assertEquals(DropLog.CAPACITY, all.size)
        assertEquals(20, DropLog.CAPACITY)
        assertEquals((6..25).map { "s$it" }, all.map { it.sessionId })
        val h2 = log.forHost("h2")
        assertEquals(listOf("s25", "s20", "s15", "s10"), h2.map { it.sessionId })
        assertEquals(16, log.forHost("h1").size)
        assertEquals("s24", log.forHost("h1").first().sessionId)
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val line = rec(6).line(utc)
        assertEquals("2025-11-13 02:13:26 s6 age=360.0s layer=tcp end=read_error:SocketException(Connection_reset) " +
            "reason=CONNECTION_DROPPED net=lost in=1.2s network=432/wifi>433/cellular online=true back=- " +
            "diag=[keepalives=3 my_pings=14 pongs=14 rtt=41ms] app=[fgs=fg visible=true screen=on] detail=[Connection reset] " +
            "msg=\"SocketException: Connection reset\"", line)
        assertFalse(line, line.contains("h1"))
        assertFalse(line.contains('\n'))
        assertTrue(rec(6).networkChanged)
        assertFalse(rec(7).networkChanged)
        assertTrue(rec(7).line(utc), rec(7).line(utc).contains(" network=432/wifi online=true back=- diag=["))
        log.clear()
        assertTrue(log.records().isEmpty())
    }

    /** encode/decode round trip (tabs + newlines in a field can't break a line); other versions / damaged lines are dropped. */
    @Test
    fun conn03DropLogEncodeDecode() {
        for (i in 1..6) {
            val r = rec(i)
            assertEquals(r, DropLog.decode(DropLog.encode(r)))
        }
        val odd = rec(2).copy(message = "a\tb\nc", detail = null, netCode = null, netAtConnect = null, netAtDrop = null, diag = null, app = null,
            reconnectMs = 1_250, online = false)
        val back = DropLog.decode(DropLog.encode(odd))!!
        assertEquals("a b c", back.message)
        assertEquals(odd.copy(message = "a b c"), back)
        assertFalse(DropLog.encode(odd).contains('\n'))
        assertNull(DropLog.decode(""))
        assertNull(DropLog.decode("d0" + DropLog.encode(rec(1)).removePrefix("d1")))
        assertNull(DropLog.decode(DropLog.encode(rec(1)) + "\textra"))
        assertNull(DropLog.decode(DropLog.encode(rec(1)).replace("\t360001\t", "\tabc\t")))
    }

    @Test
    fun conn03DropLayerOfTrigger() {
        val cases = mapOf(
            "eof_ws_1006" to "ws", "eof_ws_1000" to "ws", "eof" to "tcp", "read_error:SocketException(Connection_reset)" to "tcp",
            "read_error:SocketException" to "tcp", "probe_write_failed" to "tcp", "server_disconnect" to "ssh", "loop_exit" to "ssh",
            "keepalive_timeout" to "keepalive", "probe_timeout" to "probe", "user" to "app",
            "watchdog_not_connected(read_error:SocketException(Software_caused_connection_abort))" to "tcp",
            "watchdog_not_connected(eof_ws_1006)" to "ws", "something_new" to "unknown", "" to "unknown",
        )
        for ((t, layer) in cases) assertEquals(t, layer, DropLog.layerOf(t))
        assertEquals("unknown", DropLog.layerOf(null))
    }

    /** The store is read once (trimmed to the cap) and written on every change; markReconnected marks a record once. */
    @Test
    fun conn03DropLogStoreAndMarkReconnected() {
        val saved = ArrayList<String>()
        var loads = 0
        val store = object : DropLog.Store {
            override fun load(): List<String> { loads++; return ArrayList(saved) }
            override fun save(lines: List<String>) { saved.clear(); saved.addAll(lines) }
        }
        for (i in 1..22) saved.add(DropLog.encode(rec(i)))
        saved.add("garbage line")
        val log = DropLog(store = store)
        assertEquals((3..22).map { "s$it" }, log.records().map { it.sessionId })
        assertEquals(1, loads)
        val r = log.markReconnected("s22", rec(22).atMs + 1_400)
        assertEquals(1_400L, r!!.reconnectMs)
        assertNull("already marked", log.markReconnected("s22", rec(22).atMs + 9_000))
        assertNull("no record", log.markReconnected("nope", 0))
        assertEquals(20, saved.size)
        val again = DropLog(store = store)
        assertEquals(1_400L, again.records().last().reconnectMs)
        assertEquals(" back=1.4s", Regex(" back=[^ ]+").find(again.records().last().line())!!.value)
        // a newer drop of the same session gets its own mark
        again.add(rec(22).copy(atMs = rec(22).atMs + 60_000))
        assertEquals(2_000L, again.markReconnected("s22", rec(22).atMs + 62_000)!!.reconnectMs)
        assertEquals(listOf(1_400L, 2_000L), again.records().filter { it.sessionId == "s22" }.map { it.reconnectMs })
    }

    /** A drop → one record (layer, end detail scrubbed, silence, network then → now), then the reconnect time once back. */
    @Test
    fun conn03RegistryRecordsTheDropAndTheTimeBack() {
        netDesc = "432/wifi"
        val (id, c) = connectedShell()
        c.trigger = "eof_ws_1006"
        c.detail = "close 1006 from box.example"
        c.inboundAge = 31_000
        c.diag = "keepalives=12 my_pings=14 pongs=14 rtt=40ms ws_close=1006"
        netDesc = "433/cellular"
        now += 370_000
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost", netCode = "lost"))
        waitState(id, SessionState.RECONNECTING)
        val r = reg.dropsForHost("h1").single()
        assertEquals(id, r.sessionId)
        assertEquals("ws", r.layer)
        assertEquals("eof_ws_1006", r.trigger)
        assertEquals("CONNECTION_DROPPED", r.reason)
        assertEquals(370_000L, r.ageMs)
        assertEquals(31_000L, r.inboundAgeMs)
        assertEquals("close 1006 from <x>", r.detail)
        assertEquals("432/wifi", r.netAtConnect)
        assertEquals("433/cellular", r.netAtDrop)
        assertTrue(r.networkChanged)
        assertEquals(-1L, r.reconnectMs)
        val rl = logged.filter { it.startsWith("drop_record ") }
        assertEquals(1, rl.size)
        assertTrue(rl[0], rl[0].contains(" $id age=370.0s layer=ws end=eof_ws_1006 reason=CONNECTION_DROPPED net=lost in=31.0s " +
            "network=432/wifi>433/cellular online=true back=- diag=[keepalives=12 my_pings=14 pongs=14 rtt=40ms ws_close=1006] " +
            "detail=[close 1006 from <x>] msg=\"lost\""))
        assertFalse(rl[0], rl[0].contains("box.example"))
        assertEquals("drop_record is not a second drop event", 1, lines(id, " drop ").size)
        now += 1_300
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        waitFor("back time") { reg.dropsForHost("h1").single().reconnectMs >= 0 }
        assertEquals(1_300L, reg.dropsForHost("h1").single().reconnectMs)
        waitFor("back event") { lines(id, " back after_drop=").isNotEmpty() }
        assertTrue(lines(id, " back after_drop=").single(), lines(id, " back after_drop=").single().endsWith(" back after_drop=1.3s network=433/cellular"))
        // a resume probe on the healthy connection adds nothing
        reg.onResumed("screen", 4_000)
        waitFor("probe") { lines(id, " probe alive ").size == 1 }
        assertEquals(1, reg.dropsForHost("h1").size)
        assertEquals(1, lines(id, " back after_drop=").size)
        assertTrue(reg.dropsForHost("other").isEmpty())
    }

    /** item 5: a listener that sees RECONNECTING with a countdown always finds the reconnect timer already armed. */
    @Test
    fun conn03ReconnectingIsPublishedOnlyWithTheTimerArmed() {
        val (id, c) = connectedShell()
        val seen = CopyOnWriteArrayList<Int>()
        reg.addListener(object : SessionListener {
            override fun onSessionsChanged(sessions: List<SessionInfo>) {
                val s = sessions.firstOrNull { it.id == id } ?: return
                if (s.state == SessionState.RECONNECTING && s.nextRetryAtMs != null) seen.add(sched.live().size)
            }
        })
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        assertTrue("published at least once", seen.isNotEmpty())
        assertTrue("timer armed before every RECONNECTING publish: $seen", seen.all { it >= 1 })
        // offline: the state goes out with no countdown and the offline recheck armed
        seen.clear()
        sched.runNext()
        waitState(id, SessionState.CONNECTED)
        online = false
        conn.connections.last().drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        waitState(id, SessionState.RECONNECTING)
        assertNull(reg.session(id)!!.nextRetryAtMs)
        assertTrue(sched.live().map { it.delayMs }.toString(), sched.live().any { it.delayMs == SessionRegistry.OFFLINE_RECHECK_MS })
    }

    /** RC12-E03: renaming a saved host updates its open sessions' labels; the connection fields stay as connected. */
    @Test
    fun conn03RenameUpdatesOpenSessionLabels() {
        val (id, _) = connectedShell()
        val names = CopyOnWriteArrayList<String>()
        reg.addListener(object : SessionListener {
            override fun onSessionsChanged(sessions: List<SessionInfo>) { sessions.firstOrNull { it.id == id }?.let { names.add(it.host.name) } }
        })
        hosts.save(hosts.get("h1")!!.copy(name = "renamed box", group = "lab", pinned = true, hostname = "elsewhere.example"))
        val h = reg.session(id)!!.host
        assertEquals("renamed box", h.name)
        assertEquals("lab", h.group)
        assertTrue(h.pinned)
        assertEquals("box.example", h.hostname)
        assertEquals(SessionState.CONNECTED, reg.session(id)!!.state)
        assertTrue(names.toString(), names.contains("renamed box"))
        // a save that changes no display field publishes nothing new
        val before = names.size
        hosts.save(hosts.get("h1")!!.copy(hostname = "third.example"))
        assertEquals(before, names.size)
        assertEquals(1, conn.attempts.get())
    }

    // ------------------------------------------------------------------------------------------- 0.3 polish03 (UX N15)
    /** An English [ConnHealth.Words] like the app's values/p3_strings.xml + cl_secs / cl_dur_* (plurals by hand). */
    private val enWords = object : ConnHealth.Words {
        override fun status(level: ConnHealth.Level) = when (level) {
            ConnHealth.Level.GOOD -> "Healthy"; ConnHealth.Level.SLOW -> "Slow to respond"
            ConnHealth.Level.SILENT -> "Server not responding"; ConnHealth.Level.CONNECTED -> "Connected"
        }
        override fun lastReply(ago: String) = "Last reply $ago ago"
        override fun roundTrip(ms: Long) = "Round trip $ms ms"
        override fun keepAliveOff() = "Keep-alive off"
        override fun noDrops() = "No drops this session"
        override fun reconnected(n: Int) = if (n == 1) "Reconnected 1 time" else "Reconnected $n times"
        override fun lastDrop(ago: String) = "last drop $ago ago"
        override fun frozen(n: Int) = if (n == 1) "Android paused Consolu 1 time" else "Android paused Consolu $n times"
        override fun seconds1(s: Double) = String.format(java.util.Locale.ROOT, "%.1f s", s)
        override fun seconds(n: Int) = "$n s"
        override fun minutes(n: Int) = "$n min"
        override fun hours(n: Int) = "$n h"
        override val sep = " · "
    }

    @Test
    fun polish03HealthParsesTheDiagnosticsLine() {
        // SshSession.diagnostics() on an Access route (format pinned by its KDoc + conn03's my_pings/pongs/rtt part).
        val access = "keepalives=12 inbound_age=4.1s max_inbound_gap=30.2s ws_pings=11 max_ping_gap=54.0s ping_age=20.3s " +
            "my_pings=14 pongs=14 rtt=41ms raw=0"
        val f = ConnHealth.fields(access)
        assertEquals("4.1s", f["inbound_age"]); assertEquals("41ms", f["rtt"]); assertEquals("0", f["raw"])
        val h = ConnHealth.of(access, null, 0, 30, now)
        assertEquals(4_100L, h.inboundAgeMs); assertEquals(41L, h.rttMs); assertEquals(ConnHealth.Level.GOOD, h.level)
        assertEquals(0, h.drops); assertEquals(-1L, h.lastDropAgeMs)
        // Direct: no WebSocket part → no round trip; a ping not answered yet (`rtt=-`) → none either.
        val direct = ConnHealth.of("keepalives=3 inbound_age=12.0s max_inbound_gap=30.0s raw=1", null, 0, 30, now)
        assertEquals(12_000L, direct.inboundAgeMs); assertEquals(-1L, direct.rttMs)
        assertEquals(-1L, ConnHealth.of("inbound_age=1.0s my_pings=1 pongs=0 rtt=- raw=0", null, 0, 30, now).rttMs)
        // No reading / garbage: unknown, neutral.
        val none = ConnHealth.of(null, null, 0, 30, now)
        assertEquals(-1L, none.inboundAgeMs); assertEquals(ConnHealth.Level.CONNECTED, none.level)
        assertEquals(-1L, ConnHealth.of("inbound_age=abc rtt=xms = =x x=", null, 0, 30, now).inboundAgeMs)
        assertTrue(ConnHealth.fields("  ").isEmpty())
        assertEquals(2_500L, ConnHealth.secsToMs("2.5s")); assertNull(ConnHealth.secsToMs("-1s")); assertNull(ConnHealth.secsToMs("s"))
        // ConnStats feed the drop history; the clock gives the age.
        val st = SessionRegistry.ConnStats(drops = 2, probes = 1, probeFailures = 0, attempts = 3, connects = 3,
            lastDropTrigger = "eof_ws_1006", lastDropAtMs = now - 240_000)
        val d = ConnHealth.of(access, st, 1, 30, now)
        assertEquals(2, d.drops); assertEquals(240_000L, d.lastDropAgeMs); assertEquals(1, d.frozen)
        // A clock that went backwards never gives a negative age.
        assertEquals(0L, ConnHealth.of(access, st.copy(lastDropAtMs = now + 5_000), 0, 30, now).lastDropAgeMs)
    }

    @Test
    fun polish03HealthLevelFollowsTheKeepAlive() {
        assertEquals(ConnHealth.Level.GOOD, ConnHealth.levelOf(0, 30))
        assertEquals(ConnHealth.Level.GOOD, ConnHealth.levelOf(45_000, 30))
        assertEquals(ConnHealth.Level.SLOW, ConnHealth.levelOf(45_001, 30))
        assertEquals(ConnHealth.Level.SLOW, ConnHealth.levelOf(75_000, 30))
        assertEquals(ConnHealth.Level.SILENT, ConnHealth.levelOf(75_001, 30))
        assertEquals(ConnHealth.Level.GOOD, ConnHealth.levelOf(100_000, 120)) // a 2-min keep-alive: quiet is normal
        assertEquals(ConnHealth.Level.SLOW, ConnHealth.levelOf(30_001, 15))
        // Keep-alive off: an idle server may say nothing for good reason → no judgement.
        assertEquals(ConnHealth.Level.CONNECTED, ConnHealth.levelOf(600_000, 0))
        assertEquals(ConnHealth.Level.CONNECTED, ConnHealth.levelOf(-1, 30))
    }

    @Test
    fun polish03HealthInPlainWords() {
        val access = "keepalives=12 inbound_age=1.2s max_inbound_gap=30.2s ws_pings=11 max_ping_gap=54.0s ping_age=20.3s " +
            "my_pings=14 pongs=14 rtt=41ms raw=0"
        val ok = ConnHealth.of(access, SessionRegistry.ConnStats(0, 0, 0, 1, 1, null, null), 0, 30, now).plain(enWords)
        assertEquals(ConnHealth.Plain("Healthy", "Last reply 1.2 s ago · Round trip 41 ms", "No drops this session"), ok)
        // Reconnected twice (last drop 4 min ago), Android froze the app once, server quiet for 52 s on a 30 s keep-alive.
        val st = SessionRegistry.ConnStats(2, 1, 0, 3, 3, "eof_ws_1006", now - 240_000)
        val busy = ConnHealth.of("keepalives=40 inbound_age=52.3s raw=0", st, 1, 30, now).plain(enWords)
        assertEquals("Slow to respond", busy.status)
        assertEquals("Last reply 52 s ago", busy.detail)
        assertEquals("Reconnected 2 times · last drop 4 min ago · Android paused Consolu 1 time", busy.history)
        val one = ConnHealth.of("inbound_age=80.0s", SessionRegistry.ConnStats(1, 0, 0, 2, 2, "eof", now - 3_700_000), 3, 30, now)
            .plain(enWords)
        assertEquals(ConnHealth.Plain("Server not responding", "Last reply 1 min ago",
            "Reconnected 1 time · last drop 1 h ago · Android paused Consolu 3 times"), one)
        // Keep-alive off: neutral status, says so; no reading at all → empty detail (the row shows status + history).
        val off = ConnHealth.of("inbound_age=185.0s raw=0", null, 0, 0, now).plain(enWords)
        assertEquals(ConnHealth.Plain("Connected", "Last reply 3 min ago · Keep-alive off", "No drops this session"), off)
        assertEquals("", ConnHealth.of(null, null, 0, 30, now).plain(enWords).detail)
        // Durations: one decimal under 10 s, whole seconds under a minute, then minutes, then hours (rounded down).
        assertEquals("0.0 s", ConnHealth.duration(0, enWords))
        assertEquals("9.9 s", ConnHealth.duration(9_940, enWords))
        assertEquals("9.9 s", ConnHealth.duration(9_999, enWords))
        assertEquals("10 s", ConnHealth.duration(10_000, enWords))
        assertEquals("12 s", ConnHealth.duration(12_400, enWords))
        assertEquals("59 s", ConnHealth.duration(59_999, enWords))
        assertEquals("1 min", ConnHealth.duration(60_000, enWords))
        assertEquals("59 min", ConnHealth.duration(3_599_999, enWords))
        assertEquals("1 h", ConnHealth.duration(3_600_000, enWords))
        assertEquals("26 h", ConnHealth.duration(26 * 3_600_000L + 59_000, enWords))
    }
}
