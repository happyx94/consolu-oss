package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.2.9, lane fix64 / C42-B): the pure rule behind the Stage's accessibility trap (no android.*, so
 * test/jvm/fix64 runs it on a plain JVM). The values are android.view.View's own constants
 * (IMPORTANT_FOR_ACCESSIBILITY_AUTO = 0, IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS = 4), stable since API 19.
 *
 * Why (found by code reading while checking test phone vc55 finding 1, which itself was a tree-reader artefact — the dialog was
 * in 28/28 later reads): lower overlays were not hidden from accessibility while a dialog is on top. Only the screen
 * behind the overlays was, so a dialog over a sheet that stays open (Vault › key › Delete over the key detail sheet)
 * shared the tree with the sheet's controls and TalkBack could reach them. Token Remove / known-host Forget close their
 * menu sheet first. Now only the top showing overlay is accessible.
 */
internal object StageA11y {
    const val AUTO = 0
    const val NO_HIDE_DESCENDANTS = 4

    /** importantForAccessibility for an overlay: AUTO for the top showing one, hidden (with its children) otherwise. */
    fun overlayImportance(top: Boolean): Int = if (top) AUTO else NO_HIDE_DESCENDANTS

    /**
     * fix65 (rev-vc56 NIT-2): importantForAccessibility for the screen behind the overlays: hidden while any overlay is
     * showing, AUTO as soon as none is (the last one may still be running its exit animation).
     */
    fun contentImportance(anyShowing: Boolean): Int = if (anyShowing) NO_HIDE_DESCENDANTS else AUTO
}
