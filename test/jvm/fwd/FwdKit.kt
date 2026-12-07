package com.lulabs.consolu.fwdtest

import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/*
 * Lu Labs (Consolu 0.4, lane net04): tiny test kit for tools/fwd_test.sh — pure JVM, loopback only, no secrets.
 */

class Failed(msg: String) : AssertionError(msg)

object T {
    var pass = 0
    var fail = 0
    val failures = ArrayList<String>()
    var filter: String = "-"

    fun check(name: String, body: () -> Unit) {
        if (filter != "-" && !name.contains(filter)) return
        val t0 = System.nanoTime()
        try {
            body()
            pass++
            println("PASS $name (${(System.nanoTime() - t0) / 1_000_000} ms)")
        } catch (e: Throwable) {
            fail++
            failures.add(name)
            println("FAIL $name (${(System.nanoTime() - t0) / 1_000_000} ms): ${e.javaClass.simpleName}: ${e.message}")
            e.stackTrace.take(6).forEach { println("    at $it") }
        }
    }
}

fun expect(cond: Boolean, msg: () -> String) { if (!cond) throw Failed(msg()) }
fun <A> expectEq(expected: A, actual: A, what: String = "") {
    if (expected != actual) throw Failed("$what expected <$expected> but was <$actual>")
}
inline fun <reified E : Throwable> expectThrows(what: String, body: () -> Unit): E {
    try { body() } catch (e: Throwable) {
        if (e is E) return e
        throw Failed("$what: expected ${E::class.java.simpleName} but got ${e.javaClass.simpleName}: ${e.message}")
    }
    throw Failed("$what: expected ${E::class.java.simpleName}, nothing thrown")
}

fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        if (System.currentTimeMillis() > end) throw Failed("timed out waiting for $what")
        Thread.sleep(5)
    }
}

/** Live threads whose name starts with [prefix]. */
fun threadsNamed(prefix: String): Int = Thread.getAllStackTraces().keys.count { it.isAlive && it.name.startsWith(prefix) }

/** Deterministic pseudo-random bytes. */
fun bytesOf(n: Int, seed: Int): ByteArray {
    var x = seed * 2_654_435_761L + 1
    return ByteArray(n) { x = (x * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L); (x ushr 33).toByte() }
}

fun connectLoopback(port: Int, timeoutMs: Int = 3_000): Socket {
    val s = Socket()
    s.connect(InetSocketAddress(LO4, port), timeoutMs)
    s.soTimeout = 10_000
    return s
}

/**
 * IPv4 127.0.0.1 written out (deliberately NOT core's ForwardAddress, which the tests check, and NOT getLoopbackAddress():
 * fwd_test.sh runs the suite with -Djava.net.preferIPv6Addresses=true, where that is ::1 — as on Android, review sec-0.4 F-1).
 */
val LO4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))

fun InputStream.readFully(n: Int): ByteArray {
    val b = ByteArray(n)
    var off = 0
    while (off < n) {
        val got = read(b, off, n - off)
        if (got < 0) throw IOException("EOF after $off of $n")
        off += got
    }
    return b
}

fun InputStream.readToEnd(limit: Int = 64 * 1024 * 1024): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > limit) throw IOException("over limit")
    }
    return out.toByteArray()
}

/**
 * A bounded in-memory byte pipe: write blocks while full, read blocks while empty; [eof] = no more writes (reads drain then
 * return -1); [kill] = reads/writes fail now.
 */
class BytePipeQ(private val capacity: Int = 256 * 1024) {
    private val q = ArrayDeque<Byte>()
    private var eof = false
    private var killed = false
    private val lock = Object()

    val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else (b[0].toInt() and 0xFF)
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            synchronized(lock) {
                while (q.isEmpty() && !eof && !killed) lock.wait(50)
                if (killed) throw IOException("channel closed")
                if (q.isEmpty()) return -1
                var n = 0
                while (n < len && q.isNotEmpty()) { b[off + n] = q.removeFirst(); n++ }
                lock.notifyAll()
                return n
            }
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = 0
            synchronized(lock) {
                while (i < len) {
                    while (q.size >= capacity && !killed) lock.wait(50)
                    if (killed || eof) throw IOException("channel closed")
                    while (i < len && q.size < capacity) { q.addLast(b[off + i]); i++ }
                    lock.notifyAll()
                }
            }
        }
    }

    fun eof() = synchronized(lock) { eof = true; lock.notifyAll() }
    fun kill() = synchronized(lock) { killed = true; lock.notifyAll() }
}

/**
 * A fake direct-tcpip channel to an ECHO server (like the bed's consolu-testbed-echo:7777): every byte comes back; after the
 * client's EOF ([sendEof]) the rest comes back and the server closes (input -1, then the channel ends).
 */
class EchoRaw(val host: String, val port: Int) : RawChannel {
    private val pipe = BytePipeQ()
    private val lock = Any()
    private var listener: ((RawChannelEnd) -> Unit)? = null
    @Volatile var ended: RawChannelEnd? = null
    @Volatile var eofSent = false
    val closeCalls = AtomicInteger()

    override val input: InputStream = object : InputStream() {
        override fun read(): Int = pipe.input.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = pipe.input.read(b, off, len)
            if (n < 0) end(false) // server closes after it echoed everything
            return n
        }
    }
    override val output: OutputStream get() = pipe.output
    override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
    override val exitStatus: Int? get() = null
    override val isOpen: Boolean get() = ended == null

    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) {
        val e = synchronized(lock) { this.listener = listener; ended }
        if (e != null && listener != null) listener(e)
    }

    override fun sendEof() { eofSent = true; pipe.eof() }

    override fun close() { closeCalls.incrementAndGet(); pipe.kill(); end(false) }

    /** The SSH connection went away. */
    fun lose() { pipe.kill(); end(true) }

    fun end(connectionLost: Boolean) {
        val l = synchronized(lock) {
            if (ended != null) return
            ended = RawChannelEnd(null, null, connectionLost)
            listener.also { listener = null }
        }
        l?.invoke(ended!!)
    }
}

/** Records every open; hands out [EchoRaw]s (or throws [failWith] when set). */
class EchoOpener : com.lulabs.consolu.core.fwd.ChannelOpener {
    val opened = CopyOnWriteArrayList<EchoRaw>()
    val targets = CopyOnWriteArrayList<String>()
    @Volatile var failWith: Throwable? = null
    @Volatile var gate: java.util.concurrent.CountDownLatch? = null
    override fun open(host: String, port: Int, originPort: Int): RawChannel {
        targets.add("$host:$port")
        gate?.await(5, java.util.concurrent.TimeUnit.SECONDS)
        failWith?.let { throw it }
        return EchoRaw(host, port).also(opened::add)
    }
}
