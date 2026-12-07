package com.lulabs.consolu.fwdtest

import com.lulabs.consolu.core.fwd.ChannelOpener
import com.lulabs.consolu.core.fwd.ConnectionBudget
import com.lulabs.consolu.core.fwd.ForwardAddress
import com.lulabs.consolu.core.fwd.ForwardErrors
import com.lulabs.consolu.core.fwd.ForwardLimits
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.Forwarder
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import com.lulabs.consolu.core.ssh.SshError
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/* Lu Labs (Consolu 0.4, lane net04): the forwarding engine (P-3 LOCAL, P-4 DYNAMIC) over an in-memory opener. */

private fun local(port: Int = 0) = ForwardSpec("f-local", ForwardKind.LOCAL, port, "consolu-testbed-echo", 7777)
private fun dynamic(port: Int = 0) = ForwardSpec("f-socks", ForwardKind.DYNAMIC, port)

/**
 * A test forwarder: bindPort 0 = an ephemeral port through the TEST-ONLY flag (production refuses 0, review sec-0.4 F-2);
 * everything else as production (default bind address, own 128 budget unless one is passed).
 */
private fun tfw(
    spec: ForwardSpec,
    opener: ChannelOpener,
    limits: ForwardLimits = ForwardLimits(),
    budget: ConnectionBudget = ConnectionBudget(),
    bind: InetAddress = ForwardAddress.LOOPBACK_V4,
) = Forwarder(spec, opener, limits, bind, budget, allowEphemeralPort = true)

/** Writes [data] on its own thread, then half-closes; returns everything read back until EOF. */
private fun roundTrip(s: Socket, data: ByteArray): ByteArray {
    val w = Thread {
        try { s.getOutputStream().write(data); s.getOutputStream().flush(); s.shutdownOutput() } catch (_: IOException) {}
    }
    w.start()
    val back = s.getInputStream().readToEnd()
    w.join(10_000)
    return back
}

/** A server that sends [n] zero bytes, then EOF, then closes the channel (like the bed's bulk port 9000). */
private class BulkRaw(private val n: Int) : RawChannel {
    private var sent = 0
    private val lock = Any()
    private var listener: ((RawChannelEnd) -> Unit)? = null
    @Volatile private var ended: RawChannelEnd? = null
    override val input: InputStream = object : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else 0 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val k = synchronized(lock) { minOf(len, n - sent).also { sent += it } }
            if (k <= 0) { end(); return -1 }
            java.util.Arrays.fill(b, off, off + k, 0)
            return k
        }
    }
    override val output: OutputStream = object : OutputStream() { override fun write(b: Int) {} }
    override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
    override val exitStatus: Int? get() = null
    override val isOpen: Boolean get() = ended == null
    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) {
        val e = synchronized(lock) { this.listener = listener; ended }
        if (e != null && listener != null) listener(e)
    }
    override fun close() = end()
    private fun end() {
        val l = synchronized(lock) { if (ended != null) return; ended = RawChannelEnd(null, null, false); listener.also { listener = null } }
        l?.invoke(ended!!)
    }
}

private fun socksConnect(s: Socket, host: String, port: Int): Int {
    val o = s.getOutputStream()
    o.write(byteArrayOf(5, 1, 0)); o.flush()
    val m = s.getInputStream().readFully(2)
    expectEq(listOf<Byte>(5, 0), m.toList(), "method reply")
    val name = host.toByteArray()
    o.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte())); o.flush()
    val r = s.getInputStream().readFully(10)
    expectEq(5, r[0].toInt(), "reply version")
    return r[1].toInt() and 0xFF
}

private fun started(fw: Forwarder): Int {
    val st = fw.start()
    expectEq(ForwardState.LISTENING, st.state, "start ${st.errorCode}")
    expect(fw.boundPort > 0) { "bound" }
    return fw.boundPort
}

private fun stopClean(fw: Forwarder, what: String) {
    fw.stop()
    expect(fw.awaitStopped(5_000)) { "$what: ${fw.liveThreads} forwarder threads left after stop" }
    expectEq(0, fw.status().openConnections, "$what: open connections after stop")
}

private fun readOrEnd(s: Socket): Int = try { s.getInputStream().read() } catch (_: IOException) { -1 }

