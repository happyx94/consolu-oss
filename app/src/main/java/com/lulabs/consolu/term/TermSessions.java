package com.lulabs.consolu.term;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Lu Labs (Consolu): process-wide terminal sessions keyed by the app's session id. A shell's emulator (screen +
 * scrollback) must outlive the activity that shows it ("sessions keep running when you leave"), and exactly ONE reader
 * may drain a transport's input. So the activity never creates a {@link TerminalSession} itself: it asks here, gets the
 * live one back for the same transport (same scrollback, no second reader), or a fresh one after a reconnect (the old
 * session is finished). Sessions keep processing output with no screen attached. Main thread only. Pure Java.
 * <p>
 * 1.1 (term11, SEC39-1): the store also applies {@link ScrollbackBudget}: every time a session is added, dropped or
 * shown ({@link #onShown}) each session's scrollback cap is re-set (the last-shown one keeps 10,000 rows, the others
 * share the rest of a 40,000-row budget), and {@link #trim} (from {@link TermMemory}'s onTrimMemory) drops old
 * scrollback rows of background sessions, and of the foreground one only above what its view shows.
 * <p>
 * 1.1 fix48 (SEC45-1): every attached screen registers ({@link #setViewState}); a trim spares the rows any of them is
 * scrolled into, and a trim or budget cut tells each screen whose session lost rows ({@link ViewState#onScrollbackTrimmed}).
 */
public final class TermSessions {

    static final class Slot {
        TerminalSession session;
        TerminalTransport transport;
        final CommandHistory history = new CommandHistory();
        int screens;
        /** term11: higher = shown more recently ({@link #onShown}); 0 = never shown. */
        long shownSeq;
        /**
         * 1.2.13 (C46-B, d04): the divider text the CURRENT session's preamble ends with (null = it started without one).
         * A later carry-over drops it again when nothing came after it ({@link #dropTrailingDivider}).
         */
        String divider;
    }

    /**
     * term11: what a screen showing a session can tell the budget (TerminalScreen implements it). Read during
     * {@link #trim}. fix48 (SEC45-1): EVERY attached screen registers ({@link #setViewState}), not only the last one: a
     * second workspace / split screen shows another session, and a trim or budget cut of that session must reach it.
     */
    public interface ViewState {
        TerminalSession shownSession();

        /** Scrollback rows the view is scrolled back by (0 = at the live bottom). */
        int scrolledBackRows();

        boolean isSelectingText();

        /**
         * Called after a trim or a budget cut dropped rows of the session THIS screen shows (fix48: only then; the
         * screen keeps its position, clamped to the rows still held, and re-checks its search and a11y text).
         */
        void onScrollbackTrimmed();
    }

    private static final Map<String, Slot> SLOTS = new HashMap<>();
    /** term11: the session shown last (the budget's foreground); stays after its screen is gone. */
    private static TerminalSession sForeground;
    private static long sShownSeq;
    /** fix48 (SEC45-1): every attached screen, the one made visible last at the end. */
    private static final List<ViewState> sViews = new ArrayList<>();
    /** term11 diagnostics: rows dropped by the budget / by trims since process start (no content). */
    static long sBudgetDropped, sTrimDropped;
    static int sLastTrimLevel = -1;
    private static int sTranscriptRows = TerminalScreen.DEFAULT_TRANSCRIPT_ROWS;
    /** Tests only: run "main thread" work here instead of the Android main looper. */
    static Executor sTestExecutor;
    /** fix12 (RC10-E01): the line a replaced shell's transcript ends with (localized by the app: term_reconnected_divider). */
    private static String sDivider = "── Reconnected · new shell ──";
    /** fix12: at most this many chars of the old transcript are carried (the scrollback limit bounds it anyway). */
    static final int CARRY_MAX_CHARS = 512 * 1024;

    private TermSessions() {
    }

    /**
     * Scrollback (whole buffer rows, Termux semantics) for sessions created from now on (term11: then capped by the
     * budget at once; tests only set it).
     */
    public static void setTranscriptRows(int rows) {
        sTranscriptRows = rows > 0 ? rows : TerminalScreen.DEFAULT_TRANSCRIPT_ROWS;
    }

    /**
     * 1.2.11 fix67: where the divider text comes from AT THE MOMENT a replacement session is made (the app sets it once:
     * term_reconnected_divider in the app's current language). Null → the fixed text below.
     */
    private static Supplier<String> sDividerSource;

    /** fix12: the divider text (term_reconnected_divider); blank → the English default. Tests / fallback only. */
    public static void setReconnectDivider(String text) {
        if (text != null && !text.trim().isEmpty()) sDivider = text.trim();
    }

    /** 1.2.11 fix67: the divider is asked for each time it is written, so it follows a language switched since. */
    public static void setReconnectDividerSource(Supplier<String> source) {
        sDividerSource = source;
    }

    /** 1.2.11 fix67: the divider to write now: the source's answer, else the fixed text (never blank, never throws). */
    static String dividerNow() {
        Supplier<String> src = sDividerSource;
        if (src != null) {
            try {
                String t = src.get();
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } catch (RuntimeException ignored) {
            }
        }
        return sDivider;
    }

    /**
     * fix12 (RC10-E01): what a replacement session shows first — the old session's text (main screen + scrollback, plain
     * text: colours aren't carried; nothing when a full-screen app had the alternate screen) and then the dim divider,
     * so a reconnect never silently swaps the screen. An old session never shown carries its own pending preamble.
     */
    static byte[] carryOver(TerminalSession old) {
        // 1.2.13 (C46-B, d04): the divider the old session itself started with, when nothing came after it, is dropped
        // first, so N reconnects while the terminal isn't on screen leave ONE divider (in the current language), not N.
        Slot slot = slotOf(old);
        String lastDivider = slot != null && slot.session == old ? slot.divider : null;
        StringBuilder sb = new StringBuilder();
        TerminalEmulator em = old.getEmulator();
        if (em != null) {
            if (!em.isAlternateBufferActive()) {
                String text = em.getScreen().getTranscriptText();
                if (text.length() > CARRY_MAX_CHARS) {
                    text = text.substring(text.length() - CARRY_MAX_CHARS);
                    int nl = text.indexOf('\n');
                    if (nl >= 0) text = text.substring(nl + 1);
                }
                text = dropTrailingDividerLine(text, lastDivider);
                if (!text.isEmpty()) sb.append(text.replace("\n", "\r\n")).append("\r\n");
            }
        } else {
            byte[] pending = old.getPendingPreamble();
            if (pending != null) sb.append(dropTrailingDivider(new String(pending, StandardCharsets.UTF_8), lastDivider));
        }
        sb.append("\033[0m\033[2m").append(dividerNow()).append("\033[0m\r\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 1.2.13 (d04): the bytes {@link #carryOver} writes for a divider [text] (dim, reset, own line). */
    static String dividerBytes(String text) {
        return "\033[0m\033[2m" + text + "\033[0m\r\n";
    }

    /** 1.2.13 (d04): the divider text a carry ([carryOver]'s result) ends with, or null. */
    static String dividerOf(byte[] carry) {
        if (carry == null) return null;
        String s = new String(carry, StandardCharsets.UTF_8);
        String end = "\033[0m\r\n", start = "\033[0m\033[2m";
        if (!s.endsWith(end)) return null;
        int i = s.lastIndexOf(start, s.length() - end.length());
        if (i < 0) return null;
        String t = s.substring(i + start.length(), s.length() - end.length());
        return t.isEmpty() || t.indexOf('\n') >= 0 || t.indexOf('\033') >= 0 ? null : t;
    }

    /**
     * 1.2.13 (d04): a never-shown session's pending preamble without its own trailing divider ([divider] = what this
     * store wrote there), so the next carry-over replaces it instead of stacking a second one. Anything else unchanged.
     */
    static String dropTrailingDivider(String pending, String divider) {
        if (divider == null || pending == null) return pending;
        String d = dividerBytes(divider);
        return pending.endsWith(d) ? pending.substring(0, pending.length() - d.length()) : pending;
    }

    /**
     * 1.2.13 (d04): a SHOWN session's transcript text without a last line that is its own divider with nothing after it
     * (the shell that replaced the previous one ended before printing anything). Trailing blank lines don't count as
     * output. Otherwise the text is returned as is.
     */
    static String dropTrailingDividerLine(String text, String divider) {
        if (divider == null || text == null || text.isEmpty()) return text;
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (end == 0) return text;
        int start = text.lastIndexOf('\n', end - 1) + 1;
        if (!text.substring(start, end).trim().equals(divider.trim())) return text;
        return start == 0 ? "" : text.substring(0, start - 1);
    }

    /**
     * The session for {@code id} on {@code transport}: the existing one if it already reads this transport, else a new
     * one (a previous session for {@code id} on an older transport is finished first; fix12: the new one starts with
     * the old one's text + a "reconnected" divider, {@link #carryOver}).
     */
    public static TerminalSession obtain(String id, TerminalTransport transport) {
        if (id == null || transport == null) throw new IllegalArgumentException("id/transport");
        Slot s = SLOTS.get(id);
        if (s == null) {
            s = new Slot();
            SLOTS.put(id, s);
        }
        if (s.session != null && s.transport == transport) return s.session;
        byte[] carry = null;
        if (s.session != null) {
            carry = carryOver(s.session); // before finishing: read the old screen first
            s.session.finishIfRunning();
        }
        // fix48 (SEC45-7): the replaced session never stays the budget's foreground (its buffer would stay reachable):
        // its replacement, shown on the same screen, takes its place.
        boolean wasForeground = s.session != null && s.session == sForeground;
        s.transport = transport;
        s.session = sTestExecutor == null ? new TerminalSession(transport, sTranscriptRows, new BaseSessionClient())
            : new TerminalSession(transport, sTranscriptRows, new BaseSessionClient(), sTestExecutor);
        if (carry != null) s.session.setPreamble(carry);
        s.divider = dividerOf(carry); // 1.2.13 (d04): what the new session's preamble ends with
        if (wasForeground) sForeground = s.session;
        rebalance();
        return s.session;
    }

    /** Current session for {@code id} (running or ended), or null. */
    public static TerminalSession peek(String id) {
        Slot s = SLOTS.get(id);
        return s == null ? null : s.session;
    }

    /** Commands typed in this app session (in memory; survives activity recreation, not process death). */
    public static CommandHistory history(String id) {
        Slot s = SLOTS.get(id);
        if (s == null) {
            s = new Slot();
            SLOTS.put(id, s);
        }
        return s.history;
    }

    /** A screen started showing {@code id}. */
    static void retain(String id) {
        Slot s = SLOTS.get(id);
        if (s != null) s.screens++;
    }

    /** A screen stopped showing {@code id}; an ended session nobody shows is dropped (frees its scrollback). */
    static void release(String id) {
        Slot s = SLOTS.get(id);
        if (s == null) return;
        s.screens = Math.max(0, s.screens - 1);
        if (s.screens == 0 && (s.session == null || s.session.getExit() != null)) {
            SLOTS.remove(id);
            if (s.session != null && s.session == sForeground) sForeground = null; // fix48 (SEC45-7)
            rebalance();
        }
    }

    /** The app closed session {@code id} for good: finish its terminal and forget it. */
    public static void forget(String id) {
        Slot s = SLOTS.remove(id);
        if (s != null && s.session != null) {
            s.session.finishIfRunning();
            if (s.session == sForeground) sForeground = null;
            rebalance();
        }
    }

    // ------------------------------------------------------------------ term11 (SEC39-1): scrollback budget

    /** A screen now shows {@code session}: it becomes the budget's foreground session (caps re-set). Main thread. */
    public static void onShown(TerminalSession session) {
        if (session == null) return;
        Slot s = slotOf(session);
        if (s != null) s.shownSeq = ++sShownSeq;
        if (sForeground == session) return;
        sForeground = session;
        rebalance();
    }

    /**
     * A screen is attached / became visible (fix48: registers it, or moves it to the end as the most recent; every
     * registered screen is told when its session loses rows).
     */
    public static void setViewState(ViewState v) {
        if (v == null) return;
        sViews.remove(v);
        sViews.add(v);
    }

    /** A screen detached: it is no longer told about trims. */
    public static void clearViewState(ViewState v) {
        sViews.remove(v);
    }

    /** Tests: the registered screens. */
    static int viewCount() {
        return sViews.size();
    }

    private static Slot slotOf(TerminalSession session) {
        for (Slot s : SLOTS.values()) if (s.session == session) return s;
        return null;
    }

    /** Sessions in a stable order (oldest shown first), for the budget. */
    private static List<Slot> liveSlots() {
        List<Slot> out = new ArrayList<>();
        for (Slot s : SLOTS.values()) if (s.session != null) out.add(s);
        out.sort((a, b) -> Long.compare(a.shownSeq, b.shownSeq));
        return out;
    }

    /** Re-applies {@link ScrollbackBudget#caps} to every session. Returns the rows dropped. */
    static int rebalance() {
        List<Slot> live = liveSlots();
        int fg = -1;
        for (int i = 0; i < live.size(); i++) if (live.get(i).session == sForeground) fg = i;
        int[] caps = ScrollbackBudget.caps(live.size(), fg);
        // 1.2 term12 (sec-vc45b SEC45B-3): a background session another attached screen shows keeps the rows that screen
        // is scrolled into (split screen: the second visible session isn't cut under the user's eyes).
        Map<TerminalSession, Integer> viewed = new HashMap<>();
        for (ViewState v : sViews) {
            TerminalSession shown = v.shownSession();
            if (shown == null || shown == sForeground) continue;
            Integer had = viewed.get(shown);
            viewed.put(shown, Math.max(had == null ? 0 : had, Math.max(0, v.scrolledBackRows())));
        }
        for (int i = 0; i < live.size(); i++) {
            TerminalSession t = live.get(i).session;
            Integer back = viewed.get(t);
            if (back == null || i == fg) continue;
            TerminalEmulator em = t.getEmulator();
            int screen = em == null ? 0 : em.getMainBuffer().getScreenRows();
            caps[i] = ScrollbackBudget.viewedCap(caps[i], back, screen);
        }
        int dropped = 0;
        Map<TerminalSession, Integer> cut = null;
        // Shrink first, then grow: the total never passes the budget in between.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < live.size(); i++) {
                TerminalSession t = live.get(i).session;
                int cur = t.getTranscriptRows();
                if ((pass == 0 && caps[i] < cur) || (pass == 1 && caps[i] > cur)) {
                    int d = t.setTranscriptRows(caps[i]);
                    dropped += d;
                    if (d > 0) {
                        if (cut == null) cut = new HashMap<>();
                        cut.put(t, d);
                    }
                }
            }
        }
        sBudgetDropped += dropped;
        if (cut != null) notifyViews(cut); // fix48 (SEC45-1): a cut session may be on another attached screen
        return dropped;
    }

    /** fix48 (SEC45-1): tells each registered screen whose session lost rows (a copy: a callback may re-register). */
    private static void notifyViews(Map<TerminalSession, Integer> cut) {
        for (ViewState v : new ArrayList<>(sViews)) {
            TerminalSession shown = v.shownSession();
            if (shown != null && cut.containsKey(shown)) v.onScrollbackTrimmed();
        }
    }

    /**
     * onTrimMemory: drops old scrollback per {@link ScrollbackBudget#trimPlan} (main thread). Never the shown screen, never
     * rows the foreground view is scrolled into, never while text is selected there. Returns the rows dropped.
     */
    public static int trim(int level) {
        sLastTrimLevel = level;
        // fix48 (SEC45-1): what EVERY attached screen shows: the deepest scroll position and any selection per session.
        Map<TerminalSession, int[]> seen = new HashMap<>(); // {scrolledBack, selecting 0/1}
        for (ViewState v : sViews) {
            TerminalSession shown = v.shownSession();
            if (shown == null) continue;
            int[] st = seen.get(shown);
            if (st == null) seen.put(shown, st = new int[2]);
            st[0] = Math.max(st[0], Math.max(0, v.scrolledBackRows()));
            if (v.isSelectingText()) st[1] = 1;
        }
        List<ScrollbackBudget.Item> items = new ArrayList<>();
        for (Slot s : liveSlots()) {
            TerminalEmulator em = s.session.getEmulator();
            if (em == null) continue; // never started: nothing allocated
            boolean fg = s.session == sForeground;
            int[] st = seen.get(s.session);
            items.add(new ScrollbackBudget.Item(s.session, s.shownSeq, fg, st != null ? st[0] : 0,
                em.getMainBuffer().getScreenRows(), st != null && st[1] == 1, st != null));
        }
        int dropped = 0;
        Map<TerminalSession, Integer> cut = new HashMap<>();
        for (ScrollbackBudget.Step st : ScrollbackBudget.trimPlan(level, items)) {
            TerminalEmulator em = ((TerminalSession) st.key).getEmulator();
            if (em == null) continue;
            int d = em.trimTranscript(st.keepRows);
            dropped += d;
            if (d > 0) cut.put((TerminalSession) st.key, d);
        }
        sTrimDropped += dropped;
        if (!cut.isEmpty()) notifyViews(cut); // fix48 (SEC45-1/-5): only the screens whose own session lost rows
        return dropped;
    }

    /** Tests: the foreground session the budget uses. */
    static TerminalSession foreground() {
        return sForeground;
    }

    /** Tests: forget every session and the budget's state. */
    static void resetForTests() {
        for (Slot s : SLOTS.values()) if (s.session != null) s.session.finishIfRunning();
        SLOTS.clear();
        sForeground = null;
        sShownSeq = 0;
        sViews.clear();
        sBudgetDropped = sTrimDropped = 0;
        sLastTrimLevel = -1;
    }

    static int size() {
        return SLOTS.size();
    }
}
