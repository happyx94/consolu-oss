package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.Exec
import com.lulabs.consolu.core.edit.ExecOutcome
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.FsProgress
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.sftp.WriteResult
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * In-memory "server" for SaveEngine unit tests: one node tree shared by a user view and a root view ([FakeFs]), with
 * upload(REPLACE) following the real SftpClient semantics (resolve a symlink to its target and keep the link; replace
 * keeps mode, and keeps uid/gid only when the writer is root or already the owner). A tiny permission model: non-root
 * writers can't write under [FakeServer.rootOnly] prefixes.
 */
class FakeServer(var now: Long = 1_763_000_000L) {
    class Node(var type: EntryType, var bytes: ByteArray = ByteArray(0), var mode: Int, var uid: Int, var gid: Int,
               var mtime: Long, var link: String? = null)

    val nodes = LinkedHashMap<String, Node>()
    val rootOnly = ArrayList<String>()
    /** Every write (upload target after link resolution) in order, for "untouched" assertions. */
    val writes = ArrayList<String>()
    var uploadFailure: ((String) -> FsError?)? = null
    var reads = 0
    /** secfix03: dirs the login user can't create files in (beyond [rootOnly]); FakeExec's `test -w` shim reads it too. */
    var userUnwritableDirs = HashSet<String>()
    /** secfix03: every createExclusive that succeeded, in order (path, uid of the creator). */
    val creates = ArrayList<Pair<String, Int>>()
    /** secfix03: runs right after createExclusive made [path] (the handle is closed) — tests swap the temp here. */
    var afterCreate: ((String) -> Unit)? = null
    /** secfix03: counts uploadNoFollow calls (the editor's WRITE and restore must use it). */
    var noFollowUploads = 0

    init { nodes["/"] = Node(EntryType.DIRECTORY, mode = 0x1ED, uid = 0, gid = 0, mtime = now) }

    fun dir(path: String, mode: Int = 0x1ED, uid: Int = 0, gid: Int = 0) {
        var p = ""
        for (part in path.trim('/').split('/')) {
            p += "/$part"
            if (nodes[p] == null) nodes[p] = Node(EntryType.DIRECTORY, mode = if (p == path) mode else 0x1ED, uid = uid, gid = gid, mtime = now)
        }
        nodes[path]!!.mode = mode; nodes[path]!!.uid = uid; nodes[path]!!.gid = gid
    }

    fun file(path: String, bytes: ByteArray, mode: Int = 0x1A4, uid: Int = 1000, gid: Int = 1000) {
        require(nodes[SftpPaths.parent(path)]?.type == EntryType.DIRECTORY) { "no dir for $path" }
        nodes[path] = Node(EntryType.FILE, bytes, mode, uid, gid, now)
    }

    fun link(path: String, target: String) { nodes[path] = Node(EntryType.SYMLINK, mode = 0x1FF, uid = 1000, gid = 1000, mtime = now, link = target) }

    fun bytes(path: String): ByteArray = nodes[path]!!.bytes
    fun children(dir: String): List<String> = nodes.keys.filter { it != dir && SftpPaths.parent(it) == dir }.map { SftpPaths.name(it) }

    fun resolve(path: String, depth: Int = 0): String {
        if (depth > 20) throw FsException(FsError.FAILURE, path, "Too many links")
        val n = nodes[path] ?: run {
            // resolve a parent link (one level is enough for the tests)
            throw FsException(FsError.NO_SUCH_FILE, path, "No such file: $path")
        }
        if (n.type != EntryType.SYMLINK) return path
        val t = n.link!!
        val abs = if (t.startsWith("/")) t else SftpPaths.join(SftpPaths.parent(path), t)
        return resolve(abs, depth + 1)
    }

    fun entry(path: String, n: Node): RemoteEntry {
        val typeBits = when (n.type) { EntryType.FILE -> 0x8000; EntryType.DIRECTORY -> 0x4000; EntryType.SYMLINK -> 0xA000; else -> 0 }
        return RemoteEntry(name = SftpPaths.name(path), path = path, type = n.type, size = n.bytes.size.toLong(), mtimeSec = n.mtime,
            mode = typeBits or n.mode, uid = n.uid, gid = n.gid, linkTarget = n.link)
    }
}

