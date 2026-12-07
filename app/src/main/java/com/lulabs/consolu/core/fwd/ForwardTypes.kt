package com.lulabs.consolu.core.fwd

import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.SshError
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lu Labs (Consolu 0.4 "Power", lane net04): port forwarding types (POWER_CONTRACT §3, P-3/P-4). Pure Kotlin, no android.*.
 */
enum class ForwardState { STOPPED, STARTING, LISTENING, FAILED }

/** Where forward listeners bind (POWER_CONTRACT P-3, revised 15:35; review sec-0.4 F-1). */
object ForwardAddress {
    /**
     * IPv4 127.0.0.1 exactly — the address the app shows, copies and tests. Never `InetAddress.getLoopbackAddress()`:
     * Android's libcore may answer ::1 there, and a listener on ::1 refuses connections to 127.0.0.1.
     */
    val LOOPBACK_V4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
}

/**
 * One ceiling on live forwarded connections shared by every forward of the app (review sec-0.4 F-3: 128 in total), on top of
 * [ForwardLimits.maxConnections] per forward. A connection over either limit is accepted and closed at once and counted in
 * [Forwarder.rejectedConnections]. No idle timeout (C08 15:40: server-first protocols such as SSH, SMTP, MySQL send first).
 */
class ConnectionBudget(val max: Int = DEFAULT_MAX) {
    private val used = AtomicInteger(0)

    /** Connections holding a slot now. */
    val inUse: Int get() = used.get()

    /** Takes a slot; false = all [max] are in use. */
    fun tryAcquire(): Boolean {
        while (true) {
            val n = used.get()
            if (n >= max) return false
            if (used.compareAndSet(n, n + 1)) return true
        }
    }

    /** Gives back a slot taken by [tryAcquire] (exactly once per slot). */
    fun release() {
        used.decrementAndGet()
    }

    companion object {
        const val DEFAULT_MAX = 128
    }
}

/**
 * One forward's state as the UI shows it. [errorCode]: [ForwardErrors] (PORT_IN_USE, BIND_DENIED, SESSION_ENDED, OPEN_FAILED,
 * BAD_SPEC, FAILED) — on a FAILED forward why it failed; on a LISTENING one the last connection that couldn't be opened (the
 * forward keeps listening). [lastError] = a short fixed phrase, never a host name, address or server text (redacted).
 */
class ForwardStatus(
    val spec: ForwardSpec,
    val state: ForwardState,
    val openConnections: Int,
    val totalConnections: Long,
    val bytesUp: Long,
    val bytesDown: Long,
    val errorCode: String?,
    val lastError: String?,
) {
    override fun toString() =
        "ForwardStatus(${spec.kind.key}:${spec.bindPort} $state open=$openConnections total=$totalConnections up=$bytesUp down=$bytesDown err=$errorCode)"

    companion object {
        fun stopped(spec: ForwardSpec, errorCode: String? = null, lastError: String? = null) =
            ForwardStatus(spec, ForwardState.STOPPED, 0, 0, 0, 0, errorCode, lastError)

        fun failed(spec: ForwardSpec, errorCode: String, lastError: String?) =
            ForwardStatus(spec, ForwardState.FAILED, 0, 0, 0, 0, errorCode, lastError)
    }
}

/** Error codes of [ForwardStatus.errorCode] (UPPERCASE: never mistaken for a connection netCode). */
object ForwardErrors {
    /** Another app (or another forward) already listens on 127.0.0.1:bindPort. */
    const val PORT_IN_USE = "PORT_IN_USE"
    /** The system refused the bind (permission). */
    const val BIND_DENIED = "BIND_DENIED"
    /** The SSH session isn't connected (dropped / reconnecting / closed). */
    const val SESSION_ENDED = "SESSION_ENDED"
    /** The server wouldn't open the forwarded connection (refused, unreachable destination, forwarding off). */
    const val OPEN_FAILED = "OPEN_FAILED"
    /** The spec doesn't validate (port range, missing destination). */
    const val BAD_SPEC = "BAD_SPEC"
    /** Anything else (the listener failed while running). */
    const val FAILED = "FAILED"
}

/** Engine limits (P-3/P-4); tests shrink them. */
data class ForwardLimits(
    /** Concurrent connections per forward; more are accepted and closed at once. */
    val maxConnections: Int = 64,
    /** SOCKS handshake budget, all reads together. */
    val handshakeTimeoutMs: Long = 10_000,
    /** Pump buffer per direction. */
    val bufferBytes: Int = 32 * 1024,
    val acceptBacklog: Int = 50,
)

/**
 * Opens one direct-tcpip channel on the SSH session: [host]:[port] as the SERVER sees it (a SOCKS domain is passed as a name;
 * the server resolves it), [originPort] = the phone-side client port. Blocking (the server's answer); called on a forwarder
 * thread. Throws [OpenFailed] (or any exception, classified by [OpenFailed.of]).
 */
fun interface ChannelOpener {
    @Throws(IOException::class)
    fun open(host: String, port: Int, originPort: Int): RawChannel
}

/**
 * Why a channel couldn't be opened. [sessionEnded] = the session isn't connected; [reason] = the SSH open-failure reason code
 * (RFC 4254 §5.1: 1 prohibited, 2 connect failed, 3 unknown type, 4 resource shortage) when the server answered.
 */
class OpenFailed(val sessionEnded: Boolean, val reason: Int?, message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** Redacted one-liner for [ForwardStatus.lastError]. */
    val phrase: String get() = when {
        sessionEnded -> "not connected"
        reason == 1 -> "the server doesn't allow forwarding (reason 1)"
        reason == 2 -> "the server couldn't connect (reason 2)"
        reason != null -> "the server refused (reason $reason)"
        else -> message ?: "open failed"
    }

    companion object {
        /** Classifies anything an opener threw (SshError / OpenFailed / other) — walks the cause chain. */
        fun of(t: Throwable): OpenFailed {
            if (t is OpenFailed) return t
            var c: Throwable? = t
            var depth = 0
            while (c != null && depth++ < 8) {
                when (c) {
                    is OpenFailed -> return c
                    is SshError.ChannelRefused -> return OpenFailed(false, c.reason, "refused", t)
                    is SshError.NotConnected -> return OpenFailed(true, null, "not connected", t)
                    is SshError.ChannelFailed -> return OpenFailed(false, null, "channel failed", t)
                    else -> {}
                }
                c = c.cause
            }
            return OpenFailed(false, null, t.javaClass.simpleName.ifEmpty { "error" }, t)
        }
    }
}
