package com.lulabs.consolu.ui.files

/**
 * 1.2.32 C67-B: the Files pull-to-refresh rules, pure (no android.*), pinned by tools/fix95_test.sh. [PullRefresh] (FilesUi)
 * asks these on every touch event; FilesActivity asks the state ones in renderContent / reload.
 *
 * The test phone 1.2.25 round saw 「Files listing doesn't refresh on pull-down until the folder is re-entered」. Two causes in 1.2.31:
 *  1. an empty folder (or a filter / only-hidden / error state) hides the list and shows its state card over it, and only
 *     the list had the pull, so the one screen where a pull matters most (you just made a file in the terminal) had none;
 *  2. a refresh whose reload returned early (no connection yet, no folder) left the spinner up for good, and a spinning
 *     pull refuses every new pull.
 * Gesture: a pull starts only from a gesture that is still at the top of the list when it crosses the touch slop, going
 * down and clearly more down than sideways, so it never takes over a list scroll (once the ListView starts scrolling it
 * keeps the gesture: requestDisallowInterceptTouchEvent) and never a sideways swipe; a second finger or a release short of
 * the trigger settles without refreshing.
 */
object PullRules {
    /** Finger travel counts half (rubber band). */
    const val RESIST = 0.5f
    /** The disc's travel cap, in triggers. */
    const val MAX_TRIGGERS = 1.6f
    /** Down must beat sideways by this factor. */
    const val VERTICAL_BIAS = 1.5f

    /** Does this MOVE take the gesture as a pull? dy > 0 = down. */
    fun starts(dy: Float, dx: Float, slop: Int, atTop: Boolean, enabled: Boolean, refreshing: Boolean, pointers: Int = 1): Boolean =
        enabled && !refreshing && pointers == 1 && atTop && dy > slop && dy > Math.abs(dx) * VERTICAL_BIAS

    /**
     * 1.2.38 C73-B (fix100 item 4, test phone 1.2.37 P2: 3 pulls with the filter keyboard up gave no listing; keyboard down, one
     * did). The desk can't show why (no IME at the desk; the code read finds no keyboard-dependent branch), so a vertical
     * drag past the slop that does NOT start a pull now logs why, once per gesture (`pull: declined why=…`, ConsoluFiles),
     * and a start / release logs too — the next phone round proves the cause. null = no line (not a pull-shaped drag, or it
     * starts). Order: the first failing condition.
     */
    fun declined(dy: Float, dx: Float, slop: Int, atTop: Boolean, enabled: Boolean, refreshing: Boolean, pointers: Int = 1): String? {
        if (!(dy > slop && dy > Math.abs(dx) * VERTICAL_BIAS)) return null
        return when {
            !enabled -> "disabled"
            refreshing -> "refreshing"
            pointers != 1 -> "pointers"
            !atTop -> "notTop"
            else -> null
        }
    }
    /** The disc's travel for a finger [dy] below where the pull started. */
    fun travel(dy: Float, trigger: Float): Float = (dy * RESIST).coerceIn(0f, trigger * MAX_TRIGGERS)

    fun armed(travel: Float, trigger: Float): Boolean = trigger > 0f && travel >= trigger

    enum class Release { REFRESH, SETTLE }

    /** Lifting the finger refreshes only when armed; a cancel (or a second finger) always settles. */
    fun release(armed: Boolean, up: Boolean, pointers: Int = 1): Release =
        if (armed && up && pointers <= 1) Release.REFRESH else Release.SETTLE

    /** FilesActivity's load states, mirrored (FilesActivity.Load is private). */
    enum class Load { IDLE, LOADING, OK, ERROR }

    /**
     * Can the state card (empty folder, no match, only hidden, listing error) be pulled? Only with an open connection and
     * a listing that has finished (OK or ERROR): while it loads the card is a spinner, and ENDED / FAILED / LOST cards have
     * their own buttons and nothing to re-list.
     */
    fun statePullable(open: Boolean, load: Load): Boolean =
        open && (load == Load.OK || load == Load.ERROR)

