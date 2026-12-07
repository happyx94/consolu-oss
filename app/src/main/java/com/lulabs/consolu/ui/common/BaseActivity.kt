package com.lulabs.consolu.ui.common

import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import com.lulabs.consolu.ui.connect.ConnectFlow
import com.lulabs.consolu.ui.kit.Back
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.lock.AppLock
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.settings.LanguagePrefs

/**
 * Base for every Consolu screen (lane ui): edge-to-edge window, a [Stage] root for in-window sheets / dialogs /
 * snackbars, the connect-flow prompt handler while visible, legacy back (API 31/32), and recreate on a theme switch
 * (the manifest hands uiMode changes to us).
 */
abstract class BaseActivity : Activity() {
    lateinit var stage: Stage
        private set
    lateinit var flow: ConnectFlow
        private set
    /** Always-dark chrome (the host workspace). */
    protected open val darkChrome: Boolean = false

    /**
     * 0.4 lane ui04-sec (NIT UI-2): one tri-state for a screen whose colours don't follow
     * the app theme — true = always night (today: [darkChrome]), false = always day (e.g. a Light terminal while the app is
     * dark), null = follow the app. A forced screen resolves every cl_* token from that mode (attachBaseContext) and never
     * recreates on an app night flip (onConfigurationChanged). Default = [darkChrome], so 0.3 screens behave as before;
     * WorkspaceActivity can override this instead of its own applyOverrideConfiguration / onConfigurationChanged day
     * workaround.
     */
    protected open val forcedNight: Boolean? get() = if (darkChrome) true else null

    /** 0.4 lane ui04-sec: the app-lock screen itself (ui/lock/LockActivity) — never gated, never shows prompts or snacks. */
    protected open val isLockScreen: Boolean = false

    private var night = false
    /** onResume found the app unlocked and set up the prompt handler / flow (paired with onPause). */
    private var resumedOpen = false
    /** Opaque cover over the whole window while the app lock gates this screen (ViewOverlay; nothing else changes). */
    private var veil: android.graphics.drawable.ColorDrawable? = null
    private var veilA11y = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

    /** [LanguagePrefs.generation] this screen was built under (API 31-32 in-app language; see onResume). */
    private var languageGen = LanguagePrefs.generation

    /** 1.0 P-1 (kit10): [TextSizePrefs.generation] this screen was built under (captured in attachBaseContext). */
    private var textSizeGen = -1

    /**
     * Always-dark screens resolve every cl_* token from values-night (sheets, dialogs, snackbars match the dark
     * workspace even when the app theme is Light). The override survives configuration changes.
     * ux-fix L1: on API 31-32 the in-app language (Settings → Language) is applied here too, in the same single
     * override (API 33+ uses the system's per-app language and needs nothing here).
     * UI-2: the forced mode comes from [forcedNight] (night or day).
     * 1.0 P-1 (kit10): the in-app Text size ([TextSizePrefs]) joins the same override as `fontScale =
     * max(system fontScale, chosen)`, set only when the choice is larger than the system's (otherwise fontScale stays
     * undefined in the override and the screen follows the system). The override is merged on top of every later
     * configuration the activity receives (uiMode / density / size changes it handles itself keep it); a system font-scale
     * change isn't in any activity's configChanges, so it recreates the screen and this runs again with the new value.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        val locale = LanguagePrefs.overrideFor(newBase)
        val forced = forcedNight
        textSizeGen = TextSizePrefs.generation(newBase)
        val scale = TextSizePrefs.overrideScale(newBase.resources.configuration.fontScale, TextSizePrefs.get(newBase))
        if (forced != null || locale != null || scale != null) {
            val c = Configuration()
            if (forced != null) {
                c.uiMode = (newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (forced) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            }
            if (locale != null) LanguagePrefs.applyTo(c, locale)
            if (scale != null) c.fontScale = scale
            applyOverrideConfiguration(c)
        }
    }

    /** 1.0 P-1 (kit10): true when Settings › Text size changed after this screen was built (it recreates on resume). */
    private fun textSizeStale(): Boolean = textSizeGen != TextSizePrefs.generation(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Backend.init(this)
        // 0.4 ui04-sec: the app lock (once per process: locked at start when it's on) + this screen's window flags.
        AppLock.init(this)
        AppLock.onCreate(this, isLockScreen)
        // fix6 / RC4-03: once per process — away / back, screen-off and session drops for the battery hint.
        com.lulabs.consolu.ui.settings.BatteryGuide.install(this)
        night = Ui.isNight(this)
        Ui.edgeToEdge(this, darkChrome)
        stage = Stage(this)
        flow = ConnectFlow(this, stage)
        setContentView(stage)
        // BUG-05 (lane polish): Consolu keeps every secret in its own Vault, so no screen of it is ever offered to the
        // system Autofill / password manager (the save sheet fired on the host editor, even for the port field).
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // RC3-14: on Android 14+ importance alone no longer keeps a field away from the provider (fill requests can start
        // on "unimportant" views), so every text field is also a NoAutofillEditText (AUTOFILL_TYPE_NONE; ui/kit/Fields.kt).
    }

