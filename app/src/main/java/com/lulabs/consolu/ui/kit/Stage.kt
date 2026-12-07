package com.lulabs.consolu.ui.kit

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Stage = every activity's root (lane ui kit). Holds the screen [content] plus in-window overlays: bottom sheets,
 * dialogs and snackbars. Overlays are plain views (no Dialog windows), so they share the activity's insets, animate
 * with the predictive-back gesture, and keep TalkBack modal (content is hidden from accessibility while an overlay
 * is up).
 */
class Stage(val act: Activity) : FrameLayout(act) {
    val content = FrameLayout(act)
    private val overlays = ArrayList<Overlay>()
    /** keys04 (0.4 P-10): this screen's hardware-keyboard shortcuts (Shortcuts.kt); nothing fires until the screen binds. */
    val keys = Shortcuts(this)
    /**
     * Snackbars float this far above the bottom inset (e.g. over a bottom nav). Set by the screen. 1.2.31 C66-B2 (fix94,
     * rev-vc78 NIT-2): a change re-pads a snack that is already showing (the editor's lift changes when the keyboard and
     * its key row come and go while the Trim snack is up); Snack.applyInsets clamps it (KitRules.snackLift).
     */
    var snackLiftPx = 0
        set(v) { if (field != v) { field = v; if (snack != null) post { reSnack() } } } // posted: setters run from layout listeners
    private var lastInsets: WindowInsets? = null
    private var snack: Snack? = null

