package com.lulabs.consolu.term;

import com.lulabs.consolu.term.SuggestionEngine.Hold;
import com.lulabs.consolu.term.SuggestionEngine.Kind;
import com.lulabs.consolu.term.SuggestionEngine.Suggestion;

import junit.framework.TestCase;

/**
 * Lu Labs (Consolu) 0.4, lane ux04fix: sec-0.4 SN-5 (a long-press on a user snippet chip must never run it unseen; it
 * opens that snippet's sheet with its preview) and ux-0.4 S1 (the pinned "Snippets" chip shows only when the host has
 * snippets, a session is running and no password prompt is up).
 */
public class SnippetChipHoldTest extends TestCase {

    public void testUserSnippetChipHoldOpensPreview() {
        Suggestion s = new Suggestion(Kind.SNIPPET, "deploy", "sudo systemctl restart web\n", null, "snip-1");
        assertEquals(Hold.PREVIEW, SuggestionEngine.holdAction(s));
        assertEquals("snip-1", s.id);
    }

    public void testBuiltInSnippetWithoutIdKeepsRun() {
        // Built-in starters (no saved snippet id) show their command on the chip itself: the 0.2 gesture stays.
        Suggestion s = new Suggestion(Kind.SNIPPET, "ls -la", "ls -la", null);
        assertNull(s.id);
        assertEquals(Hold.RUN, SuggestionEngine.holdAction(s));
    }

    // sec-0.4 SN-6 (review-sec-0.4-r2, vc27): a built-in chip that hides part of its command only types on a long-press.
    public void testFollowUpsThatHideTheCommandOnlyType() {
        assertHold(Hold.TYPE, SuggestionEngine.followUps("systemctl status nginx"), "restart nginx"); // sudo systemctl restart nginx
        assertHold(Hold.TYPE, SuggestionEngine.followUps("systemctl status nginx"), "logs -f nginx"); // journalctl -u nginx -f
        assertHold(Hold.TYPE, SuggestionEngine.followUps("docker compose up -d"), "compose restart"); // ends in a space, restarts all
        assertHold(Hold.TYPE, SuggestionEngine.followUps("docker compose up -d"), "compose ps");
        assertHold(Hold.TYPE, SuggestionEngine.followUps("docker run -d web"), "logs -f"); // "docker logs -f " waits for a name
        assertHold(Hold.TYPE, SuggestionEngine.followUps("apt update"), "upgrade"); // sudo apt upgrade
        assertHold(Hold.TYPE, SuggestionEngine.followUps("docker ps -a"), "stats");
    }

    public void testFollowUpsThatShowTheWholeCommandStillRun() {
        assertHold(Hold.RUN, SuggestionEngine.followUps("cd /etc"), "ls -la");
        assertHold(Hold.RUN, SuggestionEngine.followUps("git pull"), "git status");
        assertHold(Hold.RUN, SuggestionEngine.followUps("docker run -d web"), "docker ps");
        for (String[] st : SuggestionEngine.STARTERS) {
            assertEquals(st[0], Hold.RUN, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, st[0], st[1], null)));
        }
    }

    // sec-0.4 SN-7 (review-sec-sn6, vc28): a chip cut off on screen never RUNS on a long-press; it types instead.
    public void testCutLabelTypesInsteadOfRunning() {
        Suggestion hist = new Suggestion(Kind.HISTORY, "sudo systemctl restart nginx-production", "sudo systemctl restart nginx-production", null);
        assertEquals(Hold.RUN, SuggestionEngine.holdAction(hist, false));
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(hist, true));
        Suggestion git = new Suggestion(Kind.SNIPPET, "git log --oneline -15", "git log --oneline -15", null);
        assertEquals(Hold.RUN, SuggestionEngine.holdAction(git, false));
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(git, true));
        // Unchanged by the cut flag: user snippets keep the preview, keys keep nothing, built-in TYPE stays TYPE.
        Suggestion user = new Suggestion(Kind.SNIPPET, "a very long snippet name that is cut", "echo hi\n", null, "snip-9");
        assertEquals(Hold.PREVIEW, SuggestionEngine.holdAction(user, true));
        assertEquals(Hold.NONE, SuggestionEngine.holdAction(new Suggestion(Kind.KEY, "Esc", "\u001b", null), true));
        assertEquals(Hold.NONE, SuggestionEngine.holdAction(null, true));
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, "upgrade", "sudo apt upgrade", null), false));
    }

    public void testTrailingSpaceOrPaddedLabelNeverRuns() {
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, "kill", "kill ", null)));
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, "ls", "ls\n", null)));
        assertEquals(Hold.TYPE, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, "x", "", null)));
        assertEquals(Hold.RUN, SuggestionEngine.holdAction(new Suggestion(Kind.SNIPPET, " df -h ", "df -h", null)));
    }

    private static void assertHold(Hold want, java.util.List<Suggestion> chips, String label) {
        for (Suggestion s : chips) {
            if (s.label.equals(label)) {
                assertEquals(label + " (" + s.text + ")", want, SuggestionEngine.holdAction(s));
                return;
            }
        }
        fail("no chip labelled " + label + " in " + chips.size() + " follow-ups");
    }

    public void testHistoryHoldRuns() {
        Suggestion s = new Suggestion(Kind.HISTORY, "git status", "git status", null);
        assertEquals(Hold.RUN, SuggestionEngine.holdAction(s));
    }

    public void testKeyChipHoldDoesNothing() {
        Suggestion s = new Suggestion(Kind.KEY, "Esc", "\u001b", "escape");
        assertEquals(Hold.NONE, SuggestionEngine.holdAction(s));
    }

    public void testNullSuggestionIsNone() {
        assertEquals(Hold.NONE, SuggestionEngine.holdAction(null));
    }

    public void testFourArgConstructorLeavesIdNull() {
        assertNull(new Suggestion(Kind.SNIPPET, "a", "b", null).id);
    }

    public void testSnippetsChipVisibility() {
        assertTrue(SuggestionEngine.showSnippetsChip(true, true, false));
        assertFalse("no snippets for the host", SuggestionEngine.showSnippetsChip(false, true, false));
        assertFalse("session not running", SuggestionEngine.showSnippetsChip(true, false, false));
        assertFalse("password prompt up", SuggestionEngine.showSnippetsChip(true, true, true));
    }
}
