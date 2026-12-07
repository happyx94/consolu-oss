package com.lulabs.consolu.service

/**
 * Consolu 1.2.25 C60-B (fix88 item 1, phone report 1.2.24 row 7): turning Consolu's notification permission Off in
 * Android's Settings ends the process (Android kills an app when a runtime permission is revoked; POST_NOTIFICATIONS on
 * API 33+), and every live session with it. That kill can't be prevented. What Consolu can do: remember which hosts had a
 * live session (host ids only — never a name, address, path or text), and on the next start say what happened and offer
 * Reconnect. Pure Kotlin (no android imports; JVM-tested by tools/fix88_test.sh). The Android side lives in
 * SessionManager (marker writes + the start check) and ui/common/ExitNoteUi (the note).
 *
 *  - [encode] / [decode]: the marker, written whenever the set of hosts with a live session changes and removed when it
 *    becomes empty, so a clean end (Disconnect, last session closed or failed) leaves nothing behind.
 *  - [decide]: on the first start of a new process, the marker + the newest process-exit record Android kept
 *    (ActivityManager.getHistoricalProcessExitReasons, API 30+) → which note, if any. The reason is only NAMED when
 *    Android's record says it: REASON_PERMISSION_CHANGE (8) → [Kind.PERMISSION]. Any other recorded reason, a record
 *    older than the marker, or no record at all → [Kind.OTHER], whose text names no reason. The user's own stop
 *    (REASON_USER_REQUESTED 10 = Force stop / "Stop" in the task manager, REASON_USER_STOPPED 11) → no note.
 *  - A note whose end is older than [MAX_AGE_MS] (or from the future) is stale: no note. The end's time is the exit
 *    record's timestamp when Android kept one (1.2.25 C60-B2, rev-vc72 N8), else the marker's last write.
 *  - Unsaved editor text is not part of this: the editor already keeps it as an encrypted draft (every 5 s while typing and
 *    at once when the screen stops — before Settings is even in front) and offers it when the file is opened again.
 */
object ExitNote {
    const val VERSION = "v1"
    /** 1.2.26 C61-B (fix89 BUG-A): v2 adds the notification grant at the marker's write (v1 markers still decode). */
    const val VERSION2 = "v2"
    /** An end older than this is not raised (e.g. a phone that sat off for days); see [decide] for which time counts. */
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    /** 1.2.26 C61-B (rev-vc72b NIT-2): a marker older than this is never paired with an exit record (any process). */
    const val MAX_MARKER_AGE_MS = 3L * 24 * 60 * 60 * 1000
    /** 1.2.26 C61-B (rev-vc72b NIT-3): the live set may be empty this long (a full drop + reconnect) and keep its since. */
    const val SINCE_GAP_MS = 5L * 60 * 1000
    /** How many exit records [decide] looks at (rev-vc72b NIT-2: the oldest one after the marker = the marker's process). */
    const val MAX_EXITS = 5
    /** Clock slack between the marker write and the exit record (both System.currentTimeMillis-based). */
    const val SLACK_MS = 2_000L

    // ApplicationExitInfo.REASON_* (API 30+); the values are fixed by the platform.
    const val REASON_UNKNOWN = 0
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_OTHER = 13

    /**
     * [savedAt] = the marker's last write (the live set changed); [since] = when the live set last went from empty to
     * non-empty (1.2.25 C60-B2, rev-vc72 N9: the note counts only drafts written since then). Old 3-field markers
     * decode with since = savedAt. [notif] (1.2.26, v2) = POST_NOTIFICATIONS granted at the write: true / false, null =
     * unknown (a v1 marker, or a phone where it isn't a runtime permission).
     */
    data class Marker @JvmOverloads constructor(val savedAt: Long, val hostIds: List<String>, val since: Long = savedAt,
                                                val notif: Boolean? = null)

    /**
     * One exit record as Android kept it: its reason code, when it happened (ms since the epoch) and (1.2.26) whether its
     * description mentions a permission (One UI: 「PermissionHelper」) — a flag only, the text itself is never kept.
     * 1.2.26 C61-B2 (rev-vc73 NIT-3): [hasDescription] = Android kept a non-blank description (again only a flag).
     */
    data class Exit @JvmOverloads constructor(val reason: Int, val timestamp: Long, val permissionWording: Boolean = false,
                                              val hasDescription: Boolean = false)

    enum class Kind { PERMISSION, OTHER }

    /** [since] = the marker's since (0 = unknown): drafts last written before it are not this end's text. */
    data class Note @JvmOverloads constructor(val kind: Kind, val hostIds: List<String>, val reason: String, val since: Long = 0L)

    /** Host ids are Consolu's own ids; anything with a line break or a separator is dropped (never written). */
    private fun okId(id: String): Boolean = id.isNotEmpty() && id.length <= 128 && id.none { it == '\n' || it == '\r' || it == '|' }

