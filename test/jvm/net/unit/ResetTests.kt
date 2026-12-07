package com.lulabs.consolu.nettest

import com.jcraft.jsch.JSchException
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HandshakeDrops
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.Prompts
import com.lulabs.consolu.core.ssh.SessionLog
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ssh.TrackedInput
import com.lulabs.consolu.core.ssh.VerifyingHostKeys
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.SocketException
import java.net.SocketTimeoutException

/*
 * Consolu 1.0 lane fix46b — F43b-3 and O43c-1: a reset / EOF / closed WebSocket DURING the SSH handshake is a dropped
 * connection ("lost" / "server_closed" → FailureCause.CONNECTION_DROPPED, retryable: auto-reconnect keeps its backoff), never
 * 「Unexpected reply」 (Protocol) and never 「Sign-in refused」 (AuthFailed).
 *
 * The JSch 2.28.8 facts these tests stand on (libs/jsch-2.28.8.jar, Session.connect(I)V, read from the bytecode, the design notes
 * fix46.md "fix46b"): an exception that isn't a JSchException / RuntimeException inside a userauth step is caught, logged at WARN
 * as "an exception during authentication\n" + e WITH the Throwable, and then the loop ends in a plain, cause-less
 * JSchException("Auth fail for methods '…'"); any other connect failure is rethrown as JSchException("Session.connect: " + e, e).
 * Genuine protocol answers (not SSH, no common algorithm, a bad banner) and a real refusal (every method rejected while the
 * connection is open) keep their cards.
 */
