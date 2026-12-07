package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.WebSocketTransport
import com.lulabs.consolu.core.net.edgeColoOf

/*
 * Lane net04 (Consolu 0.4), drops04 F2 — the Cloudflare edge colo per connection: CF-RAY parsing, the WebSocket
 * transport reading it from its 101, plain transports reporting none. Loopback only.
 */
fun edgeColoTests() {
    T.check("net04.colo parse: CF-RAY suffix, 3–4 letters A–Z only") {
        expectEq("LAX", edgeColoOf("a5a0c22ce88d4818-LAX"), "measured 21:08 UTC")
        expectEq("SJC", edgeColoOf(" 8f1e2d3c4b5a6978-SJC "), "trimmed")
        expectEq("FRAX", edgeColoOf("8f1e2d3c4b5a6978-FRAX"), "4 letters")
        expectEq("PDX", edgeColoOf("a-b-c-PDX"), "after the LAST '-'")
        expectEq(null, edgeColoOf(null), "missing header")
        expectEq(null, edgeColoOf(""), "empty")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818"), "no '-'")
        expectEq(null, edgeColoOf("-LAX"), "nothing before '-'")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-"), "nothing after '-'")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-lax"), "lower case")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-LA"), "2 letters")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-LAXSF"), "5 letters")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-L4X"), "digit")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-10.1.2.3"), "an address never passes")
        expectEq(null, edgeColoOf("a5a0c22ce88d4818-ÅLX"), "non-ASCII letter")
    }

    fun wsWith101Headers(extra: String): WebSocketTransport {
        var t: WebSocketTransport? = null
        OneShotServer { s ->
            val req = WsServer.readHttpRequest(s.getInputStream())
            val key = WsServer.header(req, "Sec-WebSocket-Key") ?: throw AssertionFailed("no Sec-WebSocket-Key")
            val accept = WebSocketTransport.acceptFor(key)
            s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n$extra\r\n").toByteArray())
            s.getOutputStream().flush()
            Thread.sleep(200)
        }.use { srv ->
            t = wsClient(srv)
            srv.join()
        }
        return t!!
    }

    T.check("net04.colo websocket: from the 101's CF-RAY (any case of the header name)") {
        val a = wsWith101Headers("CF-RAY: a5a0c22ce88d4818-LAX\r\n")
        expectEq("LAX", a.edgeColo, "CF-RAY")
        a.close()
        val b = wsWith101Headers("cf-ray: 0123456789abcdef-FRA\r\n")
        expectEq("FRA", b.edgeColo, "cf-ray")
        b.close()
    }
    T.check("net04.colo websocket: no / garbage CF-RAY → null") {
        val a = wsWith101Headers("")
        expectEq(null, a.edgeColo, "no header")
        a.close()
        val b = wsWith101Headers("CF-RAY: 203.0.113.7\r\n")
        expectEq(null, b.edgeColo, "garbage")
        b.close()
    }
    T.check("net04.colo plain transports: default null (TCP, direct-tcpip hop)") {
        val plain = object : StreamTransport {
            override val input = java.io.ByteArrayInputStream(ByteArray(0))
            override val output = java.io.ByteArrayOutputStream()
            override val description = "test"
            override fun setReadTimeoutMs(ms: Int) {}
            override fun close() {}
        }
        expectEq(null, plain.edgeColo, "interface default")
    }
}
