package com.lulabs.consolu.nettest

import com.lulabs.consolu.core.cf.AccessClassifier
import com.lulabs.consolu.core.cf.AccessCookie
import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.cf.AccessHeaders
import com.lulabs.consolu.core.cf.AccessJwt
import com.lulabs.consolu.core.cf.AccessLogin
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.cf.Http
import com.lulabs.consolu.core.cf.LoginAttempt
import com.lulabs.consolu.core.cf.MiniJson
import com.lulabs.consolu.core.cf.NaclBox
import com.lulabs.consolu.core.net.HostnameMatch
import com.lulabs.consolu.core.net.HttpHead
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.BytePipe
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.SshAlgorithms
import com.lulabs.consolu.core.ssh.SshCommands
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshFingerprint
import com.lulabs.consolu.core.ssh.SshSelfTest
import com.lulabs.consolu.core.ssh.RawChannelTuning
import com.lulabs.consolu.core.ssh.SshSession
import com.sun.net.httpserver.HttpServer
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.math.ec.rfc7748.X25519
import java.io.File
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

private fun b64u(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
private fun fakeJwt(payloadJson: String) = b64u("""{"alg":"none"}""".toByteArray()) + "." + b64u(payloadJson.toByteArray()) + ".c2ln"
private fun unsignedBig(x: BigInteger): ByteArray = x.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }

/** NaCl box seal (test-only mirror of NaclBox.open): returns (service-public-key header, transfer body). */
private fun naclSealForTransfer(recipientPub: ByteArray, plain: ByteArray): Pair<String, String> {
    val senderSk = ByteArray(32) { (it * 13 + 5).toByte() }
    val senderPk = ByteArray(32); X25519.generatePublicKey(senderSk, 0, senderPk, 0)
    val shared = ByteArray(32); X25519.calculateAgreement(senderSk, 0, recipientPub, 0, shared, 0)
    val k = NaclBox.hsalsa20(shared, ByteArray(16))
    val nonce = ByteArray(24) { (it + 1).toByte() }
    val xs = XSalsa20Engine(); xs.init(true, ParametersWithIV(KeyParameter(k), nonce))
    val polyKey = ByteArray(32); xs.processBytes(ByteArray(32), 0, 32, polyKey, 0)
    val ct = ByteArray(plain.size); xs.processBytes(plain, 0, plain.size, ct, 0)
    val mac = Poly1305(); mac.init(KeyParameter(polyKey)); mac.update(ct, 0, ct.size)
    val tag = ByteArray(16); mac.doFinal(tag, 0)
    return Base64.getUrlEncoder().encodeToString(senderPk) to Base64.getEncoder().encodeToString(nonce + tag + ct)
}

private const val HOST = "ssh-test.example.com"
private const val AUD = "1cc238a4c5ddd6c450221a91ed3f4f8054512fab2b0a5d34baaedddef9db4bc1"

