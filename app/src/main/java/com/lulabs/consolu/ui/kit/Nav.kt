package com.lulabs.consolu.ui.kit

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.common.Fmt

/**
 * Bottom navigation (mock .bnav: 70dp + gesture inset, bg with a top hairline, 58x32 pill (accent_soft +
 * accent_text icon when active), 12sp label (650 active), count badge 18dp accent). Each item is a 48dp+ tab.
 */
class BottomNav(ctx: Context) : LinearLayout(ctx) {
    class Item(val icon: Int, val label: CharSequence)
    private val items = ArrayList<Triple<LinearLayout, ImageView, TextView>>()
    private val badges = ArrayList<TextView>()
    private val pills = ArrayList<FrameLayout>()
    private val labels = ArrayList<CharSequence>()
    private val icons = ArrayList<Int>()
    var selected = 0; private set
    var onSelect: ((Int) -> Unit)? = null
    var onReselect: ((Int) -> Unit)? = null
    private val topLine = Paint().apply { color = Ui.color(ctx, R.color.cl_line) }

    init {
        orientation = HORIZONTAL
        setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        setWillNotDraw(false)
        Ui.pad(this, 0, 6, 0, 6)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), Math.max(1f, Ui.dpF(context, 1f)), topLine)
    }

    /** 1.0 fix41: the tab labels share one fitted size. */
    private val fitGroup = FitGroup()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (fitGroup.settle(this)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun set(list: List<Item>, sel: Int) {
        removeAllViews(); items.clear(); badges.clear(); pills.clear(); labels.clear(); icons.clear(); fitGroup.clear()
        val ctx = context
        list.forEachIndexed { i, it ->
            val col = Ui.vbox(ctx).apply { gravity = Gravity.CENTER_HORIZONTAL; minimumHeight = dp(ctx, 58) }
            val pill = FrameLayout(ctx)
            val iv = ImageView(ctx)
            pill.addView(iv, Ui.flp(dp(ctx, 24), dp(ctx, 24), Gravity.CENTER))
            col.addView(pill, lp(dp(ctx, 58), dp(ctx, 32)))
            // 1.0 fix41 (dev-phone-vc39b FAIL-2: 「工作階段」「指令片段」 touched at 2.0×, EN 「Sessio…」): a fitted label (ui/kit/Fit.kt) —
            // one line, whole, every tab at the same size (fitGroup, measured at the selected weight), never below the phone's own
            // font size; 2 dp side margins keep ≥ 4 dp between neighbours. Ellipsis only if even that floor can't fit.
            val tv: TextView = Fit.label(ctx, it.label, Type.NAV, R.color.cl_muted, 1, fitGroup).apply {
                gravity = Gravity.CENTER; measureFace = Ui.font(600)
            }
            col.addView(tv, lp(WRAP, WRAP).m(ctx, 2, 4, 2, 0))
            val badge = Ui.text(ctx, null, Type.Style(11f, 700), R.color.cl_on_accent).apply {
                gravity = Gravity.CENTER; minWidth = dp(ctx, 18); minHeight = dp(ctx, 18); Ui.pad(this, 5, 0, 5, 0); includeFontPadding = false
                background = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent), 9f); visibility = View.GONE
                Ui.quiet(this)
            }
            val wrap = FrameLayout(ctx)
            wrap.addView(col, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
            wrap.addView(badge, Ui.flp(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { leftMargin = dp(ctx, 34) })
            wrap.background = Ui.ripple(ctx, null, -1f, true)
            wrap.isClickable = true; wrap.isFocusable = true
            // 1.0 P-1 (kit10): a label ellipsized at a large text size shows in full on long-press (TalkBack reads the
            // full label from the delegate below either way).
            wrap.tooltipText = it.label
            wrap.setOnClickListener { v ->
                if (selected == i) onReselect?.invoke(i) else { Haptics.tick(v); select(i); onSelect?.invoke(i) }
            }
            addView(wrap, lp(0, WRAP, 1f))
            items.add(Triple(col, iv, tv)); badges.add(badge); pills.add(pill); labels.add(it.label); icons.add(it.icon)
            wrap.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.TabWidget"
                    info.isSelected = selected == i
                    val n = badges[i].text?.toString()
                    info.contentDescription = if (badges[i].visibility == View.VISIBLE && !n.isNullOrEmpty())
                        Fmt.plural(ctx, R.plurals.cl_nav_badge_a11y, n.toIntOrNull() ?: 0, labels[i], n.toIntOrNull() ?: 0)
                        else labels[i]
                    info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, i, 1, false, selected == i)
                }
            }
        }
        select(sel)
    }

    fun select(i: Int) {
        selected = i
        val ctx = context
        items.forEachIndexed { j, (_, iv, tv) ->
            val on = j == i
            pills[j].background = if (on) Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_soft), 16f) else null
            iv.setImageDrawable(Ui.icon(ctx, icons[j], if (on) R.color.cl_accent_text else R.color.cl_muted))
            tv.setTextColor(Ui.color(ctx, if (on) R.color.cl_text else R.color.cl_muted))
            tv.typeface = Ui.font(if (on) 600 else 500)
        }
    }

    /** null / 0 hides the badge. */
    fun badge(i: Int, n: Int?) {
        val b = badges.getOrNull(i) ?: return
        if (n == null || n <= 0) { b.visibility = View.GONE; b.text = null }
        else { b.text = if (n > 99) "99+" else n.toString(); b.visibility = View.VISIBLE }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(1, items.size, false,
            AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE)
    }
}

