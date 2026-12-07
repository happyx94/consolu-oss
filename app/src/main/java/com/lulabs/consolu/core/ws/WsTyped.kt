package com.lulabs.consolu.core.ws

/*
 * Consolu 0.5 — typed, never run (W-5; WORKSPACE_CONTRACT §2 rev 2). One-line text that WorkspaceEntry.typeInTerminal
 * inserts at the terminal prompt WITHOUT Enter, so the user reads it and decides. Quoted with [WsQuote.q] for the user's
 * interactive shell (fish/csh-safe), validated like the §3 arguments; null when the name fails validation. These strings are
 * NEVER passed to exec/openRaw: the allow-list test asserts no WsCommand contains them. Pure JVM. Lane ws-core05.
 */
object WsTyped {
    /** `sudo systemctl restart -- '<unit>'`, or null when [unit] isn't a valid unit name (W-2). */
    fun restartUnit(unit: String): String? {
        if (!WsArgs.isUnit(unit)) return null
        return "sudo systemctl restart -- " + WsQuote.q(unit)
    }

    /** `docker restart -- '<name>'`, or null when [name] isn't a valid container name (W-2). */
    fun restartContainer(name: String): String? {
        if (!WsArgs.isContainer(name)) return null
        return "docker restart -- " + WsQuote.q(name)
    }

    /**
     * `git config --global --add safe.directory '<dir>'`, or null when [dir] isn't an absolute path that passes
     * [WsQuote.checkArg] (git's own "dubious ownership" message always names an absolute path; an absolute path also can
     * never be read as an option, since `git config` has no `--` before a value). Also null for "/" alone and for any value
     * git ≥ 2.46 reads as a wildcard (`*`, or a path whose last component is a lone star = "trust everything under this
     * folder"): a hostile folder literally named `*` must never turn into a blanket trust line. (No slash-star pair may
     * appear in this comment: Kotlin block comments nest, so one would open an inner comment.)
     */
    fun gitSafeDirectory(dir: String): String? {
        if (!dir.startsWith("/") || dir.trimEnd('/').isEmpty()) return null
        if (dir == "*" || dir.endsWith("/*")) return null
        try { WsQuote.checkArg(dir, "path") } catch (e: WsArgError) { return null }
        return "git config --global --add safe.directory " + WsQuote.q(dir)
    }
}

/** Per-kind argument checks (W-2). Every builder calls these before quoting; failures throw [WsArgError]. */
object WsArgs {
    private val UNIT = Regex("^[A-Za-z0-9@._:\\\\-]{1,256}$")
    private val CONTAINER = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$")
    private val COMMIT = Regex("^[0-9a-f]{7,64}$")

    fun isUnit(s: String): Boolean = UNIT.matches(s) && !s.startsWith("-")
    fun isContainer(s: String): Boolean = CONTAINER.matches(s)
    fun isCommit(s: String): Boolean = COMMIT.matches(s)

    fun unit(s: String): String { if (!isUnit(s)) throw WsArgError("unit", "not a systemd unit name"); return s }
    fun container(s: String): String { if (!isContainer(s)) throw WsArgError("container", "not a container name"); return s }
    fun commit(s: String): String { if (!isCommit(s)) throw WsArgError("commit", "not a commit id"); return s }

    /** A server path: [WsQuote.checkArg] rules. */
    fun path(s: String, what: String = "path"): String = WsQuote.checkArg(s, what)

    /** A count in [min]..[max]. */
    fun count(n: Int, min: Int, max: Int, what: String): Int {
        if (n < min || n > max) throw WsArgError(what, "$what must be $min..$max")
        return n
    }
}
