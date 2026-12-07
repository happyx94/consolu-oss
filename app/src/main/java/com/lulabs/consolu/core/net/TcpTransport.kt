package com.lulabs.consolu.core.net

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Plain TCP (Direct route; also Tailscale / WARP private IPs). */
class TcpTransport private constructor(private val socket: Socket, override val description: String) : StreamTransport {
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()

    val remoteAddress: InetSocketAddress? get() = socket.remoteSocketAddress as? InetSocketAddress

    override fun setReadTimeoutMs(ms: Int) {
        socket.soTimeout = ms
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        /** DNS → TCP with listener steps; TLS and ACCESS are reported Skipped. Throws NetError. */
        fun connect(host: String, port: Int, timeouts: Timeouts, listener: RouteListener? = null): TcpTransport {
            val clock = StepClock(listener)
            val s = Dialer.dial(host, port, timeouts, clock)
            clock.skip(RouteStep.TLS)
            clock.skip(RouteStep.ACCESS)
            val addr = s.inetAddress?.hostAddress ?: host
            return TcpTransport(s, "tcp ${formatHostPort(addr, port)}")
        }

        fun factory(host: String, port: Int): TransportFactory =
            TransportFactory { timeouts, listener -> connect(host, port, timeouts, listener) }

        internal fun formatHostPort(h: String, port: Int) = if (h.contains(':')) "[$h]:$port" else "$h:$port"
    }
}

/** DNS, TCP and TLS dialing shared by TcpTransport and WebSocketTransport. */
internal object Dialer {
    /** Resolver hook for tests; production = system resolver (Android: the platform's DNS, incl. Private DNS). */
    @Volatile
    var resolver: (String) -> Array<InetAddress> = { h -> InetAddress.getAllByName(h) }

