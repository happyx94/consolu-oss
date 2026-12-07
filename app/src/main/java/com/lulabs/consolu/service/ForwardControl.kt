package com.lulabs.consolu.service

import com.lulabs.consolu.core.fwd.ForwardStatus
import com.lulabs.consolu.core.model.ForwardSpec

/**
 * Lu Labs (Consolu 0.4 "Power", lane net04): what the UI calls to run port forwards on a session (POWER_CONTRACT §3).
 * `SessionManager.get(ctx).forwards`. Every method on the main thread; listeners and [start]'s `done` run on the main thread.
 *
 * Rules (P-3/P-4 + §3): forwards bind 127.0.0.1 only; autoStart specs start when the session connects and after each
 * automatic reconnect (unless switched off by hand in this session); running forwards restart after an automatic reconnect;
 * all stop when the session closes. While any forward of a session is on, it holds the connection (like Files): `exit` in the
 * terminal leaves the session connected with its shell ended until the last forward is switched off.
 */
interface ForwardControl {
    /**
     * Every forward of [sessionId]: the session host's saved specs in their order (STOPPED if never started), then any
     * started spec that isn't saved on the host. Empty for an unknown session.
     */
    fun list(sessionId: String): List<ForwardStatus>

    /**
     * Starts [spec] on [sessionId] (or restarts it when its saved spec changed). [done] (main) gets LISTENING, or FAILED with
     * PORT_IN_USE / BIND_DENIED / BAD_SPEC / SESSION_ENDED. Already running with the same spec = [done] with its status.
     */
    fun start(sessionId: String, spec: ForwardSpec, done: (ForwardStatus) -> Unit)

    /** Switches [forwardId] off on [sessionId] (closes its listener and every connection). No-op if it isn't running. */
    fun stop(sessionId: String, forwardId: String)

    /** Called (main) with a session id whenever one of its forwards changes state. */
    fun addListener(l: (sessionId: String) -> Unit)
    fun removeListener(l: (sessionId: String) -> Unit)
}
