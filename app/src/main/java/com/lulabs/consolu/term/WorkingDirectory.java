package com.lulabs.consolu.term;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Parses OSC 7 working-directory reports ({@code ESC ] 7 ; file://host/path BEL}), used for "Show in Files".
 * Pure Java (JVM-testable).
 */
public final class WorkingDirectory {

    private WorkingDirectory() {
    }

    /**
     * @return the absolute, percent-decoded path of a {@code file://host/path} (or {@code file:///path}) URI;
     * a bare absolute path is returned as is; null for null/blank/unsupported input.
     */
    public static String pathFromUri(String uri) {
        if (uri == null) return null;
        String s = uri.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("/")) return decode(s);
        if (!s.regionMatches(true, 0, "file://", 0, 7)) return null;
        int slash = s.indexOf('/', 7);
        if (slash < 0) return null;
        String path = decode(s.substring(slash));
        return path == null || path.isEmpty() ? null : path;
    }

    /** Host part of a {@code file://host/path} URI, or "" when absent, null for unsupported input. */
    public static String hostFromUri(String uri) {
        if (uri == null) return null;
        String s = uri.trim();
        if (!s.regionMatches(true, 0, "file://", 0, 7)) return null;
        int slash = s.indexOf('/', 7);
        return slash < 0 ? s.substring(7) : s.substring(7, slash);
    }

    private static String decode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            if (Character.isHighSurrogate(c) && i + 1 < s.length()) {
                b = s.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                i++;
            }
            out.write(b, 0, b.length);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * 0.2 (lane term-polish, "Show in Files"): the working directory a shell PROMPT shows, when it shows a full one:
     * {@code deploy@web-1:/etc/nginx$ } and {@code root@h:/# } give {@code /etc/nginx} and {@code /}; {@code ~} and
     * {@code ~/src} come back as written (the caller can't expand them without the login home); a prompt that shows
     * only the folder name ({@code [deploy@web-1 nginx]$ }), none, or a truncated one ({@code .../nginx}) gives null.
     * {@code line} is the cursor's line; only the part before {@link PromptParser#inputStart} is read, and only when
     * {@link PromptParser#isShellPrompt} says it is a shell's.
     */
    public static String fromPrompt(String line) {
        if (line == null || !PromptParser.isShellPrompt(line)) return null;
        int start = PromptParser.inputStart(line);
        if (start < 0) return null;
        String p = line.substring(0, Math.min(start, line.length())).trim();
        // drop the prompt character(s): "$", "#", "%", "❯" ...
        int end = p.length();
        while (end > 0 && "$#%❯➜»λ".indexOf(p.charAt(end - 1)) >= 0) end--;
        p = p.substring(0, end).trim();
        // the path is the last token (after "host:" or a space) when it starts with "/" or "~"
        int cut = Math.max(p.lastIndexOf(' '), p.lastIndexOf(':')) + 1;
        if (cut >= p.length()) return null;
        String path = p.substring(cut);
        if (path.endsWith("]") || path.endsWith(")")) return null; // "[u@h /etc]" style: only when unbracketed
        if (path.indexOf("...") >= 0 || path.indexOf('\u2026') >= 0) return null; // truncated (zsh %~ / fish prompt_pwd)
        if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.equals("~") || path.startsWith("~/") || path.startsWith("/")) return path;
        return null;
    }

    /**
     * fix10-core (RC9-E04): {@link #fromPrompt}, but a {@code ~} / {@code ~/...} path only when that {@code ~} is
     * the LOGIN user's home, the one the Files screen can expand with its SFTP home: the prompt shows
     * {@code loginUser@...}, or shows no user and isn't a root ({@code #}) prompt of a non-root login. After
     * {@code sudo -i} / {@code su other} ({@code root@h:~# }, {@code other@h:~$ }, {@code ~ # }) the {@code ~} is
     * someone else's home: null, so the caller falls back (OSC 7 / last folder / home). Absolute paths pass as is.
     * {@code loginUser} null or blank = unknown: a user-less non-root prompt, or one showing a non-root user, passes.
     */
    public static String fromPromptFor(String line, String loginUser) {
        String path = fromPrompt(line);
        if (path == null || path.startsWith("/")) return path;
        return tildeIsLoginHome(line, loginUser) ? path : null;
    }

    /** Whether a {@code ~} in this shell prompt means {@code loginUser}'s home (see {@link #fromPromptFor}). */
    public static boolean tildeIsLoginHome(String line, String loginUser) {
        if (line == null) return false;
        int start = PromptParser.inputStart(line);
        if (start < 0) return false;
        String p = line.substring(0, Math.min(start, line.length())).trim();
        boolean rootPrompt = p.endsWith("#");
        String login = loginUser == null ? "" : loginUser.trim();
        String shown = promptUser(p);
        if (shown != null) {
            if (!login.isEmpty()) return shown.equals(login);
            return !shown.equals("root") && !rootPrompt;
        }
        return !rootPrompt || login.equals("root");
    }

    /** The {@code user} of a {@code user@host} at the start of the prompt's path token, or null when none is shown. */
    static String promptUser(String prompt) {
        int at = prompt.indexOf('@');
        if (at <= 0) return null;
        int b = at;
        while (b > 0) {
            char c = prompt.charAt(b - 1);
            if (c == ' ' || c == '[' || c == '(' || c == '{' || c == '<') break;
            b--;
        }
        String u = prompt.substring(b, at);
        return u.isEmpty() ? null : u;
    }
}
