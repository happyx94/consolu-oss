package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Lu Labs (Consolu): recent shell commands for the suggestion row. Never keeps commands that look like they carry a
 * secret (passwords, tokens, keys, credentials in URLs, {@code mysql -pXXX}, {@code export API_KEY=...}) or that start
 * with a space (bash's HISTCONTROL=ignorespace convention), nor (0.5) ones holding a control or invisible format
 * character a chip can't show ({@link #hasHiddenChars}). Pure Java (JVM-tested). Not thread-safe: main thread.
 */
public final class CommandHistory {

    public interface Listener {
        void onHistoryChanged(List<String> newestFirst);
    }

    public static final int DEFAULT_MAX = 200;

    private static final Pattern SECRET_WORDS = Pattern.compile(
        "(?i)(password|passwd|passphrase|\\bpass\\b|secret|token|api[_-]?key|apikey|private[_-]?key|bearer|authorization|"
            + "credential|access[_-]?key|session[_-]?key|client[_-]?secret|\\botp\\b|\\b2fa\\b)");
    private static final Pattern URL_CREDS = Pattern.compile("(?i)[a-z][a-z0-9+.-]*://[^/\\s:@]+:[^/\\s@]+@");
    private static final Pattern ATTACHED_P = Pattern.compile("(^|\\s)(mysql|mariadb|mysqldump|mysqladmin)\\b.*\\s-p\\S+");
    private static final Pattern CURL_USER = Pattern.compile("(?i)(^|\\s)(-u|--user)\\s+\\S+:\\S+");
    private static final Pattern SSHPASS = Pattern.compile("(?i)(^|\\s)(sshpass|htpasswd|chpasswd)\\b");
    private static final Pattern LONG_HEX_OR_B64 = Pattern.compile("[A-Za-z0-9+/_\\-]{40,}={0,2}");

    private final int mMax;
    private final ArrayList<String> mNewestFirst = new ArrayList<>();
    private Listener mListener;

    public CommandHistory() {
        this(DEFAULT_MAX);
    }

    public CommandHistory(int max) {
        mMax = Math.max(1, max);
    }

    public void setListener(Listener l) {
        mListener = l;
    }

    /** Replace contents (e.g. restored from storage), newest first; sensitive entries are dropped. */
    public void setAll(List<String> newestFirst) {
        mNewestFirst.clear();
        if (newestFirst != null) {
            for (String s : newestFirst) {
                String c = normalize(s);
                if (c != null && !mNewestFirst.contains(c) && mNewestFirst.size() < mMax) mNewestFirst.add(c);
            }
        }
    }

    private static String normalize(String raw) {
        if (raw == null) return null;
        if (raw.startsWith(" ")) return null; // ignorespace convention
        String c = raw.trim();
        if (c.isEmpty() || c.length() > 500) return null;
        if (c.indexOf('\n') >= 0 || c.indexOf('\r') >= 0) return null;
        for (int i = 0; i < c.length(); i++) if (c.charAt(i) < 0x20 && c.charAt(i) != '\t') return null;
        if (hasHiddenChars(c)) return null;
        if (isSensitive(c)) return null;
        return c;
    }

    /**
     * 0.5 (term05; review-sec-sn7 INFO): characters a chip can't show as what they run: DEL, C1 controls, Unicode format
     * characters (zero-width space / joiners, word joiner, BOM, soft hyphen, bidi embeddings / overrides / isolates /
     * marks, tag characters: category Cf) and line / paragraph separators. A command holding one is never kept (nor
     * restored from storage), so no chip can look different from what it types: stripping or replacing them would
     * offer a command the user never ran.
     */
    static boolean hasHiddenChars(String c) {
        for (int i = 0; i < c.length(); ) {
            int cp = c.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0x7F || (cp >= 0x80 && cp <= 0x9F)) return true;
            int t = Character.getType(cp);
            if (t == Character.FORMAT || t == Character.LINE_SEPARATOR || t == Character.PARAGRAPH_SEPARATOR) return true;
        }
        return false;
    }

    /** Record a command the user ran. Returns true if it was kept. */
    public boolean add(String raw) {
        String c = normalize(raw);
        if (c == null) return false;
        mNewestFirst.remove(c);
        mNewestFirst.add(0, c);
        while (mNewestFirst.size() > mMax) mNewestFirst.remove(mNewestFirst.size() - 1);
        if (mListener != null) mListener.onHistoryChanged(Collections.unmodifiableList(new ArrayList<>(mNewestFirst)));
        return true;
    }

    public List<String> newestFirst() {
        return Collections.unmodifiableList(new ArrayList<>(mNewestFirst));
    }

    public List<String> recent(int n) {
        return new ArrayList<>(mNewestFirst.subList(0, Math.min(n, mNewestFirst.size())));
    }

    /** Newest-first commands starting with {@code prefix} (case-sensitive) and longer than it. */
    public List<String> matching(String prefix, int n) {
        ArrayList<String> out = new ArrayList<>();
        if (prefix == null) return out;
        for (String c : mNewestFirst) {
            if (c.length() > prefix.length() && c.startsWith(prefix)) {
                out.add(c);
                if (out.size() >= n) break;
            }
        }
        return out;
    }

    public void clear() {
        mNewestFirst.clear();
        if (mListener != null) mListener.onHistoryChanged(Collections.<String>emptyList());
    }

    /** Heuristic: does this command line probably contain a secret? */
    public static boolean isSensitive(String command) {
        if (command == null) return false;
        String c = command;
        if (SECRET_WORDS.matcher(c).find()) return true;
        if (URL_CREDS.matcher(c).find()) return true;
        if (ATTACHED_P.matcher(c).find()) return true;
        if (CURL_USER.matcher(c).find()) return true;
        if (SSHPASS.matcher(c).find()) return true;
        // A long opaque token (40+ base64/hex chars, no '/' so not a path), e.g. "GH=ghp_xxx..." or a pasted key.
        // (A 40-char git SHA is caught too; such a command just isn't remembered.)
        java.util.regex.Matcher m = LONG_HEX_OR_B64.matcher(c);
        while (m.find()) {
            if (m.group().indexOf('/') < 0) return true;
        }
        String lower = c.toLowerCase(Locale.ROOT);
        return lower.startsWith("export ") && (lower.contains("key=") || lower.contains("auth"));
    }
}
