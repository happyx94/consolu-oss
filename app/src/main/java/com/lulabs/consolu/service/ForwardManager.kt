package com.lulabs.consolu.service

import com.lulabs.consolu.core.fwd.ChannelOpener
import com.lulabs.consolu.core.fwd.ConnectionBudget
import com.lulabs.consolu.core.fwd.ForwardAddress
import com.lulabs.consolu.core.fwd.ForwardErrors
import com.lulabs.consolu.core.fwd.ForwardLimits
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.ForwardStatus
import com.lulabs.consolu.core.fwd.Forwarder
import com.lulabs.consolu.core.fwd.OpenFailed
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.Notifier
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Lu Labs (Consolu 0.4 "Power", lane net04): [ForwardControl] over [SessionRegistry] (pure Kotlin, no android.*; the JVM
 * tests drive it with a fake connector). Listens to the registry:
 *  - a session becomes CONNECTED (first connect or after an automatic reconnect): its host's autoStart specs that aren't on
 *    start (unless switched off by hand in this session);
 *  - while a session RECONNECTS its listeners stay bound (D9: the port is never lost to another app); new connections in that
 *    window are closed at once (SOCKS: reply 0x01) and the next ones ride the new connection — open connections ended with
 *    the old one;
 *  - a session ends (closed, FAILED, DISCONNECTED, removed): every forward stops, its lease is released.
 * Channels are opened with [SessionRegistry.openRawNow] (direct-tcpip on the session's current connection; with jump hosts,
 * on the final hop's session). While a forward is on the session holds a [SessionLease] ("forwards").
 */
class ForwardManager(
    private val registry: SessionRegistry,
    /** The saved host (fresh specs); null = use the session's copy. */
    private val hostById: (String) -> Host?,
    private val worker: Executor,
    private val notifier: Notifier,
    /** One line per start / stop / failure: ports, kinds, states and codes only — never a destination name. */
    private val log: (String) -> Unit = {},
    private val bindAddress: InetAddress = ForwardAddress.LOOPBACK_V4,
    private val limits: ForwardLimits = ForwardLimits(),
    openerFor: ((String) -> ChannelOpener)? = null,
    /** One app-wide ceiling shared by every forward this manager starts (review sec-0.4 F-3: 128 live connections). */
    val budget: ConnectionBudget = ConnectionBudget(),
    /** TESTS ONLY: allow bindPort 0 (ephemeral). Production never sets it (review sec-0.4 F-2). */
    private val allowEphemeralPort: Boolean = false,
) : ForwardControl, SessionListener {

    private val openerFor: (String) -> ChannelOpener = openerFor ?: { sid -> registryOpener(sid) }

    private class Entry(var spec: ForwardSpec) {
        var fw: Forwarder? = null
        /** Switched off by hand in this session: autoStart doesn't bring it back on a reconnect. */
        var userStopped = false
        var last: ForwardStatus = ForwardStatus.stopped(spec)
        fun status(): ForwardStatus = fw?.status() ?: last
    }

    private class Sess(val id: String) {
        val entries = LinkedHashMap<String, Entry>()
        var lease: SessionLease? = null
        var state: SessionState? = null
    }

    private val lock = Any()
    private val sessions = HashMap<String, Sess>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    private val applyLock = Any()
    private var applying = false
    private var again = false

    // ------------------------------------------------------------------------------------------------ ForwardControl

    override fun list(sessionId: String): List<ForwardStatus> {
        val info = registry.session(sessionId)
        val host = info?.host?.let { hostById(it.id) ?: it }
        synchronized(lock) {
            val s = sessions[sessionId]
            if (info == null && s == null) return emptyList()
            val out = ArrayList<ForwardStatus>()
            val ids = HashSet<String>()
            for (spec in host?.forwards.orEmpty()) {
                if (!ids.add(spec.id)) continue
                out.add(s?.entries?.get(spec.id)?.status() ?: ForwardStatus.stopped(spec))
            }
            s?.entries?.values?.forEach { e -> if (e.spec.id !in ids && e.fw != null) out.add(e.status()) }
            return out
        }
    }

    override fun start(sessionId: String, spec: ForwardSpec, done: (ForwardStatus) -> Unit) {
        val info = registry.session(sessionId)
        if (info == null || info.state != SessionState.CONNECTED) {
            post { done(ForwardStatus.failed(spec, ForwardErrors.SESSION_ENDED, "not connected")) }
            return
        }
        if (spec.validate().isNotEmpty()) {
            post { done(ForwardStatus.failed(spec, ForwardErrors.BAD_SPEC, "invalid forward")) }
            return
        }
        val s = synchronized(lock) { sessions.getOrPut(sessionId) { Sess(sessionId).also { it.state = SessionState.CONNECTED } } }
        val running = synchronized(lock) {
            val e = s.entries[spec.id]
            val fw = e?.fw
            if (e != null && fw != null && e.spec == spec && (fw.state == ForwardState.LISTENING || fw.state == ForwardState.STARTING)) fw.status()
            else null
        }
        if (running != null) { post { done(running) }; return }
        launch(s, spec, done)
    }

    override fun stop(sessionId: String, forwardId: String) {
        val s = synchronized(lock) { sessions[sessionId] } ?: return
        val fw = synchronized(lock) {
            val e = s.entries[forwardId] ?: return
            e.userStopped = true
            val f = e.fw ?: return
            e.fw = null
            e.last = stoppedFrom(f.status(), null, null)
            f
        }
        log("fwd stop ${tag(s.id, fw.spec)} by=user ${counts(fw)}")
        async { fw.stop() }
        releaseIfIdle(s)
        notifyListeners(s.id)
    }

    override fun addListener(l: (sessionId: String) -> Unit) { listeners.addIfAbsent(l) }
    override fun removeListener(l: (sessionId: String) -> Unit) { listeners.remove(l) }

    /** Forwards LISTENING across all sessions (the ongoing notification's count). */
    fun listeningCount(): Int = synchronized(lock) {
        sessions.values.sumOf { s -> s.entries.values.count { it.fw?.state == ForwardState.LISTENING } }
    }

    /** Forwards LISTENING on [sessionId]. */
    fun listeningCount(sessionId: String): Int = synchronized(lock) {
        sessions[sessionId]?.entries?.values?.count { it.fw?.state == ForwardState.LISTENING } ?: 0
    }

    /** Stops everything (process teardown / tests). */
    fun stopAll() {
        val all = synchronized(lock) { sessions.values.toList() }
        for (s in all) end(s)
    }

    // ------------------------------------------------------------------------------------------------ registry events

    /** Reads the registry NOW (a late snapshot can't undo a newer state); re-entrant calls fold into one more pass. */
    override fun onSessionsChanged(sessions: List<SessionInfo>) {
        synchronized(applyLock) {
            if (applying) { again = true; return }
            applying = true
            try {
                do {
                    again = false
                    apply(registry.sessions())
                } while (again)
            } finally {
                applying = false
            }
        }
    }

    private fun apply(now: List<SessionInfo>) {
        val seen = HashSet<String>()
        for (info in now) {
            seen.add(info.id)
            val s = synchronized(lock) { sessions[info.id] }
            if (!info.isLive) {
                if (s != null) end(s)
                continue
            }
            if (info.state == SessionState.CONNECTED) {
                val prev = s?.state
                val ss = s ?: synchronized(lock) { sessions.getOrPut(info.id) { Sess(info.id) } }
                ss.state = SessionState.CONNECTED
                if (prev != SessionState.CONNECTED) onConnected(ss, info)
            } else if (s != null) {
                s.state = info.state // CONNECTING / RECONNECTING: listeners stay (D9)
            }
        }
        val gone = synchronized(lock) { sessions.values.filter { it.id !in seen } }
        for (s in gone) end(s)
    }

    /** First connect / back after a reconnect: the host's autoStart specs that aren't on (running ones simply stay on, D9). */
    private fun onConnected(s: Sess, info: SessionInfo) {
        val host = hostById(info.host.id) ?: info.host
        val toStart = ArrayList<ForwardSpec>()
        synchronized(lock) {
            for (spec in host.forwards) {
                val e = s.entries[spec.id]
                val on = e?.fw?.state.let { it == ForwardState.LISTENING || it == ForwardState.STARTING }
                if (on) continue
                if (spec.autoStart && e?.userStopped != true) toStart.add(spec)
            }
        }
        if (toStart.isNotEmpty()) log("fwd autostart sid=${s.id} n=${toStart.size}")
        for (spec in toStart) launch(s, spec, null)
    }

    /** The session ended for good: stop all, release the lease, forget it. */
    private fun end(s: Sess) {
        val fws = synchronized(lock) {
            if (sessions[s.id] !== s) return
            sessions.remove(s.id)
            s.entries.values.mapNotNull { e -> e.fw?.also { f -> e.fw = null; e.last = stoppedFrom(f.status(), ForwardErrors.SESSION_ENDED, "session ended") } }
        }
        for (f in fws) {
            log("fwd stop ${tag(s.id, f.spec)} by=session_end ${counts(f)}")
            async { f.stop(ForwardErrors.SESSION_ENDED, "session ended") }
        }
        val lease = synchronized(lock) { s.lease.also { s.lease = null } }
        lease?.release()
        if (fws.isNotEmpty()) notifyListeners(s.id)
    }

    // ------------------------------------------------------------------------------------------------ internals

    private fun launch(s: Sess, spec: ForwardSpec, done: ((ForwardStatus) -> Unit)?) {
        if (!ensureLease(s)) {
            val st = ForwardStatus.failed(spec, ForwardErrors.SESSION_ENDED, "not connected")
            synchronized(lock) { s.entries.getOrPut(spec.id) { Entry(spec) }.also { it.spec = spec; it.last = st } }
            notifyListeners(s.id)
            if (done != null) post { done(st) }
            return
        }
        val fw = Forwarder(spec, openerFor(s.id), limits, bindAddress, budget, allowEphemeralPort) { f -> onForwarderChange(s, f) }
        val old = synchronized(lock) {
            val e = s.entries.getOrPut(spec.id) { Entry(spec) }
            val o = e.fw
            e.spec = spec
            e.userStopped = false
            e.fw = fw
            o
        }
        notifyListeners(s.id)
        val ok = async {
            old?.stop() // closes its listener now, so a restart on the same port can bind
            val st = fw.start()
            log("fwd start ${tag(s.id, spec)} -> ${st.state}${st.errorCode?.let { " $it" } ?: ""}")
            post {
                if (st.state == ForwardState.FAILED) {
                    synchronized(lock) {
                        val e = s.entries[spec.id]
                        if (e != null && e.fw === fw) { e.fw = null; e.last = st }
                    }
                    releaseIfIdle(s)
                }
                done?.invoke(st)
                notifyListeners(s.id)
            }
        }
        if (!ok) {
            val st = ForwardStatus.failed(spec, ForwardErrors.FAILED, "shutting down")
            synchronized(lock) { s.entries[spec.id]?.let { if (it.fw === fw) { it.fw = null; it.last = st } } }
            releaseIfIdle(s)
            if (done != null) post { done(st) }
        }
    }

    /** A forwarder's own change (LISTENING, a failed open, the listener dying): any thread → main. */
    private fun onForwarderChange(s: Sess, f: Forwarder) {
        post {
            if (f.state == ForwardState.FAILED) {
                val dropped = synchronized(lock) {
                    val e = s.entries[f.spec.id]
                    if (e != null && e.fw === f) { e.fw = null; e.last = f.status(); true } else false
                }
                if (dropped) { log("fwd failed ${tag(s.id, f.spec)} ${f.status().errorCode}"); releaseIfIdle(s) }
            }
            notifyListeners(s.id)
        }
    }

    private fun ensureLease(s: Sess): Boolean {
        val have = synchronized(lock) { s.lease?.takeIf { it.isActive } }
        if (have != null) return true
        val l = registry.acquireLease(s.id, "forwards") ?: return false
        val extra = synchronized(lock) {
            if (s.lease?.isActive == true) l else { s.lease = l; null }
        }
        extra?.release() // a concurrent start got one first
        return true
    }

    private fun releaseIfIdle(s: Sess) {
        val l = synchronized(lock) {
            if (s.entries.values.any { it.fw != null }) null else s.lease.also { s.lease = null }
        }
        l?.release()
    }

    private fun stoppedFrom(st: ForwardStatus, code: String?, err: String?) =
        ForwardStatus(st.spec, ForwardState.STOPPED, 0, st.totalConnections, st.bytesUp, st.bytesDown, code, err)

    private fun notifyListeners(sessionId: String) {
        post { for (l in listeners) try { l(sessionId) } catch (_: RuntimeException) {} }
    }

    private fun post(r: () -> Unit) = notifier.post(Runnable { r() })

    /** false = the worker refused (shutting down). */
    private fun async(r: () -> Unit): Boolean = try {
        worker.execute { r() }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private fun tag(sid: String, spec: ForwardSpec) = "sid=$sid kind=${spec.kind.key} port=${spec.bindPort}"

    /** Counts for a stop line: connections served and refused over a limit (per forward 64 / app-wide [budget]). */
    private fun counts(f: Forwarder) = "total=${f.status().totalConnections} rejected=${f.rejectedConnections}"

    private fun registryOpener(sessionId: String) = ChannelOpener { host, port, originPort ->
        try {
            registry.openRawNow(sessionId, RawChannelRequest.DirectTcpip(host, port, "127.0.0.1", originPort))
        } catch (e: ConnectFailure) {
            throw if (e.reason == FailureCause.CONNECTION_DROPPED) OpenFailed(true, null, "not connected", e) else OpenFailed.of(e)
        }
    }
}
