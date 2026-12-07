package com.lulabs.consolu.fwdtest

import com.lulabs.consolu.core.fwd.ConnectionBudget
import com.lulabs.consolu.core.fwd.ForwardErrors
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.ForwardStatus
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.Sealed
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultCipher
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.service.CancelCheck
import com.lulabs.consolu.service.ConnectCallbacks
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.ConnectRequest
import com.lulabs.consolu.service.ExecOutput
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.ForwardManager
import com.lulabs.consolu.service.HostKeyVerdict
import com.lulabs.consolu.service.Scheduler
import com.lulabs.consolu.service.SessionRegistry
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.service.ShellRequest
import com.lulabs.consolu.service.SshConnection
import com.lulabs.consolu.service.SshConnector
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalTransport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/*
 * Lu Labs (Consolu 0.4, lane net04): ForwardManager (ForwardControl) over the REAL SessionRegistry with a scripted connector:
 * autoStart on connect, start/stop, D9 (listeners stay through a reconnect, connections ride the new SSH connection),
 * manual stop survives reconnects, session close stops all, lease keeps the connection after the shell ends, exec cap.
 */

private class PlainCipher : VaultCipher {
    override val keyAlias = "fwd_test_plain"
    override fun seal(plain: ByteArray, aad: ByteArray) = Sealed(ByteArray(12), plain.copyOf())
    override fun open(sealed: Sealed, aad: ByteArray) = sealed.ciphertext.copyOf()
    override fun destroyKey() {}
}

private class FTransport : TerminalTransport {
    @Volatile var listener: TerminalTransport.ClosedListener? = null
    private var ended: TerminalExit? = null
    override fun getInput(): InputStream = ByteArrayInputStream(ByteArray(0))
    override fun getOutput(): OutputStream = ByteArrayOutputStream()
    override fun resize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {}
    override fun close() {}
    // 0.5 fake audit (NEXT_0.5): like the real ShellChannelTransport, an end that comes before the listener is kept and
    // delivered when the listener is set (exactly one of end() / setClosedListener() fires it; called outside the lock).
    override fun setClosedListener(listener: TerminalTransport.ClosedListener?) {
        val e = synchronized(this) { this.listener = listener; ended }
        if (e != null) listener?.onTransportClosed(e)
    }
    fun end(exit: TerminalExit) {
        val l = synchronized(this) { ended = exit; listener }
        l?.onTransportClosed(exit)
    }
}

/** One fake SSH connection: direct-tcpip opens give [EchoRaw]s (recorded with their request). */
private class FConn : SshConnection {
    @Volatile var open = true
    @Volatile var listener: ((ConnectFailure?) -> Unit)? = null
    val transports = CopyOnWriteArrayList<FTransport>()
    val requests = CopyOnWriteArrayList<RawChannelRequest>()
    val raws = CopyOnWriteArrayList<EchoRaw>()
    @Volatile var execOut: ByteArray = ByteArray(0)
    override val isOpen get() = open
    override val serverInfo: Map<String, String> get() = mapOf("server" to "SSH-2.0-OpenSSH_10.3")
    override fun openShell(request: ShellRequest): TerminalTransport = FTransport().also(transports::add)
    override fun exec(command: String, timeoutMs: Long) = ExecOutput(execOut, ByteArray(0), 0, null, false, false)
    override fun setDisconnectListener(listener: (ConnectFailure?) -> Unit) { this.listener = listener }
    override fun openRaw(request: RawChannelRequest): RawChannel {
        if (!open) throw ConnectFailure(FailureCause.CONNECTION_DROPPED, "not connected")
        requests.add(request)
        val d = request as? RawChannelRequest.DirectTcpip ?: throw ConnectFailure(FailureCause.PROTOCOL, "only direct-tcpip here")
        return EchoRaw(d.host, d.port).also(raws::add)
    }
    override fun close() { open = false; raws.forEach { it.lose() } }
    fun drop() { open = false; raws.forEach { it.lose() }; listener!!.invoke(ConnectFailure(FailureCause.CONNECTION_DROPPED, "reset")) }
}

