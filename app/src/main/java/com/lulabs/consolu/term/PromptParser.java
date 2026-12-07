package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu): recognises a shell prompt at the start of a line ("user@host:~$ ", "root@h:/# ",
 * "[user@host dir]$ ", "host% ", "❯ ", "PS C:\> ") so the screen can read the command being typed / run and decide
 * whether the shell is waiting for input. Heuristic by design; pure Java (JVM-tested).
 */
public final class PromptParser {

    private PromptParser() {
    }

    private static boolean isPromptChar(char c) {
        return c == '$' || c == '#' || c == '%' || c == '>' || c == '❯' || c == '➜' || c == '»' || c == 'λ';
    }

    /**
     * Index just after the prompt (where user input starts) in {@code line}, or -1 if the line doesn't look like
     * it starts with a prompt. The prompt end is the first prompt character followed by a space, within the first
     * 120 chars, whose preceding text has no quote characters (so {@code echo "$ x"} output isn't a prompt).
     */
    public static int inputStart(String line) {
        if (line == null) return -1;
        int limit = Math.min(line.length(), 120);
        for (int i = 0; i < limit; i++) {
            char c = line.charAt(i);
            if (c == '"' || c == '\'' || c == '`') return -1;
            if (isPromptChar(c)) {
                boolean atEnd = i + 1 == line.length();
                if (atEnd || line.charAt(i + 1) == ' ') {
                    // "❯" / "➜" style prompts may be the very first char; "$"/"#" need something before them
                    // unless the whole prompt is just "$ " / "# ".
                    return atEnd ? i + 1 : i + 2;
                }
            }
        }
        return -1;
    }

    /** The command typed after the prompt (trimmed), or null when the line has no prompt. */
    public static String commandOf(String line) {
        int s = inputStart(line);
        if (s < 0) return null;
        return line.substring(Math.min(s, line.length())).trim();
    }

    /**
     * vc31: what Enter records from the screen's read at Enter ({@link ScreenText#textAtEnter}): the input after a
     * SHELL prompt ({@link #isShellPrompt}), untrimmed, or null when there's no shell prompt or nothing was typed.
     */
    public static String enteredCommand(String text) {
        if (!isShellPrompt(text)) return null;
        int start = inputStart(text);
        String raw = start >= 0 && start <= text.length() ? text.substring(start) : "";
        return raw.trim().isEmpty() ? null : raw;
    }

    /**
     * True when {@code beforeCursor} (the cursor's logical line up to the cursor) ends in a prompt with possibly
     * typed input after it, i.e. the shell is waiting at its prompt.
     */
    public static boolean isAtPrompt(String beforeCursor) {
        return inputStart(beforeCursor) >= 0;
    }

    /**
     * True when {@code line} starts with a prompt that looks like a SHELL's (user@host:~$, [u@h d]#, host%, ❯, $),
     * not a REPL's or database client's (>>> / ... / mysql> / postgres=# / irb(main):001:0> / PS C:\>), so commands
     * typed into python or psql don't end up in shell history or foreground detection.
     */
    public static boolean isShellPrompt(String line) {
        int s = inputStart(line);
        if (s < 0) return false;
        String p = line.substring(0, Math.min(s, line.length())).trim();
        if (p.isEmpty()) return false;
        char last = p.charAt(p.length() - 1);
        if (last == '>' || last == '»' || last == 'λ') return false; // >>>, mysql>, irb>, PS C:\>, ghci λ
        if (p.endsWith("=#") || p.endsWith("-#") || p.endsWith("(#") || p.startsWith("...")) return false; // psql
        return true;
    }

    /** First word of a command line ignoring wrappers (sudo, env VAR=1, time, nice, exec...) and paths. */
    public static String programOf(String command) {
        if (command == null) return null;
        String[] words = command.trim().split("\\s+");
        int i = 0;
        while (i < words.length) {
            String w = words[i];
            if (w.isEmpty()) {
                i++;
                continue;
            }
            if (w.equals("sudo") || w.equals("doas") || w.equals("time") || w.equals("nice") || w.equals("exec")
                || w.equals("command") || w.equals("builtin") || w.equals("noglob") || w.equals("nohup") || w.equals("env")
                || w.equals("watch") || w.equals("stdbuf")) {
                i++;
                // skip option words of the wrapper, e.g. "sudo -u www-data", "nice -n 10", "watch -n 2"
                while (i < words.length && words[i].startsWith("-")) {
                    String opt = words[i];
                    i++;
                    if ((opt.equals("-u") || opt.equals("-n") || opt.equals("-g") || opt.equals("-o") || opt.equals("-e") || opt.equals("-i")) && i < words.length
                        && !words[i].startsWith("-")) {
                        // option with a separate value; "-i" for sudo has no value but the next word is the program
                        if (!opt.equals("-i")) i++;
                    }
                }
                continue;
            }
            if (w.indexOf('=') > 0 && !w.startsWith("=")) { // VAR=value prefix
                i++;
                continue;
            }
            int slash = w.lastIndexOf('/');
            String prog = slash >= 0 ? w.substring(slash + 1) : w;
            return prog.isEmpty() ? null : prog;
        }
        return null;
    }

    /** The words after the program (same wrapper rules as {@link #programOf}). */
    public static String[] argsOf(String command) {
        String prog = programOf(command);
        if (prog == null) return new String[0];
        String[] words = command.trim().split("\\s+");
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            int slash = w.lastIndexOf('/');
            String base = slash >= 0 ? w.substring(slash + 1) : w;
            if (base.equals(prog) && w.indexOf('=') < 0) {
                String[] rest = new String[words.length - i - 1];
                System.arraycopy(words, i + 1, rest, 0, rest.length);
                return rest;
            }
        }
        return new String[0];
    }
}
