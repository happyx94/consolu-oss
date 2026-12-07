package com.termux.view;

/**
 * Lu Labs (Consolu) RC3-07: row arithmetic for a card that covers the bottom of the terminal view (the ended / failed
 * session card). Pure Java (no Android types) so the JVM suite tests it.
 */
public final class OverlayRows {

    private OverlayRows() {
    }

    /**
     * Rows the view must scroll past its last screen row so that row is fully visible above an overlay covering the
     * bottom {@code obscuredPx} of a {@code viewHeight} view. TerminalRenderer draws row i (0-based from the view top)
     * down to {@code fontAscent + (i + 2) * lineSpacing} ({@code fontAscent} is negative), so
     * {@code V = floor((viewHeight - obscuredPx - fontAscent) / lineSpacing) - 1} rows are fully visible; the answer is
     * {@code rows - V}, kept in [0, rows - 1] (at least one row always shows).
     */
    public static int extraRowsFor(int viewHeight, int obscuredPx, int lineSpacing, int fontAscent, int rows) {
        if (obscuredPx <= 0 || lineSpacing <= 0 || rows <= 1) return 0;
        int visibleBottom = viewHeight - obscuredPx;
        int visible = (int) Math.floor((visibleBottom - fontAscent) / (double) lineSpacing) - 1;
        int extra = rows - Math.max(1, visible);
        return Math.max(0, Math.min(rows - 1, extra));
    }

    /**
     * fix7-ws RC5-05: rows the view actually scrolls past its last screen row under the overlay (its "bottom", the top
     * row it jumps to). Only as many as the output needs: the last row with output ({@code contentBottomRow}, 0-based on
     * the screen; -1 = nothing) lands on the last fully visible row above the overlay, so the last screenful sits right
     * above the card. Output that already fits above the overlay doesn't move (0): blank rows go under the card, and the
     * view never scrolls by itself into the scrollback. At most {@link #extraRowsFor} (the screen's last row above the
     * overlay). RC3-07 lifted by {@link #extraRowsFor} always, so after {@code clear; ...; exit} the few output rows
     * scrolled out above a blank area (device QA RC5, 3/3).
     */
    public static int liftRowsFor(int viewHeight, int obscuredPx, int lineSpacing, int fontAscent, int rows,
                                  int contentBottomRow) {
        int extra = extraRowsFor(viewHeight, obscuredPx, lineSpacing, fontAscent, rows);
        if (extra <= 0) return 0;
        int visible = rows - extra;  // rows fully visible above the overlay, >= 1
        int bottom = Math.max(-1, Math.min(rows - 1, contentBottomRow));
        return Math.max(0, Math.min(extra, bottom - visible + 1));
    }

    /**
     * F4-NIT-8: a long-press at buffer row {@code row} (relative to scroll, as TerminalView.getColumnAndRow(e, true)
     * returns it) lies in the blank overscroll rows that RC3-07's {@code mTopRow > 0} exposes beside / under the ended
     * card ({@code row >= rows}). There is no text there, so no selection may start.
     */
    public static boolean isBlankOverscrollRow(int row, int rows) {
        return row >= rows;
    }

    /** F4-NIT-8: a selection row kept inside the buffer: [-transcriptRows, rows - 1]. */
    public static int clampSelectionRow(int row, int rows, int transcriptRows) {
        return Math.max(-Math.max(0, transcriptRows), Math.min(rows - 1, row));
    }

    /** F4-NIT-8: a selection column kept inside the screen: [0, columns - 1]. */
    public static int clampSelectionColumn(int column, int columns) {
        return Math.max(0, Math.min(columns - 1, column));
    }

    /**
     * Consolu 1.1 fix48 (SEC45-1): the view's top row kept inside what the buffer still holds: [-activeTranscriptRows,
     * maxTopRow] (maxTopRow = 0, or the extra rows under a bottom overlay). A scrollback trim / budget cut can drop the
     * rows a view was scrolled into; drawing from above the oldest row would throw (TerminalBuffer.externalToInternalRow).
     */
    public static int clampTopRow(int topRow, int activeTranscriptRows, int maxTopRow) {
        int min = -Math.max(0, activeTranscriptRows);
        int max = Math.max(min, maxTopRow);
        return Math.max(min, Math.min(max, topRow));
    }

    /**
     * fix48 (SEC45-1): a text selection that starts above the oldest row the buffer still holds lost its text (a trim
     * dropped it): it must end, not be shown on other rows.
     */
    public static boolean selectionLost(int selY1, int activeTranscriptRows) {
        return selY1 < -Math.max(0, activeTranscriptRows);
    }

    /** Rows fully visible in a {@code viewHeight} view (TerminalView.updateSize's formula, for tests). */
    public static int rowsFor(int viewHeight, int lineSpacing, int fontAscent) {
        return Math.max(4, (viewHeight - (lineSpacing + fontAscent)) / lineSpacing);
    }
}
