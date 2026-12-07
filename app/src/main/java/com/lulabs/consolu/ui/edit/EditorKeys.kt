package com.lulabs.consolu.ui.edit

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp

/*
 * Consolu 0.3 "Edit" (lane editor-host): the coding-key row that rides above the keyboard (mock 06 `.acc`, contract §4).
 * Keys are 48 dp touch targets with a 42 × 40 dp surface2 key face (10 dp radius). Keys never take focus, so the keyboard
 * stays up and the caret stays in the editor. ← / → repeat while held.
 *
 * editux03 (UX S2 + N1): the keys that place the caret and fix indentation sit in a FIXED cluster at the right edge —
 * ⇥ ← → always, plus ⇤ when the row is ≥ [KeyRowLayout.PIN_OUTDENT_DP] (440) dp wide — and only the glyphs scroll
 * (with a fading edge). Before, they sat at the far end of a 1,320 dp scroller (927 dp of scrolling at 393 dp). Scroller order follows mock 06's first
 * screen: Tab { } ; # $ " / ⇤ (⇤ here only while it isn't pinned), then the rest.
 *   393 dp:  [Tab { } ; #… scroll] | [⇥][←][→]      (3 × 48 dp pinned; the strip shows 4.65 keys incl. Tab)
 *   360 dp:  [Tab { } ;  scroll]    | [⇥][←][→]      (3.96 keys)
 *   ≥ 440:   [Tab { } ; #… scroll] | [⇤][⇥][←][→]  (4.62 keys at 440)
 * (numbers from KeyRowLayout, checked by test/jvm/editux03.)
 * The keycap reads "Tab" in every language (N1); TalkBack keeps the localised label (zh 「Tab 鍵」).
 */
@SuppressLint("ViewConstructor")
internal class EditorKeys(ctx: Context, private val onKey: (Key) -> Unit) : LinearLayout(ctx) {
    sealed class Key {
        /** Text for the bridge's `insert` (Tab = the file's indent unit, decided by the screen). */
        class Insert(val text: String) : Key()
        object Tab : Key()
        /** A bridge `cmd` name. */
        class Cmd(val name: String) : Key()
    }

