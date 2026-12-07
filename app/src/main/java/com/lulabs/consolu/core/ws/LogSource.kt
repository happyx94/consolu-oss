package com.lulabs.consolu.core.ws

/*
 * Consolu 0.5 "Workspace" — seam file written by C10 (WORKSPACE_CONTRACT §2/§8). Owner from now on: lane ws-core05, which
 * keeps these names byte-compatible (ui/logs/LogLauncher and the Glance/Files callers compile against them). Pure JVM.
 */

/** Where the log viewer reads from (W-8). Every value is validated by the core/ws builders before it reaches a command. */
sealed class LogSource {
    /** A file on the server; [sudo] = "Read with sudo" (W-3: sudo -n, only when the login user can't read it). */
    data class File(val path: String, val sudo: Boolean = false) : LogSource()

    /** The systemd journal, optionally one unit (`journalctl -u <unit>`). */
    data class Journal(val unit: String?) : LogSource()

    /** A container's output (`docker logs`). */
    data class Docker(val container: String) : LogSource()
}
