package com.lulabs.consolu.nettest.e2e

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.cf.AccessLogin
import com.lulabs.consolu.core.cf.AccessToken
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.cf.MiniJson
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.Timeouts
import java.io.File
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.URI
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Headless end-to-end check of core.cf's browser sign-in (token transfer), for a human / live browser to complete.
 *
 *   AccessLogin.begin(host) → login URL written to --url-file and stdout → awaitToken(--timeout-s)
 *   → prints ONLY: received yes/no, token length, exp-iat, aud/email claim match, edge check, WS 101 + SSH banner.
 *
 * The token is never printed or written anywhere; proxy credentials (HTTPS_PROXY userinfo) are never printed.
 * Exit: 0 all good · 2 no token (timeout / failure) · 3 token received but a check failed · 1 setup error.
 */
fun main(args: Array<String>) {
    // Must be set before the first HttpURLConnection use: allow Basic auth on the proxy CONNECT (JDK default disables it).
    System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "")
    val opts = parseArgs(args)
    val host = opts["host"] ?: "ssh-test.example.com"
    val urlFile = File(opts["url-file"] ?: "/tmp/consolu-net/login_url.txt")
    val timeoutS = (opts["timeout-s"] ?: "900").toLong()
    val expectEmail = opts["expect-email"]
    val timeouts = Timeouts()

    if (opts.containsKey("use-env-proxy")) installEnvProxy() else say("proxy: none (direct)")

    // MUST-02 live proof: the edge's signed cf-access-metadata header (status, length) and AccessLogin.appInfo's verdict.
    // Nothing secret: the metadata JWT is public (any HEAD gets it) and is not printed, only its length.
    if (opts.containsKey("appinfo-check")) {
        val ok = appInfoCheck(host, timeouts)
        if (opts.containsKey("precheck-only") && !opts.containsKey("precheck-service-token")) kotlin.system.exitProcess(if (ok) 0 else 3)
        if (!ok) kotlin.system.exitProcess(3)
    }

    opts["precheck-service-token"]?.let { path ->
        val (id, secret) = readServiceToken(File(path))
        val r = wsCheck(host, AccessCredential.ServiceToken(id, secret), timeouts)
        say("precheck service-token ws_upgrade_101: ${yn(r.upgraded)}  ssh_banner: ${yn(r.banner)}${r.err?.let { "  error: $it" } ?: ""}")
        if (opts.containsKey("precheck-only")) kotlin.system.exitProcess(if (r.upgraded && r.banner) 0 else 3)
    }

    val attempt = try {
        AccessLogin.begin(host, timeouts)
    } catch (e: AccessError) {
        say("begin: FAILED code=${e.code} ${e.message}")
        kotlin.system.exitProcess(1)
    } catch (e: Exception) {
        say("begin: FAILED ${e.javaClass.simpleName}: ${e.message}")
        kotlin.system.exitProcess(1)
    }
    // begin() only returns after the signed metadata verified (MUST-02: no unsigned fallback any more).
    say("app: host=${attempt.hostname} team=${attempt.authDomain} aud=${attempt.aud} metadata_verified=yes")
    urlFile.parentFile?.mkdirs()
    urlFile.writeText(attempt.loginUrl + "\n")
    try {
        Files.setPosixFilePermissions(urlFile.toPath(), PosixFilePermissions.fromString("rw-------"))
    } catch (_: Exception) {
    }
    say("login_url_file: ${urlFile.absolutePath}")
    say("LOGIN_URL ${attempt.loginUrl}")
    say("waiting up to ${timeoutS}s for the browser sign-in (open the URL above, sign in, then return here)…")

    val t0 = System.currentTimeMillis()
    val beat = Thread {
        try {
            while (true) {
                Thread.sleep(30_000)
                say("  …still waiting (${(System.currentTimeMillis() - t0) / 1000}s)")
            }
        } catch (_: InterruptedException) {
        }
    }.apply { isDaemon = true; start() }

    val token: AccessToken = try {
        attempt.awaitToken(timeoutS * 1000)
    } catch (e: AccessError) {
        beat.interrupt()
        say("received: no  (code=${e.code}: ${e.message}; after ${(System.currentTimeMillis() - t0) / 1000}s)")
        kotlin.system.exitProcess(2)
    } catch (e: Exception) {
        beat.interrupt()
        say("received: no  (${e.javaClass.simpleName}: ${e.message})")
        kotlin.system.exitProcess(2)
    }
    beat.interrupt()
    val c = token.claims
    say("received: yes  (after ${(System.currentTimeMillis() - t0) / 1000}s)")
    say("token_length: ${token.appToken.length}")
    val exp = c.expMs
    val iat = c.iatMs
    say("exp_minus_iat_s: ${if (exp != null && iat != null) (exp - iat) / 1000 else "n/a (exp or iat missing)"}")
    say("exp_in_future: ${yn(exp != null && exp > System.currentTimeMillis())}")
    val audOk = attempt.aud in c.aud
    say("aud_claim_matches_app: ${yn(audOk)}")
    val emailOk = if (expectEmail != null) c.email.equals(expectEmail, ignoreCase = true) else c.email != null
    say(if (expectEmail != null) "email_claim_matches_expected: ${yn(emailOk)}" else "email_claim_present: ${yn(emailOk)}")
    val edge = try {
        if (AccessLogin.verifyAtEdge(host, token.appToken)) "valid" else "rejected (login redirect)"
    } catch (e: Exception) {
        "error ${e.javaClass.simpleName}"
    }
    say("edge_token_check: $edge")
    val r = wsCheck(host, AccessCredential.AppToken(token.appToken), timeouts)
    say("ws_upgrade_101: ${yn(r.upgraded)}  ssh_banner: ${yn(r.banner)}${r.err?.let { "  error: $it" } ?: ""}")
    val ok = audOk && emailOk && edge == "valid" && r.upgraded && r.banner
    say("RESULT: ${if (ok) "PASS" else "FAIL"}")
    kotlin.system.exitProcess(if (ok) 0 else 3)
}