    private val scroller = HorizontalScrollView(ctx)
    private val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val pinned = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val main = Handler(Looper.getMainLooper())
    private val outdentScroll: View
    private val outdentPinned: View

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        contentDescription = ctx.getString(R.string.ed_keys)

        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        scroller.isFocusable = false
        // the glyph strip fades out under the pinned cluster: it reads as "more keys this way", not as a clipped key
        scroller.isHorizontalFadingEdgeEnabled = true
        scroller.setFadingEdgeLength(dp(ctx, 18))
        Ui.pad(row, KeyRowLayout.EDGE_DP, 0, 3, 0)
        scroller.addView(row, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 48)))
        addView(scroller, lp(0, MATCH, 1f))
        // hairline between the strip and the fixed keys (decorative; the faces carry the contrast)
        addView(View(ctx).apply {
            setBackgroundColor(Ui.color(ctx, R.color.cl_line)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, lp(dp(ctx, 1), dp(ctx, 24)).apply { marginStart = dp(ctx, 2); marginEnd = dp(ctx, 2) })
        Ui.pad(pinned, 0, 0, KeyRowLayout.EDGE_DP, 0)
        addView(pinned, lp(WRAP, MATCH))

        wide(row, TAB_CAP, ctx.getString(R.string.ed_key_tab), Key.Tab)
        for (s in listOf("{", "}", ";", "#", "$", "\"", "/")) glyph(row, s, Key.Insert(s))
        outdentScroll = icon(row, R.drawable.ic_ed_outdent, ctx.getString(R.string.ed_key_outdent), Key.Cmd("outdent"))
        for (s in listOf("=", ":", "'", "[", "]", "(", ")", "\\", "~", "-", "_", "|", "*", "<", ">")) glyph(row, s, Key.Insert(s))

        outdentPinned = icon(pinned, R.drawable.ic_ed_outdent, ctx.getString(R.string.ed_key_outdent), Key.Cmd("outdent"))
        icon(pinned, R.drawable.ic_ed_indent, ctx.getString(R.string.ed_key_indent), Key.Cmd("indent"))
        icon(pinned, R.drawable.ic_cl_chevl, ctx.getString(R.string.ed_key_left), Key.Cmd("left"), repeat = true)
        icon(pinned, R.drawable.ic_cl_chevr, ctx.getString(R.string.ed_key_right), Key.Cmd("right"), repeat = true)
        outdentPinned.visibility = View.GONE
    }

    /** ⇤ joins the fixed cluster only on rows ≥ 440 dp, where the strip still shows ≥ 4.6 keys beside it (KeyRowLayout). */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pin = KeyRowLayout.pinOutdent(w / resources.displayMetrics.density)
        if ((outdentPinned.visibility == View.VISIBLE) != pin) post {
            outdentPinned.visibility = if (pin) View.VISIBLE else View.GONE
            outdentScroll.visibility = if (pin) View.GONE else View.VISIBLE
        }
    }

    private fun face(): android.graphics.drawable.Drawable =
        Ui.ripple(context, Ui.inset(context, Ui.round(context, Ui.color(context, R.color.cl_surface2), 10f), 3f, 4f), 10f, true)

    private fun keyBox(parent: LinearLayout, v: View, label: String, key: Key, widthDp: Int, repeat: Boolean) {
        v.background = face()
        v.isFocusable = false
        v.isFocusableInTouchMode = false
        v.contentDescription = label
        v.isClickable = true
        if (repeat) attachRepeat(v, key) else v.setOnClickListener { press(it, key) }
        parent.addView(v, lp(dp(context, widthDp), MATCH))
    }

    private fun glyph(parent: LinearLayout, s: String, key: Key) {
        val t = TextView(context).apply {
            text = s
            gravity = Gravity.CENTER
            typeface = Ui.mono(context)
            textSize = 16f
            setTextColor(Ui.color(context, R.color.cl_text))
            includeFontPadding = false
        }
        keyBox(parent, t, s, key, KeyRowLayout.KEY_DP, false) // TalkBack speaks the symbol in the user's language
    }

    private fun wide(parent: LinearLayout, text: String, label: String, key: Key) {
        val t = Ui.text(context, text, Type.Style(13.5f, 600)).apply { gravity = Gravity.CENTER; maxLines = 1 }
        keyBox(parent, t, label, key, KeyRowLayout.TAB_DP, false)
    }

    private fun icon(parent: LinearLayout, res: Int, label: String, key: Key, repeat: Boolean = false): View {
        val box = android.widget.FrameLayout(context)
        val iv = ImageView(context).apply { setImageDrawable(Ui.icon(context, res, R.color.cl_text)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        box.addView(iv, Ui.flp(dp(context, 20), dp(context, 20), Gravity.CENTER))
        keyBox(parent, box, label, key, KeyRowLayout.KEY_DP, repeat)
        return box
    }

    private fun press(v: View, key: Key) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        onKey(key)
    }

    /** ← / →: fire on press, then repeat while held (400 ms, then every 55 ms). A TalkBack double-tap = one move. */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachRepeat(v: View, key: Key) {
        var touching = false
        val tick = object : Runnable { override fun run() { if (touching) { onKey(key); main.postDelayed(this, 55) } } }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { touching = true; view.isPressed = true; press(view, key); main.postDelayed(tick, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false; view.isPressed = false; main.removeCallbacks(tick)
                }
            }
            true
        }
        v.setOnClickListener { press(it, key) } // accessibility / keyboard click only (touch is consumed above)
    }

    override fun onDetachedFromWindow() { main.removeCallbacksAndMessages(null); super.onDetachedFromWindow() }

    private companion object {
        /** N1: the keycap is the key's name on every keyboard, the same in both languages ("Tab 鍵" stays the TalkBack label). */
        const val TAB_CAP = "Tab"
    }
}
