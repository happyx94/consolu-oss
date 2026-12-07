package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.net.HttpHead
import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepClock
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.WebSocketTransport
import com.lulabs.consolu.core.net.WsWriter
import com.lulabs.consolu.core.ssh.SshSession
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Base64

/**
 * Lane net unit tests (no network beyond loopback). Run: tools/net_unit.sh (on a build host).
 * Usage: NetUnitMainKt [filter-substring] [vectors-dir]
 */
fun main(args: Array<String>) {
    T.setFilter(args.getOrNull(0)?.takeIf { it.isNotEmpty() && it != "-" })
    val vectors = args.getOrNull(1) ?: "test/jvm/net/vectors"
    println("== lane net unit tests on ${InetAddress.getLocalHost().hostName} java ${System.getProperty("java.version")}")
    wsTests()
    proxyTests()
    cfTests(vectors)
    sshTests()
    channelCloseTests() // fix10b-core: RC9-E15 / RC9-E16 (ChannelCloseTests.kt)
    endTriggerTests() // fix12-conn: RC10-E01 SshSession.endTrigger (EndTriggerTests.kt)
    kbdAbortTests() // fix13-auth: RC11-R02 no empty keyboard-interactive answer on cancel (KbdAbortTests.kt)
    wsPingTests() // 0.3 conn03: RC12-X03 our own WebSocket ping + close reason (WsPingTests.kt)
    edgeColoTests() // 0.4 net04: drops04 F2 edge colo per connection (EdgeColoTests.kt)
    resetTests() // 1.0 fix46b: F43b-3 / O43c-1 reset, EOF or WebSocket close in the handshake / user auth = a drop (ResetTests.kt)
    tlsClassifyTests() // 1.2.6 fix59: classifyTls INTERRUPTED vs HANDSHAKE (TlsClassifyTests.kt)
    netCodesTests() // 1.2.7 fix60: NIT-A read-error narrowing + NIT-D NetCodes.of (TlsClassifyTests.kt)
    println("== RESULT pass=${T.pass} fail=${T.fail}")
    for (f in T.failures) println("   FAILED: $f")
    kotlin.system.exitProcess(if (T.fail == 0) 0 else 1)
}

/** Client side of a loopback WebSocket: TCP connect to [server], then WebSocketTransport.upgrade (TLS is skipped in unit tests). */
fun wsClient(
    server: OneShotServer,
    headers: List<Pair<String, String>> = emptyList(),
    maxFrame: Int = WsWriter.DEFAULT_MAX_FRAME,
    steps: MutableList<String>? = null,
): WebSocketTransport {
    val s = Socket()
    s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
    val clock = StepClock(RouteListener { step, r -> steps?.add("$step:${r.javaClass.simpleName}") })
    return WebSocketTransport.upgrade(
        s, "test.example", server.port, 443, "/", headers, Timeouts(5000, 5000), clock, RouteStep.ACCESS,
        "wss test", SecureRandom(), maxFrame,
    )
}

fun readAll(t: WebSocketTransport, n: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val b = ByteArray(8192)
    while (out.size() < n) {
        val r = t.input.read(b, 0, minOf(b.size, n - out.size()))
        if (r < 0) throw java.io.EOFException("eof after ${out.size()} of $n")
        out.write(b, 0, r)
    }
    return out.toByteArray()
}

