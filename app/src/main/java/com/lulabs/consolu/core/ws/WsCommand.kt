package com.lulabs.consolu.core.ws

/*
 * Consolu 0.5 "Workspace" — core/ws (lane ws-core05). Pure Kotlin/JVM: no android.* import anywhere under core/ws.
 *
 * Every Glance / find / git / log command the app runs is built here from fixed templates (WORKSPACE_CONTRACT W-2).
 * The only user- or server-supplied parts (a path, the find pattern, an include glob, a unit name, a container name, a
 * commit id, a line count) are validated by [WsQuote.checkArg] (+ the per-kind checks of each builder) and inserted only
 * through [WsQuote.q]. The finished one-line POSIX script goes through [WsQuote.wrap] (`sh -c '<script>'`), so bash, sh,
 * zsh, fish and csh login shells all hand the same script to /bin/sh.
 */

/** One server command, ready for SshConnection.exec / RawChannelRequest.Exec. [display] = a short safe label for logs/UI. */
class WsCommand(val command: String, val timeoutMs: Long, val maxOutputBytes: Int, val display: String) {
    override fun toString() = "WsCommand($display)"
}

/** A user/server-supplied argument was refused before any command was built (NUL/CR/LF, too long, bad shape). */
class WsArgError(val what: String, message: String) : IllegalArgumentException(message)

object WsQuote {
    /** Longest argument (UTF-8 bytes) any builder accepts: PATH_MAX of the usual Linux file systems. */
    const val MAX_ARG_BYTES = 4096

    /**
     * fish/csh-safe single quoting (= core/sftp SftpPaths.shellQuote): ' → '\'' , \ → '\\' , ! → '\!' ; everything
     * else (spaces, $, backticks, ", ;, |, &, 中文, emoji) stays inside the single quotes.
     */
    fun q(arg: String): String {
        val b = StringBuilder(arg.length + 2).append('\'')
        for (c in arg) when (c) {
            '\'' -> b.append("'\\''")
            '\\' -> b.append("'\\\\'")
            '!' -> b.append("'\\!'")
            else -> b.append(c)
        }
        return b.append('\'').toString()
    }

    /** `sh -c '<script>'` / `sudo -n sh -c '<script>'` (same as core/edit Validators.wrap, D-8). One line only. */
    fun wrap(script: String, sudo: Boolean = false): String {
        if (script.indexOf('\n') >= 0 || script.indexOf('\r') >= 0 || script.indexOf('\u0000') >= 0)
            throw WsArgError("script", "scripts are one line (csh can't take a quoted newline)")
        return (if (sudo) "sudo -n sh -c " else "sh -c ") + q(script)
    }

    /**
     * Throws [WsArgError] when [arg] holds NUL, CR or LF, is empty, holds bytes that aren't UTF-8 (SftpPaths surrogate
     * escapes U+DC80..U+DCFF) or lone surrogates, or is longer than [MAX_ARG_BYTES] UTF-8 bytes. Returns [arg] unchanged.
     * [what] names the argument kind in the message ("path", "pattern", "glob", "unit", "container", "commit", …).
     */
    fun checkArg(arg: String, what: String): String {
        if (arg.isEmpty()) throw WsArgError(what, "$what is empty")
        var bytes = 0
        var i = 0
        while (i < arg.length) {
            val c = arg[i]
            when {
                c == '\u0000' -> throw WsArgError(what, "$what has a NUL character")
                c == '\n' || c == '\r' -> throw WsArgError(what, "$what has a line break")
                c in '\uDC80'..'\uDCFF' && !(i > 0 && Character.isHighSurrogate(arg[i - 1])) ->
                    throw WsArgError(what, "$what has bytes that aren't UTF-8")
                Character.isHighSurrogate(c) -> {
                    if (i + 1 >= arg.length || !Character.isLowSurrogate(arg[i + 1])) throw WsArgError(what, "$what has a broken character")
                    bytes += 4; i += 2; continue
                }
                Character.isLowSurrogate(c) -> throw WsArgError(what, "$what has a broken character")
                c.code < 0x80 -> bytes += 1
                c.code < 0x800 -> bytes += 2
                else -> bytes += 3
            }
            i++
        }
        if (bytes > MAX_ARG_BYTES) throw WsArgError(what, "$what is longer than $MAX_ARG_BYTES bytes")
        return arg
    }
}
