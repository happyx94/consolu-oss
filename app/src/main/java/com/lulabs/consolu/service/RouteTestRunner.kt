package com.lulabs.consolu.service

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.CancelSignal
import com.lulabs.consolu.core.ssh.RouteTest
import com.lulabs.consolu.core.ssh.RouteTestResult
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.Vault

/**
 * Service side of Add/Edit host → "Test route" (lane ui-wire, 0.1). Runs lane net's [RouteTest] for a host as it is
 * being edited (not necessarily saved), over the same transport [NetSshConnector.connect] would use — the SAME code:
 * [sshHostOf] + [transportFor] (Route.Direct → TCP on the ASCII (punycode) hostname and the host's port;
 * Route.CloudflareAccess → the Access WebSocket on the Access hostname with an [AccessCredential]), and the saved-token
 * parsing / credential mapping [parseServiceToken] + [toCredential] (lane rc2, ui-wire REQUEST 1).
 * The SSH user's credentials are never needed or read (the probe stops at the host key; AUTH is "not attempted").
 *
 * Access credential, in order: a service token typed in the editor and not saved yet → the host's saved service token
 * (Vault JSON {"client_id","client_secret"}, the format SessionRegistry reads) → for browser sign-in, the saved,
 * unexpired app token for that hostname → none (Access then answers with its login redirect, shown as "sign in").
 * Unlike a real connect, the test never deletes an expired identity and never opens a sign-in.
 */
object RouteTestRunner {
    /** Which Access credential a test sends (for wording; never carries the secret). Null for Direct routes. */
    enum class AccessCred { NONE, TYPED_TOKEN, SAVED_TOKEN, SIGNED_IN }

    /** A host ready to probe. Holds the transport (with its credential) only until [run] returns. */
    class Prepared internal constructor(
        val host: Host,
        val accessCred: AccessCred?,
        internal val sshHost: String,
        internal val transport: TransportFactory,
    )

    /** NIT-D1: a new Client ID was typed with the Client Secret left empty; nothing was sent. The editor asks for it. */
    class SecretRequired : Exception("Client Secret is required for a new Client ID")

    /** The saved service token couldn't be read from the Vault (deleted, or the Vault is unreadable after a reset). */
    class TokenUnreadable(cause: Throwable?) : Exception("saved service token unreadable", cause)

    /**
     * 0.4 (net04, P-5): [host] reaches its server through jump hosts. A route test checks one server's own route without
     * signing in, so it can't go through hops (that needs each hop's sign-in): test the first hop ([firstHopId], null when
     * none is set) instead. Nothing was sent. UI text: R.string.cn_rt_jump.
     */
    class JumpRoute(val firstHopId: String?) : Exception("route test of a jump-host route")

    /**
     * Blocking (Vault read): call off the main thread. [typedTokenId] / [typedTokenSecret] are only read, never kept,
     * and the caller wipes them; both must be non-empty to be used.
     */
    @Throws(TokenUnreadable::class, SecretRequired::class, JumpRoute::class)
    fun prepare(stores: AppStores, host: Host, typedTokenId: CharArray?, typedTokenSecret: CharArray?, nowMs: Long = System.currentTimeMillis()): Prepared {
        (host.route as? Route.Jump)?.let { throw JumpRoute(it.via.firstOrNull()) }
        val sshHost = sshHostOf(host)
        var kind: AccessCred? = null // stays null for Direct routes
        val transport = transportFor(host.route, sshHost, host.port) { route ->
            val (cred, k) = accessCredential(stores, route, typedTokenId, typedTokenSecret, nowMs)
            kind = k
            cred
        }
        return Prepared(host, kind, sshHost, transport)
    }

    /** Blocking (≤ about connect + 2 × handshake timeouts); never throws ConnectError (net puts it in the result). */
    fun run(p: Prepared, listener: RouteListener, cancel: CancelSignal, connectTimeoutMs: Int = 15_000): RouteTestResult =
        RouteTest.run(p.sshHost, p.host.port, p.transport, Timeouts(connectMs = connectTimeoutMs), listener, cancel)

