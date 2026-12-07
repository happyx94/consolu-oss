package com.termux.view;

/**
 * Lu Labs (Consolu 0.2, lane term-polish): Esc while text is selected in the terminal. Upstream ends the selection on
 * any key and then sends the key on, so Esc both closed the Copy / Paste toolbar AND sent ESC to the shell (readline then
 * reads the next key as Meta+key: Esc, b = back one word). Now a bare Esc (no Ctrl / Alt / Shift / Meta) that ends a
 * selection does only that, the same as Back ({@link TerminalView#onKeyPreIme}); its repeats and release are
 * swallowed too. Every other key still ends the selection and is typed as before. Pure Java (JVM-tested:
 * EscapeSelectionTest).
 */
public final class EscapeSelection {

    private EscapeSelection() {
    }

    /** {@code android.view.KeyEvent.KEYCODE_ESCAPE}. */
    public static final int KEYCODE_ESCAPE = 111;
    /** {@code KeyEvent.META_SHIFT_ON | META_ALT_ON | META_CTRL_ON | META_META_ON} (checked against android.jar). */
    public static final int MODIFIERS = 0x1 | 0x2 | 0x1000 | 0x10000;

    /** The first press of a bare Esc while a selection is showing: end the selection, nothing reaches the shell. */
    public static boolean endsSelectionOnly(int keyCode, int metaState, int repeatCount, boolean selecting) {
        return selecting && keyCode == KEYCODE_ESCAPE && repeatCount == 0 && (metaState & MODIFIERS) == 0;
    }

    /** A repeat (down, repeatCount > 0) or the release of the Esc press that ended a selection: swallow it. */
    public static boolean swallow(int keyCode, boolean claimed) {
        return claimed && keyCode == KEYCODE_ESCAPE;
    }
}
