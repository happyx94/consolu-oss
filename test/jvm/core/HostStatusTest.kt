package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.hosts.HostStatus.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * fix5 (RC4 device NIT): the Hosts row after the user's own stop. On the Xiaomi the row said 「上次連線失敗」 ("last
 * connect failed") after a cancelled sign-in and after a sign-in nobody answered in time ([HostStatus]).
 */
class HostStatusTest {
    private fun failed(c: FailureCause, net: String? = null, token: Boolean = false) =
        HostStatus.outcome(SessionState.FAILED, c, net, token)

    @Test fun theUsersCancelIsNeutralNotAFailure() {
        assertEquals(Row.CANCELLED, failed(FailureCause.AUTH_CANCELLED))
        assertEquals(Row.CANCELLED, failed(FailureCause.AUTH_CANCELLED, "cancelled"))
        assertEquals(Row.CANCELLED, failed(FailureCause.ACCESS_SIGN_IN_CANCELLED)) // closed the browser sign-in
        assertEquals(Row.STOPPED, failed(FailureCause.HOST_KEY_REJECTED)) // didn't trust the new host key
        assertTrue(HostStatus.neutral(Row.CANCELLED) && HostStatus.neutral(Row.STOPPED))
    }

    @Test fun anUnansweredSignInIsATimeoutNotAFailure() {
        assertEquals("prompt_timeout", ConnectFailure.NET_PROMPT_TIMEOUT)
        assertEquals(Row.TIMED_OUT, failed(FailureCause.AUTH_CANCELLED, ConnectFailure.NET_PROMPT_TIMEOUT)) // Consolu's wait
        assertEquals(Row.TIMED_OUT, failed(FailureCause.AUTH_TIMED_OUT)) // the server's LoginGraceTime (RC4 11:27)
        assertEquals(Row.TIMED_OUT, failed(FailureCause.AUTH_TIMED_OUT, "anything"))
        assertTrue(HostStatus.neutral(Row.TIMED_OUT))
    }

    @Test fun aRejectedServiceTokenStaysAFailure() {
        // Access answers a bad service token with the same redirect to its login page (Fmt.error: "token" card).
        assertEquals(Row.FAILED, failed(FailureCause.ACCESS_SIGN_IN_CANCELLED, token = true))
    }

    @Test fun realFailuresStayFailures() {
        val neutral = setOf(FailureCause.AUTH_CANCELLED, FailureCause.AUTH_TIMED_OUT, FailureCause.ACCESS_SIGN_IN_CANCELLED,
            FailureCause.HOST_KEY_REJECTED)
        for (c in FailureCause.values()) {
            for (token in listOf(false, true)) {
                val r = failed(c, null, token)
                if (c in neutral && !(c == FailureCause.ACCESS_SIGN_IN_CANCELLED && token)) assertTrue("$c", HostStatus.neutral(r!!))
                else assertEquals("$c token=$token", Row.FAILED, r)
            }
        }
        assertEquals(Row.FAILED, failed(FailureCause.AUTH_FAILED)) // wrong password: the server refused it
        assertEquals(Row.FAILED, failed(FailureCause.HOST_KEY_CHANGED))
        assertEquals(Row.FAILED, HostStatus.outcome(SessionState.FAILED, null, null, false))
        assertFalse(HostStatus.neutral(Row.FAILED))
    }

    @Test fun onlyFinishedAttemptsAreRemembered() {
        assertEquals(Row.OK, HostStatus.outcome(SessionState.CONNECTED, null, null, false))
        for (st in listOf(SessionState.CONNECTING, SessionState.RECONNECTING, SessionState.DISCONNECTED))
            assertNull("$st", HostStatus.outcome(st, FailureCause.AUTH_CANCELLED, null, false))
    }

    @Test fun theLiveSessionWinsOverTheRememberedResult() {
        assertEquals(Row.BUSY, HostStatus.row(SessionState.CONNECTING, null, null, false, "err"))
        assertEquals(Row.BUSY, HostStatus.row(SessionState.RECONNECTING, FailureCause.CONNECTION_DROPPED, null, false, "ok"))
        assertEquals(Row.OK, HostStatus.row(SessionState.CONNECTED, null, null, false, "err"))
        // The RC4 case: an older "err" must not show through a live cancelled session.
        assertEquals(Row.CANCELLED, HostStatus.row(SessionState.FAILED, FailureCause.AUTH_CANCELLED, null, false, "err"))
        assertEquals(Row.TIMED_OUT, HostStatus.row(SessionState.FAILED, FailureCause.AUTH_TIMED_OUT, null, false, "ok"))
        assertEquals(Row.FAILED, HostStatus.row(SessionState.FAILED, FailureCause.TIMEOUT, null, false, "ok"))
        // Ended (closed) or no live session: the remembered result.
        assertEquals(Row.OK, HostStatus.row(SessionState.DISCONNECTED, null, null, false, "ok"))
        assertEquals(Row.CANCELLED, HostStatus.row(null, null, null, false, "cancelled"))
        assertNull(HostStatus.row(null, null, null, false, null)) // never connected: no dot
        assertNull(HostStatus.row(null, null, null, false, "garbage"))
    }