    fun resolve(host: String, timeoutMs: Int, clock: StepClock): List<InetAddress> {
        clock.start(RouteStep.DNS)
        val literal = isIpLiteral(host)
        try {
            val task = FutureTask(Callable { resolver(host) })
            val t = Thread(task, "consolu-dns")
            t.isDaemon = true
            t.start()
            val addrs = task.get(timeoutMs.toLong().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            if (addrs.isEmpty()) throw clock.fail(RouteStep.DNS, NetError.DnsFailed(host, null))
            // Prefer IPv4 first, then IPv6 (phones on broken v6 networks hang on v6 connects); keep resolver order within a family.
            val sorted = addrs.filter { it.address.size == 4 } + addrs.filter { it.address.size != 4 }
            clock.ok(RouteStep.DNS, if (literal) "$host (IP address)" else sorted.joinToString(", ") { it.hostAddress ?: "?" })
            return sorted
        } catch (e: ConnectError) {
            throw e
        } catch (e: TimeoutException) {
            throw clock.fail(RouteStep.DNS, NetError.TimedOut(RouteStep.DNS, clock.elapsedMs(), e))
        } catch (e: ExecutionException) {
            throw clock.fail(RouteStep.DNS, NetError.DnsFailed(host, e.cause))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw clock.fail(RouteStep.DNS, NetError.DnsFailed(host, e))
        }
    }

    /** DNS + TCP; tries each address until one connects within the remaining budget. */
    fun dial(host: String, port: Int, timeouts: Timeouts, clock: StepClock): Socket {
        val addrs = resolve(host, timeouts.connectMs, clock)
        clock.start(RouteStep.TCP)
        val deadline = System.nanoTime() + timeouts.connectMs * 1_000_000L
        var last: IOException? = null
        var best: ConnectError? = null // 1.1 fix47: the most telling failure over all addresses ([rank])
        for ((i, a) in addrs.withIndex()) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000).toInt()
            if (remainingMs <= 0) break
            // Leave room for later addresses: first attempts get at most 2/3 of what's left when more remain.
            val budget = if (i < addrs.size - 1) maxOf(1000, remainingMs * 2 / 3) else remainingMs
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
                s.connect(InetSocketAddress(a, port), minOf(budget, remainingMs))
                clock.ok(RouteStep.TCP, TcpTransport.formatHostPort(a.hostAddress ?: host, port))
                return s
            } catch (e: IOException) {
                try {
                    s.close()
                } catch (_: IOException) {
                }
                last = e
                val c = classify(e, host, port, clock.elapsedMs())
                if (best == null || rank(c) >= rank(best)) best = c
            }
        }
        // A timeout that wins reports the whole TCP step's time, as before (not its own attempt's).
        val err: ConnectError = best?.let { if (it is NetError.TimedOut) NetError.TimedOut(RouteStep.TCP, clock.elapsedMs(), it.cause) else it }
            ?: classify(last, host, port, clock.elapsedMs())
        throw clock.fail(RouteStep.TCP, err)
    }

    /**
     * 1.1 fix47 (fix45 REQUEST 1): one failed TCP connect → its NetError. Android reports a phone without a route to the
     * address family (an IPv6-only DNS answer on a v4-only network, airplane mode) as a ConnectException with
     * "ENETUNREACH (Network is unreachable)" / "EHOSTUNREACH (No route to host)" — that is [NetError.Unreachable] (the
     * "Can't reach …" card), no longer [NetError.Refused] ("nothing listens on port N"). Both stay retryable.
     */
    internal fun classify(e: IOException?, host: String, port: Int, elapsedMs: Long): ConnectError = when (e) {
        is SocketTimeoutException, null -> NetError.TimedOut(RouteStep.TCP, elapsedMs, e)
        is NoRouteToHostException, is PortUnreachableException -> NetError.Unreachable(host, e)
        is ConnectException -> when (errnoOf(e.message)) {
            // 1.1 fix48b (review-sec-vc45 SEC45-6): decided on the errno token / the error's own words, never on the text
            // before them, which holds the host name (「failed to connect to unreachable.example.org/…: ECONNREFUSED …」).
            "ECONNREFUSED" -> NetError.Refused(host, port, e)
            "ETIMEDOUT" -> NetError.TimedOut(RouteStep.TCP, elapsedMs, e)
            "ENETUNREACH", "EHOSTUNREACH" -> NetError.Unreachable(host, e)
            else -> when {
                unreachableText(e.message) -> NetError.Unreachable(host, e)
                errorDetail(e.message).contains("timed out", true) -> NetError.TimedOut(RouteStep.TCP, elapsedMs, e)
                else -> NetError.Refused(host, port, e)
            }
        }
        else -> if (unreachableText(e.message)) NetError.Unreachable(host, e) else NetError.ConnectionLost(RouteStep.TCP, e)
    }

    /**
     * fix48b (SEC45-6): the part of a platform message that describes the error itself: the text after its last ": ".
     * Android's ConnectException reads "failed to connect to HOST/IP (port 22) from /… (port 0) after 15000ms: isConnected
     * failed: ECONNREFUSED (Connection refused)" — the host name comes before the colons; the JDK's own messages
     * ("Connection refused", "Network is unreachable (connect failed)") have none and are kept whole.
     */
    internal fun errorDetail(m: String?): String = m?.substringAfterLast(": ") ?: ""

    private val ERRNO = Regex("""\bE[A-Z]{3,15}\b""")

    /** fix48b (SEC45-6): the errno name in [errorDetail] ("ECONNREFUSED", "ENETUNREACH", …), or null. */
    internal fun errnoOf(m: String?): String? = ERRNO.find(errorDetail(m))?.value

    /**
     * The platform's "no route" wording (errno names on Android, the JDK's own messages elsewhere). fix48b (SEC45-6): looked
     * for only in [errorDetail], so a host name like unreachable.example.org or no-route-to-host.lan never matches.
     */
    internal fun unreachableText(m: String?): Boolean {
        val s = errorDetail(m)
        return s.contains("ENETUNREACH") || s.contains("EHOSTUNREACH") || s.contains("unreachable", true) || s.contains("no route to host", true)
    }

    /**
     * 1.1 fix47 (fix45 REQUEST 1): with several addresses, the error that says most about the server wins: a refusal (the
     * server is up) over a timeout over "no route" (a later IPv6 ENETUNREACH no longer hides an IPv4 refusal); a tie keeps
     * the later one, as before.
     */
    internal fun rank(e: ConnectError): Int = when (e) {
        is NetError.Refused -> 3
        is NetError.TimedOut -> 2
        is NetError.Unreachable -> 1
        else -> 0
    }

    /**
     * The HTTP proxy the platform wants for https://host:port (Android: the Wi-Fi / VPN proxy setting), or null = direct.
     * cloudflared does the same (http.ProxyFromEnvironment). Proxy Basic auth: only if the process installed a
     * [java.net.Authenticator] that answers for this proxy (the JVM test CLIs do; the app doesn't).
     */
    fun httpsProxyFor(host: String, port: Int, selector: java.net.ProxySelector?): InetSocketAddress? {
        if (selector == null) return null
        return try {
            selector.select(java.net.URI("https", null, host, port, "/", null, null))
                .firstOrNull { it.type() == java.net.Proxy.Type.HTTP }
                ?.address() as? InetSocketAddress
        } catch (_: Exception) {
            null
        }
    }

    /** DNS + TCP to the proxy, then `CONNECT host:port`. The returned socket is a raw tunnel to host:port. */
    fun dialViaHttpProxy(proxy: InetSocketAddress, host: String, port: Int, timeouts: Timeouts, clock: StepClock): Socket {
        val proxyName = proxy.hostString
        val s = dial(proxyName, proxy.port, timeouts, clock)
        val target = TcpTransport.formatHostPort(host, port)
        try {
            s.soTimeout = timeouts.handshakeMs
            val out = s.getOutputStream()
            val auth = proxyBasicAuth(proxy)
            // The request may carry Proxy-Authorization: never log it.
            out.write(
                ("CONNECT $target HTTP/1.1\r\nHost: $target\r\nUser-Agent: Consolu/0.1\r\n" +
                    (if (auth != null) "Proxy-Authorization: Basic $auth\r\n" else "") +
                    "Proxy-Connection: keep-alive\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
            )
            out.flush()
            // Byte by byte so nothing after the header (the server's TLS bytes) is consumed.
            val input = s.getInputStream()
            val head = java.io.ByteArrayOutputStream()
            var m = 0
            while (m < 4) {
                val b = input.read()
                if (b < 0) throw java.io.EOFException("proxy closed the connection")
                head.write(b)
                if (head.size() > 16384) throw IOException("proxy response too long")
                m = when {
                    (m == 0 || m == 2) && b == '\r'.code -> m + 1
                    (m == 1 || m == 3) && b == '\n'.code -> m + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
            }
            val statusLine = String(head.toByteArray(), Charsets.ISO_8859_1).lineSequence().first()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            if (code !in 200..299) {
                try {
                    s.close()
                } catch (_: IOException) {
                }
                throw NetError.ProxyFailed(proxyName, proxy.port, code, null)
            }
            s.soTimeout = 0
            return s
        } catch (e: ConnectError) {
            throw e
        } catch (e: SocketTimeoutException) {
            try {
                s.close()
            } catch (_: IOException) {
            }
            throw NetError.TimedOut(RouteStep.TCP, clock.elapsedMs(), e)
        } catch (e: IOException) {
            try {
                s.close()
            } catch (_: IOException) {
            }
            throw NetError.ProxyFailed(proxyName, proxy.port, 0, e)
        }
    }

    /** Base64 "user:password" from the process-wide Authenticator (RequestorType.PROXY), or null. Never logged. */
    private fun proxyBasicAuth(proxy: InetSocketAddress): String? = try {
        java.net.Authenticator.requestPasswordAuthentication(
            proxy.hostString, proxy.address, proxy.port, "http", "proxy", "basic", null,
            java.net.Authenticator.RequestorType.PROXY,
        )?.let { pa ->
            val raw = (pa.userName + ":" + String(pa.password)).toByteArray(Charsets.UTF_8)
            java.util.Base64.getEncoder().encodeToString(raw)
        }
    } catch (_: SecurityException) {
        null
    }

    /** TLS client handshake over [plain]: SNI = host, default trust store, hostname verified (JSSE "HTTPS" + own SAN check). */
    fun tls(
        plain: Socket,
        host: String,
        port: Int,
        timeouts: Timeouts,
        clock: StepClock,
        factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    ): SSLSocket {
        clock.start(RouteStep.TLS)
        try {
            plain.soTimeout = timeouts.handshakeMs
            val s = factory.createSocket(plain, host, port, true) as SSLSocket
            val p = s.sslParameters
            if (!isIpLiteral(host)) p.serverNames = listOf(SNIHostName(host))
            p.endpointIdentificationAlgorithm = "HTTPS"
            s.sslParameters = p
            s.startHandshake()
            val session = s.session
            val chain = try {
                session.peerCertificates
            } catch (e: SSLPeerUnverifiedException) {
                throw NetError.TlsFailed(host, TlsReason.UNTRUSTED_CERT, e)
            }
            val leaf = chain.firstOrNull() as? X509Certificate
                ?: throw NetError.TlsFailed(host, TlsReason.UNTRUSTED_CERT, null)
            if (!HostnameMatch.matches(host, leaf)) throw NetError.TlsFailed(host, TlsReason.HOSTNAME_MISMATCH, null)
            clock.ok(RouteStep.TLS, session.protocol ?: "TLS")
            return s
        } catch (e: ConnectError) {
            try {
                plain.close()
            } catch (_: IOException) {
            }
            throw clock.fail(RouteStep.TLS, e)
        } catch (e: SocketTimeoutException) {
            try {
                plain.close()
            } catch (_: IOException) {
            }
            throw clock.fail(RouteStep.TLS, NetError.TimedOut(RouteStep.TLS, clock.elapsedMs(), e))
        } catch (e: IOException) {
            try {
                plain.close()
            } catch (_: IOException) {
            }
            throw clock.fail(RouteStep.TLS, NetError.TlsFailed(host, classifyTls(e), e))
        }
    }

    fun classifyTls(e: Throwable): TlsReason {
        var c: Throwable? = e
        var depth = 0
        while (c != null && depth < 8) {
            if (c is CertPathValidatorException) return TlsReason.UNTRUSTED_CERT
            val m = (c.message ?: "").lowercase(Locale.ROOT)
            if (m.contains("no subject alternative") || m.contains("hostname") && m.contains("not verified") ||
                m.contains("doesn't match") || m.contains("does not match")
            ) return TlsReason.HOSTNAME_MISMATCH
            if (m.contains("unable to find valid certification path") || m.contains("trust anchor") ||
                m.contains("pkix path")
            ) return TlsReason.UNTRUSTED_CERT
            if (c is CertificateException) return TlsReason.UNTRUSTED_CERT
            c = c.cause
            depth++
        }
        // 1.2.6 fix59 (rev-vc53 MUST-2): a transport break during the handshake (a brief network drop) is INTERRUPTED;
        // anything else that isn't a certificate verdict (plaintext on :443, a handshake_failure alert, …) stays HANDSHAKE,
        // which keeps repeating and points at the Access hostname.
        if (interruptedTls(e)) return TlsReason.INTERRUPTED
        return TlsReason.HANDSHAKE
    }

    /** 1.2.6 fix59: the cause chain shows the connection itself broke off (not a refusal by the other side's TLS). */
    fun interruptedTls(e: Throwable): Boolean {
        var c: Throwable? = e
        var depth = 0
        while (c != null && depth < 8) {
            if (c is java.io.EOFException || c is java.net.SocketException) return true
            val m = (c.message ?: "").lowercase(Locale.ROOT)
            if (m.contains("connection reset") || m.contains("peer shut down") || m.contains("broken pipe") ||
                m.contains("socket closed") || m.contains("connection abort") ||
                // 1.2.7 fix60 (rev-vc53b NIT-A): Conscrypt's 'Read error: … Failure in SSL library, usually a protocol error'
                // is a protocol verdict; only a read error from a failed system call counts as cut off.
                m.contains("read error") && m.contains("i/o error") ||
                m.contains("remote host terminated the handshake") || m.contains("unexpected end of stream") ||
                // rev-vc53b SHOULD-A: Android's Conscrypt words a peer close mid-handshake this way (no socket cause)
                m.contains("closed by peer") || m.contains("connection closed")
            ) return true
            c = c.cause
            depth++
        }
        return false
    }

    fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.matches(Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$"))
}

/** RFC 6125-style DNS-ID match against the leaf certificate's subjectAltName dNSName entries (no CN fallback). */
object HostnameMatch {
    fun matches(host: String, cert: X509Certificate): Boolean {
        val h = host.trimEnd('.').lowercase(Locale.ROOT)
        val sans = try {
            cert.subjectAlternativeNames
        } catch (_: Exception) {
            null
        } ?: return false
        val ipLiteral = Dialer.isIpLiteral(h)
        for (entry in sans) {
            val type = entry.getOrNull(0) as? Int ?: continue
            val value = (entry.getOrNull(1) as? String)?.lowercase(Locale.ROOT) ?: continue
            if (ipLiteral) {
                if (type == 7 && value == h) return true
            } else if (type == 2 && matchesPattern(h, value.trimEnd('.'))) return true
        }
        return false
    }

    /** "*.example.com" matches exactly one left-most label; no partial-label wildcards. */
    fun matchesPattern(host: String, pattern: String): Boolean {
        if (!pattern.startsWith("*.")) return host == pattern
        val suffix = pattern.substring(1) // ".example.com"
        if (suffix.count { it == '.' } < 2) return false // refuse "*.com"
        if (!host.endsWith(suffix)) return false
        val label = host.substring(0, host.length - suffix.length)
        return label.isNotEmpty() && !label.contains('.')
    }
}

/** Unwraps the first ConnectError in a cause chain (JSch and others wrap our exceptions). */
fun Throwable.findConnectError(): ConnectError? {
    var c: Throwable? = this
    var depth = 0
    while (c != null && depth < 12) {
        if (c is ConnectError) return c
        c = c.cause
        depth++
    }
    return null
}

internal fun UnknownHostException.asDns(host: String) = NetError.DnsFailed(host, this)
