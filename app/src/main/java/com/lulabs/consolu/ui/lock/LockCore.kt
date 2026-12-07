package com.lulabs.consolu.ui.lock

/**
 * App lock state machine (0.4 "Power", POWER_CONTRACT P-9; lane ui04-sec). Pure Kotlin — no android.* — so
 * test/jvm/ui04sec/LockCoreTest.kt drives it with a fake clock. [AppLock] is the Android adapter: it feeds this class the
 * settings, every Consolu activity's start / stop (BaseActivity, no AndroidX lifecycle) and the prompt results, and
 * asks [gated] before a screen may show anything.
 *
 * Rules:
 *  - **Process start:** locked when the lock is on ([onProcessStart]). A process that died and came back (recents, the
 *    session notification, a restored screen) therefore always starts locked.
 *  - **Background:** the app is "in the background" from the moment its last started activity stops (count 0), unless
 *    that stop was a configuration change (rotation, theme flip, language change: `isChangingConfigurations`), which is
 *    the same screen coming straight back. On the next start it locks when it was away ≥ [lockAfterMs]
 *    (0 = immediately: any trip to the background locks).
 *  - **Own excursions:** a system screen Consolu opens itself and waits on (the file picker for a backup / key import,
 *    the device-credential screen of the unlock prompt) is announced with [beginExcursion]. A return from it within
 *    max(lockAfter, [EXCURSION_GRACE_MS]) doesn't lock, so "Immediately" doesn't relock after every file pick or PIN
 *    entry (which would loop the lock screen). The announcement counts only if the app actually leaves within
 *    [EXCURSION_START_MS] (a picker that never opened doesn't stretch a later, real trip), and it is used once.
 *  - **Unlock** ([unlock]) only after a successful prompt; turning the lock on ([enable]) also follows a successful
 *    prompt, so the user is "fresh" and nothing locks at once; [disable] (after a successful prompt, or when the phone
 *    has no screen lock at all) clears everything.
 *  - Clock: a monotonic one that keeps counting in deep sleep (Android: SystemClock.elapsedRealtime), so changing the
 *    phone's time can't shorten or skip a lock.
 */
class LockCore(private val now: () -> Long) {
    var enabled = false
        private set
    var lockAfterMs = DEFAULT_LOCK_AFTER_MS
        private set
    var locked = false
        private set

    /** Started (visible) Consolu activities. */
    var started = 0
        private set
    /** When the app went to the background ([NEVER] = it's in the foreground or never started). */
    private var backgroundSince = NEVER
    /** When [beginExcursion] was called ([NEVER] = no excursion pending). */
    private var excursionAt = NEVER
    /** The app left for an announced excursion (decided at the stop that sent it to the background). */
    private var onExcursion = false

    /** The UI gate: true = no screen may show content; the lock screen must be on top. */
    val gated: Boolean get() = enabled && locked

    /** Whether the app has a started activity (foreground). */
    val foreground: Boolean get() = started > 0

    /** Once per process, before any screen shows. */
    fun onProcessStart(enabled: Boolean, lockAfterSec: Int) {
        configure(enabled, lockAfterSec)
        locked = enabled
    }

    /**
     * Settings changed (any source: this screen, a restored backup, another screen). Turning the lock on from here never
     * locks at once (the user is in the app); turning it off unlocks.
     */
    fun configure(enabled: Boolean, lockAfterSec: Int) {
        this.enabled = enabled
        lockAfterMs = if (lockAfterSec <= 0) 0L else lockAfterSec * 1000L
        if (!enabled) locked = false
    }

    /** An activity started. Returns true when this start locked the app (it came back after the lock time). */
    fun onStart(): Boolean {
        var lockedNow = false
        if (started == 0 && backgroundSince != NEVER) {
            val away = now() - backgroundSince
            val limit = if (onExcursion) maxOf(lockAfterMs, EXCURSION_GRACE_MS) else lockAfterMs
            // away < 0 can't happen with a monotonic clock; treat it as "a long time" rather than trust it.
            if (enabled && !locked && (away < 0 || away >= limit)) { locked = true; lockedNow = true }
            backgroundSince = NEVER
            onExcursion = false
            excursionAt = NEVER
        }
        started++
        return lockedNow
    }

    /** An activity stopped; [changingConfigurations] = it is being recreated for a configuration change. */
    fun onStop(changingConfigurations: Boolean) {
        if (started > 0) started--
        if (started == 0 && !changingConfigurations) {
            val t = now()
            backgroundSince = t
            onExcursion = excursionAt != NEVER && t - excursionAt in 0..EXCURSION_START_MS
            excursionAt = NEVER
        }
    }

    /** Consolu itself is about to open a system screen it waits on (file picker, credential screen). */
    fun beginExcursion() { excursionAt = now() }

    /** The announced excursion is over without leaving (the prompt answered in place, a picker failed to open). */
    fun endExcursion() { if (started > 0) excursionAt = NEVER }

    /** A successful prompt on the lock screen. */
    fun unlock() { locked = false }

    /** The lock was turned on after a successful prompt: on, not locked. */
    fun enable(lockAfterSec: Int) { configure(true, lockAfterSec); locked = false }

    /** The lock was turned off (after a successful prompt, or the phone has no screen lock any more). */
    fun disable() { configure(false, (lockAfterMs / 1000L).toInt()); locked = false }

    companion object {
        const val NEVER = Long.MIN_VALUE
        const val DEFAULT_LOCK_AFTER_MS = 60_000L
        /** A file pick or PIN entry that Consolu started may take this long without relocking. */
        const val EXCURSION_GRACE_MS = 180_000L
        /** The app must leave within this long after [beginExcursion] for it to count. */
        const val EXCURSION_START_MS = 5_000L

        /**
         * secfix04 L-1: FLAG_SECURE for a screen that is being paused. API 33+ opts out of the Recents screenshot
         * instead (setRecentsScreenshotEnabled), so this is only for API < 33: while App lock is on, the paused
         * screen goes secure so the Recents thumbnail taken as it leaves isn't readable. It's cleared again on
         * resume ([secureWindow] with paused = false), so QA screenshots of a resumed screen still work.
         */
        fun securePaused(sdk: Int, appLock: Boolean): Boolean = sdk < 33 && appLock

        /** The FLAG_SECURE state a screen should have: lock screen / "Hide content in Recents" always; + [securePaused]. */
        fun secureWindow(sdk: Int, lockScreen: Boolean, hideInRecents: Boolean, appLock: Boolean, paused: Boolean): Boolean =
            lockScreen || hideInRecents || (paused && securePaused(sdk, appLock))
    }
}
