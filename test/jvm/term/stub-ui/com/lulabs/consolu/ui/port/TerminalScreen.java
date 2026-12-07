package com.lulabs.consolu.ui.port;
// Lu Labs (Consolu) lane term COMPILE STUB mirroring ui/port/Ports.kt `interface TerminalScreen`. Never packaged.
public interface TerminalScreen {
    android.view.View getView();
    void attach(com.lulabs.consolu.term.TerminalTransport transport);
    void detach();
    void requestFocus();
    void setFontSizeSp(float sp);
    void destroy();
}
