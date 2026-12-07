package com.lulabs.consolu.edittest.it

import com.lulabs.consolu.core.edit.BackupOrigin
import com.lulabs.consolu.core.edit.Block
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.Execs
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.Refusal
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.edittest.Metrics
import com.lulabs.consolu.edittest.unit.ShellQuoteTest
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Live IT for core/edit on the test bed, Direct (127.0.0.1:2222) and Cloudflare Access (ssh-test.example.com). Everything
 * it writes lives under [Bed.mine], /home/consolupw/it-edit-<run>, and the backup sub-folders of the files it touched;
 * the two bed configs it edits as root (demo-api.service, sites-available/api.conf) are restored and checked by sha-256.
 * @AfterClass removes it all and prints NUM edit.it.cleanup_left (must be 0). File content is never printed.
 */
class EditLiveIT {
    companion object {
        const val DEMO = "/etc/systemd/system/demo-api.service"
        const val NGINX_LINK = "/etc/nginx/sites-enabled/api.conf"
        const val NGINX_REAL = "/etc/nginx/sites-available/api.conf"
        const val SAMPLES = "/home/consolu/samples/edit"
        val PW_MINE get() = "/home/consolupw/it-edit-${Bed.runId}"
        val ORIG get() = "/root/consolu-it-edit-${Bed.runId}-orig"
        val userKeys = LinkedHashSet<String>()   // backup sub-dirs (consolu home)
        val pwKeys = LinkedHashSet<String>()     // backup sub-dirs (consolupw home)
        val rootKeys = LinkedHashSet<String>()   // backup sub-dirs (/root)
        val origSha = HashMap<String, String>()
        val q = Validators::quote
        /** caddy validate creates ~/.local/share/caddy for the calling user; removed at the end only if this IT made it. */
        var caddyDirBefore = true
        var localDirBefore = true

        @JvmStatic @BeforeClass fun setUp() {
            val s = connect(Route.DIRECT)
            try {
                Metrics.num("edit.it.run", Bed.runId)
                s.sh("test -f ${q("$SAMPLES/crlf.conf")} && test -f ${q("$SAMPLES/sshd_config.sample")} && test -d ${q("$SAMPLES/readonly-dir")}")
                s.sh("rm -rf ${q(Bed.mine)}; mkdir -p ${q(Bed.mine)} && chmod 755 ${q(Bed.mine)}")
                s.sh("sudo -n sh -c ${q("rm -rf ${q(ORIG)}; mkdir -m 700 ${q(ORIG)} && cp -a ${q(DEMO)} ${q(NGINX_REAL)} ${q(ORIG)}/")}")
                origSha[DEMO] = s.sha(DEMO, true); origSha[NGINX_REAL] = s.sha(NGINX_REAL, true)
                assertEquals("nginx -t before the IT", 0, s.exec("sudo -n nginx -t").exitCode)
                caddyDirBefore = s.exec("test -e /home/consolu/.local/share/caddy").exitCode == 0
                localDirBefore = s.exec("test -e /home/consolu/.local").exitCode == 0
                Metrics.num("edit.it.fish_on_bed", s.exec("command -v fish").exitCode == 0)
                Metrics.num("edit.it.busybox_on_bed", s.exec("command -v busybox").exitCode == 0)
            } finally { s.close() }
        }

        @JvmStatic @AfterClass fun tearDown() {
            val s = connect(Route.DIRECT)
            try {
                var left = 0
                // the two bed configs: put the originals back if anything differs, then compare again
                for ((p, sha) in origSha) {
                    if (s.sha(p, true) != sha) {
                        s.sh("sudo -n cp -a ${q("$ORIG/" + p.substringAfterLast('/'))} ${q(p)}")
                        Metrics.num("edit.it.restored_from_copy", p)
                    }
                    if (s.sha(p, true) != sha) left++
                }
                if (s.exec("sudo -n nginx -t").exitCode != 0) left++
                s.sh("chmod -R u+w ${q(Bed.mine)} 2>/dev/null; rm -rf ${q(Bed.mine)}; sudo -n rm -rf ${q(ORIG)}; sudo -n rm -rf ${q(PW_MINE)}")
                for (k in userKeys) s.sh("rm -rf ${q("/home/consolu/.consolu/backups/$k")}")
                for (k in rootKeys) s.sh("sudo -n rm -rf ${q("/root/.consolu/backups/$k")} ${q("/var/backups/consolu/$k")}")
                for (k in pwKeys) s.sh("sudo -n rm -rf ${q("/home/consolupw/.consolu/backups/$k")}")
                if (!caddyDirBefore) s.exec("rm -rf /home/consolu/.local/share/caddy; rmdir /home/consolu/.local/share 2>/dev/null; true")
                if (!localDirBefore) s.exec("rmdir /home/consolu/.local 2>/dev/null; true")
                if (!caddyDirBefore && s.exec("test -e /home/consolu/.local/share/caddy").exitCode == 0) left++
                Metrics.num("edit.it.caddy_dir_preexisting", caddyDirBefore)
                // empty .consolu dirs only (other lanes may keep backups there)
                s.exec("rmdir /home/consolu/.consolu/backups /home/consolu/.consolu 2>/dev/null; sudo -n rmdir /root/.consolu/backups /root/.consolu /home/consolupw/.consolu/backups /home/consolupw/.consolu 2>/dev/null; true")
                val checks = listOf(
                    "ls -d ${q(Bed.mine)} 2>/dev/null | wc -l",
                    "sudo -n ls -d ${q(ORIG)} ${q(PW_MINE)} 2>/dev/null | wc -l",
                    (userKeys.map { "/home/consolu/.consolu/backups/$it" } + rootKeys.flatMap { listOf("/root/.consolu/backups/$it", "/var/backups/consolu/$it") } +
                        pwKeys.map { "/home/consolupw/.consolu/backups/$it" }).let { l -> if (l.isEmpty()) "echo 0" else "sudo -n ls -d ${l.joinToString(" ") { q(it) }} 2>/dev/null | wc -l" },
                    "sudo -n find /tmp /etc/nginx /etc/systemd/system /etc/ssh /home/consolu /home/consolupw -maxdepth 3 -name '.*.consolu-*.tmp' 2>/dev/null | wc -l",
                )
                for (c in checks) left += s.sh(c).trim().toInt()
                Metrics.num("edit.it.cleanup_left", left)
                Metrics.num("edit.it.backup_dirs_removed", userKeys.size + rootKeys.size + pwKeys.size)
            } finally { s.close() }
        }
    }

