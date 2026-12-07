package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu 1.2, term12): the find bar's pure decisions (no android.*; JVM-tested in test/jvm/term12
 * TermSearchRulesTest). {@link TermSearchBar} and {@link TerminalScreen} call these.
 * <ul>
 *   <li>E46-3: keys that arrive before the keyboard has bound to the query field go straight into the query
 *       ({@link #preImeTakes}).</li>
 *   <li>SEC45C-3: a multi-character key event (ACTION_MULTIPLE) that strayed to the terminal goes into the query
 *       character by character ({@link #strayText}).</li>
 *   <li>SEC45C-2 / N3: "the terminal was chosen" holds only once focus really left the field ({@link #terminalChosen}).</li>
 *   <li>E46-1 / UX45B-3: one full row, one compact row (count inside the field's end, 40 dp controls) or two rows
 *       ({@link #barLayout}); the terminal keeps at least {@link #MIN_TERMINAL_ROWS} rows under the bar
 *       ({@link #crowded}).</li>
 *   <li>UX45-10: one trim notice per burst of scrollback trims ({@link TrimNotice}).</li>
 * </ul>
 */
public final class TermSearchRules {

    private TermSearchRules() {
    }

    // ------------------------------------------------------------------ E46-3

    /**
     * How long after the bar opens a key the keyboard hasn't bound to the field yet is taken straight into the query.
     * Long enough for a slow IME restart (Gboard on an emulator took ~0.3-0.9 s in vc46 traces), short enough that a
     * keyboard that never binds (a hardware keyboard only) stops being special-cased.
     */
    public static final long IME_BIND_GRACE_MS = 1500;

    /**
     * E46-3: a key event reaching the query field (onKeyPreIme) before the soft keyboard has bound to it — the window
     * where the keyboard is still restarting on the field and would otherwise commit the key to the terminal's dead
     * input connection (lost). Taken = inserted into the query by the bar itself, in order, so the IME never sees it.
     * Only printable, unmodified, non-system keys; Enter, Esc, Tab, arrows, Ctrl/Alt/Meta chords keep their normal path.
     *
     * @param imeBound     the keyboard already talks to the field (its input connection got a call)
     * @param sinceOpenMs  ms since the bar opened (negative = unknown → not taken)
     * @param unicodeChar  {@code KeyEvent.getUnicodeChar(metaState)} (0 = not printable)
     */
    public static boolean preImeTakes(boolean imeBound, long sinceOpenMs, int unicodeChar, boolean systemKey,
                                      boolean ctrl, boolean alt, boolean meta) {
        if (imeBound) return false;
        if (sinceOpenMs < 0 || sinceOpenMs > IME_BIND_GRACE_MS) return false;
        if (systemKey || ctrl || alt || meta) return false;
        return TermTextScale.searchFieldTakes(unicodeChar, false);
    }

    /**
     * 1.2.2 fix55 (E47-1 / DC-2): as {@link #preImeTakes(boolean, long, int, boolean, boolean, boolean, boolean)}, plus:
     * a key from no physical keyboard ({@code virtualDevice}: an injected / virtual key — adb input, a test driver, an
     * accessibility tool) is taken at ANY time the field holds focus, with no timer. Such keys never come from the soft
     * keyboard itself (an IME's own key events are delivered after the pre-IME pass), so nothing the user types on the
     * keyboard changes; but handing them to an IME that may still hold an inactive input connection lost them (vc48:
     * E47-1 2/5, DC-2 5/20 on the emulator, "…on inactive InputConnection" in logcat). A physical keyboard keeps the
     * timed rule, so its IME (e.g. a zh composition) gets keys once it has bound (rev-vc48 R48-7).
     */
    public static boolean preImeTakes(boolean virtualDevice, boolean imeBound, long sinceOpenMs, int unicodeChar,
                                      boolean systemKey, boolean ctrl, boolean alt, boolean meta) {
        if (virtualDevice) {
            if (systemKey || ctrl || alt || meta) return false;
            return TermTextScale.searchFieldTakes(unicodeChar, false);
        }
        return preImeTakes(imeBound, sinceOpenMs, unicodeChar, systemKey, ctrl, alt, meta);
    }

    /**
     * 1.2.2 fix55 (DC-2): a virtual key ({@link #preImeTakes(boolean, boolean, long, int, boolean, boolean, boolean, boolean)})
     * reaching the TERMINAL before the IME while the find bar is open and the user didn't choose the terminal: it strays to
     * the query there and then (the field takes it and focus), instead of going through an IME bound to the terminal.
     */
    public static boolean strayBeforeIme(boolean searchOpen, boolean terminalChosen, boolean terminalFocused,
                                         boolean virtualDevice, int unicodeChar, boolean systemKey, boolean ctrl,
                                         boolean alt, boolean meta) {
        if (!searchOpen || terminalChosen || !terminalFocused || !virtualDevice) return false;
        if (systemKey || ctrl || alt || meta) return false;
        return TermTextScale.searchFieldTakes(unicodeChar, false);
    }

    // ------------------------------------------------------------------ SEC45C-3

    /**
     * SEC45C-3: the code points of a multi-character key event's text ({@code KeyEvent.getCharacters()}) that the query
     * takes, in order (printable only; control characters dropped). Empty for null / empty text.
     */
    public static int[] strayText(String characters) {
        if (characters == null || characters.isEmpty()) return new int[0];
        int[] all = characters.codePoints().toArray();
        int n = 0;
        for (int cp : all) if (TermTextScale.searchFieldTakes(cp, false)) all[n++] = cp;
        int[] out = new int[n];
        System.arraycopy(all, 0, out, 0, n);
        return out;
    }

    // ------------------------------------------------------------------ SEC45C-2 / N3

    /**
     * SEC45C-2 / N3: after a "choose the terminal" action (a tap on it, a key-bar key, the keyboard button, an app action
     * that writes to the shell) the guard is off only if the query field really lost focus; a tap that left the focus on
     * the field (it was refused, or a long-press menu took it) keeps typed keys going to the query.
     */
    public static boolean terminalChosen(boolean requested, boolean fieldStillFocused) {
        return requested && !fieldStillFocused;
    }

    // ------------------------------------------------------------------ E46-1 / UX45B-3

    /** {@link #barLayout}: field · count · Aa · ↑ · ↓ · ✕ on one row (48 dp controls, count beside the field). */
    public static final int ROW_FULL = 0;
    /** {@link #barLayout}: one row, the count drawn inside the field's end, Aa ↑ ↓ ✕ at {@link #COMPACT_CONTROL_DP}. */
    public static final int ROW_COMPACT = 1;
    /** {@link #barLayout}: two rows (field + ✕; count, Aa, ↑, ↓) — the fallback when even the compact row won't fit. */
    public static final int STACKED = 2;

    /** Compact-row control size: under 48 dp only when the row needs it, never under 40 dp (the lane's floor). */
    public static final int COMPACT_CONTROL_DP = 44;
    /** The least typing room the compact row leaves the field next to a typical count (dp). */
    public static final int COMPACT_TYPE_MIN_DP = 48;

    /**
     * E46-1 / UX45B-3: which row layout fits {@code inner} px (the bar's width inside its padding).
     *
     * @param fullStacks   {@link TermTextScale#stackSearchBar} for the full row (unchanged 1.1 rule)
     * @param compactFixed Aa + ↑ ↓ ✕ at the compact size (px)
     * @param typicalCount the compact count's typical width (「99 / 999」, px); wider counts shrink the typing room
     * @param typeMin      the least typing room next to the count (px)
     * @param shortHint    the short hint's width (「Search」 / 「搜尋」, px): an empty query shows no count
     */
    public static int barLayout(boolean fullStacks, float inner, float compactFixed, float typicalCount, float typeMin,
                                float shortHint) {
        if (!fullStacks || !(inner > 0f)) return ROW_FULL;
        float room = inner - compactFixed;
        return room >= Math.max(shortHint, typeMin + typicalCount) ? ROW_COMPACT : STACKED;
    }

    /** E46-1: the compact row shows the short hint when the full hint doesn't fit next to its controls. */
    public static boolean shortHint(int layout, float inner, float compactFixed, float longHint) {
        return layout == ROW_COMPACT && inner - compactFixed < longHint;
    }

    // ------------------------------------------------------------------ 1.2 fix52 (ux-vc47 UX47-1)

    /** {@link #compactCount}: the count as it is (「523 / 10000+」). */
    public static final int COUNT_FULL = 0;
    /** {@link #compactCount}: the total shortened (「523 / 10K+」 / 「523 / 1萬+」, see {@link #shortTotalUnit}). */
    public static final int COUNT_SHORT = 1;
    /** {@link #compactCount}: even the short count leaves under {@code typeMin} for typing → two rows. */
    public static final int COUNT_STACK = 2;

    /**
     * UX47-1: on the compact row the count is drawn over the field's end, so a wide count (「523 / 10000+」 at Largest on
     * 360 dp) used to leave the query text under 48 dp. {@code room} = the field's width on the compact row (inner width
     * minus Aa ↑ ↓ ✕, px); {@code fullCount} / {@code shortCount} = the two count texts' widths with padding (px);
     * {@code typeMin} = the least typing room (px, {@link #COMPACT_TYPE_MIN_DP}). "Not measured" is handled by
     * {@link #compactCountPlan}. TalkBack always hears the full count (contentDescription), whatever is shown.
     */
    public static int compactCount(float room, float fullCount, float shortCount, float typeMin) {
        if (room - fullCount >= typeMin) return COUNT_FULL;
        if (room - shortCount >= typeMin) return COUNT_SHORT;
        return COUNT_STACK;
    }

    /** {@link #compactCountPlan}: plan = size index × PLAN_SIZE + count mode. */
    public static final int PLAN_SIZE = 4;

    /**
     * UX47-1: the compact row's control size and count form for a count: from the current size index {@code from} down
     * through the smaller sizes ({@code fixedPx[i]} = Aa ↑ ↓ ✕ at size i, largest first), the first size where the full or
     * else the short count leaves {@code typeMin} for typing → {@code i * PLAN_SIZE + COUNT_FULL|COUNT_SHORT}; none → -1
     * (two rows). Not measured ({@code inner} ≤ 0) → {@code from} with the full count.
     */
    public static int compactCountPlan(float inner, float[] fixedPx, int from, float fullCount, float shortCount, float typeMin) {
        if (!(inner > 0f)) return from * PLAN_SIZE + COUNT_FULL;
        for (int i = Math.max(0, from); i < fixedPx.length; i++) {
            int mode = compactCount(inner - fixedPx[i], fullCount, shortCount, typeMin);
            if (mode != COUNT_STACK) return i * PLAN_SIZE + mode;
        }
        return -1;
    }

    /**
     * UX47-1: the unit the short total counts in: 0 = shown exactly (under 1,000); 1,000 (EN 「1K+」, zh 「1千+」); or, in
     * Chinese, 10,000 from 10,000 up (「1萬+」 — 萬 is how Taiwan counts it). The shown value is {@code total / unit},
     * rounded down, always with "+" (at least that many).
     */
    public static int shortTotalUnit(int total, boolean zh) {
        if (total < 1000) return 0;
        return zh && total >= 10000 ? 10000 : 1000;
    }

    /** E46-1: the terminal keeps at least this many text rows visible under the open bar. */
    public static final int MIN_TERMINAL_ROWS = 3;

    /**
     * E46-1: with the bar open, fewer than {@link #MIN_TERMINAL_ROWS} rows would stay visible under it in
     * {@code visiblePx} (terminal height minus the part the bar covers) → the screen hides its optional chrome (tabs,
     * suggestion row) while the bar is open. {@code cellPx} ≤ 0 (not measured) → not crowded.
     */
    public static boolean crowded(int visiblePx, int cellPx) {
        if (cellPx <= 0) return false;
        return Math.max(0, visiblePx) / cellPx < MIN_TERMINAL_ROWS;
    }

    // ------------------------------------------------------------------ 1.2.1 fix54 (E47-1 / DC-2)

    /**
     * E47-1: how long the soft keyboard must have been on screen before the keyboard's calls on the field count as
     * "bound". Until then a printable key is still taken straight into the query ({@link #preImeTakes}).
     */
    public static final long IME_SETTLE_MS = 300;

    /**
     * E47-1 (vc47: IME hidden → ⋮ › Search → 「xyz」 kept 「xy」 4/5): a keyboard that was hidden asks about the new field
     * (getTextBeforeCursor at startInput) at once, long before its window is up; the vc47 rule counted that first call
     * as "bound", so the next keys went to the keyboard while it was still coming up, and the key that met the show was
     * lost. Bound now = the keyboard really edited the field (a commit / composing text / key from it: {@code edited}),
     * or it asked ({@code queried}) AND its window has been visible for {@link #IME_SETTLE_MS} ({@code shownForMs}; -1 =
     * not visible). A keyboard already up when the bar opens counts as settled at once, so the IME-up path (DC-1 20/20)
     * is unchanged.
     */
    public static boolean imeBound(boolean edited, boolean queried, long shownForMs) {
        if (edited) return true;
        return queried && shownForMs >= IME_SETTLE_MS;
    }

    /**
     * DC-2: ✕ hides the soft keyboard only when the query field had focus; with the terminal chosen the keyboard is
     * serving the shell and stays (vc47 hid it on every close, so a reopen always took the slow IME-hidden path).
     */
    public static boolean closeHidesIme(boolean fieldHadFocus) {
        return fieldHadFocus;
    }

    /**
     * 1.2.2 fix55 (DC-2 diagnosis): a one-line caller chain for the find log: "SimpleClass.method" for at most {@code max}
     * frames, " < " between, no file names, line numbers or values (so nothing typed can ever appear in it).
     */
    public static String callerLine(StackTraceElement[] st, int max) {
        if (st == null || st.length == 0 || max <= 0) return "?";
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (StackTraceElement f : st) {
            if (n >= max) break;
            String c = f.getClassName();
            int dot = c.lastIndexOf('.');
            if (dot >= 0) c = c.substring(dot + 1);
            if (n > 0) b.append(" < ");
            b.append(c).append('.').append(f.getMethodName());
            n++;
        }
        return b.toString();
    }

    /**
     * DC-2: the query field lost focus while the bar is open and the terminal wasn't chosen (no tap / key-bar key /
     * keyboard button): the field takes focus back, but only in touch mode and only when the focus went to the terminal
     * itself (a sheet, a dialog, keyboard navigation or a long-press text selection keep it).
     */
    public static boolean refocusField(boolean barOpen, boolean barShown, boolean terminalChosen, boolean terminalFocused,
                                       boolean touchMode, boolean fieldFocused, boolean terminalSelecting) {
        return barOpen && barShown && !terminalChosen && terminalFocused && touchMode && !fieldFocused && !terminalSelecting;
    }

    /**
     * E47-2: reopening the bar with the old query (no new text given) selects it all, so typing replaces it; it stays in
     * the field (a tap or an arrow key keeps it).
     */
    public static boolean selectOldQuery(boolean initialGiven, int queryLength) {
        return !initialGiven && queryLength > 0;
    }

    // ------------------------------------------------------------------ 1.2.1 fix54 (E46-1 / DC-5, E47-3)

    /** {@link #roomPlan}: the tabs + suggestion row step aside while the bar is open. */
    public static final int ROOM_HIDE_CHROME = 1;
    /** {@link #roomPlan}: the key bar steps aside too (only while the query field is the input). */
    public static final int ROOM_HIDE_KEYS = 2;
    /**
     * {@link #roomPlan}: the bar itself steps aside (the terminal is the input and the soft keyboard is up) rather than
     * being squeezed by the short frame. Not a 48 dp guarantee: the compact row's own 44/40 dp steps and a focused query
     * field in a very short frame remain (named gap R48-5).
     */
    public static final int ROOM_PARK_BAR = 4;

    /** 1.2.5 fix58: the shortest gap between two "query is at its limit" toasts. */
    public static final long LIMIT_TOAST_GAP_MS = 3_000L;

    /**
     * 1.2.5 fix58 (rev-vc52 S1): the next index in the find bar's Tab ring, wrapping both ways.
     * @return -1 when {@code at} isn't in a ring of size {@code n} (Android's own search decides)
     */
    public static int ringStep(int at, int n, boolean forward) {
        if (n <= 0 || at < 0 || at >= n) return -1;
        return forward ? (at + 1) % n : (at - 1 + n) % n;
    }

    /** {@code android.view.KeyEvent.KEYCODE_TAB} (this class stays android-free; Fix60Test checks it equals KeyRouting's). */
    public static final int KEYCODE_TAB = 61;

    /**
     * 1.2.7 fix60 (C39 DC-10): a key on the query field that steps focus inside the bar: +1 Tab, -1 Shift+Tab, 0 = not
     * ours (Ctrl / Alt / Meta + Tab are left to the normal path — from the field Ctrl+Tab does nothing, as in base,
     * since the workspace's chrome chord isn't taken from a text field (rev-vc54b NIT-1) — and every other key).
     */
    public static int fieldTabStep(int keyCode, boolean shift, boolean ctrl, boolean alt, boolean meta) {
        if (keyCode != KEYCODE_TAB || ctrl || alt || meta) return 0;
        return shift ? -1 : 1;
    }

    /**
     * 1.2.6 fix59: the next usable control after {@code at} in the bar's full order (field · Aa · ↑ · ↓ · ✕), wrapping;
     * {@code at} itself may be unusable (a focused ↑ / ↓ just disabled). -1 = {@code at} isn't in the bar or none usable.
     */
    public static int ringNext(int at, boolean[] usable, boolean forward) {
        int n = usable == null ? 0 : usable.length;
        if (n == 0 || at < 0 || at >= n) return -1;
        for (int k = 1; k <= n; k++) {
            int j = forward ? (at + k) % n : (at - k + n) % n;
            if (usable[j]) return j;
        }
        return -1;
    }

    /**
     * E46-1 / E47-3: what steps aside so that the terminal keeps {@link #MIN_TERMINAL_ROWS} rows under the open bar and
     * the bar keeps its natural height (every control 48 dp).
     *
     * @param terminalPx     the terminal's height with everything this rule hid back on screen (baseline: no flip-flop)
     * @param coverPx        how far the bar at its natural height reaches into the terminal (top margin + height)
     * @param chromePx       tabs + suggestion row heights (0 = not shown anyway)
     * @param keyBarPx       the key bar's height
     * @param terminalChosen the terminal is the input (tap / key-bar key / keyboard button) and the field has no focus
     * @param cellPx         one text row (≤ 0 = not measured → nothing hidden)
     * @return a mask of {@link #ROOM_HIDE_CHROME}, {@link #ROOM_HIDE_KEYS}, {@link #ROOM_PARK_BAR} (0 = all on screen)
     */
    public static int roomPlan(int terminalPx, int coverPx, int chromePx, int keyBarPx, boolean terminalChosen, int cellPx) {
        if (cellPx <= 0 || terminalPx <= 0 || coverPx <= 0) return 0;
        int need = MIN_TERMINAL_ROWS * cellPx;
        int chrome = Math.max(0, chromePx), keys = Math.max(0, keyBarPx);
        if (terminalPx - coverPx >= need) return 0;
        if (terminalPx + chrome - coverPx >= need) return ROOM_HIDE_CHROME;
        // The terminal is the input: its key bar stays; the bar steps aside instead of squeezing its controls (E47-3)
        // and comes back when the room does or the field is used again (⋮ › Search).
        if (terminalChosen) return ROOM_PARK_BAR;
        // The query is the input: the key bar's keys only type into the shell, so it steps aside too (E46-1 / DC-5).
        return ROOM_HIDE_CHROME | ROOM_HIDE_KEYS;
    }

    /**
     * 1.2.3 fix56 (E47-1 / DC-2, dev-emu-vc49): what must step aside DURING a measure pass so the terminal frame holding a
     * focused query field never measures shorter than {@code minPx}. Android clears focus from every view inside an
     * ancestor laid out at 0 size (View.sizeChange → clearFocus, seen in the vc49 diagnostic line); with the keyboard
     * coming up at Largest text the key bar + chrome took the whole height, the field lost focus, and keys typed in that
     * gap went to an input method with no live connection (dropped). {@link #roomPlan} can't help there: it is posted
     * after the layout, and it decides nothing for a 0-height terminal.
     *
     * @return the {@link #ROOM_HIDE_CHROME} / {@link #ROOM_HIDE_KEYS} bits not yet in {@code room} (0 = nothing to do)
     */
    public static int frameGuard(boolean open, boolean fieldFocused, boolean barShown, int room, int frameMeasuredPx, int minPx) {
        if (!open || !fieldFocused || !barShown || minPx <= 0 || frameMeasuredPx >= minPx) return 0;
        return (ROOM_HIDE_CHROME | ROOM_HIDE_KEYS) & ~room;
    }

    /**
     * 1.2.4 fix57 (dev-emu-vc50 E47-1 / DC-2): where the cursor goes after a key typed into the query replaced [a, b):
     * right after what actually went in (the field's length cap may have dropped it), clamped to the text.
     */
    public static int cursorAfterInsert(int a, int b, int lengthBefore, int lengthAfter) {
        int before = Math.max(0, lengthBefore);
        int lo = Math.min(before, Math.max(0, Math.min(a, b))), hi = Math.min(before, Math.max(0, Math.max(a, b)));
        int inserted = Math.max(0, lengthAfter - (before - (hi - lo)));
        return Math.max(0, Math.min(lengthAfter, lo + inserted));
    }

    /** 1.2.3 fix56 (rev-vc50 S2): the frame guard's minimum: the bar's last cover (0 = unknown), never below the floor. */
    public static int guardMinPx(int floorPx, int lastCoverPx) {
        return Math.max(floorPx, Math.max(0, lastCoverPx));
    }

    /** E46-1: whole text rows visible under the bar for a {@link #roomPlan} result (tests / diagnostics). */
    public static int rowsUnder(int terminalPx, int coverPx, int chromePx, int keyBarPx, int plan, int cellPx) {
        if (cellPx <= 0) return 0;
        if ((plan & ROOM_PARK_BAR) != 0) coverPx = 0;
        int px = terminalPx - coverPx + ((plan & ROOM_HIDE_CHROME) != 0 ? Math.max(0, chromePx) : 0)
            + ((plan & ROOM_HIDE_KEYS) != 0 ? Math.max(0, keyBarPx) : 0);
        return Math.max(0, px) / cellPx;
    }

    // ------------------------------------------------------------------ UX45-10

    /** Trims closer together than this belong to one burst (one notice). */
    public static final long TRIM_BURST_MS = 30_000;

    /**
     * UX45-10: per screen, whether a scrollback trim shows the notice: the first trim of a burst does; trims within
     * {@link #TRIM_BURST_MS} of the previous one (the same memory-pressure wave, budget cuts in a row) don't. A trim with
     * nothing dropped is no trim.
     */
    public static final class TrimNotice {
        private long mLast = Long.MIN_VALUE;

        /** @return true = show the notice now. */
        public boolean onTrim(long nowMs, int droppedRows) {
            if (droppedRows <= 0) return false;
            boolean show = mLast == Long.MIN_VALUE || nowMs - mLast > TRIM_BURST_MS || nowMs < mLast;
            mLast = nowMs;
            return show;
        }

        /** Another session is shown: its first trim notices again. */
        public void reset() {
            mLast = Long.MIN_VALUE;
        }
    }
}