class FakeFs(val server: FakeServer, val uid: Int, override val isRoot: Boolean, private val homeDir: String) : RemoteFs {
    var closed = false
    var failAll: FsError? = null
    override val extensions: Set<String> = setOf("posix-rename@openssh.com")
    override val isOpen: Boolean get() = !closed
    override fun setOnClosed(listener: ((FsError?) -> Unit)?) {}
    private fun chk() { failAll?.let { throw FsException(it, null, "injected ${it.name}") } }

    override fun home(): String { chk(); return homeDir }
    override fun realpath(path: String): String { chk(); return server.resolve(path) }
    override fun list(path: String, cancel: FsCancel?, onBatch: ((List<RemoteEntry>) -> Unit)?): List<RemoteEntry> {
        chk()
        val n = server.nodes[path] ?: throw FsException(FsError.NO_SUCH_FILE, path, "No such file: $path")
        if (n.type != EntryType.DIRECTORY) throw FsException(FsError.NOT_A_DIRECTORY, path, "Not a folder")
        return server.children(path).map { val p = SftpPaths.join(path, it); server.entry(p, server.nodes[p]!!) }
    }
    override fun stat(path: String): RemoteEntry { chk(); val r = server.resolve(path); return server.entry(r, server.nodes[r]!!).copy(name = SftpPaths.name(path), path = path) }
    override fun lstat(path: String): RemoteEntry { chk(); val n = server.nodes[path] ?: throw FsException(FsError.NO_SUCH_FILE, path, "No such file: $path"); return server.entry(path, n) }
    override fun readlink(path: String): String { chk(); return server.nodes[path]?.link ?: throw FsException(FsError.FAILURE, path, "not a link") }
    private fun canWrite(path: String) {
        if (!isRoot && server.rootOnly.any { path.startsWith(it) }) throw FsException(FsError.PERMISSION_DENIED, path, "Permission denied: $path")
    }
    override fun mkdir(path: String, mode: Int) {
        chk(); canWrite(path)
        if (server.nodes[path] != null) throw FsException(FsError.ALREADY_EXISTS, path, "Exists: $path")
        val p = server.nodes[SftpPaths.parent(path)]
        if (p == null || p.type != EntryType.DIRECTORY) throw FsException(FsError.NO_SUCH_FILE, path, "No parent for $path")
        server.nodes[path] = FakeServer.Node(EntryType.DIRECTORY, mode = mode and 0xFFF, uid = uid, gid = uid, mtime = server.now)
    }
    override fun rename(from: String, to: String, overwrite: Boolean) { throw UnsupportedOperationException() }
    override fun remove(path: String) {
        chk(); canWrite(path)
        val n = server.nodes[path] ?: throw FsException(FsError.NO_SUCH_FILE, path, "No such file: $path")
        if (n.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder")
        server.nodes.remove(path)
    }
    override fun rmdir(path: String) { throw UnsupportedOperationException() }
    override fun removeTree(path: String, progress: FsProgress?, cancel: FsCancel?) { throw UnsupportedOperationException() }
    override fun setPermissions(path: String, permissions: Int) { chk(); canWrite(path); server.nodes[server.resolve(path)]!!.mode = permissions and 0xFFF }
    override fun setOwner(path: String, uid: Int, gid: Int) {
        chk()
        if (!isRoot) throw FsException(FsError.PERMISSION_DENIED, path, "Operation not permitted")
        val n = server.nodes[server.resolve(path)]!!
        if (uid >= 0) n.uid = uid
        if (gid >= 0) n.gid = gid
    }
    override fun openRead(path: String, offset: Long): InputStream {
        chk(); server.reads++
        val r = server.resolve(path)
        val n = server.nodes[r]!!
        if (n.type != EntryType.FILE) throw FsException(FsError.FAILURE, path, "not a file")
        return ByteArrayInputStream(n.bytes, offset.toInt(), n.bytes.size - offset.toInt())
    }
    override fun download(path: String, sink: OutputStream, offset: Long, progress: FsProgress?, cancel: FsCancel?): Long {
        val b = openRead(path, offset).readBytes(); sink.write(b); return b.size.toLong()
    }
    override fun upload(source: InputStream, size: Long, path: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?): WriteResult {
        chk()
        val target = try { server.resolve(path) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) path else throw e }
        server.uploadFailure?.invoke(target)?.let { throw FsException(it, target, "injected ${it.name}: $target") }
        canWrite(target)
        val old = server.nodes[target]
        if (old != null && policy == ConflictPolicy.FAIL) throw FsException(FsError.ALREADY_EXISTS, target, "Exists: $target")
        if (old != null && old.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, target, "Is a folder")
        val parent = server.nodes[SftpPaths.parent(target)]
        if (parent == null || parent.type != EntryType.DIRECTORY) throw FsException(FsError.NO_SUCH_FILE, target, "No such folder")
        val bytes = source.readBytes()
        require(size < 0 || bytes.size.toLong() == size)
        val keepOwner = old != null && (isRoot || old.uid == uid)
        server.nodes[target] = FakeServer.Node(EntryType.FILE, bytes, old?.mode ?: 0x1A4,
            if (keepOwner) old!!.uid else uid, if (keepOwner) old!!.gid else uid, server.now)
        server.writes.add(target)
        return WriteResult(target, bytes.size.toLong())
    }
    override fun copy(from: String, to: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?): WriteResult {
        val b = openRead(from).readBytes()
        return upload(ByteArrayInputStream(b), b.size.toLong(), to, policy)
    }
    /** Like SftpClient: open(CREAT|EXCL) refuses ANY existing name (files, links, dangling links), never follows. */
    override fun createExclusive(path: String, data: ByteArray, permissions: Int): RemoteEntry {
        chk()
        server.uploadFailure?.invoke(path)?.let { throw FsException(it, path, "injected ${it.name}: $path") }
        val dir = SftpPaths.parent(path)
        if (!isRoot && server.userUnwritableDirs.contains(dir)) throw FsException(FsError.PERMISSION_DENIED, path, "Permission denied: $path")
        canWrite(path)
        if (server.nodes[path] != null) throw FsException(FsError.ALREADY_EXISTS, path, "Something already exists at $path")
        val parent = server.nodes[dir]
        if (parent == null || parent.type != EntryType.DIRECTORY) throw FsException(FsError.NO_SUCH_FILE, path, "No such folder")
        val n = FakeServer.Node(EntryType.FILE, data.copyOf(), permissions and 0xFFF, uid, uid, server.now)
        server.nodes[path] = n
        server.creates.add(Pair(path, uid))
        val made = server.entry(path, n)
        server.afterCreate?.invoke(path)
        return made
    }
    /** Like SftpClient.uploadNoFollow: a link at [path] is refused (FAILURE), never written through. */
    override fun uploadNoFollow(source: InputStream, size: Long, path: String, policy: ConflictPolicy): WriteResult {
        chk()
        server.noFollowUploads++
        val n = server.nodes[path]
        if (n != null && n.type == EntryType.SYMLINK && policy == ConflictPolicy.REPLACE)
            throw FsException(FsError.FAILURE, path, "$path is a symbolic link now, and Consolu doesn't write through a link that appeared after the file was opened")
        return upload(source, size, path, policy)
    }
    override fun close() { closed = true }
}