    /** One login: user client + root client (when sudo works) + an engine over both. Closed by [close]. */
    inner class Login(val route: Route, user: String = "consolu", auth: List<AuthMethod>? = null, root: Boolean = true,
                      clock: () -> Long = System::currentTimeMillis) : java.io.Closeable {
        val s: SshSession = connect(route, user, auth)
        val fs: SftpClient = userFs(s)
        val rfs: SftpClient? = if (root) rootFs(s) else null
        val home: String = fs.home()
        val eng = SaveEngine(fs, Execs.of(s), home, user, clock, rfs)
        override fun close() { try { rfs?.close() } catch (_: Exception) { }; try { fs.close() } catch (_: Exception) { }; s.close() }
        fun put(path: String, bytes: ByteArray) { fs.upload(ByteArrayInputStream(bytes), bytes.size.toLong(), path, ConflictPolicy.REPLACE) }
        fun track(o: Opened) {
            val k = SaveEngine.backupKey(o.realPath)
            when { o.viaRoot -> rootKeys.add(k); home == "/home/consolupw" -> pwKeys.add(k); else -> userKeys.add(k) }
        }
        fun open(path: String, viaRoot: Boolean = false): Opened = eng.open(path, viaRoot).also { track(it) }
    }

    private fun saved(r: SaveResult): SaveResult.Saved { assertTrue("expected Saved: ${r.steps}", r is SaveResult.Saved); return r as SaveResult.Saved }
    private fun blocked(r: SaveResult): SaveResult.Blocked { assertTrue("expected Blocked: ${r.steps}", r is SaveResult.Blocked); return r as SaveResult.Blocked }
    private fun step(r: SaveResult, id: StepId): Step = r.steps.single { it.id == id }
    private fun tag(r: Route) = r.name.lowercase()
    private fun firstLineEdit(raw: ByteArray): ByteArray {
        var i = 0
        while (i < raw.size && raw[i] != '\n'.code.toByte() && raw[i] != '\r'.code.toByte()) i++
        return raw.copyOfRange(0, i) + " #e".toByteArray() + raw.copyOfRange(i, raw.size)
    }
    private fun dirFor(r: Route) = "${Bed.mine}/${tag(r)}"

    /**
     * fix20-host-r (C08 13:47; testbed04 measured fish 4.6.0 dropping one backslash of `\\` inside single quotes):
     * D-8 under a **fish** login shell. The hop's `hopfish` (reached bed → hop over a direct-tcpip leg, like a jump
     * chain) gets every [ShellQuoteTest.CASES] word + the backslash set back byte-exact through [Validators.wrap]; check
     * scripts with `\\`, `\n`, a trailing `\` inside their OWN single quotes reach sh exactly; and a real save (open's
     * stat + `id -u`, the save's `test -w` …) of a file whose name has backslashes, quotes and `!` succeeds with the bytes
     * intact. No hop key in the secrets dir = named gap (NUM edit.it.fish.hop). Cleans up its folder + backups.
     */
    @Test fun fishLoginShellGetsScriptsByteExact() {
        val bed = connect(Route.DIRECT)
        try {
            val hop = connectHop(bed, "hopfish") ?: run { Metrics.num("edit.it.fish.hop", "absent (no id_ed25519_hop)"); return }
            try {
                fun viaSh(script: String): Pair<Int, ByteArray> = hop.exec(Validators.wrap(script, false), 15_000).let { (it.exitCode ?: -1) to it.stdout } // C08 16:11: exitCode is Int? (null = no exit status)
                val ver = String(hop.exec("echo \$FISH_VERSION", 10_000).stdout, Charsets.UTF_8).trim()
                Metrics.num("edit.it.fish.version", ver.ifEmpty { "none" })
                assertTrue("hopfish's login shell is fish", ver.isNotEmpty())
                // 1. words
                val words = ShellQuoteTest.CASES + listOf("g\\\\h", "a\\nb", "c\\", "\\'x\\'", "\\\\\\", "plain text", "x\\'y'\\z!")
                val bad = ArrayList<Int>()
                for ((i, w) in words.withIndex()) {
                    val (rc, out) = viaSh("printf '[%s]' " + q(w))
                    if (rc != 0 || !out.contentEquals("[$w]".toByteArray(Charsets.UTF_8))) bad += i
                }
                Metrics.num("edit.it.fish.words_exact", "${words.size - bad.size}/${words.size}")
                assertEquals("words not exact under fish (indexes)", emptyList<Int>(), bad)
                // 2. scripts with backslashes inside their own single quotes (testbed04's case, then \n + a trailing \)
                val scripts = listOf(
                    "printf '[%s]' \"a b\" 'c\$d' \"e'f\" 'g\\\\h' \"中文 x\"; echo" to "[a b][c\$d][e'f][g\\\\h][中文 x]\n",
                    "printf '%s|' 'a\\nb' 'c\\'; echo" to "a\\nb|c\\|\n",
                    Validators.PATH_PREFIX + "printf '%s' 'x\\\\y' | grep -c 'x\\\\\\\\y'" to "1\n",
                )
                var exactScripts = 0
                for ((s, want) in scripts) {
                    val (rc, out) = viaSh(s)
                    if (rc == 0 && String(out, Charsets.UTF_8) == want) exactScripts++
                }
                Metrics.num("edit.it.fish.scripts_exact", "$exactScripts/${scripts.size}")
                assertEquals("check scripts not exact under fish", scripts.size, exactScripts)
                // 3. a real save as hopfish
                val fs = userFs(hop)
                try {
                    val home = fs.home()
                    val dir = "$home/it-fish-${Bed.runId}"
                    val path = "$dir/a\\\\b 'c' !d\\.conf"
                    var key: String? = null
                    try {
                        assertEquals(0, viaSh("mkdir -p ${q(dir)}").first)
                        val before = "k = 1\n".toByteArray()
                        fs.upload(ByteArrayInputStream(before), before.size.toLong(), path, ConflictPolicy.REPLACE)
                        val eng = SaveEngine(fs, Execs.of(hop), home, "hopfish", System::currentTimeMillis, null)
                        val o = eng.open(path, false)
                        key = SaveEngine.backupKey(o.realPath)
                        val text = "k = \\\\ 2 \\n 'q' !x\n"
                        val r = saved(eng.save(o, text, SaveOptions()))
                        val want = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                        val (rc, out) = viaSh("sha256sum -- ${q(path)}")
                        val got = String(out, Charsets.UTF_8).substringBefore(' ')
                        Metrics.num("edit.it.fish.save_sha_match", rc == 0 && got == want)
                        assertEquals("saved bytes under fish", want, got)
                        assertTrue("a backup was kept", r.backupPath != null)
                    } finally {
                        viaSh("rm -rf ${q(dir)}")
                        key?.let { viaSh("rm -rf ${q("$home/.consolu/backups/$it")}; rmdir ${q("$home/.consolu/backups")} ${q("$home/.consolu")} 2>/dev/null; true") }
                        val (_, left) = viaSh("ls -d ${q(dir)} 2>/dev/null | wc -l")
                        Metrics.num("edit.it.fish.cleanup_left", String(left, Charsets.UTF_8).trim())
                    }
                } finally { try { fs.close() } catch (_: Exception) { } }
            } finally { hop.close() }
        } finally { bed.close() }
    }

