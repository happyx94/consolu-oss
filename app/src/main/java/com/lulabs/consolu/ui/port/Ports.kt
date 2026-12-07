package com.lulabs.consolu.ui.port

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.term.TerminalTransport

/*
 * Lane ui: thin interfaces for the pieces other lanes haven't published yet. Each has an
 * "Unavailable" default so the UI runs and shows a clear state; the owning lane (or ui's CoreBinding once their API is
 * written) installs the real one in [Backend]. All callbacks must arrive on the MAIN thread.
 */

// ------------------------------------------------------------------------------------------- Test route (lane net)
enum class StepKind { DNS, TCP, TLS, ACCESS, BANNER, HOSTKEY, AUTH }
/** PENDING = not started yet (checklist drawn up front); NOT_REACHED = the test stopped before this step. */
enum class StepState { PENDING, RUNNING, OK, WARN, FAIL, SKIPPED, NOT_REACHED }

/**
 * One row of the Test-route checklist. [detail] = short right-aligned fact ("38 ms" is [ms]; detail e.g.
 * "OpenSSH_9.6", "user@…", "192.0.2.9"). For HOSTKEY: [hostKeyType] ("ssh-ed25519"), [hostKeyFingerprint]
 * ("SHA256:…"), [hostKeyBlob] (to trust it), [hostKeyKnown] = matches the trusted key, [hostKeyChanged] = differs.
 */
class RouteStep(
    val kind: StepKind,
    val state: StepState,
    val ms: Long? = null,
    val detail: String? = null,
    val failure: FailureCause? = null,
    val failureMessage: String? = null,
    val hostKeyType: String? = null,
    val hostKeyFingerprint: String? = null,
    val hostKeyBlob: ByteArray? = null,
    val hostKeyKnown: Boolean = false,
    val hostKeyChanged: Boolean = false,
    /** net's / core.cf's error code for a FAIL / WARN row ("dns", "refused", "tls", "access_token_rejected", …). */
    val code: String? = null,
    /** Cloudflare's HTTP status for an ACCESS row (101 OK, 302 sign-in, 403, 502, 530 …) when known. */
    val httpStatus: Int? = null,
    /** HOSTKEY with [hostKeyChanged]: the fingerprint that was trusted before. */
    val trustedFingerprint: String? = null,
)

/** End of a route test: [transportMs] = start → SSH byte stream open; [banner] = the server's SSH version line. */
class RouteSummary(
    val ok: Boolean,
    val totalMs: Long,
    val transportMs: Long? = null,
    val banner: String? = null,
    val accessHttpStatus: Int? = null,
    /** Stopped before the network: the saved service token couldn't be read from the Vault. */
    val tokenUnreadable: Boolean = false,
    /** conn-fix U2 (NIT-D1): stopped before the network: a NEW Client ID was typed with its secret left empty. */
    val secretNeeded: Boolean = false,
    /**
     * 0.4 (ui04-hosts, net04 RouteTestRunner.JumpRoute): stopped before the network — the host uses a Jump route, which a
     * route test can't go through. The edit screen tests the first hop's own route instead (lane decision D7).
     */
    val jumpRoute: Boolean = false,
)

interface RouteTester {
    val available: Boolean
    /**
     * Runs DNS → TCP → TLS → Access → SSH banner → host key for [host] as edited (not necessarily saved), then stops:
     * AUTH is always reported SKIPPED ("not attempted"); no SSH password or key is read or sent. A service token typed
     * but not saved yet may be passed in [serviceTokenId] + [serviceTokenKey] (read during the call; the caller wipes).
     * [onStep] (main thread) for every state change of a row (same kind may repeat: RUNNING then OK). [onDone] once,
     * never after [Cancellable.cancel].
     */
    fun test(host: Host, serviceTokenId: CharArray?, serviceTokenKey: CharArray?,
             onStep: (RouteStep) -> Unit, onDone: (RouteSummary) -> Unit): Cancellable

    object Unavailable : RouteTester {
        override val available = false
        override fun test(host: Host, serviceTokenId: CharArray?, serviceTokenKey: CharArray?,
                          onStep: (RouteStep) -> Unit, onDone: (RouteSummary) -> Unit): Cancellable {
            onStep(RouteStep(StepKind.DNS, StepState.FAIL, failure = FailureCause.ENGINE_MISSING))
            onDone(RouteSummary(false, 0))
            return Cancellable { }
        }
    }
}

// ---------------------------------------------------------------------------------- Cloudflare Access sign-in (net)
/**
 * A started browser sign-in (net's core.cf `LoginAttempt`, token transfer like `cloudflared access login`).
 * [url] = the Access login page, opened in a Custom Tab. When no browser can open it, the ui falls back to an in-app
 * WebView on https://<hostname>/ and reads the CF_Authorization cookie itself (net's AccessCookie contract).
 */
