package com.lulabs.consolu.term;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Lu Labs (Consolu): a local fake shell so the terminal screen can be tried without any server ("Demo session").
 * Line editing (backspace, Ctrl-C/D/L/U, history with ↑/↓, Tab completion of its own commands, bracketed paste),
 * prompt with OSC 0 title + OSC 7 cwd, and commands that exercise the emulator: colors, cjk, ls, less/vim (alternate
 * screen), seq (flood), url, bell, title, cd, exit. Nothing leaves the device. Pure Java (JVM-tested).
 */
public final class LoopbackTransport implements TerminalTransport {

    private static final String[] COMMANDS = {"help", "ls", "colors", "cjk", "less", "vim", "seq", "url", "bell", "title",
        "cd", "pwd", "echo", "date", "whoami", "uname", "clear", "exit"};

    private final BytePipe mToTerminal = new BytePipe(1 << 16);
    private final BytePipe mFromTerminal = new BytePipe(1 << 14);
    private final Thread mShell;
    private volatile ClosedListener mListener;
    private volatile boolean mClosed;
    private volatile int mColumns = 80, mRows = 24;
    private volatile int mResizeCount;

    // Shell state (shell thread only).
    private final StringBuilder mLine = new StringBuilder();
    private final List<String> mHistory = new ArrayList<>();
    private int mHistoryPos = -1;
    private String mCwd = "~";
    private int mViewer; // 0 = shell, 1 = less, 2 = vim
    private final StringBuilder mVimCmd = new StringBuilder();
    private boolean mPasting;

    public LoopbackTransport() {
        mShell = new Thread("consolu-demo-shell") {
            @Override
            public void run() {
                runShell();
            }
        };
        mShell.setDaemon(true);
        mShell.start();
    }

    @Override
    public InputStream getInput() {
        return mToTerminal.in;
    }

    @Override
    public OutputStream getOutput() {
        return mFromTerminal.out;
    }

    @Override
    public void resize(int columns, int rows, int widthPixels, int heightPixels) {
        if (columns > 0) mColumns = columns;
        if (rows > 0) mRows = rows;
        mResizeCount++;
    }

    /** Number of resize() calls seen (for tests / the demo's "size" output). */
    public int getResizeCount() {
        return mResizeCount;
    }

    @Override
    public void close() {
        mClosed = true;
        mToTerminal.close();
        mFromTerminal.close();
        mShell.interrupt();
    }

    @Override
    public void setClosedListener(ClosedListener listener) {
        mListener = listener;
    }

    // ------------------------------------------------------------------ output helpers

