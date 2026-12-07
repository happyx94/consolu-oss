package com.lulabs.consolu.core.ssh

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchChangedHostKeyException
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.JSchUnknownHostKeyException
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.findConnectError
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One SSH connection (JSch session) over a [StreamTransport]. Threads:
 *  - connect() runs the banner, key exchange, host-key callback and auth on the CALLER's thread;
 *  - JSch then runs one reader thread per session ("Connect thread …"), which feeds every channel;
 *  - one keepalive thread per session (if enabled); listeners fire on short-lived internal threads.
 * openShell / exec / close are safe from any thread.
 */
class SshSession private constructor(
    val spec: ConnectSpec,
    private val jsch: JSch,
    private val js: com.jcraft.jsch.Session,
    private val transport: StreamTransport,
    private val tracked: TrackedInput,
    private val log: SessionLog,
    val hostKey: HostKeyInfo,
    val connectMs: Long,
    /** Auth method that succeeded ("publickey", "password", "keyboard-interactive"). */
    val authMethod: String,
) : java.io.Closeable {

    val serverVersion: String = js.serverVersion ?: ""
    val negotiated: Negotiated = log.negotiated()
    val transportDescription: String get() = transport.description

    /** INFO-level JSch log of the connect (algorithms, auth steps). No secrets. For the session info sheet / bug reports. */
    val connectLog: List<String> get() = log.lines()

    private val listeners = CopyOnWriteArrayList<DisconnectListener>()
    private val ended = AtomicBoolean(false)
    private val userClosed = AtomicBoolean(false)

    @Volatile
    private var keepaliveTimedOutAfterMs = -1L

    /** Set when an explicit keepalive write ([checkAliveNow]) failed: the end is classified NETWORK with this cause. */
    @Volatile
    private var keepaliveWriteError: Throwable? = null

    /**
     * fix12 (RC10-E01): [keepaliveTimedOutAfterMs] was set by [checkAliveNow]'s reply deadline (a resume / network probe),
     * not by the periodic watchdog. Both end as KEEPALIVE_TIMEOUT; only [endTrigger] tells them apart.
     */
    @Volatile
    private var probeTimedOut = false

    /** fix12: set by the watchdog's `!js.isConnected` safety net just before it ends the session ([endTrigger]). */
    @Volatile
    private var endHint: String? = null

    /**
     * fix12 (RC10-E01): why this session ended, for the connection event log (SessionRegistry → logcat ConsoluConn):
     * `keepalive_timeout` (watchdog), `probe_timeout` (checkAliveNow's deadline), `probe_write:<ExceptionClass>`,
     * `server_disconnect` (SSH_MSG_DISCONNECT), `eof` / `eof_ws_<code>` (peer closed; WebSocket close code when known),
     * `read_error:<ExceptionClass>[(<words>)]`, `loop_exit`, `user`, `unknown`; prefixed `watchdog_not_connected` when the
     * watchdog's safety net noticed. Class names and codes, plus a read error's message WORDS ([readErrorDetail]: no host,
     * address, path or number). null while the session is up.
     */
    @Volatile
    var endTrigger: String? = null
        private set

    @Volatile
    var disconnect: Disconnect? = null
        private set

    private val keepalivesSentCount = AtomicInteger()

    /** Debug counter (integration tests, session info). */
    val keepalivesSent: Int get() = keepalivesSentCount.get()

    /** ms since the last inbound SSH byte (gap-9 diagnostics). */
    val lastInboundAgeMs: Long get() = (System.nanoTime() - tracked.lastInboundNanos) / 1_000_000

    /** Longest gap between two inbound SSH reads so far (gap-9 diagnostics). */
    val maxInboundGapMs: Long get() = tracked.maxInboundGapMs

    /** WebSocket pings from the edge (Access routes); null on Direct. */
    val pingStats: com.lulabs.consolu.core.net.PingStats? get() = transport.pingStats

    /** 0.4 (net04, drops04 F2): the Cloudflare edge colo of this session's transport ("LAX"), null on TCP / none sent. */
    val edgeColo: String? get() = transport.edgeColo

    /**
     * One line for logs / the session info sheet (gap 9). No secrets, no host names: counters and ages only, e.g.
     * `keepalives=12 inbound_age=4.1s max_inbound_gap=30.2s ws_pings=11 max_ping_gap=54.0s ping_age=20.3s`.
     */
    fun diagnostics(): String {
        val p = pingStats
        val sb = StringBuilder()
        sb.append("keepalives=").append(keepalivesSent)
        sb.append(" inbound_age=").append(secs(lastInboundAgeMs))
        sb.append(" max_inbound_gap=").append(secs(maxInboundGapMs))
        if (p != null) {
            sb.append(" ws_pings=").append(p.count)
            sb.append(" max_ping_gap=").append(secs(p.maxGapMs))
            sb.append(" ping_age=").append(if (p.lastAgeMs < 0) "-" else secs(p.lastAgeMs))
            // 0.3 (conn03, RC12-X03): our own WebSocket pings (sent / skipped while the writer was busy), pongs, last round trip.
            if (p.sent > 0 || p.pongs > 0 || p.skipped > 0) {
                sb.append(" my_pings=").append(p.sent)
                if (p.skipped > 0) sb.append('/').append(p.skipped).append("skip")
                sb.append(" pongs=").append(p.pongs)
                sb.append(" rtt=").append(if (p.lastRttMs < 0) "-" else "${p.lastRttMs}ms")
            }
        }
        transport.peerCloseCode?.let { sb.append(" ws_close=").append(it) }
        transport.edgeColo?.let { sb.append(" colo=").append(it) } // 0.4 net04 (drops04 F2): edge code only, never an IP
        sb.append(" raw=").append(rawChannelCount)
        return sb.toString()
    }

    /**
     * 0.3 (conn03, RC12-X03): free-text end details for a drop record, once the session has ended — the edge's WebSocket close
     * reason and the server's SSH_MSG_DISCONNECT text (both as sent; the caller scrubs them before any log), plus the read
     * error's class + message. null while up or when there is nothing to add.
     */
    fun endDetail(): String? {
        if (!ended.get()) return null
        val parts = ArrayList<String>(3)
        transport.peerCloseReasonText?.takeIf { it.isNotBlank() }?.let { parts.add("ws_reason=\"" + it.take(123) + "\"") }
        log.serverDisconnectReason()?.takeIf { it.isNotBlank() }?.let { parts.add("ssh_disconnect=\"" + it.take(160) + "\"") }
        tracked.readError?.let { e -> parts.add("read_error=" + e.javaClass.simpleName + (e.message?.let { m -> "(\"" + m.take(120) + "\")" } ?: "")) }
        return if (parts.isEmpty()) null else parts.joinToString(" ")
    }

    private fun secs(ms: Long): String = "%.1fs".format(java.util.Locale.ROOT, ms / 1000.0)

    /** Private keys JSch still holds for this session; 0 once auth is over (NIT-03). Test hook. */
    internal val loadedIdentityCount: Int get() = jsch.identityNames.size

    val isConnected: Boolean get() = !ended.get() && js.isConnected

    internal val shells = CopyOnWriteArrayList<ShellChannelImpl>()

    /** Open non-PTY channels ([openRaw]); each removes itself when it ends. */
    internal val raws = CopyOnWriteArrayList<RawChannelImpl>()

    /** Raw channels still open when the session ended (read by NetSshConnector: not a clean close if Files was busy). */
    @Volatile
    var rawChannelsOpenAtEnd: Int = 0
        private set

    /** Open raw channels right now (diagnostics, tests). */
    val rawChannelCount: Int get() = raws.size

    fun addDisconnectListener(l: DisconnectListener) {
        listeners.add(l)
        val d = disconnect
        if (d != null && listeners.remove(l)) SshThreads.run { l.onDisconnect(d) }
    }

    fun removeDisconnectListener(l: DisconnectListener) {
        listeners.remove(l)
    }

    /**
     * Interactive PTY session. [command] null = the login shell; otherwise a PTY exec (e.g. [SshCommands.TMUX_ATTACH]).
     * [env] is sent as SSH env requests (servers usually accept only LANG / LC_*).
     */
    fun openShell(
        termType: String,
        cols: Int,
        rows: Int,
        widthPx: Int,
        heightPx: Int,
        env: Map<String, String> = emptyMap(),
        command: String? = null,
    ): ShellChannel {
        checkOpen()
        val c = cols.coerceAtLeast(1)
        val r = rows.coerceAtLeast(1)
        val w = widthPx.coerceAtLeast(0)
        val h = heightPx.coerceAtLeast(0)
        // NOTE: ChannelShell and ChannelExec share the package-private JSch class ChannelSession. Never let Kotlin infer
        // that common supertype (an if/when expression over both, scope functions, generics): it emits
        // `checkcast com/jcraft/jsch/ChannelSession` → IllegalAccessError on the JVM and ART. Keep each channel in a local
        // typed as its public class and store it as com.jcraft.jsch.Channel. tools/net_unit.sh greps the bytecode for this.
        val ch: com.jcraft.jsch.Channel
        try {
            if (command == null) {
                val s: com.jcraft.jsch.ChannelShell = js.openChannel("shell") as com.jcraft.jsch.ChannelShell
                s.setPty(true)
                s.setPtyType(termType, c, r, w, h)
                s.setAgentForwarding(false)
                for ((k, v) in env) s.setEnv(k, v)
                ch = s
            } else {
                val x: com.jcraft.jsch.ChannelExec = js.openChannel("exec") as com.jcraft.jsch.ChannelExec
                x.setCommand(command)
                x.setPty(true)
                x.setPtyType(termType, c, r, w, h)
                x.setAgentForwarding(false)
                for ((k, v) in env) x.setEnv(k, v)
                ch = x
            }
        } catch (e: JSchException) {
            throw disconnect?.error ?: SshError.ChannelFailed("terminal", e)
        }
        val shell = ShellChannelImpl(this, ch)
        shell.connect(spec.timeouts.handshakeMs)
        shells.add(shell)
        return shell
    }

    /**
     * A non-PTY channel as raw byte streams (contract RawChannel.kt, 0.2): an SSH subsystem ("sftp") or an exec without a
     * PTY (root browsing via `sudo -n …sftp-server`). Shares this connection with the terminal and every other channel;
     * closing it closes only this channel. Blocks up to [timeoutMs] for the server to accept (a refused subsystem /
     * command → [SshError.ChannelFailed]; a dead connection → the connection's error or [SshError.NotConnected]).
     * Call off the main thread.
     */
    fun openRaw(request: RawChannelRequest, timeoutMs: Long = 15_000, tuning: RawChannelTuning = rawTuning): RawChannel {
        checkOpen()
        // ChannelSession note in openShell: each channel stays in a local typed as its public class, stored as Channel.
        val ch: com.jcraft.jsch.Channel
        try {
            when (request) {
                is RawChannelRequest.Subsystem -> {
                    val sub: com.jcraft.jsch.ChannelSubsystem = js.openChannel("subsystem") as com.jcraft.jsch.ChannelSubsystem
                    sub.setSubsystem(request.name)
                    sub.setWantReply(true) // a server without the subsystem fails the open instead of closing later
                    sub.setPty(false)
                    sub.setAgentForwarding(false)
                    ch = sub
                }
                is RawChannelRequest.Exec -> {
                    val x: com.jcraft.jsch.ChannelExec = js.openChannel("exec") as com.jcraft.jsch.ChannelExec
                    x.setCommand(request.command)
                    x.setPty(false)
                    x.setAgentForwarding(false)
                    ch = x
                }
                is RawChannelRequest.DirectTcpip -> {
                    // 0.4 (net04, POWER_CONTRACT §3): RFC 4254 §7.2. No input stream set → JSch's connect sends the
                    // channel open on this thread and waits for the answer (no DirectTCPIP pump thread of its own).
                    val d: com.jcraft.jsch.ChannelDirectTCPIP = js.openChannel("direct-tcpip") as com.jcraft.jsch.ChannelDirectTCPIP
                    d.setHost(request.host)
                    d.setPort(request.port)
                    d.setOrgIPAddress(request.originHost)
                    d.setOrgPort(request.originPort)
                    ch = d
                }
            }
            ch.setInputStream(null)
            ch.setLocalWindowSizeMax(tuning.windowMaxBytes.coerceIn(32 * 1024, 64 * 1024 * 1024))
            ch.setLocalPacketSize(tuning.packetMaxBytes.coerceIn(4 * 1024, 258_048))
        } catch (e: JSchException) {
            throw disconnect?.error ?: SshError.ChannelFailed(when (request) {
                is RawChannelRequest.Subsystem -> "${request.name} channel"
                is RawChannelRequest.Exec -> "command channel"
                is RawChannelRequest.DirectTcpip -> "forwarded connection"
            }, e)
        }
        val raw = RawChannelImpl(this, ch, request, tuning)
        raws.add(raw) // before connect: a session that ends meanwhile ends this channel too
        try {
            raw.connect(timeoutMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
        } catch (e: Throwable) {
            raws.remove(raw)
            throw e
        }
        if (ended.get()) raw.sessionEnded() // ended between the add and the connect: report it like any drop
        return raw
    }

    /** Runs [command] without a PTY and collects its output. Blocks up to [timeoutMs] (then the channel is closed, timedOut = true). */
    fun exec(command: String, timeoutMs: Long = 30_000, maxOutputBytes: Int = 4 shl 20): ExecResult =
        exec(command, timeoutMs, maxOutputBytes, stopAtCap = false)

    /**
     * 0.4 (net04, ui04-power R2-net): as [exec]; with [stopAtCap] the channel is closed as soon as either stream passes
     * [maxOutputBytes] (exitCode null, truncated = true) instead of draining the command to its end — snippet "Run as
     * one-off" caps output at 256 KiB this way, so `yes` or a huge `cat` can't keep the channel busy for the timeout.
     */
    fun exec(command: String, timeoutMs: Long, maxOutputBytes: Int, stopAtCap: Boolean): ExecResult {
        checkOpen()
        val ch: com.jcraft.jsch.ChannelExec
        try {
            ch = js.openChannel("exec") as com.jcraft.jsch.ChannelExec
        } catch (e: JSchException) {
            throw disconnect?.error ?: SshError.ChannelFailed("command", e)
        }
        ch.setCommand(command)
        ch.setPty(false)
        ch.setAgentForwarding(false)
        val out = CappedSink(maxOutputBytes)
        val err = CappedSink(maxOutputBytes)
        ch.setOutputStream(out, false)
        ch.setErrStream(err, false)
        ch.setInputStream(null)
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            ch.connect(minOf(timeoutMs, spec.timeouts.handshakeMs.toLong()).toInt().coerceAtLeast(1))
        } catch (e: JSchException) {
            ch.disconnect()
            throw disconnect?.error ?: if (!js.isConnected) SshError.NotConnected() else channelOpenError(ch, "command", e)
        }
        var timedOut = false
        var stopped = false
        try {
            while (!ch.isClosed) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) {
                    timedOut = true; break
                }
                if (!js.isConnected) break
                if (stopAtCap && (out.truncated || err.truncated)) {
                    stopped = true; break
                }
                out.awaitClosed(minOf(left, 20))
            }
        } finally {
            if (!ch.isClosed || timedOut || stopped) ch.disconnect()
        }
        if (!timedOut && !stopped && !ch.isClosed && !js.isConnected) throw disconnect?.error ?: SshError.NotConnected()
        val status = if (stopped) -1 else ch.exitStatus
        return ExecResult(
            out.bytes(), err.bytes(),
            exitCode = if (status >= 0) status else null,
            exitSignal = if (stopped) null else ch.exitSignal?.takeIf { it.isNotEmpty() },
            timedOut = timedOut,
            truncated = out.truncated || err.truncated,
        )
    }

    /**
     * Sends one keepalive NOW (want-reply global request) and waits up to [replyTimeoutMs] for any inbound SSH bytes.
     * true = the server answered (or other traffic arrived after the send); false = the session is ended or has just
     * been ended by this call: the write failed (→ Disconnect NETWORK) or nothing came back in time (→ KEEPALIVE_TIMEOUT).
     * Blocking: call off the main thread. Used on a network change (security review 0.1 SHOULD-02): a socket on the old
     * network can look "connected" until the periodic watchdog gives up, ~interval × (maxMissed + 1) later; this finds
     * out in one round trip. Counts in [keepalivesSent].
     */
    fun checkAliveNow(replyTimeoutMs: Long = 15_000): Boolean {
        if (!isConnected) return false
        val sentAt = System.nanoTime()
        val writeError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        SshThreads.run {
            try {
                js.sendKeepAliveMsg()
                keepalivesSentCount.incrementAndGet()
            } catch (e: Exception) {
                writeError.set(e)
            }
        }
        val deadline = sentAt + replyTimeoutMs.coerceAtLeast(1) * 1_000_000
        while (true) {
            if (ended.get()) return false
            val we = writeError.get()
            if (we != null) {
                keepaliveWriteError = we
                endNow()
                return false
            }
            if (tracked.lastInboundNanos - sentAt > 0) return true
            val now = System.nanoTime()
            if (now - deadline >= 0) {
                probeTimedOut = true // fix12: before the timeout itself, so classifyEnd never sees one without the other
                keepaliveTimedOutAfterMs = (now - sentAt) / 1_000_000
                endNow()
                return false
            }
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return isConnected
            }
        }
    }

    /** Ends the session from our side (watchdog / failed probe): closing the transport unblocks JSch's reader. */
    private fun endNow() {
        transport.close()
        try {
            js.disconnect()
        } catch (_: Exception) {
        }
        onEnded()
    }

    /** Idempotent. Fires Disconnect(USER) to listeners if the session was up. */
    override fun close() {
        userClosed.set(true)
        try {
            js.disconnect()
        } catch (_: Exception) {
        }
        transport.close()
        onEnded()
    }

    override fun toString() = "SshSession(${spec.user}@${spec.host}:${spec.port}, ${transport.description}, connected=$isConnected)"

    private fun checkOpen() {
        if (!isConnected) throw disconnect?.error ?: SshError.NotConnected()
    }

    // --- end of session -----------------------------------------------------------------------------------------

    /** Called when JSch closes the proxy (its disconnect()), by close(), or by the keepalive watchdog. */
    internal fun onEnded() {
        if (!ended.compareAndSet(false, true)) return
        rawChannelsOpenAtEnd = raws.size
        val d = classifyEnd()
        disconnect = d
        val ls = ArrayList(listeners) // one snapshot (toList() at size 1 = get(0), racy against a concurrent removeListener)
        listeners.clear()
        SshThreads.run {
            for (l in ls) try {
                l.onDisconnect(d)
            } catch (_: Exception) {
            }
        }
        for (s in shells) s.sessionEnded()
        for (r in raws) r.sessionEnded()
    }

    private fun classifyEnd(): Disconnect {
        // fix12: the trigger mirrors the classification order below (same inputs, read once).
        endTrigger = try {
            endTriggerOf(
                keepaliveTimedOut = keepaliveTimedOutAfterMs >= 0, probeTimedOut = probeTimedOut, userClosed = userClosed.get(),
                probeWriteError = keepaliveWriteError, serverDisconnect = log.serverDisconnectReason() != null, eof = tracked.eof,
                peerCloseCode = transport.peerCloseCode, readError = tracked.readError, loopExit = log.loopExitMessage() != null,
                hint = endHint,
            )
        } catch (_: RuntimeException) {
            "unknown"
        }
        if (keepaliveTimedOutAfterMs >= 0) return Disconnect(Disconnect.Kind.KEEPALIVE_TIMEOUT, SshError.KeepaliveTimeout(keepaliveTimedOutAfterMs))
        if (userClosed.get()) return Disconnect(Disconnect.Kind.USER, null)
        keepaliveWriteError?.let { e -> return Disconnect(Disconnect.Kind.NETWORK, e.findConnectError() ?: NetError.ConnectionLost(RouteStep.TCP, e)) }
        log.serverDisconnectReason()?.let { return Disconnect(Disconnect.Kind.SERVER, SshError.ServerClosed(null, it)) }
        if (tracked.eof) {
            // fix4-rf F4-SHOULD-1: read through the StreamTransport interface, never a cast — SshSession may hold a wrapper
            // (NetSshConnector's PromptWatchTransport), which forwards the inner WebSocket's close code.
            return Disconnect(Disconnect.Kind.SERVER, SshError.ServerClosed(null, peerCloseReason(transport.peerCloseCode)))
        }
        tracked.readError?.let { e ->
            val ce = e.findConnectError()
            return Disconnect(Disconnect.Kind.NETWORK, ce ?: NetError.ConnectionLost(RouteStep.TCP, e))
        }
        val loopExit = log.loopExitMessage()
        if (loopExit != null) return Disconnect(Disconnect.Kind.SERVER, SshError.Protocol(null, loopExit))
        return Disconnect(Disconnect.Kind.NETWORK, NetError.ConnectionLost(RouteStep.TCP, null))
    }

    // --- keepalive ------------------------------------------------------------------------------------------------

    private fun startKeepalive() {
        val intervalMs = spec.keepaliveIntervalSec * 1000L
        if (intervalMs <= 0) return
        val maxMissed = spec.keepaliveMaxMissed.coerceAtLeast(1)
        val tickMs = (intervalMs / 4).coerceIn(250L, 5_000L)
        val sending = AtomicBoolean(false)
        val t = Thread({
            // Like OpenSSH ServerAliveInterval/CountMax: a keepalive (want-reply global request) after intervalMs with no
            // inbound SSH bytes, then one per interval while unanswered; maxMissed unanswered + one more interval → timeout.
            var missed = 0
            var lastSentNanos = 0L
            while (!ended.get()) {
                try {
                    Thread.sleep(tickMs)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (ended.get()) break
                if (!js.isConnected) { // safety net: JSch ended without our proxy callback
                    endHint = "watchdog_not_connected"
                    onEnded()
                    break
                }
                val now = System.nanoTime()
                val idleMs = (now - tracked.lastInboundNanos) / 1_000_000
                if (idleMs < intervalMs) {
                    missed = 0
                    continue
                }
                if (missed > 0 && (now - lastSentNanos) / 1_000_000 < intervalMs) continue
                if (missed >= maxMissed) {
                    keepaliveTimedOutAfterMs = idleMs
                    endNow() // transport.close() unblocks JSch's reader → its disconnect() → onEnded()
                    break
                }
                missed++
                lastSentNanos = now
                if (sending.compareAndSet(false, true)) {
                    SshThreads.run {
                        try {
                            js.sendKeepAliveMsg()
                            keepalivesSentCount.incrementAndGet()
                        } catch (_: Exception) {
                        } finally {
                            sending.set(false)
                        }
                    }
                }
            }
        }, "consolu-ssh-keepalive")
        t.isDaemon = true
        t.start()
    }

    companion object {
        /** Default [RawChannelTuning] for [openRaw] (lane sftp-spike's RECOMMENDATION sets the numbers). */
        @Volatile
        var rawTuning: RawChannelTuning = RawChannelTuning()

        /**
         * The end-of-session reason for a transport that hit EOF with peer close code [code] (classifyEnd): a normal close
         * (1000) or a close frame without a code (1005) adds nothing; any other code (1001 going away, 1006 dropped,
         * 1011 edge error, Access policy / token closes) becomes "WebSocket close NNNN"; null (TCP / still open) → null.
         */
        internal fun peerCloseReason(code: Int?): String? = code?.takeIf { it != 1000 && it != 1005 }?.let { "WebSocket close $it" }

        /**
         * fix12 (RC10-E01): the [endTrigger] for a session that ended with these facts — same precedence as classifyEnd.
         * [hint] (`watchdog_not_connected`) prefixes the underlying trigger, e.g. `watchdog_not_connected(eof)`. Pure (tests).
         */
        internal fun endTriggerOf(
            keepaliveTimedOut: Boolean,
            probeTimedOut: Boolean,
            userClosed: Boolean,
            probeWriteError: Throwable?,
            serverDisconnect: Boolean,
            eof: Boolean,
            peerCloseCode: Int?,
            readError: Throwable?,
            loopExit: Boolean,
            hint: String? = null,
        ): String {
            val base = when {
                keepaliveTimedOut -> if (probeTimedOut) "probe_timeout" else "keepalive_timeout"
                userClosed -> "user"
                probeWriteError != null -> "probe_write:" + probeWriteError.javaClass.simpleName
                serverDisconnect -> "server_disconnect"
                eof -> if (peerCloseCode != null) "eof_ws_$peerCloseCode" else "eof"
                readError != null -> "read_error:" + readError.javaClass.simpleName + readErrorDetail(readError.message)
                loopExit -> "loop_exit"
                else -> "unknown"
            }
            return when {
                hint == null -> base
                base == "unknown" -> hint
                else -> "$hint($base)"
            }
        }

        /**
         * fix13 add-on (C04 11:14): a read error's message as `(Connection_reset)`, so the drop log tells reset / abort /
         * timeout apart. Words only: a token with a digit, dot, slash, `@`, other punctuation or non-ASCII (addresses, hosts,
         * ports, paths, errno numbers) → `<x>`; words joined by `_` (an `end=` value stays one whitespace-free token, the
         * `read_error:<Class>` prefix is unchanged); at most [READ_DETAIL_MAX] chars inside the parens; "" when no word is
         * left. SessionRegistry scrubs the whole trigger again (scrubForLog + the host's own names). Pure (tests).
         */
        internal fun readErrorDetail(msg: String?): String {
            if (msg.isNullOrBlank()) return ""
            val words = ArrayList<String>()
            for (raw in msg.replace(Regex("""[()\[\]{},;:"`]"""), " ").split(Regex("""\s+"""))) {
                val w = raw.replace("'", "").trimEnd('.', '!', '?')
                if (w.isEmpty()) continue
                val ok = w.all { it in 'A'..'Z' || it in 'a'..'z' || it == '-' }
                if (ok) words.add(w) else if (words.lastOrNull() != "<x>") words.add("<x>")
            }
            if (words.none { it != "<x>" }) return ""
            val sb = StringBuilder()
            for (w in words) {
                val add = if (sb.isEmpty()) w else "_$w"
                if (sb.length + add.length > READ_DETAIL_MAX) break
                sb.append(add)
            }
            return if (sb.isEmpty()) "" else "($sb)"
        }

        internal const val READ_DETAIL_MAX = 60

        /**
         * DNS → TCP → (TLS → ACCESS) → SSH banner → key exchange + host key → auth. Blocking; throws [ConnectError]
         * (NetError, AccessError, SshError). [cancel] from another thread aborts (→ SshError.Cancelled).
         */
        fun connect(spec: ConnectSpec, cancel: CancelSignal? = null): SshSession = open(spec, cancel, null)!!

        /** RouteTest: banner + key exchange + host key only; spec.auth and spec.hostKeyVerifier are ignored, no auth is sent. */
        internal fun probe(spec: ConnectSpec, cancel: CancelSignal?): ProbeResult {
            val p = ProbeResult()
            open(spec, cancel, p)
            return p
        }

        private fun open(spec: ConnectSpec, cancel: CancelSignal?, probe: ProbeResult?): SshSession? {
            val t0 = System.nanoTime()
            if (cancel?.isCancelled == true) throw SshError.Cancelled(RouteStep.DNS)
            val listener = spec.listener
            val jsch = JSch()
            val log = SessionLog(listener)

            // Keys first: a wrong passphrase fails before any network traffic.
            val preferred = LinkedHashSet<String>()
            var password: ByteArray? = null
            var prompter: KbdPrompter? = null
            if (probe == null) for (m in spec.auth) when (m) {
                is AuthMethod.PublicKey -> {
                    try {
                        addKey(jsch, m)
                    } catch (e: SshError) {
                        clearIdentities(jsch) // keys added before this one
                        password?.fill(0)
                        throw e
                    }
                    preferred.add("publickey")
                }
                is AuthMethod.Password -> {
                    if (password == null) password = m.password.copyOf()
                    // keyboard-interactive first: JSch answers a lone "Password:" prompt with it (PAM servers), and only the
                    // password method zeroes the copy afterwards.
                    preferred.add("keyboard-interactive")
                    preferred.add("password")
                }
                is AuthMethod.KeyboardInteractive -> {
                    if (prompter == null) prompter = m.prompter
                    preferred.add("keyboard-interactive")
                }
            }
            if (preferred.isEmpty()) {
                if (probe == null) throw IllegalArgumentException("ConnectSpec.auth is empty")
                preferred.add("publickey") // never reached: the probe stops at the host key
            }

            val transport = try {
                spec.transport.open(spec.timeouts, listener)
            } catch (e: ConnectError) {
                password?.fill(0)
                clearIdentities(jsch)
                throw if (cancel?.isCancelled == true) SshError.Cancelled(e.step) else e
            }
            cancel?.onCancel { transport.close() }
            val tracked = TrackedInput(transport.input)
            val repo = VerifyingHostKeys(spec, log, probe = probe != null)
            val ui = Prompts(password != null, prompter)
            val js: com.jcraft.jsch.Session
            try {
                js = jsch.getSession(spec.user, spec.host, spec.port)
                js.setLogger(log)
                js.setConfig(SshAlgorithms.config(preferred.joinToString(","), spec.preferredHostKeyTypes))
                js.setHostKeyRepository(repo)
                js.setUserInfo(ui)
                js.setDaemonThread(true)
                password?.let { js.setPassword(it) }
            } catch (e: JSchException) {
                transport.close()
                password?.fill(0)
                clearIdentities(jsch)
                throw SshError.Protocol(RouteStep.SSH_BANNER, e.message ?: "setup failed", e)
            }
            lateinit var session: SshSession
            val proxy = TransportProxy(transport, tracked) { if (log.established) session.onEnded() }
            js.setProxy(proxy)
            transport.setReadTimeoutMs(spec.timeouts.handshakeMs)
            log.stepStart(RouteStep.SSH_BANNER)
            try {
                js.connect(spec.timeouts.handshakeMs)
            } catch (e: Exception) {
                transport.close()
                try {
                    js.disconnect()
                } catch (_: Exception) {
                }
                if (probe != null && repo.probed && cancel?.isCancelled != true) {
                    probe.hostKey = repo.accepted
                    probe.serverVersion = log.remoteVersion()
                    probe.negotiated = log.negotiated()
                    return null
                }
                val err = mapConnectFailure(e, spec, log, repo, ui, tracked, cancel)
                log.stepFail(err)
                throw err
            } finally {
                password?.fill(0)
                cancel?.clear()
                // NIT-03: auth is over (success or failure): wipe the decrypted private keys JSch holds. Re-key and
                // channels never need them again. (Plain statement call: no scope functions on JSch types.)
                clearIdentities(jsch)
            }
            if (probe != null) { // can't happen (the probe's host-key check aborts the handshake); be safe anyway
                js.disconnect(); transport.close()
                probe.hostKey = repo.accepted; probe.serverVersion = log.remoteVersion(); probe.negotiated = log.negotiated()
                return null
            }
            transport.setReadTimeoutMs(0)
            val method = log.succeededMethod ?: preferred.first()
            log.stepOk(RouteStep.AUTH, method)
            val info = repo.accepted ?: run {
                js.disconnect(); transport.close()
                throw SshError.Protocol(RouteStep.HOST_KEY, "no host key checked")
            }
            session = SshSession(spec, jsch, js, transport, tracked, log, info, (System.nanoTime() - t0) / 1_000_000, method)
            log.established = true
            if (!js.isConnected) session.onEnded()
            session.startKeepalive()
            return session
        }

        /** Zeroes + drops every identity JSch loaded (JSch's Identity.clear()). Never throws. */
        private fun clearIdentities(jsch: JSch) {
            try {
                jsch.removeAllIdentity()
            } catch (_: Exception) {
            }
        }

        private fun addKey(jsch: JSch, m: AuthMethod.PublicKey) {
            val prv = m.privateKey.copyOf()
            val pass = m.passphrase?.copyOf()
            try {
                jsch.addIdentity(m.label, prv, null, pass)
            } catch (e: JSchException) {
                val wrong = (e.message ?: "").contains("passphrase", ignoreCase = true)
                throw SshError.KeyUnusable(m.label, wrongPassphrase = wrong, cause = if (wrong) null else e)
            } finally {
                prv.fill(0)
                pass?.fill(0)
            }
            val encrypted = jsch.identityRepository.identities.any { it.isEncrypted }
            if (encrypted) {
                jsch.removeAllIdentity()
                throw SshError.KeyUnusable(m.label, wrongPassphrase = false, needsPassphrase = true)
            }
        }

        /** internal (not private) for net_unit's KbdAbortTests only. */
        internal fun mapConnectFailure(
            e: Exception,
            spec: ConnectSpec,
            log: SessionLog,
            repo: VerifyingHostKeys,
            ui: Prompts,
            tracked: TrackedInput,
            cancel: CancelSignal?,
        ): ConnectError {
            val step = log.currentStep
            if (cancel?.isCancelled == true) return SshError.Cancelled(step)
            // RC11-R02: Prompts threw KbdAbort (JSch rethrows a RuntimeException as-is, after its DISCONNECT) — before every
            // message check, since the exception text is ours, not JSch's "Auth cancel/fail for methods …".
            val abort = e.kbdAbort()
            if (ui.userCancelled || (abort != null && !abort.noPrompter)) return SshError.Cancelled(RouteStep.AUTH)
            if (abort != null) return SshError.AuthFailed(spec.user, log.triedMethods(), emptyList())
            repo.failure?.let { return it }
            if (e is JSchChangedHostKeyException || e is JSchUnknownHostKeyException) {
                return SshError.Protocol(RouteStep.HOST_KEY, e.message ?: "host key", e)
            }
            val msg = e.message ?: ""
            if (msg.startsWith("Auth fail") || msg.startsWith("Auth cancel")) {
                if (ui.userCancelled) return SshError.Cancelled(RouteStep.AUTH)
                // 1.0 fix46b (O43c-1): JSch 2.28.8's Session.connect catches a non-JSch exception thrown inside a userauth
                // step (a reset / EOF / closed WebSocket / broken pipe while signing in), logs it at WARN ("an exception during
                // authentication", [SessionLog.authException]) and then throws this same plain "Auth fail for methods '…'"
                // with NO cause. That is a dropped connection, not a refusal: [authTransportLoss] says so first. AUTH_FAILED
                // stays for a real refusal only — every offered method answered with a failure while the connection is open.
                authTransportLoss(spec, log, tracked)?.let { return it }
                val allows = Regex("'([^']*)'").find(msg)?.groupValues?.get(1)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                return SshError.AuthFailed(spec.user, log.triedMethods(), allows)
            }
            if (msg.startsWith("Algorithm negotiation fail")) {
                val name = Regex("algorithmName=\"([^\"]*)\"").find(msg)?.groupValues?.get(1) ?: ""
                val kind = when {
                    name.startsWith("kex") -> "key exchange method"
                    name.startsWith("server_host_key") -> "host key type"
                    name.startsWith("cipher") -> "cipher"
                    name.startsWith("mac") -> "MAC"
                    else -> "algorithm"
                }
                return SshError.NoCommonAlgorithm(kind, msg.take(600))
            }
            if (msg.contains("invalid server's version string")) return SshError.NotSsh(tracked.firstLine())
            log.serverDisconnectReason()?.let { return SshError.ServerClosed(step, it) }
            e.findConnectError()?.let { return it }
            var c: Throwable? = e
            var depth = 0
            while (c != null && depth++ < 8) {
                if (c is SocketTimeoutException) return NetError.TimedOut(step, spec.timeouts.handshakeMs.toLong(), c)
                c = c.cause
            }
            if (tracked.eof || msg.contains("connection is closed by foreign host") || msg.contains("End of IO Stream Read")) {
                // Before the banner a non-SSH peer that hangs up looks the same; say what we saw.
                if (step == RouteStep.SSH_BANNER && tracked.bytesRead in 1..4096 && !tracked.firstLine().startsWith("SSH-"))
                    return SshError.NotSsh(tracked.firstLine())
                return SshError.ServerClosed(step, null)
            }
            tracked.readError?.let { return NetError.ConnectionLost(step, it) }
            // 1.0 fix46b (F43b-3): a reset / EOF / broken pipe in the handshake that TrackedInput didn't see (a write-side
            // error, or JSch's "Session.connect: sun.net.ConnectionResetException: Connection reset") is a DROP — retryable,
            // so auto-reconnect keeps its backoff — never 「Unexpected reply」. Genuine protocol answers returned above.
            HandshakeDrops.dropIn(e)?.let {
                // as for EOF above: a non-SSH peer that resets the connection before any banner is "not SSH", not a drop
                if (step == RouteStep.SSH_BANNER && tracked.bytesRead in 1..4096 && !tracked.firstLine().startsWith("SSH-"))
                    return SshError.NotSsh(tracked.firstLine())
                return NetError.ConnectionLost(step, it)
            }
            if (msg.contains("timeout", ignoreCase = true)) return NetError.TimedOut(step, spec.timeouts.handshakeMs.toLong(), e)
            return SshError.Protocol(step, msg.ifBlank { e.javaClass.simpleName }.take(300), e)
        }

        /**
         * 1.0 fix46b (O43c-1): the transport died during user auth — JSch's logged userauth exception ([SessionLog.authException]:
         * a ConnectError it carries, a timeout, or a [HandshakeDrops] drop), a read error or EOF on the stream ([TrackedInput]:
         * plain TCP and the Cloudflare WebSocket route alike) — or null for a real refusal. internal for net_unit ResetTests.
         */
        internal fun authTransportLoss(spec: ConnectSpec, log: SessionLog, tracked: TrackedInput): ConnectError? {
            val ae = log.authException()
            if (ae != null) {
                ae.findConnectError()?.let { return it }
                var c: Throwable? = ae
                var depth = 0
                while (c != null && depth++ < 8) {
                    if (c is SocketTimeoutException) return NetError.TimedOut(RouteStep.AUTH, spec.timeouts.handshakeMs.toLong(), c)
                    c = c.cause
                }
                HandshakeDrops.dropIn(ae)?.let { return NetError.ConnectionLost(RouteStep.AUTH, it) }
            }
            tracked.readError?.let { return NetError.ConnectionLost(RouteStep.AUTH, it) }
            if (tracked.eof) return SshError.ServerClosed(RouteStep.AUTH, null)
            return null
        }
    }
}