fun cfTests(vectorsDir: String) {
    // --- small pieces ---------------------------------------------------------------------------------------------
    T.check("cf.minijson") {
        val v = MiniJson.parse("""{"a":[1,2.5,-3e2,true,false,null],"s":"x\"\\\/\u00e9\n","o":{"k":"v"}}""") as Map<*, *>
        val a = v["a"] as List<*>
        expectEq(6, a.size); expectEq(1.0, (a[0] as Number).toDouble()); expectEq(-300.0, (a[2] as Number).toDouble())
        expectEq(true, a[3]); expectEq(null, a[5])
        expectEq("x\"\\/é\n", v["s"]); expectEq("v", (v["o"] as Map<*, *>)["k"])
        for (bad in listOf("{", "{\"a\":}", "[1,]", "\"abc", "{} x", "tru")) expectThrows<MiniJson.JsonError> { MiniJson.parse(bad) }
    }
    T.check("cf.jwt.parse+exp (no signature check, by design)") {
        val now = 1_800_000_000_000L
        val j = fakeJwt("""{"aud":["a1","a2"],"email":"t@example.com","exp":1800000600,"iat":1800000000,"iss":"https://x.cloudflareaccess.com"}""")
        val c = AccessJwt.parse(j)!!
        expectEq(1_800_000_600_000L, c.expMs); expectEq(1_800_000_000_000L, c.iatMs); expectEq(listOf("a1", "a2"), c.aud)
        expectEq("t@example.com", c.email); expectEq("https://x.cloudflareaccess.com", c.issuer)
        expectEq(listOf("one"), AccessJwt.parse(fakeJwt("""{"aud":"one"}"""))!!.aud, "aud as string")
        expect(!AccessJwt.isExpired(j, now)) { "fresh" }
        expect(AccessJwt.isExpired(j, now + 545_000)) { "within 60 s skew counts as expired" }
        expect(!AccessJwt.isExpired(fakeJwt("""{"aud":"x"}"""), now)) { "no exp = not expired" }
        for (bad in listOf("abc", "a.b", "a.%%%.c", b64u("x".toByteArray()) + "." + b64u("[1]".toByteArray()) + ".s")) expectEq(null, AccessJwt.parse(bad), bad)
    }
    T.check("cf.cookie.CF_Authorization") {
        val jwt = fakeJwt("""{"aud":"x"}""")
        expectEq(jwt, AccessCookie.appTokenFromCookieHeader("a=b; CF_Authorization=$jwt; c=d"))
        expectEq(jwt, AccessCookie.appTokenFromCookieHeader("CF_Authorization=\"$jwt\""))
        expectEq(null, AccessCookie.appTokenFromCookieHeader("CF_AppSession=abc; x=y"))
        expectEq(null, AccessCookie.appTokenFromCookieHeader("CF_Authorization=notajwt"))
        expectEq(null, AccessCookie.appTokenFromCookieHeader(null))
        expectEq("CF_Authorization", AccessCookie.NAME)
    }
    T.check("cf.headers+redaction") {
        val st = AccessCredential.ServiceToken("abcdef123456.access", "SECRETVALUE")
        expectEq(listOf("Cf-Access-Client-Id" to "abcdef123456.access", "Cf-Access-Client-Secret" to "SECRETVALUE"), AccessHeaders.forCredential(st))
        expectEq(listOf("Cf-Access-Token" to "j.w.t"), AccessHeaders.forCredential(AccessCredential.AppToken("j.w.t")))
        expectEq(emptyList<Pair<String, String>>(), AccessHeaders.forCredential(AccessCredential.None))
        expect(!st.toString().contains("SECRET") && !st.toString().contains("123456")) { "ServiceToken.toString leaks: $st" }
        expect(!st.toString().contains("abc")) { "ServiceToken.toString must not show any client-id prefix (NIT-07): $st" }
        expect(!AccessCredential.AppToken("j.w.t").toString().contains("j.w.t")) { "AppToken.toString leaks" }
        expect(AccessHeaders.USER_AGENT.contains("Lu Labs")) { "UA" }
    }
    val login302 = HttpHead(302, "Found", listOf(
        "Location" to "https://your-team.cloudflareaccess.com/cdn-cgi/access/login/$HOST?kid=$AUD&meta=x&redirect_url=%2F",
        "CF-RAY" to "8f1f-FRA",
    ))
    T.check("cf.classify.302-login-by-credential") {
        val now = System.currentTimeMillis()
        expect(AccessClassifier.isLoginRedirect(login302)) { "isLoginRedirect" }
        expect(AccessClassifier.classify(login302, HOST, AccessCredential.None) is AccessError.LoginRequired) { "none" }
        expect(AccessClassifier.classify(login302, HOST, AccessCredential.ServiceToken("i", "s")) is AccessError.ServiceTokenRejected) { "service token" }
        val fresh = fakeJwt("""{"exp":${now / 1000 + 3600}}""")
        val old = fakeJwt("""{"exp":${now / 1000 - 10}}""")
        expect(AccessClassifier.classify(login302, HOST, AccessCredential.AppToken(fresh)) is AccessError.LoginRequired) { "fresh app token → login" }
        val e = AccessClassifier.classify(login302, HOST, AccessCredential.AppToken(old))
        expect(e is AccessError.TokenExpired) { "expired app token → $e" }
        expectEq("8f1f-FRA", e.cfRay, "cfRay"); expectEq("access_expired", e.code); expectEq(RouteStep.ACCESS, e.step)
        expect(!AccessClassifier.isLoginRedirect(HttpHead(302, "Found", listOf("Location" to "https://$HOST/other")))) { "other redirect" }
    }
    T.check("cf.classify.status-codes") {
        fun c(status: Int, body: String = "", cred: AccessCredential = AccessCredential.None) =
            AccessClassifier.classify(HttpHead(status, "", listOf("Cf-Ray" to "r1"), body), HOST, cred)
        expect(c(403, "<title>Error ・ Cloudflare Access</title>") is AccessError.Denied) { "403" }
        expect(c(403, cred = AccessCredential.ServiceToken("i", "s")) is AccessError.ServiceTokenRejected) { "403 + service token" }
        val t = c(530, "error code: 1033"); expect(t is AccessError.TunnelDown && t.cfError == 1033) { "530/1033 $t" }
        val o = c(502, "error code: 502"); expect(o is AccessError.OriginDown && o.httpStatus == 502) { "502 $o" }
        expect(c(502, "Error 1033 Argo Tunnel error") is AccessError.TunnelDown) { "502 + 1033" }
        expect(c(404) is AccessError.RouteMissing) { "404 → route missing (rc3-fix)" }
        expectEq("r1", c(404).cfRay)
        expect(c(418) is AccessError.Unexpected) { "other status stays Unexpected" }
        expectEq(1033, AccessClassifier.cloudflareErrorCode("error code: 1033")); expectEq(null, AccessClassifier.cloudflareErrorCode("error code: 502"))
    }
    T.check("cf.classify.rc3-edge-heads(404,530±1033,502±1033,403)") {
        // Fake heads as Cloudflare's edge / cloudflared send them (CF_ACCESS_PROTOCOL.md; HOME_SERVER_SETUP.md):
        // 404 = no public hostname (catch-all `http_status:404`), 530/1033 = no connector, 502 = origin (sshd) down.
        fun c(status: Int, body: String = "", cred: AccessCredential = AccessCredential.None) =
            AccessClassifier.classify(HttpHead(status, "", listOf("CF-RAY" to "8f20-FRA"), body), HOST, cred)
        val r = c(404)
        expect(r is AccessError.RouteMissing && r.httpStatus == 404 && r.hostname == HOST) { "404 $r" }
        expectEq("access_route_missing", r.code); expectEq(RouteStep.ACCESS, r.step); expectEq("8f20-FRA", r.cfRay)
        expect(!r.message.orEmpty().contains("cloudflareaccess")) { "no team domain in the message" }
        expect(c(404, cred = AccessCredential.ServiceToken("i", "s")) is AccessError.RouteMissing) { "404 + service token is still route missing" }
        val t1 = c(530, "error code: 1033")
        expect(t1 is AccessError.TunnelDown && t1.httpStatus == 530 && t1.cfError == 1033) { "530 + 1033 $t1" }
        val t2 = c(530)
        expect(t2 is AccessError.TunnelDown && t2.httpStatus == 530 && t2.cfError == null) { "530 without 1033 $t2" }
        expectEq("access_tunnel_down", t2.code)
        val t3 = c(502, "<h1>Error 1033</h1> Cloudflare Tunnel error")
        expect(t3 is AccessError.TunnelDown && t3.httpStatus == 502 && t3.cfError == 1033) { "502 + 1033 $t3" }
        val o = c(502, "Bad gateway")
        expect(o is AccessError.OriginDown && o.httpStatus == 502) { "502 plain $o" }
        expectEq("access_origin_down", o.code)
        expect(c(503) is AccessError.OriginDown && c(504) is AccessError.OriginDown) { "503/504" }
        expect(t1.code != o.code) { "530 and 502 must be different codes" }
        val d = c(403, "<title>Access denied</title>")
        expect(d is AccessError.Denied) { "403 $d" }
        expectEq("access_denied", d.code)
        expect(c(403, cred = AccessCredential.ServiceToken("i", "s")) is AccessError.ServiceTokenRejected) { "403 + service token" }
    }
    T.check("cf.transport-factory.expired-token-fails-fast") {
        val steps = ArrayList<String>()
        val old = fakeJwt("""{"exp":${System.currentTimeMillis() / 1000 + 10}}""")
        val e = expectThrows<AccessError.TokenExpired> {
            AccessTransportFactory("unreachable.invalid", AccessCredential.AppToken(old)).open(Timeouts(1000, 1000), RouteListener { s, r -> steps.add("$s:${r.javaClass.simpleName}") })
        }
        expectEq(listOf("ACCESS:Failed"), steps, "no network steps"); expect(e.message!!.contains("unreachable.invalid")) { "msg" }
    }
    T.check("net.hostname-pattern") {
        expect(HostnameMatch.matchesPattern("a.example.com", "*.example.com")) { "wildcard" }
        expect(!HostnameMatch.matchesPattern("a.b.example.com", "*.example.com")) { "one label only" }
        expect(!HostnameMatch.matchesPattern("example.com", "*.example.com")) { "bare" }
        expect(!HostnameMatch.matchesPattern("x.com", "*.com")) { "*.com refused" }
        expect(HostnameMatch.matchesPattern("example.com", "example.com")) { "exact" }
    }

    // --- token transfer crypto ------------------------------------------------------------------------------------
    val lines = File(vectorsDir, "nacl_box_vectors.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(' ') }
    T.check("cf.naclbox.vectors(libsodium)") {
        var n = 0
        for (f in lines.filter { it[0] == "box" || it[0] == "transfer" }) {
            val sk = hex(f[1]); val senderPk = Base64.getUrlDecoder().decode(f[2]); val nonce = hex(f[3])
            val plain = if (f[4] == "-") ByteArray(0) else hex(f[4])
            val body = Base64.getDecoder().decode(f[5])
            expect(body.copyOfRange(0, 24).contentEquals(nonce)) { "nonce prefix" }
            val got = NaclBox.open(body.copyOfRange(24, body.size), nonce, senderPk, sk) ?: throw AssertionFailed("open failed for ${plain.size} B")
            expect(got.contentEquals(plain)) { "plaintext mismatch for ${plain.size} B" }
            val tampered = body.copyOf(); tampered[24 + (n % (tampered.size - 24))] = (tampered[24 + (n % (tampered.size - 24))].toInt() xor 1).toByte()
            expectEq(null, NaclBox.open(tampered.copyOfRange(24, tampered.size), nonce, senderPk, sk)?.size, "tampered must fail")
            n++
        }
        expect(n >= 15) { "only $n vectors" }
    }
    T.check("cf.naclbox.beforenm(hsalsa20)") {
        for (f in lines.filter { it[0] == "beforenm" }) {
            val shared = ByteArray(32); X25519.scalarMult(hex(f[1]), 0, hex(f[2]), 0, shared, 0)
            expectEq(f[3], NaclBox.hsalsa20(shared, ByteArray(16)).hex(), "beforenm")
        }
    }
    T.check("cf.loginUrl=cloudflared format") {
        val sk = ByteArray(32) { (it * 7 + 1).toByte() }
        val a = LoginAttempt.forTest(HOST, AccessLogin.AppInfo("your-team.cloudflareaccess.com", AUD, HOST, true), sk)
        expectEq(44, a.publicKeyB64Url.length, "pubkey b64url with padding"); expect(a.publicKeyB64Url.endsWith("=")) { "padded" }
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val p = enc(a.publicKeyB64Url)
        val want = "https://$HOST/cdn-cgi/access/cli?aud=$AUD&edge_token_transfer=true&redirect_url=" +
            enc("https://$HOST?aud=$AUD&token=$p") + "&send_org_token=true&token=$p"
        expectEq(want, a.loginUrl, "login URL")
        val u = URI(a.loginUrl)
        expectEq(listOf("aud", "edge_token_transfer", "redirect_url", "send_org_token", "token"), u.rawQuery.split('&').map { it.substringBefore('=') }, "sorted keys")
        expectEq(a.publicKeyB64Url, URLDecoder.decode(u.rawQuery.split('&').last().substringAfter('='), "UTF-8"))
    }

    // --- awaitToken against a local fake transfer service ----------------------------------------------------------
    val tv = lines.first { it[0] == "transfer" }
    fun withTransfer(handler: (Int) -> Triple<Int, Map<String, String>, ByteArray>, delayMs: Long = 0, body: (String) -> Unit) {
        val hits = AtomicInteger()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/transfer/") { ex ->
            val i = hits.incrementAndGet()
            if (delayMs > 0) Thread.sleep(delayMs)
            val (code, hs, b) = handler(i)
            for ((k, v) in hs) ex.responseHeaders.add(k, v)
            ex.sendResponseHeaders(code, if (b.isEmpty()) -1 else b.size.toLong())
            if (b.isNotEmpty()) ex.responseBody.use { it.write(b) }
            ex.close()
        }
        srv.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        srv.start()
        val saved = AccessLogin.transferStoreBase
        try {
            AccessLogin.transferStoreBase = "http://127.0.0.1:${srv.address.port}/"
            body("hits")
        } finally {
            AccessLogin.transferStoreBase = saved
            srv.stop(0)
        }
    }
    val info = AccessLogin.AppInfo("t0.cloudflareaccess.com", "test-aud", HOST, true)
    T.check("cf.awaitToken.wait-wait-200→token") {
        withTransfer({ i -> if (i < 3) Triple(404, emptyMap(), "waiting".toByteArray()) else Triple(200, mapOf("service-public-key" to tv[2]), tv[5].toByteArray()) }) {
            val t0 = System.currentTimeMillis()
            val tok = LoginAttempt.forTest(HOST, info, hex(tv[1])).awaitToken(20_000)
            expectEq(listOf("test-aud"), tok.claims.aud); expectEq("tester@example.com", tok.claims.email)
            expect(tok.appToken.count { it == '.' } == 2) { "jwt shape" }
            expect(!tok.toString().contains(tok.appToken)) { "toString leaks token" }
            expect(System.currentTimeMillis() - t0 >= 1800) { "should space the quick 'not yet' answers ≥1 s" }
        }
    }
    T.check("cf.awaitToken.wrong-aud→LoginFailed") {
        withTransfer({ Triple(200, mapOf("service-public-key" to tv[2]), tv[5].toByteArray()) }) {
            val e = expectThrows<AccessError.LoginFailed> { LoginAttempt.forTest(HOST, info.copy(aud = "other-aud"), hex(tv[1])).awaitToken(10_000) }
            expect(e.message!!.contains("different Access app")) { e.message!! }
        }
    }
    T.check("cf.awaitToken.wrong-key→LoginFailed") {
        withTransfer({ Triple(200, mapOf("service-public-key" to tv[2]), tv[5].toByteArray()) }) {
            expectThrows<AccessError.LoginFailed> { LoginAttempt.forTest(HOST, info, ByteArray(32) { 9 }).awaitToken(10_000) }
        }
    }
    T.check("cf.awaitToken.timeout") {
        withTransfer({ Triple(404, emptyMap(), ByteArray(0)) }, delayMs = 200) {
            expectThrows<AccessError.LoginTimedOut> { LoginAttempt.forTest(HOST, info, hex(tv[1])).awaitToken(1500) }
        }
    }
    T.check("cf.awaitToken.5xx×5→LoginFailed") {
        withTransfer({ Triple(502, emptyMap(), ByteArray(0)) }) {
            val e = expectThrows<AccessError.LoginFailed> { LoginAttempt.forTest(HOST, info, hex(tv[1])).awaitToken(30_000) }
            expect(e.message!!.contains("502")) { e.message!! }
        }
    }
    T.check("cf.awaitToken.cancel-during-long-poll") {
        withTransfer({ Triple(404, emptyMap(), ByteArray(0)) }, delayMs = 8000) {
            val a = LoginAttempt.forTest(HOST, info, hex(tv[1]))
            Thread { Thread.sleep(600); a.cancel() }.apply { isDaemon = true; start() }
            val t0 = System.currentTimeMillis()
            expectThrows<AccessError.LoginCancelled> { a.awaitToken(60_000) }
            expect(System.currentTimeMillis() - t0 < 5000) { "cancel took too long" }
            expect(a.isKeyWiped) { "secret key must be zeroed after cancel (NIT-05)" }
        }
    }
    // NIT-05: the NaCl secret key is zeroed however the attempt ends; a finished attempt can't be reused.
    T.check("cf.awaitToken.secret-key-zeroed(success/timeout/failure/cancel-before)") {
        withTransfer({ Triple(200, mapOf("service-public-key" to tv[2]), tv[5].toByteArray()) }) {
            val ok = LoginAttempt.forTest(HOST, info, hex(tv[1]))
            expect(!ok.isKeyWiped) { "fresh attempt already wiped" }
            ok.awaitToken(10_000)
            expect(ok.isKeyWiped) { "not wiped after success" }
            expectThrows<AccessError.LoginFailed> { ok.awaitToken(10_000) } // one-shot
            val bad = LoginAttempt.forTest(HOST, info.copy(aud = "other-aud"), hex(tv[1]))
            expectThrows<AccessError.LoginFailed> { bad.awaitToken(10_000) }
            expect(bad.isKeyWiped) { "not wiped after LoginFailed" }
        }
        withTransfer({ Triple(404, emptyMap(), ByteArray(0)) }, delayMs = 100) {
            val t = LoginAttempt.forTest(HOST, info, hex(tv[1]))
            expectThrows<AccessError.LoginTimedOut> { t.awaitToken(700) }
            expect(t.isKeyWiped) { "not wiped after timeout" }
            val c = LoginAttempt.forTest(HOST, info, hex(tv[1]))
            c.cancel()
            expect(c.isKeyWiped) { "not wiped by cancel() before awaitToken" }
            expectThrows<AccessError.LoginCancelled> { c.awaitToken(5_000) }
        }
    }
    // NIT-09: an app token with no aud (or a different one) is refused.
    T.check("cf.awaitToken.empty-aud→LoginFailed") {
        val sk = ByteArray(32) { (it * 3 + 11).toByte() }
        val pk = ByteArray(32); X25519.generatePublicKey(sk, 0, pk, 0)
        fun payload(audJson: String?): Pair<String, String> {
            val claims = (if (audJson != null) "\"aud\":$audJson," else "") + "\"email\":\"t@example.com\",\"exp\":${System.currentTimeMillis() / 1000 + 3600}"
            return naclSealForTransfer(pk, "{\"app_token\":\"${fakeJwt("{$claims}")}\"}".toByteArray())
        }
        for ((label, audJson) in listOf("missing" to null, "empty-list" to "[]", "empty-string" to "\"\"")) {
            val (key, body) = payload(audJson)
            withTransfer({ Triple(200, mapOf("service-public-key" to key), body.toByteArray()) }) {
                val e = expectThrows<AccessError.LoginFailed> { LoginAttempt.forTest(HOST, info, sk).awaitToken(10_000) }
                expect(e.message!!.contains("different Access app")) { "$label: ${e.message}" }
            }
        }
        val (key, body) = payload("[\"test-aud\"]") // control: the seal helper + same claims with the right aud pass
        withTransfer({ Triple(200, mapOf("service-public-key" to key), body.toByteArray()) }) {
            expectEq(listOf("test-aud"), LoginAttempt.forTest(HOST, info, sk).awaitToken(10_000).claims.aud)
        }
    }

    // --- appInfo: signed metadata (RS256 vs JWKS) and the redirect fallback ------------------------------------------
    val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
    val kp = kpg.genKeyPair(); val other = kpg.genKeyPair()
    val pub = kp.public as RSAPublicKey
    val jwks = """{"keys":[{"kid":"k1","kty":"RSA","alg":"RS256","use":"sig","n":"${b64u(unsignedBig(pub.modulus))}","e":"${b64u(unsignedBig(pub.publicExponent))}"}]}"""
    fun meta(domain: String, host: String = HOST, iatS: Long = System.currentTimeMillis() / 1000, type: String = "match", signer: java.security.PrivateKey = kp.private): String {
        val h = b64u("""{"alg":"RS256","kid":"k1","typ":"JWT"}""".toByteArray())
        val p = b64u("""{"type":"$type","hostname":"$host","auth_domain":"$domain","aud":"AUD-$domain","app_hostname":"$host","iat":$iatS}""".toByteArray())
        val s = Signature.getInstance("SHA256withRSA").apply { initSign(signer); update("$h.$p".toByteArray()) }.sign()
        return "$h.$p.${b64u(s)}"
    }
    fun withFetchers(metaJwt: String?, redirectLoc: String? = null, body: () -> Unit) {
        val m = AccessLogin.metadataFetcher; val j = AccessLogin.jwksFetcher; val r = AccessLogin.redirectFetcher
        try {
            AccessLogin.metadataFetcher = { _, _ -> Http.Resp(200, if (metaJwt != null) mapOf("Cf-Access-Metadata" to listOf(metaJwt)) else emptyMap(), ByteArray(0)) }
            AccessLogin.jwksFetcher = { _ -> jwks }
            AccessLogin.redirectFetcher = { _, _ -> Http.Resp(if (redirectLoc != null) 302 else 200, if (redirectLoc != null) mapOf("Location" to listOf(redirectLoc)) else emptyMap(), ByteArray(0)) }
            body()
        } finally {
            AccessLogin.metadataFetcher = m; AccessLogin.jwksFetcher = j; AccessLogin.redirectFetcher = r
        }
    }
    T.check("cf.appInfo.signed-metadata-ok") {
        withFetchers(meta("t1.cloudflareaccess.com")) {
            val i = AccessLogin.appInfo(HOST)
            expectEq(AccessLogin.AppInfo("t1.cloudflareaccess.com", "AUD-t1.cloudflareaccess.com", HOST, true), i)
        }
    }
    T.check("cf.appInfo.bad-signature/stale/wrong-host/type/domain→LoginFailed") {
        withFetchers(meta("t2.cloudflareaccess.com", signer = other.private)) { expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) } }
        withFetchers(meta("t3.cloudflareaccess.com", iatS = System.currentTimeMillis() / 1000 - 3 * 86400)) { expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) } }
        withFetchers(meta("t4.cloudflareaccess.com", host = "evil.example.com")) { expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) } }
        withFetchers(meta("t5.cloudflareaccess.com", type = "nomatch")) { expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) } }
        withFetchers(meta("evil.example.com")) { expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) } }
    }
    // MUST-02: no signed metadata header = no sign-in. The unsigned login redirect is never trusted for team/AUD.
    T.check("cf.appInfo.no-metadata+access-redirect→LoginFailed(MUST-02)") {
        withFetchers(null, "https://t6.cloudflareaccess.com/cdn-cgi/access/login/$HOST?kid=AUD6&redirect_url=%2F") {
            val e = expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) }
            expect(e.message!!.contains(AccessLogin.UNVERIFIED_DETAIL)) { e.message!! }
            expectEq("access_login_failed", e.code)
            val b = expectThrows<AccessError.LoginFailed> { AccessLogin.begin(HOST) }
            expect(b.message!!.contains(AccessLogin.UNVERIFIED_DETAIL)) { b.message!! }
        }
        // An attacker-chosen team in the redirect changes nothing.
        withFetchers(null, "https://evil-team.cloudflareaccess.com/cdn-cgi/access/login/$HOST?kid=EVIL") {
            expectThrows<AccessError.LoginFailed> { AccessLogin.begin(HOST) }
        }
        withFetchers(null, "https://example.com/login") { expectThrows<AccessError.NotAccessApp> { AccessLogin.appInfo(HOST) } }
        withFetchers(null, null) { expectThrows<AccessError.NotAccessApp> { AccessLogin.appInfo(HOST) } }
    }
    T.check("cf.appInfo.malformed-metadata→LoginFailed") {
        for (bad in listOf("abc", "a.b", "!!!.@@@.###", b64u("{}".toByteArray()) + ".x.y", "e30.e30.c2ln")) {
            withFetchers(bad, "https://t7.cloudflareaccess.com/cdn-cgi/access/login/$HOST?kid=AUD7") {
                val e = expectThrows<AccessError.LoginFailed> { AccessLogin.appInfo(HOST) }
                expect(e.message!!.contains("verify") || e.message!!.contains("team domain")) { "'$bad' → ${e.message}" }
            }
        }
    }
    T.check("cf.begin.signed-metadata→attempt; unverified AppInfo refused") {
        withFetchers(meta("t8.cloudflareaccess.com")) {
            val a = AccessLogin.begin(HOST)
            expectEq("t8.cloudflareaccess.com", a.authDomain); expectEq("AUD-t8.cloudflareaccess.com", a.aud)
            a.cancel()
        }
        val unverified = AccessLogin.AppInfo("t9.cloudflareaccess.com", "AUD9", HOST, false)
        val e = expectThrows<AccessError.LoginFailed> { LoginAttempt.forTest(HOST, unverified, ByteArray(32) { 1 }) }
        expect(e.message!!.contains(AccessLogin.UNVERIFIED_DETAIL)) { e.message!! }
    }
}