    @Test fun roundTripsByteIdentical() {
        for (r in Bed.routes) Login(r).use { l ->
            val d = dirFor(r)
            l.s.sh("mkdir -p ${q(d)} && cp -a ${q("$SAMPLES/crlf.conf")} ${q("$SAMPLES/bom.json")} ${q("$SAMPLES/mixed-eol.txt")} ${q("$SAMPLES/no-final-newline.yml")} ${q("$SAMPLES/中文 檔名 with spaces.conf")} ${q(d)}/")
            l.put("$d/cr-only.txt", "a\rb\rc\r".toByteArray()); l.put("$d/lone-cr.txt", "x\ny\r".toByteArray())
            l.put("$d/emoji.conf", "名稱 = 測試 😀\r\nkey = v\n".toByteArray()); l.put("$d/empty.txt", ByteArray(0))
            l.put("$d/no-eol-crlf.ini", "[a]\r\nb=1".toByteArray())
            val names = listOf("crlf.conf", "bom.json", "mixed-eol.txt", "no-final-newline.yml", "中文 檔名 with spaces.conf", "cr-only.txt", "lone-cr.txt", "emoji.conf", "empty.txt", "no-eol-crlf.ini")
            var identical = 0; var edits = 0
            val times = ArrayList<Long>()
            for (n in names) {
                val p = "$d/$n"
                val before = l.s.sha(p)
                val o = l.open(p)
                assertEquals(n, before, o.sha256)
                assertEquals("consolu:consolu", "${o.entry.ownerName}:${o.entry.groupName}")
                val t = o.decoded as Decoded.Text
                // unchanged text through a real WRITE (force skips the nothing-changed shortcut)
                val t0 = System.nanoTime()
                val s1 = saved(l.eng.save(o, t.text, SaveOptions(backup = false, force = true)))
                times.add((System.nanoTime() - t0) / 1_000_000)
                assertEquals(StepStatus.OK, step(s1, StepId.WRITE).status)
                assertEquals("$n byte-identical", before, l.s.sha(p)); identical++
                // unchanged text without force: nothing written
                assertTrue(saved(l.eng.save(s1.reopened, t.text, SaveOptions())).unchanged)
                if (o.bytes.isEmpty()) continue
                // edit line 1: every other line keeps its exact ending, BOM + final-newline state kept
                val lines = t.text.split("\n").toMutableList(); lines[0] = lines[0] + " #e"
                val s2 = saved(l.eng.save(s1.reopened, lines.joinToString("\n"), SaveOptions(backup = false)))
                assertEquals("$n edited bytes", TextCodec.sha256(firstLineEdit(o.bytes)), l.s.sha(p)); edits++
                assertEquals(TextCodec.sha256(firstLineEdit(o.bytes)), s2.reopened.sha256)
            }
            Metrics.num("edit.it.${tag(r)}.roundtrip_identical", identical); Metrics.num("edit.it.${tag(r)}.roundtrip_edits_exact", edits)
            Metrics.num("edit.it.${tag(r)}.save_ms_median", times.sorted()[times.size / 2])
        }
    }

    @Test fun refusals() {
        Login(Route.DIRECT, root = false).use { l ->
            assertEquals(Refusal.TOO_BIG, (l.open("$SAMPLES/big-1_5MiB.log").decoded as Decoded.Refused).reason)
            assertEquals(Refusal.BINARY, (l.open("$SAMPLES/binary.bin").decoded as Decoded.Refused).reason)
            assertEquals(Refusal.NOT_UTF8, (l.open("$SAMPLES/latin1.txt").decoded as Decoded.Refused).reason)
            Metrics.num("edit.it.refusals", "TOO_BIG/BINARY/NOT_UTF8 ok")
        }
    }

