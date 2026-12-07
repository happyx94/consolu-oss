package com.lulabs.consolu.core.cf

import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.HttpHead
import com.lulabs.consolu.core.net.RouteStep
import java.net.URI
import java.util.Base64
import java.util.Locale

/*
 * Consolu core/cf — Cloudflare Access for the SSH-over-WebSocket route (what `cloudflared access ssh` does).
 * Pure Kotlin/JVM. Protocolmd ("Cloudflare Access protocol", from cloudflared 2026.10.7 source).
 * Secrets (service-token secret, app token) are never put in messages, logs or toString().
 */

/** Resolved secret material. app-core reads it from the Vault right before connecting; don't keep it around. */
sealed class AccessCredential {
    object None : AccessCredential() {
        override fun toString() = "None"
    }

    /** Sent as Cf-Access-Client-Id / Cf-Access-Client-Secret (non-identity policy). */
    class ServiceToken(val clientId: String, val clientSecret: String) : AccessCredential() {
        override fun toString() = "ServiceToken(…)"
    }

    /** The app token (CF_Authorization JWT) from a browser sign-in; sent as Cf-Access-Token. */
    class AppToken(val jwt: String) : AccessCredential() {
        override fun toString() = "AppToken(…)"
    }
}

object AccessHeaders {
    const val CLIENT_ID = "Cf-Access-Client-Id"
    const val CLIENT_SECRET = "Cf-Access-Client-Secret"
    const val APP_TOKEN = "Cf-Access-Token"
    const val USER_AGENT = "Consolu/0.1 (Lu Labs; cloudflared-compatible)"

    fun forCredential(c: AccessCredential): List<Pair<String, String>> = when (c) {
        is AccessCredential.None -> emptyList()
        is AccessCredential.ServiceToken -> listOf(CLIENT_ID to c.clientId, CLIENT_SECRET to c.clientSecret)
        is AccessCredential.AppToken -> listOf(APP_TOKEN to c.jwt)
    }
}

sealed class AccessError(code: String, message: String, cause: Throwable? = null) :
    ConnectError(code, RouteStep.ACCESS, message, cause) {

    /** CF-RAY of Cloudflare's answer, when there was one (show it in error details; Cloudflare support asks for it). */
    var cfRay: String? = null
        internal set

    /** No (usable) credential: the edge redirected to the team's login page. */
    class LoginRequired(val hostname: String) :
        AccessError("access_login_required", "Sign in to Cloudflare Access for $hostname.")

    /** The app token's `exp` has passed (checked locally, or the edge redirected and the token is expired). */
    class TokenExpired(val hostname: String, val expiredAtMs: Long) :
        AccessError("access_expired", "Your Cloudflare Access sign-in for $hostname expired. Sign in again.")

    /** A service token was sent and the edge still redirected to login: wrong/revoked token or not in the app's policy. */
    class ServiceTokenRejected(val hostname: String) :
        AccessError("access_token_rejected", "Cloudflare Access didn't accept this service token for $hostname.")

    /** HTTP 403 from Access: signed in, but this identity isn't allowed by the app's policy. */
    class Denied(val hostname: String) :
        AccessError("access_denied", "Cloudflare Access denied this account for $hostname.")

    /** HTTP 530 (Cloudflare error 1033 etc.): no healthy tunnel connector for the hostname. */
    class TunnelDown(val hostname: String, val httpStatus: Int, val cfError: Int?) :
        AccessError("access_tunnel_down", "The Cloudflare tunnel for $hostname is down.")

    /** HTTP 502/503/504: the tunnel is up but the SSH server behind it isn't answering. */
    class OriginDown(val hostname: String, val httpStatus: Int) :
        AccessError("access_origin_down", "The tunnel for $hostname is up, but the SSH server behind it isn't answering.")

    /** Sign-in only: the hostname has no Access application (no metadata, no login redirect). */
    class NotAccessApp(val hostname: String) :
        AccessError("access_not_found", "$hostname isn't behind Cloudflare Access.")

    class LoginTimedOut(val hostname: String) :
        AccessError("access_login_timeout", "Sign-in for $hostname wasn't finished in time.")

    class LoginCancelled(val hostname: String) :
        AccessError("access_login_cancelled", "Sign-in for $hostname was canceled.")

    /** Sign-in plumbing failed (metadata signature, transfer service error, undecryptable token). */
    class LoginFailed(val hostname: String, val detail: String, cause: Throwable? = null) :
        AccessError("access_login_failed", "Sign-in for $hostname failed: $detail.", cause)

    class Unexpected(val hostname: String, val httpStatus: Int) :
        AccessError("access_unexpected", "Cloudflare answered HTTP $httpStatus for $hostname.")

    /**
     * HTTP 404 (rc3-fix): the edge / tunnel has no route for this name — cloudflared's catch-all ingress rule
     * (`service: http_status:404`) answered because no public hostname on the tunnel matches it. Additive: a `when` that
     * lists Unexpected / TunnelDown / OriginDown with an `else` keeps compiling.
     */
    class RouteMissing(val hostname: String, val httpStatus: Int) :
        AccessError("access_route_missing", "Cloudflare has no SSH route for $hostname (HTTP $httpStatus).")
}

