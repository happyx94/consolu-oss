package com.lulabs.consolu.core.fwd

import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.ssh.RawChannel
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lu Labs (Consolu 0.4 "Power", lane net04): one running port forward (POWER_CONTRACT P-3/P-4). Pure Kotlin + java.net.
 *
 *  - LOCAL: a ServerSocket on loopback:[ForwardSpec.bindPort]; every accepted connection gets a direct-tcpip channel to
 *    destHost:destPort (as the server sees them) and two pumps.
 *  - DYNAMIC: the same listener speaking SOCKS5 ([Socks5]); the CONNECT target goes to direct-tcpip as given (a domain is
 *    resolved by the server).
 *
 * Binds to [bindAddress] only (default [ForwardAddress.LOOPBACK_V4] = IPv4 127.0.0.1, P-3: never 0.0.0.0, never
 * `getLoopbackAddress()`, which may be ::1 on Android). At most [ForwardLimits.maxConnections] connections at once, and at
 * most [ConnectionBudget.max] across every forward sharing [budget]; more are accepted and closed right away (counted in
 * [rejectedConnections]). bindPort must be 1024..65535 — 0 (an ephemeral port) only with the test-only
 * [allowEphemeralPort]. Half-close is kept: the app
 * closing its side sends SSH EOF ([RawChannel.sendEof]); the server's EOF shuts down the socket's output; the connection ends
 * when both sides are done, on any error, when the channel's connection is lost, or on [stop].
 *
 * Threads (daemon, named `consolu-fwd-<port>…`): one accept thread + two per connection; every one is tracked, and
 * [awaitStopped] proves none is left after [stop]. Counters are cumulative for this start.
 */
