package com.lulabs.consolu.ui.port

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.lulabs.consolu.R
import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.keys.KeyImportError
import com.lulabs.consolu.core.keys.KeyImportResult
import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.ExecOutput
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.ui.settings.AppLocaleRule
import com.lulabs.consolu.ui.settings.AppText
import java.util.concurrent.Executors

/**
 * Lane ui's own adapters onto pure-Kotlin core APIs that already exist (core.keys.SshKeys, core.cf.AccessLogin).
 * Both are blocking → run on a small worker pool, results posted to the main thread. Installed by [Backend.init]
 * (found by name like the other lanes' bindings). Lanes can still replace either port with their own.
 */
object CoreBinding {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "consolu-ui-io").apply { isDaemon = true } }

    @JvmStatic
    fun bind(ctx: Context) {
        val app = ctx.applicationContext
        if (!Backend.keyOps.available) Backend.keyOps = CoreKeyOps(app)
        if (!Backend.accessLogin.available) Backend.accessLogin = CoreAccessLogin
        if (!Backend.routeTester.available) Backend.routeTester = CoreRouteTester(app)
    }

    private fun ui(r: () -> Unit) { main.post(r) }

    // ------------------------------------------------------------------------------------------------ keys
    private class CoreKeyOps(private val app: Context) : KeyOps {
        override val available = true
        private val stores: AppStores get() = AppStores.get(app)

        /**
         * 1.2.11 rev-vc58 SHOULD-1 (C44-C): 繁體 when the app's resources resolve to zh-TW right now (AppText: per-app
         * language on 33+, the in-app choice on 31–32, else the system's, by the system's own resource matching). Was
         * Locale.getDefault().language == "zh" (wrong on 31–32 after an in-app switch, and for zh-CN with an English UI).
         */
        private fun zhTw(): Boolean = AppLocaleRule.pairUsesZhTw(AppText.get(app, R.string.fx67_text_lang))

        override fun generate(name: String, type: KeyType, bits: Int?, cb: (KeyEntry?, String?) -> Unit) {
            pool.execute {
                try {
                    val m = SshKeys.generate(type, SshKeys.defaultComment(Build.MODEL), bits)
                    try {
                        val e = stores.keys.add(m, name, "generated", false)
                        ui { cb(e, null) }
                    } finally { m.wipe() }
                } catch (t: Throwable) {
                    ui { cb(null, t.message) }
                }
            }
        }

        override fun import(name: String, text: CharArray, passphrase: CharArray?, cb: (ImportResult) -> Unit) {
            val bytes = Vault.utf8(text)
            val pp = passphrase?.copyOf()
            pool.execute {
                val r: ImportResult = try {
                    when (val res = SshKeys.import(bytes, pp)) {
                        is KeyImportResult.Ok -> {
                            val m = res.material
                            try {
                                val existing = stores.keys.byFingerprint(m.fingerprint)
                                ImportResult.Ok(existing ?: stores.keys.add(m, name, "imported", res.hadPassphrase))
                            } finally { m.wipe() }
                        }
                        is KeyImportResult.NeedsPassphrase -> ImportResult.NeedPassphrase
                        is KeyImportResult.WrongPassphrase -> ImportResult.WrongPassphrase
                        is KeyImportResult.Unsupported -> when (res.error) {
                            KeyImportError.PUBLIC_KEY_ONLY -> ImportResult.PublicKeyOnly
                            KeyImportError.UNKNOWN_FORMAT, KeyImportError.EMPTY -> ImportResult.NotAKey
                            // rev-vc58 SHOULD-1: the error follows the CURRENT app language (resolved resource), as the UI does.
                            else -> ImportResult.Failed(if (zhTw()) res.error.zhTW else res.error.en)
                        }
                    }
                } catch (t: Throwable) {
                    ImportResult.Failed(null)
                } finally {
                    Vault.zero(bytes); Vault.zero(pp)
                }
                ui { cb(r) }
            }
        }

        /**
         * Runs [SshKeys.installCommand] (idempotent POSIX sh; only the PUBLIC key line is in it) over the session's own
         * connection with app-core's `SessionManager.exec` (callback on main). The script prints "consolu: key installed"
         * or "consolu: key already installed"; anything else is a failure with a short reason for the UI.
         */
        override fun installOnHost(sessionId: String, key: KeyEntry, cb: (InstallResult, String?) -> Unit) {
            val cmd = try { SshKeys.installCommand(key.publicKeyOpenSsh) } catch (_: Exception) {
                ui { cb(InstallResult.FAILED, AppText.get(app, R.string.cl_key_install_why_key)) }
                return
            }
            SessionManager.get(app).exec(sessionId, cmd, INSTALL_TIMEOUT_MS) { out, failure ->
                val (res, why) = installOutcome(out, failure)
                cb(res, why)
            }
        }

        private fun installOutcome(out: ExecOutput?, failure: ConnectFailure?): Pair<InstallResult, String?> {
            if (out == null) {
                val why = when (failure?.reason) {
                    FailureCause.CONNECTION_DROPPED, FailureCause.NETWORK_LOST -> R.string.cl_key_install_why_offline
                    FailureCause.TIMEOUT -> R.string.cl_key_install_why_timeout
                    else -> R.string.cl_key_install_why_exec
                }
                return InstallResult.FAILED to AppText.get(app, why)
            }
            val text = out.stdoutText()
            return when {
                text.contains(MARK_ALREADY) -> InstallResult.ALREADY to null
                text.contains(MARK_INSTALLED) -> InstallResult.INSTALLED to null
                out.timedOut -> InstallResult.FAILED to AppText.get(app, R.string.cl_key_install_why_timeout)
                else -> {
                    // The server's own words (e.g. "mkdir: … Permission denied"): first non-blank stderr line, kept short.
                    val said = out.stderrText().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
                        ?.filter { it >= ' ' }?.take(200)
                    InstallResult.FAILED to (said ?: out.exitCode?.let { AppText.get(app, R.string.cl_key_install_why_exit, it) }
                        ?: AppText.get(app, R.string.cl_key_install_why_exec))
                }
            }
        }

        override val canInstallOnHost: Boolean get() = true
    }

    // ----------------------------------------------------------------------------------- Cloudflare Access
    private object CoreAccessLogin : AccessLogin {
        override val available = true

        override fun begin(accessHostname: String, cb: (AccessLoginSession?, AccessBeginError?) -> Unit) {
            pool.execute {
                try {
                    val attempt = com.lulabs.consolu.core.cf.AccessLogin.begin(accessHostname)
                    val s = object : AccessLoginSession {
                        @Volatile private var cancelled = false
                        override val url: String = attempt.loginUrl
                        override fun awaitToken(cb: (CharArray?, FailureCause?) -> Unit) {
                            pool.execute {
                                try {
                                    val t = attempt.awaitToken(LOGIN_TIMEOUT_MS)
                                    val jwt = t.appToken.toCharArray()
                                    ui { if (cancelled) Vault.zero(jwt) else cb(jwt, null) }
                                } catch (e: AccessError.LoginCancelled) {
                                    ui { cb(null, FailureCause.ACCESS_SIGN_IN_CANCELLED) }
                                } catch (e: ConnectError) {
                                    ui { if (!cancelled) cb(null, ConnectFailure.causeForNetCode(com.lulabs.consolu.service.NetSshConnector.netCodeOf(e))) }
                                } catch (t: Throwable) {
                                    ui { if (!cancelled) cb(null, FailureCause.UNKNOWN) }
                                }
                            }
                        }
                        override fun cancel() { cancelled = true; attempt.cancel() }
                    }
                    ui { cb(s, null) }
                } catch (e: AccessError.NotAccessApp) {
                    ui { cb(null, AccessBeginError.Failed(FailureCause.ACCESS_BAD_ORIGIN)) }
                } catch (e: AccessError.LoginFailed) {
                    // MUST-02: LoginFailed from begin() = the host's sign-in page couldn't be verified (cf-access-metadata
                    // missing / invalid), unless it wraps a network error ("couldn't reach <host>").
                    val net = networkCause(e.cause)
                    ui { cb(null, if (net != null) AccessBeginError.Failed(net) else AccessBeginError.Unverified) }
                } catch (e: ConnectError) {
                    ui { cb(null, AccessBeginError.Failed(ConnectFailure.causeForNetCode(com.lulabs.consolu.service.NetSshConnector.netCodeOf(e)))) }
                } catch (t: Throwable) {
                    ui { cb(null, AccessBeginError.Failed(networkCause(t) ?: FailureCause.UNKNOWN)) }
                }
            }
        }
    }

    /** A plain network failure under a core.cf error → its cause; null when it isn't one. */
    private fun networkCause(t: Throwable?): FailureCause? = when (t) {
        is java.net.UnknownHostException -> FailureCause.DNS
        is java.net.SocketTimeoutException -> FailureCause.TIMEOUT
        is javax.net.ssl.SSLException -> null // a TLS failure on the sign-in page isn't "unreachable": show it unverified
        is java.io.IOException -> FailureCause.UNREACHABLE
        else -> null
    }

    private const val LOGIN_TIMEOUT_MS = 10 * 60_000L
    private const val INSTALL_TIMEOUT_MS = 30_000L
    private const val MARK_INSTALLED = "consolu: key installed"
    private const val MARK_ALREADY = "consolu: key already installed"
}
