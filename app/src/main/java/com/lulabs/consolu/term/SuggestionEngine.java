package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lu Labs (Consolu): chips for the suggestion row above the key bar. Context first (vim → Esc :w :q; less/man →
 * q / n; nano → ^O ^X; htop; tmux; docker → logs -f; systemctl → restart unit; a running command → Ctrl-C), then
 * history (filtered by what is typed), then snippets. Pure Java (JVM-tested).
 *
 * <p>Semantics for the UI: {@link Kind#KEY} chips send {@link Suggestion#text} immediately (keystrokes for the
 * foreground app). {@link Kind#HISTORY} / {@link Kind#SNIPPET} chips TYPE the text without Enter (tap) so nothing runs
 * by accident; a long-press types it and presses Enter.
 */
public final class SuggestionEngine {

    public enum Kind { HISTORY, SNIPPET, KEY }

    public static final class Suggestion {
        public final Kind kind;
        public final String label;
        public final String text;
        /** Optional short hint id (e.g. "save", "exit") the UI localises and shows after the label; may be null. */
        public final String hint;
        /**
         * ux04fix (sec-0.4 SN-5): the user snippet this SNIPPET chip came from (null for built-in starters, history, keys).
         * A chip with an id shows only the snippet's name, so a long-press opens its sheet instead of running it unseen.
         */
        public final String id;

        public Suggestion(Kind kind, String label, String text, String hint) {
            this(kind, label, text, hint, null);
        }

        public Suggestion(Kind kind, String label, String text, String hint, String id) {
            this.kind = kind;
            this.label = label;
            this.text = text;
            this.hint = hint;
            this.id = id;
        }

        @Override
        public String toString() {
            return kind + ":" + label;
        }
    }

    /** What the screen knows right now. */
    public static final class State {
        public boolean altScreen;
        public String title;
        /** Program of the last command the user ran at a prompt (e.g. "vim"), or null. */
        public String foreground;
        /** Full last command line run at a prompt, or null. */
        public String lastCommand;
        /**
         * 0.5 (term05, review-sec-vc31-r2 V31R2-1/-2): the shell prompt {@link #lastCommand} was entered at, trimmed
         * (ScreenText.promptOf), or null; reset to null by an Enter that records nothing. Gates the history record's zsh
         * PROMPT_SP cut (ScreenText.recordAtEnter); lastCommand itself no longer gates any record.
         */
        public String lastPrompt;
        /** Cursor line ends in a recognised prompt. */
        public boolean atPrompt;
        /** A prompt has been recognised at least once in this session (else prompt detection is unreliable). */
        public boolean promptKnown;
        /** Text typed after the prompt, when at a prompt. */
        public String currentInput;
        /**
         * 0.2 (security NIT-D11): the cursor line ends in a no-echo secret prompt ({@link NoEchoPrompt}): only KEY chips
         * (Ctrl-C) are offered, never text that would be typed as the password.
         */
        public boolean secretPrompt;
    }

    public static final String ESC = "\u001b";

    public enum App { SHELL, RUNNING, REPL, VIM, NANO, PAGER, HTOP, TOP, TMUX, OTHER_FULLSCREEN }

    private static final Set<String> VIMS = set("vim", "vi", "nvim", "view", "vimdiff", "nvi", "vim.basic", "vim.tiny");
    private static final Set<String> PAGERS = set("less", "more", "most", "man", "bat", "batcat");
    private static final Set<String> REPLS = set("python", "python3", "python2", "ipython", "node", "psql", "mysql", "mariadb",
        "sqlite3", "redis-cli", "irb", "ghci", "lua", "R", "bc", "mongo", "mongosh", "php");

    private SuggestionEngine() {
    }

    private static Set<String> set(String... s) {
        Set<String> out = new LinkedHashSet<>();
        for (String x : s) out.add(x);
        return out;
    }

    /** Commands whose output goes through a pager that may wait for keys without the alternate screen (less -X). */
    static boolean pagesWithoutAltScreen(String lastCommand) {
        String prog = PromptParser.programOf(lastCommand);
        if (prog == null) return false;
        String[] a = PromptParser.argsOf(lastCommand);
        if (prog.equals("systemctl")) return a.length > 0 && (a[0].equals("status") || a[0].equals("cat") || a[0].startsWith("list-"));
        if (prog.equals("journalctl")) return !contains(a, "-f") && !contains(a, "--follow") && !contains(a, "--no-pager");
        if (prog.equals("git")) return a.length > 0 && (a[0].equals("log") || a[0].equals("diff") || a[0].equals("show") || a[0].equals("blame"));
        return PAGERS.contains(prog);
    }

    private static boolean contains(String[] a, String s) {
        for (String x : a) if (x.equals(s)) return true;
        return false;
    }

    public static App detectApp(State s) {
        String fg = s.foreground;
        String title = s.title == null ? "" : s.title.toLowerCase(Locale.ROOT);
        if (s.altScreen) {
            if (fg != null) {
                if (VIMS.contains(fg)) return App.VIM;
                if (fg.equals("nano") || fg.equals("pico")) return App.NANO;
                if (fg.equals("htop")) return App.HTOP;
                if (fg.equals("top")) return App.TOP;
                if (fg.equals("tmux") || fg.equals("screen") || fg.equals("byobu")) return App.TMUX;
                if (PAGERS.contains(fg) || pagesWithoutAltScreen(s.lastCommand)) return App.PAGER;
            }
            if (title.contains("vim")) return App.VIM;
            if (title.contains("nano")) return App.NANO;
            if (title.contains("htop")) return App.HTOP;
            if (title.startsWith("man ") || title.contains("less")) return App.PAGER;
            if (title.contains("tmux")) return App.TMUX;
            return App.OTHER_FULLSCREEN;
        }
        if (s.atPrompt) return App.SHELL;
        if (fg == null) return App.SHELL;
        if (!s.promptKnown) {
            // Unknown prompt style: only claim "running" for programs that clearly keep the terminal.
            if (REPLS.contains(fg) || pagesWithoutAltScreen(s.lastCommand) || isFollowing(s.lastCommand)) {
                return REPLS.contains(fg) ? App.REPL : pagesWithoutAltScreen(s.lastCommand) ? App.PAGER : App.RUNNING;
            }
            return App.SHELL;
        }
        if (REPLS.contains(fg)) return App.REPL;
        if (pagesWithoutAltScreen(s.lastCommand)) return App.PAGER;
        return App.RUNNING;
    }

    static boolean isFollowing(String cmd) {
        if (cmd == null) return false;
        String prog = PromptParser.programOf(cmd);
        String[] a = PromptParser.argsOf(cmd);
        if ("ping".equals(prog) || "watch".equals(prog) || "top".equals(prog)) return true;
        return contains(a, "-f") || contains(a, "--follow") || contains(a, "-F");
    }

    private static Suggestion key(String label, String text, String hint) {
        return new Suggestion(Kind.KEY, label, text, hint);
    }

    private static Suggestion snip(String label, String text) {
        return new Suggestion(Kind.SNIPPET, label, text, null);
    }

    private static Suggestion hist(String cmd) {
        return new Suggestion(Kind.HISTORY, cmd, cmd, null);
    }

    /** Keystroke chips for a foreground app (empty for SHELL). */
    public static List<Suggestion> keysFor(App app) {
        List<Suggestion> l = new ArrayList<>();
        switch (app) {
            case VIM:
                l.add(key("Esc", ESC, null));
                l.add(key(":w", ESC + ":w\r", "save"));
                l.add(key(":q", ESC + ":q\r", "quit"));
                l.add(key(":wq", ESC + ":wq\r", null));
                l.add(key(":q!", ESC + ":q!\r", "discard"));
                l.add(key("/", ESC + "/", "search"));
                l.add(key("u", ESC + "u", "undo"));
                break;
            case NANO:
                l.add(key("^O", "\u000f", "save"));
                l.add(key("^X", "\u0018", "exit"));
                l.add(key("^W", "\u0017", "search"));
                l.add(key("^K", "\u000b", "cut"));
                l.add(key("^U", "\u0015", "paste"));
                break;
            case PAGER:
                l.add(key("q", "q", "quit"));
                l.add(key("/", "/", "search"));
                l.add(key("n", "n", "next"));
                l.add(key("N", "N", "previous"));
                l.add(key("Space", " ", "page"));
                l.add(key("G", "G", "end"));
                l.add(key("g", "g", "top"));
                break;
            case HTOP:
                l.add(key("q", "q", "quit"));
                l.add(key("F6", ESC + "[17~", "sort"));
                l.add(key("F5", ESC + "[15~", "tree"));
                l.add(key("F9", ESC + "[20~", "kill"));
                l.add(key("/", "/", "search"));
                break;
            case TOP:
                l.add(key("q", "q", "quit"));
                l.add(key("M", "M", "sort_mem"));
                l.add(key("P", "P", "sort_cpu"));
                l.add(key("1", "1", "cpus"));
                break;
            case TMUX:
                l.add(key("^b d", "\u0002d", "detach"));
                l.add(key("^b c", "\u0002c", "new_window"));
                l.add(key("^b n", "\u0002n", "next"));
                l.add(key("^b %", "\u0002%", "split"));
                l.add(key("^b [", "\u0002[", "scroll"));
                break;
            case REPL:
                l.add(key("Ctrl-C", "\u0003", "interrupt"));
                l.add(key("Ctrl-D", "\u0004", "exit"));
                break;
            case RUNNING:
                l.add(key("Ctrl-C", "\u0003", "stop"));
                break;
            case OTHER_FULLSCREEN:
                l.add(key("q", "q", "quit"));
                l.add(key("Esc", ESC, null));
                l.add(key("Ctrl-C", "\u0003", "stop"));
                break;
            default:
                break;
        }
        return l;
    }

    /** Shell-level follow-ups for the last command (typed, never auto-run). */
    public static List<Suggestion> followUps(String lastCommand) {
        List<Suggestion> l = new ArrayList<>();
        String prog = PromptParser.programOf(lastCommand);
        if (prog == null) return l;
        String[] a = PromptParser.argsOf(lastCommand);
        String sudo = lastCommand.trim().startsWith("sudo ") ? "sudo " : "";
        switch (prog) {
            case "docker":
            case "podman": {
                boolean compose = a.length > 0 && a[0].equals("compose");
                String base = sudo + prog + (compose ? " compose" : "");
                l.add(snip("logs -f", base + " logs -f "));
                if (compose) {
                    l.add(snip("compose ps", base + " ps"));
                    l.add(snip("compose restart", base + " restart "));
                } else {
                    l.add(snip(prog + " ps", base + " ps"));
                    l.add(snip("stats", base + " stats --no-stream"));
                }
                break;
            }
            case "docker-compose":
                l.add(snip("logs -f", sudo + "docker-compose logs -f "));
                l.add(snip("ps", sudo + "docker-compose ps"));
                break;
            case "systemctl": {
                String verb = a.length > 0 ? a[0] : "";
                String unit = null;
                for (int i = 1; i < a.length; i++) if (!a[i].startsWith("-")) unit = a[i];
                if (unit != null) {
                    String sudoCtl = sudo.isEmpty() ? "sudo " : sudo;
                    if (!verb.equals("restart")) l.add(snip("restart " + unit, sudoCtl + "systemctl restart " + unit));
                    if (!verb.equals("status")) l.add(snip("status " + unit, "systemctl status " + unit));
                    l.add(snip("logs -f " + unit, "journalctl -u " + unit + " -f"));
                }
                break;
            }
            case "git":
                for (String g : new String[]{"git status", "git pull", "git log --oneline -15", "git diff"}) {
                    if (!g.equals(lastCommand.trim())) l.add(snip(g, g));
                }
                break;
            case "apt":
            case "apt-get":
                if (a.length > 0 && a[0].equals("update")) l.add(snip("upgrade", "sudo " + prog + " upgrade"));
                break;
            case "cd":
                l.add(snip("ls -la", "ls -la"));
                break;
            default:
                break;
        }
        return l;
    }

    public static final String[][] STARTERS = {{"htop", "htop"}, {"df -h", "df -h"}, {"docker ps", "docker ps"}, {"free -h", "free -h"}};

    /**
     * @param snippets user snippets (kind SNIPPET), may be null
     * @param max      cap on chips returned
     */
    public static List<Suggestion> suggest(State s, CommandHistory history, List<Suggestion> snippets, int max) {
        if (s.secretPrompt) { // NIT-D11: a password / passphrase / code prompt: keys only (Ctrl-C to give up)
            List<Suggestion> keys = keysFor(App.RUNNING);
            return keys.size() > max ? new ArrayList<>(keys.subList(0, max)) : keys;
        }
        App app = detectApp(s);
        List<Suggestion> out = new ArrayList<>(keysFor(app));
        if (app == App.SHELL) {
            Set<String> seen = new LinkedHashSet<>();
            String input = s.atPrompt && s.currentInput != null ? s.currentInput.trim().isEmpty() ? "" : s.currentInput : "";
            if (!input.isEmpty()) {
                if (history != null) for (String c : history.matching(input, max)) add(out, seen, hist(c));
                if (snippets != null) for (Suggestion sn : snippets) if (sn.text.startsWith(input)) add(out, seen, sn);
            } else {
                for (Suggestion f : followUps(s.lastCommand)) add(out, seen, f);
                if (history != null) for (String c : history.recent(max)) add(out, seen, hist(c));
                if (snippets != null) for (Suggestion sn : snippets) add(out, seen, sn);
                if (out.isEmpty()) for (String[] st : STARTERS) add(out, seen, snip(st[0], st[1]));
            }
        }
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    private static void add(List<Suggestion> out, Set<String> seen, Suggestion s) {
        if (seen.add(s.text.trim())) out.add(s);
    }

    // ------------------------------------------------------------------ long-press + the Snippets chip (ux04fix)

    /**
     * sec-0.4 SN-5: what a long-press on chip [s] does. HISTORY chips and built-in chips whose label IS the exact command
     * (the starters, "ls -la", "git status") show the command itself, so a long-press types it and presses Enter (the 0.2
     * gesture). A user snippet's chip ({@link Suggestion#id} set) shows only its NAME: a long-press opens that snippet's
     * sheet with its preview instead (P-6: Run only after the preview). KEY chips have no long-press.
     * sec-0.4 SN-6 (review-sec-0.4-r2, vc27): a built-in follow-up whose label is shorter than what it types ("restart
     * nginx" types {@code sudo systemctl restart nginx}, "compose restart" restarts every service, "upgrade" types
     * {@code sudo apt upgrade}) or that ends in a space for a name ("logs -f") would run something the chip doesn't show.
     * Its long-press now only TYPES the command, like a tap; the user reads it at the prompt and presses Enter.
     */
    public enum Hold { NONE, RUN, PREVIEW, TYPE }

    public static Hold holdAction(Suggestion s) {
        if (s == null || s.kind == Kind.KEY) return Hold.NONE;
        if (s.kind == Kind.SNIPPET && s.id != null) return Hold.PREVIEW;
        if (s.kind == Kind.SNIPPET && !showsWholeCommand(s)) return Hold.TYPE;
        return Hold.RUN;
    }

    /** SN-6: the chip's label is exactly the command it types (nothing hidden, nothing left to fill in). */
    static boolean showsWholeCommand(Suggestion s) {
        if (s.text == null || s.label == null) return false;
        String t = s.text;
        if (t.isEmpty() || Character.isWhitespace(t.charAt(t.length() - 1))) return false;
        return t.equals(s.label.trim());
    }

    /**
     * sec-0.4 SN-7 (review-sec-sn6, vc28): [labelCut] = the chip shows less than its whole label on screen (chips are one
     * line, at most 220 dp, ellipsized: about 23 characters at the default font size). A long-press never RUNS a chip the
     * user can't read whole, e.g. two history entries {@code sudo systemctl restart nginx-staging} / {@code …-production}
     * that both show "sudo systemctl restart…": it TYPES it instead (no Enter). PREVIEW and NONE are unchanged.
     */
    public static Hold holdAction(Suggestion s, boolean labelCut) {
        Hold h = holdAction(s);
        return h == Hold.RUN && labelCut ? Hold.TYPE : h;
    }

    /**
     * ux-0.4 S1: the pinned "Snippets" chip at the start of the row (opens the picker, types nothing): shown while the
     * session runs and the host has at least one snippet, but not at a password / passphrase prompt (NIT-D11: keys only).
     */
    public static boolean showSnippetsChip(boolean hasSnippets, boolean running, boolean secretPrompt) {
        return hasSnippets && running && !secretPrompt;
    }

    // ------------------------------------------------------------------ typing a command chip (ux-fix NIT-09)

    /** Ctrl-U: readline / zsh / fish kill everything before the cursor. */
    public static final String KILL_BEFORE = "\u0015";
    /** Ctrl-E then Ctrl-U: end of line, then kill the whole line (text after the cursor too). */
    public static final String KILL_LINE = "\u0005\u0015";

    /**
     * What to send for a HISTORY / SNIPPET chip, read fresh from the screen at tap time: {@code {clear, text}}, written
     * in that order. {@code lineText} = the cursor's logical line (trailing blanks trimmed), {@code beforeCursor} = the
     * part before the cursor; both empty in the alternate screen (nothing is cleared there).
     * <ul>
     *   <li>At a shell prompt whose input is the start of the chip, with nothing after the cursor: type the rest
     *       (completing what was typed).</li>
     *   <li>Nothing typed: type the chip.</li>
     *   <li>Anything else on the line (other text, text after the cursor, or a prompt Consolu doesn't recognise with
     *       something on it): clear the line first, so the chip never lands after leftover text
     *       ({@code <leftover>htop}).</li>
     * </ul>
     */
    /**
     * 0.2 (NIT-D11), checked again at tap time (the row can lag the screen by a frame): may a chip of {@code kind} be
     * typed into a line whose text before the cursor is {@code beforeCursor}? KEY chips always (keystrokes such as Ctrl-C);
     * HISTORY / SNIPPET chips never into a secret prompt.
     */
    public static boolean mayType(Kind kind, String beforeCursor) {
        return kind == Kind.KEY || !NoEchoPrompt.matches(beforeCursor);
    }

    public static String[] chipInput(String lineText, String beforeCursor, String chip) {
        String line = lineText == null ? "" : lineText;
        String before = beforeCursor == null ? "" : beforeCursor;
        String after = line.length() > before.length() && line.startsWith(before) ? line.substring(before.length()) : "";
        boolean textAfter = !after.trim().isEmpty();
        String clear = textAfter ? KILL_LINE : KILL_BEFORE;
        int start = PromptParser.inputStart(before);
        if (start >= 0 && PromptParser.isShellPrompt(before)) {
            String typed = before.substring(Math.min(start, before.length()));
            if (!textAfter && typed.isEmpty()) return new String[]{"", chip};
            if (!textAfter && !typed.isEmpty() && chip.startsWith(typed)) return new String[]{"", chip.substring(typed.length())};
            return new String[]{clear, chip};
        }
        if (line.trim().isEmpty()) return new String[]{"", chip};
        return new String[]{clear, chip};
    }

    /**
     * vc31 (review-sec-vc31 V31-2): {@link #chipInput(String, String, String)} when the screen read may start after a stale
     * join ({@code startCut}, see ScreenText.shellStartIsCut): the shell's own buffer can't be judged from the screen then,
     * so the WHOLE line is always cleared first (Ctrl-E Ctrl-U, also text after the cursor; harmless on an empty buffer)
     * and the whole chip is typed, never a completion of what seemed typed. A long-press RUN then runs exactly the chip.
     */
    public static String[] chipInput(String lineText, String beforeCursor, String chip, boolean startCut) {
        if (!startCut) return chipInput(lineText, beforeCursor, chip);
        return new String[]{KILL_LINE, chip};
    }
}