/**
 * Extended FAB (mock .fab: 58dp, 20r, accent, plus 2.4 stroke + 15sp/700 label, shadow). [setExtended] collapses it
 * to a 58dp square on scroll-down and expands on scroll-up (animated width).
 */
class Fab(ctx: Context, label: CharSequence, icon: Int) : LinearLayout(ctx) {
    private val labelV = Ui.text(ctx, label, Type.Style(15f, 700), R.color.cl_on_accent).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END } // 1.0 P-1: ellipsize (never cut) at 2.0×; TalkBack = contentDescription
    private var extended = true
    private var anim: ValueAnimator? = null
    private var fullW = 0

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = Ui.ripple(ctx, Ui.round(ctx, Ui.color(ctx, R.color.cl_accent), 20f), 20f, true)
        elevation = Ui.dpF(ctx, 6f)
        outlineAmbientShadowColor = Ui.color(ctx, R.color.cl_shadow); outlineSpotShadowColor = Ui.color(ctx, R.color.cl_shadow)
        minimumHeight = dp(ctx, 58)
        Ui.pad(this, 17, 0, 20, 0)
        addView(Ui.image(ctx, icon, R.color.cl_on_accent, 24), lp(dp(ctx, 24), dp(ctx, 24)))
        addView(labelV, lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0))
        isClickable = true; isFocusable = true
        contentDescription = label
        clipToOutline = true
    }

    fun setExtended(on: Boolean) {
        if (on == extended) return
        extended = on
        if (fullW == 0) fullW = width
        val from = width; val small = dp(context, 58)
        val to = if (on) fullW.coerceAtLeast(small) else small
        anim?.cancel()
        if (on) labelV.visibility = View.VISIBLE
        anim = ValueAnimator.ofInt(from, to).apply {
            duration = Motion.STD; interpolator = Motion.standard
            addUpdateListener { layoutParams.width = it.animatedValue as Int; requestLayout() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (!extended) labelV.visibility = View.GONE
                    layoutParams.width = if (extended) WRAP else small; requestLayout()
                }
            })
            start()
        }
        Ui.pad(this, if (on) 17 else 17, 0, if (on) 20 else 17, 0)
        labelV.animate().alpha(if (on) 1f else 0f).setDuration(Motion.FAST).start()
    }
}

/** Top app bar (mock .appbar: 56dp, 8dp padding, 44dp icon buttons, title 17sp/650 + optional 12.5sp sub-line). */
class AppBar(ctx: Context, dark: Boolean = false) : LinearLayout(ctx) {
    val titleV: TextView = Ui.text(ctx, null, Type.TITLE, if (dark) R.color.cl_ws_text else R.color.cl_text)
    val subV: TextView = Ui.text(ctx, null, Type.CAPTION, if (dark) R.color.cl_ws_muted else R.color.cl_muted)
    val actions: LinearLayout = Ui.hbox(ctx)
    private var nav: View? = null
    private val texts = Ui.vbox(ctx)