/**
 * Exec shim for SaveEngine tests. Unwraps `[sudo -n ]sh -c '<script>'` with a small POSIX tokenizer and fakes the few
 * scripts SaveEngine sends: the 0600 temp creation, `id -u`, `test -w`, and checks for the tools in [tools] (a shim
 * per tool name gets the unquoted words of the rendered command; tools not in the map fail the probe). Never a live
 * PASS: only unit tests use it.
 */
class FakeExec(val server: FakeServer, val loginUid: Int = 1000) : Exec {
    val commands = ArrayList<String>()
    var sudoWorks = true
    var fail: IOException? = null
    /** secfix03: moved to [FakeServer.userUnwritableDirs] (createExclusive needs it); this is the same set. */
    var userUnwritableDirs: HashSet<String>
        get() = server.userUnwritableDirs
        set(v) { server.userUnwritableDirs = v }
    val tools = HashMap<String, (words: List<String>, sudo: Boolean) -> ExecOutcome>()
    /** uid/gid → name for the `stat -c '%u %U %g %G'` shim (unknown ids print UNKNOWN, like GNU stat). */
    val userNames = hashMapOf(0 to "root", 1000 to "consolu")
    val groupNames = hashMapOf(0 to "root", 1000 to "consolu")

    companion object {
        fun out(exit: Int?, stdout: String = "", stderr: String = "", timedOut: Boolean = false) = ExecOutcome(exit, stdout, stderr, timedOut, false, 1)

        /** POSIX words of [s] (single quotes, double quotes without expansion, backslash); `;` `&&` `||` `|` `>` split. */
        fun words(s: String): List<String> {
            val out = ArrayList<String>(); val cur = StringBuilder(); var has = false; var i = 0
            fun flush() { if (has) { out.add(cur.toString()); cur.setLength(0); has = false } }
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\'' -> { val j = s.indexOf('\'', i + 1); require(j > 0) { "unterminated '" }; cur.append(s, i + 1, j); has = true; i = j + 1 }
                    c == '"' -> { var j = i + 1; while (s[j] != '"') { if (s[j] == '\\') j++; cur.append(s[j]); j++ }; has = true; i = j + 1 }
                    c == '\\' -> { cur.append(s[i + 1]); has = true; i += 2 }
                    c == ' ' || c == '\t' -> { flush(); i++ }
                    c == ';' || c == '|' || c == '&' || c == '>' || c == '<' -> { flush(); var j = i; while (j < s.length && s[j] in ";|&><") j++; out.add(s.substring(i, j)); i = j }
                    else -> { cur.append(c); has = true; i++ }
                }
            }
            flush(); return out
        }

        /** (script, sudo) from a wrapped command. */
        fun unwrap(cmd: String): Pair<String, Boolean> {
            val sudo = cmd.startsWith("sudo -n sh -c ")
            val rest = cmd.removePrefix("sudo -n ").removePrefix("sh -c ")
            require(rest.startsWith("'")) { "not wrapped: $cmd" }
            val w = words(rest)
            require(w.size == 1) { "wrapped script must be one word" }
            return Pair(w[0], sudo)
        }
    }

    override fun run(command: String, timeoutMs: Long): ExecOutcome {
        commands.add(command)
        fail?.let { throw it }
        val (script, sudo) = unwrap(command)
        if (sudo && !sudoWorks) return out(1, stderr = "sudo: a password is required\n")
        val asRoot = sudo
        if (script == "id -u") return out(0, "$loginUid\n")
        if (script.startsWith("test -w ")) {
            val w = words(script)
            val dir = w[2]
            val ok = !userUnwritableDirs.contains(dir) && !server.rootOnly.any { dir.startsWith(it) }
            return out(if (ok) 0 else 1)
        }
        if (script.startsWith("umask 077; set -C; ")) {
            val w = words(script)
            // ... if ( : > Q1 ) 2>/dev/null; then printf '%s\n' Q1; elif : > Q2; ...
            val q1 = w[w.indexOf("(") + 3]
            val q2 = w[w.indexOf("elif") + 3]
            for (p in listOf(q1, q2)) {
                val dir = SftpPaths.parent(p)
                val writable = asRoot || (!userUnwritableDirs.contains(dir) && !server.rootOnly.any { dir.startsWith(it) })
                if (writable && server.nodes[p] == null && server.nodes[dir]?.type == EntryType.DIRECTORY) {
                    server.nodes[p] = FakeServer.Node(EntryType.FILE, ByteArray(0), 0x180, if (asRoot) 0 else loginUid, if (asRoot) 0 else loginUid, server.now)
                    return out(0, "$p\n")
                }
            }
            return out(1, stderr = "cannot create\n")
        }
        if (script.startsWith("stat -L -c ")) {
            val w = words(script)
            val p = w[w.indexOf("--") + 1]
            val n = server.nodes[p] ?: return out(1)
            if (!asRoot && server.rootOnly.any { p.startsWith(it) }) return out(1)
            return out(0, "${n.uid} ${userNames[n.uid] ?: "UNKNOWN"} ${n.gid} ${groupNames[n.gid] ?: "UNKNOWN"}\n")
        }
        if (script.startsWith(Validators.PATH_PREFIX)) {
            val body = script.removePrefix(Validators.PATH_PREFIX)
            var cmd = body
            if (body.startsWith("if ! { ")) {
                val probe = body.substring(7, body.indexOf("; }"))
                val tool = probe.removePrefix("command -v ").substringBefore(' ')
                cmd = body.substringAfter("; fi; ")
                if (!tools.containsKey(tool)) return out(Validators.EXIT_NOT_AVAILABLE, stderr = Validators.MARK_NOT_AVAILABLE + "\n")
            }
            val w = words(cmd)
            val shim = tools[w[0]] ?: return out(127, stderr = "sh: ${w[0]}: not found\n")
            return shim(w, asRoot)
        }
        return out(127, stderr = "fake exec: unknown script\n")
    }
}
