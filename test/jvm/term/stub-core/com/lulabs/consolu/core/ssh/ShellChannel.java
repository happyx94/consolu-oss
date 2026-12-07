package com.lulabs.consolu.core.ssh;
// Lu Labs (Consolu) lane term TEST STUB: hand-written Java mirror of lane net's Kotlin API (net.md "API FOR OTHER LANES" draft 1), only so
// ShellChannelTransport can be unit-tested without compiling core/**. Never packaged; the app build uses the real core/ssh.
// STUB mirroring the JVM signature of `interface ShellChannel : java.io.Closeable` (core/ssh/SshTypes.kt)
public interface ShellChannel extends java.io.Closeable {
    java.io.InputStream getInput();
    java.io.OutputStream getOutput();
    void resize(int cols, int rows, int widthPx, int heightPx);
    Integer getExitStatus();
    String getExitSignal();
    boolean isOpen();
    void setOnClosed(kotlin.jvm.functions.Function1<? super ShellEnd, kotlin.Unit> listener);
    void close();
}
