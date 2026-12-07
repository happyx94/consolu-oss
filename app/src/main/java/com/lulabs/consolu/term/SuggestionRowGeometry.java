package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu 0.5, term05): the pure geometry behind {@link TermSuggestionRow} (no Android types, so it is
 * JVM-tested: test/jvm/term SuggestionRowGeometryTest).
 * <ul>
 *   <li>{@link #fullyShown}: sec-0.4 SN-9 (review-sec-sn7, vc29) — a chip counts as shown only when all of it is on screen
 *       and clear of the row's fading edge on any side that can still scroll; otherwise a long-press only types it
 *       (SN-7).</li>
 *   <li>{@link #startScrollX}: SN-10 (review-sec-vc29) — the scroll position that shows the START of the chip list:
 *       0 in a left-to-right layout, the far right end in a right-to-left one (Arabic / Hebrew / Force RTL), where
 *       {@code scrollTo(0, 0)} showed the END of the list.</li>
 * </ul>
 */
final class SuggestionRowGeometry {

    private SuggestionRowGeometry() {
    }

    /**
     * SN-9: chip with on-screen visible rect [{@code chipLeft}, {@code chipRight}) ({@code chipVisible} false = no part
     * visible) and laid-out width {@code chipWidth}; {@code inScroll} = it sits in the scrolling row, whose visible rect
     * is [{@code rowLeft}, {@code rowRight}) ({@code rowVisible}), with a fading edge of {@code fade} px (0 = none) and
     * {@code canScrollRight} / {@code canScrollLeft} = View.canScrollHorizontally(1 / -1) (physical sides, so the rule
     * holds in RTL too).
     */
    static boolean fullyShown(boolean chipVisible, int chipLeft, int chipRight, int chipWidth, boolean inScroll,
            boolean rowVisible, int rowLeft, int rowRight, int fade, boolean canScrollRight, boolean canScrollLeft) {
        if (!chipVisible || chipRight - chipLeft < chipWidth) return false;
        if (!inScroll) return true;
        if (!rowVisible) return false;
        if (canScrollRight && chipRight > rowRight - fade) return false;
        if (canScrollLeft && chipLeft < rowLeft + fade) return false;
        return true;
    }

    /**
     * SN-10: scrollX that shows the start of content {@code contentWidth} px wide in a viewport {@code viewportWidth}
     * px wide (HorizontalScrollView: the child's width; the view's width less its padding).
     */
    static int startScrollX(boolean rtl, int contentWidth, int viewportWidth) {
        return rtl ? Math.max(0, contentWidth - Math.max(0, viewportWidth)) : 0;
    }
}
