package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Lu Labs (Consolu): PromptParser, UrlFinder and CommandHistory (pure text heuristics behind the suggestion row). */
public class TextParsingTest extends TestCase {

    // ------------------------------------------------------------------ PromptParser

    public void testInputStartOnCommonPrompts() {
        assertEquals("ls -la", PromptParser.commandOf("user@host:~$ ls -la"));
        assertEquals("apt update", PromptParser.commandOf("root@web-1:/etc# apt update"));
        assertEquals("git status", PromptParser.commandOf("[demo@nas docker]$ git status"));
        assertEquals("make", PromptParser.commandOf("mbp% make"));
        assertEquals("vim a.txt", PromptParser.commandOf("❯ vim a.txt"));
        assertEquals("", PromptParser.commandOf("demo@consolu:~$ "));
        assertEquals("", PromptParser.commandOf("$"));
        assertEquals("echo 中文", PromptParser.commandOf("u@h:~/文件$ echo 中文"));
    }

    public void testNotAPrompt() {
        assertNull(PromptParser.commandOf("total 48"));
        assertNull(PromptParser.commandOf("echo \"$ not a prompt\""));
        assertNull(PromptParser.commandOf("price: 5$each"));
        assertNull(PromptParser.commandOf(null));
        assertFalse(PromptParser.isAtPrompt("Reading package lists..."));
        assertTrue(PromptParser.isAtPrompt("demo@consolu:~$ ls"));
    }

    public void testShellVersusReplPrompts() {
        assertTrue(PromptParser.isShellPrompt("user@host:~$ ls"));
        assertTrue(PromptParser.isShellPrompt("root@h:/# id"));
        assertTrue(PromptParser.isShellPrompt("host% ls"));
        assertTrue(PromptParser.isShellPrompt("❯ ls"));
        assertFalse(PromptParser.isShellPrompt(">>> print(1)"));
        assertFalse(PromptParser.isShellPrompt("... x = 2"));
        assertFalse(PromptParser.isShellPrompt("mysql> select 1;"));
        assertFalse(PromptParser.isShellPrompt("postgres=# select 1;"));
        assertFalse(PromptParser.isShellPrompt("postgres-# from t;"));
        assertFalse(PromptParser.isShellPrompt("irb(main):001:0> 1"));
        assertFalse(PromptParser.isShellPrompt("PS C:\\> dir"));
        assertFalse(PromptParser.isShellPrompt("ghci λ 1+1"));
        assertFalse(PromptParser.isShellPrompt("plain output line"));
    }

    public void testProgramOfSkipsWrappers() {
        assertEquals("vim", PromptParser.programOf("vim /etc/hosts"));
        assertEquals("systemctl", PromptParser.programOf("sudo systemctl restart nginx"));
        assertEquals("less", PromptParser.programOf("sudo -u www-data less /var/log/x"));
        assertEquals("make", PromptParser.programOf("nice -n 10 make -j4"));
        assertEquals("python3", PromptParser.programOf("FOO=1 BAR=2 /usr/bin/python3 app.py"));
        assertEquals("df", PromptParser.programOf("watch -n 2 df -h"));
        assertEquals("htop", PromptParser.programOf("env TERM=xterm htop"));
        assertNull(PromptParser.programOf("   "));
        assertNull(PromptParser.programOf(null));
        assertEquals(Arrays.asList("restart", "nginx"), Arrays.asList(PromptParser.argsOf("sudo systemctl restart nginx")));
        assertEquals(0, PromptParser.argsOf("ls").length);
    }

    // ------------------------------------------------------------------ UrlFinder

    public void testUrlAtFindsAndTrims() {
        String t = "see https://example.com/a?b=1, then (https://x.org/wiki/Foo_(bar)) and www.example.net.";
        assertEquals("https://example.com/a?b=1", UrlFinder.urlAt(t, t.indexOf("example")));
        assertEquals("https://x.org/wiki/Foo_(bar)", UrlFinder.urlAt(t, t.indexOf("wiki")));
        assertEquals("https://www.example.net", UrlFinder.urlAt(t, t.indexOf("example.net")));
        assertNull(UrlFinder.urlAt(t, t.indexOf("then")));
        assertNull(UrlFinder.urlAt(t, -1));
        assertNull(UrlFinder.urlAt(null, 0));
    }

    public void testUrlStopsAtCjkPunctuation() {
        String t = "文件在https://example.com/docs。下一步";
        assertEquals("https://example.com/docs", UrlFinder.urlAt(t, t.indexOf("docs")));
        assertNull(UrlFinder.urlAt(t, t.indexOf("下")));
        assertNull(UrlFinder.urlAt("https://", 2));
    }

