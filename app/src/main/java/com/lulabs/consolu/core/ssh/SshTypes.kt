package com.lulabs.consolu.core.ssh

import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/*
 * Consolu core/ssh — public types (lane net). Pure Kotlin/JVM on JSch 2.28.8 + BouncyCastle lightweight.
 * Secret-bearing classes never print their contents (toString redacted).
 */

sealed class AuthMethod {
    /** Private key bytes as stored (OpenSSH v1, PEM PKCS#1/#8, PuTTY .ppk v2/v3). Consolu copies them; the caller zeroes its own arrays. */
    class PublicKey(val privateKey: ByteArray, val passphrase: ByteArray? = null, val label: String = "key") : AuthMethod() {
        override fun toString() = "PublicKey($label)"
    }

    /** UTF-8 password; also answers a single "Password:" keyboard-interactive prompt (PAM servers). */
    class Password(val password: ByteArray) : AuthMethod() {
        override fun toString() = "Password(…)"
    }

    class KeyboardInteractive(val prompter: KbdPrompter) : AuthMethod() {
        override fun toString() = "KeyboardInteractive"
    }
}

data class KbdPrompt(val text: String, val echo: Boolean)

/** Called on the connect thread; return answers (same count as prompts) or null to cancel. May block on UI. */
fun interface KbdPrompter {
    fun prompt(name: String, instruction: String, prompts: List<KbdPrompt>): List<String>?
}

class HostKeyInfo(
    /** ConnectSpec.host (for Access routes: the Access hostname). */
    val host: String,
    val port: Int,
    /** Key type from the blob, e.g. "ssh-ed25519", "ecdsa-sha2-nistp256", "ssh-rsa" (an RSA key; signatures are rsa-sha2-*). */
    val keyType: String,
    /** "SHA256:<base64 without padding>" — same as `ssh-keygen -lf`. */
    val fingerprint: String,
    val publicKeyBlob: ByteArray,
) {
    /** Base64 of the blob, as in a known_hosts / authorized_keys line. */
    val publicKeyBase64: String get() = Base64.getEncoder().encodeToString(publicKeyBlob)

    override fun equals(other: Any?) = other is HostKeyInfo && other.host == host && other.port == port && other.publicKeyBlob.contentEquals(publicKeyBlob)
    override fun hashCode() = fingerprint.hashCode()
    override fun toString() = "HostKeyInfo($host:$port $keyType $fingerprint)"
}

/** ACCEPT vs ACCEPT_ONCE only matters to the caller (it saves the key or not). MISMATCH = the caller has a different key on file. */
enum class HostKeyDecision { ACCEPT, ACCEPT_ONCE, REJECT, MISMATCH }

/** Called once per connect on the connect thread, after key exchange and before auth. May block on UI (stay under the server's LoginGraceTime, typically 120 s). */
fun interface HostKeyVerifier {
    fun verify(info: HostKeyInfo): HostKeyDecision
}

data class ConnectSpec(
    /** Direct: the real host. Access: the Access hostname (shown, and used for HostKeyInfo.host). */
    val host: String,
    val port: Int = 22,
    val user: String,
    /** TcpTransport.factory(host, port) or AccessTransportFactory(hostname, credential). */
    val transport: TransportFactory,
    /** Tried in this order where the server allows the method. */
    val auth: List<AuthMethod>,
    val hostKeyVerifier: HostKeyVerifier,
    val timeouts: Timeouts = Timeouts(),
    /** 0 = off. A keepalive is sent after this many seconds without any data from the server. */
    val keepaliveIntervalSec: Int = 30,
    /** Disconnect (KEEPALIVE_TIMEOUT) after this many unanswered keepalives. */
    val keepaliveMaxMissed: Int = 3,
    val listener: RouteListener? = null,
    /** Key types already on file for this host (KnownHost), e.g. ["ecdsa-sha2-nistp256"] — offered first so the server shows the same key. */
    val preferredHostKeyTypes: List<String> = emptyList(),
) {
    override fun toString() = "ConnectSpec($user@$host:$port via ${transport.javaClass.simpleName}, auth=$auth)"
}