fun wsTests() {
    T.check("ws.handshake.request+101") {
        var req = ""
        OneShotServer { s -> req = WsServer.handshake(s); s.getInputStream().read() }.use { srv ->
            val steps = ArrayList<String>()
            val t = wsClient(srv, listOf("Cf-Access-Client-Id" to "id-123", "User-Agent" to "Consolu/test"), steps = steps)
            expectEq(101, t.response.status, "status")
            t.close()
            srv.join()
            val lines = req.split("\r\n")
            expectEq("GET / HTTP/1.1", lines[0], "request line")
            expectEq("test.example:${srv.port}", WsServer.header(req, "Host"), "Host (non-default port)")
            expectEq("websocket", WsServer.header(req, "Upgrade"))
            expectEq("Upgrade", WsServer.header(req, "Connection"))
            expectEq("13", WsServer.header(req, "Sec-WebSocket-Version"))
            expectEq(16, Base64.getDecoder().decode(WsServer.header(req, "Sec-WebSocket-Key")).size, "key bytes")
            expectEq("id-123", WsServer.header(req, "Cf-Access-Client-Id"))
            expectEq(listOf("ACCESS:Started", "ACCESS:Ok"), steps, "steps")
        }
    }
    T.check("ws.accept.rfc6455-sample") {
        // RFC 6455 §1.3 example.
        expectEq("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocketTransport.acceptFor("dGhlIHNhbXBsZSBub25jZQ=="))
    }
    T.check("ws.accept.bad-key-rejected") {
        OneShotServer { s -> val r = WsServer.readHttpRequest(s.getInputStream()); WsServer.accept101(s, r, acceptOverride = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=") }.use { srv ->
            val steps = ArrayList<String>()
            expectThrows<NetError.WebSocketProtocol> { wsClient(srv, steps = steps) }
            expectEq(listOf("ACCESS:Started", "ACCESS:Failed"), steps, "steps")
        }
    }
    T.check("ws.non101.upgrade-rejected-with-body") {
        OneShotServer { s ->
            WsServer.readHttpRequest(s.getInputStream())
            s.getOutputStream().write(
                ("HTTP/1.1 302 Found\r\nLocation: https://team.cloudflareaccess.com/cdn-cgi/access/login/h?kid=abc\r\n" +
                    "CF-RAY: 8f00-FRA\r\nContent-Length: 5\r\n\r\nhello").toByteArray(),
            )
            s.getOutputStream().flush()
        }.use { srv ->
            val steps = ArrayList<String>()
            val e = expectThrows<NetError.UpgradeRejected> { wsClient(srv, steps = steps) }
            expectEq(302, e.response.status)
            expectEq("8f00-FRA", e.response.header("cf-ray"))
            expect(e.response.header("LOCATION")!!.contains("/cdn-cgi/access/login/")) { "location" }
            expectEq("hello", e.response.bodySnippet, "body")
            expectEq(listOf("ACCESS:Started"), steps, "no Failed step (caller classifies)")
        }
    }
    T.check("ws.server-frames.length-boundaries") {
        val sizes = listOf(0, 1, 125, 126, 127, 65535, 65536, 70000)
        val all = ByteArrayOutputStream()
        val frames = sizes.mapIndexed { i, n -> pattern(n, i).also { all.write(it) }.let { WsServer.frame(true, 2, it) } }
        OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, *frames.toTypedArray()); s.getInputStream().read() }.use { srv ->
            val t = wsClient(srv)
            val got = readAll(t, all.size())
            expect(got.contentEquals(all.toByteArray())) { "payload mismatch" }
            t.close(); srv.join()
        }
    }
    T.check("ws.client-frames.masked+fragmented") {
        val writes = listOf(1, 125, 126, 65535, 65536, 65537, 140000)
        val got = ArrayList<WsServer.Frame>()
        OneShotServer { s ->
            WsServer.handshake(s)
            val inp = s.getInputStream()
            var expectedFrames = writes.sumOf { (it + 65535) / 65536 }
            while (expectedFrames-- > 0) got.add(WsServer.readFrame(inp))
        }.use { srv ->
            val t = wsClient(srv)
            for ((i, n) in writes.withIndex()) t.output.write(pattern(n, 100 + i))
            t.output.flush()
            srv.join()
            var k = 0
            for ((i, n) in writes.withIndex()) {
                val want = pattern(n, 100 + i)
                val parts = (n + 65535) / 65536
                val buf = ByteArrayOutputStream()
                for (p in 0 until parts) {
                    val f = got[k++]
                    expect(f.masked) { "client frame must be masked" }
                    expectEq(if (p == 0) 2 else 0, f.opcode, "opcode write#$i part#$p")
                    expectEq(p == parts - 1, f.fin, "fin write#$i part#$p")
                    expect(f.payload.size <= 65536) { "fragment too big" }
                    buf.write(f.payload)
                }
                expect(buf.toByteArray().contentEquals(want)) { "write#$i ($n B) unmasked payload mismatch" }
            }
            t.close()
        }
    }
    T.check("ws.mask-keys-vary") {
        val keys = HashSet<String>()
        OneShotServer { s -> WsServer.handshake(s); repeat(8) { keys.add(WsServer.readFrame(s.getInputStream()).mask!!.hex()) } }.use { srv ->
            val t = wsClient(srv)
            repeat(8) { t.output.write(byteArrayOf(1, 2, 3)) }
            srv.join(); t.close()
            expect(keys.size >= 7) { "mask keys repeat: ${keys.size}/8 distinct" }
        }
    }
    T.check("ws.fragmented-message+interleaved-ping→pong") {
        var pong: WsServer.Frame? = null
        OneShotServer { s ->
            WsServer.handshake(s)
            WsServer.send(
                s,
                WsServer.frame(false, 2, "abc".toByteArray()),
                WsServer.frame(false, 0, "def".toByteArray()),
                WsServer.frame(true, 9, "ping!".toByteArray()),
                WsServer.frame(false, 0, ByteArray(0)),
                WsServer.frame(true, 0, "ghi".toByteArray()),
            )
            pong = WsServer.readFrame(s.getInputStream())
        }.use { srv ->
            val t = wsClient(srv)
            expectEq("abcdefghi", String(readAll(t, 9)))
            srv.join()
            val p = pong!!
            expectEq(0xA, p.opcode, "pong opcode"); expect(p.masked) { "pong masked" }; expectEq("ping!", String(p.payload))
            t.close()
        }
    }
    T.check("ws.close.1000-echoed") {
        var echo: WsServer.Frame? = null
        OneShotServer { s ->
            WsServer.handshake(s)
            WsServer.send(s, WsServer.frame(true, 2, "xy".toByteArray()), WsServer.frame(true, 8, byteArrayOf(0x03, 0xE8.toByte(), 'b'.code.toByte(), 'y'.code.toByte(), 'e'.code.toByte())))
            echo = WsServer.readFrame(s.getInputStream())
        }.use { srv ->
            val t = wsClient(srv)
            expectEq("xy", String(readAll(t, 2)))
            expectEq(-1, t.input.read(), "EOF after close")
            expectEq(1000, t.peerCloseCode)
            srv.join()
            expectEq(8, echo!!.opcode); expectEq("03e8", echo!!.payload.hex(), "echoed code")
            expectThrows<java.io.IOException> { t.output.write(byteArrayOf(1)) }
            t.close()
        }
    }
    T.check("ws.close.no-code→1005") {
        OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, WsServer.frame(true, 8, ByteArray(0))); WsServer.readFrame(s.getInputStream()) }.use { srv ->
            val t = wsClient(srv)
            expectEq(-1, t.input.read()); expectEq(1005, t.peerCloseCode); srv.join(); t.close()
        }
    }
    T.check("ws.drop-without-close→1006") {
        OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, WsServer.frame(true, 2, "z".toByteArray())) }.use { srv ->
            val t = wsClient(srv)
            expectEq('z'.code, t.input.read())
            srv.join()
            expectEq(-1, t.input.read()); expectEq(1006, t.peerCloseCode); t.close()
        }
    }
    // fix4-rf F4-SHOULD-1: the close code is part of the StreamTransport interface (no cast), wrappers forward it, and
    // SshSession's end reason is built from it. 1011 = the edge's "internal error" close, as Cloudflare sends it.
    T.check("ws.close-1011.via-StreamTransport+forwarding-wrapper→\"WebSocket close 1011\"") {
        OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, WsServer.frame(true, 8, byteArrayOf(0x03, 0xF3.toByte()))); WsServer.readFrame(s.getInputStream()) }.use { srv ->
            val ws = wsClient(srv)
            val st: StreamTransport = ws
            val wrapped: StreamTransport = object : StreamTransport by st {} // Kotlin delegation forwards the default member too
            expectEq(null, st.peerCloseCode, "open → null")
            expectEq(-1, st.input.read(), "EOF after the close frame")
            srv.join()
            expectEq(1011, st.peerCloseCode, "interface")
            expectEq(1011, wrapped.peerCloseCode, "delegating wrapper")
            expectEq("WebSocket close 1011", SshSession.peerCloseReason(wrapped.peerCloseCode))
            ws.close()
        }
    }
    T.check("ssh.peer-close-reason.mapping(1000/1005/null→none)") {
        expectEq(null, SshSession.peerCloseReason(null), "TCP / open")
        expectEq(null, SshSession.peerCloseReason(1000), "normal close")
        expectEq(null, SshSession.peerCloseReason(1005), "close without code")
        expectEq("WebSocket close 1001", SshSession.peerCloseReason(1001))
        expectEq("WebSocket close 1006", SshSession.peerCloseReason(1006))
        expectEq("WebSocket close 4001", SshSession.peerCloseReason(4001))
        // A plain TCP transport keeps the interface default (no WebSocket → no close code), before and after EOF.
        OneShotServer { s -> s.getOutputStream().write('k'.code); s.getOutputStream().flush() }.use { srv ->
            val t = TcpTransport.factory("127.0.0.1", srv.port).open(Timeouts(5000, 5000), null)
            expectEq(null, t.peerCloseCode, "tcp open")
            expectEq('k'.code, t.input.read()); srv.join()
            expectEq(-1, t.input.read(), "tcp EOF")
            expectEq(null, t.peerCloseCode, "tcp after EOF")
            t.close()
        }
    }
    T.check("ws.drop-mid-frame→EOFException") {
        OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, WsServer.frame(true, 2, ByteArray(10)).copyOf(6)) }.use { srv ->
            val t = wsClient(srv)
            expectEq(4, readAllAvailable(t, 4).size)
            srv.join()
            expectThrows<java.io.EOFException> { t.input.read(ByteArray(10), 0, 10) }
            t.close()
        }
    }
    data class Bad(val name: String, val bytes: ByteArray)
    for (bad in listOf(
        Bad("masked-server-frame", WsServer.frame(true, 2, "a".toByteArray(), masked = true)),
        Bad("rsv-bits", WsServer.frame(true, 2, "a".toByteArray(), rsv = 4)),
        Bad("control-too-long", WsServer.frame(true, 9, ByteArray(126))),
        Bad("fragmented-control", WsServer.frame(false, 9, ByteArray(1))),
        Bad("continuation-without-message", WsServer.frame(true, 0, "a".toByteArray())),
        Bad("new-message-inside-fragmented", WsServer.frame(false, 2, "a".toByteArray()) + WsServer.frame(true, 2, "b".toByteArray())),
        Bad("reserved-opcode", WsServer.frame(true, 3, "a".toByteArray())),
        Bad("close-1-byte", WsServer.frame(true, 8, byteArrayOf(3))),
    )) {
        T.check("ws.protocol-error.${bad.name}→1002") {
            OneShotServer { s -> WsServer.handshake(s); WsServer.send(s, bad.bytes); s.getInputStream().read() }.use { srv ->
                val t = wsClient(srv)
                expectThrows<NetError.WebSocketProtocol> { readAll(t, 4) }
                expectEq(1002, t.peerCloseCode)
                t.close(); srv.join()
            }
        }
    }
    T.check("ws.read-timeout-resumes-without-loss") {
        val payload = pattern(300, 9)
        val f = WsServer.frame(true, 2, payload)
        OneShotServer { s ->
            WsServer.handshake(s)
            WsServer.send(s, f.copyOfRange(0, 1)); Thread.sleep(700)            // half a header
            WsServer.send(s, f.copyOfRange(1, 150)); Thread.sleep(700)          // header + part of the payload
            WsServer.send(s, f.copyOfRange(150, f.size))
            s.getInputStream().read()
        }.use { srv ->
            val t = wsClient(srv)
            t.setReadTimeoutMs(250)
            var timeouts = 0
            val out = ByteArrayOutputStream()
            val b = ByteArray(1024)
            while (out.size() < payload.size) {
                try {
                    val n = t.input.read(b, 0, b.size)
                    if (n < 0) throw java.io.EOFException()
                    out.write(b, 0, n)
                } catch (_: SocketTimeoutException) {
                    timeouts++
                }
            }
            expect(timeouts >= 2) { "expected ≥2 timeouts, got $timeouts" }
            expect(out.toByteArray().contentEquals(payload)) { "payload damaged across timeouts" }
            t.close(); srv.join()
        }
    }
    T.check("ws.client-close-sends-1000") {
        var f: WsServer.Frame? = null
        OneShotServer { s -> WsServer.handshake(s); f = WsServer.readFrame(s.getInputStream()) }.use { srv ->
            val t = wsClient(srv)
            t.close(); t.close() // idempotent
            srv.join()
            expectEq(8, f!!.opcode); expectEq("03e8", f!!.payload.hex()); expect(f!!.masked) { "masked" }
        }
    }
    T.check("ws.close-on-interrupted-thread(JSch reader case)") {
        var f: WsServer.Frame? = null
        OneShotServer { s -> WsServer.handshake(s); f = WsServer.readFrame(s.getInputStream()) }.use { srv ->
            val t = wsClient(srv)
            Thread.currentThread().interrupt()
            var threw: Throwable? = null
            try { t.close() } catch (e: Throwable) { threw = e }
            val flag = Thread.interrupted() // also clears it for the following tests
            expectEq(null, threw, "close() must not throw on an interrupted thread")
            expect(flag) { "interrupt flag must be restored" }
            srv.join()
            expectEq(8, f!!.opcode, "close frame still sent"); expectEq("03e8", f!!.payload.hex())
        }
    }
    T.check("ws.header-injection-refused") {
        OneShotServer { s -> try { WsServer.readHttpRequest(s.getInputStream()) } catch (_: Exception) {} }.use { srv ->
            expectThrows<IllegalArgumentException> { wsClient(srv, listOf("X-A" to "v\r\nInjected: 1")) }
        }
    }
    T.check("ws.parseHead") {
        val h = WebSocketTransport.parseHead("HTTP/1.1 530 \r\nServer: cloudflare\r\nSet-Cookie: a=1\r\nset-cookie: b=2\r\n\r\n")
        expectEq(530, h.status); expectEq("cloudflare", h.header("server")); expectEq(listOf("a=1", "b=2"), h.headerValues("Set-Cookie"))
        expectThrows<NetError.WebSocketProtocol> { WebSocketTransport.parseHead("SSH-2.0-OpenSSH_10.3\r\n\r\n") }
    }
    T.check("ws.stepresult-types") {
        expect(StepResult.Started.toString() == "Started" && StepResult.Skipped.toString() == "Skipped") { "toString" }
        expectEq(HttpHead(200, "OK", listOf("A" to "1")).header("a"), "1")
    }
}

