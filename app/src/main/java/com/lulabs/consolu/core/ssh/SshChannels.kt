package com.lulabs.consolu.core.ssh

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSchException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** PTY shell / PTY exec channel. JSch's reader thread writes into [pipe]; the terminal's reader thread drains it. */
internal class ShellChannelImpl(private val session: SshSession, private val ch: Channel) : ShellChannel {
    private val pipe = BytePipe(initial = 64 * 1024, max = 8 * 1024 * 1024) { onRemoteEof() }
    private val userClosed = AtomicBoolean(false)
    private val endFired = AtomicBoolean(false)
    private val onClosed = AtomicReference<((ShellEnd) -> Unit)?>(null)

    /**
     * Orders window-change against typed bytes: a size asked for (resize()) before a write is on the wire before that
     * write's bytes, so `stty size` / a TUI started right after a keyboard show/hide sees the new size. Held by the
     * session's writer thread (output.write) and the SSH worker (drainResize); never by the main thread.
     */
    private val ioLock = Any()

    @Volatile
    private var end: ShellEnd? = null
    private lateinit var remoteOut: OutputStream

    fun connect(timeoutMs: Int) {
        ch.setOutputStream(pipe.sink, false)
        ch.setExtOutputStream(pipe.sink, true)
        try {
            ch.connect(timeoutMs)
            remoteOut = ch.outputStream
            wantReplyOff = NoReplyRequests.apply(ch)
        } catch (e: JSchException) {
            ch.disconnect()
            throw session.disconnect?.error ?: channelOpenError(ch, "terminal", e)
        } catch (e: IOException) {
            ch.disconnect()
            throw SshError.ChannelFailed("terminal", e)
        }
    }

