package com.lulabs.consolu.fwdtest

import com.lulabs.consolu.core.fwd.OpenFailed
import com.lulabs.consolu.core.fwd.Socks5
import com.lulabs.consolu.core.ssh.SshError
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/* Lu Labs (Consolu 0.4, lane net04): SOCKS5 server-side handshake (P-4). */

private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
private val GREET = b(5, 1, 0)
private fun ipv4Req(cmd: Int, a: Int, bb: Int, c: Int, d: Int, port: Int) = b(5, cmd, 0, 1, a, bb, c, d, port shr 8, port and 0xFF)
private fun domainReq(cmd: Int, name: ByteArray, port: Int) =
    b(5, cmd, 0, 3, name.size) + name + b(port shr 8, port and 0xFF)

private class Run(val target: Socks5.Target?, val error: Socks5.SocksError?, val out: ByteArray, val rest: ByteArray)

private fun run(input: ByteArray, timeLeft: () -> Long = { Long.MAX_VALUE }): Run {
    val ins = ByteArrayInputStream(input)
    val out = ByteArrayOutputStream()
    var t: Socks5.Target? = null
    var e: Socks5.SocksError? = null
    try { t = Socks5.handshake(ins, out, timeLeft) } catch (x: Socks5.SocksError) { e = x }
    return Run(t, e, out.toByteArray(), ins.readBytes())
}

private fun ByteArray.hex() = joinToString(" ") { String.format("%02x", it.toInt() and 0xFF) }
private fun reply(rep: Int) = b(5, rep, 0, 1, 0, 0, 0, 0, 0, 0)