sealed class SshError(code: String, step: RouteStep?, message: String, cause: Throwable? = null) :
    ConnectError(code, step, message, cause) {

    /** The port answered, but not with an SSH banner (e.g. a web server). */
    class NotSsh(val firstLine: String) :
        SshError("not_ssh", RouteStep.SSH_BANNER, "That port isn't an SSH server.")

    class NoCommonAlgorithm(val kind: String, val detail: String) :
        SshError("no_common_algorithm", RouteStep.SSH_BANNER, "The server and Consolu have no $kind in common.")

    class HostKeyRejected(val info: HostKeyInfo) :
        SshError("host_key_rejected", RouteStep.HOST_KEY, "You didn't trust this server's host key.")

    class HostKeyMismatch(val info: HostKeyInfo) :
        SshError("host_key_mismatch", RouteStep.HOST_KEY, "The server's host key has changed. Someone may be intercepting the connection.")

    /** [tried] = methods Consolu attempted; [serverAllows] = what the server said it accepts. */
    class AuthFailed(val user: String, val tried: List<String>, val serverAllows: List<String>) :
        SshError("auth_failed", RouteStep.AUTH, authMessage(user, tried, serverAllows))

    class KeyUnusable(val label: String, val wrongPassphrase: Boolean, val needsPassphrase: Boolean = false, cause: Throwable? = null) :
        SshError(
            "key_unusable", RouteStep.AUTH,
            when {
                wrongPassphrase -> "Wrong passphrase for key $label."
                needsPassphrase -> "Key $label needs its passphrase."
                else -> "Can't read key $label."
            },
            cause,
        )

    /** The server ended the connection ([reason] = its SSH disconnect message, if any). step is null after connect. */
    class ServerClosed(step: RouteStep?, val reason: String?) :
        SshError("server_closed", step, if (reason.isNullOrBlank()) "The server closed the connection." else "The server closed the connection: $reason")

    class KeepaliveTimeout(val afterMs: Long) :
        SshError("keepalive_timeout", null, "The server stopped answering.")

    class Protocol(step: RouteStep?, val detail: String, cause: Throwable? = null) :
        SshError("protocol", step, "SSH error: $detail", cause)

    class ChannelFailed(val what: String, cause: Throwable? = null) :
        SshError("channel_failed", null, "The server refused to open a $what.", cause)

    /**
     * RC9-E16 (lane fix10b-core): the server answered the channel open with SSH_MSG_CHANNEL_OPEN_FAILURE (any RFC 4254
     * reason 1..4; OpenSSH sends 2 "open failed" when MaxSessions, default 10, is used up on this connection). Not "no
     * SFTP on this server": a fresh connection gets fresh slots. [reason] = the reason code.
     */
    class ChannelRefused(val what: String, val reason: Int, cause: Throwable? = null) :
        SshError("channel_refused", null, "The server won't open more channels on this connection. Try again to start a fresh connection.", cause)

    class Cancelled(step: RouteStep?) :
        SshError("cancelled", step, "Canceled.")

    /**
     * 0.4 (net04, P-5): a jump host answered the direct-tcpip open to the next server with reason 1
     * ADMINISTRATIVELY_PROHIBITED — its sshd doesn't allow forwarded connections (AllowTcpForwarding no / PermitOpen).
     */
    class JumpProhibited(cause: Throwable? = null) :
        SshError("jump_prohibited", RouteStep.TCP, "The jump host doesn't allow forwarded connections.", cause)

    /**
     * 0.4 (net04, P-5): a jump host couldn't open the connection to the next server ([reason] 2 CONNECT_FAILED: refused,
     * no route, or its name lookup failed there; 3 / 4 other; 0 = no answer in time). No host name in the text (logs).
     */
    class JumpUnreachable(val reason: Int, cause: Throwable? = null) :
        SshError("jump_unreachable", RouteStep.TCP, "The jump host couldn't reach the next server.", cause)

    class NotConnected :
        SshError("not_connected", null, "Not connected.")

    private companion object {
        fun authMessage(user: String, tried: List<String>, allows: List<String>): String {
            if (tried.isEmpty() && allows.isNotEmpty()) return "The server doesn't accept these sign-in methods for $user (it allows: ${allows.joinToString(", ")})."
            return "The server didn't accept the credentials for $user."
        }
    }
}

