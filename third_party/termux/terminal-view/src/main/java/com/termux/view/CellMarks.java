package com.termux.view;

import com.termux.terminal.TerminalBuffer;

/**
 * Lu Labs (Consolu 1.1, term11): cells the renderer paints with a highlight (terminal search matches). Pure Java.
 * {@link TerminalView#setCellMarks} installs one; {@link TerminalRenderer} asks it once per drawn row.
 */
public interface CellMarks {
    byte NONE = 0, MATCH = 1, CURRENT = 2;

    /**
     * Fill {@code out[0 .. columns-1]} with {@link #NONE} / {@link #MATCH} / {@link #CURRENT} for external row
     * {@code externalRow} of {@code screen} (the buffer being drawn); return false (and leave {@code out} alone) when the
     * row has no mark at all.
     */
    boolean rowMarks(TerminalBuffer screen, int externalRow, int columns, byte[] out);

    /** Highlight colours (ARGB): {matchBackground, matchText, currentBackground, currentText}. */
    int[] colors();
}
