package com.lulabs.consolu.ui.vault

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Lane ui-helper: small building blocks shared by the Vault tab, Settings and Licenses screens. Everything is built on
 * lane ui's kit (ui/kit) and cl_* tokens only; nothing here ever touches a secret value.
 */

/**
 * BUG-05 (lane polish): Consolu's forms hold SSH passwords, Access client secrets, key passphrases and pasted private
 * keys. None of it may reach the system Autofill service ("Save password to Google Password Manager?") or a keyboard's
 * learning — and Autofill's heuristics also misread plain fields (a username typed with the VISIBLE_PASSWORD variation,
 * the port) as a login, so marking only the secret fields is not enough (seen on a Xiaomi 14). Exclude whole forms and
 * drop the Autofill session before a form goes away, so no save sheet can appear.
 */
object SecretShield {
    /** [v] and everything under it is invisible to Autofill (a form root, a sheet body, a window's decor view). */
    fun form(v: View) { v.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS }

    /**
     * One secret input: no Autofill, no hints, no keyboard learning (third-party IMEs such as Sogou honour the flag),
     * and (NIT-D9, lane sec-fix) no copy of its text in the saved instance state, which leaves the process on a
     * recreate (language switch, "Don't keep activities") or process death.
     */
    fun field(e: EditText) {
        e.isSaveEnabled = false
        e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        e.setAutofillHints(*arrayOf<String>())
        e.imeOptions = e.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    /** Ends the current Autofill session without saving (call before finishing / closing a form). */
    fun dropSession(ctx: Context) {
        try { ctx.getSystemService(AutofillManager::class.java)?.cancel() } catch (_: Exception) {}
    }
}

/**
 * Vertical column capped at [maxDp] wide (landscape / tablets / foldables): put it in a ScrollView with
 * `FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_HORIZONTAL)` and it centres itself. At 393 dp it is a plain
 * full-width column.
 */
class MaxWidthColumn(ctx: Context, private val maxDp: Int = 640) : LinearLayout(ctx) {
    init { orientation = VERTICAL }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val max = dp(context, maxDp)
        val ws = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(widthMeasureSpec) > max)
            MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY) else widthMeasureSpec
        super.onMeasure(ws, heightMeasureSpec)
    }

    companion object {
        fun lpInScroll(): FrameLayout.LayoutParams = Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL)
    }
}

/**
 * A list row inside a surface card: leading tile, a one-line title, any number of caption lines (muted / coloured /
 * mono), an optional badge line (badges only ever sit on the card surface: WCAG pairs measured on surface), and an
 * optional trailing view. Min 64 dp tall; the whole row is the touch target. TalkBack reads the row as one item
 * ([describe]) with custom actions, so nested trailing buttons are hidden from accessibility.
 */
