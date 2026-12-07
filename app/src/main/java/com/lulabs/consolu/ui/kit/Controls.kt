package com.lulabs.consolu.ui.kit

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.common.A11y
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/** Buttons, chips, badges, status dot, tiles (lane ui kit). All touch targets >= 48dp. */
object Controls {
    // ------------------------------------------------------------------ buttons
    /** Filled accent pill (mock .btn.primary, 52dp). */
    fun primary(ctx: Context, s: CharSequence, icon: Int = 0, onClick: (View) -> Unit): TextView =
        pill(ctx, s, icon, R.color.cl_on_accent, Ui.color(ctx, R.color.cl_accent), true, onClick)

    /** Neutral pill (mock .btn.ghost: surface2 + text). */
    fun ghost(ctx: Context, s: CharSequence, icon: Int = 0, onClick: (View) -> Unit): TextView =
        pill(ctx, s, icon, R.color.cl_text, Ui.color(ctx, R.color.cl_surface2), false, onClick)

    /** Destructive pill (err text on err-soft). */
    fun danger(ctx: Context, s: CharSequence, icon: Int = 0, onClick: (View) -> Unit): TextView =
        pill(ctx, s, icon, R.color.cl_err, Ui.color(ctx, R.color.cl_err_soft), false, onClick)

