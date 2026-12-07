package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/**
 * Lu Labs (Consolu) 0.3, lane conn03 (RC12-X03 / RC11-R03): keys typed while a session is RECONNECTING are held as lines,
 * edited by Backspace, split by Enter, controls dropped, capped; offered back one line at a time WITHOUT a line break.
 */
public class HeldKeysTest {

    private static void type(HeldKeys h, String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            h.codePoint(cp, false);
        }
    }

    @Test
    public void printableHeldAndCounted() {
        HeldKeys h = new HeldKeys();
        assertTrue(h.isEmpty());
        type(h, "ls -la");
        assertEquals(6, h.count());
        assertEquals(Collections.singletonList("ls -la"), h.lines());
        assertEquals(0, h.droppedCount());
    }

    @Test
    public void backspaceEditsHeldLine() {
        HeldKeys h = new HeldKeys();
        type(h, "lsx");
        assertTrue(h.codePoint(0x7f, false)); // DEL (what the view sends for Backspace)
        assertEquals("ls", h.peekNextLine());
        assertTrue(h.codePoint('h', true));  // Ctrl+H = backspace too
        assertEquals("l", h.peekNextLine());
        assertTrue(h.backspace());
        assertTrue(h.isEmpty());
        assertFalse(h.backspace()); // nothing left: no change
        assertEquals(0, h.count());
    }

    @Test
    public void enterSplitsLinesAndBackspaceJoinsThem() {
        HeldKeys h = new HeldKeys();
        type(h, "cd /etc");
        assertTrue(h.codePoint('\r', false));
        type(h, "ls");
        assertEquals(Arrays.asList("cd /etc", "ls"), h.lines());
        assertEquals(7 + 1 + 2, h.count()); // chars + one line break
        assertTrue(h.backspace());
        assertTrue(h.backspace()); // "ls" gone
        assertTrue(h.backspace()); // the line break goes: back into "cd /etc"
        assertEquals(Collections.singletonList("cd /etc"), h.lines());
        assertEquals(7, h.count());
        type(h, "/x");
        assertEquals("cd /etc/x", h.peekNextLine());
    }

    @Test
    public void imeEnterAsCtrlMEndsLine() {
        HeldKeys h = new HeldKeys();
        type(h, "uptime");
        assertTrue(h.codePoint('m', true));
        assertTrue(h.codePoint('M', true) == false); // empty line: a second Enter is dropped
        assertEquals(1, h.droppedCount());
        assertEquals(Collections.singletonList("uptime"), h.lines());
    }

    @Test
    public void controlsAndChordsDropped() {
        HeldKeys h = new HeldKeys();
        assertFalse(h.codePoint(0x1b, false)); // Esc
        assertFalse(h.codePoint('\t', false)); // Tab (would complete in the new shell)
        assertFalse(h.codePoint('c', true));   // Ctrl+C
        assertFalse(h.codePoint(0x85, false)); // C1 control
        h.drop();                              // an arrow key from the key bar
        assertTrue(h.isEmpty());
        assertEquals(5, h.droppedCount());
        assertEquals(0, h.count());
    }

    @Test
    public void emptyEnterNeverOffered() {
        HeldKeys h = new HeldKeys();
        assertFalse(h.enter());
        assertFalse(h.codePoint('\r', false));
        assertTrue(h.isEmpty());
        assertNull(h.takeNextLine());
        assertTrue(h.lines().isEmpty());
    }

    @Test
    public void takeNextLineOneAtATimeWithoutBreak() {
        HeldKeys h = new HeldKeys();
        type(h, "git status\rmake\r");
        assertEquals(Arrays.asList("git status", "make"), h.lines());
        String a = h.takeNextLine();
        assertEquals("git status", a);
        assertFalse(a.contains("\r") || a.contains("\n"));
        assertEquals("make", h.peekNextLine());
        assertEquals("make", h.takeNextLine());
        assertNull(h.takeNextLine());
        assertTrue(h.isEmpty());
        assertEquals(0, h.count());
        type(h, "ok"); // still usable after it was emptied
        assertEquals(Collections.singletonList("ok"), h.lines());
    }

    @Test
    public void pastedTextSplitsOnBreaksTabsBecomeSpaces() {
        HeldKeys h = new HeldKeys();
        assertTrue(h.text("echo a\r\necho\tb\n\u001b[A"));
        // CRLF = one break; tab held as a space; the Esc of the arrow sequence dropped, "[A" kept as text
        assertEquals(Arrays.asList("echo a", "echo b", "[A"), h.lines());
        assertEquals(1, h.droppedCount());
        assertFalse(h.text(null));
    }

    @Test
    public void unicodeAndSurrogatesKeptWhole() {
        HeldKeys h = new HeldKeys();
        type(h, "echo 你好 \uD83D\uDE00");
        assertEquals("echo 你好 \uD83D\uDE00", h.peekNextLine());
        assertTrue(h.backspace()); // the whole emoji (2 chars) goes
        assertEquals("echo 你好 ", h.peekNextLine());
        assertEquals(8, h.count());
    }

    @Test
    public void capsHold() {
        HeldKeys h = new HeldKeys();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < HeldKeys.MAX_CHARS + 10; i++) big.append('a');
        h.text(big.toString());
        assertEquals(HeldKeys.MAX_CHARS, h.count());
        assertEquals(10, h.droppedCount());

        HeldKeys l = new HeldKeys();
        for (int i = 0; i < HeldKeys.MAX_LINES + 5; i++) { l.codePoint('x', false); l.enter(); }
        assertEquals(HeldKeys.MAX_LINES, l.lines().size());
        assertTrue(l.droppedCount() >= 5);
    }

    @Test
    public void clearForgetsEverything() {
        HeldKeys h = new HeldKeys();
        type(h, "rm -rf build\r");
        h.drop();
        h.clear();
        assertTrue(h.isEmpty());
        assertEquals(0, h.count());
        assertEquals(0, h.droppedCount());
        assertTrue(h.lines().isEmpty());
    }

    @Test
    public void previewCutsWithEllipsisNeverSplitsSurrogates() {
        assertEquals("short", HeldKeys.preview("short", 10));
        assertEquals("abcd\u2026", HeldKeys.preview("abcdefgh", 5));
        String p = HeldKeys.preview("abc\uD83D\uDE00def", 5); // cut would fall inside the emoji
        assertEquals("abc\u2026", p);
        assertEquals("", HeldKeys.preview(null, 5));
    }

    @Test
    public void logLineHasCountsNeverTheText() {
        HeldKeys h = new HeldKeys();
        type(h, "mysql -p hunter2\r");
        h.drop();
        String line = h.logLine("start");
        assertEquals("held start count=17 lines=1 dropped=1", line);
        assertFalse(line.contains("hunter2"));
        assertFalse(line.contains("mysql"));
    }
}