class ItemRow(ctx: Context) : LinearLayout(ctx) {
    val titleV: TextView = Ui.oneLine(Ui.text(ctx, null, Type.CARD_TITLE))
    val lines: LinearLayout = Ui.vbox(ctx)
    val badges: LinearLayout = Ui.hbox(ctx)
    private val col = Ui.vbox(ctx)

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        Ui.pad(this, 14, 12, 6, 12)
        minimumHeight = dp(ctx, 64)
        // 1.0 P-1 (settings10): at Text size Large/Largest a long key / identity name gets a second line before it ellipsizes.
        if (ctx.resources.configuration.fontScale > 1.15f) titleV.maxLines = 2
        col.addView(titleV, lp(MATCH, WRAP))
        col.addView(lines, lp(MATCH, WRAP))
        badges.visibility = View.GONE
        col.addView(badges, lp(MATCH, WRAP).m(ctx, 0, 7, 0, 0))
        addView(col, lp(0, WRAP, 1f))
    }

    fun lead(v: View, sizeDp: Int = 40): ItemRow {
        addView(v, 0, lp(dp(context, sizeDp), dp(context, sizeDp)).m(context, 0, 0, 12, 0)); return this
    }

    fun title(s: CharSequence): ItemRow { titleV.text = s; return this }

    fun line(s: CharSequence, colorId: Int = R.color.cl_muted, mono: Boolean = false, maxLines: Int = 1): TextView {
        val tv = if (mono) Ui.monoText(context, s, 12.5f, colorId) else Ui.text(context, s, Type.CAPTION, colorId)
        // 1.0 P-1 (settings10): at Text size Large/Largest (or a large system font) a one-line detail such as
        // "ed25519 · Used by 2 hosts" gets one more line before it ellipsizes (TalkBack always reads the whole row).
        val big = context.resources.configuration.fontScale > 1.15f
        tv.maxLines = if (big && maxLines < Int.MAX_VALUE) maxLines + 1 else maxLines; tv.ellipsize = TextUtils.TruncateAt.END
        if (mono) tv.setLineSpacing(0f, 1.15f)
        lines.addView(tv, lp(MATCH, WRAP).m(context, 0, 3, 0, 0))
        return tv
    }

    fun badge(v: View): ItemRow {
        badges.visibility = View.VISIBLE
        badges.addView(v, lp(WRAP, WRAP).m(context, if (badges.childCount > 0) 6 else 0, 0, 0, 0))
        return this
    }

    fun trail(v: View): ItemRow {
        Ui.quiet(v)
        addView(v, lp(WRAP, WRAP).m(context, 4, 0, 0, 0)); return this
    }

    fun onTap(f: () -> Unit): ItemRow {
        background = Ui.ripple(context, null, 0f)
        isClickable = true; isFocusable = true
        setOnClickListener { f() }
        return this
    }

    fun onLong(f: () -> Unit): ItemRow {
        isLongClickable = true
        setOnLongClickListener { Haptics.longPress(it); f(); true }
        return this
    }

    /** One TalkBack item: title + visible lines + badges, with a click label and custom actions. */
    fun describe(click: CharSequence?, actions: List<Pair<CharSequence, () -> Unit>> = emptyList()): ItemRow {
        val parts = ArrayList<CharSequence>()
        titleV.text?.let { if (it.isNotEmpty()) parts.add(it) }
        for (i in 0 until lines.childCount) (lines.getChildAt(i) as? TextView)?.let { tv ->
            // A line's own description wins (e.g. "Password saved" for the "••••" mask, fix4-rf H-2).
            if (tv.visibility == View.VISIBLE && !tv.text.isNullOrEmpty()) parts.add(tv.contentDescription ?: tv.text)
        }
        for (i in 0 until badges.childCount) (badges.getChildAt(i) as? TextView)?.text?.let { if (it.isNotEmpty()) parts.add(it) }
        // 1.0 P-2 (settings10): one join for TalkBack, 「，」 in zh — including the visible " · " / 「・」 inside a line
        // ("ed25519 · Used by 2 hosts" reads "ed25519, Used by 2 hosts").
        val join = context.getString(R.string.cl_a11y_join)
        val dot = context.getString(R.string.cl_sep) // " · " / 「・」 = vs_dot_pair's separator
        contentDescription = parts.joinToString(join) { p -> p.toString().replace(dot, join) }
        Ui.a11yActions(this, click, if (isLongClickable) actions.firstOrNull()?.first else null, actions)
        return this
    }
}

object VaultUi {
    /**
     * Spoken result of an action that changes state without moving focus (reorder, reset, text-size step).
     * API 36 deprecates announcements in favour of semantics; these few stay because the changed state lives on
     * another view than the one TalkBack is on. Kept in one place so a later swap to live regions is one edit.
     */
    @Suppress("DEPRECATION")
    fun announce(v: View, text: CharSequence) = v.announceForAccessibility(text)

    /** Card of rows with hairline dividers inset past the leading tile. */
    fun cardOf(ctx: Context, rows: List<View>, insetDp: Int = 66): LinearLayout {
        val card = Controls.card(ctx)
        rows.forEachIndexed { i, r ->
            if (i > 0) card.addView(Ui.divider(ctx, insetDp, 0))
            card.addView(r, lp(MATCH, WRAP))
        }
        return card
    }

