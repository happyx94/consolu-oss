package com.lulabs.consolu.term;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.view.OverlayRows;

import junit.framework.TestCase;

import java.util.Locale;

/**
 * Lu Labs (Consolu) RC3-07: the ended / failed card covers the bottom of the terminal; the view must let its last rows
 * scroll up above the card. Checks {@link OverlayRows#extraRowsFor} against a brute-force pixel model of
 * TerminalRenderer (row i drawn from {@code (i + 1) * ls + ascent} to {@code (i + 2) * ls + ascent}, ascent negative)
 * and prints the Xiaomi 14 case.
 */
public class OverlayRowsTest extends TestCase {

    /** Brute force: smallest scroll s so that the last row's bottom pixel is at or above the card's top edge. */
    private static int bruteExtra(int vh, int obscured, int ls, int ascent, int rows) {
        if (obscured <= 0) return 0;
        int limit = vh - obscured;
        for (int s = 0; s < rows; s++) {
            int lastRowOnView = rows - 1 - s; // view row index of the screen's last row after scrolling s rows
            int bottom = ascent + (lastRowOnView + 2) * ls;
            if (bottom <= limit) return s;
        }
        return rows - 1;
    }

    public void testMatchesPixelModel() {
        int cases = 0;
        for (int ls : new int[]{38, 41, 44, 52, 57}) {
            int ascent = -(int) Math.round(ls * 0.76);
            for (int vh = 600; vh <= 2400; vh += 37) {
                int rows = OverlayRows.rowsFor(vh, ls, ascent);
                for (int obscured = 0; obscured < vh; obscured += 23) {
                    int got = OverlayRows.extraRowsFor(vh, obscured, ls, ascent, rows);
                    int want = bruteExtra(vh, obscured, ls, ascent, rows);
                    assertEquals(String.format(Locale.US, "vh %d obscured %d ls %d rows %d", vh, obscured, ls, rows), want, got);
                    assertTrue(got >= 0 && got <= rows - 1);
                    cases++;
                }
            }
        }
        System.out.println("RC3-07 OverlayRows.extraRowsFor == pixel model in " + cases + " cases");
    }

    public void testNothingCoveredMeansNoExtraRows() {
        assertEquals(0, OverlayRows.extraRowsFor(1800, 0, 44, -33, 40));
        assertEquals(0, OverlayRows.extraRowsFor(1800, -5, 44, -33, 40));
        assertEquals(0, OverlayRows.extraRowsFor(1800, 300, 0, -33, 40));
        assertEquals(0, OverlayRows.extraRowsFor(1800, 300, 44, -33, 1));
    }

    public void testXiaomiEndedCard() {
        // Xiaomi 14 RC3: 28 rows (seq 28), DPR 3.0 → 1.0x JetBrains Mono 13 sp ≈ 44 px rows; ended card ≈ 236 dp tall
        // + 8 dp gap ≈ 732 px over a ~1260 px terminal view: the last 17 rows must scroll up.
        int ls = 44, ascent = -33, vh = 28 * ls + (ls + ascent) + 6;
        int rows = OverlayRows.rowsFor(vh, ls, ascent);
        assertEquals(28, rows);
        int extra = OverlayRows.extraRowsFor(vh, 732, ls, ascent, rows);
        int visible = rows - extra;
        System.out.println(String.format(Locale.US, "RC3-07 Xiaomi 14 model: view %d px, %d rows, card+gap 732 px -> scroll %d rows, last %d rows readable above the card",
            vh, rows, extra, visible));
        assertEquals(bruteExtra(vh, 732, ls, ascent, rows), extra);
        assertTrue(visible >= 1 && extra > 0);
    }
    // ------------------------------------------------------------------------------- fix7-ws RC5-05: lift by the output

    /**
     * Brute force: smallest lift s >= 0 so that screen row {@code last} ends at or above the card's top edge (or, when the
     * card leaves less than one row, sits on the view's top row: at least one row always shows), at most RC3-07's lift.
     */
    private static int bruteLift(int vh, int obscured, int ls, int ascent, int rows, int last) {
        if (obscured <= 0 || last < 0) return 0;
        int limit = vh - obscured;
        int cap = bruteExtra(vh, obscured, ls, ascent, rows);
        for (int s = 0; s < cap; s++) {
            if (last - s <= 0 || ascent + (last - s + 2) * ls <= limit) return s;
        }
        return cap;
    }

