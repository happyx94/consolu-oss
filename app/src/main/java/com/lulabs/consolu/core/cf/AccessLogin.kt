package com.lulabs.consolu.core.cf

import com.lulabs.consolu.core.net.HttpHead
import com.lulabs.consolu.core.net.Timeouts
import org.bouncycastle.crypto.engines.Salsa20Engine
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.math.ec.rfc7748.X25519
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Browser sign-in to a Cloudflare Access app, natively, with the protocol `cloudflared access login` uses
 * (cloudflared 2026.10.7 token/{token,transfer,encrypt,jwks}.go):
 *  1. App info: `HEAD https://<host>/` with `cf-access-metadata-request: true` → header `cf-access-metadata` = an RS256 JWT
 *     {type:"match", hostname, auth_domain, aud, app_hostname, iat}, verified against https://<auth_domain>/cdn-cgi/access/certs.
 *     A missing or unverifiable header is a hard LoginFailed ("couldn't verify the Access sign-in page"): there is NO
 *     unsigned fallback (security review 0.1 MUST-02). The plain login redirect is fetched only to tell "an Access app whose
 *     sign-in page we can't verify" (LoginFailed) from "not an Access app" (NotAccessApp); it never yields an AppInfo.
 *  2. A fresh X25519 key pair (NaCl box). Login URL = https://<host>/cdn-cgi/access/cli?aud=…&edge_token_transfer=true
 *     &redirect_url=https://<host>?aud=…&token=<pub>&send_org_token=true&token=<pub>   (pub = base64url WITH padding).
 *  3. The user signs in in a browser (Custom Tab). Meanwhile poll GET https://login.cloudflareaccess.org/transfer/<pub>:
 *     non-200 (<500) = not yet; 200 body = base64(nonce24 || box), sender key in header `service-public-key` (base64url).
 *  4. box.Open → JSON {"app_token": "<JWT>", "org_token": "<JWT>"}. We keep only app_token (checked: aud contains the app AUD).
 * Nothing here verifies the app token's signature: the edge does that on every request.
 */
object AccessLogin {
    /** Overridable for tests / FedRAMP ("https://login.fed.cloudflareaccess.org/"). */
    @Volatile
    var transferStoreBase: String = "https://login.cloudflareaccess.org/"

    @Volatile
    internal var jwksFetcher: (String) -> String = { authDomain -> Http.get("https://$authDomain/cdn-cgi/access/certs", 10_000).bodyText() }

    @Volatile
    internal var metadataFetcher: (String, Int) -> Http.Resp = { host, timeoutMs ->
        Http.request("HEAD", "https://$host/", listOf("cf-access-metadata-request" to "true"), timeoutMs, followRedirects = false)
    }

    @Volatile
    internal var redirectFetcher: (String, Int) -> Http.Resp = { host, timeoutMs ->
        Http.request("GET", "https://$host/", emptyList(), timeoutMs, followRedirects = false)
    }

    private val jwksCache = ConcurrentHashMap<String, String>()

    /**
     * Blocking (network). Throws AccessError (NotAccessApp, LoginFailed) or ConnectError-compatible IOExceptions mapped to
     * LoginFailed. Only a verified signed `cf-access-metadata` header leads to a [LoginAttempt].
     */
    fun begin(hostname: String, timeouts: Timeouts = Timeouts()): LoginAttempt {
        val host = accessWireHost(hostname) // 1.2 int12 (host12 R-1) + fix52: IDN → strict ASCII for the HEAD / GET and the login URL
        val info = appInfo(host, timeouts)
        return LoginAttempt.create(host, info)
    }

    /** [verified] is always true for an AppInfo from [appInfo]; [LoginAttempt] refuses an unverified one. */
    data class AppInfo(val authDomain: String, val aud: String, val appHostname: String, val verified: Boolean)

    /** LoginFailed detail when the signed `cf-access-metadata` header is absent or fails verification (MUST-02). */
    const val UNVERIFIED_DETAIL = "couldn't verify the Access sign-in page"

