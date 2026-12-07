package com.lulabs.consolu.term;

import com.lulabs.consolu.term.SuggestionEngine.App;
import com.lulabs.consolu.term.SuggestionEngine.Kind;
import com.lulabs.consolu.term.SuggestionEngine.State;
import com.lulabs.consolu.term.SuggestionEngine.Suggestion;

import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Lu Labs (Consolu): suggestion-row chips (DESIGN §3.2: vim → :w :q Esc; less/man → q n; docker → logs -f). */
public class SuggestionEngineTest extends TestCase {

    private static State fullscreen(String fg, String lastCommand) {
        State s = new State();
        s.altScreen = true;
        s.foreground = fg;
        s.lastCommand = lastCommand;
        s.promptKnown = true;
        return s;
    }

    private static State prompt(String lastCommand, String input) {
        State s = new State();
        s.atPrompt = true;
        s.promptKnown = true;
        s.lastCommand = lastCommand;
        s.foreground = PromptParser.programOf(lastCommand);
        s.currentInput = input;
        return s;
    }

    private static List<String> labels(List<Suggestion> l) {
        List<String> out = new ArrayList<>();
        for (Suggestion s : l) out.add(s.label);
        return out;
    }

    public void testVimChips() {
        State s = fullscreen("vim", "vim /etc/nginx/nginx.conf");
        assertEquals(App.VIM, SuggestionEngine.detectApp(s));
        List<Suggestion> l = SuggestionEngine.suggest(s, new CommandHistory(), null, 10);
        assertTrue(labels(l).containsAll(Arrays.asList("Esc", ":w", ":q")));
        for (Suggestion x : l) assertEquals(Kind.KEY, x.kind);
        assertEquals(SuggestionEngine.ESC + ":w\r", l.get(1).text);
        // nvim via the title only (foreground unknown, e.g. after reattaching tmux)
        State t = new State();
        t.altScreen = true;
        t.title = "NVIM ~/notes.md";
        assertEquals(App.VIM, SuggestionEngine.detectApp(t));
    }

    public void testPagerChipsForLessManAndAltScreenlessPagers() {
        assertEquals(App.PAGER, SuggestionEngine.detectApp(fullscreen("less", "less /var/log/syslog")));
        assertEquals(App.PAGER, SuggestionEngine.detectApp(fullscreen("man", "man tar")));
        List<String> keys = labels(SuggestionEngine.keysFor(App.PAGER));
        assertTrue(keys.containsAll(Arrays.asList("q", "n")));
        // systemctl status pipes through less -X (no alternate screen) and waits for keys
        State s = new State();
        s.promptKnown = true;
        s.atPrompt = false;
        s.foreground = "systemctl";
        s.lastCommand = "systemctl status nginx";
        assertEquals(App.PAGER, SuggestionEngine.detectApp(s));
        s.lastCommand = "journalctl -u nginx -f";
        s.foreground = "journalctl";
        assertEquals(App.RUNNING, SuggestionEngine.detectApp(s));
        assertEquals(Arrays.asList("Ctrl-C"), labels(SuggestionEngine.suggest(s, null, null, 8)));
    }

    public void testDockerFollowUpsAtPrompt() {
        CommandHistory h = new CommandHistory();
        h.add("docker ps");
        List<Suggestion> l = SuggestionEngine.suggest(prompt("docker ps", ""), h, null, 8);
        assertEquals("logs -f", l.get(0).label);
        assertEquals("docker logs -f ", l.get(0).text);
        assertEquals(Kind.SNIPPET, l.get(0).kind);
        // "docker ps" appears once (follow-up and history deduped by text)
        int n = 0;
        for (Suggestion x : l) if (x.text.trim().equals("docker ps")) n++;
        assertEquals(1, n);
        List<Suggestion> c = SuggestionEngine.followUps("sudo docker compose up -d");
        assertEquals("sudo docker compose logs -f ", c.get(0).text);
        assertEquals("compose ps", c.get(1).label);
    }

    public void testSystemctlAndGitFollowUps() {
        List<String> l = labels(SuggestionEngine.followUps("systemctl status nginx"));
        assertEquals(Arrays.asList("restart nginx", "logs -f nginx"), l);
        assertEquals("sudo systemctl restart nginx", SuggestionEngine.followUps("systemctl status nginx").get(0).text);
        List<String> g = labels(SuggestionEngine.followUps("git status"));
        assertFalse(g.contains("git status"));
        assertTrue(g.contains("git pull"));
        assertTrue(SuggestionEngine.followUps(null).isEmpty());
    }

    public void testTypingFiltersHistoryAndSnippets() {
        CommandHistory h = new CommandHistory();
        h.add("docker logs -f web");
        h.add("df -h");
        h.add("docker ps");
        List<Suggestion> snippets = Arrays.asList(new Suggestion(Kind.SNIPPET, "deploy", "docker compose pull && docker compose up -d", null),
            new Suggestion(Kind.SNIPPET, "disk", "du -sh *", null));
        List<Suggestion> l = SuggestionEngine.suggest(prompt(null, "docker"), h, snippets, 8);
        assertEquals(Arrays.asList("docker ps", "docker logs -f web", "deploy"), labels(l));
        assertEquals(Kind.HISTORY, l.get(0).kind);
        assertEquals(Kind.SNIPPET, l.get(2).kind);
    }

    public void testEmptyStateShowsStartersAndMaxIsHonoured() {
        List<Suggestion> l = SuggestionEngine.suggest(prompt(null, ""), new CommandHistory(), null, 8);
        assertEquals(SuggestionEngine.STARTERS.length, l.size());
        assertEquals("htop", l.get(0).label);
        assertEquals(2, SuggestionEngine.suggest(fullscreen("vim", "vim x"), null, null, 2).size());
    }

    public void testOtherApps() {
        assertEquals(App.NANO, SuggestionEngine.detectApp(fullscreen("nano", "nano x")));
        assertEquals(App.HTOP, SuggestionEngine.detectApp(fullscreen("htop", "htop")));
        assertEquals(App.TMUX, SuggestionEngine.detectApp(fullscreen("tmux", "tmux a")));
        assertEquals(App.OTHER_FULLSCREEN, SuggestionEngine.detectApp(fullscreen("mc", "mc")));
        State repl = new State();
        repl.promptKnown = true;
        repl.foreground = "python3";
        repl.lastCommand = "python3";
        assertEquals(App.REPL, SuggestionEngine.detectApp(repl));
        // Unknown prompt style: a plain command is not claimed as "running"
        State unknown = new State();
        unknown.foreground = "make";
        unknown.lastCommand = "make";
        assertEquals(App.SHELL, SuggestionEngine.detectApp(unknown));
        unknown.lastCommand = "tail -f /var/log/syslog";
        unknown.foreground = "tail";
        assertEquals(App.RUNNING, SuggestionEngine.detectApp(unknown));
    }
}
