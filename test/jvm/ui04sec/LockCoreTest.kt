package com.lulabs.consolu.ui.lock

// Lane ui04-sec (0.4 "Power", POWER_CONTRACT P-9): pure-JVM test of LockCore with a fake clock.
// No JUnit: run by tools/ui04sec_test.sh (main → "UI04SEC LockCore: N/N passed", exit 1 on any failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private class Clock(var t: Long = 1_000_000L) { fun adv(ms: Long) { t += ms } }

private fun core(clock: Clock, enabled: Boolean, lockAfterSec: Int): LockCore =
    LockCore { clock.t }.apply { onProcessStart(enabled, lockAfterSec) }

/** One activity in the foreground (process start → launcher activity started). */
private fun LockCore.launch(): LockCore { onStart(); return this }

fun main() {
    // 1–2: process start
    run {
        val c = Clock(); val l = core(c, enabled = false, lockAfterSec = 60).launch()
        check("start_off_not_gated", !l.gated && !l.locked && l.foreground)
    }
    run {
        val c = Clock(); val l = core(c, enabled = true, lockAfterSec = 60)
        check("start_on_gated_before_any_screen", l.gated)
        l.launch()
        check("start_on_still_gated_after_start", l.gated)
        l.unlock()
        check("unlock_opens", !l.gated)
    }

    // 3: background shorter / equal to lockAfter (1 min)
    run {
        val c = Clock(); val l = core(c, true, 60).launch(); l.unlock()
        l.onStop(false); c.adv(59_999); val r = l.onStart()
        check("away_59.999s_lockAfter60_stays_open", !l.gated && !r)
        l.onStop(false); c.adv(60_000); val r2 = l.onStart()
        check("away_60s_lockAfter60_locks", l.gated && r2)
    }

    // 4: Immediately = any trip to the background locks
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.onStop(false); l.onStart()
        check("immediately_away_0ms_locks", l.gated)
    }

    // 5: configuration change (rotation / theme / language) is not a trip to the background
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.onStop(true); c.adv(10_000); l.onStart()
        check("config_change_not_background", !l.gated && l.started == 1)
    }

    // 6: navigation A → B (B starts before A stops) never reaches 0 started
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.onStart(); l.onStop(false); c.adv(5_000)
        check("navigation_between_screens_no_lock", !l.gated && l.started == 1)
        l.onStart(); l.onStop(false); l.onStop(false)
        check("started_count_back_to_0", l.started == 0 && !l.foreground)
        l.onStart()
        check("then_background_locks_immediately", l.gated)
    }

    // 7: own excursion (file picker / PIN screen) within the grace
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.beginExcursion(); c.adv(1_000); l.onStop(false); c.adv(100_000); l.onStart()
        check("excursion_100s_immediately_no_lock", !l.gated)
    }
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.beginExcursion(); l.onStop(false); c.adv(LockCore.EXCURSION_GRACE_MS); l.onStart()
        check("excursion_at_grace_180s_locks", l.gated)
    }
    run {
        val c = Clock(); val l = core(c, true, 900).launch(); l.unlock()
        l.beginExcursion(); l.onStop(false); c.adv(600_000); l.onStart()
        check("excursion_limit_is_max_lockAfter_grace (900s > 180s, away 600s)", !l.gated)
    }

    // 8: a stale announcement (left > 5 s later) doesn't count
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.beginExcursion(); c.adv(LockCore.EXCURSION_START_MS + 1); l.onStop(false); c.adv(1_000); l.onStart()
        check("stale_excursion_ignored_locks", l.gated)
    }

    // 9: an excursion is used once
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.beginExcursion(); l.onStop(false); c.adv(2_000); l.onStart()
        check("excursion_return_open", !l.gated)
        l.onStop(false); c.adv(2_000); l.onStart()
        check("next_trip_locks_again", l.gated)
    }

    // 17: endExcursion in the foreground cancels it (prompt answered in place / picker didn't open)
    run {
        val c = Clock(); val l = core(c, true, 0).launch(); l.unlock()
        l.beginExcursion(); l.endExcursion(); l.onStop(false); c.adv(1_000); l.onStart()
        check("ended_excursion_doesnt_cover_later_trip", l.gated)
    }

    // 10: turning the lock on in Settings (after a successful prompt) doesn't lock at once
    run {
        val c = Clock(); val l = core(c, false, 60).launch()
        l.enable(60)
        check("enable_not_locked_now", l.enabled && !l.gated)
        l.onStop(false); c.adv(61_000); l.onStart()
        check("enable_then_away_61s_locks", l.gated)
    }

    // 11: disable / configure(false) unlock
    run {
        val c = Clock(); val l = core(c, true, 60).launch()
        check("locked_before_disable", l.gated)
        l.disable()
        check("disable_unlocks", !l.gated && !l.enabled && !l.locked)
        l.onStop(false); c.adv(3_600_000); l.onStart()
        check("disabled_never_locks", !l.gated)
    }
    run {
        val c = Clock(); val l = core(c, true, 60).launch()
        l.configure(false, 60)
        check("configure_off_unlocks", !l.gated)
    }

    // 12: settings turned on from elsewhere (restore) — not locked at once; lockAfter follows settings
    run {
        val c = Clock(); val l = core(c, false, 60).launch()
        l.configure(true, 300)
        check("configure_on_not_locked_now", l.enabled && !l.gated && l.lockAfterMs == 300_000L)
        l.onStop(false); c.adv(299_000); l.onStart()
        check("configure_300_away_299s_open", !l.gated)
    }

    // 13: a clock that went backwards counts as "a long time"
    run {
        val c = Clock(); val l = core(c, true, 900).launch(); l.unlock()
        l.onStop(false); c.adv(-5_000); l.onStart()
        check("negative_away_locks", l.gated)
    }

    // 14: already locked — a start doesn't report a new lock
    run {
        val c = Clock(); val l = core(c, true, 0).launch()
        l.onStop(false); c.adv(1_000); val r = l.onStart()
        check("already_locked_no_relock_signal", l.gated && !r)
    }

    // 15: stop never drives the count negative
    run {
        val c = Clock(); val l = core(c, true, 60)
        l.onStop(false); l.onStop(false)
        check("stop_without_start_count_0", l.started == 0)
    }

    // 16: negative lockAfter = immediately
    run {
        val c = Clock(); val l = core(c, true, -5)
        check("negative_lockAfter_is_0ms", l.lockAfterMs == 0L)
    }

    // process death is covered by onProcessStart (a new LockCore per process)
    run {
        val c = Clock(); val l1 = core(c, true, 900).launch(); l1.unlock()
        val l2 = core(c, true, 900)
        check("new_process_starts_locked", l2.gated)
    }

    // secfix04 L-1: API < 33 has no Recents-screenshot opt-out, so a paused screen goes FLAG_SECURE while the lock is on.
    run {
        val p = LockCore.Companion
        check("l1_api32_lock_on_paused_secure", p.secureWindow(32, lockScreen = false, hideInRecents = false, appLock = true, paused = true))
        check("l1_api31_lock_on_paused_secure", p.secureWindow(31, false, false, true, true))
        check("l1_api32_lock_on_resumed_not_secure", !p.secureWindow(32, false, false, true, false))
        check("l1_api32_lock_off_paused_not_secure", !p.secureWindow(32, false, false, false, true))
        check("l1_api33_uses_screenshot_optout_not_flag", !p.secureWindow(33, false, false, true, true) && !p.securePaused(34, true))
        check("l1_hide_in_recents_always_secure", p.secureWindow(30, false, true, false, false) && p.secureWindow(35, false, true, false, false))
        check("l1_lock_screen_always_secure", p.secureWindow(26, true, false, false, false) && p.secureWindow(35, true, false, true, false))
        check("l3_excursion_grace_is_3_minutes", LockCore.EXCURSION_GRACE_MS == 180_000L)
    }

    val total = passed + failed
    println("UI04SEC LockCore: $passed/$total passed")
    if (failed > 0) System.exit(1)
}
