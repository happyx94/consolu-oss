package android.os;

/**
 * Lu Labs (Consolu 1.0, lane term10): COMPILE-ONLY stand-in for the two android.os types the vendored Termux emulator
 * names (TerminalSession.MainLooperExecutor), so tools/term10_test.sh can compile the pure-Java engine on a box without
 * the 28 MB android-36 platform jar. Never packaged; never loaded by the tests (they pass their own Executor).
 */
public class Handler {
    public Handler(Looper looper) {
        throw new UnsupportedOperationException("term10 compile stub");
    }

    public final boolean post(Runnable r) {
        throw new UnsupportedOperationException("term10 compile stub");
    }
}
