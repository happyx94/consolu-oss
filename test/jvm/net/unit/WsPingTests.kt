package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepClock
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.WebSocketTransport
import com.lulabs.consolu.core.net.WsWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 0.3 (lane conn03, RC12-X03): our own WebSocket ping on the Access route — interval, pong round trip, never inside a data
 * frame, stops with the transport, skipped (never waiting) while the writer is busy; the peer's close reason text.
 */
private fun wsPingClient(server: OneShotServer, pingMs: Long): WebSocketTransport {
    val s = Socket()
    s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
    return WebSocketTransport.upgrade(
        s, "test.example", server.port, 443, "/", emptyList(), Timeouts(5000, 5000), StepClock(null), RouteStep.ACCESS,
        "wss test", SecureRandom(), WsWriter.DEFAULT_MAX_FRAME, pingIntervalMs = pingMs,
    )
}

private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
    val end = System.nanoTime() + ms * 1_000_000
    while (System.nanoTime() < end) {
        if (cond()) return true
        Thread.sleep(10)
    }
    return cond()
}

private fun livePingThreads(): Int = Thread.getAllStackTraces().keys.count { it.name == "consolu-ws-ping" && it.isAlive }

fun wsPingTests() {
    T.check("ws.ping.client-pings-on-interval+pong-round-trip") {
        val pings = ArrayList<WsServer.Frame>()
        OneShotServer { s ->
            WsServer.handshake(s)
            while (pings.size < 3) {
                val f = WsServer.readFrame(s.getInputStream())
                if (f.opcode == 9) {
                    synchronized(pings) { pings.add(f) }
                    WsServer.send(s, WsServer.frame(true, 0xA, f.payload)) // RFC 6455: the pong echoes the ping's payload
                }
            }
            s.getInputStream().read() // until the client closes
        }.use { srv ->
            val t0 = System.nanoTime()
            val t = wsPingClient(srv, 100)
            // Pongs are parsed by whoever reads (SshSession's reader thread in the app): a background read here.
            Thread { try { t.input.read() } catch (_: IOException) {} }.apply { isDaemon = true; start() }
            expect(waitFor(5_000) { t.pingStats.pongs >= 3 }) { "pongs=${t.pingStats.pongs} sent=${t.pingStats.sent}" }
            val elapsed = (System.nanoTime() - t0) / 1_000_000
            val st = t.pingStats
            expect(st.sent >= 3) { "sent=${st.sent}" }
            expect(st.lastRttMs in 0..2_000) { "rtt=${st.lastRttMs}" }
            expect(elapsed >= 250) { "3 pings at 100 ms came after only ${elapsed} ms" }
            for (f in pings) {
                expect(f.masked) { "client ping not masked" }
                expectEq(8, f.payload.size, "ping payload = 8-byte send time")
                expect(f.fin) { "ping fragmented" }
            }
            t.close()
            srv.join()
        }
    }
    T.check("ws.ping.off-when-interval-0") {
        var timedOut = false
        OneShotServer { s ->
            WsServer.handshake(s)
            s.soTimeout = 600
            try { WsServer.readFrame(s.getInputStream()) } catch (_: SocketTimeoutException) { timedOut = true }
        }.use { srv ->
            val t = wsPingClient(srv, 0)
            srv.join()
            expect(timedOut) { "a frame arrived with pings off" }
            expectEq(0, t.pingStats.sent, "sent")
            t.close()
        }
    }
    T.check("ws.ping.never-inside-a-data-frame(200 writes, 20 ms pings)") {
        val data = ByteArrayOutputStream()
        var pings = 0
        var bad = ""
        val total = 200 * 1000
        OneShotServer { s ->
            WsServer.handshake(s)
            var inMsg = false
            while (data.size() < total) {
                val f = WsServer.readFrame(s.getInputStream())
                when (f.opcode) {
                    9 -> pings++
                    2 -> { if (inMsg) bad = "new message inside a message"; data.write(f.payload); inMsg = !f.fin }
                    0 -> { if (!inMsg) bad = "continuation outside a message"; data.write(f.payload); inMsg = !f.fin }
                    else -> bad = "opcode ${f.opcode}"
                }
            }
        }.use { srv ->
            val t = wsPingClient(srv, 20)
            val p = pattern(total)
            for (i in 0 until 200) {
                t.output.write(p, i * 1000, 1000)
                if (i % 20 == 0) Thread.sleep(25)
            }
            t.output.flush()
            srv.join()
            expectEq("", bad, "frame order")
            expect(data.toByteArray().contentEquals(p)) { "data corrupted (${data.size()} bytes)" }
            expect(pings >= 1) { "no ping among the data (sent=${t.pingStats.sent})" }
            t.close()
        }
    }
    T.check("ws.ping.stops-with-the-transport") {
        OneShotServer { s -> WsServer.handshake(s); try { while (true) WsServer.readFrame(s.getInputStream()) } catch (_: Exception) {} }.use { srv ->
            val t = wsPingClient(srv, 50)
            expect(waitFor(3_000) { t.pingStats.sent >= 2 }) { "sent=${t.pingStats.sent}" }
            t.close()
            val atClose = t.pingStats.sent
            Thread.sleep(250)
            expectEq(atClose, t.pingStats.sent, "pings after close")
            expect(waitFor(2_000) { livePingThreads() == 0 }) { "ping threads alive: ${livePingThreads()}" }
            srv.join()
        }
    }
    T.check("ws.ping.skipped-not-waiting-while-the-writer-is-busy+failed-on-dead-socket") {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocking = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len > 20) { entered.countDown(); release.await(5, TimeUnit.SECONDS) } // the data frame blocks
            }
        }
        val w = WsWriter(blocking, SecureRandom())
        val writerThread = Thread { w.writeData(ByteArray(100), 0, 100) }.apply { isDaemon = true; start() }
        expect(entered.await(3, TimeUnit.SECONDS)) { "data write never started" }
        val t0 = System.nanoTime()
        expectEq(WsWriter.PING_SKIPPED, w.sendPing(System.nanoTime()), "busy writer → skipped")
        expect((System.nanoTime() - t0) / 1_000_000 < 100) { "sendPing waited for the writer" }
        release.countDown()
        writerThread.join(3_000)
        expectEq(WsWriter.PING_SENT, w.sendPing(System.nanoTime()), "free writer → sent")
        expectEq(1, w.pingsSent, "pingsSent"); expectEq(1, w.pingsSkipped, "pingsSkipped")
        val dead = WsWriter(object : OutputStream() { override fun write(b: Int) = throw IOException("Broken pipe") ; override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("Broken pipe") }, SecureRandom())
        expectEq(WsWriter.PING_FAILED, dead.sendPing(System.nanoTime()), "dead socket → failed")
    }
    T.check("ws.pong.unsolicited-counts-without-rtt") {
        OneShotServer { s ->
            WsServer.handshake(s)
            WsServer.send(s, WsServer.frame(true, 0xA, "abc".toByteArray()), WsServer.frame(true, 2, "z".toByteArray()))
            s.getInputStream().read()
        }.use { srv ->
            val t = wsPingClient(srv, 0)
            expectEq('z'.code, t.input.read())
            expectEq(1, t.pingStats.pongs, "pongs"); expectEq(-1L, t.pingStats.lastRttMs, "rtt")
            t.close(); srv.join()
        }
    }
    T.check("ws.close-reason-text.kept+forwarded") {
        OneShotServer { s ->
            WsServer.handshake(s)
            WsServer.send(s, WsServer.frame(true, 8, byteArrayOf(0x03, 0xE9.toByte()) + "edge restart".toByteArray()))
            WsServer.readFrame(s.getInputStream())
        }.use { srv ->
            val ws = wsPingClient(srv, 0)
            val wrapped: StreamTransport = object : StreamTransport by ws {}
            expectEq(null, ws.peerCloseReasonText, "open → null")
            expectEq(-1, ws.input.read(), "EOF after close")
            srv.join()
            expectEq(1001, ws.peerCloseCode); expectEq("edge restart", ws.peerCloseReasonText, "reason")
            expectEq("edge restart", wrapped.peerCloseReasonText, "delegating wrapper")
            ws.close()
        }
    }
}