    /**
     * 1.2.39 C74-B (fix101 item 1, test phone 1.2.38 P2k: the 「Nothing matches」 card after a D1 drop gave no pull line at all, keyboard
     * up or down, while the list pull right after worked). A filter that matches nothing hides rows that ARE listed, so the
     * card can always be pulled on an open connection — even while [Load] is not OK / ERROR (a reload that a reconnect
     * started and parked as IDLE, or one still LOADING with the old rows kept): the pull re-lists, the filter text stays.
     */
    fun filterPullable(open: Boolean, listEmpty: Boolean, shownEmpty: Boolean): Boolean =
        open && !listEmpty && shownEmpty

    /**
     * 1.2.39 C74-B (fix101 item 1): why the card's PullRefresh did NOT claim an ACTION_DOWN. Unclaimed, Android sends it no
     * MOVE, so before 1.2.39 a disabled card logged nothing at all (P2k); now the DOWN itself says why (same `pull: declined`
     * line, once per gesture). null = it claims.
     */
    fun downDeclined(enabled: Boolean, refreshing: Boolean): String? = when {
        !enabled -> "disabled"
        refreshing -> "refreshing"
        else -> null
    }

    /**
     * While a pull on the state card refreshes an empty listing, keep the card as it is instead of swapping it for the
     * loading spinner (two spinners, a jump); the result replaces it.
     */
    fun keepCard(pullRefreshing: Boolean, load: Load, listEmpty: Boolean): Boolean =
        pullRefreshing && load == Load.LOADING && listEmpty

    /**
     * 1.2.32 C67-B2 (rev-vc79 SHOULD-1): the same, and only while the connection is still OPEN (and the session alive). When
     * it drops (LOST / OPENING / ENDED / FAILED) mid re-list the card must give way to the lost / "Back to Hosts" card at
     * once, with no spinner (FilesActivity.onConn calls pullDone when the phase leaves OPEN).
     */
    fun keepCard(pullRefreshing: Boolean, load: Load, listEmpty: Boolean, open: Boolean): Boolean =
        open && keepCard(pullRefreshing, load, listEmpty)

    /** 1.2.32 C67-B2 (rev-vc79 SHOULD-1): a phase that isn't OPEN ends any pull's spinner (no listing will finish it). */
    fun stopOnPhase(spinning: Boolean, open: Boolean): Boolean = spinning && !open

    /**
     * 1.2.32 C67-B2 (rev-vc79 MUST-1): does PullRefresh claim an ACTION_DOWN that no child took (the state card has no
     * clickable view outside its buttons)? Android sends the rest of a gesture only to the view that consumed its DOWN, so
     * without this no MOVE ever reaches the pull. Only when a pull could start (enabled, not refreshing); the list path
     * never asks (the ListView consumes DOWN).
     */
    fun claimDown(enabled: Boolean, refreshing: Boolean): Boolean = enabled && !refreshing

    /**
     * 1.2.32 C67-B2 (rev-vc79 NIT-1): which pointer index the pull follows after ACTION_POINTER_DOWN / ACTION_POINTER_UP
     * (the gesture is re-based on it). [active] = the followed finger's index now (−1 unknown), [up] = the index of the
     * finger lifting (−1 for a POINTER_DOWN), [count] = pointers in the event (the lifting one included). −1 = none.
     */
    fun track(active: Int, up: Int, count: Int): Int {
        if (count <= 0) return -1
        if (active in 0 until count && active != up) return active
        for (k in 0 until count) if (k != up) return k
        return -1
    }

    /** Did [reload] start a listing? If not, the refresh it came from is over: the spinner must stop. */
    fun endsAtOnce(hasConn: Boolean, hasPath: Boolean, hasClient: Boolean): Boolean = !hasConn || !hasPath || !hasClient
}
