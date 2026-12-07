package com.lulabs.consolu.nettest

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Minimal test harness (no JUnit on the toolchain): named checks, PASS/FAIL lines, non-zero exit on failure. */
object T {
    var pass = 0
    var fail = 0
    val failures = ArrayList<String>()
    private var filter: String? = null

    fun setFilter(f: String?) {
        filter = f
    }

    fun wants(name: String): Boolean = filter == null || name.contains(filter!!) || filter!!.contains(name)

    fun check(name: String, body: () -> Unit) {
        if (filter != null && !name.contains(filter!!)) return
        val t0 = System.nanoTime()
        try {
            body()
            pass++
            println("PASS $name (${(System.nanoTime() - t0) / 1_000_000} ms)")
        } catch (e: Throwable) {
            fail++
            failures.add("$name: $e")
            println("FAIL $name: $e")
            e.printStackTrace(System.out)
        }
    }
}

class AssertionFailed(msg: String) : AssertionError(msg)

fun expect(cond: Boolean, msg: () -> String = { "expectation failed" }) {
    if (!cond) throw AssertionFailed(msg())
}

fun <A> expectEq(expected: A, actual: A, what: String = "") {
    if (expected != actual) throw AssertionFailed("$what expected <$expected> but was <$actual>")
}

inline fun <reified E : Throwable> expectThrows(body: () -> Unit): E {
    try {
        body()
    } catch (e: Throwable) {
        if (e is E) return e
        throw AssertionFailed("expected ${E::class.java.simpleName} but got $e")
    }
    throw AssertionFailed("expected ${E::class.java.simpleName} but nothing was thrown")
}

fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
fun pattern(n: Int, seed: Int = 7): ByteArray = ByteArray(n) { i -> ((i * 31 + seed + (i ushr 8)) and 0xff).toByte() }

/** One-connection loopback server running [handler] on its own thread. */
class OneShotServer(private val handler: (Socket) -> Unit) : AutoCloseable {
    val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    val error = AtomicReference<Throwable?>(null)
    val done = CountDownLatch(1)
    private val thread = Thread({
        try {
            server.accept().use { s -> handler(s) }
        } catch (e: Throwable) {
            error.set(e)
        } finally {
            done.countDown()
        }
    }, "test-server").also { it.isDaemon = true; it.start() }

    /** Waits for the handler and rethrows its failure. */
    fun join(ms: Long = 10_000) {
        if (!done.await(ms, TimeUnit.MILLISECONDS)) throw AssertionFailed("server handler didn't finish")
        error.get()?.let { throw AssertionFailed("server side: $it").also { a -> a.initCause(it) } }
    }

    override fun close() {
        try {
            server.close()
        } catch (_: Exception) {
        }
    }
}

/** Server-side WebSocket helpers (unmasked frames out, masked frames in). */
object WsServer {
    data class Frame(val fin: Boolean, val opcode: Int, val masked: Boolean, val payload: ByteArray, val mask: ByteArray?)

    fun readHttpRequest(input: InputStream): String {
        val b = ByteArrayOutputStream()
        var m = 0
        while (m < 4) {
            val c = input.read()
            if (c < 0) throw java.io.EOFException("client closed before request end")
            b.write(c)
            m = when {
                (m == 0 || m == 2) && c == '\r'.code -> m + 1
                (m == 1 || m == 3) && c == '\n'.code -> m + 1
                c == '\r'.code -> 1
                else -> 0
            }
        }
        return String(b.toByteArray(), Charsets.ISO_8859_1)
    }

    fun header(req: String, name: String): String? =
        req.split("\r\n").drop(1).firstOrNull { it.substringBefore(':').trim().equals(name, true) }?.substringAfter(':')?.trim()

    fun accept101(s: Socket, req: String, acceptOverride: String? = null) {
        val key = header(req, "Sec-WebSocket-Key") ?: throw AssertionFailed("no Sec-WebSocket-Key")
        val accept = acceptOverride ?: com.lulabs.consolu.core.net.WebSocketTransport.acceptFor(key)
        s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        s.getOutputStream().flush()
    }

    fun handshake(s: Socket): String {
        val req = readHttpRequest(s.getInputStream())
        accept101(s, req)
        return req
    }

    fun frame(fin: Boolean, opcode: Int, payload: ByteArray, masked: Boolean = false, rsv: Int = 0, lenOverride: Long? = null): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or (rsv shl 4) or opcode)
        val len = lenOverride ?: payload.size.toLong()
        val m = if (masked) 0x80 else 0
        when {
            len <= 125 -> out.write(m or len.toInt())
            len <= 0xffff -> {
                out.write(m or 126); out.write((len shr 8).toInt() and 0xff); out.write(len.toInt() and 0xff)
            }
            else -> {
                out.write(m or 127); for (k in 0 until 8) out.write((len shr (56 - 8 * k)).toInt() and 0xff)
            }
        }
        if (masked) {
            val key = byteArrayOf(1, 2, 3, 4)
            out.write(key)
            out.write(ByteArray(payload.size) { i -> (payload[i].toInt() xor key[i and 3].toInt()).toByte() })
        } else out.write(payload)
        return out.toByteArray()
    }

    fun send(s: Socket, vararg frames: ByteArray) {
        val o = s.getOutputStream()
        for (f in frames) o.write(f)
        o.flush()
    }

    fun readFully(input: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(b, off, n - off)
            if (r < 0) throw java.io.EOFException("eof after $off of $n")
            off += r
        }
        return b
    }

    fun readFrame(input: InputStream): Frame {
        val h = readFully(input, 2)
        val b0 = h[0].toInt() and 0xff
        val b1 = h[1].toInt() and 0xff
        var len = (b1 and 0x7f).toLong()
        if (len == 126L) {
            val e = readFully(input, 2); len = ((e[0].toLong() and 0xff) shl 8) or (e[1].toLong() and 0xff)
        } else if (len == 127L) {
            val e = readFully(input, 8); len = 0; for (k in 0 until 8) len = (len shl 8) or (e[k].toLong() and 0xff)
        }
        val masked = b1 and 0x80 != 0
        val key = if (masked) readFully(input, 4) else null
        val p = readFully(input, len.toInt())
        if (key != null) for (i in p.indices) p[i] = (p[i].toInt() xor key[i and 3].toInt()).toByte()
        return Frame(b0 and 0x80 != 0, b0 and 0x0f, masked, p, key)
    }
}

fun readN(input: InputStream, n: Int): ByteArray {
    val out = ByteArray(n)
    var off = 0
    while (off < n) {
        val r = input.read(out, off, n - off)
        if (r < 0) throw java.io.EOFException("eof after $off of $n")
        off += r
    }
    return out
}

fun OutputStream.writeAndFlush(b: ByteArray) {
    write(b); flush()
}
