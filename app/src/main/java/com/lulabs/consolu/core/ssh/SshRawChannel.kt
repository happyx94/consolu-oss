package com.lulabs.consolu.core.ssh

import com.jcraft.jsch.Channel
import com.jcraft.jsch.JSchException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/*
 * Consolu core/ssh — the RawChannel implementation (lane conn-fix, 0.2). Contract: RawChannel.kt (coordinator C02).
 *
 * Threads: JSch's session reader thread writes stdout into [RawChannelImpl.outPipe] and stderr into [RawChannelImpl.errPipe];
 * the consumer (core/sftp's reader) drains [RawChannel.input]. A consumer that stops reading stalls only after
 * [RawChannelTuning.pipeMaxBytes] unread bytes — then JSch's reader blocks, which pauses EVERY channel of the connection
 * (terminal too) until it reads again. stderr never blocks: beyond [RawChannelTuning.stderrMaxBytes] unread it is dropped.
 */

/**
 * Per-channel knobs; SshSession.rawTuning is the process-wide default. The defaults ARE lane sftp-spike's FINAL
 * RECOMMENDATION point 2: window 2 MiB + packet 32 KiB for every channel — neither binds
 * once core/sftp limits bytes in flight (Access download at window 1 / 2 / 4 / 16 MiB = 45.8 / 46.1 / 46.0 / 45.9 Mbit/s,
 * packet 64 KiB = 46.0; Direct 2 / 4 / 16 MiB = 344.7 / 323.8 / 318.4). JSch adjusts the window as data ARRIVES, not as
 * it is read, so [pipeMaxBytes] is the real backstop: keep it ≥ 4 × the SFTP client's largest in-flight budget
 * (2 MiB with no shell open) so JSch's session thread never blocks on a slow consumer.
 */
data class RawChannelTuning(
    /** Local SSH window (bytes the server may send before we adjust). JSch's ChannelSftp uses 2 MiB; JSch's default is 1 MiB. */
    val windowMaxBytes: Int = 2 * 1024 * 1024,
    /** Largest SSH packet we accept. JSch's ChannelSftp uses 32 KiB (its limit is 258,048). */
    val packetMaxBytes: Int = 32 * 1024,
    /** Unread stdout bytes buffered before JSch's reader thread blocks (see the file comment). */
    val pipeMaxBytes: Int = 8 * 1024 * 1024,
    /** Unread stderr bytes kept; more is dropped (stderr must never stall the connection). */
    val stderrMaxBytes: Int = 256 * 1024,
)

/**
 * RC9-E16 (lane fix10b-core): the error for a failed channel open. JSch turns SSH_MSG_CHANNEL_OPEN_FAILURE into a bare
 * JSchException("channel is not opened.") but first stores the reason code as the channel's exit status (javap of
 * jsch-2.28.8 Session.run: setExitStatus(reason), close, eof_remote, setRecipient(0)). Any RFC 4254 reason (1..4) on a
 * session channel = the server would not open one more channel on this connection: OpenSSH 10.3 at MaxSessions sends
 * reason 2 CONNECT_FAILED, "open failed" (serverloop.c server_input_channel_open; measured on the bed, sftp_it
 * 20261112T123014Z-fix10b-core-e15-fixed-b951), other servers 1 / 4. An open that succeeded and then had a request
 * refused (no sftp subsystem, exec refused) keeps exit status -1 → [SshError.ChannelFailed] ("no SFTP" in Files).
 */
/** 0.5: SSH signal names Consolu may send ([RawChannel.signal]): RFC 4254 §6.10 names without "SIG", e.g. TERM, HUP, INT. */
private val SIGNAL_NAME = Regex("[A-Z]{2,8}")

internal fun channelOpenError(ch: Channel, what: String, e: Exception): SshError {
    val reason = ch.exitStatus
    return if (reason in 1..4) SshError.ChannelRefused(what, reason, e) else SshError.ChannelFailed(what, e)
}

