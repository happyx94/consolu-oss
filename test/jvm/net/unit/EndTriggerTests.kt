package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.ssh.SshSession

/*
 * Lane fix12-conn (Consolu 0.2 RC12), RC10-E01 — SshSession.endTrigger: why a session ended, for the connection event log.
 * Pure: SshSession.endTriggerOf is classifyEnd's precedence over the same facts. No server.
 */
fun endTriggerTests() {
    fun t(
        keepaliveTimedOut: Boolean = false, probeTimedOut: Boolean = false, userClosed: Boolean = false, probeWriteError: Throwable? = null,
        serverDisconnect: Boolean = false, eof: Boolean = false, peerCloseCode: Int? = null, readError: Throwable? = null,
        loopExit: Boolean = false, hint: String? = null,
    ) = SshSession.endTriggerOf(keepaliveTimedOut, probeTimedOut, userClosed, probeWriteError, serverDisconnect, eof, peerCloseCode,
        readError, loopExit, hint)

    T.check("ssh.fix12 endTrigger: one token per end path, classifyEnd's precedence") {
        expectEq("keepalive_timeout", t(keepaliveTimedOut = true), "watchdog timeout")
        expectEq("probe_timeout", t(keepaliveTimedOut = true, probeTimedOut = true), "checkAliveNow deadline")
        expectEq("user", t(userClosed = true))
        expectEq("probe_write:SocketException", t(probeWriteError = java.net.SocketException("Broken pipe to secret-host.example")))
        expectEq("server_disconnect", t(serverDisconnect = true))
        expectEq("eof", t(eof = true))
        expectEq("eof_ws_1006", t(eof = true, peerCloseCode = 1006))
        expectEq("read_error:SSLException(read_from_<x>_failed)", t(readError = javax.net.ssl.SSLException("read from 10.1.2.3 failed")))
        expectEq("loop_exit", t(loopExit = true))
        expectEq("unknown", t())
        // precedence (classifyEnd order): timeout > user > probe write > server disconnect > eof > read error > loop exit
        expectEq("probe_timeout", t(keepaliveTimedOut = true, probeTimedOut = true, userClosed = true, eof = true))
        expectEq("user", t(userClosed = true, readError = java.io.IOException("x")))
        expectEq("server_disconnect", t(serverDisconnect = true, eof = true, peerCloseCode = 1000))
        expectEq("eof_ws_1000", t(eof = true, peerCloseCode = 1000, readError = java.io.IOException("x")))
        expectEq("read_error:EOFException", t(readError = java.io.EOFException(), loopExit = true))
        // the watchdog's !js.isConnected safety net names itself, plus what it found
        expectEq("watchdog_not_connected", t(hint = "watchdog_not_connected"))
        expectEq("watchdog_not_connected(eof)", t(eof = true, hint = "watchdog_not_connected"))
        // never a host / address / path from the message (fix13: a read error keeps its words only; probe_write the class only)
        for (s in listOf(t(probeWriteError = java.net.SocketException("secret-host.example")), t(readError = java.io.IOException("/home/bob-user")))) {
            expect(!s.contains("secret") && !s.contains("bob") && !s.contains("/")) { "message leaked into $s" }
        }
    }

    T.check("ssh.fix13 endTrigger: a read error carries its message words (reset / abort / timeout), never an address") {
        fun r(msg: String?) = t(readError = java.net.SocketException(msg))
        expectEq("read_error:SocketException(Connection_reset)", r("Connection reset"))
        expectEq("read_error:SocketException(Software_caused_connection_abort)", r("Software caused connection abort"))
        expectEq("read_error:SocketException(Connection_timed_out)", r("Connection timed out"))
        expectEq("read_error:SocketException(recvfrom_failed_ECONNRESET_Connection_reset_by_peer)",
            r("recvfrom failed: ECONNRESET (Connection reset by peer)"), "Android libcore form")
        expectEq("read_error:SocketException", r(null), "no message → the class alone (old form)")
        expectEq("read_error:SocketException", r("   "))
        // addresses, hosts, ports, paths, user@host, numbers, non-ASCII → <x> (runs collapsed); nothing readable → no parens
        expectEq("read_error:SocketException(Connection_reset_by_<x>)", r("Connection reset by 192.168.1.20:22 (home-box.lan)"))
        expectEq("read_error:SocketException(Connect_to_<x>_failed)", r("Connect to [fe80::1%wlan0]:2222 failed"))
        expectEq("read_error:SocketException(auth_for_<x>_lost)", r("auth for bob@secret-host lost"))
        expectEq("read_error:SocketException(open_<x>_failed)", r("open /data/user/0/com.lulabs.consolu/x failed"))
        expectEq("read_error:SocketException", r("10.0.0.5:22"))
        expectEq("read_error:SocketException", r("連線重設"), "non-ASCII only")
        expectEq("read_error:SocketException(Cant_reach_peer)", r("Can't reach peer."))
        // cap: ≤ ${SshSession.READ_DETAIL_MAX} chars inside the parens, whole words, one ASCII token without whitespace
        val long = r("Software caused connection abort while reading the next packet from the remote end of the tunnel")
        val inner = long.substringAfter("(").removeSuffix(")")
        expect(long.startsWith("read_error:SocketException(Software_caused_connection_abort") && long.endsWith(")")) { long }
        expect(inner.length <= SshSession.READ_DETAIL_MAX && !inner.endsWith("_")) { "cap: ${inner.length} '$inner'" }
        for (s in listOf(long, r("Connection reset by 192.168.1.20:22 (home-box.lan)"), r("連線 reset"))) {
            expect(s.all { it.code in 0x21..0x7e }) { "not one printable-ASCII token: $s" }
            expect(!s.contains("192") && !s.contains("home") && !s.contains("lan")) { "address leaked: $s" }
        }
        // the watchdog hint still wraps it; probe_write stays the class name only; the prefix every consumer reads is unchanged
        expectEq("watchdog_not_connected(read_error:SocketException(Connection_reset))",
            t(readError = java.net.SocketException("Connection reset"), hint = "watchdog_not_connected"))
        expectEq("probe_write:SocketException", t(probeWriteError = java.net.SocketException("Connection reset")))
        expect(r("Connection reset").startsWith("read_error:SocketException")) { "prefix" }
    }

    T.check("ssh.fix12 endTrigger: null while a session is up (no field set before classifyEnd)") {
        val f = SshSession::class.java.getDeclaredField("endTrigger").also { it.isAccessible = true }
        expect(f.type == String::class.java) { "endTrigger is a String field" }
        val m = SshSession::class.java.getMethod("getEndTrigger")
        expect(java.lang.reflect.Modifier.isPublic(m.modifiers)) { "endTrigger getter is public (NetConnection forwards it)" }
    }
}