interface AccessLoginSession {
    val url: String
    /** Called once on the main thread with the app token JWT (zero it after use), or null with a cause. */
    fun awaitToken(cb: (jwt: CharArray?, error: FailureCause?) -> Unit)
    fun cancel()
}

/**
 * Why [AccessLogin.begin] couldn't start a sign-in. Security review MUST-02: none of these may fall back to the in-app
 * WebView — that fallback is only for "no browser can open the page" (ActivityNotFound / `!AccessLogin.available`).
 */
sealed class AccessBeginError {
    /**
     * The host didn't prove it belongs to a Cloudflare Access team (net's `AccessError.LoginFailed` from the
     * `cf-access-metadata` check: missing, unsigned, wrong host / team, stale). Shown as an error; never retried silently.
     */
    object Unverified : AccessBeginError()

    /** Couldn't start for a connection reason (DNS, unreachable, timeout, not an Access app…): [cause]'s error card. */
    class Failed(val cause: FailureCause) : AccessBeginError()
}

interface AccessLogin {
    val available: Boolean
    /** [cb] on the main thread: a started session, or null with why it couldn't start. */
    fun begin(accessHostname: String, cb: (session: AccessLoginSession?, error: AccessBeginError?) -> Unit)

    object Unavailable : AccessLogin {
        override val available = false
        override fun begin(accessHostname: String, cb: (AccessLoginSession?, AccessBeginError?) -> Unit) {
            cb(null, AccessBeginError.Failed(FailureCause.ENGINE_MISSING))
        }
    }
}

// --------------------------------------------------------------------------------- key operations (app-core keys)
sealed class ImportResult {
    class Ok(val key: KeyEntry) : ImportResult()
    object NeedPassphrase : ImportResult()
    object WrongPassphrase : ImportResult()
    object NotAKey : ImportResult()
    object PublicKeyOnly : ImportResult()
    class Failed(val message: String?) : ImportResult()
}

enum class InstallResult { INSTALLED, ALREADY, FAILED }

interface KeyOps {
    val available: Boolean
    fun generate(name: String, type: KeyType, bits: Int?, cb: (KeyEntry?, String?) -> Unit)
    /** [text] = pasted or file key (zeroed by the caller after cb). */
    fun import(name: String, text: CharArray, passphrase: CharArray?, cb: (ImportResult) -> Unit)
    /** Appends [key]'s public key to ~/.ssh/authorized_keys over the live session [sessionId]. */
    fun installOnHost(sessionId: String, key: KeyEntry, cb: (InstallResult, String?) -> Unit)
    /** False → the UI copies SshKeys.installCommand for the user to paste into the terminal instead. */
    val canInstallOnHost: Boolean get() = available

    object Unavailable : KeyOps {
        override val available = false
        override fun generate(name: String, type: KeyType, bits: Int?, cb: (KeyEntry?, String?) -> Unit) = cb(null, null)
        override fun import(name: String, text: CharArray, passphrase: CharArray?, cb: (ImportResult) -> Unit) = cb(ImportResult.Failed(null))
        override fun installOnHost(sessionId: String, key: KeyEntry, cb: (InstallResult, String?) -> Unit) = cb(InstallResult.FAILED, null)
    }
}

// ------------------------------------------------------------------------------------------- Terminal (lane term)
/**
 * Per-session terminal screen port. Lane term installs the real one (`com.lulabs.consolu.term.UiBinding`, Java, mirrors
 * these JVM signatures in test/jvm/term/stub-ui). The workspace hosts term's `TerminalScreen` view directly (one view,
 * many sessions, ui's own chips) and shares term's `TermSessions` store, so this port stays as term's alternative entry
 * point; keep the signatures stable (term compiles against them).
 */
interface TerminalScreen {
    val view: android.view.View
    fun attach(transport: TerminalTransport)
    fun detach()
    fun requestFocus()
    fun setFontSizeSp(sp: Float)
    fun destroy()
}

interface TerminalScreens {
    val available: Boolean
    fun create(act: android.app.Activity, sessionId: String): TerminalScreen

    object Unavailable : TerminalScreens {
        override val available = false
        override fun create(act: android.app.Activity, sessionId: String): TerminalScreen = object : TerminalScreen {
            override val view: android.view.View = android.view.View(act)
            override fun attach(transport: TerminalTransport) {}
            override fun detach() {}
            override fun requestFocus() {}
            override fun setFontSizeSp(sp: Float) {}
            override fun destroy() {}
        }
    }
}
