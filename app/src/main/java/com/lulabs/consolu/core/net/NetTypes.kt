package com.lulabs.consolu.core.net

/*
 * Consolu core/net — shared connect-path types (lane net). Pure Kotlin/JVM: no android.* here.
 * Every failure on the connect path is a ConnectError: a stable `code` for the UI to localize, the RouteStep it
 * belongs to, and a short English message as fallback. Messages never contain secrets (tokens, passwords, keys).
 */

/** The "Test route" checklist steps, in the order a connect walks through them. */
enum class RouteStep(val label: String) {
    DNS("looking up the host"),
    TCP("connecting"),
    TLS("setting up the secure connection"),
    ACCESS("checking Cloudflare Access"),
    SSH_BANNER("waiting for the SSH server"),
    HOST_KEY("checking the host key"),
    AUTH("signing in"),
}

/** Base of every connect / session failure. */
abstract class ConnectError(
    val code: String,
    val step: RouteStep?,
    message: String,
    cause: Throwable? = null,
) : java.io.IOException(message, cause)

enum class TlsReason(val text: String) {
    UNTRUSTED_CERT("the certificate isn't trusted"),
    HOSTNAME_MISMATCH("the certificate is for a different name"),
    HANDSHAKE("the secure handshake failed"),

    /** 1.2.6 fix59 (rev-vc53 MUST-2): the handshake was cut off by the network (reset / EOF / peer shut down). */
    INTERRUPTED("the secure handshake was cut off"),
}

/** core.net failures. */
sealed class NetError(code: String, step: RouteStep, message: String, cause: Throwable?) :
    ConnectError(code, step, message, cause) {

    class DnsFailed(val host: String, cause: Throwable?) :
        NetError("dns", RouteStep.DNS, "Can't find $host.", cause)

    class Refused(val host: String, val port: Int, cause: Throwable?) :
        NetError("refused", RouteStep.TCP, "$host:$port refused the connection.", cause)

    class Unreachable(val host: String, cause: Throwable?) :
        NetError("unreachable", RouteStep.TCP, "No route to $host. Check your network.", cause)

    class TimedOut(step: RouteStep, val afterMs: Long, cause: Throwable?) :
        NetError("timeout", step, "Timed out while ${step.label}.", cause)

    class TlsFailed(val host: String, val reason: TlsReason, cause: Throwable?) :
        NetError("tls", RouteStep.TLS, "Secure connection to $host failed: ${reason.text}.", cause)

    /** The server answered the WebSocket upgrade with something other than 101 (core.cf classifies Access answers first). */
    class UpgradeRejected(val host: String, val response: HttpHead) :
        NetError("ws_rejected", RouteStep.TLS, "$host didn't accept the connection (HTTP ${response.status}).", null)

    /** Malformed WebSocket traffic (bad accept key, bad frame). */
    class WebSocketProtocol(val detail: String, cause: Throwable? = null) :
        NetError("ws_protocol", RouteStep.TLS, "Connection error: $detail.", cause)

    /** The platform's HTTP proxy refused or failed the CONNECT ([status] 0 = no HTTP answer). */
    class ProxyFailed(val proxyHost: String, val proxyPort: Int, val status: Int, cause: Throwable?) :
        NetError("proxy", RouteStep.TCP, if (status > 0) "The network's proxy refused the connection (HTTP $status)." else "The network's proxy failed.", cause)

    class ConnectionLost(step: RouteStep, cause: Throwable?) :
        NetError("lost", step, "Connection lost.", cause)
}

/** An HTTP response head (status line + headers) plus the first bytes of the body, for diagnosis. */
data class HttpHead(
    val status: Int,
    val reason: String,
    val headers: List<Pair<String, String>>,
    /** Up to 4 KiB of the response body (non-101 answers only), decoded as UTF-8 with replacement. */
    val bodySnippet: String = "",
) {
    /** First value of [name], case-insensitive, or null. */
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun headerValues(name: String): List<String> = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
}

/** Per-step progress (Test route sheet, connect log). Called on the connecting thread; keep it quick. */
fun interface RouteListener {
    fun onStep(step: RouteStep, result: StepResult)
}

sealed class StepResult {
    object Started : StepResult() {
        override fun toString() = "Started"
    }

    /** [detail] e.g. "192.0.2.17" (RFC 5737 example address), "TLSv1.3", "SSH-2.0-OpenSSH_10.3", "SHA256:…", "publickey". */
    data class Ok(val detail: String, val elapsedMs: Long) : StepResult()

    data class Failed(val error: ConnectError, val elapsedMs: Long) : StepResult()

    /** Not applicable to this route (TLS/ACCESS on Direct). */
    object Skipped : StepResult() {
        override fun toString() = "Skipped"
    }
}

data class Timeouts(
    /** DNS + TCP connect (per attempt budget). */
    val connectMs: Int = 15_000,
    /** TLS + WebSocket upgrade + SSH banner/kex/auth reads. */
    val handshakeMs: Int = 20_000,
)

/**
 * A byte stream the SSH layer rides (TCP socket or WebSocket). One reader thread and one writer thread may use it
 * concurrently; [close] may be called from any thread and unblocks both.
 */