    /**
     * 1.0 fix45 (header audit): at a large text size a title one line would cut (「Open-source licen…」,
     * 「System jour…」 at 2.0×, 360 dp) takes 2 lines when they break only between words ([HeaderRules.titleLines]); else it
     * stays 1 line + ellipsis as before. false = always 1 line (the Workspace bar: a host name, with its own sub-line rules).
     */
    var titleWrap = true
        set(v) { field = v; wrapKey = null; if (!v && titleV.maxLines != 1) titleV.maxLines = 1 }
    /** The (width, title, nav, actions) the title's line count was decided for; re-decided only when it changes (no loop). */
    private var wrapKey: String? = null
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ctx, 56)
        Ui.pad(this, 4, 4, 4, 4)
        Ui.oneLine(titleV); Ui.oneLine(subV)
        // fix45: a 2-line title breaks where the check measured (simple breaks, no hyphens).
        titleV.breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        titleV.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        titleV.isAccessibilityHeading = true
        subV.visibility = View.GONE
        texts.addView(titleV); texts.addView(subV)
        addView(texts, lp(0, WRAP, 1f).m(ctx, 12, 0, 4, 0))
        addView(actions, lp(WRAP, WRAP))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (titleWrap && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val key = buildString {
                append(MeasureSpec.getSize(widthMeasureSpec)).append('|').append(titleV.text).append('|').append(nav != null).append('|')
                for (i in 0 until actions.childCount) append(if (actions.getChildAt(i).visibility == View.GONE) '0' else '1')
            }
            if (key != wrapKey) {
                wrapKey = key
                titleLines(1)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val t: CharSequence = titleV.text ?: ""
                val room = texts.measuredWidth - titleV.compoundPaddingLeft - titleV.compoundPaddingRight
                val cut = HeaderRules.cut(titleV.paint.measureText(t, 0, t.length), room.toFloat())
                if (HeaderRules.titleLines(cut, cut && twoLinesWordBreaks(t, room)) == 1) return
                titleLines(2)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun titleLines(n: Int) { if (titleV.maxLines != n) titleV.maxLines = n }

    /** [t] in [w] px takes ≤ 2 lines that break only between words ([FitRules.wordBreaksOnly]; a CJK run is one word). */
    private fun twoLinesWordBreaks(t: CharSequence, w: Int): Boolean {
        if (w <= 0 || t.isEmpty()) return false
        val sl = android.text.StaticLayout.Builder.obtain(t, 0, t.length, titleV.paint, w).setIncludePad(false)
            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE).build()
        if (sl.lineCount > 2) return false
        return FitRules.wordBreaksOnly(t, IntArray(sl.lineCount) { sl.getLineEnd(it) })
    }
    fun nav(icon: Int, label: CharSequence, colorId: Int = R.color.cl_text, onClick: () -> Unit): AppBar {
        nav?.let { removeView(it) }
        val b = Controls.iconButton(context, icon, label, colorId) { onClick() }
        nav = b; addView(b, 0)
        (texts.layoutParams as LayoutParams).marginStart = dp(context, 4)
        return this
    }
    fun title(s: CharSequence?, sub: CharSequence? = null): AppBar {
        titleV.text = s
        subV.text = sub; subV.visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE
        return this
    }
    fun action(v: View): AppBar { actions.addView(v); return this }
}

