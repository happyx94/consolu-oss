package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Lu Labs (Consolu): BytePipe, StickyModifier, StreamTerminalTransport and TerminalExit. */
public class PipesAndKeysTest extends TestCase {

    // ------------------------------------------------------------------ BytePipe

    public void testPipeRoundTripAcrossThreadsWithBackpressure() throws Exception {
        final BytePipe p = new BytePipe(16); // tiny: writer must block and resume
        final byte[] data = new byte[50000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
        Thread w = new Thread() {
            @Override
            public void run() {
                try {
                    p.out.write(data, 0, data.length);
                    p.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };
        w.start();
        ByteArrayOutputStream got = new ByteArrayOutputStream();
        byte[] buf = new byte[777];
        int n;
        while ((n = p.in.read(buf, 0, buf.length)) >= 0) got.write(buf, 0, n);
        w.join(5000);
        assertEquals(data.length, got.size());
        byte[] g = got.toByteArray();
        for (int i = 0; i < data.length; i++) assertEquals(data[i], g[i]);
        assertTrue(p.isClosed());
    }

    public void testPipeCloseUnblocksReaderAndFailsWriter() throws Exception {
        final BytePipe p = new BytePipe(64);
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicInteger result = new AtomicInteger(99);
        Thread r = new Thread() {
            @Override
            public void run() {
                try {
                    result.set(p.in.read());
                } catch (IOException e) {
                    result.set(-2);
                }
                done.countDown();
            }
        };
        r.start();
        Thread.sleep(50);
        p.close();
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertEquals(-1, result.get());
        try {
            p.out.write(1);
            fail("write after close must throw");
        } catch (IOException expected) {
        }
    }

    // ------------------------------------------------------------------ StickyModifier (key bar Ctrl / Alt)

    public void testStickyModifierTapOnceDoubleTapLock() {
        StickyModifier m = new StickyModifier();
        assertEquals(StickyModifier.OFF, m.getState());
        m.tap(1000);
        assertEquals(StickyModifier.ONCE, m.getState());
        assertTrue(m.consume());          // applies to one key
        assertFalse(m.consume());         // then off
        m.tap(2000);
        m.tap(2000 + StickyModifier.DOUBLE_TAP_MS); // second tap within the window = lock
        assertTrue(m.isLocked());
        assertTrue(m.consume());
        assertTrue(m.consume());          // stays on while locked
        m.tap(5000);
        assertEquals(StickyModifier.OFF, m.getState());
        m.tap(6000);
        m.tap(6000 + StickyModifier.DOUBLE_TAP_MS + 1); // slow second tap = off
        assertEquals(StickyModifier.OFF, m.getState());
        m.tap(7000);
        m.clear();
        assertFalse(m.isOn());
    }

    // ------------------------------------------------------------------ StreamTerminalTransport

    public void testStreamTransportForwardsAndClosesOnce() throws Exception {
        final List<int[]> resizes = new ArrayList<>();
        final AtomicInteger closes = new AtomicInteger();
        InputStream in = new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamTerminalTransport t = new StreamTerminalTransport(in, out, new StreamTerminalTransport.Resizer() {
            @Override
            public void resize(int c, int r, int w, int h) {
                resizes.add(new int[]{c, r, w, h});
            }
        }, new StreamTerminalTransport.Closer() {
            @Override
            public void close() {
                closes.incrementAndGet();
            }
        });
        t.resize(100, 30, 900, 540);
        assertEquals(1, resizes.size());
        assertEquals(100, resizes.get(0)[0]);
        t.getOutput().write('a');
        assertEquals("a", out.toString("UTF-8"));
        t.close();
        t.close();
        assertEquals(1, closes.get());
        assertTrue(t.isClosed());
        t.resize(1, 1, 1, 1); // ignored after close
        assertEquals(1, resizes.size());
    }

    public void testStreamTransportExitBeforeListenerIsDeliveredOnce() {
        StreamTerminalTransport t = new StreamTerminalTransport(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(), null, null);
        t.notifyClosed(TerminalExit.exited(3));
        t.notifyClosed(TerminalExit.disconnected("late"));
        final List<TerminalExit> got = new ArrayList<>();
        TerminalTransport.ClosedListener l = new TerminalTransport.ClosedListener() {
            @Override
            public void onTransportClosed(TerminalExit exit) {
                got.add(exit);
            }
        };
        t.setClosedListener(l);
        t.setClosedListener(l);
        t.notifyClosed(TerminalExit.error("again"));
        assertEquals(1, got.size());
        assertEquals(TerminalExit.Kind.EXITED, got.get(0).kind);
        assertEquals(3, got.get(0).exitStatus);
    }

    // ------------------------------------------------------------------ TerminalExit

    public void testTerminalExitKinds() {
        assertFalse(TerminalExit.exited(0).canReconnect());
        assertFalse(TerminalExit.closedByUser().canReconnect());
        assertTrue(TerminalExit.disconnected("network").canReconnect());
        assertTrue(TerminalExit.error("auth").canReconnect());
        TerminalExit s = TerminalExit.signaled("KILL");
        assertEquals("KILL", s.signal);
        assertEquals(TerminalExit.Kind.EXITED, s.kind);
    }

    static final class NullOut extends OutputStream {
        @Override
        public void write(int b) {
        }
    }
}