    override fun onStart() {
        super.onStart()
        // 0.4 ui04-sec: back from the background after the lock time → locked; a gated screen is veiled before its first
        // frame, so not even the window animation shows its content.
        AppLock.onStart(this, isLockScreen)
        if (!isLockScreen && AppLock.gated) setVeil(true)
    }

    override fun onResume() {
        super.onResume()
        val sm = Backend.sessions(this)
        if (!isLockScreen && AppLock.gated) {
            // 0.4 ui04-sec: no prompt handler (a reconnect's password / host-key sheet waits for the unlock; the registry
            // re-offers waiting prompts when a handler is set), no snacks, nothing drawn: the lock screen comes on top.
            resumedOpen = false
            setVeil(true)
            sm.ensureService()
            AppLock.showLockScreen(this)
            if (languageGen != LanguagePrefs.generation) { languageGen = LanguagePrefs.generation; recreate() }
            else if (textSizeStale()) { textSizeGen = TextSizePrefs.generation(this); recreate() }
            return
        }
        setVeil(false)
        sm.ensureService()
        if (!isLockScreen) {
            resumedOpen = true
            sm.promptHandler = flow
            flow.onResume()
            // rc3-fix (UX review S8): a host deleted on the edit screen gets its Undo snack on the screen we came back to.
            com.lulabs.consolu.ui.hosts.HostUndo.showPending(this)
            // 1.2.25 C60-B (fix88 item 1): Android ended the last process with sessions open → one note, once
            try { ExitNoteUi.showPending(this) } catch (_: Exception) { }
        }
        // ux-fix L1 (API 31-32): the language changed in Settings while this screen sat behind it → rebuild in it
        // (recreate() is posted; the normal resume above stays paired with the onPause that follows).
        if (languageGen != LanguagePrefs.generation) { languageGen = LanguagePrefs.generation; recreate() }
        // 1.0 P-1 (kit10): Settings › Text size changed while this screen sat behind it → rebuild at the new scale (the
        // new instance re-reads it in attachBaseContext). One recreate even when both changed.
        else if (textSizeStale()) { textSizeGen = TextSizePrefs.generation(this); recreate() }
    }

    override fun onPause() {
        if (resumedOpen) {
            val sm = Backend.sessions(this)
            if (sm.promptHandler === flow) sm.promptHandler = null
            flow.onPause()
        }
        resumedOpen = false
        super.onPause()
    }

    override fun onStop() {
        AppLock.onStop(this)
        super.onStop()
    }

    override fun onDestroy() {
        AppLock.onDestroy(this)
        flow.destroy()
        super.onDestroy()
    }

    /** 0.4 ui04-sec: the app-lock veil (an opaque cl_bg drawable over the decor view; hidden from TalkBack meanwhile).
     *  sec-0.4 L-5 (C08 RC21 fix): while veiled the window also takes no key focus (FLAG_NOT_FOCUSABLE) and every input
     *  dispatch is swallowed ([inputVeiled]), so keys / taps in the gap before the lock screen has focus can't reach the
     *  screen (a live terminal included); the soft keyboard is hidden as the veil goes on. */
    private fun setVeil(on: Boolean) {
        if (!::stage.isInitialized) return
        val decor = window.decorView as? android.view.ViewGroup ?: return
        if (on && veil == null) {
            val d = android.graphics.drawable.ColorDrawable(Ui.color(this, com.lulabs.consolu.R.color.cl_bg))
            d.setBounds(0, 0, VEIL_SIZE, VEIL_SIZE)
            decor.overlay.add(d)
            veil = d
            veilA11y = stage.importantForAccessibility
            stage.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(decor.windowToken, 0)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            stage.veiled = true // sec-0.4 L-6
            onVeilOn() // sec-0.4 L-7
        } else if (!on && veil != null) {
            stage.veiled = false // sec-0.4 L-6
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            decor.overlay.remove(veil!!)
            veil = null
            stage.importantForAccessibility = veilA11y
        }
    }