    override val input: InputStream get() = pipe.source

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!isOpen) throw IOException("terminal closed")
            synchronized(ioLock) {
                // A pending resize goes first (this is the session's writer thread, never the main thread).
                wantSize.getAndSet(null)?.let { applyPtySize(it) }
                remoteOut.write(b, off, len)
                remoteOut.flush()
            }
        }

        override fun flush() {}
        override fun close() = this@ShellChannelImpl.close()
    }

    /**
     * Latest size asked for, not yet written; null = nothing pending. [resizeQueued] = a drain task is scheduled/running.
     * BUG-03 (lane polish): the terminal view calls resize() on Android's MAIN thread, where a socket write throws
     * NetworkOnMainThreadException — and JSch's setPtySize swallows every exception, so the window-change silently never
     * left the phone (the PTY stayed at the 80x24 pty-req). The write now always happens on an SSH worker thread; bursts
     * (keyboard show/hide animation, rotation) coalesce to the newest size.
     */
    private val wantSize = AtomicReference<IntArray?>(null)
    private val resizeQueued = AtomicBoolean(false)

    /** Last size handed to JSch (cols, rows, wPx, hPx); for tests and diagnostics. */
    @Volatile
    var appliedSize: IntArray? = null
        private set

    override fun resize(cols: Int, rows: Int, widthPx: Int, heightPx: Int) {
        if (!isOpen) return
        wantSize.set(intArrayOf(cols.coerceAtLeast(1), rows.coerceAtLeast(1), widthPx.coerceAtLeast(0), heightPx.coerceAtLeast(0)))
        if (resizeQueued.compareAndSet(false, true)) {
            try {
                SshThreads.run { drainResize() }
            } catch (_: Exception) {
                resizeQueued.set(false)
            }
        }
    }

    private fun drainResize() {
        while (true) {
            try {
                synchronized(ioLock) {
                    val s = wantSize.getAndSet(null)
                    if (s != null && isOpen) applyPtySize(s)
                }
            } finally {
                resizeQueued.set(false) // NIT-D5: whatever happens above, later resizes are never locked out
            }
            // A resize() that raced with the line above found the flag still set and returned: pick its size up here.
            if (wantSize.get() == null || !resizeQueued.compareAndSet(false, true)) return
        }
    }

    /**
     * 0.2 (conn-fix, NIT-D5): true once later channel requests (window-change, signal) go out with want-reply=FALSE
     * (RFC 4254 §6.7) — see [NoReplyRequests]. False = JSch's default (want-reply=true + a wait of up to the connect
     * timeout per resize on this drain task; harmless with OpenSSH, which replies or ignores, but never on the main thread).
     */
    @Volatile
    var wantReplyOff = false
        private set

    /** Window-changes that did not make it out (the channel or connection was gone afterwards). Diagnostics. */
    @Volatile
    var resizeFailures = 0
        private set

    /**
     * Blocking (writes the window-change request): SSH worker threads only. JSch's setPtySize swallows every failure,
     * so "still open after the write" is the only success signal: [appliedSize] moves only then (NIT-D5). A failed one
     * is not retried: the channel/connection is gone, and a reconnect opens its shell with the newest size anyway.
     */
    private fun applyPtySize(s: IntArray) {
        var ok = false
        try {
            // Separate typed locals: never let Kotlin see the package-private common supertype ChannelSession.
            val shell: ChannelShell? = ch as? ChannelShell
            if (shell != null) {
                shell.setPtySize(s[0], s[1], s[2], s[3])
            } else {
                val exec: ChannelExec? = ch as? ChannelExec
                exec?.setPtySize(s[0], s[1], s[2], s[3])
            }
            ok = isOpen
        } catch (_: Exception) {
        }
        if (ok) appliedSize = s else resizeFailures++
    }

    override val exitStatus: Int? get() = ch.exitStatus.takeIf { it >= 0 }
    override val exitSignal: String? get() = ch.exitSignal?.takeIf { it.isNotEmpty() }
    override val isOpen: Boolean get() = end == null && !ch.isClosed && session.isConnected

    override fun setOnClosed(listener: ((ShellEnd) -> Unit)?) {
        onClosed.set(listener)
        val e = end
        if (e != null && listener != null && onClosed.compareAndSet(listener, null)) SshThreads.run { listener(e) }
    }

    /**
     * Safe on any thread: termux's TerminalSession.finishIfRunning() → ShellChannelTransport.close() runs on Android's
     * main thread. RC9-E15 (lane fix10b-core): JSch's CHANNEL_CLOSE write goes out on an SSH worker
     * ([RawChannelImpl.closeOffCaller]) — on main it was swallowed and the server kept the shell. Idempotent.
     */
    override fun close() {
        if (!userClosed.compareAndSet(false, true)) return
        RawChannelImpl.closeOffCaller(ch)
        pipe.closeSink()
        finish(ShellEnd(ShellEnd.Kind.CLOSED, exitStatus, exitSignal, null))
    }

    /** JSch closed our sink (remote EOF or channel teardown). Called on JSch's thread — classify elsewhere. */
    private fun onRemoteEof() {
        SshThreads.run {
            val deadline = System.currentTimeMillis() + 1500
            while (!ch.isClosed && session.isConnected && System.currentTimeMillis() < deadline) Thread.sleep(10)
            val st = exitStatus
            val sig = exitSignal
            when {
                userClosed.get() -> finish(ShellEnd(ShellEnd.Kind.CLOSED, st, sig, null))
                st != null || sig != null -> finish(ShellEnd(ShellEnd.Kind.EXITED, st, sig, null))
                else -> {
                    // The channel can end because the whole session is ending (JSch disconnects channels first).
                    val d2 = System.currentTimeMillis() + 500
                    while (session.disconnect == null && session.isConnected && System.currentTimeMillis() < d2) Thread.sleep(10)
                    val d = session.disconnect
                    if (d != null || !session.isConnected) sessionEnded()
                    else finish(ShellEnd(ShellEnd.Kind.CLOSED, null, null, null))
                }
            }
        }
    }

    fun sessionEnded() {
        if (userClosed.get()) return finish(ShellEnd(ShellEnd.Kind.CLOSED, exitStatus, exitSignal, null))
        val st = exitStatus
        val sig = exitSignal
        if (st != null || sig != null) return finish(ShellEnd(ShellEnd.Kind.EXITED, st, sig, null))
        pipe.closeSink()
        finish(ShellEnd(ShellEnd.Kind.DISCONNECTED, null, null, session.disconnect?.error))
    }

    private fun finish(e: ShellEnd) {
        if (!endFired.compareAndSet(false, true)) return
        end = e
        session.shells.remove(this)
        val l = onClosed.getAndSet(null) ?: return
        SshThreads.run { l(e) }
    }
}

/**
 * Growable single-producer / single-consumer byte pipe. The producer (JSch's thread) blocks only when [max] bytes are
 * unread; the consumer gets -1 after the producer closes and the buffer is drained. No "write end dead" surprises.
 */
