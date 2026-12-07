package com.lulabs.consolu.term;

import junit.framework.TestCase;

/** Lu Labs (Consolu, lane ux-fix NIT-09): a command chip never lands after leftover text on the prompt. */
public class ChipInputTest extends TestCase {

    private static final String P = "user@host:~$ ";

    private static void check(String line, String before, String chip, String clear, String text) {
        String[] r = SuggestionEngine.chipInput(line, before, chip);
        assertEquals("clear for [" + line + "|" + before + "]", clear, r[0]);
        assertEquals("text for [" + line + "|" + before + "]", text, r[1]);
    }

    public void testEmptyPromptTypesTheChip() {
        check(P.trim(), P, "htop", "", "htop");
        check("$", "$ ", "df -h", "", "df -h");
    }

    public void testPrefixCompletes() {
        check(P + "ht", P + "ht", "htop", "", "op");
        check(P + "docker", P + "docker", "docker ps", "", " ps");
    }

    public void testLeftoverIsClearedFirst() {
        // The device bug: leftover text + tap htop = "<leftover>htop".
        check(P + "sudo -n true", P + "sudo -n true", "htop", SuggestionEngine.KILL_BEFORE, "htop");
        // Cursor moved left: text after the cursor is cleared too.
        check(P + "htopx", P + "ht", "htop", SuggestionEngine.KILL_LINE, "htop");
        check(P + "abc", P, "htop", SuggestionEngine.KILL_LINE, "htop");
    }

    public void testUnrecognisedPromptWithTextIsCleared() {
        check("weird> partial", "weird> partial", "ls -la", SuggestionEngine.KILL_BEFORE, "ls -la");
        check(">>> x = 1", ">>> x = 1", "exit()", SuggestionEngine.KILL_BEFORE, "exit()");
    }

    public void testAlternateScreenOrBlankLineSendsNoClear() {
        check("", "", "htop", "", "htop");
        check(null, null, "htop", "", "htop");
        check("   ", "", "htop", "", "htop");
    }
}
