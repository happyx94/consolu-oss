package com.lulabs.consolu.term;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Lu Labs (Consolu): reads "logical lines" (rows joined across soft wraps) from the emulator screen and maps
 * (column,row) cells to character offsets, wide CJK characters included. Pure Java (JVM-tested). vc31: the shell-line
 * reads ({@link #textBeforeCursor}, {@link #shellLineText}, {@link #textAtEnter}) also cut stale joins that a wrap flag
 * left behind (review-sec-vc30 W-1), but only where the next row starts with a full shell prompt that is the line's own
 * or follows rows where nothing was typed (review-sec-vc31 V31-1 / V31-2; {@link #staleBreakAfter}).
 * 0.5 (term05): the emulator's DCH now ends a shortened row's soft wrap (W-1 fixed at the source), so the history record
 * ({@link #recordAtEnter}) no longer guesses W-1 joins from the last command; it records nothing at such a join. It also
 * gates zsh's PROMPT_SP cut on the session's last recorded prompt (V31R2-1), drops a right prompt after the cursor (W-6) and
 * a fish / zsh-autosuggestions suggestion drawn faint after the cursor (W-5), and records nothing where a blank before a
 * wrapped wide char may be zsh's padding (F-3z).
 */
public final class ScreenText {

    /** One logical line: rows {@code startRow..endRow} (external row numbers, negative = scrollback). */
    public static final class Line {
        /** Joined text with trailing blanks of the last row trimmed. */
        public final String text;
        /** Joined text untrimmed (every cell of every row); {@link #text} is a prefix of it. */
        public final String fullText;
        public final int startRow;
        public final int endRow;
        final int[] rowCharStart; // char offset in fullText where each row starts
        final TerminalRow[] rows;
        final int columns;
        /** 0.5 (term05): per row, its last cell is a marked wide-char pad (F-3 / F-3z), left out of {@link #fullText}. */
        final boolean[] widePad;
        /** vc31 (review-sec-vc31-r V31R-3): {@link #nextNonBlank} memo, so noInput scans a blank run once per read. */
        private int memoFrom = -1;
        private int memoAt;

        Line(String fullText, int startRow, int endRow, int[] rowCharStart, TerminalRow[] rows, int columns, boolean[] widePad) {
            this.fullText = fullText;
            int len = fullText.length();
            while (len > 0 && fullText.charAt(len - 1) == ' ') len--;
            this.text = fullText.substring(0, len);
            this.startRow = startRow;
            this.endRow = endRow;
            this.rowCharStart = rowCharStart;
            this.rows = rows;
            this.columns = columns;
            this.widePad = widePad;
        }

        /** Char offset in {@link #fullText} of the cell at (column,row), or -1 if the row is outside this line. */
        public int charIndexAt(int column, int row) {
            if (row < startRow || row > endRow) return -1;
            int i = row - startRow;
            int col = Math.max(0, Math.min(column, columns));
            return rowCharStart[i] + rows[i].findStartOfColumn(col);
        }

        /** The first index {@code >= from} whose char isn't a blank, or {@code fullText.length()} (memoized per start). */
        int nextNonBlank(int from) {
            if (from == memoFrom) return memoAt;
            int k = Math.max(0, from);
            while (k < fullText.length() && fullText.charAt(k) == ' ') k++;
            memoFrom = from;
            memoAt = k;
            return k;
        }
    }

    private ScreenText() {
    }

    /** The logical line containing {@code row} (clamped to the screen + scrollback). */
    public static Line logicalLine(TerminalEmulator emulator, int row) {
        TerminalBuffer screen = emulator.getScreen();
        int minRow = -screen.getActiveTranscriptRows();
        int maxRow = emulator.mRows - 1;
        if (row < minRow) row = minRow;
        if (row > maxRow) row = maxRow;
        int start = row;
        while (start > minRow && screen.getLineWrap(start - 1)) start--;
        int end = row;
        while (end < maxRow && screen.getLineWrap(end)) end++;
        int n = end - start + 1;
        int[] starts = new int[n];
        TerminalRow[] rows = new TerminalRow[n];
        boolean[] pad = new boolean[n];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            TerminalRow r = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(start + i));
            rows[i] = r;
            starts[i] = sb.length();
            int used = r.getSpaceUsed();
            // F-3 (0.4): a row that wrapped because a wide character didn't fit ends in a padding cell, not a space.
            if (i < n - 1 && screen.getLineWidePad(start + i)) {
                used = r.findStartOfColumn(emulator.mColumns - 1);
                pad[i] = true;
            }
            sb.append(r.mText, 0, used);
        }
        return new Line(sb.toString(), start, end, starts, rows, emulator.mColumns, pad);
    }

    /**
     * Text of the cursor's shell line up to (not including) the cursor cell: the logical line from its first row, or
     * from just after the last confirmed stale join above the cursor's row ({@link #shellStart}; vc31, W-1).
     */
    public static String textBeforeCursor(TerminalEmulator emulator) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        int idx = cursorIndex(emulator, line, cy);
        int a = line.rowCharStart[shellStart(line, cy - line.startRow)];
        if (idx <= a) return "";
        return line.fullText.substring(a, Math.min(idx, line.fullText.length()));
    }

    /**
     * 0.5 (term05): the cursor's char index in {@code line}; just past the cursor cell's character when the emulator is
     * about to auto-wrap ({@link TerminalEmulator#isAboutToAutoWrap}: the last character printed filled the last column,
     * so the cursor is logically after it, e.g. a command typed exactly to the right edge, which 0.4 read without its
     * last character). -1 when the row is outside the line.
     */
    static int cursorIndex(TerminalEmulator emulator, Line line, int cy) {
        int idx = line.charIndexAt(emulator.getCursorCol(), cy);
        if (idx < 0 || !emulator.isAboutToAutoWrap() || idx >= line.fullText.length()) return idx;
        int i = cy - line.startRow;
        int rowEnd = i + 1 < line.rowCharStart.length ? line.rowCharStart[i + 1] : line.fullText.length();
        return Math.min(idx + Character.charCount(line.fullText.codePointAt(idx)), rowEnd);
    }

    /**
     * The cursor's shell line, trailing blanks trimmed: the logical line from the same row {@link #textBeforeCursor}
     * starts at, through ALL rows below (so text after the cursor, even on later rows, is never missed when a chip
     * clears the line first). Pair it with {@link #textBeforeCursor}: it always starts with that text.
     */
    public static String shellLineText(TerminalEmulator emulator) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        int a = line.rowCharStart[shellStart(line, cy - line.startRow)];
        return a < line.text.length() ? line.text.substring(a) : "";
    }

    /**
     * vc31 (review-sec-vc31 V31-2): true when the chip reads above start after a stale join, i.e. not at the logical
     * line's first row. Then the shell's own buffer can't be judged from the screen: a chip must clear the whole line
     * first and nothing may be typed-and-run into it (Files' cd).
     */
    public static boolean shellStartIsCut(TerminalEmulator emulator) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        return shellStart(line, cy - line.startRow) > 0;
    }

    /**
     * TerminalScreen.canTypeCommandNow's screen check (Files' {@code cd -- '<path>'} + Enter): a shell prompt with nothing
     * typed ({@link CdCommand#canTypeAt}), and never after a stale join (vc31 V31-2: the shell's buffer can't be judged
     * from the screen then; the cd is copied instead).
     */
    public static boolean mayTypeCommand(TerminalEmulator emulator) {
        return !shellStartIsCut(emulator) && CdCommand.canTypeAt(shellLineText(emulator), textBeforeCursor(emulator));
    }

    /**
     * 0.5 (term05, review-sec-vc31 W-7): does the cursor's line end in a no-echo secret prompt ({@link NoEchoPrompt})?
     * Checked on {@link #textBeforeCursor} AND on the whole logical line up to the cursor, so a cut there
     * ({@link #shellStart}) never hides a wrapped prompt's words from the guard. Never weaker than the old check (it was
     * the first half); a false positive only hides the text chips until the line changes. ({@link #mayTypeCommand}
     * already refuses after any cut, where both texts differ.)
     */
    public static boolean secretPromptAtCursor(TerminalEmulator emulator) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        int idx = Math.min(cursorIndex(emulator, line, cy), line.fullText.length());
        String whole = idx > 0 ? line.fullText.substring(0, idx) : "";
        return NoEchoPrompt.matches(textBeforeCursor(emulator)) || NoEchoPrompt.matches(whole);
    }

    /**
     * What the user entered when they press Enter at a shell prompt (vc31: review-sec-vc30 W-1 + EMU-F-2, tightened by
     * review-sec-vc31 V31-1): the cursor's whole shell line, trailing blanks trimmed, or "" when the screen can't say for
     * sure. Fail-safe by design: a missed history entry beats a wrong one.
     * <ul>
     *   <li>Rows BELOW the cursor's row count too (EMU-F-2: Enter with the cursor moved back onto an earlier row of a
     *       wrapped command runs the whole line; the old read stopped at the cursor's row and recorded a cut command).</li>
     *   <li>A confirmed stale join ({@link #staleBreakAfter}: the row ends in a blank and the next row starts with the
     *       very same full shell prompt, or with one after rows where nothing was typed) above the cursor's row starts
     *       the line after it: readline's DCH redraw leaves the
     *       wrap flag of a longer line it replaced, and the next prompt joined the previous command (W-1). One below the
     *       cursor's row ends the command there (the 0.3 NIT-05 shape), unless only blanks follow.</li>
     *   <li>Any other join that may be stale ({@link #suspectJoinAfter}: 2+ blanks at a row end, or 1 blank before
     *       prompt-like text such as {@code # rm -rf x}) inside the command's rows → "" (record nothing): it can't be
     *       told from the user's own text ({@code cmd  # comment} wrapping on its two spaces).</li>
     *   <li>0.5 (term05): after the cursor, a right prompt on a one-row line ({@link #rightPromptCut}, W-6) and a faint
     *       autosuggestion ({@link #suggestionCut}, W-5) are cut off at the cursor, or the read is "" when the screen
     *       can't say where the typed text ends.</li>
     * </ul>
     */
    public static String textAtEnter(TerminalEmulator emulator) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        return atEnter(line, cy - line.startRow, false, null, cursorIndex(emulator, line, cy));
    }

    /**
     * TerminalScreen.beforeEnter's read for the history record: {@link #textAtEnter}, except for the cuts ABOVE the
     * cursor's row ({@link #shellStart} in record mode):
     * <ul>
     *   <li>0.5 (term05): no same-prompt (W-1) cut. The emulator's DCH now clears the wrap flag of the row readline
     *       shortens (the W-1 source), and every real bash / zsh capture records the same without that cut
     *       (the QA captures replays); a join that still looks like W-1 can't be told from the user's own prompt string
     *       typed after a space at the wrap point (review-sec-vc31-r V31R-2 rA1, review-sec-vc31-r2 V31R2-2 rB2: the
     *       lastCommand gate could be stale), so it records nothing. vc31's lastCommand gate ({@code ranLast}) is gone.</li>
     *   <li>The nothing-typed cut (zsh PROMPT_SP) counts only when the next row's prompt is exactly {@code lastPrompt},
     *       the prompt of the line Consolu recorded last in this session (review-sec-vc31-r2 V31R2-1: text typed into a
     *       promptless program such as {@code cat}, with a prompt char + space at a row end and then a full-looking
     *       {@code 100% rm -rf x}, recorded {@code rm -rf x}). Null (fresh session, or the last Enter recorded nothing:
     *       TerminalScreen resets it) = no such cut, so nothing is recorded there (a miss, never a wrong entry).</li>
     * </ul>
     * Chips and Files' cd keep the screen-only read ({@link #shellStart}): a cut there already clears the whole line /
     * copies the cd instead of typing it.
     */
    public static String recordAtEnter(TerminalEmulator emulator, String lastPrompt) {
        int cy = emulator.getCursorRow();
        Line line = logicalLine(emulator, cy);
        return atEnter(line, cy - line.startRow, true, lastPrompt, cursorIndex(emulator, line, cy));
    }

    /**
     * 0.5 (term05): the shell prompt that {@code text} (a {@link #recordAtEnter} / {@link #textBeforeCursor} read) starts
     * with, trimmed, exactly as {@link #promptAt} reads a row (TerminalScreen keeps it as the session's lastPrompt), or
     * null when it has none.
     */
    public static String promptOf(String text) {
        if (text == null) return null;
        String h = text.length() > PROMPT_SCAN ? text.substring(0, PROMPT_SCAN) : text;
        if (!PromptParser.isShellPrompt(h)) return null;
        String p = h.substring(0, Math.min(PromptParser.inputStart(h), h.length())).trim();
        return p.isEmpty() ? null : p;
    }

    /**
     * 0.5 (term05, review-sec-vc31-r2 V31R2-2): the session's lastPrompt after an Enter whose {@link #recordAtEnter} read
     * was {@code read}: its prompt when a command is recorded from it, else null (an Enter that records nothing forgets
     * the prompt, so a stale one never confirms a later cut).
     */
    public static String lastPromptAfter(String read) {
        return PromptParser.enteredCommand(read) == null ? null : promptOf(read);
    }

    /** {@link #textAtEnter} on a {@link Line}; {@code c} = the cursor's row index in it (JVM-tested). */
    static String atEnter(Line line, int c) {
        return atEnter(line, c, false, null, -1);
    }

    /** {@link #textAtEnter} ({@code record} false) / {@link #recordAtEnter} ({@code record} true) on a {@link Line}. */
    static String atEnter(Line line, int c, boolean record, String lastPrompt) {
        return atEnter(line, c, record, lastPrompt, -1);
    }

    /**
     * {@link #atEnter}; {@code cursorChar} = the cursor's char index in {@link Line#fullText} (-1 = unknown: no right
     * prompt rule, {@link #rightPromptCut}).
     */
    static String atEnter(Line line, int c, boolean record, String lastPrompt, int cursorChar) {
        int n = line.rowCharStart.length;
        if (c < 0 || c >= n) return "";
        int from = shellStart(line, c, record, lastPrompt);
        String ref = promptAt(line, from);
        int to = n - 1;
        for (int i = from; i < n - 1; i++) {
            if (i >= c) {
                if (line.text.length() <= line.rowCharStart[i + 1]) { // only blanks below: nothing more to read
                    to = i;
                    break;
                }
                if (staleBreakAfter(line, from, i, ref)) { // the next prompt joined below (NIT-05): the command ends here
                    to = i;
                    break;
                }
            }
            if (suspectJoinAfter(line, i)) return "";
        }
        int a = line.rowCharStart[from];
        int b = to + 1 < n ? line.rowCharStart[to + 1] : line.fullText.length();
        if (cursorChar >= 0) {
            boolean oneRow = to == from && c == from;
            int k = oneRow ? rightPromptCut(line, from, cursorChar) : RP_NONE; // W-6: a one-row line may end in a right prompt
            if (k >= 0) {
                b = Math.min(b, k);
            } else {
                int s = suggestionCut(line, c, to, cursorChar, b, oneRow); // W-5: a faint suggestion after the cursor
                if (s == RP_NOTHING) return "";
                if (s >= 0) b = Math.min(b, s);
                else if (k == RP_NOTHING) return "";
            }
        }
        while (b > a && line.fullText.charAt(b - 1) == ' ') b--;
        return line.fullText.substring(a, b);
    }

    /**
     * 0.5 (term05) W-5 (REAL fish 4.6.0 captures, fixture term05-cap7.tsv.gz.b64): fish (and
     * zsh-autosuggestions) draw the rest of a past command after the cursor in a {@link #faint} style (fish's default
     * {@code brblack} = SGR 90, zsh-autosuggestions' {@code fg=8}), and Enter runs only what was typed; the read recorded the
     * suggestion with it ({@code true a} as {@code true aaa bbb ccc}; a chip would have run the longer command). For the
     * read ending at {@code b} (rows {@code c..to}), with the cursor at char {@code ci}:
     * <ul>
     *   <li>no faint non-blank cell from the cursor on → {@link #RP_NONE} (nothing to cut);</li>
     *   <li>the cursor's own cell is faint (fish parks the cursor on the suggestion's first cell, a blank one included:
     *       cap7 fj; Alt-F accepting one word: cap7 fl), and every non-blank cell after it is faint (a dim right prompt
     *       too: cap7 fk), or only a plain tail reaching the right edge follows the faint run on a one-row line (fish's
     *       right prompt, any gap: cap7 fi) → cut at the cursor ({@code ci});</li>
     *   <li>anything else (the cursor moved left or Home into the typed text while a suggestion shows: cap7 fd, fm) →
     *       {@link #RP_NOTHING}: where the typed text ends can't be told from the screen. Fail-safe: a miss, never a wrong
     *       entry.</li>
     * </ul>
     * Residual (documented): the user's own text drawn in such a style (a theme with e.g. bright-black comments; fish's
     * default theme draws only the suggestion so) that starts exactly at the cursor, entered with the cursor moved onto its
     * first cell, records the part before the cursor.
     */
    static int suggestionCut(Line line, int c, int to, int ci, int b, boolean oneRow) {
        String f = line.fullText;
        if (ci < 0 || ci >= b) return RP_NONE;
        int nb = ci;
        while (nb < b && f.charAt(nb) == ' ') nb++;
        if (nb >= b) return RP_NONE; // only blanks after the cursor (the usual Enter): no styles to read
        boolean[] dim = faintChars(line, c, to, ci, b);
        boolean any = false;
        for (int k = ci; k < b && !any; k++) any = f.charAt(k) != ' ' && dim[k - ci];
        if (!any) return RP_NONE;
        if (!dim[0]) return RP_NOTHING;
        int last = ci; // just past the faint run's last non-blank cell
        int k = ci;
        for (; k < b; k++) {
            if (f.charAt(k) == ' ') continue;
            if (!dim[k - ci]) break;
            last = k + 1;
        }
        if (k >= b) return ci;
        // a plain tail after the suggestion: fish only ever draws the suggestion at the END of the input, so on a one-row
        // line a tail reaching the right edge is its right prompt, with any gap (0 when it just fits: cap7 fi#1)
        return oneRow && last > ci && endsAtRightEdge(line, c) ? ci : RP_NOTHING;
    }

    /** W-5 / W-6: row index {@code r}'s last non-blank char is in its last two cells (counted in chars, as W-6 does). */
    static boolean endsAtRightEdge(Line line, int r) {
        String f = line.fullText;
        int a = line.rowCharStart[r];
        int e = r + 1 < line.rowCharStart.length ? line.rowCharStart[r + 1] : f.length();
        int end = e;
        while (end > a && f.charAt(end - 1) == ' ') end--;
        return end > a && e - end <= 1;
    }

    /**
     * W-5: per char of {@link Line#fullText} in {@code [from, b)} (rows {@code c..to} of the line), whether its cell is
     * {@link #faint}; a combining char takes its base cell's style.
     */
    static boolean[] faintChars(Line line, int c, int to, int from, int b) {
        boolean[] out = new boolean[Math.max(0, b - from)];
        if (line.rows == null) return out; // a Line built from text alone (JVM tests): no styles, nothing faint
        int n = line.rowCharStart.length;
        for (int i = Math.max(0, c); i <= to && i < n; i++) {
            TerminalRow row = line.rows[i];
            if (row == null) continue;
            int start = line.rowCharStart[i];
            int len = (i + 1 < n ? line.rowCharStart[i + 1] : line.fullText.length()) - start;
            if (start + len <= from || start >= b) continue;
            int col = 0;
            int k = 0;
            while (k < len) {
                char ch = row.mText[k];
                int cp = ch;
                int step = 1;
                if (Character.isHighSurrogate(ch) && k + 1 < len) {
                    cp = Character.toCodePoint(ch, row.mText[k + 1]);
                    step = 2;
                }
                int w = WcWidth.width(cp);
                int styleCol = Math.min(Math.max(0, w > 0 ? col : col - 1), line.columns - 1);
                boolean fa = faint(row.getStyle(styleCol));
                for (int j = 0; j < step; j++) {
                    int g = start + k + j;
                    if (g >= from && g < b) out[g - from] = fa;
                }
                if (w > 0) col += w;
                k += step;
            }
        }
        return out;
    }

    /**
     * W-5: a cell style that reads as a shell's autosuggestion: SGR 2 (faint), bright black (SGR 90 / 256-color 8: fish's
     * default, zsh-autosuggestions' default), or a dark-to-mid gray (256-color 59, 102, 237-246; 24-bit gray 0x40-0xA0), and
     * not inverse.
     */
    public static boolean faint(long style) {
        int effect = TextStyle.decodeEffect(style);
        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0) return false;
        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0) return true;
        int fg = TextStyle.decodeForeColor(style);
        if ((fg & 0xff000000) == 0xff000000) {
            int r = (fg >> 16) & 0xff, g = (fg >> 8) & 0xff, bl = fg & 0xff;
            int max = Math.max(r, Math.max(g, bl)), min = Math.min(r, Math.min(g, bl));
            return max - min <= 0x10 && max >= 0x40 && max <= 0xa0;
        }
        return fg == 8 || fg == 59 || fg == 102 || (fg >= 237 && fg <= 246);
    }

    /** {@link #rightPromptCut}: no right prompt to cut. */
    static final int RP_NONE = -1;
    /** {@link #rightPromptCut}: a right prompt or the user's own right-aligned text: record nothing. */
    static final int RP_NOTHING = -2;

    /**
     * 0.5 (term05) W-6 (real zsh 5.9 captures p/q, cap6.tsv r1-r9): zsh draws RPROMPT (also fish's
     * right prompt, bash PS1 tricks) right-aligned on a ONE-row line, ending in the last or second-to-last column
     * (ZLE_RPROMPT_INDENT 0 / 1), with blanks between it and the input; the cursor stays in the input. Enter recorded it
     * as part of the command ({@code ": short        /tmp"} for a cwd RPROMPT; a chip would then have run {@code : short
     * /tmp}). For row index {@code r} holding the cursor at char {@code ci}: when text after the cursor reaches those
     * columns and a blank lies between the cursor and it:
     * <ul>
     *   <li>the cursor is on a run of 2+ blank cells before that text (zsh's cursor at the end of the input) → cut at the
     *       cursor (returns {@code ci});</li>
     *   <li>the cursor is on typed text (Home / ← first), on a single blank, or right after a blank → {@link #RP_NOTHING}:
     *       the screen can't tell a right prompt from the user's own right-aligned words (cap6 r6: {@code ": a
     *       zzzz"} with the cursor at Home is the user's own text). Fail-safe: a miss, never a wrong entry.</li>
     *   <li>the cursor is on a word that itself reaches those columns → {@link #RP_NOTHING}: fish draws its right prompt
     *       right after the input when it just fits (REAL fish 4.6.0, cap7 fi#0: {@code true aaa bbb ccc[rp]} with the
     *       cursor on {@code [}; vc31 recorded {@code [rp]} as typed), the same screen as the user's own last word with the
     *       cursor moved left onto it.</li>
     * </ul>
     * Else {@link #RP_NONE}. Residual (documented): the user's own 2+ spaces + text ending in those columns, entered with
     * the cursor moved left onto exactly the first of those spaces, records the part before the cursor.
     */
    static int rightPromptCut(Line line, int r, int ci) {
        String f = line.fullText;
        int a = line.rowCharStart[r];
        int e = r + 1 < line.rowCharStart.length ? line.rowCharStart[r + 1] : f.length();
        if (ci < a || ci >= e) return RP_NONE;
        int end = e;
        while (end > a && f.charAt(end - 1) == ' ') end--;
        if (end <= ci || e - end > 1) return RP_NONE; // nothing after the cursor, or it doesn't reach the right edge
        int blank = f.indexOf(' ', ci);
        // the cursor on a word that reaches the edge: the user's own last word (cursor moved left), or fish's right prompt
        // drawn right after the input with no gap (cap7 fi#0: "ccc[rp]"): can't be told apart (vc31 recorded it)
        if (blank < 0 || blank >= end) return RP_NOTHING;
        if (f.charAt(ci) != ' ' || (ci > a && f.charAt(ci - 1) == ' ')) return RP_NOTHING;
        int s = ci;
        while (s < end && f.charAt(s) == ' ') s++;
        return s - ci >= 2 ? ci : RP_NOTHING;
    }

    /**
     * First row index of the shell's own line holding row index {@code c}: just after the last confirmed stale join
     * ({@link #staleBreakAfter}) above it, scanning from the logical line's first row; 0 when there is none.
     */
    static int shellStart(Line line, int c) {
        return shellStart(line, c, false, null);
    }

    /** {@link #shellStart}; {@code record}: {@link #recordAtEnter}'s cuts ({@link #staleBreakAfter} in record mode). */
    static int shellStart(Line line, int c, boolean record, String lastPrompt) {
        int n = line.rowCharStart.length;
        int s = 0;
        String ref = promptAt(line, 0);
        for (int i = 0; i < Math.min(c, n - 1); i++) {
            if (staleBreakAfter(line, s, i, ref, record, lastPrompt)) {
                s = i + 1;
                ref = promptAt(line, s);
            }
        }
        return s;
    }

    /** Blank cells at the end of row index {@code i} (not the line's last row) as joined; a wide-char pad isn't counted. */
    static int trailingBlanks(Line line, int i) {
        int a = line.rowCharStart[i];
        int b = line.rowCharStart[i + 1];
        int k = 0;
        while (b - 1 - k >= a && line.fullText.charAt(b - 1 - k) == ' ') k++;
        return k;
    }

    /** PromptParser reads at most 120 chars (+1 for its end check): enough of the line from row index {@code r} (V31-3). */
    static final int PROMPT_SCAN = 121;

    /** The text from the start of row index {@code r}, cut to {@link #PROMPT_SCAN} chars (vc31 V31-3: no quadratic copies). */
    static String head(Line line, int r) {
        int a = line.rowCharStart[r];
        return line.fullText.substring(a, Math.min(line.fullText.length(), a + PROMPT_SCAN));
    }

    /** The shell prompt that row index {@code r} starts with ("consolu-testbed:/tmp$"), trimmed, or null. */
    static String promptAt(Line line, int r) {
        String h = head(line, r);
        if (!PromptParser.isShellPrompt(h)) return null;
        return h.substring(0, Math.min(PromptParser.inputStart(h), h.length())).trim();
    }

    /**
     * vc31: the join after row index {@code i} (in a shell line read starting at row index {@code s}, whose prompt is
     * {@code ref}, null if row {@code s} has none) is a stale one for sure. The row ends in at least one blank cell (a
     * shell wraps a line by printing through the last column, so a soft-wrapped row is full unless the user typed a
     * space there), the next row starts with a FULL shell prompt ({@link #isFullPrompt}), and either
     * <ul>
     *   <li>that prompt is exactly {@code ref} (W-1: the previous command's row kept its wrap flag and the same prompt
     *       joined it), or</li>
     *   <li>nothing was typed in rows {@code s..i} ({@link #noInput}: zsh's PROMPT_SP row after output without a final
     *       newline, whose {@code %} / {@code #} mark reads as a bare prompt with only blanks after it; an empty
     *       prompt).</li>
     * </ul>
     * A user's own text that looks like a prompt ({@code # rm -rf x}, {@code $ git st}: bare, never full) or a full one
     * after typed input that isn't the line's own prompt is never a break (review-sec-vc31 V31-1/V31-2).
     */
    static boolean staleBreakAfter(Line line, int s, int i, String ref) {
        return staleBreakAfter(line, s, i, ref, false, null);
    }

    /**
     * {@link #staleBreakAfter}; with {@code record} (0.5, term05; {@link #recordAtEnter}): only the nothing-typed cut, and
     * only when the next row's prompt is exactly {@code lastPrompt} (V31R2-1). The same-prompt (W-1) cut and vc31's
     * lastCommand gate are gone from the record read: DCH no longer leaves those joins, and what still looks like one
     * records nothing (V31R2-2).
     */
    static boolean staleBreakAfter(Line line, int s, int i, String ref, boolean record, String lastPrompt) {
        if (i < s || i < 0 || i >= line.rowCharStart.length - 1 || trailingBlanks(line, i) < 1) return false;
        String p = promptAt(line, i + 1);
        if (!isFullPrompt(p)) return false;
        if (record) return p.equals(lastPrompt) && noInput(line, s, i);
        return noInput(line, s, i) || p.equals(ref);
    }

    /**
     * vc31 (V31-1): a prompt with a letter or digit in it ("consolu-testbed:/tmp$", "root@h:~#", "➜  app git:(main)"),
     * not a bare "$" / "#" / "%" / "❯" that a user's own comment or pasted text starts with.
     */
    static boolean isFullPrompt(String p) {
        if (p == null) return false;
        for (int k = 0; k < p.length(); k++) if (Character.isLetterOrDigit(p.charAt(k))) return true;
        return false;
    }

    /**
     * vc31: nothing was typed in rows {@code s..i}: row {@code s} starts with a recognised SHELL prompt and only blank
     * cells follow it there. Anything else (program output, a REPL's {@code >>> }, bash PS2 {@code > }, fish's
     * {@code ~> }, a PS1 the parser can't read) may hold typed text, so it is never "nothing typed" (review-sec-vc31-r
     * V31R-1: those rows let a 1-blank wrap before {@code 100% rm -rf x} record {@code rm -rf x}). Stops at the first
     * typed character (no quadratic scans, V31-3).
     */
    static boolean noInput(Line line, int s, int i) {
        int a = line.rowCharStart[s];
        int b = line.rowCharStart[i + 1];
        String h = line.fullText.substring(a, Math.min(b, a + PROMPT_SCAN));
        if (!PromptParser.isShellPrompt(h)) return false;
        return line.nextNonBlank(a + PromptParser.inputStart(h)) >= b;
    }

    /**
     * vc31: the join after row index {@code i} may be stale: the row ends in 2+ blank cells, or in exactly one blank
     * cell with prompt-like text next. A soft wrap rarely looks like that, the user's own spaces at the wrap point do;
     * Enter records nothing when such a join isn't confirmed ({@link #staleBreakAfter}).
     * 0.5 (term05) F-3z: also exactly one blank cell before a WIDE character on a row without a marked pad: zsh draws its
     * wide-char padding as a plain space with {@code zle_highlight=(none)} (its default inverse-space pad is marked by
     * the emulator, like bash's unwritten one, so a blank before a marked pad is the user's own), which can't be told
     * from the user's own space in the last column (real captures u / v: the same screen,
     * {@code "aaa 中"} vs {@code "aaa中"} in the shell's history).
     */
    static boolean suspectJoinAfter(Line line, int i) {
        if (i < 0 || i >= line.rowCharStart.length - 1) return false;
        int k = trailingBlanks(line, i);
        return k >= 2 || (k == 1 && (PromptParser.isShellPrompt(head(line, i + 1)) || (!line.widePad[i] && startsWide(line, i + 1))));
    }

    /** 0.5 (term05): row index {@code r} starts with a wide (2-column) character. */
    static boolean startsWide(Line line, int r) {
        int a = line.rowCharStart[r];
        return a < line.fullText.length() && WcWidth.width(line.fullText.codePointAt(a)) == 2;
    }
}
