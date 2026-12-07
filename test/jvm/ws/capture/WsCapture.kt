package com.lulabs.consolu.wstest.capture

import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GlanceCommands
import com.lulabs.consolu.core.ws.LogCommands
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.WsCommand
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * ws-core05 capture tool: runs the REAL core/ws builders' commands on THIS machine (`bash -c <command>`, as sshd runs a
 * user's login shell) against the synthetic fixtures of the QA captures and saves the raw bytes for the parser
 * tests: <out>/<case>.out (stdout bytes), .err (stderr), .rc (exit code or "killed"), .cmd (the command). meta.txt records
 * the fixture root + tool versions. Follow (log) commands run for [FOLLOW_MS] then get killed (exit "killed").
 *   java -cp … com.lulabs.consolu.wstest.capture.WsCapture <fx dir> <out dir> [label]
 * Nothing here touches a server.
 */
object WsCapture {
    private const val FOLLOW_MS = 1500L

    @JvmStatic
    fun main(args: Array<String>) {
        val fx = File(args[0]).canonicalFile
        val out = File(args[1]).also { it.mkdirs() }
        val label = args.getOrElse(2) { "gnu" }
        require(System.getProperty("sun.jnu.encoding").equals("UTF-8", true)) { "run with LC_ALL=C.UTF-8 (sun.jnu.encoding=${System.getProperty("sun.jnu.encoding")}): 中文 args would turn into ??" }
        val f = File(fx, "find").path
        val bins = File(System.getProperty("java.io.tmpdir"), "ws-core05-capture-bin")
        val noRg = makeBin(File(bins, "norg"), listOf("sh", "grep", "timeout", "cat", "head", "tail", "git", "env", "printf"))
        val noGit = makeBin(File(bins, "nogit"), listOf("sh", "grep", "timeout", "cat", "head", "env", "printf"))
        val meta = StringBuilder()
        meta.append("label=").append(label).append('\n')
        meta.append("fx=").append(fx.path).append('\n')
        meta.append("host=").append(sh("hostname")).append('\n')
        for (c in listOf("git --version", "grep --version | head -n 1", "rg --version | head -n 1", "tail --version | head -n 1", "df --version | head -n 1", "uname -sr"))
            meta.append(c.substringBefore(' ')).append('=').append(sh(c)).append('\n')
        File(out, "meta.txt").writeText(meta.toString())

        fun q(root: String, pattern: String, regex: Boolean = false, case: Boolean? = null, word: Boolean = false, glob: String? = null, hidden: Boolean = false) =
            FindQuery(root, pattern, regex, case, word, glob, hidden)

        val cases = ArrayList<Triple<String, WsCommand, String?>>() // name, command, PATH override dir
        cases += Triple("glance-1", GlanceCommands.snapshot(), null)
        cases += Triple("find-rg-literal", FindCommands.search(q(f, "needle")), null)
        cases += Triple("find-rg-hidden", FindCommands.search(q(f, "needle", hidden = true)), null)
        cases += Triple("find-rg-case", FindCommands.search(q(f, "Needle")), null)
        cases += Triple("find-rg-regex-word", FindCommands.search(q(f, "need(le)?", regex = true, word = true)), null)
        cases += Triple("find-rg-glob", FindCommands.search(q(f, "needle", glob = "*.txt", case = true)), null)
        cases += Triple("find-rg-hiddenroot", FindCommands.search(q("$f/.hidden/sub", "needle")), null)
        cases += Triple("find-rg-none", FindCommands.search(q(f, "zzz-no-such-text")), null)
        cases += Triple("find-rg-badroot", FindCommands.search(q("$f/no-such-dir", "needle")), null)
        cases += Triple("find-grep-literal", FindCommands.search(q(f, "needle")), noRg)
        cases += Triple("find-grep-hidden", FindCommands.search(q(f, "needle", hidden = true)), noRg)
        cases += Triple("find-grep-case", FindCommands.search(q(f, "Needle")), noRg)
        cases += Triple("find-grep-regex-word", FindCommands.search(q(f, "need(le)?", regex = true, word = true)), noRg)
        cases += Triple("find-grep-glob", FindCommands.search(q(f, "needle", glob = "*.txt", case = true)), noRg)
        cases += Triple("find-grep-hiddenroot", FindCommands.search(q("$f/.hidden/sub", "needle")), noRg)
        cases += Triple("find-grep-none", FindCommands.search(q(f, "zzz-no-such-text")), noRg)
        cases += Triple("find-grep-badroot", FindCommands.search(q("$f/no-such-dir", "needle")), noRg)
        val dirty = File(fx, "repo-dirty").path
        cases += Triple("git-probe-dirty", GitCommands.probe(dirty), null)
        cases += Triple("git-probe-detached", GitCommands.probe(File(fx, "repo-detached").path), null)
        cases += Triple("git-probe-unborn", GitCommands.probe(File(fx, "repo-unborn").path), null)
        cases += Triple("git-probe-notrepo", GitCommands.probe(File(fx, "logs").path), null)
        cases += Triple("git-probe-missing", GitCommands.probe(File(fx, "no-such-dir").path), null)
        cases += Triple("git-probe-many", GitCommands.probeMany(listOf(dirty, File(fx, "repo-detached").path, File(fx, "logs").path,
            File(fx, "repo-unborn").path, File(fx, "repo-conflict").path)), null)
        cases += Triple("git-probe-nogit", GitCommands.probe(dirty), noGit)
        cases += Triple("git-status-dirty", GitCommands.status(dirty, true), null)
        cases += Triple("git-status-dirty-uno", GitCommands.status(dirty, false), null)
        cases += Triple("git-status-conflict", GitCommands.status(File(fx, "repo-conflict").path, true), null)
        cases += Triple("git-status-notrepo", GitCommands.status(File(fx, "logs").path, true), null)
        cases += Triple("git-diff-unstaged", GitCommands.diff(dirty, "a.txt", false), null)
        cases += Triple("git-diff-staged", GitCommands.diff(dirty, "keep.txt", true), null)
        cases += Triple("git-diff-subdir", GitCommands.diff("$dirty/中文", "中文/檔.txt", false), null)
        cases += Triple("git-untracked", GitCommands.untrackedFile(dirty, "中文/新檔.txt"), null)
        cases += Triple("git-untracked-space", GitCommands.untrackedFile("$dirty/dir with space", "dir with space/u t.txt"), null)
        cases += Triple("git-log", GitCommands.log(dirty, 10), null)
        cases += Triple("git-show", GitCommands.show(dirty, gitHead(dirty)), null)
        val logs = File(fx, "logs").path
        cases += Triple("log-file-app", LogCommands.follow(LogSource.File("$logs/app.log"), 500), null)
        cases += Triple("log-file-crlf", LogCommands.follow(LogSource.File("$logs/crlf.log"), 500), null)
        cases += Triple("log-file-ansi", LogCommands.follow(LogSource.File("$logs/ansi.log"), 500), null)
        cases += Triple("log-file-badutf8", LogCommands.follow(LogSource.File("$logs/badutf8.log"), 500), null)
        cases += Triple("log-file-longline", LogCommands.follow(LogSource.File("$logs/longline.log"), 500), null)
        cases += Triple("log-file-n0", LogCommands.follow(LogSource.File("$logs/app.log"), 0), null)
        cases += Triple("log-file-missing", LogCommands.follow(LogSource.File("$logs/nope.log"), 500), null)
        cases += Triple("log-file-noread", LogCommands.follow(LogSource.File("$logs/noread.log"), 500), null)
        cases += Triple("log-file-isdir", LogCommands.follow(LogSource.File(logs), 500), null)
        cases += Triple("log-journal", LogCommands.follow(LogSource.Journal(null), 100), null)
        cases += Triple("log-docker", LogCommands.follow(LogSource.Docker("no-such-container"), 100), null)

        val summary = StringBuilder()
        for ((name, cmd, path) in cases) {
            val follow = cmd.timeoutMs == 0L
            val r = run(cmd.command, fx, path, if (follow) FOLLOW_MS else maxOf(cmd.timeoutMs, 5_000L), follow)
            File(out, "$name.out").writeBytes(r.out)
            File(out, "$name.err").writeText(r.err)
            File(out, "$name.rc").writeText(r.rc)
            File(out, "$name.cmd").writeText(cmd.command)
            summary.append(String.format("%-24s rc=%-6s out=%7d B err=%5d B %5d ms%s\n", name, r.rc, r.out.size, r.err.length, r.ms,
                if (r.closeMs >= 0) " (ended ${r.closeMs} ms after stdin closed)" else ""))
            if (name == "glance-1") {
                Thread.sleep(1000)
                val r2 = run(GlanceCommands.snapshot().command, fx, null, 10_000, false)
                File(out, "glance-2.out").writeBytes(r2.out); File(out, "glance-2.err").writeText(r2.err); File(out, "glance-2.rc").writeText(r2.rc)
                File(out, "glance-2.cmd").writeText(GlanceCommands.snapshot().command)
                summary.append(String.format("%-24s rc=%-6s out=%7d B err=%5d B %5d ms\n", "glance-2", r2.rc, r2.out.size, r2.err.length, r2.ms))
            }
        }
        File(out, "summary.txt").writeText(summary.toString())
        print(summary)
        bins.deleteRecursively()
    }