fun sshTests() {
    T.check("ssh.fingerprint-vectors(ssh-keygen)") {
        val v = listOf(
            "AAAAC3NzaC1lZDI1NTE5AAAAIBgxDdrpgVspFJXJpsDZQntIplaUNGALX8J0cpFn8anb" to ("ssh-ed25519" to "SHA256:p2thfFiWM8w7zO8eOVMgHs/yaIL8bMi7xXq2ldNdcZA"),
            "AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBKx+BZHQA31+AEtwICzaws36NQVSBGL2aFCcKO668XYNqU5Zlbj3Yq6OOvnCoSdmHRgDYdpkXM+KEBriy1kneAc=" to ("ecdsa-sha2-nistp256" to "SHA256:bRO248eT1YagIdrGesTeRLRauUSoSA4M4PO+fsM3LTI"),
        )
        for ((b64, want) in v) {
            val blob = Base64.getDecoder().decode(b64)
            expectEq(want.first, SshFingerprint.keyType(blob)); expectEq(want.second, SshFingerprint.sha256(blob))
        }
        expectEq("unknown", SshFingerprint.keyType(byteArrayOf(0, 0, 0)))
    }
    T.check("ssh.bytepipe.grow+eof+close") {
        var closedCb = 0
        val p = BytePipe(16, 1 shl 20) { closedCb++ }
        val data = pattern(300_000, 3)
        val w = Thread { var o = 0; while (o < data.size) { val n = minOf(7777, data.size - o); p.sink.write(data, o, n); o += n }; p.sink.close() }
        w.start()
        val got = java.io.ByteArrayOutputStream(); val b = ByteArray(4096)
        while (true) { val n = p.source.read(b, 0, b.size); if (n < 0) break; got.write(b, 0, n) }
        w.join(5000)
        expect(got.toByteArray().contentEquals(data)) { "pipe damaged data" }
        expectEq(1, closedCb, "onSinkClosed once"); p.sink.close(); expectEq(1, closedCb, "still once")
        val q = BytePipe(16, 64) {}
        q.source.close(); q.sink.write(ByteArray(1000)) // reader gone: dropped, no block
    }
    T.check("ssh.bytepipe.dropWhenFull(stderr, 0.2 raw)") {
        // conn-fix 0.2: a raw channel's stderr pipe drops beyond its cap instead of blocking JSch's reader thread.
        val p = BytePipe(16, 64, dropWhenFull = true) {}
        val t0 = System.nanoTime()
        p.sink.write(pattern(1000, 5)) // nobody reads: must return at once
        expect((System.nanoTime() - t0) / 1_000_000 < 500) { "dropWhenFull write blocked" }
        expectEq(64, p.source.available(), "kept exactly the cap")
        val b = ByteArray(100); val n = p.source.read(b, 0, b.size)
        expectEq(64, n); expect(b.copyOf(64).contentEquals(pattern(1000, 5).copyOf(64))) { "kept the first bytes" }
        p.sink.close(); expectEq(-1, p.source.read(b, 0, b.size))
    }
    T.check("ssh.raw.tuningDefaults(sftp-spike REC 2)") {
        // conn-fix 0.2: the raw-channel defaults are sftp-spike's FINAL recommendation; the pipe stays ≥ 4 × the 2 MiB
        // no-shell in-flight budget so JSch's session thread never blocks on a slow SFTP consumer.
        val t = RawChannelTuning()
        expectEq(2 * 1024 * 1024, t.windowMaxBytes, "window 2 MiB")
        expectEq(32 * 1024, t.packetMaxBytes, "packet 32 KiB")
        expect(t.pipeMaxBytes >= 4 * 2 * 1024 * 1024) { "pipe ${t.pipeMaxBytes} < 4 × 2 MiB" }
        expectEq(t, SshSession.rawTuning, "process default = the recommendation")
    }
    T.check("ssh.hostKeyOrder") {
        val o = SshAlgorithms.hostKeyOrder(listOf("ecdsa-sha2-nistp256"))
        expectEq("ecdsa-sha2-nistp256", o.first())
        val r = SshAlgorithms.hostKeyOrder(listOf("ssh-rsa"))
        expectEq(listOf("rsa-sha2-512", "rsa-sha2-256"), r.take(2))
        expectEq(SshAlgorithms.HOST_KEY, SshAlgorithms.hostKeyOrder(emptyList()))
        expect(SshAlgorithms.HOST_KEY.none { it == "ssh-rsa" || it == "ssh-dss" }) { "no SHA-1 host keys" }
    }
    T.check("ssh.macOrder(NIT-13)") {
        // 0.4 net04 NIT-13 decision: hmac-sha1(-etm) stay offered, but only as the last two (as OpenSSH 10.2's own client
        // default list); every SHA-2 MAC comes first, and AEAD ciphers (chacha20 / gcm, first in CIPHER) use no MAC at all.
        val mac = SshAlgorithms.MAC
        expectEq(listOf("hmac-sha1-etm@openssh.com", "hmac-sha1"), mac.takeLast(2))
        expect(mac.dropLast(2).all { it.startsWith("hmac-sha2-") }) { "SHA-2 MACs first: $mac" }
        expect(mac.none { it.contains("md5") || it.contains("-96") || it.contains("ripemd") }) { "no MD5 / truncated MACs: $mac" }
        expect(SshAlgorithms.CIPHER.take(3).all { it.contains("poly1305") || it.contains("gcm") }) { "AEAD first" }
    }
    T.check("ssh.selftest(JVM)") {
        val r = SshSelfTest.run()
        val report = SshSelfTest.report()
        println("    " + report.trim().replace("\n", "\n    "))
        expect(report.startsWith("SSH self-test: ")) { "report format" }
        for (must in listOf("mlkem768x25519-sha256", "curve25519-sha256", "chacha20-poly1305@openssh.com", "aes256-gcm@openssh.com", "ssh-ed25519", "rsa-sha2-512"))
            expect(r.any { it.name == must && it.ok }) { "$must not OK on this JVM" }
    }
    T.check("ssh.tmux-helper-text") {
        expectEq("command -v tmux >/dev/null 2>&1 && exec tmux new -A -s consolu || exec \"\$SHELL\" -l", SshCommands.TMUX_ATTACH)
    }
    val neverDial = TransportFactory { _, _ -> throw AssertionFailed("must not dial") }
    T.check("ssh.key-unusable-before-network") {
        val spec = ConnectSpec("h", 22, "u", neverDial, listOf(AuthMethod.PublicKey("-----BEGIN OPENSSH PRIVATE KEY-----\ngarbage\n-----END OPENSSH PRIVATE KEY-----\n".toByteArray(), label = "k1")), { HostKeyDecision.REJECT })
        val e = expectThrows<SshError.KeyUnusable> { SshSession.connect(spec) }
        expectEq("k1", e.label)
    }
    T.check("ssh.not-ssh-server→NotSsh") {
        OneShotServer { s ->
            s.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray()); s.getOutputStream().flush()
            Thread.sleep(300)
        }.use { srv ->
            val steps = ArrayList<String>()
            val spec = ConnectSpec("127.0.0.1", srv.port, "u", com.lulabs.consolu.core.net.TcpTransport.factory("127.0.0.1", srv.port),
                listOf(AuthMethod.Password("x".toByteArray())), { HostKeyDecision.REJECT }, Timeouts(3000, 3000),
                listener = RouteListener { st, r -> steps.add("$st:${r.javaClass.simpleName}") })
            val e = expectThrows<com.lulabs.consolu.core.net.ConnectError> { SshSession.connect(spec) }
            expect(e is SshError.NotSsh || e is SshError.Protocol || e is SshError.ServerClosed) { "got ${e.javaClass.simpleName}: ${e.message}" }
            println("    not-ssh → ${e.javaClass.simpleName} (${e.code}); steps=$steps")
        }
    }
    T.check("ssh.cancel-before-connect") {
        val c = com.lulabs.consolu.core.ssh.CancelSignal(); c.cancel()
        val spec = ConnectSpec("h", 22, "u", neverDial, emptyList(), { HostKeyDecision.REJECT })
        expectThrows<SshError.Cancelled> { SshSession.connect(spec, c) }
    }
}