    public void testLiftMatchesPixelModelForEveryLastOutputRow() {
        int cases = 0, lifted = 0, kept = 0;
        for (int ls : new int[]{38, 44, 57}) {
            int ascent = -(int) Math.round(ls * 0.76);
            for (int vh = 700; vh <= 2300; vh += 101) {
                int rows = OverlayRows.rowsFor(vh, ls, ascent);
                for (int obscured = 0; obscured < vh; obscured += 59) {
                    int extra = OverlayRows.extraRowsFor(vh, obscured, ls, ascent, rows);
                    for (int last = -1; last < rows; last++) {
                        int got = OverlayRows.liftRowsFor(vh, obscured, ls, ascent, rows, last);
                        String at = String.format(Locale.US, "vh %d obscured %d ls %d rows %d last %d", vh, obscured, ls, rows, last);
                        assertEquals(at, bruteLift(vh, obscured, ls, ascent, rows, last), got);
                        assertTrue(at, got >= 0 && got <= extra);
                        if (got > 0) {
                            // Directly above the card: the last output row is the last fully visible row (no blank gap).
                            assertEquals(at, rows - extra - 1, last - got);
                            lifted++;
                        } else kept++;
                        cases++;
                    }
                    // The screen's last row: the same as RC3-07's full lift.
                    assertEquals(extra, OverlayRows.liftRowsFor(vh, obscured, ls, ascent, rows, rows - 1));
                }
            }
        }
        System.out.println("RC5-05 OverlayRows.liftRowsFor == pixel model in " + cases + " cases (" + lifted + " lifted, " + kept + " kept)");
    }

    public void testLiftEdgeCases() {
        assertEquals(0, OverlayRows.liftRowsFor(1800, 0, 44, -33, 40, 39));   // nothing covered
        assertEquals(0, OverlayRows.liftRowsFor(1800, 700, 44, -33, 40, -1)); // blank screen
        assertEquals(OverlayRows.extraRowsFor(1800, 700, 44, -33, 40),
            OverlayRows.liftRowsFor(1800, 700, 44, -33, 40, 99));             // clamped to the last screen row
        assertEquals(0, OverlayRows.liftRowsFor(1800, 700, 44, -33, 40, -7));
    }

    /** Xiaomi 14 RC3 model (28 rows, card + gap 732 px): device QA RC5's X54 and X68 screens. */
    public void testXiaomiEndedCardAfterClearKeepsTheOutput() {
        int ls = 44, ascent = -33, vh = 28 * ls + (ls + ascent) + 6;
        int rows = OverlayRows.rowsFor(vh, ls, ascent);
        int extra = OverlayRows.extraRowsFor(vh, 732, ls, ascent, rows);
        int visible = rows - extra;
        TerminalEmulator e = emulator(40, rows);
        // `clear; seq 1 5; echo before-exit-3; exit 3`: ncurses clear (H, 2J, 3J), output, bash's "logout".
        feed(e, "\033[H\033[2J\033[3J1\r\n2\r\n3\r\n4\r\n5\r\nbefore-exit-3\r\nlogout\r\n");
        assertEquals(6, e.getScreen().lastNonBlankScreenRow());
        assertEquals(7, e.getCursorRow());
        int lift = OverlayRows.liftRowsFor(vh, 732, ls, ascent, rows, e.getScreen().lastNonBlankScreenRow());
        System.out.println(String.format(Locale.US, "RC5-05 Xiaomi model: %d rows, %d readable above the card; output rows 0-6 -> lift %d (RC3-07 lifted %d)",
            rows, visible, lift, extra));
        assertEquals(0, lift); // 7 output rows fit above the card: nothing scrolls out (was: lifted by 17, rows 0-6 gone)
        // A full screen (seq 1 60 + logout): the last screenful ends right above the card, the cursor's empty row under it.
        TerminalEmulator f = emulator(40, rows);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 60; i++) sb.append(i).append("\r\n");
        feed(f, sb.append("logout\r\n").toString());
        int last = f.getScreen().lastNonBlankScreenRow();
        assertEquals(rows - 2, last);
        int full = OverlayRows.liftRowsFor(vh, 732, ls, ascent, rows, last);
        assertEquals(extra - 1, full);
        assertEquals(visible - 1, last - full); // "logout" on the last readable row
    }

    /** What counts as output for the lift: text, a coloured background, inverse or underlined spaces; not plain spaces. */
    public void testLastNonBlankRowSeesColouredAndInverseSpaces() {
        TerminalEmulator e = emulator(20, 10);
        assertEquals(-1, e.getScreen().lastNonBlankScreenRow());
        feed(e, "hi\r\n   \r\n");                       // row 1: spaces only
        assertEquals(0, e.getScreen().lastNonBlankScreenRow());
        feed(e, "\033[5;1H\033[44m\033[K\033[0m");          // row 4: cleared to a blue background (a status line)
        assertEquals(4, e.getScreen().lastNonBlankScreenRow());
        feed(e, "\033[7;3H\033[7m \033[0m");                 // row 6: one inverse space
        assertEquals(6, e.getScreen().lastNonBlankScreenRow());
        feed(e, "\033[9;1H\033[4m \033[0m");                 // row 8: one underlined space
        assertEquals(8, e.getScreen().lastNonBlankScreenRow());
        feed(e, "\033[10;1H\033[1m  \033[0m");               // row 9: bold spaces draw nothing
        assertEquals(8, e.getScreen().lastNonBlankScreenRow());
    }

    private static TerminalEmulator emulator(int columns, int rows) {
        TerminalOutput out = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) { }
            @Override public void titleChanged(String oldTitle, String newTitle) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { }
        };
        return new TerminalEmulator(out, columns, rows, 10, 20, 500, new BaseSessionClient());
    }

    private static void feed(TerminalEmulator e, String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        e.append(b, b.length);
    }
}