/** Large-title header (mock .bighead: 31sp/700 h1 + 13.5sp muted sub, trailing icon buttons). */
class BigHeader(ctx: Context, title: CharSequence) : LinearLayout(ctx) {
    val titleV: TextView = Ui.text(ctx, title, Type.DISPLAY)
    val subV: TextView = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted)
    val actions: LinearLayout = Ui.hbox(ctx)
    private val col = Ui.vbox(ctx)
    /** 1.0 fix45 (N-3): the line under the sub-line that [stackable] actions move to when they don't fit beside the title. */
    private val below: LinearLayout = Ui.hbox(ctx)
    /** Each stackable action with its index in [actions] (where it goes back to). */
    private val stackables = ArrayList<Pair<View, Int>>()
    /** 1.0 fix46: each stackable's own start padding (0 while stacked, so its label lines up with the title; UX43-6). */
    private val padStarts = ArrayList<Int>()
    private var stacked = false
    /** The (width, title, sub-line, which stackables show) the layout was decided for; re-decided only when it changes. */
    private var stackKey: String? = null
    init {
        orientation = HORIZONTAL; gravity = Gravity.BOTTOM
        Ui.pad(this, 22, 14, 10, 8)
        titleV.isAccessibilityHeading = true
        Ui.oneLine(titleV)
        col.addView(titleV)
        col.addView(subV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        subV.visibility = View.GONE
        col.addView(below, lp(WRAP, WRAP).m(ctx, 0, 2, 0, 0))
        below.visibility = View.GONE
        addView(col, lp(0, WRAP, 1f))
        addView(actions, lp(WRAP, WRAP))
    }
    fun sub(s: CharSequence?) {
        subV.text = s; subV.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (stackables.isNotEmpty()) requestLayout() // fix45: a new sub-line may change the stacking
    }

    /**
     * 1.0 fix45 (dev-emu-vc42 N-3): adds [v] to the trailing actions. When, beside the actions, the title would be cut or a
     * word of the sub-line wouldn't fit whole ([HeaderRules.stackActions]; 「Ses…」 and 「2 ses / sions / open」 at 2.0×, 360 dp),
     * the stackable actions move onto their own line under the sub-line (start of the text column) — the same views, so the
     * label, colour, ≥ 48 dp target and click (e.g. a confirm) stay. Other actions (Settings) stay at the end.
     */
    fun stackable(v: View) { stackables.add(v to actions.childCount); padStarts.add(v.paddingStart); actions.addView(v) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (stackables.isNotEmpty() && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val subOn = subV.visibility == View.VISIBLE
            val key = buildString {
                append(MeasureSpec.getSize(widthMeasureSpec)).append('|').append(titleV.text).append('|').append(if (subOn) subV.text else "").append('|')
                for ((v, _) in stackables) append(if (v.visibility == View.GONE) '0' else '1')
            }
            if (key != stackKey) {
                stackKey = key
                // 1.0 fix46 (review-ux-vc43 UX43-6): decide in the CURRENT arrangement, by arithmetic — the side-by-side room
                // is the column minus the stacked actions' widths (HeaderRules.sideRoom) — and re-parent only when the decision
                // flips. The old side-by-side trial moved 「Disconnect all」 out and back on every session-count change, which
                // dropped its keyboard / TalkBack focus.
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val t: CharSequence = titleV.text ?: ""
                val sub: CharSequence = if (subOn) subV.text ?: "" else ""
                val colRoom = (col.measuredWidth - titleV.compoundPaddingLeft - titleV.compoundPaddingRight).toFloat()
                var shownPx = 0f
                if (stacked) stackables.forEachIndexed { i, (v, _) -> if (v.visibility != View.GONE) shownPx += sideWidth(v, padStarts[i]) }
                val p = subV.paint
                val want = HeaderRules.stackActions(stackables.any { it.first.visibility != View.GONE },
                    HeaderRules.sideRoom(colRoom, stacked, shownPx),
                    titleV.paint.measureText(t, 0, t.length), HeaderRules.words(sub).map { p.measureText(it) })
                if (want != stacked) arrange(want)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** [v]'s width beside the title (its own start padding back), measured without the column's limit. */
    private fun sideWidth(v: View, padStart: Int): Float {
        val u = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(u, u)
        return maxOf(v.minimumWidth, v.measuredWidth + padStart - v.paddingStart).toFloat()
    }

    private fun arrange(stack: Boolean) {
        if (stack == stacked) return
        stacked = stack
        stackables.forEachIndexed { k, (v, i) ->
            (v.parent as? ViewGroup)?.removeView(v)
            v.setPaddingRelative(if (stack) 0 else padStarts[k], v.paddingTop, v.paddingEnd, v.paddingBottom)
            if (stack) below.addView(v) else actions.addView(v, minOf(i, actions.childCount))
        }
        below.visibility = if (stack) View.VISIBLE else View.GONE
    }
}

/**
 * Empty state: tile with a glyph, title, body, optional primary + secondary action and an optional "tip" card
 * (e.g. the quick-connect lesson). Centered, max 380dp wide. Full-screen hosts add [scrollable] instead of the state
 * itself, so a long body + buttons + [extra] scroll rather than clip (review-ux-0.5 S2).
 */
class EmptyState(ctx: Context) : LinearLayout(ctx) {
    val tileBox = FrameLayout(ctx)
    val titleV: TextView = Ui.text(ctx, null, Type.HEADLINE).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true }
    val bodyV: TextView = Ui.text(ctx, null, Type.BODY, R.color.cl_muted).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }
    val actionsBox: LinearLayout = Ui.vbox(ctx)
    val extra: LinearLayout = Ui.vbox(ctx)
    /** The fill-viewport scroller from [scrollable]; it shows and hides with this state. */
    private var host: ScrollView? = null
    init {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        Ui.pad(this, 28, 28, 28, 28)
        addView(tileBox, lp(WRAP, WRAP))
        addView(titleV, lp(MATCH, WRAP).m(ctx, 0, 18, 0, 0))
        addView(bodyV, lp(MATCH, WRAP).m(ctx, 0, 8, 0, 0))
        addView(actionsBox, lp(MATCH, WRAP).m(ctx, 0, 20, 0, 0))
        addView(extra, lp(MATCH, WRAP).m(ctx, 0, 12, 0, 0))
    }
    fun set(icon: Int, title: CharSequence, body: CharSequence?, fg: Int = R.color.cl_accent_text, bg: Int = R.color.cl_accent_soft): EmptyState {
        tileBox.removeAllViews()
        tileBox.addView(Controls.tile(context, icon, fg, bg, 72, 24f, 34))
        titleV.text = title
        bodyV.text = body; bodyV.visibility = if (body == null) View.GONE else View.VISIBLE
        host?.scrollTo(0, 0) // a new state starts at its top
        return this
    }
    fun action(v: View): EmptyState { actionsBox.addView(v, lp(MATCH, WRAP).m(context, 0, 0, 0, 10)); return this }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        host?.let { it.visibility = visibility; coverSiblings(visibility == View.VISIBLE) }
    }

    /** a11y siblings this state covers, with the importantForAccessibility each had before. */
    private val covered = HashMap<View, Int>()
    /** covered siblings this state turned INVISIBLE (they were VISIBLE). */
    private val hidden = HashSet<View>()

    /**
     * dev-emu-vc32c lead: a full-screen state hides the list under it from the eye, so it hides it from TalkBack too
     * (e.g. Git's read-only banner, Status/History and "Hide untracked" under the S-1 card); restored when it hides.
     * dev-emu-vc33: importance alone leaves those views in trees fetched with "include not-important views" (the
     * emulator dump listed them under the S-1 card). The opaque state already covers them, so they also go INVISIBLE —
     * nothing changes on screen, and no accessibility tree can reach them. On restore, only views still INVISIBLE come
     * back; one the screen hid (GONE) or showed meanwhile keeps that state.
     */
    private fun coverSiblings(on: Boolean) {
        val sv = host ?: return
        val p = sv.parent as? ViewGroup ?: return
        if (on) {
            for (i in 0 until p.childCount) {
                val c = p.getChildAt(i)
                if (c === sv || covered.containsKey(c)) continue
                covered[c] = c.importantForAccessibility
                c.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (c.visibility == View.VISIBLE) { c.visibility = View.INVISIBLE; hidden.add(c) }
            }
        } else {
            for ((c, was) in covered) c.importantForAccessibility = was
            for (c in hidden) if (c.visibility == View.INVISIBLE) c.visibility = View.VISIBLE
            covered.clear(); hidden.clear()
        }
    }

    /**
     * Wraps this state in a fill-viewport ScrollView (same [bgColor] behind it, so the list under a wide-screen state
     * never shows) and returns the scroller for the caller to add in place of the state. Keep toggling the state's own
     * visibility; the scroller follows it, so a hidden state never takes touches from the list beneath.
     */
    fun scrollable(bgColor: Int = R.color.cl_bg): ScrollView {
        val sv = ScrollView(context).apply { isFillViewport = true; setBackgroundColor(Ui.color(context, bgColor)) }
        sv.addView(this, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
        host = sv
        sv.visibility = visibility
        // 1.0 (kit10, sec-vc34 NIT 1): the state draws and takes touches above every sibling, even one with its own
        // elevation that the screen re-shows while the state is up (Logs pill 4 dp, Find sticky header 2 dp): children are
        // drawn and hit-tested in Z order, so 8 dp beats them; no outline = no shadow from the lift.
        sv.translationZ = Ui.dpF(context, 8f)
        sv.outlineProvider = null
        sv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                coverSiblings(visibility == View.VISIBLE)
                v.viewTreeObserver.addOnGlobalLayoutListener(recover)
            }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalLayoutListener(recover) }
        })
        return sv
    }

    /**
     * 1.0 (kit10, sec-vc34 NIT 1): while the state is up, a sibling the screen shows again (or adds) after the cover went on
     * is covered too on the next layout — INVISIBLE + hidden from TalkBack like the others, and restored with them. Only
     * acts when something changed, and INVISIBLE doesn't request a layout, so this can't loop.
     */
    private val recover = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        val sv = host ?: return@OnGlobalLayoutListener
        if (visibility != View.VISIBLE || sv.visibility != View.VISIBLE) return@OnGlobalLayoutListener
        val p = sv.parent as? ViewGroup ?: return@OnGlobalLayoutListener
        for (i in 0 until p.childCount) {
            val c = p.getChildAt(i)
            if (c === sv) continue
            if (!covered.containsKey(c)) {
                covered[c] = c.importantForAccessibility
                c.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            if (c.visibility == View.VISIBLE) { c.visibility = View.INVISIBLE; hidden.add(c) }
        }
    }

    /** 1.0 (kit10, review-ux-0.5 N16): a body longer than [CENTRED_MAX_LINES] lines reads left-aligned (start), not centred. */
    private var bodyStart = false

    override fun onMeasure(w: Int, h: Int) {
        val max = dp(context, 380)
        val ws = if (MeasureSpec.getSize(w) > max) MeasureSpec.makeMeasureSpec(max, MeasureSpec.getMode(w)) else w
        super.onMeasure(ws, h)
        // N16: decide from the line count at the measured width. Re-aligning keeps the same width, so the text re-flows
        // into the same lines and the measured size stays valid (no second pass needed).
        val lines = if (bodyV.visibility == View.VISIBLE) bodyV.lineCount else 0
        val start = com.lulabs.consolu.ui.common.KitRules.emptyBodyStart(lines)
        if (start != bodyStart) {
            bodyStart = start
            bodyV.gravity = if (start) Gravity.START or Gravity.TOP else Gravity.CENTER
        }
    }

    companion object {
        /** review-ux-0.5 N16: up to this many body lines stay centred; more read left-aligned. */
        const val CENTRED_MAX_LINES = com.lulabs.consolu.ui.common.KitRules.CENTRED_MAX_LINES
    }
}

