package com.lulabs.consolu.ui.edit

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EnterGate
import com.lulabs.consolu.ui.kit.NoAutofillEditText
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Consolu 0.3 "Edit" (lane editor-host): native find / replace bar under the app bar. Drives the page through the bridge
 * (`cmd` searchOpen / findNext / findPrev / replaceNext / replaceAll / searchClose with {query, replace, caseSensitive,
 * regexp, wholeWord}); the page answers `search {matches, current}` → [setCount].
 *   row 1: [🔍 query……] [3 of 12] [↑] [↓] [✕]
 *   row 2: [Aa] [.*] [ab⎵]               [⇄ Replace]   (⇄ only while editing, UX N6)
 *   row 3 (Replace on): [replace with……] [Replace] [Replace all]
 * Fits 360 dp: row 1 = 48 + 4 × 44 + count; the field takes the rest (≥ 96 dp).
 * tabs05 D-2: while row 2 has no room (keyboard up, short screen: EditorSpace), row 1's field starts with "Aa ▾", which
 * opens row 2 anyway — the flags stay reachable with the keyboard up. The bar's query + flags follow the shown tab ([restore]).
 * ed10 (1.0, C17 test phone vc37 note): "Aa ▾" is the exception, not the 393 dp layout — whenever EditorSpace keeps the toggle
 * row (it did on the test phone at 393 dp with Sogou up at 1.0× text), Aa · .* · ab are the three inline toggles of row 2 and
 * "Aa ▾" is absent. It appears only when the plan drops row 2: keyboard up and the window too short for row 2 plus the
 * minimum editor card (EditorSpace.minCardDp) — large Text size, a short phone or split screen; width (393 vs 360 dp)
 * doesn't decide it. Device checks are worded that way.
 */
@SuppressLint("ViewConstructor")
internal class EditorFind(ctx: Context, private val l: Listener) : LinearLayout(ctx) {
    interface Listener {
        fun onFind(op: String, q: Query)
        fun onClose()
    }

    class Query(val query: String, val replace: String?, val caseSensitive: Boolean, val regexp: Boolean, val wholeWord: Boolean)

    val query: EditText = field(ctx, R.string.ed_find_hint, R.drawable.ic_cl_search)
    val replace: EditText = field(ctx, R.string.ed_replace_hint, R.drawable.ic_ed_replace)
    /** ed10 (1.0, P-1): Large / Largest Text size — the count sits on its own line under row 1 (hidden while empty). */
    private val countOwnLine = Ui.largeText(ctx)
    private val count: TextView = Ui.text(ctx, "", Type.Style(12.5f, 600), R.color.cl_muted).apply {
        // fix20-host (§8b): the longer states (「規則運算式太複雜」, "Search took too long") wrap to 2 lines within 88 dp so
        // the query field keeps ≥ 96 dp at 360 dp (16 padding + 3 × 48 buttons + 10 margins + 88 = 258 → 102 dp field)
        maxLines = 2; maxWidth = dp(ctx, 88); ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var caseOn = false
    private var regexOn = false
    private var wordOn = false
    private var replaceOn = false
    /** UX N6 / RC14-E06: false while the document is read-only (set by the screen through [setEditable]). */
    private var editable = false
    private val caseT: Toggle
    private val regexT: Toggle
    private val wordT: Toggle
    private val replaceT: Toggle
    private val row1 = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val row2 = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val row3 = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    // fix18 (RC17-E03): one Enter press = one step / one replace, whichever path it takes (EnterGate, JVM-tested).
    // A held Enter keeps stepping in the find field; in the replace field (a data change) it acts once.
    private val queryGate = EnterGate(repeats = true)
    private val replaceGate = EnterGate(repeats = false)
    /** fix18 (RC17-E02): focus moved into / out of the find or replace field (the screen re-plans its space). */
    var onFieldFocus: (() -> Unit)? = null
    /** fix18 (RC17-E02): false while the screen is short of room with the keyboard up (the toggle row gives way). */
    private var togglesShown = true
    /** tabs05 D-2: the user opened the toggle row anyway with [optsT] (until find closes or the room comes back). */
    private var togglesForced = false
    /** tabs05 D-2: "Aa ▾" at the start of the find field while the toggle row has no room — Aa · .* · ab stay reachable
     *  with the keyboard up. It replaces the field's decorative 🔍 and the box's start padding (net +12 dp), so the field
     *  keeps ~90 dp at 360 dp (102 dp before). */
    private val optsT: Toggle
    private lateinit var queryIcon: View
    private val main = Handler(Looper.getMainLooper())
    private val live = Runnable { l.onFind("searchOpen", current()) }
    var matches = 0
        private set
    /** fix20-host (bridge rev 3 §8b): the last count was cut at the page's budget / the regex was refused. */
    var timedOut = false
        private set
    var complex = false
        private set
    private lateinit var replaceOneBtn: View
    private lateinit var replaceAllBtn: View
    val replaceAllOk: Boolean get() = EditorBack.replaceAllEnabled(timedOut, complex)
    val replaceOneOk: Boolean get() = EditorBack.replaceOneEnabled(complex)

    init {
        orientation = VERTICAL
        Ui.pad(this, 10, 2, 6, 6)
        setBackgroundColor(Ui.color(ctx, R.color.cl_bg))

        optsT = toggle("Aa▾", ctx.getString(R.string.p5e_find_options)) {
            togglesForced = FindFlags.forcedAfterTap(togglesShown, togglesForced); it.sync(togglesForced); syncToggleRow()
        }
        optsT.visibility = View.GONE
        row1.addView(box(query), lp(0, WRAP, 1f)) // fix40 UX39-5: WRAP + box()'s 44 dp minimum (was a fixed 44 dp)
        // ed10 (1.0, P-1): at Large / Largest Text size the count gets its own end-aligned line under the field (its 88 dp
        // cap would cut "12 of 345" to 「12 / 3…」 at 2.0×, and widening it would starve the field)
        if (!countOwnLine) row1.addView(count, lp(WRAP, WRAP).m(ctx, 8, 0, 2, 0))
        row1.addView(Controls.iconButton(ctx, R.drawable.ic_cl_chevu, ctx.getString(R.string.ed_find_prev)) { l.onFind("findPrev", current()) })
        row1.addView(Controls.iconButton(ctx, R.drawable.ic_cl_chevd, ctx.getString(R.string.ed_find_next)) { l.onFind("findNext", current()) })
        row1.addView(Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.ed_find_close), R.color.cl_muted) { l.onClose() })
        addView(row1, lp(MATCH, WRAP))
        if (countOwnLine) {
            count.maxWidth = Int.MAX_VALUE
            count.minHeight = 0
            count.visibility = View.GONE
            addView(count, lp(MATCH, WRAP).m(ctx, 12, 0, 8, 2))
        }

