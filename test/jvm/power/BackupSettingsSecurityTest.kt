package com.lulabs.consolu.power

import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P-9 (C08 13:40, from ui04-sec): restoring a backup never changes this phone's own security settings — appLock,
 * lockAfterSec, hideInRecents (FLAG_SECURE) — even with replaceExisting; everything else in Settings is restored.
 */
class BackupSettingsSecurityTest : PowerTempDir() {
    private fun phone(name: String) = PowerStores(File(dir, name), direct)

    private val lockedA = Settings(theme = Theme.DARK, terminalFontSizeSp = 18f, appLock = true, lockAfterSec = 0, hideInRecents = true)

    @Test fun pureHelperTakesOnlyTheThreeFields() {
        val restored = Settings(theme = Theme.DARK, keepAliveSecDefault = 45, appLock = true, lockAfterSec = 900, hideInRecents = true)
        val device = Settings(theme = Theme.LIGHT, keepAliveSecDefault = 10, appLock = false, lockAfterSec = 300, hideInRecents = false)
        val out = BackupIo.keepDeviceSecurity(restored, device)
        assertEquals(restored.copy(appLock = false, lockAfterSec = 300, hideInRecents = false), out)
    }

    @Test fun replaceExistingDoesNotSwitchTheLockOff() {
        val a = phone("a")
        a.settings.update { lockedA }
        val payload = a.io.export(includeSecrets = false)
        // The backup carries A's values (export is unchanged) — apply must ignore them.
        assertTrue(String(payload, Charsets.UTF_8).contains("\"app_lock\""))

        val b = phone("b")
        b.settings.update { Settings(theme = Theme.LIGHT, appLock = false, lockAfterSec = 300, hideInRecents = false) }
        val res = b.io.apply(payload, replaceExisting = true)
        assertTrue(res.settingsApplied)
        val got = b.settings.get()
        assertEquals(Theme.DARK, got.theme)
        assertEquals(18f, got.terminalFontSizeSp)
        assertFalse(got.appLock)
        assertEquals(300, got.lockAfterSec)
        assertFalse(got.hideInRecents)
        // Persisted, not just in memory.
        val reread = SettingsStore(File(b.dir, "settings.json"), direct).get()
        assertEquals(got, reread)
    }

    @Test fun replaceExistingDoesNotSwitchTheLockOn() {
        val a = phone("a")
        a.settings.update { Settings(theme = Theme.LIGHT, appLock = false, lockAfterSec = 900, hideInRecents = false) }
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b")
        b.settings.update { Settings(appLock = true, lockAfterSec = 0, hideInRecents = true) }
        b.io.apply(payload, replaceExisting = true)
        val got = b.settings.get()
        assertEquals(Theme.LIGHT, got.theme)
        assertTrue(got.appLock)
        assertEquals(0, got.lockAfterSec)
        assertTrue(got.hideInRecents)
    }

    @Test fun lockOnlyChangesStillCountAsUntouchedSettings() {
        // B changed nothing but its lock: without replaceExisting the backup's other settings still apply; the lock stays.
        val a = phone("a")
        a.settings.update { lockedA.copy(appLock = false, hideInRecents = false) }
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b")
        b.settings.update { Settings(appLock = true, lockAfterSec = 900, hideInRecents = true) }
        val res = b.io.apply(payload, replaceExisting = false)
        assertTrue(res.settingsApplied)
        val got = b.settings.get()
        assertEquals(Theme.DARK, got.theme)
        assertTrue(got.appLock)
        assertEquals(900, got.lockAfterSec)
        assertTrue(got.hideInRecents)
    }

    @Test fun customisedSettingsAreKeptWithoutReplace() {
        val a = phone("a")
        a.settings.update { lockedA }
        val payload = a.io.export(includeSecrets = false)
        val b = phone("b")
        val mine = Settings(theme = Theme.LIGHT, appLock = false, lockAfterSec = 60, hideInRecents = false)
        b.settings.update { mine }
        val res = b.io.apply(payload, replaceExisting = false)
        assertFalse(res.settingsApplied)
        assertEquals(mine, b.settings.get())
    }

    /** secfix04 L-2: an unreadable settings.json keeps App lock ON (fail closed); turning it off still works. */
    @Test fun secfix04_l2_unreadableSettingsKeepTheLockOn() {
        val f = File(dir, "settings.json")
        f.writeText("{\"app_lock\": fals", Charsets.UTF_8) // truncated / corrupt
        val s1 = SettingsStore(f, direct)
        val got = s1.get()
        assertTrue("fail closed", got.appLock)
        val problem = s1.lastLoadProblem
        assertTrue(problem != null && problem.contains("App lock kept on") && !problem.contains("fals"))
        // The rest is defaults.
        assertEquals(Settings().copy(appLock = true), got)
        // The no-screen-lock "Turn off and open" path = AppLock.turnOff → settings.update { appLock = false }.
        val off = s1.update { it.copy(appLock = false) }
        assertFalse(off.appLock)
        assertFalse(s1.get().appLock)
        // The file was rewritten as valid JSON: a fresh read (next process) sees the lock off and no problem.
        val s2 = SettingsStore(f, direct)
        assertFalse(s2.get().appLock)
        assertEquals(null, s2.lastLoadProblem)
        // A missing file is a fresh install: defaults (lock off), no problem recorded.
        val s3 = SettingsStore(File(dir, "none.json"), direct)
        assertFalse(s3.get().appLock)
        assertEquals(null, s3.lastLoadProblem)
    }
}
