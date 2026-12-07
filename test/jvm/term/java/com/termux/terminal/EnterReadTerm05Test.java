package com.termux.terminal;

import com.lulabs.consolu.term.PromptParser;
import com.lulabs.consolu.term.ScreenText;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Lu Labs (Consolu 0.5, term05): replays REAL bash 5.2.21 / zsh 5.9 pty sessions (42 x 12, TERM xterm-256color; captured
 * on the build VM Sat Nov 14 2026 by two capture scripts; nothing but {@code :} no-ops ran) through the
 * emulator + ScreenText, against the shell's OWN history file as the truth. Fixtures: test/jvm/term/fixtures/term05-cap5.tsv
 * (32 sessions, 68 Enters: wide-char pads, DCH redraws, Home/Ctrl-K/Ctrl-W/Backspace across wrapped rows, the user's own
 * spaces at the wrap point, RPROMPT) and term05-cap6.tsv (15 sessions, 30 Enters: zsh pad variants, the user's own space
 * before CJK, RPROMPT variants). Columns: name, shell, columns, base64 of every byte the shell wrote, byte offsets of the
 * Enters, base64 of each history entry ('|'-separated). term05-cap7.tsv.gz.b64 (same columns, gzip + base64; the TSV's
 * sha256 is 9de25c97dda63c857ecf499f44fcf505f93c2ce1e54569b1a739d9e47360b54c): 13 REAL fish 4.6.0 sessions, 35 Enters,
 * captured Sat Nov 14 2026 ON the bed host as the test bed's hop user hopfish (only {@code true}
 * no-ops ran; truth = fish's own fish_preexec event): autosuggestions (W-5), right prompts (plain, dim, cwd), Alt-F, Home.
 *
 * <p>Measured (the QA captures replays): vc31 recorded 7 of 68 cap5 Enters WRONG (zsh's inverse-space wide-char pad read
 * as a space: F-3z; zsh RPROMPT recorded with the command: W-6) and 15 of 30 cap6 Enters WRONG; the a11y transcript held 1
 * stale prompt join (W-1) and the 42 -> 30 / 55 resize 2. Now: 0 WRONG; the misses are listed in {@link #MISS} (each one a
 * screen that can't be told from another command's: a miss, never a wrong entry).
 */
public class EnterReadTerm05Test extends TerminalTestCase {

    /** Enters that record nothing, by design (name#enter). */
    static final Set<String> MISS = new HashSet<>(Arrays.asList(
        "m_sp2_plain-bash#0", "m_sp2_plain-zsh#0",          // the user's own 2 spaces at the wrap point (W-1 residual c)
        "u_user_space_last_then_cjk-bash#0",                 // the user's own space in the last cell before CJK ...
        "u_user_space_last_then_cjk-zsh#0",
        "v_pad_hl_none-zsh#0",                               // ... = zsh's zle_highlight=(none) pad, the same screen (F-3z)
        "r2_rp_user_gap-zsh#0",                              // the user's own gap + text reaching the right edge (W-6)
        "r4_rp_home_enter-zsh#0", "r8_rp_left_cursor-zsh#0", // Home / Left before Enter on an RPROMPT line (W-6)
        "r6_rp_user_right_text_home-zsh#0",                  // the user's own right-aligned text, Home before Enter (W-6)
        // cap7 (REAL fish 4.6.0): the cursor moved left / Home into the typed text while a suggestion shows (W-5) ...
        "fd_suggest_cursor_left-fish#1", "fm_suggest_home-fish#1",
        "fi_suggest_rprompt-fish#0",                         // ... fish's right prompt drawn right after the input (W-6)
        "fh_default_prompt-fish#0", "fh_default_prompt-fish#1",  // ... fish's default prompt isn't read as a prompt
        // cap7b (REAL fish 4.6.0, W-4): fish's ⏎ mark after output with no final newline, padded through the margin, so the
        // next prompt is a real soft wrap of the output row (like bash's prompt glued to the output: a miss)
        "fn_no_newline-fish#1", "fo_no_newline_suggest-fish#2"));

    static final class Session {
        String name, shell;
        int columns;
        byte[] bytes;
        int[] enters;
        List<String> truth = new ArrayList<>();
        String prompt() {
            return shell.equals("zsh") ? "consolu-testbed:/tmp% " : "consolu-testbed:/tmp$ "; // bash, fish (cap7)
        }
        boolean rprompt() {
            return name.startsWith("p_rprompt") || name.startsWith("q_rprompt") || name.startsWith("r")
                || name.startsWith("ff_") || name.startsWith("fg_") || name.startsWith("fi_") || name.startsWith("fk_");
        }
    }