    /**
     * cloudflared's verifyTokenAtEdge: GET https://<host>/?cloudflared_token_check=true with `Cf-Access-Token`, no
     * redirects. true = the edge accepted the token (any answer that isn't the Access login redirect); false = it
     * redirected to sign-in (expired / revoked / wrong app). Blocking (network); IOExceptions propagate. The token is never logged.
     */
    fun verifyAtEdge(hostname: String, appToken: String, timeoutMs: Int = 10_000): Boolean {
        val host = accessWireHost(hostname) // 1.2 int12 (host12 R-1) + fix52
        val r = Http.request(
            "GET", "https://$host/?cloudflared_token_check=true", listOf(AccessHeaders.APP_TOKEN to appToken),
            timeoutMs, followRedirects = false,
        )
        val head = HttpHead(r.status, "", r.headers.flatMap { (k, vs) -> vs.map { k to it } })
        return !AccessClassifier.isLoginRedirect(head)
    }

    fun appInfo(host: String, timeouts: Timeouts = Timeouts(), nowMs: Long = System.currentTimeMillis()): AppInfo {
        val resp = try {
            metadataFetcher(host, minOf(timeouts.handshakeMs, 7_000))
        } catch (e: IOException) {
            throw AccessError.LoginFailed(host, "couldn't reach $host", e)
        }
        val raw = resp.header("cf-access-metadata")
        if (raw.isNullOrBlank()) throw unverifiedOrNotAccess(host, timeouts)
        val parts = raw.trim().split('.')
        if (parts.size != 3) throw AccessError.LoginFailed(host, UNVERIFIED_DETAIL)
        val header = decodeJsonPart(parts[0]) ?: throw AccessError.LoginFailed(host, UNVERIFIED_DETAIL)
        val claims = decodeJsonPart(parts[1]) ?: throw AccessError.LoginFailed(host, UNVERIFIED_DETAIL)
        val authDomain = (claims["auth_domain"] as? String)?.lowercase()?.trim()
            ?: throw AccessError.LoginFailed(host, "Access metadata has no team domain")
        if (!authDomain.endsWith(".cloudflareaccess.com") || authDomain.contains('/') || authDomain.contains(':'))
            throw AccessError.LoginFailed(host, "unexpected Access team domain")
        if (header["alg"] != "RS256") throw AccessError.LoginFailed(host, "unexpected metadata signature")
        val kid = header["kid"] as? String
        if (!verifyRs256(authDomain, kid, parts)) {
            jwksCache.remove(authDomain)
            if (!verifyRs256(authDomain, kid, parts)) throw AccessError.LoginFailed(host, UNVERIFIED_DETAIL)
        }
        if (!(claims["hostname"] as? String).orEmpty().equals(host, ignoreCase = true))
            throw AccessError.LoginFailed(host, "Access metadata is for a different host")
        if (claims["type"] != "match") throw AccessError.LoginFailed(host, "Access metadata type isn't 'match'")
        val aud = claims["aud"] as? String
        if (aud.isNullOrEmpty()) throw AccessError.LoginFailed(host, "Access metadata has no AUD")
        val iat = (claims["iat"] as? Number)?.toLong() ?: 0L
        val iatMs = iat * 1000
        if (iat <= 0 || iatMs < nowMs - 24 * 3600_000L || iatMs > nowMs + 5 * 60_000L)
            throw AccessError.LoginFailed(host, "Access metadata is stale (check the phone's clock)")
        val appHost = (claims["app_hostname"] as? String)?.takeIf { it.isNotBlank() } ?: host
        return AppInfo(authDomain, aud, appHost, verified = true)
    }

    private fun decodeJsonPart(part: String): Map<*, *>? = try {
        MiniJson.parse(String(AccessJwt.b64url(part), Charsets.UTF_8)) as? Map<*, *>
    } catch (_: Exception) {
        null
    }

