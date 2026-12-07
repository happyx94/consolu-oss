package com.lulabs.consolu.files10test

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * files10 (1.0): the lane's string rules, checked on the real res files (-Dfiles10.root = repo root):
 * EN / zh-TW key parity of p10f_strings, the zh fl_new_in stray space (「位於 最上層資料夾」), zh joins with 「，」.
 */
class StringsTest {
    private val res = File(System.getProperty("files10.root") ?: ".", "app/src/main/res")

    private fun strings(rel: String): Map<String, String> {
        val f = File(res, rel)
        assertTrue("missing $f", f.isFile)
        val m = LinkedHashMap<String, String>()
        Regex("<string name=\"([a-z0-9_]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(f.readText())
            .forEach { m[it.groupValues[1]] = it.groupValues[2] }
        return m
    }

    @Test fun p10fKeysMatchInBothLanguages() {
        val en = strings("values/p10f_strings.xml"); val zh = strings("values-zh-rTW/p10f_strings.xml")
        assertTrue(en.isNotEmpty())
        assertEquals(en.keys, zh.keys)
        for ((k, v) in en) assertEquals("placeholders of $k", Regex("%\\d\\$[sd]").findAll(v).map { it.value }.toSet(),
            Regex("%\\d\\$[sd]").findAll(zh.getValue(k)).map { it.value }.toSet())
    }

    @Test fun zhNewInHasNoStraySpace() {
        val v = strings("values-zh-rTW/files_strings.xml").getValue("fl_new_in")
        assertEquals("位於：%1\$s", v)
    }

    @Test fun zhJoinsUseTheFullWidthComma() {
        assertEquals(", ", strings("values/strings.xml").getValue("cl_a11y_join").replace("\"", ""))
        assertEquals("，", strings("values-zh-rTW/strings.xml").getValue("cl_a11y_join").replace("\"", ""))
        val zh = strings("values-zh-rTW/p10f_strings.xml")
        for ((k, v) in zh) assertFalse("ASCII join in $k", v.contains(", "))
        assertTrue(zh.getValue("p10f_selected_of").contains("，"))
    }
}
