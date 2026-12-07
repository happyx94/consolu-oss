package com.lulabs.consolu.ui.workspace

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// Lane ui04-power (0.4 "Power", POWER_CONTRACT §4 Port forwards → Test): pure-JVM test of ui/workspace/ForwardTester.kt.
// Framing helpers + run() against throwaway loopback servers on 127.0.0.1 (ephemeral ports; nothing leaves the machine).
// No JUnit: run by tools/ui04power_test.sh (main → "UI04POWER ForwardTester: N/N passed", exit 1 on any failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun hex(b: ByteArray?) = b?.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) } ?: "null"

/** A one-shot loopback server: [serve] gets the accepted socket's streams; returns the bound port. */
private fun server(serve: (java.io.InputStream, java.io.OutputStream) -> Unit): Pair<ServerSocket, Int> {
    val ss = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    thread(isDaemon = true) {
        try { ss.accept().use { s -> serve(s.getInputStream(), s.getOutputStream()) } } catch (_: Exception) {}
    }
    return ss to ss.localPort
}

private fun readN(i: java.io.InputStream, n: Int): ByteArray { val b = ByteArray(n); var o = 0; while (o < n) { val r = i.read(b, o, n - o); if (r < 0) break; o += r }; return b }

fun main() {
    // parseDest
    check("dest_host_port", ForwardTester.parseDest(" example.com:443 ") == ForwardTester.Dest("example.com", 443))
    check("dest_ipv4", ForwardTester.parseDest("10.0.0.5:22") == ForwardTester.Dest("10.0.0.5", 22))
    check("dest_ipv6_brackets", ForwardTester.parseDest("[::1]:8080") == ForwardTester.Dest("::1", 8080))
    for (bad in listOf("", "example.com", ":80", "host:", "host:0", "host:65536", "host:8o", "::1:80", "[::1]", "[::1]80",
        "[zz::]:80", "a b:80", "host:123456")) {
        check("dest_bad '$bad'", ForwardTester.parseDest(bad) == null) { "got ${ForwardTester.parseDest(bad)}" }
    }

    // ipv4 / ipv6 literals
    check("ipv4_ok", ForwardTester.ipv4("192.168.1.20")?.let { hex(it) } == "c0 a8 01 14")
    check("ipv4_bad", listOf("256.1.1.1", "1.2.3", "1.2.3.4.5", "a.b.c.d", "1..2.3").all { ForwardTester.ipv4(it) == null })
    check("ipv6_loopback", hex(ForwardTester.ipv6("::1")) == "00 ".repeat(15) + "01")
    check("ipv6_full", ForwardTester.ipv6("2001:db8:0:0:0:0:0:1")?.contentEquals(ForwardTester.ipv6("2001:db8::1")!!) == true)
    check("ipv6_v4_tail", hex(ForwardTester.ipv6("::ffff:10.0.0.1")) == "00 00 00 00 00 00 00 00 00 00 ff ff 0a 00 00 01") {
        hex(ForwardTester.ipv6("::ffff:10.0.0.1")) }
    check("ipv6_all_zero", ForwardTester.ipv6("::")?.all { it == 0.toByte() } == true)
    check("ipv6_bad", listOf("1:2:3:4:5:6:7:8:9", "1::2::3", "12345::", "fe80::1%wlan0", "g::1", "1:2:3:4:5:6:7:8::",
        "1.2.3.4").all { ForwardTester.ipv6(it) == null })

    // SOCKS5 framing
    check("greeting", hex(ForwardTester.greeting()) == "05 01 00")
    check("greeting_ok", ForwardTester.greetingOk(byteArrayOf(5, 0)) && !ForwardTester.greetingOk(byteArrayOf(5, 0xFF.toByte())) &&
        !ForwardTester.greetingOk(byteArrayOf(4, 0)))
    check("connect_ipv4", hex(ForwardTester.connectRequest(ForwardTester.Dest("10.0.0.1", 80))) == "05 01 00 01 0a 00 00 01 00 50")
    check("connect_domain", hex(ForwardTester.connectRequest(ForwardTester.Dest("ab.io", 443))) == "05 01 00 03 05 61 62 2e 69 6f 01 bb")
    check("connect_ipv6", ForwardTester.connectRequest(ForwardTester.Dest("::1", 22)).let { it.size == 4 + 16 + 2 && it[3] == 4.toByte() &&
        it[19] == 1.toByte() && it[21] == 22.toByte() })
    check("reply_code", ForwardTester.replyCode(byteArrayOf(5, 0, 0, 1)) == 0 && ForwardTester.replyCode(byteArrayOf(5, 5, 0, 1)) == 5 &&
        ForwardTester.replyCode(byteArrayOf(4, 0)) == -1)
    check("reply_tail", ForwardTester.replyTail(1) == 6 && ForwardTester.replyTail(4) == 18 && ForwardTester.replyTail(3, 7) == 9 &&
        ForwardTester.replyTail(9) == -1)

    // run(): LOCAL — server stays open and quiet → Ok
    run {
        val (ss, port) = server { _, _ -> Thread.sleep(3000) }
        val r = ForwardTester.run(port, null)
        check("local_quiet_ok", r is ForwardTester.Result.Ok && r.ms in 0L..4000L) { "$r" }
        ss.close()
    }
    // LOCAL — server sends a banner → Ok
    run {
        val (ss, port) = server { _, o -> o.write("SSH-2.0-test\r\n".toByteArray()); o.flush(); Thread.sleep(500) }
        check("local_banner_ok", ForwardTester.run(port, null) is ForwardTester.Result.Ok)
        ss.close()
    }
    // LOCAL — accepted then closed at once (the forward couldn't open its destination) → Closed
    run {
        val (ss, port) = server { _, _ -> }
        val r = ForwardTester.run(port, null)
        check("local_closed", r == ForwardTester.Result.Closed) { "$r" }
        ss.close()
    }
    // Nothing listening → Refused
    run {
        val ss = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); val port = ss.localPort; ss.close()
        val r = ForwardTester.run(port, null)
        check("refused", r == ForwardTester.Result.Refused(port)) { "$r" }
    }
    // DYNAMIC — a fake SOCKS5 server that grants the CONNECT (ATYP 1 reply) → Ok, and it got the right request
    run {
        val got = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
        val (ss, port) = server { i, o ->
            readN(i, 3); o.write(byteArrayOf(5, 0)); o.flush()
            got.set(readN(i, 4 + 1 + 11 + 2)) // 05 01 00 03 len "example.com" port
            o.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0x1F, 0x90.toByte())); o.flush(); Thread.sleep(300)
        }
        val r = ForwardTester.run(port, ForwardTester.Dest("example.com", 443))
        check("socks_ok", r is ForwardTester.Result.Ok) { "$r" }
        check("socks_request_bytes", hex(got.get()) == hex(ForwardTester.connectRequest(ForwardTester.Dest("example.com", 443)))) { hex(got.get()) }
        ss.close()
    }
    // DYNAMIC — domain-type reply (ATYP 3) is read fully → Ok
    run {
        val (ss, port) = server { i, o ->
            readN(i, 3); o.write(byteArrayOf(5, 0)); o.flush(); readN(i, 10)
            o.write(byteArrayOf(5, 0, 0, 3, 2, 'a'.code.toByte(), 'b'.code.toByte(), 0, 80)); o.flush(); Thread.sleep(300)
        }
        check("socks_domain_reply_ok", ForwardTester.run(port, ForwardTester.Dest("10.1.2.3", 80)) is ForwardTester.Result.Ok)
        ss.close()
    }
    // DYNAMIC — server can't reach the destination (REP 5 = refused) → SocksCode(5)
    run {
        val (ss, port) = server { i, o ->
            readN(i, 3); o.write(byteArrayOf(5, 0)); o.flush(); readN(i, 10)
            o.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush(); Thread.sleep(300)
        }
        val r = ForwardTester.run(port, ForwardTester.Dest("10.1.2.3", 80))
        check("socks_code_5", r == ForwardTester.Result.SocksCode(5)) { "$r" }
        ss.close()
    }
    // DYNAMIC — not a SOCKS5 server (an HTTP-ish answer) → SocksBad
    run {
        val (ss, port) = server { i, o -> readN(i, 3); o.write("HT".toByteArray()); o.flush(); Thread.sleep(300) }
        val r = ForwardTester.run(port, ForwardTester.Dest("10.1.2.3", 80))
        check("socks_bad", r == ForwardTester.Result.SocksBad) { "$r" }
        ss.close()
    }
    // DYNAMIC — closed during the handshake → Closed
    run {
        val (ss, port) = server { i, _ -> readN(i, 3) }
        val r = ForwardTester.run(port, ForwardTester.Dest("10.1.2.3", 80))
        check("socks_closed", r == ForwardTester.Result.Closed) { "$r" }
        ss.close()
    }

    // ux04fix (ux-0.4 S6 / N1 / S7): message keys + args, destination text, stale results. Names only, no addresses.
    run {
        val local = com.lulabs.consolu.core.model.ForwardSpec("f1", com.lulabs.consolu.core.model.ForwardKind.LOCAL, 8080,
            destHost = "localhost", destPort = 5432)
        val dyn = com.lulabs.consolu.core.model.ForwardSpec("f2", com.lulabs.consolu.core.model.ForwardKind.DYNAMIC, 1080)
        check("dest_text_name", ForwardTester.destText("db.internal", 5432) == "db.internal:5432")
        check("dest_text_colon_bracketed", ForwardTester.destText("a:b", 22) == "[a:b]:22")
        val okL = ForwardTester.message(ForwardTester.Result.Ok(12), local, null)
        check("msg_ok_local", okL == ForwardTester.Msg(ForwardTester.MSG_OK_LOCAL, listOf("localhost:5432", 12L))) { "$okL" }
        val closedL = ForwardTester.message(ForwardTester.Result.Closed, local, null)
        check("msg_closed_local_names_dest", closedL == ForwardTester.Msg(ForwardTester.MSG_CLOSED_LOCAL, listOf("localhost:5432"))) { "$closedL" }
        val okS = ForwardTester.message(ForwardTester.Result.Ok(30), dyn, ForwardTester.Dest("example.com", 443))
        check("msg_ok_socks", okS == ForwardTester.Msg(ForwardTester.MSG_OK_SOCKS, listOf("example.com:443", 30L))) { "$okS" }
        check("msg_closed_socks_plain", ForwardTester.message(ForwardTester.Result.Closed, dyn, ForwardTester.Dest("example.com", 443)) ==
            ForwardTester.Msg(ForwardTester.MSG_CLOSED, emptyList()))
        check("msg_refused", ForwardTester.message(ForwardTester.Result.Refused(8080), local, null) ==
            ForwardTester.Msg(ForwardTester.MSG_REFUSED, listOf(8080)))
        check("msg_timeout", ForwardTester.message(ForwardTester.Result.Timeout(5), local, null) ==
            ForwardTester.Msg(ForwardTester.MSG_TIMEOUT, listOf(5)))
        check("msg_socks_bad", ForwardTester.message(ForwardTester.Result.SocksBad, dyn, ForwardTester.Dest("example.com", 80)) ==
            ForwardTester.Msg(ForwardTester.MSG_SOCKS_BAD, emptyList()))
        check("msg_socks_code", ForwardTester.message(ForwardTester.Result.SocksCode(5), dyn, ForwardTester.Dest("example.com", 80)) ==
            ForwardTester.Msg(ForwardTester.MSG_SOCKS_CODE, listOf(5)))
        check("msg_io", ForwardTester.message(ForwardTester.Result.Io("boom"), local, null) ==
            ForwardTester.Msg(ForwardTester.MSG_IO, listOf("boom")))
        // S7: results only survive for forwards still LISTENING on a connected session.
        check("stale_off_dropped", ForwardTester.staleResults(setOf("f1", "f2"), setOf("f2"), true) == setOf("f1"))
        check("stale_all_listening_kept", ForwardTester.staleResults(setOf("f1"), setOf("f1", "f2"), true).isEmpty())
        check("stale_session_gone_drops_all", ForwardTester.staleResults(setOf("f1", "f2"), setOf("f1", "f2"), false) == setOf("f1", "f2"))
        check("stale_empty", ForwardTester.staleResults(emptySet(), emptySet(), true).isEmpty())
    }

    println("UI04POWER ForwardTester: $passed/${passed + failed} passed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