    private fun accessCredential(stores: AppStores, route: Route.CloudflareAccess, typedId: CharArray?, typedSecret: CharArray?,
                                 nowMs: Long): Pair<AccessCredential, AccessCred> {
        val cf = stores.cfIdentities
        return when (val a = route.auth) {
            is AccessAuth.ServiceToken -> {
                if (typedId != null && typedId.isNotEmpty() && typedSecret != null && typedSecret.isNotEmpty()) {
                    // Trimmed like String.trim(), without making a String of the typed secret first.
                    AccessSecret.ServiceToken(trimmedCopy(typedId), trimmedCopy(typedSecret)).toCredentialThenWipe() to AccessCred.TYPED_TOKEN
                } else {
                    val ident = cf.get(a.tokenRef) ?: return AccessCredential.None to AccessCred.NONE
                    val saved = try {
                        cf.useSecret(ident) { bytes -> parseServiceToken(bytes) } // as SessionRegistry reads it
                    } catch (e: Exception) {
                        throw TokenUnreadable(e)
                    }
                    // BUG-07 (lane polish): one half typed = "keep the other" — test exactly what Save will store.
                    val tid = typedId?.let { trimmedCopy(it) }?.takeIf { it.isNotEmpty() }
                    val tsec = typedSecret?.let { trimmedCopy(it) }?.takeIf { it.isNotEmpty() }
                    if (tid == null && tsec == null) return saved.toCredentialThenWipe() to AccessCred.SAVED_TOKEN
                    // NIT-D1 (conn-fix 0.2): the saved secret is kept only for the SAME Client ID — exactly Save's rule
                    // (CfIdentityStore.saveServiceToken throws SecretRequired). A new ID without its secret isn't tested.
                    if (tid != null && tsec == null && !sameChars(tid, saved.clientId)) {
                        Vault.zero(tid); saved.wipe()
                        throw SecretRequired()
                    }
                    val mixed = AccessSecret.ServiceToken(tid ?: saved.clientId.copyOf(), tsec ?: saved.clientSecret.copyOf())
                    saved.wipe()
                    mixed.toCredentialThenWipe() to AccessCred.TYPED_TOKEN
                }
            }
            is AccessAuth.BrowserSignIn -> {
                val ident = cf.browserFor(route.accessHostname)?.takeIf { !it.isExpired(nowMs) }
                    ?: return AccessCredential.None to AccessCred.NONE
                try {
                    cf.useSecret(ident) { b -> AccessSecret.AppToken(String(b, Charsets.UTF_8).toCharArray()) }
                        .toCredentialThenWipe() to AccessCred.SIGNED_IN
                } catch (_: Exception) {
                    AccessCredential.None to AccessCred.NONE // unreadable sign-in: test as not signed in (connect will re-ask)
                }
            }
        }
    }

    private fun sameChars(a: CharArray, b: CharArray): Boolean {
        val x = Vault.utf8(a); val y = Vault.utf8(b)
        try { return java.security.MessageDigest.isEqual(x, y) } finally { Vault.zero(x); Vault.zero(y) }
    }

    /** [toCredential] (shared with NetSshConnector), then zero this secret's CharArrays. */
    private fun AccessSecret.toCredentialThenWipe(): AccessCredential = try { toCredential() } finally { wipe() }

    /** Copy of [c] without leading / trailing whitespace (same rule as Kotlin's String.trim(): Char.isWhitespace). */
    private fun trimmedCopy(c: CharArray): CharArray {
        var start = 0
        var end = c.size
        while (start < end && c[start].isWhitespace()) start++
        while (end > start && c[end - 1].isWhitespace()) end--
        return c.copyOfRange(start, end)
    }
}
