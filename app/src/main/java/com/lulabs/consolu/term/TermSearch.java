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
 *   <li>fix48 (SEC45-3) bounds: matching is linear (KMP: each char is looked at a bounded number of times, whatever
 *       the text and the query); a logical line is scanned in windows of {@link #MAX_LINE_CHARS} chars that overlap
 *       by the query's length - 1, so the scratch never grows past one window + one row whatever the output (one
 *       soft-wrapped line can span the whole scrollback); {@link #clear} gives the scratch and the match arrays back;
 *       {@link #liveMaxMs} spaces out live refreshes after a slow scan. Results are the same as before.</li>
 * </ul>
 */
public final class TermSearch implements CellMarks {

    /** At most this many matches are kept: the NEWEST ones (the count then reads "N+"). */
    public static final int MAX_MATCHES = 10_000;
    /** Longer queries are cut to this many chars. */
    public static final int MAX_QUERY = 256;
    /**
     * fix48 (SEC45-3): a logical line is scanned in windows of at most this many chars (+ one row): ≈ 0.9 MB of scratch
     * at most (was unbounded: ≈ 28 MB for one 2 M-cell line, never freed).
     */
    public static final int MAX_LINE_CHARS = 65_536;
    /** fix48 (SEC45-3): live refreshes take at most ~1/this of the main thread ({@link #liveMaxMs}). */
    static final int LIVE_DUTY = 20;
    /** fix48: the longest wait {@link #liveMaxMs} gives (results never stay older than this during output). */
    static final long LIVE_MAX_CAP_MS = 10_000;

    // Highlight colours (ARGB). Text on highlight >= 4.5:1 (TermSearchColorsTest lists every pair on every palette).
    static final int DARK_MATCH_BG = 0xFFFFD54F, DARK_MATCH_FG = 0xFF1A1300, DARK_CURRENT_BG = 0xFFF97316,
        DARK_CURRENT_FG = 0xFF1A1300;
    // 1.2 term12 (UX45-9): the light highlights now also stand out from the light terminal bg #FAFBFC (>= 3:1 non-text):
    // match #B8860B (was #F5C02B, 1.63:1) = 3.14:1, dark text on it 5.68:1; current #7C2D12 (was #C2410C) = 9.04:1, white
    // text on it 9.37:1, vs. the match bg 2.88:1. These are the built-in defaults; TermTheme supplies the per-theme colours.
    static final int LIGHT_MATCH_BG = 0xFFB8860B, LIGHT_MATCH_FG = 0xFF1A1300, LIGHT_CURRENT_BG = 0xFF7C2D12,
        LIGHT_CURRENT_FG = 0xFFFFFFFF;

    private String mQuery = "";
    private String mFolded = "";
    /** fix48 (SEC45-3): KMP failure table of {@link #mFolded}. */
    private int[] mFail = new int[0];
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

    /**
     * 1.2 term12 (UX45-9): the theme's highlight colours {match bg, match fg, current bg, current fg}
     * ({@link TermTheme#searchColors()}); null or a short array keeps the current ones. Copied.
     */
    public void setColors(int[] colors) {
        if (colors == null || colors.length < 4) return;
        mColors = new int[]{colors[0], colors[1], colors[2], colors[3]};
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
        String s = firstLineTrimmed(selected);
        if (s.length() > MAX_QUERY) {
            int end = MAX_QUERY;
            if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
            s = s.substring(0, end);
        }
        return s;
    }

    /**
     * 1.2.6 fix59 (rev-vc52 NIT): true when {@link #seed} had to cut the selection's first line at {@link #MAX_QUERY}
     * (the bar then shows the limit toast). The limit counts UTF-16 units, as the field's LengthFilter does: an emoji or
     * other non-BMP character counts as 2 (documented; the cut never splits one).
     */
    public static boolean seedTruncated(String selected) {
        return firstLineTrimmed(selected).length() > MAX_QUERY;
    }

    /** The selection's first line, trimmed (null = ""), shared by {@link #seed} and {@link #seedTruncated}. */
    private static String firstLineTrimmed(String selected) {
        if (selected == null) return "";
        int nl = selected.indexOf('\n');
        return (nl >= 0 ? selected.substring(0, nl) : selected).trim();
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
        mFail = failure(mFolded);
        return true;
    }

    /** Returns true if it changed. Call {@link #search} after. */
    public boolean setCaseSensitive(boolean on) {
        if (on == mCaseSensitive) return false;
        mCaseSensitive = on;
        mFolded = fold(mQuery, on);
        mFail = failure(mFolded);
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

    /** Drops the results (bar closed). fix48 (SEC45-3): also gives the working memory back. */
    public void clear() {
        mBuffer = null;
        mCount = 0;
        mCapped = false;
        mCurrent = -1;
        mHead = 0;
        // fix48b: only arrays that grew are given back (an empty query clears on every keystroke: no churn then)
        if (mStartRow.length > 16) {
            mStartRow = new long[16];
            mEndRow = new long[16];
            mStartCol = new int[16];
            mEndCol = new int[16];
        }
        if (mLine.length > 256) {
            mLine = new char[256];
            mCellRow = new int[256];
            mCellCol = new int[256];
            mCellW = new int[256];
        }
    }

    /** Tests / diagnostics: matches the result arrays can hold now. */
    int resultCapacity() {
        return mStartRow.length;
    }

    /** Tests / diagnostics: chars the per-line scratch can hold now. */
    int scratchCapacity() {
        return mLine.length;
    }

    /**
     * fix48 (SEC45-3): the longest a live refresh may wait during continuous output ({@code baseMax} ms, e.g. 1.5 s), made
     * longer after a slow scan so live refreshes use at most ~1/{@link #LIVE_DUTY} of the main thread; never more than
     * {@link #LIVE_MAX_CAP_MS}. A fast scan (≤ baseMax / LIVE_DUTY) keeps baseMax.
     */
    public static long liveMaxMs(long baseMax, long lastScanNanos) {
        long scaled = Math.max(0, lastScanNanos) / 1_000_000L * LIVE_DUTY;
        return Math.max(baseMax, Math.min(LIVE_MAX_CAP_MS, scaled));
    }

    /** fix48 (SEC45-3): the KMP failure function of {@code q} (fail[i] = longest proper border of q[0..i]). */
    static int[] failure(String q) {
        int n = q.length();
        int[] f = new int[n];
        int k = 0;
        for (int i = 1; i < n; i++) {
            char c = q.charAt(i);
            while (k > 0 && q.charAt(k) != c) k = f[k - 1];
            if (q.charAt(k) == c) k++;
            f[i] = k;
        }
        return f;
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
        final int ql = mFolded.length();
        int row = first;
        while (row <= last) {
            // One logical line: rows row..end, joined while a row soft-wraps. (fix48 SEC45-8: rows are never null in a
            // live buffer, but both reads now agree: a missing row ends / skips like a non-wrapping empty one.)
            int end = row;
            while (end < last && buf.rowAt(end) != null && buf.getLineWrap(end)) end++;
            int len = 0;
            mNextFree = 0;
            for (int r = row; r <= end; r++) {
                TerminalRow line = buf.rowAt(r);
                if (line == null) continue;
                // fix48 (SEC45-3): the window is full: scan it, keep its last ql-1 chars (a match may start there).
                if (len > 0 && len + line.getSpaceUsed() > MAX_LINE_CHARS) len = flushWindow(len, ql, row, buf);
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
            if (len >= ql) findIn(len, row, buf);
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

    /**
     * fix48 (SEC45-3): first window index a new match may start at (matches don't overlap: the char after the last
     * accepted match). Kept in window coordinates and shifted by {@link #flushWindow}.
     */
    private int mNextFree;

    /** Scans the full window mLine[0..len) and keeps its last ql-1 chars at the front. Returns the new length. */
    private int flushWindow(int len, int ql, int lineFirstRow, TerminalBuffer buf) {
        if (len >= ql) findIn(len, lineFirstRow, buf);
        int keep = Math.min(len, ql - 1);
        int from = len - keep;
        System.arraycopy(mLine, from, mLine, 0, keep);
        System.arraycopy(mCellRow, from, mCellRow, 0, keep);
        System.arraycopy(mCellCol, from, mCellCol, 0, keep);
        System.arraycopy(mCellW, from, mCellW, 0, keep);
        mNextFree = Math.max(0, mNextFree - from);
        return keep;
    }

    /**
     * Every occurrence of the query in mLine[0..len), oldest first, via KMP (linear: no O(len × ql) blow-up on
     * repetitive text). Accepted like the 1.1 scan did: the leftmost occurrence at or after the last match's end that
     * doesn't start on a zero-width cell (a low surrogate / a combining mark); the next one may start after it.
     */
    private void findIn(int len, int lineFirstRow, TerminalBuffer buf) {
        final String q = mFolded;
        final int ql = q.length();
        final int[] fail = mFail;
        int k = 0;
        for (int j = 0; j < len; j++) {
            char c = mLine[j];
            while (k > 0 && q.charAt(k) != c) k = fail[k - 1];
            if (q.charAt(k) == c) k++;
            if (k < ql) continue;
            k = fail[ql - 1];
            int i = j - ql + 1;
            // Never overlap the previous match; never start inside a surrogate pair's low half or on a combining mark.
            if (i < mNextFree || mCellW[i] == 0) continue;
            int e = j;
            while (e > i && mCellW[e] == 0 && mCellCol[e] == mCellCol[e - 1] && mCellRow[e] == mCellRow[e - 1]
                && Character.isLowSurrogate(mLine[e])) e--; // the pair's start carries the width
            add(buf.toAbsoluteRow(lineFirstRow + mCellRow[i]), mCellCol[i],
                buf.toAbsoluteRow(lineFirstRow + mCellRow[e]), mCellCol[e] + Math.max(1, mCellW[e]) - 1);
            mNextFree = i + ql;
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
