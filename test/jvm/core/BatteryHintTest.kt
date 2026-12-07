package com.lulabs.consolu.ui.common

import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BatteryHint.DAY_MS
import com.lulabs.consolu.ui.common.BatteryHint.GRACE_MS
import com.lulabs.consolu.ui.common.BatteryHint.MIN_AWAY_MS
import com.lulabs.consolu.ui.common.BatteryHint.Oem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * fix6 / RC4-03: the battery hint (「螢幕關閉時連線中斷了…」). On the Xiaomi 14 the session dropped ~5 s after the
 * screen went off under HyperOS' default battery saver, with no guidance anywhere in the app ([BatteryHint]).
 */
class BatteryHintTest {
    private val t0 = 1_700_000_000_000L

    @Test fun onlyALostConnectionCountsAsADrop() {
        assertTrue(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.RECONNECTING, FailureCause.CONNECTION_DROPPED))
        assertTrue(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.RECONNECTING, null))
        assertTrue(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.FAILED, FailureCause.CONNECTION_DROPPED)) // auto-reconnect off
        assertTrue(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.FAILED, FailureCause.NETWORK_LOST))
        assertTrue(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.FAILED, FailureCause.TIMEOUT))
        // the user's close / the shell's exit / a refused login are not the battery's doing
        assertFalse(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.DISCONNECTED, null))
        assertFalse(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.FAILED, FailureCause.AUTH_FAILED))
        assertFalse(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.FAILED, FailureCause.HOST_KEY_CHANGED))
        // never connected (a connect that failed, a reconnect try that failed again) or first seen
        assertFalse(BatteryHint.isDrop(SessionState.CONNECTING, SessionState.FAILED, FailureCause.CONNECTION_DROPPED))
        assertFalse(BatteryHint.isDrop(SessionState.RECONNECTING, SessionState.RECONNECTING, FailureCause.CONNECTION_DROPPED))
        assertFalse(BatteryHint.isDrop(SessionState.RECONNECTING, SessionState.FAILED, FailureCause.UNREACHABLE))
        assertFalse(BatteryHint.isDrop(null, SessionState.RECONNECTING, FailureCause.CONNECTION_DROPPED))
        assertFalse(BatteryHint.isDrop(SessionState.CONNECTED, SessionState.CONNECTED, null))
    }

    @Test fun aDropWhileAwayOrRightAfterTheWakeCounts() {
        val away = t0
        // still away (screen off, another app in front)
        assertTrue(BatteryHint.droppedWhileAway(away + 5_000, away, 0))
        assertTrue(BatteryHint.droppedWhileAway(away + 5_000, away, away - 10)) // back stamp from an older visit
        // the RC4 pattern: the phone only notices the dead socket after the wake
        val back = away + 120_000
        assertTrue(BatteryHint.droppedWhileAway(back + 2_000, away, back))
        assertTrue(BatteryHint.droppedWhileAway(back + GRACE_MS, away, back))
        assertFalse(BatteryHint.droppedWhileAway(back + GRACE_MS + 1, away, back)) // a minute later = a network blip in use
    }

    @Test fun aDropInUseOrAfterABlinkIsNotTheBattery() {
        assertFalse(BatteryHint.droppedWhileAway(t0, 0, 0)) // never went away
        assertFalse(BatteryHint.droppedWhileAway(t0 - 1, t0, 0)) // before the absence
        // a quick system dialog / app switch shorter than MIN_AWAY_MS
        assertFalse(BatteryHint.droppedWhileAway(t0 + MIN_AWAY_MS, t0, t0 + MIN_AWAY_MS - 1))
        assertTrue(BatteryHint.droppedWhileAway(t0 + MIN_AWAY_MS, t0, t0 + MIN_AWAY_MS))
    }

    @Test fun screenWordingOnlyWhenTheScreenWentOffDuringThatAbsence() {
        assertTrue(BatteryHint.screenWasOff(t0 + 10, t0, t0 + 5_000))
        assertTrue(BatteryHint.screenWasOff(t0 - 10, t0, t0 + 5_000)) // the broadcast came just before onStop
        assertTrue(BatteryHint.screenWasOff(t0 - BatteryHint.SCREEN_OFF_SLACK_MS, t0, t0 + 5_000))
        assertFalse(BatteryHint.screenWasOff(t0 - BatteryHint.SCREEN_OFF_SLACK_MS - 1, t0, t0 + 5_000)) // an older screen-off
        assertFalse(BatteryHint.screenWasOff(t0 + 5_001, t0, t0 + 5_000)) // after the drop
        assertFalse(BatteryHint.screenWasOff(0, t0, t0 + 5_000))
        assertFalse(BatteryHint.screenWasOff(t0 + 10, 0, t0 + 5_000))
    }

    @Test fun showsOncePerDayAndNeverAfterNeverAgain() {
        val now = t0 + 10 * DAY_MS
        assertTrue(BatteryHint.shouldShow(true, now - 1, now, 0, false, true, false))
        assertFalse(BatteryHint.shouldShow(true, now - 1, now, now - DAY_MS + 1, false, true, false)) // shown < 24 h ago
        assertTrue(BatteryHint.shouldShow(true, now - 1, now, now - DAY_MS, false, true, false))
        assertFalse(BatteryHint.shouldShow(true, now - 1, now, 0, true, true, false)) // 不再顯示
        assertTrue(BatteryHint.shouldShow(true, now - 1, now, now + 2 * DAY_MS, false, true, false)) // clock moved back
    }

    @Test fun neverWhenUnrestrictedNoDropOffScreenOrOverAnOverlay() {
        val now = t0
        assertFalse(BatteryHint.shouldShow(false, now - 1, now, 0, false, true, false)) // already 「無限制」
        assertFalse(BatteryHint.shouldShow(true, 0, now, 0, false, true, false)) // nothing dropped
        assertFalse(BatteryHint.shouldShow(true, now - 1, now, 0, false, false, false)) // no Consolu screen in front
        assertFalse(BatteryHint.shouldShow(true, now - 1, now, 0, false, true, true)) // a sheet / password prompt is up
    }

    @Test fun aBlockedHintIsKeptOnlyWhileItIsStillWanted() {
        val now = t0 + 3 * DAY_MS
        assertTrue(BatteryHint.stillWanted(true, now, 0, false)) // a sheet in the way: wait, don't forget it
        assertFalse(BatteryHint.stillWanted(false, now, 0, false)) // set to 「無限制」 meanwhile
        assertFalse(BatteryHint.stillWanted(true, now, 0, true)) // 不再顯示
        assertFalse(BatteryHint.stillWanted(true, now, now - 60_000, false)) // shown today: not saved for tomorrow
        assertTrue(BatteryHint.dayAllows(now, 0))
        assertFalse(BatteryHint.dayAllows(now, now))
        assertTrue(BatteryHint.dayAllows(now, now - DAY_MS))
        assertFalse(BatteryHint.dayAllows(now, now + DAY_MS)) // exactly a day ahead: still blocked
        assertTrue(BatteryHint.dayAllows(now, now + DAY_MS + 1))
    }

    @Test fun howToFollowsThePhoneMaker() {
        assertEquals(Oem.XIAOMI, BatteryHint.oem("Xiaomi", "Xiaomi"))
        assertEquals(Oem.XIAOMI, BatteryHint.oem("Xiaomi", "Redmi"))
        assertEquals(Oem.XIAOMI, BatteryHint.oem("XIAOMI", "POCO"))
        assertEquals(Oem.SAMSUNG, BatteryHint.oem("samsung", "samsung"))
        assertEquals(Oem.OTHER, BatteryHint.oem("Google", "google"))
        assertEquals(Oem.OTHER, BatteryHint.oem(null, null))
    }
}