    static List<Session> load(String fixture) throws Exception {
        String root = System.getProperty("consolu.root");
        File f = new File(root == null ? "." : root, "test/jvm/term/fixtures/" + fixture);
        byte[] raw = Files.readAllBytes(f.toPath());
        if (fixture.endsWith(".gz.b64")) { // cap7: captured on the bed host, stored gzip + base64 (sha256 of the TSV in the class doc)
            ByteArrayOutputStream tsv = new ByteArrayOutputStream();
            try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.getMimeDecoder().decode(raw)))) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) tsv.write(buf, 0, n);
            }
            raw = tsv.toByteArray();
        }
        List<Session> out = new ArrayList<>();
        for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", -1);
            Session s = new Session();
            s.name = p[0];
            s.shell = p[1];
            s.columns = Integer.parseInt(p[2]);
            s.bytes = Base64.getDecoder().decode(p[3]);
            String[] o = p[4].isEmpty() ? new String[0] : p[4].split(",");
            s.enters = new int[o.length];
            for (int k = 0; k < o.length; k++) s.enters[k] = Integer.parseInt(o[k]);
            if (!p[5].equals("-")) {
                for (String t : p[5].split("\\|")) s.truth.add(new String(Base64.getDecoder().decode(t), StandardCharsets.UTF_8));
            }
            assertEquals(s.name, s.enters.length, s.truth.size());
            out.add(s);
        }
        return out;
    }

    private TerminalEmulator emulator(Session s, int length) {
        TerminalEmulator t = new TerminalEmulator(mOutput, s.columns, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        t.append(s.bytes, length);
        return t;
    }

    static List<String> transcript(TerminalEmulator t) {
        TerminalBuffer b = t.getScreen();
        return Arrays.asList(b.getSelectedText(0, -b.getActiveTranscriptRows(), t.mColumns, t.mRows).split("\n", -1));
    }

    /** A line where a shell prompt follows other text: the next prompt joined to the previous command (W-1). */
    static int staleJoins(List<String> lines) {
        int n = 0;
        for (String l : lines) if (l.indexOf("consolu-testbed:/tmp", 1) > 0) n++;
        return n;
    }

    /**
     * Every Enter, as TerminalScreen.beforeEnter records it: the lastPrompt chain ({@link ScreenText#lastPromptAfter}),
     * and with no last prompt at all (a fresh session): the same result, the truth or a listed miss.
     */
    private int[] replayRecords(String fixture) throws Exception {
        int ok = 0, miss = 0;
        for (Session s : load(fixture)) {
            String last = null;
            for (int k = 0; k < s.enters.length; k++) {
                TerminalEmulator t = emulator(s, s.enters[k]);
                String id = s.name + "#" + k;
                String read = ScreenText.recordAtEnter(t, last);
                String rec = PromptParser.enteredCommand(read);
                String fresh = PromptParser.enteredCommand(ScreenText.recordAtEnter(t, null));
                if (MISS.contains(id)) {
                    assertNull(id + " records nothing", rec);
                    assertNull(id + " records nothing (fresh)", fresh);
                    miss++;
                } else {
                    assertEquals(id, s.truth.get(k).trim(), rec == null ? null : rec.trim());
                    assertEquals(id + " (fresh)", s.truth.get(k).trim(), fresh == null ? null : fresh.trim());
                    ok++;
                }
                last = ScreenText.lastPromptAfter(read);
            }
        }
        return new int[] {ok, miss};
    }

    public void testCap5EveryEnterRecordsTheTruthOrNothing() throws Exception {
        assertEquals("[66, 2]", Arrays.toString(replayRecords("term05-cap5.tsv")));
    }

    public void testCap6EveryEnterRecordsTheTruthOrNothing() throws Exception {
        assertEquals("[23, 7]", Arrays.toString(replayRecords("term05-cap6.tsv")));
    }

    /**
     * W-5 / fish (REAL fish 4.6.0 over the bed's hop, cap7: 13 sessions, 35 Enters). The 21:42 UTC code (W-6, no W-5)
     * recorded 8 WRONG: 7 with fish's autosuggestion appended ({@code true a} as {@code true aaa bbb ccc}) and 1 with fish's
     * right prompt drawn right after the input ({@code true aaa bbb ccc[rp]}). Now 0 WRONG; the misses are in {@link #MISS}.
     */
    public void testCap7FishEveryEnterRecordsTheTruthOrNothing() throws Exception {
        assertEquals("[30, 5]", Arrays.toString(replayRecords("term05-cap7.tsv.gz.b64")));
    }

    /**
     * W-4 (NEXT_0.5 "still capture fish"): cap7b = 2 REAL fish 4.6.0 sessions captured 22:16 UTC on the bed host (TSV sha256
     * cf9ff745950c6ca6e0c69aeef820484bf0e20792ff97ee15048a5e1efa3b7bd3): {@code printf abc} (no final newline), then an
     * Enter. fish prints its ⏎ mark and pads through the margin, so the prompt row is a REAL soft wrap of {@code abc⏎}:
     * the Enter after it records nothing (never {@code abc⏎ ...} or a guessed cut), and the a11y transcript reads the two
     * rows as one line (a named gap: an accessibility join, nothing recorded or run from it).
     */
    public void testCap7bFishNoNewlineMarkRecordsTheTruthOrNothing() throws Exception {
        assertEquals("[3, 2]", Arrays.toString(replayRecords("term05-cap7b.tsv.gz.b64")));
        for (Session s : load("term05-cap7b.tsv.gz.b64")) {
            List<String> tx = transcript(emulator(s, s.bytes.length));
            assertEquals(s.name + " " + tx, 1, staleJoins(tx)); // the ⏎ row + the next prompt (W-4 fish residual)
        }
    }

    /** W-5: what the cut rests on, read off the real fish screens (the suggestion is ON the screen, faint, after the cursor). */
    public void testFishSuggestionIsFaintAfterTheCursor() throws Exception {
        int checked = 0;
        for (Session s : load("term05-cap7.tsv.gz.b64")) {
            boolean shortSug = s.name.startsWith("fa_") || s.name.startsWith("fd_") || s.name.startsWith("fm_");
            if (!shortSug && !s.name.startsWith("fb_") && !s.name.startsWith("fj_")) continue;
            TerminalEmulator t = emulator(s, s.enters[1]);
            ScreenText.Line line = ScreenText.logicalLine(t, t.getCursorRow());
            String sug = s.name.startsWith("fb_") ? "true xxxxxxxxxxxxxx\u2026" : "true aaa bbb ccc";
            assertEquals(s.name, s.prompt() + sug, line.text);
            int x = s.prompt().length() + sug.length() - 1; // the suggestion's last cell
            assertTrue(s.name, faintAt(t, x, t.getCursorRow()));
            assertFalse(s.name, faintAt(t, s.prompt().length(), t.getCursorRow())); // the typed "t"
            String want = s.truth.get(1);
            assertEquals(s.name, MISS.contains(s.name + "#1") ? null : want,
                PromptParser.enteredCommand(ScreenText.recordAtEnter(t, null)));
            checked++;
        }
        assertEquals(5, checked);
    }

    /** W-5: the styles read as a suggestion, and what isn't (a tinted theme color is a named gap: recorded as before). */
    public void testFaintStylesAreTheSuggestionLooks() {
        int fg = TextStyle.COLOR_INDEX_FOREGROUND, bg = TextStyle.COLOR_INDEX_BACKGROUND;
        assertTrue(ScreenText.faint(TextStyle.encode(8, bg, 0)));        // SGR 90 / 38;5;8: fish's + zsh-autosuggestions' default
        assertTrue(ScreenText.faint(TextStyle.encode(fg, bg, TextStyle.CHARACTER_ATTRIBUTE_DIM))); // SGR 2
        assertTrue(ScreenText.faint(TextStyle.encode(240, bg, 0)));      // 256-color gray
        assertTrue(ScreenText.faint(TextStyle.encode(0xff555555, bg, 0))); // fish "555" in 24-bit
        assertFalse(ScreenText.faint(TextStyle.encode(fg, bg, 0)));      // default text
        assertFalse(ScreenText.faint(TextStyle.encode(6, bg, 0)));       // fish's cyan parameters (cap7)
        assertFalse(ScreenText.faint(TextStyle.encode(9, bg, 0)));       // fish's bright-red unknown command (cap7)
        assertFalse(ScreenText.faint(TextStyle.encode(250, bg, 0)));
        assertFalse(ScreenText.faint(TextStyle.encode(0xffffffff, bg, 0)));
        assertFalse(ScreenText.faint(TextStyle.encode(0xff6272a4, bg, 0))); // a tinted theme suggestion color: not caught
        assertFalse(ScreenText.faint(TextStyle.encode(8, bg, TextStyle.CHARACTER_ATTRIBUTE_INVERSE)));
    }

    /**
     * W-7 (review-sec-vc31): the no-echo guard reads the whole joined line too, not only the part after a cut. CONSTRUCTED
     * screen (no real shell draws it since the DCH fix removed W-1 at the source: it needs a soft wrap on 2 blanks into a
     * row that starts with the line's own prompt): the secret word sits before the cut, the colon after it.
     */
    public void testSecretGuardReadsTheWholeJoinedLine() {
        TerminalEmulator t = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        byte[] b = ("consolu-testbed:/tmp$ : Enter passphrase  consolu-testbed:/tmp$ for key: ").getBytes(StandardCharsets.UTF_8);
        t.append(b, b.length);
        assertTrue(t.getScreen().getLineWrap(0));
        assertTrue(ScreenText.shellStartIsCut(t));
        assertEquals("consolu-testbed:/tmp$ for key: ", ScreenText.textBeforeCursor(t));
        assertFalse(com.lulabs.consolu.term.NoEchoPrompt.matches(ScreenText.textBeforeCursor(t))); // vc31's guard alone
        assertTrue(ScreenText.secretPromptAtCursor(t));
        assertFalse(ScreenText.mayTypeCommand(t));
        // never weaker: a plain secret prompt on one row, and a shell prompt (no secret word) on either read
        TerminalEmulator p = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        byte[] pw = "[sudo] password for deploy: ".getBytes(StandardCharsets.UTF_8);
        p.append(pw, pw.length);
        assertTrue(ScreenText.secretPromptAtCursor(p));
        TerminalEmulator q = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        byte[] sh = "consolu-testbed:/tmp$ ls".getBytes(StandardCharsets.UTF_8);
        q.append(sh, sh.length);
        assertFalse(ScreenText.secretPromptAtCursor(q));
    }

    /**
     * 0.5 (term05): a command typed exactly to the right edge leaves Termux's cursor ON the last cell, about to wrap
     * ({@link TerminalEmulator#isAboutToAutoWrap}); the reads put the cursor after that cell, so the last word isn't
     * read as "the cursor on a word reaching the edge" (W-6 fi#0 rule) and textBeforeCursor keeps the last character.
     */
    public void testCommandTypedExactlyToTheEdgeIsRead() throws Exception {
        String[][] cases = {
            {"consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaaa", ": aaaaaaaaaaaaaaaaaa"},
            {"consolu-testbed:/tmp$ : " + "\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d", ": \u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d\u4e2d"},
            {"consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaaa\033[1D", null}, // the cursor moved onto the last word: a miss
        };
        for (String[] c : cases) {
            TerminalEmulator t = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
            byte[] b = c[0].getBytes(StandardCharsets.UTF_8);
            t.append(b, b.length);
            assertEquals(c[0], 0, t.getCursorRow());
            assertEquals(c[0], c[1] != null, t.isAboutToAutoWrap());
            assertEquals(c[0], c[1], PromptParser.enteredCommand(ScreenText.recordAtEnter(t, null)));
            assertEquals(c[0], c[1], PromptParser.enteredCommand(ScreenText.textAtEnter(t)));
            if (c[1] != null) assertEquals(c[0], "consolu-testbed:/tmp$ " + c[1], ScreenText.textBeforeCursor(t));
        }
        // a no-echo prompt that ends exactly at the edge: the guard reads it through its last character
        TerminalEmulator p = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        byte[] pw = "[sudo] password for deploy-maintenance-x: ".getBytes(StandardCharsets.UTF_8);
        assertEquals(42, pw.length);
        p.append(pw, pw.length);
        assertTrue(p.isAboutToAutoWrap());
        assertTrue(ScreenText.secretPromptAtCursor(p));
        // how often the REAL captures park the cursor at an Enter (readline, ZLE and fish move it to the next row)
        int parked = 0, enters = 0;
        for (String fixture : new String[] {"term05-cap5.tsv", "term05-cap6.tsv", "term05-cap7.tsv.gz.b64", "term05-cap7b.tsv.gz.b64"}) {
            for (Session s : load(fixture)) {
                for (int k = 0; k < s.enters.length; k++) {
                    if (emulator(s, s.enters[k]).isAboutToAutoWrap()) parked++;
                    enters++;
                }
            }
        }
        System.out.println("T05PARKED " + parked + " of " + enters + " real Enters");
        assertEquals(68 + 30 + 35 + 5, enters);
    }

    private static boolean faintAt(TerminalEmulator t, int column, int row) {
        TerminalBuffer b = t.getScreen();
        return ScreenText.faint(b.allocateFullLineIfNecessary(b.externalToInternalRow(row)).getStyle(column));
    }

    /**
     * The a11y transcript (TerminalView's text, copy, TermSessions' transcript: TerminalBuffer.getSelectedText) and the same
     * after a resize to 30 / 55 columns (W-3 reflow): every entered line reads exactly as the shell's history has it, and no
     * prompt is ever joined to the previous command. Not on RPROMPT lines (the right prompt IS on the screen), and not for
     * zsh's zle_highlight=(none) pad (a plain space the screen can't tell from a typed one: read as a space).
     */
    public void testTranscriptAndResizeReadEveryLineExactly() throws Exception {
        int exact = 0;
        for (String fixture : new String[] {"term05-cap5.tsv", "term05-cap6.tsv", "term05-cap7.tsv.gz.b64"}) {
            for (Session s : load(fixture)) {
                if (s.name.startsWith("fh_")) continue; // fish's default prompt, not the bed prompt prompt() expects
                for (int cols : new int[] {s.columns, 30, 55}) {
                    TerminalEmulator t = emulator(s, s.bytes.length);
                    if (cols != s.columns) t.resize(cols, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS);
                    List<String> tx = transcript(t);
                    assertEquals(s.name + " @" + cols + " stale joins " + tx, 0, staleJoins(tx));
                    if (s.rprompt()) continue;
                    for (int k = 0; k < s.truth.size(); k++) {
                        String want = s.prompt() + s.truth.get(k);
                        if (s.name.equals("v_pad_hl_none-zsh") && k == 0) {
                            assertTrue(s.name + " @" + cols, tx.contains(s.prompt() + ": aaaaaaaaaaaaaaaaa \u4e2d\u4e2d\u4e2d\u4e2d\u4e2d"));
                            continue;
                        }
                        assertTrue(s.name + "#" + k + " @" + cols + ": " + want + " in " + tx, tx.contains(want));
                        exact++;
                    }
                }
            }
        }
        // 64 cap5 + 12 cap6 non-RPROMPT lines, less cap6 v#0, + 23 cap7 fish lines (fish removes the suggestion on Enter), x 3
        assertEquals(3 * (64 + 12 - 1 + 23), exact);
    }

    public void testZshInversePadIsMarkedAndAPlainSpaceIsNot() throws Exception {
        // F-3z: zsh draws the pad before a wide char that doesn't fit as ESC[7m + space + ESC[27m (cap5 b-zsh); the user's
        // own space (cap6 u) and zsh's zle_highlight=(none) pad (cap6 v) are a plain space in the same cell
        for (String fixture : new String[] {"term05-cap5.tsv", "term05-cap6.tsv"}) {
            for (Session s : load(fixture)) {
                if (!s.name.equals("b_cjk_ins_makes_pad-zsh") && !s.name.startsWith("u_user_space") && !s.name.equals("v_pad_hl_none-zsh")) continue;
                TerminalEmulator t = emulator(s, s.enters[0]);
                int padRows = 0;
                for (int r = 0; r < t.mRows; r++) if (t.getScreen().getLineWidePad(r)) padRows++;
                assertEquals(s.name, s.name.startsWith("b_") ? 1 : 0, padRows);
            }
        }
    }

    public void testDchRedrawsLeaveNoWrapFlagBehind() throws Exception {
        // W-1 source: readline / ZLE shorten a wrapped line with DCH (ESC[nP), which blanks the row's last cell; the row
        // must stop being soft-wrapped (cap5 o: Delete on the first row of a 3-row line, then Ctrl-U + `ls`)
        for (Session s : load("term05-cap5.tsv")) {
            if (!s.name.startsWith("o_ascii3_del_row0")) continue;
            TerminalEmulator t = emulator(s, s.bytes.length);
            List<String> tx = transcript(t);
            assertEquals(s.name + " " + tx, 0, staleJoins(tx));
            assertTrue(s.name, tx.contains(s.prompt() + s.truth.get(0)));
        }
    }
}
