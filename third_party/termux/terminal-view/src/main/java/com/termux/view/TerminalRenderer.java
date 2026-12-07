package com.termux.view;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Typeface;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 * <p>
 * MODIFIED BY LU LABS (Consolu): narrow single glyphs (CJK fallback) are centered in their cells, not stretched.
 * MODIFIED BY LU LABS (Consolu, ux-fix S17): optional background-role colours for ANSI 0-15 ({@link #sBackgroundRole}).
 * MODIFIED BY LU LABS (Consolu, RC3-04): run colours come from {@link RunColors} (bold-as-bright only when it stays
 * readable, and a 4.5:1 minimum-contrast guard for text runs, e.g. syntax words inside vim's Visual selection).
 * MODIFIED BY LU LABS (Consolu 1.1, term11): optional {@link CellMarks} (terminal search) paint marked cells with their
 * own text / background colours; the cursor and the text selection keep priority over a mark.
 */
public final class TerminalRenderer {

    /**
     * Lu Labs: {@code {textRole[16], backgroundRole[16]}} or null. When a cell BACKGROUND uses ANSI index i (0-15) and
     * the live palette entry still equals textRole[i] (not redefined by OSC 4), it paints backgroundRole[i] instead, so
     * blue/red/grey panels can be dark enough for white text while the same index stays readable as text.
     */
    public static volatile int[][] sBackgroundRole;

    private static int backgroundColor(int[] palette, int index) {
        int c = palette[index];
        int[][] role = sBackgroundRole;
        if (role != null && index >= 0 && index < 16 && role[0][index] == c) return role[1][index];
        return c;
    }

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];

    /** Lu Labs RC3-04: colour resolver + per-pair contrast cache (render thread only). */
    private final RunColors mRunColors = new RunColors();

    /** Optional true bold / italic faces of the same monospace family (same advance width). Lu Labs addition. */
    final Typeface mBoldTypeface;
    final Typeface mItalicTypeface;
    /** Lu Labs: row height as a multiple of the font's own line spacing (1 = upstream). */
    final float mLineHeightMultiplier;

    public TerminalRenderer(int textSize, Typeface typeface) {
        this(textSize, typeface, null, null);
    }

    public TerminalRenderer(int textSize, Typeface typeface, Typeface boldTypeface, Typeface italicTypeface) {
        this(textSize, typeface, boldTypeface, italicTypeface, 1.0f);
    }

    /**
     * Lu Labs: {@code lineHeightMultiplier} >= 1 adds leading (split evenly above and below the glyphs) so rows can
     * match a design line height; the cursor and selection then cover the full row.
     */
    public TerminalRenderer(int textSize, Typeface typeface, Typeface boldTypeface, Typeface italicTypeface, float lineHeightMultiplier) {
        mLineHeightMultiplier = Math.max(1.0f, lineHeightMultiplier);
        mTextSize = textSize;
        mTypeface = typeface;
        mBoldTypeface = boldTypeface;
        mItalicTypeface = italicTypeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        int baseSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        int extra = Math.round(baseSpacing * (mLineHeightMultiplier - 1.0f));
        mFontLineSpacing = baseSpacing + extra;
        mFontAscent = (int) Math.ceil(mTextPaint.ascent()) - extra / 2;
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Lu Labs 1.1 (term11): one row's marks (scratch, render thread only). */
    private byte[] mRowMarks = new byte[256];

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        render(mEmulator, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2, null);
    }

    /** Lu Labs 1.1 (term11): {@link #render} plus search highlights ({@code marks} may be null). */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2, CellMarks marks) {
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int endRow = topRow + mEmulator.mRows;
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();
        final int[] markColors = marks != null ? marks.colors() : null;
        if (marks != null && mRowMarks.length < columns) mRowMarks = new byte[columns];
        final byte[] rowMarks = mRowMarks;

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        float heightOffset = mFontLineSpacingAndAscent;
        final int screenRows = mEmulator.mRows;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;
            // Lu Labs RC3-07: rows past the last screen row (scrolled up above a bottom overlay) are blank.
            if (row >= screenRows) continue;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
            }

            final boolean rowMarked = marks != null && marks.rowMarks(screen, row, columns, rowMarks);
            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            byte lastRunMark = 0;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;
                final long style = lineObject.getStyle(column);
                // Lu Labs 1.1 (term11): cursor and selection keep their own look over a search mark.
                final byte mark = rowMarked && !insideCursor && !insideSelection ? rowMarks[column] : 0;

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                    currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || mark != lastRunMark || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (column == 0) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = false;
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true;
                        }
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection,
                            lastRunMark, markColors);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunMark = mark;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    // Eat combining chars so that they are treated as part of the last non-combining code point,
                    // instead of e.g. being considered inside the cursor in the next run.
                    currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                }
            }

            final int columnWidthSinceLastRun = columns - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = false;
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true;
            }
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection,
                lastRunMark, markColors);
        }
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo, byte mark, int[] markColors) {
        final int effect = TextStyle.decodeEffect(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;

        // Lu Labs RC3-04: palette / bold-as-bright / background roles / reverse / dim, then the contrast guard (against the
        // block cursor's colour when the text sits on it).
        final int under = cursor != 0 && cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK ? cursor : 0;
        mRunColors.resolve(palette, sBackgroundRole, textStyle, reverseVideo, under, text, startCharIndex, runWidthChars);
        int foreColor = mRunColors.fg;
        int backColor = mRunColors.bg;
        if (mark != 0 && markColors != null) { // Lu Labs 1.1 (term11): a search match / the current match
            boolean cur = mark == CellMarks.CURRENT;
            backColor = markColors[cur ? 2 : 0];
            foreColor = markColors[cur ? 3 : 1];
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        float textOffset = 0.f;
        if (Math.abs(mes - runWidthColumns) > 0.01 && mes < runWidthColumns && runWidthChars <= 2) {
            // Lu Labs: a single glyph narrower than its cells (e.g. a CJK glyph from the system fallback font, about
            // 1.0em, in two JetBrains Mono cells, 1.2em) is centered instead of stretched horizontally.
            textOffset = (runWidthColumns - mes) * mFontWidth / 2.f;
        } else if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND] || mark != 0) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= ((right - left) * 3) / 4.;
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            // (Dim, libvte/xterm's 2/3 rule, is applied in RunColors before the guard.)
            // Lu Labs: use real bold/italic faces when provided (fake bold/skew otherwise, as upstream).
            final boolean realBold = bold && mBoldTypeface != null && !italic;
            final boolean realItalic = italic && mItalicTypeface != null && !bold;
            mTextPaint.setTypeface(realBold ? mBoldTypeface : realItalic ? mItalicTypeface : mTypeface);
            mTextPaint.setFakeBoldText(bold && !realBold);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setTextSkewX(italic && !realItalic ? -0.35f : 0.f);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left + textOffset, y - mFontLineSpacingAndAscent, false, mTextPaint);
        }

        if (savedMatrix) canvas.restore();
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
