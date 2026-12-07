package com.lulabs.consolu.ui.workspace

import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import java.io.EOFException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Lane ui04-power (0.4): the Port forwards sheet's **Test** (POWER_CONTRACT §4). Consolu opens 127.0.0.1:bindPort itself,
 * so a device round can check a forward without any other app:
 *  - LOCAL: a TCP connect; the connection must then stay open for [SETTLE_MS] (a forward whose server side can't open the
 *    destination closes it at once) — data from the server or silence both count as reached.
 *  - DYNAMIC: a SOCKS5 greeting (no auth) and CONNECT to a destination the user types; "reached" = reply 0x00.
 * The framing helpers are pure (JVM-tested in test/jvm/p4p). [run] blocks: call it off the main thread.
 */
object ForwardTester {
    const val CONNECT_TIMEOUT_MS = 5_000
    const val SETTLE_MS = 1_500
    const val SOCKS_REPLY_TIMEOUT_MS = 10_000

    sealed class Result {
        /** Reached: [ms] = connect (LOCAL) or connect + SOCKS reply (DYNAMIC). */
        data class Ok(val ms: Long) : Result()
        data class Refused(val port: Int) : Result()
        data class Timeout(val seconds: Int) : Result()
        object Closed : Result()
        object SocksBad : Result()
        data class SocksCode(val code: Int) : Result()
        data class Io(val message: String) : Result()
    }

    data class Dest(val host: String, val port: Int)

    // ------------------------------------------------------------------------------- what the sheet says (ux04fix)
    /**
     * What the Forwards sheet shows for a Test result [r] of [spec] (SOCKS: [dest] = what the user typed): a message
     * [Msg.key] (ForwardsSheet maps it to a string) + its args. Pure, JVM-tested (test/jvm/p4p/ForwardTesterTest.kt).
     *  - ux-0.4 N1: a LOCAL Ok names what was reached through the server ("Reached localhost:80 through the server in 12 ms").
     *  - ux-0.4 S6: a LOCAL Closed = the server couldn't open the destination (nothing listening there / a wrong host),
     *    so it names that destination instead of "the forward closed the connection".
     */
    data class Msg(val key: String, val args: List<Any>)

    const val MSG_OK_LOCAL = "ok_local"
    const val MSG_OK_SOCKS = "ok_socks"
    const val MSG_REFUSED = "refused"
    const val MSG_TIMEOUT = "timeout"
    const val MSG_CLOSED_LOCAL = "closed_local"
    const val MSG_CLOSED = "closed"
    const val MSG_SOCKS_BAD = "socks_bad"
    const val MSG_SOCKS_CODE = "socks_code"
    const val MSG_IO = "io"

    /** "host:port", IPv6 literals in brackets (same form as the forward's card line). */
    fun destText(host: String, port: Int): String = (if (host.contains(':')) "[$host]" else host) + ":" + port

    fun message(r: Result, spec: ForwardSpec, dest: Dest?): Msg {
        val local = spec.kind == ForwardKind.LOCAL && dest == null
        return when (r) {
            is Result.Ok -> if (local) Msg(MSG_OK_LOCAL, listOf(destText(spec.destHost, spec.destPort), r.ms))
                else Msg(MSG_OK_SOCKS, listOf(dest?.let { destText(it.host, it.port) } ?: "", r.ms))
            is Result.Refused -> Msg(MSG_REFUSED, listOf(r.port))
            is Result.Timeout -> Msg(MSG_TIMEOUT, listOf(r.seconds))
            Result.Closed -> if (local) Msg(MSG_CLOSED_LOCAL, listOf(destText(spec.destHost, spec.destPort))) else Msg(MSG_CLOSED, emptyList())
            Result.SocksBad -> Msg(MSG_SOCKS_BAD, emptyList())
            is Result.SocksCode -> Msg(MSG_SOCKS_CODE, listOf(r.code))
            is Result.Io -> Msg(MSG_IO, listOf(r.message))
        }
    }

