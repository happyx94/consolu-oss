package com.lulabs.consolu.term;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

/**
 * Lu Labs (Consolu): a do-nothing {@link TerminalSessionClient} to extend. Use it for sessions that live in the
 * background service while no {@link TerminalScreen} shows them (override onSessionFinished / onBell / onTitleChanged
 * as needed). While a screen shows a session it installs its own client and forwards onSessionFinished, onTitleChanged,
 * onBell and onWorkingDirectoryChanged to this one, then puts this one back when it lets go of the session.
 * Logging methods are no-ops on purpose: terminal content must never reach logcat.
 */
public class BaseSessionClient implements TerminalSessionClient {

    @Override
    public void onTextChanged(TerminalSession changedSession) {
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
    }

    @Override
    public void onBell(TerminalSession session) {
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return null;
    }

    @Override
    public void logError(String tag, String message) {
    }

    @Override
    public void logWarn(String tag, String message) {
    }

    @Override
    public void logInfo(String tag, String message) {
    }

    @Override
    public void logDebug(String tag, String message) {
    }

    @Override
    public void logVerbose(String tag, String message) {
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
    }
}