    @Test fun conflictFromSecondSession() {
        for (r in Bed.routes) Login(r, root = false).use { l ->
            val p = "${dirFor(r)}-conflict.conf"
            l.put(p, "mine\n".toByteArray())
            val o = l.open(p)
            val other = connect(r)
            try { other.sh("printf 'theirs\\n' >> ${q(p)}") } finally { other.close() }
            val afterTheirs = l.s.sha(p)
            val b = blocked(l.eng.save(o, "edited\n", SaveOptions()))
            assertEquals(Block.CONFLICT, b.reason); assertEquals(afterTheirs, TextCodec.sha256(b.theirs!!))
            assertEquals(afterTheirs, l.s.sha(p))
            val f = saved(l.eng.save(o, "edited\n", SaveOptions(force = true)))
            assertEquals(TextCodec.sha256("edited\n".toByteArray()), l.s.sha(p))
            assertEquals(afterTheirs, l.s.sha(f.backupPath!!))
            Metrics.num("edit.it.${tag(r)}.conflict", "blocked+theirs sha match, force ok")
        }
    }

    @Test fun backupsOutsideDirPrunedAndRestore() {
        var n = 0L
        val base = System.currentTimeMillis() - 3_600_000
        Login(Route.DIRECT, root = false, clock = { base + (n++) * 60_000 }).use { l ->
            val d = "${Bed.mine}/bk"; l.s.sh("mkdir -p ${q(d)}")
            val p = "$d/app.conf"
            l.put(p, "v0\n".toByteArray()); l.s.sh("chmod 640 ${q(p)}")
            var o = l.open(p)
            val shas = ArrayList<String>()
            var last: SaveResult.Saved? = null
            for (i in 1..12) { shas.add(o.sha256); last = saved(l.eng.save(o, "v$i\n", SaveOptions())); o = last.reopened }
            val sub = "/home/consolu/.consolu/backups/" + SaveEngine.backupKey(p)
            assertTrue(last!!.backupPath!!.startsWith("$sub/")); assertFalse(last.backupPath!!.startsWith("$d/"))
            assertEquals("10", l.s.sh("ls ${q(sub)} | grep -c '\\.bak\$'"))
            assertEquals("640", l.s.sh("stat -c %a ${q(sub)}/*.bak | sort -u"))
            assertEquals("700 700 700", l.s.sh("stat -c %a /home/consolu/.consolu /home/consolu/.consolu/backups ${q(sub)} | tr '\\n' ' '").trim())
            assertEquals(p, l.s.sh("cat ${q("$sub/path.txt")}")); assertEquals("600", l.s.sh("stat -c %a ${q("$sub/path.txt")}"))
            assertEquals("640", l.s.sh("stat -c %a ${q(p)}"))
            val list = l.eng.backups(o)
            assertEquals(10, list.size)
            // the oldest kept backup holds v2 (v0 and v1 were pruned)
            val oldest = list.last()
            assertEquals(shas[2], l.s.sha(oldest.path))
            val back = l.eng.restore(o, oldest.path)
            assertEquals(shas[2], l.s.sha(p)); assertEquals(shas[2], back.sha256)
            assertEquals("640", l.s.sh("stat -c %a ${q(p)}"))
            assertEquals("10", l.s.sh("ls ${q(sub)} | grep -c '\\.bak\$'"))
            Metrics.num("edit.it.backups_after_12_saves", 10); Metrics.num("edit.it.backup_mode", "640 (dirs 700, path.txt 600)")
        }
    }

    // fix20-host (UX S10b): each backup's name says what made it (<stamp>-<file>.<save|overwrite|restore>.bak); an
    // untagged pre-0.4 backup in the same folder is still listed (origin null), ordered by its stamp, and pruned.
    @Test fun backupOriginTags() {
        var n = 0L
        val base = System.currentTimeMillis() - 7_200_000
        Login(Route.DIRECT, root = false, clock = { base + (n++) * 60_000 }).use { l ->
            val d = "${Bed.mine}/bk-origin"; l.s.sh("mkdir -p ${q(d)}")
            val p = "$d/tag.conf"
            l.put(p, "v0\n".toByteArray())
            var o = l.open(p)
            val s1 = saved(l.eng.save(o, "v1\n", SaveOptions())); o = s1.reopened
            assertTrue(s1.backupPath!!, s1.backupPath!!.endsWith("-tag.conf.save.bak"))
            val sub = "/home/consolu/.consolu/backups/" + SaveEngine.backupKey(p)
            val old = "$sub/${SaveEngine.stamp(base - 3_600_000)}-tag.conf.bak"
            l.s.sh("printf 'old\\n' > ${q(old)} && chmod 600 ${q(old)}")
            val other = connect(Route.DIRECT)
            try { other.sh("printf 'theirs\\n' > ${q(p)}") } finally { other.close() }
            val f = saved(l.eng.save(o, "v2\n", SaveOptions(force = true))); o = f.reopened
            assertTrue(f.backupPath!!, f.backupPath!!.endsWith("-tag.conf.overwrite.bak"))
            assertEquals(TextCodec.sha256("theirs\n".toByteArray()), l.s.sha(f.backupPath!!))
            o = l.eng.restore(o, s1.backupPath!!)
            assertEquals(TextCodec.sha256("v0\n".toByteArray()), l.s.sha(p))
            val list = l.eng.backups(o)
            val origins = list.map { it.origin }
            assertEquals(listOf(BackupOrigin.RESTORE, BackupOrigin.OVERWRITE, BackupOrigin.SAVE, null), origins)
            assertEquals(old, list.last().path)
            for (i in 3..11) o = saved(l.eng.save(o, "v$i\n", SaveOptions())).reopened
            assertEquals("10", l.s.sh("ls ${q(sub)} | grep -c '\\.bak\$'"))
            assertEquals("0", l.s.sh("test -e ${q(old)} && echo 1 || echo 0"))
            Metrics.num("edit.it.backup_origin_tags", origins.joinToString(",") { it?.tag ?: "untagged" } + "; untagged pruned after 10 newer")
        }
    }

