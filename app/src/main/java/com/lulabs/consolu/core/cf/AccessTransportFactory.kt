package com.lulabs.consolu.core.cf

import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.net.WebSocketTransport
import java.net.URI

/**
 * SSH over WebSocket to wss://<hostname>/ through Cloudflare Access — the same request `cloudflared access ssh`
 * makes (Host = hostname, Upgrade: websocket, credential headers). The tunnel's ingress rule decides the real SSH server.
 * An expired app token fails fast (no network) with [AccessError.TokenExpired].
 */
class AccessTransportFactory(
    val hostname: String,
    val credential: AccessCredential,
    private val extraHeaders: List<Pair<String, String>> = emptyList(),
) : TransportFactory {

    override fun open(timeouts: Timeouts, listener: RouteListener?): StreamTransport {
        val host = accessWireHost(hostname) // 1.2 int12 (host12 R-1) + fix52 (MUST-1): IDN → strict ASCII for the wss:// URI and Host header, or AccessHostRejected
        val cred = credential
        if (cred is AccessCredential.AppToken) {
            val exp = AccessJwt.parse(cred.jwt)?.expMs
            if (exp != null && System.currentTimeMillis() + 30_000 >= exp) {
                val e = AccessError.TokenExpired(host, exp)
                listener?.onStep(RouteStep.ACCESS, StepResult.Failed(e, 0))
                throw e
            }
        }
        val headers = ArrayList<Pair<String, String>>()
        headers.add("User-Agent" to AccessHeaders.USER_AGENT)
        headers.addAll(AccessHeaders.forCredential(cred))
        headers.addAll(extraHeaders)
        val t0 = System.nanoTime()
        try {
            return WebSocketTransport.connect(URI("wss", host, "/", null), headers, timeouts, listener, RouteStep.ACCESS)
        } catch (e: NetError.UpgradeRejected) {
            val ae = AccessClassifier.classify(e.response, host, cred)
            listener?.onStep(RouteStep.ACCESS, StepResult.Failed(ae, (System.nanoTime() - t0) / 1_000_000))
            throw ae
        } catch (e: ConnectError) {
            throw e
        }
    }

    override fun toString() = "AccessTransportFactory($hostname, $credential)"
}
