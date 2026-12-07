package com.lulabs.consolu.term;

import java.util.Locale;

/**
 * Lu Labs (Consolu, ux-fix L1): the in-app language choice (Settings → Language) and its BCP 47 tag, as pure Java so
 * the mapping is JVM-tested (AppLanguageTest). The Settings screen turns {@link #tagFor} into a LocaleList for
 * {@code LocaleManager.setApplicationLocales} (API 33+; the system persists it) and reads the current choice back with
 * {@link #choiceForTags} from {@code getApplicationLocales().toLanguageTags()}.
 * <p>
 * Offered: System default (empty list), English ("en"), 繁體中文 ("zh-TW") — the same set as res/xml/core_locales_config.
 */
public final class AppLanguage {
    public static final int SYSTEM = 0, ENGLISH = 1, ZH_TW = 2;
    /** In the order the Settings sheet lists them. */
    public static final int[] CHOICES = {SYSTEM, ENGLISH, ZH_TW};

    private AppLanguage() {
    }

    /** Language tags for {@code LocaleList.forLanguageTags}; "" = follow the system. */
    public static String tagFor(int choice) {
        switch (choice) {
            case ENGLISH:
                return "en";
            case ZH_TW:
                return "zh-TW";
            default:
                return "";
        }
    }

    /**
     * The choice a comma-separated tag list (e.g. {@code LocaleList.toLanguageTags()}) stands for, judged by its first
     * tag: empty → System default; en, en-US, en-GB… → English; zh-TW, zh-Hant, zh-Hant-TW, zh-HK, zh-MO → 繁體中文.
     * Anything else (a tag set elsewhere, e.g. zh-CN from adb) → System default, since the app has no such strings.
     */
    public static int choiceForTags(String tags) {
        if (tags == null) return SYSTEM;
        String first = tags.split(",", 2)[0].trim().replace('_', '-').toLowerCase(Locale.ROOT);
        if (first.isEmpty() || first.equals("und")) return SYSTEM;
        if (first.equals("en") || first.startsWith("en-")) return ENGLISH;
        if (first.equals("zh-tw") || first.equals("zh-hk") || first.equals("zh-mo") || first.startsWith("zh-hant")
            || first.startsWith("zh-tw-")) {
            return ZH_TW;
        }
        return SYSTEM;
    }

    /** Resource name of the label shown for a choice (term_strings.xml). */
    public static String labelRes(int choice) {
        switch (choice) {
            case ENGLISH:
                return "term_lang_en";
            case ZH_TW:
                return "term_lang_zh_tw";
            default:
                return "term_lang_system";
        }
    }
}