internal class BytePipe(
    initial: Int,
    private val max: Int,
    /** true = when [max] bytes are unread, drop the rest of a write instead of blocking the producer (stderr). */
    private val dropWhenFull: Boolean = false,
    private val onSinkClosed: () -> Unit,
) {
    private val lock = Object()
    private var buf = ByteArray(initial)
    private var head = 0 // read position
    private var size = 0
    private var sinkClosed = false
    private var sourceClosed = false

    /** 0 = reads wait forever (the default); > 0 = [source] reads time out (0.4 net04: jump hop handshakes). */
    @Volatile
    var readTimeoutMs: Int = 0

    val sink: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            synchronized(lock) {
                while (left > 0) {
                    if (sourceClosed) return // nobody reads any more: drop
                    if (sinkClosed) throw IOException("pipe closed")
                    ensure(minOf(size + left, max))
                    val room = buf.size - size
                    if (room == 0) {
                        if (dropWhenFull) return
                        try {
                            lock.wait(1000)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException("interrupted")
                        }
                        continue
                    }
                    val n = minOf(room, left)
                    val tail = (head + size) % buf.size
                    val first = minOf(n, buf.size - tail)
                    System.arraycopy(b, o, buf, tail, first)
                    if (n > first) System.arraycopy(b, o + first, buf, 0, n - first)
                    size += n
                    o += n
                    left -= n
                    lock.notifyAll()
                }
            }
        }

        override fun close() {
            if (closeSink()) onSinkClosed()
        }
    }

    /** Returns true the first time. */
    fun closeSink(): Boolean = synchronized(lock) {
        if (sinkClosed) return false
        sinkClosed = true
        lock.notifyAll()
        true
    }

    val source: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            synchronized(lock) {
                // 0.4 (net04): [readTimeoutMs] > 0 = a jump hop's SSH handshake reads (StreamTransport.setReadTimeoutMs):
                // SocketTimeoutException after that long with nothing to read; the pipe stays usable (nothing lost).
                val timeout = readTimeoutMs
                val deadline = if (timeout > 0) System.nanoTime() + timeout * 1_000_000L else 0L
                while (size == 0) {
                    if (sinkClosed || sourceClosed) return -1
                    try {
                        if (deadline == 0L) lock.wait() else {
                            val left = (deadline - System.nanoTime()) / 1_000_000L
                            if (left <= 0) throw java.net.SocketTimeoutException("Read timed out")
                            lock.wait(left)
                        }
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("interrupted")
                    }
                }
                val n = minOf(len, size)
                val first = minOf(n, buf.size - head)
                System.arraycopy(buf, head, b, off, first)
                if (n > first) System.arraycopy(buf, 0, b, off + first, n - first)
                head = (head + n) % buf.size
                size -= n
                if (size == 0) head = 0
                lock.notifyAll()
                return n
            }
        }

        override fun available(): Int = synchronized(lock) { size }

        override fun close() {
            synchronized(lock) {
                sourceClosed = true
                lock.notifyAll()
            }
        }
    }

    private fun ensure(want: Int) {
        if (want <= buf.size || buf.size >= max) return
        var n = buf.size
        while (n < want) n *= 2
        n = minOf(n, max)
        val nb = ByteArray(n)
        val first = minOf(size, buf.size - head)
        System.arraycopy(buf, head, nb, 0, first)
        if (size > first) System.arraycopy(buf, 0, nb, first, size - first)
        buf = nb
        head = 0
    }
}

/**
 * NIT-D5: JSch sends every channel request made after connect (window-change, signal…) with want-reply = (the channel's
 * connect timeout > 0) and then polls up to that timeout for the answer (javap of jsch-2.28.8: Request.request reads
 * Channel.connectTimeout). RFC 4254 §6.7 says window-change MUST NOT want a reply. Zeroing the field once the channel
 * is open makes every later request fire-and-forget; the open itself already used the timeout. Package-private field,
 * so reflection: if it is ever renamed or hidden (obfuscation, a JSch update) this quietly keeps JSch's default.
 */
internal object NoReplyRequests {
    private val field: java.lang.reflect.Field? = try {
        Channel::class.java.getDeclaredField("connectTimeout").apply { isAccessible = true }.takeIf { it.type == Int::class.javaPrimitiveType }
    } catch (_: Throwable) {
        null
    }

    /** True when [ch]'s later requests no longer want a reply. */
    fun apply(ch: Channel): Boolean {
        val f = field ?: return false
        return try {
            f.setInt(ch, 0)
            f.getInt(ch) == 0
        } catch (_: Throwable) {
            false
        }
    }
}