    private void out(String s) {
        if (mClosed) return;
        try {
            mToTerminal.out.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void prompt() {
        String title = "demo@consolu: " + mCwd;
        String path = mCwd.equals("~") ? "/home/demo" : mCwd.startsWith("~/") ? "/home/demo" + mCwd.substring(1) : mCwd;
        out("\033]0;" + title + "\007\033]7;file://consolu-demo" + path + "\007");
        out("\033[32mdemo@consolu\033[0m:\033[34m" + mCwd + "\033[0m$ ");
    }

    // ------------------------------------------------------------------ input loop

    private void runShell() {
        out("\033[1mConsolu demo shell\033[0m \u2014 runs on this phone, not connected to a server.\r\n");
        out("Type \033[33mhelp\033[0m for commands.\r\n");
        prompt();
        Utf8Decoder dec = new Utf8Decoder();
        EscParser esc = new EscParser();
        byte[] buf = new byte[512];
        try {
            while (!mClosed) {
                int n = mFromTerminal.in.read(buf, 0, buf.length);
                if (n < 0) break;
                for (int i = 0; i < n; i++) {
                    int cp = dec.feed(buf[i]);
                    if (cp < 0) continue;
                    String seq = esc.feed(cp);
                    if (seq == null) continue;
                    handle(seq);
                }
            }
        } catch (IOException ignored) {
            // closed
        }
    }

    /** Called with a single code point as a String, or a whole escape sequence starting with ESC. */
    private void handle(String in) {
        if (in.startsWith("\033") && in.length() > 1) {
            handleEscape(in);
            return;
        }
        int cp = in.codePointAt(0);
        if (mViewer != 0) {
            viewerKey(in);
            return;
        }
        switch (cp) {
            case '\r':
            case '\n':
                if (mPasting && cp == '\n') return;
                out("\r\n");
                String line = mLine.toString();
                mLine.setLength(0);
                mHistoryPos = -1;
                run(line);
                return;
            case 3: // Ctrl-C
                out("^C\r\n");
                mLine.setLength(0);
                prompt();
                return;
            case 4: // Ctrl-D
                if (mLine.length() == 0) {
                    out("logout\r\n");
                    exit(0);
                }
                return;
            case 12: // Ctrl-L
                out("\033[H\033[2J");
                prompt();
                out(mLine.toString());
                return;
            case 21: // Ctrl-U
                eraseLine();
                return;
            case 9: // Tab
                complete();
                return;
            case 8:
            case 127:
                if (mLine.length() > 0) {
                    int last = mLine.codePointBefore(mLine.length());
                    mLine.setLength(mLine.length() - Character.charCount(last));
                    int w = Math.max(1, com.termux.terminal.WcWidth.width(last));
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < w; i++) sb.append('\b');
                    for (int i = 0; i < w; i++) sb.append(' ');
                    for (int i = 0; i < w; i++) sb.append('\b');
                    out(sb.toString());
                }
                return;
            default:
                if (cp >= 0x20) {
                    mLine.appendCodePoint(cp);
                    out(in);
                }
        }
    }

    private void handleEscape(String seq) {
        if (seq.equals("\033[200~")) {
            mPasting = true;
            return;
        }
        if (seq.equals("\033[201~")) {
            mPasting = false;
            return;
        }
        if (mViewer != 0) {
            if (seq.length() == 2 && seq.charAt(1) != '[' && seq.charAt(1) != 'O') {
                // "ESC x" = Esc pressed, then x (e.g. the vim chips send ESC ":w\r" in one write).
                viewerKey("\033");
                viewerKey(seq.substring(1));
                return;
            }
            viewerKey(seq);
            return;
        }
        if (seq.equals("\033[A") || seq.equals("\033OA")) {
            if (mHistory.isEmpty()) return;
            mHistoryPos = mHistoryPos < 0 ? mHistory.size() - 1 : Math.max(0, mHistoryPos - 1);
            replaceLine(mHistory.get(mHistoryPos));
        } else if (seq.equals("\033[B") || seq.equals("\033OB")) {
            if (mHistoryPos < 0) return;
            mHistoryPos++;
            if (mHistoryPos >= mHistory.size()) {
                mHistoryPos = -1;
                replaceLine("");
            } else {
                replaceLine(mHistory.get(mHistoryPos));
            }
        }
        // other keys (←/→, F-keys, Alt+x) are ignored by the demo shell
    }

    private void eraseLine() {
        StringBuilder sb = new StringBuilder();
        int cells = 0;
        for (int i = 0; i < mLine.length(); ) {
            int cp = mLine.codePointAt(i);
            cells += Math.max(1, com.termux.terminal.WcWidth.width(cp));
            i += Character.charCount(cp);
        }
        for (int i = 0; i < cells; i++) sb.append('\b');
        sb.append("\033[K");
        out(sb.toString());
        mLine.setLength(0);
    }

    private void replaceLine(String s) {
        eraseLine();
        mLine.append(s);
        out(s);
    }

    private void complete() {
        String cur = mLine.toString();
        if (cur.contains(" ")) return;
        List<String> m = new ArrayList<>();
        for (String c : COMMANDS) if (c.startsWith(cur)) m.add(c);
        if (m.size() == 1) {
            String rest = m.get(0).substring(cur.length()) + " ";
            mLine.append(rest);
            out(rest);
        } else if (m.size() > 1) {
            out("\r\n" + String.join("  ", m) + "\r\n");
            prompt();
            out(cur);
        } else {
            out("\007");
        }
    }

    // ------------------------------------------------------------------ commands

    private void run(String line) {
        String cmd = line.trim();
        if (!cmd.isEmpty() && !line.startsWith(" ")) {
            mHistory.remove(cmd);
            mHistory.add(cmd);
        }
        String[] w = cmd.isEmpty() ? new String[0] : cmd.split("\\s+");
        String name = w.length == 0 ? "" : w[0];
        String rest = cmd.length() > name.length() ? cmd.substring(name.length()).trim() : "";
        switch (name) {
            case "":
                break;
            case "help":
                out("Demo commands (nothing leaves the phone):\r\n");
                out("  ls  colors  cjk  less  vim  seq N  url  bell  title TEXT  cd DIR  pwd  echo  date  whoami  uname  clear  exit\r\n");
                out("Try the key bar: Ctrl (tap = once, double-tap = lock), arrows (hold to repeat, swipe the bar), and the chips above it.\r\n");
                break;
            case "ls":
                out("\033[1;34mdocker\033[0m  \033[1;34metc\033[0m  \033[1;34mlogs\033[0m  notes.md  \033[1;32mdeploy.sh\033[0m  文件.txt  設定.yaml\r\n");
                break;
            case "colors":
                colors();
                break;
            case "cjk":
                out("繁體中文 zh-TW alignment check:\r\n");
                out("名稱        狀態\r\n");
                out("網頁伺服器  運行中 \033[32m●\033[0m\r\n");
                out("aha-web     Up 6 days\r\n");
                out("資料庫      Up 7 days\r\n");
                out("|ab|中文|12|\r\n|中|ab|文|34|\r\n");
                break;
            case "less":
                openViewer(1, rest.isEmpty() ? "notes.md" : rest);
                return;
            case "vim":
            case "vi":
            case "nvim":
                openViewer(2, rest.isEmpty() ? "config.yaml" : rest);
                return;
            case "seq": {
                int n = 100;
                try {
                    if (!rest.isEmpty()) n = Math.max(1, Math.min(200000, Integer.parseInt(rest.split("\\s+")[w.length > 2 ? 1 : 0])));
                } catch (NumberFormatException ignored) {
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i <= n; i++) {
                    sb.append(i).append("\r\n");
                    if (sb.length() > 8192) {
                        out(sb.toString());
                        sb.setLength(0);
                    }
                }
                out(sb.toString());
                break;
            }
            case "url":
                out("Tap a link to open it: https://github.com/termux/termux-app (the terminal engine Consolu builds on)\r\n");
                break;
            case "bell":
                out("\007");
                break;
            case "title":
                out("\033]2;" + rest + "\007");
                break;
            case "cd":
                mCwd = rest.isEmpty() || rest.equals("~") ? "~" : rest.startsWith("/") || rest.startsWith("~") ? rest : (mCwd.equals("~") ? "~/" + rest : mCwd + "/" + rest);
                break;
            case "pwd":
                out((mCwd.startsWith("~") ? "/home/demo" + mCwd.substring(1) : mCwd) + "\r\n");
                break;
            case "echo":
                out(rest + "\r\n");
                break;
            case "date":
                out(new SimpleDateFormat("EEE MMM d HH:mm:ss zzz yyyy", Locale.US).format(new Date()) + "\r\n");
                break;
            case "whoami":
                out("demo\r\n");
                break;
            case "uname":
                out("Linux consolu-demo " + mColumns + "x" + mRows + " (loopback)\r\n");
                break;
            case "clear":
                out("\033[H\033[2J");
                break;
            case "exit":
            case "logout":
                out("logout\r\n");
                exit(0);
                return;
            default:
                out("demo: command not found: " + name + "\r\n");
        }
        prompt();
    }

    private void colors() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            sb.append("\033[48;5;").append(i).append("m  ");
            if (i == 7) sb.append("\033[0m\r\n");
        }
        sb.append("\033[0m\r\n");
        for (int i = 0; i < 8; i++) sb.append("\033[3").append(i).append("mcolor").append(i).append(' ');
        sb.append("\033[0m\r\n");
        for (int i = 0; i < 8; i++) sb.append("\033[9").append(i).append("mbright").append(i).append(' ');
        sb.append("\033[0m\r\n");
        int cols = Math.max(16, Math.min(mColumns, 120));
        for (int x = 0; x < cols; x++) {
            int r = 255 * x / (cols - 1);
            sb.append("\033[48;2;").append(r).append(';').append(80).append(';').append(255 - r).append("m ");
        }
        sb.append("\033[0m\r\n\033[1mbold\033[0m \033[2mdim\033[0m \033[3mitalic\033[0m \033[4munderline\033[0m \033[7mreverse\033[0m \033[9mstrike\033[0m\r\n");
        out(sb.toString());
    }

    private void openViewer(int kind, String file) {
        mViewer = kind;
        mVimCmd.setLength(0);
        out("\033[?1049h\033[H\033[2J");
        out("\033]2;" + (kind == 2 ? file + " - VIM" : "less " + file) + "\007");
        drawViewer(file);
    }

    private void drawViewer(String file) {
        StringBuilder sb = new StringBuilder("\033[H");
        String[] body = {"# " + file, "server:", "  listen: 443", "  host: web-1", "  # zh-TW 註解: 這一行是設定", "logs:",
            "  path: /var/log/app", "  level: info"};
        int rows = Math.max(4, mRows);
        for (int r = 0; r < rows - 1; r++) {
            sb.append("\033[K");
            if (r < body.length) sb.append(body[r]);
            else sb.append(mViewer == 2 ? "\033[34m~\033[0m" : "");
            sb.append("\r\n");
        }
        sb.append("\033[K").append(mViewer == 2 ? "\"" + file + "\" demo \u2014 :q to quit" : "\033[7m" + file + " (END) \u2014 q to quit\033[0m");
        out(sb.toString());
    }

    private void closeViewer() {
        mViewer = 0;
        out("\033[?1049l");
        prompt();
    }

    private void viewerKey(String key) {
        if (mViewer == 1) {
            if (key.equals("q") || key.equals("Q")) closeViewer();
            return;
        }
        // vim: ':q', ':wq', ':q!', ':x', 'ZZ'; Esc cancels a pending command.
        if (key.equals("\033")) {
            mVimCmd.setLength(0);
            return;
        }
        if (key.startsWith("\033")) return;
        if (key.equals("\r")) {
            String c = mVimCmd.toString();
            mVimCmd.setLength(0);
            if (c.equals(":q") || c.equals(":q!") || c.equals(":wq") || c.equals(":x") || c.equals(":w")) {
                if (c.equals(":w")) {
                    out("\033[" + mRows + ";1H\033[K\"written\" (demo)");
                } else {
                    closeViewer();
                }
            }
            return;
        }
        mVimCmd.append(key);
        if (mVimCmd.toString().equals("ZZ")) {
            mVimCmd.setLength(0);
            closeViewer();
        } else if (mVimCmd.length() > 0 && mVimCmd.charAt(0) != ':' && mVimCmd.charAt(0) != 'Z') {
            mVimCmd.setLength(0);
        }
    }

    private void exit(int status) {
        mToTerminal.close();
        ClosedListener l = mListener;
        if (l != null) l.onTransportClosed(TerminalExit.exited(status));
        mClosed = true;
    }

    // ------------------------------------------------------------------ decoding

    /** Incremental UTF-8 decoder: returns a code point or -1 while more bytes are needed. */
    static final class Utf8Decoder {
        private int mNeed, mCp;

        int feed(byte b) {
            int v = b & 0xff;
            if (mNeed == 0) {
                if (v < 0x80) return v;
                if ((v & 0xE0) == 0xC0) {
                    mNeed = 1;
                    mCp = v & 0x1F;
                } else if ((v & 0xF0) == 0xE0) {
                    mNeed = 2;
                    mCp = v & 0x0F;
                } else if ((v & 0xF8) == 0xF0) {
                    mNeed = 3;
                    mCp = v & 0x07;
                } else {
                    return 0xFFFD;
                }
                return -1;
            }
            if ((v & 0xC0) != 0x80) {
                mNeed = 0;
                return 0xFFFD;
            }
            mCp = (mCp << 6) | (v & 0x3F);
            if (--mNeed == 0) return mCp;
            return -1;
        }
    }

    /** Groups ESC sequences (ESC x, ESC [ ... final, ESC O x) into one string; other code points pass through. */
    static final class EscParser {
        private final StringBuilder mSeq = new StringBuilder();

        String feed(int cp) {
            if (mSeq.length() == 0) {
                if (cp == 0x1b) {
                    mSeq.append((char) cp);
                    return null;
                }
                return new String(Character.toChars(cp));
            }
            mSeq.appendCodePoint(cp);
            String s = mSeq.toString();
            if (s.length() == 2) {
                if (cp == '[' || cp == 'O') return null;
                if (cp == 0x1b) { // ESC ESC: emit the first as a lone Esc, keep the second pending
                    mSeq.setLength(1);
                    return "\033";
                }
                mSeq.setLength(0);
                return s;
            }
            if (s.charAt(1) == 'O' || (cp >= 0x40 && cp <= 0x7e) || s.length() > 32) {
                mSeq.setLength(0);
                return s;
            }
            return null;
        }
    }
}