/**
 * 1.0 fix46b (F43b-3 / O43c-1): is a failure inside the SSH handshake (banner, key exchange, user auth) a DROPPED transport —
 * a reset, EOF, broken pipe or closed WebSocket — rather than something the server answered? Pure (no android.*), tested
 * in net_unit ResetTests. A drop maps to NetError.ConnectionLost ("lost" → CONNECTION_DROPPED, retryable). Timeouts
 * (NetError.TimedOut), TCP-connect failures (refused / no route) and TLS handshake failures are not drops here.
 */
internal object HandshakeDrops {
    /** Lower-case message parts of a drop (JSch keeps only the text of some causes, e.g. "Session.connect: …"). */
    val TOKENS = listOf(
        "connection reset", "connectionresetexception", "broken pipe", "connection abort", "end of io stream read",
        "socket closed", "socket is closed", "websocket is closing", "connection closed in",
    )

    /**
     * The deepest drop in [t]'s cause chain (≤ 8 deep) — the real socket error rather than a wrapper quoting its text (JSch's
     * "Session.connect: java.net.SocketException: Connection reset") — or null.
     */
    fun dropIn(t: Throwable?): Throwable? {
        var c = t
        var depth = 0
        var found: Throwable? = null
        while (c != null && depth++ < 8) {
            if (isDrop(c)) found = c
            c = c.cause
        }
        return found
    }