internal class RawChannelImpl(
    private val session: SshSession,
    private val ch: Channel,
    private val request: RawChannelRequest,
    tuning: RawChannelTuning,
) : RawChannel {
    private val outPipe = BytePipe(initial = 64 * 1024, max = tuning.pipeMaxBytes.coerceAtLeast(64 * 1024)) { onRemoteEof() }
    private val errPipe = BytePipe(initial = 4 * 1024, max = tuning.stderrMaxBytes.coerceAtLeast(4 * 1024), dropWhenFull = true) {}
    private val userClosed = AtomicBoolean(false)
    private val endFired = AtomicBoolean(false)
    private val onClosed = AtomicReference<((RawChannelEnd) -> Unit)?>(null)

    @Volatile
    private var end: RawChannelEnd? = null
    private lateinit var remoteOut: OutputStream

    /** What the channel is for, in ChannelFailed messages. */
    private val what: String = when (request) {
        is RawChannelRequest.Subsystem -> "${request.name} channel"
        is RawChannelRequest.Exec -> "command channel"
        is RawChannelRequest.DirectTcpip -> "forwarded connection" // 0.4 net04 (no destination name: messages reach logs)
    }

    /** 0.4 (net04): half-close sent ([sendEof]). */
    private val eofSent = AtomicBoolean(false)

    fun connect(timeoutMs: Int) {
        ch.setOutputStream(outPipe.sink, false)
        // A subsystem / direct-tcpip channel has no stderr in the contract: extended data (if a server sends any) is drained and dropped.
        if (request is RawChannelRequest.Exec) ch.setExtOutputStream(errPipe.sink, false)
        else {
            errPipe.closeSink()
            ch.setExtOutputStream(DiscardSink, true)
        }
        try {
            ch.connect(timeoutMs.coerceAtLeast(1))
            remoteOut = ch.outputStream
        } catch (e: JSchException) {
            ch.disconnect()
            throw session.disconnect?.error ?: if (!session.isConnected) SshError.NotConnected() else channelOpenError(ch, what, e)
        } catch (e: IOException) {
            ch.disconnect()
            throw SshError.ChannelFailed(what, e)
        }
        // 0.4 (net04): JSch's ChannelDirectTCPIP.connect swallows a non-JSch exception of its channel open (javap of
        // jsch-2.28.8: catch Exception → io.close, io = null, Channel.del — no close()) and returns unopened. Only that
        // case: never opened = not connected AND not closed. A channel the server already finished (javap: Channel.close
        // sets close + eof_remote) is a normal fast end — e.g. a short exec on loopback is open, done and CLOSED before
        // connect returns; its exit status (3 in net_integration's raw.exec test, run 51b9) is no open-failure reason.
        if (request is RawChannelRequest.DirectTcpip && !ch.isConnected && !ch.isClosed) {
            ch.disconnect()
            throw session.disconnect?.error ?: if (!session.isConnected) SshError.NotConnected()
                else SshError.ChannelFailed(what, JSchException("channel is not opened."))
        }
    }

    /**
     * 0.4 (net04): a jump hop's handshake reads (ChannelTransport.setReadTimeoutMs): [input] reads time out after [ms]
     * (java.net.SocketTimeoutException, nothing lost); 0 = wait forever.
     */
    internal fun setReadTimeoutMs(ms: Int) {
        outPipe.readTimeoutMs = ms.coerceAtLeast(0)
    }

    /** 0.4 (net04): SSH_MSG_CHANNEL_EOF — closing JSch's channel output stream sends it (javap: Channel$1.close → eof()). */
    override fun sendEof() {
        if (!isOpen || !eofSent.compareAndSet(false, true)) return
        try {
            remoteOut.close()
        } catch (_: IOException) {
        }
    }

    /** 0.5: see [RawChannel.signal]. JSch's Channel.sendSignal sends the request with want-reply false. */
    override fun signal(name: String) {
        if (!isOpen || !SIGNAL_NAME.matches(name)) return
        try {
            ch.sendSignal(name)
        } catch (_: Exception) {
        }
    }

    override val input: InputStream get() = outPipe.source
    override val stderr: InputStream get() = errPipe.source

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!isOpen) throw IOException("channel closed")
            // Each write goes out at once (one SSH packet per ≤ packet-size chunk): wrap in a BufferedOutputStream and
            // flush per request batch to coalesce small writes. Blocks while the server's window is full.
            remoteOut.write(b, off, len)
            remoteOut.flush()
        }

        override fun flush() {
            if (isOpen) remoteOut.flush()
        }

        override fun close() = this@RawChannelImpl.close()
    }

    override val exitStatus: Int? get() = ch.exitStatus.takeIf { it >= 0 }
    private val exitSignal: String? get() = ch.exitSignal?.takeIf { it.isNotEmpty() }
    override val isOpen: Boolean get() = end == null && !ch.isClosed && session.isConnected

    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) {
        onClosed.set(listener)
        val e = end
        if (e != null && listener != null && onClosed.compareAndSet(listener, null)) SshThreads.run { listener(e) }
    }

    /**
     * Safe on any thread, including Android's main thread (FilesHub closes its SftpClient / SftpRoot there).
     * RC9-E15 / RC9-E11 (lane fix10b-core, the BUG-03 pattern): JSch's Channel.disconnect() writes SSH_MSG_CHANNEL_CLOSE
     * on the CALLING thread; on main that write throws NetworkOnMainThreadException and JSch's Channel.close() swallows it
     * (catch Exception, never retried), so the server kept every closed channel — its sftp child and one of OpenSSH's
     * MaxSessions (default 10) slots — until the 11th open failed. The JSch write now always runs on an SSH worker
     * thread ([closeOffCaller]); the local side (pipes, end, onClosed) still closes right here, before close() returns.
     */
    override fun close() {
        if (!userClosed.compareAndSet(false, true)) return
        closeOffCaller(ch)
        outPipe.closeSink()
        errPipe.closeSink()
        finish(RawChannelEnd(exitStatus, exitSignal, connectionLost = false))
    }

    /** JSch closed our stdout sink (remote EOF or channel teardown), on JSch's thread: classify elsewhere. */
    private fun onRemoteEof() {
        SshThreads.run {
            // exit-status comes after EOF, before CLOSE: wait (briefly) for the close so it is known.
            val deadline = System.currentTimeMillis() + 1500
            while (!ch.isClosed && session.isConnected && !userClosed.get() && System.currentTimeMillis() < deadline) Thread.sleep(10)
            // Half-close: the server's stdout is done (e.g. `cat > file` still reading our stdin) but the channel lives on.
            // input already returns -1; the channel ends when the server closes it, close() is called, or the connection ends.
            while (!ch.isClosed && session.isConnected && !userClosed.get()) Thread.sleep(100)
            if (userClosed.get()) return@run finish(RawChannelEnd(exitStatus, exitSignal, connectionLost = false))
            if (ch.isClosed && session.isConnected) {
                // Closed while the connection still looks up: JSch closes the channels first when the whole connection is
                // going away, so give that a moment to show before calling it a normal end.
                val d2 = System.currentTimeMillis() + 300
                while (session.disconnect == null && session.isConnected && System.currentTimeMillis() < d2) Thread.sleep(10)
            }
            if (session.disconnect != null || !session.isConnected) sessionEnded()
            else {
                errPipe.closeSink()
                finish(RawChannelEnd(exitStatus, exitSignal, connectionLost = false))
            }
        }
    }

    /** The whole SSH connection ended (SshSession.onEnded) or this channel ended because of it. */
    fun sessionEnded() {
        outPipe.closeSink()
        errPipe.closeSink()
        if (userClosed.get()) return finish(RawChannelEnd(exitStatus, exitSignal, connectionLost = false))
        finish(RawChannelEnd(exitStatus, exitSignal, connectionLost = true))
    }

    private fun finish(e: RawChannelEnd) {
        if (!endFired.compareAndSet(false, true)) return
        end = e
        session.raws.remove(this)
        val l = onClosed.getAndSet(null) ?: return
        SshThreads.run { l(e) }
    }

    override fun toString() = "RawChannel($request, open=$isOpen)"

    companion object {
        /**
         * RC9-E15: JSch's Channel.disconnect() (= SSH_MSG_CHANNEL_CLOSE on the socket) on an SSH worker thread, never on
         * the caller's (which may be Android's main thread). Shared by [ShellChannelImpl.close]. Fire-and-forget: the
         * channel is already closed locally; a connection that is going away anyway just makes the write fail quietly.
         */
        internal fun closeOffCaller(ch: Channel) {
            val task = {
                try {
                    ch.disconnect()
                } catch (_: Exception) {
                }
            }
            try {
                SshThreads.run(task)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                task() // the pool never shuts down; kept so a close can't be lost
            }
        }
    }

    private object DiscardSink : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }
}