/**
 * Swipe-to-act row wrapper (Hosts: swipe right = connect, left = edit; Sessions: swipe = close). The child slides over
 * a coloured action layer that shows the action's icon + label; crossing 30% of the width (or a fling) fires it with a
 * threshold haptic. Vertical scrolls win until horizontal intent is clear. Discoverability: actions are also in the
 * overflow / long-press menu and TalkBack custom actions; [peek] nudges the row once to teach the gesture.
 */
@SuppressLint("ViewConstructor")
class SwipeRow(ctx: Context, val child: View) : FrameLayout(ctx) {
    class Action(val icon: Int, val label: CharSequence, val fg: Int, val bg: Int, val run: () -> Unit)
    var right: Action? = null   // revealed when dragging to the right
        set(v) { field = v; buildLayers() }
    var left: Action? = null    // revealed when dragging to the left
        set(v) { field = v; buildLayers() }
    var radiusDp = 0f
    private val under = FrameLayout(ctx)
    private val startLayer = Ui.hbox(ctx)
    private val endLayer = Ui.hbox(ctx)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f; private var downY = 0f
    private var dragging = false
    private var armed = false
    /** rev-vc57b SHOULD-1: a swipe's fire animation is in flight (its end action runs the chosen action). */
    private var firing = false
    /** 1.2.11 rev-vc57c NIT-2: when [firing] went on (uptime ms), for [SwipeMath.dragBlocked]'s safety valve. */
    private var firingSince = 0L
    /** 1.2.13 (C46-B, rev-vc58 NIT-2): uptime ms until which the settle after a fire refuses a new drag. */
    private var settleBlockUntil = 0L
    /** 1.2.11 rev-vc57c NIT-1: the row's offset when this drag took over a running peek (fling distance base). */
    private var takeoverDx = 0f
    /** rev-vc57b SHOULD-1: called when a finger drag starts on this row (Hosts drops its pending nudge for it). */
    var onSwipeStart: (() -> Unit)? = null
    private var vt: android.view.VelocityTracker? = null

