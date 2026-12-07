package com.lulabs.consolu.ui.kit

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R

/*
 * Consolu UI kit (lane ui). Framework Views only, built in code (no inflation, no AndroidX). Every colour is a cl_*
 * token (res/values[-night]/colors.xml, values/colors_ws.xml); every text/background pair is measured by
 * tools/ui_contrast.py. Sizes follow the mocks.
 */
object Ui {
    const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    /** Card radius (mock --radius 20px). */
    const val R_CARD = 20f
    /** Field-group card radius (mock .f 18px). */
    const val R_FIELD = 18f
    /** Minimum touch target. */
    const val TOUCH = 48

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    fun dp(ctx: Context, v: Int): Int = dp(ctx, v.toFloat())
    fun dpF(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
    fun color(ctx: Context, id: Int): Int = ctx.getColor(id)
    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    fun isLandscape(ctx: Context): Boolean = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    fun widthDp(ctx: Context): Int = ctx.resources.configuration.screenWidthDp

    /**
     * 1.0 P-1 (kit10): the font scale this screen's text uses — the system's, raised by Settings › Text size
     * (ui/common/TextSizePrefs, applied in BaseActivity's override). 1.0 when undefined.
     */
    fun fontScale(ctx: Context): Float = com.lulabs.consolu.ui.common.KitRules.sane(ctx.resources.configuration.fontScale)

    /** 1.0 P-1 (kit10): true at Large (1.3×) and above — layouts give labels more lines / stack side-by-side pieces. */
    fun largeText(ctx: Context): Boolean = com.lulabs.consolu.ui.common.KitRules.isLarge(fontScale(ctx))

    /** 1.0 P-1 (kit10): true at 1.5× and above (Largest 2.0× included) — side-by-side fields stack. */
    fun hugeText(ctx: Context): Boolean = com.lulabs.consolu.ui.common.KitRules.isHuge(fontScale(ctx))

    fun alpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    /** Source-over composite of [top] (may be translucent) on [under], as an opaque colour (ux-fix S4). */
    fun over(top: Int, under: Int): Int {
        val a = (top ushr 24) / 255f
        fun ch(shift: Int): Int {
            val t = (top shr shift) and 0xFF; val u = (under shr shift) and 0xFF
            return Math.round(t * a + u * (1f - a)).coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    // ------------------------------------------------------------------ type
    private val faces = HashMap<Int, Typeface>()
    /** System sans at a weight (400 regular, 500 medium, 600 semibold, 700 bold). */
    fun font(weight: Int): Typeface = faces.getOrPut(weight) { Typeface.create(Typeface.DEFAULT, weight, false) }

    private var monoFace: Typeface? = null
    /** Monospace face: lane term's bundled JetBrains Mono (res/font, looked up by name so this kit has no compile-time
     *  dependency on term's files), else the platform monospace. */
    fun mono(ctx: Context): Typeface {
        monoFace?.let { return it }
        val res = ctx.resources
        var tf: Typeface? = null
        for (n in arrayOf("jetbrains_mono", "jetbrains_mono_regular", "term_jetbrains_mono", "term_font")) {
            val id = res.getIdentifier(n, "font", ctx.packageName)
            if (id != 0) { tf = runCatching { res.getFont(id) }.getOrNull(); if (tf != null) break }
        }
        return (tf ?: Typeface.MONOSPACE).also { monoFace = it }
    }

    // ------------------------------------------------------------------ drawables
    fun round(ctx: Context, fill: Int, radiusDp: Float, strokeColor: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp)
            setColor(fill)
            if (strokeColor != null) setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor)
        }

    fun roundCorners(ctx: Context, fill: Int, tl: Float, tr: Float, br: Float, bl: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val a = dpF(ctx, tl); val b = dpF(ctx, tr); val c = dpF(ctx, br); val d = dpF(ctx, bl)
            cornerRadii = floatArrayOf(a, a, b, b, c, c, d, d)
            setColor(fill)
        }

    fun oval(fill: Int, strokeColor: Int? = null, strokePx: Int = 0): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(fill)
        if (strokeColor != null && strokePx > 0) setStroke(strokePx, strokeColor)
    }

