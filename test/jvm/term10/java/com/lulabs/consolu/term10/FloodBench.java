package com.lulabs.consolu.term10;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-3): pure-JVM throughput / memory benchmark for the terminal engine.
 * Feeds `seq`-style and mixed-ANSI floods through {@link TerminalEmulator} in 8 KiB reads (the session reader's size),
 * measures wall time, MB/s and bytes allocated (com.sun.management.ThreadMXBean, when the JVM offers it), the heap a
 * full scrollback holds at 80 and 200 columns, and the cost of a column-change resize (pinch-zoom / rotation reflow).
 * Only public emulator API is used, so the same class compiles against the vc38 baseline engine (before) and the
 * current tree (after): tools/term10_test.sh runs both.
 * <p>
 * Numbers are JVM/headless (x86_64 or aarch64 box), not phone numbers: a mid-range phone core runs this loop several
 * times slower. They compare engines and catch regressions; budgets on the device stay a device check.
 */
public final class FloodBench {

    private FloodBench() {
    }

    public static final int READ = 8192;

    // ------------------------------------------------------------------ streams

    /** `seq 1 n` as a pty delivers it (onlcr: "\r\n"). */
    public static byte[] seq(int n) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(n * 8);
        for (int i = 1; i <= n; i++) {
            byte[] s = Integer.toString(i).getBytes(StandardCharsets.US_ASCII);
            b.write(s, 0, s.length);
            b.write('\r');
            b.write('\n');
        }
        return b.toByteArray();
    }

    /**
     * Deterministic mixed-ANSI stream of exactly {@code size} bytes: SGR (16 / 256 / true colour, bold, reset), ASCII
     * words, CJK and emoji (wide), tabs, long lines that soft-wrap, carriage-return progress bars with erase-in-line and
     * an occasional cursor-up redraw. No BEL (benchmarks use BEL as an echo marker), no clear-screen.
     */
    public static byte[] mixedAnsi(int size, long seed) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(size + 4096);
        long s = seed;
        String[] words = {"error", "warn", "info", "GET", "/api/v1/items", "200", "404", "docker", "compose", "build",
            "step", "layer", "sha256:9f2c", "npm", "install", "node_modules", "kernel:", "eth0", "link", "up", "systemd[1]:",
            "Started", "nginx", "worker", "-rw-r--r--", "drwxr-xr-x", "root", "4.0K", "Nov", "15", "12:01", "config.yaml"};
        String[] wide = {"中文", "測試", "終端機", "設定", "檔案", "\uD83D\uDE80", "\uD83D\uDCE6", "日本語", "한국어"};
        int line = 0;
        while (b.size() < size) {
            s = lcg(s);
            int kind = (int) ((s >>> 33) % 100);
            StringBuilder l = new StringBuilder(200);
            if (kind < 6) {
                // progress bar redrawn in place: "\r[####    ] 42%\033[K" several times, then newline
                for (int p = 0; p <= 100; p += 20) {
                    l.append('\r').append("\033[32m[");
                    for (int k = 0; k < 20; k++) l.append(k < p / 5 ? '#' : ' ');
                    l.append("]\033[0m ").append(p).append('%').append("\033[K");
                }
                l.append("\r\n");
            } else if (kind < 8) {
                // cursor up one line and rewrite it (like a spinner / status line)
                l.append("\033[1A\r\033[K\033[1;33mstatus\033[0m ok ").append(line).append("\r\n");
            } else {
                int target = (int) ((s >>> 20) % 170); // 0..169 printable columns: some lines wrap at 80
                int n = 0;
                while (n < target) {
                    s = lcg(s);
                    int r = (int) ((s >>> 35) % 100);
                    String w;
                    if (r < 10) {
                        l.append("\033[").append(30 + (int) ((s >>> 13) % 8)).append('m');
                    } else if (r < 14) {
                        l.append("\033[38;5;").append((int) ((s >>> 9) % 256)).append('m');
                    } else if (r < 17) {
                        l.append("\033[38;2;").append((int) ((s >>> 9) % 256)).append(';').append((int) ((s >>> 17) % 256))
                            .append(';').append((int) ((s >>> 25) % 256)).append('m');
                    } else if (r < 19) {
                        l.append("\033[1m");
                    } else if (r < 23) {
                        l.append("\033[0m");
                    } else if (r < 25) {
                        l.append("\033[48;5;").append((int) ((s >>> 9) % 256)).append('m');
                    }
                    if (r < 8) {
                        w = wide[(int) ((s >>> 40) % wide.length)];
                        n += 2 * w.codePointCount(0, w.length());
                    } else if (r < 11) {
                        w = "\t";
                        n += 8 - (n % 8);
                    } else {
                        w = words[(int) ((s >>> 41) % words.length)];
                        n += w.length();
                    }
                    l.append(w).append(' ');
                    n++;
                }
                l.append("\033[0m\r\n");
            }
            byte[] lb = l.toString().getBytes(StandardCharsets.UTF_8);
            b.write(lb, 0, lb.length);
            line++;
        }
        byte[] all = b.toByteArray();
        byte[] out = new byte[size];
        System.arraycopy(all, 0, out, 0, size);
        return out;
    }

    static long lcg(long s) {
        return s * 6364136223846793005L + 1442695040888963407L;
    }

    // ------------------------------------------------------------------ emulator harness

    /** Output sink for a bare emulator (terminal replies are dropped). */
    public static final class NullOutput extends TerminalOutput {
        public int bells;

        @Override
        public void write(byte[] data, int offset, int count) {
        }

        @Override
        public void titleChanged(String oldTitle, String newTitle) {
        }

        @Override
        public void onCopyTextToClipboard(String text) {
        }

        @Override
        public void onPasteTextFromClipboard() {
        }

        @Override
        public void onBell() {
            bells++;
        }

        @Override
        public void onColorsChanged() {
        }
    }

    /** A client that ignores everything (the emulator logs through it). */
    public static class QuietClient implements TerminalSessionClient {
        @Override public void onTextChanged(TerminalSession s) { }
        @Override public void onTitleChanged(TerminalSession s) { }
        @Override public void onSessionFinished(TerminalSession s) { }
        @Override public void onCopyTextToClipboard(TerminalSession s, String text) { }
        @Override public void onPasteTextFromClipboard(TerminalSession s) { }
        @Override public void onBell(TerminalSession s) { }
        @Override public void onColorsChanged(TerminalSession s) { }
        @Override public void onTerminalCursorStateChange(boolean state) { }
        @Override public Integer getTerminalCursorStyle() { return null; }
        @Override public void logError(String tag, String message) { }
        @Override public void logWarn(String tag, String message) { }
        @Override public void logInfo(String tag, String message) { }
        @Override public void logDebug(String tag, String message) { }
        @Override public void logVerbose(String tag, String message) { }
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { }
        @Override public void logStackTrace(String tag, Exception e) { }
    }

    public static TerminalEmulator emulator(int cols, int rows, int transcriptRows) {
        return new TerminalEmulator(new NullOutput(), cols, rows, 10, 20, transcriptRows, new QuietClient());
    }

    /** Feed {@code data} in {@link #READ}-byte reads, as the session's reader thread hands it over. */
    public static void feed(TerminalEmulator emu, byte[] data) {
        byte[] chunk = new byte[READ];
        for (int off = 0; off < data.length; off += READ) {
            int n = Math.min(READ, data.length - off);
            System.arraycopy(data, off, chunk, 0, n);
            emu.append(chunk, n);
        }
    }

    // ------------------------------------------------------------------ measurement

    private static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();

    /** Bytes allocated so far by this thread, or -1 when the JVM can't tell. */
    public static long allocated() {
        try {
            if (MX instanceof com.sun.management.ThreadMXBean) {
                com.sun.management.ThreadMXBean m = (com.sun.management.ThreadMXBean) MX;
                if (m.isThreadAllocatedMemorySupported() && m.isThreadAllocatedMemoryEnabled())
                    return m.getThreadAllocatedBytes(Thread.currentThread().getId());
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    public static long usedHeap() {
        Runtime r = Runtime.getRuntime();
        for (int i = 0; i < 4; i++) {
            System.gc();
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return r.totalMemory() - r.freeMemory();
    }

    /** One measured result row. */
    public static final class Result {
        public final String name;
        public final long bytes;
        public final double ms;
        public final long alloc;
        public final String note;
        /** Median thread CPU time (ms) of the feeding thread; -1 if unknown. Steadier than wall time on a shared host. */
        public double cpuMs = -1;

        Result(String name, long bytes, double ms, long alloc, String note) {
            this.name = name;
            this.bytes = bytes;
            this.ms = ms;
            this.alloc = alloc;
            this.note = note;
        }

        public double mbPerSec() {
            return ms <= 0 ? 0 : (bytes / 1048576.0) / (ms / 1000.0);
        }

        /** MB/s by thread CPU time (falls back to wall time). */
        public double cpuMbPerSec() {
            double t = cpuMs > 0 ? cpuMs : ms;
            return t <= 0 ? 0 : (bytes / 1048576.0) / (t / 1000.0);
        }
    }

    /**
     * Median of {@code runs} timed runs (after {@code warm} warm-ups) of feeding {@code data} into a fresh emulator.
     * Allocation is the median run's (fresh emulator construction included).
     */
    public static Result throughput(String name, byte[] data, int cols, int rows, int transcript, int warm, int runs) {
        for (int i = 0; i < warm; i++) feed(emulator(cols, rows, transcript), data);
        double[] ms = new double[runs];
        double[] cpu = new double[runs];
        long[] al = new long[runs];
        String note = "";
        boolean cpuOk = MX.isCurrentThreadCpuTimeSupported();
        for (int i = 0; i < runs; i++) {
            long a0 = allocated();
            long c0 = cpuOk ? MX.getCurrentThreadCpuTime() : 0;
            long t0 = System.nanoTime();
            TerminalEmulator e = emulator(cols, rows, transcript);
            feed(e, data);
            long t1 = System.nanoTime();
            long c1 = cpuOk ? MX.getCurrentThreadCpuTime() : 0;
            long a1 = allocated();
            ms[i] = (t1 - t0) / 1e6;
            cpu[i] = cpuOk ? (c1 - c0) / 1e6 : -1;
            al[i] = a0 < 0 ? -1 : a1 - a0;
            if (i == 0) note = "transcript " + e.getScreen().getActiveTranscriptRows() + " rows";
        }
        int mid = medianIndex(ms);
        Result res = new Result(name, data.length, ms[mid], al[mid], note);
        res.cpuMs = cpu[medianIndex(cpu)];
        return res;
    }

    static int medianIndex(double[] v) {
        Integer[] idx = new Integer[v.length];
        for (int i = 0; i < v.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (x, y) -> Double.compare(v[x], v[y]));
        return idx[v.length / 2];
    }

    /** Heap retained by one emulator whose scrollback is full ({@code transcript} rows, every row written). */
    public static long retainedFullScrollback(int cols, int transcript) {
        long before = usedHeap();
        TerminalEmulator e = emulator(cols, 24, transcript);
        // Lines as wide as the screen, so every row holds a full line.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < transcript + 50; i++) {
            String n = Integer.toString(i);
            sb.setLength(0);
            sb.append(n);
            while (sb.length() < cols - 1) sb.append('x');
            sb.append("\r\n");
            byte[] b = sb.toString().getBytes(StandardCharsets.US_ASCII);
            e.append(b, b.length);
        }
        long after = usedHeap();
        if (e.getScreen().getActiveRows() <= 0) throw new AssertionError("keep alive");
        return after - before;
    }

    /** What a TerminalRow costs on a 64-bit JVM with compressed oops (object 24 B + char[1.5 cols] + long[cols]). */
    public static long rowBytesModel(int cols) {
        int chars = (int) (1.5f * cols);
        long text = align8(16 + 2L * chars);
        long style = align8(16 + 8L * cols);
        return 24 + text + style + 4; // + the slot in the row array
    }

    static long align8(long v) {
        return (v + 7) & ~7L;
    }

    /**
     * Column-change resize of an emulator whose scrollback holds {@code filledRows} written rows: ms and bytes
     * allocated (median of {@code runs}). This is the pinch-zoom / rotation path (TerminalBuffer reflow).
     */
    public static Result resize(String name, int cols, int transcript, int filledRows, int runs) {
        double[] ms = new double[runs];
        double[] cpu = new double[runs];
        long[] al = new long[runs];
        boolean cpuOk = MX.isCurrentThreadCpuTimeSupported();
        for (int i = 0; i < runs + 1; i++) {
            TerminalEmulator e = emulator(cols, 24, transcript);
            StringBuilder sb = new StringBuilder();
            for (int r = 0; r < filledRows; r++) sb.append("line ").append(r).append(" some text here\r\n");
            byte[] b = sb.toString().getBytes(StandardCharsets.US_ASCII);
            feed(e, b);
            long a0 = allocated();
            long c0 = cpuOk ? MX.getCurrentThreadCpuTime() : 0;
            long t0 = System.nanoTime();
            e.resize(cols - 1, 24, 10, 20);
            e.resize(cols, 24, 10, 20);
            long t1 = System.nanoTime();
            long c1 = cpuOk ? MX.getCurrentThreadCpuTime() : 0;
            long a1 = allocated();
            if (i == 0) continue; // warm-up
            ms[i - 1] = (t1 - t0) / 2e6; // per resize
            cpu[i - 1] = cpuOk ? (c1 - c0) / 2e6 : -1;
            al[i - 1] = a0 < 0 ? -1 : (a1 - a0) / 2;
        }
        int mid = medianIndex(ms);
        Result res = new Result(name, 0, ms[mid], al[mid], filledRows + " rows written");
        res.cpuMs = cpu[medianIndex(cpu)];
        return res;
    }

    // ------------------------------------------------------------------ output

    public static String header() {
        return String.format(Locale.ROOT, "| %-38s | %10s | %9s | %9s | %9s | %11s | %12s | %s |", "case", "bytes", "wall ms",
            "MB/s", "cpu ms", "MB/s (cpu)", "alloc MB", "note");
    }

    public static String rule() {
        return "|" + repeat('-', 40) + "|" + repeat('-', 12) + "|" + repeat('-', 11) + "|" + repeat('-', 11) + "|"
            + repeat('-', 11) + "|" + repeat('-', 13) + "|" + repeat('-', 14) + "|" + repeat('-', 6) + "|";
    }

    public static String row(Result r) {
        return String.format(Locale.ROOT, "| %-38s | %10d | %9.1f | %9.1f | %9s | %11s | %12s | %s |", r.name, r.bytes, r.ms,
            r.mbPerSec(), r.cpuMs < 0 ? "n/a" : String.format(Locale.ROOT, "%.1f", r.cpuMs),
            r.cpuMs < 0 ? "n/a" : String.format(Locale.ROOT, "%.1f", r.cpuMbPerSec()),
            r.alloc < 0 ? "n/a" : String.format(Locale.ROOT, "%.1f", r.alloc / 1048576.0), r.note);
    }

    static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) b.append(c);
        return b.toString();
    }

    /** Text of the last non-blank screen row (correctness check of a run). */
    /** Appends a Markdown block to the -Dterm10.out file (no-op without it). */
    public static void appendOut(String block) {
        String path = System.getProperty("term10.out");
        if (path == null) return;
        java.io.File f = new java.io.File(path);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(f, true), java.nio.charset.StandardCharsets.UTF_8)) {
            w.write("\n" + block + "\n");
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static String lastLine(TerminalEmulator e) {
        TerminalBuffer s = e.getScreen();
        for (int r = e.mRows - 1; r >= 0; r--) {
            String t = s.getSelectedText(0, r, e.mColumns, r).trim();
            if (!t.isEmpty()) return t;
        }
        return "";
    }
}