    private fun pill(ctx: Context, s: CharSequence, icon: Int, textColor: Int, fill: Int, neutralRipple: Boolean,
                     onClick: (View) -> Unit): TextView = Ui.text(ctx, s, Type.BUTTON, textColor).apply {
        gravity = Gravity.CENTER
        minHeight = dp(ctx, 52); minWidth = dp(ctx, 96)
        Ui.pad(this, 22, 10, 22, 10)
        // 1.0 P-1 (kit10): up to 3 lines at a large text size (Settings › Text size / system font scale ≥ 1.3) instead of
        // ellipsizing a label the person needs to read; TalkBack always gets the full text (the TextView's own text).
        maxLines = if (Ui.largeText(ctx)) 3 else 2; ellipsize = TextUtils.TruncateAt.END
        if (icon != 0) {
            val d = Ui.icon(ctx, icon, textColor); val sz = dp(ctx, 20); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 8)
        }
        background = Ui.ripple(ctx, Ui.round(ctx, fill, 26f), 26f, neutralRipple)
        isClickable = true; isFocusable = true
        setOnClickListener(onClick)
    }

    /** Small accent pill (mock .trust, 34dp visual inside a 48dp target). */
    fun smallPrimary(ctx: Context, s: CharSequence, onClick: (View) -> Unit): TextView =
        Ui.text(ctx, s, Type.BUTTON_SM, R.color.cl_on_accent).apply {
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48); minWidth = dp(ctx, 64)
            Ui.pad(this, 16, 0, 16, 0)
            background = Ui.ripple(ctx, Ui.inset(ctx, Ui.round(ctx, Ui.color(ctx, R.color.cl_accent), 17f), 0f, 7f), 17f, true)
            isClickable = true; isFocusable = true
            setOnClickListener(onClick)
        }

    /** Borderless accent text button (app-bar "Save", "Sessions ›"). */
    fun textButton(ctx: Context, s: CharSequence, colorId: Int = R.color.cl_accent_text, style: Type.Style = Type.BUTTON,
                   onClick: (View) -> Unit): TextView = Ui.text(ctx, s, style, colorId).apply {
        gravity = Gravity.CENTER
        minHeight = dp(ctx, 48); minWidth = dp(ctx, 48)
        Ui.pad(this, 12, 0, 12, 0)
        background = Ui.ripple(ctx, null, 24f)
        isClickable = true; isFocusable = true
        setOnClickListener(onClick)
    }

    /** 48dp icon button (mock .ib, 44dp circle ripple), with TalkBack label + tooltip. */
    fun iconButton(ctx: Context, res: Int, label: CharSequence, colorId: Int = R.color.cl_text, onClick: (View) -> Unit): ImageView =
        ImageView(ctx).apply {
            setImageDrawable(Ui.icon(ctx, res, colorId))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = label
            tooltipText = label
            background = Ui.ripple(ctx, null, -1f)
            isClickable = true; isFocusable = true
            minimumWidth = dp(ctx, 48); minimumHeight = dp(ctx, 48)
            layoutParams = lp(dp(ctx, 48), dp(ctx, 48))
            setOnClickListener(onClick)
        }

    // ------------------------------------------------------------------ chips
    /**
     * Filter chip (mock .chip: 34dp pill, surface + line border; selected = accent fill, on-accent bold text, count at
     * 75%). Visual pill inset in a 48dp-tall touch target. Optional leading icon, optional count.
     */
    class Chip(ctx: Context, label: CharSequence, private val count: Int? = null, private val iconRes: Int = 0) : LinearLayout(ctx) {
        val labelV: TextView = Ui.text(ctx, label, Type.CHIP)
        private val countV: TextView? = if (count != null) Ui.text(ctx, count.toString(), Type.CAPTION, R.color.cl_muted) else null
        private val iconV: ImageView? = if (iconRes != 0) ImageView(ctx) else null
        var chipSelected = false
            private set

        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 48)
            Ui.pad(this, 13, 0, 13, 0)
            if (iconV != null) addView(iconV, lp(dp(ctx, 14), dp(ctx, 14)).m(ctx, 0, 0, 6, 0))
            addView(labelV, lp(WRAP, WRAP))
            if (countV != null) addView(countV, lp(WRAP, WRAP).m(ctx, 6, 0, 0, 0))
            isClickable = true; isFocusable = true
            setSelectedChip(false)
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true; info.isChecked = chipSelected
                    info.className = android.widget.CompoundButton::class.java.name
                }
            }
        }

        fun setSelectedChip(on: Boolean) {
            chipSelected = on
            val c = context
            val pill = if (on) Ui.round(c, Ui.color(c, R.color.cl_accent), 17f, Ui.color(c, R.color.cl_accent))
                else Ui.round(c, Ui.color(c, R.color.cl_surface), 17f, Ui.color(c, R.color.cl_line))
            val pl = paddingLeft; val pr = paddingRight
            background = Ui.ripple(c, Ui.inset(c, pill, 0f, 7f), 17f, on)
            setPadding(pl, 0, pr, 0)
            labelV.setTextColor(Ui.color(c, if (on) R.color.cl_on_accent else R.color.cl_text))
            labelV.typeface = Ui.font(if (on) 700 else 500)
            countV?.setTextColor(if (on) Ui.alpha(Ui.color(c, R.color.cl_on_accent), 0xC0) else Ui.color(c, R.color.cl_muted))
            iconV?.setImageDrawable(Ui.icon(c, iconRes, if (on) R.color.cl_on_accent else R.color.cl_text))
            contentDescription = if (count != null) A11y.join(c, labelV.text, count.toString()) else null
        }
    }

    // ------------------------------------------------------------------ badges / dots / tiles
    enum class Tone { ACCESS, DIRECT, OK, TAG, ERR, ACCENT, INFO }

    /** Route / state badge (mock .badge: 22dp, 11.5sp/650, soft fill). Always placed on a surface card (contrast).
     *  ux-fix S4: the soft fill is pre-composited onto cl_surface as an OPAQUE colour, so a pressed card's ripple (its
     *  background) can't show through and badge text keeps its rest contrast (>= 5.14:1) while the card is held. */
    fun badge(ctx: Context, s: CharSequence, tone: Tone, icon: Int = 0): TextView {
        val (fg, bg) = when (tone) {
            Tone.ACCESS -> R.color.cl_access to R.color.cl_access_soft
            Tone.DIRECT, Tone.INFO -> R.color.cl_info to R.color.cl_info_soft
            Tone.OK -> R.color.cl_ok to R.color.cl_ok_soft
            Tone.ERR -> R.color.cl_err to R.color.cl_err_soft
            Tone.ACCENT -> R.color.cl_accent_text to R.color.cl_accent_soft
            Tone.TAG -> R.color.cl_muted to R.color.cl_surface2
        }
        return Ui.text(ctx, s, Type.BADGE, fg).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(ctx, 22)
            Ui.pad(this, 8, 2, 8, 2)
            background = Ui.round(ctx, Ui.over(Ui.color(ctx, bg), Ui.color(ctx, R.color.cl_surface)), 11f)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            if (icon != 0) {
                val d = Ui.icon(ctx, icon, fg); val sz = dp(ctx, 12); d.setBounds(0, 0, sz, sz)
                setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 4)
            }
        }
    }

    enum class Dot { OK, OFF, ERR, BUSY }

    /** Status dot (mock .dot: 9dp with a 3dp soft halo). BUSY pulses.
     *  ux-fix S1: each state has its own SHAPE as well as colour (WCAG 1.4.1), all >= 3:1 on surface in both themes:
     *  OK = filled disc (cl_ok), OFF = hollow ring (cl_faint), BUSY = ring with a filled left half (cl_accent_text,
     *  pulsing halo), ERR = a bold x (cl_err).
     *  [ws] = the always-dark workspace chip variant: same shapes in cl_ws_* colours (BUSY = cl_ws_warn, OFF =
     *  cl_ws_muted), 10dp box, no halo/pulse (the chip is only 48dp tall and the pulse would read as noise). */
    class StatusDot(ctx: Context, private val ws: Boolean = false) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arc = RectF()
        private var state = Dot.OFF
        private var pulse: ValueAnimator? = null
        private var halo = 1f
        init { Ui.quiet(this) }
        fun set(s: Dot) {
            state = s
            pulse?.cancel(); pulse = null; halo = 1f
            if (s == Dot.BUSY && !ws && !Motion.reduced(this)) {
                pulse = ValueAnimator.ofFloat(0.3f, 1f).apply {
                    duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { halo = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            invalidate()
        }
        override fun onDetachedFromWindow() { super.onDetachedFromWindow(); pulse?.cancel() }
        override fun onMeasure(w: Int, h: Int) { val s = dp(context, if (ws) 10 else 15); setMeasuredDimension(s, s) }
        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val col = Ui.color(context, if (ws) when (state) {
                Dot.OK -> R.color.cl_ws_ok; Dot.ERR -> R.color.cl_ws_err; Dot.BUSY -> R.color.cl_ws_warn; Dot.OFF -> R.color.cl_ws_muted
            } else when (state) {
                Dot.OK -> R.color.cl_ok; Dot.ERR -> R.color.cl_err; Dot.BUSY -> R.color.cl_accent_text; Dot.OFF -> R.color.cl_faint })
            p.style = Paint.Style.FILL
            if (!ws && (state == Dot.OK || state == Dot.BUSY)) {
                p.color = Ui.alpha(col, (0x30 * halo).toInt()); c.drawCircle(cx, cy, Ui.dpF(context, 7.5f), p)
            }
            p.color = col
            val r = Ui.dpF(context, 4.5f); val sw = Ui.dpF(context, 1.6f)
            when (state) {
                Dot.OK -> c.drawCircle(cx, cy, r, p)
                Dot.OFF -> { p.style = Paint.Style.STROKE; p.strokeWidth = sw; c.drawCircle(cx, cy, r - sw / 2f, p) }
                Dot.BUSY -> {
                    p.style = Paint.Style.STROKE; p.strokeWidth = sw; c.drawCircle(cx, cy, r - sw / 2f, p)
                    p.style = Paint.Style.FILL; arc.set(cx - r, cy - r, cx + r, cy + r); c.drawArc(arc, 90f, 180f, true, p)
                }
                Dot.ERR -> {
                    p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dpF(context, 2f); p.strokeCap = Paint.Cap.ROUND
                    val d = Ui.dpF(context, 3.4f)
                    c.drawLine(cx - d, cy - d, cx + d, cy + d, p); c.drawLine(cx - d, cy + d, cx + d, cy - d, p)
                    p.strokeCap = Paint.Cap.BUTT
                }
            }
        }
    }

    /** Rounded icon tile (mock .tile 44dp/14r; soft fill + coloured glyph). */
    fun tile(ctx: Context, icon: Int, fgId: Int, bgId: Int, sizeDp: Int = 44, radiusDp: Float = 14f, iconDp: Int = 22): FrameLayout =
        FrameLayout(ctx).apply {
            background = Ui.round(ctx, Ui.color(ctx, bgId), radiusDp)
            addView(ImageView(ctx).apply { setImageDrawable(Ui.icon(ctx, icon, fgId)) }, Ui.flp(dp(ctx, iconDp), dp(ctx, iconDp), Gravity.CENTER))
            layoutParams = lp(dp(ctx, sizeDp), dp(ctx, sizeDp))
            Ui.quiet(this)
        }

    /** Section header (mock .section: 13sp/650 caps muted, 22dp sides) with an optional trailing action. */
    fun section(ctx: Context, title: CharSequence, trailing: View? = null): LinearLayout = Ui.hbox(ctx).apply {
        Ui.pad(this, 22, 14, if (trailing != null) 10 else 22, 6)
        val t = Ui.text(ctx, title, Type.SECTION, R.color.cl_muted).apply { isAccessibilityHeading = true }
        addView(t, lp(0, WRAP, 1f))
        if (trailing != null) addView(trailing, lp(WRAP, WRAP))
        minimumHeight = dp(ctx, 40)
    }

    /** Card container (mock .card: surface, 20dp radius, 1dp line border, 12dp side margins). */
    fun card(ctx: Context, radius: Float = Ui.R_CARD): LinearLayout = Ui.vbox(ctx).apply {
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), radius, Ui.color(ctx, R.color.cl_line))
        clipToOutline = true
    }

    fun cardLp(ctx: Context, top: Int = 0, bottom: Int = 10): LinearLayout.LayoutParams = lp(MATCH, WRAP).m(ctx, 12, top, 12, bottom)

    /**
     * List row inside a card: optional leading view (tile/icon), title + optional sub, optional trailing view.
     * Min 56dp (64 with a sub-line). Whole-row ripple when clickable.
     *
     * RC3-15 (fix4-polish): once [onClick] is set, the row is ONE target over its whole drawn area (padding, title,
     * sub-line, icons, chevron, trailing value): it takes the touch itself ([onInterceptTouchEvent]) unless the touch
     * starts on a child with its own handling (e.g. a trailing [CSwitch]), and its passive children are never clickable,
     * focusable or long-clickable and only mirror its pressed state ([quietPassive]). One ripple, one click.
     */
    class Row(ctx: Context) : LinearLayout(ctx) {
        val title: TextView = Ui.text(ctx, null, Type.BODY)
        val sub: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)
        val texts: LinearLayout = Ui.vbox(ctx)
        var leading: View? = null; private set
        var trailing: View? = null; private set
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            Ui.pad(this, 16, 10, 12, 10)
            minimumHeight = dp(ctx, 56)
            texts.addView(title, lp(MATCH, WRAP))
            sub.visibility = View.GONE
            texts.addView(sub, lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
            addView(texts, lp(0, WRAP, 1f))
        }
        fun sub(s: CharSequence?, mono: Boolean = false): Row {
            sub.text = s; sub.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (mono) sub.typeface = Ui.mono(context)
            minimumHeight = dp(context, if (s.isNullOrEmpty()) 56 else 64)
            return this
        }
        fun lead(v: View, sizeDp: Int = 24, gapDp: Int = 14): Row {
            leading?.let { removeView(it) }; leading = v
            addView(v, 0, lp(dp(context, sizeDp), dp(context, sizeDp)).m(context, 0, 0, gapDp, 0)); return this
        }
        fun trail(v: View?): Row {
            trailing?.let { removeView(it) }; trailing = v
            if (v != null) addView(v, lp(WRAP, WRAP).m(context, 10, 0, 0, 0)); return this
        }
        fun onClick(f: (Row) -> Unit): Row {
            background = Ui.ripple(context, null, 0f); isClickable = true; isFocusable = true
            setOnClickListener { f(this) }
            for (i in 0 until childCount) quietPassive(getChildAt(i))
            return this
        }

        /** RC3-15: views added after [onClick] (a later [lead] / [trail]) are quieted too. */
        override fun onViewAdded(child: View) {
            super.onViewAdded(child)
            if (hasOnClickListeners()) quietPassive(child)
        }

        /** RC3-15: a touch that doesn't start on an interactive child belongs to the row, wherever it lands in it. */
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && isEnabled && isClickable && hasOnClickListeners() &&
                interactiveAt(this, ev.x, ev.y) == null) return true
            return super.onInterceptTouchEvent(ev)
        }

        private companion object {
            /**
             * A view that handles touches itself (switch, button), enabled or not (a disabled switch keeps swallowing its
             * own taps, as before, instead of letting the row toggle it); everything else in a row is decoration.
             */
            fun interactive(v: View): Boolean = v is CompoundButton || v.isClickable || v.isLongClickable || v.hasOnClickListeners()

            /** The visible interactive descendant of [g] under ([x], [y]) in [g]'s coordinates, or null. */
            fun interactiveAt(g: ViewGroup, x: Float, y: Float): View? {
                for (i in g.childCount - 1 downTo 0) {
                    val c = g.getChildAt(i)
                    if (c.visibility != View.VISIBLE) continue
                    val cx = x + g.scrollX - c.left - c.translationX
                    val cy = y + g.scrollY - c.top - c.translationY
                    if (cx < 0f || cy < 0f || cx >= c.width || cy >= c.height) continue
                    if (interactive(c)) return c
                    if (c is ViewGroup) interactiveAt(c, cx, cy)?.let { return it }
                }
                return null
            }

            /** Passive children (texts, icons, chevron, value) never take a touch or focus; they mirror the row's state. */
            fun quietPassive(v: View) {
                if (interactive(v)) return
                v.isClickable = false; v.isLongClickable = false; v.isFocusable = false
                v.isDuplicateParentStateEnabled = true
                if (v is ViewGroup) for (i in 0 until v.childCount) quietPassive(v.getChildAt(i))
            }
        }
    }

    fun row(ctx: Context, title: CharSequence, sub: CharSequence? = null, icon: Int = 0, iconColor: Int = R.color.cl_muted): Row =
        Row(ctx).apply {
            this.title.text = title; sub(sub)
            if (icon != 0) lead(Ui.image(ctx, icon, iconColor, 22), 22, 16)
        }

    fun chevron(ctx: Context): ImageView = Ui.image(ctx, R.drawable.ic_cl_chevr, R.color.cl_faint, 18)

    /** Trailing value text in a row (e.g. "644 · root", "Dark"). */
    fun value(ctx: Context, s: CharSequence, mono: Boolean = false): TextView =
        Ui.text(ctx, s, Type.BODY_SM, R.color.cl_muted).apply { if (mono) typeface = Ui.mono(ctx); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
}