    /** fix94 (C66-B2): re-pads the showing snack with the current lift and insets (and the stage's size, for the clamp). */
    private fun reSnack() { val i = lastInsets ?: return; snack?.applyInsets(i) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != oldh) post { reSnack() } // fix94 (C66-B2): rotation / window resize: the lift clamp uses the stage height (posted: not mid-layout)
    }

    init {
        addView(content, Ui.flp(MATCH, MATCH))
        setOnApplyWindowInsetsListener { _, insets ->
            lastInsets = insets
            for (o in overlays) o.applyInsets(insets)
            snack?.applyInsets(insets)
            content.dispatchApplyWindowInsets(insets)
            insets
        }
    }

    fun setContent(v: View) { content.removeAllViews(); content.addView(v, Ui.flp(MATCH, MATCH)) }

    fun hasOverlay(): Boolean = overlays.isNotEmpty()

    /**
     * 1.2.29 C64-B: one log line's worth of what [hasOverlay] sees (kinds, showing flags, age) — for a screen that ignores
     * an app-bar tap because an overlay is up, so a device round can tell an open sheet from a stuck one. Names only.
     */
    fun overlayNote(): String {
        val now = SystemClock.uptimeMillis()
        return overlays.joinToString(",") { "${it.javaClass.simpleName}(showing=${it.isShowing},age=${now - it.openedAt}ms)" }
    }

    internal fun add(o: Overlay) {
        // Keyboard focus (fix4-rf, R1 item 3): remember where focus was, so it can go back there when [o] closes.
        o.focusBefore = findFocus()
        o.openedAt = SystemClock.uptimeMillis()
        overlays.add(o)
        refreshFocusTrap() // before addView: WorkspaceActivity reacts to the hierarchy change with the trap in place
        addView(o, Ui.flp(MATCH, MATCH))
        lastInsets?.let { o.applyInsets(it) } ?: requestApplyInsets()
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        snack?.bringToFront()
        // Not in touch mode (hardware keyboard / D-pad): focus moves to the overlay's first control, as a real dialog
        // window would. Posted: callers may still be filling the sheet right after show().
        post { if (!isInTouchMode && o.isShowing && topShowing() === o && !o.hasFocus()) o.focusFirst() }
    }

    internal fun remove(o: Overlay) {
        overlays.remove(o)
        refreshFocusTrap()
        removeView(o)
        if (overlays.isEmpty()) content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /**
     * [o] started closing (its exit animation runs until [remove]). Focus goes back where it was before [o] opened, at
     * once, so keys typed during the exit animation already reach that view: the shell, a form field, the button that
     * opened the sheet. If that view is gone or can't take focus, the overlay below gets its first control, or the
     * screen its default focus (keyboard only; in touch mode nothing is focused that wasn't before).
     */
    internal fun leaving(o: Overlay) {
        refreshFocusTrap()
        val back = o.focusBefore
        o.focusBefore = null
        // A dialog opened from this sheet goes back to what the sheet would have gone back to.
        for (p in overlays) if (p !== o && p.focusBefore?.let { OverlayFocus.within(it, o) } == true) p.focusBefore = back
        if (!o.hasFocus() && findFocus() != null) return // focus never moved into o (touch mode): leave it alone
        val restored = back != null && back.isAttachedToWindow && !OverlayFocus.within(back, o) && back.requestFocus()
        if (restored || isInTouchMode) return
        val top = topShowing()
        if (top != null) top.focusFirst() else content.restoreDefaultFocus()
    }

    /** The overlay keys and focus belong to: the newest one that is not closing. */
    internal fun topShowing(): Overlay? = overlays.lastOrNull { it.isShowing }

    /**
     * Focus trap: while an overlay is open, nothing behind it (the screen, or a lower overlay) can take keyboard focus,
     * so Tab / arrows stay inside the sheet or dialog. Only the top overlay's descendants are focusable.
     */
    private var contentFocusability = -1
    private fun refreshFocusTrap() {
        val top = topShowing()
        if (top == null) {
            if (contentFocusability >= 0) { content.descendantFocusability = contentFocusability; contentFocusability = -1 }
        } else if (contentFocusability < 0) {
            contentFocusability = content.descendantFocusability
            content.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        // 1.2.9 fix65 (rev-vc56 NIT-2): the screen comes back for accessibility as soon as the last overlay starts closing
        // (the same moment its focusability does), not only in remove() after the exit animation — the closing overlay is
        // already hidden below, so TalkBack otherwise saw an empty stage for that window.
        content.importantForAccessibility = StageA11y.contentImportance(top != null)
        for (o in overlays) {
            val on = o === top
            o.descendantFocusability = if (on) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
            o.defaultTarget(on)
            // 1.2.9 fix64: the accessibility twin of the focus trap — lower overlays hidden from accessibility while a
            // dialog is on top. Only [content] was hidden while an overlay was open, so a dialog over a sheet that stays
            // open (Vault › key › Delete over the key detail sheet; Remove / Forget close their menu first) shared the
            // window's tree with the sheet: TalkBack could reach the sheet's controls behind the dialog.
            // Now every overlay but the top showing one is hidden (NO_HIDE_DESCENDANTS); the top one is AUTO. A closing
            // overlay is not "showing", so it is hidden at once and the one below comes back for TalkBack as focus does.
            o.importantForAccessibility = StageA11y.overlayImportance(on)
        }
    }

    /**
     * Any focus Android assigns inside the stage while an overlay is open (touch mode ending, focus cleared, the
     * default-focus chain) goes to the top overlay's focus target, not to whichever control comes first in it.
     */
    override fun restoreDefaultFocus(): Boolean {
        if (!isInTouchMode) topShowing()?.let { if (it.focusFirst()) return true }
        return super.restoreDefaultFocus()
    }

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        if (!isInTouchMode) topShowing()?.let { if (it.focusFirst()) return true }
        return super.onRequestFocusInDescendants(direction, previouslyFocusedRect)
    }

    private var claimedKey = KeyEvent.KEYCODE_UNKNOWN

    /**
     * fix6 (NIT-Esc on screens): Esc that nothing on this screen used acts as Back ([OverlayKeys.screenEscape]): the
     * host editor's "discard changes?" path, Sessions / Vault → Hosts, Settings → back, Hosts → leave the app (the
     * system default, the same as Back). WorkspaceActivity turns it off: there Esc is the shell's (vim), and chrome mode
     * / sheets handle Esc themselves.
     */
    var escapeIsBack = true
    /**
     * sec-0.4 L-6 (ux04fix): set / cleared by BaseActivity.setVeil with the app-lock veil. While true the pre-IME pass and
     * the focused-chain key pass are swallowed here too, so the Esc / keys04 chord handling can't act even if a key reached
     * the view tree without going through the Activity (defence in depth beside FLAG_NOT_FOCUSABLE).
     */
    var veiled = false
    /** fix6: uptime ms when this window last got focus: an Esc pressed before that (held across a screen change) never acts. */
    private var windowFocusAt = 0L
    /** fix6: the event [dispatchKeyEvent] routed during the current [dispatchFromActivity] pass (identity; KeyEvents are pooled). */
    private var routed: KeyEvent? = null
    /** fix7-flow: uptime ms when an Esc last asked the soft keyboard to hide ([OverlayKeys.IME_SETTLE_MS]). */
    private var imeHiddenAt = Long.MIN_VALUE / 4

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) windowFocusAt = SystemClock.uptimeMillis()
    }

    /**
     * fix4-rf (R1 item 3): no key reaches the screen behind an open sheet or dialog. A sheet without a text field used
     * to leave focus on the view behind it (e.g. the shell: WorkspaceActivity's KeyRouting passes keys through to
     * normal dispatch while an overlay is up, and normal dispatch went to the still-focused terminal). Now, when focus
     * is outside the top overlay, the first key only moves focus into it and is swallowed with its repeats and release.
     * NIT-Esc (fix5): Esc closes the top overlay itself, as Back does (cancelable honoured), from anywhere — a text field
     * in it too — instead of relying on the system's Esc → Back fallback, which some keyboards (injected keys) never
     * get. Once per press: the key is claimed, so its repeats and release are swallowed and the overlay below stays.
     * With no overlay open Esc is untouched here (the screen's: [dispatchFromActivity] decides Esc = Back after normal
     * dispatch, fix6). A key pressed before the overlay opened (held, or still in flight) never acts inside it. The
     * decision is [OverlayKeys.route] (JVM-tested).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (veiled) return true // sec-0.4 L-6
        routed = event
        return when (guard(event, findFocus())) {
            OverlayKeys.PASS -> super.dispatchKeyEvent(event)
            OverlayKeys.UNHANDLED -> false
            else -> true
        }
    }

    /**
     * fix7-flow (RC5-01, fix6's open item): **one Esc = exactly one Back press**, app-wide. Esc is decided here, on the
     * focused chain BEFORE the input method and before the focused view ([OverlayKeys.escape], JVM-tested): soft keyboard
     * up → hide it (focus stays); else an open overlay closes (fix5); else, on screens that opted in ([escapeIsBack]), the
     * screen's Back (fix6) — the host editor's discard / close, Sessions / Vault → Hosts, Settings → back, Hosts → leave.
     * Before, a focused text field (or the keyboard bound to it) ate the first Esc in the host editor (RC5-01), and on
     * Hosts with the search keyboard up Esc left the app at once. Only Esc is looked at; every other key, and every Esc
     * [OverlayKeys.escape] passes (the workspace's Esc with nothing open is the shell's), takes the normal path.
     */
    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (veiled) return true // sec-0.4 L-6: no Esc / chord (Ctrl+Shift+W, Ctrl+Shift+T…) acts behind the app-lock veil
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && OverlayKeys.escapeDecidedIn(true, findFocus() != null) &&
            escapeKey(event)) return true
        // keys04 (P-10): a claimed chord's repeats / release, and terminal / editor-page chords, before the IME sees them.
        if (keys.preIme(event)) return true
        return super.dispatchKeyEventPreIme(event)
    }

    /** fix7-flow: one Esc through [OverlayKeys.escape] with its side effects; true = consumed. */
    private fun escapeKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount == 0 && event.keyCode == claimedKey) claimedKey = KeyEvent.KEYCODE_UNKNOWN // a new press
        // term-polish UI-1 (0.2, applied by C03): a bare first Esc in a focused text field with a selection only ends the
        // selection (and its action-mode toolbar), as Back's first step would; the release is then swallowed through the
        // claimed path (OverlayKeys.escape: claimed && !first → ESC_SWALLOW, which clears claimedKey).
        val tv = findFocus() as? TextView
        if (tv != null && OverlayKeys.escapeCollapses(down, event.repeatCount, !event.isSystem && event.hasNoModifiers(),
                tv.selectionStart, tv.selectionEnd)) {
            (tv.text as? android.text.Spannable)?.let {
                android.text.Selection.setSelection(it, maxOf(tv.selectionStart, tv.selectionEnd))
            }
            claimedKey = event.keyCode
            return true
        }
        val top = topShowing()
        val r = OverlayKeys.escape(escapeIsBack, top != null, hasOverlay(), imeVisible(), imeHiddenAt,
            !event.isSystem && event.hasNoModifiers(), down, event.repeatCount, event.downTime, windowFocusAt,
            top?.openedAt ?: 0L, event.keyCode == claimedKey)
        when (r) {
            OverlayKeys.ESC_PASS -> return false
            OverlayKeys.ESC_HIDE_IME -> { claimedKey = event.keyCode; hideImeForEscape() }
            OverlayKeys.ESC_CLOSE -> { claimedKey = event.keyCode; top?.escape() }
            OverlayKeys.ESC_BACK -> {
                claimedKey = event.keyCode
                @Suppress("DEPRECATION") act.onBackPressed() // BaseActivity: the app's Back stack first, else the system default
            }
            OverlayKeys.ESC_SWALLOW -> if (!down && event.keyCode == claimedKey) claimedKey = KeyEvent.KEYCODE_UNKNOWN
        }
        return true
    }

    /** fix7-flow: the soft keyboard is on screen (window insets; false before the first layout). */
    private fun imeVisible(): Boolean = rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

    /** fix7-flow: Esc's first step when the keyboard is up, the same as Back's: hide it, keep focus where it is. */
    private fun hideImeForEscape() {
        imeHiddenAt = SystemClock.uptimeMillis()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    /** The overlay guard for one event, with its side effects (claim, focus, close); returns the [OverlayKeys] result. */
    private fun guard(event: KeyEvent, f: View?): Int {
        val top = topShowing()
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount == 0 && event.keyCode == claimedKey) claimedKey = KeyEvent.KEYCODE_UNKNOWN // a new press
        val r = OverlayKeys.route(top != null, f != null && top != null && OverlayFocus.within(f, top), event.isSystem,
            event.keyCode == KeyEvent.KEYCODE_ESCAPE, down, event.repeatCount, event.downTime, top?.openedAt ?: 0L,
            claimedKey != KeyEvent.KEYCODE_UNKNOWN && event.keyCode == claimedKey)
        when (r) {
            OverlayKeys.CLAIM -> { claimedKey = event.keyCode; top?.focusFirst() }
            OverlayKeys.CLOSE -> { claimedKey = event.keyCode; top?.escape() }
            OverlayKeys.SWALLOW -> if (!down && event.keyCode == claimedKey) claimedKey = KeyEvent.KEYCODE_UNKNOWN
        }
        return r
    }

    /**
     * fix6: BaseActivity.dispatchKeyEvent runs the whole activity dispatch through here ([normal] = Activity's own).
     * A view tree delivers a key only along the focused chain, so with nothing focused (touch mode: the usual state on
     * Hosts or Settings; Esc doesn't leave touch mode) [dispatchKeyEvent] never runs. Then the same overlay guard runs
     * here with no focus (an open sheet's Esc closes it, other keys move focus into it, claimed keys stay swallowed).
     * Last, an Esc nobody handled acts as Back when [OverlayKeys.screenEscape] says so; the key is claimed, so its
     * repeats and release are swallowed and a held Esc never closes a second screen or dialog. fix7-flow: Esc is now
     * decided before any of this ([escapeKey]: pre-IME, or here first when nothing is focused).
     */
    fun dispatchFromActivity(event: KeyEvent, normal: (KeyEvent) -> Boolean): Boolean {
        // fix7-flow: with nothing focused there was no pre-IME pass ([dispatchKeyEventPreIme]); the same Esc decision
        // runs here first. With focus, the pre-IME pass already decided (and only an Esc it passed gets this far).
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && OverlayKeys.escapeDecidedIn(false, findFocus() != null) &&
            escapeKey(event)) return true
        // keys04 (P-10): shortcuts around the normal path (Shortcuts.dispatch: a claimed press's repeats / release and
        // terminal / page chords first; a chord the focused view didn't use after it).
        return keys.dispatch(event) { e -> dispatchNormal(e, normal) }
    }

    /** [dispatchFromActivity]'s normal path (fix6): the activity's dispatch, then the overlay guard for an unrouted key. */
    private fun dispatchNormal(event: KeyEvent, normal: (KeyEvent) -> Boolean): Boolean {
        routed = null
        val handled = normal(event)
        val seen = routed === event
        routed = null
        if (!seen && !handled) {
            when (guard(event, null)) {
                OverlayKeys.PASS -> {}
                OverlayKeys.UNHANDLED -> return false
                else -> return true
            }
        }
        // fix7-flow: Esc as the screen's Back moved to [escapeKey] (pre-IME / nothing focused): with the keyboard hidden
        // OverlayKeys.escape says ESC_BACK exactly where fix6's screenEscape said true (OverlayKeysTest), so an Esc that
        // gets here was passed and is not Back.
        return handled
    }

    /** Close every overlay (e.g. before leaving the screen). */
    fun dismissAll() { for (o in ArrayList(overlays)) o.dismiss() }

    // ------------------------------------------------------------------ snackbar
    /**
     * [action2] (fix6, the battery hint): a second, quieter action (e.g. 「不再顯示」); with two actions the message
     * sits above a right-aligned action row. Never takes focus or touches the IME. [onGone] stays the last parameter
     * (HostSnacks passes it as a trailing lambda).
     */
    fun snack(message: CharSequence, action: CharSequence? = null, durationMs: Long = if (action != null) 6000 else 3200,
              onAction: (() -> Unit)? = null, action2: CharSequence? = null, onAction2: (() -> Unit)? = null,
              actionArmed: (() -> Boolean)? = null,
              onGone: ((acted: Boolean) -> Unit)? = null) {
        snack?.hide(false)
        // 1.2.31 C66-B (fix94): [actionArmed] false = the main action ignores this tap (the snack stays up)
        val s = Snack(this, message, action, onAction, onGone, action2, onAction2, actionArmed)
        snack = s
        addView(s, Ui.flp(MATCH, WRAP, Gravity.BOTTOM))
        lastInsets?.let { s.applyInsets(it) }
        s.show(durationMs)
    }

    internal fun snackGone(s: Snack) { if (snack === s) snack = null; removeView(s) }

    /** Dismiss the current snackbar now (e.g. its undo is no longer possible). */
    fun hideSnack() { snack?.hide(false) }

    /** 1.2.16 fix74: the snackbar up now (null = none); a caller keeps it to take down only its own one later. */
    val currentSnack: Snack? get() = snack

    /** 1.2.16 fix74: dismiss [only] if it is still the one up — never a newer, unrelated snackbar. */
    fun hideSnack(only: Snack?) { if (only != null && snack === only) only.hide(false) }
}