data class Disconnect(val kind: Kind, val error: ConnectError?) {
    enum class Kind { USER, SERVER, KEEPALIVE_TIMEOUT, NETWORK }
}

/** Fires at most once per established session, on an internal thread. */
fun interface DisconnectListener {
    fun onDisconnect(d: Disconnect)
}

/** Lets another thread abort a connect in progress (closes the transport). */
class CancelSignal {
    @Volatile
    var isCancelled = false
        private set
    private val actions = CopyOnWriteArrayList<() -> Unit>()

    fun cancel() {
        isCancelled = true
        for (a in actions) try {
            a()
        } catch (_: Exception) {
        }
    }

    internal fun onCancel(a: () -> Unit) {
        actions.add(a)
        if (isCancelled) a()
    }

    internal fun clear() = actions.clear()
}

data class Negotiated(
    val kex: String,
    val hostKeyAlgorithm: String,
    val cipherC2S: String,
    val cipherS2C: String,
    /** null for AEAD ciphers (chacha20-poly1305, aes-gcm). */
    val macC2S: String?,
    val macS2C: String?,
)

/** term: adapts 1:1 to com.lulabs.consolu.term.TerminalTransport. */
interface ShellChannel : java.io.Closeable {
    /** PTY output (stdout+stderr merged by the server). read() returns -1 when the channel ends. */
    val input: java.io.InputStream

    /** Keystrokes. Every write() is sent immediately (flush() is a no-op). */
    val output: java.io.OutputStream

    /**
     * window-change; cheap, any thread (incl. Android's main thread: the request is written on an SSH worker thread, a
     * burst coalesces to the newest size), ignored after close.
     */
    fun resize(cols: Int, rows: Int, widthPx: Int, heightPx: Int)

    val exitStatus: Int?
    val exitSignal: String?
    val isOpen: Boolean

    /** Called once when the channel ends, on an internal thread. If it already ended, called immediately. */
    fun setOnClosed(listener: ((ShellEnd) -> Unit)?)

    override fun close()
}

data class ShellEnd(val kind: Kind, val exitStatus: Int?, val exitSignal: String?, val error: ConnectError?) {
    /** EXITED = the remote shell/command ended; DISCONNECTED = the SSH connection ended; CLOSED = closed by this app (or by the server without an exit status). */
    enum class Kind { EXITED, DISCONNECTED, CLOSED }
}

class ExecResult(
    val stdout: ByteArray,
    val stderr: ByteArray,
    val exitCode: Int?,
    val exitSignal: String?,
    val timedOut: Boolean,
    /** true if output beyond maxOutputBytes was dropped (the command still ran to completion). */
    val truncated: Boolean,
) {
    val stdoutText: String get() = String(stdout, Charsets.UTF_8)
    val stderrText: String get() = String(stderr, Charsets.UTF_8)
    override fun toString() = "ExecResult(exit=$exitCode, signal=$exitSignal, out=${stdout.size}B, err=${stderr.size}B, timedOut=$timedOut, truncated=$truncated)"
}

object SshCommands {
    /** Attach to (or create) tmux session "consolu"; plain login shell if tmux isn't installed. Use as openShell(command = …). */
    const val TMUX_ATTACH = "command -v tmux >/dev/null 2>&1 && exec tmux new -A -s consolu || exec \"\$SHELL\" -l"
}

object SshFingerprint {
    /** "SHA256:<base64 no padding>" of a public key blob = `ssh-keygen -l -E sha256`. */
    fun sha256(publicKeyBlob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(publicKeyBlob))

    /** The key type string at the start of an SSH public key blob ("ssh-ed25519"), or "unknown". */
    fun keyType(publicKeyBlob: ByteArray): String {
        if (publicKeyBlob.size < 4) return "unknown"
        val n = ((publicKeyBlob[0].toInt() and 0xff) shl 24) or ((publicKeyBlob[1].toInt() and 0xff) shl 16) or
            ((publicKeyBlob[2].toInt() and 0xff) shl 8) or (publicKeyBlob[3].toInt() and 0xff)
        if (n <= 0 || n > 64 || 4 + n > publicKeyBlob.size) return "unknown"
        return String(publicKeyBlob, 4, n, Charsets.US_ASCII)
    }
}