object AccessClassifier {
    /** True if [head] is the Access login redirect (cloudflared's IsAccessResponse: 3xx + Location path /cdn-cgi/access/login…). */
    fun isLoginRedirect(head: HttpHead): Boolean {
        if (head.status !in 300..399) return false
        val loc = head.header("location") ?: return false
        val path = try {
            URI(loc).rawPath ?: ""
        } catch (_: Exception) {
            loc
        }
        return path.startsWith("/cdn-cgi/access/login")
    }

    /** Maps a non-101 answer to the WebSocket upgrade to an AccessError, given the credential that was sent. */
    fun classify(head: HttpHead, hostname: String, credential: AccessCredential, nowMs: Long = System.currentTimeMillis()): AccessError =
        classifyInner(head, hostname, credential, nowMs).also { it.cfRay = head.header("cf-ray") }

    private fun classifyInner(head: HttpHead, hostname: String, credential: AccessCredential, nowMs: Long): AccessError {
        if (isLoginRedirect(head)) {
            return when (credential) {
                is AccessCredential.ServiceToken -> AccessError.ServiceTokenRejected(hostname)
                is AccessCredential.AppToken -> {
                    val exp = AccessJwt.parse(credential.jwt)?.expMs
                    if (exp != null && exp <= nowMs + 60_000) AccessError.TokenExpired(hostname, exp) else AccessError.LoginRequired(hostname)
                }
                is AccessCredential.None -> AccessError.LoginRequired(hostname)
            }
        }
        val cfError = cloudflareErrorCode(head.bodySnippet)
        return when (head.status) {
            401, 403 -> if (credential is AccessCredential.ServiceToken) AccessError.ServiceTokenRejected(hostname) else AccessError.Denied(hostname)
            530 -> AccessError.TunnelDown(hostname, head.status, cfError)
            502, 503, 504 -> if (cfError == 1033) AccessError.TunnelDown(hostname, head.status, cfError) else AccessError.OriginDown(hostname, head.status)
            404 -> AccessError.RouteMissing(hostname, head.status)
            else -> AccessError.Unexpected(hostname, head.status)
        }
    }

    /** "error code: 1033" / "Error 1033" in a Cloudflare error page, else null. */
    fun cloudflareErrorCode(body: String): Int? {
        val m = Regex("(?i)error(?: code)?[:\\s]+(1\\d{3})").find(body) ?: return null
        return m.groupValues[1].toIntOrNull()
    }
}

/** JWT payload fields the app needs, read WITHOUT signature verification: the edge verifies tokens; the app only needs exp/email for UI and refresh. */
data class AccessJwtClaims(
    val expMs: Long?,
    val iatMs: Long?,
    val email: String?,
    val aud: List<String>,
    val issuer: String?,
)

object AccessJwt {
    fun parse(jwt: String): AccessJwtClaims? {
        val parts = jwt.trim().split('.')
        if (parts.size != 3) return null
        val payload = try {
            String(b64url(parts[1]), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val obj = try {
            MiniJson.parse(payload) as? Map<*, *>
        } catch (_: MiniJson.JsonError) {
            null
        } ?: return null
        val aud = when (val a = obj["aud"]) {
            is String -> listOf(a)
            is List<*> -> a.filterIsInstance<String>()
            else -> emptyList()
        }
        return AccessJwtClaims(
            expMs = (obj["exp"] as? Number)?.let { (it.toDouble() * 1000).toLong() },
            iatMs = (obj["iat"] as? Number)?.let { (it.toDouble() * 1000).toLong() },
            email = obj["email"] as? String,
            aud = aud,
            issuer = obj["iss"] as? String,
        )
    }

    /** True if [jwt] has an `exp` that is (within [skewMs]) in the past. A token without exp is not "expired". */
    fun isExpired(jwt: String, nowMs: Long, skewMs: Long = 60_000): Boolean {
        val exp = parse(jwt)?.expMs ?: return false
        return nowMs + skewMs >= exp
    }

    internal fun b64url(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trimEnd('='))
}

/** WebView fallback: the UI reads CookieManager.getInstance().getCookie("https://<hostname>") after the login page finishes. */
object AccessCookie {
    const val NAME = "CF_Authorization"

    /** Value of CF_Authorization in a Cookie header string ("a=b; CF_Authorization=…; c=d"), or null. */
    fun appTokenFromCookieHeader(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        for (part in cookieHeader.split(';')) {
            val i = part.indexOf('=')
            if (i <= 0) continue
            if (part.substring(0, i).trim() == NAME) {
                val v = part.substring(i + 1).trim().trim('"')
                return v.takeIf { it.count { c -> c == '.' } == 2 }
            }
        }
        return null
    }
}

internal fun String.asciiLower(): String = lowercase(Locale.ROOT)