private class FConnector(private val keyBlob: ByteArray) : SshConnector {
    val connections = CopyOnWriteArrayList<FConn>()
    override fun connect(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection {
        check(callbacks.verifyHostKey("ssh-ed25519", keyBlob) == HostKeyVerdict.ACCEPT)
        return FConn().also(connections::add)
    }
}

private class FScheduler : Scheduler {
    class Task(val delayMs: Long, val r: Runnable) { @Volatile var cancelled = false }
    val tasks = CopyOnWriteArrayList<Task>()
    override fun schedule(delayMs: Long, r: Runnable): Cancellable { val t = Task(delayMs, r); tasks.add(t); return Cancellable { t.cancelled = true } }
    fun live() = tasks.filter { !it.cancelled }
    fun runNext() { val t = live().first(); tasks.remove(t); t.r.run() }
}

private fun freePort(): Int = ServerSocket().use { it.bind(InetSocketAddress(LO4, 0)); it.localPort }
private fun portFree(p: Int): Boolean = try {
    ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress(LO4, p)); true }
} catch (_: IOException) { false }

private fun echoOnce(port: Int, text: String): String = connectLoopback(port).use { s ->
    s.getOutputStream().write(text.toByteArray()); s.getOutputStream().flush(); s.shutdownOutput()
    String(s.getInputStream().readToEnd())
}

/** As [echoOnce], for a connection the forward is expected to close unanswered (a reset = nothing came back). */
private fun echoOrEmpty(port: Int, text: String): String = try { echoOnce(port, text) } catch (_: IOException) { "" }

/** One registry + manager world; [close] tears it all down and checks no forwarder thread is left. */
private class World(forwards: List<ForwardSpec>, budget: ConnectionBudget = ConnectionBudget()) {
    val dir: File = Files.createTempDirectory("consolu-fwd-test").toFile()
    val main = Executors.newSingleThreadExecutor { r -> Thread(r, "fwdtest-main").apply { isDaemon = true } }
    val mainNotifier = Notifier { main.execute(it) }
    val pool = Executors.newCachedThreadPool { r -> Thread(r, "fwdtest-worker").apply { isDaemon = true } }
    val clock = { System.currentTimeMillis() }
    val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    val hosts = HostStore(File(dir, "hosts.json"), Notifier.DIRECT, clock)
    val known = KnownHostsStore(File(dir, "known_hosts.json"), Notifier.DIRECT, clock)
    val sched = FScheduler()
    val connector = FConnector(keyBlob)
    val reg: SessionRegistry
    val fm: ForwardManager
    val log = CopyOnWriteArrayList<String>()
    val changed = CopyOnWriteArrayList<String>()
    val host: Host

