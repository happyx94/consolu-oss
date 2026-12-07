package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.termux.view.OverlayRows;

import org.junit.Test;

/**
 * Lu Labs (Consolu) F4-NIT-8: with the ended / failed card docked over the terminal (RC3-07, {@code mTopRow > 0}), the
 * strips beside and under the card are terminal rows past the last screen row. A long-press there must not start an
 * (empty) selection, and a selection start is always clamped inside the buffer. Pure arithmetic of
 * {@link OverlayRows#isBlankOverscrollRow}, {@link OverlayRows#clampSelectionRow},
 * {@link OverlayRows#clampSelectionColumn}, checked against TerminalView.getColumnAndRow's formula.
 */
public class OverlaySelectionTest {

    /** TerminalView.getColumnAndRow(e, true): row = (int) ((y - spacingAndAscent) / spacing) + topRow. */
    private static int rowAt(float y, int spacing, int spacingAndAscent, int topRow) {
        return (int) ((y - spacingAndAscent) / spacing) + topRow;
    }

    @Test
    public void blankRowsArePastTheLastScreenRow() {
        assertFalse(OverlayRows.isBlankOverscrollRow(0, 40));
        assertFalse(OverlayRows.isBlankOverscrollRow(39, 40));
        assertTrue(OverlayRows.isBlankOverscrollRow(40, 40));
        assertTrue(OverlayRows.isBlankOverscrollRow(55, 40));
        assertFalse(OverlayRows.isBlankOverscrollRow(-120, 40)); // scrollback is text
    }

    /**
     * Pixel model: a 2000 px tall view, 40 px lines (ascent -32, so spacingAndAscent = 8), 48 rows, scrolled up by
     * OverlayRows.extraRowsFor for a 700 px card. Every press ABOVE the card on the last screen row is text; every press
     * from the last row's bottom edge down (the gap above the card, the strips beside and under it) lands on a blank row.
     */
    @Test
    public void pixelModelOfTheDockedCard() {
        int vh = 2000, ls = 40, ascent = -32, rows = OverlayRows.rowsFor(vh, ls, ascent);
        int obscured = 700;
        int top = OverlayRows.extraRowsFor(vh, obscured, ls, ascent, rows);
        assertTrue("scrolled for the card", top > 0);
        int sa = ls + ascent;
        // The last screen row's band on the view: drawn from ascent + (v + 1) * ls to ascent + (v + 2) * ls with
        // v = rows - 1 - top (view row index after scrolling top rows).
        int v = rows - 1 - top;
        float lastRowMid = ascent + (v + 1.5f) * ls;
        assertEquals(rows - 1, rowAt(lastRowMid, ls, sa, top));
        assertFalse(OverlayRows.isBlankOverscrollRow(rowAt(lastRowMid, ls, sa, top), rows));
        int blank = 0;
        float lastRowBottom = ascent + (v + 2f) * ls;
        assertTrue(lastRowBottom <= vh - obscured); // RC3-07: the last row is fully above the card
        for (float y = lastRowBottom; y < vh; y += 7f) { // the gap above the card, beside it and under it
            int r = rowAt(y, ls, sa, top);
            assertTrue("y=" + y + " row=" + r, OverlayRows.isBlankOverscrollRow(r, rows));
            blank++;
        }
        assertTrue(blank > 10);
    }

    @Test
    public void selectionStartIsClampedInsideTheBuffer() {
        assertEquals(39, OverlayRows.clampSelectionRow(40, 40, 500));
        assertEquals(39, OverlayRows.clampSelectionRow(1000, 40, 500));
        assertEquals(12, OverlayRows.clampSelectionRow(12, 40, 500));
        assertEquals(-500, OverlayRows.clampSelectionRow(-900, 40, 500));
        assertEquals(-3, OverlayRows.clampSelectionRow(-3, 40, 500));
        assertEquals(0, OverlayRows.clampSelectionRow(-3, 40, 0)); // no scrollback yet
        assertEquals(79, OverlayRows.clampSelectionColumn(85, 80)); // the strip right of the card
        assertEquals(0, OverlayRows.clampSelectionColumn(-1, 80));
        assertEquals(41, OverlayRows.clampSelectionColumn(41, 80));
    }
}
