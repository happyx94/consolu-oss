package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Lu Labs (Consolu 1.1, term11, SEC39-1): how many terminal rows each session may keep, app-wide. Pure Java (JVM-tested,
 * test/jvm/term11 ScrollbackBudgetTest).
 * <p>
 * Rows are Termux "total rows" (screen + scrollback). A full row costs ~0.92 KB at 80 columns and ~2.19 KB at 200
 * (term10's measurement), and rows are allocated only as output reaches them, so these are caps, not allocations.
 * <ul>
 *   <li><b>Budget</b> ({@link #caps}): at most {@link #TOTAL_ROWS} across every session. The foreground session (the one
 *       shown last) keeps up to {@link #FOREGROUND_ROWS}; the others share the rest equally, each capped at
 *       {@link #FOREGROUND_ROWS} and never below {@link #MIN_ROWS} (with more than
 *       {@code (TOTAL_ROWS - FOREGROUND_ROWS) / MIN_ROWS} = 60 background sessions the floor wins, so the total may then
 *       pass the budget by design: every shell keeps a usable scrollback). With 4 sessions or fewer nobody is cut.</li>
 *   <li><b>Memory pressure</b> ({@link #trimPlan}): on onTrimMemory the background sessions keep only their newest
 *       {@link #trimKeepBackground} scrollback rows, oldest-shown first. The foreground session is touched only once the
 *       app is in the background ({@link #TRIM_BACKGROUND} and up) and only above the rows the user is scrolled into
 *       plus one screen ({@link #trimKeepForeground}); its visible screen is never touched; never while text is selected.
 *       A trim drops content only: capacity stays at the budget, so a session can fill up again later. fix48: a
 *       background session another attached screen shows keeps the rows that screen is scrolled into
 *       ({@link #trimKeepViewed}), and none while text is selected there.</li>
 * </ul>
 */
public final class ScrollbackBudget {

    /** App-wide row budget (all sessions together). 40,000 rows ≈ 37 MB at 80 columns, ≈ 88 MB at 200, when all full. */
    public static final int TOTAL_ROWS = 40_000;
    /** The foreground session's cap: = TerminalScreen.DEFAULT_TRANSCRIPT_ROWS (1.0's per-session cap; test-pinned). */
    public static final int FOREGROUND_ROWS = 10_000;
    /** A background session never gets less than this (also > Termux's 100-row minimum). */
    public static final int MIN_ROWS = 500;

    /** android.content.ComponentCallbacks2 levels (copied: this class stays free of android.*). */
    public static final int TRIM_RUNNING_MODERATE = 5, TRIM_RUNNING_LOW = 10, TRIM_RUNNING_CRITICAL = 15,
        TRIM_UI_HIDDEN = 20, TRIM_BACKGROUND = 40, TRIM_MODERATE = 60, TRIM_COMPLETE = 80;

    /** "No trim" for {@link #trimKeepBackground} / {@link #trimKeepForeground}. */
    public static final int NO_TRIM = -1;

    private ScrollbackBudget() {
    }

    /** The cap of each background session when {@code sessions} exist and one of them is the foreground one. */
    public static int backgroundShare(int sessions, boolean hasForeground) {
        int bg = sessions - (hasForeground ? 1 : 0);
        if (bg <= 0) return FOREGROUND_ROWS;
        int room = TOTAL_ROWS - (hasForeground ? FOREGROUND_ROWS : 0);
        return Math.max(MIN_ROWS, Math.min(FOREGROUND_ROWS, room / bg));
    }

    /**
     * Caps for {@code n} sessions; {@code foreground} = the index of the foreground session or -1 (none shown yet).
     * Sum ≤ {@link #TOTAL_ROWS} whenever {@code n - 1 ≤ 60} (see the class note).
     */
    public static int[] caps(int n, int foreground) {
        int[] out = new int[Math.max(0, n)];
        boolean fg = foreground >= 0 && foreground < n;
        int share = backgroundShare(n, fg);
        Arrays.fill(out, share);
        if (fg) out[foreground] = FOREGROUND_ROWS;
        return out;
    }

    /** Scrollback rows a BACKGROUND session keeps at {@code level}, or {@link #NO_TRIM}. Most severe = fewest rows. */
    public static int trimKeepBackground(int level) {
        if (level >= TRIM_COMPLETE) return 200;
        if (level >= TRIM_MODERATE) return 500;
        if (level >= TRIM_BACKGROUND) return 1000;
        if (level >= TRIM_UI_HIDDEN) return 2000;
        if (level >= TRIM_RUNNING_CRITICAL) return 500;
        if (level >= TRIM_RUNNING_LOW) return 2000;
        return NO_TRIM;
    }

    /**
     * Scrollback rows the FOREGROUND session keeps at {@code level}, or {@link #NO_TRIM}: never while the app is visible
     * (below {@link #TRIM_BACKGROUND}); then at least every row from the top of the view down ({@code scrolledBack} rows
     * of scrollback are at or below the view's top row) plus one more screen above it, and at least a floor
     * (2,000 / 1,000 / 500 rows at BACKGROUND / MODERATE / COMPLETE).
     */
    public static int trimKeepForeground(int level, int scrolledBack, int screenRows) {
        int floor;
        if (level >= TRIM_COMPLETE) floor = 500;
        else if (level >= TRIM_MODERATE) floor = 1000;
        else if (level >= TRIM_BACKGROUND) floor = 2000;
        else return NO_TRIM;
        return Math.max(floor, Math.max(0, scrolledBack) + Math.max(0, screenRows));
    }

    /**
     * fix48 (SEC45-1): scrollback rows a background session that another attached screen shows keeps: the background
     * level's rows, but never fewer than the rows that screen is scrolled into plus one screen above them.
     */
    public static int trimKeepViewed(int bgKeep, int scrolledBack, int screenRows) {
        if (bgKeep == NO_TRIM) return NO_TRIM;
        return Math.max(bgKeep, Math.max(0, scrolledBack) + Math.max(0, screenRows));
    }

    /**
     * 1.2 term12 (sec-vc45b SEC45B-3): the budget cap ({@link #caps}, total rows) of a BACKGROUND session another attached
     * screen shows (split screen, a second workspace): never fewer than the rows that screen is scrolled into plus its
     * screen and one more screen above, so a rebalance doesn't cut what is on screen there; never more than
     * {@link #FOREGROUND_ROWS}, so the budget stays bounded (a few viewed sessions at most).
     */
    public static int viewedCap(int cap, int scrolledBack, int screenRows) {
        int need = Math.max(0, scrolledBack) + 2 * Math.max(0, screenRows);
        return Math.max(cap, Math.min(FOREGROUND_ROWS, need));
    }

    /** One session as {@link #trimPlan} sees it. */
    public static final class Item {
        public final Object key;
        /** Higher = shown more recently (0 = never shown). */
        public final long shownSeq;
        public final boolean foreground;
        /** Rows of scrollback the view is scrolled back by (foreground only; 0 = at the live bottom). */
        public final int scrolledBack;
        public final int screenRows;
        public final boolean selecting;
        /**
         * fix48 (SEC45-1): a BACKGROUND session another attached screen shows (a second workspace, split screen): it keeps
         * at least the rows that screen is scrolled into plus one screen, and isn't trimmed while text is selected there.
         */
        public final boolean viewed;

        public Item(Object key, long shownSeq, boolean foreground, int scrolledBack, int screenRows, boolean selecting) {
            this(key, shownSeq, foreground, scrolledBack, screenRows, selecting, false);
        }

        public Item(Object key, long shownSeq, boolean foreground, int scrolledBack, int screenRows, boolean selecting,
                    boolean viewed) {
            this.key = key;
            this.shownSeq = shownSeq;
            this.foreground = foreground;
            this.scrolledBack = scrolledBack;
            this.screenRows = screenRows;
            this.selecting = selecting;
            this.viewed = viewed;
        }
    }

    /** One trim step: keep at most {@link #keepRows} scrollback rows of {@link #key}. */
    public static final class Step {
        public final Object key;
        public final int keepRows;

        Step(Object key, int keepRows) {
            this.key = key;
            this.keepRows = keepRows;
        }

        @Override
        public String toString() {
            return key + "→" + keepRows;
        }
    }

    /** What to trim at {@code level}, in order: background sessions oldest-shown first, the foreground one last (if at all). */
    public static List<Step> trimPlan(int level, List<Item> items) {
        List<Step> out = new ArrayList<>();
        int bgKeep = trimKeepBackground(level);
        if (bgKeep == NO_TRIM || items == null) return out;
        List<Item> bg = new ArrayList<>();
        Item fg = null;
        for (Item it : items) {
            if (it.foreground) fg = it;
            else bg.add(it);
        }
        bg.sort(new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Long.compare(a.shownSeq, b.shownSeq);
            }
        });
        for (Item it : bg) {
            if (!it.viewed) out.add(new Step(it.key, bgKeep));
            else if (!it.selecting) out.add(new Step(it.key, trimKeepViewed(bgKeep, it.scrolledBack, it.screenRows)));
        }
        if (fg != null && !fg.selecting) {
            int k = trimKeepForeground(level, fg.scrolledBack, fg.screenRows);
            if (k != NO_TRIM) out.add(new Step(fg.key, k));
        }
        return out;
    }
}