    /** Section empty state inside a card: small muted tile + one explanatory line, optional call to action below. */
    fun emptyCard(ctx: Context, icon: Int, text: CharSequence, cta: View? = null): LinearLayout {
        val card = Controls.card(ctx)
        val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 14, 14, 16, if (cta != null) 6 else 14)
        row.addView(Controls.tile(ctx, icon, R.color.cl_muted, R.color.cl_surface2, 40, 12f, 20), lp(dp(ctx, 40), dp(ctx, 40)))
        row.addView(Ui.text(ctx, text, Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.25f) },
            lp(0, WRAP, 1f).m(ctx, 12, 0, 0, 0))
        card.addView(row, lp(MATCH, WRAP))
        if (cta != null) card.addView(cta, lp(WRAP, WRAP).m(ctx, 60, 0, 12, 8))
        return card
    }

    /** Section header actions ("Import  Generate"): borderless accent buttons, 48 dp each. */
    fun actions(ctx: Context, vararg buttons: View): LinearLayout = Ui.hbox(ctx).apply {
        for (b in buttons) addView(b, lp(WRAP, WRAP))
    }

    /** Trailing ⋮ (decorative for TalkBack: the row itself carries the actions). */
    fun moreButton(ctx: Context, onClick: () -> Unit): ImageView =
        Controls.iconButton(ctx, R.drawable.ic_cl_more, ctx.getString(R.string.cl_more), R.color.cl_muted) { onClick() }

    /**
     * Copies public, non-secret text (public keys, fingerprints, the install command). Android 13+ shows its own
     * clipboard confirmation, so the in-app "Copied" snack is only shown on API 31/32 (no duplicate feedback).
     */
    fun copy(ctx: Context, stage: Stage, label: CharSequence, text: String, anchor: View?) {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        // Public data: explicitly NOT marked sensitive, so the system preview may show it.
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) }
        cm.setPrimaryClip(clip)
        anchor?.let { Haptics.confirm(it) }
        if (Build.VERSION.SDK_INT < 33) stage.snack(ctx.getString(R.string.cl_copied))
    }

    /** Mono text box on surface2 (install command, key-bar caps). */
    fun monoBox(ctx: Context, text: CharSequence, sp: Float = 12f, maxLines: Int = Int.MAX_VALUE, selectable: Boolean = false): TextView =
        Ui.monoText(ctx, text, sp, R.color.cl_text).apply {
            background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 12f)
            Ui.pad(this, 12, 10, 12, 10)
            setLineSpacing(0f, 1.2f)
            this.maxLines = maxLines
            if (maxLines != Int.MAX_VALUE) ellipsize = TextUtils.TruncateAt.END
            setTextIsSelectable(selectable)
        }

    /** "SHA256:q3J8vQm1…X9wz" — enough to recognise a key at a glance; the full value is in the detail sheet. */
    fun fpShort(ctx: Context, fp: String): String {
        if (fp.length <= 24) return fp
        val head = fp.take(15); val tail = fp.takeLast(4)
        return ctx.getString(R.string.vs_fp_short, head, tail)
    }

    fun dot(ctx: Context, a: CharSequence, b: CharSequence): String = ctx.getString(R.string.vs_dot_pair, a, b)

    fun joinNames(ctx: Context, names: List<String>): String = names.joinToString(ctx.getString(R.string.vs_list_sep))

    /** Read-only label-above-value row for a FieldGroup (mock 02 look) with an optional trailing button. */
    fun infoRow(ctx: Context, label: CharSequence, value: CharSequence, mono: Boolean = false, selectable: Boolean = false,
                trail: View? = null): Pair<LinearLayout, TextView> {
        val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 16, 10, if (trail != null) 4 else 16, 10)
        row.minimumHeight = dp(ctx, 58)
        val col = Ui.vbox(ctx)
        col.addView(Ui.text(ctx, label, Type.LABEL, R.color.cl_muted), lp(MATCH, WRAP))
        val v = if (mono) Ui.monoText(ctx, value, 13f, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }
            else Ui.text(ctx, value, Type.BODY)
        v.setTextIsSelectable(selectable)
        col.addView(v, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        row.addView(col, lp(0, WRAP, 1f))
        if (trail != null) row.addView(trail, lp(WRAP, WRAP).m(ctx, 4, 0, 0, 0))
        return row to v
    }

    /** A 56 dp action row for sheets (same look as ui's Menus rows). */
    fun actionRow(ctx: Context, icon: Int, label: CharSequence, destructive: Boolean = false, onTap: () -> Unit): LinearLayout {
        val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 22, 0, 18, 0)
        row.addView(Ui.image(ctx, icon, if (destructive) R.color.cl_err else R.color.cl_muted, 22), lp(dp(ctx, 22), dp(ctx, 22)))
        row.addView(Ui.text(ctx, label, Type.BODY, if (destructive) R.color.cl_err else R.color.cl_text).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
            lp(0, WRAP, 1f).m(ctx, 18, 0, 8, 0))
        row.minimumHeight = dp(ctx, 56)
        Ui.clickable(row, 0f, neutral = true) { onTap() }
        row.contentDescription = label
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
        return row
    }
}