    // ------------------------------------------------------------------ CommandHistory

    public void testHistoryNewestFirstDedupAndCap() {
        CommandHistory h = new CommandHistory(3);
        final List<List<String>> changes = new ArrayList<>();
        h.setListener(new CommandHistory.Listener() {
            @Override
            public void onHistoryChanged(List<String> newestFirst) {
                changes.add(newestFirst);
            }
        });
        assertTrue(h.add("ls"));
        assertTrue(h.add("df -h"));
        assertTrue(h.add("ls"));
        assertEquals(Arrays.asList("ls", "df -h"), h.newestFirst());
        h.add("htop");
        h.add("free -h");
        assertEquals(Arrays.asList("free -h", "htop", "ls"), h.newestFirst());
        assertEquals(5, changes.size());
        assertEquals(Arrays.asList("free -h", "htop"), h.recent(2));
        h.add("docker ps");
        h.add("docker logs -f web");
        assertEquals(Arrays.asList("docker logs -f web", "docker ps"), h.matching("docker", 5));
        assertTrue(h.matching("docker ps", 5).isEmpty()); // must be longer than the prefix
    }

    public void testHistoryRejectsNoiseAndSecrets() {
        CommandHistory h = new CommandHistory();
        assertFalse(h.add(" secret-ignorespace"));
        assertFalse(h.add(""));
        assertFalse(h.add("a\nb"));
        assertFalse(h.add("mysql -u root -phunter2"));
        assertFalse(h.add("export API_KEY=abc"));
        assertFalse(h.add("curl -u admin:pw https://x"));  // gitleaks:allow (synthetic test value / parser string)
        assertFalse(h.add("git clone https://user:tok@github.com/x/y"));  // trufflehog:ignore (synthetic test value / parser string)
        assertFalse(h.add("sshpass -p pw ssh host"));
        assertFalse(h.add("echo gh" + "p_0123456789abcdefghijABCDEFGHIJ0123456789"));
        assertTrue(h.add("cd /var/lib/docker/overlay2/0123456789abcdef0123456789abcdef0123456789abcdef"));
        assertTrue(h.add("ls -la"));
        assertTrue(CommandHistory.isSensitive("PASSWORD=x ./run"));
        assertFalse(CommandHistory.isSensitive("systemctl status nginx"));
        h.setAll(Arrays.asList("ls", "ls", "token=abc", "uptime"));
        assertEquals(Arrays.asList("ls", "uptime"), h.newestFirst());
        h.clear();
        assertTrue(h.newestFirst().isEmpty());
    }

    public void testHistoryNeverKeepsHiddenCharacters() {
        // 0.5 (term05; review-sec-sn7 INFO): a chip must never look different from what it types
        CommandHistory h = new CommandHistory();
        String[] hidden = {
            "rm -rf /tmp/a\u007f", "ls \u0085x", "ls \u009bx", // DEL, C1 NEL, C1 CSI
            "rm -rf /tmp/\u200bx", "echo a\u200cb", "echo a\u200db", "echo a\u2060b", "\ufeffls", "echo a\u00adb", // zero-width / soft hyphen
            "rm -rf \u202e/ cod.txt", "ls \u202ax\u202c", "ls \u2066x\u2069", "ls \u200ex", "ls \u200fx", "ls \u061cx", // bidi
            "ls \udb40\udc01x", // U+E0001 LANGUAGE TAG (a supplementary format character)
            "echo a\u2028b", "echo a\u2029b"}; // line / paragraph separators
        for (String c : hidden) {
            assertFalse(c, h.add(c));
            assertTrue(c, CommandHistory.hasHiddenChars(c));
        }
        assertTrue(h.newestFirst().isEmpty());
        // restored from storage: dropped too
        h.setAll(Arrays.asList("uptime", "rm -rf \u202e/ cod.txt", "df -h"));
        assertEquals(Arrays.asList("uptime", "df -h"), h.newestFirst());
        // visible text of any script stays
        for (String c : new String[] {"ls \u4e2d\u6587", "cat \u05e9\u05dc\u05d5\u05dd.txt", "echo \u0645\u0631\u062d\u0628\u0627",
            "echo caf\u00e9", "echo \ud83d\ude00", "printf 'a\tb'"}) {
            assertFalse(c, CommandHistory.hasHiddenChars(c));
            assertTrue(c, h.add(c));
        }
    }
}