/** Base for full-window overlays: scrim + a panel; back dismisses. */
abstract class Overlay(val stage: Stage) : FrameLayout(stage.act) {
    protected val scrim = View(stage.act).apply {
        setBackgroundColor(Ui.color(context, R.color.cl_scrim)); alpha = 0f
    }
    var onDismiss: (() -> Unit)? = null
    var cancelable = true
    /**
     * polish04 (forward form discard guard): asked when the USER closes the overlay — Back, predictive back, a scrim tap, Esc
     * or a sheet's drag-down. true = hold it: the overlay stays (a back preview or drag springs back) and [onHeldClose] runs,
     * e.g. a "Discard changes?" dialog. [dismiss] itself never asks, so Save / Delete / Discard close at once.
     */
    var holdClose: () -> Boolean = { false }
    var onHeldClose: () -> Unit = {}
    protected var showing = false
    protected val back = BackHandle(stage.act, { userClose() }, { onBackProgress(it) }, { onBackCancel() })

    /** polish04: a close the user asked for (see [holdClose]). */
    protected fun userClose() {
        if (!cancelable || !showing) return
        if (!holdClose()) { dismiss(); return }
        onBackCancel()
        onHeldClose()
    }
    /** Stage bookkeeping (fix4-rf): focus before this overlay opened, and when it opened (uptime ms, as KeyEvent). */
    internal var focusBefore: View? = null
    internal var openedAt = 0L
    internal val isShowing: Boolean get() = showing
    private var defaultView: View? = null

    init {
        addView(scrim, Ui.flp(MATCH, MATCH))
        // RC12-E01: the second tap of a fast double tap (≈100 ms) that opened this overlay must not land on its own scrim and dismiss it.
        scrim.setOnClickListener {
            val age = SystemClock.uptimeMillis() - openedAt
            if (cancelable && (openedAt == 0L || age >= android.view.ViewConfiguration.getDoubleTapTimeout())) userClose()
        }
        scrim.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // Clickable only to take taps; never a keyboard stop (a clickable view is focusable by default since API 26).
        scrim.isFocusable = false
        isClickable = true
        isFocusable = false
    }

    abstract fun applyInsets(insets: WindowInsets)
    protected open fun onBackProgress(p: Float) {}
    protected open fun onBackCancel() {}
    protected abstract fun animateIn()
    protected abstract fun animateOut(end: () -> Unit)

    fun show() {
        if (showing) return
        finishExit() // fix12-ui: shown again while its exit was still pending → off the stage first, never added twice
        showing = true
        stage.add(this)
        back.enable()
        animateIn()
    }

    /** NIT-Esc (fix5): Esc on this overlay = Back: closes it unless it isn't [cancelable] (Stage.dispatchKeyEvent). */
    internal fun escape() { userClose() }

