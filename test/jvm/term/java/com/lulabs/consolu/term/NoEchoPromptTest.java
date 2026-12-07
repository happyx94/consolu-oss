package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.util.List;

/** Lu Labs (Consolu 0.2, term-polish, security NIT-D11): chips never type into a no-echo secret prompt. */
public class NoEchoPromptTest extends TestCase {

    static final String[] SECRET = {
        "[sudo] password for deploy: ",
        "Password: ",
        "Password:",
        "deploy@web-1's password: ",
        "Enter passphrase for key '/home/deploy/.ssh/id_ed25519': ",
        "Password for 'https://deploy@git.example.com': ",
        "Enter PIN for 'YubiKey PIV': ",
        "Verification code: ",
        "One-time password (OATH) for `deploy': ",
        "OTP: ",
        "2FA code: ",
        "Enter passcode: ",
        "Enter new UNIX password: ",
        "Retype new password:  ",
        "[sudo] deploy 的密碼：",
        "[sudo] deploy 的密码：",
        "密碼: ",
        "請輸入驗證碼：",
        "パスワード: ",
        "비밀번호: ",
    };

    static final String[] NOT_SECRET = {
        "deploy@web-1:~$ ",
        "root@h:/# ",
        "deploy@web-1:~$ echo password",
        "Opening: ",
        "spinning: ",
        "Username: ",
        "login: ",
        "Password changed.",
        "password: ok and more",
        "Downloading 45%",
        "",
        "mysql> ",
        ">>> ",
        "pinned:x ",
    };

    public void testNoEchoPrompts() {
        for (String s : SECRET) assertTrue("should be secret: [" + s + "]", NoEchoPrompt.matches(s));
    }

    public void testOrdinaryLines() {
        for (String s : NOT_SECRET) assertFalse("not secret: [" + s + "]", NoEchoPrompt.matches(s));
        assertFalse(NoEchoPrompt.matches(null));
    }

    public void testOnlyTheTailIsRead() {
        StringBuilder b = new StringBuilder("Password: ");
        for (int i = 0; i < 300; i++) b.append('x');
        b.append(": ");
        assertFalse(NoEchoPrompt.matches(b.toString())); // the secret word is out of the 200-char window
        assertTrue(NoEchoPrompt.matches(b.toString().substring(0, 50) + " [sudo] password for u: "));
    }

    public void testSuggestOffersOnlyKeysAtANoEchoPrompt() {
        CommandHistory h = new CommandHistory(50);
        h.add("git pull");
        h.add("systemctl restart nginx");
        SuggestionEngine.State st = new SuggestionEngine.State();
        st.promptKnown = false; // an unknown prompt style used to fall back to SHELL chips (history, snippets, starters)
        st.secretPrompt = true;
        List<SuggestionEngine.Suggestion> l = SuggestionEngine.suggest(st, h, null, 12);
        assertFalse(l.isEmpty());
        for (SuggestionEngine.Suggestion s : l) assertEquals(SuggestionEngine.Kind.KEY, s.kind);
        assertEquals("\u0003", l.get(0).text); // Ctrl-C to give up
        st.secretPrompt = false;
        boolean hasText = false;
        for (SuggestionEngine.Suggestion s : SuggestionEngine.suggest(st, h, null, 12)) hasText |= s.kind != SuggestionEngine.Kind.KEY;
        assertTrue("same state without the prompt shows history again", hasText);
    }

    public void testTapTimeCheck() {
        assertFalse(SuggestionEngine.mayType(SuggestionEngine.Kind.HISTORY, "[sudo] password for deploy: "));
        assertFalse(SuggestionEngine.mayType(SuggestionEngine.Kind.SNIPPET, "Password: "));
        assertTrue(SuggestionEngine.mayType(SuggestionEngine.Kind.KEY, "Password: "));
        assertTrue(SuggestionEngine.mayType(SuggestionEngine.Kind.HISTORY, "deploy@web-1:~$ "));
    }
}
