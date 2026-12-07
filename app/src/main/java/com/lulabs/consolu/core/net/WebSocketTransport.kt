package com.lulabs.consolu.core.net

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLSocket

/**
 * Minimal RFC 6455 WebSocket client (no OkHttp): TLS with SNI + hostname check, HTTP/1.1 Upgrade with
 * Sec-WebSocket-Accept check, masked client frames, binary messages (text accepted as bytes), fragmentation,
 * ping→pong, close handshake. The message boundaries don't matter to SSH, so the payload is exposed as one byte
 * stream ([input]/[output]) — exactly what `cloudflared access ssh` carries over Cloudflare.
 */
class WebSocketTransport private constructor(
    private val socket: Socket,
    private val reader: WsReader,
    private val writer: WsWriter,
    /** The 101 Switching Protocols response. */
    val response: HttpHead,
    override val description: String,
    /**
     * 0.3 (conn03, RC12-X03): our own WebSocket ping every this many ms (0 = off). [connect] (the Access route) uses
     * [CLIENT_PING_MS]; unit tests drive [upgrade] with a short one or 0.
     */
    pingIntervalMs: Long = 0,
) : StreamTransport {

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            while (true) {
                val n = read(one, 0, 1)
                if (n < 0) return -1
                if (n == 1) return one[0].toInt() and 0xff
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = reader.read(b, off, len)
        override fun available(): Int = reader.available()
        override fun close() = this@WebSocketTransport.close()
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = writer.writeData(b, off, len)
        override fun flush() = writer.flush()
        override fun close() = this@WebSocketTransport.close()
    }

    /** Close code the peer sent (1006 = connection dropped without a close frame), or null while open. */
    override val peerCloseCode: Int? get() = reader.closeCode

    override val pingStats: PingStats
        get() {
            val n = reader.pings
            val last = reader.lastPingNanos
            return PingStats(
                n, reader.maxPingGapMs, if (n == 0) -1 else (System.nanoTime() - last) / 1_000_000,
                sent = writer.pingsSent, pongs = reader.pongs, lastRttMs = reader.lastRttMs, skipped = writer.pingsSkipped,
            )
        }

    /** 0.3 (conn03): the close frame's reason text the peer sent (scrub before logging), null if none / still open. */
    override val peerCloseReasonText: String? get() = reader.closeReason

    /** 0.4 (net04, drops04 F2): the edge colo from the 101's CF-RAY ("…-LAX" → "LAX"), null without one. */
    override val edgeColo: String? = edgeColoOf(response.header("cf-ray"))

    @Volatile
    private var closed = false

    /**
     * 0.3 (conn03, RC12-X03): the client-side WebSocket heartbeat. The edge pings us only every ~54 s (vc12/vc13 evidence:
     * max_ping_gap 54.2–54.5 s); our ping every [CLIENT_PING_MS] keeps the Access path warm in OUR direction too, even when
     * the user turned the SSH keepalive off or up, and its pongs give a round-trip time for the drop records. One daemon
     * thread per Access connection (like SshSession's keepalive); it never waits for the writer (a busy writer = traffic
     * anyway, the tick is skipped) and ends with the transport.
     */
    private val pinger: Thread? = if (pingIntervalMs <= 0) null else Thread({
        while (!closed) {
            try {
                Thread.sleep(pingIntervalMs)
            } catch (_: InterruptedException) {
                break
            }
            if (closed || reader.closeCode != null) break
            if (writer.sendPing(System.nanoTime()) == WsWriter.PING_FAILED) break // dead socket: the reader reports the end
        }
    }, "consolu-ws-ping").apply { isDaemon = true; start() }

    override fun setReadTimeoutMs(ms: Int) {
        socket.soTimeout = ms
    }

    /**
     * Sends a close frame (1000) if the writer is free, then closes the socket. Idempotent, never blocks long, never throws,
     * and works on an interrupted thread (JSch interrupts its own reader thread right before it closes the transport).
     */
    override fun close() {
        if (closed) return
        closed = true
        pinger?.interrupt()
        try {
            writer.tryClose(1000, "")
        } catch (_: Exception) {
        }
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /**
         * 0.3 (conn03, RC12-X03): our WebSocket ping interval on the Access route. Under the edge's own ~54 s ping, well
         * under Cloudflare's ~100 s WebSocket idle limit and common NAT idle timers.
         */
        const val CLIENT_PING_MS = 25_000L

        /**
         * DNS → TCP → TLS → Upgrade. [url] must be wss:// (or https://). [headers] are sent verbatim after the
         * standard ones. Listener steps: DNS, TCP, TLS, and [upgradeStep] (Started/Ok; on a non-101 answer this
         * throws [NetError.UpgradeRejected] WITHOUT reporting Failed — the caller classifies it, e.g. core.cf).
         */
        fun connect(
            url: URI,
            headers: List<Pair<String, String>>,
            timeouts: Timeouts,
            listener: RouteListener? = null,
            upgradeStep: RouteStep = RouteStep.ACCESS,
            /** null = always direct. Default: the platform's proxy setting (HTTP CONNECT). */
            proxySelector: java.net.ProxySelector? = java.net.ProxySelector.getDefault(),
            /** 0.3 (conn03): our own WebSocket ping interval (0 = off). */
            pingIntervalMs: Long = CLIENT_PING_MS,
        ): WebSocketTransport {
            val scheme = (url.scheme ?: "").lowercase()
            require(scheme == "wss" || scheme == "https") { "WebSocket URL must be wss:// (got $scheme)" }
            val host = url.host ?: throw IllegalArgumentException("WebSocket URL has no host")
            val port = if (url.port > 0) url.port else 443
            val clock = StepClock(listener)
            val proxy = Dialer.httpsProxyFor(host, port, proxySelector)
            val plain = if (proxy != null) Dialer.dialViaHttpProxy(proxy, host, port, timeouts, clock) else Dialer.dial(host, port, timeouts, clock)
            val tls: SSLSocket = Dialer.tls(plain, host, port, timeouts, clock)
            val target = (url.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (url.rawQuery?.let { "?$it" } ?: "")
            return upgrade(tls, host, port, 443, target, headers, timeouts, clock, upgradeStep, "wss $host" + if (port != 443) ":$port" else "",
                pingIntervalMs = pingIntervalMs)
        }

        /** The Upgrade on an already connected (and, in production, TLS) socket. Internal: unit tests drive it over plain TCP. */
        internal fun upgrade(
            socket: Socket,
            host: String,
            port: Int,
            defaultPort: Int,
            target: String,
            headers: List<Pair<String, String>>,
            timeouts: Timeouts,
            clock: StepClock,
            upgradeStep: RouteStep,
            description: String,
            random: SecureRandom = SecureRandom(),
            maxFramePayload: Int = WsWriter.DEFAULT_MAX_FRAME,
            /** 0.3 (conn03): our own WebSocket ping interval (0 = off, the default for unit tests). */
            pingIntervalMs: Long = 0,
        ): WebSocketTransport {
            clock.start(upgradeStep)
            try {
                socket.soTimeout = timeouts.handshakeMs
                val keyBytes = ByteArray(16).also { random.nextBytes(it) }
                val key = Base64.getEncoder().encodeToString(keyBytes)
                val req = StringBuilder()
                req.append("GET ").append(target).append(" HTTP/1.1\r\n")
                req.append("Host: ").append(if (port == defaultPort) host else "$host:$port").append("\r\n")
                req.append("Upgrade: websocket\r\n")
                req.append("Connection: Upgrade\r\n")
                req.append("Sec-WebSocket-Key: ").append(key).append("\r\n")
                req.append("Sec-WebSocket-Version: 13\r\n")
                for ((n, v) in headers) {
                    require(n.isNotEmpty() && n.none { it == '\r' || it == '\n' || it == ':' || it == ' ' }) { "bad header name" }
                    require(v.none { it == '\r' || it == '\n' }) { "bad header value for $n" }
                    req.append(n).append(": ").append(v).append("\r\n")
                }
                req.append("\r\n")
                val out = socket.getOutputStream()
                out.write(req.toString().toByteArray(Charsets.UTF_8))
                out.flush()

                val reader = WsReader(socket.getInputStream())
                val headText = reader.readHttpHead()
                val head = parseHead(headText)
                if (head.status != 101) {
                    val body = try {
                        reader.readBodySnippet(head.header("content-length")?.trim()?.toLongOrNull(), 4096, socket)
                    } catch (_: IOException) {
                        ByteArray(0)
                    }
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    throw NetError.UpgradeRejected(host, head.copy(bodySnippet = String(body, Charsets.UTF_8)))
                }
                if (!head.header("upgrade").orEmpty().trim().equals("websocket", ignoreCase = true) ||
                    head.headerValues("connection").none { v -> v.split(',').any { it.trim().equals("upgrade", true) } }
                ) throw NetError.WebSocketProtocol("bad upgrade response headers")
                val expect = acceptFor(key)
                if (head.header("sec-websocket-accept")?.trim() != expect) throw NetError.WebSocketProtocol("bad Sec-WebSocket-Accept")
                socket.soTimeout = 0
                val writer = WsWriter(out, random, maxFramePayload)
                reader.controlSink = writer
                clock.ok(upgradeStep, "HTTP 101")
                return WebSocketTransport(socket, reader, writer, head, description, pingIntervalMs)
            } catch (e: NetError.UpgradeRejected) {
                throw e
            } catch (e: ConnectError) {
                closeQuietly(socket)
                throw clock.fail(upgradeStep, e)
            } catch (e: SocketTimeoutException) {
                closeQuietly(socket)
                throw clock.fail(upgradeStep, NetError.TimedOut(upgradeStep, clock.elapsedMs(), e))
            } catch (e: IOException) {
                closeQuietly(socket)
                throw clock.fail(upgradeStep, NetError.ConnectionLost(upgradeStep, e))
            }
        }

        fun acceptFor(key: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.US_ASCII)))

        internal fun parseHead(text: String): HttpHead {
            val lines = text.split("\r\n")
            val status = lines.firstOrNull() ?: throw NetError.WebSocketProtocol("empty HTTP response")
            val parts = status.split(' ', limit = 3)
            if (parts.size < 2 || !parts[0].startsWith("HTTP/")) throw NetError.WebSocketProtocol("not an HTTP response")
            val code = parts[1].toIntOrNull() ?: throw NetError.WebSocketProtocol("bad HTTP status")
            val hs = ArrayList<Pair<String, String>>()
            for (l in lines.drop(1)) {
                if (l.isEmpty()) continue
                val i = l.indexOf(':')
                if (i <= 0) continue
                hs.add(l.substring(0, i).trim() to l.substring(i + 1).trim())
            }
            return HttpHead(code, parts.getOrElse(2) { "" }, hs)
        }

        private fun closeQuietly(s: Socket) {
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }
}

