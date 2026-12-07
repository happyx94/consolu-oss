package com.lulabs.consolu.core.cf

import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteStep

/**
 * 1.2 fix52 (sec-vc47 MUST-1): the Access hostname can't be turned into a safe wire name ([AccessHost.asciiOrNull] =
 * null: an IDNA2003/2008 deviation or silently-dropped character, or not a strict host name after conversion); nothing
 * was sent. Code "bad_host_name" (service NET_CODES → the "This host name can't be used" card, action Edit). Its own
 * file (not in AccessHost.kt, which stays free of core/net for the suites that compile it alone) and not an [AccessError]
 * (that class stays sealed as it is).
 */
class AccessHostRejected(val hostname: String) :
    ConnectError(CODE, RouteStep.ACCESS, "The Cloudflare Access host name can't be used safely.") {
    companion object {
        const val CODE = "bad_host_name"
    }
}

/** fix52: the wire host for every Access request (WebSocket, sign-in, edge check); never the raw Unicode name. */
internal fun accessWireHost(hostname: String): String = AccessHost.asciiOrNull(hostname) ?: throw AccessHostRejected(hostname)
