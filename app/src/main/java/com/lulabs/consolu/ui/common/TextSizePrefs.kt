package com.lulabs.consolu.ui.common

import android.content.Context

/**
 * Lu Labs (Consolu 1.0, P-1, lane kit10): the in-app **Text size** choice (Settings › Appearance › Text size,
 * 「文字大小」: Follow system 「跟隨系統」 / Large 「大」 1.3× / Largest 「最大」 2.0×) and how it is applied.
 *
 * - Stored in the app's private SharedPreferences [PREFS] (allowBackup is false, so it never leaves the phone), by enum
 *   NAME (reordering the enum can't change a saved choice; an unknown value reads as [Size.FOLLOW]).
 * - Read once per process and cached; [set] updates the cache, persists, and bumps [generation] when the value changes.
 * - Applied by [BaseActivity.attachBaseContext] as `Configuration.fontScale = effectiveScale(system fontScale)` in the
 *   one override it already makes for the locale + forced night mode: never smaller than the system's scale.
 * - Open screens notice a change on resume ([generation] differs from the one they were built under) and recreate
 *   themselves (BaseActivity, same pattern as LanguagePrefs.generation). The Settings screen recreates itself after
 *   calling [set] (settings10).
 * - Not covered (named, P-1): the terminal's own text (its own size setting, term10), the editor/diff PAGE text
 *   (SealedWebView pins textZoom = 100), app-context UI and system notifications (system-rendered, system scale).
 *
 * The public API (Size, get, set, effectiveScale, generation) is a cross-lane contract (BUILD_BRIEF_1.0 P-1): members may
 * be added, these never change.
 */
object TextSizePrefs {
    /** [scale] is the minimum font scale the choice asks for; FOLLOW (1.0) means "whatever the system says". */
    enum class Size(val scale: Float) { FOLLOW(1.0f), LARGE(1.3f), LARGEST(2.0f) }

    internal const val PREFS = "consolu_text_size"
    internal const val KEY = "size"

    /** Process cache (null = not read yet). */
    @Volatile private var cached: Size? = null

    /** Bumped by [set] on every change in this process; a BaseActivity built under an older value recreates on resume. */
    @Volatile private var gen = 0

    /** The saved choice (cached after the first read in this process). */
    fun get(ctx: Context): Size {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val v = try {
                ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            } catch (_: Exception) { null }
            val s = parse(v)
            cached = s
            return s
        }
    }

    /**
     * Saves [size] and applies it: the cache is updated at once and [generation] is bumped when the value changed, so
     * every open screen recreates itself on its next resume. The caller (Settings) recreates itself. Setting the value
     * it already has changes nothing (no generation bump, no recreate of other screens).
     */
    fun set(ctx: Context, size: Size) {
        synchronized(this) {
            val before = get(ctx)
            try {
                ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, size.name).apply()
            } catch (_: Exception) { }
            cached = size
            if (before != size) gen++
        }
    }

    /**
     * The font scale a screen uses: `max(systemScale, get(ctx).scale)` — never smaller than the system's. FOLLOW is
     * exactly the system's scale, also below 1.0 (a phone set to Small text stays Small: "Follow system" never raises it).
     */
    fun effectiveScale(ctx: Context, systemScale: Float): Float = effective(systemScale, get(ctx))

    /** The generation this process is at; compare with the value captured when a screen was built. */
    @Suppress("UNUSED_PARAMETER")
    fun generation(ctx: Context): Int = gen

    // ------------------------------------------------------------------------------------------- pure helpers (JVM tests)

    /**
     * `max(systemScale, size.scale)`. A system scale that isn't a positive finite number (0 = "undefined" in a
     * Configuration, NaN) counts as 1.0, so the result is always a usable, positive, finite scale. (KitRules, JVM-tested.)
     */
    fun effective(systemScale: Float, size: Size): Float = KitRules.effectiveScale(systemScale, floor(size))

    /**
     * The fontScale BaseActivity puts in its override Configuration, or null when the system scale already meets the
     * choice (the override then leaves fontScale undefined, so the screen keeps following the system's own value).
     */
    fun overrideScale(systemScale: Float, size: Size): Float? = KitRules.overrideScale(systemScale, floor(size))

    /** The minimum scale a choice imposes: none for FOLLOW (KitRules.NO_FLOOR), else [Size.scale]. */
    fun floor(size: Size): Float = if (size == Size.FOLLOW) KitRules.NO_FLOOR else size.scale

    /** Saved string → Size (null / unknown → FOLLOW). */
    fun parse(v: String?): Size = Size.values().firstOrNull { it.name == v } ?: Size.FOLLOW
}