    /**
     * sec-0.4 L-7 (ux04fix): called as the veil goes on. Screens with their own windows above the decor (the terminal's
     * text-selection handles and key bubble are PopupWindows the veil can't cover) close them here.
     */
    protected open fun onVeilOn() {}

    /** sec-0.4 L-5: true while this (non-lock) screen is veiled by the app lock — no input may reach it. */
    protected val inputVeiled: Boolean get() = veil != null

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = if (inputVeiled) true else super.dispatchTouchEvent(ev)
    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean =
        if (inputVeiled) true else super.dispatchGenericMotionEvent(ev)
    override fun dispatchTrackballEvent(ev: android.view.MotionEvent): Boolean =
        if (inputVeiled) true else super.dispatchTrackballEvent(ev)
    override fun dispatchKeyShortcutEvent(event: android.view.KeyEvent): Boolean =
        if (inputVeiled) true else super.dispatchKeyShortcutEvent(event)

    /**
     * fix6: every key goes through the [stage] after normal dispatch: a view tree only sees a key along its focused chain,
     * so with nothing focused (touch mode) only the activity gets it. Stage then applies the overlay key guard and Esc as
     * Back on screens with nothing open ([Stage.dispatchFromActivity], OverlayKeys.screenEscape).
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        if (inputVeiled) true // sec-0.4 L-5
        else if (::stage.isInitialized) stage.dispatchFromActivity(event) { super.dispatchKeyEvent(it) } else super.dispatchKeyEvent(event)

    /**
     * keys04 (0.4 P-10): the system keyboard-shortcut helper (Meta+/) lists this screen's bound chord table, grouped
     * (ui/kit/Shortcuts.provide; ChordSets.GENERAL until the screen binds its own).
     */
    override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: android.view.Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        if (::stage.isInitialized) stage.keys.provide(data)
    }

    @Deprecated("API 31/32 only; 33+ uses OnBackInvokedCallback (ui/kit/Back.kt)")
    override fun onBackPressed() {
        if (!Back.handleLegacy(this)) {
            @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val n = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (n != night) {
            night = n
            if (forcedNight == null) { recreate(); return }
        }
        onLayoutConfigChanged(newConfig)
    }

    // ---------------------------------------------------------------- activity results (SAF pickers, no AndroidX)
    private val results = HashMap<Int, (Int, android.content.Intent?) -> Unit>()
    private var nextRequest = FIRST_REQUEST

    fun launchForResult(i: android.content.Intent, cb: (resultCode: Int, data: android.content.Intent?) -> Unit): Boolean {
        val rc = nextRequest++
        results[rc] = cb
        // 0.4 ui04-sec: the system picker is Consolu's own errand — coming back from it doesn't relock (AppLock excursion).
        AppLock.beginExcursion()
        return try { @Suppress("DEPRECATION") startActivityForResult(i, rc); true }
        catch (_: android.content.ActivityNotFoundException) { results.remove(rc); AppLock.endExcursion(); false }
    }

    @Deprecated("framework result API; no AndroidX in Consolu")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        val cb = results.remove(requestCode)
        when {
            cb != null -> cb(resultCode, data)
            // Security review NIT-08 (cheap part): a result for one of OUR requests with no callback = the process died
            // (or the screen was recreated) while the picker was open, so the sheet that asked is gone. Say so instead
            // of dropping the pick silently. Full restore of the sheet + pick = 0.2 (ui-wire.md).
            requestCode >= FIRST_REQUEST && resultCode == RESULT_OK && data?.data != null ->
                stage.snack(getString(com.lulabs.consolu.R.string.cl_pick_lost))
            else -> @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        }
    }

    // ------------------------------------------------------------------- runtime permissions (no AndroidX either)
    private val permResults = HashMap<Int, (Boolean) -> Unit>()

    /** Asks for one runtime permission; [cb] gets whether it was granted (false when the request couldn't be made). */
    fun requestPermissionFor(permission: String, cb: (granted: Boolean) -> Unit) {
        val rc = nextRequest++
        permResults[rc] = cb
        try { requestPermissions(arrayOf(permission), rc) } catch (_: Exception) { permResults.remove(rc); cb(false) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val cb = permResults.remove(requestCode)
        if (cb != null) cb(grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
        else super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    /** Orientation / size / keyboard changed without a recreate. */
    protected open fun onLayoutConfigChanged(c: Configuration) {}

    private companion object {
        /** Request codes this class hands out (results + permissions) start here. */
        const val FIRST_REQUEST = 4100
        /** Veil bounds (px): larger than any window, so no resize can uncover an edge. */
        const val VEIL_SIZE = 1 shl 15
    }
}