/** Receives control frames from the reader (implemented by the writer: pong + close echo). */
internal interface WsControlSink {
    fun onPing(payload: ByteArray)
    fun onPeerClose(code: Int?, payload: ByteArray)
}

/**
 * Frame parser over the raw stream. Resumable: a SocketTimeoutException from the raw stream leaves all state
 * intact (a header is consumed only once it is complete; payload bytes only when copied out).
 */
internal class WsReader(private val raw: InputStream, bufSize: Int = 64 * 1024) {
    private val buf = ByteArray(bufSize)
    private var pos = 0
    private var end = 0
    private var remaining = 0L
    private var inMessage = false
    private val lock = Any()

    @Volatile
    var controlSink: WsControlSink? = null

    @Volatile
    var closeCode: Int? = null
        private set

    // Gap-9 diagnostics (reader thread writes, anyone reads).
    private val openedNanos = System.nanoTime()

    @Volatile
    var pings = 0
        private set

    @Volatile
    var lastPingNanos = 0L
        private set

    @Volatile
    var maxPingGapMs = 0L
        private set

    /** 0.3 (conn03): pongs to OUR pings ([WsWriter.sendPing]: 8-byte send time) and the newest round trip (-1 = none). */
    @Volatile
    var pongs = 0
        private set

    @Volatile
    var lastRttMs = -1L
        private set

