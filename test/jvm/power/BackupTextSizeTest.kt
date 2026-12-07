package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.DisplayPrefsPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0 (lane settings10, P-1): the Text size choice in the settings backup — `"text_size"` inside the existing "settings"
 * object, additive (v stays 1), written / read only with a [DisplayPrefsPort], applied together with the settings block,
 * and on a merge only while this phone's own choice is still Follow system. An old (0.5) file changes nothing; an unknown
 * or non-string value is ignored without making the backup unreadable.
 */
class BackupTextSizeTest : PowerTempDir() {
    /** JVM stand-in for ui/settings/TextSizeBackup (kit10's TextSizePrefs on the phone). */
    class FakeDisplay(var value: String = "FOLLOW", private val failSet: Boolean = false, private val failGet: Boolean = false) : DisplayPrefsPort {
        var sets = 0
        override fun textSize(): String { if (failGet) throw IllegalStateException("get"); return value }
        override fun setTextSize(name: String) { sets++; if (failSet) throw IllegalStateException("set"); value = name }
    }

    /** A phone whose BackupIo has a Text size port (PowerStores' io has none = the 0.5 behaviour). */
    private class Phone(dir: File, notifier: com.lulabs.consolu.data.Notifier, val display: FakeDisplay) {
        val s = PowerStores(dir, notifier)
        val io = BackupIo(hosts = s.hosts, keys = s.keys, knownHosts = s.knownHosts, settings = s.settings, cfIdentities = s.cfIdentities,
            snippets = s.snippets, vault = s.vault, appVersion = "1.0.0-test", display = display)
    }

    private fun phone(name: String, size: String = "FOLLOW", failSet: Boolean = false, failGet: Boolean = false) =
        Phone(File(dir, name), direct, FakeDisplay(size, failSet, failGet))

    private fun json(b: ByteArray) = String(b, Charsets.UTF_8)
    private val key = Regex("\"text_size\"\\s*:\\s*\"([A-Z]+)\"")

    @Test fun noPortWritesNoKey() {
        val a = PowerStores(File(dir, "a"), direct)
        assertFalse(json(a.io.export(includeSecrets = false)).contains("text_size"))
    }

    @Test fun portWritesTheChoiceInsideSettings() {
        val a = phone("a", "LARGEST")
        val out = json(a.io.export(includeSecrets = false))
        assertEquals("LARGEST", key.find(out)?.groupValues?.get(1))
        // Inside "settings", next to ModelJson's fields (not a new top-level block).
        val settingsAt = out.indexOf("\"settings\"")
        assertTrue(settingsAt >= 0 && out.indexOf("\"text_size\"") > settingsAt)
        assertTrue(out.contains("\"v\":1") || out.contains("\"v\": 1"))
    }

    @Test fun portThatThrowsOnReadLeavesTheKeyOut() {
        val a = phone("a", "LARGE", failGet = true)
        assertFalse(json(a.io.export(includeSecrets = false)).contains("text_size"))
    }

    @Test fun replaceSetsIt() {
        val a = phone("a", "LARGEST")
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b", "LARGE")
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals("LARGEST", b.display.value)
    }

    @Test fun mergeOntoFollowSetsIt() {
        val a = phone("a", "LARGE")
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b", "FOLLOW")
        val res = b.io.apply(payload, replaceExisting = false)
        assertTrue(res.settingsApplied)
        assertEquals("LARGE", b.display.value)
    }

    @Test fun mergeKeepsAChosenLocalSize() {
        val a = phone("a", "LARGEST")
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b", "LARGE")
        val res = b.io.apply(payload, replaceExisting = false)
        assertTrue(res.settingsApplied) // the rest of the (untouched) settings still restores
        assertEquals("LARGE", b.display.value)
        assertEquals(0, b.display.sets)
    }

    @Test fun mergeOntoTouchedSettingsSkipsTheWholeBlock() {
        val a = phone("a", "LARGEST")
        a.s.settings.update { Settings(theme = Theme.DARK) }
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b", "FOLLOW")
        b.s.settings.update { Settings(theme = Theme.LIGHT) }
        val res = b.io.apply(payload, replaceExisting = false)
        assertFalse(res.settingsApplied)
        assertEquals("FOLLOW", b.display.value)
        assertEquals(Theme.LIGHT, b.s.settings.get().theme)
    }

    @Test fun oldBackupWithoutTheKeyChangesNothing() {
        val old = PowerStores(File(dir, "old"), direct) // 0.5-shaped payload: no port, no key
        old.settings.update { Settings(theme = Theme.DARK) }
        val payload = old.io.export(includeSecrets = false)
        val b = phone("b", "LARGE")
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals(Theme.DARK, b.s.settings.get().theme)
        assertEquals("LARGE", b.display.value)
        assertEquals(0, b.display.sets)
    }

    @Test fun newBackupStillReadsOnAPhoneWithoutAPort() {
        // A 1.0 file restored by a reader without the port (= 0.5's BackupIo): the key is simply ignored.
        val a = phone("a", "LARGEST")
        a.s.settings.update { Settings(theme = Theme.DARK) }
        val payload = a.io.export(includeSecrets = false)
        val b = PowerStores(File(dir, "b"), direct)
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals(Theme.DARK, b.settings.get().theme)
    }

    @Test fun unknownValueIsIgnored() {
        val a = phone("a", "LARGEST")
        val payload = json(a.io.export(includeSecrets = false)).replace("\"LARGEST\"", "\"HUGE\"").toByteArray(Charsets.UTF_8)
        val b = phone("b", "LARGE")
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals("LARGE", b.display.value)
        assertEquals(0, b.display.sets)
    }

    @Test fun nonStringValueIsIgnoredAndTheRestRestores() {
        val a = phone("a", "LARGEST")
        a.s.settings.update { Settings(theme = Theme.DARK) }
        val payload = key.replace(json(a.io.export(includeSecrets = false)), "\"text_size\":2").toByteArray(Charsets.UTF_8)
        assertTrue(json(payload).contains("\"text_size\":2"))
        val b = phone("b", "LARGE")
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals(Theme.DARK, b.s.settings.get().theme)
        assertEquals("LARGE", b.display.value)
    }

    @Test fun portThatThrowsOnSetCostsOnlyTheTextSize() {
        val a = phone("a", "LARGEST")
        a.s.settings.update { Settings(theme = Theme.DARK) }
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b", "FOLLOW", failSet = true)
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        assertEquals(Theme.DARK, b.s.settings.get().theme)
        assertEquals(1, b.display.sets)
        assertEquals("FOLLOW", b.display.value)
    }

    @Test fun acceptedNamesAreTheThreeSizes() {
        assertEquals(listOf("FOLLOW", "LARGE", "LARGEST"), BackupIo.TEXT_SIZES)
    }
}