    /** [c] itself (not its causes) is a drop. */
    fun isDrop(c: Throwable): Boolean {
        if (c is SocketTimeoutException) return false
        if (c is java.net.ConnectException || c is java.net.NoRouteToHostException || c is java.net.PortUnreachableException) return false
        if (c is javax.net.ssl.SSLHandshakeException) return false
        if (c.javaClass.name == "sun.net.ConnectionResetException") return true
        if (c is java.io.EOFException || c is java.net.SocketException) return true
        val m = (c.message ?: "").lowercase()
        return TOKENS.any { m.contains(it) }
    }
}

// --- JSch adapters ---------------------------------------------------------------------------------------------------

/** Records inbound activity (keepalive), the first bytes (diagnosing non-SSH peers), EOF and read errors. */
internal class TrackedInput(private val inner: InputStream) : InputStream() {
    @Volatile
    var lastInboundNanos = System.nanoTime()

    @Volatile
    var eof = false

    @Volatile
    var readError: IOException? = null

    @Volatile
    var bytesRead = 0L

    /** Longest gap between two inbound reads (gap-9 diagnostics); the open → first read gap counts too. */
    @Volatile
    var maxInboundGapMs = 0L
    private val head = java.io.ByteArrayOutputStream()

    override fun read(): Int {
        val b = ByteArray(1)
        val n = read(b, 0, 1)
        return if (n <= 0) -1 else b[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = try {
            inner.read(b, off, len)
        } catch (e: InterruptedIOException) {
            throw e // timeouts are not errors (stream stays usable)
        } catch (e: IOException) {
            if (readError == null) readError = e
            throw e
        }
        if (n > 0) {
            val now = System.nanoTime()
            val gap = (now - lastInboundNanos) / 1_000_000
            if (gap > maxInboundGapMs) maxInboundGapMs = gap
            lastInboundNanos = now
            if (bytesRead < 512) synchronized(head) { head.write(b, off, minOf(n, (512 - bytesRead).toInt())) }
            bytesRead += n
        } else if (n < 0) {
            eof = true
        }
        return n
    }

    override fun available(): Int = inner.available()

    fun firstLine(): String = synchronized(head) {
        String(head.toByteArray(), Charsets.ISO_8859_1).lineSequence().firstOrNull()?.take(120)?.filter { it >= ' ' && it.code < 127 } ?: ""
    }
}

/** JSch's stream hook: the transport is already connected; getSocket() = null (JSch then skips socket options). */
internal class TransportProxy(
    private val transport: StreamTransport,
    private val input: InputStream,
    private val onClose: () -> Unit,
) : com.jcraft.jsch.Proxy {
    private val closed = AtomicBoolean(false)
    override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {}
    override fun getInputStream(): InputStream = input
    override fun getOutputStream(): OutputStream = transport.output
    override fun getSocket(): Socket? = null
    /** JSch calls this from its own (already interrupted) reader thread and swallows exceptions: onClose must always run. */
    override fun close() {
        try {
            transport.close()
        } catch (_: Throwable) {
        } finally {
            if (closed.compareAndSet(false, true)) onClose()
        }
    }
}

/** Asks the HostKeyVerifier from inside JSch's host-key check (StrictHostKeyChecking=yes: anything but OK aborts). */
internal class VerifyingHostKeys(private val spec: ConnectSpec, private val log: SessionLog, private val probe: Boolean = false) : HostKeyRepository {
    @Volatile
    var accepted: HostKeyInfo? = null

