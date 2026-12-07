package com.lulabs.consolu.ui.port;
// Lu Labs (Consolu) lane term COMPILE STUB mirroring ui/port/Ports.kt `interface TerminalScreens`. Never packaged.
public interface TerminalScreens {
    boolean getAvailable();
    TerminalScreen create(android.app.Activity act, String sessionId);
}