    /** 0.3 (conn03): the peer's close reason text (UTF-8 after the code, ≤ 123 bytes), null if none. */
    @Volatile
    var closeReason: String? = null
        private set

    private var eof = false

    /** Lock-free hint (a reader may be blocked holding the lock); may under-report, never over-reports by much. */
    fun available(): Int {
        val r = remaining
        val a = end - pos
        return if (r > 0 && a > 0) minOf(r, a.toLong()).toInt() else 0
    }

    /** Reads the HTTP response head (up to and excluding CRLFCRLF). */
    fun readHttpHead(max: Int = 16 * 1024): String = synchronized(lock) {
        var scanFrom = pos
        while (true) {
            var i = scanFrom
            while (i + 3 < end) {
                if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte() &&
                    buf[i + 2] == '\r'.code.toByte() && buf[i + 3] == '\n'.code.toByte()
                ) {
                    val s = String(buf, pos, i - pos, Charsets.ISO_8859_1)
                    pos = i + 4
                    return s
                }
                i++
            }
            scanFrom = maxOf(pos, end - 3)
            if (end - pos >= max) throw NetError.WebSocketProtocol("HTTP response head too large")
            if (!fillMore()) throw EOFException("connection closed during the HTTP upgrade")
        }
        @Suppress("UNREACHABLE_CODE") ""
    }

    /** Best effort: up to [max] body bytes of a non-101 answer, waiting at most ~2 s. */
    fun readBodySnippet(contentLength: Long?, max: Int, socket: Socket): ByteArray = synchronized(lock) {
        val want = minOf(contentLength ?: max.toLong(), max.toLong()).toInt()
        val old = socket.soTimeout
        socket.soTimeout = 2000
        try {
            while (end - pos < want) {
                if (!fillMore()) break
            }
        } catch (_: SocketTimeoutException) {
        } finally {
            try {
                socket.soTimeout = old
            } catch (_: IOException) {
            }
        }
        val n = minOf(want, end - pos)
        val out = buf.copyOfRange(pos, pos + n)
        pos += n
        return out
    }

    /** Payload bytes of data frames, as one stream. -1 after a close frame or a dropped connection at a frame boundary. */
    fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        synchronized(lock) {
            while (true) {
                if (eof) return -1
                if (remaining > 0) {
                    if (end == pos && !fillMore()) throw EOFException("connection closed in the middle of a WebSocket frame")
                    val n = minOf(len.toLong(), remaining, (end - pos).toLong()).toInt()
                    System.arraycopy(buf, pos, b, off, n)
                    pos += n
                    remaining -= n
                    return n
                }
                if (!fill(2)) {
                    if (end > pos) throw EOFException("connection closed in the middle of a WebSocket frame")
                    eof = true
                    closeCode = 1006
                    return -1
                }
                val b0 = buf[pos].toInt() and 0xff
                val b1 = buf[pos + 1].toInt() and 0xff
                val fin = b0 and 0x80 != 0
                if (b0 and 0x70 != 0) protocol("reserved bits set")
                val opcode = b0 and 0x0f
                if (b1 and 0x80 != 0) protocol("server frames must not be masked")
                val l7 = b1 and 0x7f
                val hlen = 2 + when (l7) {
                    126 -> 2
                    127 -> 8
                    else -> 0
                }
                if (!fill(hlen)) throw EOFException("connection closed in a WebSocket frame header")
                var plen: Long = when (l7) {
                    126 -> ((buf[pos + 2].toLong() and 0xff) shl 8) or (buf[pos + 3].toLong() and 0xff)
                    127 -> {
                        var v = 0L
                        for (k in 0 until 8) v = (v shl 8) or (buf[pos + 2 + k].toLong() and 0xff)
                        if (v < 0) protocol("frame too long")
                        v
                    }
                    else -> l7.toLong()
                }
                if (opcode >= 8) {
                    if (!fin) protocol("fragmented control frame")
                    if (plen > 125) protocol("control frame too long")
                    val total = hlen + plen.toInt()
                    if (!fill(total)) throw EOFException("connection closed in a WebSocket control frame")
                    val payload = buf.copyOfRange(pos + hlen, pos + total)
                    pos += total
                    compactIfEmpty()
                    when (opcode) {
                        0x9 -> {
                            val now = System.nanoTime()
                            val gap = (now - (if (pings == 0) openedNanos else lastPingNanos)) / 1_000_000
                            if (gap > maxPingGapMs) maxPingGapMs = gap
                            lastPingNanos = now
                            pings++
                            controlSink?.onPing(payload)
                        }
                        0xA -> {
                            // 0.3 (conn03): an answer to our ping carries its 8-byte send time; an unsolicited pong (RFC
                            // 6455 §5.5.3 allows them) or another payload counts but gives no round trip.
                            pongs++
                            if (payload.size == 8) {
                                var sent = 0L
                                for (k in 0 until 8) sent = (sent shl 8) or (payload[k].toLong() and 0xff)
                                val rtt = (System.nanoTime() - sent) / 1_000_000
                                if (rtt in 0..600_000) lastRttMs = rtt
                            }
                        }
                        0x8 -> {
                            val code = if (payload.size >= 2) ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff) else null
                            if (payload.size == 1) protocol("bad close frame")
                            if (payload.size > 2) closeReason = String(payload, 2, payload.size - 2, Charsets.UTF_8)
                            closeCode = code ?: 1005
                            eof = true
                            controlSink?.onPeerClose(code, payload)
                            return -1
                        }
                        else -> protocol("reserved control opcode $opcode")
                    }
                    continue
                }
                when (opcode) {
                    0x0 -> if (!inMessage) protocol("continuation without a message")
                    0x1, 0x2 -> if (inMessage) protocol("new message inside a fragmented message")
                    else -> protocol("reserved data opcode $opcode")
                }
                inMessage = !fin
                pos += hlen
                compactIfEmpty()
                remaining = plen
                // zero-length frames loop around
            }
        }
        @Suppress("UNREACHABLE_CODE")
        return -1
    }

    private fun protocol(why: String): Nothing {
        eof = true
        closeCode = 1002
        throw NetError.WebSocketProtocol(why)
    }

    private fun compactIfEmpty() {
        if (pos == end) {
            pos = 0
            end = 0
        }
    }

    /** Ensures [n] buffered bytes; false on EOF before that. Exceptions (incl. timeouts) leave state intact. */
    private fun fill(n: Int): Boolean {
        while (end - pos < n) {
            if (!fillMore()) return false
        }
        return true
    }

    private fun fillMore(): Boolean {
        if (pos > 0 && (end == buf.size || pos == end)) {
            System.arraycopy(buf, pos, buf, 0, end - pos)
            end -= pos
            pos = 0
        }
        if (end == buf.size) throw IllegalStateException("WebSocket read buffer full")
        val r = raw.read(buf, end, buf.size - end)
        if (r < 0) return false
        end += r
        return true
    }
}

