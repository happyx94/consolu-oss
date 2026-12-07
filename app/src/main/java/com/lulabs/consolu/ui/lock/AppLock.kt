package com.lulabs.consolu.ui.lock

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.StoreListener
import com.lulabs.consolu.ui.port.Backend
import java.lang.ref.WeakReference

/**
 * App lock, the Android side (0.4 "Power", POWER_CONTRACT P-9; lane ui04-sec). The rules live in [LockCore] (pure Kotlin,
 * JVM-tested); this object wires them to the app:
 *  - **Gate:** every Consolu screen is a BaseActivity; its onStart/onStop feed the foreground count, and its onResume asks
 *    [gated] first. A gated screen draws an opaque veil over its window (nothing shows, even for one frame), installs no
 *    connect-flow prompt handler (a reconnect's password / host-key sheet waits for the unlock) and brings [LockActivity]
 *    on top. So the launcher, the session notification, Files, the editor, Settings, a screen restored from Recents or
 *    after process death all meet the lock screen first. The lock is a UI gate only: sessions, forwards and transfers keep
 *    running in SessionService.
 *  - **Window flags:** the lock screen is always FLAG_SECURE; "Hide content in Recents" puts FLAG_SECURE on every screen;
 *    while the lock is on (API 33+) every screen also opts out of the Recents screenshot, so the last screen isn't
 *    readable in Recents while Consolu is locked (FLAG_SECURE stays separate: QA screenshots need it off). API < 33 has no
 *    such opt-out, so there (secfix04 L-1) a screen turns FLAG_SECURE as it pauses while the lock is on, and back as it
 *    resumes ([LockCore.secureWindow]).
 *  - **Notification:** SessionManager.setNotificationPrivate(appLock) at process start and whenever the setting changes
 *    (counts only, no host names, while the lock is on).
 *  - **Prompt:** framework BiometricPrompt (no AndroidX) with BIOMETRIC_STRONG or DEVICE_CREDENTIAL. Consolu never changes
 *    a system setting and never opens Settings by itself.
 */
object AppLock {
    /** Strong biometrics or the phone's PIN / pattern / password. */
    const val AUTHENTICATORS: Int = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    enum class Availability {
        /** A prompt can be shown (strong biometric or a screen lock). */
        READY,
        /** The phone has no secure screen lock at all (no PIN / pattern / password): App lock can't be used. */
        NO_SCREEN_LOCK,
        /** A screen lock exists but the prompt can't run right now (hardware busy, security update required…). */
        UNAVAILABLE,
    }

    sealed class Outcome {
        object Success : Outcome()
        /** The user backed out (or the prompt timed out / the system cancelled it). */
        object Canceled : Outcome()
        /** The system's own message (localized), e.g. "Too many attempts". Never contains anything of ours. */
        class Error(val message: CharSequence?) : Outcome()
    }

    private var core: LockCore? = null
    private var appCtx: Context? = null
    private var listener: StoreListener? = null
    /** The value last handed to SessionManager.setNotificationPrivate (null = not yet). */
    private var notifPrivate: Boolean? = null
    private val live = ArrayList<WeakReference<Activity>>()

    private fun stores(ctx: Context): AppStores = Backend.stores(ctx)

    /** Once per process (BaseActivity.onCreate, after Backend.init): locked at start when the lock is on. */
    fun init(ctx: Context) {
        if (core != null) return
        val app = ctx.applicationContext ?: ctx
        appCtx = app
        val s = stores(app).settings.get()
        core = LockCore { SystemClock.elapsedRealtime() }.apply { onProcessStart(s.appLock, s.lockAfterSec) }
        val l = StoreListener { reconcile() }
        listener = l
        stores(app).settings.addListener(l)
        pushNotificationPrivacy(app, s.appLock)
        if (Build.VERSION.SDK_INT < 33) (app as? Application)?.registerActivityLifecycleCallbacks(pauseWatch)
    }

    private fun core(): LockCore = core ?: error("AppLock.init not called")

    /** true = no Consolu screen may show content now; the lock screen must be on top. */
    val gated: Boolean get() = core?.gated ?: false

    /** Whether the lock is switched on (settings), as the gate sees it. */
    val enabled: Boolean get() = core?.enabled ?: false

    /** Settings changed (any screen, a restored backup): follow them, re-apply window flags, update the notification. */
    private fun reconcile() {
        val app = appCtx ?: return
        val s = stores(app).settings.get()
        core?.configure(s.appLock, s.lockAfterSec)
        pushNotificationPrivacy(app, s.appLock)
        forEachLive { applyWindowFlags(it, lockScreen = it is LockActivity) }
    }

    private fun pushNotificationPrivacy(ctx: Context, countsOnly: Boolean) {
        if (notifPrivate == countsOnly) return
        notifPrivate = countsOnly
        try { Backend.sessions(ctx).setNotificationPrivate(countsOnly) } catch (_: Exception) { notifPrivate = null }
    }

    // ------------------------------------------------------------------------------------ BaseActivity hooks
    fun onCreate(act: Activity, lockScreen: Boolean) {
        live.removeAll { it.get() == null }
        live.add(WeakReference(act))
        applyWindowFlags(act, lockScreen)
    }

    fun onStart(act: Activity, lockScreen: Boolean) {
        core().onStart()
        applyWindowFlags(act, lockScreen)
    }

    fun onStop(act: Activity) { core().onStop(act.isChangingConfigurations) }

    fun onDestroy(act: Activity) { live.removeAll { val a = it.get(); a == null || a === act } }

    private fun forEachLive(f: (Activity) -> Unit) {
        live.removeAll { it.get() == null }
        for (r in ArrayList(live)) r.get()?.let { if (!it.isDestroyed) f(it) }
    }

