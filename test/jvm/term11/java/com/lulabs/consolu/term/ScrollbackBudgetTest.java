package com.lulabs.consolu.term;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/** Lu Labs (Consolu 1.1, term11, SEC39-1): the app-wide scrollback budget's math and the onTrimMemory plan (pure). */
public class ScrollbackBudgetTest {

    static int sum(int[] a) {
        int s = 0;
        for (int v : a) s += v;
        return s;
    }

    @Test
    public void foregroundKeepsTenThousandBackgroundSharesTheRest() {
        assertArrayEquals(new int[]{10_000}, ScrollbackBudget.caps(1, 0));
        assertArrayEquals("up to 4 sessions nobody is cut", new int[]{10_000, 10_000, 10_000, 10_000}, ScrollbackBudget.caps(4, 2));
        int[] five = ScrollbackBudget.caps(5, 4);
        assertArrayEquals(new int[]{7_500, 7_500, 7_500, 7_500, 10_000}, five);
        int[] eight = ScrollbackBudget.caps(8, 0);
        assertEquals(10_000, eight[0]);
        for (int i = 1; i < 8; i++) assertEquals(30_000 / 7, eight[i]);
        // No foreground yet (nothing shown): everyone shares the whole budget.
        assertArrayEquals(new int[]{8_000, 8_000, 8_000, 8_000, 8_000}, ScrollbackBudget.caps(5, -1));
        // Many sessions: the floor wins.
        int[] many = ScrollbackBudget.caps(80, 3);
        assertEquals(ScrollbackBudget.MIN_ROWS, many[0]);
        assertEquals(10_000, many[3]);
    }

    @Test
    public void totalStaysWithinBudgetUpToSixtyOneSessions() {
        for (int n = 1; n <= 61; n++) {
            for (int fg : new int[]{-1, 0, n - 1}) {
                int[] c = ScrollbackBudget.caps(n, fg);
                assertTrue(n + " sessions, fg " + fg + ": " + sum(c), sum(c) <= ScrollbackBudget.TOTAL_ROWS);
                for (int v : c) assertTrue(v >= ScrollbackBudget.MIN_ROWS && v <= ScrollbackBudget.FOREGROUND_ROWS);
            }
        }
    }

    // ScrollbackBudget.FOREGROUND_ROWS == TerminalScreen.DEFAULT_TRANSCRIPT_ROWS: TermSessionsBudgetTest (full mode).

    @Test
    public void trimLevels() {
        assertEquals(ScrollbackBudget.NO_TRIM, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_RUNNING_MODERATE));
        assertEquals(2000, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_RUNNING_LOW));
        assertEquals(500, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_RUNNING_CRITICAL));
        assertEquals(2000, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_UI_HIDDEN));
        assertEquals(1000, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_BACKGROUND));
        assertEquals(500, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_MODERATE));
        assertEquals(200, ScrollbackBudget.trimKeepBackground(ScrollbackBudget.TRIM_COMPLETE));
        // Foreground: never while visible.
        for (int l : new int[]{5, 10, 15, 20}) assertEquals(ScrollbackBudget.NO_TRIM, ScrollbackBudget.trimKeepForeground(l, 0, 40));
        assertEquals(2000, ScrollbackBudget.trimKeepForeground(ScrollbackBudget.TRIM_BACKGROUND, 0, 40));
        assertEquals(500, ScrollbackBudget.trimKeepForeground(ScrollbackBudget.TRIM_COMPLETE, 0, 40));
        assertEquals("rows the user is scrolled into + a screen survive", 6_040,
            ScrollbackBudget.trimKeepForeground(ScrollbackBudget.TRIM_COMPLETE, 6_000, 40));
    }

    @Test
    public void trimPlanOrderBackgroundOldestFirstForegroundLastNeverWhileSelecting() {
        List<ScrollbackBudget.Item> items = new ArrayList<>();
        items.add(new ScrollbackBudget.Item("c", 7, false, 0, 24, false));
        items.add(new ScrollbackBudget.Item("fg", 9, true, 100, 24, false));
        items.add(new ScrollbackBudget.Item("a", 0, false, 0, 24, false));
        items.add(new ScrollbackBudget.Item("b", 3, false, 0, 24, false));
        assertEquals("[a→2000, b→2000, c→2000]", ScrollbackBudget.trimPlan(ScrollbackBudget.TRIM_UI_HIDDEN, items).toString());
        assertEquals("[a→200, b→200, c→200, fg→500]", ScrollbackBudget.trimPlan(ScrollbackBudget.TRIM_COMPLETE, items).toString());
        assertEquals("[]", ScrollbackBudget.trimPlan(ScrollbackBudget.TRIM_RUNNING_MODERATE, items).toString());
        items.set(1, new ScrollbackBudget.Item("fg", 9, true, 100, 24, true));
        assertEquals("[a→200, b→200, c→200]", ScrollbackBudget.trimPlan(ScrollbackBudget.TRIM_COMPLETE, items).toString());
        assertEquals("[]", ScrollbackBudget.trimPlan(ScrollbackBudget.TRIM_COMPLETE, null).toString());
        assertEquals(Arrays.asList(), ScrollbackBudget.trimPlan(-1, items));
    }
}