/** HEAD with cf-access-metadata-request (same fetcher appInfo uses), then appInfo(); prints facts only. */
private fun appInfoCheck(host: String, timeouts: Timeouts): Boolean {
    val t0 = System.nanoTime()
    val head = try {
        AccessLogin.metadataFetcher(host, 7_000)
    } catch (e: Exception) {
        say("appinfo: metadata HEAD failed ${e.javaClass.simpleName}")
        return false
    }
    val raw = head.header("cf-access-metadata")
    val alg = raw?.split('.')?.firstOrNull()?.let {
        try {
            (MiniJson.parse(String(java.util.Base64.getUrlDecoder().decode(it.trimEnd('=')), Charsets.UTF_8)) as? Map<*, *>)?.get("alg")
        } catch (_: Exception) {
            null
        }
    }
    say("appinfo: metadata_head_status=${head.status} cf_access_metadata_len=${raw?.length ?: 0} alg=${alg ?: "n/a"} (${(System.nanoTime() - t0) / 1_000_000} ms)")
    return try {
        val t1 = System.nanoTime()
        val info = AccessLogin.appInfo(host, timeouts)
        say("appinfo: verified=${info.verified} team=${info.authDomain} aud_len=${info.aud.length} app_hostname=${info.appHostname} (${(System.nanoTime() - t1) / 1_000_000} ms)")
        info.verified
    } catch (e: AccessError) {
        say("appinfo: FAILED code=${e.code} ${e.message}")
        false
    }
}

private class WsResult(val upgraded: Boolean, val banner: Boolean, val err: String?)

