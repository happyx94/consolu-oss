package com.lulabs.consolu.core.fwd

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Lu Labs (Consolu 0.4, lane net04): the server side of a SOCKS5 handshake (RFC 1928), P-4 — "no authentication" only,
 * CONNECT only (BIND / UDP ASSOCIATE answered 0x07), ATYP IPv4 / domain / IPv6. A domain is NOT resolved on the phone: it goes
 * to the SSH server as a name (direct-tcpip), so the server's DNS answers. SOCKS4/4a are refused (a SOCKS4 "rejected" reply).
 *
 * Reads exactly the bytes of the handshake (no buffering), so anything the client sends after its request stays in the
 * stream for the pump. The caller replies with [reply] after it tried the connection.
 */
object Socks5 {
    const val VERSION = 5

    const val REP_OK = 0x00
    const val REP_FAILURE = 0x01
    const val REP_NOT_ALLOWED = 0x02
    const val REP_NET_UNREACHABLE = 0x03
    const val REP_HOST_UNREACHABLE = 0x04
    const val REP_REFUSED = 0x05
    const val REP_CMD_UNSUPPORTED = 0x07
    const val REP_ATYP_UNSUPPORTED = 0x08

    const val CMD_CONNECT = 1
    const val CMD_BIND = 2
    const val CMD_UDP = 3

    const val ATYP_IPV4 = 1
    const val ATYP_DOMAIN = 3
    const val ATYP_IPV6 = 4

    /** Where the client wants to go. [host] = dotted IPv4, IPv6 text, or the domain as sent. */
    class Target(val host: String, val port: Int, val atyp: Int) {
        override fun toString() = "Target(atyp=$atyp, <dest>:$port)" // never the name: logs stay clean
    }

    /**
     * The handshake failed. [code]: SOCKS4, BAD_VERSION, NO_METHOD, CMD_UNSUPPORTED, ATYP_UNSUPPORTED, BAD_ADDRESS, BAD_PORT,
     * TIMEOUT, EOF. [replied] = a refusal was already written to the client.
     */
    class SocksError(val code: String, val replied: Boolean) : IOException("socks: $code")

    /**
     * Runs the handshake up to (not including) the reply. [timeLeftMs] is asked before every read (≤ 0 = TIMEOUT);
     * [setReadTimeout] gets that budget so a silent client can't hold the thread (a Socket's soTimeout).
     */
    @Throws(SocksError::class, IOException::class)
    fun handshake(
        input: InputStream,
        output: OutputStream,
        timeLeftMs: () -> Long = { Long.MAX_VALUE },
        setReadTimeout: (Int) -> Unit = {},
    ): Target {
        val r = Reader(input, timeLeftMs, setReadTimeout)
        val ver = r.u8()
        if (ver == 4) {
            // SOCKS4 / 4a: "request rejected or failed" (VN 0, CD 91), then close.
            writeQuiet(output, byteArrayOf(0, 91, 0, 0, 0, 0, 0, 0))
            throw SocksError("SOCKS4", replied = true)
        }
        if (ver != VERSION) throw SocksError("BAD_VERSION", replied = false)
        val n = r.u8()
        val methods = r.bytes(n)
        if (n == 0 || methods.none { it.toInt() == 0 }) {
            writeQuiet(output, byteArrayOf(VERSION.toByte(), 0xFF.toByte()))
            throw SocksError("NO_METHOD", replied = true)
        }
        output.write(byteArrayOf(VERSION.toByte(), 0))
        output.flush()

        if (r.u8() != VERSION) throw SocksError("BAD_VERSION", replied = false)
        val cmd = r.u8()
        r.u8() // RSV (ignored)
        val atyp = r.u8()
        // Read the whole address before judging the command, so the refusal is a clean, complete exchange.
        val host: String = when (atyp) {
            ATYP_IPV4 -> r.bytes(4).joinToString(".") { (it.toInt() and 0xFF).toString() }
            // getByAddress gives an Inet4Address for an IPv4-mapped ::ffff:a.b.c.d — its dotted text is right for the server too.
            ATYP_IPV6 -> InetAddress.getByAddress(r.bytes(16)).hostAddress.substringBefore('%')
            ATYP_DOMAIN -> {
                val len = r.u8()
                val name = r.bytes(len)
                val portBytes = r.bytes(2)
                if (len == 0 || !name.all { b -> val c = b.toInt() and 0xFF; c in 0x21..0x7E }) {
                    reply(output, REP_FAILURE, quiet = true)
                    throw SocksError("BAD_ADDRESS", replied = true)
                }
                return finish(output, cmd, String(name, Charsets.US_ASCII), portOf(portBytes), atyp)
            }
            else -> {
                reply(output, REP_ATYP_UNSUPPORTED, quiet = true)
                throw SocksError("ATYP_UNSUPPORTED", replied = true)
            }
        }
        val port = portOf(r.bytes(2))
        return finish(output, cmd, host, port, atyp)
    }

    private fun finish(output: OutputStream, cmd: Int, host: String, port: Int, atyp: Int): Target {
        if (cmd != CMD_CONNECT) {
            reply(output, REP_CMD_UNSUPPORTED, quiet = true)
            throw SocksError("CMD_UNSUPPORTED", replied = true)
        }
        if (port == 0) {
            reply(output, REP_FAILURE, quiet = true)
            throw SocksError("BAD_PORT", replied = true)
        }
        return Target(host, port, atyp)
    }

    /** The reply after the CONNECT was tried: BND.ADDR 0.0.0.0, BND.PORT 0 (the client never needs them for CONNECT). */
    fun reply(output: OutputStream, rep: Int, quiet: Boolean = false) {
        val b = byteArrayOf(VERSION.toByte(), rep.toByte(), 0, ATYP_IPV4.toByte(), 0, 0, 0, 0, 0, 0)
        if (quiet) writeQuiet(output, b) else { output.write(b); output.flush() }
    }

    /** SSH open-failure reason (RFC 4254) → SOCKS reply: 1 prohibited → 0x02, 2 connect failed → 0x05, else 0x01. */
    fun replyFor(f: OpenFailed): Int = when {
        f.sessionEnded -> REP_FAILURE
        f.reason == 1 -> REP_NOT_ALLOWED
        f.reason == 2 -> REP_REFUSED
        else -> REP_FAILURE
    }

    private fun portOf(b: ByteArray) = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)

    private fun writeQuiet(o: OutputStream, b: ByteArray) {
        try { o.write(b); o.flush() } catch (_: IOException) {}
    }

    private class Reader(val input: InputStream, val timeLeftMs: () -> Long, val setReadTimeout: (Int) -> Unit) {
        fun u8(): Int = bytes(1)[0].toInt() and 0xFF

        fun bytes(n: Int): ByteArray {
            val b = ByteArray(n)
            var off = 0
            while (off < n) {
                val left = timeLeftMs()
                if (left <= 0) throw SocksError("TIMEOUT", replied = false)
                setReadTimeout(left.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
                val got = try { input.read(b, off, n - off) } catch (_: SocketTimeoutException) { throw SocksError("TIMEOUT", replied = false) }
                    catch (_: EOFException) { -1 }
                if (got < 0) throw SocksError("EOF", replied = false)
                off += got
            }
            return b
        }
    }
}
