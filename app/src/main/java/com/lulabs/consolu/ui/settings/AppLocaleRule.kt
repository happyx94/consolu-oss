package com.lulabs.consolu.ui.settings

/**
 * Lu Labs (Consolu 1.2.11, lane fix67 / C44-B): which language app text written OUTSIDE a screen must use right now —
 * pure (no android.*), so test/jvm/fix67 runs it on a plain JVM. [AppText] feeds it the live inputs.
 *
 * - API 33+: the system's per-app language ([perAppTags] = LocaleManager.applicationLocales.toLanguageTags());
 * - API 31–32: the in-app choice stored by [LanguagePrefs] ([storedTag], "" = System default);
 * - nothing chosen (or blank) → the system's languages ([systemTags]).
 */
internal object AppLocaleRule {
    fun tags(sdk: Int, perAppTags: String?, storedTag: String?, systemTags: String): String {
        val chosen = (if (sdk >= 33) perAppTags else storedTag)?.trim().orEmpty()
        return if (chosen.isEmpty() || chosen == "und") systemTags.trim() else chosen
    }

    /**
     * 1.2.11 rev-vc58 SHOULD-1 (C44-C): whether texts that come in an en + zhTW pair from pure core code (key-import
     * errors) use the 繁體 one. [resolvedMarker] = the `fx67_text_lang` resource read through [AppText] ("zh-TW" only when
     * the app's resources resolve to values-zh-rTW right now), never Locale.getDefault() (on API 31–32 the in-app choice
     * never changes it, and any zh-* system, e.g. zh-CN with an English UI, used to count as 繁體).
     */
    fun pairUsesZhTw(resolvedMarker: String?): Boolean = resolvedMarker?.trim() == "zh-TW"

    /**
     * 1.2.13 fix69 (C46-B, rev-vc59 SHOULD-1): the locale tag dates and times are formatted in, so they match the language
     * the screen's text resolves to ([resolvedMarker] = fx67_text_lang, "en" or "zh-TW") instead of the phone's first
     * locale ([firstTag] = configuration.locales[0].toLanguageTag()). A zh-CN phone shows Consolu in English (no zh-CN
     * resources), and `DateFormat…(locales[0])` wrote 「2026年11月20日」 inside it.
     *  - marker zh-TW: keep [firstTag] when it is itself a Traditional-Chinese tag (zh-HK / zh-MO / zh-Hant-*: their own
     *    date shapes), else "zh-TW".
     *  - otherwise English: keep [firstTag] when it is an English tag (en-GB keeps "20 Nov 2026"), else "en-US".
     */
    fun dateLocaleTag(resolvedMarker: String?, firstTag: String?): String {
        val first = firstTag?.trim().orEmpty().replace('_', '-')
        val p = first.split('-')
        return if (pairUsesZhTw(resolvedMarker)) {
            val hant = p[0].equals("zh", true) && p.drop(1).any { it == "Hant" || it == "TW" || it == "HK" || it == "MO" } &&
                p.drop(1).none { it == "Hans" || it == "CN" || it == "SG" }
            if (hant) first else "zh-TW"
        } else {
            if (p[0].equals("en", true)) first else "en-US"
        }
    }

    /**
     * 1.2.14 fix70 (C47-B, rev-vc60 SHOULD-1): whether a quantity string ("1 host" / "5 hosts") must be read through a
     * resources twin set to [textTag] (= [dateLocaleTag] of the marker) instead of the screen's own resources. Android
     * picks the plural category ("one" / "other") from the configuration's FIRST locale ([firstTag]), not from the
     * folder the text came from: on a zh-CN-only phone (English UI, no zh-CN resources) the zh rule has only "other", so
     * English read "1 hosts" / "1 minutes ago". Wrap whenever the two tags differ (case and '_' / '-' ignored); when they
     * are equal the screen's resources already use the right rule (no allocation on the common path).
     */
    fun pluralNeedsWrap(firstTag: String?, textTag: String?): Boolean {
        fun norm(t: String?) = t?.trim().orEmpty().replace('_', '-').lowercase()
        val t = norm(textTag)
        return t.isNotEmpty() && norm(firstTag) != t
    }

    /**
     * 1.2.14 (rev-vc60 NIT-2): the date-time skeleton of the editor's draft stamp — the time today ("hm"), the month and
     * day within this year ("MMMdhm"), and the year too for an older draft ("yMMMdhm").
     */
    fun dayTimeSkeleton(today: Boolean, sameYear: Boolean): String = when {
        today -> "hm"
        sameYear -> "MMMdhm"
        else -> "yMMMdhm"
    }

    /** 1.2.13 fix69: one relative-time bucket (the Recent sheet, the editor's backups list). */
    enum class RelKind { JUST_NOW, MINUTES, HOURS, DAYS, DATE }
    data class RelTime(val kind: RelKind, val amount: Int)

    /**
     * 1.2.13 fix69 (C46-B): the app's own stand-in for DateUtils.getRelativeTimeSpanString(at, now, MINUTE_IN_MILLIS),
     * which builds its text from the SYSTEM resources + Locale.getDefault() (「5分钟前」 in an English screen on a zh-CN
     * phone; English in a 繁體 screen on an English phone after an in-app switch on API 31–32). DateUtils-like buckets
     * (1.2.14 rev-vc60 NIT-1: days are 24-hour blocks, not calendar days, and a future time says Just now):
     * under a minute (or a time in the future, after the clock moved back) → JUST_NOW (RecentRules.JUST_NOW_MS, RC14-E03);
     * under an hour → minutes; under a day → hours; under 7 days → days; else the date ([RelKind.DATE]).
     */
    fun relTime(atMs: Long, nowMs: Long): RelTime {
        val d = nowMs - atMs
        return when {
            d < 60_000L -> RelTime(RelKind.JUST_NOW, 0)
            d < 3_600_000L -> RelTime(RelKind.MINUTES, (d / 60_000L).toInt())
            d < 86_400_000L -> RelTime(RelKind.HOURS, (d / 3_600_000L).toInt())
            d < 7 * 86_400_000L -> RelTime(RelKind.DAYS, (d / 86_400_000L).toInt())
            else -> RelTime(RelKind.DATE, 0)
        }
    }
}