        caseT = toggle("Aa", ctx.getString(R.string.ed_find_case)) { caseOn = !caseOn; it.sync(caseOn); kick() }
        regexT = toggle(".*", ctx.getString(R.string.ed_find_regex)) { regexOn = !regexOn; it.sync(regexOn); kick() }
        // UX N7: the conventional whole-word mark ("ab" over a bracket, as in desktop editors) instead of a bare "W"
        wordT = toggle("ab", ctx.getString(R.string.ed_find_word), bracket = true) { wordOn = !wordOn; it.sync(wordOn); kick() }
        row2.addView(caseT); row2.addView(regexT); row2.addView(wordT)
        row2.addView(Ui.space(ctx), lp(0, 1, 1f))
        replaceT = toggle("⇄ " + ctx.getString(R.string.ed_find_replace), ctx.getString(R.string.ed_find_replace), wide = true) {
            replaceOn = !replaceOn; it.sync(replaceOn)
            row3.visibility = if (replaceOn) View.VISIBLE else View.GONE
            if (replaceOn) replace.requestFocus()
        }
        row2.addView(replaceT)
        addView(row2, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))

        replaceOneBtn = Controls.textButton(ctx, ctx.getString(R.string.ed_replace_one)) { if (replaceOneOk) l.onFind("replaceNext", current()) }
        replaceAllBtn = Controls.textButton(ctx, ctx.getString(R.string.ed_replace_all)) { if (replaceAllOk) l.onFind("replaceAll", current()) }
        if (Ui.largeText(ctx)) {
            // ed10 (1.0, P-1): with large Text size "Replace" + "Replace all" left the field a few dp at 360 dp (EN, 2.0×):
            // the field gets its own line and the two buttons sit under it, end-aligned
            row3.orientation = VERTICAL
            row3.addView(box(replace), lp(MATCH, WRAP)) // fix40 UX39-5
            val btns = Ui.hbox(ctx).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            btns.addView(replaceOneBtn)
            btns.addView(replaceAllBtn)
            row3.addView(btns, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        } else {
            row3.addView(box(replace), lp(0, WRAP, 1f)) // fix40 UX39-5
            row3.addView(replaceOneBtn)
            row3.addView(replaceAllBtn)
        }
        row3.visibility = View.GONE
        addView(row3, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))

        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { kick() }
        })
        query.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            when (queryGate.verdict(SystemClock.uptimeMillis(), id == EditorInfo.IME_ACTION_SEARCH, enter,
                ev?.action == KeyEvent.ACTION_DOWN, ev?.repeatCount ?: 0)) {
                EnterGate.Verdict.ACT -> { l.onFind(if (ev?.isShiftPressed == true) "findPrev" else "findNext", current()); true }
                EnterGate.Verdict.SWALLOW -> true
                EnterGate.Verdict.PASS -> false
            }
        }
        // RC14-E06: the replace field's keyboard action / Enter = Replace (one match), through the same onFind as the
        // buttons (the screen refuses it while read-only). Before, it had no listener: TextView's default moved focus
        // down into the page instead. Consumed even when hidden/read-only, so it can never fall through.
        // fix18 (RC17-E03): a second copy of the same press (keyboard action + key event) is swallowed, still consumed.
        replace.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            val action = id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE || id == EditorInfo.IME_ACTION_GO
            when (replaceGate.verdict(SystemClock.uptimeMillis(), action, enter, ev?.action == KeyEvent.ACTION_DOWN, ev?.repeatCount ?: 0)) {
                EnterGate.Verdict.ACT -> { if (editable && replaceOn) l.onFind("replaceNext", current()); true }
                EnterGate.Verdict.SWALLOW -> true
                EnterGate.Verdict.PASS -> false
            }
        }
        val focusWatch = View.OnFocusChangeListener { _, _ -> onFieldFocus?.invoke() }
        query.onFocusChangeListener = focusWatch
        replace.onFocusChangeListener = focusWatch
        setCount(0, 0, empty = true)
    }

    private fun kick() { main.removeCallbacks(live); main.postDelayed(live, 140) }

    fun current() = Query(query.text?.toString() ?: "", if (replaceOn) replace.text?.toString() ?: "" else null, caseOn, regexOn, wordOn)

    fun setCount(m: Int, cur: Int, empty: Boolean = query.text.isNullOrEmpty(), timedOut: Boolean = false, complex: Boolean = false) {
        matches = m
        this.timedOut = !empty && (timedOut || complex); this.complex = !empty && complex
        val kind = EditorBack.findCount(empty, m, this.timedOut, this.complex)
        count.text = when (kind) {
            EditorBack.FindCount.EMPTY -> ""
            EditorBack.FindCount.COMPLEX -> context.getString(R.string.ed_find_complex)
            EditorBack.FindCount.PARTIAL -> context.getString(R.string.ed_find_partial, m)
            EditorBack.FindCount.SLOW -> context.getString(R.string.ed_find_slow)
            EditorBack.FindCount.NONE -> context.getString(R.string.ed_find_none)
            EditorBack.FindCount.COUNT -> context.getString(R.string.ed_find_count, if (cur in 1..m) cur else 0, m)
        }
        if (countOwnLine) count.visibility = if (kind == EditorBack.FindCount.EMPTY) View.GONE else View.VISIBLE
        val err = kind == EditorBack.FindCount.NONE || kind == EditorBack.FindCount.COMPLEX
        count.setTextColor(Ui.color(context, if (err) R.color.cl_err else R.color.cl_muted))
        // fix20-host (§8b): Replace all off while the count is cut / the pattern refused; Replace off for a refused one
        if (::replaceAllBtn.isInitialized) {
            dim(replaceAllBtn, replaceAllOk)
            dim(replaceOneBtn, replaceOneOk)
        }
    }

    private fun dim(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.38f
        v.stateDescription = if (on) null else context.getString(R.string.fl_unavailable)
    }

    fun focusQuery() {
        query.requestFocus()
        query.setSelection(query.text?.length ?: 0)
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(query, 0)
    }

    fun stop() { main.removeCallbacks(live); if (togglesForced) { togglesForced = false; optsT.sync(false); syncToggleRow() } }

    /**
     * tabs05: the find bar follows the shown tab — [q] = that tab's last query and flags (null = empty, flags off).
     * Doesn't search by itself (the page keeps each tab's own search state; the screen re-sends when find is open).
     */
    fun restore(q: Query?) {
        main.removeCallbacks(live)
        caseOn = q?.caseSensitive == true; caseT.sync(caseOn)
        regexOn = q?.regexp == true; regexT.sync(regexOn)
        wordOn = q?.wholeWord == true; wordT.sync(wordOn)
        val rep = q?.replace
        replaceOn = rep != null && editable; replaceT.sync(replaceOn)
        row3.visibility = if (replaceOn) View.VISIBLE else View.GONE
        replace.setText(rep ?: "")
        query.setText(q?.query ?: "")
        main.removeCallbacks(live) // setText kicked the live search: the screen decides
        setCount(0, 0, empty = query.text.isNullOrEmpty())
    }

    /** fix18 (RC17-E02): the caret is in the find or replace field. */
    fun fieldFocused(): Boolean = query.hasFocus() || replace.hasFocus()

    /** fix18 (RC17-E02): hide / show the toggle row (Aa · .* · ab · ⇄ Replace) while the screen is short of room. */
    fun setTogglesShown(on: Boolean) {
        if (togglesShown == on) return
        togglesShown = on
        val f = FindFlags.forcedAfterRoom(on, togglesForced)
        if (f != togglesForced) { togglesForced = f; optsT.sync(f) } // room again: the plain row, no forced state
        syncToggleRow()
    }

    /** tabs05 D-2 ([FindFlags]): the toggle row shows when there is room or the user asked for it; "Aa ▾" shows while there is no room. */
    private fun syncToggleRow() {
        val s = FindFlags.shown(togglesShown, togglesForced)
        row2.visibility = if (s.row) View.VISIBLE else View.GONE
        optsT.visibility = if (s.opener) View.VISIBLE else View.GONE
        if (::queryIcon.isInitialized) queryIcon.visibility = if (s.searchIcon) View.VISIBLE else View.GONE
        (optsT.parent as? View)?.let { b -> Ui.pad(b, if (s.opener) 0 else 12, 0, 8, 0) }
    }

    /** tabs05 D-2 (JVM/device checks): the flags are reachable now (their row shows, or "Aa ▾" does). */
    fun flagsReachable(): Boolean = row2.visibility == View.VISIBLE || optsT.visibility == View.VISIBLE

    /**
     * fix18 (RC17-E02): heights in px at [widthPx] for the screen's space plan: [0] = this bar without its toggle row
     * (padding + the find row + the replace row when on), [1] = the toggle row with its margin. Measured whether shown
     * or not (a GONE row still measures).
     */
    fun measureParts(widthPx: Int): IntArray {
        val inner = (widthPx - paddingLeft - paddingRight).coerceAtLeast(0)
        fun h(v: View): Int {
            val p = v.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            val w = (inner - (p?.leftMargin ?: 0) - (p?.rightMargin ?: 0)).coerceAtLeast(0)
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return v.measuredHeight + (p?.topMargin ?: 0) + (p?.bottomMargin ?: 0)
        }
        return intArrayOf(paddingTop + paddingBottom + h(row1) + (if (countOwnLine && count.visibility == View.VISIBLE) h(count) else 0) +
            (if (replaceOn) h(row3) else 0), h(row2))
    }

    /** UX N6: Replace exists only while editing — read-only hides the ⇄ toggle (and closes an open replace row). */
    fun setEditable(on: Boolean) {
        editable = on
        val v = if (on) View.VISIBLE else View.GONE
        if (replaceT.visibility == v) return
        replaceT.visibility = v
        if (!on && replaceOn) { replaceOn = false; replaceT.sync(false); row3.visibility = View.GONE }
    }

    // ------------------------------------------------------------------------------------------------ views
    private fun field(ctx: Context, hint: Int, @Suppress("UNUSED_PARAMETER") icon: Int): EditText = NoAutofillEditText(ctx).apply {
        background = null
        setPadding(0, 0, 0, 0)
        textSize = 15f; typeface = Ui.mono(ctx)
        setTextColor(Ui.color(ctx, R.color.cl_text)); setHintTextColor(Ui.color(ctx, R.color.cl_muted))
        this.hint = ctx.getString(hint)
        contentDescription = ctx.getString(hint)
        isSingleLine = true
        inputType = INPUT_TYPE
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        // ed10 O4 (dev-emu-vc36): code / regex is typed here — an ASCII-first keyboard hint (en-US) while the app runs in
        // zh. A hint only: Gboard opens its English layout, an IME that ignores hints (Sogou) is unchanged; Enter is still
        // IME_ACTION_SEARCH (EnterGate). The sealed editor page's EditorInfo is NOT touched (ime05 seal: never written).
        if (ctx.resources.configuration.locales[0]?.language == "zh") imeHintLocales = android.os.LocaleList(java.util.Locale.US)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            textCursorDrawable = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 1f).apply { setSize(dp(ctx, 2), dp(ctx, 20)) }
        }
    }

    companion object {
        /**
         * RC14-P04 (test phone, HyperOS): plain text, NOT the VISIBLE_PASSWORD variation — HyperOS answers any password variation
         * by swapping in 小米安全鍵盤 (no Chinese input, black screenshots). No variation keeps the user's own keyboard with
         * its full IME composition (注音 / 拼音 / Sogou candidates); no TYPE_TEXT_FLAG_CAP_* flag = no auto-capitalisation
         * (regex / config words stay as typed); NO_SUGGESTIONS and no AUTO_CORRECT flag = no autocorrect rewriting a query.
         * Not the URI variation either: several Chinese keyboards (Sogou among them) open URI fields in their English layout.
         * Learning stays off through IME_FLAG_NO_PERSONALIZED_LEARNING (queries can be config secrets).
         */
        const val INPUT_TYPE: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun box(e: EditText): LinearLayout = Ui.hbox(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        // ux-vc39 UX39-5 (1.0 fix40, P-1): a 44 dp MINIMUM, not a fixed height — at 2.0× a zh IME's composing underline or a
        // descender grows the box instead of touching its edge (the callers add it WRAP)
        minimumHeight = dp(context, 44)
        background = Ui.round(context, Ui.color(context, R.color.cl_surface2), 14f)
        Ui.pad(this, 12, 0, 8, 0)
        val icon = if (e === query) R.drawable.ic_cl_search else R.drawable.ic_ed_replace
        // 1.0 fix41 (dev-phone-vc39b FAIL-6: the ▾ of 「Aa▾」 cut at 2.0×): the toggle sizes to its text (its minWidth keeps the
        // 48 dp target at 1.0×) instead of a fixed 48 dp, which 3 mono glyphs at 28 sp overflow
        if (e === query) addView(optsT, lp(WRAP, MATCH).m(context, 0, 0, 2, 0))
        val iv = Ui.image(context, icon, R.color.cl_muted, 18)
        if (e === query) queryIcon = iv
        addView(iv, lp(dp(context, 18), dp(context, 18)).m(context, 0, 0, 8, 0))
        addView(e, lp(0, MATCH, 1f))
        setOnClickListener { e.requestFocus() }
        isFocusable = false
    }

    private inner class Toggle(ctx: Context, private val bracket: Boolean) : TextView(ctx) {
        private val bp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = Ui.dpF(ctx, 1.5f)
            strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        private val bpath = android.graphics.Path()

        /** N7: "ab" with a ⎵ bracket under it, drawn in the toggle's own text colour (so on/off contrast = the text's). */
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val lay = layout ?: return
            if (!bracket) return
            val half = lay.getLineWidth(0) / 2f + Ui.dpF(context, 2.5f)
            val cx = width / 2f
            val base = baseline.toFloat()
            val top = base + Ui.dpF(context, 1.5f)
            val bot = base + Ui.dpF(context, 4.5f)
            bp.color = currentTextColor
            bpath.reset()
            bpath.moveTo(cx - half, top); bpath.lineTo(cx - half, bot); bpath.lineTo(cx + half, bot); bpath.lineTo(cx + half, top)
            canvas.drawPath(bpath, bp)
        }

        fun sync(on: Boolean) {
            isSelected = on
            setTextColor(Ui.color(context, if (on) R.color.cl_on_accent else R.color.cl_muted))
            background = Ui.ripple(context, Ui.inset(context,
                Ui.round(context, Ui.color(context, if (on) R.color.cl_accent else R.color.cl_surface2), 10f), 2f, 8f), 10f, true)
            stateDescription = context.getString(if (on) R.string.ed_on else R.string.ed_off)
        }
    }

    private fun toggle(text: String, label: String, wide: Boolean = false, bracket: Boolean = false, onTap: (Toggle) -> Unit): Toggle =
        Toggle(context, bracket).apply {
            this.text = text
            gravity = Gravity.CENTER
            typeface = if (wide) Ui.font(600) else Ui.mono(context)
            textSize = if (wide) 13f else 14f
            maxLines = 1
            // ux-1.0a UX10-5 (ed10): 48 dp tall target (was 44); the drawn pill stays 32 dp (inset 8 dp top/bottom in sync())
            minHeight = dp(context, 48); minWidth = dp(context, if (wide) 0 else 48)
            Ui.pad(this, if (wide) 12 else 6, 0, if (wide) 12 else 6, if (bracket) 5 else 0) // bracket: lift the glyph so mark + bracket sit centred
            contentDescription = label
            isClickable = true; isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true; info.isChecked = host.isSelected
                    info.className = android.widget.ToggleButton::class.java.name
                }
            }
            sync(false)
            setOnClickListener { onTap(this) }
        }
}
