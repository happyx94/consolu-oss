package com.lulabs.consolu.core.net

/*
 * Consolu 1.2, lane misc12 (coordinator C31): private-network connection hints. Pure Kotlin (no android.*), no network
 * calls, no name lookups: the target string alone decides.
 *
 * When a direct connection can't reach its server, a Tailscale address (100.64.0.0/10, fd7a:115c:a1e0::/48, *.ts.net)
 * usually means Tailscale is off on the phone, and a private address (RFC 1918, IPv6 ULA / link-local, *.local, *.lan,
 * *.home.arpa, *.internal) usually means the phone isn't on that network. The error card adds one plain line saying so.
 *
 * Which failures get a hint:
 *  - CANT_REACH (no route) and TIMEOUT: Tailscale and private hints.
 *  - DNS: only a *.ts.net name (MagicDNS names resolve only while Tailscale is connected). A private name's lookup failure
 *    already has its own card text (cl_err_dns_b / cl_err_dns_missing_b mention home names like .local).
 *  - REFUSED: no hint. A refusal is an answer from the server's own machine (nothing listens on the port), so the network
 *    path works and "turn Tailscale on / join the network" would be wrong advice.
 */
object PrivateNetHint {

    enum class Kind { TAILSCALE, PRIVATE, NONE }

    /** The failure the card shows, reduced to what the hint cares about. */
    enum class Failure { CANT_REACH, TIMEOUT, REFUSED, DNS, OTHER }

    /** [LOCAL] = the phone is on Wi-Fi / Ethernet or a VPN; [NOT_LOCAL] = only mobile data (or another non-local link); [UNKNOWN] = can't tell. */
    enum class Link { LOCAL, NOT_LOCAL, UNKNOWN }

    enum class Hint { TAILSCALE, PRIVATE, PRIVATE_NOT_ON_WIFI }

    /** The hint line for a direct connection to [target] that failed with [failure], or null. */
    fun hint(target: String?, failure: Failure, link: Link): Hint? {
        val kind = classify(target)
        return when (kind) {
            Kind.NONE -> null
            Kind.TAILSCALE -> when (failure) {
                Failure.CANT_REACH, Failure.TIMEOUT -> Hint.TAILSCALE
                Failure.DNS -> if (isTsNetName(normalize(target))) Hint.TAILSCALE else null
                Failure.REFUSED, Failure.OTHER -> null
            }
            Kind.PRIVATE -> when (failure) {
                Failure.CANT_REACH, Failure.TIMEOUT -> if (link == Link.NOT_LOCAL) Hint.PRIVATE_NOT_ON_WIFI else Hint.PRIVATE
                Failure.DNS, Failure.REFUSED, Failure.OTHER -> null
            }
        }
    }

    /**
     * Lane net's error code / the app's failure cause name → [Failure]. [netCode] wins when it is one of the dial codes
     * ("refused", "unreachable", "timeout", "dns"); else [causeName] (FailureCause.name: TIMEOUT, UNREACHABLE, DNS, …).
     * A known cause outside the dial ones (CONNECTION_DROPPED after a "timeout" once connected, AUTH_*, ACCESS_*, …) is
     * [Failure.OTHER] whatever the code: a drop or a sign-in problem is not "can't reach".
     */
    fun failureOf(causeName: String?, netCode: String?): Failure =
        if (causeName != null && causeName !in DIAL_CAUSES) Failure.OTHER else when (netCode) {
        "refused" -> Failure.REFUSED
        "unreachable" -> Failure.CANT_REACH
        "timeout" -> Failure.TIMEOUT
        "dns" -> Failure.DNS
        else -> when (causeName) {
            "TIMEOUT" -> Failure.TIMEOUT
            "UNREACHABLE" -> Failure.CANT_REACH
            "DNS" -> Failure.DNS
            else -> Failure.OTHER
        }
    }

    private val DIAL_CAUSES = setOf("TIMEOUT", "UNREACHABLE", "DNS")

    /** Which kind of address [target] is (a host name, an IPv4 / IPv6 literal, maybe in brackets, maybe with a :port or %zone). */
    fun classify(target: String?): Kind {
        val t = normalize(target)
        if (t.isEmpty()) return Kind.NONE
        parseIpv4(t)?.let { return ipv4Kind(it) }
        parseIpv6(t)?.let { return ipv6Kind(it) }
        if (!looksLikeName(t)) return Kind.NONE
        if (isTsNetName(t)) return Kind.TAILSCALE
        for (s in PRIVATE_SUFFIXES) if (t.endsWith(s) && t.length > s.length) return Kind.PRIVATE
        return Kind.NONE
    }

