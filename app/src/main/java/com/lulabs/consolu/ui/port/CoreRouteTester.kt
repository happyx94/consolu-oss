package com.lulabs.consolu.ui.port

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.model.HostKeyCheck
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.ssh.CancelSignal
import com.lulabs.consolu.core.ssh.RouteStepReport
import com.lulabs.consolu.core.ssh.RouteTestResult
import com.lulabs.consolu.core.ssh.StepStatus
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.RouteTestRunner
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import com.lulabs.consolu.core.net.RouteStep as NetStep

/**
 * Lane ui-wire: the real [RouteTester] — lane net's RouteTest (via [RouteTestRunner], same transport as a connect) for
 * the host as edited. Live rows from net's RouteListener (connecting thread → posted to main), then one authoritative
 * pass from the [RouteTestResult]: every row's final state, the host key compared against known hosts
 * (match / new / CHANGED), AUTH = SKIPPED "not attempted". Nothing is delivered after [Cancellable.cancel].
 * No SSH password or key is read; a typed service token is copied for the worker and wiped once the transport is built.
 */
internal class CoreRouteTester(private val app: Context) : RouteTester {
    override val available = true
    private val main = Handler(Looper.getMainLooper())

    override fun test(host: Host, serviceTokenId: CharArray?, serviceTokenKey: CharArray?,
                      onStep: (RouteStep) -> Unit, onDone: (RouteSummary) -> Unit): Cancellable {
        val signal = CancelSignal()
        val dead = AtomicBoolean(false)
        fun post(r: () -> Unit) { main.post { if (!dead.get()) r() } }
        val tid = serviceTokenId?.copyOf()
        val tkey = serviceTokenKey?.copyOf()
        val stores = Backend.stores(app)
        val t = Thread(Runnable {
            try {
                val prepared = try {
                    RouteTestRunner.prepare(stores, host, tid, tkey)
                } catch (_: RouteTestRunner.TokenUnreadable) {
                    post { onDone(RouteSummary(false, 0, tokenUnreadable = true)) }
                    return@Runnable
                } catch (_: RouteTestRunner.SecretRequired) {
                    // conn-fix U2 (applied by C03): not a DNS failure — the test needs the new Client ID's secret.
                    post { onDone(RouteSummary(false, 0, secretNeeded = true)) }
                    return@Runnable
                } catch (_: RouteTestRunner.JumpRoute) {
                    // 0.4 (ui04-hosts R4): nothing was sent; HostEditActivity tests the first hop instead (D7).
                    post { onDone(RouteSummary(false, 0, jumpRoute = true)) }
                    return@Runnable
                } finally {
                    tid?.fill('\u0000'); tkey?.fill('\u0000')
                }
                val signedOut = prepared.accessCred == RouteTestRunner.AccessCred.NONE
                val live = RouteListener { step, r ->
                    if (dead.get()) return@RouteListener
                    val row = liveRow(step, r, signedOut) ?: return@RouteListener
                    post { onStep(row) }
                }
                val res = RouteTestRunner.run(prepared, live, signal)
                if (dead.get() || signal.isCancelled) return@Runnable
                val finals = finalRows(host, res, signedOut, stores)
                post {
                    for (row in finals) onStep(row)
                    onDone(RouteSummary(res.ok, res.totalMs, res.transportMs, res.sshBanner, res.accessHttpStatus))
                }
            } catch (e: Throwable) {
                if (dead.get()) return@Runnable
                post {
                    onStep(RouteStep(StepKind.DNS, StepState.FAIL, failure = com.lulabs.consolu.service.FailureCause.UNKNOWN,
                        failureMessage = e.javaClass.simpleName))
                    onDone(RouteSummary(false, 0))
                }
            }
        }, "consolu-route-test")
        t.isDaemon = true
        t.start()
        return Cancellable { dead.set(true); signal.cancel() }
    }

    // ----------------------------------------------------------------------------------------------- mapping
    private fun kind(s: NetStep): StepKind = when (s) {
        NetStep.DNS -> StepKind.DNS
        NetStep.TCP -> StepKind.TCP
        NetStep.TLS -> StepKind.TLS
        NetStep.ACCESS -> StepKind.ACCESS
        NetStep.SSH_BANNER -> StepKind.BANNER
        NetStep.HOST_KEY -> StepKind.HOSTKEY
        NetStep.AUTH -> StepKind.AUTH
    }

    /** Live progress. HOST_KEY's OK waits for the result (it needs the key blob to compare); AUTH is set by the final pass. */
    private fun liveRow(step: NetStep, r: StepResult, signedOut: Boolean): RouteStep? = when (r) {
        is StepResult.Started -> if (step == NetStep.AUTH) null else RouteStep(kind(step), StepState.RUNNING)
        is StepResult.Ok -> if (step == NetStep.HOST_KEY || step == NetStep.AUTH) null
            else RouteStep(kind(step), StepState.OK, ms = r.elapsedMs, detail = r.detail.takeIf { it.isNotBlank() },
                httpStatus = if (step == NetStep.ACCESS) 101 else null)
        is StepResult.Failed -> failRow(kind(step), r.error, r.elapsedMs, signedOut)
        is StepResult.Skipped -> if (step == NetStep.AUTH) null else RouteStep(kind(step), StepState.SKIPPED)
    }

