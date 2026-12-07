package com.lulabs.consolu.term;

import com.termux.terminal.TerminalSession;

import junit.framework.TestCase;

/** Lu Labs (Consolu): TermSessions keeps one terminal session per app session across screens and reconnects. */
public class TermSessionsTest extends TestCase {

    private final LoopbackSessionTest.Looper looper = new LoopbackSessionTest.Looper();

    private static StreamTerminalTransport transport() {
        BytePipe in = new BytePipe(1024), out = new BytePipe(1024);
        return new StreamTerminalTransport(in.in, out.out, null, null);
    }

    @Override
    protected void setUp() {
        TermSessions.sTestExecutor = looper;
        TermSessions.setReconnectDividerSource(null);
        TermSessions.setReconnectDivider("── Reconnected · new shell ──");
    }

    @Override
    protected void tearDown() {
        TermSessions.forget("a");
        TermSessions.forget("b");
        TermSessions.sTestExecutor = null;
    }

    public void testSameTransportSameSessionNewTransportReplaces() throws Exception {
        StreamTerminalTransport t1 = transport();
        TerminalSession s1 = TermSessions.obtain("a", t1);
        assertSame("a second screen on the same transport must not add a second reader", s1, TermSessions.obtain("a", t1));
        s1.updateSize(80, 24, 10, 20);
        assertTrue(s1.isRunning());
        StreamTerminalTransport t2 = transport(); // reconnect
        TerminalSession s2 = TermSessions.obtain("a", t2);
        assertNotSame(s1, s2);
        assertTrue(looper.pumpUntil(() -> !s1.isRunning(), 3000));
        assertEquals(TerminalExit.Kind.CLOSED, s1.getExit().kind);
        assertTrue(t1.isClosed());
        assertFalse(t2.isClosed());
        assertSame(s2, TermSessions.peek("a"));
        assertSame(TermSessions.history("a"), TermSessions.history("a"));
    }

    public void testReleaseKeepsLiveDropsEnded() throws Exception {
        StreamTerminalTransport t = transport();
        TerminalSession s = TermSessions.obtain("b", t);
        s.updateSize(80, 24, 10, 20);
        TermSessions.retain("b");
        TermSessions.release("b");
        assertSame("a live session survives its screen going away", s, TermSessions.peek("b"));
        TermSessions.retain("b");
        t.notifyClosed(TerminalExit.exited(0));
        t.close();
        assertTrue(looper.pumpUntil(() -> s.getExit() != null, 3000));
        TermSessions.release("b");
        assertNull("an ended session nobody shows is dropped", TermSessions.peek("b"));
    }