/** Opens the Access WebSocket with [cred] and reads the first line; true/false only, nothing secret printed. */
private fun wsCheck(host: String, cred: AccessCredential, timeouts: Timeouts): WsResult {
    val t = try {
        AccessTransportFactory(host, cred).open(timeouts, null)
    } catch (e: AccessError) {
        return WsResult(false, false, "${e.code}: ${e.message}")
    } catch (e: ConnectError) {
        return WsResult(false, false, "${e.code}: ${e.message}${causeChain(e.cause)}")
    } catch (e: Exception) {
        return WsResult(false, false, e.javaClass.simpleName + causeChain(e.cause))
    }
    try {
        t.setReadTimeoutMs(15_000)
        val line = StringBuilder()
        while (line.length < 255) {
            val b = t.input.read()
            if (b < 0 || b == '\n'.code) break
            line.append(b.toChar())
        }
        return WsResult(true, line.startsWith("SSH-2.0-"), null)
    } catch (e: Exception) {
        return WsResult(true, false, "read ${e.javaClass.simpleName}")
    } finally {
        t.close()
    }
}

private fun readServiceToken(f: File): Pair<String, String> {
    val m = MiniJson.parse(f.readText()) as? Map<*, *> ?: error("service token file isn't a JSON object")
    val id = m["client_id"] as? String ?: error("service token file has no client_id")
    val secret = m["client_secret"] as? String ?: error("service token file has no client_secret")
    return id to secret
}

/** HTTPS_PROXY (http://user:pass@host:port) → JVM proxy properties + a proxy-only Authenticator. Prints host:port only. */  // trufflehog:ignore (synthetic test value / parser string)
private fun installEnvProxy() {
    val raw = System.getenv("HTTPS_PROXY") ?: System.getenv("https_proxy") ?: System.getenv("ALL_PROXY")
    if (raw.isNullOrBlank()) {
        say("proxy: none (HTTPS_PROXY unset)")
        return
    }
    val u = URI(raw)
    val ph = u.host ?: error("HTTPS_PROXY has no host")
    val pp = if (u.port > 0) u.port else 3128
    for (scheme in listOf("http", "https")) {
        System.setProperty("$scheme.proxyHost", ph)
        System.setProperty("$scheme.proxyPort", pp.toString())
    }
    val noProxy = (System.getenv("NO_PROXY") ?: System.getenv("no_proxy") ?: "")
        .split(',').map { it.trim().removePrefix("[").removeSuffix("]") }.filter { it.isNotEmpty() }
    if (noProxy.isNotEmpty()) System.setProperty("http.nonProxyHosts", noProxy.joinToString("|"))
    val ui = u.userInfo // decoded
    if (ui != null && ui.contains(':')) {
        val user = ui.substringBefore(':')
        val pass = ui.substringAfter(':').toCharArray()
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? =
                if (requestorType == RequestorType.PROXY && requestingHost.equals(ph, ignoreCase = true)) PasswordAuthentication(user, pass) else null
        })
    }
    say("proxy: env HTTPS_PROXY $ph:$pp (auth ${yn(ui != null)})")
}

private fun parseArgs(args: Array<String>): Map<String, String> {
    val m = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        require(a.startsWith("--")) { "unexpected argument: $a" }
        val k = a.removePrefix("--")
        if (i + 1 < args.size && !args[i + 1].startsWith("--")) {
            m[k] = args[i + 1]; i += 2
        } else {
            m[k] = ""; i += 1
        }
    }
    return m
}

/** Exception class names + messages only (IO messages carry no credentials). */
private fun causeChain(t: Throwable?): String {
    val sb = StringBuilder()
    var c = t
    var n = 0
    while (c != null && n < 4) {
        sb.append(" <- ").append(c.javaClass.simpleName).append(": ").append(c.message?.take(160))
        c = c.cause; n++
    }
    return sb.toString()
}

private fun yn(b: Boolean) = if (b) "yes" else "no"

private fun say(s: String) {
    println(s)
    System.out.flush()
}
