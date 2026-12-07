package com.lulabs.consolu.term;

import java.util.HashMap;

/**
 * Lu Labs (Consolu) 0.4, sec-0.4 SN-8 (review-sec-sn7, vc29): the terminal types a held key's auto-repeats only when it saw
 * that same press start. Example: in chrome mode (Ctrl+Tab) a hardware Enter held on a suggestion chip long-presses the
 * chip; the chip's long-press moves focus back to the terminal while Enter is still down, and the key's repeats (same
 * down time, repeat count > 0) used to reach the shell as Enter, running the command the chip had only typed (SN-6 /
 * SN-7 TYPE). Repeats of a press whose first down went elsewhere are now dropped. System keys and non-ACTION_DOWN events
 * (ACTION_MULTIPLE text) are never touched. Plain Java (no android.* types) so the JVM suite can run it.
 */
final class HeldKeyGuard {

    private final HashMap<Integer, Long> mFirstDown = new HashMap<>();

    /**
     * @param keyCode     the event's key code
     * @param repeatCount KeyEvent.getRepeatCount()
     * @param downTime    KeyEvent.getDownTime() (shared by a press's first down and all its repeats)
     * @param system      KeyEvent.isSystem() (Back, volume, …): never dropped
     * @param actionDown  KeyEvent.getAction() == ACTION_DOWN
     * @return true when this key-down must be swallowed (a repeat of a press the terminal never saw start)
     */
    boolean dropDown(int keyCode, int repeatCount, long downTime, boolean system, boolean actionDown) {
        if (!actionDown || system) return false;
        if (repeatCount <= 0) {
            mFirstDown.put(keyCode, downTime);
            return false;
        }
        Long first = mFirstDown.get(keyCode);
        return first == null || first != downTime;
    }

    /** The key went up: forget its press. */
    void up(int keyCode) {
        mFirstDown.remove(keyCode);
    }
}
