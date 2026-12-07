/*
 * Lu Labs (Consolu 1.1, fix48b): the test oracle for review-sec-vc45 SEC45-3 — TermSearch exactly as it shipped in the
 * 1.1 RC, renamed. Test-only; never in the app.
 */
package com.lulabs.consolu.term;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.WcWidth;
import com.termux.view.CellMarks;

import java.util.Arrays;

/**
 * Lu Labs (Consolu 1.1, term11, UX10-18 / DESIGN §2 "Search"): find-in-scrollback for one terminal buffer. Pure Java
 * (JVM-tested: test/jvm/term11 TermSearchTest). On-device only: the text never leaves this class.
 * <ul>
 *   <li>Text is searched per <b>logical line</b>: rows joined while a row soft-wraps into the next, so a word broken by
 *       the right edge still matches; a wide character's wrap padding cell (F-3) is not text; trailing blanks of a
 *       line's last row are not text.</li>
 *   <li>Cells, not chars, are reported: a wide (CJK) character covers 2 columns; combining marks belong to their base.</li>
 *   <li>Case-insensitive by default ({@link #setCaseSensitive}); folding is per char (upper then lower), so lengths and
 *       cell mapping never change.</li>
 *   <li>Matches don't overlap and are ordered oldest → newest. Their rows are ABSOLUTE rows
 *       ({@link TerminalBuffer#toAbsoluteRow}), so they stay on their text while output scrolls; a column-change reflow
 *       (generation) or another buffer (alternate screen) makes them stale until {@link #refresh}.</li>
 *   <li>Direction: "next" ({@link #step}(+1), keyboard Enter, the ↑ button) goes to the next OLDER match, back through
 *       the history like a terminal's reverse search; "previous" ({@link #step}(-1), Shift+Enter, ↓) to the next newer
 *       one; both wrap. Numbering is 1 = oldest … N = newest; a new query starts at the newest match at or above the
 *       bottom of the view.</li>
 * </ul>
 */
public final class OldTermSearch implements CellMarks {

    /** At most this many matches are kept: the NEWEST ones (the count then reads "N+"). */
    public static final int MAX_MATCHES = 10_000;
    /** Longer queries are cut to this many chars. */
    public static final int MAX_QUERY = 256;

    // Highlight colours (ARGB). Text on highlight >= 4.5:1 (TermSearchColorsTest lists every pair on every palette).
    static final int DARK_MATCH_BG = 0xFFFFD54F, DARK_MATCH_FG = 0xFF1A1300, DARK_CURRENT_BG = 0xFFF97316,
        DARK_CURRENT_FG = 0xFF1A1300;
    static final int LIGHT_MATCH_BG = 0xFFF5C02B, LIGHT_MATCH_FG = 0xFF1A1300, LIGHT_CURRENT_BG = 0xFFC2410C,
        LIGHT_CURRENT_FG = 0xFFFFFFFF;

    private String mQuery = "";
    private String mFolded = "";
    private boolean mCaseSensitive;
    private int[] mColors = darkColors();

    // Results.
    private TerminalBuffer mBuffer;
    private int mGeneration;
    private int mCount;
    private boolean mCapped;
    private long[] mStartRow = new long[16], mEndRow = new long[16];
    private int[] mStartCol = new int[16], mEndCol = new int[16];
    private int mCurrent = -1;
    /** Ring start while more than {@link #MAX_MATCHES} matched during a run (0 otherwise; 0 after every run). */
    private int mHead;
    /** Time of the last {@link #search} in ns (tests / diagnostics). */
    long lastSearchNanos;

    public static int[] darkColors() {
        return new int[]{DARK_MATCH_BG, DARK_MATCH_FG, DARK_CURRENT_BG, DARK_CURRENT_FG};
    }

    public static int[] lightColors() {
        return new int[]{LIGHT_MATCH_BG, LIGHT_MATCH_FG, LIGHT_CURRENT_BG, LIGHT_CURRENT_FG};
    }

    /** Highlight colours for a dark or light terminal palette. */
    public void setDarkPalette(boolean dark) {
        mColors = dark ? darkColors() : lightColors();
    }

    @Override
    public int[] colors() {
        return mColors;
    }

    public String query() {
        return mQuery;
    }

    public boolean isCaseSensitive() {
        return mCaseSensitive;
    }

    /**
     * The query a selection seeds (the selection toolbar's Search): its first line, trimmed, at most
     * {@link #MAX_QUERY} chars without splitting a surrogate pair; null / blank = "".
     */
    public static String seed(String selected) {
        if (selected == null) return "";
        String s = selected;
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        s = s.trim();
        if (s.length() > MAX_QUERY) {
            int end = MAX_QUERY;
            if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
            s = s.substring(0, end);
        }
        return s;
    }

