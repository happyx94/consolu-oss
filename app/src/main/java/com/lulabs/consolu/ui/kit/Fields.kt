package com.lulabs.consolu.ui.kit

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.autofill.AutofillValue
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Form fields (mock 02 .f / .fl): a grouped card (surface, 18dp radius, line border) of rows; each row = small muted
 * label above the value (15sp, mono 14sp for addresses/users/ports), min 58dp, optional trailing view, inline error
 * line. The label is always visible (no disappearing placeholder), the hint is a muted example value.
 */
class FieldGroup(ctx: Context) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), Ui.R_FIELD, Ui.color(ctx, R.color.cl_line))
        clipToOutline = true
    }

    /** Add a row, with a hairline above every row but the first. */
    fun add(v: View): FieldGroup {
        if (childCount > 0) addView(Ui.divider(context))
        addView(v, lp(MATCH, WRAP)); return this
    }

    /**
     * Two fields side by side (Username | Port), [rightWeight] relative to 1 for the left.
     * 1.0 P-1 (kit10): at 1.5× text and above on a phone-width screen (< 600 dp) the two stack as normal rows instead, so
     * neither label nor value is squeezed into half a 360 dp row.
     */
    fun addPair(left: View, right: View, rightWeight: Float = 0.55f): FieldGroup {
        if (Ui.hugeText(context) && Ui.widthDp(context) in 1 until 600) { add(left); return add(right) }
        val row = Ui.hbox(context).apply { gravity = Gravity.TOP }
        row.addView(left, lp(0, WRAP, 1f))
        row.addView(View(context).apply { setBackgroundColor(Ui.color(context, R.color.cl_line)); Ui.quiet(this) },
            lp(Math.max(1, dp(context, 1f)), MATCH))
        row.addView(right, lp(0, WRAP, rightWeight))
        return add(row)
    }

    companion object {
        fun lpCard(ctx: Context, bottom: Int = 10): LinearLayout.LayoutParams = lp(MATCH, WRAP).m(ctx, 12, 0, 12, bottom)
    }
}

/**
 * RC3-14 (device QA, Xiaomi 14 / Android 16): an EditText the system Autofill framework never sees.
 *
 * BaseActivity marks every decor view IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS and the secret fields NO, yet focusing
 * the host editor's Client secret still showed Google's 「產生建議的高強度密碼」 dropdown. Since Android 14 the framework
 * can start fill requests for views that are NOT important for autofill (AutofillManager's "trigger fill request on
 * unimportant view" / "filtered important views" device flags), so importance alone no longer keeps a field away from the
 * provider. The one gate checked before any of that is the view's autofill type: AUTOFILL_TYPE_NONE is documented as
 * "Autofill type for views that cannot be autofilled", and View.isAutofillable() (which guards notifyViewEntered /
 * notifyValueChanged / visibility events) returns false for it, so no session, fill request, inline (keyboard)
 * suggestion, generate-password offer or save sheet can start from this field. Consolu keeps every value in its own Vault,
 * so every text field in the app is built on this class (FieldRow, SearchBar). No hints, no value, no fill, never a
 * Credential Manager credential view.
 *
 * 1.0 fix43 (review-sec-vc41 SEC41-4): the value / hints / fill / credential overrides are `final`, so no subclass can
 * hand the provider a value or take a fill. 1.0 fix44 (fix43 REQUEST R1): getAutofillType is `final` too, now that
 * tools/autofill_input_check.py (B3) accepts the javap header `public final int getAutofillType();` — all five are final.
 */
open class NoAutofillEditText(ctx: Context) : EditText(ctx) {
    final override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE
    final override fun getAutofillValue(): AutofillValue? = null
    final override fun getAutofillHints(): Array<String>? = null
    final override fun autofill(value: AutofillValue?) {}
    final override fun isCredential(): Boolean = false
}