    @Test fun rootChannelSystemdSaveKeepsOwner() {
        for (r in Bed.routes) Login(r).use { l ->
            val o = l.open(DEMO, viaRoot = true)
            assertTrue(o.viaRoot); assertFalse(o.ownerIsLoginUser)
            val checks = Validators.pickFor(o)
            assertEquals(listOf("systemd"), checks.map { it.id })
            val res = saved(l.eng.save(o, o.text!! + "# consolu-it ${Bed.runId}\n", SaveOptions(checks = checks, sudoForChecks = Validators.checksNeedSudo(o, checks))))
            val post = step(res, StepId.POST_CHECK)
            assertEquals(StepStatus.NOT_AVAILABLE, post.status); assertEquals("No systemd-analyze on this server — saved without a check.", post.detail)
            assertEquals("systemd", post.validatorId); assertNull(post.exit); assertFalse(post.truncated)
            assertEquals("root", o.entry.ownerName); assertEquals("root", o.entry.groupName)
            assertEquals("root:root", "${res.reopened.entry.ownerName}:${res.reopened.entry.groupName}")
            assertTrue(step(res, StepId.WRITE).detail!!.startsWith("Written with sudo"))
            assertEquals("644 root:root", l.s.sh("stat -c '%a %U:%G' ${q(DEMO)}"))
            assertTrue(res.backupPath!!.startsWith("/root/.consolu/backups/"))
            assertEquals("644 root:root", l.s.sh("sudo -n stat -c '%a %U:%G' ${q(res.backupPath!!)}"))
            assertEquals(StepStatus.OK, step(res, StepId.VERIFY).status)
            val back = l.eng.restore(res.reopened, res.backupPath!!)
            assertEquals(origSha[DEMO], l.s.sha(DEMO, true)); assertEquals(origSha[DEMO], back.sha256)
            assertEquals("644 root:root", l.s.sh("stat -c '%a %U:%G' ${q(DEMO)}"))
            assertEquals("root:root", "${back.entry.ownerName}:${back.entry.groupName}")
            Metrics.num("edit.it.${tag(r)}.root_save", "644 root:root kept, backup root 644, restored sha ok")
        }
    }

    @Test fun nginxPostCheckFailRestoreThroughLink() {
        for (r in Bed.routes) Login(r).use { l ->
            val o = l.open(NGINX_LINK, viaRoot = true)
            assertTrue(o.isLink); assertEquals(NGINX_REAL, o.realPath)
            val checks = Validators.pickFor(o)
            assertEquals(listOf("nginx"), checks.map { it.id })
            val opts = SaveOptions(checks = checks, sudoForChecks = Validators.checksNeedSudo(o, checks))
            assertTrue(opts.sudoForChecks)
            val bad = saved(l.eng.save(o, o.text!! + "proxy_passs http://127.0.0.1:9;\n", opts))
            val post = step(bad, StepId.POST_CHECK)
            assertTrue(bad.postCheckFailed); assertNull(bad.reload)
            assertEquals(StepStatus.FAILED, post.status); assertEquals(1, post.exit); assertTrue(post.output!!.contains("unknown directive \"proxy_passs\""))
            assertEquals("nginx", post.validatorId); assertFalse(post.truncated); assertEquals("nginx -t", post.command)
            assertEquals("symbolic link", l.s.sh("stat -c %F ${q(NGINX_LINK)}"))
            val back = l.eng.restore(bad.reopened, bad.backupPath!!)
            assertEquals(origSha[NGINX_REAL], l.s.sha(NGINX_REAL, true)); assertEquals(origSha[NGINX_REAL], back.sha256)
            assertEquals(0, l.s.exec("sudo -n nginx -t").exitCode)
            val good = saved(l.eng.save(back, back.text!! + "# consolu-it ${Bed.runId}\n", opts))
            assertEquals(StepStatus.OK, step(good, StepId.POST_CHECK).status); assertEquals(Validators.NGINX.reload, good.reload)
            val rl = l.eng.reload(good.reload!!, good.reopened, true) // no nginx runs in the bed: an honest non-zero exit
            Metrics.num("edit.it.${tag(r)}.nginx_reload_exit", rl.exit ?: -1)
            val back2 = l.eng.restore(good.reopened, good.backupPath!!)
            assertEquals(origSha[NGINX_REAL], back2.sha256); assertEquals(origSha[NGINX_REAL], l.s.sha(NGINX_REAL, true))
            assertEquals("symbolic link", l.s.sh("stat -c %F ${q(NGINX_LINK)}"))
            assertEquals("644 root:root", l.s.sh("stat -c '%a %U:%G' ${q(NGINX_REAL)}"))
            Metrics.num("edit.it.${tag(r)}.nginx", "post fail exit 1 → restore sha ok → pass → reload offer; link kept; post_ms=${post.ms}")
        }
    }