fun forwarderTests() {
    T.check("fwd.local.echo1MiB(byte-exact, half-close, counters)") {
        val op = EchoOpener()
        val fw = tfw(local(), op)
        val port = started(fw)
        val data = bytesOf(1 shl 20, 1)
        val t0 = System.nanoTime()
        val back = connectLoopback(port).use { roundTrip(it, data) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        expect(back.contentEquals(data)) { "echo differs: ${back.size} of ${data.size} bytes back" }
        expectEq(listOf("consolu-testbed-echo:7777"), op.targets.toList(), "direct-tcpip target")
        expect(op.opened.single().eofSent) { "app EOF → SSH EOF (half-close)" }
        waitFor("counters") { fw.status().bytesDown == data.size.toLong() && fw.status().openConnections == 0 }
        val st = fw.status()
        expectEq(data.size.toLong(), st.bytesUp, "bytesUp"); expectEq(1L, st.totalConnections, "total")
        println("    1 MiB echo through the forward: $ms ms; status $st")
        stopClean(fw, "echo")
    }
    T.check("fwd.bindsIPv4Loopback(127.0.0.1 even where getLoopbackAddress() is ::1)") {
        // review sec-0.4 F-1: fwd_test.sh runs this suite with -Djava.net.preferIPv6Addresses=true, so on a machine with an
        // IPv6 loopback the JVM's getLoopbackAddress() is ::1 here — the Android case. The forward must still bind 127.0.0.1.
        val lb = InetAddress.getLoopbackAddress()
        println("    JVM getLoopbackAddress() = ${lb.hostAddress} (java.net.preferIPv6Addresses=" +
            "${System.getProperty("java.net.preferIPv6Addresses") ?: "unset"})")
        val v4 = ForwardAddress.LOOPBACK_V4
        expect(v4 is Inet4Address && v4.address.contentEquals(byteArrayOf(127, 0, 0, 1))) { "ForwardAddress.LOOPBACK_V4 = $v4" }
        // The production default: no bind address passed (port 0 needs only the test flag).
        val fw = Forwarder(local(), EchoOpener(), allowEphemeralPort = true)
        val port = started(fw)
        expectEq("127.0.0.1", fw.boundAddress?.hostAddress, "default bound address")
        expect(fw.boundAddress is Inet4Address) { "bound family: ${fw.boundAddress}" }
        expectEq("ok", String(connectLoopback(port).use { roundTrip(it, "ok".toByteArray()) }), "reachable at 127.0.0.1")
        stopClean(fw, "v4")
        // The hazard itself: a listener on ::1 refuses 127.0.0.1 (shown when this machine has an IPv6 loopback).
        val v6 = try { InetAddress.getByName("::1") } catch (_: Exception) { null }
        if (v6 is Inet6Address) {
            val bad = tfw(local(), EchoOpener(), bind = v6)
            if (bad.start().state == ForwardState.LISTENING) {
                val refused = try { connectLoopback(bad.boundPort).close(); false } catch (_: IOException) { true }
                expect(refused) { "a listener on [::1]:${bad.boundPort} answered 127.0.0.1" }
                println("    hazard shown: a listener on [::1]:${bad.boundPort} refuses 127.0.0.1 → the fixed default matters")
            } else println("    ::1 not bindable on this machine: hazard demo skipped")
            stopClean(bad, "v6")
        } else println("    no IPv6 loopback on this machine: hazard demo skipped")
        if (lb is Inet6Address) println("    this JVM models Android (::1 first) and the forward still bound 127.0.0.1")
    }
    T.check("fwd.local.20parallel(256KiB each)") {
        val op = EchoOpener()
        val fw = tfw(local(), op)
        val port = started(fw)
        val pool = Executors.newFixedThreadPool(20)
        val t0 = System.nanoTime()
        val results = (0 until 20).map { i ->
            pool.submit(Callable {
                val data = bytesOf(256 * 1024, 100 + i)
                connectLoopback(port).use { roundTrip(it, data) }.contentEquals(data)
            })
        }.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        val ms = (System.nanoTime() - t0) / 1_000_000
        expectEq(20, results.count { it }, "byte-exact connections")
        waitFor("all closed") { fw.status().openConnections == 0 }
        expectEq(20L, fw.status().totalConnections, "total")
        expectEq(20L * 256 * 1024, fw.status().bytesDown, "bytesDown")
        println("    20 × 256 KiB parallel: 20/20 byte-exact in $ms ms")
        stopClean(fw, "parallel")
    }
    T.check("fwd.limit64(65th closed, counted)") {
        val op = EchoOpener()
        val fw = tfw(local(), op)
        val port = started(fw)
        val held = (0 until 64).map { connectLoopback(port) }
        waitFor("64 open", 10_000) { fw.status().openConnections == 64 }
        val extra = connectLoopback(port)
        expectEq(-1, readOrEnd(extra), "65th connection closed at once")
        waitFor("rejected counted") { fw.rejectedConnections == 1L }
        expectEq(64, fw.status().openConnections, "still 64 open")
        // the held ones still work
        val o = held[63].getOutputStream(); o.write(byteArrayOf(1, 2, 3)); o.flush()
        expectEq(listOf<Byte>(1, 2, 3), held[63].getInputStream().readFully(3).toList(), "64th still echoes")
        extra.close(); held.forEach { it.close() }
        waitFor("all closed", 10_000) { fw.status().openConnections == 0 }
        stopClean(fw, "limit")
    }
    T.check("fwd.globalCap128(app-wide, across forwards; 129th closed + counted)") {
        // review sec-0.4 F-3: one ceiling of 128 live connections shared by every forward (ForwardManager passes one budget).
        expectEq(128, ConnectionBudget.DEFAULT_MAX, "DEFAULT_MAX"); expectEq(128, ConnectionBudget().max, "default budget")
        val budget = ConnectionBudget()
        val ops = List(3) { EchoOpener() }
        val fws = ops.map { tfw(local(), it, budget = budget) }
        val ports = fws.map { started(it) }
        val held = ArrayList<Socket>()
        val t0 = System.nanoTime()
        try {
            for (i in 0..1) repeat(64) { held += connectLoopback(ports[i]) }
            waitFor("128 open", 20_000) { fws[0].status().openConnections == 64 && fws[1].status().openConnections == 64 }
            expectEq(128, budget.inUse, "budget full")
            connectLoopback(ports[2]).use { extra -> expectEq(-1, readOrEnd(extra), "129th (3rd forward, below its own 64) closed") }
            waitFor("rejected counted on the 3rd forward") { fws[2].rejectedConnections == 1L }
            expectEq(0, fws[2].status().openConnections, "3rd forward: nothing open")
            expectEq(0, ops[2].targets.size, "no channel opened for it")
            expectEq(0L, fws[0].rejectedConnections + fws[1].rejectedConnections, "the first 128 all accepted")
            held.removeAt(0).close()
            waitFor("one slot back") { budget.inUse == 127 }
            expectEq("ok", String(connectLoopback(ports[2]).use { roundTrip(it, "ok".toByteArray()) }), "3rd forward works with a free slot")
            waitFor("its slot returned") { budget.inUse == 127 }
        } finally {
            held.forEach { try { it.close() } catch (_: IOException) {} }
        }
        fws.forEachIndexed { i, f -> stopClean(f, "cap$i") }
        waitFor("budget empty after stop") { budget.inUse == 0 }
        println("    app-wide cap: 128 open across 2 forwards, the 129th on a 3rd closed + counted (rejected=1), " +
            "budget back to ${budget.inUse}; ${(System.nanoTime() - t0) / 1_000_000} ms")
    }
    T.check("fwd.portInUse") {
        val taken = ServerSocket()
        taken.bind(InetSocketAddress(LO4, 0))
        try {
            val fw = Forwarder(local(taken.localPort), EchoOpener())
            val st = fw.start()
            expectEq(ForwardState.FAILED, st.state, "state"); expectEq(ForwardErrors.PORT_IN_USE, st.errorCode, "code")
            expect(fw.awaitStopped(1_000)) { "no thread after a failed bind" }
        } finally { taken.close() }
    }
    T.check("fwd.badSpec(no thread, no bind; production refuses port 0)") {
        val fw = Forwarder(ForwardSpec("bad", ForwardKind.LOCAL, 0, "", 0), EchoOpener())
        val st = fw.start()
        expectEq(ForwardState.FAILED, st.state, "state"); expectEq(ForwardErrors.BAD_SPEC, st.errorCode, "code")
        expectEq(0, fw.liveThreads, "threads")
        val low = Forwarder(ForwardSpec("low", ForwardKind.LOCAL, 80, "localhost", 80), EchoOpener()).start()
        expectEq(ForwardErrors.BAD_SPEC, low.errorCode, "port 80 refused before any bind")
        // review sec-0.4 F-2: a well-formed spec with port 0 (e.g. from a restored backup) never binds an ephemeral port.
        val zero = Forwarder(local(0), EchoOpener())
        val z = zero.start()
        expectEq(ForwardState.FAILED, z.state, "port 0, production"); expectEq(ForwardErrors.BAD_SPEC, z.errorCode, "port 0 code")
        expectEq(0, zero.boundPort, "nothing bound"); expectEq(0, zero.liveThreads, "no thread")
        val zeroSocks = Forwarder(dynamic(0), EchoOpener()).start()
        expectEq(ForwardErrors.BAD_SPEC, zeroSocks.errorCode, "SOCKS port 0, production")
        val viaFlag = tfw(local(0), EchoOpener())
        expectEq(ForwardState.LISTENING, viaFlag.start().state, "port 0 only with the test-only flag")
        stopClean(viaFlag, "flag")
    }
    T.check("fwd.openFailed(listener stays, next open clears)") {
        val op = EchoOpener().apply { failWith = SshError.ChannelRefused("forwarded connection", 2) }
        val fw = tfw(local(), op)
        val port = started(fw)
        val r = connectLoopback(port).use { s -> readOrEnd(s) }
        expectEq(-1, r, "refused connection closed")
        waitFor("errorCode") { fw.status().errorCode == ForwardErrors.OPEN_FAILED }
        expectEq(ForwardState.LISTENING, fw.state, "still listening")
        expect(fw.status().lastError?.contains("reason 2") == true) { "phrase: ${fw.status().lastError}" }
        op.failWith = null
        val back = connectLoopback(port).use { roundTrip(it, "ok".toByteArray()) }
        expectEq("ok", String(back), "works again")
        expectEq(null, fw.status().errorCode, "error cleared by a good open")
        stopClean(fw, "openFailed")
    }
    T.check("fwd.serverEofFirst(10MiB bulk then close)") {
        val n = 10 * 1024 * 1024
        val fw = tfw(local(), { _, _, _ -> BulkRaw(n) })
        val port = started(fw)
        val t0 = System.nanoTime()
        val got = connectLoopback(port).use { s -> var total = 0L; val buf = ByteArray(65536); while (true) { val k = s.getInputStream().read(buf); if (k < 0) break; total += k }; total }
        expectEq(n.toLong(), got, "bytes then EOF")
        waitFor("closed") { fw.status().openConnections == 0 }
        println("    10 MiB server→app: ${(System.nanoTime() - t0) / 1_000_000} ms")
        stopClean(fw, "bulk")
    }
    T.check("fwd.connectionLost(app socket closes)") {
        val op = EchoOpener()
        val fw = tfw(local(), op)
        val port = started(fw)
        connectLoopback(port).use { s ->
            waitFor("opened") { op.opened.size == 1 }
            op.opened[0].lose()
            expectEq(-1, readOrEnd(s), "app sees the end")
        }
        waitFor("closed") { fw.status().openConnections == 0 }
        expectEq(ForwardState.LISTENING, fw.state, "listener stays")
        stopClean(fw, "lost")
    }
    T.check("socks.connectByName(echo 64KiB)") {
        val op = EchoOpener()
        val fw = tfw(dynamic(), op)
        val port = started(fw)
        connectLoopback(port).use { s ->
            expectEq(0, socksConnect(s, "consolu-testbed-echo", 7777), "REP 0x00")
            val data = bytesOf(65536, 7)
            expect(roundTrip(s, data).contentEquals(data)) { "echo over SOCKS" }
        }
        expectEq(listOf("consolu-testbed-echo:7777"), op.targets.toList(), "the NAME went to direct-tcpip (server resolves)")
        stopClean(fw, "socks")
    }
    T.check("socks.refusals(0x02 / 0x05 / 0x01)") {
        val cases = listOf(
            SshError.ChannelRefused("forwarded connection", 1) to (0x02 to ForwardErrors.OPEN_FAILED),
            SshError.ChannelRefused("forwarded connection", 2) to (0x05 to ForwardErrors.OPEN_FAILED),
            SshError.NotConnected() to (0x01 to ForwardErrors.SESSION_ENDED),
        )
        for ((err, want) in cases) {
            val op = EchoOpener().apply { failWith = err }
            val fw = tfw(dynamic(), op)
            val port = started(fw)
            connectLoopback(port).use { s -> expectEq(want.first, socksConnect(s, "no-such-host.invalid", 80), "rep for $err") }
            waitFor("code") { fw.status().errorCode == want.second }
            stopClean(fw, "refusal")
        }
    }
    T.check("socks.handshakeTimeout(silent client)") {
        val fw = tfw(dynamic(), EchoOpener(), ForwardLimits(handshakeTimeoutMs = 300))
        val port = started(fw)
        val t0 = System.nanoTime()
        val r = connectLoopback(port).use { s -> readOrEnd(s) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        expectEq(-1, r, "closed")
        expect(ms in 250..3_000) { "closed after $ms ms (budget 300)" }
        waitFor("closed") { fw.status().openConnections == 0 }
        println("    silent SOCKS client closed after $ms ms (budget 300 ms)")
        stopClean(fw, "timeout")
    }
    T.check("socks.garbageAndSocks4(closed, no open)") {
        val op = EchoOpener()
        val fw = tfw(dynamic(), op)
        val port = started(fw)
        connectLoopback(port).use { s ->
            s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray())
            expectEq(-1, readOrEnd(s), "HTTP to SOCKS closed")
        }
        connectLoopback(port).use { s ->
            // Only the version byte: a full SOCKS4 request would leave unread bytes, and closing then may RST the reply away.
            s.getOutputStream().write(byteArrayOf(4))
            val r = s.getInputStream().readFully(2)
            expectEq(91, r[1].toInt() and 0xFF, "SOCKS4 rejected (91)")
        }
        expectEq(0, op.targets.size, "no channel opened")
        stopClean(fw, "garbage")
    }
    T.check("fwd.stopRacesLastClose(300× stop() while the last connection ends: never throws)") {
        // Stress guard for the snapshot fix in Forwarder.stop() (conns.toList() at size 1 could throw while the last
        // connection removed itself). Not a deterministic reproduction: it only proves stop() never throws here.
        var thrown = 0
        var firstError: Throwable? = null
        val t0 = System.nanoTime()
        repeat(300) {
            val fw = tfw(local(), EchoOpener())
            val port = started(fw)
            val s = connectLoopback(port)
            waitFor("open") { fw.status().openConnections == 1 }
            val closer = Thread { try { s.close() } catch (_: IOException) {} }
            closer.start()
            try { fw.stop() } catch (e: Throwable) { thrown++; if (firstError == null) firstError = e }
            closer.join(2_000)
            expect(fw.awaitStopped(5_000)) { "threads left: ${fw.liveThreads}" }
        }
        expectEq(0, thrown, "stop() threw (first: $firstError)")
        println("    300 × stop() racing the last connection's own close: 0 throws, ${(System.nanoTime() - t0) / 1_000_000} ms")
    }
    T.check("fwd.teardown(threads back to baseline)") {
        // Every earlier test stopped its forwarders: none of their threads may be left (a leak check across the suite).
        waitFor("no leftover forwarder threads", 3_000) { threadsNamed("consolu-fwd-") == 0 }
        val base = threadsNamed("consolu-fwd-")
        val op = EchoOpener()
        val fw = tfw(local(), op)
        val port = started(fw)
        val socks = (0 until 10).map { connectLoopback(port) }
        waitFor("10 open") { fw.status().openConnections == 10 && op.opened.size == 10 }
        waitFor("21 threads") { fw.liveThreads == 21 }
        val during = threadsNamed("consolu-fwd-")
        fw.stop()
        expect(fw.awaitStopped(5_000)) { "threads left: ${fw.liveThreads}" }
        waitFor("threads gone", 3_000) { threadsNamed("consolu-fwd-") == base }
        val after = threadsNamed("consolu-fwd-")
        for (s in socks) {
            expectEq(-1, readOrEnd(s), "client sees the end")
            s.close()
        }
        expect(op.opened.all { it.ended != null }) { "every channel closed" }
        expectEq(ForwardState.STOPPED, fw.state, "state")
        expectEq(base, after, "forwarder threads before/after")
        println("    threads consolu-fwd-*: before $base, with 10 connections $during, after stop $after")
        // a stopped forwarder doesn't start again (the manager makes a new one)
        expectEq(ForwardState.STOPPED, fw.start().state, "no restart of a stopped instance")
        fw.stop() // idempotent
        val rebind = Forwarder(local(port), EchoOpener())
        expectEq(ForwardState.LISTENING, rebind.start().state, "port free again right after stop")
        stopClean(rebind, "rebind")
    }
}