    /** Ripple over [content] (bounded by a rounded mask; [radiusDp] < 0 = unbounded circle for icon buttons).
     *  [neutral] = grey press (used on accent fills, where an accent ripple would vanish). */
    fun ripple(ctx: Context, content: Drawable?, radiusDp: Float, neutral: Boolean = false): RippleDrawable {
        val mask = if (radiusDp < 0) null else round(ctx, 0xFFFFFFFF.toInt(), radiusDp)
        val c = color(ctx, if (neutral) R.color.cl_ripple_neutral else R.color.cl_ripple)
        return RippleDrawable(ColorStateList.valueOf(c), content, mask)
    }

    /**
     * [d] drawn [h] / [v] dp inside the view's bounds (a 34 dp pill in a 48 dp touch target). Visual only: unlike a plain
     * InsetDrawable it reports NO padding, because View.setBackground() replaces the view's padding with the
     * background's (ux-fix NIT-03: smallPrimary's 16 dp sides, the workspace chips' 14/16 dp were silently reset to 0,
     * so "Test again" ran edge to edge).
     */
    fun inset(ctx: Context, d: Drawable, h: Float, v: Float): Drawable =
        VisualInset(d, dp(ctx, h), dp(ctx, v))

    private class VisualInset(d: Drawable, h: Int, v: Int) : InsetDrawable(d, h, v, h, v) {
        override fun getPadding(padding: android.graphics.Rect): Boolean { padding.set(0, 0, 0, 0); return false }
    }

    /** A vector icon (res/drawable/ic_cl_*) tinted with a colour token. */
    fun icon(ctx: Context, res: Int, colorId: Int): Drawable =
        ctx.getDrawable(res)!!.mutate().apply { setTint(color(ctx, colorId)) }

    fun iconC(ctx: Context, res: Int, color: Int): Drawable =
        ctx.getDrawable(res)!!.mutate().apply { setTint(color) }

    fun image(ctx: Context, res: Int, colorId: Int, sizeDp: Int = 22): ImageView = ImageView(ctx).apply {
        setImageDrawable(icon(ctx, res, colorId))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
    }

    // ------------------------------------------------------------------ views
    fun text(ctx: Context, s: CharSequence?, style: Type.Style, colorId: Int = R.color.cl_text): TextView =
        TextView(ctx).apply {
            text = s
            Type.apply(this, style)
            setTextColor(color(ctx, colorId))
            includeFontPadding = false
        }

