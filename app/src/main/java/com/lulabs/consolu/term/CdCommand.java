package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu 0.2, lane term-polish): the {@code cd} the workspace types for Files → "Open terminal here"
 * ({@code WorkspaceEntry.openTerminalAt}). Pure Java (JVM-tested: CdCommandTest).
 *
 * <ul>
 *   <li>{@link #of}: {@code cd -- '<path>'}, the path in POSIX single quotes ({@code '} becomes {@code '\''}), so
 *       spaces, {@code $}, backticks, {@code ;}, globs and a leading {@code -} stay literal in sh / bash / zsh / dash.
 *       Null when the path is empty, holds a control character (a newline or CR would run whatever follows it; ESC
 *       would start an escape sequence) or holds a backslash: the command is never typed (nor copied) then.
 *       fix10-core (security-0.2 SHOULD-2-01): fish reads {@code \'} and {@code \\} as escapes INSIDE single quotes,
 *       so a name with a backslash before a quote would end fish's quoted word early and run the rest; the login shell
 *       isn't known reliably, so a backslash path is refused for every shell (rare in folder names).</li>
 *   <li>{@link #canTypeAt}: whether the command may be typed now: the cursor line is a SHELL prompt
 *       ({@link PromptParser#isShellPrompt}, so never a REPL, a database client or a password prompt) with nothing
 *       typed after it and nothing after the cursor, the prompt character followed by a space. Anything else: the caller
 *       copies the command instead.</li>
 * </ul>
 */
public final class CdCommand {

    private CdCommand() {
    }

    /** Longest path typed (a remote path longer than this is almost certainly not one a user browsed to). */
    public static final int MAX_PATH = 4096;

    /** {@code s} in POSIX single quotes: {@code it's} becomes {@code 'it'\''s'}. Never null. */
    public static String quote(String s) {
        String v = s == null ? "" : s;
        StringBuilder b = new StringBuilder(v.length() + 8).append('\'');
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\'') b.append("'\\''");
            else b.append(c);
        }
        return b.append('\'').toString();
    }

    /** True when {@code path} holds a C0 / C1 control character or DEL (newline, CR, tab, ESC, NUL...). */
    public static boolean hasControl(String path) {
        if (path == null) return false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F) || c == '\u2028' || c == '\u2029') return true;
        }
        return false;
    }

    /** {@code cd -- '<path>'} (no Enter), or null when the path must not be typed (see the class doc). */
    public static String of(String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_PATH || hasControl(path)) return null;
        if (path.indexOf('\\') >= 0) return null; // SHOULD-2-01: fish-unsafe inside single quotes
        return "cd -- " + quote(path);
    }

    /**
     * @param lineText     the cursor's logical line (trailing blanks trimmed), "" in the alternate screen
     * @param beforeCursor the part of it before the cursor
     */
    public static boolean canTypeAt(String lineText, String beforeCursor) {
        if (beforeCursor == null) return false;
        String line = lineText == null ? "" : lineText;
        if (!PromptParser.isShellPrompt(beforeCursor)) return false;
        int start = PromptParser.inputStart(beforeCursor);
        // a real prompt ends in its character AND a space ("$ "); "Downloading 45%" (cursor right after the "%") doesn't
        if (start < 2 || start > beforeCursor.length() || beforeCursor.charAt(start - 1) != ' ') return false;
        String typed = beforeCursor.substring(Math.min(start, beforeCursor.length()));
        if (!typed.trim().isEmpty()) return false;
        String after = line.length() > beforeCursor.length() && line.startsWith(beforeCursor) ? line.substring(beforeCursor.length()) : "";
        if (!after.trim().isEmpty()) return false;
        return !NoEchoPrompt.matches(beforeCursor);
    }
}
