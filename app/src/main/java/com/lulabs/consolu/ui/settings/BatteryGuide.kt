package com.lulabs.consolu.ui.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.lulabs.consolu.R
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.BatteryHint
import com.lulabs.consolu.ui.hosts.HostSnacks
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceActivity
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * fix6 / RC4-03: the phone's battery rules and background sessions. With the default battery saver (HyperOS 「省電策略」)
 * the RC4 Xiaomi 14 lost its session ~5 s after the screen went off, and the app said nothing. Consolu 0.1 asks for no
 * extra permission (no REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, no WAKE_LOCK), so it guides instead:
 *  - Settings → Background connections → Battery: the state ([optimized]), the phone maker's path ([howTo]) and a tap
 *    that opens Consolu's App info page ([open]);
 *  - a one-shot snackbar on the Hosts / Sessions screen or the workspace after a session dropped while Consolu was
 *    away (screen off or another app), while it is still battery-optimized. When to show it: [BatteryHint] (pure,
 *    BatteryHintTest). At most once a day, never again after 「不再顯示」, never over a sheet or dialog, never takes focus
 *    or opens the keyboard.
 * [install] runs from BaseActivity.onCreate (once per process): activity start/stop (away / back), screen-off, and a
 * process-wide session listener (main thread).
 */
object BatteryGuide {
    private const val PREFS = "consolu_battery"
    private const val KEY_SHOWN = "hint_shown_at"
    private const val KEY_NEVER = "hint_never"

    private var installed = false
    private val started: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private var awayAt = 0L
    private var backAt = 0L
    private var screenOffAt = 0L
    private var recreating = false
    private val lastState = HashMap<String, SessionState>()
    private var pendingDrop = 0L
    private var pendingScreenOff = false
    private var front: WeakReference<BaseActivity>? = null

