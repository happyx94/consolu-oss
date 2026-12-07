package com.lulabs.consolu.ui.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Bell
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.data.StoreListener
import com.lulabs.consolu.service.ErrorReport
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.service.Prompt
import com.lulabs.consolu.service.ServerInfoKeys
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.term.CdCommand
import com.lulabs.consolu.term.ChromeIme
import com.lulabs.consolu.term.HeldKeys
import com.lulabs.consolu.term.KeyFocus
import com.lulabs.consolu.term.KeyRouting
import com.lulabs.consolu.term.TermPalette
import com.lulabs.consolu.term.TermSessionTabs
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalScreen
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.common.UiPrefs
import com.lulabs.consolu.ui.files.FilesEntry
import com.lulabs.consolu.ui.hosts.HostColors
import com.lulabs.consolu.ui.hosts.HostEditActivity
import com.lulabs.consolu.ui.hosts.HostStatus
import com.lulabs.consolu.ui.hosts.HostTiles
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.ChordFocus
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.OverlayFocus
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.settings.TermColoursPrefs
import com.lulabs.consolu.ui.sessions.EndedShell
import com.lulabs.consolu.ui.sessions.SessionCardRules
import com.lulabs.consolu.ui.snippets.SnippetSheets
import com.lulabs.consolu.ui.snippets.SnippetText
import com.lulabs.consolu.ui.vault.VaultUi
import com.termux.terminal.TerminalSession

/**
 * Host workspace (lane ui, mock 03): dark top bar (back · host name · `user · route · latency · tmux` · Files (0.2) ·
 * overflow), a chip per open session (all hosts, + new), and lane term's [TerminalScreen] for the selected one.
 * Connecting / reconnecting / failed / ended states are drawn by ui over the screen (term's own exit banner is off).
 * Leaving keeps every session alive (foreground service); the terminal sessions live in [TermSessions].
 * Dark by default: [darkChrome] makes every cl_* token resolve from values-night here (BaseActivity.attachBaseContext).
 * term-polish (0.2): Settings → Terminal → Colours (TermColoursPrefs: Match app / Dark / Light) can make the whole
 * workspace light: the terminal palette, its key bar + suggestion row (TermTheme LIGHT), this screen's chrome ([wc] maps
 * every cl_ws_* token to its term_light_* twin) and the sheets / dialogs (cl_* resolve their day values, forced when the
 * app theme itself is dark: [forceDay]). Resolved once per creation; [recreateForColours] rebuilds when it changes.
 */
class WorkspaceActivity : BaseActivity(), SessionListener, TerminalScreen.Host {
    /** term-polish: the resolved terminal colours (set in [attachBaseContext], before BaseActivity reads [darkChrome]). */
    private var wsDark = true
    /** term-polish: a Light terminal while the app theme is dark: this screen's resources take their day values. */
    private var forceDay = false
    override val darkChrome: Boolean get() = wsDark

    /**
     * 0.4 (ui04-sec UI-2, applied by ui04-power): the screen's forced mode — night for a dark workspace, day for a Light
     * terminal while the app is dark ([forceDay]), else follow the app. BaseActivity applies it in its one override
     * (with the in-app language) and never recreates a forced screen on an app night flip; this replaces 0.3's own
     * applyOverrideConfiguration / onConfigurationChanged day workaround with the same result.
     */
    override val forcedNight: Boolean? get() = if (wsDark) true else if (forceDay) false else null

    override fun attachBaseContext(newBase: Context) {
        // One source for the app's night state here and in recreateForColours (the application's configuration, which
        // carries the per-app night mode UiModeManager applies), so the two can never disagree into a recreate loop.
        val app = newBase.applicationContext ?: newBase
        val appNight = TermColoursPrefs.appNight(app)
        wsDark = com.lulabs.consolu.term.TermColourMode.isDark(TermColoursPrefs.get(app), appNight)
        forceDay = !wsDark && (newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        super.attachBaseContext(newBase) // reads [forcedNight]
    }
    /**
     * term-polish: the workspace colour for a cl_ws_* token: itself when dark, its term_light_* twin when light (contrast:
     * the design notes). [text] = an accent used as TEXT (Retry now, Details): the
     * day accent text colour (#8F5600), since term_light_accent #B07A12 is for rings, outlines and spinners only.
     */
    private fun wc(id: Int, text: Boolean = false): Int = if (wsDark) id else when (id) {
        R.color.cl_ws_bg -> R.color.term_light_ws_bg
        R.color.cl_ws_fg, R.color.cl_ws_text -> R.color.term_light_fg
        R.color.cl_ws_muted -> R.color.term_light_muted
        R.color.cl_ws_chip -> R.color.term_light_chip
        R.color.cl_ws_chip_on -> R.color.term_light_chip_on
        R.color.cl_ws_chip_line -> R.color.term_light_chip_line
        R.color.cl_ws_chip_line_on -> R.color.term_light_chip_line_on
        R.color.cl_ws_chip_text -> R.color.term_light_chip_text
        R.color.cl_ws_chip_text_on -> R.color.term_light_chip_text_on
        R.color.cl_ws_accent, R.color.cl_ws_warn -> if (text) R.color.cl_accent_text else R.color.term_light_accent
        R.color.cl_ws_card -> R.color.term_light_card
        R.color.cl_ws_ok -> R.color.term_light_ok
        R.color.cl_ws_err -> R.color.term_light_err
        else -> id
    }

    /**
     * term-polish: the terminal colours resolve differently now (Settings → Terminal → Colours changed while this screen
     * sat behind, or the app theme flipped under Match app) → rebuild in them. Sessions live on in TermSessions. At most
     * one such rebuild per [COLOUR_RECREATE_GAP_MS], so nothing can loop.
     */
    private fun recreateForColours(): Boolean {
        if (TermColoursPrefs.workspaceDark(applicationContext) == wsDark) return false
        val now = SystemClock.uptimeMillis()
        if (now - colourRecreateAt < COLOUR_RECREATE_GAP_MS) return false
        colourRecreateAt = now
        recreate()
        return true
    }

    private lateinit var sm: SessionManager
    private lateinit var bar: AppBar
    private lateinit var term: TerminalScreen
    private lateinit var chips: LinearLayout
    private lateinit var chipScroll: HorizontalScrollView
    private var chipsWanted = false
    /** The window content (padded for the system bars AND the IME: ux-fix BUG-04). */
    private lateinit var wsRoot: LinearLayout
    private val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        updateCompact(); updateSnackLift(); placeBanner(); updateTermObscured()
        // fix8b-ime: the Back safety net's hide stays pending only while the keyboard is still on screen.
        if (backNetPending) backNetPending = ChromeIme.hidePendingAfterLayout(true, imeVisible())
    }
    private lateinit var cover: FrameLayout
    private lateinit var coverCard: LiveBox
    /**
     * rc3-fix (UX review M4): failed / ended sessions that have output get a bottom card over the terminal, dimmed
     * (35 % ws_bg) but still scrollable and selectable; the opaque [cover] stays for connecting / empty / no output.
     */
    private lateinit var dock: FrameLayout
    private lateinit var dockScroll: ScrollView
    /** The frame holding the terminal screen + its overlays (cover, dock, banner). */
    private lateinit var termBody: FrameLayout
    /** RC3-05: the reconnecting banner is wanted (placed by [placeBanner]). */
    private var bannerWanted = false
    /** RC3-05 fallback (no suggestion row): px the banner covers at the terminal's bottom. */
    private var bannerObscuredPx = 0
    private lateinit var dockCard: LinearLayout
    /** The card the card* helpers fill: [coverCard] or [dockCard]. */
    private lateinit var card: LinearLayout
    private lateinit var banner: LiveBox
    private lateinit var bannerText: TextView
    private lateinit var bannerAction: TextView
    /** 0.3 conn03 (RC12-X03): the banner's second line, "N keys held for after reconnecting" (GONE when nothing is held). */
    private lateinit var bannerHeld: TextView
    /**
     * 0.3 conn03 (RC12-X03): after a reconnect, what was typed while RECONNECTING is offered here (Paste = the next line
     * at the new prompt WITHOUT Enter, Discard), placed like the banner over the suggestion row ([placeBanner]).
     */
    private var heldWanted = false
    private lateinit var heldBar: LinearLayout
    private lateinit var heldText: TextView
    private lateinit var heldMore: TextView
    /**
     * 1.0 (home10, M12): the short note over the top of the terminal after an AUTOMATIC reconnect (「已重新連線・新的 shell」),
     * a polite live region; not clickable or focusable, so touches and keys reach the terminal under it. [noteReconnects].
     */
    private lateinit var notePill: TextView
    private val noteHide = Runnable { hideNote() }
    /** 0.3 conn03: each session's state at the last [sync] (an automatic reconnect = RECONNECTING → CONNECTED). */
    private val lastStates = HashMap<String, SessionState>()
    private lateinit var filesBtn: View
    /** 1.2.26 C61-B (fix89 item 1): the bar's one-tap Disconnect (shown only while the session on screen is live). */
    private lateinit var disconnectBtn: View
    /** 0.3 nav03: the workspace bottom bar (Terminal · Files · Editor); hidden with no session, the IME up or no room. */
    private lateinit var wbar: WorkspaceBar
    private var wbarWanted = false
    /** nav03: WorkspaceNav started Hosts itself (this screen was the task's root), so [finishNow] doesn't start another. */
    private var navHomeStarted = false

