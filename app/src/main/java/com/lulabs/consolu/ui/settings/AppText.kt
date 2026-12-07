package com.lulabs.consolu.ui.settings

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList

/**
 * Lu Labs (Consolu 1.2.11, lane fix67 / C44-B): app text that is written by code living OUTSIDE a screen — the
 * terminal's "reconnected" divider (written by the process-wide session store when a reconnect hands it a new
 * transport, whether or not a workspace screen exists at that moment), key-install and Files channel errors built
 * from the application context — is looked up HERE, at the moment it is written, in the app's current language
 * ([AppLocaleRule]: per-app language on API 33+, the in-app choice on 31–32, else the system's).
 *
 * Why (1.2.8 fix61 → 1.2.11): fix61 copied the divider into a static string on every workspace onCreate. A reconnect
 * that happens after a Settings language switch but before any workspace is created again (the session drops while
 * Hosts or Settings is in front, or the workspace sits behind them and hasn't been relaunched yet) wrote the
 * PREVIOUS language. On API 31–32 the application context never carries the in-app language at all, so the
 * application-context strings stayed in the system language there.
 */
object AppText {
    /**
     * rev-vc58 NIT-3b (C44-C): the cache is ONE immutable (tags, context) pair behind one volatile, so two threads
     * (the key-import error is resolved on the io pool) can never leave a mismatched tags → context pair behind.
     */
    private class Cached(val tags: String, val ctx: Context)
    @Volatile private var cache: Cached? = null

    /** Language tags app text must use right now (never cached: the choice can change at any time). */
    fun currentTags(ctx: Context): String {
        val app = ctx.applicationContext ?: ctx
        val sdk = Build.VERSION.SDK_INT
        val perApp = if (sdk >= 33) {
            try { app.getSystemService(LocaleManager::class.java)?.applicationLocales?.toLanguageTags() } catch (_: RuntimeException) { null }
        } else null
        val stored = if (sdk < 33) LanguagePrefs.storedTag(app) else null
        val system = Resources.getSystem().configuration.locales.toLanguageTags()
        return AppLocaleRule.tags(sdk, perApp, stored, system)
    }

    /** The application context with [currentTags] as its locales (one configuration context per language set). */
    fun context(ctx: Context): Context {
        val app = ctx.applicationContext ?: ctx
        val tags = currentTags(app)
        if (tags.isEmpty()) return app
        val hit = cache
        if (hit != null && hit.tags == tags) return hit.ctx
        return try {
            val c = Configuration(app.resources.configuration)
            c.setLocales(LocaleList.forLanguageTags(tags))
            val made = app.createConfigurationContext(c)
            cache = Cached(tags, made)
            made
        } catch (_: RuntimeException) { app }
    }

    /** A string resource in the current app language. */
    fun get(ctx: Context, id: Int): String = context(ctx).getString(id)

    /** A formatted string resource in the current app language. */
    fun get(ctx: Context, id: Int, vararg args: Any?): String = context(ctx).getString(id, *args)

    /** A string looked up by resource NAME (the term package has no R class), or [fallback]. */
    fun byName(ctx: Context, name: String, fallback: String): String {
        val c = context(ctx)
        return try {
            val id = c.resources.getIdentifier(name, "string", c.packageName)
            if (id == 0) fallback else c.getString(id)
        } catch (_: RuntimeException) { fallback }
    }
}
