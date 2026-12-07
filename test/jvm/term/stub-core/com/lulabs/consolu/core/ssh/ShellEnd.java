package com.lulabs.consolu.core.ssh;
// Lu Labs (Consolu) lane term TEST STUB: hand-written Java mirror of lane net's Kotlin API (net.md "API FOR OTHER LANES" draft 1), only so
// ShellChannelTransport can be unit-tested without compiling core/**. Never packaged; the app build uses the real core/ssh.
import com.lulabs.consolu.core.net.ConnectError;
// STUB mirroring `data class ShellEnd(val kind: Kind, val exitStatus: Int?, val exitSignal: String?, val error: ConnectError?)`
public final class ShellEnd {
    public enum Kind { EXITED, DISCONNECTED, CLOSED }
    private final Kind kind; private final Integer exitStatus; private final String exitSignal; private final ConnectError error;
    public ShellEnd(Kind kind, Integer exitStatus, String exitSignal, ConnectError error) { this.kind = kind; this.exitStatus = exitStatus; this.exitSignal = exitSignal; this.error = error; }
    public final Kind getKind() { return kind; }
    public final Integer getExitStatus() { return exitStatus; }
    public final String getExitSignal() { return exitSignal; }
    public final ConnectError getError() { return error; }
}
