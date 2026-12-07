package com.lulabs.consolu.ui.snippets

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EnterGate
import com.lulabs.consolu.ui.kit.NoAutofillEditText
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Lane ui04-power (0.4): the snippet search pill (Snippets tab + workspace picker). Same look as the Hosts SearchBar
 * (48 dp, 24 r, surface2, search glyph, clear ×, 2 dp accent ring with a keyboard) without its quick-connect pill.
 * Enter / Search just hides the keyboard (one press = one action, [EnterGate]). [noAutoFocus] keeps a Sheet from
 * focusing it on open (the picker's list matters more than the keyboard).
 */
class SnipSearch(ctx: Context, noAutoFocus: Boolean = false) : LinearLayout(ctx) {
    val edit: EditText = NoAutofillEditText(ctx)
    private val clear: ImageView
    var onQuery: ((String) -> Unit)? = null
    private var ringOn: Boolean? = null

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ctx, 48)
        Ui.pad(this, 16, 0, 4, 0)
        addView(Ui.image(ctx, R.drawable.ic_cl_search, R.color.cl_muted, 22), lp(dp(ctx, 22), dp(ctx, 22)).m(ctx, 0, 0, 10, 0))
        edit.background = null
        edit.setPadding(0, 0, 0, 0)
        edit.textSize = 15f; edit.typeface = Ui.font(400)
        edit.setTextColor(Ui.color(ctx, R.color.cl_text)); edit.setHintTextColor(Ui.color(ctx, R.color.cl_muted))
        edit.hint = ctx.getString(R.string.p4p_snip_search_hint)
        edit.isSingleLine = true
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        edit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (noAutoFocus) edit.tag = "nofocus" // Sheet.announce skips it
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            edit.textCursorDrawable = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 1f).apply { setSize(dp(ctx, 2), dp(ctx, 20)) }
        }
        addView(edit, lp(0, dp(ctx, 48), 1f))
        clear = Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.cl_clear_search), R.color.cl_muted) {
            edit.setText(""); edit.requestFocus()
        }
        clear.visibility = View.GONE
        addView(clear)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                onQuery?.invoke(q)
            }
        })
        val gate = EnterGate(repeats = false)
        edit.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            when (gate.verdict(android.os.SystemClock.uptimeMillis(), id == EditorInfo.IME_ACTION_SEARCH, enter,
                ev?.action == KeyEvent.ACTION_DOWN, ev?.repeatCount ?: 0)) {
                EnterGate.Verdict.ACT -> { hideIme(); true }
                EnterGate.Verdict.SWALLOW -> true
                EnterGate.Verdict.PASS -> false
            }
        }
        setOnClickListener { edit.requestFocus(); showIme() }
        isFocusable = false
        edit.setOnFocusChangeListener { _, _ -> syncRing() }
        syncRing()
    }

    private val touchModeWatch = android.view.ViewTreeObserver.OnTouchModeChangeListener { syncRing() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnTouchModeChangeListener(touchModeWatch); syncRing() }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnTouchModeChangeListener(touchModeWatch); super.onDetachedFromWindow() }

    /** cl_accent_text ring on surface2 with a keyboard (same pair as the Hosts search: 5.13:1 light / 9.68:1 dark). */
    private fun syncRing() {
        val on = edit.hasFocus() && !isInTouchMode
        if (on == ringOn) return
        ringOn = on
        background = Ui.round(context, Ui.color(context, R.color.cl_surface2), 24f,
            if (on) Ui.color(context, R.color.cl_accent_text) else null, 2f)
    }

    fun query(): String = edit.text?.toString()?.trim() ?: ""

    fun showIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(edit, 0)
    }

    fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
    }
}
