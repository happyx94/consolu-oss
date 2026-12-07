package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.ssh.RawChannelImpl
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.RawChannelTuning
import com.lulabs.consolu.core.ssh.ShellChannelImpl
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ssh.channelOpenError
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * Lane fix10b-core (Consolu 0.2 RC10), RC9-E15 / RC9-E16 — JVM unit tests, no server.
 *
 * A REAL JSch channel + session (jsch-2.28.8's own Channel.disconnect() → close() → Session.write() → IO.put() code) is
 * wired, test-only by reflection, to [MainGuardedSink]: a socket stand-in that throws a RuntimeException (like Android's
 * NetworkOnMainThreadException, before a byte leaves) when written on the designated "ut-ui-main" thread, and records
 * what was written anywhere else. No KEX ran, so packets go out unencrypted: [packet_length][padding_length][payload],
 * payload of SSH_MSG_CHANNEL_CLOSE = 97 + uint32 recipient. The SshSession behind RawChannelImpl / ShellChannelImpl is
 * allocated without its constructor (close() only touches its channel lists).
 */
private const val MSG_CHANNEL_CLOSE = 97

private object UtMain {
    @Volatile var thread: Thread? = null
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "ut-ui-main").also { it.isDaemon = true; thread = it } }
    fun <T> run(block: () -> T): T = try {
        exec.submit(Callable { block() }).get(20, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}

/** The socket under the JSch session: refuses writes on the "main" thread, records the rest (+ which thread wrote). */
private class MainGuardedSink : OutputStream() {
    val blocked = AtomicInteger()
    val bytes = ByteArrayOutputStream()
    @Volatile var writerThread: String? = null
    private fun guard() {
        if (Thread.currentThread() === UtMain.thread) { blocked.incrementAndGet(); throw IllegalStateException("network write on ut-ui-main") }
    }
    override fun write(b: Int) { guard(); synchronized(bytes) { bytes.write(b) }; writerThread = Thread.currentThread().name }
    override fun write(b: ByteArray, off: Int, len: Int) { guard(); synchronized(bytes) { bytes.write(b, off, len) }; writerThread = Thread.currentThread().name }
    override fun flush() { guard() }
    fun snapshot(): ByteArray = synchronized(bytes) { bytes.toByteArray() }
}

private fun field(c: Class<*>, name: String) = c.getDeclaredField(name).also { it.isAccessible = true }

/** A connected-looking JSch Session writing into [sink], plus an exec channel on it with server-side id [recipient]. */
private fun jschChannelOver(sink: OutputStream, recipient: Int): com.jcraft.jsch.Channel {
    val pkt = Class.forName("com.jcraft.jsch.Packet")
    if (field(pkt, "random").get(null) == null) field(pkt, "random").set(null, com.jcraft.jsch.jce.Random())
    val js = com.jcraft.jsch.JSch().getSession("ut", "127.0.0.1", 22)
    val ioCls = Class.forName("com.jcraft.jsch.IO")
    val io = ioCls.getDeclaredConstructor().also { it.isAccessible = true }.newInstance()
    ioCls.getDeclaredMethod("setOutputStream", OutputStream::class.java).also { it.isAccessible = true }.invoke(io, sink)
    field(com.jcraft.jsch.Session::class.java, "io").set(js, io)
    field(com.jcraft.jsch.Session::class.java, "isConnected").setBoolean(js, true)
    val ch = com.jcraft.jsch.ChannelExec()
    val chCls = com.jcraft.jsch.Channel::class.java
    chCls.getDeclaredMethod("setSession", com.jcraft.jsch.Session::class.java).also { it.isAccessible = true }.invoke(ch, js)
    chCls.getDeclaredMethod("setRecipient", Int::class.javaPrimitiveType).also { it.isAccessible = true }.invoke(ch, recipient)
    field(chCls, "connected").setBoolean(ch, true)
    return ch
}

private fun fakeSshSession(): SshSession {
    val unsafe = field(Class.forName("sun.misc.Unsafe"), "theUnsafe").get(null)
    val s = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SshSession::class.java) as SshSession
    field(SshSession::class.java, "shells").set(s, CopyOnWriteArrayList<Any>())
    field(SshSession::class.java, "raws").set(s, CopyOnWriteArrayList<Any>())
    return s
}

/** Wait (≤ 3 s) for one CHANNEL_CLOSE packet; returns its recipient, or -1 if none arrived. */
private fun awaitChannelClose(sink: MainGuardedSink): Int {
    val deadline = System.currentTimeMillis() + 3000
    while (System.currentTimeMillis() < deadline) {
        val b = sink.snapshot()
        if (b.size >= 10) {
            expectEq(MSG_CHANNEL_CLOSE, b[5].toInt() and 0xff, "payload type (packet ${b.size} B)")
            return ((b[6].toInt() and 0xff) shl 24) or ((b[7].toInt() and 0xff) shl 16) or ((b[8].toInt() and 0xff) shl 8) or (b[9].toInt() and 0xff)
        }
        Thread.sleep(10)
    }
    return -1
}

