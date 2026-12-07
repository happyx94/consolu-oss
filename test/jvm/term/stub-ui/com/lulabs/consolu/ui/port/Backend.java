package com.lulabs.consolu.ui.port;
// Lu Labs (Consolu) lane term COMPILE STUB: Java mirror of the JVM signatures of lane ui's Kotlin `object Backend`
// (ui/port/Backend.kt: `@Volatile var terminals: TerminalScreens`), only so term/UiBinding.java can be compile-checked
// without ui's Kotlin sources. Never packaged; the app build compiles UiBinding against the real ui/port.
public final class Backend {
    public static final Backend INSTANCE = new Backend();
    private volatile TerminalScreens terminals;
    private Backend() { }
    public final TerminalScreens getTerminals() { return terminals; }
    public final void setTerminals(TerminalScreens t) { terminals = t; }
}