    private fun failRow(k: StepKind, e: ConnectError, ms: Long?, signedOut: Boolean): RouteStep {
        // Not signed in yet (browser sign-in host, no saved token): Access answering with its login page means the route
        // works up to Access — amber, "sign in when you connect", not a red failure.
        val warn = signedOut && (e.code == "access_login_required" || e.code == "access_expired")
        val status = when (e) {
            is AccessError.TunnelDown -> e.httpStatus
            is AccessError.OriginDown -> e.httpStatus
            is AccessError.Unexpected -> e.httpStatus
            is AccessError.RouteMissing -> e.httpStatus
            else -> null
        }
        // 1.2.6 fix59: net's "tls" split by reason, as on the connect card (NetSshConnector.netCodeOf).
        val code = com.lulabs.consolu.service.NetSshConnector.netCodeOf(e)
        return RouteStep(k, if (warn) StepState.WARN else StepState.FAIL, ms = ms,
            failure = ConnectFailure.causeForNetCode(code), failureMessage = e.message, code = code, httpStatus = status)
    }

    /** One row per step from net's authoritative report (overrides the live rows, incl. ones that never finished). */
    private fun finalRows(host: Host, res: RouteTestResult, signedOut: Boolean, stores: com.lulabs.consolu.data.AppStores): List<RouteStep> {
        val out = ArrayList<RouteStep>(7)
        val byStep = EnumMap<NetStep, RouteStepReport>(NetStep::class.java)
        for (r in res.steps) byStep[r.step] = r
        for (s in NetStep.values()) {
            val r = byStep[s]
            val k = kind(s)
            out += when {
                s == NetStep.AUTH -> RouteStep(k, StepState.SKIPPED)
                r == null -> RouteStep(k, StepState.NOT_REACHED)
                s == NetStep.HOST_KEY && r.status == StepStatus.OK && res.hostKey != null -> hostKeyRow(host, res, r, stores)
                r.status == StepStatus.OK -> RouteStep(k, StepState.OK, ms = r.elapsedMs, detail = r.detail?.takeIf { it.isNotBlank() },
                    httpStatus = if (s == NetStep.ACCESS) (res.accessHttpStatus ?: 101) else null)
                r.status == StepStatus.FAILED -> {
                    val e = r.error ?: res.error
                    if (e != null) failRow(k, e, r.elapsedMs, signedOut)
                    else RouteStep(k, StepState.FAIL, ms = r.elapsedMs, failure = com.lulabs.consolu.service.FailureCause.UNKNOWN)
                }
                r.status == StepStatus.SKIPPED -> RouteStep(k, StepState.SKIPPED)
                else -> RouteStep(k, StepState.NOT_REACHED)
            }
        }
        // Host key received but HOST_KEY wasn't OK in the report (shouldn't happen): still show the comparison.
        if (res.hostKey != null && out[NetStep.HOST_KEY.ordinal].state != StepState.OK && out[NetStep.HOST_KEY.ordinal].state != StepState.FAIL) {
            byStep[NetStep.HOST_KEY]?.let { out[NetStep.HOST_KEY.ordinal] = hostKeyRow(host, res, it, stores) }
        }
        return out
    }

    private fun hostKeyRow(host: Host, res: RouteTestResult, r: RouteStepReport, stores: com.lulabs.consolu.data.AppStores): RouteStep {
        val hk = res.hostKey!!
        return when (val c = stores.knownHosts.check(KnownHost.idFor(host), hk.keyType, hk.publicKeyBlob)) {
            is HostKeyCheck.Match -> RouteStep(StepKind.HOSTKEY, StepState.OK, ms = r.elapsedMs, hostKeyType = hk.keyType,
                hostKeyFingerprint = hk.fingerprint, hostKeyBlob = hk.publicKeyBlob, hostKeyKnown = true)
            is HostKeyCheck.Changed -> RouteStep(StepKind.HOSTKEY, StepState.FAIL, ms = r.elapsedMs, hostKeyType = hk.keyType,
                hostKeyFingerprint = hk.fingerprint, hostKeyBlob = hk.publicKeyBlob, hostKeyChanged = true,
                failure = com.lulabs.consolu.service.FailureCause.HOST_KEY_CHANGED, code = "host_key_mismatch",
                trustedFingerprint = c.known.fingerprint)
            else -> RouteStep(StepKind.HOSTKEY, StepState.OK, ms = r.elapsedMs, hostKeyType = hk.keyType,
                hostKeyFingerprint = hk.fingerprint, hostKeyBlob = hk.publicKeyBlob)
        }
    }
}
