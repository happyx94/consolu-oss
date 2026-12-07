package com.lulabs.consolu.ui.files.model

/*
 * Consolu 1.2.38 C73-B (fix100 item 1, phone report 1.2.37 B2): what the Files viewer's failure screen offers. Before,
 * a read that failed (a mode-000 file: 「Couldn't read b.conf: permission denied」) showed only the message, with no way
 * on but ✕, while the editor's 「Couldn't open」 screen offers Open as root (when it would work), Try again and Back to
 * Files. Now the viewer offers the same set, in the same order (the first is the filled one), from these rules.
 * Pure Kotlin (JVM-tested: tools/fix100_test.sh).
 */
object ViewerFail {
    enum class Kind { TOO_BIG, BINARY, DENIED, OTHER }
    enum class Action { OPEN_AS_ROOT, DOWNLOAD, RETRY, BACK_TO_FILES }

    /** The failure's kind: the viewer's own refusals first, then a server "permission denied", else any other error. */
    fun kind(tooBig: Boolean, binary: Boolean, permissionDenied: Boolean): Kind = when {
        tooBig -> Kind.TOO_BIG
        binary -> Kind.BINARY
        permissionDenied -> Kind.DENIED
        else -> Kind.OTHER
    }

    /**
     * Ask the server whether `sudo -n` works ([com.lulabs.consolu.ui.files.FilesHub.probeRoot]) for this failure? Only
     * for a permission-denied read as the login user (browsing as root already is root), as the editor does.
     */
    fun wantsProbe(kind: Kind, asRoot: Boolean): Boolean = kind == Kind.DENIED && !asRoot

    /** Open as root on offer: = the editor's RecentRules.offerRoot (login user, permission denied, probe said yes). */
    fun rootOffer(kind: Kind, asRoot: Boolean, rootProbe: Boolean?): Boolean = wantsProbe(kind, asRoot) && rootProbe == true

    /**
     * The buttons, first = primary. A read that failed: [Open as root], Try again, Back to Files (the editor's set). Too
     * big / binary (not an error, the viewer refuses): Download (the way out the message names), Back to Files — trying
     * again would only refuse again.
     */
    fun actions(kind: Kind, rootOffer: Boolean): List<Action> = when (kind) {
        Kind.TOO_BIG, Kind.BINARY -> listOf(Action.DOWNLOAD, Action.BACK_TO_FILES)
        Kind.DENIED -> (if (rootOffer) listOf(Action.OPEN_AS_ROOT) else emptyList()) + listOf(Action.RETRY, Action.BACK_TO_FILES)
        Kind.OTHER -> listOf(Action.RETRY, Action.BACK_TO_FILES)
    }

    /** The note under a permission-denied message once the probe answered: none (root on offer), no sudo, no answer. */
    enum class Note { NONE, NO_SUDO, NO_ANSWER }

    /** [ok] = probeRoot's answer, [probeNow] = the connection's stored probe (null = never answered: a hung sudo). */
    fun note(kind: Kind, asRoot: Boolean, ok: Boolean, probeNow: Boolean?): Note = when {
        !wantsProbe(kind, asRoot) || ok -> Note.NONE
        probeNow == false -> Note.NO_SUDO
        else -> Note.NO_ANSWER
    }
}