class Forwarder(
    val spec: ForwardSpec,
    private val opener: ChannelOpener,
    private val limits: ForwardLimits = ForwardLimits(),
    private val bindAddress: InetAddress = ForwardAddress.LOOPBACK_V4,
    /** The app-wide connection ceiling (ForwardManager passes its one shared budget); standalone = a budget of its own. */
    private val budget: ConnectionBudget = ConnectionBudget(),
    /** TESTS ONLY: let bindPort 0 bind an ephemeral port. Production never sets it (review sec-0.4 F-2). */
    private val allowEphemeralPort: Boolean = false,
    /** State changes (STARTING → LISTENING / FAILED / STOPPED) and a failed connection open; any thread. Last (trailing lambda). */
    private val onChange: (Forwarder) -> Unit = {},
) {
    @Volatile var state: ForwardState = ForwardState.STOPPED
        private set
    @Volatile private var errorCode: String? = null
    @Volatile private var lastError: String? = null

    private val open = AtomicInteger(0)
    private val total = AtomicLong(0)
    private val up = AtomicLong(0)
    private val down = AtomicLong(0)
    private val rejected = AtomicLong(0)
    private val connNo = AtomicInteger(0)

    private val stopping = AtomicBoolean(false)
    @Volatile private var server: ServerSocket? = null
    private val conns = ConcurrentHashMap.newKeySet<Conn>()
    private val threads = ConcurrentHashMap.newKeySet<Thread>()
    private val idleLock = Object()

    /** Connections refused because [ForwardLimits.maxConnections] were open (diagnostics / tests). */
    val rejectedConnections: Long get() = rejected.get()

    /** Threads of this forwarder still running (0 after [stop] once [awaitStopped] returned true). */
    val liveThreads: Int get() = threads.size

    /** The port actually bound (= spec.bindPort; with the test-only [allowEphemeralPort] and port 0 — the real one). */
    @Volatile var boundPort: Int = 0
        private set

    /** The address actually bound (127.0.0.1 in production; null until LISTENING). */
    @Volatile var boundAddress: InetAddress? = null
        private set

    fun status(): ForwardStatus = ForwardStatus(spec, state, open.get(), total.get(), up.get(), down.get(), errorCode, lastError)

    /**
     * Binds and starts accepting. Blocking (the bind only); call off the main thread. Returns LISTENING, or FAILED with
     * PORT_IN_USE / BIND_DENIED / BAD_SPEC. Calling it twice (or after [stop]) returns the current status unchanged.
     */
    fun start(): ForwardStatus {
        synchronized(this) {
            if (state != ForwardState.STOPPED || stopping.get() || server != null) return status()
            state = ForwardState.STARTING
        }
        onChange(this)
        val ephemeral = spec.bindPort == 0 && allowEphemeralPort // tests only (sec-0.4 F-2)
        val portOk = ephemeral || spec.bindPort in ForwardSpec.MIN_BIND_PORT..65535
        val specErrors = if (ephemeral) spec.copy(bindPort = ForwardSpec.MIN_BIND_PORT).validate() else spec.validate()
        if (!portOk || specErrors.isNotEmpty()) return fail(ForwardErrors.BAD_SPEC, "invalid forward")
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true // rebinding right after a reconnect while old connections sit in TIME_WAIT
            ss.bind(InetSocketAddress(bindAddress, spec.bindPort), limits.acceptBacklog)
        } catch (e: BindException) {
            closeQuietly(ss)
            val denied = (e.message ?: "").contains("denied", ignoreCase = true) || (e.message ?: "").contains("EACCES")
            return fail(if (denied) ForwardErrors.BIND_DENIED else ForwardErrors.PORT_IN_USE,
                if (denied) "permission denied" else "port already in use")
        } catch (e: SecurityException) {
            closeQuietly(ss)
            return fail(ForwardErrors.BIND_DENIED, "permission denied")
        } catch (e: IOException) {
            closeQuietly(ss)
            val denied = (e.message ?: "").contains("denied", ignoreCase = true)
            return fail(if (denied) ForwardErrors.BIND_DENIED else ForwardErrors.FAILED, if (denied) "permission denied" else e.javaClass.simpleName)
        }
        synchronized(this) {
            if (stopping.get()) { closeQuietly(ss); return status() } // stopped while binding
            server = ss
            boundPort = ss.localPort
            boundAddress = ss.inetAddress
            state = ForwardState.LISTENING
        }
        spawn("consolu-fwd-${spec.bindPort}") { acceptLoop(ss) }
        onChange(this)
        return status()
    }

    /**
     * Stops listening and closes every connection and channel. Idempotent, quick (closes, never joins); any thread.
     * [errorCode]/[lastError] (e.g. SESSION_ENDED when the session dropped) are kept on the STOPPED status.
     */
    fun stop(errorCode: String? = null, lastError: String? = null) {
        val changed: Boolean
        synchronized(this) {
            if (!stopping.compareAndSet(false, true)) return
            changed = state != ForwardState.STOPPED || errorCode != null
            if (state != ForwardState.FAILED) state = ForwardState.STOPPED
            if (errorCode != null) { this.errorCode = errorCode; this.lastError = lastError }
        }
        server?.let { closeQuietly(it) }
        // ArrayList(…) = one snapshot; conns.toList() could throw (size 1 → first()) while the last connection closes itself.
        for (c in ArrayList(conns)) c.close()
        if (changed) onChange(this)
    }

    /** Waits until every thread of this forwarder has ended (after [stop]). true = none left within [timeoutMs]. */
    fun awaitStopped(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(idleLock) {
            while (threads.isNotEmpty()) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return false
                idleLock.wait(minOf(left, 50))
            }
        }
        return true
    }

    // ---------------------------------------------------------------------------------------------- internals

    private fun fail(code: String, phrase: String): ForwardStatus {
        synchronized(this) {
            errorCode = code
            lastError = phrase
            state = ForwardState.FAILED
        }
        onChange(this)
        return status()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!stopping.get()) {
            val s = try {
                ss.accept()
            } catch (e: IOException) {
                if (!stopping.get()) {
                    // The listener died under us (not a stop): fail the forward, close what's open.
                    synchronized(this) { errorCode = ForwardErrors.FAILED; lastError = "listener stopped (${e.javaClass.simpleName})"; state = ForwardState.FAILED }
                    stopping.set(true)
                    closeQuietly(ss)
                    for (c in ArrayList(conns)) c.close() // snapshot (see stop())
                    onChange(this)
                }
                return
            }
            if (stopping.get()) { closeQuietly(s); return }
            // Per-forward limit first (no slot taken), then the app-wide budget; either one full = accept + close + count.
            if (open.get() >= limits.maxConnections || !budget.tryAcquire()) {
                rejected.incrementAndGet()
                closeQuietly(s)
                continue
            }
            open.incrementAndGet()
            total.incrementAndGet()
            val c = Conn(s, connNo.incrementAndGet())
            conns.add(c)
            if (stopping.get()) { c.close(); return }
            try {
                spawn("consolu-fwd-${spec.bindPort}-c${c.no}") { c.run() }
            } catch (_: Throwable) {
                c.close() // no thread for it (system out of threads): drop this connection, keep listening
            }
        }
    }

    private fun spawn(name: String, body: () -> Unit) {
        val t = Thread({
            try {
                body()
            } catch (_: Throwable) {
                // a pump's unexpected error ends only its connection (Conn.run closes it in finally)
            } finally {
                threads.remove(Thread.currentThread())
                synchronized(idleLock) { idleLock.notifyAll() }
            }
        }, name)
        t.isDaemon = true
        threads.add(t)
        try {
            t.start()
        } catch (e: Throwable) { // OutOfMemoryError "unable to create native thread"
            threads.remove(t)
            throw e
        }
    }

    private fun noteOpenFailure(f: OpenFailed) {
        synchronized(this) {
            if (state != ForwardState.LISTENING) return
            errorCode = if (f.sessionEnded) ForwardErrors.SESSION_ENDED else ForwardErrors.OPEN_FAILED
            lastError = f.phrase
        }
        onChange(this)
    }

    /** A connection opened: an earlier connection's failure (e.g. SESSION_ENDED during a reconnect) no longer applies. */
    private fun noteOpened() {
        val cleared = synchronized(this) {
            if (state != ForwardState.LISTENING || errorCode == null) false else { errorCode = null; lastError = null; true }
        }
        if (cleared) onChange(this)
    }

    /** One accepted connection: setup (SOCKS) + upstream pump on its own thread, downstream pump on a second. */
    private inner class Conn(val socket: Socket, val no: Int) {
        @Volatile var channel: RawChannel? = null
        private val closed = AtomicBoolean(false)
        private val upDone = AtomicBoolean(false)
        private val downDone = AtomicBoolean(false)
        @Volatile private var channelClosed = false

        fun run() {
            try {
                socket.tcpNoDelay = true
                val ins = socket.getInputStream()
                val outs = socket.getOutputStream()
                val target: Socks5.Target? = if (spec.kind == ForwardKind.DYNAMIC) {
                    val deadline = System.currentTimeMillis() + limits.handshakeTimeoutMs
                    try {
                        Socks5.handshake(ins, outs, { deadline - System.currentTimeMillis() }, { socket.soTimeout = it })
                    } catch (e: IOException) {
                        return // bad client / timeout: just close (finally)
                    } finally {
                        try { socket.soTimeout = 0 } catch (_: IOException) {}
                    }
                } else null
                val host = target?.host ?: spec.destHost
                val port = target?.port ?: spec.destPort
                val ch = try {
                    opener.open(host, port, socket.port)
                } catch (t: Throwable) {
                    val f = OpenFailed.of(t)
                    noteOpenFailure(f)
                    if (target != null) try { Socks5.reply(outs, Socks5.replyFor(f)) } catch (_: IOException) {}
                    return
                }
                channel = ch
                if (closed.get()) { closeQuietly(ch); return } // stopped while the server answered
                noteOpened()
                ch.setOnClosed { end ->
                    channelClosed = true
                    // A lost connection loses whatever is in flight anyway; otherwise let the downstream pump drain first.
                    if (end.connectionLost || downDone.get()) close()
                }
                if (target != null) Socks5.reply(outs, Socks5.REP_OK)
                try {
                    spawn("consolu-fwd-${spec.bindPort}-c$no-d") { pumpDown(ch) }
                } catch (_: Throwable) {
                    close(); return
                }
                pumpUp(ch, ins)
            } catch (_: IOException) {
                close()
            } finally {
                if (channel == null) close()
            }
        }

        /** App → server. EOF from the app = SSH EOF (half-close); the connection stays for the server's answer. */
        private fun pumpUp(ch: RawChannel, ins: java.io.InputStream) {
            val buf = ByteArray(limits.bufferBytes)
            try {
                val o = ch.output
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    o.write(buf, 0, n)
                    o.flush()
                    up.addAndGet(n.toLong())
                }
                try { ch.sendEof() } catch (_: IOException) {}
                upDone.set(true)
                if (downDone.get()) close()
            } catch (_: IOException) {
                close()
            }
        }

        /** Server → app. The server's EOF shuts the socket's output (the app sees end of stream). */
        private fun pumpDown(ch: RawChannel) {
            val buf = ByteArray(limits.bufferBytes)
            try {
                val i = ch.input
                val o = socket.getOutputStream()
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    o.write(buf, 0, n)
                    o.flush()
                    down.addAndGet(n.toLong())
                }
                try { socket.shutdownOutput() } catch (_: IOException) {}
                downDone.set(true)
                if (upDone.get() || channelClosed) close()
            } catch (_: IOException) {
                close()
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            closeQuietly(socket)
            channel?.let { closeQuietly(it) }
            conns.remove(this)
            open.decrementAndGet()
            budget.release() // the slot taken in acceptLoop (close runs once per Conn)
        }
    }

    private fun closeQuietly(c: java.io.Closeable) {
        try { c.close() } catch (_: Throwable) {}
    }
}