    @Test fun sshdPreSaveFailureLeavesFileUntouched() {
        for (r in Bed.routes) Login(r, root = false).use { l ->
            val d = "${dirFor(r)}-sshd"; l.s.sh("mkdir -p ${q(d)} && cp ${q("$SAMPLES/sshd_config.sample")} ${q("$d/sshd_config")}")
            val p = "$d/sshd_config"
            val o = l.open(p)
            val checks = Validators.pickFor(o)
            assertEquals(listOf("sshd"), checks.map { it.id })
            val opts = SaveOptions(checks = checks, sudoForChecks = Validators.checksNeedSudo(o, checks))
            assertTrue(opts.sudoForChecks)
            val before = l.s.sha(p)
            val b = blocked(l.eng.save(o, o.text!! + "PermitRootLogn no\n", opts))
            assertEquals(Block.PRE_CHECK_FAILED, b.reason)
            val pre = step(b, StepId.PRE_CHECK)
            assertEquals(255, pre.exit); assertTrue(pre.output!!.contains("Bad configuration option: PermitRootLogn"))
            assertTrue(pre.command!!.startsWith("sshd -t -f '$d/.sshd_config.consolu-"))
            assertEquals(before, l.s.sha(p))
            assertEquals("0", l.s.sh("find ${q(d)} /tmp -maxdepth 1 -name '.sshd_config.consolu-*.tmp' | wc -l").trim())
            val g = saved(l.eng.save(o, o.text!! + "# ok\n", opts))
            assertEquals(StepStatus.OK, step(g, StepId.PRE_CHECK).status); assertEquals(Validators.SSHD.reload, g.reload)
            Metrics.num("edit.it.${tag(r)}.sshd", "pre fail 255 untouched (sha), pass ok, pre_ms=${pre.ms}")
        }
    }

    @Test fun quotingCaddyAndPathsWithSpacesQuotesCjk() {
        Login(Route.DIRECT, root = false).use { l ->
            val d = "${Bed.mine}/q/it's 中文 dir \$HOME `x` \"y\" \\z -n"
            l.s.sh("mkdir -p ${q(d)} && cp ${q("$SAMPLES/Caddyfile.sample")} ${q("$d/Caddyfile")} && cp ${q("$SAMPLES/sshd_config.sample")} ${q("$d/sshd_config")}")
            l.put("$d/say 'hi' 中文.conf", "a = 1\n".toByteArray())
            val c = l.open("$d/Caddyfile")
            val cc = Validators.pickFor(c)
            assertEquals(listOf("caddy"), cc.map { it.id })
            val ok = saved(l.eng.save(c, c.text!! + "# ok\n", SaveOptions(checks = cc, sudoForChecks = Validators.checksNeedSudo(c, cc))))
            assertEquals(StepStatus.OK, step(ok, StepId.PRE_CHECK).status)
            // inside the site block (a bare top-level line would just be another site address, which caddy accepts)
            val badText = ok.reopened.text!!.replaceFirst("\treverse_proxy 127.0.0.1:8080", "\treverse_proxyy 127.0.0.1:8080")
            assertTrue(badText != ok.reopened.text)
            val bad = blocked(l.eng.save(ok.reopened, badText, SaveOptions(checks = cc)))
            assertEquals(1, step(bad, StepId.PRE_CHECK).exit); assertTrue(step(bad, StepId.PRE_CHECK).output!!.contains("unrecognized directive"))
            val sc = l.open("$d/sshd_config")
            val sch = Validators.pickFor(sc)
            assertEquals(StepStatus.OK, step(saved(l.eng.save(sc, sc.text!! + "# ok\n", SaveOptions(checks = sch, sudoForChecks = true))), StepId.PRE_CHECK).status)
            val f = l.open("$d/say 'hi' 中文.conf")
            val fr = saved(l.eng.save(f, "a = 2\n", SaveOptions()))
            assertEquals(TextCodec.sha256("a = 2\n".toByteArray()), l.s.sha("$d/say 'hi' 中文.conf"))
            assertTrue(fr.backupPath!!.endsWith("-say__hi__中文.conf.save.bak")) // fix20-host (UX S10b): origin tag
            assertEquals("0", l.s.sh("find ${q(d)} /tmp -maxdepth 1 -name '.*.consolu-*.tmp' | wc -l").trim())
            Metrics.num("edit.it.quoting", "caddy pass/fail + sshd pass in a dir with ' \" \$ ` \\ 中文 spaces -n; backup name sanitised")
        }
    }

    @Test fun missingToolAndLocalParseHandOff() {
        Login(Route.DIRECT, root = false).use { l ->
            val d = "${Bed.mine}/tools"; l.s.sh("mkdir -p ${q(d)} && cp ${q("$SAMPLES/bad.json")} ${q("$d/app.json")}")
            l.put("$d/compose.yaml", "services:\n  web:\n    image: nginx:1.30\n".toByteArray())
            val y = l.open("$d/compose.yaml")
            val yc = Validators.pickFor(y)
            assertEquals(listOf("yaml", "compose"), yc.map { it.id })
            val okLocal = Step(StepId.LOCAL_CHECK, StepStatus.OK, 4, null, null, "YAML is valid.", "yaml")
            val r = saved(l.eng.save(y, y.text!!.replace("1.30", "1.31"), SaveOptions(checks = yc, localCheck = okLocal)))
            val pre = step(r, StepId.PRE_CHECK)
            assertEquals(StepStatus.NOT_AVAILABLE, pre.status); assertEquals("No docker compose on this server — saved without a check.", pre.detail)
            assertNull(r.reload)
            val j = l.open("$d/app.json")
            val before = l.s.sha("$d/app.json")
            val badLocal = Step(StepId.LOCAL_CHECK, StepStatus.FAILED, 3, null, "line 4, column 3", "JSON: expected ',' or '}' at line 4, column 3.", "json")
            val b = blocked(l.eng.save(j, j.text!! + "\n", SaveOptions(checks = Validators.pickFor(j), localCheck = badLocal)))
            assertEquals(Block.PRE_CHECK_FAILED, b.reason); assertEquals(before, l.s.sha("$d/app.json"))
            Metrics.num("edit.it.missing_tool", "compose NOT_AVAILABLE"); Metrics.num("edit.it.local_handoff", "FAILED blocks, sha unchanged; OK saves")
        }
    }