    /** Probe mode (RouteTest): the key was recorded and the handshake is aborted here, before any auth. */
    @Volatile
    var probed = false

    @Volatile
    var failure: SshError? = null

    override fun check(host: String?, key: ByteArray): Int {
        log.stepOkIfPending(RouteStep.SSH_BANNER)
        val info = HostKeyInfo(spec.host, spec.port, SshFingerprint.keyType(key), SshFingerprint.sha256(key), key.copyOf())
        if (probe) {
            accepted = info
            probed = true
            log.stepOk(RouteStep.HOST_KEY, info.fingerprint)
            return HostKeyRepository.NOT_INCLUDED // StrictHostKeyChecking=yes → JSch aborts before userauth
        }
        val decision = try {
            spec.hostKeyVerifier.verify(info)
        } catch (e: Exception) {
            HostKeyDecision.REJECT
        }
        return when (decision) {
            HostKeyDecision.ACCEPT, HostKeyDecision.ACCEPT_ONCE -> {
                accepted = info
                log.stepOk(RouteStep.HOST_KEY, info.fingerprint)
                log.stepStart(RouteStep.AUTH)
                HostKeyRepository.OK
            }
            HostKeyDecision.REJECT -> {
                failure = SshError.HostKeyRejected(info); HostKeyRepository.NOT_INCLUDED
            }
            HostKeyDecision.MISMATCH -> {
                failure = SshError.HostKeyMismatch(info); HostKeyRepository.CHANGED
            }
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "consolu"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/**
 * RC11-R02 (lane fix13-auth): thrown from [Prompts.promptKeyboardInteractive] when there is no answer to send. JSch 2.28.8
 * answers a `null` from the UI with an SSH_MSG_USERAUTH_INFO_RESPONSE of EMPTY strings (UserAuthKeyboardInteractive.start,
 * "working around the bug in OpenSSH"), which the server checks like a typed password: every cancelled sheet cost the user
 * one failed login (PAM / fail2ban count it). A RuntimeException is the only way out that sends nothing: JSch's
 * Session.connect rethrows it as-is (no next method), after one SSH_MSG_DISCONNECT whose text is [toString] (so the
 * server's log shows this neutral line, not a class name) and after zeroing its password copy.
 * [noPrompter] = the spec had no KbdPrompter (a non-interactive caller) — an auth failure, not the user's cancel.
 */
internal class KbdAbort(val noPrompter: Boolean) :
    RuntimeException(if (noPrompter) "Auth fail (keyboard-interactive: no answer)" else "Auth cancel (keyboard-interactive)") {
    override fun toString(): String = message ?: "Auth cancel"
}

/** The [KbdAbort] in [this] exception's cause chain (JSch rethrows ours as-is; the chain walk is belt and braces). */
internal fun Throwable.kbdAbort(): KbdAbort? {
    var c: Throwable? = this
    var depth = 0
    while (c != null && depth++ < 8) {
        if (c is KbdAbort) return c
        c = c.cause
    }
    return null
}

/** UserInfo for JSch: no interactive password/passphrase prompts (we pass them up front); kbd-interactive → KbdPrompter. */
internal class Prompts(private val hasPassword: Boolean, private val prompter: KbdPrompter?) : UserInfo, UIKeyboardInteractive {
    @Volatile
    var userCancelled = false

    override fun getPassphrase(): String? = null
    override fun getPassword(): String? = null
    override fun promptPassword(message: String?): Boolean = false
    override fun promptPassphrase(message: String?): Boolean = false
    override fun promptYesNo(message: String?): Boolean = false
    override fun showMessage(message: String?) {}

    /**
     * Never returns null (RC11-R02): with no answer we throw [KbdAbort] so no empty INFO_RESPONSE reaches the server.
     *  - prompter's null (the user cancelled the sheet, NetSshConnector's MAX_PASSWORD_TRIES reached, a prompt abandoned
     *    because the connection died) or a prompter exception → [userCancelled] + KbdAbort(noPrompter = false) → Cancelled.
     *  - no prompter (a caller that passed only AuthMethod.Password: JSch already answered the one "Password:" round itself,
     *    so this is a re-ask after a wrong password, or a prompt JSch couldn't answer) → KbdAbort(noPrompter = true) →
     *    AuthFailed. Trade-off: JSch's next method (password) is not tried after it; NetSshConnector always passes a
     *    prompter, so the app never takes this branch.
     *  - zero prompts (an info-only round) with no prompter → an empty answer, as before (nothing secret to withhold).
     */
    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?,
    ): Array<String>? {
        val p = prompter ?: if (prompt.isNullOrEmpty()) return emptyArray() else throw KbdAbort(noPrompter = true)
        val prompts = (prompt ?: emptyArray()).mapIndexed { i, s -> KbdPrompt(s, echo?.getOrNull(i) ?: false) }
        val answers = try {
            p.prompt(name ?: "", instruction ?: "", prompts)
        } catch (_: Exception) {
            null
        }
        if (answers == null) {
            userCancelled = true
            throw KbdAbort(noPrompter = false)
        }
        return answers.toTypedArray()
    }
}

/** JSch logger: captures banner / algorithms / auth progress / disconnect reasons and drives RouteListener steps. */
internal class SessionLog(private val listener: com.lulabs.consolu.core.net.RouteListener?) : com.jcraft.jsch.Logger {
    private val buf = ArrayDeque<String>()

    @Volatile
    var established = false

    @Volatile
    var currentStep: RouteStep = RouteStep.SSH_BANNER
        private set
    private var stepT0 = System.nanoTime()
    private val pendingOk = HashSet<RouteStep>()

    @Volatile
    var succeededMethod: String? = null
        private set
    private val tried = LinkedHashSet<String>()
    private var kex = ""
    private var hostKeyAlg = ""
    private var c2s = ""
    private var s2c = ""
    private var macC2s: String? = null
    private var macS2c: String? = null
    private var disconnectReason: String? = null
    private var loopExit: String? = null
    private var remoteVersion: String? = null
    private var authError: Throwable? = null

    override fun isEnabled(level: Int): Boolean = level >= com.jcraft.jsch.Logger.INFO
    override fun log(level: Int, message: String?) = log(level, message, null)

    @Synchronized
    override fun log(level: Int, message: String?, cause: Throwable?) {
        val m = message ?: return
        if (buf.size >= 300) buf.removeFirst()
        buf.addLast(m.take(400))
        when {
            m.startsWith("Remote version string: ") -> {
                remoteVersion = m.removePrefix("Remote version string: ").trim()
                stepOk(RouteStep.SSH_BANNER, remoteVersion!!)
                stepStart(RouteStep.HOST_KEY)
            }
            m.startsWith("kex: algorithm: ") -> kex = m.removePrefix("kex: algorithm: ").trim()
            m.startsWith("kex: host key algorithm: ") -> hostKeyAlg = m.removePrefix("kex: host key algorithm: ").trim()
            m.startsWith("kex: server->client cipher: ") -> {
                val (c, mac) = cipherMac(m.removePrefix("kex: server->client cipher: ")); s2c = c; macS2c = mac
            }
            m.startsWith("kex: client->server cipher: ") -> {
                val (c, mac) = cipherMac(m.removePrefix("kex: client->server cipher: ")); c2s = c; macC2s = mac
            }
            m.startsWith("Next authentication method: ") -> tried.add(m.removePrefix("Next authentication method: ").trim())
            m.startsWith("Authentication succeeded (") -> succeededMethod = m.removePrefix("Authentication succeeded (").substringBefore(')')
            // 1.0 fix46b (O43c-1): JSch's WARN for an exception inside a userauth step (it then throws a plain "Auth fail");
            // JSch passes the Throwable itself; a 2-argument log keeps the text as an IOException.
            m.startsWith("an exception during authentication") -> if (authError == null) authError = cause ?: IOException(m.substringAfter('\n').trim())
            m.startsWith("Caught an exception, leaving main loop due to ") -> {
                val r = m.removePrefix("Caught an exception, leaving main loop due to ")
                loopExit = r
                parseDisconnect(r)
            }
        }
        cause?.message?.let { parseDisconnect(it) }
    }

    private fun parseDisconnect(s: String) {
        val i = s.indexOf("SSH_MSG_DISCONNECT: ")
        if (i >= 0 && disconnectReason == null) {
            // "SSH_MSG_DISCONNECT: <code> <description> <language>"
            val rest = s.substring(i + "SSH_MSG_DISCONNECT: ".length).trim()
            disconnectReason = rest.substringAfter(' ', rest).trim().ifEmpty { rest }
        }
    }

    private fun cipherMac(s: String): Pair<String, String?> {
        val cipher = s.substringBefore(" MAC: ").trim()
        val mac = s.substringAfter(" MAC: ", "").substringBefore(" compression:").trim()
        val aead = cipher.contains("gcm") || cipher.contains("poly1305")
        return cipher to (if (aead || mac.isEmpty() || mac == "null") null else mac)
    }

    @Synchronized
    fun lines(): List<String> = buf.toList()

    @Synchronized
    fun triedMethods(): List<String> = tried.toList()

    @Synchronized
    fun serverDisconnectReason(): String? = disconnectReason

    @Synchronized
    fun loopExitMessage(): String? = loopExit

    /** 1.0 fix46b (O43c-1): the exception JSch caught inside a userauth step (then reported as "Auth fail"), or null. */
    @Synchronized
    fun authException(): Throwable? = authError

    @Synchronized
    fun negotiated() = Negotiated(kex, hostKeyAlg, c2s, s2c, macC2s, macS2c)

    @Synchronized
    fun remoteVersion(): String? = remoteVersion

    @Synchronized
    fun stepStart(step: RouteStep) {
        currentStep = step
        stepT0 = System.nanoTime()
        pendingOk.add(step)
        listener?.onStep(step, StepResult.Started)
    }

    @Synchronized
    fun stepOk(step: RouteStep, detail: String) {
        if (!pendingOk.remove(step)) return
        listener?.onStep(step, StepResult.Ok(detail, (System.nanoTime() - stepT0) / 1_000_000))
    }

    @Synchronized
    fun stepOkIfPending(step: RouteStep) {
        if (step in pendingOk) {
            stepOk(step, remoteVersion ?: "")
            if (step == RouteStep.SSH_BANNER) stepStart(RouteStep.HOST_KEY)
        }
    }

    @Synchronized
    fun stepFail(e: ConnectError) {
        val step = e.step ?: currentStep
        pendingOk.remove(step)
        if (e.step != null && e.step !in setOf(RouteStep.SSH_BANNER, RouteStep.HOST_KEY, RouteStep.AUTH)) return // transport steps reported by core.net
        listener?.onStep(step, StepResult.Failed(e, (System.nanoTime() - stepT0) / 1_000_000))
    }
}

/** Collects command output up to [cap] bytes (drops the rest, keeps draining so the remote side never blocks). */
internal class CappedSink(private val cap: Int) : OutputStream() {
    private val out = java.io.ByteArrayOutputStream()
    private val lock = Object()

    @Volatile
    var truncated = false

    @Volatile
    private var closed = false

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        synchronized(lock) {
            val room = cap - out.size()
            if (room >= len) out.write(b, off, len) else {
                if (room > 0) out.write(b, off, room)
                truncated = true
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    fun awaitClosed(ms: Long) {
        synchronized(lock) {
            if (!closed && ms > 0) lock.wait(ms)
        }
    }

    fun bytes(): ByteArray = synchronized(lock) { out.toByteArray() }
}

internal object SshThreads {
    private val pool: ExecutorService = Executors.newCachedThreadPool(object : ThreadFactory {
        private val n = AtomicInteger()
        override fun newThread(r: Runnable) = Thread(r, "consolu-ssh-${n.incrementAndGet()}").also { it.isDaemon = true }
    })

    fun run(task: () -> Unit) {
        pool.execute(task)
    }
}