    /**
     * ux-0.4 S7: which kept Test results to drop at a re-render. A result only describes a forward that is still
     * LISTENING: switched off, failed, restarting, or the session no longer connected ([connected] false) → dropped, so
     * "Reached in 12 ms" never sits under a forward whose state line says Off.
     */
    fun staleResults(kept: Set<String>, listening: Set<String>, connected: Boolean): Set<String> =
        if (!connected) kept.toSet() else kept.filterTo(LinkedHashSet()) { it !in listening }

    /** "host:port", "1.2.3.4:80", "[::1]:22" → [Dest]; null when it isn't one (a bare IPv6 needs brackets). */
    fun parseDest(text: String): Dest? {
        val t = text.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val host: String
        val portText: String
        if (t.startsWith("[")) {
            val end = t.indexOf(']')
            if (end < 2 || end + 1 >= t.length || t[end + 1] != ':') return null
            host = t.substring(1, end)
            if (ipv6(host) == null) return null
            portText = t.substring(end + 2)
        } else {
            val i = t.lastIndexOf(':')
            if (i <= 0 || t.indexOf(':') != i) return null
            host = t.substring(0, i)
            portText = t.substring(i + 1)
        }
        if (portText.isEmpty() || portText.length > 5 || portText.any { it !in '0'..'9' }) return null
        val port = portText.toInt()
        if (port !in 1..65535) return null
        if (host.isEmpty() || host.toByteArray(Charsets.UTF_8).size > 255) return null
        return Dest(host, port)
    }

    /** SOCKS5 greeting: version 5, one method, "no authentication". */
    fun greeting(): ByteArray = byteArrayOf(5, 1, 0)

    /** True when the method reply is 05 00 (no authentication accepted). */
    fun greetingOk(reply: ByteArray): Boolean = reply.size == 2 && reply[0] == 5.toByte() && reply[1] == 0.toByte()