    fun monoText(ctx: Context, s: CharSequence?, sp: Float, colorId: Int = R.color.cl_text): TextView =
        TextView(ctx).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = mono(ctx)
            setTextColor(color(ctx, colorId))
            includeFontPadding = false
        }

    fun oneLine(tv: TextView): TextView = tv.apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    fun vbox(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun hbox(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    }
    fun space(ctx: Context, wDp: Int = 0, hDp: Int = 0): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(if (wDp < 0) 0 else dp(ctx, wDp), dp(ctx, hDp), if (wDp < 0) 1f else 0f)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)
    fun flp(w: Int, h: Int, gravity: Int = Gravity.NO_GRAVITY): FrameLayout.LayoutParams = FrameLayout.LayoutParams(w, h, gravity)

    fun LinearLayout.LayoutParams.m(ctx: Context, l: Int, t: Int, r: Int, b: Int): LinearLayout.LayoutParams {
        setMargins(dp(ctx, l), dp(ctx, t), dp(ctx, r), dp(ctx, b)); return this
    }
    fun FrameLayout.LayoutParams.m(ctx: Context, l: Int, t: Int, r: Int, b: Int): FrameLayout.LayoutParams {
        setMargins(dp(ctx, l), dp(ctx, t), dp(ctx, r), dp(ctx, b)); return this
    }

    fun pad(v: View, l: Int, t: Int, r: Int, b: Int) {
        val c = v.context; v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b))
    }

    /** Hairline divider (cl_line). */
    fun divider(ctx: Context, insetStartDp: Int = 0, insetEndDp: Int = 0, colorId: Int = R.color.cl_line): View = View(ctx).apply {
        setBackgroundColor(color(ctx, colorId))
        layoutParams = lp(MATCH, Math.max(1, dp(ctx, 1f))).m(ctx, insetStartDp, 0, insetEndDp, 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Make [v] a tappable surface: ripple over its current background, focusable, 48dp minimum (height and width). */
    fun clickable(v: View, radiusDp: Float, neutral: Boolean = false, onClick: (View) -> Unit): View {
        v.background = ripple(v.context, v.background, radiusDp, neutral)
        v.isClickable = true; v.isFocusable = true
        v.minimumHeight = Math.max(v.minimumHeight, dp(v.context, TOUCH))
        // 1.0 P-2 (kit10): a short inline action ("OK", 「好」) is never narrower than the 48 dp target either.
        v.minimumWidth = Math.max(v.minimumWidth, dp(v.context, TOUCH))
        v.setOnClickListener { onClick(it) }
        return v
    }

    // ------------------------------------------------------------------ window / insets / a11y
    /** Draw behind system bars and set bar icon contrast for this window's colours ([darkChrome] = always dark,
     *  e.g. the host workspace). Safe to call first thing in onCreate. */
    fun edgeToEdge(act: Activity, darkChrome: Boolean = false) {
        act.window.decorView
        act.window.setDecorFitsSystemWindows(false)
        val lightBars = !darkChrome && !isNight(act)
        val c = act.window.insetsController ?: return
        val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        c.setSystemBarsAppearance(if (lightBars) mask else 0, mask)
    }

    /** Pads [v] by system bars + cutout (+ IME when [ime]) on the chosen edges, keeping its own base padding. */
    fun padForInsets(v: View, top: Boolean = true, bottom: Boolean = true, sides: Boolean = true, ime: Boolean = false,
                     extra: ((WindowInsets) -> Unit)? = null) {
        val l = v.paddingLeft; val t = v.paddingTop; val r = v.paddingRight; val b = v.paddingBottom
        v.setOnApplyWindowInsetsListener { view, insets ->
            val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                (if (ime) WindowInsets.Type.ime() else 0)
            val i = insets.getInsets(types)
            view.setPadding(l + if (sides) i.left else 0, t + if (top) i.top else 0,
                r + if (sides) i.right else 0, b + if (bottom) i.bottom else 0)
            extra?.invoke(insets)
            insets
        }
        // 1.0 fix41 (dev-phone-vc39b FAIL-4: the Snippets / Sessions / Vault titles drawn under the status bar): requestApplyInsets()
        // on a view that isn't attached yet does nothing, and MainActivity builds those tabs after the first frame (home10 P-3)
        // and adds them to an already-laid-out window — they got no inset until something else re-dispatched insets. A
        // detached view now asks again the moment it's attached.
        requestInsetsWhenAttached(v)
    }

    /** 1.0 fix41: [View.requestApplyInsets] now if [v] is attached, else once, as soon as it is. */
    fun requestInsetsWhenAttached(v: View) {
        if (v.isAttachedToWindow) { v.requestApplyInsets(); return }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { x.removeOnAttachStateChangeListener(this); x.requestApplyInsets() }
            override fun onViewDetachedFromWindow(x: View) {}
        })
    }

    fun a11yActions(v: View, click: CharSequence? = null, longClick: CharSequence? = null,
                    custom: List<Pair<CharSequence, () -> Unit>> = emptyList()) {
        // 1.0 (kit10): at most A11Y_IDS.size custom actions get an id (more would have thrown); extras stay reachable
        // through the screen's own menu, which every custom action mirrors.
        val acts = if (custom.size > A11Y_IDS.size) custom.subList(0, A11Y_IDS.size) else custom
        val ids = acts.indices.map { A11Y_IDS[it] }
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (click != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, click))
                if (longClick != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, longClick))
                acts.forEachIndexed { i, (label, _) -> info.addAction(AccessibilityNodeInfo.AccessibilityAction(ids[i], label)) }
            }
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                val i = ids.indexOf(action)
                if (i >= 0) { acts[i].second(); return true }
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }

    private val A11Y_IDS = intArrayOf(R.id.cl_a11y_0, R.id.cl_a11y_1, R.id.cl_a11y_2, R.id.cl_a11y_3,
        R.id.cl_a11y_4, R.id.cl_a11y_5, R.id.cl_a11y_6, R.id.cl_a11y_7)

    fun quiet(vararg vs: View) { for (v in vs) v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
}