fun resetTests() {
    val spec = ConnectSpec("bed.example", 22, "glance2", TransportFactory { _, _ -> throw AssertionFailed("no dial") },
        listOf(AuthMethod.Password("x".toByteArray())), { HostKeyDecision.ACCEPT })

    /** A stream that throws [e] on every read (TrackedInput records read-side IOExceptions, not timeouts). */
    fun failing(e: IOException) = object : InputStream() {
        override fun read(): Int = throw e
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw e
    }
    fun tracked(input: InputStream = ByteArrayInputStream(ByteArray(0)), readOnce: Boolean = false): TrackedInput {
        val t = TrackedInput(input)
        if (readOnce) runCatching { t.read(ByteArray(16), 0, 16) }
        return t
    }
    /** A log that has passed the banner and host key (JSch's own lines) and is in user auth. */
    fun authLog(): SessionLog {
        val log = SessionLog(null)
        log.log(1, "Remote version string: SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13")
        log.stepStart(RouteStep.AUTH)
        log.log(1, "Next authentication method: password")
        return log
    }
    fun map(e: Exception, log: SessionLog = authLog(), t: TrackedInput = tracked()): ConnectError =
        SshSession.mapConnectFailure(e, spec, log, VerifyingHostKeys(spec, log), Prompts(true, null), t, null)
    val authFail = JSchException("Auth fail for methods 'publickey,password'")
    fun dropped(err: ConnectError, what: String) {
        expect(err.code == "lost" || err.code == "server_closed") { "$what: got ${err.javaClass.simpleName} code=${err.code} (${err.message})" }
        expect(err !is SshError.AuthFailed && err !is SshError.Protocol) { "$what: never Sign-in refused / Unexpected reply" }
    }

    // --- O43c-1: the transport dies during user auth -------------------------------------------------------------------------
    T.check("ssh.fix46b auth: a TCP reset JSch logged during userauth + 'Auth fail' → ConnectionLost(AUTH), not AuthFailed") {
        val log = authLog()
        val reset = SocketException("Connection reset")
        log.log(2, "an exception during authentication\n$reset", reset)
        val err = map(authFail, log)
        expect(err is NetError.ConnectionLost) { "got ${err.javaClass.simpleName}: ${err.message}" }
        expectEq(RouteStep.AUTH, err.step, "step")
        expectEq("lost", err.code, "code (→ CONNECTION_DROPPED, retryable)")
        expect(err.cause === reset) { "cause = the logged reset, got ${err.cause}" }
    }
    T.check("ssh.fix46b auth: the reset on the stream (plain TCP read) + 'Auth fail' → ConnectionLost(AUTH)") {
        val t = tracked(failing(SocketException("Connection reset")), readOnce = true)
        expect(t.readError != null) { "TrackedInput saw the reset" }
        val err = map(authFail, t = t)
        expect(err is NetError.ConnectionLost && err.step == RouteStep.AUTH) { "got ${err.javaClass.simpleName} ${err.step}" }
    }
    T.check("ssh.fix46b auth: Cloudflare WebSocket peer close (read -1 → EOF) + 'Auth fail' → ServerClosed(AUTH), a drop") {
        val t = tracked(readOnce = true)
        expect(t.eof) { "TrackedInput saw EOF" }
        val err = map(authFail, t = t)
        expect(err is SshError.ServerClosed && err.step == RouteStep.AUTH) { "got ${err.javaClass.simpleName} ${err.step}" }
        dropped(err, "ws close")
    }
    T.check("ssh.fix46b auth: WebSocket closed mid-frame (EOFException from WebSocketTransport) → a drop") {
        val log = authLog()
        val eof = EOFException("connection closed in the middle of a WebSocket frame")
        log.log(2, "an exception during authentication\n$eof", eof)
        dropped(map(authFail, log), "ws mid-frame")
        // and when it surfaced through the stream instead
        dropped(map(authFail, t = tracked(failing(EOFException("connection closed in a WebSocket frame header")), readOnce = true)), "ws header")
    }
    T.check("ssh.fix46b auth: write after a WebSocket close ('WebSocket is closing') / broken pipe, logged by JSch → a drop") {
        for (ex in listOf(IOException("WebSocket is closing"), SocketException("Broken pipe"), IOException("Software caused connection abort"))) {
            val log = authLog()
            log.log(2, "an exception during authentication\n$ex", ex)
            dropped(map(authFail, log), ex.toString())
        }
    }
    T.check("ssh.fix46b auth: a 2-argument WARN log (no Throwable) still counts: the text after the newline is kept") {
        val log = authLog()
        log.log(2, "an exception during authentication\njava.net.SocketException: Connection reset")
        val ae = log.authException()
        expect(ae != null && ae.message == "java.net.SocketException: Connection reset") { "kept: $ae" }
        dropped(map(authFail, log), "2-arg log")
    }
    T.check("ssh.fix46b auth: a server silent through user auth (SocketTimeoutException logged) → TimedOut(AUTH), not AuthFailed") {
        val log = authLog()
        val to = SocketTimeoutException("Read timed out")
        log.log(2, "an exception during authentication\n$to", to)
        val err = map(authFail, log)
        expect(err is NetError.TimedOut && err.step == RouteStep.AUTH) { "got ${err.javaClass.simpleName} ${err.step}" }
    }

    // --- a real refusal keeps 「Sign-in refused」 ------------------------------------------------------------------------------
    T.check("ssh.fix46b auth: every method rejected, connection open, nothing logged → AuthFailed (Sign-in refused) as before") {
        val err = map(authFail)
        expect(err is SshError.AuthFailed) { "got ${err.javaClass.simpleName}: ${err.message}" }
        expectEq("auth_failed", err.code, "code")
        expectEq(listOf("publickey", "password"), (err as SshError.AuthFailed).serverAllows, "server allows (parsed as before)")
    }
    T.check("ssh.fix46b auth: a logged userauth exception that is NOT a drop (e.g. a key file problem) still ends in AuthFailed") {
        val log = authLog()
        val other = IOException("invalid privatekey: [B@1b6d3586")
        log.log(2, "an exception during authentication\n$other", other)
        expect(map(authFail, log) is SshError.AuthFailed) { "not a drop → refusal stays" }
    }
    T.check("ssh.fix46b auth: KbdAbort's 'Auth fail (keyboard-interactive: no answer)' path is untouched (AuthFailed)") {
        val err = SshSession.mapConnectFailure(com.lulabs.consolu.core.ssh.KbdAbort(noPrompter = true), spec, authLog(),
            VerifyingHostKeys(spec, SessionLog(null)), Prompts(false, null), tracked(), null)
        expect(err is SshError.AuthFailed) { "got ${err.javaClass.simpleName}" }
    }

    // --- F43b-3: a reset during the handshake (banner / key exchange) ---------------------------------------------------------
    fun kexLog(): SessionLog = SessionLog(null).also { it.log(1, "Remote version string: SSH-2.0-OpenSSH_9.6p1") }
    T.check("ssh.fix46b handshake: JSch 'Session.connect: sun.net.ConnectionResetException: Connection reset' (the phone's Details) → ConnectionLost") {
        val err = map(JSchException("Session.connect: sun.net.ConnectionResetException: Connection reset"), kexLog())
        expect(err is NetError.ConnectionLost) { "got ${err.javaClass.simpleName}: ${err.message}" }
        expectEq(RouteStep.HOST_KEY, err.step, "step = where the log was")
        expectEq("lost", err.code, "code (→ CONNECTION_DROPPED, retryable; was protocol → Unexpected reply)")
    }
    T.check("ssh.fix46b handshake: the same with the reset as the cause (write-side, TrackedInput saw nothing) → ConnectionLost") {
        val reset = SocketException("Connection reset")
        val err = map(JSchException("Session.connect: $reset", reset), kexLog())
        expect(err is NetError.ConnectionLost && err.cause === reset) { "got ${err.javaClass.simpleName} cause=${err.cause}" }
        val pipe = SocketException("Broken pipe")
        expect(map(JSchException("Session.connect: $pipe", pipe), kexLog()) is NetError.ConnectionLost) { "broken pipe" }
        val eof = EOFException("connection closed in a WebSocket control frame")
        expect(map(JSchException("Session.connect: $eof", eof), kexLog()) is NetError.ConnectionLost) { "ws eof" }
    }
    T.check("ssh.fix46b handshake: genuine protocol answers keep their cards (not SSH / no common algorithm / other)") {
        val bad = map(JSchException("invalid server's version string"), SessionLog(null))
        expect(bad is SshError.NotSsh) { "bad banner → NotSsh, got ${bad.javaClass.simpleName}" }
        val alg = map(JSchException("Algorithm negotiation fail: algorithmName=\"cipher.c2s\" jschProposal=\"aes128-ctr\" serverProposal=\"3des-cbc\""), kexLog())
        expectEq("no_common_algorithm", alg.code, "no common algorithm")
        val odd = map(JSchException("invalid protocol(newkeys): 21"), kexLog())
        expect(odd is SshError.Protocol) { "a real protocol oddity stays Protocol (Unexpected reply), got ${odd.javaClass.simpleName}" }
    }
    T.check("ssh.fix46b handshake: a non-SSH peer that resets right after its first line is still 'not SSH'") {
        val t = TrackedInput(object : InputStream() {
            var sent = false
            override fun read(): Int = throw IOException("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent) throw SocketException("Connection reset")
                sent = true
                val line = "HTTP/1.1 400 Bad Request\r\n".toByteArray()
                System.arraycopy(line, 0, b, off, line.size)
                return line.size
            }
        })
        runCatching { t.read(ByteArray(64), 0, 64) }
        val reset = SocketException("Connection reset")
        // TrackedInput hasn't seen the reset (it came on the write side): the cause chain has it
        val err = SshSession.mapConnectFailure(JSchException("Session.connect: $reset", reset), spec, SessionLog(null),
            VerifyingHostKeys(spec, SessionLog(null)), Prompts(true, null), t, null)
        expect(err is SshError.NotSsh) { "got ${err.javaClass.simpleName}: ${err.message}" }
    }

    // --- HandshakeDrops, the pure rule ---------------------------------------------------------------------------------------
    T.check("ssh.fix46b HandshakeDrops: drops vs not") {
        for (d in listOf<Throwable>(SocketException("Connection reset"), SocketException("Socket closed"), EOFException(),
            IOException("Connection reset by peer"), javax.net.ssl.SSLException("Read error: ssl=0x7b: I/O error during system call, Connection reset by peer"),
            IOException("End of IO Stream Read"), JSchException("Session.connect: sun.net.ConnectionResetException: Connection reset"))) {
            expect(HandshakeDrops.dropIn(d) != null) { "drop: $d" }
        }
        for (n in listOf<Throwable>(SocketTimeoutException("Read timed out"), java.net.ConnectException("Connection refused"),
            java.net.NoRouteToHostException("No route to host"), javax.net.ssl.SSLHandshakeException("Connection reset during handshake"),
            JSchException("invalid protocol(newkeys): 21"), IOException("invalid privatekey"), JSchException("Auth fail for methods 'password'"))) {
            expect(HandshakeDrops.dropIn(n) == null) { "not a drop: $n" }
        }
        // the chain walk: a reset 3 levels down
        expect(HandshakeDrops.dropIn(JSchException("a", RuntimeException("b", IOException("c", SocketException("Connection reset"))))) != null) { "depth 3" }
    }
}