    private class R(val out: ByteArray, val err: String, val rc: String, val ms: Long, val closeMs: Long = -1)

    private fun run(command: String, cwd: File, pathDir: String?, ms: Long, follow: Boolean): R {
        val pb = ProcessBuilder("bash", "-c", command).directory(cwd)
        pb.environment()["LC_ALL"] = "C.UTF-8"
        if (pathDir != null) pb.environment()["PATH"] = pathDir
        pb.environment()["HOME"] = File(cwd, "home").path
        // a follow keeps stdin open (like an SSH channel) and is ended the way Consolu ends it: stdin closed → the follow's
        // watcher must end it within 3 s (rc "closed"); only if it doesn't is it killed (rc "killed" = watcher FAIL)
        if (!follow) pb.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        val t0 = System.currentTimeMillis()
        val p = pb.start()
        val outBuf = java.io.ByteArrayOutputStream()
        val errBuf = java.io.ByteArrayOutputStream()
        val t1 = Thread { p.inputStream.copyTo(outBuf) }.also { it.start() }
        val t2 = Thread { p.errorStream.copyTo(errBuf) }.also { it.start() }
        var done = p.waitFor(ms, TimeUnit.MILLISECONDS)
        var rc: String? = null
        var closeMs = -1L
        if (!done && follow) {
            val c0 = System.currentTimeMillis()
            runCatching { p.outputStream.close() }
            if (p.waitFor(3, TimeUnit.SECONDS)) {
                done = true
                closeMs = System.currentTimeMillis() - c0
                rc = "closed"
            }
        }
        if (!done) {
            p.descendants().forEach { it.destroy() }; p.destroy(); p.waitFor(2, TimeUnit.SECONDS)
            p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly()
            rc = "killed"
        } else if (rc == null) rc = p.exitValue().toString()
        t1.join(3000); t2.join(3000)
        return R(outBuf.toByteArray(), errBuf.toString("UTF-8"), rc!!, System.currentTimeMillis() - t0, closeMs)
    }

    private fun sh(c: String): String = try {
        val p = ProcessBuilder("bash", "-c", "$c 2>&1").start()
        val s = p.inputStream.readBytes().toString(Charsets.UTF_8).trim().lineSequence().firstOrNull() ?: ""
        p.waitFor(5, TimeUnit.SECONDS); s
    } catch (e: Exception) { "-" }

    private fun gitHead(dir: String): String =
        ProcessBuilder("git", "-C", dir, "rev-parse", "HEAD").start().inputStream.readBytes().toString(Charsets.UTF_8).trim()

    /** A PATH dir holding only [tools] (symlinks to this machine's binaries), so a case can run "without rg"/"without git". */
    private fun makeBin(dir: File, tools: List<String>): String {
        dir.deleteRecursively(); dir.mkdirs()
        for (t in tools) {
            val real = sh("command -v $t")
            if (real.startsWith("/")) java.nio.file.Files.createSymbolicLink(File(dir, t).toPath(), File(real).toPath())
        }
        return dir.path
    }
}
