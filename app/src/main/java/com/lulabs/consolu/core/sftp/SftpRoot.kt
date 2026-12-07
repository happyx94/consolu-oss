package com.lulabs.consolu.core.sftp

import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest

/*
 * Consolu core/sftp — root browsing (lane sftp-core, Nov 11, 2026). Pure JVM.
 *
 * Root mode runs the server's own sftp-server binary through `sudo -n` on an exec channel (no PTY). `sudo -n` never
 * prompts: it works only with NOPASSWD sudo (or a cached ticket), and the command line never holds a secret.
 * The one exec line (run by `sh -c`, so it works whatever the login shell is):
 *   1. `sudo -n true` → exit 97 with sudo's own complaint (e.g. "sudo: a password is required") and then
 *      "consolu-root: sudo" on stderr when sudo refuses;
 *   2. the first executable of [SERVER_PATHS] → `exec sudo -n <path>`;
 *   3. none found → exit 98 with "consolu-root: no-sftp-server".
 * [start] turns those (and any other early exit) into FsException(ROOT_UNAVAILABLE).
 */
object SftpRoot {
    /** Where distributions put sftp-server: Debian/Ubuntu, Alpine/Arch, RHEL/Fedora/SUSE, others. */
    val SERVER_PATHS = listOf(
        "/usr/lib/openssh/sftp-server",
        "/usr/lib/ssh/sftp-server",
        "/usr/libexec/openssh/sftp-server",
        "/usr/libexec/sftp-server",
    )

    /** Exec this (no PTY) to learn whether "Browse as root" can work: exit 0 = yes. Shows nothing, never prompts. */
    const val PROBE_COMMAND = "sudo -n true"

    const val EXIT_SUDO_REFUSED = 97
    const val EXIT_NO_SERVER = 98
    const val MARK_SUDO = "consolu-root: sudo"
    const val MARK_NO_SERVER = "consolu-root: no-sftp-server"

    /** The exec command line (no secrets; safe to log). */
    fun command(paths: List<String> = SERVER_PATHS): String {
        for (p in paths) require(p.all { it.isLetterOrDigit() || it in "/._-" }) { "unsafe sftp-server path: $p" }
        val script = "sudo -n true || { echo \"$MARK_SUDO\" >&2; exit $EXIT_SUDO_REFUSED; }; " +
            "for p in ${paths.joinToString(" ")}; do if [ -x \"\$p\" ]; then exec sudo -n \"\$p\"; fi; done; " +
            "echo \"$MARK_NO_SERVER\" >&2; exit $EXIT_NO_SERVER"
        return "sh -c " + SftpPaths.shellQuote(script)
    }

    /** What to open on the session (SessionRegistry.openRaw / SshSession.openRaw). */
    fun request(paths: List<String> = SERVER_PATHS): RawChannelRequest.Exec = RawChannelRequest.Exec(command(paths))

    /**
     * Starts the root client on a channel opened with [request]. Throws FsException(ROOT_UNAVAILABLE) with a plain
     * reason when sudo refuses or no sftp-server exists; other failures keep their own error.
     */
    fun start(raw: RawChannel, options: SftpOptions = SftpOptions()): SftpClient {
        val tail = SftpClient.StderrTail(raw.stderr)
        try {
            return SftpClient.startInternal(raw, true, options, tail)
        } catch (e: FsException) {
            val err = tail.text(500)
            val status = waitExit(raw)
            val reason = when {
                MARK_SUDO in err || status == EXIT_SUDO_REFUSED ->
                    "sudo -n was refused: this account needs passwordless sudo to browse as root" +
                        (err.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && MARK_SUDO !in it }
                            ?.let { " (server said: ${it.take(160)})" } ?: "")
                MARK_NO_SERVER in err || status == EXIT_NO_SERVER ->
                    "No sftp-server program found on this server (looked in ${SERVER_PATHS.joinToString(", ")})"
                e.error == FsError.CONNECTION_LOST && status != null ->
                    "Root SFTP ended at once (exit $status)" + (err.lineSequence().firstOrNull { it.isNotBlank() }?.let { ": ${it.take(160)}" } ?: "")
                else -> null
            } ?: throw e
            throw FsException(FsError.ROOT_UNAVAILABLE, null, reason, e)
        }
    }

    private fun waitExit(raw: RawChannel): Int? {
        val end = System.currentTimeMillis() + 1500
        while (raw.exitStatus == null && raw.isOpen && System.currentTimeMillis() < end) Thread.sleep(20)
        return raw.exitStatus
    }
}
