// Lu Labs — Consolu 1.1, lane fix48b (coordinator C29), phase 2: review-sec-vc45 SEC45-6 — core/net TcpTransport's Dialer
// decides Unreachable / Refused / TimedOut on the errno token and the error's own words (the text after the message's last
// ": "), never on the part that holds the host name. Compiled with core/net, core/cf, core/ssh (as tools/net_unit.sh);
// no sockets, no network, no secrets.
package com.lulabs.consolu.fix48net

import com.lulabs.consolu.core.net.Dialer
import com.lulabs.consolu.core.net.NetError
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun kind(e: Any?): String = e?.javaClass?.simpleName ?: "null"

private fun android(host: String, errno: String, text: String) =
    "failed to connect to $host/192.0.2.10 (port 22) from /0.0.0.0 (port 0) after 15000ms: isConnected failed: $errno ($text)"

private fun cases() {
    val h = "h"
    fun c(e: IOException?) = Dialer.classify(e, h, 22, 5)
    // the SEC45-6 case: a host NAME with the words in it
    for (name in listOf("unreachable.example.org", "no-route-to-host.lan", "ENETUNREACH.example", "EHOSTUNREACH", "timed-out.example", "Network is unreachable")) {
        val r = c(ConnectException(android(name, "ECONNREFUSED", "Connection refused")))
        check("host '$name' + ECONNREFUSED → Refused", r is NetError.Refused, kind(r))
    }
    check("host 'timed out' + ECONNREFUSED → Refused (not TimedOut)",
        c(ConnectException(android("timed out", "ECONNREFUSED", "Connection refused"))) is NetError.Refused)
    // real errnos still map (fix45 / fix47 cases)
    check("ENETUNREACH → Unreachable", c(ConnectException(android("srv", "ENETUNREACH", "Network is unreachable"))) is NetError.Unreachable)
    check("EHOSTUNREACH → Unreachable", c(ConnectException(android("srv", "EHOSTUNREACH", "No route to host"))) is NetError.Unreachable)
    check("ETIMEDOUT → TimedOut", c(ConnectException(android("srv", "ETIMEDOUT", "Connection timed out"))) is NetError.TimedOut)
    check("ECONNREFUSED → Refused", c(ConnectException(android("srv", "ECONNREFUSED", "Connection refused"))) is NetError.Refused)
    check("an unreachable-named host that IS unreachable → Unreachable",
        c(ConnectException(android("unreachable.example.org", "EHOSTUNREACH", "No route to host"))) is NetError.Unreachable)
    check("JDK 'Connection refused' → Refused", c(ConnectException("Connection refused")) is NetError.Refused)
    check("JDK 'Network is unreachable (connect failed)' → Unreachable", c(ConnectException("Network is unreachable (connect failed)")) is NetError.Unreachable)
    check("JDK 'Connection timed out' → TimedOut", c(ConnectException("Connection timed out")) is NetError.TimedOut)
    check("null message → Refused (as before)", c(ConnectException()) is NetError.Refused)
    // exception types still decide first
    check("NoRouteToHostException → Unreachable", c(NoRouteToHostException("Host is down: unreachable.example.org")) is NetError.Unreachable)
    check("PortUnreachableException → Unreachable", c(PortUnreachableException("x")) is NetError.Unreachable)
    check("SocketTimeoutException → TimedOut", c(SocketTimeoutException("connect timed out")) is NetError.TimedOut)
    check("null → TimedOut", c(null) is NetError.TimedOut)
    check("SocketException ENETUNREACH → Unreachable", c(SocketException("ENETUNREACH")) is NetError.Unreachable)
    check("IOException naming an unreachable-ish host, broken pipe → ConnectionLost",
        c(IOException("write to unreachable.example.org: Broken pipe")) is NetError.ConnectionLost)
    // helpers
    check("errorDetail = after the last ': '", Dialer.errorDetail("a: b: ECONNREFUSED (x)") == "ECONNREFUSED (x)")
    check("errorDetail without ': ' = whole", Dialer.errorDetail("Connection refused") == "Connection refused")
    check("errnoOf", Dialer.errnoOf(android("srv", "EHOSTUNREACH", "No route to host")) == "EHOSTUNREACH" && Dialer.errnoOf("Connection refused") == null)
}

fun main() {
    cases()
    for (f in failures) println("FAIL $f")
    println("Fix48NetTest: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}
