package com.lulabs.consolu.term10;

import com.lulabs.consolu.term.BytePipe;
import com.lulabs.consolu.term.TerminalExit;
import com.lulabs.consolu.term.TerminalTransport;
import com.termux.terminal.TerminalSession;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-3): headless model of "type a key while the server floods".
 * <p>
 * A fake server writes a mixed-ANSI flood as fast as the in-flight buffer lets it (a {@link BytePipe} of
 * {@code inflight} bytes stands in for the SSH window + JSch pipe) into a real {@link TerminalSession}. The session's
 * main-thread work runs on {@link FrameLooper}, which models Android's main looper during output: once the screen is
 * invalidated, the next posted message waits for the next 60 Hz vsync (the traversal sync barrier) and a draw. Keys
 * are posted to the looper at fixed times; the session's writer thread hands them to the server, which answers with
 * one BEL byte queued behind whatever it already has in flight (like a shell's echo). Latency = key press → the
 * frame that shows the echo (BEL processed by the emulator, then the next draw).
 * <p>
 * JVM/headless model, not a phone measurement: the emulator runs several times faster here than on a phone core.
 */
public final class PipelineSim {

    /** Main-looper model: FIFO messages, vsync-aligned draw after an invalidate, sync barrier until that draw. */
    public static final class FrameLooper implements Executor {
        final LinkedBlockingQueue<Runnable> q = new LinkedBlockingQueue<>();
        final long frameNs;
        final long drawNs;
        final long t0 = System.nanoTime();
        volatile boolean invalidated;
        volatile boolean stop;
        final AtomicLong draws = new AtomicLong();
        /** Nano time of the last finished draw. */
        volatile long lastDrawEnd;
        /** Longest single main-thread message (an ANR / jank proxy). */
        volatile long maxTaskNs;
        final Thread thread;

        public FrameLooper(double hz, double drawMs) {
            frameNs = (long) (1e9 / hz);
            drawNs = (long) (drawMs * 1e6);
            thread = new Thread("sim-main") {
                @Override
                public void run() {
                    loop();
                }
            };
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void execute(Runnable r) {
            q.add(r);
        }

        public void invalidate() {
            invalidated = true;
        }

        long nextVsync(long now) {
            long k = (now - t0) / frameNs + 1;
            return t0 + k * frameNs;
        }

        void loop() {
            try {
                while (!stop) {
                    if (invalidated) {
                        // Sync barrier: nothing runs until the next vsync's traversal has drawn.
                        long v = nextVsync(System.nanoTime());
                        sleepUntil(v);
                        invalidated = false;
                        sleepUntil(System.nanoTime() + drawNs);
                        lastDrawEnd = System.nanoTime();
                        draws.incrementAndGet();
                    }
                    Runnable r = q.poll(2, TimeUnit.MILLISECONDS);
                    if (r != null) {
                        long a = System.nanoTime();
                        r.run();
                        long d = System.nanoTime() - a;
                        if (d > maxTaskNs) maxTaskNs = d;
                    }
                }
            } catch (InterruptedException ignored) {
            }
        }

        static void sleepUntil(long t) throws InterruptedException {
            while (true) {
                long left = t - System.nanoTime();
                if (left <= 0) return;
                TimeUnit.NANOSECONDS.sleep(Math.min(left, 2_000_000L));
            }
        }

        public void quit() {
            stop = true;
            thread.interrupt();
        }
    }

    /** Fake SSH server: floods {@code data} (looping) into an in-flight pipe; answers each received key with BEL. */
    static final class FloodServer implements TerminalTransport {
        final BytePipe toTerminal;
        final AtomicInteger echoes = new AtomicInteger();
        final AtomicLong written = new AtomicLong();
        final byte[] data;
        final double rateBytesPerSec; // <= 0: as fast as the pipe accepts
        volatile boolean stop;
        volatile ClosedListener listener;
        final Thread thread;

        FloodServer(byte[] data, int inflight, double rateBytesPerSec) {
            this.data = data;
            this.rateBytesPerSec = rateBytesPerSec;
            toTerminal = new BytePipe(inflight);
            thread = new Thread("sim-server") {
                @Override
                public void run() {
                    serve();
                }
            };
            thread.setDaemon(true);
        }

        void serve() {
            final int chunk = 1024;
            int off = 0;
            long start = System.nanoTime();
            try {
                while (!stop) {
                    if (echoes.get() > 0) {
                        echoes.decrementAndGet();
                        toTerminal.out.write(7);
                    }
                    int n = Math.min(chunk, data.length - off);
                    toTerminal.out.write(data, off, n);
                    long w = written.addAndGet(n);
                    off += n;
                    if (off >= data.length) off = 0;
                    if (rateBytesPerSec > 0) {
                        long due = start + (long) (w / rateBytesPerSec * 1e9);
                        long left = due - System.nanoTime();
                        if (left > 0) TimeUnit.NANOSECONDS.sleep(left);
                    }
                }
            } catch (IOException | InterruptedException ignored) {
            }
        }

        final OutputStream keys = new OutputStream() {
            @Override
            public void write(int b) {
                echoes.incrementAndGet();
            }

            @Override
            public void write(byte[] b, int off, int len) {
                if (len > 0) echoes.incrementAndGet();
            }
        };

        @Override
        public InputStream getInput() {
            return toTerminal.in;
        }

        @Override
        public OutputStream getOutput() {
            return keys;
        }

        @Override
        public void resize(int columns, int rows, int widthPixels, int heightPixels) {
        }

        @Override
        public void close() {
            stop = true;
            toTerminal.close();
            thread.interrupt();
        }

        @Override
        public void setClosedListener(ClosedListener l) {
            listener = l;
        }
    }

    /** Result of one simulated flood. */
    public static final class Result {
        public final String name;
        public final List<Double> echoMs = new ArrayList<>();
        public double drainMBps;
        public long frames;
        public int keys;
        public double maxTaskMs;

        Result(String name) {
            this.name = name;
        }

        public double median() {
            if (echoMs.isEmpty()) return Double.NaN;
            List<Double> s = new ArrayList<>(echoMs);
            Collections.sort(s);
            return s.get(s.size() / 2);
        }

        public double max() {
            double m = Double.NaN;
            for (double d : echoMs) m = Double.isNaN(m) ? d : Math.max(m, d);
            return m;
        }

        public String row() {
            return String.format(Locale.ROOT, "| %-44s | %6d | %9.1f | %9.1f | %9.1f | %9.1f | %7d |", name, keys, drainMBps, median(),
                max(), maxTaskMs, frames);
        }
    }

    public static String header() {
        return String.format(Locale.ROOT, "| %-44s | %6s | %9s | %9s | %9s | %9s | %7s |", "flood case (60 Hz, 4 ms draw)", "keys",
            "drain MB/s", "echo p50", "echo max", "max msg", "frames");
    }

    public static String rule() {
        return "|" + FloodBench.repeat('-', 46) + "|" + FloodBench.repeat('-', 8) + "|" + FloodBench.repeat('-', 11) + "|"
            + FloodBench.repeat('-', 11) + "|" + FloodBench.repeat('-', 11) + "|" + FloodBench.repeat('-', 11) + "|"
            + FloodBench.repeat('-', 9) + "|";
    }

    /**
     * Run one flood: {@code durationMs} long, keys at {@code firstKeyMs} then every {@code keyEveryMs}. Echo latency
     * counts from the key press (post to the looper) to the end of the first draw after the emulator saw the BEL.
     */
    public static Result run(String name, byte[] flood, int inflight, double rateBytesPerSec, int durationMs, int firstKeyMs,
                             int keyEveryMs) throws InterruptedException {
        final Result res = new Result(name);
        final FrameLooper looper = new FrameLooper(60, 4);
        final FloodServer server = new FloodServer(flood, inflight, rateBytesPerSec);
        final long[] pressNs = new long[64];
        final long[] bellNs = new long[64];
        final AtomicInteger presses = new AtomicInteger();
        final AtomicInteger bells = new AtomicInteger();
        FloodBench.QuietClient client = new FloodBench.QuietClient() {
            @Override
            public void onTextChanged(TerminalSession s) {
                looper.invalidate();
            }

            @Override
            public void onBell(TerminalSession s) {
                int i = bells.getAndIncrement();
                if (i < bellNs.length) bellNs[i] = System.nanoTime();
                looper.invalidate();
            }
        };
        final TerminalSession session = new TerminalSession(server, 5000, client, looper);
        final Object started = new Object();
        looper.execute(new Runnable() {
            @Override
            public void run() {
                session.initializeEmulator(80, 24, 10, 20);
                synchronized (started) {
                    started.notifyAll();
                }
            }
        });
        synchronized (started) {
            started.wait(2000);
        }
        server.thread.start();
        long t0 = System.nanoTime();
        long w1 = 0, w1t = 0;
        int next = firstKeyMs;
        while (true) {
            long el = (System.nanoTime() - t0) / 1_000_000L;
            if (el >= durationMs) break;
            if (el >= next) {
                final int i = presses.getAndIncrement();
                if (i < pressNs.length) pressNs[i] = System.nanoTime();
                looper.execute(new Runnable() {
                    @Override
                    public void run() {
                        session.write(new byte[]{'x'}, 0, 1);
                    }
                });
                next += keyEveryMs;
            }
            if (w1t == 0 && el >= firstKeyMs / 2) {
                w1 = server.written.get();
                w1t = System.nanoTime();
            }
            Thread.sleep(1);
        }
        long w2 = server.written.get();
        long w2t = System.nanoTime();
        // Let the last echoes come through (stop flooding so they aren't starved forever).
        long settleEnd = System.nanoTime() + 3_000_000_000L;
        while (bells.get() < presses.get() && System.nanoTime() < settleEnd) Thread.sleep(5);
        Thread.sleep(40); // the draw after the last bell
        server.close();
        looper.quit();
        session.finishIfRunning();
        res.keys = presses.get();
        res.frames = looper.draws.get();
        res.maxTaskMs = looper.maxTaskNs / 1e6;
        res.drainMBps = (w2 - w1) / 1048576.0 / ((w2t - w1t) / 1e9);
        int n = Math.min(Math.min(presses.get(), bells.get()), pressNs.length);
        // Visible = first draw that started after the bell: bell time + wait to next vsync + draw (modelled).
        for (int i = 0; i < n; i++) {
            long bell = bellNs[i];
            long vs = looper.nextVsync(bell) + looper.drawNs;
            res.echoMs.add((vs - pressNs[i]) / 1e6);
        }
        return res;
    }
}