    private val PRIVATE_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal")

    private fun isTsNetName(t: String) = t.endsWith(".ts.net") && t.length > ".ts.net".length

    /** Trimmed, lowercased, without brackets, an IPv6 zone, a trailing root dot or a :port after a name / IPv4. */
    internal fun normalize(target: String?): String {
        var t = (target ?: "").trim().lowercase()
        if (t.startsWith("[")) {
            val end = t.indexOf(']')
            t = if (end > 0) t.substring(1, end) else t.substring(1)
        }
        val pct = t.indexOf('%')
        if (pct >= 0 && t.contains(':')) t = t.substring(0, pct)
        // name:port / a.b.c.d:port (exactly one colon = not IPv6)
        if (t.count { it == ':' } == 1) t = t.substringBefore(':')
        return t.trimEnd('.')
    }

    private fun looksLikeName(t: String) = t.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' } && t.contains('.')

    // ------------------------------------------------------------------------------------------------ IPv4
    internal fun parseIpv4(t: String): IntArray? {
        val parts = t.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            val v = p.toInt()
            if (v > 255) return null
            out[i] = v
        }
        return out
    }

    private fun ipv4Kind(a: IntArray): Kind = when {
        a[0] == 100 && a[1] in 64..127 -> Kind.TAILSCALE          // 100.64.0.0/10 (Tailscale's CGNAT range)
        a[0] == 10 -> Kind.PRIVATE                                 // 10.0.0.0/8
        a[0] == 172 && a[1] in 16..31 -> Kind.PRIVATE              // 172.16.0.0/12
        a[0] == 192 && a[1] == 168 -> Kind.PRIVATE                 // 192.168.0.0/16
        a[0] == 169 && a[1] == 254 -> Kind.PRIVATE                 // 169.254.0.0/16 link-local
        else -> Kind.NONE
    }

    // ------------------------------------------------------------------------------------------------ IPv6
    /** Eight 16-bit groups, or null. Accepts "::" once and a dotted IPv4 tail ("::ffff:192.168.1.2"). */
    internal fun parseIpv6(t: String): IntArray? {
        if (!t.contains(':') || t.length > 45) return null
        if (!t.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) return null
        val dbl = t.indexOf("::")
        if (dbl >= 0 && t.indexOf("::", dbl + 1) >= 0) return null
        fun groups(s: String): MutableList<Int>? {
            if (s.isEmpty()) return mutableListOf()
            val out = mutableListOf<Int>()
            val ps = s.split(':')
            for ((i, p) in ps.withIndex()) {
                if (p.contains('.')) {
                    if (i != ps.size - 1) return null
                    val v4 = parseIpv4(p) ?: return null
                    out.add((v4[0] shl 8) or v4[1]); out.add((v4[2] shl 8) or v4[3])
                } else {
                    if (p.isEmpty() || p.length > 4) return null
                    out.add(p.toInt(16))
                }
            }
            return out
        }
        val all: List<Int> = if (dbl >= 0) {
            val head = groups(t.substring(0, dbl)) ?: return null
            val tail = groups(t.substring(dbl + 2)) ?: return null
            if (head.size + tail.size > 7) return null
            head + List(8 - head.size - tail.size) { 0 } + tail
        } else {
            val g = groups(t) ?: return null
            if (g.size != 8) return null
            g
        }
        return all.toIntArray()
    }

    private fun ipv6Kind(g: IntArray): Kind = when {
        g[0] == 0xfd7a && g[1] == 0x115c && g[2] == 0xa1e0 -> Kind.TAILSCALE   // fd7a:115c:a1e0::/48
        (g[0] and 0xfe00) == 0xfc00 -> Kind.PRIVATE                           // fc00::/7 unique local
        (g[0] and 0xffc0) == 0xfe80 -> Kind.PRIVATE                           // fe80::/10 link-local
        g[0] == 0 && g[1] == 0 && g[2] == 0 && g[3] == 0 && g[4] == 0 && g[5] == 0xffff ->
            ipv4Kind(intArrayOf(g[6] shr 8, g[6] and 0xff, g[7] shr 8, g[7] and 0xff)) // ::ffff:a.b.c.d
        else -> Kind.NONE
    }
}