    // ------------------------------------------------------------------------------------------- state + system page
    /** Consolu is under the phone's battery optimization (not 「無限制」); false when the system can't say. */
    fun optimized(ctx: Context): Boolean = try {
        val pm = ctx.getSystemService(PowerManager::class.java)
        pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)
    } catch (_: Exception) { false }

    private fun oem() = BatteryHint.oem(Build.MANUFACTURER, Build.BRAND)

    /** The phone's own word for the exempt setting: 「無限制」 (Xiaomi, stock), 「不受限制」 (Samsung One UI). */
    fun unrestrictedLabel(ctx: Context): String = ctx.getString(when (oem()) {
        BatteryHint.Oem.XIAOMI -> R.string.cl_bat_unrestricted_xiaomi
        BatteryHint.Oem.SAMSUNG -> R.string.cl_bat_unrestricted_samsung
        BatteryHint.Oem.OTHER -> R.string.cl_bat_unrestricted
    })

    /** One line: App info → 省電策略 / 電池 → 無限制 / 不受限制, by phone maker. */
    fun howTo(ctx: Context): String {
        val xiaomi = oem() == BatteryHint.Oem.XIAOMI
        val line = ctx.getString(R.string.cl_bat_howto,
            ctx.getString(if (xiaomi) R.string.cl_bat_step_xiaomi else R.string.cl_bat_step_battery),
            unrestrictedLabel(ctx))
        // 0.3 (conn03 REQUEST a, RC11-X02): HyperOS also freezes apps without Autostart.
        return if (xiaomi) line + "\n" + ctx.getString(R.string.cn_bat_xiaomi_autostart) else line
    }

    /**
     * Open Consolu's App info page (every maker puts the battery choice there); falls back to the system's battery
     * optimization list. False = neither exists (a snack says so).
     */
    fun open(act: Activity): Boolean {
        val tries = listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", act.packageName, null)),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        for (i in tries) {
            try { act.startActivity(i); return true } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
        }
        return false
    }

    /** [open], or a snack on [act] when the phone has no such page. */
    fun openOrSay(act: BaseActivity) {
        if (!open(act)) act.stage.snack(act.getString(R.string.cl_bat_open_failed))
    }

    // ------------------------------------------------------------------------------------------------ hint tracking
    fun install(act: Activity) {
        if (installed) return
        installed = true
        val app = act.application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                val wasAway = started.isEmpty()
                started.add(a)
                if (wasAway && awayAt > 0 && !recreating) backAt = SystemClock.elapsedRealtime()
                recreating = false
            }
            override fun onActivityStopped(a: Activity) {
                started.remove(a)
                if (started.isEmpty()) {
                    // A screen rebuilt for a configuration change is not "away" (stop → start of its new instance).
                    if (a.isChangingConfigurations) recreating = true else awayAt = SystemClock.elapsedRealtime()
                }
            }
            override fun onActivityResumed(a: Activity) {
                if (a is MainActivity || a is WorkspaceActivity) { front = WeakReference(a as BaseActivity); tryShow() }
            }
            override fun onActivityPaused(a: Activity) { if (front?.get() === a) front = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        val off = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { screenOffAt = SystemClock.elapsedRealtime() }
        }
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(off, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(off, f)
        } catch (_: Exception) { } // no screen-off stamp: the hint says "in the background" instead
        val sm = Backend.sessions(act)
        for (s in sm.sessions()) lastState[s.id] = s.state
        sm.addListener(object : SessionListener {
            override fun onSessionsChanged(sessions: List<SessionInfo>) = sessionsChanged(sessions)
        })
    }

    private fun sessionsChanged(list: List<SessionInfo>) {
        val now = SystemClock.elapsedRealtime()
        val ids = HashSet<String>()
        for (s in list) {
            ids.add(s.id)
            val before = lastState.put(s.id, s.state)
            if (BatteryHint.isDrop(before, s.state, s.failure) && BatteryHint.droppedWhileAway(now, awayAt, backAt)) {
                pendingDrop = now
                pendingScreenOff = BatteryHint.screenWasOff(screenOffAt, awayAt, now)
            }
        }
        lastState.keys.retainAll(ids)
        if (pendingDrop > 0) tryShow()
    }

    /** Show the pending hint on the front Hosts / Sessions / workspace screen if [BatteryHint.shouldShow] agrees. */
    private fun tryShow() {
        if (pendingDrop <= 0) return
        val act = front?.get() ?: return
        if (act.isFinishing || act.isDestroyed) return
        val optimized = optimized(act)
        val p = act.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val never = p.getBoolean(KEY_NEVER, false)
        val shownAt = p.getLong(KEY_SHOWN, 0L)
        val now = System.currentTimeMillis()
        if (!BatteryHint.stillWanted(optimized, now, shownAt, never)) { pendingDrop = 0; return } // exempt / 不再顯示 / today
        // A sheet or dialog in the way (e.g. a password prompt for the reconnect): wait for the next resume / change.
        if (!BatteryHint.shouldShow(optimized, pendingDrop, now, shownAt, never, true, act.stage.hasOverlay())) return
        pendingDrop = 0
        p.edit().putLong(KEY_SHOWN, now).apply()
        val msg = act.getString(if (pendingScreenOff) R.string.cl_bat_hint_screen_off else R.string.cl_bat_hint_background,
            unrestrictedLabel(act))
        val settings = act.getString(R.string.cl_bat_hint_open)
        val dismiss = act.getString(R.string.cl_bat_hint_never)
        val never2 = { p.edit().putBoolean(KEY_NEVER, true).apply() }
        if (act is MainActivity) {
            // Via HostSnacks: the Hosts tab's "New host" FAB hides under it (RC3-12).
            HostSnacks.show(act, msg, settings, onAction = { openOrSay(act) }, action2 = dismiss, onAction2 = never2)
        } else {
            act.stage.snack(msg, settings, HostSnacks.ACTION_MS, onAction = { openOrSay(act) }, action2 = dismiss, onAction2 = never2)
        }
    }
}