    /** fix12 (RC10-E01): a reconnect's new terminal starts with the old shell's text, then a dim divider, then the new shell. */
    public void testReconnectCarriesTranscriptAndDividerIntoTheNewSession() throws Exception {
        BytePipe in1 = new BytePipe(4096);
        StreamTerminalTransport t1 = new StreamTerminalTransport(in1.in, new BytePipe(1024).out, null, null);
        TerminalSession s1 = TermSessions.obtain("a", t1);
        s1.updateSize(40, 6, 10, 20);
        StringBuilder old = new StringBuilder();
        for (int i = 1; i <= 12; i++) old.append("old line ").append(i).append("\r\n"); // 12 > 6 rows: scrollback too
        old.append("$ ");
        in1.out.write(old.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        in1.out.flush();
        assertTrue(looper.pumpUntil(() -> s1.getEmulator().getScreen().getTranscriptText().endsWith("$"), 3000));

        TermSessions.setReconnectDivider("── 已重新連線 · 新的 shell ──");
        BytePipe in2 = new BytePipe(4096);
        StreamTerminalTransport t2 = new StreamTerminalTransport(in2.in, new BytePipe(1024).out, null, null);
        TerminalSession s2 = TermSessions.obtain("a", t2);
        assertNotSame(s1, s2);
        assertNull("nothing shown before a screen sizes it", s2.getEmulator());
        s2.updateSize(40, 6, 10, 20);
        in2.out.write("new$ ".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        in2.out.flush();
        assertTrue(looper.pumpUntil(() -> s2.getEmulator().getScreen().getTranscriptText().endsWith("new$"), 3000));
        String text = s2.getEmulator().getScreen().getTranscriptText();
        String[] lines = text.split("\n");
        assertEquals("old line 1", lines[0]); // the scrollback came along, oldest first
        assertEquals("old line 12", lines[11]);
        assertEquals("$", lines[12]);
        assertEquals("── 已重新連線 · 新的 shell ──", lines[13]);
        assertEquals("new$", lines[14]);
        assertEquals(15, lines.length);
        // the divider row is dim (SGR 2 = TextStyle CHARACTER_ATTRIBUTE_DIM), the new shell's row is not
        com.termux.terminal.TerminalBuffer buf = s2.getEmulator().getScreen();
        int dividerRow = -1, newRow = -1;
        for (int r = -buf.getActiveTranscriptRows(); r < 6; r++) {
            String row = buf.getSelectedText(0, r, 40, r).trim();
            if (row.startsWith("──")) dividerRow = r;
            if (row.equals("new$")) newRow = r;
        }
        assertTrue(dividerRow != -1 && newRow == dividerRow + 1);
        long dimStyle = buf.getStyleAt(dividerRow, 3);
        long plainStyle = buf.getStyleAt(newRow, 0);
        assertTrue("divider is dim", (com.termux.terminal.TextStyle.decodeEffect(dimStyle) & com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0);
        assertEquals("the new shell isn't dimmed", 0, com.termux.terminal.TextStyle.decodeEffect(plainStyle) & com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_DIM);
        assertTrue(looper.pumpUntil(() -> !s1.isRunning(), 3000));
        assertTrue(t1.isClosed());
        TermSessions.setReconnectDivider("── Reconnected · new shell ──");
    }

    /** fix12: a session never shown passes its pending text on; a full-screen app's screen is not carried (divider only). */
    public void testCarryOverUnshownAndAlternateScreen() throws Exception {
        StreamTerminalTransport t1 = transport();
        TerminalSession s1 = TermSessions.obtain("b", t1); // never sized
        TerminalSession s2 = TermSessions.obtain("b", transport());
        TerminalSession s3 = TermSessions.obtain("b", transport()); // second reconnect before any screen
        String pending = new String(s3.getPendingPreamble(), java.nio.charset.StandardCharsets.UTF_8);
        // 1.2.13 (C46-B, d04): two reconnects before any screen leave ONE divider (was 2 stacked: the d04 picture).
        assertEquals("two unseen reconnects leave one divider", 1, pending.split("Reconnected · new shell", -1).length - 1);
        assertTrue(looper.pumpUntil(() -> !s1.isRunning() && !s2.isRunning(), 3000));

        BytePipe in = new BytePipe(4096);
        StreamTerminalTransport ta = new StreamTerminalTransport(in.in, new BytePipe(1024).out, null, null);
        TerminalSession sa = TermSessions.obtain("a", ta);
        sa.updateSize(40, 6, 10, 20);
        in.out.write("shell text\r\n\033[?1049hVIM SCREEN".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        in.out.flush();
        assertTrue(looper.pumpUntil(() -> sa.getEmulator().isAlternateBufferActive()
            && sa.getEmulator().getScreen().getTranscriptText().contains("VIM"), 3000));
        String carried = new String(TermSessions.carryOver(sa), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(carried.contains("VIM"));
        assertTrue(carried.endsWith("Reconnected · new shell ──\033[0m\r\n"));
    }

    /**
     * 1.2.11 fix67 (C44-B): the divider is ASKED FOR when a replacement session is made — a language switched after the
     * source was set (no new install / workspace in between) is the one written. Old wiring (a string copied in at
     * install) would write the first language here.
     */
    public void testDividerSourceIsReadAtWriteTime() throws Exception {
        final String[] lang = {"── Reconnected · new shell ──"};
        TermSessions.setReconnectDividerSource(() -> lang[0]);
        try {
            TermSessions.obtain("b", transport());
            lang[0] = "── 已重新連線・新的 shell ──"; // Settings switch; nothing re-installs
            TerminalSession s2 = TermSessions.obtain("b", transport());
            String p2 = new String(s2.getPendingPreamble(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue("the reconnect after the switch writes the new language", p2.endsWith("── 已重新連線・新的 shell ──\033[0m\r\n"));
            assertFalse(p2.contains("Reconnected · new shell"));
            lang[0] = "── Reconnected · new shell ──"; // and back
            TerminalSession s3 = TermSessions.obtain("b", transport());
            String p3 = new String(s3.getPendingPreamble(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue("the next reconnect follows the next switch", p3.endsWith("── Reconnected · new shell ──\033[0m\r\n"));
            // 1.2.13 (d04): s2 was never shown and printed nothing after its divider, so that divider is replaced, in the
            // language current now (was: kept, stacked).
            assertEquals("the unseen divider was replaced, in the current language", 0, p3.split("已重新連線", -1).length - 1);
            assertEquals("one divider in p3", 1, p3.split("Reconnected · new shell", -1).length - 1);
            assertEquals("now() = the source's answer", "── Reconnected · new shell ──", TermSessions.dividerNow());
            lang[0] = "   "; // blank → the fixed text
            assertEquals("── Reconnected · new shell ──", TermSessions.dividerNow());
            TermSessions.setReconnectDivider("── fixed ──");
            lang[0] = null;
            assertEquals("null answer → the fixed text", "── fixed ──", TermSessions.dividerNow());
            TermSessions.setReconnectDividerSource(() -> { throw new IllegalStateException("resources gone"); });
            assertEquals("a throwing source never breaks a reconnect", "── fixed ──", TermSessions.dividerNow());
            TerminalSession s4 = TermSessions.obtain("b", transport());
            assertTrue(new String(s4.getPendingPreamble(), java.nio.charset.StandardCharsets.UTF_8).endsWith("── fixed ──\033[0m\r\n"));
        } finally {
            TermSessions.setReconnectDividerSource(null);
            TermSessions.setReconnectDivider("── Reconnected · new shell ──");
        }
    }

    private static int count(String s, String what) {
        return s.split(java.util.regex.Pattern.quote(what), -1).length - 1;
    }

    private static String pendingOf(TerminalSession s) {
        byte[] p = s.getPendingPreamble();
        return p == null ? "" : new String(p, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 1.2.13 (C46-B, d04): N drops while the terminal isn't on screen → one divider above the one banner, not N. */
    public void testD04ManyUnseenDropsGiveOneDivider() throws Exception {
        BytePipe in1 = new BytePipe(4096);
        StreamTerminalTransport t1 = new StreamTerminalTransport(in1.in, new BytePipe(1024).out, null, null);
        TerminalSession s1 = TermSessions.obtain("a", t1);
        s1.updateSize(40, 6, 10, 20);
        in1.out.write("motd\r\nhost:~$ ".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        in1.out.flush();
        assertTrue(looper.pumpUntil(() -> s1.getEmulator().getScreen().getTranscriptText().endsWith("host:~$"), 3000));
        TerminalSession last = null;
        for (int i = 0; i < 2; i++) last = TermSessions.obtain("a", transport()); // 2 drops, nothing shown in between
        String p = pendingOf(last);
        assertEquals("2 drops → 1 divider", 1, count(p, "Reconnected · new shell"));
        assertTrue("old shell text kept", p.startsWith("motd\r\nhost:~$\r\n"));
        for (int i = 0; i < 3; i++) last = TermSessions.obtain("a", transport()); // 5 in all
        assertEquals("5 drops → 1 divider", 1, count(pendingOf(last), "Reconnected · new shell"));
        final TerminalSession shown = last;
        shown.updateSize(40, 6, 10, 20);
        String text = shown.getEmulator().getScreen().getTranscriptText();
        assertEquals("one divider row on screen", 1, count(text, "Reconnected · new shell"));
        assertTrue(text.contains("host:~$"));
    }

    /** 1.2.13 (d04): a shell that printed something between two drops keeps its own divider: drop + output + drop → 2. */
    public void testD04OutputBetweenDropsKeepsBothDividers() throws Exception {
        TermSessions.obtain("a", transport()).updateSize(40, 6, 10, 20);
        BytePipe in2 = new BytePipe(4096);
        StreamTerminalTransport t2 = new StreamTerminalTransport(in2.in, new BytePipe(1024).out, null, null);
        TerminalSession s2 = TermSessions.obtain("a", t2); // drop 1
        s2.updateSize(40, 6, 10, 20);
        in2.out.write("banner 2\r\n$ ".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        in2.out.flush();
        assertTrue(looper.pumpUntil(() -> s2.getEmulator().getScreen().getTranscriptText().endsWith("$"), 3000));
        TerminalSession s3 = TermSessions.obtain("a", transport()); // drop 2
        String p = pendingOf(s3);
        assertEquals("drop + output + drop → 2 dividers", 2, count(p, "Reconnected · new shell"));
        assertTrue("the output sits between them", p.indexOf("banner 2") > p.indexOf("Reconnected") && p.indexOf("banner 2") < p.lastIndexOf("Reconnected"));
    }

    /** 1.2.13 (d04): a SHOWN replacement that printed nothing before the next drop: its divider is replaced too. */
    public void testD04ShownSilentShellDividerReplaced() throws Exception {
        TermSessions.obtain("a", transport()).updateSize(40, 6, 10, 20);
        TerminalSession s2 = TermSessions.obtain("a", transport());
        s2.updateSize(40, 6, 10, 20); // on screen, divider row shown, the shell says nothing
        assertEquals(1, count(s2.getEmulator().getScreen().getTranscriptText(), "Reconnected · new shell"));
        TerminalSession s3 = TermSessions.obtain("a", transport());
        assertEquals("one divider, not two", 1, count(pendingOf(s3), "Reconnected · new shell"));
    }

    /** 1.2.13 (d04): the one divider left is in the language current at the last reconnect. */
    public void testD04DividerLanguageFollowsCurrentAppLanguage() throws Exception {
        final String[] lang = {"── Reconnected · new shell ──"};
        TermSessions.setReconnectDividerSource(() -> lang[0]);
        try {
            TermSessions.obtain("b", transport()).updateSize(40, 6, 10, 20);
            TermSessions.obtain("b", transport()); // unseen drop, English
            lang[0] = "── 已重新連線・新的 shell ──"; // in-app switch to 繁體中文
            TerminalSession s3 = TermSessions.obtain("b", transport()); // unseen drop, zh
            String p = pendingOf(s3);
            assertEquals("zh divider once", 1, count(p, "已重新連線"));
            assertEquals("the English one is gone", 0, count(p, "Reconnected · new shell"));
            lang[0] = "── Reconnected · new shell ──"; // and back
            String p4 = pendingOf(TermSessions.obtain("b", transport()));
            assertEquals(1, count(p4, "Reconnected · new shell"));
            assertEquals(0, count(p4, "已重新連線"));
        } finally {
            TermSessions.setReconnectDividerSource(null);
        }
    }

    /**
     * 1.2.14 (C47-B, rev-vc60 NIT-3): fix67's "a divider keeps the language it was written in" still holds when output
     * follows it: EN drop + output + switch to 繁體 + drop → the EN divider kept, then the output, then the zh divider last.
     */
    public void testD04DividerWithOutputKeepsItsLanguage() throws Exception {
        final String[] lang = {"── Reconnected · new shell ──"};
        TermSessions.setReconnectDividerSource(() -> lang[0]);
        try {
            TermSessions.obtain("c", transport()).updateSize(40, 6, 10, 20);
            BytePipe in2 = new BytePipe(4096);
            StreamTerminalTransport t2 = new StreamTerminalTransport(in2.in, new BytePipe(1024).out, null, null);
            TerminalSession s2 = TermSessions.obtain("c", t2); // drop 1, English
            s2.updateSize(40, 6, 10, 20);
            in2.out.write("banner 2\r\n$ ".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            in2.out.flush();
            assertTrue(looper.pumpUntil(() -> s2.getEmulator().getScreen().getTranscriptText().endsWith("$"), 3000));
            lang[0] = "── 已重新連線・新的 shell ──"; // in-app switch to 繁體中文
            String p = pendingOf(TermSessions.obtain("c", transport())); // drop 2, zh
            assertEquals("the EN divider is kept", 1, count(p, "Reconnected · new shell"));
            assertEquals("one zh divider", 1, count(p, "已重新連線"));
            assertTrue("EN, then the output, then zh last",
                p.indexOf("Reconnected · new shell") < p.indexOf("banner 2") && p.indexOf("banner 2") < p.lastIndexOf("已重新連線"));
        } finally {
            TermSessions.setReconnectDividerSource(null);
        }
    }

    /** 1.2.14 (C47-B, rev-vc60 NIT-3): the shown-path removal works for a zh (wide-char) divider too: one zh divider, not two. */
    public void testD04ShownSilentZhDividerReplaced() throws Exception {
        TermSessions.setReconnectDividerSource(() -> "── 已重新連線・新的 shell ──");
        try {
            TermSessions.obtain("d", transport()).updateSize(40, 6, 10, 20);
            TerminalSession s2 = TermSessions.obtain("d", transport());
            s2.updateSize(40, 6, 10, 20); // on screen, the zh divider row shown, the shell says nothing
            assertEquals(1, count(s2.getEmulator().getScreen().getTranscriptText(), "已重新連線"));
            assertEquals("one zh divider, not two", 1, count(pendingOf(TermSessions.obtain("d", transport())), "已重新連線"));
        } finally {
            TermSessions.setReconnectDividerSource(null);
        }
    }

    /** 1.2.13 (d04): the helpers on plain strings (no session). */
    public void testD04Helpers() {
        String d = "── Reconnected · new shell ──";
        assertEquals("x\r\n", TermSessions.dropTrailingDivider("x\r\n" + TermSessions.dividerBytes(d), d));
        assertEquals("unrelated text unchanged", "x\r\ny", TermSessions.dropTrailingDivider("x\r\ny", d));
        assertEquals("null divider → unchanged", "a" + TermSessions.dividerBytes(d), TermSessions.dropTrailingDivider("a" + TermSessions.dividerBytes(d), null));
        assertEquals(d, TermSessions.dividerOf(("old\r\n" + TermSessions.dividerBytes(d)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertNull(TermSessions.dividerOf(null));
        assertNull(TermSessions.dividerOf("plain".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("old\n$", TermSessions.dropTrailingDividerLine("old\n$\n" + d + "\n\n", d));
        assertEquals("output after it → unchanged", "a\n" + d + "\nb", TermSessions.dropTrailingDividerLine("a\n" + d + "\nb", d));
        assertEquals("", TermSessions.dropTrailingDividerLine(d, d));
    }

    public void testForgetFinishes() throws Exception {
        StreamTerminalTransport t = transport();
        TerminalSession s = TermSessions.obtain("a", t);
        s.updateSize(80, 24, 10, 20);
        TermSessions.forget("a");
        assertNull(TermSessions.peek("a"));
        assertTrue(t.isClosed());
        assertTrue(looper.pumpUntil(() -> !s.isRunning(), 3000));
    }
}