/**
 * The one recipe for a secret entry (SSH password, key passphrase, Access client secret, keyboard-interactive answers).
 *
 * fix4-rf F4-SHOULD-2 (coordinator's decision, RC4): a real password input type again —
 * TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD | TYPE_TEXT_FLAG_NO_SUGGESTIONS — so every keyboard treats the field as a
 * password: no suggestions, no learning, no clipboard / emoji strip, and keyboards with a secure or incognito mode
 * (Gboard, Samsung, Sogou on HyperOS) switch to it. Keeping the field *off* the Autofill framework is not this input
 * type's job:
 *  - Layer 1, the gate: [NoAutofillEditText] reports AUTOFILL_TYPE_NONE, documented as "views that cannot be autofilled";
 *    View.isAutofillable() is false, so no fill request, inline (keyboard) suggestion, generate-password offer or save
 *    sheet can start from the field, whatever its input type. RC3-14's popup (Xiaomi 14, Android 16) was seen on RC3,
 *    which had neither this gate nor the RC3 VISIBLE_PASSWORD recipe; the evidence for that recipe (the Client ID field
 *    was never offered) predates the gate, so it doesn't show the recipe is needed. The RC4 device re-check of every
 *    secret field (system keyboard + secure keyboard noted) is what proves the gate holds with this input type.
 *  - Layer 2: importantForAutofill NO, no hints, isSaveEnabled=false (NIT-D9: no saved instance state), never a credential
 *    view; IME_FLAG_NO_PERSONALIZED_LEARNING; Android 11+ IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS (F4-NIT-12:
 *    no content-capture / on-device intelligence snapshot of the field); Android 15+ content-sensitive (screen sharing
 *    hides it like a stock password field).
 *  - Fallback, only if the RC4 re-check still shows a provider popup: [INPUT_TYPE_FALLBACK_VISIBLE] (the RC3 recipe: the
 *    VISIBLE_PASSWORD variation, which no provider classifies as a new-password field), with masking still from the
 *    transformation method. Not used today.
 * Masking is the PasswordTransformationMethod the password type installs (TalkBack reads dots, copy / cut blocked while
 * masked, the brief last-character echo). The eye toggle ([mask]) flips ONLY the transformation method, never the input
 * type, so the keyboard keeps its layout and the cursor stays where it was.
 */
object MaskedInput {
    /** Class TEXT + PASSWORD variation + NO_SUGGESTIONS (0x80081). */
    const val INPUT_TYPE: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    /**
     * Documented fallback, NOT used: class TEXT + VISIBLE_PASSWORD variation + NO_SUGGESTIONS (0x80091), the RC3 recipe.
     * Switch [apply] to it only if a provider popup comes back on a device even with the [NoAutofillEditText] gate.
     */
    const val INPUT_TYPE_FALLBACK_VISIBLE: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    /** Added to the field's IME options. */
    const val IME_FLAGS: Int = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

    /** Makes [e] a masked secret entry (keeps its typeface; callers set mono where wanted). */
    fun apply(e: EditText) {
        val tf = e.typeface
        e.inputType = INPUT_TYPE // (installs PasswordTransformationMethod and a monospace typeface; the typeface is restored)
        e.typeface = tf
        mask(e, true)
        e.imeOptions = e.imeOptions or IME_FLAGS
        e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        e.setAutofillHints(*arrayOf<String>())
        e.isSaveEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= 30) e.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 35) e.contentSensitivity = View.CONTENT_SENSITIVITY_SENSITIVE
    }

    /**
     * Masked = dots (PasswordTransformationMethod); shown = no transformation (null). Only the transformation method
     * changes — no setInputType, so no restartInput and no keyboard re-layout — and the selection / cursor is kept.
     */
    fun mask(e: EditText, masked: Boolean) {
        val s = e.selectionStart; val en = e.selectionEnd
        e.transformationMethod = if (masked) PasswordTransformationMethod.getInstance() else null
        val n = e.text?.length ?: 0
        if (s >= 0 && en >= 0) e.setSelection(Math.min(s, n), Math.min(en, n))
    }

    fun isMasked(e: EditText): Boolean = e.transformationMethod is PasswordTransformationMethod
}

/**
 * fix19 (RC18-E03): FieldRow's text box. Consumes an Enter UP or auto-repeat whose press did not start here
 * ([FieldEnter.orphan]): after Enter's DOWN moved focus to this field, the press's UP arrives here, and TextView (which
 * never saw the DOWN, so it doesn't ask its listener) would run focusSearch(FOCUS_DOWN) and drop focus on a clickable row.
 * A press that starts here (its first DOWN) is untouched, multi-line fields included.
 */