fun socks5Tests() {
    T.check("socks5.ipv4Connect+restStaysInStream") {
        val r = run(GREET + ipv4Req(1, 10, 0, 0, 5, 8080) + "GET /".toByteArray())
        expectEq("10.0.0.5", r.target?.host, "host"); expectEq(8080, r.target?.port, "port"); expectEq(1, r.target?.atyp, "atyp")
        expectEq(b(5, 0).hex(), r.out.hex(), "method reply only (the CONNECT reply comes after the open)")
        expectEq("GET /", String(r.rest), "bytes after the request untouched")
    }
    T.check("socks5.domainConnect(methods 2,0)") {
        val r = run(b(5, 2, 2, 0) + domainReq(1, "consolu-testbed-echo".toByteArray(), 7777))
        expectEq("consolu-testbed-echo", r.target?.host, "domain passed as a name (server resolves)")
        expectEq(7777, r.target?.port, "port"); expectEq(3, r.target?.atyp, "atyp")
        expect(!r.target.toString().contains("consolu")) { "Target.toString leaks the host: ${r.target}" }
    }
    T.check("socks5.ipv6(::1 + v4-mapped)") {
        val v6 = run(GREET + b(5, 1, 0, 4) + ByteArray(15) + b(1) + b(0, 22))
        expectEq("0:0:0:0:0:0:0:1", v6.target?.host, "::1"); expectEq(22, v6.target?.port, "port")
        val mapped = run(GREET + b(5, 1, 0, 4) + ByteArray(10) + b(0xFF, 0xFF, 192, 0, 2, 1) + b(0x1F, 0x90))
        expectEq("192.0.2.1", mapped.target?.host, "::ffff:192.0.2.1")
    }
    T.check("socks5.domain255(max length)") {
        val name = ByteArray(255) { 'a'.code.toByte() }
        val r = run(GREET + domainReq(1, name, 443))
        expectEq(255, r.target?.host?.length, "255-char name")
    }
    T.check("socks5.socks4Refused") {
        val r = run(b(4, 1, 0, 80, 10, 0, 0, 1, 0))
        expectEq("SOCKS4", r.error?.code, "code"); expect(r.error?.replied == true) { "replied" }
        expectEq(b(0, 91, 0, 0, 0, 0, 0, 0).hex(), r.out.hex(), "SOCKS4 'rejected' reply")
    }
    T.check("socks5.badVersion") {
        val r = run(b(6, 1, 0))
        expectEq("BAD_VERSION", r.error?.code, "code"); expectEq(0, r.out.size, "no reply")
        val r2 = run(GREET + b(4, 1, 0, 1, 1, 2, 3, 4, 0, 80))
        expectEq("BAD_VERSION", r2.error?.code, "request version 4")
    }
    T.check("socks5.noAcceptableMethod") {
        val r = run(b(5, 1, 2)) // username/password only
        expectEq("NO_METHOD", r.error?.code, "code"); expectEq(b(5, 0xFF).hex(), r.out.hex(), "0xFF")
        val r0 = run(b(5, 0))
        expectEq("NO_METHOD", r0.error?.code, "zero methods")
    }
    T.check("socks5.bindAndUdpRefused(0x07)") {
        for (cmd in listOf(2, 3)) {
            val r = run(GREET + ipv4Req(cmd, 127, 0, 0, 1, 80))
            expectEq("CMD_UNSUPPORTED", r.error?.code, "cmd $cmd")
            expectEq((b(5, 0) + reply(7)).hex(), r.out.hex(), "cmd $cmd reply")
        }
        val rd = run(GREET + domainReq(2, "x.invalid".toByteArray(), 80))
        expectEq("CMD_UNSUPPORTED", rd.error?.code, "BIND with a domain")
    }
    T.check("socks5.unknownAtyp(0x08)") {
        val r = run(GREET + b(5, 1, 0, 9, 1, 2, 3, 4, 0, 80))
        expectEq("ATYP_UNSUPPORTED", r.error?.code, "code"); expectEq((b(5, 0) + reply(8)).hex(), r.out.hex(), "reply")
    }
    T.check("socks5.badDomain(0x01)") {
        val bad = listOf(ByteArray(0), "a b".toByteArray(), b(0x61, 0x7F), b(0x61, 0xC3, 0xA9), b(0x61, 0x00))
        for ((i, n) in bad.withIndex()) {
            val r = run(GREET + domainReq(1, n, 80))
            expectEq("BAD_ADDRESS", r.error?.code, "case $i"); expectEq((b(5, 0) + reply(1)).hex(), r.out.hex(), "case $i reply")
        }
    }
    T.check("socks5.port0(0x01)") {
        val r = run(GREET + ipv4Req(1, 10, 0, 0, 1, 0))
        expectEq("BAD_PORT", r.error?.code, "code"); expectEq((b(5, 0) + reply(1)).hex(), r.out.hex(), "reply")
    }
    T.check("socks5.everyTruncation=EOF") {
        val full = b(5, 2, 2, 0) + domainReq(1, "host.example".toByteArray(), 8080)
        var n = 0
        for (k in 0 until full.size) {
            val r = run(full.copyOf(k))
            expectEq("EOF", r.error?.code, "truncated at $k of ${full.size}")
            n++
        }
        val v6 = GREET + b(5, 1, 0, 4) + ByteArray(16) + b(0, 80)
        for (k in 0 until v6.size) { expectEq("EOF", run(v6.copyOf(k)).error?.code, "v6 truncated at $k"); n++ }
        println("    truncations checked: $n")
    }
    T.check("socks5.timeout(budget spent)") {
        val r = run(GREET + ipv4Req(1, 1, 2, 3, 4, 80), timeLeft = { 0 })
        expectEq("TIMEOUT", r.error?.code, "no budget")
        var calls = 0
        val r2 = run(GREET + ipv4Req(1, 1, 2, 3, 4, 80), timeLeft = { if (++calls > 3) 0 else 1000 })
        expectEq("TIMEOUT", r2.error?.code, "budget runs out mid-handshake")
    }
    T.check("socks5.fuzz(3000 inputs: Target or SocksError only)") {
        val rnd = java.util.Random(0x50C55)
        var targets = 0; var errors = 0
        for (i in 0 until 3000) {
            val len = rnd.nextInt(48)
            val input = ByteArray(len).also(rnd::nextBytes)
            if (len > 0 && rnd.nextBoolean()) input[0] = 5
            if (len > 2 && rnd.nextBoolean()) { input[1] = 1; input[2] = 0 }
            if (len > 3 && rnd.nextBoolean()) input[3] = 5
            try {
                Socks5.handshake(ByteArrayInputStream(input), ByteArrayOutputStream())
                targets++
            } catch (e: Socks5.SocksError) {
                errors++
            } catch (e: IOException) {
                errors++
            }
        }
        println("    fuzz: targets=$targets errors=$errors")
        expectEq(3000, targets + errors, "every input classified")
    }
    T.check("socks5.replyFor(open failures)") {
        expectEq(Socks5.REP_NOT_ALLOWED, Socks5.replyFor(OpenFailed(false, 1, "x")), "reason 1")
        expectEq(Socks5.REP_REFUSED, Socks5.replyFor(OpenFailed(false, 2, "x")), "reason 2")
        expectEq(Socks5.REP_FAILURE, Socks5.replyFor(OpenFailed(false, 4, "x")), "reason 4")
        expectEq(Socks5.REP_FAILURE, Socks5.replyFor(OpenFailed(true, null, "x")), "session ended")
        val viaChain = OpenFailed.of(RuntimeException("wrap", SshError.ChannelRefused("forwarded connection", 2)))
        expectEq(2, viaChain.reason, "reason found in the cause chain"); expect(!viaChain.sessionEnded) { "not ended" }
        expect(OpenFailed.of(SshError.NotConnected()).sessionEnded) { "NotConnected = session ended" }
        expectEq(null, OpenFailed.of(IllegalStateException("boom")).reason, "unknown = no reason")
        expect(!OpenFailed(false, 2, "secret.example.com").phrase.contains("secret")) { "phrase is redacted" }
    }
}
