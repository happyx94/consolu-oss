package com.lulabs.consolu.ui.settings

import android.content.Context
import android.content.res.Configuration
import com.lulabs.consolu.term.TermColourMode

/**
 * Lu Labs (Consolu 0.2, lane term-polish): where Settings → Terminal → Colours lives (Match app / Dark / Light;
 * [TermColourMode], default Match app). Kept in its own SharedPreferences file: the app-core Settings model is another
 * lane's, and the workspace reads this in attachBaseContext, before any store is up.
 *
 * The workspace resolves it once per creation ([workspaceDark]) and recreates itself when the resolved value changes
 * ([generation] for a change made in Settings in this process; the app theme flipping for Match app).
 */
object TermColoursPrefs {
    private const val PREFS = "consolu_term_colours"
    private const val KEY = "mode"

    /** Bumped on every change in this process; a workspace built under an older value re-checks when it resumes. */
    @Volatile
    var generation = 0
        private set

    fun get(ctx: Context): String =
        TermColourMode.parse(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    fun set(ctx: Context, mode: String) {
        val m = TermColourMode.parse(mode)
        if (m == get(ctx)) return
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, m).apply()
        generation++
    }

    /**
     * The app's resolved theme is dark. [base] = an activity's base context before any override (its configuration
     * carries the per-app night mode UiModeManager applied), else the application's.
     */
    fun appNight(base: Context): Boolean =
        (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Whether the workspace (terminal + its chrome) is dark for the stored choice, read from [base]. */
    fun workspaceDark(base: Context): Boolean = TermColourMode.isDark(get(base), appNight(base))
}