    private var currentId: String? = null
    private var infos: List<SessionInfo> = emptyList()
    /** Terminal sessions currently added to [term], by session id. */
    private val shown = HashMap<String, TerminalSession>()
    /** 0.3 conn03 (RC12-E03): the label each shown session's terminal tab has (a rename updates it). */
    private val labels = HashMap<String, String>()
    /** After "Reconnect" on a connected session: select the host's next session when it appears. */
    private var pendingHostId: String? = null
    private val ticker = Handler(Looper.getMainLooper())
    private var resumed = false
    private var built = false
    /** RC3-02: the cover is wanted (showCover) — its fade-out after hideCover() keeps it VISIBLE for Motion.FAST. */
    private var coverWanted = false
    /**
     * term-polish (WorkspaceEntry.openTerminalAt): the folder to cd into once that session's terminal is selected and on
     * screen (session id → path), and when it was asked for ([CD_WAIT_MS] later it is copied instead).
     */
    private var pendingCd: Pair<String, String>? = null
    private var pendingCdAt = 0L
    private val cdRetry = Runnable { runPendingCd() }
    /**
     * 0.5 W-5 (WorkspaceEntry.typeInTerminal): the one-line command to TYPE (never Enter) once that session's terminal is
     * selected and at an empty prompt (session id → command), and when it was asked for. Never copied to the clipboard.
     */
    private var pendingType: Pair<String, String>? = null
    private var pendingTypeAt = 0L
    private val typeRetry = Runnable { runPendingType() }
    /** term-polish: each session's last OSC 7 working directory (TerminalScreen.Host.onWorkingDirectoryChanged). */
    private val cwds = HashMap<String, String>()
    /** RC3-10: per connecting session, the last prompt kind seen and whether the Access hop is proven (see [stageLine]). */
    private val stageLast = HashMap<String, Int>()
    private val accessProven = HashSet<String>()
    /**
     * F4-NIT-7: keyboard focus is out of the terminal in the chrome (app bar, chips, suggestion row, key bar), entered with
     * Ctrl+Tab / Ctrl+Shift+Tab and left with Esc or the same chord (rules: term/KeyRouting class doc).
     */
    private var chromeMode = false
    /**
     * 1.2.8 fix61 (C40 emu54 row 3): the view focused when chrome mode started (weak; null = the terminal / nothing). A key
     * exit returns to it when it is a find-bar control ([KeyRouting.chromeReturnToOrigin]); every exit forgets it.
     */
    private var chromeOrigin: java.lang.ref.WeakReference<View>? = null
    /**
     * 1.2.8 fix62 (rev-vc55 SHOULD-4): a count of distinct key DOWN events seen by this window ([noteKeyDown]; the same
     * event passing pre-IME and normal dispatch counts once), and its value when chrome mode last returned to a bar
     * control. The one-frame re-check never runs once another key arrived after the exit (a fast Esc → Tab stays).
     */
    private var keyDownSeq = 0L
    private var lastKeyDownSig = 0L
    private var chromeExitKeySeq = -1L
    /**
     * The release of a handled chord (Ctrl+Tab / Esc / Ctrl+PageUp/Down / a key moved to a card) is swallowed, never typed;
     * claimed before the IME when its press was (fix7-ws RC5-03). fix8-keys: KeyFocus.UpLatch (JVM-tested), was the
     * swallowUpKey / swallowUpPreIme pair.
     */
    private val upLatch = KeyFocus.UpLatch()
    /** fix8-keys: the key being routed came through [preImeKey] (diagnostics only). */
    private var routingPreIme = false
    /**
     * fix8-keys (RC6-01): views made focusable-in-touch-mode while chrome mode is on ([chromeGrant]) or while the keyboard
     * drives a state card ([cardGrant]), so a key can focus them without leaving touch mode (KeyFocus class doc). Restored
     * when chrome mode ends / on any touch DOWN / when the card goes.
     */
    private val chromeGrant = KeyFocus.Grant<View>()
    private val cardGrant = KeyFocus.Grant<View>()
    private val fitmAccess = object : KeyFocus.Access<View> {
        override fun isFocusableInTouchMode(v: View): Boolean = v.isFocusableInTouchMode
        override fun setFocusableInTouchMode(v: View, on: Boolean) { v.isFocusableInTouchMode = on }
    }
    /** fix8-keys: uptime of the chord that started chrome mode, and whether a touch DOWN came since (touch-mode echo guard). */
    private var chromeStartedAt = 0L
    private var touchSinceChrome = false
    /** fix8-keys: a card rebuilt while the keyboard drove it gets its new controls granted before focus is restored. */
    private var cardRegrant = false
    /**
     * fix8b-ime (OBS-B): the soft keyboard was up when chrome mode started by key and was hidden for it; Esc / Ctrl+Tab back
     * to the terminal shows it again, every other end of chrome mode forgets it (term/ChromeIme). [backNetPending]: the
     * Back safety net ([finishAfterTransition]) hid the keyboard and hasn't seen it gone yet.
     */
    private var imeHiddenForChrome = false
    private var backNetPending = false
    private var focusRing: FocusRing? = null
    /**
     * RC4-02 (fix5): the state card over the terminal ("<session id>/<kind>", see [beginCard]); null while the terminal
     * (or the reconnecting banner over it) shows. A hardware keyboard reaches the card: KeyRouting.cardRoute.
     */
    private var cardKey: String? = null
    /** Uptime ms when [cardKey] (or the reconnecting banner) first appeared: keys pressed before never press its buttons. */
    private var cardShownAt = 0L
    /** An "act" card (ended / failed / cancelled): [cardPrimary] takes focus when it appears without touch. */
    private var cardAct = false
    private var cardPrimary: View? = null
    /** A new act card hasn't had its focus turn yet (it waits for resume, window focus and no sheet). */
    private var cardFocusPending = false
    /** Keyboard focus was on the card when it was rebuilt: put it back ([cardRestore] = the control's label, if same card). */
    private var cardHadFocus = false
    private var cardRestore: String? = null
    /** The reconnecting cover's title (its countdown): the once-a-second tick updates it in place, no card rebuild. */
    private var progressTitleV: TextView? = null
    private val focusListener = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        // Focus reaching the terminal by any route (a key-bar key, a suggestion, the keyboard toggle) ends chrome mode.
        if (chromeMode && newFocus != null && newFocus === term.terminalView) exitChrome(focusTerminal = false, reason = ChromeIme.EXIT_FOCUS)
    }
    private val touchModeListener = android.view.ViewTreeObserver.OnTouchModeChangeListener { inTouch ->
        // fix8-keys: a touch in this window already ended chrome mode in dispatchTouchEvent; this covers a touch elsewhere
        // (the IME, another window), but never a touch-mode-entered callback right after the chord (a platform echo).
        if (inTouch && chromeMode) {
            val ends = KeyFocus.touchModeEndsChrome(true, true, touchSinceChrome, SystemClock.uptimeMillis(), chromeStartedAt)
            keyDiag("tmode", "enter-touch", if (ends) KeyRouting.EXIT_CHROME else KeyRouting.DEFAULT, true, null, null)
            if (ends) { exitChrome(focusTerminal = false, reason = ChromeIme.EXIT_TOUCH); focusTerminalIfReady() }
        }
        updateRing() // RC4-02: the card's focus ring shows only while a keyboard is in use
    }
    private var stageLineV: TextView? = null
    private val termListener: (String) -> Unit = { sync() }
    private val settingsListener = StoreListener { applySettings() }
    /** ui04-power: snippets changed → refresh this host's suggestion-row snippet chips. */
    private val snippetsListener = StoreListener { snippetChipsKey = null; pushSnippetChips() }
    /** ui04-power: a forward started / stopped / failed in some session → the bar's "N forwards on" indicator. fix44 (UX42-2):
     *  and the chips while a shell has ended (their dot is OFF only while none of that session's forwards listens). */
    private val forwardsListener: (String) -> Unit = { _ -> runOnUiThread {
        if (built && !isDestroyed) { renderBar(); if (infos.any { it.state == SessionState.CONNECTED && it.shellEnded }) renderChips() }
    } }
    /** ui04-power: the one paste [typeSnippet] started is already the user's tap (P-6): no multi-line confirm for it. */
    private var snippetPasteOk = false
    /** ui04-power: host id + body set the chips were last built for (renderBar runs often). */
    private var snippetChipsKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WorkspaceNav.install(this) // nav03: the bar's tabs + Back to Hosts know the task's Files / editor screens
        // fix6: Esc never acts as Back here: it is the shell's (vim); chrome mode (KeyRouting) and sheets handle their own Esc.
        stage.escapeIsBack = false
        sm = Backend.sessions(this)
        TermSessions.install(this)
        currentId = savedInstanceState?.getString(SI_CURRENT) ?: intent.getStringExtra(EXTRA_SESSION)
        if (savedInstanceState == null) { takeCdExtra(intent); takeTypeExtra(intent); takeOldSettingsExtra(intent) } // a recreate re-delivers the first intent: once only
        build()
        built = true
        // keys04 (0.4 P-10): the terminal is the shell (TerminalView says it's a text editor); app chords are Ctrl+Shift only.
        stage.keys.classify = { v -> if (built && !isDestroyed && v === term.terminalView) ChordFocus.TERMINAL else null }
        stage.keys.bind(ChordSets.WORKSPACE, available = { id -> id == ChordSets.WS_NEW_SESSION || currentInfo() != null }) { id -> onChord(id) }
        sm.addListener(this)
        TermSessions.addListener(termListener)
        Backend.stores(this).settings.addListener(settingsListener)
        Backend.stores(this).snippets.addListener(snippetsListener) // ui04-power
        try { sm.forwards.addListener(forwardsListener) } catch (e: RuntimeException) {} // ui04-power: net04's ForwardControl
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        window.decorView.viewTreeObserver.addOnTouchModeChangeListener(touchModeListener)
        // RC3-02 / RC3-10: prompt sheets and dialogs are Stage overlays. When one opens or closes, re-read the connect
        // step line, and give the keys back to the terminal once the last one is gone (else focus lands on Back).
        stage.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) = onOverlaysChanged()
            override fun onChildViewRemoved(parent: View?, child: View?) = onOverlaysChanged()
        })
        applySettings()
        sync()
    }

    private fun onOverlaysChanged() {
        if (!built || isDestroyed) return
        updateStageLine()
        if (stage.hasOverlay()) exitChrome(focusTerminal = false, reason = ChromeIme.EXIT_OVERLAY) // F4-NIT-7: the sheet owns focus; after it, the terminal
        updateFocusPolicy()
        if (!stage.hasOverlay()) { settleCardFocus(); focusTerminalIfReady() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { settleCardFocus(); focusTerminalIfReady() }
    }

    /**
     * RC3-02: the selected session is connected, its terminal is on screen and nothing covers it. Uses the WANTED cover
     * state ([coverWanted]), not the view's visibility, which stays VISIBLE while the cover fades out on a fresh connect.
     */
    private fun terminalReady(): Boolean {
        if (!built || isDestroyed) return false
        val s = currentInfo() ?: return false
        return s.state == SessionState.CONNECTED && shown.containsKey(s.id) && !coverWanted && dock.visibility != View.VISIBLE &&
            term.terminalView != null
    }

    /** Focus (not the keyboard: TerminalScreen.showKeyboard is separate) on the TerminalView itself, not the screen's first child. */
    private fun focusTerminalIfReady() {
        if (!resumed || !terminalReady() || chromeMode) return
        term.post {
            if (!resumed || !terminalReady() || stage.hasOverlay() || chromeMode) return@post
            val tv = term.terminalView ?: return@post
            val f = currentFocus
            if (f !== tv && f?.onCheckIsTextEditor() != true) tv.requestFocus()
        }
    }

    /**
     * RC3-16 (fix4-polish): while the terminal is ready it is the window's default focus and the app bar buttons and
     * session chips take no keyboard focus ([KeyRouting]). A key that ends touch mode with nothing focused is consumed by
     * Android to place focus before [dispatchKeyEvent] runs; it now lands on the terminal, never on Back. The chrome is
     * focusable again under the connecting cover / ended card. Clicks and TalkBack are unaffected.
     */
    private fun updateFocusPolicy() {
        if (!built || isDestroyed) return
        val ready = terminalReady()
        // F4-NIT-7: chrome mode ends by itself once the terminal isn't ready or a sheet / dialog opens.
        if (chromeMode && !KeyRouting.chromeModeHolds(true, ready, stage.hasOverlay())) {
            chromeMode = false
            chromeOrigin = null // 1.2.8 fix62 (rev-vc55 NIT-2): every exit forgets the origin, this automatic one too
            focusRing?.hide()
            chromeImeExit(if (stage.hasOverlay()) ChromeIme.EXIT_OVERLAY else ChromeIme.EXIT_NOT_READY, null) // fix8b-ime: forget
        }
        // fix8-keys: never a chrome control focusable-in-touch-mode outside chrome mode (a tap would only focus it).
        // Released before anything stops being focusable, so focus leaving a control can't hop onto another granted one.
        if (!chromeMode && !chromeGrant.isEmpty) chromeGrant.release(fitmAccess)
        // The terminal screen first: when chrome mode ends the terminal can take focus again before the app bar / chips
        // stop being focusable (exitChrome moves focus there in between, so no focus hops through the chrome).
        term.setChromeFocusable(KeyRouting.termChromeFocusable(ready, chromeMode))
        term.terminalView?.let { tv ->
            // RC4-02: under a "park" card (connecting, no session, host key changed) or the reconnecting banner the
            // terminal stays the default focus, so a key that ends touch mode never lands on Back or the card's Cancel.
            val byDefault = KeyRouting.terminalFocusedByDefault(ready, chromeMode, cardIsPark())
            if (tv.isFocusedByDefault != byDefault) tv.isFocusedByDefault = byDefault
        }
        val on = KeyRouting.chromeFocusable(ready, chromeMode)
        setChromeFocusable(bar, on)
        setChromeFocusable(chips, on)
        if (::wbar.isInitialized) setChromeFocusable(wbar, on) // nav03: the workspace bar is chrome too (RC3-16 rule)
        // fix8-keys: while chrome mode is on every chrome control (incl. chips / suggestions rebuilt meanwhile) is focusable
        // in touch mode too, so a key reaches it without leaving touch mode.
        if (chromeMode) chromeGrant.grant(chromeFocusables(), fitmAccess)
        updateRing()
    }

    /**
     * F4-NIT-7: Ctrl+Tab ([forward]) / Ctrl+Shift+Tab from the terminal. The chrome becomes focusable and the terminal
     * doesn't (Tab / arrows stay among the app bar, chips, suggestion row and key bar), focus goes to the first / last
     * control in that order, and the focus ring shows where it is.
     */
    private fun enterChrome(forward: Boolean, chord: String) {
        val touchBefore = window.decorView.isInTouchMode
        // fix8b-ime (OBS-B): a visible soft keyboard is hidden first, while the terminal still has focus (its own connection
        // serves the request), and remembered for the key exit. Left up, the focus move below unbound it from the terminal
        // and dropped its back callback, so a later Back closed the workspace instead of hiding it (emulator L6).
        val imeUp = imeVisible()
        val hidOk = if (ChromeIme.hideOnEnter(imeUp)) term.hideKeyboard() else null
        imeHiddenForChrome = ChromeIme.rememberOnEnter(chromeMode, imeHiddenForChrome, imeUp)
        Log.i(KeyFocus.LOG_TAG, ChromeIme.imeLine("enter", chord, imeUp, imeHiddenForChrome, ChromeIme.enterDecision(imeUp), hidOk))
        // 1.2.8 fix61: where Ctrl+Tab was pressed (kept only across this chrome round trip; never the terminal itself)
        if (!chromeMode) chromeOrigin = currentFocus?.takeIf { it !== term.terminalView }?.let { java.lang.ref.WeakReference(it) }
        // 1.2.9 fix64: never "enter" on the control the chord was pressed on (Ctrl+Shift+Tab on ✕ showed no move).
        // fix65 (rev-vc56 NIT-1): read here, with chromeOrigin and before updateFocusPolicy(): making the terminal
        // unfocusable there can hand focus to a control Android picks (outside touch mode), which isn't where it was pressed.
        val from = currentFocus
        chromeMode = true
        chromeStartedAt = SystemClock.uptimeMillis()
        touchSinceChrome = false
        if (!cardGrant.isEmpty) cardGrant.release(fitmAccess)
        updateFocusPolicy() // chrome focusable + (fix8-keys) focusable in touch mode, the terminal not focusable
        val order = chromeFocusables()
        val target = order.getOrNull(KeyRouting.chromeEnterIndex(order.size, forward, order.indexOfFirst { it === from }))
        // fix8-keys (RC6-01): a plain requestFocus, in touch mode too. A modifier chord never leaves touch mode, and in touch
        // mode the old 2-argument addFocusables listed no chrome control at all (none was focusable in touch mode): the
        // target was null and every Ctrl+Tab after a tap ended chrome mode at once (fix7-ws's requestFocusFromTouch was
        // never reached, and it relied on the window manager agreeing to leave touch mode). Now the controls are granted
        // focusable-in-touch-mode for the length of chrome mode and the window's touch mode is left alone.
        val ok = target != null && target.requestFocus()
        keyDiag("chrome", chord, if (forward) KeyRouting.ENTER_CHROME else KeyRouting.ENTER_CHROME_BACK, touchBefore, target, ok,
            chromeGrant.size())
        if (!ok) { exitChrome(focusTerminal = true, reason = ChromeIme.EXIT_FAILED, cause = chord); return }
        ring().show()
    }

    private fun ring(): FocusRing = focusRing ?: FocusRing(window.decorView as ViewGroup, { v -> ringColor(v) },
        outsetFor = { v -> if (inCard(v)) dp(this, CARD_RING_OUTSET_DP) else 0 },
        skip = { v -> v === term.terminalView }).also { focusRing = it }

    /**
     * The focus ring shows in chrome mode (F4-NIT-7) and, RC4-02, while a keyboard works a state card: card up, terminal
     * not ready, no sheet / dialog, not in touch mode. Never over the terminal itself ([ring]'s skip).
     */
    private fun updateRing() {
        if (!built || isDestroyed) return
        val want = chromeMode || (resumed && cardUp() && !terminalReady() && !stage.hasOverlay() &&
            (!window.decorView.isInTouchMode || !cardGrant.isEmpty)) // fix8-keys: a key-driven card in touch mode, too
        if (want) ring().show() else focusRing?.hide()
    }

    /**
     * Esc / the chord again, or anything that ends chrome mode (touch, a sheet, pause, focus back on the terminal).
     * fix8b-ime: [reason] is a ChromeIme.EXIT_* (decides whether a keyboard hidden for chrome mode comes back); [cause] the
     * chord for the log.
     */
    private fun exitChrome(focusTerminal: Boolean, reason: Int, cause: String? = null) {
        if (!chromeMode) return
        val origin = chromeOrigin?.get()
        chromeOrigin = null
        chromeMode = false
        focusRing?.hide()
        chromeGrant.release(fitmAccess) // fix8-keys: first, so focus leaving a control can't land on another granted one
        term.setChromeFocusable(false) // the terminal is focusable again, the key bar / suggestions not
        // 1.2.8 fix61 (C40 emu54 row 3): a key exit of chrome mode entered from the find bar goes back to that bar control
        // (vc54 landed on Aa); else, or when it can't take focus, the terminal as before.
        // fix62 (rev-vc55 NIT-3): a chord that focused nothing (EXIT_FAILED) from a bar control stays in the bar too (DC-10).
        val keyExit = reason == ChromeIme.EXIT_KEY || reason == ChromeIme.EXIT_FAILED
        val toOrigin = origin != null && focusTerminal && terminalReady() &&
            KeyRouting.chromeReturnToOrigin(keyExit, term.isInSearchBar(origin),
                origin.isAttachedToWindow && origin.isShown && origin.isFocusable)
        val touch = window.decorView.isInTouchMode
        // fix62 (rev-vc55 SHOULD-2): in touch mode a bar button (focusable, not focusable-in-touch-mode) refuses
        // requestFocus; [focusTouchSafe] grants it for that one request.
        val backOk = toOrigin && focusTouchSafe(origin!!)
        if (focusTerminal && terminalReady() && !backOk) term.terminalView?.let { if (!it.isFocused) it.requestFocus() }
        // fix62 (SHOULD-3 / NIT-1): one clear line per key exit — origin, where focus went, whether the bar return worked.
        if (keyExit) Log.i(KeyFocus.LOG_TAG, KeyRouting.chromeReturnLine(ChromeIme.reasonName(reason), origin?.let { viewTag(it) },
            toOrigin, backOk, touch, currentFocus?.let { viewTag(it) }, currentFocus?.isFocused == true))
        updateFocusPolicy()
        if (backOk) { chromeExitKeySeq = keyDownSeq; chromeReturnCheck(origin!!) }
        // fix61: back on a bar control, a keyboard hidden for chrome mode isn't re-shown for the terminal (its show path
        // focuses the terminal); it is forgotten as for focus reaching somewhere by itself.
        chromeImeExit(if (backOk) ChromeIme.EXIT_FOCUS else reason, cause)
    }

    /**
     * 1.2.8 fix62 (rev-vc55 SHOULD-2): [v].requestFocus() that also works in touch mode: a find-bar button is focusable
     * but not focusable-in-touch-mode, so in touch mode the request fails. It gets focusable-in-touch-mode for this one
     * request and is set back right after (clearing that flag doesn't take focus away; the next touch / key decides).
     */
    private fun focusTouchSafe(v: View): Boolean {
        if (!window.decorView.isInTouchMode || v.isFocusableInTouchMode) return v.requestFocus()
        v.isFocusableInTouchMode = true
        val ok = v.requestFocus()
        v.isFocusableInTouchMode = false
        return ok
    }

    /**
     * 1.2.8 fix61: one frame later, focus is still on the find-bar control chrome mode returned to. If a focus move nobody
     * chose took it elsewhere inside the bar or dropped it (the vc54 Aa landing), it goes back once and the log says so;
     * never while chrome mode is back on, a sheet is up or the user already moved on to the terminal / another screen.
     * fix62 (rev-vc55 SHOULD-4): never once a key arrived after the exit (that move was the user's); the rule is
     * [KeyRouting.chromeReturnRecheck]. Every run logs a "chrome/return-check" line.
     */
    private fun chromeReturnCheck(origin: View) {
        window.decorView.postOnAnimation {
            if (isDestroyed) return@postOnAnimation
            val now = currentFocus
            val keySince = keyDownSeq != chromeExitKeySeq
            val go = KeyRouting.chromeReturnRecheck(chromeMode, stage.hasOverlay(), terminalReady(), keySince, now === origin,
                origin.isAttachedToWindow && origin.isShown, now == null, now != null && term.isInSearchBar(now))
            val ok = if (go) focusTouchSafe(origin) else null
            Log.i(KeyFocus.LOG_TAG, "chrome/return-check origin=${viewTag(origin)} now=${now?.let { viewTag(it) }} keySince=$keySince " +
                "reassert=$go ok=$ok touch=${window.decorView.isInTouchMode}")
        }
    }

    /**
     * fix8b-ime (OBS-B): chrome mode ended for [reason]. A soft keyboard hidden when it started comes back only on the key
     * exit (Esc / Ctrl+Tab / Ctrl+Shift+Tab) or a chord that focused nothing, through the terminal's own show path (focus +
     * showSoftInput = a fresh show: the input method serves the terminal again and registers its back callback anew),
     * posted one turn so the input start that follows focus reaching the terminal runs first. A touch (the tap decides),
     * a sheet, pause, focus reaching the terminal another way or the terminal stopping being ready forget it.
     */
    private fun chromeImeExit(reason: Int, cause: String?) {
        val hid = imeHiddenForChrome
        imeHiddenForChrome = false
        val ready = terminalReady()
        val label = ChromeIme.reasonName(reason) + (cause?.let { "/$it" } ?: "")
        Log.i(KeyFocus.LOG_TAG, ChromeIme.imeLine("exit", label, imeVisible(), hid, ChromeIme.exitDecision(reason, hid, ready), null))
        if (!ChromeIme.reshowOnExit(reason, hid, ready)) return
        term.post {
            if (isDestroyed) return@post
            val want = ChromeIme.reshowStillWanted(resumed, chromeMode, terminalReady(), stage.hasOverlay())
            val ok = if (want) term.showKeyboard() else null
            Log.i(KeyFocus.LOG_TAG, ChromeIme.imeLine("reshow", label, imeVisible(), true, if (want) "SHOW" else "SKIP", ok))
        }
    }

    /** fix8b-ime: the soft keyboard is on screen (window insets; false before the first layout). */
    private fun imeVisible(): Boolean =
        window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true

    /**
     * fix8b-ime (OBS-B) safety net, inside the workspace only (ui/kit's Stage / Back untouched). Every system Back that
     * neither the input method nor one of the app's own Back handlers (open sheets / dialogs) takes ends here: the
     * Activity's default callback asks the system, which calls back finishAfterTransition (API 33+; API 31/32's
     * onBackPressed ends here too). The workspace's own exits (app bar Back, Go to Hosts, last session closed) call
     * finish(), never this. If the window insets still say the soft keyboard is up, its back callback was lost (emulator
     * L6): hide it and stay. A second Back while it is still on screen after that hide leaves (ChromeIme.backAtActivity:
     * never a trap).
     */
    override fun finishAfterTransition() {
        if (built && !isDestroyed && !isFinishing) {
            val ime = imeVisible()
            val d = ChromeIme.backAtActivity(ime, backNetPending)
            val hid = if (d == ChromeIme.BACK_HIDE_IME) hideImeAnyRoute() else null
            Log.i(KeyFocus.LOG_TAG, ChromeIme.imeLine("back", "Back", ime, backNetPending, ChromeIme.backDecision(d), hid))
            if (d == ChromeIme.BACK_HIDE_IME) { backNetPending = true; return }
            WorkspaceNav.leaveToHome(this) // nav03 (E05): system Back = Hosts (an editor with changes asks first)
            return
        }
        super.finishAfterTransition()
    }

    /**
     * fix8b-ime: hide the soft keyboard whatever the input method thinks it serves: the window's insets controller (needs no
     * served view) and the input method manager with the window's token, then a fresh input start for a focused terminal so
     * its next tap / show is served again. Returns the input method manager's result (diagnostics only).
     */
    private fun hideImeAnyRoute(): Boolean {
        window.insetsController?.hide(android.view.WindowInsets.Type.ime())
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val ok = imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0) == true
        term.terminalView?.let { tv -> if (tv.isFocused) imm?.restartInput(tv) }
        return ok
    }

    /** Keyboard order of the chrome: app bar, session chips, then the terminal screen's suggestion row and key bar. */
    private fun chromeFocusables(): List<View> {
        val out = ArrayList<View>()
        // fix8-keys (RC6-01): every focusable control, in touch mode too (the 2-argument addFocusables lists only
        // focusable-in-touch-mode views there, i.e. none of these: KeyFocus.collectAllFocusables).
        val mode = KeyFocus.collectAllFocusables(window.decorView.isInTouchMode)
        bar.addFocusables(out, View.FOCUS_FORWARD, mode)
        chips.addFocusables(out, View.FOCUS_FORWARD, mode)
        val tv = term.terminalView
        term.addFocusables(out, View.FOCUS_FORWARD, mode)
        if (::wbar.isInitialized) wbar.addFocusables(out, View.FOCUS_FORWARD, mode) // nav03: then the workspace bar
        out.removeAll { it === tv || !it.isShown }
        return out
    }

    /**
     * Ring colour: the terminal screen's chrome follows the terminal theme ([TerminalScreen.focusRingColor]); the ws
     * chrome (app bar, chips) uses cl_ws_accent #F4B544 = 10.70:1 on ws_bg #0A0D11, 9.60:1 on ws_chip; light (term-polish):
     * term_light_accent #B07A12.
     */
    private fun ringColor(v: View): Int {
        var p: android.view.ViewParent? = v.parent
        while (p != null) {
            if (p === term) return term.focusRingColor()
            p = p.parent
        }
        return Ui.color(this, wc(R.color.cl_ws_accent))
    }

    private fun setChromeFocusable(v: View, on: Boolean) {
        if (v.isClickable && v.isFocusable != on) v.isFocusable = on
        if (v is ViewGroup) for (i in 0 until v.childCount) setChromeFocusable(v.getChildAt(i), on)
    }

    /**
     * RC3-02 guard: a hardware key while the terminal is ready goes to the terminal, even if focus sits on the app bar
     * (Space / Enter must never press Back). System keys (Back, volume, media...), open sheets / dialogs and text fields
     * keep the normal path. The decision is [KeyRouting.route] (JVM-tested, RC3-16).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (inputVeiled) true /* sec-0.4 L-5 */ else { noteKeyDown(event); routeKey(event, preIme = false) || super.dispatchKeyEvent(event) }

    /** 1.2.8 fix62 (rev-vc55 SHOULD-4): count each distinct key DOWN once (pre-IME + normal dispatch see the same event). */
    private fun noteKeyDown(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN) return
        val sig = KeyRouting.keyDownSig(event.downTime, event.eventTime, event.keyCode, event.repeatCount)
        if (sig != lastKeyDownSig) { lastKeyDownSig = sig; keyDownSeq++ }
    }

    /**
     * fix8-keys (RC6-01): a touch ends keyboard-driven focus BEFORE the touched view handles it: chrome mode ends (its
     * controls stop being focusable-in-touch-mode) and a key-driven card's grant is released, so a single tap still
     * presses what it lands on (KeyFocus.onTouch). Chrome mode can now be on while the window is in touch mode, where no
     * touch-mode change would announce the tap.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (inputVeiled) return true // sec-0.4 L-5: veiled by the app lock — no tap reaches the screen
        if (built && !isDestroyed) {
            val t = KeyFocus.onTouch(ev.actionMasked, chromeMode, !cardGrant.isEmpty)
            if (t != KeyFocus.TOUCH_NONE) {
                val touchBefore = window.decorView.isInTouchMode
                if (t and KeyFocus.TOUCH_EXIT_CHROME != 0) {
                    touchSinceChrome = true
                    exitChrome(focusTerminal = false, reason = ChromeIme.EXIT_TOUCH)
                    focusTerminalIfReady() // as the touch-mode path always did; a text field / sheet keeps its focus
                }
                if (t and KeyFocus.TOUCH_RELEASE_CARD != 0) { cardGrant.release(fitmAccess); updateRing() }
                keyDiag("touch", "down", if (t and KeyFocus.TOUCH_EXIT_CHROME != 0) KeyRouting.EXIT_CHROME else KeyRouting.CONSUME,
                    touchBefore, null, null)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * fix7-ws RC5-03: [termBody]'s dispatchKeyEventPreIme (focus in the terminal, its suggestion row / key bar or a state
     * card): the reserved chords and the release of one claimed there ([KeyRouting.preImeClaims]) go through the same
     * routing before the IME sees them. Consumed only when the routing claims the key; otherwise the normal path follows
     * (the routing has no side effect then), so nothing is handled twice.
     */
    private fun preImeKey(event: KeyEvent): Boolean {
        if (!built || isDestroyed) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val kind = KeyRouting.kind(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed, event.isMetaPressed)
        val upClaimed = upLatch.claimedPreIme(event.keyCode)
        if (!KeyRouting.preImeClaims(event.isSystem, kind, down, upClaimed)) return false
        return routeKey(event, preIme = true)
    }

    /** [routeKeyInner], remembering whether a consumed press was claimed before the IME (its release is claimed there). */
    private fun routeKey(event: KeyEvent, preIme: Boolean): Boolean {
        routingPreIme = preIme
        val handled = routeKeyInner(event)
        if (handled && event.action == KeyEvent.ACTION_DOWN) upLatch.afterHandledDown(event.keyCode, preIme)
        return handled
    }

    /**
     * The workspace's own key routing; true = consumed. For the keys [KeyRouting.preImeClaims] passes (reserved chords,
     * claimed releases) false means nothing was done: they never take the TO_TERMINAL branch (KeyRoutingTest).
     */
    private fun routeKeyInner(event: KeyEvent): Boolean {
        val tv = if (built && !isDestroyed) term.terminalView else null
        if (tv != null) {
            val down = event.action == KeyEvent.ACTION_DOWN
            if (!down && upLatch.takeUp(event.keyCode)) return true
            // 1.2.8 fix63 (rev-vc55b SHOULD-1): auto-repeats of a handled press (e.g. a held Esc after chrome mode went back
            // to a find-bar control) are swallowed, never typed into the shell nor moving focus; a stale arm is dropped.
            if (down && upLatch.swallowDown(event.keyCode, event.repeatCount)) return true
            val f = currentFocus
            // keys04 (0.4 P-10): app chords before the shell / KeyRouting. kf = where this key would go: TERMINAL when the
            // routing below would type it into the shell (the terminal, or anything but a real text field outside chrome
            // mode while the terminal is ready); a view / nothing fires only after the normal path declined it (late).
            val kf = when {
                f === tv -> ChordFocus.TERMINAL
                f != null && f.onCheckIsTextEditor() -> ChordFocus.TEXT
                !chromeMode && terminalReady() -> ChordFocus.TERMINAL
                f == null -> ChordFocus.NONE
                else -> ChordFocus.VIEW
            }
            if (stage.keys.route(event, kf)) return true
            val kind = KeyRouting.kind(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed,
                event.isMetaPressed)
            // fix6: Ctrl+PageDown / Ctrl+PageUp = next / previous session (chip order), from the terminal, a state card or
            // chrome mode; one switch per press; swallowed with a single session; never typed into the shell.
            val sr = KeyRouting.sessionRoute(event.isSystem, kind, down, event.repeatCount, stage.hasOverlay(), infos.size,
                f === tv, f?.onCheckIsTextEditor() == true)
            if (sr != KeyRouting.DEFAULT && KeyFocus.logsKey(kind, sr, down, event.repeatCount)) {
                // fix8-keys diagnostics: the switch itself happens below; the +1f line shows the selected session's focus.
                keyDiag("session", KeyFocus.chordName(kind) ?: "?", sr, window.decorView.isInTouchMode, f, null)
            }
            when (sr) {
                KeyRouting.SESSION_NEXT -> { upLatch.arm(event.keyCode); stepSession(+1); return true }
                KeyRouting.SESSION_PREV -> { upLatch.arm(event.keyCode); stepSession(-1); return true }
                KeyRouting.CONSUME -> { if (down) upLatch.arm(event.keyCode); return true }
            }
            // 1.2 int12 (term12 N8): a focused find-bar button (not its field) is pressed by Enter / Space / D-pad centre
            // from a hardware keyboard instead of the key being typed into the shell below. First press clicks; repeats
            // and the release are swallowed (upLatch).
            if (KeyRouting.findBarPress(event.isSystem, event.keyCode, event.isCtrlPressed, event.isAltPressed,
                    event.isMetaPressed, stage.hasOverlay(), f != null && f !== tv && term.isInSearchBar(f),
                    f?.onCheckIsTextEditor() == true)) {
                if (down) {
                    upLatch.arm(event.keyCode)
                    if (event.repeatCount == 0) f?.performClick()
                }
                return true
            }
            // 1.2.7 fix60 (rev-vc54 MUST-1): a bare Shift / Ctrl / Alt / Meta on a find-bar button (e.g. the Shift release
            // after Shift+Tab from the field) never takes the TO_TERMINAL branch below, which pulled focus to the terminal.
            if (KeyRouting.findBarModifier(event.isSystem, event.keyCode, stage.hasOverlay(),
                    f != null && f !== tv && term.isInSearchBar(f), f?.onCheckIsTextEditor() == true)) return false
            // 1.2.5 fix58 (C38 DC-10): Tab / arrows on a focused find-bar button move focus inside the bar (never the shell)
            if (KeyRouting.findBarNav(event.isSystem, event.keyCode, event.isCtrlPressed, event.isAltPressed,
                    event.isMetaPressed, stage.hasOverlay(), f != null && f !== tv && term.isInSearchBar(f),
                    f?.onCheckIsTextEditor() == true)) return false
            // Key bar / chips / app bar buttons included: on a hardware keyboard Tab, arrows, Space and Enter are shell keys
            // (outside chrome mode, F4-NIT-7).
            when (KeyRouting.route(event.isSystem, kind, down, event.repeatCount, terminalReady(), stage.hasOverlay(), true,
                    f === tv, f?.onCheckIsTextEditor() == true, chromeMode)) {
                KeyRouting.TO_TERMINAL -> {
                    if (!tv.hasFocus()) tv.requestFocus()
                    return tv.dispatchKeyEvent(event)
                }
                KeyRouting.ENTER_CHROME -> {
                    upLatch.arm(event.keyCode); enterChrome(forward = true, chord = KeyFocus.chordName(kind) ?: "?"); return true
                }
                KeyRouting.ENTER_CHROME_BACK -> {
                    upLatch.arm(event.keyCode); enterChrome(forward = false, chord = KeyFocus.chordName(kind) ?: "?"); return true
                }
                KeyRouting.EXIT_CHROME -> {
                    upLatch.arm(event.keyCode)
                    val touchBefore = window.decorView.isInTouchMode
                    exitChrome(focusTerminal = true, reason = ChromeIme.EXIT_KEY, cause = KeyFocus.chordName(kind)) // fix8b-ime: re-shows a hidden keyboard
                    // fix62 (rev-vc55 NIT-1): where focus actually went (a bar control after a return), not always the terminal
                    val landed = currentFocus
                    keyDiag("chrome", KeyFocus.chordName(kind) ?: "?", KeyRouting.EXIT_CHROME, touchBefore, landed, landed?.isFocused)
                    return true
                }
                KeyRouting.CONSUME -> return true
            }
            // RC4-02 (fix5): terminal not ready, a state card up. The dead terminal eats every key, so a navigation key
            // that lands on it (or on nothing) moves focus to the card instead; keys pressed before the card appeared
            // never press the button focus moved to. Typing keys stay with the terminal (never Back, RC3-02).
            if (!terminalReady()) {
                val claimed = upLatch.holds(event.keyCode) && !(down && event.repeatCount == 0)
                when (KeyRouting.cardRoute(event.isSystem,
                        KeyRouting.isNavKey(event.keyCode, event.isCtrlPressed, event.isAltPressed, event.isMetaPressed),
                        cardUp(), stage.hasOverlay(), f === tv, f == null, down, event.repeatCount, event.downTime, cardShownAt,
                        claimed)) {
                    KeyRouting.TO_CARD -> { upLatch.arm(event.keyCode); focusCard(KeyFocus.chordName(kind) ?: "nav"); return true }
                    KeyRouting.CONSUME -> return true
                }
            }
        }
        return false
    }

    /*
     * fix6's onProvideKeyboardShortcuts (the system helper's "Consolu" group of 11 chords: session switch, chrome mode in /
     * out, Shift+PageUp / PageDown scrollback, the terminal's Ctrl+Shift = / - / C / V) moved in 0.4 (keys04, P-10): the
     * same 11 rows are list-only rows of ui/kit/ChordSets.WORKSPACE (group "Terminal"), which BaseActivity lists for this
     * screen together with the new Ctrl+Shift chords — one list, nothing shown twice.
     */

    // ------------------------------------------------------------------------------------- RC4-02: the state card

    /** A state card (or the reconnecting banner, with its Retry now) is over the terminal. */
    private fun cardUp(): Boolean = cardKey != null || bannerWanted

    /** "Park" card: the terminal stays the default focus and nothing takes focus by itself (see KeyRouting.cardTakesFocus). */
    private fun cardIsPark(): Boolean = (cardKey != null && !cardAct) || (cardKey == null && bannerWanted)

    /** The control a navigation key from the terminal lands on: the card's primary, else its first control. */
    private fun cardTarget(): View? = when {
        cardKey != null -> cardPrimary?.takeIf { it.isAttachedToWindow && it.isShown } ?: OverlayFocus.first(card)
        bannerWanted && banner.visibility == View.VISIBLE -> bannerAction
        else -> null
    }

    /**
     * Key path only (cardRoute TO_CARD). fix8-keys (RC6-01): like [enterChrome], without leaving touch mode: the card's
     * controls are granted focusable-in-touch-mode while the keyboard drives the card (released by a touch DOWN, the card
     * going, chrome mode), then a plain requestFocus. Was requestFocusFromTouch (fix7-ws), which depends on the window
     * manager agreeing to leave touch mode.
     */
    private fun focusCard(chord: String) {
        val touchBefore = window.decorView.isInTouchMode
        val t = cardTarget()
        if (t != null) cardGrant.grant(cardControls(t), fitmAccess)
        val ok = t?.requestFocus()
        keyDiag("card", chord, KeyRouting.TO_CARD, touchBefore, t, ok, cardGrant.size())
        updateRing()
    }

    /** The keyboard stops of the state card (its buttons, or the reconnecting banner's action), [t] always included. */
    private fun cardControls(t: View): List<View> {
        val out = ArrayList<View>()
        if (cardKey != null) OverlayFocus.collect(card, out)
        if (out.none { it === t }) out.add(t)
        return out
    }

    // ------------------------------------------------------------------------- fix8-keys: ConsoluKeys diagnostics

    /**
     * One `ConsoluKeys` line per chord decision on the chrome / card / session path (and the touch / touch-mode exits of
     * chrome mode), then one a frame later with where focus really is. No key that goes to the shell, no characters, no
     * host / user names: chord name, decision, touch mode before > after, target role/class#id, requestFocus result.
     */
    private fun keyDiag(path: String, chord: String, decision: Int, touchBefore: Boolean, target: View?, ok: Boolean?,
                        granted: Int = -1) {
        val p = if (routingPreIme && path != "touch" && path != "tmode") "$path/pre" else path
        Log.i(KeyFocus.LOG_TAG, KeyFocus.diagLine(p, chord, KeyFocus.decisionName(decision), touchBefore,
            window.decorView.isInTouchMode, target?.let { viewTag(it) }, ok, granted))
        window.decorView.postOnAnimation {
            if (!isDestroyed) Log.i(KeyFocus.LOG_TAG, KeyFocus.diagFocusLine(p, chord, currentFocus?.let { viewTag(it) },
                window.decorView.isInTouchMode, chromeMode))
        }
    }

    /** "<role>/<class>#<id>@<index in the chrome order>" for the log; role = bar, chip, sugg, keybar, card, term, other. */
    private fun viewTag(v: View): String {
        // 1.2.8 fix63 (rev-vc55b NIT-4): find-bar views log as find/<class>#<field|count|case|older|newer|close>, so a
        // chrome/return line tells ✕ from ↑ / ↓ (they have no view id). Fixed names only, never user text.
        val find = term.searchControlName(v)
        val role = when {
            v === term.terminalView -> "term"
            find != null -> "find"
            OverlayFocus.within(v, bar) -> "bar"
            OverlayFocus.within(v, chips) -> "chip"
            OverlayFocus.within(v, term.keyBar) -> "keybar"
            inCard(v) || v === bannerAction -> "card"
            OverlayFocus.within(v, term) -> "sugg"
            else -> "other"
        }
        val cls = v.javaClass.simpleName.ifEmpty { v.javaClass.superclass?.simpleName ?: "?" }
        val id = find ?: if (v.id == View.NO_ID) "-" else try { resources.getResourceEntryName(v.id) } catch (e: android.content.res.Resources.NotFoundException) { Integer.toHexString(v.id) }
        val idx = if (chromeMode) chromeFocusables().indexOfFirst { it === v } else -1
        return "$role/$cls#$id" + (if (idx >= 0) "@$idx" else "")
    }

    private fun inCard(v: View): Boolean = OverlayFocus.within(v, coverCard) || OverlayFocus.within(v, dockCard)

    /** A card control's identity across a rebuild: its text (all card buttons are TextViews), else its description. */
    private fun labelOf(v: View): String? = (v as? TextView)?.text?.toString()?.takeIf { it.isNotEmpty() } ?: v.contentDescription?.toString()

    /**
     * Before the card's views are removed or hidden while one of them holds focus: put focus on the terminal (focusable,
     * no keyboard, no ring) so Android doesn't hand it to the first focusable view — the app bar's Back, where a later
     * Enter would close the workspace.
     */
    private fun parkFocus() {
        val tv = term.terminalView ?: return
        if (tv.isFocusable && !tv.isFocused) tv.requestFocus()
    }

    /**
     * Shows the opaque cover ([dockIt] = false) or the bottom card over the terminal, and empties the card for a
     * (re)build. [kind] + the session make the card's identity: a new identity is a new card ([cardShownAt], and an act
     * card's focus turn); the same one is a rebuild, which keeps the focused control.
     */
    private fun beginCard(dockIt: Boolean, kind: String, act: Boolean) {
        val key = (currentId ?: "") + "/" + kind
        val f = currentFocus
        val had = f != null && inCard(f)
        // fix8-keys: the old controls go; if the keyboard drove them, the rebuilt card's get the same grant (settleCardFocus).
        val keyDriven = !cardGrant.isEmpty
        if (keyDriven) cardGrant.release(fitmAccess)
        cardRegrant = cardRegrant || (had && keyDriven)
        if (had) parkFocus()
        if (dockIt) showDock() else showCover()
        card.removeAllViews()
        cardPrimary = null
        progressTitleV = null
        cardAct = act
        val isNew = key != cardKey
        if (isNew) {
            cardKey = key
            cardShownAt = SystemClock.uptimeMillis()
            cardFocusPending = act
        }
        cardHadFocus = cardHadFocus || had
        cardRestore = if (had && !isNew) labelOf(f!!) else if (isNew) null else cardRestore
    }

    /**
     * After a card (re)build: the act card's primary is the window's default focus; focus that was on the card goes back
     * to the same control (or the new card's main one); a new act card takes focus once (resumed, window focused, no
     * sheet, not in touch mode — KeyRouting.cardTakesFocus).
     */
    private fun settleCardFocus() {
        if (!built || isDestroyed) return
        if (cardKey == null) { cardHadFocus = false; cardRestore = null; cardRegrant = false; updateRing(); return }
        if (cardAct) cardPrimary?.let { if (!it.isFocusedByDefault) it.isFocusedByDefault = true }
        val had = cardHadFocus
        val restore = cardRestore
        val regrant = cardRegrant
        cardHadFocus = false; cardRestore = null; cardRegrant = false
        if (had && !stage.hasOverlay()) {
            val f = currentFocus
            if (f == null || f === term.terminalView) {
                // The same control after a rebuild of the same card; a new act card's main control; a new park card
                // (e.g. connecting after Try again) leaves focus parked, so a second Enter can't press its Cancel.
                val same = restore?.let { l -> ArrayList<View>().also { OverlayFocus.collect(card, it) }.firstOrNull { labelOf(it) == l } }
                (same ?: if (cardAct) cardTarget() else null)?.let { v ->
                    // fix8-keys: a key-driven card rebuilt in touch mode: its new controls must be focusable in touch mode.
                    if (regrant) cardGrant.grant(cardControls(v), fitmAccess)
                    v.requestFocus()
                }
            }
            cardFocusPending = false
        } else if (cardFocusPending && resumed && hasWindowFocus() && !stage.hasOverlay()) {
            cardFocusPending = false
            if (KeyRouting.cardTakesFocus(cardAct, true, window.decorView.isInTouchMode, false)) cardTarget()?.requestFocus()
        }
        updateRing()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // BaseActivity never recreates this screen on an app night flip while its mode is forced ([forcedNight]).
        super.onConfigurationChanged(newConfig) // no recreate (manifest configChanges): the terminal keeps its state
        // term-polish: a dark workspace under Match app whose app theme turned light (BaseActivity skips dark chrome).
        if (wsDark && recreateForColours()) return
        renderBar(); updateCompact()
    }

    /**
     * Landscape: a 48 dp bar without the sub-line. The session chips step aside while the keyboard is up in landscape,
     * and in portrait when keeping them would leave the terminal under [MIN_TERM_DP] (ux-fix BUG-04: the IME now pushes
     * the key bar + suggestion row up and shrinks the terminal; at 13 sp on a 393 x 870 dp phone with a 300 dp keyboard
     * that is 16 rows with the two-row bar, 18 compact, by the layout formula — chips kept would cost 2–3 more). They
     * come back when the IME closes; the app bar still names the session.
     */
    private fun updateCompact() {
        if (!built) return
        val land = Ui.isLandscape(this)
        val v = dp(this, if (land) 0 else 4)
        if (bar.paddingTop != v) { bar.setPadding(bar.paddingLeft, v, bar.paddingRight, v); bar.minimumHeight = dp(this, if (land) 48 else 56) }
        val ime = window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
        val vis = if (chipsWanted && !(ime && (land || chipsSqueezeTerminal()))) View.VISIBLE else View.GONE
        if (chipScroll.visibility != vis) chipScroll.visibility = vis
        updateWbar()
    }

    /**
     * 0.3 nav03: the workspace bar shows with a session selected, the soft keyboard down (the terminal keeps its rows
     * while typing; mock 03) and room for it: the terminal keeps ≥ [WBAR_MIN_TERM_DP] with it (window content minus app
     * bar, chip row when shown, the screen's suggestion row + key bar and the bar). Landscape phones fall under it.
     * Nothing here depends on the bar's own visibility: no feedback loop.
     */
    private fun updateWbar() {
        if (!built || !::wbar.isInitialized) return
        val vis = if (wbarWanted && !imeVisible() && wbarFits()) View.VISIBLE else View.GONE
        if (wbar.visibility != vis) wbar.visibility = vis
    }

    private fun wbarFits(): Boolean {
        val content = wsRoot.height - wsRoot.paddingTop - wsRoot.paddingBottom
        if (content <= 0) return !Ui.isLandscape(this)
        val chipsH = if (chipScroll.visibility == View.VISIBLE) dp(this, 52) else 0
        val left = content - bar.height - chipsH - dp(this, 48) - term.keyBar.height - dp(this, WorkspaceBar.HEIGHT_DP)
        return left >= dp(this, WBAR_MIN_TERM_DP)
    }

    /** nav03: a workspace-bar tab. Terminal = this screen (nothing to do); Files / Editor = WorkspaceNav switches. */
    private fun onWbarTab(tab: WorkspaceBar.Tab) {
        val s = currentInfo() ?: return
        when (tab) {
            WorkspaceBar.Tab.TERMINAL -> {}
            WorkspaceBar.Tab.FILES -> filesTab(s)
            WorkspaceBar.Tab.EDITOR -> WorkspaceNav.editorTab(this, s.id, s.host.id, asRoot = false) { filesTab(s) }
            WorkspaceBar.Tab.GLANCE -> com.lulabs.consolu.ui.glance.GlanceLauncher.open(this, s.id, s.host.id) // 0.5 seam (C10)
        }
    }

    /**
     * keys04 (0.4 P-10): a workspace chord (ui/kit/ChordSets.WORKSPACE) = the same call as its button / menu item / key-bar
     * key: Ctrl+Shift+W = ⋮ → Disconnect (asks first, as on touch); Ctrl+Shift+S = the key bar's Snippets key (not connected
     * → its snack); Ctrl+Shift+T = the "+" picker; Ctrl+Shift+] / [ = Ctrl+PageDown / PageUp (no-op with one session).
     */
    private fun onChord(id: String) {
        val s = currentInfo()
        when (id) {
            ChordSets.WS_NEW_SESSION -> onNewSessionRequested(bar)
            ChordSets.WS_CLOSE_SESSION -> if (s != null) closeSession(s, confirm = true)
            ChordSets.WS_NEXT_SESSION -> stepSession(+1)
            ChordSets.WS_PREV_SESSION -> stepSession(-1)
            ChordSets.WS_FILES -> onWbarTab(WorkspaceBar.Tab.FILES)
            ChordSets.WS_EDITOR -> onWbarTab(WorkspaceBar.Tab.EDITOR)
            ChordSets.WS_SNIPPETS -> onSnippetsRequested()
            ChordSets.WS_FORWARDS -> if (s != null) openForwards(s)
        }
    }

    /** The Files tab: a Files screen already showing this session keeps its folder; else it opens at the shell's. */
    private fun filesTab(s: SessionInfo) {
        if (s.state != SessionState.CONNECTED) { stage.snack(getString(R.string.term_ws_files_offline)); return }
        FilesEntry.open(this, s.id, if (WorkspaceNav.filesShowing(this, s.id)) null else filesPath(s))
    }

    /**
     * Terminal height if the chip row stayed: window content (already minus the IME) - app bar - chip row (48 dp + 4)
     * - the screen's own chrome (suggestion row + key bar). Independent of the chips' own visibility: no feedback loop.
     */
    private fun chipsSqueezeTerminal(): Boolean {
        val content = wsRoot.height - wsRoot.paddingTop - wsRoot.paddingBottom
        if (content <= 0) return false
        val left = content - bar.height - dp(this, 52) - dp(this, 48) - term.keyBar.height
        return left < dp(this, MIN_TERM_DP)
    }

    /**
     * rc3-fix (UX review S5): snackbars sit above the key bar + suggestion row (and the IME), not over them. Lift =
     * distance from the terminal area's bottom edge to the stage's inset bottom; Stage adds the system-bar / IME inset.
     */
    private fun updateSnackLift() {
        if (!built) return
        val frame = (term.terminalView?.parent as? View) ?: return
        val a = IntArray(2); frame.getLocationInWindow(a)
        val b = IntArray(2); stage.getLocationInWindow(b)
        val inset = stage.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars() or
            android.view.WindowInsets.Type.ime())?.bottom ?: 0
        var lift = (b[1] + stage.height - inset - (a[1] + frame.height)).coerceAtLeast(0)
        // RC9-E18 (lane fix10b-core): a docked card (session ended / failed, over the terminal's bottom) — the snack sits
        // just above the card instead of over its title + status (「Session ended」 was hidden for the snack's lifetime).
        // Only when the card leaves room above it for a snack (≥ 120 dp), else the old place (landscape, tall cards).
        if (dock.visibility == View.VISIBLE && dockScroll.height > 0) {
            val d = IntArray(2); dockScroll.getLocationInWindow(d)
            if (d[1] - b[1] >= dp(this, 120)) lift = maxOf(lift, b[1] + stage.height - inset - d[1] + dp(this, 4))
        }
        if (stage.snackLiftPx != lift) stage.snackLiftPx = lift
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_SESSION)?.let { currentId = it; pendingHostId = null }
        takeCdExtra(intent)
        takeTypeExtra(intent)
        takeOldSettingsExtra(intent) // fix44 (UX42-1): shown by onResume, which follows
        sync()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        currentId?.let { outState.putString(SI_CURRENT, it) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (recreateForColours()) return // term-polish: Settings → Terminal → Colours changed meanwhile
        sync() // fix44 (UX42-3): resumed = true first, so this also shows the gone-host notices queued while away
        showOldSettingsNote() // fix44 (UX42-1)
    }

    override fun onPause() {
        if (built) term.closeTransientWindows() // sec-0.4 L-7: no selection handles / key bubble left above a later veil
        exitChrome(focusTerminal = false, reason = ChromeIme.EXIT_PAUSE) // F4-NIT-7: another screen / the recents: come back to the terminal
        if (!cardGrant.isEmpty) cardGrant.release(fitmAccess) // fix8-keys: the keyboard no longer drives the card
        backNetPending = false // fix8b-ime
        resumed = false
        updateRing() // RC4-02: no card ring while away
        ticker.removeCallbacksAndMessages(null)
        super.onPause()
    }

    override fun onDestroy() {
        window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        window.decorView.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        window.decorView.viewTreeObserver.removeOnTouchModeChangeListener(touchModeListener)
        focusRing?.hide()
        sm.removeListener(this)
        TermSessions.removeListener(termListener)
        Backend.stores(this).settings.removeListener(settingsListener)
        Backend.stores(this).snippets.removeListener(snippetsListener)
        try { sm.forwards.removeListener(forwardsListener) } catch (e: RuntimeException) {}
        ticker.removeCallbacksAndMessages(null)
        // The TerminalSessions keep running in TermSessions; only detach them from this screen.
        if (built) for (id in ArrayList(shown.keys)) term.removeSession(id)
        shown.clear()
        super.onDestroy()
    }

    override fun finish() {
        // rc3-fix (UX review S12): the one-time notification ask comes here, the first time the user leaves the
        // workspace with a connected session (when the sessions notification starts to matter), not before the first
        // connect. Asked once (UiPrefs.notifAsk); the screen closes whatever the answer.
        if (!finishing && sm.sessions().any { it.state == SessionState.CONNECTED } && flow.notificationsAskDue()) {
            finishing = true
            flow.askNotificationsOnce { finishNow() }
            return
        }
        finishNow()
    }

    private var finishing = false

    private fun finishNow() {
        val p = UiPrefs.get(this)
        if (!p.keptAliveTipSeen && sm.sessions().any { it.isLive }) {
            p.keptAliveTipSeen = true
            // 1.0 (home10): the activity's context, not the application's — the words resolve in the in-app language / config
            // like the rest of this screen. The text toast itself is drawn by the system (targetSdk 36), so its size follows
            // the system font scale, not the in-app Text size (named in the lane file).
            Toast.makeText(this, R.string.cl_ws_kept_alive, Toast.LENGTH_SHORT).show()
        }
        // fix5 (RC4 observation, Xiaomi 11:23): Back from the workspace once left the app for the previous one instead
        // of showing Hosts. No code path makes the workspace its task's root (MainActivity never finishes; the editor's
        // Save & connect starts the workspace on top of it; fix6: MainActivity is singleTop and its own guard keeps it
        // one per task), but if it ever is (the system dropped Hosts' record, a launcher quirk), leaving it goes to
        // Hosts, never out of the app.
        if (isTaskRoot && !navHomeStarted) startActivity(Intent(this, com.lulabs.consolu.ui.MainActivity::class.java))
        super.finish()
    }

    /** nav03 (WorkspaceNav.leaveToHome): Back from this screen — the usual finish (one-time notification ask included). */
    internal fun finishFromNav(homeStarted: Boolean) { navHomeStarted = homeStarted; finish() }

    /** nav03: closed from another screen's Back (Files → Hosts) while behind it: no ask (it comes on a later leave). */
    internal fun finishForNav(homeStarted: Boolean) { navHomeStarted = homeStarted; finishNow() }

    // ------------------------------------------------------------------------------------------------ layout
    private fun build() {
        val c = this
        val root = Ui.vbox(c)
        wsRoot = root
        root.setBackgroundColor(Ui.color(c, wc(R.color.cl_ws_bg)))

        bar = AppBar(c, dark = wsDark).nav(R.drawable.ic_cl_back, getString(R.string.cl_back), wc(R.color.cl_ws_text)) {
            WorkspaceNav.leaveToHome(this) // nav03 (E05): Back = Hosts; every workspace screen closes, sessions keep running
        }
        bar.titleWrap = false // 1.0 fix45: the host name stays one line here (the sub-line has its own 2-line rule below)
        // term-polish (0.2): Files for the selected session, at its shell's folder when known ([openFiles]).
        filesBtn = Controls.iconButton(c, R.drawable.ic_cl_folder, getString(R.string.cl_ws_files), wc(R.color.cl_ws_text)) {
            Haptics.tap(it); openFiles(currentInfo())
        }
        bar.action(filesBtn)
        // 1.2.26 C61-B (fix89 item 1, owner ask Nov 23): a one-tap Disconnect for the session on screen, between Files and ⋮
        // (48 dp target like its neighbours, cl_ws_text icon = the measured ws pairs). Same path as the ⋮ menu's
        // Disconnect row (kept): closeSession(s, confirm = true) — the "Disconnect from %s?" confirm + unsaved-files line.
        disconnectBtn = Controls.iconButton(c, R.drawable.ic_cl_power, getString(R.string.fx89_ws_disconnect_cd), wc(R.color.cl_ws_text)) {
            Haptics.tap(it); currentInfo()?.let { s -> closeSession(s, confirm = true) }
        }
        bar.action(disconnectBtn)
        bar.action(Controls.iconButton(c, R.drawable.ic_cl_more, getString(R.string.cl_more), wc(R.color.cl_ws_text)) { showMenu() })
        // 1.0 fix41 (dev-phone-vc39b SHOULD-9: at 2.0× the sub-line showed only 「consolu • 🛡」): at Text size ≥ 1.5× it may take
        // 2 lines, so the route and the shell-open time show whole ([fitSubLine])
        if (Ui.hugeText(c)) bar.subV.maxLines = 2
        root.addView(bar, lp(MATCH, WRAP))
        // NIT-04: the sub-line is fitted to the title column's width; re-fit when that width changes (first layout,
        // rotation, split screen). The column's width comes from the bar's weights, not from the text: no loop.
        (bar.subV.parent as View).addOnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) v.post { if (!isDestroyed) renderBar() }
        }

        chips = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 12, 0, 12, 4) }
        chipScroll = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // fix7-ws RC5-02: scroll containers are focusable by default and become a Tab stop themselves (a ring around
            // nothing) whenever no child can take focus. Only the chips are stops; the row still follows a focused chip.
            isFocusable = false
            addView(chips)
        }
        root.addView(chipScroll, lp(MATCH, WRAP))

        // RC4-02 (fix5): while a state card is up and the terminal isn't ready, the terminal leaves keyboard navigation
        // (Tab / arrows cycle the card's buttons and the app bar). It stays focusable: long-press word selection under
        // the card needs requestFocus() to succeed (termux startTextSelectionMode, F4-NIT-8 / RC3-07).
        val body = object : FrameLayout(c) {
            // fix7-ws RC5-03: the app's chords before the IME (see preImeKey).
            override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean =
                if (inputVeiled) true /* sec-0.4 L-5 */ else { noteKeyDown(event); preImeKey(event) || super.dispatchKeyEventPreIme(event) }

            override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
                val from = views.size
                super.addFocusables(views, direction, focusableMode)
                val tv = term.terminalView ?: return
                if (cardUp() && !terminalReady()) for (i in views.size - 1 downTo from) if (views[i] === tv) views.removeAt(i)
            }
        }
        termBody = body
        // Mock 03: the terminal is dark by default; term-polish: Settings → Terminal → Colours can make it light.
        term = TerminalScreen(c, if (wsDark) TermPalette.DARK else TermPalette.LIGHT)
        term.setHost(this)
        // 1.1 term11 (UX10-18): the find bar takes Back while it is open (keyboard first: the IME eats the first Back).
        val searchBack = BackHandle(this, { term.closeSearch() })
        term.setSearchListener { open -> searchBack.set(open) }
        term.setTabsVisible(false)
        term.setExitBannerEnabled(false)
        body.addView(term, Ui.flp(MATCH, MATCH))

        banner = LiveBox(c, horizontal = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 48)
            Ui.pad(this, 14, 0, 4, 0)
            background = Ui.round(c, Ui.color(c, wc(R.color.cl_ws_card)), 24f, Ui.color(c, wc(R.color.cl_ws_chip_line_on)))
            elevation = Ui.dpF(c, 6f)
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        banner.addView(spinner(c, 16, wc(R.color.cl_ws_warn)), lp(dp(c, 16), dp(c, 16)).m(c, 0, 0, 10, 0))
        bannerText = Ui.text(c, null, Type.BODY_SM, wc(R.color.cl_ws_text)).also { Ui.oneLine(it) }
        bannerHeld = Ui.text(c, null, Type.CAPTION, wc(R.color.cl_ws_muted)).also { Ui.oneLine(it); it.visibility = View.GONE }
        val bannerCol = Ui.vbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        bannerCol.addView(bannerText, lp(MATCH, WRAP))
        bannerCol.addView(bannerHeld, lp(MATCH, WRAP))
        banner.addView(bannerCol, lp(0, WRAP, 1f))
        bannerAction = Controls.textButton(c, getString(R.string.cl_ws_retry_now), wc(R.color.cl_ws_accent, text = true), Type.BUTTON_SM) {
            currentInfo()?.let { flow.retry(it) }
        }
        banner.addView(bannerAction, lp(WRAP, WRAP))
        body.addView(banner, Ui.flp(MATCH, WRAP, Gravity.TOP).also {
            val s = dp(c, 12); it.leftMargin = s; it.rightMargin = s; it.topMargin = dp(c, 8)
        })
        // 0.3 conn03 (RC12-X03): the held-keys offer (same card look as the banner; never takes focus by itself).
        heldBar = Ui.hbox(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 48)
            Ui.pad(this, 14, 0, 4, 0)
            background = Ui.round(c, Ui.color(c, wc(R.color.cl_ws_card)), 24f, Ui.color(c, wc(R.color.cl_ws_chip_line_on)))
            elevation = Ui.dpF(c, 6f)
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val heldCol = Ui.vbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        heldCol.addView(Ui.oneLine(Ui.text(c, getString(R.string.cn_held_title), Type.CAPTION, wc(R.color.cl_ws_muted))), lp(MATCH, WRAP))
        val heldLine = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        heldText = Ui.monoText(c, null, 13f, wc(R.color.cl_ws_text)).also { Ui.oneLine(it) }
        heldLine.addView(heldText, lp(0, WRAP, 1f))
        heldMore = Ui.text(c, null, Type.CAPTION, wc(R.color.cl_ws_muted)).also { Ui.oneLine(it); it.visibility = View.GONE }
        heldLine.addView(heldMore, lp(WRAP, WRAP).m(c, 6, 0, 0, 0))
        heldCol.addView(heldLine, lp(MATCH, WRAP))
        heldBar.addView(heldCol, lp(0, WRAP, 1f))
        heldBar.addView(Controls.textButton(c, getString(R.string.cn_held_discard), wc(R.color.cl_ws_muted), Type.BUTTON_SM) {
            currentId?.let { id -> term.discardHeld(id); stage.snack(getString(R.string.cn_held_discarded)) }
        }, lp(WRAP, WRAP))
        heldBar.addView(Controls.textButton(c, getString(R.string.cn_held_paste), wc(R.color.cl_ws_accent, text = true), Type.BUTTON_SM) {
            currentId?.let { id -> if (term.pasteHeldLine(id)) focusTerminalIfReady() }
        }, lp(WRAP, WRAP))
        body.addView(heldBar, Ui.flp(MATCH, WRAP, Gravity.TOP).also {
            val s = dp(c, 12); it.leftMargin = s; it.rightMargin = s; it.topMargin = dp(c, 8)
        })
        term.setHeldKeysListener { id, _ -> if (id == currentId) refreshHeld() }

        cover = FrameLayout(c).apply {
            setBackgroundColor(Ui.color(c, wc(R.color.cl_ws_bg)))
            isClickable = true // the terminal under a state card takes no touches
            isFocusable = false // RC4-02: clickable views are focusable by default (API 26+): never a keyboard stop
            visibility = View.GONE
        }
        coverCard = LiveBox(c, horizontal = false).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            Ui.pad(this, 24, 24, 24, 16)
            background = Ui.round(c, Ui.color(c, wc(R.color.cl_ws_card)), 20f, Ui.color(c, wc(R.color.cl_ws_chip_line)))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // fix7-ws RC5-02: no scroll container is a keyboard stop (see chipScroll), only the card's buttons.
        val sv = ScrollView(c).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; isFocusable = false }
        val center = FrameLayout(c)
        center.addView(coverCard, Ui.flp(MATCH, WRAP, Gravity.CENTER).also {
            val s = dp(c, 16); it.leftMargin = s; it.rightMargin = s; it.topMargin = s; it.bottomMargin = s
        })
        sv.addView(center, FrameLayout.LayoutParams(MATCH, MATCH))
        cover.addView(sv, Ui.flp(MATCH, MATCH))
        body.addView(cover, Ui.flp(MATCH, MATCH))
        card = coverCard

        // Not clickable, no scroll container over the terminal: touches outside the card reach the terminal.
        dock = FrameLayout(c).apply {
            setBackgroundColor((Ui.color(c, wc(R.color.cl_ws_bg)) and 0x00FFFFFF) or (DOCK_DIM shl 24))
            visibility = View.GONE
        }
        dockCard = Ui.vbox(c).apply {
            Ui.pad(this, 18, 16, 18, 12)
            background = Ui.round(c, Ui.color(c, wc(R.color.cl_ws_card)), 20f, Ui.color(c, wc(R.color.cl_ws_chip_line)))
            elevation = Ui.dpF(c, 8f)
            isClickable = true // taps on the card itself never reach the terminal under it
            isFocusable = false // RC4-02: only its buttons are keyboard stops, not the whole card
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        dockScroll = ScrollView(c).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false // fix7-ws RC5-02: only the card's buttons are keyboard stops (see chipScroll)
        }
        dockScroll.addView(dockCard, FrameLayout.LayoutParams(MATCH, WRAP))
        // RC3-07: whenever the card's size / place changes, let the terminal scroll its last lines up above it.
        dockScroll.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (t != ot || b != ob) updateTermObscured() }
        dock.addView(dockScroll, Ui.flp(MATCH, WRAP, Gravity.BOTTOM).also {
            val s = dp(c, 12); it.leftMargin = s; it.rightMargin = s; it.bottomMargin = s; it.topMargin = dp(c, 48)
        })
        body.addView(dock, Ui.flp(MATCH, MATCH))
        // 1.0 (home10, M12): the reconnect note — same card look as the reconnecting banner (cl_ws_text on cl_ws_card, an
        // existing pair in both workspace palettes); wraps up to 3 lines at Text size 2.0× instead of clipping.
        notePill = Ui.text(c, null, Type.BODY_SM, wc(R.color.cl_ws_text)).apply {
            gravity = Gravity.CENTER
            minHeight = dp(c, 40)
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            Ui.pad(this, 16, 8, 16, 8)
            background = Ui.round(c, Ui.color(c, wc(R.color.cl_ws_card)), 20f, Ui.color(c, wc(R.color.cl_ws_chip_line_on)))
            elevation = Ui.dpF(c, 6f)
            isClickable = false; isFocusable = false; isLongClickable = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        body.addView(notePill, Ui.flp(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).also {
            val s = dp(c, 16); it.leftMargin = s; it.rightMargin = s; it.topMargin = dp(c, 8)
        })

        root.addView(body, lp(MATCH, 0, 1f))
        // 0.3 nav03: the workspace bar under the terminal's suggestion row + key bar (root's padding keeps it above the
        // gesture / nav bar; the IME hides it: [updateWbar]).
        wbar = WorkspaceBar(c, WorkspaceBar.workspacePalette(c, wsDark))
        wbar.select(WorkspaceBar.Tab.TERMINAL)
        wbar.onTab = { tab, _ -> onWbarTab(tab) }
        wbar.visibility = View.GONE
        root.addView(wbar, lp(MATCH, WRAP))
        // ux-fix BUG-04: the window is edge-to-edge (Ui.edgeToEdge, targetSdk 36), so adjustResize no longer shrinks
        // it for the keyboard. Pad for the IME here: the terminal frame shrinks, the key bar + suggestion row sit right
        // on the keyboard, and the TerminalView's size change resizes the emulator + the remote PTY.
        Ui.padForInsets(root, top = true, bottom = true, sides = true, ime = true)
        stage.setContent(root)
        applyOrientation(resources.configuration)
    }

    override fun onLayoutConfigChanged(c: Configuration) = applyOrientation(c)

    /** Landscape: a 48dp bar with the subtitle folded away, so the terminal keeps its rows. */
    private fun applyOrientation(c: Configuration) {
        val land = c.orientation == Configuration.ORIENTATION_LANDSCAPE
        bar.minimumHeight = dp(this, if (land) 48 else 56)
        renderBar()
    }

    // ------------------------------------------------------------------------------------------------ state
    override fun onSessionsChanged(sessions: List<SessionInfo>) = sync()

    // 0.5 (NEXT_0.5): the ended card's Reconnect couldn't open a new shell on the live connection → say so; the card stays.
    override fun onShellReopenFailed(sessionId: String) {
        if (resumed && sessionId == currentInfo()?.id) stage.snack(getString(R.string.p5w_reopen_failed))
    }

    private fun currentInfo(): SessionInfo? = currentId?.let { id -> infos.firstOrNull { it.id == id } }

    /**
     * 1.0 fix43 (review-ux-vc41 UX41-2): a session of a deleted host that left the registry (its Undo window ended, or the
     * registry refused an attempt) said nothing here — its chip just vanished. Now the same snack as the Sessions card says
     * why, once per session ([HostGoneGuard.firstNotice]: a card tap / ✕, a Workspace retry or the user's own close already
     * counts). During the Undo window the host is held (mayConnect), so the delete's own Undo snack is never covered.
     */
    private fun noteGoneHosts(before: List<SessionInfo>) {
        // fix44 (review-ux-vc42 UX42-3): while this screen isn't resumed the notices wait in [goneQueue] (nobody would see
        // the snack, and its once-per-session notice would be used up); onResume's sync() shows them. Still once per session.
        if (before.isEmpty() && goneQueue.isEmpty()) return
        val still = HashSet<String>(); for (s in infos) still.add(s.id)
        val vanished = before.filter { it.id !in still && !HostGoneGuard.mayConnect(it.host.id, saved = isSaved(it.host)) }
        for (s in vanished) goneNames[s.id] = s.host.displayName // the session left [infos]: keep its name for a later notice
        val step = SessionCardRules.goneStep(goneQueue, vanished.map { it.id }, resumed)
        goneQueue.clear(); goneQueue.addAll(step.queue)
        val gone = step.show.map { GoneNotice(it, goneNames.remove(it) ?: "") }
            .filter { HostGoneGuard.firstNotice(it.id) }
        val first = gone.firstOrNull() ?: return
        when (SessionCardRules.goneSnack(gone.size)) {
            SessionCardRules.GoneSnack.MORE -> stage.snack(Fmt.plural(this@WorkspaceActivity, R.plurals.p10x_sessions_host_gone_more,
                gone.size - 1, first.name, gone.size - 1))
            else -> stage.snack(getString(R.string.p10x_session_host_gone, first.name))
        }
    }

    /** fix44 (UX42-3): a queued / shown gone-host notice — the session id + its host's name (the session is gone). */
    private class GoneNotice(val id: String, val name: String)
    /** fix44 (UX42-3): session ids whose notice waits for onResume, and the names of their hosts (cleared once shown). */
    private val goneQueue = ArrayList<String>()
    private val goneNames = HashMap<String, String>()

    private fun sync() {
        if (!built || isDestroyed) return
        val before = infos
        infos = sm.sessions()
        noteGoneHosts(before) // fix43 (UX41-2)
        // A reconnect of a connected session closes it and opens a new one for the same host: follow it.
        pendingHostId?.let { hid -> infos.lastOrNull { it.host.id == hid && it.isLive }?.let { currentId = it.id; pendingHostId = null } }
        if (currentInfo() == null) currentId = (infos.lastOrNull { it.isLive } ?: infos.lastOrNull())?.id

        // Terminal sessions in the screen = sessions that have one in TermSessions.
        val ids = HashSet<String>(); for (s in infos) ids.add(s.id)
        for (id in ArrayList(shown.keys)) {
            val e = TermSessions.get(id)
            if (id !in ids || e == null || e.session !== shown[id]) { term.removeSession(id); shown.remove(id) }
            // 0.3 conn03: a session that is gone takes its held keys + label with it (a reconnect keeps its id: kept).
            if (id !in ids) { term.setHoldInput(id, false); term.discardHeld(id); labels.remove(id) }
        }
        for (s in infos) {
            val e = TermSessions.get(s.id) ?: continue
            if (shown[s.id] == null) {
                term.addSession(s.id, s.host.displayName, e.session, TermSessions.history(s.host.id))
                shown[s.id] = e.session
            } else if (labels[s.id] != s.host.displayName) {
                term.setSessionLabel(s.id, s.host.displayName) // 0.3 conn03 (RC12-E03): a rename shows at once
            }
            labels[s.id] = s.host.displayName
            // 0.3 conn03 (RC12-X03): while RECONNECTING what the user types is held, not sent to the dead shell.
            term.setHoldInput(s.id, s.state == SessionState.RECONNECTING)
            term.setSessionStatus(s.id, when (s.state) {
                SessionState.CONNECTING, SessionState.RECONNECTING -> TermSessionTabs.Status.CONNECTING
                SessionState.FAILED, SessionState.DISCONNECTED -> TermSessionTabs.Status.DISCONNECTED
                SessionState.CONNECTED -> null
            })
        }
        // fix9-bind (RC7-E02): terminal input reaches only the selected session. Without a terminal here (connecting,
        // failed before a shell, reconnecting without one) the screen keeps showing the previous session behind the card,
        // so its input gate closes: keys, IME text, key bar, chips, paste and mouse reports are dropped, never typed into
        // that other session (term/InputGate). It selects the session too when it has a terminal (same as the line below).
        term.setInputTarget(currentId)
        currentId?.let { if (shown.containsKey(it) && term.currentSessionId != it) term.selectSession(it) }
        cwds.keys.retainAll(ids)
        lastStates.clear(); for (s in infos) lastStates[s.id] = s.state
        noteReconnects()

        renderChips()
        renderBar()
        renderState()
        applyKeepScreenOn()
        scheduleTick()
        runPendingCd()
        runPendingType()
    }

    private fun select(id: String, haptic: Boolean = true) {
        if (id == currentId) return
        currentId = id
        pendingHostId = null
        if (haptic) Haptics.tick(chips)
        hideNote() // 1.0 (home10, M12): the note was about the session we left
        sync()
    }

    /**
     * fix6: Ctrl+PageDown (+1) / Ctrl+PageUp (-1): the next / previous session in chip order, wrapping, the same as a chip
     * press (no haptic tick: it came from a keyboard). Chrome mode then holds or ends by its usual rule (updateFocusPolicy).
     */
    private fun stepSession(step: Int) {
        val n = infos.size
        if (n < 2) return
        val i = infos.indexOfFirst { it.id == currentId }
        val next = if (i < 0) (if (step > 0) 0 else n - 1) else ((i + step) % n + n) % n
        select(infos[next].id, haptic = false)
    }

    private fun renderBar() {
        if (!built) return
        val land = Ui.isLandscape(this)
        val s = currentInfo()
        // RC9-E21 (fix10b-core): the empty workspace is titled "Sessions" (it read "Host info", the info sheet's title)
        if (s == null) {
            bar.title(getString(R.string.cl_sessions_title), null); bar.subV.contentDescription = null
            bar.titleV.contentDescription = null
            bar.titleV.setCompoundDrawablesRelative(null, null, null, null) // ux-0.4 S5: no host, no colour pill
            if (titleBasePx > 0f) bar.titleV.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titleBasePx) // fix90 1d
            pushSnippetChips() // ui04-power: no host → no snippet chips
            return
        }
        val h = s.host
        val sep = getString(R.string.cl_sep)
        val user = h.username.takeIf { it.isNotBlank() }
        // ux-fix NIT-04: "user · route · tmux · shell open N ms" ran past 360 dp and the end-ellipsis ate the timing.
        // Cloudflare is now its shield icon, and when the line still doesn't fit, the USER NAME is what gets shortened
        // (it's on the host card too); the route, tmux and timing always stay whole.
        // RC3-17 (fix4-polish): the icon is drawn OVER the route's real words, so the node text, copy and TalkBack say
        // "Cloudflare Access" (never U+FFFC); the contentDescription is built from the same parts, so both stay in sync.
        val rest = android.text.SpannableStringBuilder()
        // 1.0 (home10b, ux-1.0a UX10-4): the same line without the shell-open time — when "user · rest" doesn't fit, the
        // timing drops first (Host info keeps it, cl_ws_info_shell_open), so 360 dp zh shows the user name, not 「con…」.
        val restNoTiming = android.text.SpannableStringBuilder()
        val spoken = ArrayList<String>()
        fun add(cs: CharSequence, said: String = cs.toString(), timing: Boolean = false) {
            if (rest.isNotEmpty()) rest.append(sep)
            rest.append(cs); spoken.add(said)
            if (!timing) {
                if (restNoTiming.isNotEmpty()) restNoTiming.append(sep)
                restNoTiming.append(cs)
            }
        }
        if (s.state == SessionState.CONNECTED && !s.shellEnded) { // fix43 N-4: an ended shell's bar says so (stateLine)
            if (h.route is Route.CloudflareAccess) Fmt.routeLabel(this, h.route).let { add(routeIcon(it), it) }
            else add(Fmt.routeLabel(this, h.route, short = true))
            if (s.tmux) add(getString(R.string.cl_badge_tmux))
            // app-core's shell-open time (≈ 1–2 round trips + the server's PTY setup), labelled as such, never "ping".
            // Read from the session's CURRENT serverInfo on every render (a reconnect brings a new connection's map).
            shellOpenMs(s)?.let { add(getString(R.string.cl_ws_shell_open, Fmt.ms(this, it)), timing = true) }
            // ui04-power: "⇄ 2" (forward icon in ws_ok + the count) while any forward of this session is listening;
            // TalkBack says "2 port forwards on". Always kept whole, like the route and the timing (NIT-04).
            ForwardCounts.listening(sm, s.id).takeIf { it > 0 }?.let { n ->
                add(forwardsMark(n), Fmt.plural(this@WorkspaceActivity, R.plurals.p4p_fwd_on_a11y, n, n))
            }
        } else {
            add(stateLine(s))
            // 1.0 fix44 (review-sec-vc42 SEC42-2): an ended shell whose forwards still listen keeps the "⇄ n" mark (and its
            // spoken count) — the bar never says nothing is open while a local listener is (EndedShell.FORWARDING).
            val fwdN = endedForwards(s)
            if (endedLook(s, fwdN) == EndedShell.Look.FORWARDING) add(forwardsMark(fwdN), Fmt.plural(this@WorkspaceActivity, R.plurals.p4p_fwd_on_a11y, fwdN, fwdN))
        }
        pushSnippetChips()
        bar.title(h.displayName, if (land) null else fitSubLine(user, rest, restNoTiming, sep))
        // ux-0.4 S5: the app-bar title carries the host colour too (4 × 18 dp pill, 8 dp gap); cleared for an uncoloured host.
        bar.titleV.setCompoundDrawablesRelative(h.color?.let { HostColors.pillDrawable(this, HostColors.wsRes(it, wsDark), 4, 18) }, null, null, null)
        bar.titleV.compoundDrawablePadding = dp(this, 8)
        fitTitle(h.displayName) // 1.2.27 C62-B (fix90 item 1d): shrink a little, then cut in the middle
        // 1.0 fix40 (ux-vc39 UX39-1, P-2): the spoken twin joins with cl_a11y_join (「，」), never the visible cl_sep (「・」)
        bar.subV.contentDescription = if (land) null else com.lulabs.consolu.ui.common.A11y.joinAll(this, listOfNotNull(user) + spoken)
        bar.titleV.contentDescription = listOfNotNull(getString(R.string.cl_ws_a11y_terminal, h.displayName), HostColors.a11yName(this, h.color))
            .joinToString(com.lulabs.consolu.ui.common.A11y.sep(this)) // 1.0 home10: cl_a11y_join
    }

    /**
     * NIT-04 + UX10-4 (1.0): "user · rest". When it doesn't fit, the shell-open time drops first ([restNoTiming]; Host
     * info still shows it), then the user name is ellipsized (or dropped), so the route / tmux / forwards always show
     * whole. TalkBack keeps the full label either way (contentDescription is built from every part).
     */
    private fun fitSubLine(user: String?, rest: CharSequence, restNoTiming: CharSequence, sep: String): CharSequence {
        val box = bar.subV.parent as View
        val avail = (box.width - box.paddingLeft - box.paddingRight).toFloat()
        val full: CharSequence = if (user == null) rest else android.text.SpannableStringBuilder(user).append(sep).append(rest)
        if (avail <= 0f) return full
        val paint = bar.subV.paint
        if (android.text.Layout.getDesiredWidth(full, paint) <= avail) return full
        // 1.0 fix41: at Text size ≥ 1.5× (subV takes 2 lines) the whole line, when it fits in 2 lines breaking between words
        if (bar.subV.maxLines >= 2 && fitsTwoLines(full, paint, avail.toInt())) return full
        // 1.0 fix41 (SHOULD-9): when the shell-open time has to go, the line ends in "…", so it's visible that something was left
        // out (Host info and TalkBack keep the time)
        val marked: CharSequence = if (restNoTiming.length < rest.length) android.text.SpannableStringBuilder(restNoTiming).append(" …") else restNoTiming
        if (user == null) return marked
        val noTiming = android.text.SpannableStringBuilder(user).append(sep).append(marked)
        if (android.text.Layout.getDesiredWidth(noTiming, paint) <= avail) return noTiming
        val room = avail - android.text.Layout.getDesiredWidth(android.text.SpannableStringBuilder(sep).append(marked), paint)
        val u = if (room >= paint.measureText("ab…")) TextUtils.ellipsize(user, paint, room, TextUtils.TruncateAt.END) else ""
        return if (u.isEmpty()) marked else android.text.SpannableStringBuilder(u).append(sep).append(marked)
    }

    /**
     * 1.2.27 C62-B (fix90 item 1d): the host name in the title column (the texts box less the colour pill): at the base size
     * when it fits; else shrunk by BarTitleFit.scale (≥ 14/17 since 1.2.28; was 15/17); still too wide → cut in the MIDDLE (the name's end stays).
     * The base size is the title's own (Type.TITLE at the current text scale), read once per screen.
     */
    private var titleBasePx = 0f

    private fun fitTitle(name: String) {
        val tv = bar.titleV
        if (titleBasePx <= 0f) titleBasePx = tv.textSize
        val box = bar.subV.parent as View
        val room = (box.width - box.paddingLeft - box.paddingRight - tv.compoundPaddingLeft - tv.compoundPaddingRight).toFloat() - 1f
        val p = android.text.TextPaint(tv.paint).apply { textSize = titleBasePx }
        val s = BarTitleFit.scale(p.measureText(name), room)
        val px = titleBasePx * s
        if (tv.textSize != px) tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        p.textSize = px
        if (BarTitleFit.cut(p.measureText(name), room)) tv.text = TextUtils.ellipsize(name, p, room, TextUtils.TruncateAt.MIDDLE)
    }

    /** 1.0 fix41: [t] laid out in [w] px takes ≤ 2 lines, breaking only between words (ui/kit/FitRules.wordBreaksOnly). */
    private fun fitsTwoLines(t: CharSequence, paint: android.text.TextPaint, w: Int): Boolean {
        if (w <= 0) return false
        val sl = android.text.StaticLayout.Builder.obtain(t, 0, t.length, paint, w).setIncludePad(false)
            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE).build()
        if (sl.lineCount > 2) return false
        return com.lulabs.consolu.ui.kit.FitRules.wordBreaksOnly(t, IntArray(sl.lineCount) { sl.getLineEnd(it) })
    }

    /**
     * NIT-04: the Cloudflare route as its shield icon (13 dp, ws_muted like the text) in the sub-line. RC3-17: the
     * ImageSpan replaces the drawing of [label] ("Cloudflare Access" / 「Cloudflare Access」), not an object character,
     * so the text itself stays readable (accessibility node text, copy, events) while the line still shows the shield.
     */
    private fun routeIcon(label: String): CharSequence {
        val d = Ui.icon(this, R.drawable.ic_cl_shield, wc(R.color.cl_ws_muted))
        val sz = dp(this, 13); d.setBounds(0, 0, sz, sz)
        return android.text.SpannableString(label).apply {
            setSpan(android.text.style.ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_CENTER), 0, label.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** [ServerInfoKeys.SHELL_OPEN_MS] (absent until a shell opened → nothing shown). Not a keep-alive RTT. */
    private fun shellOpenMs(s: SessionInfo): Long? = s.serverInfo[ServerInfoKeys.SHELL_OPEN_MS]?.toLongOrNull()?.takeIf { it >= 0 }

    /**
     * ui04-power: the bar's forwards mark: the forward icon (13 dp, ws_ok = listening) drawn over a real "⇄" character,
     * then the count, e.g. "⇄ 2" (node text stays readable, RC3-17; the spoken label is the plural).
     */
    private fun forwardsMark(n: Int): CharSequence {
        val d = Ui.icon(this, R.drawable.ic_p4p_forward, wc(R.color.cl_ws_ok))
        val sz = dp(this, 13); d.setBounds(0, 0, sz, sz)
        return android.text.SpannableString("\u21C4\u2009$n").apply {
            setSpan(android.text.style.ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_CENTER), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * ui04-power: the suggestion row's snippet chips (DESIGN §2): this host's then global snippets that are one line with
     * no `{{…}}` at all ([SnippetText.chipable]), by last use, at most [SNIPPET_CHIPS]. A tap only TYPES (never Enter,
     * P-6) and never into a password prompt (SuggestionEngine.mayType); a long-press opens the snippet's sheet with its
     * preview (sec-0.4 SN-5 — it used to type + Enter). Anything with variables goes through the leading "Snippets" chip
     * (ux-0.4 S1), the key bar's snip key or ⋮ → Snippets.
     */
    private fun pushSnippetChips() {
        if (!built) return
        val h = currentInfo()?.host
        val all = if (h == null) emptyList() else Backend.stores(this).snippets.forHost(h.id)
        term.setHasSnippets(all.isNotEmpty()) // ux-0.4 S1: the pinned "Snippets" chip opens the picker (any snippet, variables too)
        val list = all.filter { SnippetText.chipable(it) }.take(SNIPPET_CHIPS)
        val key = (h?.id ?: "") + "\u0000" + list.joinToString("\u0000") { it.id + "\u0001" + it.name + "\u0001" + it.body }
        if (key == snippetChipsKey) return
        snippetChipsKey = key
        // sec-0.4 SN-1/SN-4: a chip carries chipText (no trailing \r / \n, no controls), never the raw body — a chip only types.
        // SN-5 (ux04fix): the chip carries the snippet id, so a long-press opens its sheet (preview) instead of running it.
        term.setSnippets(list.map { com.lulabs.consolu.term.SuggestionEngine.Suggestion(com.lulabs.consolu.term.SuggestionEngine.Kind.SNIPPET, it.name, SnippetText.chipText(it.body), null, it.id) })
    }

    /** ui04-power: ⋮ → Snippets: the picker for this session's host; types into this session only (P-6: the user's tap). */
    private fun openSnippets(s: SessionInfo) {
        val sid = s.id
        SnippetSheets.picker(this, s.host, bracketed = { term.getSession(sid)?.emulator?.isBracketedPasteMode == true }) { sn, text, run, eachLine ->
            typeSnippet(sid, sn, text, run, eachLine)
        }
    }

    /**
     * ui04-power: type a rendered snippet into session [sid] (P-6). Insert = the text, no Enter; Run = then one Enter.
     * One line is typed; more lines are pasted (bracketed when the shell has it on, else each line runs — the variables
     * sheet said "Runs N lines" before the tap), and that paste skips the multi-line confirm: this tap was the confirm.
     * sec-0.4 SN-3: [promisedEachLine] = what the user was told; if the shell turned bracketed paste off since (each line
     * would now run, and they weren't told), ask again first. SN-4: [SnippetText.plan] strips C0 (but tab) / ESC / C1.
     */
    private fun typeSnippet(sid: String, sn: com.lulabs.consolu.core.model.Snippet, text: String, run: Boolean, promisedEachLine: Boolean) {
        if (isDestroyed) return
        if (sid != currentId) select(sid, haptic = false)
        if (term.getCurrentSessionId() != sid || sm.session(sid)?.state != SessionState.CONNECTED) {
            Haptics.reject(bar); stage.snack(getString(R.string.p4p_pick_not_connected)); return
        }
        val emu = term.getSession(sid)?.emulator
        // 0.5 W-7 (term05 REQUEST 2): same guard as the chips — also refuse when the whole joined line ends in a secret prompt
        if (emu != null && (!com.lulabs.consolu.term.SuggestionEngine.mayType(com.lulabs.consolu.term.SuggestionEngine.Kind.SNIPPET,
                com.lulabs.consolu.term.ScreenText.textBeforeCursor(emu)) || com.lulabs.consolu.term.ScreenText.secretPromptAtCursor(emu))) {
            Haptics.reject(bar); stage.snack(getString(R.string.p4p_pick_secret)); return
        }
        val plan = SnippetText.plan(text, emu?.isBracketedPasteMode == true)
        if (plan.text.isEmpty()) return
        if (SnippetText.needsReask(plan, promisedEachLine)) {
            val name = currentInfo()?.host?.displayName ?: ""
            CDialog.confirm(stage, getString(R.string.cl_ws_paste_title, plan.lines), getString(R.string.p4p_snip_reask_body, name),
                getString(R.string.cl_ws_paste_yes)) { typeSnippet(sid, sn, text, run, promisedEachLine = true) }
            return
        }
        if (plan.paste) {
            snippetPasteOk = true
            try { term.pasteText(plan.text) } finally { snippetPasteOk = false }
            if (run) term.sendText("\r")
        } else term.sendText(if (run) plan.text + "\r" else plan.text.trimEnd('\n', '\r')) // SN-1 guard: Insert never ends in Enter
        Backend.stores(this).snippets.markUsed(sn.id)
        // TalkBack: the terminal doesn't announce typed text; say what went in (first line, ≤ 40 chars).
        bar.announceForAccessibility(getString(if (run) R.string.p4p_ran else R.string.p4p_inserted, SnippetText.shortCommand(plan.text)))
    }

    /** ui04-power: ⋮ → Port forwards for this session's host. */
    private fun openForwards(s: SessionInfo) { ForwardsSheet.show(this, s.id, s.host) }

    private fun stateLine(s: SessionInfo): String = when (s.state) {
        SessionState.RECONNECTING -> {
            val next = s.nextRetryAtMs
            if (next == null) getString(R.string.cl_reconnect_wait_net)
            else getString(R.string.cl_reconnect_in, Fmt.span(this, (next - System.currentTimeMillis()).coerceAtLeast(0)))
        }
        SessionState.FAILED -> failedTitle(s)
        // fix43 (dev-emu-vc40c N-4): after `exit` the connection can stay up for Files (design 0.2 D6) — the chip, the
        // bar and TalkBack say the shell ended (as the card over the terminal does), not "Connected".
        SessionState.CONNECTED -> if (s.shellEnded) getString(R.string.cl_ws_ended) else Fmt.stateLabel(this, s)
        else -> Fmt.stateLabel(this, s)
    }

    /**
     * fix7-ws: the Sessions tab's / Hosts row's status for this session ([HostStatus.session], fix6): the user's own stop
     * or an unanswered sign-in is neutral (CANCELLED / TIMED_OUT / STOPPED), only a real failure is FAILED (red).
     */
    private fun sessionRow(s: SessionInfo): HostStatus.Row? =
        HostStatus.session(s.state, s.failure, s.netCode, Fmt.usesServiceToken(s.host))

    /** A failed session whose status is neutral: hollow chip dot, muted card head, live neutral wording (fix7-ws). */
    private fun neutralFail(s: SessionInfo): Boolean =
        s.state == SessionState.FAILED && sessionRow(s)?.let { HostStatus.neutral(it) } == true

    /**
     * fix7-ws: one title for a failed session on all four surfaces (app bar sub-line, chip, card head, Sessions tab):
     * SessionsTab's neutral words 「已取消登入」 / 「登入逾時」 / 「已取消連線」, else [Fmt.error]'s title (its text is
     * Fmt's, never forked here).
     */
    private fun failedTitle(s: SessionInfo): String = when (sessionRow(s)) {
        HostStatus.Row.CANCELLED -> getString(R.string.term_cancelled_title)
        HostStatus.Row.TIMED_OUT -> getString(R.string.term_prompt_timeout_title)
        HostStatus.Row.STOPPED -> getString(R.string.cl_session_stopped)
        else -> Fmt.error(this, s.failure, s.host, s.netCode, s.hop).title // 0.4 (ui04-sec → ui04-power): names the failing hop
    }

    /** RC3-11: the user (or the prompt's timeout) ended the sign-in: a neutral state, never "Sign-in refused". */
    private fun cancelled(s: SessionInfo): Boolean = s.state == SessionState.FAILED && s.failure == FailureCause.AUTH_CANCELLED

    /**
     * F4-NIT-9: the cancel came from the prompt's 10-minute timeout (SessionRegistry promptTimeoutMs, netCode
     * "prompt_timeout"), not from the user: same neutral card, but it says Consolu stopped waiting.
     */
    private fun promptTimedOut(s: SessionInfo): Boolean = cancelled(s) && s.netCode == NET_PROMPT_TIMEOUT

    private fun renderChips() {
        val c = this
        // F4-NIT-7 / RC4-02: a keyboard-focused chip (chrome mode, or under a state card) keeps focus across the rebuild:
        // the same session's chip, else the "+" (never the first focusable view, the app bar's Back).
        val focusedTag: Any? = chips.findFocus()?.let { f ->
            (0 until chips.childCount).map { chips.getChildAt(it) }.firstOrNull { it === f }?.tag ?: CHIP_ADD_TAG
        }
        chips.removeAllViews()
        for (s in infos) chips.addView(chip(s), lp(WRAP, dp(c, 48)).m(c, 0, 0, 8, 0))
        val add = TextView(c).apply {
            gravity = Gravity.CENTER
            val d = Ui.icon(c, R.drawable.ic_cl_plus, wc(R.color.cl_ws_chip_text))
            val sz = dp(c, 20); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null)
            minWidth = dp(c, 48); minHeight = dp(c, 48)
            Ui.pad(this, 13, 0, 13, 0)
            background = chipBg(false)
            contentDescription = getString(R.string.cl_ws_new_session)
            tooltipText = contentDescription
            isClickable = true; isFocusable = true
            tag = CHIP_ADD_TAG
            setOnClickListener { onNewSessionRequested(it) }
        }
        chips.addView(add, lp(WRAP, dp(c, 48)))
        focusedTag?.let { t -> (chips.findViewWithTag<View>(t) ?: chips.findViewWithTag<View>(CHIP_ADD_TAG))?.requestFocus() }
        chipsWanted = infos.isNotEmpty()
        updateCompact()
        // Keep the selected chip in view.
        val idx = infos.indexOfFirst { it.id == currentId }
        if (idx >= 0) chipScroll.post {
            val v = chips.getChildAt(idx) ?: return@post
            val l = v.left - dp(c, 12); val r = v.right + dp(c, 12)
            if (l < chipScroll.scrollX) chipScroll.smoothScrollTo(l, 0)
            else if (r > chipScroll.scrollX + chipScroll.width) chipScroll.smoothScrollTo(r - chipScroll.width, 0)
        }
    }

    /**
     * Mock 03 session chip: 34dp pill (ws chip / chip_on + line) inset in a 48dp touch target. rc3-fix (UX review S3):
     * the selected chip gets a 1.5 dp ws_accent outline (10.70:1 on ws_bg per tools/ui_contrast.py, was line_on 1.95:1) on top of its lighter
     * fill, white text and semibold label, so "selected" never rests on a 1.15:1 fill difference.
     */
    private fun chipBg(on: Boolean) = Ui.ripple(this,
        Ui.inset(this, Ui.round(this, Ui.color(this, wc(if (on) R.color.cl_ws_chip_on else R.color.cl_ws_chip)), 17f,
            Ui.color(this, wc(if (on) R.color.cl_ws_accent else R.color.cl_ws_chip_line)), if (on) 1.5f else 1f), 0f, 7f), 17f, true)

    private fun chip(s: SessionInfo): View {
        val c = this
        val on = s.id == currentId
        val row = Ui.hbox(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 48)
            Ui.pad(this, 14, 0, 16, 0)
            background = chipBg(on)
            isClickable = true; isFocusable = true
            isSelected = on
            tag = s.id
        }
        // ux-fix S1 / device-qa NIT-13: shape + colour (disc / half ring / x / ring), never colour alone.
        // term-polish: a light workspace takes the app's day dot colours (each >= 3:1 on white, ux-fix S1); the ws ones are dark-only.
        val dot = Controls.StatusDot(c, ws = wsDark).apply { set(dotState(s)) }
        row.addView(dot, lp(dp(c, 10), dp(c, 10)).m(c, 0, 0, 8, 0))
        // Selected = lighter pill + white text (mock 03) + semibold label, so the state never rests on colour alone.
        val label = Ui.text(c, s.host.displayName, if (on) CHIP_ON else Type.CHIP, wc(if (on) R.color.cl_ws_chip_text_on else R.color.cl_ws_chip_text))
        Ui.oneLine(label); label.maxWidth = dp(c, 180)
        // ux-0.4 S5 (ux04fix): the host colour as a 3 × 14 dp pill before the name (a bar, not a disc: never read as the
        // status dot); TalkBack hears the colour name. Workspace light/dark picks its own token set (HostColors.wsRes).
        s.host.color?.let { hc -> row.addView(HostColors.pill(c, HostColors.wsRes(hc, wsDark), 3, 14), lp(dp(c, 3), dp(c, 14)).m(c, 0, 0, 6, 0)) }
        row.addView(label, lp(WRAP, WRAP))
        row.contentDescription = listOfNotNull(s.host.displayName, HostColors.a11yName(c, s.host.color), stateLine(s),
            // fix44 (SEC42-2): an ended shell's chip still says its listening forwards (EndedShell.FORWARDING)
            endedForwards(s).takeIf { endedLook(s, it) == EndedShell.Look.FORWARDING }?.let { n -> Fmt.plural(this@WorkspaceActivity, R.plurals.p4p_fwd_on_a11y, n, n) })
            .joinToString(com.lulabs.consolu.ui.common.A11y.sep(c)) // 1.0 home10: cl_a11y_join
        row.setOnClickListener { select(s.id) }
        row.setOnLongClickListener { Haptics.longPress(it); sessionMenu(s); true }
        Ui.a11yActions(row, click = null, longClick = getString(R.string.cl_more))
        return row
    }

    /** fix44 (UX42-2 / SEC42-2): listening forwards of [s] when its shell ended (else 0: the look doesn't need them). */
    private fun endedForwards(s: SessionInfo): Int =
        if (s.state == SessionState.CONNECTED && s.shellEnded) ForwardCounts.listening(sm, s.id) else 0

    /** fix44: [s]'s ended-shell look ([EndedShell], the rule the Sessions card, Hosts tab and notification share). */
    private fun endedLook(s: SessionInfo, listening: Int): EndedShell.Look =
        EndedShell.look(s.state == SessionState.CONNECTED, s.shellEnded, listening)

    private fun dotState(s: SessionInfo): Controls.Dot = when (s.state) {
        // fix43 N-4 + fix44 (UX42-2 / SEC42-2): shell ended → OFF, unless a forward still listens (EndedShell.dotOff)
        SessionState.CONNECTED -> if (EndedShell.dotOff(endedLook(s, endedForwards(s)))) Controls.Dot.OFF else Controls.Dot.OK
        SessionState.CONNECTING, SessionState.RECONNECTING -> Controls.Dot.BUSY
        // fix7-ws: the Sessions tab's / Hosts row's dot (hollow for the neutral rows), so the chip agrees with the card.
        SessionState.FAILED -> sessionRow(s)?.let { LastResults.dotOf(it) } ?: Controls.Dot.ERR
        SessionState.DISCONNECTED -> Controls.Dot.OFF
    }

    /** What sits over the terminal for the selected session. */
    private fun renderState() {
        // F4-NIT-5: the step-line memory belongs to one connect attempt. Drop it for every session that isn't CONNECTING
        // now (failed / ended / cancelled / connected, so a Try again starts clean) and for sessions that are gone.
        val connecting = infos.filter { it.state == SessionState.CONNECTING }.mapTo(HashSet()) { it.id }
        stageLast.keys.retainAll(connecting)
        accessProven.retainAll(connecting)
        val s = currentInfo()
        val e = s?.let { TermSessions.get(it.id) }
        val hasTerm = s != null && e != null && shown.containsKey(s.id)
        val bannerWas = bannerWanted
        bannerWanted = false
        filesBtn.alpha = if (s?.state == SessionState.CONNECTED) 1f else 0.6f
        // RC9-E21 (fix10b-core): no session → no Files action (⋮ stays: with no session it opens New session)
        filesBtn.visibility = if (s == null) View.GONE else View.VISIBLE
        // 1.2.26 C61-B (fix89 item 1): Disconnect only while a session is on screen and live (an ended / failed one has Close)
        disconnectBtn.visibility = if (DisconnectRules.buttonVisible(s != null, s?.isLive == true)) View.VISIBLE else View.GONE
        wbarWanted = s != null // nav03: no session → no bar (the empty card's Go to Hosts is the way out)
        updateWbar()
        when {
            s == null -> coverEmpty()
            // conn-fix U5 (applied by C03): the shell ended but the connection stays (Files holds a lease) → the ended card;
            // Reconnect → SessionManager.retry reopens a shell on the same connection (brief § D6).
            s.state == SessionState.CONNECTED && s.shellEnded -> coverEnded(s, e?.session?.exit, overTerm = hasTerm)
            s.state == SessionState.CONNECTED && hasTerm -> hideCover()
            s.state == SessionState.CONNECTED -> coverProgress(getString(R.string.cl_stage_shell), s, retryNow = false)
            s.state == SessionState.CONNECTING ->
                if (hasTerm) hideCover() else coverProgress(getString(R.string.cl_connecting_to, s.host.displayName), s, retryNow = false)
            s.state == SessionState.RECONNECTING -> if (hasTerm) {
                hideCover()
                bannerWanted = true
                bannerText.text = stateLine(s)
            } else coverProgress(stateLine(s), s, retryNow = true)
            // Failed / ended with output: bottom card over the dimmed, scrollable terminal (M4); else the opaque cover.
            s.state == SessionState.FAILED -> coverFailed(s, overTerm = hasTerm)
            else -> coverEnded(s, e?.session?.exit, overTerm = hasTerm)
        }
        updateHeldViews(s, hasTerm)
        if (bannerWanted && !bannerWas) cardShownAt = SystemClock.uptimeMillis() // RC4-02: the banner's Retry now, too
        // fix8-keys: no card and no banner any more: the keyboard can't be driving one, so nothing stays granted.
        if (cardKey == null && !bannerWanted && !cardGrant.isEmpty) cardGrant.release(fitmAccess)
        placeBanner()
        updateTermObscured()
        updateFocusPolicy()
        settleCardFocus()
        focusTerminalIfReady()
    }

    /**
     * RC3-05: the reconnecting banner lies exactly over the suggestion row (48 dp above the key bar; its chips are no use
     * while the connection is down), so it hides no terminal row and nothing resizes. The row stays laid out (INVISIBLE).
     * Without that row (suggestions off / very short screen) it sits at the terminal's bottom edge and the terminal
     * scrolls its last lines up above it ([updateTermObscured], like the ended card). Idempotent (runs on every layout).
     */
    private fun placeBanner() {
        if (!built) return
        // 0.3 conn03: the held-keys offer takes the banner's place once the session is back (never both at once).
        val held = heldWanted && !bannerWanted
        val show = bannerWanted || held
        val row = term.suggestionRow
        val overRow = show && row.visibility != View.GONE && row.height > 0
        term.setSuggestionRowCovered(overRow)
        val vis = if (bannerWanted) View.VISIBLE else View.GONE
        if (!bannerWanted && banner.hasFocus()) parkFocus() // RC4-02: not onto Back when Retry now goes away
        if (banner.visibility != vis) banner.visibility = vis
        val hv = if (held) View.VISIBLE else View.GONE
        if (!held && heldBar.hasFocus()) parkFocus()
        if (heldBar.visibility != hv) heldBar.visibility = hv
        if (!show) { bannerObscuredPx = 0; return }
        val target = if (bannerWanted) banner else heldBar
        val lp = target.layoutParams as FrameLayout.LayoutParams
        val b = IntArray(2); termBody.getLocationInWindow(b)
        val bodyBottom = b[1] + termBody.height
        val tv = term.terminalView
        var gravity = Gravity.TOP; var height = FrameLayout.LayoutParams.WRAP_CONTENT
        var top = dp(this, 8); var bottom = 0; var obscured = 0
        if (overRow) {
            val a = IntArray(2); row.getLocationInWindow(a)
            gravity = Gravity.BOTTOM; height = row.height; top = 0
            bottom = (bodyBottom - (a[1] + row.height)).coerceAtLeast(0)
        } else if (tv != null && tv.height > 0) {
            val a = IntArray(2); tv.getLocationInWindow(a)
            gravity = Gravity.BOTTOM; top = 0
            bottom = (bodyBottom - (a[1] + tv.height)).coerceAtLeast(0) + dp(this, 8)
            obscured = dp(this, 48) + dp(this, 16)
        }
        bannerObscuredPx = obscured
        if (lp.gravity != gravity || lp.height != height || lp.topMargin != top || lp.bottomMargin != bottom) {
            lp.gravity = gravity; lp.height = height; lp.topMargin = top; lp.bottomMargin = bottom
            target.layoutParams = lp
        }
    }

    /**
     * 0.3 conn03 (RC12-X03): the banner's "N keys held" line while RECONNECTING, and the offer once the session [s] is
     * CONNECTED again with its terminal: the next held line (the user's own typing, shown only here, never logged), "+N
     * more lines", Paste / Discard. Sets [heldWanted]; [placeBanner] shows it.
     */
    private fun updateHeldViews(s: SessionInfo?, hasTerm: Boolean) {
        val n = if (s == null) 0 else term.heldCount(s.id)
        if (bannerWanted && n > 0) {
            bannerHeld.text = Fmt.plural(this@WorkspaceActivity, R.plurals.cn_held_keys, n, n)
            bannerHeld.visibility = View.VISIBLE
        } else bannerHeld.visibility = View.GONE
        val lines = if (s != null && n > 0 && hasTerm && s.state == SessionState.CONNECTED && !s.shellEnded) term.heldLines(s.id) else emptyList()
        heldWanted = lines.isNotEmpty()
        if (!heldWanted) return
        val first = HeldKeys.preview(lines[0], 200)
        heldText.text = first
        val more = lines.size - 1
        heldMore.visibility = if (more > 0) View.VISIBLE else View.GONE
        if (more > 0) heldMore.text = Fmt.plural(this@WorkspaceActivity, R.plurals.cn_held_more, more, more)
        heldBar.contentDescription = getString(R.string.cn_held_a11y, first)
    }

    /** 0.3 conn03: the held keys of the current session changed (typing, Paste, Discard): banner line / offer only. */
    private fun refreshHeld() {
        if (!built || isDestroyed) return
        val s = currentInfo()
        updateHeldViews(s, s != null && shown.containsKey(s.id))
        placeBanner()
        updateTermObscured()
    }

    /**
     * 0.3 conn03 (RC12-X02): after an automatic reconnect of a host that doesn't attach to tmux the user is in a NEW
     * shell (the old one may linger on the server until sshd notices). Once per host per app start, and not while held
     * keys are on offer: a snack pointing at the host's "Attach to tmux" switch. 1.0 (home10, M12): called from
     * [noteReconnects] (so it also shows when the reconnect happened while this screen was away); returns whether it showed.
     */
    private fun tmuxTip(s: SessionInfo): Boolean {
        if (s.tmux || s.shellEnded || term.heldCount(s.id) > 0) return false
        if (!ReconnectTips.tmuxShown.add(s.host.id)) return false
        val saved = isSaved(s.host)
        stage.snack(getString(R.string.cn_tmux_tip), if (saved) getString(R.string.cl_err_edit_host) else null,
            onAction = if (saved) ({ editHost(s.host) }) else null)
        return true
    }

    /**
     * 1.0 (home10, M12 — dev-phone-vc38: the shell reconnected while the editor was in front and nothing said so): once per
     * AUTOMATIC reconnect ([SessionInfo.autoReconnects]; never after a user-started connect or retry) of the session on
     * screen, a short note over the terminal — 「已重新連線・新的 shell」 (or tmux re-attached / the Cloudflare path changed) —
     * for ~3 s (the accessibility recommended timeout), announced by TalkBack as a polite live region; never a dialog.
     * While this screen isn't resumed (editor / Files in front, screen off) the note waits and shows on the next resume.
     * The first reconnect of a non-tmux host shows the existing tmux tip snack instead (it says the same, plus the fix).
     */
    private fun noteReconnects() {
        val ids = HashSet<String>(); for (s in infos) ids.add(s.id)
        ReconnectTips.noted.keys.retainAll(ids)
        val s = currentInfo() ?: return
        when (ReconnectNote.step(s.autoReconnects, ReconnectTips.noted[s.id] ?: 0, s.state == SessionState.CONNECTED, s.shellEnded,
            resumed && built)) {
            ReconnectNote.Step.NONE, ReconnectNote.Step.WAIT -> return
            ReconnectNote.Step.MARK_ONLY -> { ReconnectTips.noted[s.id] = s.autoReconnects; return }
            ReconnectNote.Step.SHOW -> ReconnectTips.noted[s.id] = s.autoReconnects
        }
        if (tmuxTip(s)) { hideNote(); return }
        showNote(getString(when (ReconnectNote.kind(tmux = s.tmux, pathChanged = s.pathChanged)) {
            ReconnectNote.Kind.NEW_SHELL -> R.string.p10h_ws_reconnected_shell
            ReconnectNote.Kind.TMUX -> R.string.p10h_ws_reconnected_tmux
            ReconnectNote.Kind.PATH_NEW_SHELL -> R.string.p10h_ws_reconnected_path_shell
            ReconnectNote.Kind.PATH_TMUX -> R.string.cn_reconnected_path
        }))
    }

    private fun showNote(text: CharSequence) {
        if (!built) return
        notePill.removeCallbacks(noteHide)
        notePill.animate().cancel()
        notePill.text = ""
        notePill.alpha = 0f
        placeNote()
        notePill.visibility = View.VISIBLE
        // The live region announces a text change of a shown view: the text lands one frame after it appears.
        notePill.post { if (notePill.visibility == View.VISIBLE) notePill.text = text }
        notePill.animate().alpha(1f).setDuration(Motion.STD).setInterpolator(Motion.decel).start()
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        val ms = am?.getRecommendedTimeoutMillis(ReconnectNote.SHOW_MS.toInt(),
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT) ?: ReconnectNote.SHOW_MS.toInt()
        notePill.postDelayed(noteHide, ms.toLong())
    }

    private fun hideNote() {
        if (!built || notePill.visibility != View.VISIBLE) return
        notePill.removeCallbacks(noteHide)
        notePill.animate().cancel()
        notePill.animate().alpha(0f).setDuration(Motion.FAST).withEndAction {
            notePill.visibility = View.GONE; notePill.text = ""
        }.start()
    }

    /**
     * fix42b (A-N1 = NIT 15, dev-emu-vc40 row 15, shots 40-50-r6-*): at Text size Largest, 360 dp, the short note sat at
     * y 452 (8 dp under the body's top), 4 px under the terminal's top (y 448), and covered rows 1–2 (+5 px of row 3) for
     * its ~3 s, while the long tmux card started at y 513, 15 px under row 1's bottom (498). The note now starts one
     * terminal row + 8 dp under the terminal's top ([TerminalView.getCellHeight]; its paddingTop counted), so the first
     * row (the new shell's prompt) stays readable, like the long card; never lower than 56 dp above the body's bottom (a
     * short terminal: keyboard up, landscape). Before the terminal has a size: the old 8 dp. Timing is unchanged.
     */
    private fun placeNote() {
        val lp = notePill.layoutParams as FrameLayout.LayoutParams
        val tv = term.terminalView
        var top = dp(this, 8)
        if (tv != null && tv.height > 0 && tv.cellHeight > 0 && termBody.height > 0) {
            val a = IntArray(2); tv.getLocationInWindow(a)
            val b = IntArray(2); termBody.getLocationInWindow(b)
            val below = (a[1] - b[1]).coerceAtLeast(0) + tv.paddingTop + tv.cellHeight + dp(this, 8)
            top = below.coerceAtMost((termBody.height - dp(this, 56)).coerceAtLeast(dp(this, 8)))
        }
        if (lp.topMargin != top) { lp.topMargin = top; notePill.layoutParams = lp }
    }

    /**
     * RC3-07: px of the terminal view covered by the ended / failed card (or the RC3-05 fallback banner); the TerminalView
     * then lets its last rows scroll up above it (blank rows under the card), keeping DESIGN §8's dimmed, scrollable
     * terminal under a bottom sheet. 8 dp gap above the card. 0 when nothing covers it. fix7-ws RC5-05: the view lifts
     * by what the output needs (OverlayRows.liftRowsFor): its last row with output sits right above the card; output
     * that already fits above it stays put.
     */
    private fun updateTermObscured() {
        if (!built) return
        val tv = term.terminalView ?: return
        var px = 0
        if (dock.visibility == View.VISIBLE && dockScroll.height > 0 && tv.height > 0) {
            val a = IntArray(2); tv.getLocationInWindow(a)
            val d = IntArray(2); dockScroll.getLocationInWindow(d)
            px = (a[1] + tv.height - d[1] + dp(this, 8)).coerceAtLeast(0)
        } else if (bannerWanted || heldWanted) px = bannerObscuredPx
        // fix7-ws RC5-05: also with an unchanged px: the view lifts only as far as its last output row needs (the last
        // screenful right above the card, no blank gap), and re-checks that on each layout (cheap; a no-op at 0).
        tv.setBottomObscuredPx(px)
    }

    private fun hideCover() {
        if (currentFocus?.let { inCard(it) } == true) parkFocus() // RC4-02: the terminal, not Back (RC3-02 focuses it next)
        cardKey = null; cardPrimary = null; cardAct = false; cardFocusPending = false
        dock.visibility = View.GONE
        coverWanted = false
        termA11y(true)
        stageLineV = null
        if (cover.visibility != View.VISIBLE) return
        cover.animate().cancel()
        if (Motion.reduced(cover)) { cover.visibility = View.GONE; return }
        cover.animate().alpha(0f).setDuration(Motion.FAST).withEndAction { cover.visibility = View.GONE; cover.alpha = 1f }.start()
    }

    private fun showCover() {
        dock.visibility = View.GONE
        coverWanted = true
        termA11y(false)
        stageLineV = null
        cover.animate().cancel(); cover.alpha = 1f
        cover.visibility = View.VISIBLE
        card = coverCard
        term.hideKeyboard()
    }

    /** The bottom card over the terminal (M4). The terminal underneath keeps its scrollback, scrolling and selection. */
    private fun showDock() {
        cover.animate().cancel(); cover.visibility = View.GONE; cover.alpha = 1f
        coverWanted = false
        termA11y(true) // the dimmed terminal under the bottom card stays readable + scrollable (M4)
        stageLineV = null
        dock.visibility = View.VISIBLE
        card = dockCard
        term.hideKeyboard()
    }

    private val docked get() = card === dockCard

    /**
     * RC8-E01 (term-polish): under the OPAQUE cover (connecting / failed / ended without output / no session) the whole
     * terminal screen leaves the accessibility tree: its suggestion chips (one could read another session's last command),
     * key bar and the previous session's text are hidden there, so TalkBack can't read or press them. Back when the
     * cover goes or turns into the bottom card. Keyboard focus is untouched (RC4-02 needs the terminal focusable).
     */
    private fun termA11y(on: Boolean) {
        val v = if (on) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (term.importantForAccessibility != v) term.importantForAccessibility = v
    }

    private fun cardTitle(s: CharSequence) = Ui.text(this, s, Type.TITLE, wc(R.color.cl_ws_text)).apply {
        gravity = if (docked) Gravity.START else Gravity.CENTER; isAccessibilityHeading = true
    }

    private fun cardBody(s: CharSequence, mono: Boolean = false): TextView =
        (if (mono) Ui.monoText(this, s, 13f, wc(R.color.cl_ws_muted)) else Ui.text(this, s, Type.BODY_SM, wc(R.color.cl_ws_muted))).apply {
            gravity = if (docked) Gravity.START else Gravity.CENTER; setLineSpacing(0f, 1.2f)
        }

    private fun cardButtons(b: List<View>) {
        val box = Ui.vbox(this)
        for (v in b) box.addView(v, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        card.addView(box, lp(MATCH, WRAP).m(this, 0, 12, 0, 0))
    }

    /**
     * rc3-fix (M3): one full-width primary, then the secondary actions two per row (ghosts), so a card with Retry +
     * Edit + Copy details + Close stays short enough to leave the terminal readable above it.
     */
    private fun cardActions(primary: View?, secondary: List<View>) {
        cardPrimary = primary // RC4-02: where a navigation key from the terminal lands (and an act card's first focus)
        val box = Ui.vbox(this)
        primary?.let { box.addView(it, lp(MATCH, WRAP).m(this, 0, 8, 0, 0)) }
        for (row in secondary.chunked(2)) {
            val h = Ui.hbox(this)
            row.forEachIndexed { i, v -> h.addView(v, lp(0, WRAP, 1f).m(this, if (i == 0) 0 else 8, 0, 0, 0)) }
            box.addView(h, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        }
        card.addView(box, lp(MATCH, WRAP).m(this, 0, 10, 0, 0))
    }

    private fun cardTile(icon: Int, fg: Int, bg: Int) {
        card.addView(Controls.tile(this, icon, fg, bg, 52, 16f, 26), lp(dp(this, 52), dp(this, 52)).m(this, 0, 4, 0, 14))
    }

    /** Docked card header: 40 dp tile + title on one row (the centred 52 dp tile is for the full cover). */
    private fun cardHead(icon: Int, fg: Int, bg: Int, title: CharSequence) {
        if (!docked) { cardTile(icon, fg, bg); card.addView(cardTitle(title), lp(MATCH, WRAP)); return }
        val row = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(Controls.tile(this, icon, fg, bg, 40, 13f, 22), lp(dp(this, 40), dp(this, 40)).m(this, 0, 0, 12, 0))
        row.addView(cardTitle(title), lp(0, WRAP, 1f))
        card.addView(row, lp(MATCH, WRAP))
    }

    private fun coverProgress(title: String, s: SessionInfo, retryNow: Boolean) {
        beginCard(dockIt = false, kind = if (retryNow) "reconnecting" else "progress", act = false)
        card.addView(spinner(this, 28, wc(R.color.cl_ws_accent)), lp(dp(this, 28), dp(this, 28)).m(this, 0, 4, 0, 16))
        val titleV = cardTitle(title)
        card.addView(titleV, lp(MATCH, WRAP))
        if (retryNow) progressTitleV = titleV
        card.addView(cardBody(Fmt.address(s.host), mono = true), lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        // RC3-10: the step we are really at (was a fixed "Checking Cloudflare Access…" for Access hosts, even while the
        // password sheet was up). Updated in place when a prompt sheet opens / closes and once a second.
        val line = cardBody(stageLine(s) ?: "")
        line.visibility = if (line.text.isEmpty()) View.GONE else View.VISIBLE
        card.addView(line, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        stageLineV = line
        val btns = ArrayList<View>()
        if (retryNow) btns.add(Controls.primary(this, getString(R.string.cl_ws_retry_now)) { flow.retry(s) })
        btns.add(Controls.ghost(this, getString(R.string.cl_cancel)) { closeSession(s, confirm = false) })
        cardButtons(btns)
    }

    /**
     * rc3-fix (UX review M3): no failure card is a dead end. Every cause gets a next step besides Close:
     * - RETRY / SIGN_IN: that primary, plus Edit host (saved) or Edit & retry (quick connect, unsaved).
     * - EDIT (typo, refused port, not SSH, refused sign-in / token): Edit host or Edit & retry as the primary, Try again too.
     * - NONE (TLS, no common algorithm, engine missing): Try again (TLS can be a captive portal), Edit, Copy details.
     * - HOST_KEY_CHANGED keeps its hard-stop Details only (never a plain retry).
     * Edit & retry opens Add host prefilled from the quick-connect target (unsaved); its Save & connect replaces this
     * failed session with the saved host's new one.
     */
    private fun coverFailed(s: SessionInfo, overTerm: Boolean) {
        if (cancelled(s)) { coverCancelled(s, overTerm); return }
        // RC4-02: an act card (its primary takes focus), except the host-key stop: no key typed ahead may open it.
        beginCard(overTerm, "failed:" + s.failure, act = s.failure != FailureCause.HOST_KEY_CHANGED)
        val err = Fmt.error(this, s.failure, s.host, s.netCode, s.hop) // 0.4: a failure on a jump hop names that hop
        // fix7-ws (fix6 open item): a neutral status (host key not trusted, server's sign-in timeout, browser sign-in
        // cancelled) gets the cancelled card's muted tile (cl_muted on cl_surface2, fix4-ws measured) and the same title
        // as the app bar, the chip and the Sessions tab; Fmt.error's body and actions stay. No error colour, no Details
        // (the user's own stop or a timeout: no engine detail worth showing), like coverCancelled.
        val neutral = neutralFail(s)
        if (neutral) cardHead(if (s.failure == FailureCause.HOST_KEY_REJECTED) R.drawable.ic_cl_shield else R.drawable.ic_cl_lock,
            R.color.cl_muted, R.color.cl_surface2, failedTitle(s))
        else cardHead(R.drawable.ic_cl_alert, R.color.cl_err, R.color.cl_err_soft, err.title)
        card.addView(cardBody(err.body), lp(MATCH, WRAP).m(this, 0, if (docked) 8 else 6, 0, 0))
        s.failureMessage?.takeIf { it.isNotBlank() && !neutral }?.let { msg ->
            val det = Controls.textButton(this, getString(R.string.cl_err_details), wc(R.color.cl_ws_accent, text = true), Type.BUTTON_SM) {
                // NIT-08 (lane polish): a localized sentence first, the raw engine line under "Technical detail".
                CDialog(stage).title(getString(R.string.cl_err_details)).message(Fmt.errorDetails(this, s.failure, s.netCode, msg)).apply {
                    action(getString(R.string.cl_err_copy_details)) { copyDetails(s, err) }
                    action(getString(R.string.cl_close), primary = true)
                }.show()
            }
            card.addView(det, lp(WRAP, WRAP).m(this, if (docked) -8 else 0, 4, 0, 0))
        }
        val hopEdit = hopToEdit(s)
        val saved = hopEdit != null || isSaved(s.host)
        val retry = { primary: Boolean ->
            if (primary) Controls.primary(this, getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { flow.retry(s) }
            else Controls.ghost(this, getString(R.string.cl_retry)) { flow.retry(s) }
        }
        val edit = { primary: Boolean ->
            // 0.4 (ui04-sec → ui04-power): a sign-in / host-key / address failure ON a jump hop edits that hop's host.
            val label = getString(if (hopEdit != null) R.string.p4p_err_edit_hop else if (saved) R.string.cl_err_edit_host else R.string.cl_err_edit_retry)
            val b = if (primary) Controls.primary(this, label, R.drawable.ic_cl_pencil) { editFailed(s, saved) }
                else Controls.ghost(this, label) { editFailed(s, saved) }
            if (hopEdit != null) b.contentDescription = getString(R.string.p4p_err_edit_hop_a11y, hopEdit.displayName)
            b
        }
        val close = Controls.ghost(this, getString(R.string.cl_close)) { closeSession(s, confirm = false) }
        if (s.failure == FailureCause.HOST_KEY_CHANGED) {
            cardActions(Controls.danger(this, getString(R.string.cl_err_details), R.drawable.ic_cl_shield) { flow.showHostKeyChanged(s) {} },
                listOf(close))
            return
        }
        when (err.action) {
            Fmt.ErrorAction.RETRY -> cardActions(retry(true), listOf(edit(false), close))
            Fmt.ErrorAction.SIGN_IN -> cardActions(
                Controls.primary(this, getString(R.string.cl_err_sign_in), R.drawable.ic_cl_cloud) { flow.retry(s) }, listOf(edit(false), close))
            Fmt.ErrorAction.EDIT -> cardActions(edit(true), listOf(retry(false), close))
            Fmt.ErrorAction.NONE -> cardActions(retry(true), listOf(edit(false),
                Controls.ghost(this, getString(R.string.cl_err_copy_details)) { copyDetails(s, err) }, close))
        }
    }

    /**
     * RC3-11: Cancel on the password / passphrase / sign-in answers sheet. Neutral (the ended card's muted lock tile, no
     * error colour, no Details): "Sign-in cancelled", Try again (primary) / Close. F4-NIT-9: when nobody answered the
     * prompt in time ([promptTimedOut]) the same card says "Sign-in timed out" / Consolu stopped waiting, since the user
     * didn't cancel anything.
     */
    private fun coverCancelled(s: SessionInfo, overTerm: Boolean) {
        val timedOut = promptTimedOut(s)
        beginCard(overTerm, if (timedOut) "timed-out" else "cancelled", act = true)
        cardHead(R.drawable.ic_cl_lock, R.color.cl_muted, R.color.cl_surface2,
            getString(if (timedOut) R.string.term_prompt_timeout_title else R.string.term_cancelled_title))
        card.addView(cardBody(getString(if (timedOut) R.string.term_prompt_timeout_body else R.string.term_cancelled_body,
            s.host.displayName)), lp(MATCH, WRAP).m(this, 0, if (docked) 8 else 6, 0, 0))
        cardActions(Controls.primary(this, getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { flow.retry(s) },
            listOf(Controls.ghost(this, getString(R.string.cl_close)) { closeSession(s, confirm = false) }))
    }

    /**
     * RC3-10: the connecting card's step line. Sources: the open prompt first (it is what the user is looking at), then the
     * registry's step (ServerInfoKeys.CONNECT_STAGE / ACCESS_OK, supplied by fix4-flow). Without either, derived from the
     * last prompt this attempt showed. Access is shown as passed only when ACCESS_OK says so or a prompt proves it:
     * a host-key or sign-in-answers prompt only comes from the SSH server, so for Access hosts it proves the Access hop
     * passed; a password prompt can come before the route (password missing from the Vault), so it proves nothing.
     */
    private fun stageLine(s: SessionInfo): String? {
        if (s.state != SessionState.CONNECTING) { stageLast.remove(s.id); accessProven.remove(s.id); return null }
        val access = Fmt.accessHost(s.host) != null
        // F4-NIT-5: the registry reporting an early step without ACCESS_OK means a fresh attempt (e.g. revived by the
        // network while this screen was away and never saw it fail): nothing from an earlier attempt holds.
        val early = s.serverInfo[SI_STAGE] == "dns" || s.serverInfo[SI_STAGE] == "access"
        if (early && s.serverInfo[SI_ACCESS_OK] != "1") { stageLast.remove(s.id); accessProven.remove(s.id) }
        val p = sm.pendingPrompts().firstOrNull { it.session.id == s.id && !it.isDone }
        if (p != null) stageLast[s.id] = if (p is Prompt.AccessSignIn) LAST_ACCESS else LAST_CREDENTIALS
        val fromServer = p is Prompt.HostKey || p is Prompt.KeyboardInteractive || (p is Prompt.Password && p.retry)
        if (access && (fromServer || s.serverInfo[SI_ACCESS_OK] == "1")) accessProven.add(s.id)
        val step: String = when (p) {
            is Prompt.AccessSignIn -> return getString(R.string.term_stage_access_sign_in)
            is Prompt.HostKey -> getString(R.string.term_stage_hostkey)
            is Prompt.Password -> getString(R.string.term_stage_password)
            is Prompt.KeyboardInteractive -> getString(R.string.term_stage_answers)
            null -> when (s.serverInfo[SI_STAGE]) {
                "dns" -> return getString(R.string.cl_stage_dns, Fmt.accessHost(s.host) ?: s.host.hostname)
                "access" -> return getString(R.string.cl_stage_access)
                "ssh" -> getString(R.string.cl_stage_ssh)
                "auth" -> getString(R.string.cl_stage_auth)
                "shell" -> getString(R.string.cl_stage_shell)
                // A password / answers sheet is (about to be) up but not in pendingPrompts yet.
                "credentials" -> getString(R.string.term_stage_password)
                // No registry step: after the Access sign-in comes SSH; after any credentials prompt, signing in.
                else -> when (stageLast[s.id]) {
                    LAST_ACCESS -> getString(R.string.cl_stage_ssh)
                    LAST_CREDENTIALS -> getString(R.string.cl_stage_auth)
                    else -> return if (access) getString(R.string.cl_stage_access) else null
                }
            }
        }
        return if (s.id in accessProven) getString(R.string.term_stage_access_ok) + getString(R.string.cl_sep) + step else step
    }

    private fun updateStageLine() {
        val v = stageLineV ?: return
        val s = currentInfo() ?: return
        if (s.state != SessionState.CONNECTING) return
        val t = stageLine(s) ?: ""
        if (v.text.toString() != t) {
            v.text = t
            v.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Saved host → its editor; quick connect (unsaved) → Add host prefilled from the target ("Edit & retry"). */
    private fun editFailed(s: SessionInfo, saved: Boolean) {
        // 0.4: a failure on a jump hop opens the hop's own saved host (no replaceSession: its Save & connect must not
        // swap this target's session for one to the hop); Try again on the card then rebuilds the whole chain.
        hopToEdit(s)?.let { hop -> startActivity(HostEditActivity.intent(this, hop.id)); return }
        val h = s.host
        startActivity(if (saved) HostEditActivity.intent(this, h.id, replaceSession = s.id)
            else HostEditActivity.prefill(this, h.username, h.hostname, h.port, replaceSession = s.id))
    }

    /**
     * 0.4 (ui04-sec, C08 13:49): the saved jump host a failure happened ON (SessionInfo.hop, net04), for a cause-based
     * card (sign-in, host key, address…); null for the target itself and for the jump_* chain-setup cards (JUMP_INVALID /
     * a "jump_" net code: the chain is the target's setting, so Edit host stays on the target).
     */
    private fun hopToEdit(s: SessionInfo): Host? {
        val hop = s.hop ?: return null
        if (s.failure == FailureCause.JUMP_INVALID || s.netCode?.startsWith("jump_") == true) return null
        return Backend.stores(this).hosts.get(hop.host.id)
    }

    /** M3 "Copy details": a redacted plain-text report (ErrorReport: no JWT, client id / secret, cookie, key or password). */
    private fun copyDetails(s: SessionInfo, err: Fmt.ErrorText) {
        val ver = try {
            val pi = packageManager.getPackageInfo(packageName, 0)
            getString(R.string.app_name) + " " + pi.versionName + " (" + pi.longVersionCode + ")"
        } catch (_: Exception) { getString(R.string.app_name) }
        val route = when (s.host.route) { // 0.4: a Jump chain is reported as such (never "direct")
            is Route.CloudflareAccess -> "cloudflare-access"
            is Route.Jump -> "jump"
            else -> "direct"
        }
        val text = ErrorReport.build(ver, err.title, err.body, s.netCode, s.failure?.name, route, s.failureMessage)
        VaultUi.copy(this, stage, getString(R.string.cl_err_copy_details), text, card)
    }

    private fun coverEnded(s: SessionInfo, exit: TerminalExit?, overTerm: Boolean) {
        beginCard(overTerm, "ended", act = true)
        cardHead(R.drawable.ic_cl_power, R.color.cl_muted, R.color.cl_surface2, getString(R.string.cl_ws_ended))
        // BUG-06 (lane polish): `exit` / `exit 3` show the code; a shell killed by a signal names it (e.g. "KILL").
        val body = when {
            exit != null && exit.kind == TerminalExit.Kind.EXITED && exit.exitStatus >= 0 ->
                getString(R.string.cl_ws_exit_status, exit.exitStatus)
            exit != null && exit.kind == TerminalExit.Kind.EXITED && !exit.signal.isNullOrBlank() ->
                getString(R.string.cl_ws_exit_signal, exit.signal)
            else -> getString(R.string.cl_ws_disconnected)
        }
        card.addView(cardBody(body), lp(MATCH, WRAP).m(this, 0, if (docked) 8 else 6, 0, 0))
        val sec = ArrayList<View>()
        if (isSaved(s.host)) sec.add(Controls.ghost(this, getString(R.string.cl_err_edit_host)) { editHost(s.host) })
        sec.add(Controls.ghost(this, getString(R.string.cl_close)) { closeSession(s, confirm = false) })
        cardActions(Controls.primary(this, getString(R.string.cl_ws_reconnect), R.drawable.ic_cl_refresh) { flow.retry(s) }, sec)
    }

    private fun coverEmpty() {
        beginCard(dockIt = false, kind = "empty", act = false)
        cardTile(R.drawable.ic_cl_terminal, R.color.cl_tile_ok, R.color.cl_tile_term)
        card.addView(cardTitle(getString(R.string.cl_sessions_empty_title)), lp(MATCH, WRAP))
        card.addView(cardBody(getString(R.string.cl_sessions_empty_body)), lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        // fix10b RC9-E20/E22 (C03): go to the Hosts tab itself, clearing any
        // Files / workspace layers above MainActivity, instead of finish() landing on whatever is below.
        // nav03: CLEAR_TOP would also close an editor above with unsaved changes, so WorkspaceNav asks about it first.
        cardButtons(listOf(Controls.primary(this, getString(R.string.cl_sessions_go_hosts)) {
            WorkspaceNav.afterEditorCheck(this) {
                startActivity(Intent(this, com.lulabs.consolu.ui.MainActivity::class.java)
                    .putExtra(com.lulabs.consolu.ui.files.FilesActivity.EXTRA_SHOW_HOSTS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }))
    }

    private fun scheduleTick() {
        ticker.removeCallbacksAndMessages(null)
        if (!resumed) return
        val s = currentInfo() ?: return
        val period = when {
            s.state == SessionState.RECONNECTING && s.nextRetryAtMs != null -> 1000L
            s.state == SessionState.CONNECTING && stageLineV != null -> 1000L // RC3-10 (prompts don't publish)
            else -> return
        }
        ticker.postDelayed({
            renderBar()
            // 1.0 (home10b, P-2 live regions = final results only): the per-second countdown changes the words without
            // TalkBack re-reading the banner / card every second ([LiveBox.tick]); a real change still comes through sync().
            if (banner.visibility == View.VISIBLE) currentInfo()?.let { i -> banner.tick { bannerText.text = stateLine(i) } }
            if (cover.visibility == View.VISIBLE && currentInfo()?.state == SessionState.RECONNECTING) {
                // RC4-02 (fix5): the countdown in place; rebuilding the card each second moved keyboard focus off its
                // Retry now and back (and re-announced it). A real change still comes through sync() → renderState().
                val t = progressTitleV
                val s2 = currentInfo()
                if (t != null && s2 != null && t.isAttachedToWindow && cardKey == (currentId ?: "") + "/reconnecting") coverCard.tick { t.text = stateLine(s2) }
                else renderState()
            }
            updateStageLine()
            scheduleTick()
        }, period)
    }

    private fun applyKeepScreenOn() {
        val on = Backend.stores(this).settings.get().keepScreenOn && infos.any { it.state == SessionState.CONNECTED }
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun applySettings() {
        if (!built) return
        val st = Backend.stores(this).settings.get()
        if (term.fontSizeSp != st.terminalFontSizeSp) term.setFontSizeSp(st.terminalFontSizeSp)
        term.setKeyBarLayout(if (st.keyBarLayout.isEmpty()) null else st.keyBarLayout.joinToString(" "))
        term.setBellHaptic(st.bell == Bell.HAPTIC)
        applyKeepScreenOn()
    }

    // ------------------------------------------------------------------------------------------------ actions
    private fun isSaved(h: Host) = Backend.stores(this).hosts.get(h.id) != null

    private fun editHost(h: Host) = startActivity(HostEditActivity.intent(this, h.id))

    private fun closeSession(s: SessionInfo, confirm: Boolean) {
        val go = {
            HostGoneGuard.firstNotice(s.id) // fix43 (UX41-2): the user's own close is never "…was deleted"
            sm.close(s.id)
            // 1.2.27 C62-B (fix90 item 1a): the last session gone → the task's whole workspace closes (Files included)
            when (DisconnectRules.afterClose(sm.sessions().size)) {
                DisconnectRules.After.LEAVE_TO_HOSTS -> WorkspaceNav.leaveAfterLastSession(this)
                DisconnectRules.After.STAY -> stage.snack(getString(R.string.cl_ws_session_closed))
            }
        }
        // 0.4 ui04-power (NIT): say so when an editor of this host has unsaved changes (and ask even with the
        // confirm setting off, so those changes are never a surprise).
        // 1.2.26 C61-B (fix89 item 1): the line counts the files (「1 file has unsaved changes: dl.conf.」, plurals EN + zh).
        val dirty = if (confirm && s.isLive) WorkspaceNav.dirtyEditorNames(this, s.host.id) else emptyList()
        // 1.2.27 C62-B (fix90 item 1b/1c): names via UnsavedNames.list — ", " / 「、」 then "and N more" (no 「· ….」)
        if (DisconnectRules.mustAsk(confirm, s.isLive, dirty.size, Backend.stores(this).settings.get().confirmOnExit)) {
            val body = DisconnectRules.body(getString(R.string.cl_ws_disconnect_body), dirty.size) { n ->
                // 1.2.27 C62-B2 (rev-vc74 NIT-3): two names "a and b"; no second stop after a name ending in one
                val names = com.lulabs.consolu.ui.edit.UnsavedNames.list(dirty, getString(R.string.p5e_names_sep),
                    { first, more -> getString(R.string.p5e_names_more, first, more) }, { a, b -> getString(R.string.fx90_names_two, a, b) })
                com.lulabs.consolu.ui.edit.UnsavedNames.oneStop(Fmt.plural(this, R.plurals.fx89_ws_disconnect_unsaved, n, n, names), names)
            }
            CDialog.confirm(stage, getString(R.string.cl_ws_disconnect_title, s.host.displayName),
                body, getString(R.string.cl_ws_disconnect), destructive = true) { go() }
        } else go()
    }

    /** Reconnect: retry a dropped session; a connected one is closed and opened again (tmux re-attaches). */
    private fun reconnect(s: SessionInfo) {
        if (s.state == SessionState.CONNECTED || s.state == SessionState.CONNECTING) {
            val go = { pendingHostId = s.host.id; HostGoneGuard.firstNotice(s.id); sm.close(s.id); flow.connect(s.host) }
            if (Backend.stores(this).settings.get().confirmOnExit && !s.tmux)
                CDialog.confirm(stage, getString(R.string.cl_ws_reconnect) + "?", getString(R.string.cl_ws_disconnect_body),
                    getString(R.string.cl_ws_reconnect)) { go() }
            else go()
        } else flow.retry(s)
    }

    private fun showMenu() {
        val s = currentInfo()
        if (s != null) sessionMenu(s) else onNewSessionRequested(bar)
    }

    private fun sessionMenu(s: SessionInfo) {
        val items = ArrayList<MenuItem>()
        if (s.id != currentId) items.add(MenuItem(R.drawable.ic_cl_terminal, getString(R.string.cl_ws_open_now)) { select(s.id) })
        // term-polish (0.2): Files at the folder this session's shell is in (prompt / OSC 7), else this host's last / home.
        if (s.state == SessionState.CONNECTED)
            items.add(MenuItem(R.drawable.ic_cl_folder, getString(R.string.term_ws_show_in_files)) { openFiles(s) })
        // 1.1 term11 (UX10-18): find in this session's scrollback (on the device only), for the session on screen.
        if (s.id == currentId && shown.containsKey(s.id) && !coverWanted)
            items.add(MenuItem(R.drawable.ic_cl_search, getString(R.string.p11t_menu_search), opensTextField = true) { term.openSearch(null) })
        // ui04-power (0.4): Snippets (picker → Insert / Run, P-6) and Port forwards (with "N on" while listening).
        if (s.state == SessionState.CONNECTED)
            items.add(MenuItem(R.drawable.ic_cl_snippet, getString(R.string.p4p_ws_snippets)) { openSnippets(s) })
        val fwdOn = ForwardCounts.listening(sm, s.id)
        items.add(MenuItem(R.drawable.ic_p4p_forward, getString(R.string.p4p_fwd_menu),
            note = if (fwdOn > 0) getString(R.string.p4p_fwd_menu_on, fwdOn) else null) { openForwards(s) })
        items.add(MenuItem(R.drawable.ic_cl_info, getString(R.string.cl_ws_host_info)) { hostInfo(s) })
        items.add(MenuItem(R.drawable.ic_cl_refresh, getString(R.string.cl_ws_reconnect)) { reconnect(s) })
        // 1.0 (home10b, ux-1.0a UX10-3): the disabled "Duplicate session · soon" row is gone — no "coming soon" rows in 1.0.
        // SessionRegistry.open keeps one connection per host, so a second shell on the same host is post-1.0.
        if (isSaved(s.host)) items.add(MenuItem(R.drawable.ic_cl_pencil, getString(R.string.cl_err_edit_host)) { editHost(s.host) })
        items.add(MenuItem(R.drawable.ic_cl_power, getString(R.string.cl_ws_disconnect), destructive = true) { closeSession(s, confirm = true) })
        Menus.show(stage, s.host.displayName, Fmt.address(s.host), items)
    }

    private fun hostInfo(s: SessionInfo) {
        val c = this
        val h = s.host
        val sh = Sheet(stage)
        sh.header(h.displayName, Fmt.address(h), HostTiles.tile(c, h)) // mock-01 tile (S13b)
        val info = s.serverInfo
        fun row(label: Int, value: String?, mono: Boolean = false) {
            if (value.isNullOrBlank()) return
            val r = Ui.vbox(c).apply { Ui.pad(this, 20, 10, 20, 10); minimumHeight = dp(c, 48); isFocusable = true }
            r.addView(Ui.text(c, getString(label), Type.CAPTION, R.color.cl_muted))
            val v = if (mono) Ui.monoText(c, value, 13f, R.color.cl_text) else Ui.text(c, value, Type.BODY, R.color.cl_text)
            if (mono) v.setTextIsSelectable(true)
            r.addView(v, lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        row(R.string.cl_ws_info_user, h.username)
        row(R.string.cl_ws_info_route, when (val r = h.route) {
            is Route.CloudflareAccess -> Fmt.routeLabel(c, r) + getString(R.string.cl_sep) + r.accessHostname
            else -> Fmt.routeLabel(c, r)
        })
        val key = (h.auth as? HostAuth.Key)?.let { Backend.stores(c).keys.get(it.keyId) }
        row(R.string.cl_ws_info_auth, Fmt.authLabel(c, h, key))
        if (s.state == SessionState.CONNECTED) {
            s.connectedAtMs?.let { row(R.string.cl_ws_info_connected, Fmt.elapsed(c, System.currentTimeMillis() - it)) }
            shellOpenMs(s)?.let { row(R.string.cl_ws_info_shell_open, Fmt.ms(c, it)) }
            row(R.string.cl_ws_info_tmux, getString(if (s.tmux) R.string.cl_on else R.string.cl_off))
        } else row(R.string.cl_ws_info_connected, stateLine(s))
        row(R.string.cl_ws_info_server, info[ServerInfoKeys.SERVER_VERSION], mono = true)
        val known = flow.knownHostFor(h)
        val fp = info[ServerInfoKeys.FINGERPRINT] ?: known?.fingerprint
        val kt = info[ServerInfoKeys.HOST_KEY_TYPE] ?: known?.keyType
        if (fp != null) row(R.string.cl_ws_info_hostkey, Fmt.hostKeyTypeLabel(kt) + "\n" + fp, mono = true)
        row(R.string.cl_ws_info_kex, info[ServerInfoKeys.KEX], mono = true)
        row(R.string.cl_ws_info_cipher, listOfNotNull(info[ServerInfoKeys.CIPHER], info[ServerInfoKeys.MAC])
            .joinToString(getString(R.string.cl_sep)).ifBlank { null }, mono = true)
        // conn-fix U3 (gap 9, applied by C03): keepalives, longest server silence, Access pings, process pauses (frozen=),
        // background wake-lock state — readable on the phone for the DEVICE CHECKS. No secrets in it.
        // 0.3 conn03 (RC12-X03): this host's last drops (newest first; at most 5 here, all 20 of every host in logcat
        // ConsoluConn `drop_record` and Settings → About → Diagnostics): layer, end trigger, connection age, server silence,
        // network, app state. No content.
        // 0.3 polish03 (UX N15): health in plain words here; both raw blocks above sit under a collapsed "Diagnostics"
        // expander with Copy (HostInfoHealth).
        if (s.state == SessionState.CONNECTED) sm.healthSummary(s.id)?.let { sh.body.addView(HostInfoHealth.row(c, it), lp(MATCH, WRAP)) }
        val raw = if (s.state == SessionState.CONNECTED) sm.health(s.id) else null
        HostInfoHealth.diagnostics(c, raw, sm.drops(h.id))?.let { sh.body.addView(it, lp(MATCH, WRAP)) }
        if (isSaved(h)) sh.footer.addView(Controls.ghost(c, getString(R.string.cl_err_edit_host), R.drawable.ic_cl_pencil) {
            sh.dismiss(); editHost(h)
        }, lp(MATCH, WRAP).m(c, 20, 0, 20, 10))
        sh.show()
    }

    // ------------------------------------------------------------------------------------------------ term host
    override fun onSessionSelected(id: String) { if (id != currentId) { currentId = id; sync() } }

    /** "+": pick another saved host (one that's already open is just selected). */
    override fun onNewSessionRequested(anchor: View) {
        val items = ArrayList<MenuItem>()
        for (h in Backend.stores(this).hosts.sorted()) {
            val open = infos.firstOrNull { it.host.id == h.id && it.isLive }
            items.add(MenuItem(HostTiles.icon(h),
                h.displayName, note = if (open != null) getString(R.string.cl_ws_open_now) else null) {
                if (open != null) select(open.id) else flow.connect(h)
            })
        }
        if (items.isEmpty()) { stage.snack(getString(R.string.cl_ws_new_empty)); return }
        Menus.show(stage, getString(R.string.cl_ws_new_session), getString(R.string.cl_ws_new_sub), items)
    }

    override fun onSessionMenuRequested(id: String, anchor: View) { infos.firstOrNull { it.id == id }?.let { sessionMenu(it) } }
    override fun onReconnectRequested(id: String) { infos.firstOrNull { it.id == id }?.let { flow.retry(it) } }
    override fun onCloseSessionRequested(id: String) { infos.firstOrNull { it.id == id }?.let { closeSession(it, confirm = false) } }
    override fun onSessionFinished(id: String, exit: TerminalExit) { if (id == currentId) renderState() }
    override fun onTitleChanged(id: String, title: String) {}
    override fun onWorkingDirectoryChanged(id: String, path: String, host: String?) {
        if (path.startsWith("/")) cwds[id] = path // term-polish: "Show in Files" / the Files button
    }

    // ------------------------------------------------------------------------------------- files + cd (term-polish, 0.2)
    /** Files button / "Show in Files": the Files screen (lane files-ui) for [s], at its shell's folder when known. */
    private fun openFiles(s: SessionInfo?) {
        if (s == null || s.state != SessionState.CONNECTED) { stage.snack(getString(R.string.term_ws_files_offline)); return }
        FilesEntry.open(this, s.id, filesPath(s))
    }

    /**
     * The folder Files opens at: the selected session's prompt path when its cursor line is a shell prompt showing one
     * (term/WorkingDirectory.fromPromptFor: absolute, or "~" / "~/..." when that "~" is the login user's home), else
     * the session's last OSC 7 directory, else null (FilesEntry: this host's last folder, else the login home).
     * fix10-core (RC9-E04): "~" and "~/..." pass through; the Files screen expands them with its SFTP home (fix10-files).
     * Another user's "~" (after sudo -i / su) gives null from fromPromptFor and falls through to OSC 7 as before.
     */
    private fun filesPath(s: SessionInfo): String? {
        val id = s.id
        val prompt = if (shown.containsKey(id) && term.currentSessionId == id) term.promptDirectory(s.host.username) else null
        return prompt?.takeIf { it.startsWith("/") || it == "~" || it.startsWith("~/") } ?: cwds[id]?.takeIf { it.startsWith("/") }
    }

    /** WorkspaceEntry.openTerminalAt's intent: remember the folder for its session (the extra is consumed once). */
    private fun takeCdExtra(i: Intent?) {
        val path = i?.getStringExtra(EXTRA_CD) ?: return
        i.removeExtra(EXTRA_CD)
        val id = i.getStringExtra(EXTRA_SESSION) ?: return
        pendingCd = id to path
        pendingCdAt = SystemClock.uptimeMillis()
    }

    /**
     * WorkspaceEntry.openTerminalAt, on arrival (from [sync]): once the session is the selected, connected one with its
     * terminal on screen, type `cd -- '<path>'` + Enter when the shell sits at an empty prompt (TerminalScreen
     * .canTypeCommandNow: input gate open, no full-screen app, a shell prompt with nothing typed, not a password prompt).
     * Otherwise copy the command and say so. A path with control characters is never typed (term/CdCommand.of = null).
     * Waits up to [CD_WAIT_MS] for the session / terminal, [CD_PROMPT_WAIT_MS] for a prompt once it is on screen.
     */
    private fun runPendingCd() {
        val (id, path) = pendingCd ?: return
        ticker.removeCallbacks(cdRetry)
        val s = infos.firstOrNull { it.id == id }
        if (s == null || !s.isLive) { pendingCd = null; return } // closed meanwhile: nothing to cd in
        val cmd = CdCommand.of(path)
        if (cmd == null) { pendingCd = null; stage.snack(getString(R.string.term_cd_unsafe)); return }
        val ready = id == currentId && s.state == SessionState.CONNECTED && shown.containsKey(id) && term.currentSessionId == id
        if (ready && term.canTypeCommandNow()) { pendingCd = null; term.sendText(cmd + "\r"); return }
        val waited = SystemClock.uptimeMillis() - pendingCdAt
        if (waited < (if (ready) CD_PROMPT_WAIT_MS else CD_WAIT_MS)) { ticker.postDelayed(cdRetry, CD_RETRY_MS); return }
        pendingCd = null
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("cd", cmd))
        stage.snack(getString(R.string.term_cd_copied))
    }

    /** WorkspaceEntry.typeInTerminal's intent: remember the command for its session (the extra is consumed once). */
    private fun takeTypeExtra(i: Intent?) {
        val cmd = i?.getStringExtra(EXTRA_TYPE) ?: return
        i.removeExtra(EXTRA_TYPE)
        val id = i.getStringExtra(EXTRA_SESSION) ?: return
        pendingType = id to cmd
        pendingTypeAt = SystemClock.uptimeMillis()
    }

    /** fix44 (UX42-1): the live session the host editor's Save & connect opened while it still runs on the old settings. */
    private var pendingOldSettings: String? = null

    /** ConnectFlow.connectAndOpen's [EXTRA_OLD_SETTINGS] (consumed once, like [takeCdExtra]). */
    private fun takeOldSettingsExtra(i: Intent?) {
        val sid = i?.getStringExtra(EXTRA_OLD_SETTINGS) ?: return
        i.removeExtra(EXTRA_OLD_SETTINGS)
        pendingOldSettings = sid
    }

    /**
     * 1.0 fix44 (review-ux-vc42 UX42-1): 「Saved. This session still uses the old settings.」 + Reconnect, once, on the
     * screen the user lands on. Reconnect = the session menu's [reconnect] (its confirm when the setting asks for one); the
     * new attempt re-reads the saved host (SessionRegistry.runAttemptInner). Nothing if the session ended meanwhile.
     */
    private fun showOldSettingsNote() {
        val sid = pendingOldSettings ?: return
        if (!resumed || !built || isDestroyed) return
        pendingOldSettings = null
        if (infos.none { it.id == sid && it.isLive }) return
        stage.snack(getString(R.string.p10x_ws_old_settings), getString(R.string.cl_ws_reconnect), onAction = {
            infos.firstOrNull { it.id == sid && it.isLive }?.let { reconnect(it) }
        })
    }

    /**
     * 0.5 W-5 (WorkspaceEntry.typeInTerminal), on arrival (from [sync]), mirroring [runPendingCd]: once the session is the
     * selected, connected one with its terminal on screen and the shell sits at an empty prompt (canTypeCommandNow), TYPE the
     * command with NO Enter, then say so (snack + TalkBack). A command that fails [WorkspaceEntry.typeable] is never typed.
     * Unlike cd there is no clipboard fallback: after the waits it says nothing was typed.
     */
    private fun runPendingType() {
        val (id, cmd) = pendingType ?: return
        ticker.removeCallbacks(typeRetry)
        val s = infos.firstOrNull { it.id == id }
        if (s == null || !s.isLive) { pendingType = null; return } // closed meanwhile: nothing to type into
        if (!WorkspaceEntry.typeable(cmd)) { pendingType = null; stage.snack(getString(R.string.p5w_type_unsafe)); return }
        val ready = id == currentId && s.state == SessionState.CONNECTED && shown.containsKey(id) && term.currentSessionId == id
        if (ready && pendingCd == null && term.canTypeCommandNow()) {
            pendingType = null
            term.sendText(cmd) // W-5: no "\r" — the user checks it and presses Enter
            bar.announceForAccessibility(getString(R.string.p5w_type_typed_a11y,
                com.lulabs.consolu.ui.snippets.SnippetText.shortCommand(cmd)))
            stage.snack(getString(R.string.p5w_type_typed))
            return
        }
        val waited = SystemClock.uptimeMillis() - pendingTypeAt
        if (waited < (if (ready) CD_PROMPT_WAIT_MS else CD_WAIT_MS)) { ticker.postDelayed(typeRetry, CD_RETRY_MS); return }
        pendingType = null
        stage.snack(getString(R.string.p5w_type_not_ready))
    }

    override fun onFontSizeChanged(sp: Float) {
        val v = sp.coerceIn(8f, 32f)
        Backend.stores(this).settings.update { it.copy(terminalFontSizeSp = v) }
    }

    override fun onOpenUrl(url: String): Boolean = false
    override fun onSearchRequested(selectedText: String) {}

    /** A multi-line paste runs each line: ask first. */
    override fun onConfirmPaste(text: String, paste: Runnable): Boolean {
        if (snippetPasteOk) return false // ui04-power: a snippet's Insert / Run tap is the confirm (P-6)
        val lines = text.trimEnd('\n', '\r').split('\n').size
        if (lines < 2) return false
        val name = currentInfo()?.host?.displayName ?: ""
        CDialog.confirm(stage, getString(R.string.cl_ws_paste_title, lines), getString(R.string.cl_ws_paste_body, name),
            getString(R.string.cl_ws_paste_yes)) { paste.run() }
        return true
    }

    override fun onBell(id: String) {
        // term buzzes itself (setBellHaptic, set from Settings in applySettings); never a sound.
    }

    /**
     * ui04-power (0.4, R1 landed by net04): the key bar's Snippets key → the same picker as ⋮ → Snippets, for the session on
     * screen. Not connected → the snack (the picker would only type into nothing); the picker itself never runs on its own (P-6).
     */
    override fun onSnippetsRequested() {
        val s = currentInfo() ?: return
        if (s.state != SessionState.CONNECTED) { Haptics.reject(bar); stage.snack(getString(R.string.p4p_pick_not_connected)); return }
        openSnippets(s)
    }

    /**
     * sec-0.4 SN-5 (ux04fix): a long-press on a snippet chip opens that snippet's sheet with its live preview (Insert / Run),
     * never runs it unseen — the chip shows only the name. Same typing path as the picker (SN-3 promise travels along).
     */
    override fun onSnippetChipHeld(snippetId: String) {
        val s = currentInfo() ?: return
        if (s.state != SessionState.CONNECTED) { Haptics.reject(bar); stage.snack(getString(R.string.p4p_pick_not_connected)); return }
        val sn = Backend.stores(this).snippets.all().firstOrNull { it.id == snippetId } ?: return
        val sid = s.id
        SnippetSheets.sheetFor(this, sn, s.host, term.getSession(sid)?.emulator?.isBracketedPasteMode == true) { _, text, run, eachLine ->
            typeSnippet(sid, sn, text, run, eachLine)
        }
    }

    /** sec-0.4 L-7 (ux04fix): the veil can't cover the terminal's own popup windows — close them as it goes on. */
    override fun onVeilOn() {
        if (built) term.closeTransientWindows()
    }

    companion object {
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.SESSION_ID"
        /** term-polish (WorkspaceEntry.openTerminalAt): a folder (absolute remote path) to cd into in EXTRA_SESSION. */
        const val EXTRA_CD = "com.lulabs.consolu.extra.CD_PATH"
        /** 0.5 W-5 (WorkspaceEntry.typeInTerminal): a one-line command to type, WITHOUT Enter, into EXTRA_SESSION's shell. */
        const val EXTRA_TYPE = "com.lulabs.consolu.extra.TYPE_TEXT"
        /** 1.0 fix44 (UX42-1, ConnectFlow.connectAndOpen): this live session still runs on the host's settings from before a save. */
        const val EXTRA_OLD_SETTINGS = "com.lulabs.consolu.extra.OLD_SETTINGS"
        private const val CD_WAIT_MS = 5000L
        private const val CD_PROMPT_WAIT_MS = 1000L
        private const val CD_RETRY_MS = 150L
        /** term-polish: at most one colour rebuild per this many ms ([recreateForColours]); per process. */
        private const val COLOUR_RECREATE_GAP_MS = 3000L
        private var colourRecreateAt = 0L
        private const val SI_CURRENT = "ws.current"
        /** ui04-power: at most this many snippet chips in the suggestion row. */
        private const val SNIPPET_CHIPS = 6
        private val CHIP_ON = Type.Style(13.5f, 600)

        /** RC3-10: the registry's step keys (fix4-ws REQUEST 1, supplied by fix4-flow); absent = derive from prompts. */
        private const val CHIP_ADD_TAG = "ws-chip-add"
        /** SessionRegistry's netCode for a prompt nobody answered in time (SessionRegistry.kt, RC3-10/11). */
        private const val NET_PROMPT_TIMEOUT = "prompt_timeout"
        private const val SI_STAGE = ServerInfoKeys.CONNECT_STAGE // fix4-flow (RC3-10): "dns"|"access"|"ssh"|"auth"|"credentials"|"shell"
        private const val SI_ACCESS_OK = ServerInfoKeys.ACCESS_OK
        private const val LAST_CREDENTIALS = 1 // host key / password / answers sheet
        private const val LAST_ACCESS = 2 // the Cloudflare Access sign-in sheet
        /** M4 dim over the terminal under the bottom card: 35 % ws_bg (review: ≤ 40 %, output stays readable). */
        private const val DOCK_DIM = 0x59
        /**
         * RC4-02: the focus ring sits this far outside a card button (2 dp ring + 2 dp gap): the filled primary is the
         * ring's own colour (#F4B544), so a ring on its edge would be invisible. Ring on ws_card #151A21 = 9.60:1.
         */
        private const val CARD_RING_OUTSET_DP = 4
        /** ux-fix BUG-04: below this terminal height (≈ 16 rows at the default 13 sp) the chips yield to the IME. */
        /** Chips stay up with the IME only if the terminal keeps this much height (≈ 18 rows at 13 sp). */
        private const val MIN_TERM_DP = 360
        /** nav03: the terminal height the workspace bar must leave (≈ 12 rows at 13 sp), else it steps aside. */
        private const val WBAR_MIN_TERM_DP = 200

        fun intent(ctx: Context, sessionId: String): Intent = Intent(ctx, WorkspaceActivity::class.java)
            .putExtra(EXTRA_SESSION, sessionId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

/** 0.3 conn03 (RC12-X02): hosts whose "new shell after reconnect" tmux tip was shown in this process. */
private object ReconnectTips {
    val tmuxShown = HashSet<String>()
    /** 1.0 (home10, M12): per session id, the [SessionInfo.autoReconnects] already noted (process-wide: survives a recreate). */
    val noted = HashMap<String, Int>()
}

/**
 * 1.0 (home10b, P-2 "live regions only for final results"; kit10 lint R): a polite live-region box (the reconnecting banner,
 * the cover card) whose once-a-second countdown (「5 秒後重新連線」 → 「4 秒後…」) changes its words through [tick] without
 * TalkBack re-reading the whole box every second. A text change inside a live region reaches the region through
 * ViewGroup.notifySubtreeAccessibilityStateChanged (synchronously, from the child's setText); [tick] swallows only those
 * notifications, so the box still announces when it appears and on every real change made outside [tick] (sync()).
 */
private class LiveBox(c: Context, horizontal: Boolean) : LinearLayout(c) {
    private var quiet = false

    init {
        orientation = if (horizontal) HORIZONTAL else VERTICAL
        if (horizontal) gravity = Gravity.CENTER_VERTICAL
    }

    fun tick(change: () -> Unit) {
        quiet = true
        try { change() } finally { quiet = false }
    }

    override fun notifySubtreeAccessibilityStateChanged(child: View, source: View, changeType: Int) {
        if (quiet) return
        super.notifySubtreeAccessibilityStateChanged(child, source, changeType)
    }
}
