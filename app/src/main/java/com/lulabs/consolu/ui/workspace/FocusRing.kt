package com.lulabs.consolu.ui.workspace

import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.lulabs.consolu.ui.kit.Ui.dp

/**
 * Lu Labs (Consolu) F4-NIT-7: the keyboard focus ring of the workspace's chrome mode (Ctrl+Tab out of the terminal, see
 * term/KeyRouting). A 2 dp rounded outline drawn on [root]'s overlay around whichever view holds focus, so it works the
 * same for app bar buttons, session chips, suggestion chips and the custom-drawn key-bar keys (none of which draw a
 * strong focused state of their own: the ripple tint is at most 1.49:1, cl_ws_ripple #26FFFFFF on ws_bg; the keys draw none). It follows focus moves, scrolling and layout
 * on every frame while shown, and is gone (overlay + listener removed) when hidden.
 *
 * [colorFor] picks the colour per focused view (the ws chrome vs the terminal screen's own light / dark chrome); every
 * colour used is >= 5:1 on its background (ratios in WorkspaceActivity.ringColor and TermTheme.focusRing).
 *
 * RC4-02 (fix5): the ring also shows while a keyboard works a state card (ended / failed / connecting). [outsetFor] puts
 * it that many px OUTSIDE the view (card buttons: 4 dp, so the 2 dp ring has a 2 dp gap of card colour between it and a
 * filled primary of the same colour) with a pill radius; [skip] = no ring on that view (the terminal itself, which
 * parks focus under a card).
 */
internal class FocusRing(private val root: ViewGroup, private val colorFor: (View) -> Int,
                         private val outsetFor: (View) -> Int = { 0 }, private val skip: (View) -> Boolean = { false }) {

    private val ring = GradientDrawable().apply { setColor(0) }
    private val strokePx = dp(root.context, 2)
    private val bounds = Rect()
    private var color = 0
    private var radius = -1f
    private val maxRadiusPx = dp(root.context, 14).toFloat()
    private val cardPillPx = dp(root.context, 26)
    private var showing = false
    private val preDraw = ViewTreeObserver.OnPreDrawListener { update(); true }

    val isShowing: Boolean get() = showing

    fun show() {
        if (showing) return
        showing = true
        root.overlay.add(ring)
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
        update()
    }

    fun hide() {
        if (!showing) return
        showing = false
        root.viewTreeObserver.removeOnPreDrawListener(preDraw)
        root.overlay.remove(ring)
    }

    /** Re-place the ring on the focused view (called before every frame while shown). */
    fun update() {
        if (!showing) return
        val f = root.findFocus()
        val r = Rect()
        if (f != null && f !== root && f.isShown && f.width > 0 && f.height > 0 && !skip(f)) {
            f.getDrawingRect(r)
            try {
                root.offsetDescendantRectToMyCoords(f, r)
            } catch (e: IllegalArgumentException) {
                r.setEmpty() // not (or no longer) a descendant
            }
            val out = outsetFor(f)
            if (out > 0 && !r.isEmpty) r.inset(-out, -out)
            val c = colorFor(f)
            if (c != color) {
                color = c
                ring.setStroke(strokePx, c)
            }
            // Pill-ish for chips and keys, a soft square for wide targets. Set only on change: every setter invalidates,
            // and an invalidate per frame would keep the window redrawing for as long as the ring shows.
            // Outset (card buttons): the pill's own 26 dp corner (Controls.pill) grown by the outset, so the ring follows it.
            val rad = if (out > 0) minOf(r.height() / 2f, (cardPillPx + out).toFloat()) else minOf(r.height() / 2f, maxRadiusPx)
            if (rad != radius) {
                radius = rad
                ring.cornerRadius = rad
            }
        }
        if (r != bounds) {
            bounds.set(r)
            ring.bounds = r
            ring.invalidateSelf()
        }
    }
}
