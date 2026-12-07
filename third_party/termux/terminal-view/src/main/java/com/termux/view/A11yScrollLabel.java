package com.termux.view;

import java.util.Locale;

/**
 * Lu Labs 1.0 (Consolu, term10b; review ux-1.0a UX10-2): the terminal's accessibility text while the view is scrolled
 * back into the scrollback. vc38 kept reporting the live bottom rows after the user scrolled up (the text was only
 * rebuilt on new output), so a screen reader read rows the user wasn't looking at. Now the text is the rows on screen,
 * led by a "Scrolled back N lines" state so the user knows they are not at the live end. Pure Java (JVM-tested).
 */
final class A11yScrollLabel {

    private A11yScrollLabel() {
    }

    /**
     * @param rows         the visible rows (the text a screen reader reads)
     * @param rowsBack     how many rows the view sits above its live bottom ({@code maxTopRow - topRow}); 0 or less = at
     *                     the bottom, the rows are returned unchanged
     * @param oneLine      the label for exactly one row back (e.g. "Scrolled back 1 line"); null = use the format
     * @param manyFormat   the label format for N rows back, one {@code %1$d} (e.g. "Scrolled back %1$d lines"); null = no
     *                     label (the host hasn't set one), the rows are returned unchanged
     * @param join         separator between the label and the rows (the app's a11y join: ", " / 「，」)
     */
    static CharSequence compose(CharSequence rows, int rowsBack, String oneLine, String manyFormat, String join) {
        if (rowsBack <= 0 || manyFormat == null) return rows;
        String label;
        if (rowsBack == 1 && oneLine != null) {
            label = oneLine;
        } else {
            try {
                label = String.format(Locale.ROOT, manyFormat, rowsBack);
            } catch (RuntimeException e) { // a broken translation must never take the terminal's a11y text down
                label = manyFormat;
            }
        }
        if (rows == null || rows.length() == 0) return label;
        return label + (join == null ? ", " : join) + rows;
    }
}
