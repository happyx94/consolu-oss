package com.lulabs.consolu.ui.common

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.data.AppStores

/** UI-only preferences (not user data; never leave the phone). Lane ui. */
class UiPrefs private constructor(private val p: SharedPreferences) {
    var swipeTipSeen: Boolean
        get() = p.getBoolean("swipe_tip_seen", false)
        set(v) { p.edit().putBoolean("swipe_tip_seen", v).apply() }

    /** 0 = recent, 1 = name, 2 = added. */
    var sortOrder: Int
        get() = p.getInt("sort", 0)
        set(v) { p.edit().putInt("sort", v).apply() }

    /**
     * "Keep screen on" now lives in app-core's `Settings.keepScreenOn` (lane ui-wire, Nov 11 2026). Earlier test builds
     * kept it here under [KEY_SCREEN_ON]: an explicit value is copied into Settings once, then the key is removed so
     * UiPrefs never answers for it again. Absent key = nothing to move (both defaults are true). Run from Backend.init.
     */
    fun migrateKeepScreenOn(stores: AppStores) {
        if (!p.contains(KEY_SCREEN_ON)) return
        val v = try { p.getBoolean(KEY_SCREEN_ON, true) } catch (_: ClassCastException) { true }
        if (stores.settings.get().keepScreenOn != v) stores.settings.update { it.copy(keepScreenOn = v) }
        p.edit().remove(KEY_SCREEN_ON).apply()
    }

    /** Last UiModeManager mode we applied (-1 = none) so onCreate doesn't re-apply it every time. */
    var appliedNightMode: Int
        get() = p.getInt("applied_night_mode", -1)
        set(v) { p.edit().putInt("applied_night_mode", v).apply() }

    /** "Sessions keep running when you leave" shown once on the first exit from a workspace. */
    var keptAliveTipSeen: Boolean
        get() = p.getBoolean("kept_alive_tip_seen", false)
        set(v) { p.edit().putBoolean("kept_alive_tip_seen", v).apply() }

    /**
     * Notification permission ask (security review SHOULD-01), asked once on the first connect: "" = never asked,
     * then "asked" (rationale shown), "not_now" (declined our rationale), "granted" / "denied" (the system answer).
     * Any non-empty value = never ask again; the Sessions screen stays the control.
     */
    var notifAsk: String
        get() = p.getString("notif_ask", "") ?: ""
        set(v) { p.edit().putString("notif_ask", v).apply() }

    var themeSeeded: Boolean
        get() = p.getBoolean("theme_seeded", false)
        set(v) { p.edit().putBoolean("theme_seeded", v).apply() }

    companion object {
        private const val KEY_SCREEN_ON = "keep_screen_on"
        @Volatile private var inst: UiPrefs? = null
        fun get(ctx: Context): UiPrefs = inst ?: synchronized(this) {
            inst ?: UiPrefs(ctx.applicationContext.getSharedPreferences("consolu_ui", Context.MODE_PRIVATE)).also { inst = it }
        }
    }
}

/** App theme = Settings.theme, applied through UiModeManager (API 31+, persists per app; activities recreate on change). */
object ThemeApply {
    fun mode(t: Theme): Int = when (t) {
        Theme.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        Theme.DARK -> UiModeManager.MODE_NIGHT_YES
        Theme.LIGHT -> UiModeManager.MODE_NIGHT_NO
    }

    fun apply(act: Activity) {
        val stores = AppStores.get(act)
        val prefs = UiPrefs.get(act)
        // First run: dark is Consolu's default look (DESIGN §3); seeded once, then the user's choice rules.
        if (!prefs.themeSeeded) {
            prefs.themeSeeded = true
            if (stores.settings.get().theme == Theme.SYSTEM) stores.settings.update { it.copy(theme = Theme.DARK) }
        }
        set(act, stores.settings.get().theme)
    }

    fun set(ctx: Context, t: Theme) {
        val um = ctx.getSystemService(UiModeManager::class.java) ?: return
        val want = mode(t)
        val prefs = UiPrefs.get(ctx)
        if (prefs.appliedNightMode == want) return
        try { um.setApplicationNightMode(want); prefs.appliedNightMode = want } catch (_: Exception) { }
    }
}