    open fun dismiss() {
        if (!showing) return
        showing = false
        back.disable()
        stage.leaving(this) // focus goes back now, not after the exit animation (fix4-rf)
        // 1.2 int12 (term12 REQUEST 3): skipped once when the caller's next step focuses a text field ([keepImeOnDismiss]).
        if (keepImeOnce) keepImeOnce = false else hideIme()
        // fix12-ui RC10-E03: removal never hangs on the exit animation alone. Android drops a withEndAction when the
        // animation is cancelled or never ticks (window mid IME / inset change); the overlay then stayed on the stage,
        // clickable and transparent — an invisible tap sink ("Close does nothing", no log). A timer finishes it.
        exitPending = true
        exitHandler.removeCallbacks(exitFallback)
        exitHandler.postDelayed(exitFallback, exitFallbackMs())
        animateOut { finishExit() }
    }

    /** fix12-ui: true from [dismiss] until the overlay is off the stage ([finishExit]). */
    private var exitPending = false

    /** 1.2 int12: see [keepImeOnDismiss]. */
    private var keepImeOnce = false

    /**
     * 1.2 int12 (term12 REQUEST 3, E46-3): the NEXT [dismiss] leaves the soft keyboard as it is (no hideSoftInputFromWindow),
     * for a caller that focuses a text field right after (MenuItem.opensTextField: ⋮ › Search). One-shot, opt-in.
     */
    fun keepImeOnDismiss() { keepImeOnce = true }
    private val exitFallback = Runnable { finishExit() }

    /** fix12-ui: takes the overlay off the stage once, from the exit animation's end or the fallback timer. */
    private fun finishExit() {
        if (!exitPending) return
        exitPending = false
        exitHandler.removeCallbacks(exitFallback)
        stage.remove(this)
        onDismiss?.invoke()
    }

    /** fix12-ui: off the stage at once, no animation (a stale overlay being replaced); [onDismiss] runs. */
    internal fun removeNow() {
        if (showing) {
            showing = false
            back.disable()
            stage.leaving(this)
            exitPending = true
        }
        if (!exitPending && parent != null) exitPending = true
        finishExit()
    }

    /** fix12-ui RC10-E03: a dismissed overlay (exit running or stuck) never takes a tap: it goes to what's below. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = if (!showing) false else super.dispatchTouchEvent(ev)

    /**
     * The control that gets keyboard focus when this overlay opens without touch (and its default focus while it is
     * on top). Never a scroll container, and Sheet / CDialog keep it off a primary action where they can (see there).
     */
    protected open fun focusTarget(): View? = OverlayFocus.first(this)

    /** Marks / unmarks [focusTarget] as the window's default focus (the view Android picks when touch mode ends). */
    internal fun defaultTarget(on: Boolean) {
        defaultView?.let { if (it.isFocusedByDefault) it.isFocusedByDefault = false }
        defaultView = null
        if (on) focusTarget()?.let { it.isFocusedByDefault = true; defaultView = it }
    }

    /** Moves keyboard focus to [focusTarget] (re-picked: the content may have changed since show()). */
    internal fun focusFirst(): Boolean {
        defaultTarget(true)
        return defaultView?.requestFocus() == true
    }

    protected fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    private companion object {
        /** Main-looper handler: runs even when this view was never attached (View.postDelayed would park the runnable). */
        val exitHandler = android.os.Handler(android.os.Looper.getMainLooper())

        /** Longest exit (Sheet: Motion.STD) scaled by the system animator speed, plus slack. */
        fun exitFallbackMs(): Long =
            (Motion.STD * maxOf(1f, ValueAnimator.getDurationScale())).toLong() + 300L
    }
}

/**
 * Bottom sheet (mock 05/08: surface, 28dp top corners, 38x4 handle). Content goes in [body] (scrolls when tall).
 * Drag the handle / top area down, tap the scrim, or Back to dismiss; follows predictive back on API 34+. The panel
 * pads itself by the navigation bar and the IME, so fields stay above the keyboard.
 */
