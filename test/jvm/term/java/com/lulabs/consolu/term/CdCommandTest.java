package com.lulabs.consolu.term;

import junit.framework.TestCase;

/** Lu Labs (Consolu 0.2, term-polish): the cd typed for Files → "Open terminal here" (WorkspaceEntry.openTerminalAt). */
public class CdCommandTest extends TestCase {

    public void testPlainAndSpacedPaths() {
        assertEquals("cd -- '/etc/nginx'", CdCommand.of("/etc/nginx"));
        assertEquals("cd -- '/srv/my site'", CdCommand.of("/srv/my site"));
        assertEquals("cd -- '/'", CdCommand.of("/"));
        assertEquals("cd -- '~/x'", CdCommand.of("~/x")); // quoted: a literal "~" folder, never the home (files-ui sends absolute paths)
    }

    public void testSingleQuotesAreEscaped() {
        assertEquals("cd -- '/srv/it'\\''s'", CdCommand.of("/srv/it's"));
        assertEquals("''\\'''\\'''", CdCommand.quote("''"));
        assertEquals("''", CdCommand.quote(""));
        assertEquals("''", CdCommand.quote(null));
    }

    public void testShellMetacharactersStayLiteral() {
        // Inside single quotes nothing expands: $ ` ; & | * ? ( ) < > ! # and a leading "-" (after "--").
        String p = "/tmp/$(rm -rf ~)`id`;&|*?<>!#x";
        assertEquals("cd -- '" + p + "'", CdCommand.of(p));
        assertEquals("cd -- '-rf'", CdCommand.of("-rf"));
        assertEquals("cd -- '/srv/文件/日誌'", CdCommand.of("/srv/文件/日誌"));
    }

    public void testControlCharactersAreNeverTyped() {
        assertNull(CdCommand.of("/tmp/a\nrm -rf ~"));
        assertNull(CdCommand.of("/tmp/a\rb"));
        assertNull(CdCommand.of("/tmp/\u001b[31m"));
        assertNull(CdCommand.of("/tmp/a\tb"));
        assertNull(CdCommand.of("/tmp/\u0000"));
        assertNull(CdCommand.of("/tmp/\u007f"));
        assertNull(CdCommand.of("/tmp/\u009b31m")); // C1 CSI
        assertNull(CdCommand.of("/tmp/\u2028x"));
        assertNull(CdCommand.of(""));
        assertNull(CdCommand.of(null));
        StringBuilder b = new StringBuilder("/");
        for (int i = 0; i < CdCommand.MAX_PATH; i++) b.append('a');
        assertNull(CdCommand.of(b.toString()));
        assertTrue(CdCommand.hasControl("a\nb"));
        assertFalse(CdCommand.hasControl("/a b/c"));
    }

    /**
     * fix10-core, security-0.2 SHOULD-2-01: fish treats \' and \\ as escapes inside single quotes, so any path with a
     * backslash is refused (never typed, never copied) whatever the login shell.
     */
    public void testBackslashPathsAreNeverTyped() {
        assertNull(CdCommand.of("/srv/a\\'b"));          // a\'b: fish would close the quote early
        assertNull(CdCommand.of("/srv/a\\\\'; id; echo '")); // a\\'; id; ...: fish reads \\ as one backslash
        assertNull(CdCommand.of("/srv/a\\b"));
        assertNull(CdCommand.of("\\"));
        assertNull(CdCommand.of("/srv/x\\"));
        // no backslash: unchanged
        assertEquals("cd -- '/srv/a'\\''b'", CdCommand.of("/srv/a'b"));
        // fish-style reading of what we would have typed for a quote-only name stays one literal word
        assertEquals("/srv/it's", unquoteFish(CdCommand.quote("/srv/it's")));
        // ...but not for a backslash before a quote: why of() refuses it
        boolean broke;
        try {
            broke = !"/srv/a\\'b".equals(unquoteFish(CdCommand.quote("/srv/a\\'b")));
        } catch (junit.framework.AssertionFailedError e) {
            broke = true; // fish leaves "b" outside the quotes
        }
        assertTrue("POSIX quoting of a\\'b is not one fish word", broke);
    }

    /** fish's single-quote rules: inside quotes only \' and \\ are escapes; outside, a backslash escapes the next char. */
    private static String unquoteFish(String w) {
        StringBuilder out = new StringBuilder();
        boolean inSingle = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (inSingle) {
                if (c == '\\' && i + 1 < w.length() && (w.charAt(i + 1) == '\'' || w.charAt(i + 1) == '\\')) out.append(w.charAt(++i));
                else if (c == '\'') inSingle = false;
                else out.append(c);
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '\\' && i + 1 < w.length()) {
                out.append(w.charAt(++i));
            } else {
                fail("unquoted char " + c + " in " + w);
            }
        }
        assertFalse("unterminated quote in " + w, inSingle);
        return out.toString();
    }

    /** The quoted form round-trips through a POSIX sh word parser (single quotes + backslash outside quotes). */
    public void testQuoteRoundTrip() {
        String[] paths = {"/a", "/it's", "/''", "/a'b'c", "/ x ", "/$HOME", "/\\", "/文件's"};
        for (String p : paths) assertEquals(p, unquoteSh(CdCommand.quote(p)));
    }

    private static String unquoteSh(String w) {
        StringBuilder out = new StringBuilder();
        boolean inSingle = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (inSingle) {
                if (c == '\'') inSingle = false;
                else out.append(c);
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '\\' && i + 1 < w.length()) {
                out.append(w.charAt(++i));
            } else {
                fail("unquoted char " + c + " in " + w);
            }
        }
        assertFalse("unterminated quote in " + w, inSingle);
        return out.toString();
    }

    public void testCanTypeOnlyAtAnEmptyShellPrompt() {
        assertTrue(CdCommand.canTypeAt("deploy@web-1:~$", "deploy@web-1:~$ "));
        assertTrue(CdCommand.canTypeAt("root@h:/#", "root@h:/# "));
        assertTrue(CdCommand.canTypeAt("[u@h nginx]$", "[u@h nginx]$ "));
        // something typed, or text after the cursor: never mixed into the user's line
        assertFalse(CdCommand.canTypeAt("deploy@web-1:~$ git st", "deploy@web-1:~$ git st"));
        assertFalse(CdCommand.canTypeAt("deploy@web-1:~$ git status", "deploy@web-1:~$ "));
        // a program is running / a REPL / a database client / a password prompt / no prompt at all
        assertFalse(CdCommand.canTypeAt(">>>", ">>> "));
        assertFalse(CdCommand.canTypeAt("postgres=#", "postgres=# "));
        assertFalse(CdCommand.canTypeAt("mysql>", "mysql> "));
        assertFalse(CdCommand.canTypeAt("[sudo] password for deploy:", "[sudo] password for deploy: "));
        assertFalse(CdCommand.canTypeAt("Downloading 45%", "Downloading 45%"));
        assertFalse(CdCommand.canTypeAt("", ""));
        assertFalse(CdCommand.canTypeAt(null, null));
    }
}