    /** 1.2.26: an exit description that names a permission (the flag [Exit.permissionWording]); null / blank = false. */
    fun mentionsPermission(description: String?): Boolean {
        val d = description?.lowercase() ?: return false
        return d.contains("permissionhelper") || d.contains("permission")
    }

    /**
     * `v1|<savedAt>|<since>|<ids, one per line>` (notif unknown) or, 1.2.26, `v2|<savedAt>|<since>|<1|0>|<ids>`; null when
     * no usable id (the marker is removed, not written empty).
     */
    @JvmOverloads
    fun encode(savedAt: Long, hostIds: List<String>, since: Long = savedAt, notif: Boolean? = null): String? {
        val ids = hostIds.filter { okId(it) }.distinct()
        if (ids.isEmpty()) return null
        if (notif == null) return VERSION + "|" + savedAt + "|" + since + "|" + ids.joinToString("\n")
        return VERSION2 + "|" + savedAt + "|" + since + "|" + (if (notif) "1" else "0") + "|" + ids.joinToString("\n")
    }

    fun decode(s: String?): Marker? {
        if (s.isNullOrEmpty()) return null
        if (s.startsWith("$VERSION2|")) {
            val p = s.split("|", limit = 5)
            if (p.size != 5) return null
            val at = p[1].toLongOrNull() ?: return null
            val since = p[2].toLongOrNull() ?: return null
            val notif = when (p[3]) { "1" -> true; "0" -> false; else -> return null }
            val ids = p[4].split("\n").filter { okId(it) }.distinct()
            return if (ids.isEmpty()) null else Marker(at, ids, since, notif)
        }
        val p = s.split("|", limit = 4)
        if (p.size < 3 || p[0] != VERSION) return null
        val at = p[1].toLongOrNull() ?: return null
        val since = if (p.size == 4) p[2].toLongOrNull() ?: return null else at
        val ids = p[p.size - 1].split("\n").filter { okId(it) }.distinct()
        return if (ids.isEmpty()) null else Marker(at, ids, since)
    }

    /**
     * 1.2.26 C61-B (rev-vc72b NIT-3): the since for a live set that just became non-empty at [now]. [emptyAt] = when the
     * set last became empty (0 = never live in this process). A gap shorter than [SINCE_GAP_MS] (a full drop and its
     * reconnect) keeps [prevSince]; else (or no earlier since) the since is [now].
     */
    fun nextSince(prevSince: Long, emptyAt: Long, now: Long): Long =
        if (prevSince > 0L && emptyAt > 0L && now >= emptyAt && now - emptyAt < SINCE_GAP_MS) prevSince else now

    /** The platform's name for [reason] (for the ConsoluConn line); "code<N>" for one this build doesn't name. */
    fun reasonName(reason: Int): String = when (reason) {
        0 -> "unknown"; 1 -> "exit_self"; 2 -> "signaled"; 3 -> "low_memory"; 4 -> "crash"; 5 -> "crash_native"; 6 -> "anr"
        7 -> "initialization_failure"; 8 -> "permission_change"; 9 -> "excessive_resource_usage"; 10 -> "user_requested"
        11 -> "user_stopped"; 12 -> "dependency_died"; 13 -> "other"; 14 -> "freezer"; 15 -> "package_state_change"
        16 -> "package_updated"
        else -> "code$reason"
    }

    /**
     * [marker] = what the previous process left; [exits] = Android's exit records for this package, newest first (null =
     * not available: API < 30 or the call failed); [now] = System.currentTimeMillis(); [notifNow] (1.2.26) =
     * POST_NOTIFICATIONS granted now (null = unknown). Null = no note.
     *
     * 1.2.26 C61-B:
     *  - rev-vc72b NIT-2: the exit that ended the marker's process is the OLDEST record at or after the marker's write
     *    (up to [MAX_EXITS] are read; a later one belongs to a later process, e.g. one started only for the share
     *    provider), and a marker older than [MAX_MARKER_AGE_MS] is never paired at all.
     *  - BUG-A (test phone, One UI / Android 16): a notification revoke is recorded as REASON_OTHER (ActivityManager
     *    「Killing … PermissionHelper」). It is named [Kind.PERMISSION] only when that can be told honestly: the record is
     *    OTHER (or PERMISSION_CHANGE) AND notifications are denied now AND either the marker saw them granted or (a v1
     *    marker, grant unknown) the record's description names a permission. Anything else stays the neutral note.
     */
    @JvmOverloads
    fun decide(marker: Marker?, exits: List<Exit>?, now: Long, notifNow: Boolean? = null): Note? {
        if (marker == null || marker.hostIds.isEmpty()) return null
        if (marker.savedAt - now > SLACK_MS) return null // a marker from the future: the clock is not trusted
        if (now - marker.savedAt > MAX_MARKER_AGE_MS) return null // rev-vc72b NIT-2: too old to pair with any exit
        val e = exitFor(marker, exits)
        // 1.2.25 C60-B2 (rev-vc72 N8): the 24 h window is measured from the exit record's own time when Android kept one
        // (a session left open for days and then ended still gets its note); without a record, from the marker's write
        val at = e?.timestamp ?: marker.savedAt
        if (now - at > MAX_AGE_MS || at - now > SLACK_MS) return null
        return when {
            e == null -> Note(Kind.OTHER, marker.hostIds, if (exits == null) "unavailable" else "not_recorded", marker.since)
            e.reason == REASON_USER_REQUESTED || e.reason == REASON_USER_STOPPED -> null
            e.reason == REASON_PERMISSION_CHANGE -> Note(Kind.PERMISSION, marker.hostIds, reasonName(e.reason), marker.since)
            notifRevoked(marker, e, notifNow) -> Note(Kind.PERMISSION, marker.hostIds, reasonName(e.reason), marker.since)
            else -> Note(Kind.OTHER, marker.hostIds, reasonName(e.reason), marker.since)
        }
    }

