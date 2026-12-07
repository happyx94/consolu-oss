package com.lulabs.consolu.core.net;
// Lu Labs (Consolu) lane term TEST STUB: hand-written Java mirror of lane net's Kotlin API (net.md "API FOR OTHER LANES" draft 1), only so
// ShellChannelTransport can be unit-tested without compiling core/**. Never packaged; the app build uses the real core/ssh.
// STUB mirroring the JVM signature of net.md draft-1 `abstract class ConnectError(val code: String, val step: RouteStep?, ...)`
public abstract class ConnectError extends java.io.IOException {
    private final String code;
    public ConnectError(String code, String message) { super(message); this.code = code; }
    public final String getCode() { return code; }
}
