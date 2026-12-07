package com.lulabs.consolu.ui.settings

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import com.lulabs.consolu.term.AppLanguage
import java.util.Locale

/**
 * Lu Labs (Consolu, ux-fix L1): where the in-app language choice lives and how it is applied.
 *
 * - API 33+: the system's per-app language ([LocaleManager.setApplicationLocales]). The system persists it, applies it
 *   to every component (activities, the session service's notification) and recreates the open activities itself.
 * - API 31–32 (no per-app language in the system): the choice is stored here and every [BaseActivity] applies it as a
 *   configuration override in attachBaseContext ([overrideFor]). Activities behind Settings notice the change through
 *   [generation] when they resume and recreate themselves. 1.2.11 fix67: text written outside a screen (the session
 *   notification, the terminal's reconnect divider, application-context errors) goes through [AppText], which applies
 *   the stored choice there too.
 */
object LanguagePrefs {
    private const val PREFS = "consolu_app_language"
    private const val KEY = "choice"

    /** Bumped on every change in this process; a BaseActivity that was created under an older value recreates. */
    @Volatile
    var generation = 0
        private set

    fun current(ctx: Context): Int {
        if (Build.VERSION.SDK_INT >= 33) {
            val lm = ctx.getSystemService(LocaleManager::class.java) ?: return AppLanguage.SYSTEM
            return AppLanguage.choiceForTags(lm.applicationLocales.toLanguageTags())
        }
        return stored(ctx)
    }

    /** Applies [choice] at once. API 33+: the system recreates every activity. 31–32: the caller recreates itself. */
    fun set(ctx: Context, choice: Int) {
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.getSystemService(LocaleManager::class.java)?.applicationLocales =
                LocaleList.forLanguageTags(AppLanguage.tagFor(choice))
        } else {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, choice).apply()
            generation++
        }
    }

    /** 1.2.11 fix67: the stored in-app choice as a language tag ("" = System default; API 31–32 path, see [AppText]). */
    fun storedTag(ctx: Context): String = AppLanguage.tagFor(stored(ctx))

    private fun stored(ctx: Context): Int {
        val v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, AppLanguage.SYSTEM)
        return if (v == AppLanguage.ENGLISH || v == AppLanguage.ZH_TW) v else AppLanguage.SYSTEM
    }

    /**
     * API 31–32 only: the locale override for an activity's base context, or null (API 33+, or System default).
     * Merged by BaseActivity into its single applyOverrideConfiguration call.
     */
    fun overrideFor(base: Context): Locale? {
        if (Build.VERSION.SDK_INT >= 33) return null
        val tag = AppLanguage.tagFor(stored(base))
        return if (tag.isEmpty()) null else Locale.forLanguageTag(tag)
    }

    /** Sets [locale] (and its layout direction) on [c]. */
    fun applyTo(c: Configuration, locale: Locale) {
        c.setLocales(LocaleList(locale))
        c.setLayoutDirection(locale)
    }
}
