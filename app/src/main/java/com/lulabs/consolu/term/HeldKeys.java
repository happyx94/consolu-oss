package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 0.3 (lane conn03, RC12-X03 / RC11-R03): keys typed while a session is RECONNECTING. Before 0.3 they went to the dead
 * shell's TerminalSession (its write() drops bytes once it stopped running) and the typed line was lost. Now they are
 * HELD here, as text lines: printable characters are kept, Backspace edits the held line, Enter ends a line, every other
 * control (Tab, Esc, arrows, Ctrl/Alt chords, function keys) is dropped and only counted. After the reconnect the host
 * offers the lines back one at a time — pasted WITHOUT Enter, never executed by the app (the new shell's directory and
 * state may differ from the old one's). Pure Java (JVM-tested, HeldKeysTest); not thread-safe (UI thread only).
 */
public final class HeldKeys {
    /** At most this many characters are held (all lines together); more typing is dropped and counted. */
    public static final int MAX_CHARS = 4096;

    /** At most this many lines (an Enter on the last allowed line is dropped). */
    public static final int MAX_LINES = 64;

    private final List<StringBuilder> lines = new ArrayList<>();
    private int chars;
    private int dropped;

    public HeldKeys() {
        lines.add(new StringBuilder());
    }

    /**
     * One code point as the terminal view reports it ({@code ctrl} = Ctrl was down: an IME's Enter arrives as Ctrl+M).
     * Returns true when it changed what is held.
     */
    public boolean codePoint(int cp, boolean ctrl) {
        if (ctrl) {
            int c = Character.toLowerCase(cp);
            if (c == 'm' || c == 'j') return enter();
            if (c == 'h') return backspace();
            dropped++;
            return false;
        }
        if (cp == '\r' || cp == '\n') return enter();
        if (cp == 0x7f || cp == 0x08) return backspace();
        if (cp < 0x20 || (cp >= 0x80 && cp < 0xa0) || !Character.isValidCodePoint(cp)) {
            dropped++;
            return false;
        }
        int n = Character.charCount(cp);
        if (chars + n > MAX_CHARS) {
            dropped++;
            return false;
        }
        current().appendCodePoint(cp);
        chars += n;
        return true;
    }

    /** Text (a paste, a suggestion, an IME commit): line breaks end lines, other controls are dropped. */
    public boolean text(String s) {
        if (s == null) return false;
        boolean changed = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' && i < s.length() && s.charAt(i) == '\n') i++; // CRLF = one line break
            if (cp == '\t') cp = ' '; // a pasted tab would complete in the new shell: held as a space
            changed |= codePoint(cp, false);
        }
        return changed;
    }

    /** Enter: the current line ends. An Enter on an empty line is dropped (it would only run an empty command). */
    public boolean enter() {
        if (current().length() == 0) {
            dropped++;
            return false;
        }
        if (lines.size() >= MAX_LINES) {
            dropped++;
            return false;
        }
        lines.add(new StringBuilder());
        return true;
    }

    /** Backspace: one character off the current line; at a line start it goes back into the previous line. */
    public boolean backspace() {
        StringBuilder cur = current();
        if (cur.length() == 0) {
            if (lines.size() == 1) return false;
            lines.remove(lines.size() - 1);
            return true; // the line break went
        }
        int end = cur.length();
        int cp = cur.codePointBefore(end);
        int n = Character.charCount(cp);
        cur.setLength(end - n);
        chars -= n;
        return true;
    }

    /** Some other key (arrows, Tab, Esc, function keys, a Ctrl/Alt chord): not held. */
    public void drop() {
        dropped++;
    }

    private StringBuilder current() {
        return lines.get(lines.size() - 1);
    }

    /** Held characters (all lines) + line breaks: the "N keys held" number. */
    public int count() {
        return chars + (lines.size() - 1);
    }

    /** Keys typed but not held (controls, over the caps). */
    public int droppedCount() {
        return dropped;
    }

    public boolean isEmpty() {
        return chars == 0;
    }

    /** The non-empty held lines, oldest first (no line breaks in them). */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        for (StringBuilder b : lines) if (b.length() > 0) out.add(b.toString());
        return Collections.unmodifiableList(out);
    }

    /** The first non-empty line, removed; null when nothing is held. What "Paste" inserts (WITHOUT a line break). */
    public String takeNextLine() {
        while (!lines.isEmpty()) {
            StringBuilder b = lines.get(0);
            if (b.length() > 0) {
                String s = b.toString();
                chars -= b.length();
                if (lines.size() == 1) b.setLength(0);
                else lines.remove(0);
                return s;
            }
            if (lines.size() == 1) return null;
            lines.remove(0);
        }
        return null;
    }

    /** The first non-empty line without removing it (the offer's preview), or null. */
    public String peekNextLine() {
        for (StringBuilder b : lines) if (b.length() > 0) return b.toString();
        return null;
    }

    public void clear() {
        lines.clear();
        lines.add(new StringBuilder());
        chars = 0;
        dropped = 0;
    }

    /**
     * A one-line preview of [line] for the offer chip: at most {@code max} characters (an ellipsis when cut). The text
     * is the user's own typing, shown only on their screen — never logged.
     */
    public static String preview(String line, int max) {
        if (line == null) return "";
        if (line.length() <= max) return line;
        int cut = max - 1;
        if (cut > 0 && Character.isHighSurrogate(line.charAt(cut - 1))) cut--;
        return line.substring(0, Math.max(0, cut)) + "\u2026";
    }

    /** `ConsoluKeys` line (counts only, never the characters): {@code held <what> count=N lines=L dropped=D}. */
    public String logLine(String what) {
        return "held " + what + " count=" + count() + " lines=" + lines().size() + " dropped=" + dropped;
    }
}
