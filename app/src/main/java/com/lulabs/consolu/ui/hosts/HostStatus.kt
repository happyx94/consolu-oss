package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState

/**
 * fix5 (RC4 device NIT): what a Hosts row says about a host's last connect: its status dot and its TalkBack words.
 * Pure JVM (no android.*), so tools/core_test.sh runs HostStatusTest on it; LastResults stores [stored] values and
 * HostsTab maps a [Row] to the dot + string.
 *
 * The user's own stop is not a failure: after a cancelled sign-in the row used to say "last connect failed"
 * (「上次連線失敗」, RC4 Xiaomi 11:24), and a sign-in nobody answered in time said the same. Now:
 *  - [Row.CANCELLED]: the user cancelled the password / passphrase / answers prompt (AUTH_CANCELLED), or the
 *    Cloudflare browser sign-in (ACCESS_SIGN_IN_CANCELLED without a service token).
 *  - [Row.TIMED_OUT]: nobody answered the prompt in time, Consolu's own wait (AUTH_CANCELLED + netCode
 *    "prompt_timeout") or the server's LoginGraceTime (AUTH_TIMED_OUT).
 *  - [Row.STOPPED]: the user didn't trust the server's host key (HOST_KEY_REJECTED).
 *  - [Row.FAILED]: everything else that failed. A Cloudflare "sign-in" on a host that uses a service token is a
 *    rejected token (same 302 to the login page, Fmt.error), so it stays a failure.
 * The three neutral rows get the hollow dot (Controls.Dot.OFF), never the red cross.
 */
object HostStatus {
    enum class Row { OK, BUSY, FAILED, CANCELLED, TIMED_OUT, STOPPED }

    /**
     * The result of a finished attempt worth remembering for the row, or null (nothing to remember yet: connecting,
     * reconnecting, or a session that was closed / ended after it worked).
     */
    @JvmStatic
    fun outcome(state: SessionState, failure: FailureCause?, netCode: String?, serviceToken: Boolean): Row? = when (state) {
        SessionState.CONNECTED -> Row.OK
        SessionState.FAILED -> when (failure) {
            FailureCause.AUTH_CANCELLED -> if (netCode == ConnectFailure.NET_PROMPT_TIMEOUT) Row.TIMED_OUT else Row.CANCELLED
            FailureCause.AUTH_TIMED_OUT -> Row.TIMED_OUT
            FailureCause.ACCESS_SIGN_IN_CANCELLED -> if (serviceToken) Row.FAILED else Row.CANCELLED
            FailureCause.HOST_KEY_REJECTED -> Row.STOPPED
            else -> Row.FAILED
        }
        else -> null
    }

    /**
     * The row for a host: its live session's state wins (connected, connecting, or how it just failed); else the
     * remembered last result ([stored] value from prefs); else null (never connected: no dot).
     */
    @JvmStatic
    fun row(liveState: SessionState?, liveFailure: FailureCause?, liveNetCode: String?, serviceToken: Boolean,
            stored: String?): Row? {
        when (liveState) {
            SessionState.CONNECTING, SessionState.RECONNECTING -> return Row.BUSY
            SessionState.CONNECTED, SessionState.FAILED -> return outcome(liveState, liveFailure, liveNetCode, serviceToken)
            else -> {}
        }
        return parse(stored)
    }

    /**
     * fix6: the Sessions tab's row for one listed session (live, or failed and still listed): the same mapping as a Hosts
     * row's live state, so both tabs agree. BUSY = connecting / reconnecting, OK = connected, CANCELLED / TIMED_OUT /
     * STOPPED = the neutral rows (hollow dot, muted 「已取消登入」 / 「登入逾時」 / 「已取消連線」, never error red), FAILED =
     * the error row; null = an ended (DISCONNECTED) session, which the tab doesn't list.
     */
    @JvmStatic
    fun session(state: SessionState, failure: FailureCause?, netCode: String?, serviceToken: Boolean): Row? =
        row(state, failure, netCode, serviceToken, null)

    /** Prefs value for a remembered row ("ok" / "err" are the values older builds stored, kept as they were). */
    @JvmStatic
    fun stored(r: Row): String? = when (r) {
        Row.OK -> "ok"
        Row.FAILED -> "err"
        Row.CANCELLED -> "cancelled"
        Row.TIMED_OUT -> "timeout"
        Row.STOPPED -> "stopped"
        Row.BUSY -> null
    }

    @JvmStatic
    fun parse(v: String?): Row? = when (v) {
        "ok" -> Row.OK
        "err" -> Row.FAILED
        "cancelled" -> Row.CANCELLED
        "timeout" -> Row.TIMED_OUT
        "stopped" -> Row.STOPPED
        else -> null
    }

    /** The neutral rows (the user's own stop, or a sign-in nobody answered): hollow dot, no error wording. */
    @JvmStatic
    fun neutral(r: Row): Boolean = r == Row.CANCELLED || r == Row.TIMED_OUT || r == Row.STOPPED
}
