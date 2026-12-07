package com.lulabs.consolu.term;

import junit.framework.TestCase;

/** Lu Labs (Consolu, lane ux-fix L1): Settings → Language choice ↔ BCP 47 tags (LocaleList.forLanguageTags input). */
public class AppLanguageTest extends TestCase {

    public void testTagsForChoices() {
        assertEquals("", AppLanguage.tagFor(AppLanguage.SYSTEM));
        assertEquals("en", AppLanguage.tagFor(AppLanguage.ENGLISH));
        assertEquals("zh-TW", AppLanguage.tagFor(AppLanguage.ZH_TW));
        assertEquals("", AppLanguage.tagFor(99));
        assertEquals(3, AppLanguage.CHOICES.length);
        assertEquals(AppLanguage.SYSTEM, AppLanguage.CHOICES[0]);
    }

    public void testRoundTrip() {
        for (int c : AppLanguage.CHOICES) assertEquals(c, AppLanguage.choiceForTags(AppLanguage.tagFor(c)));
    }

    public void testChoiceForSystemTags() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.choiceForTags(null));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.choiceForTags(""));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.choiceForTags("und"));
        assertEquals(AppLanguage.ENGLISH, AppLanguage.choiceForTags("en-US"));
        assertEquals(AppLanguage.ENGLISH, AppLanguage.choiceForTags("en_GB,zh-TW"));
        assertEquals(AppLanguage.ZH_TW, AppLanguage.choiceForTags("zh-TW,en"));
        assertEquals(AppLanguage.ZH_TW, AppLanguage.choiceForTags("zh-Hant-TW"));
        assertEquals(AppLanguage.ZH_TW, AppLanguage.choiceForTags("zh-Hant"));
        assertEquals(AppLanguage.ZH_TW, AppLanguage.choiceForTags("zh-HK"));
        assertEquals("Simplified Chinese has no strings here", AppLanguage.SYSTEM, AppLanguage.choiceForTags("zh-CN"));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.choiceForTags("ja-JP"));
    }

    public void testLabelResources() {
        assertEquals("term_lang_system", AppLanguage.labelRes(AppLanguage.SYSTEM));
        assertEquals("term_lang_en", AppLanguage.labelRes(AppLanguage.ENGLISH));
        assertEquals("term_lang_zh_tw", AppLanguage.labelRes(AppLanguage.ZH_TW));
    }
}
