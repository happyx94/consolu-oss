package com.lulabs.consolu.term.ssh;

import com.lulabs.consolu.core.net.ConnectError;
import com.lulabs.consolu.core.ssh.ShellChannel;
import com.lulabs.consolu.core.ssh.ShellEnd;
import com.lulabs.consolu.term.TerminalExit;
import com.lulabs.consolu.term.TerminalTransport;

import junit.framework.TestCase;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/** Lu Labs (Consolu): ShellChannelTransport against a fake ShellChannel (stub of lane net's draft-1 API). */
public class ShellChannelTransportTest extends TestCase {

    static final class FakeChannel implements ShellChannel {
        final ByteArrayInputStream in = new ByteArrayInputStream(new byte[]{'o', 'k'});
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final List<int[]> resizes = new ArrayList<>();
        Function1<? super ShellEnd, Unit> onClosed;
        int closes;
        boolean throwOnResize;

        @Override public InputStream getInput() { return in; }
        @Override public OutputStream getOutput() { return out; }
        @Override public void resize(int c, int r, int w, int h) {
            if (throwOnResize) throw new IllegalStateException("closed");
            resizes.add(new int[]{c, r, w, h});
        }
        @Override public Integer getExitStatus() { return null; }
        @Override public String getExitSignal() { return null; }
        @Override public boolean isOpen() { return closes == 0; }
        @Override public void setOnClosed(Function1<? super ShellEnd, Unit> listener) { onClosed = listener; }
        @Override public void close() { closes++; }

        void end(ShellEnd e) {
            onClosed.invoke(e);
        }
    }

    static final class Err extends ConnectError {
        Err(String code, String msg) {
            super(code, msg);
        }
    }

    static final class Recorder implements TerminalTransport.ClosedListener {
        final List<TerminalExit> exits = new ArrayList<>();

        @Override
        public void onTransportClosed(TerminalExit exit) {
            exits.add(exit);
        }
    }

    public void testStreamsResizeAndClose() throws Exception {
        FakeChannel ch = new FakeChannel();
        ShellChannelTransport t = new ShellChannelTransport(ch);
        assertNotNull("adapter registers its close listener at construction", ch.onClosed);
        assertSame(ch.in, t.getInput());
        t.getOutput().write('x');
        assertEquals("x", ch.out.toString("UTF-8"));
        t.resize(120, 40, 1080, 1600);
        assertEquals(120, ch.resizes.get(0)[0]);
        assertEquals(1600, ch.resizes.get(0)[3]);
        ch.throwOnResize = true;
        t.resize(1, 1, 1, 1); // swallowed
        Recorder r = new Recorder();
        t.setClosedListener(r);
        t.close();
        assertEquals(1, ch.closes);
        ch.end(new ShellEnd(ShellEnd.Kind.CLOSED, null, null, null));
        ch.end(new ShellEnd(ShellEnd.Kind.DISCONNECTED, null, null, null)); // second end ignored
        assertEquals(1, r.exits.size());
        assertEquals(TerminalExit.Kind.CLOSED, r.exits.get(0).kind);
    }

    public void testEndBeforeListenerIsHeldAndDeliveredOnce() {
        FakeChannel ch = new FakeChannel();
        ShellChannelTransport t = new ShellChannelTransport(ch);
        ch.end(new ShellEnd(ShellEnd.Kind.EXITED, 7, null, null));
        Recorder r = new Recorder();
        t.setClosedListener(r);
        t.setClosedListener(r);
        assertEquals(1, r.exits.size());
        assertEquals(TerminalExit.Kind.EXITED, r.exits.get(0).kind);
        assertEquals(7, r.exits.get(0).exitStatus);
    }

    public void testMapping() {
        assertEquals(TerminalExit.Kind.EXITED, ShellChannelTransport.toExit(new ShellEnd(ShellEnd.Kind.EXITED, 0, null, null), false).kind);
        TerminalExit sig = ShellChannelTransport.toExit(new ShellEnd(ShellEnd.Kind.EXITED, null, "KILL", null), false);
        assertEquals("KILL", sig.signal);
        TerminalExit lost = ShellChannelTransport.toExit(new ShellEnd(ShellEnd.Kind.DISCONNECTED, null, null,
            new Err("keepalive", "The server stopped answering.")), false);
        assertEquals(TerminalExit.Kind.DISCONNECTED, lost.kind);
        assertEquals("The server stopped answering.", lost.reason);
        assertTrue(lost.canReconnect());
        // server closed the channel without exit-status (e.g. sshd killed) → disconnected, reconnect offered
        TerminalExit noStatus = ShellChannelTransport.toExit(new ShellEnd(ShellEnd.Kind.CLOSED, null, null, null), false);
        assertEquals(TerminalExit.Kind.DISCONNECTED, noStatus.kind);
        assertEquals(TerminalExit.Kind.CLOSED, ShellChannelTransport.toExit(new ShellEnd(ShellEnd.Kind.CLOSED, null, null, null), true).kind);
        assertEquals(TerminalExit.Kind.CLOSED, ShellChannelTransport.toExit(null, true).kind);
    }
}