fun channelCloseTests() {
    T.check("ssh.e15 control: JSch Channel.disconnect() on the main thread loses CHANNEL_CLOSE silently") {
        val sink = MainGuardedSink()
        val ch = jschChannelOver(sink, 7)
        UtMain.run { ch.disconnect() } // what RawChannelImpl / ShellChannelImpl.close() did before RC10: no exception escapes
        Thread.sleep(300)
        expectEq(1, sink.blocked.get(), "main-thread writes refused")
        expectEq(0, sink.snapshot().size, "bytes that reached the socket")
        expect(ch.isClosed) { "JSch marks the channel closed anyway (so nothing ever retries)" }
        println("NUM ut.e15.control.blocked=${sink.blocked.get()} bytes=${sink.snapshot().size}")
    }

    T.check("ssh.e15 RawChannelImpl.close() on the main thread still sends CHANNEL_CLOSE (from an SSH worker)") {
        val sink = MainGuardedSink()
        val ch = jschChannelOver(sink, 42)
        val s = fakeSshSession()
        val raw = RawChannelImpl(s, ch, RawChannelRequest.Subsystem("sftp"), RawChannelTuning())
        s.raws.add(raw)
        val t0 = System.nanoTime()
        UtMain.run { raw.close() }
        val closeMs = (System.nanoTime() - t0) / 1_000_000
        expectEq(42, awaitChannelClose(sink), "CHANNEL_CLOSE recipient")
        expectEq(0, sink.blocked.get(), "main-thread writes")
        expect(sink.writerThread?.startsWith("consolu-ssh-") == true) { "written on ${sink.writerThread}" }
        expectEq(0, s.raws.size, "raw channels still tracked")
        expectEq(-1, raw.input.read(), "input after close")
        val first = sink.snapshot().size
        UtMain.run { raw.close() } // idempotent: no second packet
        Thread.sleep(200)
        expectEq(first, sink.snapshot().size, "bytes after a second close()")
        println("NUM ut.e15.raw.close_on_main_ms=$closeMs packet_bytes=${sink.snapshot().size} writer=${sink.writerThread}")
    }

    T.check("ssh.e15 ShellChannelImpl.close() on the main thread still sends CHANNEL_CLOSE (from an SSH worker)") {
        val sink = MainGuardedSink()
        val ch = jschChannelOver(sink, 3)
        val s = fakeSshSession()
        val sh = ShellChannelImpl(s, ch)
        s.shells.add(sh)
        UtMain.run { sh.close() }
        expectEq(3, awaitChannelClose(sink), "CHANNEL_CLOSE recipient")
        val first = sink.snapshot().size
        expectEq(0, sink.blocked.get(), "main-thread writes")
        expect(sink.writerThread?.startsWith("consolu-ssh-") == true) { "written on ${sink.writerThread}" }
        expectEq(0, s.shells.size, "shells still tracked")
        UtMain.run { sh.close() } // idempotent since RC10
        Thread.sleep(200)
        expectEq(first, sink.snapshot().size, "bytes after a second close()")
        println("NUM ut.e15.shell.packet_bytes=$first writer=${sink.writerThread}")
    }

    T.check("ssh.e16 a refused channel open (OPEN_FAILURE, any reason 1..4) is channel_refused with a plain message") {
        val sink = MainGuardedSink()
        for (reason in 1..4) {
            val ch = jschChannelOver(sink, 0)
            com.jcraft.jsch.Channel::class.java.getDeclaredMethod("setExitStatus", Int::class.javaPrimitiveType)
                .also { it.isAccessible = true }.invoke(ch, reason) // what JSch's Session.run does with SSH_MSG_CHANNEL_OPEN_FAILURE's reason code
            val e = channelOpenError(ch, "sftp channel", com.jcraft.jsch.JSchException("channel is not opened."))
            expect(e is SshError.ChannelRefused && e.reason == reason) { "reason $reason -> ${e.javaClass.simpleName}" }
            expectEq("channel_refused", e.code)
            expectEq("The server won't open more channels on this connection. Try again to start a fresh connection.", e.message)
        }
        val opened = jschChannelOver(sink, 0) // opened, then a request refused (no sftp subsystem): exit status stays -1
        expectEq("channel_failed", channelOpenError(opened, "sftp channel", com.jcraft.jsch.JSchException("failed to send subsystem request")).code)
    }
}