    /**
     * Live output while the bar is open: the delay before the next refresh. Trailing {@code debounce} ms after output
     * pauses, but never later than {@code max} ms after the first unrefreshed change (continuous output).
     */
    public static long refreshDelay(long now, long dirtySince, long debounce, long max) {
        long left = dirtySince + max - now;
        return Math.max(0, Math.min(debounce, left));
    }

    /** Sets the query (cut to {@link #MAX_QUERY}); returns true if it changed. Call {@link #search} after. */
    public boolean setQuery(String q) {
        if (q == null) q = "";
        if (q.length() > MAX_QUERY) q = q.substring(0, MAX_QUERY);
        if (q.equals(mQuery)) return false;
        mQuery = q;
        mFolded = fold(q, mCaseSensitive);
        return true;
    }

    /** Returns true if it changed. Call {@link #search} after. */
    public boolean setCaseSensitive(boolean on) {
        if (on == mCaseSensitive) return false;
        mCaseSensitive = on;
        mFolded = fold(mQuery, on);
        return true;
    }

    public int count() {
        return mCount;
    }

    /** True when more than {@link #MAX_MATCHES} matched (only the newest {@link #MAX_MATCHES} are kept). */
    public boolean isCapped() {
        return mCapped;
    }

    /** 0-based index of the current match, or -1. */
    /** fix48b test oracle only: chars the per-line scratch holds now (the RC grew it to the longest line). */
    int scratchCapacity() {
        return mLine.length;
    }

    public int current() {
        return mCurrent;
    }

    /** 1-based position shown to the user ("3 / 17"), 0 when there is no match. */
    public int currentNumber() {
        return mCurrent < 0 ? 0 : mCurrent + 1;
    }

    public long startRow(int i) {
        return mStartRow[i];
    }

    public int startCol(int i) {
        return mStartCol[i];
    }

    public long endRow(int i) {
        return mEndRow[i];
    }

    public int endCol(int i) {
        return mEndCol[i];
    }

    /** The buffer the results belong to (null before the first search). */
    public TerminalBuffer buffer() {
        return mBuffer;
    }

    /** True when the results still map onto {@code buf}'s rows (same buffer, no reflow since). */
    public boolean isCurrentFor(TerminalBuffer buf) {
        return buf != null && buf == mBuffer && buf.getGeneration() == mGeneration;
    }

    /** Drops the results (bar closed). */
    public void clear() {
        mBuffer = null;
        mCount = 0;
        mCapped = false;
        mCurrent = -1;
    }

    static String fold(String s, boolean caseSensitive) {
        if (caseSensitive || s.isEmpty()) return s;
        char[] a = s.toCharArray();
        for (int i = 0; i < a.length; i++) a[i] = foldChar(a[i]);
        return new String(a);
    }

    private static char foldChar(char c) {
        if (c < 128) return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
        if (Character.isSurrogate(c)) return c;
        return Character.toLowerCase(Character.toUpperCase(c));
    }

    // ------------------------------------------------------------------ search

    /**
     * Searches all of {@code buf} (scrollback + screen). The current match becomes the newest one whose first row is at
     * or above {@code anchorExternalRow} (the view's bottom row), else the oldest. Returns the match count.
     */
    public int search(TerminalBuffer buf, int anchorExternalRow) {
        long anchor = buf.toAbsoluteRow(anchorExternalRow);
        run(buf);
        mCurrent = -1;
        if (mCount > 0) {
            int i = lastStartingAtOrBefore(anchor);
            mCurrent = i >= 0 ? i : 0;
        }
        return mCount;
    }

    /**
     * Re-runs the same query on {@code buf} (new output, a trim, a reflow) and keeps the current match on the same text
     * when it still exists (same absolute start), else the nearest newer one, else the newest. Returns the count.
     */
    public int refresh(TerminalBuffer buf) {
        boolean keepPos = mCurrent >= 0 && mCurrent < mCount && isCurrentFor(buf);
        long row = keepPos ? mStartRow[mCurrent] : 0;
        int col = keepPos ? mStartCol[mCurrent] : 0;
        run(buf);
        mCurrent = -1;
        if (mCount == 0) return 0;
        if (!keepPos) {
            mCurrent = mCount - 1;
            return mCount;
        }
        int lo = 0, hi = mCount - 1, found = mCount - 1;
        while (lo <= hi) { // first match starting at or after (row, col)
            int mid = (lo + hi) >>> 1;
            if (mStartRow[mid] > row || (mStartRow[mid] == row && mStartCol[mid] >= col)) {
                found = mid;
                hi = mid - 1;
            } else lo = mid + 1;
        }
        mCurrent = found;
        return mCount;
    }

