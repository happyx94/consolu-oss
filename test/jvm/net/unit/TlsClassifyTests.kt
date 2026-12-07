package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.TlsReason
import java.io.EOFException
import java.net.SocketException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/*
 * 1.2.6 fix59 (rev-vc53 MUST-2): Dialer.classifyTls splits a non-certificate TLS failure into INTERRUPTED (the network cut
 * the handshake off: reset / EOF / peer shut down → "Try again") and HANDSHAKE (it keeps failing: plaintext on :443, a
 * handshake_failure alert → the Access-hostname card). Certificate verdicts are unchanged.
 */
fun tlsClassifyTests() {
    fun eq(name: String, want: TlsReason, e: Throwable) = T.check("tls-classify $name") {
        val got = com.lulabs.consolu.core.net.Dialer.classifyTls(e)
        if (got != want) throw AssertionError("$name: want $want, got $got")
    }
    eq("reset", TlsReason.INTERRUPTED, SSLException("Read error", SocketException("Connection reset")))
    eq("socket", TlsReason.INTERRUPTED, SocketException("Connection reset by peer"))
    eq("eof", TlsReason.INTERRUPTED, SSLHandshakeException("Remote host terminated the handshake").apply { initCause(EOFException("SSL peer shut down incorrectly")) })
    eq("eof-bare", TlsReason.INTERRUPTED, EOFException())
    eq("peer-shut", TlsReason.INTERRUPTED, SSLException("SSL peer shut down incorrectly"))
    eq("broken-pipe", TlsReason.INTERRUPTED, SSLException("Broken pipe"))
    // rev-vc53b SHOULD-A: Android (Conscrypt) wording, no socket cause underneath
    eq("android-peer", TlsReason.INTERRUPTED, SSLHandshakeException("Connection closed by peer"))
    eq("android-closed", TlsReason.INTERRUPTED, SSLException("Connection closed"))
    eq("plaintext", TlsReason.HANDSHAKE, SSLException("Unrecognized SSL message, plaintext connection?"))
    eq("alert", TlsReason.HANDSHAKE, SSLHandshakeException("Received fatal alert: handshake_failure"))
    eq("protocol-version", TlsReason.HANDSHAKE, SSLHandshakeException("Received fatal alert: protocol_version"))
    eq("untrusted", TlsReason.UNTRUSTED_CERT, SSLHandshakeException("PKIX path building failed: unable to find valid certification path"))
    eq("certpath", TlsReason.UNTRUSTED_CERT, SSLHandshakeException("x").apply { initCause(CertPathValidatorException("bad")) })
    eq("mismatch", TlsReason.HOSTNAME_MISMATCH, SSLException("No subject alternative DNS name matching x found."))
    // A certificate verdict wins even when the chain also holds a socket error.
    eq("cert-first", TlsReason.UNTRUSTED_CERT, SSLHandshakeException("trust anchor for certification path not found.").apply { initCause(SocketException("Connection reset")) })
}

/*
 * 1.2.7 fix60: rev-vc53b NIT-A (Conscrypt's protocol "Read error" stays HANDSHAKE; a syscall read error is cut off) and
 * NIT-D (the reason → code mapping, NetCodes.of, run for real).
 */
fun netCodesTests() {
    fun cls(name: String, want: TlsReason, e: Throwable) = T.check("tls-classify $name") {
        val got = com.lulabs.consolu.core.net.Dialer.classifyTls(e)
        if (got != want) throw AssertionError("$name: want $want, got $got")
    }
    cls("conscrypt-read-protocol", TlsReason.HANDSHAKE,
        SSLException("Read error: ssl=0x7b: Failure in SSL library, usually a protocol error"))
    cls("conscrypt-read-syscall", TlsReason.INTERRUPTED,
        SSLException("Read error: ssl=0x7b: I/O error during system call, Connection timed out"))
    cls("conscrypt-aborted-reset", TlsReason.INTERRUPTED,
        SSLHandshakeException("SSL handshake aborted: ssl=0x7b: I/O error during system call, Connection reset by peer"))
    cls("conscrypt-wrong-version", TlsReason.HANDSHAKE,
        SSLHandshakeException("SSL handshake aborted: ssl=0x7b: Failure in SSL library, usually a protocol error\nerror:100000f7:SSL routines:OPENSSL_internal:WRONG_VERSION_NUMBER"))
    fun code(name: String, want: String, e: com.lulabs.consolu.core.net.ConnectError) = T.check("net-code $name") {
        val got = com.lulabs.consolu.core.net.NetCodes.of(e)
        if (got != want) throw AssertionError("$name: want $want, got $got")
    }
    code("interrupted", "tls_handshake", NetError.TlsFailed("h", TlsReason.INTERRUPTED, null))
    code("handshake", "tls_rejected", NetError.TlsFailed("h", TlsReason.HANDSHAKE, null))
    code("untrusted", "tls", NetError.TlsFailed("h", TlsReason.UNTRUSTED_CERT, null))
    code("mismatch", "tls", NetError.TlsFailed("h", TlsReason.HOSTNAME_MISMATCH, null))
    code("refused", "refused", NetError.Refused("h", 22, null))
    code("unreachable", "unreachable", NetError.Unreachable("h", null))
    code("dns", "dns", NetError.DnsFailed("h", null))
    // 1.2.8 fix61 (rev-vc54b NIT-3): always registered, so a pass counts too
    T.check("net-code constants") {
        if (com.lulabs.consolu.core.net.NetCodes.TLS_HANDSHAKE != "tls_handshake" || com.lulabs.consolu.core.net.NetCodes.TLS_REJECTED != "tls_rejected")
            throw AssertionError("NetCodes constants changed")
    }
}
