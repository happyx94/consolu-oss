package com.lulabs.consolu.ui.files

/**
 * 1.2.18 C52-B (rev-vc64 NIT-2 + the 1.2.17 fix78e open item): which per-host Files settings (`host.<id>` in
 * "consolu_files") may be written, and which are orphans. Pure JVM (no android.*), pinned by Fix80Test.
 *
 *  - [maySave]: a Files screen left open for a host that was deleted wrote `host.<id>` back through persistLast() on its
 *    next onPause after the Undo window had ended (FilesHub.forgetPrefs already ran). A write now goes through only for a
 *    saved host, a host still in its Undo window ([held] = HostGoneGuard.isHeld: Undo brings its settings back), or a
 *    quick connect's own host ([quick] = HostGoneGuard.isQuick, C52-B2: a host ConnectFlow.quickConnect marked, not any id
 *    that starts with "quick-" — such an id can be a SAVED host, and once deleted it is refused like any other).
 *    [known] null = the hosts file couldn't be read reliably (damaged and set aside, or written by a newer version;
 *    RecentStore.knownHostIds): nothing is refused.
 *  - [orphanIds]: the startup sweep (FilesHub.sweepOrphans, once per process) for a process killed inside a delete's Undo
 *    window and for keys written by 1.2.17 or older after a delete. Same rule as RecentRules.orphans: never a "quick-" key,
 *    never a held host. Nothing at all unless [maySweep] (C52-B2, rev-vc65 NIT-2): a hosts file that was damaged is set
 *    aside as `hosts.json.corrupt-<millis>` and the NEXT process sees no file → an empty list, which must not read as "every
 *    host is gone". So no sweep while the list is null or empty, while a set-aside copy exists, or unless the hosts file
 *    was a clean read.
 */
object FilesPrefsRules {
    /** = FilesHub.prefsKey's prefix. */
    const val KEY_PREFIX = "host."
    /** = SessionCardRules / RecentRules / SessionRegistry QUICK_PREFIX (not imported: this file stays pure). */
    const val QUICK_PREFIX = "quick-"
    /** = data/StoreBase JsonListStore's set-aside suffix (`<name>.corrupt-<millis>`). */
    const val CORRUPT_INFIX = ".corrupt-"

    fun maySave(hostId: String, known: Set<String>?, held: (String) -> Boolean, quick: (String) -> Boolean): Boolean =
        known == null || quick(hostId) || hostId in known || held(hostId)

    /** C52-B2: true when [names] (the hosts file's folder listing) has a set-aside copy of [hostsFileName]. */
    fun hasSetAside(names: Collection<String>, hostsFileName: String): Boolean =
        names.any { it.startsWith(hostsFileName + CORRUPT_INFIX) }

    /** C52-B2 (rev-vc65 NIT-2): the startup sweep may run at all. */
    fun maySweep(known: Set<String>?, setAside: Boolean, cleanRead: Boolean): Boolean =
        known != null && known.isNotEmpty() && !setAside && cleanRead

    /**
     * The host ids of the `host.<id>` keys in [keys] that are orphans (keys of any other shape are never touched).
     * [setAside] / [cleanRead] default to "no set-aside copy, clean read"; FilesHub.sweepOrphans always passes both.
     */
    fun orphanIds(keys: Collection<String>, known: Set<String>?, held: (String) -> Boolean,
                  setAside: Boolean = false, cleanRead: Boolean = true): List<String> {
        if (known == null || !maySweep(known, setAside, cleanRead)) return emptyList()
        return keys.asSequence()
            .filter { it.startsWith(KEY_PREFIX) && it.length > KEY_PREFIX.length }
            .map { it.substring(KEY_PREFIX.length) }
            .filter { !it.startsWith(QUICK_PREFIX) && it !in known && !held(it) }
            .distinct().toList()
    }
}