    init {
        val vault = Vault(File(dir, "vault.json"), PlainCipher(), Notifier.DIRECT, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), Notifier.DIRECT, vault)
        val settings = SettingsStore(File(dir, "settings.json"), Notifier.DIRECT)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), Notifier.DIRECT, vault, clock)
        reg = SessionRegistry({ connector }, hosts, keys, known, settings, cf, vault, mainNotifier, pool, sched, clock, promptTimeoutMs = 5_000)
        fm = ForwardManager(reg, { id -> hosts.get(id) }, pool, mainNotifier, { line -> log.add(line) }, budget = budget)
        reg.addListener(fm)
        fm.addListener { sid -> changed.add(sid) }
        host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu", forwards = forwards)
        hosts.save(host)
        known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")
    }

    fun <R> onMain(body: () -> R): R {
        val r = AtomicReference<Any?>(null)
        val err = AtomicReference<Throwable?>(null)
        val l = CountDownLatch(1)
        main.execute { try { r.set(body()) } catch (t: Throwable) { err.set(t) } finally { l.countDown() } }
        expect(l.await(10, TimeUnit.SECONDS)) { "main thread stuck" }
        err.get()?.let { throw it }
        @Suppress("UNCHECKED_CAST") return r.get() as R
    }

    fun connect(): String {
        val id = onMain { reg.open(host) }.id
        waitFor("CONNECTED") { reg.session(id)?.state == SessionState.CONNECTED }
        return id
    }

    fun list(sid: String): List<ForwardStatus> = onMain { fm.list(sid) }
    fun state(sid: String, fid: String): ForwardState? = list(sid).firstOrNull { it.spec.id == fid }?.state

    fun start(sid: String, spec: ForwardSpec): ForwardStatus {
        val r = AtomicReference<ForwardStatus?>(null)
        onMain { fm.start(sid, spec) { st -> r.set(st) } }
        waitFor("start done ${spec.id}") { r.get() != null }
        return r.get()!!
    }

    fun close() {
        try {
            onMain { reg.closeAll() }
            waitFor("forwards stopped", 5_000) { fm.listeningCount() == 0 }
            waitFor("no forwarder thread", 5_000) { threadsNamed("consolu-fwd-") == 0 }
        } finally {
            pool.shutdownNow(); main.shutdownNow()
            dir.deleteRecursively()
        }
    }
}

