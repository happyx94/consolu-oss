package com.lulabs.consolu.ui.edit.save

/**
 * 1.2.19 C53-B (scope f, rev-vc65b): what "Save and check" does on Review. While the local JSON / YAML / TOML check failed
 * (and checks are on) nothing is saved — before, the tap only showed a snack, so the blocked sheet's own "Go to line N"
 * (SaveSheet.showBlocked, PRE_CHECK_FAILED with only the local step failed) could never appear. Now that tap opens the
 * blocked sheet straight away, built from the local result alone: no save runs and nothing goes to the server.
 * Pure (no android.*); pinned by tools/fix81_test.sh.
 */
object SaveTapRule {
    enum class Tap { RUN, SHOW_LOCAL_BLOCKED }

    /** [checkOn] = Review's "Check before saving" switch; [localFailed] = the local check's step FAILED. */
    fun onSaveTap(checkOn: Boolean, localFailed: Boolean): Tap =
        if (checkOn && localFailed) Tap.SHOW_LOCAL_BLOCKED else Tap.RUN

    /**
     * 1.2.20 C54-B (rev-vc66 NIT-5): how Review's Save looks. BLOCKED (a failed local check, checks on) is the danger pill
     * "Save… (check failed)" at full alpha — a tap opens the sheet above, so it must not look disabled.
     */
    enum class Look { SAVE, SAVE_AND_CHECK, BLOCKED }

    /** [checking] = checks on and the file has a check; [blocked] = checks on and the local check FAILED. */
    fun look(checking: Boolean, blocked: Boolean): Look = when {
        blocked -> Look.BLOCKED
        checking -> Look.SAVE_AND_CHECK
        else -> Look.SAVE
    }

    /** Alpha for every look: 1 (a dimmed pill read as disabled while it still opens the blocked sheet). */
    fun alpha(look: Look): Float = 1f
}