    /**
     * FLAG_SECURE on the lock screen always, on every screen when "Hide content in Recents" is on. API 33+: no Recents
     * screenshot while the lock is on or content is hidden (a stale screenshot of the terminal would bypass the lock).
     */
    fun applyWindowFlags(act: Activity, lockScreen: Boolean) {
        applyWindowFlags(act, lockScreen, paused = false)
    }

    /** secfix04 L-1: [paused] = the screen is leaving the foreground (API < 33: FLAG_SECURE while the lock is on). */
    private fun applyWindowFlags(act: Activity, lockScreen: Boolean, paused: Boolean) {
        val s = stores(act).settings.get()
        val secure = LockCore.secureWindow(Build.VERSION.SDK_INT, lockScreen, s.hideInRecents, s.appLock, paused)
        if (secure) act.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else act.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) {
            try { act.setRecentsScreenshotEnabled(!(secure || s.appLock)) } catch (_: Exception) {}
        }
    }

    /**
     * secfix04 L-1: API < 33 has no Recents-screenshot opt-out, so while App lock is on a Consolu screen turns
     * FLAG_SECURE as it pauses (the Recents thumbnail is blank) and back to its normal state as it resumes.
     * Registered once in [init]; only screens in [live] (Consolu's own BaseActivity screens) are touched.
     */
    private val pauseWatch = object : Application.ActivityLifecycleCallbacks {
        private fun ours(a: Activity) = live.any { it.get() === a }
        override fun onActivityPaused(activity: Activity) {
            if (Build.VERSION.SDK_INT < 33 && ours(activity)) {
                try { applyWindowFlags(activity, activity is LockActivity, paused = true) } catch (_: Exception) {}
            }
        }
        override fun onActivityResumed(activity: Activity) {
            if (Build.VERSION.SDK_INT < 33 && ours(activity)) {
                try { applyWindowFlags(activity, activity is LockActivity, paused = false) } catch (_: Exception) {}
            }
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /** Brings the one lock screen to the front of this task (an existing instance is reordered, never stacked twice). */
    fun showLockScreen(from: Activity) {
        val i = Intent(from, LockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try { from.startActivity(i) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------------------------ state changes
    /** Consolu is about to open a system screen it waits on (file picker, credential screen): see [LockCore.beginExcursion]. */
    fun beginExcursion() { core?.beginExcursion() }
    fun endExcursion() { core?.endExcursion() }

    /** After a successful prompt on the lock screen. */
    fun unlocked() { core?.unlock() }

    /** The user turned the lock on (after a successful prompt): saved, not locked now. */
    fun turnOn(ctx: Context) {
        val s = stores(ctx).settings.get()
        core().enable(s.lockAfterSec)
        stores(ctx).settings.update { it.copy(appLock = true) }
        reconcile()
    }

    /** The user turned the lock off (after a successful prompt), or the phone has no screen lock any more. */
    fun turnOff(ctx: Context) {
        core().disable()
        stores(ctx).settings.update { it.copy(appLock = false) }
        reconcile()
    }

    // ------------------------------------------------------------------------------------ prompt
    /**
     * ux-0.4 N8 (ux04fix): true when a strong (class 3) biometric is enrolled, so the Unlock button may show a fingerprint;
     * a PIN-only phone (or one with only class-2 face unlock) gets a neutral lock icon instead.
     */
    fun hasStrongBiometric(ctx: Context): Boolean {
        val bm = ctx.getSystemService(BiometricManager::class.java) ?: return false
        return try { bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS }
        catch (_: Exception) { false }
    }

    fun availability(ctx: Context): Availability {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        val r = try { bm?.canAuthenticate(AUTHENTICATORS) } catch (_: Exception) { null }
        if (r == BiometricManager.BIOMETRIC_SUCCESS) return Availability.READY
        val km = ctx.getSystemService(KeyguardManager::class.java)
        return if (km != null && !km.isDeviceSecure) Availability.NO_SCREEN_LOCK else Availability.UNAVAILABLE
    }

    /**
     * Raises the system prompt. [done] runs once, on the main thread. Returns the signal that cancels it (null = the
     * prompt couldn't be built; [done] already ran with an Error).
     */
    fun authenticate(act: Activity, title: CharSequence, subtitle: CharSequence?, done: (Outcome) -> Unit): CancellationSignal? {
        val prompt = try {
            BiometricPrompt.Builder(act)
                .setTitle(title)
                .apply { if (subtitle != null) setSubtitle(subtitle) }
                .setAllowedAuthenticators(AUTHENTICATORS)
                .setConfirmationRequired(false)
                .build()
        } catch (e: Exception) {
            done(Outcome.Error(null)); return null
        }
        val cancel = CancellationSignal()
        var finished = false
        // The PIN / pattern screen is a separate activity: leaving for it must not count as a trip to the background.
        beginExcursion()
        try {
            prompt.authenticate(cancel, act.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (finished) return
                    finished = true; endExcursion(); done(Outcome.Success)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (finished) return
                    finished = true; endExcursion()
                    done(if (errorCode in QUIET_ERRORS) Outcome.Canceled else Outcome.Error(errString))
                }
                // One unrecognised finger: the system prompt stays up and says so itself.
                override fun onAuthenticationFailed() {}
            })
        } catch (e: Exception) {
            finished = true; endExcursion(); done(Outcome.Error(null)); return null
        }
        return cancel
    }

    /** Errors that are the user's own "not now": no message on our side. (No negative button: DEVICE_CREDENTIAL is allowed.) */
    private val QUIET_ERRORS = setOf(
        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
        BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
        BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT,
    )
}