private class FieldEditText(ctx: Context) : NoAutofillEditText(ctx) {
    private var enterPress = FieldEnter.NO_PRESS

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (FieldRow.isEnter(keyCode)) {
            if (event.repeatCount == 0) enterPress = event.downTime
            else if (FieldEnter.orphan(enterPress, event.downTime, keyDown = true, repeatCount = event.repeatCount)) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (FieldRow.isEnter(keyCode)) {
            val orphan = FieldEnter.orphan(enterPress, event.downTime, keyDown = false, repeatCount = 0)
            enterPress = FieldEnter.NO_PRESS
            if (orphan) return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

class FieldRow(ctx: Context, label: CharSequence, mono: Boolean = false) : LinearLayout(ctx) {
    val labelV: TextView = Ui.text(ctx, label, Type.LABEL, R.color.cl_muted)
    val edit: EditText = FieldEditText(ctx)
    /** RC3-14: null = not a secret field; otherwise whether the secret is currently shown in clear. */
    private var secretShown: Boolean? = null
    val errorV: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_err)
    val helperV: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)
    private val col = Ui.vbox(ctx)
    var trailing: View? = null; private set
    private var errored = false
    private val labelText = label

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        Ui.pad(this, 16, 9, 12, 9)
        minimumHeight = dp(ctx, 58)
        col.addView(labelV, lp(MATCH, WRAP))
        edit.background = null
        edit.setPadding(0, dp(ctx, 2), 0, dp(ctx, 2))
        edit.setTextColor(Ui.color(ctx, R.color.cl_text))
        edit.setHintTextColor(Ui.color(ctx, R.color.cl_muted))
        if (mono) { edit.typeface = Ui.mono(ctx); edit.textSize = 14f } else { edit.typeface = Ui.font(400); edit.textSize = 15f }
        edit.isSingleLine = true
        edit.minHeight = dp(ctx, 30)
        edit.imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        edit.highlightColor = Ui.alpha(Ui.color(ctx, R.color.cl_accent), 0x55)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            edit.textCursorDrawable = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 1f).apply { setSize(dp(ctx, 2), dp(ctx, 20)) }
        }
        // TalkBack reads the visible label as the field's name.
        labelV.labelFor = View.generateViewId().also { edit.id = it }
        // fix11 RC9-E03: an empty field WITHOUT a hint exposed no text at all, so it was missing from the accessibility tree
        // until focused (key Name in the Vault key sheets, Client secret in the host editor), while hinted fields showed.
        // Like a hinted field (TextView puts the hint into an empty node's text), an empty unhinted one now exposes its label
        // as hint text: text = label, showing-hint = true, so it's reachable and read as "<label>, edit box".
        edit.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        edit.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (edit.text.isNullOrEmpty() && edit.hint.isNullOrEmpty()) {
                    info.hintText = labelText
                    info.isShowingHintText = true
                    if (info.text.isNullOrEmpty()) info.text = labelText
                }
            }
        }
        col.addView(edit, lp(MATCH, WRAP))
        helperV.visibility = View.GONE
        col.addView(helperV, lp(MATCH, WRAP).m(ctx, 0, 1, 0, 2))
        errorV.visibility = View.GONE
        errorV.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(errorV, lp(MATCH, WRAP).m(ctx, 0, 1, 0, 2))
        addView(col, lp(0, WRAP, 1f))
        // Tapping anywhere on the row focuses the field (the row is taller than the text box).
        setOnClickListener { focus() }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (errored) error(null) }
            override fun afterTextChanged(s: Editable?) {}
        })
        edit.setOnFocusChangeListener { _, f ->
            if (!errored) labelV.setTextColor(Ui.color(ctx, if (f) R.color.cl_accent_text else R.color.cl_muted))
        }
        // fix19 (RC18-E03): Enter / the keyboard's action without an onAction of its own (FieldEnter). ime(action,
        // onAction) replaces this listener with its gated one (fix18), as before.
        edit.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && isEnter(ev.keyCode)
            val action = edit.imeOptions and EditorInfo.IME_MASK_ACTION
            when (FieldEnter.decide(FieldEnter.shared, android.os.SystemClock.uptimeMillis(),
                multiLine = (edit.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0,
                nextAction = action == EditorInfo.IME_ACTION_NEXT,
                imeAction = ev == null && id == action,
                enterKey = enter, keyDown = ev?.action == KeyEvent.ACTION_DOWN, repeatCount = ev?.repeatCount ?: 0)) {
                FieldEnter.Outcome.NEXT_FIELD -> { if (!focusNextField()) hideKeyboard(); true }
                FieldEnter.Outcome.HIDE_KEYBOARD -> { hideKeyboard(); true }
                FieldEnter.Outcome.SWALLOW -> true
                FieldEnter.Outcome.PASS -> false
            }
        }
    }

    /**
     * fix19 (RC18-E03): focus the next shown, enabled text box in forward order (View.focusSearch(FOCUS_FORWARD), so
     * nextFocusForwardId still wins), stepping over clickable rows, chips and buttons; no wrap back to the top. The keyboard
     * stays as it is (a focus move between text boxes keeps it up). False = no next field (the caller hides the keyboard).
     */
    private fun focusNextField(): Boolean {
        val root = edit.rootView as? android.view.ViewGroup
        // FocusFinder's own list, in the same touch / non-touch mode as focusSearch: its first entry is where a wrap lands.
        val first = root?.let { r -> ArrayList<View>().also { r.addFocusables(it, View.FOCUS_FORWARD) }.firstOrNull() }
        val target = FieldEnter.nextField<View>(edit, first, next = { it.focusSearch(View.FOCUS_FORWARD) },
            isField = { it is EditText && it.isEnabled && it.isShown && it.isFocusable }) ?: return false
        return target.requestFocus(View.FOCUS_FORWARD)
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
    }

    companion object {
        /** fix19: Enter and numpad Enter (TextView routes both to the editor-action listener). */
        internal fun isEnter(keyCode: Int) = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        // fix19's sharedEnter is FieldEnter.shared since keys04 (R-1): ime(action, onAction) fields and SearchBar use it too.
    }

    val value: String get() = edit.text?.toString() ?: ""
    fun setValue(s: CharSequence?): FieldRow { edit.setText(s); edit.setSelection(edit.text?.length ?: 0); return this }
    fun hint(s: CharSequence): FieldRow { edit.hint = s; return this }
    fun helper(s: CharSequence?): FieldRow { helperV.text = s; helperV.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE; return this }

    fun input(type: Int): FieldRow {
        val tf = edit.typeface; edit.inputType = type; edit.typeface = tf
        // RC3-14: setInputType resets the transformation; a secret field stays masked/shown as the user left it.
        secretShown?.let { MaskedInput.mask(edit, !it) }
        return this
    }

    /**
     * Address / username style: no autocorrect, no caps, no suggestions. 1.1 fix47 (N44-2): and an en-US keyboard hint while
     * the app isn't in English ([AsciiIme]), so 注音 / full-width ＠ don't come up for user@host, paths or hostnames.
     */
    fun plainAscii(): FieldRow {
        input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        return asciiIme()
    }
    /**
     * 1.1 fix48b (review-ux-vc45 UX45-5): like [plainAscii] (no autocorrect, no caps, no suggestions) but WITHOUT the en-US
     * keyboard hint, for free-text fields a zh-TW user types Chinese into: snippet variable values (a commit message, a
     * note to echo), the Find glob (`*報告*`). The system keyboard locale stays.
     */
    fun plainText(): FieldRow {
        input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        // 1.1 C30 (review sec-vc45b SEC45B-1): snippet values can be tokens typed into a shell → no IME personalised learning.
        edit.imeOptions = edit.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return this
    }
    /** 1.1 fix47 (N44-2): the en-US keyboard hint alone, for an ASCII-only field with its own input type (username, Client ID). */
    fun asciiIme(): FieldRow { AsciiIme.pin(edit); return this }
    fun number(): FieldRow = input(InputType.TYPE_CLASS_NUMBER)
    /**
     * Password-style (masked, no suggestions, no learning, never offered to Autofill / a password manager: RC3-14, see
     * [MaskedInput]); [reveal] adds an eye toggle, which flips only the masking, not the input type.
     */
    fun password(reveal: Boolean = true): FieldRow {
        // NIT-D9 (security delta review, lane sec-fix) lives in MaskedInput.apply: a masked field's text never goes into
        // the saved instance state (that Bundle leaves the process on recreate / process death); after a recreate the
        // field is simply empty.
        MaskedInput.apply(edit)
        secretShown = false
        if (reveal) {
            val ctx = context
            lateinit var b: ImageView
            b = Controls.iconButton(ctx, R.drawable.ic_cl_eye, ctx.getString(R.string.cl_show_password), R.color.cl_muted) {
                val shown = secretShown != true
                secretShown = shown
                MaskedInput.mask(edit, !shown)
                b.setImageDrawable(Ui.icon(ctx, if (shown) R.drawable.ic_cl_eyeoff else R.drawable.ic_cl_eye, R.color.cl_muted))
                val l = ctx.getString(if (shown) R.string.cl_hide_password else R.string.cl_show_password)
                b.contentDescription = l; b.tooltipText = l
            }
            edit.typeface = Ui.mono(ctx)
            trail(b)
        }
        return this
    }
    fun multiline(minLines: Int = 3): FieldRow {
        edit.isSingleLine = false
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        edit.minLines = minLines; edit.maxLines = 12; edit.gravity = Gravity.TOP or Gravity.START
        edit.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return this
    }
    fun ime(action: Int, onAction: (() -> Unit)? = null): FieldRow {
        edit.imeOptions = action or EditorInfo.IME_FLAG_NO_EXTRACT_UI or (edit.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        // fix18 (RC17-E03): one Enter press = one onAction (keyboard action + hardware key, or a doubled key, can both
        // arrive; a held key doesn't resubmit). EnterGate is JVM-tested. keys04 (fix19 R-1): the gate is FieldEnter.shared,
        // the default fields' gate, so a copy of a press that already advanced a default field can't fire onAction here.
        if (onAction != null) {
            edit.setOnEditorActionListener { _, id, ev ->
                val enter = ev != null && (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                when (FieldEnter.shared.verdict(android.os.SystemClock.uptimeMillis(), id == action, enter, ev?.action == KeyEvent.ACTION_DOWN, ev?.repeatCount ?: 0)) {
                    EnterGate.Verdict.ACT -> { onAction(); true }
                    EnterGate.Verdict.SWALLOW -> true
                    EnterGate.Verdict.PASS -> false
                }
            }
        }
        return this
    }

    fun trail(v: View?): FieldRow {
        trailing?.let { removeView(it) }
        trailing = v
        if (v != null) addView(v, lp(WRAP, WRAP).m(context, 6, 0, 0, 0))
        return this
    }

    /** Shows/clears the inline error (label + message in err colour; announced politely). */
    fun error(msg: CharSequence?) {
        errored = msg != null
        errorV.text = msg; errorV.visibility = if (msg == null) View.GONE else View.VISIBLE
        labelV.setTextColor(Ui.color(context, if (msg != null) R.color.cl_err else if (edit.hasFocus()) R.color.cl_accent_text else R.color.cl_muted))
        edit.contentDescription = if (msg != null) com.lulabs.consolu.ui.common.A11y.join(context, labelText, msg) else null // 1.0 kit10: cl_a11y_join
        errorActionV?.let { col.removeView(it) }; errorActionV = null // fix66: an error's action goes with it
    }

    /** 1.2.10 fix66: the action shown under the current inline error, or null. */
    var errorActionV: TextView? = null; private set

    /**
     * 1.2.10 fix66 (rev-vc56b NIT-1): an inline error with its own fix-it button right under the message, so the action the
     * message names stays on screen exactly as long as the message does (it used to live only on an ~8 s snack). Typing
     * or [error] (null or another message) removes it with the error.
     */
    fun error(msg: CharSequence, actionLabel: CharSequence, onAction: () -> Unit) {
        error(msg)
        val b = Controls.textButton(context, actionLabel, R.color.cl_accent_text, Type.BUTTON_SM) { onAction() }
        b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        // rev-vc57 NIT-2: no negative margin (col clips its children, so the old -12 dp cut the ripple and the touch area
        // on the left); the text lines up with the error by dropping the start padding instead. Still ≥ 48 × 48 dp
        // (textButton's minWidth / minHeight), the end padding stays 12 dp, and the ripple is drawn inside the view.
        Ui.pad(b, 0, 0, 12, 0)
        col.addView(b, col.indexOfChild(errorV) + 1, lp(WRAP, WRAP))
        errorActionV = b
    }

    fun focus() {
        edit.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(edit, 0)
    }

    fun setEnabledField(on: Boolean) { edit.isEnabled = on; alpha = if (on) 1f else 0.55f }
}

/** Tappable picker row in a FieldGroup (label above a value chip/text, chevron). E.g. "Sign in with". */
class PickerRow(ctx: Context, label: CharSequence) : LinearLayout(ctx) {
    val labelV: TextView = Ui.text(ctx, label, Type.LABEL, R.color.cl_muted)
    val valueBox: LinearLayout = Ui.hbox(ctx)
    val errorV: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_err)
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        Ui.pad(this, 16, 9, 12, 9)
        minimumHeight = dp(ctx, 58)
        val col = Ui.vbox(ctx)
        col.addView(labelV)
        col.addView(valueBox, lp(MATCH, WRAP).m(ctx, 0, 5, 0, 0))
        errorV.visibility = View.GONE
        col.addView(errorV, lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
        addView(col, lp(0, WRAP, 1f))
        addView(Controls.chevron(ctx), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 8, 0, 0, 0))
        background = Ui.ripple(ctx, null, 0f); isClickable = true; isFocusable = true
    }
    fun setValue(v: View) { valueBox.removeAllViews(); valueBox.addView(v, lp(WRAP, WRAP)) }
    fun error(msg: CharSequence?) {
        errorV.text = msg; errorV.visibility = if (msg == null) View.GONE else View.VISIBLE
        labelV.setTextColor(Ui.color(context, if (msg != null) R.color.cl_err else R.color.cl_muted))
    }
    fun onTap(f: () -> Unit): PickerRow { setOnClickListener { f() }; return this }

    companion object {
        /** Key chip (mock .keychip: 30dp pill surface2, accent key glyph, 13sp). */
        fun keyChip(ctx: Context, text: CharSequence, icon: Int = R.drawable.ic_cl_key, iconColor: Int = R.color.cl_accent_text): TextView =
            Ui.text(ctx, text, Type.Style(13f, 400)).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(ctx, 30)
                Ui.pad(this, 10, 3, 12, 3)
                background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 15f)
                val d = Ui.icon(ctx, icon, iconColor); val s = dp(ctx, 14); d.setBounds(0, 0, s, s)
                setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 6)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }
    }
}