    /**
     * No signed metadata header. The unsigned login redirect is NOT trusted for the team domain / AUD (MUST-02): it only
     * classifies the failure. An Access login redirect → LoginFailed(UNVERIFIED_DETAIL); anything else → NotAccessApp.
     */
    private fun unverifiedOrNotAccess(host: String, timeouts: Timeouts): AccessError {
        val resp = try {
            redirectFetcher(host, minOf(timeouts.handshakeMs, 10_000))
        } catch (e: IOException) {
            return AccessError.LoginFailed(host, "couldn't reach $host", e)
        }
        val loc = resp.header("location")
        if (resp.status in 300..399 && loc != null) {
            val u = try {
                URI(loc)
            } catch (_: Exception) {
                null
            }
            val ah = u?.host?.lowercase()
            if (u != null && ah != null && ah.endsWith(".cloudflareaccess.com") && (u.rawPath ?: "").startsWith("/cdn-cgi/access/login"))
                return AccessError.LoginFailed(host, UNVERIFIED_DETAIL)
        }
        return AccessError.NotAccessApp(host)
    }

    private fun verifyRs256(authDomain: String, kid: String?, parts: List<String>): Boolean {
        val jwksText = jwksCache[authDomain] ?: try {
            jwksFetcher(authDomain).also { jwksCache[authDomain] = it }
        } catch (_: IOException) {
            return false
        }
        val jwks = try {
            MiniJson.parse(jwksText) as? Map<*, *>
        } catch (_: MiniJson.JsonError) {
            null
        } ?: return false
        val keys = (jwks["keys"] as? List<*>)?.filterIsInstance<Map<*, *>>() ?: return false
        val signed = (parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII)
        val sig = try {
            AccessJwt.b64url(parts[2])
        } catch (_: IllegalArgumentException) {
            return false
        }
        for (k in keys) {
            if (k["kty"] != "RSA") continue
            if (kid != null && k["kid"] != null && k["kid"] != kid) continue
            try {
                val n = BigInteger(1, AccessJwt.b64url(k["n"] as String))
                val e = BigInteger(1, AccessJwt.b64url(k["e"] as String))
                val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
                val v = Signature.getInstance("SHA256withRSA")
                v.initVerify(pub)
                v.update(signed)
                if (v.verify(sig)) return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    internal fun queryParam(rawQuery: String?, name: String): String? {
        if (rawQuery == null) return null
        for (p in rawQuery.split('&')) {
            val i = p.indexOf('=')
            val k = if (i < 0) p else p.substring(0, i)
            if (java.net.URLDecoder.decode(k, "UTF-8") == name)
                return if (i < 0) "" else java.net.URLDecoder.decode(p.substring(i + 1), "UTF-8")
        }
        return null
    }

    /** Go url.Values.Encode(): keys sorted, QueryEscape (space → '+', only A-Za-z0-9-_.~ unescaped). */
    internal fun goQuery(params: Map<String, String>): String =
        params.toSortedMap().entries.joinToString("&") { (k, v) -> goEscape(k) + "=" + goEscape(v) }

    private fun goEscape(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("*", "%2A").replace("%7E", "~")

    /** The /cdn-cgi/access/cli URL cloudflared builds (useHostOnly=true flavor, no close_interstitial). */
    internal fun loginUrl(hostname: String, aud: String, pubB64Url: String, autoClose: Boolean = false): String {
        val host = accessWireHost(hostname) // 1.2 int12 (host12 R-1) + fix52: idempotent for the ASCII host begin() passes
        val inner = "https://$host?" + goQuery(mapOf("token" to pubB64Url, "aud" to aud))
        val q = linkedMapOf("token" to pubB64Url, "aud" to aud, "redirect_url" to inner, "send_org_token" to "true", "edge_token_transfer" to "true")
        if (autoClose) q["close_interstitial"] = "true"
        return "https://$host/cdn-cgi/access/cli?" + goQuery(q)
    }
}

/** One sign-in. Open [loginUrl] in a browser, then call [awaitToken] on a background thread. */
class LoginAttempt private constructor(
    val hostname: String,
    val authDomain: String,
    val aud: String,
    private val secretKey: ByteArray,
    val publicKeyB64Url: String,
    val loginUrl: String,
) {
    @Volatile
    private var cancelled = false

    @Volatile
    private var current: HttpURLConnection? = null

    /** Guards [secretKey]: decode() reads it, wipeKey() zeroes it (cancel / timeout / failure / success, NIT-05). */
    private val keyLock = Any()
    private var keyWiped = false

    /** Cancels a running [awaitToken] and zeroes the NaCl secret key; this attempt can't be resumed afterwards. */
    fun cancel() {
        cancelled = true
        current?.disconnect()
        wipeKey()
    }

    /** True once the NaCl secret key has been zeroed (after the attempt ended in any way). Test/diagnostic hook. */
    internal val isKeyWiped: Boolean get() = synchronized(keyLock) { keyWiped }

    private fun wipeKey() {
        synchronized(keyLock) {
            java.util.Arrays.fill(secretKey, 0)
            keyWiped = true
        }
    }

    /**
     * Blocks until the browser sign-in completes (or [timeoutMs] passes). Throws AccessError.LoginTimedOut / LoginCancelled
     * / LoginFailed. One-shot: the secret key is zeroed when this returns or throws, so a second call fails.
     */
    fun awaitToken(timeoutMs: Long): AccessToken {
        try {
            return pollForToken(timeoutMs)
        } finally {
            wipeKey()
        }
    }

    private fun pollForToken(timeoutMs: Long): AccessToken {
        if (cancelled) throw AccessError.LoginCancelled(hostname)
        if (isKeyWiped) throw AccessError.LoginFailed(hostname, "this sign-in attempt already ended")
        val deadline = System.currentTimeMillis() + timeoutMs
        val url = AccessLogin.transferStoreBase + "transfer/" + publicKeyB64Url
        var serverErrors = 0
        while (true) {
            if (cancelled) throw AccessError.LoginCancelled(hostname)
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw AccessError.LoginTimedOut(hostname)
            val started = System.currentTimeMillis()
            val resp = try {
                Http.request("GET", url, emptyList(), minOf(left, 60_000L).toInt(), followRedirects = false) { current = it }
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                if (cancelled) throw AccessError.LoginCancelled(hostname)
                serverErrors++
                if (serverErrors >= 5) throw AccessError.LoginFailed(hostname, "the sign-in service isn't reachable", e)
                sleepQuiet(1000)
                continue
            } finally {
                current = null
            }
            when {
                resp.status == 200 -> return decode(resp)
                resp.status >= 500 -> {
                    serverErrors++
                    if (serverErrors >= 5) throw AccessError.LoginFailed(hostname, "the sign-in service answered HTTP ${resp.status}")
                    sleepQuiet(1000)
                }
                else -> {
                    // "not yet": the service may answer at once instead of long-polling; don't hammer it.
                    if (System.currentTimeMillis() - started < 1000) sleepQuiet(1000)
                }
            }
        }
    }

    private fun decode(resp: Http.Resp): AccessToken {
        val sender = resp.header("service-public-key") ?: throw AccessError.LoginFailed(hostname, "the sign-in service sent no key")
        val data = try {
            Base64.getDecoder().decode(resp.bodyText().trim())
        } catch (e: IllegalArgumentException) {
            throw AccessError.LoginFailed(hostname, "the sign-in service sent bad data", e)
        }
        if (data.size < 24 + 16) throw AccessError.LoginFailed(hostname, "the sign-in service sent too little data")
        val pk = try {
            Base64.getUrlDecoder().decode(sender.trim())
        } catch (e: IllegalArgumentException) {
            throw AccessError.LoginFailed(hostname, "bad sender key", e)
        }
        if (pk.size != 32) throw AccessError.LoginFailed(hostname, "bad sender key")
        val plain = synchronized(keyLock) {
            if (keyWiped) throw if (cancelled) AccessError.LoginCancelled(hostname) else AccessError.LoginFailed(hostname, "this sign-in attempt already ended")
            NaclBox.open(data.copyOfRange(24, data.size), data.copyOfRange(0, 24), pk, secretKey)
        } ?: throw AccessError.LoginFailed(hostname, "couldn't decrypt the sign-in token")
        val obj = try {
            MiniJson.parse(String(plain, Charsets.UTF_8)) as? Map<*, *>
        } catch (e: MiniJson.JsonError) {
            null
        } ?: throw AccessError.LoginFailed(hostname, "unexpected sign-in response")
        java.util.Arrays.fill(plain, 0)
        val app = obj["app_token"] as? String
        if (app.isNullOrBlank()) throw AccessError.LoginFailed(hostname, "the sign-in response had no app token")
        val claims = AccessJwt.parse(app) ?: throw AccessError.LoginFailed(hostname, "the app token isn't a JWT")
        // NIT-09: the app token must name this app's AUD (an empty aud is not accepted).
        if (claims.aud.isEmpty() || aud !in claims.aud) throw AccessError.LoginFailed(hostname, "the token is for a different Access app")
        return AccessToken(app, claims)
    }

    private fun sleepQuiet(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw AccessError.LoginCancelled(hostname)
        }
    }

    override fun toString() = "LoginAttempt($hostname, team=$authDomain)"

    companion object {
        internal fun create(host: String, info: AccessLogin.AppInfo, random: SecureRandom = SecureRandom()): LoginAttempt {
            requireVerified(host, info)
            val (sk, pk) = NaclBox.keyPair(random)
            val pub = Base64.getUrlEncoder().encodeToString(pk) // WITH padding, like Go's base64.URLEncoding
            return LoginAttempt(host, info.authDomain, info.aud, sk, pub, AccessLogin.loginUrl(host, info.aud, pub))
        }

        /** Test hook: an attempt with a known key pair. */
        internal fun forTest(host: String, info: AccessLogin.AppInfo, sk: ByteArray): LoginAttempt {
            requireVerified(host, info)
            val pk = ByteArray(32)
            X25519.generatePublicKey(sk, 0, pk, 0)
            val pub = Base64.getUrlEncoder().encodeToString(pk)
            return LoginAttempt(host, info.authDomain, info.aud, sk.copyOf(), pub, AccessLogin.loginUrl(host, info.aud, pub))
        }

        /** Defense in depth for MUST-02: never start a sign-in from app info that didn't come from verified metadata. */
        private fun requireVerified(host: String, info: AccessLogin.AppInfo) {
            if (!info.verified) throw AccessError.LoginFailed(host, AccessLogin.UNVERIFIED_DETAIL)
        }
    }
}

/** Store [appToken] in the Vault (ACCESS_APP_TOKEN); [claims] has exp/email for the UI. */
class AccessToken(val appToken: String, val claims: AccessJwtClaims) {
    override fun toString() = "AccessToken(exp=${claims.expMs}, email=${claims.email != null})"
}

/** NaCl crypto_box (Curve25519 + XSalsa20-Poly1305) open, on BouncyCastle's lightweight primitives (no JCA provider). */
internal object NaclBox {
    fun keyPair(random: SecureRandom): Pair<ByteArray, ByteArray> {
        val sk = ByteArray(32)
        X25519.generatePrivateKey(random, sk)
        val pk = ByteArray(32)
        X25519.generatePublicKey(sk, 0, pk, 0)
        return sk to pk
    }

    /** [box] = 16-byte Poly1305 tag || ciphertext (Go box.Seal / libsodium crypto_box_easy layout, nonce stripped). Null if forged. */
    fun open(box: ByteArray, nonce: ByteArray, peerPublic: ByteArray, secret: ByteArray): ByteArray? {
        require(nonce.size == 24 && peerPublic.size == 32 && secret.size == 32)
        if (box.size < 16) return null
        val shared = ByteArray(32)
        if (!X25519.calculateAgreement(secret, 0, peerPublic, 0, shared, 0)) return null
        val k = hsalsa20(shared, ByteArray(16))
        java.util.Arrays.fill(shared, 0)
        val xs = XSalsa20Engine()
        xs.init(false, ParametersWithIV(KeyParameter(k), nonce))
        val polyKey = ByteArray(32)
        xs.processBytes(ByteArray(32), 0, 32, polyKey, 0)
        val mac = Poly1305()
        mac.init(KeyParameter(polyKey))
        mac.update(box, 16, box.size - 16)
        val tag = ByteArray(16)
        mac.doFinal(tag, 0)
        java.util.Arrays.fill(polyKey, 0)
        java.util.Arrays.fill(k, 0)
        if (!MessageDigest.isEqual(tag, box.copyOfRange(0, 16))) return null
        val out = ByteArray(box.size - 16)
        xs.processBytes(box, 16, out.size, out, 0)
        return out
    }

    /** HSalsa20(key, in16) via BC's salsaCore (which adds the input back; HSalsa20 doesn't, so subtract it). */
    fun hsalsa20(key: ByteArray, input: ByteArray): ByteArray {
        val st = IntArray(16)
        st[0] = 0x61707865; st[5] = 0x3320646e; st[10] = 0x79622d32; st[15] = 0x6b206574
        for (i in 0 until 4) {
            st[1 + i] = le32(key, 4 * i)
            st[11 + i] = le32(key, 16 + 4 * i)
            st[6 + i] = le32(input, 4 * i)
        }
        val x = IntArray(16)
        Salsa20Engine.salsaCore(20, st, x)
        val idx = intArrayOf(0, 5, 10, 15, 6, 7, 8, 9)
        val out = ByteArray(32)
        for ((j, w) in idx.withIndex()) {
            val v = x[w] - st[w]
            out[4 * j] = v.toByte(); out[4 * j + 1] = (v ushr 8).toByte(); out[4 * j + 2] = (v ushr 16).toByte(); out[4 * j + 3] = (v ushr 24).toByte()
        }
        return out
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
}

/** Small HttpURLConnection wrapper for the Access REST calls (metadata, JWKS, transfer). java.net only — works on Android too. */
internal object Http {
    class Resp(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
        fun bodyText(): String = String(body, Charsets.UTF_8)
    }

    fun get(url: String, timeoutMs: Int): Resp {
        val r = request("GET", url, emptyList(), timeoutMs, followRedirects = false)
        if (r.status != 200) throw IOException("HTTP ${r.status} from ${URL(url).host}")
        return r
    }

    fun request(
        method: String,
        url: String,
        headers: List<Pair<String, String>>,
        timeoutMs: Int,
        followRedirects: Boolean,
        onConnection: ((HttpURLConnection) -> Unit)? = null,
    ): Resp {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            onConnection?.invoke(c)
            c.requestMethod = method
            c.instanceFollowRedirects = followRedirects
            c.connectTimeout = minOf(timeoutMs, 15_000)
            c.readTimeout = timeoutMs
            c.useCaches = false
            c.setRequestProperty("User-Agent", AccessHeaders.USER_AGENT)
            for ((k, v) in headers) c.setRequestProperty(k, v)
            val status = c.responseCode
            val hs = LinkedHashMap<String, List<String>>()
            for ((k, v) in c.headerFields) if (k != null) hs[k] = v
            val body = if (method == "HEAD") ByteArray(0) else readCapped(if (status >= 400) c.errorStream else c.inputStream, 1 shl 20)
            return Resp(status, hs, body)
        } finally {
            c.disconnect()
        }
    }

    private fun readCapped(input: InputStream?, max: Int): ByteArray {
        if (input == null) return ByteArray(0)
        input.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < max) {
                val n = it.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