fun forwardManagerTests() {
    T.check("fm.autoStartOnConnect(+list order, direct-tcpip on the session)") {
        val p1 = freePort(); val p2 = freePort()
        val a = ForwardSpec("a", ForwardKind.LOCAL, p1, "consolu-testbed-echo", 7777, autoStart = true)
        val b = ForwardSpec("b", ForwardKind.DYNAMIC, p2)
        val w = World(listOf(a, b))
        try {
            val sid = w.connect()
            waitFor("autoStart LISTENING") { w.state(sid, "a") == ForwardState.LISTENING }
            val l = w.list(sid)
            expectEq(listOf("a", "b"), l.map { it.spec.id }, "host order")
            expectEq(ForwardState.STOPPED, l[1].state, "b not autoStart")
            expectEq(1, w.fm.listeningCount(), "count")
            expectEq("hello", echoOnce(p1, "hello"), "echo through the session")
            val req = w.connector.connections.last().requests.single() as RawChannelRequest.DirectTcpip
            expectEq("consolu-testbed-echo" to 7777, req.host to req.port, "direct-tcpip target")
            expectEq("127.0.0.1", req.originHost, "origin")
            expect(req.originPort > 0) { "origin port = the app's port" }
            expect(w.changed.contains(sid)) { "listener told" }
            expect(w.log.none { it.contains("consolu-testbed-echo") }) { "log lines carry no destination: ${w.log}" }
        } finally { w.close() }
    }
    T.check("fm.startStop(+PORT_IN_USE, BAD_SPEC, not connected)") {
        val p = freePort()
        val b = ForwardSpec("b", ForwardKind.DYNAMIC, p)
        val w = World(listOf(b))
        try {
            val sid = w.connect()
            expectEq(ForwardState.LISTENING, w.start(sid, b).state, "start")
            expectEq(ForwardState.LISTENING, w.start(sid, b).state, "start again = same, no error")
            expect(!portFree(p)) { "bound" }
            w.onMain { w.fm.stop(sid, "b") }
            waitFor("port free after stop") { portFree(p) }
            expectEq(ForwardState.STOPPED, w.state(sid, "b"), "stopped")
            val taken = ServerSocket(); taken.bind(InetSocketAddress(LO4, 0))
            try {
                val st = w.start(sid, ForwardSpec("c", ForwardKind.DYNAMIC, taken.localPort))
                expectEq(ForwardState.FAILED, st.state, "taken port"); expectEq(ForwardErrors.PORT_IN_USE, st.errorCode, "code")
            } finally { taken.close() }
            val bad = w.start(sid, ForwardSpec("d", ForwardKind.LOCAL, p, "", 0))
            expectEq(ForwardErrors.BAD_SPEC, bad.errorCode, "bad spec")
            val nc = w.start("no-such-session", b)
            expectEq(ForwardErrors.SESSION_ENDED, nc.errorCode, "unknown session")
            expectEq(0, w.fm.listeningCount(), "nothing listening")
        } finally { w.close() }
    }
    T.check("fm.reconnect(D9: listener stays, next connections ride the new SSH connection)") {
        val p = freePort()
        val a = ForwardSpec("a", ForwardKind.LOCAL, p, "consolu-testbed-echo", 7777, autoStart = true)
        val w = World(listOf(a))
        try {
            val sid = w.connect()
            waitFor("LISTENING") { w.state(sid, "a") == ForwardState.LISTENING }
            expectEq("one", echoOnce(p, "one"), "before the drop")
            val c1 = w.connector.connections.last()
            c1.drop()
            waitFor("RECONNECTING") { w.reg.session(sid)?.state == SessionState.RECONNECTING }
            expectEq(ForwardState.LISTENING, w.state(sid, "a"), "listener kept while reconnecting")
            expect(!portFree(p)) { "port still ours during the reconnect" }
            expectEq("", echoOrEmpty(p, "lost"), "a connection in the gap is closed (nothing echoed)")
            waitFor("SESSION_ENDED noted") { w.list(sid)[0].errorCode == ForwardErrors.SESSION_ENDED }
            w.sched.runNext()
            waitFor("CONNECTED again") { w.reg.session(sid)?.state == SessionState.CONNECTED && w.connector.connections.size == 2 }
            val c2 = w.connector.connections.last()
            expectEq("two", echoOnce(p, "two"), "after the reconnect")
            expectEq(1, c2.requests.size, "the new connection carried it")
            expectEq(null, w.list(sid)[0].errorCode, "error cleared")
            expectEq(1, w.fm.listeningCount(), "still one forward")
            // switched off by hand → a later reconnect doesn't bring it back
            w.onMain { w.fm.stop(sid, "a") }
            waitFor("port free") { portFree(p) }
            c2.drop()
            waitFor("RECONNECTING 2") { w.reg.session(sid)?.state == SessionState.RECONNECTING }
            w.sched.runNext()
            waitFor("CONNECTED 3") { w.reg.session(sid)?.state == SessionState.CONNECTED && w.connector.connections.size == 3 }
            Thread.sleep(200)
            expectEq(ForwardState.STOPPED, w.state(sid, "a"), "manual stop wins over autoStart")
        } finally { w.close() }
    }
    T.check("fm.sharedBudget(one ceiling across a session's forwards, rejected= on the stop line)") {
        val p1 = freePort(); val p2 = freePort()
        val a = ForwardSpec("a", ForwardKind.LOCAL, p1, "consolu-testbed-echo", 7777, autoStart = true)
        val b = ForwardSpec("b", ForwardKind.LOCAL, p2, "consolu-testbed-echo", 7777, autoStart = true)
        expectEq(128, ConnectionBudget().max, "the app-wide default (SessionManager passes DEFAULT_MAX)")
        val budget = ConnectionBudget(1)
        val w = World(listOf(a, b), budget)
        try {
            val sid = w.connect()
            waitFor("2 listening") { w.fm.listeningCount() == 2 }
            expect(w.fm.budget === budget) { "the manager hands its one budget to every forward" }
            val held = connectLoopback(p1)
            waitFor("a holds the only slot") { budget.inUse == 1 && w.list(sid)[0].openConnections == 1 }
            expectEq("", echoOrEmpty(p2, "over"), "b's connection closed at once: the shared budget is full")
            expectEq(0, w.list(sid)[1].openConnections, "nothing open on b")
            held.close()
            waitFor("slot back") { budget.inUse == 0 }
            expectEq("free", echoOnce(p2, "free"), "b works once a's connection ended")
            w.onMain { w.fm.stop(sid, "b") }
            val line = w.log.firstOrNull { it.startsWith("fwd stop ") && it.contains("port=$p2") } ?: ""
            expect(line.endsWith("by=user total=1 rejected=1")) { "stop line counts the refusal: '$line'" }
            println("    shared budget 1: a's connection held → b's closed; stop line '$line'")
        } finally { w.close() }
        expectEq(0, budget.inUse, "every slot returned after close")
    }
    T.check("fm.sessionClose(all stop, ports free, threads gone)") {
        val p1 = freePort(); val p2 = freePort()
        val w = World(listOf(
            ForwardSpec("a", ForwardKind.LOCAL, p1, "consolu-testbed-echo", 7777, autoStart = true),
            ForwardSpec("b", ForwardKind.DYNAMIC, p2, autoStart = true)))
        try {
            val sid = w.connect()
            waitFor("2 listening") { w.fm.listeningCount() == 2 }
            val held = connectLoopback(p1)
            waitFor("opened") { w.connector.connections.last().raws.size == 1 }
            w.onMain { w.reg.close(sid) }
            waitFor("0 listening") { w.fm.listeningCount() == 0 }
            waitFor("ports free") { portFree(p1) && portFree(p2) }
            expectEq(-1, try { held.getInputStream().read() } catch (_: IOException) { -1 }, "open connection ended")
            held.close()
            waitFor("threads gone", 5_000) { threadsNamed("consolu-fwd-") == 0 }
        } finally { w.close() }
    }
    T.check("fm.leaseKeepsConnection(shell exit → shellEnded, last forward off → disconnected)") {
        val p = freePort()
        val a = ForwardSpec("a", ForwardKind.LOCAL, p, "consolu-testbed-echo", 7777, autoStart = true)
        val w = World(listOf(a))
        try {
            val sid = w.connect()
            waitFor("LISTENING") { w.state(sid, "a") == ForwardState.LISTENING }
            val c = w.connector.connections.last()
            waitFor("shell listener") { c.transports.lastOrNull()?.listener != null }
            c.transports.last().end(TerminalExit.exited(0))
            while (w.sched.live().isNotEmpty() && w.reg.session(sid)?.shellEnded != true) { w.sched.runNext(); Thread.sleep(20) }
            waitFor("shellEnded, still connected") { w.reg.session(sid)?.let { it.shellEnded && it.state == SessionState.CONNECTED } == true }
            expectEq("kept", echoOnce(p, "kept"), "forward still works after exit")
            w.onMain { w.fm.stop(sid, "a") }
            waitFor("DISCONNECTED once the last forward is off") { w.reg.session(sid)?.state == SessionState.DISCONNECTED }
            waitFor("closed") { !c.open }
        } finally { w.close() }
    }
    T.check("exec.cap(fake engine: cut + truncated + exitCode null)") {
        val w = World(emptyList())
        try {
            val sid = w.connect()
            w.connector.connections.last().execOut = bytesOf(1 shl 20, 3)
            val r = AtomicReference<ExecOutput?>(null)
            w.onMain { w.reg.exec(sid, "cat big", 5_000, 1000) { out, _ -> r.set(out) } }
            waitFor("exec done") { r.get() != null }
            val o = r.get()!!
            expectEq(1000, o.stdout.size, "cut to the cap"); expect(o.truncated) { "truncated" }
            expectEq(null, o.exitCode, "exitCode null when cut")
            val r2 = AtomicReference<ExecOutput?>(null)
            w.onMain { w.reg.exec(sid, "cat big", 5_000, null) { out, _ -> r2.set(out) } }
            waitFor("exec 2") { r2.get() != null }
            expectEq(1 shl 20, r2.get()!!.stdout.size, "no cap = whole output"); expectEq(0, r2.get()!!.exitCode, "exit 0")
        } finally { w.close() }
    }
}
