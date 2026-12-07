package com.lulabs.consolu.core.ssh

import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory

/** Outcome of one checklist step in a [RouteTest]. */
enum class StepStatus { OK, FAILED, SKIPPED, NOT_REACHED }

data class RouteStepReport(
    val step: RouteStep,
    val status: StepStatus,
    /** OK: "104.21.x.y", "TLSv1.3", "HTTP 101", "SSH-2.0-OpenSSH_10.3", "SHA256:…"; SKIPPED (AUTH): "not attempted". */
    val detail: String?,
    val elapsedMs: Long?,
    val error: ConnectError?,
)

/**
 * "Test route" for the host editor: DNS → TCP → (TLS → Access) → SSH banner → key exchange + host key, then hang up.
 * No authentication is attempted and no credential of the SSH user is needed (an Access credential is, for CF routes).
 */
class RouteTestResult(
    /** True when the host key was received (every step up to HOST_KEY is OK or SKIPPED). */
    val ok: Boolean,
    /** All 7 RouteSteps in checklist order. AUTH is always SKIPPED ("not attempted"). */
    val steps: List<RouteStepReport>,
    /** Start → SSH byte stream open (DNS + TCP, plus TLS + WebSocket upgrade on Access routes). Null if it never opened. */
    val transportMs: Long?,
    /** 101 when the Access WebSocket upgrade succeeded; the edge's status for TunnelDown/OriginDown/Unexpected; else null (Direct, or not known). */
    val accessHttpStatus: Int?,
    val sshBanner: String?,
    /** Compare with the KnownHost on file yourself (fingerprint / publicKeyBlob); the route test never accepts or stores keys. */
    val hostKey: HostKeyInfo?,
    val negotiated: Negotiated?,
    val totalMs: Long,
    /** The first failure (same types as SshSession.connect: NetError / AccessError / SshError), or null when ok. */
    val error: ConnectError?,
) {
    override fun toString(): String =
        "RouteTestResult(ok=$ok, transportMs=$transportMs, access=$accessHttpStatus, banner=$sshBanner, hostKey=${hostKey?.fingerprint}, error=${error?.code})"
}

object RouteTest {
    /** Blocking (≤ about connectMs + 2 × handshakeMs); call off the main thread. Never throws ConnectError — it lands in the result. */
    @JvmStatic
    @JvmOverloads
    fun run(
        host: String,
        port: Int,
        transport: TransportFactory,
        timeouts: Timeouts = Timeouts(),
        listener: RouteListener? = null,
        cancel: CancelSignal? = null,
        preferredHostKeyTypes: List<String> = emptyList(),
    ): RouteTestResult {
        val t0 = System.nanoTime()
        val results = java.util.EnumMap<RouteStep, StepResult>(RouteStep::class.java)
        var transportMs: Long? = null
        val collector = RouteListener { step, r ->
            synchronized(results) {
                if (r !is StepResult.Started) results[step] = r
                if (step == RouteStep.SSH_BANNER && r is StepResult.Started && transportMs == null) transportMs = (System.nanoTime() - t0) / 1_000_000
            }
            listener?.onStep(step, r)
        }
        val spec = ConnectSpec(
            host = host, port = port, user = "route-test", transport = transport, auth = emptyList(),
            hostKeyVerifier = { HostKeyDecision.REJECT }, timeouts = timeouts, keepaliveIntervalSec = 0,
            listener = collector, preferredHostKeyTypes = preferredHostKeyTypes,
        )
        var caught: ConnectError? = null
        var probeOut: ProbeResult? = null
        try {
            probeOut = SshSession.probe(spec, cancel)
        } catch (e: ConnectError) {
            caught = e
        }
        val error: ConnectError? = caught
        val probe: ProbeResult? = probeOut
        listener?.onStep(RouteStep.AUTH, StepResult.Skipped)
        val snap = synchronized(results) { HashMap(results) }
        var failedSeen = false
        val reports = RouteStep.values().map { step ->
            val r = snap[step]
            when {
                step == RouteStep.AUTH -> RouteStepReport(step, StepStatus.SKIPPED, "not attempted", null, null)
                r is StepResult.Ok -> RouteStepReport(step, StepStatus.OK, r.detail, r.elapsedMs, null)
                r is StepResult.Failed -> { failedSeen = true; RouteStepReport(step, StepStatus.FAILED, r.error.message, r.elapsedMs, r.error) }
                r === StepResult.Skipped -> RouteStepReport(step, StepStatus.SKIPPED, null, null, null)
                !failedSeen && error != null && (error.step == step || (error.step == null && step == RouteStep.SSH_BANNER)) -> {
                    failedSeen = true; RouteStepReport(step, StepStatus.FAILED, error.message, null, error)
                }
                else -> RouteStepReport(step, StepStatus.NOT_REACHED, null, null, null)
            }
        }
        val hostKey = probe?.hostKey
        val ok = error == null && hostKey != null
        val accessStatus = when {
            snap[RouteStep.ACCESS] is StepResult.Ok -> 101
            error is AccessError.TunnelDown -> error.httpStatus
            error is AccessError.OriginDown -> error.httpStatus
            error is AccessError.Unexpected -> error.httpStatus
            error is AccessError.RouteMissing -> error.httpStatus
            else -> null
        }
        return RouteTestResult(
            ok = ok,
            steps = reports,
            transportMs = transportMs,
            accessHttpStatus = accessStatus,
            sshBanner = probe?.serverVersion ?: (snap[RouteStep.SSH_BANNER] as? StepResult.Ok)?.detail,
            hostKey = hostKey,
            negotiated = probe?.negotiated,
            totalMs = (System.nanoTime() - t0) / 1_000_000,
            error = error ?: if (hostKey == null) SshError.Protocol(RouteStep.HOST_KEY, "no host key received") else null,
        )
    }

    /** Same route as [spec] (host, port, transport, timeouts, listener, preferredHostKeyTypes); its auth and verifier are ignored. */
    @JvmStatic
    @JvmOverloads
    fun run(spec: ConnectSpec, cancel: CancelSignal? = null): RouteTestResult =
        run(spec.host, spec.port, spec.transport, spec.timeouts, spec.listener, cancel, spec.preferredHostKeyTypes)
}

internal class ProbeResult {
    @Volatile var hostKey: HostKeyInfo? = null
    @Volatile var serverVersion: String? = null
    @Volatile var negotiated: Negotiated? = null
}