    /** rev-vc72b NIT-2: the oldest record at or after the marker's write (the end of the process that wrote it), or null. */
    fun exitFor(marker: Marker, exits: List<Exit>?): Exit? =
        exits?.take(MAX_EXITS)?.filter { it.timestamp >= marker.savedAt - SLACK_MS }?.minByOrNull { it.timestamp }

    /** BUG-A: the exit was the notification revoke, as far as can be told honestly (see [decide]). */
    fun notifRevoked(marker: Marker, e: Exit, notifNow: Boolean?): Boolean {
        if (e.reason != REASON_OTHER && e.reason != REASON_PERMISSION_CHANGE) return false
        if (notifNow != false) return false // granted now, or unknown: no claim
        return when (marker.notif) {
            // granted at the write, denied now, ended by "other": the revoke — 1.2.26 C61-B2 (rev-vc73 NIT-3): when the
            // record has a description, it must also name a permission (an unrelated OTHER end followed by a revoke while
            // Consolu was already dead must not be blamed on notifications); no description → the grant flip alone
            true -> if (e.hasDescription) e.permissionWording else true
            null -> e.permissionWording // a v1 marker: only with the record's own permission wording
            false -> false // already denied at the write: this end wasn't that revoke
        }
    }

    /**
     * The ConsoluConn line every new process logs once at start (the phone lane captures it):
     * `previous exit reason=<name> sessions=<n> note=<permission|other|none>` (no marker → `sessions=0 note=none`).
     */
    fun logLine(marker: Marker?, exits: List<Exit>?, note: Note?, now: Long): String {
        val e = exits?.firstOrNull()
        val r = when {
            exits == null -> "unavailable"
            e == null -> "none"
            else -> reasonName(e.reason) + " age=" + ((now - e.timestamp).coerceAtLeast(0L) / 1000) + "s"
        }
        val n = when (note?.kind) { Kind.PERMISSION -> "permission"; Kind.OTHER -> "other"; null -> "none" }
        return "previous exit reason=$r sessions=${marker?.hostIds?.size ?: 0} note=$n"
    }

    /**
     * 1.2.26 C61-B (fix89 BUG-A): [logLine] plus ` notif=<then>-><now>` (granted g / denied d / unknown u) and
     * ` desc_perm=<0|1>` (the paired record's description named a permission) — flags only, no text from the record.
     * 1.2.27 C62-B (fix90 item 4): plus ` paired=<reason|none>`, the record [decide] actually judged ([exitFor]: the OLDEST
     * at or after the marker's write). `reason=` is the NEWEST record, which can differ: the 1.2.26 test phone force-stop control
     * logged `reason=other … note=none`, which only the paired record being user_requested / user_stopped (or out of the
     * time window) can give — this field makes that visible on the phone.
     */
    @JvmOverloads
    fun logLine2(marker: Marker?, exits: List<Exit>?, note: Note?, now: Long, notifNow: Boolean? = null): String {
        fun g(b: Boolean?) = when (b) { true -> "g"; false -> "d"; null -> "u" }
        val e = marker?.let { exitFor(it, exits) }
        return logLine(marker, exits, note, now) + " notif=" + g(marker?.notif) + "->" + g(notifNow) +
            " desc_perm=" + (if (e?.permissionWording == true) "1" else "0") +
            " paired=" + (e?.let { reasonName(it.reason) } ?: "none")
    }

    /** Reconnect: the note's hosts that still exist and may connect, in the marker's order. */
    fun reconnectable(note: Note, exists: (String) -> Boolean): List<String> = note.hostIds.filter(exists)
}
