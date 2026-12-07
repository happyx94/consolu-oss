package com.lulabs.consolu.ui.connect

/**
 * Lu Labs (Consolu 1.1, fix48b — review-sec-vc45 SEC45-4, review-ux-vc45 UX45-3): how [ConnectFlow.connect] opens the
 * Workspace. Pure (no android.*; test/jvm/fix48 runs it on the JVM).
 *
 * - [NEW_ON_TOP]: WorkspaceActivity.intent as is (SINGLE_TOP only): the Hosts / Sessions taps, where no Workspace sits
 *   below the caller.
 * - [REORDER_TO_FRONT]: REORDER_TO_FRONT + SINGLE_TOP, CLEAR_TOP removed — ConnectFlow.connectAndOpen's intent. From a
 *   screen a Workspace may sit below (Settings › Port forwards opened from a Workspace's sheet) the open Workspace comes to
 *   the front and selects the session (onNewIntent) instead of a second WorkspaceActivity stacking above the caller (the
 *   rc3-fix S6 "never stack a second workspace" rule; a second attached TerminalScreen was SEC45-1's path); Back from it
 *   returns to the caller, which stays in the task (WorkspaceNav closes only workspace screens).
 */
enum class ConnectRoute {
    NEW_ON_TOP,
    REORDER_TO_FRONT;

    companion object {
        fun of(bringToFront: Boolean): ConnectRoute = if (bringToFront) REORDER_TO_FRONT else NEW_ON_TOP
    }
}