    @Test fun storedValuesRoundTripAndKeepTheOldOnes() {
        assertEquals("ok", HostStatus.stored(Row.OK)) // the values older builds stored, unchanged
        assertEquals("err", HostStatus.stored(Row.FAILED))
        assertNull(HostStatus.stored(Row.BUSY)) // never stored
        for (r in Row.values()) {
            val v = HostStatus.stored(r) ?: continue
            assertEquals(r, HostStatus.parse(v))
        }
        assertEquals(5, Row.values().mapNotNull { HostStatus.stored(it) }.toSet().size)
        // record() then the row with no live session shows the same thing the live session did.
        for (c in FailureCause.values()) for (net in listOf(null, ConnectFailure.NET_PROMPT_TIMEOUT)) {
            val live = HostStatus.row(SessionState.FAILED, c, net, false, null)
            val later = HostStatus.row(null, null, null, false, HostStatus.outcome(SessionState.FAILED, c, net, false)?.let { HostStatus.stored(it) })
            assertEquals("$c $net", live, later)
        }
    }

    // ------------------------------------------------------------- fix6: the Sessions tab uses the same mapping

    /** A listed session that the user cancelled / nobody answered / didn't trust: neutral, like its Hosts row. */
    @Test fun sessionsTabShowsTheUsersStopAsNeutral() {
        val f = SessionState.FAILED
        assertEquals(Row.CANCELLED, HostStatus.session(f, FailureCause.AUTH_CANCELLED, null, false))
        assertEquals(Row.CANCELLED, HostStatus.session(f, FailureCause.ACCESS_SIGN_IN_CANCELLED, null, false))
        assertEquals(Row.TIMED_OUT, HostStatus.session(f, FailureCause.AUTH_CANCELLED, ConnectFailure.NET_PROMPT_TIMEOUT, false))
        assertEquals(Row.TIMED_OUT, HostStatus.session(f, FailureCause.AUTH_TIMED_OUT, null, false))
        assertEquals(Row.STOPPED, HostStatus.session(f, FailureCause.HOST_KEY_REJECTED, null, false))
        for (c in listOf(FailureCause.AUTH_CANCELLED, FailureCause.AUTH_TIMED_OUT, FailureCause.HOST_KEY_REJECTED)) {
            assertTrue("$c", HostStatus.neutral(HostStatus.session(f, c, null, false)!!))
        }
    }

    /** Real failures stay the red row (incl. a rejected service token), live states map as on the Hosts row. */
    @Test fun sessionsTabKeepsRealFailuresAndLiveStates() {
        val f = SessionState.FAILED
        assertEquals(Row.FAILED, HostStatus.session(f, FailureCause.ACCESS_SIGN_IN_CANCELLED, null, true))
        assertEquals(Row.FAILED, HostStatus.session(f, FailureCause.AUTH_FAILED, null, false))
        assertEquals(Row.FAILED, HostStatus.session(f, FailureCause.HOST_KEY_CHANGED, null, false))
        assertEquals(Row.FAILED, HostStatus.session(f, null, null, false))
        assertEquals(Row.OK, HostStatus.session(SessionState.CONNECTED, null, null, false))
        assertEquals(Row.BUSY, HostStatus.session(SessionState.CONNECTING, null, null, false))
        assertEquals(Row.BUSY, HostStatus.session(SessionState.RECONNECTING, FailureCause.CONNECTION_DROPPED, null, false))
        assertNull(HostStatus.session(SessionState.DISCONNECTED, null, null, false)) // ended: not listed
        assertFalse(HostStatus.neutral(Row.FAILED) || HostStatus.neutral(Row.OK) || HostStatus.neutral(Row.BUSY))
    }

    /** Every state x cause x netCode x token: the Sessions tab row equals the Hosts row's live mapping (no stored value). */
    @Test fun sessionsTabAgreesWithTheHostsRowEverywhere() {
        val causes = FailureCause.values().toList() + listOf<FailureCause?>(null)
        for (st in SessionState.values()) for (c in causes) for (net in listOf(null, ConnectFailure.NET_PROMPT_TIMEOUT, "x"))
            for (tok in listOf(false, true)) {
                assertEquals("$st $c $net $tok", HostStatus.row(st, c, net, tok, null), HostStatus.session(st, c, net, tok))
                // A remembered result never leaks into a listed session's row.
                if (st != SessionState.DISCONNECTED) {
                    assertEquals("$st $c $net $tok", HostStatus.row(st, c, net, tok, "err"), HostStatus.session(st, c, net, tok))
                }
            }
    }
}