class Sheet(stage: Stage) : Overlay(stage) {
    private val ctx = stage.act
    val panel = Ui.vbox(ctx)
    private val handle = View(ctx)
    private val scroll = ScrollView(ctx)
    /** Add the sheet's content here. */
    val body = Ui.vbox(ctx)
    /** Pinned under the scrolling body (primary actions). */
    val footer = Ui.vbox(ctx)
    /**
     * 1.0 fix41 (dev-emu-vc39b R5: Properties' permission boxes read as "under" the pinned Apply at 2.0×). The body scrolls
     * ABOVE the footer (it never runs under it), but a row cut at that edge looked hidden behind the button. While more body
     * is below, a hairline (cl_line) marks the footer's top edge and the body fades out into it, so it reads as "scroll for
     * more"; at the end of the body (or with no footer) neither shows.
     */
    private val footLine = View(ctx).apply { setBackgroundColor(Ui.color(ctx, R.color.cl_line)); visibility = View.INVISIBLE; Ui.quiet(this) }
    private var anim: ValueAnimator? = null
    private var maxH = 0
    private var bottomInset = 0
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    init {
        panel.background = Ui.roundCorners(ctx, Ui.color(ctx, R.color.cl_surface), 28f, 28f, 0f, 0f)
        panel.elevation = Ui.dpF(ctx, 12f)
        panel.isClickable = true
        panel.isFocusable = false // takes taps only; keyboard focus goes to the controls (fix4-rf)
        // ux-fix N4: opaque faint (the only drag affordance): 5.31:1 light / 4.99:1 dark on surface (was 2.42 / 2.63).
        handle.background = Ui.round(ctx, Ui.color(ctx, R.color.cl_faint), 2f)
        Ui.quiet(handle)
        val handleBox = FrameLayout(ctx).apply {
            addView(handle, Ui.flp(dp(ctx, 38), dp(ctx, 4), Gravity.CENTER))
            contentDescription = ctx.getString(R.string.cl_sheet_drag_handle)
        }
        panel.addView(handleBox, lp(MATCH, dp(ctx, 22)))
        scroll.isFillViewport = false
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.addView(body, Ui.flp(MATCH, WRAP))
        scroll.isVerticalFadingEdgeEnabled = true // 1.0 fix41: the fade is drawn only at an edge with more content beyond it
        scroll.setFadingEdgeLength(dp(ctx, 20))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> syncFootLine() }
        scroll.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            syncFootLine()
            if (b - t != ob - ot) keepFocusedWhole() // the body got shorter / taller (keyboard): keep the focused row whole
        }
        panel.addView(scroll, lp(MATCH, WRAP))
        panel.addView(footLine, lp(MATCH, maxOf(1, dp(ctx, 1) / 2)))
        panel.addView(footer, lp(MATCH, WRAP))
        addView(panel, Ui.flp(MATCH, WRAP, Gravity.BOTTOM).apply {
            val w = Ui.widthDp(ctx); if (w > 600) { width = dp(ctx, 560); gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL }
        })
        installDrag(handleBox)
        panel.accessibilityPaneTitle = ctx.getString(R.string.cl_sheet_pane)
    }

    fun title(s: CharSequence) { panel.accessibilityPaneTitle = s }

    /** 1.0 fix41: the footer hairline while more body is below (INVISIBLE, not GONE, so toggling it never re-lays out). */
    private fun syncFootLine() {
        val on = footer.visibility == View.VISIBLE && footer.childCount > 0 && scroll.canScrollVertically(1)
        val v = if (on) View.VISIBLE else View.INVISIBLE
        if (footLine.visibility != v) footLine.visibility = v
    }

    /**
     * 1.0 fix41 (dev-phone-vc39b SHOULD-10: the port-forward sheet's 「這支手機上的通訊埠…」 helper sat under the pinned
     * 「新增轉送」 once the keyboard was up — ScrollView brings only the focused EditText into view). When a field inside a
     * [FieldRow] has focus, the whole row (label, field, helper, error) is scrolled into the visible body, if it fits.
     */
    private fun keepFocusedWhole() {
        val f = scroll.findFocus() ?: return
        var row: View = f
        var p: android.view.ViewParent? = f.parent
        while (p != null) {
            val pv = p as? View ?: break
            if (pv === body) break
            if (pv is FieldRow) { row = pv; break }
            p = pv.parent // via View (a smart-cast View & ViewParent made `.parent` ambiguous: tc #1)
        }
        if (row === f) return
        val r = Rect(); row.getDrawingRect(r)
        scroll.offsetDescendantRectToMyCoords(row, r)
        val dy = FitRules.keepWholeDy(r.top, r.bottom, scroll.scrollY + scroll.paddingTop, scroll.scrollY + scroll.height - scroll.paddingBottom)
        if (dy != 0) scroll.scrollBy(0, dy)
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        scroll.post { keepFocusedWhole() } // 1.0 fix41: after ScrollView's own scroll-to-the-field
    }

    /**
     * The first control in the body (a menu's first row, a form's first field, the fingerprint of a host-key prompt).
     * With only footer buttons, the LAST one: footers put the primary action first and Cancel last, and a prompt that
     * pops up while someone is typing must not be confirmed by their next Enter.
     */
    override fun focusTarget(): View? {
        OverlayFocus.first(body)?.let { return it }
        val foot = ArrayList<View>()
        OverlayFocus.collect(footer, foot)
        return foot.lastOrNull()
    }

    override fun applyInsets(insets: WindowInsets) {
        val nav = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        bottomInset = Math.max(nav.bottom, ime.bottom)
        panel.setPadding(nav.left, 0, nav.right, bottomInset + dp(ctx, 10))
        val h = (parent as? View)?.height ?: 0
        maxH = if (h > 0) ((h - nav.top) * 0.92f).toInt() - bottomInset else 0
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val top = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars())?.top ?: 0
        val cap = (h - top) - dp(ctx, 24)
        val slp = scroll.layoutParams as LinearLayout.LayoutParams
        // Measure once unconstrained, then cap the scroll area so header + footer always fit.
        // C08 0.4 (fix20-host R1, RC19-P04): reset the panel too, else a 2nd pass starts EXACTLY at the old cap, never
        // reads as "> cap", and the else-branch re-measures an unweighted scroll that squeezes the footer to 0 px.
        slp.height = WRAP; slp.weight = 0f
        panel.layoutParams.height = WRAP
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (panel.measuredHeight > cap) {
            slp.height = 0; slp.weight = 1f
            panel.layoutParams.height = cap
        } else panel.layoutParams.height = WRAP
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun animateIn() {
        panel.post {
            val h = panel.height.toFloat().coerceAtLeast(1f)
            panel.translationY = h
            if (Motion.reduced(this)) { panel.translationY = 0f; scrim.alpha = 1f; announce(); return@post }
            panel.animate().translationY(0f).setDuration(Motion.EMPH).setInterpolator(Motion.decel)
                .withEndAction { announce() }.start()
            scrim.animate().alpha(1f).setDuration(Motion.STD).start()
        }
    }

    private fun announce() {
        panel.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        // Focus the first focusable field if any (keyboard-first sheets like password prompts).
        firstEditText(body)?.let { it.requestFocus(); showIme(it) }
    }

    private fun firstEditText(v: View): android.widget.EditText? {
        if (v is android.widget.EditText && v.isEnabled && v.visibility == View.VISIBLE && v.tag != "nofocus") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstEditText(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun showIme(v: View) {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        v.postDelayed({ imm.showSoftInput(v, 0) }, 120)
    }

    override fun animateOut(end: () -> Unit) {
        panel.animate().cancel(); scrim.animate().cancel()
        if (Motion.reduced(this)) { end(); return }
        panel.animate().translationY(panel.height.toFloat()).setDuration(Motion.STD).setInterpolator(Motion.accel)
            .withEndAction(end).start()
        scrim.animate().alpha(0f).setDuration(Motion.STD).start()
    }

    override fun onBackProgress(p: Float) {
        panel.translationY = panel.height * 0.18f * p
        scrim.alpha = 1f - 0.35f * p
    }

    override fun onBackCancel() {
        panel.animate().translationY(0f).setDuration(Motion.FAST).start()
        scrim.animate().alpha(1f).setDuration(Motion.FAST).start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDrag(handleBox: View) {
        var downX = 0f; var downY = 0f; var dragging = false
        // 1.2.29 C64-B2 (rev-vc76 SHOULD-2): the largest |dx| / |dy| from the down point, for SheetHandle.isTap
        var maxDx = 0f; var maxDy = 0f
        var vt: VelocityTracker? = null
        val l = View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; maxDx = 0f; maxDy = 0f; dragging = false; vt = VelocityTracker.obtain(); vt?.addMovement(e); true }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dy = e.rawY - downY
                    maxDx = Math.max(maxDx, Math.abs(e.rawX - downX)); maxDy = Math.max(maxDy, Math.abs(dy))
                    if (!dragging && dy > slop) dragging = true
                    if (dragging && cancelable) {
                        panel.translationY = Math.max(0f, dy)
                        scrim.alpha = 1f - (panel.translationY / panel.height.coerceAtLeast(1)).coerceIn(0f, 0.8f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    maxDx = Math.max(maxDx, Math.abs(e.rawX - downX)); maxDy = Math.max(maxDy, Math.abs(e.rawY - downY))
                    if (dragging && cancelable && (panel.translationY > panel.height * 0.28f || vy > dp(ctx, 900))) userClose()
                    // 1.2.29 C64-B (SheetHandle): a tap on the handle (no drag) closes the sheet, as a scrim tap does — a
                    // capped tall sheet's handle covers the app bar's ←, where a tap used to do nothing.
                    // 1.2.29 C64-B2 (rev-vc76 SHOULD-2): only a real tap (|dx| and |dy| within the slop, lifted before the
                    // long-press timeout); a swipe up / sideways or a long press springs back as in vc75
                    else if (e.actionMasked == MotionEvent.ACTION_UP && SheetHandle.isTap(maxDx, maxDy, slop.toFloat(),
                            e.eventTime - e.downTime, ViewConfiguration.getLongPressTimeout().toLong()) && SheetHandle.tapCloses(dragging, cancelable,
                            SystemClock.uptimeMillis() - openedAt, ViewConfiguration.getDoubleTapTimeout().toLong())) userClose()
                    else {
                        panel.animate().translationY(0f).setDuration(Motion.STD).setInterpolator(Motion.decel).start()
                        scrim.animate().alpha(1f).setDuration(Motion.STD).start()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
        handleBox.setOnTouchListener(l)
        // 1.2.29 C64-B: TalkBack's double tap on "Drag down to close" (an accessibility click) closes the sheet too;
        // never a keyboard stop (a clickable view is focusable by default since API 26)
        handleBox.setOnClickListener { if (cancelable) userClose() }
        handleBox.isFocusable = false
    }

    // ------------------------------------------------------------------ helpers for sheet content
    /**
     * Standard sheet header: optional tile, title (HEADLINE), sub-line. Returns the header row: a [StackRow] (1.0 fix46,
     * UX43-1) that behaves as a plain row until a caller adds a trailing action with [StackRow.stackable] (Transfers'
     * 「Clear finished」), which then goes under the title when the title's words wouldn't fit beside it.
     * 1.0 fix46b (F43b-1): [subName] = a file / host name inside [sub]; it is never broken inside a token there ([NameFit]:
     * whole when it breaks after `. - _ : @ / \`, else middle-ellipsized; the full sub-line stays the TalkBack text).
     */
    fun header(title: CharSequence, sub: CharSequence? = null, tile: View? = null, subName: String? = null): StackRow {
        val row = StackRow(ctx)
        Ui.pad(row, 20, 2, 20, 14)
        if (tile != null) row.addView(tile, lp(dp(ctx, 52), dp(ctx, 52)).m(ctx, 0, 0, 14, 0))
        val col = Ui.vbox(ctx)
        val t = Ui.text(ctx, title, Type.HEADLINE).apply { isAccessibilityHeading = true }
        col.addView(t, lp(MATCH, WRAP))
        val subV = if (sub != null) Ui.text(ctx, sub, Type.BODY_SM, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }.also { col.addView(it, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0)) } else null
        if (subV != null && sub != null && subName != null) NameFit.keep(subV, sub.toString(), subName)
        row.addView(col, lp(0, WRAP, 1f))
        if (subV != null) row.texts(col, t, subV) else row.texts(col, t)
        body.addView(row, lp(MATCH, WRAP))
        title(title)
        return row
    }
}

/** Centered dialog card (title, message, optional custom view, up to three actions). */
class CDialog(stage: Stage) : Overlay(stage) {
    private val ctx = stage.act
    val card = Ui.vbox(ctx)
    val custom = Ui.vbox(ctx)
    private val actions = ActionRow(ctx)
    private val titleV = Ui.text(ctx, null, Type.HEADLINE)
    private val msgV = Ui.text(ctx, null, Type.BODY, R.color.cl_muted)
    private val primaries = ArrayList<View>()
    /**
     * 1.0 P-1 (kit10): title, message and [custom] scroll inside the card while the actions stay pinned under them, so a
     * long message at 2.0× text (or with the keyboard up) never pushes Cancel / the primary action off-screen. The
     * scroller is weighted: it keeps its natural height when everything fits and gives up exactly the overflow when not.
     */
    private val bodyScroll = ScrollView(ctx)
    private val bodyCol = Ui.vbox(ctx)

    init {
        card.background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 28f)
        card.elevation = Ui.dpF(ctx, 16f)
        card.isClickable = true
        card.isFocusable = false // takes taps only (fix4-rf)
        Ui.pad(card, 24, 22, 16, 12)
        titleV.isAccessibilityHeading = true
        titleV.visibility = View.GONE
        bodyCol.addView(titleV, lp(MATCH, WRAP).m(ctx, 0, 0, 8, 10))
        msgV.setLineSpacing(0f, 1.25f)
        msgV.visibility = View.GONE
        bodyCol.addView(msgV, lp(MATCH, WRAP).m(ctx, 0, 0, 8, 6))
        bodyCol.addView(custom, lp(MATCH, WRAP).m(ctx, 0, 0, 8, 0))
        bodyScroll.isFillViewport = false
        bodyScroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        bodyScroll.isVerticalScrollBarEnabled = true
        bodyScroll.addView(bodyCol, Ui.flp(MATCH, WRAP))
        card.addView(bodyScroll, lp(MATCH, WRAP, 1f))
        card.addView(actions, lp(MATCH, WRAP).m(ctx, 0, 14, 0, 0))
        val w = Math.min(dp(ctx, 400), ctx.resources.displayMetrics.widthPixels - dp(ctx, 48))
        addView(card, Ui.flp(w, WRAP, Gravity.CENTER).m(ctx, 0, 16, 0, 16))
        card.accessibilityPaneTitle = ctx.getString(R.string.cl_dialog_pane)
    }

    fun title(s: CharSequence): CDialog { titleV.text = s; titleV.visibility = View.VISIBLE; card.accessibilityPaneTitle = s; return this }
    fun message(s: CharSequence): CDialog { msgV.text = s; msgV.visibility = View.VISIBLE; return this }

    /**
     * Add an action (rightmost = last added = primary). [destructive] = err colour. Returns the button.
     * 1.0 P-1 (kit10): when the labels don't fit side by side (2.0× text, a long zh-TW / EN label), the row stacks them
     * right-aligned, one per line, in the same order (see [ActionRow]), so no label is cut and no button falls off.
     */
    fun action(label: CharSequence, primary: Boolean = false, destructive: Boolean = false, dismissOnTap: Boolean = true,
               onTap: (() -> Unit)? = null): TextView {
        val b = Ui.text(ctx, label, Type.BUTTON_SM,
            if (destructive) R.color.cl_err else if (primary) R.color.cl_accent_text else R.color.cl_text)
        b.textSize = 15f
        b.gravity = Gravity.CENTER
        b.minHeight = dp(ctx, 48); b.minWidth = dp(ctx, 64)
        Ui.pad(b, 14, 0, 14, 0)
        b.maxLines = if (Ui.largeText(ctx)) 3 else 2; b.ellipsize = TextUtils.TruncateAt.END
        Ui.clickable(b, 24f) { if (dismissOnTap) dismiss(); onTap?.invoke() }
        actions.addView(b, lp(WRAP, WRAP).m(ctx, 4, 0, 0, 0))
        if (primary) primaries.add(b)
        return b
    }

    /**
     * The custom view's first control (e.g. the "I checked" box), else the last non-primary action (Cancel / Not now),
     * so a dialog that opens under a typing hand is never confirmed by a stray Enter; else the first action.
     */
    override fun focusTarget(): View? {
        OverlayFocus.first(custom)?.let { return it }
        val acts = ArrayList<View>()
        OverlayFocus.collect(actions, acts)
        return acts.lastOrNull { it !in primaries } ?: acts.firstOrNull()
    }

    override fun applyInsets(insets: WindowInsets) {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        setPadding(i.left, i.top, i.right, i.bottom)
    }

    /**
     * fix12-ui RC10-E03: show already opaque (no fade / scale in). For dialogs that follow a keyboard hide, where the
     * enter animation is unreliable and an alpha-0 dialog reads as "nothing happened" (the host editor's discard).
     */
    var instant = false

    /** fix12-ui: drawn opaque and laid out (the host editor checks this before trusting an open dialog). */
    internal fun looksVisible(): Boolean =
        isShowing && isAttachedToWindow && visibility == View.VISIBLE && alpha >= 0.99f && card.alpha >= 0.99f &&
            scrim.alpha >= 0.99f && card.width > 0 && card.height > 0

    override fun animateIn() {
        if (instant) {
            card.animate().cancel(); scrim.animate().cancel()
            card.alpha = 1f; card.scaleX = 1f; card.scaleY = 1f; scrim.alpha = 1f
            card.post { card.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) }
            return
        }
        card.alpha = 0f; card.scaleX = 0.94f; card.scaleY = 0.94f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.STD).setInterpolator(Motion.decel)
            .withEndAction { card.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) }.start()
        scrim.animate().alpha(1f).setDuration(Motion.STD).start()
        // fix10b RC9-E14: never an invisible dialog. If the enter animation didn't run (the window was mid IME / inset
        // change), the dialog would sit at alpha 0 over the screen, eat the next tap as a scrim tap and look like "Close
        // does nothing". Settle on the end state shortly after the animation should have finished.
        postDelayed({
            if (isShowing && (card.alpha < 1f || scrim.alpha < 1f)) {
                card.animate().cancel(); scrim.animate().cancel()
                card.alpha = 1f; card.scaleX = 1f; card.scaleY = 1f; scrim.alpha = 1f
            }
        }, Motion.STD + 250L)
    }

    /** fix10b RC9-E14: shows an already-open dialog again in full (a second Close while it's up). */
    fun reassert() {
        if (!isShowing) return
        card.animate().cancel(); scrim.animate().cancel()
        card.alpha = 1f; card.scaleX = 1f; card.scaleY = 1f; scrim.alpha = 1f
        bringToFront()
    }

    override fun animateOut(end: () -> Unit) {
        card.animate().cancel()
        card.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(Motion.FAST).withEndAction(end).start()
        scrim.animate().alpha(0f).setDuration(Motion.FAST).start()
    }

    override fun onBackProgress(p: Float) { val s = 1f - 0.06f * p; card.scaleX = s; card.scaleY = s }
    override fun onBackCancel() { card.animate().scaleX(1f).scaleY(1f).setDuration(Motion.FAST).start() }

    companion object {
        /** Confirm with Cancel + a positive action. */
        fun confirm(stage: Stage, title: CharSequence, message: CharSequence?, positive: CharSequence,
                    destructive: Boolean = false, onYes: () -> Unit): CDialog {
            val d = CDialog(stage).title(title)
            if (message != null) d.message(message)
            d.action(stage.act.getString(R.string.cl_cancel))
            d.action(positive, primary = true, destructive = destructive) { onYes() }
            d.show(); return d
        }
    }
}