/**
 * Switch (mock 07 toggle: accent pill track, dark thumb when on; off = track_off + ringed thumb). A CompoundButton so
 * TalkBack says "switch, on/off". 46x28dp track centred in a 56x48dp touch target. [onUserToggle] fires only for user
 * flips; programmatic setChecked never does.
 */
class CSwitch(ctx: Context) : CompoundButton(ctx) {
    var onUserToggle: ((CSwitch, Boolean) -> Unit)? = null
    private var ready = false
    private var progress = 0f
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val argb = ArgbEvaluator()
    private val trackW = Ui.dpF(ctx, 46f)
    private val trackH = Ui.dpF(ctx, 28f)
    private val thumbR = Ui.dpF(ctx, 10f)
    private val ring = Ui.dpF(ctx, 2f)

    init {
        buttonDrawable = null
        background = Ui.ripple(ctx, null, -1f)
        minWidth = Ui.dp(ctx, 58); minHeight = Ui.dp(ctx, 48)
        isClickable = true; isFocusable = true
        ready = true
        progress = if (isChecked) 1f else 0f
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Switch::class.java.name

    override fun setChecked(checked: Boolean) {
        val changed = checked != isChecked
        super.setChecked(checked)
        if (!ready) return
        if (changed || anim == null) { anim?.cancel(); anim = null; progress = if (checked) 1f else 0f; invalidate() }
    }

    fun setCheckedAnimated(checked: Boolean) {
        if (checked == isChecked) return
        val from = progress
        super.setChecked(checked)
        anim?.cancel()
        anim = ValueAnimator.ofFloat(from, if (checked) 1f else 0f).apply {
            duration = Motion.STD; interpolator = Motion.standard
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun toggle() {
        val on = !isChecked
        setCheckedAnimated(on)
        Haptics.toggle(this, on)
        onUserToggle?.invoke(this, on)
    }

    override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(resolveSize(minWidth, w), resolveSize(minHeight, h)) }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val c = context
        val p = progress
        rect.set(cx - trackW / 2, cy - trackH / 2, cx + trackW / 2, cy + trackH / 2)
        paint.style = Paint.Style.FILL
        paint.color = argb.evaluate(p, Ui.color(c, R.color.cl_switch_track_off), Ui.color(c, R.color.cl_accent)) as Int
        canvas.drawRoundRect(rect, trackH / 2, trackH / 2, paint)
        if (p < 1f) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = ring * 0.75f
            paint.color = Ui.alpha(Ui.color(c, R.color.cl_switch_ring_off), ((1f - p) * 255).toInt())
            canvas.drawRoundRect(rect, trackH / 2, trackH / 2, paint)
            paint.style = Paint.Style.FILL
        }
        val pad = (trackH / 2) - thumbR
        val x0 = rect.left + pad + thumbR; val x1 = rect.right - pad - thumbR
        val tx = x0 + (x1 - x0) * p
        val r = thumbR * (0.8f + 0.2f * p)
        paint.color = argb.evaluate(p, Ui.color(c, R.color.cl_switch_ring_off), Ui.color(c, R.color.cl_switch_thumb_on)) as Int
        canvas.drawCircle(tx, cy, r, paint)
    }