    /** +1 = next older match, -1 = next newer one (both wrap). Returns the new current index, -1 when none. */
    public int step(int dir) {
        if (mCount == 0) return mCurrent = -1;
        if (mCurrent < 0) return mCurrent = mCount - 1;
        int n = mCurrent - (dir >= 0 ? 1 : -1);
        if (n < 0) n = mCount - 1;
        if (n >= mCount) n = 0;
        return mCurrent = n;
    }

    /** Index of the newest match starting at or before absolute row {@code abs}, or -1. */
    private int lastStartingAtOrBefore(long abs) {
        int lo = 0, hi = mCount - 1, found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (mStartRow[mid] <= abs) {
                found = mid;
                lo = mid + 1;
            } else hi = mid - 1;
        }
        return found;
    }

    // Per logical line scratch: folded chars + the cell each char starts at (row offset in the line, column, width).
    private char[] mLine = new char[256];
    private int[] mCellRow = new int[256], mCellCol = new int[256], mCellW = new int[256];

    private void run(TerminalBuffer buf) {
        long t0 = System.nanoTime();
        mBuffer = buf;
        mGeneration = buf.getGeneration();
        mCount = 0;
        mHead = 0;
        mCapped = false;
        if (mFolded.isEmpty()) {
            lastSearchNanos = System.nanoTime() - t0;
            return;
        }
        final int first = -buf.getActiveTranscriptRows();
        final int last = buf.getScreenRows() - 1;
        final int columns = buf.getColumns();
        int row = first;
        while (row <= last) {
            // One logical line: rows row..end, joined while a row soft-wraps.
            int end = row;
            while (end < last && buf.getLineWrap(end)) end++;
            int len = 0;
            for (int r = row; r <= end; r++) {
                TerminalRow line = buf.rowAt(r);
                if (line == null) continue;
                boolean wraps = r < end;
                int maxCol = wraps && buf.getLineWidePad(r) ? columns - 1 : columns;
                char[] text = line.mText;
                int used = line.getSpaceUsed();
                int startLen = len;
                int col = 0, i = 0;
                while (i < used && col < maxCol) {
                    char c = text[i];
                    int cp = c, n = 1;
                    if (Character.isHighSurrogate(c) && i + 1 < used) {
                        cp = Character.toCodePoint(c, text[i + 1]);
                        n = 2;
                    }
                    int w = WcWidth.width(cp);
                    if (w < 0) w = 0;
                    if (w > 0 && col + w > maxCol) break;
                    int cellCol = w == 0 && col > 0 ? col - 1 : col;
                    for (int k = 0; k < n; k++) {
                        len = ensure(len + 1) - 1;
                        mLine[len] = mCaseSensitive ? text[i + k] : foldChar(text[i + k]);
                        mCellRow[len] = r - row;
                        mCellCol[len] = cellCol;
                        mCellW[len] = k == 0 && w > 0 ? w : 0; // 0 = a low surrogate or a combining mark
                        len++;
                    }
                    col += w;
                    i += n;
                }
                if (!wraps) { // trailing blanks of the line's last row are not text
                    while (len > startLen && mLine[len - 1] == ' ') len--;
                }
            }
            if (len >= mFolded.length()) findIn(len, row, buf);
            row = end + 1;
        }
        if (mHead != 0) { // capped: rotate the ring back to oldest → newest
            mStartRow = rotate(mStartRow, mHead);
            mEndRow = rotate(mEndRow, mHead);
            mStartCol = rotate(mStartCol, mHead);
            mEndCol = rotate(mEndCol, mHead);
            mHead = 0;
        }
        lastSearchNanos = System.nanoTime() - t0;
    }

    private int ensure(int n) {
        if (n > mLine.length) {
            int cap = Math.max(n, mLine.length * 2);
            mLine = Arrays.copyOf(mLine, cap);
            mCellRow = Arrays.copyOf(mCellRow, cap);
            mCellCol = Arrays.copyOf(mCellCol, cap);
            mCellW = Arrays.copyOf(mCellW, cap);
        }
        return n;
    }

    private void findIn(int len, int lineFirstRow, TerminalBuffer buf) {
        final String q = mFolded;
        final int ql = q.length();
        final char q0 = q.charAt(0);
        int i = 0;
        outer:
        while (i <= len - ql) {
            if (mLine[i] != q0) {
                i++;
                continue;
            }
            for (int k = 1; k < ql; k++) {
                if (mLine[i + k] != q.charAt(k)) {
                    i++;
                    continue outer;
                }
            }
            // Never start inside a surrogate pair's low half or on a combining mark of the previous cell.
            if (mCellW[i] == 0) {
                i++;
                continue;
            }
            int e = i + ql - 1;
            while (e > i && mCellW[e] == 0 && mCellCol[e] == mCellCol[e - 1] && mCellRow[e] == mCellRow[e - 1]
                && Character.isLowSurrogate(mLine[e])) e--; // the pair's start carries the width
            add(buf.toAbsoluteRow(lineFirstRow + mCellRow[i]), mCellCol[i],
                buf.toAbsoluteRow(lineFirstRow + mCellRow[e]), mCellCol[e] + Math.max(1, mCellW[e]) - 1);
            i += ql;
        }
    }

    private static long[] rotate(long[] a, int head) {
        long[] o = new long[a.length];
        System.arraycopy(a, head, o, 0, a.length - head);
        System.arraycopy(a, 0, o, a.length - head, head);
        return o;
    }

    private static int[] rotate(int[] a, int head) {
        int[] o = new int[a.length];
        System.arraycopy(a, head, o, 0, a.length - head);
        System.arraycopy(a, 0, o, a.length - head, head);
        return o;
    }

    private void add(long sr, int sc, long er, int ec) {
        if (mCount >= MAX_MATCHES) { // ring: the oldest match makes room (arrays are exactly MAX_MATCHES long here)
            mCapped = true;
            int at = mHead;
            mHead = (mHead + 1) % MAX_MATCHES;
            mStartRow[at] = sr;
            mStartCol[at] = sc;
            mEndRow[at] = er;
            mEndCol[at] = ec;
            return;
        }
        if (mCount == mStartRow.length) {
            int cap = Math.min(MAX_MATCHES, mCount * 2);
            mStartRow = Arrays.copyOf(mStartRow, cap);
            mEndRow = Arrays.copyOf(mEndRow, cap);
            mStartCol = Arrays.copyOf(mStartCol, cap);
            mEndCol = Arrays.copyOf(mEndCol, cap);
        }
        mStartRow[mCount] = sr;
        mStartCol[mCount] = sc;
        mEndRow[mCount] = er;
        mEndCol[mCount] = ec;
        mCount++;
    }

    // ------------------------------------------------------------------ CellMarks (renderer)

    @Override
    public boolean rowMarks(TerminalBuffer screen, int externalRow, int columns, byte[] out) {
        if (mCount == 0 || !isCurrentFor(screen)) return false;
        long abs = screen.toAbsoluteRow(externalRow);
        // First match whose end row >= abs (ends are ordered too: matches don't overlap).
        int lo = 0, hi = mCount - 1, f = mCount;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (mEndRow[mid] >= abs) {
                f = mid;
                hi = mid - 1;
            } else lo = mid + 1;
        }
        boolean any = false;
        for (int i = f; i < mCount && mStartRow[i] <= abs; i++) {
            int from = mStartRow[i] == abs ? mStartCol[i] : 0;
            int to = mEndRow[i] == abs ? mEndCol[i] : columns - 1;
            if (from > to) continue;
            if (!any) {
                Arrays.fill(out, 0, Math.min(columns, out.length), NONE);
                any = true;
            }
            byte m = i == mCurrent ? CURRENT : MATCH;
            for (int c = Math.max(0, from); c <= to && c < columns && c < out.length; c++) out[c] = m;
        }
        return any;
    }

    /** External row of the current match's first row in {@code buf}, or Integer.MIN_VALUE when none / stale. */
    public int currentExternalRow(TerminalBuffer buf) {
        if (mCurrent < 0 || !isCurrentFor(buf)) return Integer.MIN_VALUE;
        long rel = mStartRow[mCurrent] - buf.toAbsoluteRow(0);
        if (rel < -buf.getActiveTranscriptRows() || rel >= buf.getScreenRows()) return Integer.MIN_VALUE;
        return (int) rel;
    }

    /** External row of the current match's LAST row (a match can wrap), or Integer.MIN_VALUE. */
    public int currentEndExternalRow(TerminalBuffer buf) {
        if (mCurrent < 0 || !isCurrentFor(buf)) return Integer.MIN_VALUE;
        long rel = mEndRow[mCurrent] - buf.toAbsoluteRow(0);
        if (rel < -buf.getActiveTranscriptRows() || rel >= buf.getScreenRows()) return Integer.MIN_VALUE;
        return (int) rel;
    }
}