/**
 * 1.0 P-1 (kit10): a dialog's action row. Side by side and end-aligned, measured exactly like the horizontal LinearLayout
 * it replaces (each button gets the width the ones before it left), as long as every label fits; when one would be cut
 * (ellipsized, squeezed under its minimum width) or the row overflows — 2.0× text, a long label at 360 dp — it stacks the
 * buttons end-aligned, one per line, in the same order (first added on top), so traversal order = visual order.
 */
internal class ActionRow(ctx: Context) : ViewGroup(ctx) {
    /** True after a measure that stacked the buttons (read by tests / QA). */
    var stacked = false
        private set
    private var rowUsed = 0

    private fun kids(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != View.GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val padH = paddingLeft + paddingRight
        val padV = paddingTop + paddingBottom
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = if (wMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE / 4 else MeasureSpec.getSize(widthMeasureSpec) - padH
        val kids = kids()
        // Pass 1: the side-by-side row.
        var used = 0; var rowH = 0; var cut = false
        for (c in kids) {
            val lp = c.layoutParams as MarginLayoutParams
            val mh = lp.leftMargin + lp.rightMargin
            val ws = if (wMode == MeasureSpec.UNSPECIFIED) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                else MeasureSpec.makeMeasureSpec(Math.max(0, avail - used - mh), MeasureSpec.AT_MOST)
            c.measure(ws, getChildMeasureSpec(heightMeasureSpec, padV + lp.topMargin + lp.bottomMargin, lp.height))
            used += c.measuredWidth + mh
            rowH = Math.max(rowH, c.measuredHeight + lp.topMargin + lp.bottomMargin)
            if (clipped(c)) cut = true
        }
        stacked = shouldStack(avail, used, cut, kids.size)
        if (!stacked) {
            rowUsed = used
            setMeasuredDimension(resolveSize(used + padH, widthMeasureSpec), resolveSize(rowH + padV, heightMeasureSpec))
            return
        }
        // Pass 2: one per line, each with the full width.
        var h = 0; var w = 0
        for (c in kids) {
            val lp = c.layoutParams as MarginLayoutParams
            val mh = lp.leftMargin + lp.rightMargin
            c.measure(MeasureSpec.makeMeasureSpec(Math.max(0, avail - mh), MeasureSpec.AT_MOST),
                getChildMeasureSpec(heightMeasureSpec, padV + lp.topMargin + lp.bottomMargin, lp.height))
            h += c.measuredHeight + lp.topMargin + lp.bottomMargin
            w = Math.max(w, c.measuredWidth + mh)
        }
        setMeasuredDimension(resolveSize(w + padH, widthMeasureSpec), resolveSize(h + padV, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val innerW = r - l - paddingLeft - paddingRight
        val kids = kids()
        if (!stacked) {
            val innerH = b - t - paddingTop - paddingBottom
            var x = if (rtl) paddingLeft else paddingLeft + Math.max(0, innerW - rowUsed)
            for (c in if (rtl) kids.asReversed() else kids) {
                val lp = c.layoutParams as MarginLayoutParams
                x += lp.leftMargin
                val y = paddingTop + lp.topMargin + Math.max(0, innerH - c.measuredHeight - lp.topMargin - lp.bottomMargin) / 2
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                x += c.measuredWidth + lp.rightMargin
            }
            return
        }
        var y = paddingTop
        for (c in kids) {
            val lp = c.layoutParams as MarginLayoutParams
            y += lp.topMargin
            val x = if (rtl) paddingLeft + lp.leftMargin else paddingLeft + innerW - lp.rightMargin - c.measuredWidth
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            y += c.measuredHeight + lp.bottomMargin
        }
    }

    override fun shouldDelayChildPressedState(): Boolean = false
    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams
    override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(WRAP, WRAP)
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = MarginLayoutParams(p)
    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)

    companion object {
        /**
         * A label cut by the side-by-side measure: ellipsized, squeezed below the control's minimum width, or — fix42b
         * (A-M1, 「Disc / ard」 at Largest EN 360 dp) — wrapped onto a 2nd line, which can break inside a word
         * ([FitRules.actionWholeSideBySide]). Cut → the row stacks and every label gets the full width.
         */
        fun clipped(c: View): Boolean {
            val tl = (c as? TextView)?.layout
            val n = tl?.lineCount ?: 1
            val ell = tl != null && n > 0 && tl.getEllipsisCount(n - 1) > 0
            return !FitRules.actionWholeSideBySide(n, ell, c.measuredWidth, c.minimumWidth)
        }

        /** Pure rule (KitRules, JVM-tested): stack when 2+ buttons overflow [avail] side by side or one of them was cut. */
        fun shouldStack(avail: Int, used: Int, anyCut: Boolean, count: Int): Boolean =
            com.lulabs.consolu.ui.common.KitRules.stackActions(avail, used, anyCut, count)
    }
}

/**
 * Snackbar: inverse surface, one optional action (Undo), auto-hides; slides up above [Stage.snackLiftPx]. fix6: an
 * optional second action ([action2], snack text colour, left of the main one) stacks the message above the actions.
 */
class Snack(private val stage: Stage, message: CharSequence, action: CharSequence?, private val onAction: (() -> Unit)?,
            private val onGone: ((Boolean) -> Unit)?, action2: CharSequence? = null,
            private val onAction2: (() -> Unit)? = null,
            private val actionArmed: (() -> Boolean)? = null) : FrameLayout(stage.act) {
    private val ctx = stage.act
    // 1.0 P-1 (kit10): at a large text size a one-action snack stacks too (message above, action under it, end-aligned),
    // so the action's wider label doesn't squeeze the message into a narrow column.
    private val stacked = action != null && (action2 != null || Ui.largeText(stage.act))
    private val bar = if (stacked) Ui.vbox(ctx) else Ui.hbox(ctx)
    private var acted = false
    private var gone = false
    private val hideRun = Runnable { hide(false) }

    init {
        bar.background = Ui.round(ctx, Ui.color(ctx, R.color.cl_snack_bg), 14f)
        bar.elevation = Ui.dpF(ctx, 6f)
        Ui.pad(bar, 16, 4, 6, 4)
        bar.minimumHeight = dp(ctx, 52)
        val t = Ui.text(ctx, message, Type.BODY_SM, R.color.cl_snack_text).apply {
            // 1.0 P-1 (kit10): twice the lines at a large text size, so a message that fit at 1.0× still reads in full at 2.0×.
            maxLines = (if (stacked) 5 else 3) * (if (Ui.largeText(ctx)) 2 else 1); ellipsize = TextUtils.TruncateAt.END
        }
        if (stacked) {
            t.setLineSpacing(0f, 1.15f)
            bar.addView(t, lp(MATCH, WRAP).m(ctx, 0, 12, 10, 2))
            val row = Ui.hbox(ctx).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            if (action2 != null) row.addView(actionView(action2, R.color.cl_snack_text) { onAction2?.invoke() }, lp(WRAP, WRAP))
            row.addView(actionView(action!!, R.color.cl_snack_action, actionArmed) { onAction?.invoke() }, lp(WRAP, WRAP).m(ctx, 4, 0, 0, 0))
            bar.addView(row, lp(MATCH, WRAP))
        } else {
            bar.addView(t, lp(0, WRAP, 1f).m(ctx, 0, 10, 8, 10))
            if (action != null) bar.addView(actionView(action, R.color.cl_snack_action, actionArmed) { onAction?.invoke() }, lp(WRAP, WRAP))
        }
        addView(bar, Ui.flp(MATCH, WRAP).m(ctx, 12, 0, 12, 12))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        clipChildren = false; clipToPadding = false
    }

    private fun actionView(label: CharSequence, colorId: Int, armed: (() -> Boolean)? = null, run: () -> Unit): View =
        Ui.text(ctx, label, Type.BUTTON_SM, colorId).apply {
            textSize = 14.5f; gravity = Gravity.CENTER; minHeight = dp(ctx, 48); minWidth = dp(ctx, 64)
            Ui.pad(this, 12, 0, 12, 0)
            // 1.2.31 C66-B (fix94): a tap the caller isn't ready for yet (armed false) is ignored; the snack stays up
            Ui.clickable(this, 12f) { if (armed?.invoke() != false) { acted = true; run(); hide(true) } }
        }

    fun applyInsets(insets: WindowInsets) {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        // 1.2.31 C66-B2 (fix94, rev-vc78 NIT-2): the lift is clamped so the action (Undo) stays on screen
        val lift = com.lulabs.consolu.ui.common.KitRules.snackLift(stage.snackLiftPx, stage.height, i.top, Math.max(i.bottom, 0),
            dp(ctx, com.lulabs.consolu.ui.common.KitRules.SNACK_ACTION_ROOM_DP))
        setPadding(i.left, 0, i.right, Math.max(i.bottom, 0) + lift)
    }

    fun show(ms: Long) {
        bar.alpha = 0f; bar.translationY = dp(ctx, 24).toFloat()
        bar.animate().alpha(1f).translationY(0f).setDuration(Motion.STD).setInterpolator(Motion.decel).start()
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        val t = am.getRecommendedTimeoutMillis(ms.toInt(), android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS)
        postDelayed(hideRun, t.toLong())
    }

    fun hide(fromAction: Boolean) {
        if (gone) return
        gone = true
        removeCallbacks(hideRun)
        bar.animate().cancel()
        bar.animate().alpha(0f).translationY(dp(ctx, 16).toFloat()).setDuration(Motion.FAST).withEndAction {
            stage.snackGone(this)
            onGone?.invoke(acted || fromAction)
        }.start()
    }
}

/**
 * Full-window overlay screen (hard stops like the changed-host-key warning, the in-app Cloudflare sign-in): opaque
 * [bgColorId] panel over everything, padded by system bars + IME; slides in, back / predictive back dismisses when
 * [cancelable].
 */
class FullScreen(stage: Stage, bgColorId: Int = R.color.cl_bg) : Overlay(stage) {
    private val ctx = stage.act
    val panel = Ui.vbox(ctx)

    init {
        panel.setBackgroundColor(Ui.color(ctx, bgColorId))
        panel.isClickable = true
        panel.isFocusable = false // takes taps only (fix4-rf)
        addView(panel, Ui.flp(MATCH, MATCH))
        panel.accessibilityPaneTitle = ctx.getString(R.string.cl_dialog_pane)
    }

    fun title(s: CharSequence) { panel.accessibilityPaneTitle = s }

    override fun applyInsets(insets: WindowInsets) {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        panel.setPadding(i.left, i.top, i.right, i.bottom)
    }

    override fun animateIn() {
        scrim.alpha = 1f
        if (Motion.reduced(this)) { panel.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED); return }
        panel.alpha = 0f; panel.translationY = Ui.dpF(ctx, 24f)
        panel.animate().alpha(1f).translationY(0f).setDuration(Motion.STD).setInterpolator(Motion.decel)
            .withEndAction { panel.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) }.start()
    }

