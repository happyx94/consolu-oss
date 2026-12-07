package com.lulabs.consolu.ui.edit.drafts

// drafts03 (review-r3 SHOULD-1/2/3): the kept draft's lifetime on the editor screen, as a pure state machine so every
// path is JVM-tested (test/jvm/editux03/DraftFlowTest.kt). EditorActivity keeps one per open file (in its retained
// UiState) and asks it before every draft write, delete and banner.
//
// Rules:
// - A draft from an earlier visit (OFFER) is never removed as a side effect: not by undoing back to the file's text,
//   not by a save of other changes, not by discarding this visit's edits. Only the banner's Discard removes it, or
//   Restore makes it this visit's (LIVE), after which the live rules apply.
// - This visit's draft (LIVE) is removed when the text is the file's again: undone, saved, discarded, reloaded.
// - Nothing is written while an earlier draft is unanswered (OFFER), being read (LOADING) or couldn't be read
//   (UNKNOWN): a write would overwrite it unread. (Keeping both is review-r3 NIT-4, for 0.4.)
// - Restore is offered only over clean text, so it never replaces unsaved edits. With unsaved edits the banner offers
//   Copy all / Discard for the earlier draft instead (WAITING); its Discard lets this visit's edits be kept from then on.

enum class DraftKept {
    /** Not looked for yet (the file isn't open, or not editable). */
    UNCHECKED,
    /** Being read on the drafts thread. */
    LOADING,
    /** No kept draft (none was there, or it was removed). This visit's edits may be written. */
    NONE,
    /** A draft from an earlier visit waits for Restore / Copy all / Discard. */
    OFFER,
    /** This visit's draft: written by this visit, or the restored one. */
    LIVE,
    /** A draft is there but couldn't be read right now: kept, not overwritten, Try again offered. */
    UNKNOWN,
}

enum class DraftBanner {
    HIDDEN,
    /** Clean text, same file as when the draft was kept: Restore / Discard. */
    RESTORE,
    /** Clean text, the file changed on the server since: Copy all / Discard. */
    STALE,
    /** Unsaved edits on screen: Copy all / Discard (never Restore over them). */
    WAITING,
    /** Couldn't be read right now: Try again / Discard. */
    UNAVAILABLE,
}

enum class RootUpgrade {
    /** The file is the same as opened: nothing to do. */
    SAME,
    /** It changed and there's nothing unsaved: show the server's version (as before). */
    RELOAD,
    /** It changed and there are unsaved changes: keep them over the file as first opened; the save's conflict check asks. */
    KEEP_TEXT,
}

/** What a finished load means for the screen. */
enum class DraftNote { NONE, FOUND, REMOVED, UNAVAILABLE }

class DraftFlow {
    var kept: DraftKept = DraftKept.UNCHECKED
        private set
    /** The earlier visit's draft while [kept] == OFFER. */
    var offer: Draft? = null
        private set

    /** Start reading (first open of the file, or Try again). false = nothing to read now. */
    fun startLoad(): Boolean {
        if (kept != DraftKept.UNCHECKED && kept != DraftKept.UNKNOWN) return false
        kept = DraftKept.LOADING
        return true
    }

    fun loaded(r: DraftLoad): DraftNote {
        if (kept != DraftKept.LOADING) return DraftNote.NONE // a late answer (screen moved on): ignored
        return when (r) {
            is DraftLoad.Found -> { kept = DraftKept.OFFER; offer = r.draft; DraftNote.FOUND }
            DraftLoad.None -> { kept = DraftKept.NONE; DraftNote.NONE }
            DraftLoad.Bad -> { kept = DraftKept.NONE; DraftNote.REMOVED }
            DraftLoad.Unavailable -> { kept = DraftKept.UNKNOWN; DraftNote.UNAVAILABLE }
        }
    }

    /** This visit's unsaved text may be written now. */
    val canWrite: Boolean get() = kept == DraftKept.NONE || kept == DraftKept.LIVE

    /** A write was queued (only call when [canWrite]). */
    fun wrote() { if (canWrite) kept = DraftKept.LIVE }

    /**
     * The text is the file's again or this visit's edits are thrown away (undo back, save, backup restore, reload,
     * Discard of this visit's edits). true = remove the draft file (this visit's own); false = an earlier visit's draft
     * (or one not read yet) is kept and still offered.
     */
    fun clean(): Boolean = when (kept) {
        DraftKept.LIVE, DraftKept.NONE -> { kept = DraftKept.NONE; true }
        else -> false
    }

    /** The banner's Discard (an earlier visit's draft, or one that couldn't be read: the user's choice): true = remove the file. */
    fun discardOffer(): Boolean {
        if (kept != DraftKept.OFFER && kept != DraftKept.UNKNOWN) return false
        kept = DraftKept.NONE; offer = null
        return true
    }

    /** Restore: only over clean text and the same file as when the draft was kept. Returns the text to show. */
    fun restore(unsaved: Boolean, openedSha: String): Draft? {
        val d = offer ?: return null
        if (kept != DraftKept.OFFER || unsaved || d.baseSha != openedSha) return null
        kept = DraftKept.LIVE; offer = null
        return d
    }

    /**
     * 1.2.26 C61-B (fix89 item 5, phone report 1.2.25 NIT): Undo of a Restore — the draft is offered again (Restore /
     * Discard), never removed. Only while it is still the restored one ([kept] LIVE) and the text on screen is still
     * exactly the restored text ([unchangedSinceRestore]): edits typed after the Restore are never thrown away.
     */
    fun undoRestore(d: Draft, unchangedSinceRestore: Boolean): Boolean {
        if (kept != DraftKept.LIVE || !unchangedSinceRestore) return false
        kept = DraftKept.OFFER; offer = d
        return true
    }

    fun banner(unsaved: Boolean, openedSha: String): DraftBanner = when {
        kept == DraftKept.UNKNOWN -> DraftBanner.UNAVAILABLE
        kept != DraftKept.OFFER -> DraftBanner.HIDDEN
        unsaved -> DraftBanner.WAITING
        offer?.baseSha == openedSha -> DraftBanner.RESTORE
        else -> DraftBanner.STALE
    }

    companion object {
        /** Edit's switch to the root channel re-read the file: what to do with the screen's text. */
        fun rootUpgrade(openedSha: String, rootSha: String, unsaved: Boolean): RootUpgrade = when {
            openedSha == rootSha -> RootUpgrade.SAME
            unsaved -> RootUpgrade.KEEP_TEXT
            else -> RootUpgrade.RELOAD
        }
    }
}