fun readAllAvailable(t: WebSocketTransport, n: Int): ByteArray = readAll(t, n)

fun proxyTests() {
    val clock = { StepClock(null) }
    T.check("net.proxy.CONNECT-200-no-overread") {
        var req = ""
        OneShotServer { s ->
            req = WsServer.readHttpRequest(s.getInputStream())
            s.getOutputStream().write("HTTP/1.1 200 Connection established\r\nProxy-Agent: test\r\n\r\nHELLO".toByteArray()); s.getOutputStream().flush()
            s.getInputStream().read()
        }.use { srv ->
            val sock = com.lulabs.consolu.core.net.Dialer.dialViaHttpProxy(InetSocketAddress("127.0.0.1", srv.port), "example.com", 443, Timeouts(3000, 3000), clock())
            expectEq("HELLO", String(readN(sock.getInputStream(), 5)), "tunnel bytes after the 200 head")
            sock.close(); srv.join()
            expectEq("CONNECT example.com:443 HTTP/1.1", req.lines().first().trim())
            expectEq("example.com:443", WsServer.header(req, "Host"))
            expectEq(null, WsServer.header(req, "Proxy-Authorization"), "no auth without an Authenticator")
        }
    }
    T.check("net.proxy.407→ProxyFailed") {
        OneShotServer { s -> WsServer.readHttpRequest(s.getInputStream()); s.getOutputStream().write("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray()); s.getOutputStream().flush() }.use { srv ->
            val e = expectThrows<NetError.ProxyFailed> { com.lulabs.consolu.core.net.Dialer.dialViaHttpProxy(InetSocketAddress("127.0.0.1", srv.port), "example.com", 443, Timeouts(3000, 3000), clock()) }
            expectEq(407, e.status); expectEq("proxy", e.code)
        }
    }
    T.check("net.proxy.basic-auth-from-Authenticator") {
        var req = ""
        java.net.Authenticator.setDefault(object : java.net.Authenticator() {
            override fun getPasswordAuthentication() = if (requestorType == RequestorType.PROXY) java.net.PasswordAuthentication("user1", "pw-test".toCharArray()) else null
        })
        try {
            OneShotServer { s -> req = WsServer.readHttpRequest(s.getInputStream()); s.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); s.getOutputStream().flush(); s.getInputStream().read() }.use { srv ->
                com.lulabs.consolu.core.net.Dialer.dialViaHttpProxy(InetSocketAddress("127.0.0.1", srv.port), "h.example", 8443, Timeouts(3000, 3000), clock()).close()
                srv.join()
                expectEq("Basic " + Base64.getEncoder().encodeToString("user1:pw-test".toByteArray()), WsServer.header(req, "Proxy-Authorization"))
            }
        } finally {
            java.net.Authenticator.setDefault(null)
        }
    }
    T.check("net.proxy.selector-picks-HTTP-proxy") {
        val sel = object : java.net.ProxySelector() {
            override fun select(uri: java.net.URI?) = listOf(java.net.Proxy(java.net.Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.test", 3128)))
            override fun connectFailed(uri: java.net.URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) {}
        }
        expectEq("proxy.test:3128", com.lulabs.consolu.core.net.Dialer.httpsProxyFor("h", 443, sel)?.let { "${it.hostString}:${it.port}" })
        expectEq(null, com.lulabs.consolu.core.net.Dialer.httpsProxyFor("h", 443, null))
        val direct = object : java.net.ProxySelector() {
            override fun select(uri: java.net.URI?) = listOf(java.net.Proxy.NO_PROXY)
            override fun connectFailed(uri: java.net.URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) {}
        }
        expectEq(null, com.lulabs.consolu.core.net.Dialer.httpsProxyFor("h", 443, direct))
    }
}