    override fun setEnabled(enabled: Boolean) { super.setEnabled(enabled); alpha = if (enabled) 1f else 0.38f }
}

/**
 * Segmented control (mock 02 .seg: surface2 track 16r, 4dp pad, 40dp segments 12r; selected = surface pill with a
 * soft shadow and coloured label). A segment can be disabled with a small "soon" caption (Jump in 0.1).
 * TalkBack: each segment is a radio button in a group.
 */
class Segmented(ctx: Context) : LinearLayout(ctx) {
    class Seg(val label: CharSequence, val icon: Int = 0, val enabled: Boolean = true, val note: CharSequence? = null,
              val selectedColor: Int = R.color.cl_text)
    private val segs = ArrayList<Pair<Seg, LinearLayout>>()
    var selected = -1; private set
    var onSelect: ((Int) -> Unit)? = null
    var onDisabledTap: ((Int) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        // 1.0 fix44 (review-ux-vc42 UX42-4): no baseline alignment (the Files-bar pattern fix43 found) — a 2-line fitted
        // label in one segment no longer shifts its neighbours down by a baseline offset at large text sizes.
        isBaselineAligned = false
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 16f)
        Ui.pad(this, 4, 4, 4, 4) // ux-fix N2: mock track pad 4
    }

    /** Icons drop out at large font scales with 3+ segments, so labels keep their room on a 393 dp phone. */
    private var iconsShown = true

    /** 1.0 fix41: the segment labels share one fitted size ([FitGroup]). */
    private val fitGroup = FitGroup()
    /** 1.0 fix41: true once the segments stacked into one column (a label didn't fit side by side even at its floor). */
    private var stacked = false
    /** 1.0 fix41: the width the labels were last checked at (the check runs once per width, not on every measure). */
    private var fitCheckedW = -1

    /**
     * 1.0 fix41 (dev-phone-vc39b FAIL-3 「Cloudflar / e」, Settings 主題 「跟隨系 / 統」): before the row is measured, every label
     * is checked against its segment's width ([FitText.fitsWithin]: whole words, ≤ 2 lines at Large+, shrunk no further than
     * the floor). If one can't fit, the segments stack into a column (each full width) instead of breaking a word or cutting it.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (!stacked && segs.size > 1 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && w != fitCheckedW) {
            fitCheckedW = w
            if (!labelsFit(w)) stack()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (fitGroup.settle(this)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun labelsFit(total: Int): Boolean {
        val segW = (total - paddingLeft - paddingRight) / segs.size
        for ((_, box) in segs) {
            val col = box.getChildAt(box.childCount - 1) as? LinearLayout ?: continue
            val label = col.getChildAt(0) as? FitText ?: continue
            var avail = segW - box.paddingLeft - box.paddingRight
            if (box.childCount > 1) {
                val icon = box.getChildAt(0)
                val l = icon.layoutParams as MarginLayoutParams
                avail -= l.width + l.leftMargin + l.rightMargin
            }
            if (!label.fitsWithin(avail)) return false
        }
        return true
    }

    private fun stack() {
        stacked = true
        orientation = VERTICAL
        for ((_, box) in segs) (box.layoutParams as? LayoutParams)?.let { it.width = MATCH; it.height = WRAP; it.weight = 0f }
    }

    fun set(items: List<Seg>, sel: Int) {
        removeAllViews(); segs.clear(); fitGroup.clear()
        stacked = false; fitCheckedW = -1; orientation = HORIZONTAL
        val ctx = context
        iconsShown = items.size < 3 || ctx.resources.configuration.fontScale < 1.15f
        items.forEachIndexed { i, s ->
            val box = Ui.hbox(ctx).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(ctx, 48) // each segment is its own ≥48 dp target
                Ui.pad(this, 6, 2, 6, 2)
                isClickable = true; isFocusable = true
                setOnClickListener {
                    if (!s.enabled) { Haptics.reject(it); onDisabledTap?.invoke(i); return@setOnClickListener }
                    if (selected != i) { Haptics.tick(it); select(i); onSelect?.invoke(i) }
                }
            }
            if (s.icon != 0 && iconsShown) box.addView(ImageView(ctx), lp(dp(ctx, 14), dp(ctx, 14)).m(ctx, 0, 0, 6, 0))
            val col = Ui.vbox(ctx).apply { gravity = Gravity.CENTER }
            // 1.0 P-1 (kit10): a segment label may take 2 lines at a large text size rather than ellipsize; the segment's
            // TalkBack label is the full text either way (delegate below). 1.0 fix41: a fitted label (ui/kit/Fit.kt) — 2 lines
            // break only between words, else it shrinks (one size for every segment, measured at the selected 700 weight),
            // never below the phone's own font size; [onMeasure] stacks the segments when even that can't fit.
            col.addView(Fit.label(ctx, s.label, Type.Style(13.5f, 600), R.color.cl_text, if (Ui.largeText(ctx)) 2 else 1, fitGroup).apply {
                gravity = Gravity.CENTER; measureFace = Ui.font(700) })
            if (s.note != null) col.addView(Ui.text(ctx, s.note, Type.Style(11f, 500)).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }) // N3: >= 11 sp
            box.addView(col, lp(WRAP, WRAP))
            // 1.0 fix45 (dev-emu-vc42 N-1: 「Cloudflare」 h48 beside 「直接連線」/「跳板」 h58 at 最大 zh): side by side every segment
            // takes the row's height (LinearLayout's uniform height for MATCH children), label centred; [stack] puts WRAP back.
            addView(box, lp(0, MATCH, 1f))
            segs.add(s to box)
        }
        select(sel)
    }

    fun select(i: Int) {
        selected = i
        val ctx = context
        segs.forEachIndexed { j, (s, box) ->
            val on = j == i
            // ux-fix S2: the selected pill gets a 1.5 dp outline in its label colour (>= 3:1 against the track in both
            // themes) and a bold label; unselected labels are medium weight, muted.
            box.background = if (on) Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 12f, Ui.color(ctx, s.selectedColor), 1.5f)
                    .also { box.elevation = Ui.dpF(ctx, 1.5f) }
                else Ui.ripple(ctx, null, 12f).also { box.elevation = 0f }
            box.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            val fg = if (!s.enabled) R.color.cl_muted else if (on) s.selectedColor else R.color.cl_muted
            val col = box.getChildAt(box.childCount - 1) as LinearLayout
            (col.getChildAt(0) as TextView).setTextColor(Ui.color(ctx, fg))
            (col.getChildAt(0) as TextView).typeface = Ui.font(if (on && s.enabled) 700 else 500)
            if (col.childCount > 1) (col.getChildAt(1) as TextView).setTextColor(Ui.color(ctx, R.color.cl_muted))
            if (s.icon != 0 && iconsShown) (box.getChildAt(0) as ImageView).setImageDrawable(Ui.icon(ctx, s.icon, fg))
            box.alpha = if (s.enabled) 1f else 0.72f
            box.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.RadioButton::class.java.name
                    info.isCheckable = true; info.isChecked = on; info.isEnabled = s.enabled
                    info.contentDescription = if (s.note != null) A11y.join(ctx, s.label, s.note) else s.label
                    info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, j, 1, false, on)
                }
            }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(1, segs.size, false,
            AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE)
    }
}

/** Radio option row (mock 02 .radio: 20dp ring, coloured dot when on, bold title + muted description + extra slot). */
class RadioRow(ctx: Context, title: CharSequence, desc: CharSequence?, private val onColor: Int = R.color.cl_accent_text) : LinearLayout(ctx) {
    private val ring = object : View(ctx) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = Ui.dpF(context, 9f)
            p.style = Paint.Style.STROKE; p.strokeWidth = Ui.dpF(context, 2f)
            p.color = Ui.color(context, if (checked) onColor else R.color.cl_faint)
            c.drawCircle(cx, cy, r, p)
            if (checked) { p.style = Paint.Style.FILL; c.drawCircle(cx, cy, Ui.dpF(context, 5f), p) }
        }
    }
    val extra: LinearLayout = Ui.vbox(ctx)
    var checked = false
        set(v) { field = v; ring.invalidate() }

    init {
        orientation = HORIZONTAL
        Ui.pad(this, 16, 12, 16, 12)
        minimumHeight = dp(ctx, 56)
        Ui.quiet(ring)
        addView(ring, lp(dp(ctx, 24), dp(ctx, 24)).m(ctx, 0, 0, 12, 0))
        val col = Ui.vbox(ctx)
        col.addView(Ui.text(ctx, title, Type.ROW_TITLE))
        if (desc != null) col.addView(Ui.text(ctx, desc, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
        col.addView(extra, lp(MATCH, WRAP))
        addView(col, lp(0, WRAP, 1f))
        background = Ui.ripple(ctx, null, 0f)
        isClickable = true; isFocusable = true
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.RadioButton::class.java.name
                info.isCheckable = true; info.isChecked = checked
            }
        }
    }
}

