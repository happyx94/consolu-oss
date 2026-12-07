package com.lulabs.consolu.term;

import com.lulabs.consolu.term10.FloodBench;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.view.OverlayRows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Lu Labs (Consolu 1.1, fix48b): the pure-Java half of tools/fix48_test.sh (no android.*: the termux engine, OverlayRows,
 * TermTextScale, TermSearch, compiled like term11's PURE mode).
 *
 * - clamp (review-sec-vc45 SEC45-1 a): a really shrunk TerminalBuffer throws for the old top row and not for the
 *   clamped one; a trim that keeps the viewed rows doesn't move the view (no snap); a lost selection is detected.
 * - SEC45-3: the KMP + 64K-window scan gives EXACTLY the 1.1 RC scan's results (OldTermSearch, the shipped code) on
 *   thousands of random buffers (soft wraps, case, CJK wide cells, surrogate pairs, combining marks, overlapping
 *   patterns) and on lines longer than one window; the scratch stays bounded; clear() gives memory back; liveMaxMs.
 * - UX45-1: TermTextScale.stackSearchBar / compactNoMatches.
 */
public final class Fix48TermTest {

    private static int pass, fail;
    private static final List<String> failures = new ArrayList<>();

    private static void check(String name, boolean ok, String detail) {
        if (ok) pass++;
        else { fail++; failures.add(name + (detail.isEmpty() ? "" : " — " + detail)); }
    }

    private static void check(String name, boolean ok) { check(name, ok, ""); }

    private static void feed(TerminalEmulator e, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        e.append(b, b.length);
    }

    private static boolean throwsFor(TerminalBuffer b, int row) {
        try { b.externalToInternalRow(row); return false; } catch (IllegalArgumentException x) { return true; }
    }

    // ------------------------------------------------------------------------------------------ SEC45-1 a: clamp
    private static void clampCases() {
        TerminalEmulator e = FloodBench.emulator(40, 10, 2_000);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3_000; i++) sb.append("line ").append(i).append("\r\n");
        feed(e, sb.toString());
        TerminalBuffer b = e.getScreen();
        int before = b.getActiveTranscriptRows();
        int top = -1_800; // a view scrolled back 1,800 rows
        check("view row legal before the trim", !throwsFor(b, top));
        int dropped = e.trimTranscript(200);
        int after = b.getActiveTranscriptRows();
        check("trim really shrank the buffer", after == 200 && dropped == before - 200, before + "→" + after + " d=" + dropped);
        check("the old top row now throws (the SEC45-1 crash)", throwsFor(b, top));
        int clamped = OverlayRows.clampTopRow(top, after, 0);
        check("clamped to the oldest held row", clamped == -200, "" + clamped);
        check("the clamped top row is legal", !throwsFor(b, clamped));
        boolean allRows = true;
        for (int r = clamped; r < clamped + 10; r++) if (throwsFor(b, r)) allRows = false;
        check("every row of a 10-row view from the clamped top is legal", allRows);
        check("no snap: a top row still held stays", OverlayRows.clampTopRow(-150, after, 0) == -150);
        check("no snap at the live bottom", OverlayRows.clampTopRow(0, after, 0) == 0);
        check("below the bottom → maxTopRow", OverlayRows.clampTopRow(5, after, 0) == 0);
        check("overlay rows under the bottom kept", OverlayRows.clampTopRow(3, after, 4) == 3);
        check("empty transcript → 0", OverlayRows.clampTopRow(-50, 0, 0) == 0);
        check("negative transcript count treated as 0", OverlayRows.clampTopRow(-50, -7, 0) == 0);
        check("selection above the oldest row is lost", OverlayRows.selectionLost(-1_500, after));
        check("selection on the oldest row is kept", !OverlayRows.selectionLost(-200, after));
        check("selection on screen is kept", !OverlayRows.selectionLost(3, after));
        // trim that keeps the viewed rows (TermSessions' rule): the view's text doesn't move
        TerminalEmulator e2 = FloodBench.emulator(40, 10, 2_000);
        feed(e2, sb.toString());
        TerminalBuffer b2 = e2.getScreen();
        String viewed = b2.getSelectedText(0, -500, 40, -491);
        e2.trimTranscript(ScrollbackBudget.trimKeepViewed(200, 500, 10));
        int t2 = OverlayRows.clampTopRow(-500, b2.getActiveTranscriptRows(), 0);
        check("keep-viewed trim: top row unchanged", t2 == -500, "" + t2);
        check("keep-viewed trim: same text at the same rows", viewed.equals(b2.getSelectedText(0, -500, 40, -491)));
        check("trimKeepViewed = max(bg, scrolled + screen)", ScrollbackBudget.trimKeepViewed(2000, 5000, 24) == 5024
            && ScrollbackBudget.trimKeepViewed(2000, 10, 24) == 2000
            && ScrollbackBudget.trimKeepViewed(ScrollbackBudget.NO_TRIM, 10, 24) == ScrollbackBudget.NO_TRIM);
    }

    // ------------------------------------------------------------------------------------------ SEC45-3: KMP == RC scan
    private static String results(OldTermSearch s) {
        StringBuilder b = new StringBuilder().append(s.count()).append(s.isCapped() ? "C" : "").append(':');
        for (int i = 0; i < s.count(); i++)
            b.append(s.startRow(i)).append(',').append(s.startCol(i)).append('-').append(s.endRow(i)).append(',').append(s.endCol(i)).append(';');
        return b.toString();
    }

    private static String results(TermSearch s) {
        StringBuilder b = new StringBuilder().append(s.count()).append(s.isCapped() ? "C" : "").append(':');
        for (int i = 0; i < s.count(); i++)
            b.append(s.startRow(i)).append(',').append(s.startCol(i)).append('-').append(s.endRow(i)).append(',').append(s.endCol(i)).append(';');
        return b.toString();
    }

    private static final String[] ATOMS = {"a", "b", "A", "B", "ab", "aba", " ", "  ", "中", "文", "e\u0301", "\uD83D\uDE00",
        "x", "X", "é", "Ä", "ä", "\t"};

    private static String randomText(Random r, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int p = r.nextInt(30);
            if (p == 0) sb.append("\r\n");
            else if (p == 1) sb.append("\r\n\r\n");
            else sb.append(ATOMS[r.nextInt(ATOMS.length)]);
        }
        return sb.toString();
    }

    private static String randomQuery(Random r, String text) {
        if (r.nextInt(3) == 0) { // a slice of the text itself (crosses wraps, wide cells, pairs)
            String flat = text.replace("\r\n", "");
            if (flat.length() > 2) {
                int a = r.nextInt(flat.length() - 1), len = 1 + r.nextInt(Math.min(6, flat.length() - a));
                return flat.substring(a, a + len);
            }
        }
        StringBuilder q = new StringBuilder();
        int n = 1 + r.nextInt(3);
        for (int i = 0; i < n; i++) q.append(ATOMS[r.nextInt(ATOMS.length)]);
        return q.toString();
    }

    private static boolean same(TerminalBuffer b, String q, boolean cs, int anchor, String[] why) {
        OldTermSearch o = new OldTermSearch();
        TermSearch n = new TermSearch();
        o.setQuery(q); n.setQuery(q);
        o.setCaseSensitive(cs); n.setCaseSensitive(cs);
        int co = o.search(b, anchor), cn = n.search(b, anchor);
        String ro = results(o), rn = results(n);
        boolean ok = co == cn && ro.equals(rn) && o.current() == n.current();
        if (!ok) why[0] = "q=" + escape(q) + " cs=" + cs + " old=" + abbreviate(ro) + " cur " + o.current() + " new=" + abbreviate(rn) + " cur " + n.current();
        return ok;
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) b.append(c < 128 && c >= 32 ? String.valueOf(c) : String.format("\\u%04x", (int) c));
        return b.toString();
    }

    private static String abbreviate(String s) { return s.length() > 160 ? s.substring(0, 160) + "…" : s; }

    private static void kmpCases() {
        Random r = new Random(4845);
        int buffers = 0, queries = 0, bad = 0, matches = 0;
        String firstBad = "";
        for (int t = 0; t < 600; t++) {
            int cols = 3 + r.nextInt(38);
            TerminalEmulator e = FloodBench.emulator(cols, 4 + r.nextInt(6), 300);
            String text = randomText(r, 40 + r.nextInt(900));
            feed(e, text);
            buffers++;
            TerminalBuffer b = e.getScreen();
            for (int k = 0; k < 8; k++) {
                String q = randomQuery(r, text);
                boolean cs = r.nextBoolean();
                String[] why = {""};
                queries++;
                if (!same(b, q, cs, r.nextInt(4), why)) { bad++; if (firstBad.isEmpty()) firstBad = "cols " + cols + " " + why[0]; }
                TermSearch n = new TermSearch();
                n.setQuery(q); n.setCaseSensitive(cs);
                matches += n.search(b, 0);
            }
        }
        check("KMP scan == RC scan on " + buffers + " random buffers × 8 queries (" + queries + " queries, " + matches + " matches)",
            bad == 0, bad + " differ; first: " + firstBad);
        check("the random cases really match something", matches > queries);
        // repetitive text: overlapping candidates (the KMP border case)
        TerminalEmulator e = FloodBench.emulator(17, 6, 400);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2_000; i++) sb.append(i % 7 == 0 ? "aab" : "a");
        feed(e, sb.toString());
        String[] why = {""};
        boolean all = true;
        for (String q : new String[]{"a", "aa", "aaa", "aab", "aaab", "abaa", "AAB", "aabaa", "baa"}) {
            all &= same(e.getScreen(), q, false, 0, why) && same(e.getScreen(), q, true, 2, why);
        }
        check("overlapping patterns on wrapped repetitive text: KMP == RC", all, why[0]);
    }

    // ------------------------------------------------------------------------------------------ SEC45-3: 64K windows
    private static void windowCases() {
        // one logical line of 80,000 + chars (soft-wrapped over 1,000 + rows): crosses the 65,536-char window
        TerminalEmulator e = FloodBench.emulator(80, 10, 2_000);
        StringBuilder sb = new StringBuilder();
        Random r = new Random(7);
        for (int i = 0; i < 82_000; i++) sb.append(r.nextInt(11) == 0 ? "ba" : "ab");
        sb.append("needle-at-the-end");
        feed(e, sb.toString());
        TerminalBuffer b = e.getScreen();
        String[] why = {""};
        boolean all = true;
        for (String q : new String[]{"ab", "aba", "bab", "abba", "babab", "ABAB", "needle-at-the-end", "b", "a"}) {
            all &= same(b, q, false, 0, why);
        }
        check("lines longer than one 64K window: KMP == RC (matches across the window seam kept)", all, why[0]);
        TermSearch s = new TermSearch();
        s.setQuery("needle-at-the-end");
        check("a match after the first window is found", s.search(b, 0) == 1);
        check("scratch bounded by one window (" + s.scratchCapacity() + " ≤ " + TermSearch.MAX_LINE_CHARS + ")",
            s.scratchCapacity() <= TermSearch.MAX_LINE_CHARS && s.scratchCapacity() > 0);
        OldTermSearch o = new OldTermSearch();
        o.setQuery("needle-at-the-end");
        o.search(b, 0);
        check("…the RC scratch grew past it (" + o.scratchCapacity() + ")", o.scratchCapacity() > TermSearch.MAX_LINE_CHARS);
        // seam: put a match exactly across each possible seam offset
        boolean seam = true;
        for (int off = -6; off <= 6; off++) {
            TerminalEmulator e2 = FloodBench.emulator(64, 6, 1_200);
            StringBuilder t = new StringBuilder();
            int at = TermSearch.MAX_LINE_CHARS + off;
            while (t.length() < at) t.append('.');
            t.append("SEAM");
            while (t.length() < at + 4_000) t.append('.');
            feed(e2, t.toString());
            seam &= same(e2.getScreen(), "seam", false, 0, why) && same(e2.getScreen(), "..seam..", false, 0, why);
        }
        check("a match on every offset around the window seam: KMP == RC", seam, why[0]);
        // the result cap still holds (10,000 newest)
        TermSearch c = new TermSearch();
        c.setQuery("a");
        int n = c.search(b, 0);
        check("cap: 10,000 kept, capped", n == TermSearch.MAX_MATCHES && c.isCapped(), n + "");
        check("capped results identical", same(b, "a", true, 0, why), why[0]);
        // clear() gives the grown arrays back (an empty query clears)
        check("grew while searching", c.resultCapacity() > 16 && c.scratchCapacity() > 256);
        c.clear();
        check("clear(): results back to 16, scratch back to 256", c.resultCapacity() == 16 && c.scratchCapacity() == 256,
            c.resultCapacity() + "/" + c.scratchCapacity());
        check("clear(): nothing counted", c.count() == 0 && !c.isCapped());
        TermSearch small = new TermSearch();
        int cap0 = small.resultCapacity(), sc0 = small.scratchCapacity();
        small.clear();
        check("clear() on small arrays keeps them (no churn per keystroke)", small.resultCapacity() == cap0 && small.scratchCapacity() == sc0);
        check("empty query: no results, no throw", small.search(b, 0) == 0);
        // KMP failure function
        check("failure(\"aabaaab\") = 0,1,0,1,2,2,3", java.util.Arrays.equals(TermSearch.failure("aabaaab"), new int[]{0, 1, 0, 1, 2, 2, 3}));
        // live refresh duty cycle
        check("liveMaxMs: fast scan keeps the base", TermSearch.liveMaxMs(1500, 10_000_000L) == 1500);
        check("liveMaxMs: 100 ms scan → 2 s", TermSearch.liveMaxMs(1500, 100_000_000L) == 2000);
        check("liveMaxMs: capped at 10 s", TermSearch.liveMaxMs(1500, 5_000_000_000L) == TermSearch.LIVE_MAX_CAP_MS);
        check("liveMaxMs: negative timing → base", TermSearch.liveMaxMs(1500, -5) == 1500);
        // speed: the 80k-char line, query that repeats (the O(len × ql) case for a naive scan)
        long t0 = System.nanoTime();
        TermSearch sp = new TermSearch();
        sp.setQuery("abababababababababababababababababababababababababababababababababababab");
        sp.search(b, 0);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("  speed: 72-char repetitive query on a " + sb.length() + "-char line: " + ms + " ms");
        check("repetitive query on a long line under 2 s", ms < 2_000, ms + " ms");
    }

    // ------------------------------------------------------------------------------------------ UX45-1
    private static void barCases() {
        check("not measured yet → one row", !TermTextScale.stackSearchBar(0f, 100f, 50f, 120f));
        check("room for the field → one row", !TermTextScale.stackSearchBar(1000f, 400f, 200f, 330f));
        check("no room → two rows", TermTextScale.stackSearchBar(990f, 400f, 300f, 330f));
        check("exactly enough → one row", !TermTextScale.stackSearchBar(1030f, 400f, 300f, 330f));
        check("NaN → one row", !TermTextScale.stackSearchBar(Float.NaN, 1f, 1f, 1f));
        check("compact 0 / 0 on one row", TermTextScale.compactNoMatches(false));
        check("words on two rows", !TermTextScale.compactNoMatches(true));
    }

    public static void main(String[] args) {
        clampCases();
        kmpCases();
        windowCases();
        barCases();
        for (String f : failures) System.out.println("FAIL " + f);
        System.out.println("Fix48TermTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
