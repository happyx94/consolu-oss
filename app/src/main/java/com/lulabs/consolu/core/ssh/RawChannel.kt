package com.lulabs.consolu.core.ssh

import java.io.InputStream
import java.io.OutputStream

/*
 * Consolu core/ssh — 0.2 contract (coordinator C02, Nov 11, 2026). Pure Kotlin/JVM.
 *
 * A non-PTY SSH channel exposed as raw byte streams, so core/sftp can speak SFTP v3 over it without knowing JSch:
 *  - [RawChannelRequest.Subsystem] ("sftp"): the normal SFTP channel on the session that already carries the terminal
 *    (DESIGN §2: one SSH connection shared by Terminal, Files and Editor).
 *  - [RawChannelRequest.Exec]: a command without a PTY, e.g. `sudo -n /usr/lib/openssh/sftp-server` for root browsing
 *    (BUILD_BRIEF_0.2 scope item 4). Same byte protocol on stdin/stdout; stderr separate.
 *
 * Implemented by lane conn-fix (SshSession + service/SshConnection); consumed by lane sftp-core (core/sftp).
 * Changing a signature here needs the coordinator: other lanes compile against it.
 */

sealed class RawChannelRequest {
    /** SSH "subsystem" request, e.g. name = "sftp". */
    data class Subsystem(val name: String) : RawChannelRequest() {
        override fun toString() = "Subsystem($name)"
    }

    /** SSH "exec" request without a PTY. The command string never contains a secret (it may be logged as-is). */
    data class Exec(val command: String) : RawChannelRequest() {
        override fun toString() = "Exec($command)"
    }

    /**
     * 0.4 (POWER_CONTRACT §3, lane net04): an RFC 4254 §7.2 "direct-tcpip" channel — the server opens a TCP connection to
     * [host]:[port] as IT sees them ([host] may be a name: the server resolves it) and the channel carries its bytes.
     * Used by port forwards (core/fwd) and by jump-host chains (the next hop's SSH stream). [originHost]/[originPort] =
     * the connecting client on the phone (informational; loopback). No stderr; [RawChannel.exitStatus] stays null.
     * A refusal (AllowTcpForwarding no → reason 1, the destination refused / unknown → reason 2) → [SshError.ChannelRefused].
     */
    data class DirectTcpip(val host: String, val port: Int, val originHost: String = "127.0.0.1", val originPort: Int = 0) :
        RawChannelRequest() {
        override fun toString() = "DirectTcpip(<dest>:$port)" // the destination name stays out of logs
    }
}

/** Why and how a [RawChannel] ended. */
data class RawChannelEnd(
    /** exit-status sent by the server (exec; usually absent for a subsystem). */
    val exitStatus: Int?,
    /** exit-signal name, if the server sent one. */
    val exitSignal: String?,
    /** true when the channel ended because the whole SSH connection went away (drop, keepalive timeout, close). */
    val connectionLost: Boolean,
)

interface RawChannel : java.io.Closeable {
    /** Channel stdout (server → client). read() returns -1 at EOF / when the channel ends. */
    val input: InputStream

    /** Channel stdin (client → server). Writes respect the SSH window (they block while the window is full). */
    val output: OutputStream

    /** Extended data (stderr) of an exec channel; an empty stream for a subsystem. Never mixed into [input]. */
    val stderr: InputStream

    val exitStatus: Int?
    val isOpen: Boolean

    /** Called once when the channel ends, on an internal thread. If it already ended, called immediately. */
    fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?)

    /**
     * 0.4 (lane net04, additive): half-close — SSH_MSG_CHANNEL_EOF: we send no more data; [input] keeps delivering the
     * server's bytes until it closes too (a forwarded TCP client that did shutdownOutput). Idempotent; a no-op on a closed
     * channel and in implementations without half-close. Call off the main thread (it writes to the connection).
     */
    fun sendEof() {}

    /**
     * 0.5 (tools05 REQUEST, WORKSPACE_CONTRACT §9 R3, additive): SSH "signal" channel request (RFC 4254 §6.9), e.g. "TERM",
     * sent before [close] so a server that honours it ends the command. Best effort: a server may ignore it (Consolu's log
     * follows also end through core/ws's stdin watchdog). Only names of 2–8 upper-case letters; a no-op on a closed channel
     * and in implementations without it. Call off the main thread (it writes to the connection).
     */
    fun signal(name: String) {}

    /** Closes this channel only; the SSH connection and its other channels (terminal, transfers) stay up. Idempotent. */
    override fun close()
}