/**
 * Horizontal row whose FIRST child (a TextView) ellipsizes so the trailing children (status dot, pin) stay right
 * after it, instead of being pushed out or pinned to the far edge.
 */
class LeadRow(ctx: Context) : LinearLayout(ctx) {
    init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val first = getChildAt(0) as? TextView
        if (first != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            var trail = paddingLeft + paddingRight
            for (i in 1 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                measureChildWithMargins(c, widthMeasureSpec, 0, heightMeasureSpec, 0)
                val l = c.layoutParams as MarginLayoutParams
                trail += c.measuredWidth + l.leftMargin + l.rightMargin
            }
            val max = (MeasureSpec.getSize(widthMeasureSpec) - trail).coerceAtLeast(0)
            if (first.maxWidth != max) first.maxWidth = max
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * Left-to-right row that wraps to a new line when its children don't fit (badges on host cards at font scale 1.3 on a
 * 393 dp phone). Children use MarginLayoutParams; [hGapDp]/[vGapDp] sit between items and lines.
 */
class FlowRow(ctx: Context, private val hGapDp: Int = 6, private val vGapDp: Int = 6) : ViewGroup(ctx) {
    override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = MarginLayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hGap = dp(context, hGapDp); val vGap = dp(context, vGapDp)
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = if (mode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0; var maxW = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == View.GONE) continue
            measureChildWithMargins(c, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > 0 && x + w > avail) { y += lineH + vGap; x = 0; lineH = 0 }
            x += w + hGap; lineH = maxOf(lineH, h); maxW = maxOf(maxW, x - hGap)
        }
        val wantW = maxW + paddingLeft + paddingRight
        val wantH = y + lineH + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(wantW, widthMeasureSpec), resolveSize(wantH, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val hGap = dp(context, hGapDp); val vGap = dp(context, vGapDp)
        val avail = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > 0 && x + w > avail) { y += lineH + vGap; x = 0; lineH = 0 }
            val cl = paddingLeft + x + lp.leftMargin; val ct = paddingTop + y + lp.topMargin
            c.layout(cl, ct, cl + c.measuredWidth, ct + c.measuredHeight)
            x += w + hGap; lineH = maxOf(lineH, h)
        }
    }
}
