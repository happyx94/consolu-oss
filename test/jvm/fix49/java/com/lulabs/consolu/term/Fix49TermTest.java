package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.List;

/**
 * Lu Labs (Consolu 1.1, fix49): the pure-Java half of tools/fix49_test.sh (no android.*): review-ux-vc45b UX45B-1.
 * - searchBarRearrange: a re-measure with the same decision never touches the hierarchy; a flip (or first arrange) does.
 * - searchKeyRoute: with the find bar open and the terminal not chosen, a non-system key / IME character goes to the
 *   field (never the shell); closed bar, chosen terminal or a system key → passes as before. Exhaustive over the inputs.
 * - searchFieldTakes: printable code points (ASCII, CJK, emoji) go into the query; controls (Enter, Tab, Esc, DEL, C0/C1)
 *   and Ctrl / Alt chords don't.
 * - stackSearchBar unchanged (UX45B-3 named gap: same numbers as fix48b's test).
 */
public final class Fix49TermTest {

    private static int pass, fail;
    private static final List<String> failures = new ArrayList<>();

    private static void check(String name, boolean ok) {
        if (ok) pass++;
        else { fail++; failures.add(name); }
    }

    private static void rearrangeCases() {
        check("first arrange always", TermTextScale.searchBarRearrange(false, false, false));
        check("first arrange (stacked wanted)", TermTextScale.searchBarRearrange(false, false, true));
        check("same decision (one row) → no change", !TermTextScale.searchBarRearrange(true, false, false));
        check("same decision (two rows) → no change", !TermTextScale.searchBarRearrange(true, true, true));
        check("flip to two rows", TermTextScale.searchBarRearrange(true, false, true));
        check("flip to one row", TermTextScale.searchBarRearrange(true, true, false));
        // a run of re-measures at the same width: one change at most
        int changes = 0; boolean arranged = false, stacked = false;
        for (int i = 0; i < 50; i++) {
            boolean want = TermTextScale.stackSearchBar(1000f, 400f, 300f, 330f);
            if (TermTextScale.searchBarRearrange(arranged, stacked, want)) { changes++; arranged = true; stacked = want; }
        }
        check("50 re-measures at one width → 1 arrange", changes == 1);
    }

    private static void routeCases() {
        int n = 0;
        for (int m = 0; m < 8; m++) {
            boolean open = (m & 1) != 0, chosen = (m & 2) != 0, sys = (m & 4) != 0;
            int r = TermTextScale.searchKeyRoute(open, chosen, sys);
            int want = open && !chosen && !sys ? TermTextScale.SEARCH_KEY_TO_FIELD : TermTextScale.SEARCH_KEY_PASS;
            check("route open=" + open + " chosen=" + chosen + " system=" + sys, r == want);
            n++;
        }
        check("8 route combinations", n == 8);
        check("constants differ", TermTextScale.SEARCH_KEY_PASS != TermTextScale.SEARCH_KEY_TO_FIELD);
        // DC-1 sequence: open bar (chosen=false) → x y z Enter reach the terminal → none passes
        int passed = 0;
        for (int cp : new int[]{'x', 'y', 'z', '\r'}) if (TermTextScale.searchKeyRoute(true, false, false) == TermTextScale.SEARCH_KEY_PASS) passed++;
        check("DC-1 shape: xyz + Enter never reach the shell", passed == 0);
        // after a tap on the terminal: typing goes to the shell again
        check("tap on the terminal → shell", TermTextScale.searchKeyRoute(true, true, false) == TermTextScale.SEARCH_KEY_PASS);
        check("Back (system) always passes", TermTextScale.searchKeyRoute(true, false, true) == TermTextScale.SEARCH_KEY_PASS);
    }

    private static void takesCases() {
        for (int cp : new int[]{'a', 'Z', '0', ' ', '@', '~', 0x4E2D /* 中 */, 0x6587, 0xFF20 /* ＠ */, 0x1F600 /* emoji */, 0xE9})
            check("takes U+" + Integer.toHexString(cp), TermTextScale.searchFieldTakes(cp, false));
        for (int cp : new int[]{'\r', '\n', '\t', 0x1B, 0x7F, 0, 0x08, 0x85, 0x9F, -1, 0x110000})
            check("drops U+" + Integer.toHexString(cp), !TermTextScale.searchFieldTakes(cp, false));
        check("Ctrl / Alt chord dropped", !TermTextScale.searchFieldTakes('c', true));
    }

    private static void stackCases() {
        check("not measured → one row", !TermTextScale.stackSearchBar(0f, 100f, 50f, 120f));
        check("room → one row", !TermTextScale.stackSearchBar(1000f, 400f, 200f, 330f));
        check("no room → two rows", TermTextScale.stackSearchBar(990f, 400f, 300f, 330f));
        check("compact 0 / 0 only on one row", TermTextScale.compactNoMatches(false) && !TermTextScale.compactNoMatches(true));
    }

    public static void main(String[] args) {
        rearrangeCases();
        routeCases();
        takesCases();
        stackCases();
        for (String f : failures) System.out.println("FAIL " + f);
        System.out.println("Fix49TermTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