    @Test fun readOnlyDirBlocksWithPlainMessage() {
        Login(Route.DIRECT, root = false).use { l ->
            val d = "${Bed.mine}/ro"; l.s.sh("mkdir -p ${q(d)} && cp -a ${q("$SAMPLES/readonly-dir")} ${q(d)}/")
            val p = "$d/readonly-dir/inside.conf"
            assertFalse(l.eng.userCanWrite(p)); assertTrue(l.eng.userCanWrite("${Bed.mine}/ro/x"))
            val before = l.s.sha(p)
            val o = l.open(p)
            val b = blocked(l.eng.save(o, o.text!! + "# x\n", SaveOptions(backup = false)))
            assertEquals(Block.PERMISSION_DENIED, b.reason); assertTrue(b.message.contains("temp file next to it"))
            assertEquals(before, l.s.sha(p))
            assertEquals("0", l.s.sh("find ${q("$d/readonly-dir")} -name '.*.consolu-*.tmp' | wc -l").trim())
            Metrics.num("edit.it.readonly_dir", "PERMISSION_DENIED, sha unchanged")
        }
    }

    @Test fun passwordUserWithoutSudo() {
        Login(Route.DIRECT, "consolupw", listOf(AuthMethod.Password(Bed.password)), root = false).use { l ->
            assertEquals("/home/consolupw", l.home)
            l.s.sh("mkdir -p ${q(PW_MINE)}")
            val p = "$PW_MINE/sshd_config"
            l.put(p, "Port 2200\n".toByteArray())
            val o = l.open(p)
            val ch = Validators.pickFor(o)
            val r = saved(l.eng.save(o, "Port 2201\n", SaveOptions(checks = ch, sudoForChecks = Validators.checksNeedSudo(o, ch))))
            val pre = step(r, StepId.PRE_CHECK)
            assertEquals(StepStatus.NOT_AVAILABLE, pre.status); assertTrue(pre.detail!!, pre.detail!!.contains("sudo needs a password"))
            assertTrue(r.backupPath!!.startsWith("/home/consolupw/.consolu/backups/"))
            assertEquals(TextCodec.sha256("Port 2201\n".toByteArray()), l.s.sha(p))
            Metrics.num("edit.it.consolupw", "saved; sshd check NOT_AVAILABLE (sudo needs a password)")
        }
    }

    @Test fun quoteCasesThroughLoginShellSudoAndBusybox() {
        val s = connect(Route.DIRECT)
        try {
            var n = 0; var bb = 0
            val busybox = s.exec("command -v busybox").exitCode == 0
            for (c in ShellQuoteTest.CASES) {
                val script = "printf '[%s]\\n' " + Validators.quote(c)
                val want = "[$c]\n"
                for (sudo in listOf(false, true)) {
                    val r = s.exec(Validators.wrap(script, sudo))
                    assertEquals("case #${ShellQuoteTest.CASES.indexOf(c)} sudo=$sudo", want, String(r.stdout, Charsets.UTF_8)); n++
                }
                if (busybox) {
                    val r = s.exec("busybox sh -c " + Validators.quote(Validators.wrap(script, false)))
                    assertEquals("busybox case #${ShellQuoteTest.CASES.indexOf(c)}", want, String(r.stdout, Charsets.UTF_8)); bb++
                }
            }
            Metrics.num("edit.it.quote_login_shell", s.sh("getent passwd consolu | cut -d: -f7"))
            Metrics.num("edit.it.quote_checks_login_shell_and_sudo", n); Metrics.num("edit.it.quote_checks_busybox", bb)
        } finally { s.close() }
    }

    // ------------------------------------------------------------------ secfix03 (sec-0.3 MUST-1 / SHOULD-2), live
    // Everything below lives in dirFor(r)-sec under Bed.mine (removed by tearDown); planted links are removed here too.
    // The "attacker" is a second channel (exec) on the server acting between the engine's steps.

    @Test fun secTempNeverWrittenThroughLinks() {
        for (r in Bed.routes) Login(r, root = false).use { l ->
            val d = "${dirFor(r)}-sec"; val p = "$d/sshd_config"; val decoy = "$d/decoy.txt"
            l.s.sh("mkdir -p ${q(d)} && cp ${q("$SAMPLES/sshd_config.sample")} ${q(p)} && printf 'DECOY\\n' > ${q(decoy)}")
            val fileSha = l.s.sha(p); val decoySha = l.s.sha(decoy)
            val checks = Validators.pickFor(l.open(p))
            val opts = SaveOptions(checks = checks, sudoForChecks = true)
            var refused = 0
            // (c) + (a') a link pre-planted at the exact temp name (to /dev/null, then to the decoy): refused, nothing written
            for (target in listOf("/dev/null", decoy)) {
                val tagS = "s3" + (if (target == decoy) "d" else "n") + tag(r).take(1) + "x"
                val eng = SaveEngine(l.fs, Execs.of(l.s), l.home, "consolu", System::currentTimeMillis, null, { tagS })
                val o = eng.open(p, false).also { l.track(it) }
                val temp = SftpPaths.join(d, SftpPaths.tempName("sshd_config", tagS))
                l.s.sh("ln -s ${q(target)} ${q(temp)}")
                val b = blocked(eng.save(o, o.text!! + "# c\n", opts))
                assertEquals(target, Block.WRITE_FAILED, b.reason)
                assertTrue(b.message, b.message.contains("already exists at the temp copy's name"))
                assertNull("the check never ran", step(b, StepId.PRE_CHECK).command)
                assertEquals("still our planted link", "l", l.s.sh("stat -c %A ${q(temp)}").take(1))
                l.s.sh("rm -f ${q(temp)}")
                refused++
            }
            assertEquals("0", l.s.sh("test -c /dev/null && echo 0"))
            // (a) the temp swapped for a link to the decoy right after it was created: refused before the check reads it
            var swapped: String? = null
            val swapFs = object : RemoteFs by l.fs {
                override fun createExclusive(path: String, data: ByteArray, permissions: Int): RemoteEntry {
                    val e = l.fs.createExclusive(path, data, permissions)
                    l.s.sh("rm -f ${q(path)} && ln -s ${q(decoy)} ${q(path)}"); swapped = path
                    return e
                }
            }
            val eng2 = SaveEngine(swapFs, Execs.of(l.s), l.home, "consolu", System::currentTimeMillis, null)
            val o2 = eng2.open(p, false).also { l.track(it) }
            val b2 = blocked(eng2.save(o2, o2.text!! + "# a\n", opts))
            assertEquals(Block.WRITE_FAILED, b2.reason); assertTrue(b2.message, b2.message.contains("changed or replaced before the check could read it"))
            assertNull(step(b2, StepId.PRE_CHECK).command); assertTrue(swapped!!.startsWith("$d/.sshd_config.consolu-"))
            refused++
            assertEquals("decoy untouched", decoySha, l.s.sha(decoy)); assertEquals("file untouched", fileSha, l.s.sha(p))
            assertEquals("no temp or planted link left", "0", l.s.sh("find ${q(d)} -maxdepth 1 -name '.sshd_config.consolu-*' | wc -l").trim())
            // the normal path still saves (and checks) through the exclusive temp
            val o3 = l.open(p)
            val g = saved(l.eng.save(o3, o3.text!! + "# ok\n", opts))
            assertEquals(StepStatus.OK, step(g, StepId.PRE_CHECK).status)
            Metrics.num("edit.it.${tag(r)}.sec_temp_refused", refused)
            Metrics.num("edit.it.${tag(r)}.sec_pre_ms_ok", step(g, StepId.PRE_CHECK).ms)
        }
    }

