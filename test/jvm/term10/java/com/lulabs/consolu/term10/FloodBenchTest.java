package com.lulabs.consolu.term10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.termux.terminal.TerminalEmulator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-3): prints the flood benchmark as Markdown tables (stdout + -Dterm10.out file)
 * and checks what must hold on any engine: the floods are processed completely and correctly. Engine label comes
 * from -Dterm10.engine (tools/term10_test.sh runs it once against the vc38 baseline engine and once against this tree).
 * Times: wall ms AND the feeding thread's CPU ms (median); on a shared host only CPU ms compares engines fairly.
 */
public class FloodBenchTest {

    static final String ENGINE = System.getProperty("term10.engine", "tree");
    static final boolean QUICK = Boolean.getBoolean("term10.quick");

    private static final List<String> OUT = new ArrayList<>();

    static void out(String s) {
        System.out.println(s);
        OUT.add(s);
    }

    static void flush(String title) throws IOException {
        String path = System.getProperty("term10.out");
        if (path == null) {
            OUT.clear();
            return;
        }
        File f = new File(path);
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            w.write("\n### " + title + " (engine " + ENGINE + ", java " + System.getProperty("java.version") + ", "
                + System.getProperty("os.arch") + ", " + Runtime.getRuntime().availableProcessors() + " cpu)\n\n");
            for (String s : OUT) w.write(s + "\n");
        }
        OUT.clear();
    }

    @Test
    public void throughputTable() throws IOException {
        byte[] seq = FloodBench.seq(100_000);
        byte[] mixed = FloodBench.mixedAnsi(5 * 1024 * 1024, 42);
        // seq is ~0.7 MB (~20 ms CPU): 2 warm-ups left the first case half-interpreted (term10b, 00:05 UTC), so 10 + 9 runs.
        int warm = QUICK ? 2 : 10, runs = QUICK ? 3 : 9;
        out("TERM10-BENCH throughput, engine " + ENGINE);
        out(FloodBench.header());
        out(FloodBench.rule());
        List<FloodBench.Result> rs = new ArrayList<>();
        rs.add(FloodBench.throughput("seq 1..100000, 80x24, 5000 rows", seq, 80, 24, 5000, warm, runs));
        rs.add(FloodBench.throughput("seq 1..100000, 200x50, 5000 rows", seq, 200, 50, 5000, warm, runs));
        rs.add(FloodBench.throughput("seq 1..100000, 80x24, 10000 rows", seq, 80, 24, 10000, warm, runs));
        rs.add(FloodBench.throughput("mixed ANSI 5 MiB, 80x24, 5000 rows", mixed, 80, 24, 5000, 1, QUICK ? 1 : 3));
        rs.add(FloodBench.throughput("mixed ANSI 5 MiB, 200x50, 5000 rows", mixed, 200, 50, 5000, 1, QUICK ? 1 : 3));
        rs.add(FloodBench.throughput("mixed ANSI 5 MiB, 80x24, 10000 rows", mixed, 80, 24, 10000, 1, QUICK ? 1 : 3));
        for (FloodBench.Result r : rs) out(FloodBench.row(r));
        flush("Throughput");

        // Correctness: a seq flood ends with its last number on the last line, scrollback full.
        TerminalEmulator e = FloodBench.emulator(80, 24, 5000);
        FloodBench.feed(e, seq);
        assertEquals("100000", FloodBench.lastLine(e));
        assertEquals(5000 - 24, e.getScreen().getActiveTranscriptRows());
        TerminalEmulator m = FloodBench.emulator(80, 24, 5000);
        FloodBench.feed(m, mixed);
        assertTrue(m.getScreen().getActiveTranscriptRows() > 4000);
    }

    @Test
    public void memoryAndResizeTable() throws IOException {
        out("TERM10-BENCH scrollback memory + column-change resize, engine " + ENGINE);
        out(String.format(Locale.ROOT, "| %-28s | %12s | %12s | %12s |", "full scrollback", "measured MB", "model MB", "B/row model"));
        out("|" + FloodBench.repeat('-', 30) + "|" + FloodBench.repeat('-', 14) + "|" + FloodBench.repeat('-', 14) + "|"
            + FloodBench.repeat('-', 14) + "|");
        int[][] cases = {{80, 5000}, {200, 5000}, {80, 10000}, {200, 10000}};
        for (int[] c : cases) {
            long measured = FloodBench.retainedFullScrollback(c[0], c[1]);
            long model = FloodBench.rowBytesModel(c[0]) * c[1];
            out(String.format(Locale.ROOT, "| %-28s | %12.1f | %12.1f | %12d |", c[1] + " rows x " + c[0] + " cols",
                measured / 1048576.0, model / 1048576.0, FloodBench.rowBytesModel(c[0])));
            assertTrue("model within 40% of measured: " + measured + " vs " + model,
                measured <= 0 || Math.abs(measured - model) < 0.4 * model);
        }
        out("");
        out(FloodBench.header());
        out(FloodBench.rule());
        int runs = QUICK ? 3 : 5;
        out(FloodBench.row(FloodBench.resize("resize 80->79 cols, 5000 rows, 40 used", 80, 5000, 40, runs)));
        out(FloodBench.row(FloodBench.resize("resize 80->79 cols, 5000 rows, full", 80, 5000, 6000, runs)));
        out(FloodBench.row(FloodBench.resize("resize 200->199 cols, 5000 rows, 40 used", 200, 5000, 40, runs)));
        out(FloodBench.row(FloodBench.resize("resize 200->199 cols, 10000 rows, 40 used", 200, 10000, 40, runs)));
        out(FloodBench.row(FloodBench.resize("resize 200->199 cols, 10000 rows, full", 200, 10000, 11000, runs)));
        flush("Scrollback memory and resize");
    }

    @Test
    public void floodEchoTable() throws Exception {
        byte[] mixed = FloodBench.mixedAnsi(4 * 1024 * 1024, 7);
        int dur = QUICK ? 2200 : 3600;
        // JIT warm-up of the session path (not reported).
        PipelineSim.run("warm-up", mixed, 1 << 20, 0, 900, 400, 300);
        out("TERM10-BENCH flood + key echo (headless model), engine " + ENGINE);
        out(PipelineSim.header());
        out(PipelineSim.rule());
        List<PipelineSim.Result> rs = new ArrayList<>();
        rs.add(PipelineSim.run("unthrottled flood, 1 MiB in flight", mixed, 1 << 20, 0, dur, 800, 450));
        rs.add(PipelineSim.run("unthrottled flood, 256 KiB in flight", mixed, 256 << 10, 0, dur, 800, 450));
        rs.add(PipelineSim.run("network-limited 2 MB/s, 1 MiB in flight", mixed, 1 << 20, 2_000_000, dur, 800, 450));
        // P-3's budget case: `seq 1 100000` output (looped, so keys always land mid-stream), echo <= 200 ms.
        byte[] seq = FloodBench.seq(100_000);
        rs.add(PipelineSim.run("seq 1..100000 looped, 1 MiB in flight", seq, 1 << 20, 0, dur, 800, 450));
        rs.add(PipelineSim.run("seq 1..100000 looped, 256 KiB in flight", seq, 256 << 10, 0, dur, 800, 450));
        for (PipelineSim.Result r : rs) {
            out(r.row());
            assertTrue(r.name + ": every key echoed", r.echoMs.size() == r.keys && r.keys >= 3);
        }
        flush("Flood + echo");
    }
}
