package com.lulabs.consolu.core.ssh

import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TransportFactory
import java.io.InputStream
import java.io.OutputStream

/**
 * Lu Labs (Consolu) 0.4 (lane net04, POWER_CONTRACT P-5): the [StreamTransport] of a jump chain's next leg — a direct-tcpip
 * channel ([RawChannelRequest.DirectTcpip]) on the previous hop's [SshSession] to the next server's hostname:port. The
 * next hop's (or the target's) own SshSession rides it through the same TransportProxy as a TCP / Access transport, so
 * its key exchange, host-key check, auth and keepalive are the normal code path, end to end encrypted to that server
 * (the hop only relays bytes).
 *
 * Ends: the previous hop's connection ending ends this channel (RawChannelImpl.sessionEnded → [input] EOF), which ends
 * the session riding it — a drop anywhere upstream reaches the target. [close] closes only this channel.
 */
class HopTransport internal constructor(private val raw: RawChannel, override val description: String) : StreamTransport {
    override val input: InputStream get() = raw.input
    override val output: OutputStream get() = raw.output

    /** Handshake read timeouts (SshSession / PromptWatchTransport), on the channel's receive pipe; 0 = wait forever. */
    override fun setReadTimeoutMs(ms: Int) {
        (raw as? RawChannelImpl)?.setReadTimeoutMs(ms)
    }

    /** Idempotent (RawChannel.close). */
    override fun close() = raw.close()

    /** The channel is still open (tests). */
    val isOpen: Boolean get() = raw.isOpen

    companion object {
        /**
         * Opens the leg when the next session's connect starts: a direct-tcpip channel on [via] to [host]:[port]
         * (ASCII hostname; resolved by the hop). Reports [RouteStep.TCP] Started / Ok("direct-tcpip") / Failed to the
         * listener. Errors (ConnectError): [via] gone → its own end error or [SshError.NotConnected]; the hop's sshd
         * refusing forwarding → [SshError.JumpProhibited]; the hop unable to reach host:port (or no answer within
         * Timeouts.connectMs) → [SshError.JumpUnreachable]. [description] is for logs and the info sheet: no host names.
         */
        fun factory(via: SshSession, host: String, port: Int, description: String): TransportFactory = TransportFactory { t, l ->
            val t0 = System.nanoTime()
            l?.onStep(RouteStep.TCP, StepResult.Started)
            val raw = try {
                via.openRaw(RawChannelRequest.DirectTcpip(host, port), timeoutMs = t.connectMs.toLong().coerceAtLeast(1))
            } catch (e: ConnectError) {
                val err = legError(e)
                l?.onStep(RouteStep.TCP, StepResult.Failed(err, (System.nanoTime() - t0) / 1_000_000))
                throw err
            }
            l?.onStep(RouteStep.TCP, StepResult.Ok("direct-tcpip", (System.nanoTime() - t0) / 1_000_000))
            HopTransport(raw, description)
        }

        /** A refused / failed direct-tcpip open → the jump wording; the hop's own end (or NotConnected) passes through. */
        internal fun legError(e: ConnectError): ConnectError = when (e) {
            is SshError.ChannelRefused -> if (e.reason == 1) SshError.JumpProhibited(e) else SshError.JumpUnreachable(e.reason, e)
            is SshError.ChannelFailed -> SshError.JumpUnreachable(0, e)
            else -> e
        }
    }
}