    override fun animateOut(end: () -> Unit) {
        panel.animate().cancel()
        if (Motion.reduced(this)) { end(); return }
        panel.animate().alpha(0f).translationY(Ui.dpF(ctx, 24f)).setDuration(Motion.FAST).setInterpolator(Motion.accel)
            .withEndAction(end).start()
    }

    override fun onBackProgress(p: Float) { panel.translationX = Ui.dpF(ctx, 24f) * p; panel.alpha = 1f - 0.25f * p }
    override fun onBackCancel() { panel.animate().translationX(0f).alpha(1f).setDuration(Motion.FAST).start() }
}

/**
 * View-tree helpers for keyboard focus in overlays (fix4-rf). A control = a visible, enabled, focusable view; scroll
 * containers are passed through (they are focusable themselves, to scroll an all-text page by keys) and a focusable
 * row counts once (its texts and icons are its content).
 */
internal object OverlayFocus {
    fun within(v: View, ancestor: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === ancestor) return true; p = p.parent as? View }
        return false
    }

    fun collect(v: View, out: MutableList<View>) {
        if (v.visibility != View.VISIBLE) return
        val scroller = v is ScrollView || v is HorizontalScrollView
        if (!scroller && v.isFocusable && v.isEnabled) { out.add(v); return }
        if (v is ViewGroup && v.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
        }
    }

    fun first(v: View): View? {
        val out = ArrayList<View>()
        collect(v, out)
        return out.firstOrNull()
    }
}
