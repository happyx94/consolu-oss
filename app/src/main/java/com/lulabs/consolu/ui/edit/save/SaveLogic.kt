package com.lulabs.consolu.ui.edit.save

import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.ConflictKind
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.ValidatorSpec
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import java.io.IOException

/*
 * Consolu 0.3 "Edit" (lane saveux03): pure rules behind the conflict sheet (S8), the in-place restore + re-check after a
 * failed post-save check (S5/S6) and the backup "Same as now" pre-filter (S10). The I/O itself is SaveEngine's own
 * (SaveEngine.check / readBackup / restore, added in vc17 so there is one source of truth). No android.* here:
 * tools/saveux03_test.sh runs these on a plain JVM against the real SaveEngine and the edit suite's fake server.
 */

/** S8: why SaveEngine blocked a save as [com.lulabs.consolu.core.edit.Block.CONFLICT]. */
internal enum class ConflictReason { CHANGED, APPEARED, REMOVED, REPLACED_BY_LINK, NOT_A_FILE, LINK_MOVED, OWNER_MODE }

internal object ConflictRules {
    /** SaveEngine.driftSince: a file ⇄ non-file swap that isn't a link (theirs = the new file's bytes, or null). */
    const val REPLACED_WHILE_SAVING = "The file was replaced on the server while saving."

    /**
     * Fallback only: SaveEngine's sentences for a conflict (save(): the CONFLICT step; driftSince(): the WRITE step),
     * for a Blocked result without [com.lulabs.consolu.core.edit.SaveResult.Blocked.conflict]. saveux03_test produces
     * every one on the real engine and checks that the sentence and the kind agree.
     */
    val MESSAGES: Map<String, ConflictReason> = linkedMapOf(
        "The file was replaced by a link since you opened it." to ConflictReason.REPLACED_BY_LINK,
        "The file was replaced by something that isn't a regular file." to ConflictReason.NOT_A_FILE,
        "The file is no longer on the server." to ConflictReason.REMOVED,
        "The link now points somewhere else." to ConflictReason.LINK_MOVED,
        "Changed on the server since you opened it." to ConflictReason.CHANGED,
        "The file was removed from the server while saving." to ConflictReason.REMOVED,
        "A file appeared at this path on the server while saving." to ConflictReason.APPEARED,
        "The file was replaced by a link while saving." to ConflictReason.REPLACED_BY_LINK,
        "The file's owner or permissions changed on the server while saving." to ConflictReason.OWNER_MODE,
        "The file changed on the server while saving." to ConflictReason.CHANGED,
    )

    /** The reason for a Blocked(CONFLICT) result: the engine's [kind] (vc17); else the sentence; else gone / changed. */
    fun reason(kind: ConflictKind?, message: String?, theirs: ByteArray?): ConflictReason =
        kind?.let { ConflictReason.valueOf(it.name) } ?: reason(message, theirs)

    /** The sentence fallback (results from before ConflictKind existed). */
    fun reason(message: String?, theirs: ByteArray?): ConflictReason {
        val m = message?.trim()
        if (m == REPLACED_WHILE_SAVING) return if (theirs != null) ConflictReason.CHANGED else ConflictReason.NOT_A_FILE
        return MESSAGES[m] ?: if (theirs == null) ConflictReason.REMOVED else ConflictReason.CHANGED
    }

    /**
     * What the conflict sheet offers. [view] = "View changes" (the server copy is in memory); [overwrite] = force save
     * over the server's copy; [saveAgain] = force save to re-create a removed file; [saveOwner] = a normal save again
     * (only the owner/mode changed: the text on the server is still what was opened); [reload] = discard and load the
     * server's copy. Links and non-files get none of the write actions: uploadNoFollow refuses a link that wasn't there
     * at open time (secfix03 MUST-1), a forced save after the link moved would write the OLD target, and reloading would
     * open whatever the new link points to — so those cases send the user back to the editor (text kept).
     */
    class Plan(val reason: ConflictReason, val view: Boolean = false, val overwrite: Boolean = false, val saveAgain: Boolean = false,
               val saveOwner: Boolean = false, val reload: Boolean = false) {
        val writes: Boolean get() = overwrite || saveAgain || saveOwner
        override fun toString() = "Plan($reason view=$view overwrite=$overwrite saveAgain=$saveAgain saveOwner=$saveOwner reload=$reload)"
    }

    fun plan(reason: ConflictReason, theirs: ByteArray?, openedBytes: ByteArray): Plan {
        // owner/mode drift with different (or unknown) bytes is a content change as far as the user is concerned
        val r = if (reason == ConflictReason.OWNER_MODE && (theirs == null || !theirs.contentEquals(openedBytes))) ConflictReason.CHANGED else reason
        return when (r) {
            ConflictReason.CHANGED, ConflictReason.APPEARED -> Plan(r, view = theirs != null, overwrite = true, reload = true)
            ConflictReason.REMOVED -> Plan(r, saveAgain = true)
            ConflictReason.OWNER_MODE -> Plan(r, saveOwner = true)
            ConflictReason.REPLACED_BY_LINK, ConflictReason.NOT_A_FILE, ConflictReason.LINK_MOVED -> Plan(r)
        }
    }
}

internal object RestoreRules {
    /**
     * S6: the restore failed because the connection dropped (or there was none). The upload may or may not have landed
     * (SaveEngine.restore stats the file after the rename), so the UI says "check Backups", never "unchanged". Any other
     * failure happens before the atomic rename (chain checks, read, backup of the current file, upload), so the file on
     * the server is still the version it had.
     */
    fun lost(t: Throwable): Boolean = when (t) {
        is FsException -> t.error == FsError.CONNECTION_LOST || t.error == FsError.CANCELLED
        is IOException -> true // HubExec / EditSession.engine: "Not connected"
        else -> false
    }
}

/** S5: which checks run again after "Restore previous" (SaveEngine.check runs them) and which step the sheet shows. */
internal object Recheck {
    fun specs(all: List<ValidatorSpec>): List<ValidatorSpec> = all.filter { it.mode == CheckMode.POST_SAVE }

    /** The row the re-check shows: the first FAILED step, else the first OK, else the first one (NOT_AVAILABLE). */
    fun verdict(steps: List<Step>): Step? =
        steps.firstOrNull { it.status == StepStatus.FAILED } ?: steps.firstOrNull { it.status == StepStatus.OK } ?: steps.firstOrNull()
}

/**
 * S10: "Same as now" reads only backups the same size as the current version (BackupInfo.size), within a total budget;
 * SaveEngine.readBackup reads them with restore's gates. [unreadable] = a read failure that only hides the extra
 * (anything but the connection dropping).
 */
internal object BackupRead {
    /** "Same as now" candidates: same size as the current baseline (BackupInfo.size), within a total read budget. */
    fun sameCandidates(sizes: List<Pair<String, Long>>, current: Int, budget: Long = 2L shl 20): List<String> {
        var left = budget
        val out = ArrayList<String>()
        for ((p, s) in sizes) {
            if (s != current.toLong()) continue
            if (s > left) break
            left -= s; out += p
        }
        return out
    }

    fun unreadable(t: Throwable): Boolean = when (t) {
        is FsException -> t.error != FsError.CONNECTION_LOST && t.error != FsError.CANCELLED
        is IllegalArgumentException -> true
        is IOException -> false
        else -> true
    }
}