    @Test fun secWriteBlocksWhenFileChangesAfterConflict() {
        for (r in Bed.routes) Login(r, root = false).use { l ->
            val d = "${dirFor(r)}-sec2"; val p = "$d/app.txt"; val decoy = "$d/decoy.txt"
            l.s.sh("mkdir -p ${q(d)} && printf 'listen 80;\\n' > ${q(p)} && printf 'DECOY\\n' > ${q(decoy)}")
            val decoySha = l.s.sha(decoy)
            var blockedN = 0
            // (b1) appended during the save (after CONFLICT, before WRITE)
            run {
                val o = l.open(p)
                val b = blocked(l.eng.save(o, "listen 81;\n", SaveOptions()) { if (it == StepId.WRITE) l.s.sh("printf 'more\\n' >> ${q(p)}") })
                assertEquals(Block.CONFLICT, b.reason); assertEquals("The file changed on the server while saving.", b.message)
                assertEquals(StepId.WRITE, b.steps.last().id)
                assertEquals("theirs = what is on the server now", l.s.sha(p), TextCodec.sha256(b.theirs!!))
                assertEquals("listen 80;\nmore\n", l.s.sh("cat ${q(p)}") + "\n")
                blockedN++
            }
            // (b2) same size AND same mtime (touch -r): only the re-read catches it
            run {
                l.s.sh("printf 'listen 80;\\n' > ${q(p)}")
                val o = l.open(p)
                val m0 = l.s.sh("stat -c %Y ${q(p)}")
                val b = blocked(l.eng.save(o, "listen 82;\n", SaveOptions()) {
                    if (it == StepId.WRITE) l.s.sh("touch -r ${q(p)} ${q("$d/ref")} && printf 'LISTEN 80;\\n' > ${q(p)} && touch -r ${q("$d/ref")} ${q(p)}")
                })
                assertEquals("mtime really unchanged", m0, l.s.sh("stat -c %Y ${q(p)}"))
                assertEquals(Block.CONFLICT, b.reason); assertEquals("The file changed on the server while saving.", b.message)
                assertEquals("LISTEN 80;\n", String(b.theirs!!, Charsets.UTF_8))
                assertEquals("LISTEN 80;", l.s.sh("cat ${q(p)}"))
                blockedN++
            }
            // (b3) replaced by a link to the decoy during the save, then a forced "Save it again" over a link planted after open
            run {
                l.s.sh("printf 'listen 80;\\n' > ${q(p)}")
                val o = l.open(p)
                val b = blocked(l.eng.save(o, "listen 83;\n", SaveOptions()) { if (it == StepId.WRITE) l.s.sh("rm -f ${q(p)} && ln -s decoy.txt ${q(p)}") })
                assertEquals(Block.CONFLICT, b.reason); assertEquals("The file was replaced by a link while saving.", b.message); assertNull(b.theirs)
                val c = blocked(l.eng.save(o, "listen 83;\n", SaveOptions()))
                assertEquals(Block.CONFLICT, c.reason); assertEquals("The file was replaced by a link since you opened it.", c.message); assertNull(c.theirs)
                val f = blocked(l.eng.save(o, "listen 83;\n", SaveOptions(force = true)))
                assertEquals(Block.WRITE_FAILED, f.reason); assertTrue(f.message, f.message.contains("symbolic link"))
                assertEquals("still a link", "l", l.s.sh("stat -c %A ${q(p)}").take(1))
                assertEquals("decoy untouched", decoySha, l.s.sha(decoy))
                l.s.sh("rm -f ${q(p)} && printf 'listen 80;\\n' > ${q(p)}")
                blockedN += 2
            }
            // what the extra WRITE-time check costs on this route: lstat + re-read of this small file (median of 7)
            val ms = (1..7).map { val t0 = System.nanoTime(); l.fs.lstat(p); l.fs.openRead(p).use { it.readBytes() }; (System.nanoTime() - t0) / 1_000_000 }.sorted()
            val o = l.open(p)
            val g = saved(l.eng.save(o, "listen 84;\n", SaveOptions()))
            assertEquals("listen 84;", l.s.sh("cat ${q(p)}"))
            Metrics.num("edit.it.${tag(r)}.sec_drift_blocked", blockedN)
            Metrics.num("edit.it.${tag(r)}.sec_drift_check_ms_median", ms[3])
            Metrics.num("edit.it.${tag(r)}.sec_write_step_ms", step(g, StepId.WRITE).ms)
        }
    }
}