    /** SOCKS5 CONNECT for [d]: ATYP 1 (IPv4 literal), 4 (IPv6 literal) or 3 (domain, resolved by the server). */
    fun connectRequest(d: Dest): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(5, 1, 0))
        val v4 = ipv4(d.host)
        val v6 = if (v4 == null) ipv6(d.host) else null
        when {
            v4 != null -> { out.write(1); out.write(v4) }
            v6 != null -> { out.write(4); out.write(v6) }
            else -> {
                val name = d.host.toByteArray(Charsets.UTF_8)
                require(name.size in 1..255) { "host" }
                out.write(3); out.write(name.size); out.write(name)
            }
        }
        out.write((d.port shr 8) and 0xFF); out.write(d.port and 0xFF)
        return out.toByteArray()
    }

    /** Reply code of a CONNECT reply head (VER REP RSV ATYP); -1 when it isn't SOCKS5. */
    fun replyCode(head: ByteArray): Int = if (head.size >= 2 && head[0] == 5.toByte()) head[1].toInt() and 0xFF else -1

    /** Bytes that follow the 4-byte reply head for [atyp] (address + port); [domainLen] for ATYP 3; -1 = unknown ATYP. */
    fun replyTail(atyp: Int, domainLen: Int = 0): Int = when (atyp) {
        1 -> 4 + 2
        4 -> 16 + 2
        3 -> domainLen + 2
        else -> -1
    }

    /** Dotted IPv4 literal → 4 bytes; null if not exactly one. */
    fun ipv4(s: String): ByteArray? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for ((i, p) in parts.withIndex()) {
            if (p.isEmpty() || p.length > 3 || p.any { it !in '0'..'9' }) return null
            val v = p.toInt()
            if (v > 255) return null
            out[i] = v.toByte()
        }
        return out
    }

    /** IPv6 literal (with "::", no zone, optional trailing dotted IPv4) → 16 bytes; null if not one. */
    fun ipv6(s: String): ByteArray? {
        if (s.isEmpty() || !s.contains(':') || s.contains('%')) return null
        val dbl = s.indexOf("::")
        if (dbl >= 0 && s.indexOf("::", dbl + 1) >= 0) return null
        fun groups(part: String): List<String>? = if (part.isEmpty()) emptyList() else part.split(':').takeIf { g -> g.none { it.isEmpty() } }
        val head = groups(if (dbl >= 0) s.substring(0, dbl) else s) ?: return null
        val tail = if (dbl >= 0) groups(s.substring(dbl + 2)) ?: return null else emptyList()
        val words = ArrayList<Int>()
        fun addAll(gs: List<String>, last: Boolean): Boolean {
            for ((i, g) in gs.withIndex()) {
                if (last && i == gs.size - 1 && g.contains('.')) {
                    val v4 = ipv4(g) ?: return false
                    words.add(((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF))
                    words.add(((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF))
                    continue
                }
                if (g.length > 4 || g.any { Character.digit(it, 16) < 0 }) return false
                words.add(g.toInt(16))
            }
            return true
        }
        val headWords: List<Int>
        if (!addAll(head, last = dbl < 0)) return null
        headWords = ArrayList(words); words.clear()
        if (!addAll(tail, last = true)) return null
        val tailWords = ArrayList(words)
        val fill = 8 - headWords.size - tailWords.size
        if (dbl >= 0) { if (fill < 1) return null } else if (fill != 0) return null
        val all = headWords + List(fill) { 0 } + tailWords
        val out = ByteArray(16)
        for ((i, w) in all.withIndex()) { out[2 * i] = (w shr 8).toByte(); out[2 * i + 1] = w.toByte() }
        return out
    }

    // ---------------------------------------------------------------------------------------------- I/O
    /** Blocking test of 127.0.0.1:[port]: LOCAL when [dest] is null, else SOCKS5 CONNECT to [dest]. */
    fun run(port: Int, dest: Dest?, now: () -> Long = System::nanoTime): Result {
        val sock = Socket()
        val t0 = now()
        fun elapsedMs() = (now() - t0) / 1_000_000
        return try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS)
            if (dest == null) {
                val ms = elapsedMs()
                sock.soTimeout = SETTLE_MS
                try {
                    if (sock.getInputStream().read() < 0) Result.Closed else Result.Ok(ms)
                } catch (e: SocketTimeoutException) {
                    Result.Ok(ms) // still open and quiet (e.g. HTTP waits for a request): reached
                }
            } else {
                sock.soTimeout = SOCKS_REPLY_TIMEOUT_MS
                val out = sock.getOutputStream()
                val inp = sock.getInputStream()
                out.write(greeting()); out.flush()
                val m = readN(inp, 2)
                if (!greetingOk(m)) return Result.SocksBad
                out.write(connectRequest(dest)); out.flush()
                val head = readN(inp, 4)
                val code = replyCode(head)
                if (code < 0) return Result.SocksBad
                if (code != 0) return Result.SocksCode(code)
                val atyp = head[3].toInt() and 0xFF
                val tail = if (atyp == 3) replyTail(3, readN(inp, 1)[0].toInt() and 0xFF) else replyTail(atyp)
                if (tail < 0) return Result.SocksBad
                readN(inp, tail)
                Result.Ok(elapsedMs())
            }
        } catch (e: ConnectException) {
            Result.Refused(port)
        } catch (e: SocketTimeoutException) {
            Result.Timeout(((if (sock.isConnected) SOCKS_REPLY_TIMEOUT_MS else CONNECT_TIMEOUT_MS) / 1000))
        } catch (e: EOFException) {
            Result.Closed
        } catch (e: java.io.IOException) {
            Result.Io(e.javaClass.simpleName + (e.message?.let { ": " + it.take(120) } ?: ""))
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun readN(inp: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(b, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return b
    }
}