/** Frame writer: masks every frame (fresh SecureRandom key), fragments writes above [maxFramePayload]. Thread-safe. */
internal class WsWriter(
    private val raw: OutputStream,
    private val random: SecureRandom,
    private val maxFramePayload: Int = DEFAULT_MAX_FRAME,
) : WsControlSink {
    private val lock = ReentrantLock()
    private var scratch = ByteArray(16 * 1024 + 14)
    private val mask = ByteArray(4)

    @Volatile
    private var closeSent = false

    /** 0.3 (conn03): our pings written / skipped because the writer was busy ([sendPing]). */
    @Volatile
    var pingsSent = 0
        private set

    @Volatile
    var pingsSkipped = 0
        private set

    /**
     * 0.3 (conn03, RC12-X03): one ping frame with [sentNanos] as its 8-byte payload (the pong echoes it: round trip).
     * Never waits: a writer busy with data (or a close) right now = this tick is skipped. [PING_SENT], [PING_SKIPPED],
     * [PING_FAILED] (write error: the socket is gone; the reader reports the end).
     */
    fun sendPing(sentNanos: Long): Int {
        if (closeSent || !lock.tryLock()) { pingsSkipped++; return PING_SKIPPED }
        try {
            if (closeSent) { pingsSkipped++; return PING_SKIPPED }
            val p = ByteArray(8)
            for (k in 0 until 8) p[k] = (sentNanos shr (56 - 8 * k)).toByte()
            writeFrameLocked(true, 0x9, p, 0, 8)
            raw.flush()
            pingsSent++
            return PING_SENT
        } catch (_: IOException) {
            return PING_FAILED
        } finally {
            lock.unlock()
        }
    }

    fun writeData(b: ByteArray, off: Int, len: Int) {
        if (len == 0) return
        lock.lock()
        try {
            if (closeSent) throw IOException("WebSocket is closing")
            var o = off
            var left = len
            var first = true
            while (left > 0) {
                val n = minOf(left, maxFramePayload)
                left -= n
                writeFrameLocked(left == 0, if (first) 0x2 else 0x0, b, o, n)
                o += n
                first = false
            }
        } finally {
            lock.unlock()
        }
    }

    fun flush() {
        lock.lock()
        try {
            raw.flush()
        } finally {
            lock.unlock()
        }
    }

    override fun onPing(payload: ByteArray) {
        lock.lock()
        try {
            if (closeSent) return
            writeFrameLocked(true, 0xA, payload, 0, payload.size)
            raw.flush()
        } catch (_: IOException) {
        } finally {
            lock.unlock()
        }
    }

    override fun onPeerClose(code: Int?, payload: ByteArray) {
        // Echo the close (RFC 6455 §5.5.1) unless we already sent ours.
        lock.lock()
        try {
            if (closeSent) return
            closeSent = true
            val echo = if (code != null) byteArrayOf((code shr 8).toByte(), code.toByte()) else ByteArray(0)
            writeFrameLocked(true, 0x8, echo, 0, echo.size)
            raw.flush()
        } catch (_: IOException) {
        } finally {
            lock.unlock()
        }
    }

    /**
     * Best effort: only if no other write holds the lock within 200 ms (never hang a close on a stuck peer).
     * Safe on an interrupted thread: the interrupt flag is cleared for the lock wait and restored afterwards
     * (a thrown InterruptedException here once skipped SshSession's disconnect callbacks on every Access route).
     */
    fun tryClose(code: Int, reason: String) {
        val interrupted = Thread.interrupted()
        try {
            if (!lock.tryLock(200, TimeUnit.MILLISECONDS)) return
            try {
                if (closeSent) return
                closeSent = true
                val r = reason.toByteArray(Charsets.UTF_8).let { if (it.size > 123) it.copyOf(123) else it }
                val p = ByteArray(2 + r.size)
                p[0] = (code shr 8).toByte()
                p[1] = code.toByte()
                System.arraycopy(r, 0, p, 2, r.size)
                writeFrameLocked(true, 0x8, p, 0, p.size)
                raw.flush()
            } catch (_: IOException) {
            } finally {
                lock.unlock()
            }
        } catch (_: InterruptedException) {
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun writeFrameLocked(fin: Boolean, opcode: Int, b: ByteArray, off: Int, len: Int) {
        val hlen = 2 + (if (len <= 125) 0 else if (len <= 0xffff) 2 else 8) + 4
        val total = hlen + len
        if (scratch.size < total) scratch = ByteArray(maxOf(total, scratch.size * 2))
        val f = scratch
        f[0] = ((if (fin) 0x80 else 0) or opcode).toByte()
        var p: Int
        when {
            len <= 125 -> {
                f[1] = (0x80 or len).toByte(); p = 2
            }
            len <= 0xffff -> {
                f[1] = (0x80 or 126).toByte(); f[2] = (len shr 8).toByte(); f[3] = len.toByte(); p = 4
            }
            else -> {
                f[1] = (0x80 or 127).toByte()
                val l = len.toLong()
                for (k in 0 until 8) f[2 + k] = (l shr (56 - 8 * k)).toByte()
                p = 10
            }
        }
        random.nextBytes(mask)
        System.arraycopy(mask, 0, f, p, 4)
        p += 4
        for (i in 0 until len) f[p + i] = (b[off + i].toInt() xor mask[i and 3].toInt()).toByte()
        raw.write(f, 0, total)
    }

    companion object {
        /** SSH packets are ≤ 35 KB; larger single writes are fragmented. */
        const val DEFAULT_MAX_FRAME = 64 * 1024

        const val PING_SENT = 0
        const val PING_SKIPPED = 1
        const val PING_FAILED = 2
    }
}