interface StreamTransport : java.io.Closeable {
    /** read() returns -1 on a clean end of stream (peer closed / WebSocket close frame). */
    val input: java.io.InputStream
    val output: java.io.OutputStream

    /** "tcp 192.0.2.10:22", "wss ssh.example.com" (route kind + endpoint, for logs and the host info sheet). */
    val description: String

    /** 0 = infinite. A timeout throws java.net.SocketTimeoutException and the stream stays usable (no bytes lost). */
    fun setReadTimeoutMs(ms: Int)

    /**
     * WebSocket routes: the close code the peer sent (1006 = the connection dropped without a close frame), null while
     * open and on plain TCP. A transport that wraps another MUST forward its inner transport's value (fix4-rf
     * F4-SHOULD-1: a wrapper that didn't hid every Cloudflare edge close code from SshSession's end-of-session reason).
     */
    val peerCloseCode: Int? get() = null

    /**
     * 0.2 conn-fix (gap 9 diagnostics): WebSocket pings the peer sent so far; null on plain TCP. A wrapping transport MUST
     * forward its inner transport's value (like [peerCloseCode]).
     */
    val pingStats: PingStats? get() = null

    /**
     * 0.3 (conn03, RC12-X03): the reason text of the peer's WebSocket close frame (null on TCP, while open, or none sent).
     * Free text from the edge: scrub it before it reaches a log. A wrapping transport MUST forward it (like [peerCloseCode]).
     */
    val peerCloseReasonText: String? get() = null

    /**
     * 0.4 (net04, drops04 F2): the Cloudflare edge data centre this connection went through — the IATA-style code at the
     * end of the 101's `CF-RAY` (`a5a0c22ce88d4818-LAX` → "LAX"; [edgeColoOf]); null on TCP or when the edge sent none.
     * A 3–4 letter code only, never an IP; for the on-device log (route moves vs our own drops). A wrapping transport
     * MUST forward it (like [peerCloseCode]).
     */
    val edgeColo: String? get() = null

    /** Idempotent. */
    override fun close()
}

/**
 * WebSocket ping diagnostics: [count] pings received, [maxGapMs] longest gap between two (or open → first), [lastAgeMs] since
 * the last (-1 = none). 0.3 (conn03): our own pings — [sent], [skipped] (writer busy), [pongs] back, [lastRttMs] (-1 = none).
 */
data class PingStats(
    val count: Int,
    val maxGapMs: Long,
    val lastAgeMs: Long,
    val sent: Int = 0,
    val pongs: Int = 0,
    val lastRttMs: Long = -1,
    val skipped: Int = 0,
)

fun interface TransportFactory {
    fun open(timeouts: Timeouts, listener: RouteListener?): StreamTransport
}

/**
 * 0.4 (net04, drops04 F2): the edge colo of a `CF-RAY` header value ("a5a0c22ce88d4818-LAX" → "LAX"): the part after the
 * last '-', kept only when it is 3–4 letters A–Z; anything else (missing, no '-', digits, lower case, longer) → null.
 */
fun edgeColoOf(cfRay: String?): String? {
    val v = cfRay?.trim() ?: return null
    val i = v.lastIndexOf('-')
    if (i <= 0) return null
    val c = v.substring(i + 1)
    return c.takeIf { it.length in 3..4 && it.all { ch -> ch in 'A'..'Z' } }
}

/** Small helper for step timing + listener calls. */
internal class StepClock(private val listener: RouteListener?) {
    private var t0 = 0L
    fun start(step: RouteStep) {
        t0 = System.nanoTime()
        listener?.onStep(step, StepResult.Started)
    }

    fun elapsedMs(): Long = (System.nanoTime() - t0) / 1_000_000

    fun ok(step: RouteStep, detail: String) {
        listener?.onStep(step, StepResult.Ok(detail, elapsedMs()))
    }

    fun fail(step: RouteStep, e: ConnectError): ConnectError {
        listener?.onStep(step, StepResult.Failed(e, elapsedMs()))
        return e
    }

    fun skip(step: RouteStep) {
        listener?.onStep(step, StepResult.Skipped)
    }
}

/**
 * 1.2.7 fix60 (rev-vc53b NIT-D): net's code for a [ConnectError], with "tls" split by reason (certificate verdicts keep
 * "tls"; a handshake cut off by the network → [TLS_HANDSHAKE] = Try again; any other handshake failure → [TLS_REJECTED]
 * = the Access-hostname card). Pure, so net_unit runs it; NetSshConnector.netCodeOf delegates here. The two values must
 * equal ConnectFailure.NET_TLS_HANDSHAKE / NET_TLS_REJECTED in service/SshConnector.kt (Fix60Test pins both literals).
 */
object NetCodes {
    const val TLS_HANDSHAKE = "tls_handshake"
    const val TLS_REJECTED = "tls_rejected"

    fun of(e: ConnectError): String {
        if (e is NetError.TlsFailed) return when (e.reason) {
            TlsReason.INTERRUPTED -> TLS_HANDSHAKE
            TlsReason.HANDSHAKE -> TLS_REJECTED
            else -> e.code
        }
        return e.code
    }
}
