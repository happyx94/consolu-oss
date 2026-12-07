package com.lulabs.consolu.ui.files.model

/*
 * fix19 (RC18-E04): which session an "ended" Files screen moves onto. Pure Kotlin, no android.* (test/jvm/editux03/
 * Fix19Test.kt; also compiled by tools/files_test.sh, which takes every file under ui/files/model/).
 *
 * vc18 emulator: after Reconnect from the editor's ended-session banner (a new session to the same host), the terminal
 * and the editor were on the fresh session but the Files tab kept its 「The session to V17 key ended」 card until the user
 * went Terminal → Files. Files now follows the same signal the terminal does (SessionListener.onSessionsChanged): while
 * its own connection is ENDED, the newest CONNECTED session of the same host is the one to show, in the same folder.
 * It attaches to that live session (no connect of its own). The same session id CONNECTED again (a Retry on the
 * terminal's failed / disconnected card reuses the id) counts too and is preferred.
 */
object FilesFollow {
    /** One session as Files sees it: [connected] = SessionState.CONNECTED. */
    data class S(val id: String, val hostId: String, val connected: Boolean)

    /**
     * @param ended     this screen's connection phase is ENDED
     * @param hostId    this screen's host (null = unknown: never follow)
     * @param currentId this screen's session id
     * @param sessions  every session, oldest first (SessionListener order)
     * @return the session id to show now, or null to stay as is
     */
    fun target(ended: Boolean, hostId: String?, currentId: String, sessions: List<S>): String? {
        if (!ended || hostId == null) return null
        sessions.firstOrNull { it.id == currentId && it.connected && it.hostId == hostId }?.let { return it.id }
        return sessions.lastOrNull { it.hostId == hostId && it.connected && it.id != currentId }?.id
    }

    /** fix20-host (fix19 R-2): this screen's connection phase as the follow rule needs it. */
    enum class Phase { LIVE, ENDED, FAILED }

    /**
     * fix20-host (fix19 R-2): ENDED follows as [target] above. FAILED (Files' own SFTP channel couldn't open on a session
     * that may still be up) follows only onto a DIFFERENT connected session of the same host — never the same id, whose
     * channel just failed (re-attaching would fail again in a loop; that panel keeps its own Try again) — and never
     * when the server refused the sftp subsystem ([noSftp]: every session to that host would refuse it the same way).
     */
    fun target(phase: Phase, hostId: String?, currentId: String, sessions: List<S>, noSftp: Boolean = false): String? = when (phase) {
        Phase.LIVE -> null
        Phase.ENDED -> target(true, hostId, currentId, sessions)
        Phase.FAILED -> if (hostId == null || noSftp) null
            else sessions.lastOrNull { it.hostId == hostId && it.connected && it.id != currentId }?.id
    }

    /**
     * fix20-host (RC19-P01): the editor saved (or restored) [savedPaths] (the opened path and the path it resolves to) on
     * [savedHostId]; a Files screen on the same host showing a folder that holds one of them reloads that folder (keeping
     * its scroll), so the row and its sheet show the new size and time. Paths are absolute ("/etc/x"); "/" holds "/x".
     */
    fun refreshAfterSave(screenHostId: String?, folder: String, savedHostId: String, savedPaths: List<String>): Boolean {
        if (screenHostId == null || screenHostId != savedHostId || folder.isEmpty()) return false
        val f = if (folder.length > 1) folder.trimEnd('/') else folder
        return savedPaths.any { p ->
            val i = p.trimEnd('/').lastIndexOf('/')
            i >= 0 && (if (i == 0) "/" else p.substring(0, i)) == f
        }
    }

    /**
     * At most one follow onto the same session id per [windowMs] (5 s): if attaching to it ended again at once, the screen
     * waits for the next session change instead of re-attaching in a loop. A different id is always allowed.
     */
    class Guard(private val windowMs: Long = 5_000L) {
        private var lastId: String? = null
        private var lastAt = 0L
        fun allow(id: String, nowMs: Long): Boolean {
            if (id == lastId && nowMs - lastAt in 0 until windowMs) return false
            lastId = id; lastAt = nowMs
            return true
        }
    }
}