    init {
        addView(under, Ui.flp(MATCH, MATCH))
        under.addView(startLayer, Ui.flp(MATCH, MATCH))
        under.addView(endLayer, Ui.flp(MATCH, MATCH))
        under.visibility = View.INVISIBLE
        Ui.quiet(under)
        addView(child, Ui.flp(MATCH, WRAP))
    }

    override fun onMeasure(w: Int, h: Int) {
        // Size to the child; the action layer matches it.
        measureChild(child, w, h)
        val cw = MeasureSpec.getSize(w); val ch = child.measuredHeight
        under.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
        setMeasuredDimension(cw, ch)
    }

    private fun buildLayers() {
        val ctx = context
        fun fill(layer: LinearLayout, a: Action?, start: Boolean) {
            layer.removeAllViews()
            if (a == null) { layer.background = null; return }
            layer.background = Ui.round(ctx, Ui.color(ctx, a.bg), radiusDp)
            layer.gravity = Gravity.CENTER_VERTICAL or if (start) Gravity.START else Gravity.END
            Ui.pad(layer, 22, 0, 22, 0)
            val iv = Ui.image(ctx, a.icon, a.fg, 22)
            val tv = Ui.text(ctx, a.label, Type.BUTTON_SM, a.fg)
            if (start) { layer.addView(iv, lp(dp(ctx, 22), dp(ctx, 22))); layer.addView(tv, lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0)) }
            else { layer.addView(tv, lp(WRAP, WRAP).m(ctx, 0, 0, 8, 0)); layer.addView(iv, lp(dp(ctx, 22), dp(ctx, 22))) }
        }
        fill(startLayer, right, true)
        fill(endLayer, left, false)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false; armed = false; takeoverDx = 0f
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e) }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                // 1.2.11 rev-vc57c NIT-2: no new drag while this row's swipe is still firing (its end action runs the
                // first swipe's connect / edit; a re-grab released un-armed would settle() over it and drop it).
                if (!SwipeMath.dragBlocked(firing, firingSince, android.os.SystemClock.uptimeMillis(), FIRING_STALE_MS) &&
                    // 1.2.13 (C46-B, rev-vc58 NIT-2): nor during the settle after a fire.
                    !SwipeMath.settleBlocked(settleBlockUntil, android.os.SystemClock.uptimeMillis(), SETTLE_BLOCK_MS) &&
                    Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.6f &&
                    ((dx > 0 && right != null) || (dx < 0 && left != null))) {
                    dragging = true; parent?.requestDisallowInterceptTouchEvent(true)
                    // fix66 + rev-vc57 SHOULD-1: the finger takes over from a peek — its queued steps go AND a running peek
                    // animation is stopped (listener nulled + cancelled, so it can't fight the finger or queue a settle
                    // mid-drag); a later detach then can't cancel this swipe's fire.
                    val stoppedPeek = gate.onDragStart()
                    // rev-vc57b SHOULD-1: the list's pending nudge for this row is dropped too (the swipe = tip learned).
                    onSwipeStart?.invoke()
                    child.isPressed = false; child.cancelLongPress()
                    // rev-vc57b NIT-1: a drag that stopped a peek carries the row's offset (no snap back under the finger).
                    downX = SwipeMath.dragDownX(e.x, if (dx > 0) 1f else -1f, stoppedPeek, child.translationX)
                    // 1.2.11 rev-vc57c NIT-1: the fling distance counts from here, not from the carried peek offset.
                    takeoverDx = SwipeMath.takeoverDx(stoppedPeek, child.translationX)
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(e)
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                var dx = e.x - downX
                if (right == null) dx = Math.min(0f, dx)
                if (left == null) dx = Math.max(0f, dx)
                setOffset(dx)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                val dx = child.translationX
                // 1.2.11 rev-vc57c NIT-1: fling travel measured from the takeover point (0 for an ordinary drag).
                val fling = SwipeMath.flingFires(Math.abs(vx) > dp(context, 1100), vx, dx, takeoverDx, width)
                val fire = e.actionMasked == MotionEvent.ACTION_UP && (armed || fling)
                val a = if (dx > 0) right else left
                dragging = false
                if (fire && a != null) {
                    Haptics.confirm(this)
                    firing = true // rev-vc57b SHOULD-1: no nudge may start (and replace this animation) until it ends
                    firingSince = android.os.SystemClock.uptimeMillis() // rev-vc57c NIT-2: nor a new drag (dragBlocked)
                    child.animate().translationX(Math.signum(dx) * width * 0.4f).setDuration(Motion.FAST).withEndAction {
                        firing = false
                        a.run()
                        settleBlockUntil = android.os.SystemClock.uptimeMillis() + SETTLE_BLOCK_MS // 1.2.13 NIT-2
                        settle()
                    }.start()
                } else settle()
            }
        }
        return true
    }

    /**
     * 1.2.10 fix66 (test phone vc56 crash "Cannot set 'scaleX' to Float.NaN"): every value written to a view goes through
     * [SwipeMath], which stays finite for width 0 (a row attached but not laid out yet) and for a NaN / ±Infinity dx.
     * Before, `abs(dx) / (width * 0.30f)` was 0/0 = NaN there and coerceIn kept the NaN.
     */
    private fun setOffset(rawDx: Float) {
        val dx = SwipeMath.safeOffset(rawDx)
        child.translationX = dx
        under.visibility = if (dx == 0f) View.INVISIBLE else View.VISIBLE
        startLayer.visibility = if (dx > 0) View.VISIBLE else View.INVISIBLE
        endLayer.visibility = if (dx < 0) View.VISIBLE else View.INVISIBLE
        val nowArmed = SwipeMath.armed(dx, width)
        if (nowArmed != armed) { armed = nowArmed; if (armed) Haptics.threshold(this) }
        val layer = if (dx > 0) startLayer else endLayer
        val p = SwipeMath.progress(dx, width)
        val a = SwipeMath.iconAlpha(p); val s = SwipeMath.iconScale(p)
        for (i in 0 until layer.childCount) { val c = layer.getChildAt(i); c.alpha = a; c.scaleX = s; c.scaleY = s }
    }

    private fun settle(after: (() -> Unit)? = null) {
        child.animate().translationX(0f).setDuration(Motion.STD).setInterpolator(Motion.decel)
            .setUpdateListener { setOffset(child.translationX) }
            .withEndAction { setOffset(0f); child.animate().setUpdateListener(null); after?.invoke() }.start()
    }

    /** fix66: the peek's queued steps, held so a detach can cancel them (they used to run on a row that had left). */
    private var peekStart: Runnable? = null
    private var peekSettle: Runnable? = null

    /** rev-vc57 SHOULD-1 + NIT-1: the peek's state (queued → slide → hold → settle) as a pure, JVM-tested [PeekGate]. */
    private val gate = PeekGate(object : PeekGate.Ops {
        override fun removeQueued() {
            peekStart?.let { removeCallbacks(it) }; peekStart = null
            peekSettle?.let { removeCallbacks(it) }; peekSettle = null
        }
        override fun stopAnimation() {
            child.animate().setUpdateListener(null)
            child.animate().cancel()
        }
        override fun rest() { setOffset(0f) }
    })

    /**
     * One gentle nudge to teach the gesture (first run of a list). fix66: returns false (and does nothing) unless the row
     * is attached and laid out with a real width ([SwipeMath.canPeek]) — checked now and again when the queued step
     * runs; the caller may try again on its next render. "Laid out" is height > 0 (not View's laid-out getter: its method name
     * would put a release gate's literal-name word into the dex). rev-vc57 NIT-1: [onInterrupted] runs once if the
     * nudge is cut short by a detach / list rebuild or skipped by its queued step, so the caller can try again.
     */
    fun peek(onInterrupted: (() -> Unit)? = null): Boolean {
        if (right == null || Motion.reduced(this)) return true // nothing to teach here; don't retry
        if (!SwipeMath.canPeek(isAttachedToWindow, height > 0, width)) return false
        // rev-vc57b SHOULD-1: a row being swiped / firing / not at rest has just been swiped — tip learned, no nudge.
        if (!SwipeMath.rowAtRest(dragging, firing, child.translationX)) return true
        gate.begin(onInterrupted) // cancels an earlier peek first
        val start = Runnable {
            peekStart = null
            // the finger is on the row, or a swipe's fire animation is in flight: no nudge (it would drop the action)
            if (!SwipeMath.rowAtRest(dragging, firing, child.translationX)) { gate.finished(); return@Runnable }
            if (!SwipeMath.canPeek(isAttachedToWindow, height > 0, width)) { gate.skipped(); return@Runnable }
            gate.started()
            child.animate().translationX(dp(context, 56).toFloat()).setDuration(Motion.EMPH).setInterpolator(Motion.decel)
                .setUpdateListener { setOffset(child.translationX) }
                .withEndAction {
                    val s = Runnable { peekSettle = null; settle { gate.finished() } }
                    peekSettle = s
                    postDelayed(s, 380)
                }.start()
        }
        peekStart = start
        post(start)
        return true
    }

    /** fix66: drop any queued peek step and stop a running peek, leaving the row at rest. Touch drags/fires untouched. */
    fun cancelPeek() {
        gate.cancel()
    }

    /**
     * fix66: a row leaving the window (the list is rebuilt on every store / session / language change) cancels its peek
     * here, while removeCallbacks can still reach the window's handler (attachInfo is cleared after this call). A
     * swipe's fire animation is NOT cancelled: its end action runs the chosen action (connect / edit).
     */
    override fun onDetachedFromWindow() {
        cancelPeek()
        super.onDetachedFromWindow()
    }

    private companion object {
        /** rev-vc57c NIT-2: a fire flag older than its 120 ms animation + 400 ms no longer blocks a drag (safety valve). */
        const val FIRING_STALE_MS = Motion.FAST + 400L
        /** 1.2.13 NIT-2: the settle after a fire (Motion.STD) + one frame-ish margin; time-based, so never stuck. */
        const val SETTLE_BLOCK_MS = Motion.STD + 40L
    }
}

/** Simple vertical progress/indeterminate spinner (framework ProgressBar, tinted). */
fun spinner(ctx: Context, sizeDp: Int = 20, colorId: Int = R.color.cl_accent_text): android.widget.ProgressBar =
    android.widget.ProgressBar(ctx).apply {
        isIndeterminate = true
        indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.color(ctx, colorId))
        layoutParams = ViewGroup.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
        Ui.quiet(this)
    }


