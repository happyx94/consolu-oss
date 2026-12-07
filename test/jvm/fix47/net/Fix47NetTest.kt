// Lu Labs — Consolu 1.1, lane fix47 (coordinator C29), phase 2: fix45 REQUEST 1 — core/net TcpTransport's Dialer labels
// Android's ENETUNREACH / EHOSTUNREACH as Unreachable (the "Can't reach …" card), not Refused, and with several addresses
// a refusal / timeout beats a later "no route". Compiled with core/net, core/cf, core/ssh (as tools/net_unit.sh) — loopback
// only, no internet, no secrets.
package com.lulabs.consolu.fix47net

import com.lulabs.consolu.core.net.Dialer
import com.lulabs.consolu.core.net.NetError
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepClock
import com.lulabs.consolu.core.net.Timeouts
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun kind(e: Any?): String = e?.javaClass?.simpleName ?: "null"

// Android (libcore) wording, from IoBridge.connect: "failed to connect to /ADDR (port P) from /:: (port 0) after Nms: connect failed: ERRNO (text)".
private const val V6_NET = "failed to connect to /2001:db8::10 (port 22) from /:: (port 0) after 15000ms: connect failed: ENETUNREACH (Network is unreachable)"
private const val V4_HOST = "failed to connect to /192.0.2.10 (port 22) from /0.0.0.0 (port 0) after 15000ms: connect failed: EHOSTUNREACH (No route to host)"
private const val V4_REFUSED = "failed to connect to /192.0.2.10 (port 22) from /0.0.0.0 (port 0) after 3ms: connect failed: ECONNREFUSED (Connection refused)"
private const val V4_ETIMEDOUT = "failed to connect to /192.0.2.10 (port 22) from /0.0.0.0 (port 0) after 15000ms: connect failed: ETIMEDOUT (Connection timed out)"

private fun classifyCases() {
    val h = "server.example"
    check("ConnectException ENETUNREACH → Unreachable", Dialer.classify(ConnectException(V6_NET), h, 22, 5) is NetError.Unreachable,
        kind(Dialer.classify(ConnectException(V6_NET), h, 22, 5)))
    check("ConnectException EHOSTUNREACH → Unreachable", Dialer.classify(ConnectException(V4_HOST), h, 22, 5) is NetError.Unreachable)
    check("ConnectException ECONNREFUSED → Refused", Dialer.classify(ConnectException(V4_REFUSED), h, 22, 5) is NetError.Refused)
    check("ConnectException 'Connection refused' (JDK) → Refused", Dialer.classify(ConnectException("Connection refused"), h, 22, 5) is NetError.Refused)
    check("ConnectException ETIMEDOUT → TimedOut", Dialer.classify(ConnectException(V4_ETIMEDOUT), h, 22, 5) is NetError.TimedOut)
    check("ConnectException 'Network is unreachable' (JDK) → Unreachable",
        Dialer.classify(ConnectException("Network is unreachable (connect failed)"), h, 22, 5) is NetError.Unreachable)
    check("ConnectException null message → Refused (as before)", Dialer.classify(ConnectException(), h, 22, 5) is NetError.Refused)
    check("NoRouteToHostException → Unreachable", Dialer.classify(NoRouteToHostException("No route to host"), h, 22, 5) is NetError.Unreachable)
    check("SocketTimeoutException → TimedOut", Dialer.classify(SocketTimeoutException("connect timed out"), h, 22, 5) is NetError.TimedOut)
    check("null (no attempt) → TimedOut", Dialer.classify(null, h, 22, 5) is NetError.TimedOut)
    check("SocketException ENETUNREACH → Unreachable", Dialer.classify(SocketException("ENETUNREACH"), h, 22, 5) is NetError.Unreachable)
    check("other IOException → ConnectionLost", Dialer.classify(IOException("Broken pipe"), h, 22, 5) is NetError.ConnectionLost)
    val r = Dialer.classify(ConnectException(V4_REFUSED), h, 2222, 5) as? NetError.Refused
    check("Refused keeps host + port", r != null && r.host == h && r.port == 2222)
    val u = Dialer.classify(ConnectException(V6_NET), h, 22, 5)
    check("Unreachable code = \"unreachable\" (UI: cl_err_unreach_*, ErrorDetail.UNREACHABLE, RETRY)", u.code == "unreachable", u.code)
    check("Unreachable step = TCP", u.step == RouteStep.TCP)
    check("Unreachable keeps the platform cause (Technical detail line)", u.cause?.message == V6_NET)
    // rank: Refused > TimedOut > Unreachable > other
    val refused = Dialer.classify(ConnectException(V4_REFUSED), h, 22, 1)
    val timed = Dialer.classify(SocketTimeoutException(), h, 22, 1)
    val lost = Dialer.classify(IOException("x"), h, 22, 1)
    check("rank Refused > TimedOut", Dialer.rank(refused) > Dialer.rank(timed))
    check("rank TimedOut > Unreachable", Dialer.rank(timed) > Dialer.rank(u))
    check("rank Unreachable > ConnectionLost", Dialer.rank(u) > Dialer.rank(lost))
    check("unreachableText: null/empty false", !Dialer.unreachableText(null) && !Dialer.unreachableText(""))
    check("unreachableText: refused text false", !Dialer.unreachableText(V4_REFUSED))
}

/** dial() over a fake resolver: [addrs] in order; 127.0.0.1 on [port] (closed) refuses for real on loopback. */
private fun dialWith(addrs: Array<InetAddress>, port: Int): Throwable? {
    val saved = Dialer.resolver
    Dialer.resolver = { _ -> addrs }
    return try { Dialer.dial("server.example", port, Timeouts(4000, 4000), StepClock(null)).close(); null }
    catch (t: Throwable) { t } finally { Dialer.resolver = saved }
}

private fun dialCases() {
    // A free loopback port that nobody listens on (bind, read the port, close).
    val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    val e1 = dialWith(arrayOf(InetAddress.getByName("127.0.0.1")), port)
    check("dial: loopback closed port → Refused (real socket)", e1 is NetError.Refused, kind(e1))
    // A port someone listens on → connects.
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { srv ->
        val ok = dialWith(arrayOf(InetAddress.getByName("127.0.0.1")), srv.localPort)
        check("dial: listening loopback port → connects", ok == null, kind(ok))
    }
    println("  classify + dial: $pass pass so far")
}

fun main() {
    classifyCases()
    dialCases()
    for (f in failures) println("FAIL $f")
    println("Fix47NetTest: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}