/** Uppercase small label above a group (mock 02 .lbl: 12.5sp/650 caps, 24dp side padding). */
fun groupLabel(ctx: Context, s: CharSequence): TextView = Ui.text(ctx, s, Type.Style(12.5f, 600, 0.024f, caps = true), R.color.cl_muted).apply {
    Ui.pad(this, 24, 10, 24, 6); isAccessibilityHeading = true
}

/**
 * Search bar that doubles as quick connect (mock 01 .search: 48dp, 24r, surface2, search glyph, "⚡ connect" pill).
 * [onQuery] on every change; [isConnectable] decides when the trailing Connect pill becomes an active accent button
 * (the IME action stays Search: 1.0 fix45, N-4); [onConnect] when tapped / IME Search, Go or Enter while connectable.
 */
class SearchBar(ctx: Context) : LinearLayout(ctx) {
    val edit: EditText = NoAutofillEditText(ctx) // RC3-14
    private val pill: TextView
    private val clear: ImageView
    var onQuery: ((String) -> Unit)? = null
    var isConnectable: ((String) -> Boolean) = { false }
    var onConnect: ((String) -> Unit)? = null
    /**
     * 1.0 fix46 (review-ux-vc43 UX43-2): whether the KEYBOARD's Search / Enter key may connect [query] (it already must be
     * connectable). Hosts: only when no saved host in the list matches it (HostSearch.keyConnects) — 「192.168」 or
     * 「example.com」 filters the list, and Search then just hides the keyboard. The pill and the 「Connect to …」 row are not
     * gated by this (they always connect). The action stays Search: no imeOptions switch and no IME restart (fix45 N-4).
     */
    var imeConnects: ((String) -> Boolean) = { true }
    private var connectable = false
    /**
     * 1.0 fix41 (dev-phone-vc39b FAIL-1: 「搜尋，或輸入 use|r…」 / 「Search, or ty|」 cut mid-glyph under the chip at 2.0×). An EditText
     * never ellipsizes its hint (TextView skips ellipsis when there's a key listener), so [onMeasure] fits the hint to the
     * field's real width itself (whole, or END-ellipsized); TalkBack keeps the full hint (delegate below). At Text size ≥ 1.5×
     * the inert chip shows only its ⚡ glyph, so the field keeps its room at 360 dp; the active Connect button keeps its label.
     */
    private val fullHint: CharSequence = ctx.getString(R.string.cl_search_hint)
    private val compactChip = Ui.hugeText(ctx)

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 24f)
        minimumHeight = dp(ctx, 48)
        Ui.pad(this, 16, 0, 4, 0)
        addView(Ui.image(ctx, R.drawable.ic_cl_search, R.color.cl_muted, 22), lp(dp(ctx, 22), dp(ctx, 22)).m(ctx, 0, 0, 10, 0))
        edit.background = null
        edit.setPadding(0, 0, 0, 0)
        edit.textSize = 15f; edit.typeface = Ui.font(400)
        edit.setTextColor(Ui.color(ctx, R.color.cl_text)); edit.setHintTextColor(Ui.color(ctx, R.color.cl_muted))
        edit.hint = fullHint
        edit.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.hintText = fullHint // 1.0 fix41: the full hint, not the fitted (maybe ellipsized) one on screen
                if (info.isShowingHintText) info.text = fullHint
            }
        }
        edit.isSingleLine = true
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        // 1.1 fix48b (review-ux-vc45 UX45-5): no en-US keyboard hint here — the Hosts search filters by names, groups and
        // tags that are often Chinese. Quick connect takes full-width input instead (＠ ： → @ :, QuickConnect.foldFullWidth).
        edit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        edit.contentDescription = ctx.getString(R.string.cl_search_a11y)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            edit.textCursorDrawable = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 1f).apply { setSize(dp(ctx, 2), dp(ctx, 20)) }
        }
        // 1.0 P-1 (kit10): wraps its text with a 48 dp minimum (a fixed 48 dp box could clip the line at 2.0× on API 31–33,
        // where font scaling is linear).
        edit.minHeight = dp(ctx, 48)
        addView(edit, lp(0, WRAP, 1f))
        clear = Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.cl_clear_search), R.color.cl_muted) {
            edit.setText(""); edit.requestFocus()
        }
        clear.visibility = View.GONE
        addView(clear)
        pill = TextView(ctx).apply {
            Type.apply(this, Type.Style(12.5f, 600))
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END // 1.0 P-1: never cut mid-glyph at 2.0×
            text = ctx.getString(R.string.cl_quick_connect_pill)
            Ui.pad(this, 4, 0, 4, 0)
        }
        addView(pill, lp(WRAP, WRAP))
        setPill(false)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                val c = q.isNotBlank() && isConnectable(q.trim())
                if (c != connectable) setPill(c)
                // polish05 (glance05 REQUEST; vc26 emulator note): the active pill's TalkBack label follows the query on every
                // change (it used to keep the first connectable query, e.g. after Clear search).
                if (connectable) pill.contentDescription = context.getString(R.string.cl_quick_connect_a11y, q.trim())
                onQuery?.invoke(q)
            }
        })
        // fix18 (RC17-E03): one Enter press = one connect / one hide (a keyboard action and the hardware key, or a
        // doubled key, could both arrive and connect twice). Same outcomes as before otherwise; the key UP is consumed.
        // keys04 (fix19 R-1): one gate app-wide (FieldEnter.shared).
        edit.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            // 1.0 fix45 (N-4): the action stays Search (no input restart mid-typing), so Search connects too while connectable.
            val go = (id == EditorInfo.IME_ACTION_GO || id == EditorInfo.IME_ACTION_SEARCH) && connectable
            when (FieldEnter.shared.verdict(android.os.SystemClock.uptimeMillis(), go || id == EditorInfo.IME_ACTION_SEARCH, enter,
                ev?.action == KeyEvent.ACTION_DOWN, ev?.repeatCount ?: 0)) {
                EnterGate.Verdict.ACT -> { if ((go || enter) && connectable && imeConnects(query())) onConnect?.invoke(query()) else hideIme(); true }
                EnterGate.Verdict.SWALLOW -> true
                EnterGate.Verdict.PASS -> false
            }
        }
        setOnClickListener { edit.requestFocus(); showIme() }
        // A tap anywhere on the pill focuses the field; for the keyboard the field itself is the one stop (a clickable
        // view is focusable by default, which put an extra, inert stop before the field). fix4-rf H-1.
        isFocusable = false
        // fix4-rf H-1: the search field is the Hosts tab's default keyboard focus, so with a keyboard the pill shows a
        // 2 dp focus ring (cl_accent_text: 5.13:1 on surface2 light, 9.68:1 dark); a tap shows just the cursor + IME.
        edit.setOnFocusChangeListener { _, _ -> syncRing() }
    }

    private val touchModeWatch = android.view.ViewTreeObserver.OnTouchModeChangeListener { syncRing() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnTouchModeChangeListener(touchModeWatch); syncRing() }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnTouchModeChangeListener(touchModeWatch); super.onDetachedFromWindow() }
    private var ringOn: Boolean? = null
    private fun syncRing() {
        val on = edit.hasFocus() && !isInTouchMode
        if (on == ringOn) return
        ringOn = on
        background = Ui.round(context, Ui.color(context, R.color.cl_surface2), 24f,
            if (on) Ui.color(context, R.color.cl_accent_text) else null, 2f)
    }

    fun query(): String = edit.text?.toString()?.trim() ?: ""

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (fitHint()) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** 1.0 fix41: the hint whole when it fits the field, else END-ellipsized to it; true when it changed. */
    private fun fitHint(): Boolean {
        val avail = edit.measuredWidth - edit.compoundPaddingLeft - edit.compoundPaddingRight
        if (avail <= 0) return false
        val want = android.text.TextUtils.ellipsize(fullHint, edit.paint, avail.toFloat(), android.text.TextUtils.TruncateAt.END)
        if (android.text.TextUtils.equals(want, edit.hint)) return false
        edit.hint = want
        return true
    }

    private fun setPill(on: Boolean) {
        connectable = on
        val ctx = context
        // Off: the mock's outlined hint "⚡ connect" (muted text, line border, not a button for TalkBack).
        // On: an accent "Connect" button (52x34 visual in a 48dp target).
        if (on) {
            pill.text = ctx.getString(R.string.cl_quick_connect_go)
            pill.setTextColor(Ui.color(ctx, R.color.cl_on_accent))
            pill.typeface = Ui.font(700)
            pill.background = Ui.ripple(ctx, Ui.inset(ctx, Ui.round(ctx, Ui.color(ctx, R.color.cl_accent), 16f), 0f, 8f), 16f, true)
            Ui.pad(pill, 14, 0, 14, 0)
            pill.isClickable = true; pill.isFocusable = true
            pill.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            pill.contentDescription = ctx.getString(R.string.cl_quick_connect_a11y, query())
            pill.setOnClickListener { Haptics.tap(it); onConnect?.invoke(query()) }
        } else {
            // 1.0 fix41: at Text size ≥ 1.5× only the chip's ⚡ glyph (the string's first word), so the hint and the typed address
            // keep the field's room at 360 dp; the inert chip is decoration (not a TalkBack stop), its words are in the hint.
            val chip = ctx.getString(R.string.cl_quick_connect_pill)
            pill.text = if (compactChip) chip.trim().substringBefore(' ') else chip
            pill.setTextColor(Ui.color(ctx, R.color.cl_muted))
            pill.typeface = Ui.mono(ctx)
            pill.background = Ui.inset(ctx, Ui.round(ctx, 0, 8f, Ui.color(ctx, R.color.cl_line)), 0f, 12f)
            Ui.pad(pill, 8, 0, 8, 0)
            pill.isClickable = false; pill.isFocusable = false; pill.setOnClickListener(null)
            pill.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            pill.contentDescription = null   // polish05: no stale "Connect to …" label on the inert pill
        }
        (pill.layoutParams as? LayoutParams)?.let { it.marginEnd = dp(ctx, if (on) 0 else 6); pill.layoutParams = it }
        // 1.0 fix45 (dev-emu-vc42 N-4): the IME action is NOT switched here any more. It was (Search ↔ Go + an input-method
        // restart on every flip), and the query flips at each '-' / '.' of `user@my-host.example.com` (a host can't end in one), so
        // a restart in the middle of typing dropped the keyboard's in-flight characters (4 lost on the emulator). The action
        // stays Search (init); Search / Go / Enter connect while the query is connectable (editor action listener).
    }

    fun showIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(edit, 0)
    }
    fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
    }

}
