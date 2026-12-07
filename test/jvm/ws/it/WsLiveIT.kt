package com.lulabs.consolu.wstest.it

import com.lulabs.consolu.core.ssh.ExecResult
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ws.ContainersState
import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindParser
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import com.lulabs.consolu.core.ws.GlanceCommands
import com.lulabs.consolu.core.ws.GlanceParser
import com.lulabs.consolu.core.ws.LogCommands
import com.lulabs.consolu.core.ws.LogMarker
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.UnitsState
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.core.ws.WsQuote
import com.lulabs.consolu.wstest.Metrics
import com.lulabs.consolu.wstest.unit.WsCorpus
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.File

/**
 * ws-core05 live IT on the 0.5 test bed. Every builder runs on the bed (consolu, bash login shell, busybox + git 2.54.1 +
 * rg 15.1.0 + testbed05's systemctl/journalctl/docker shims) and on the hop (hopper, busybox sh, git, no rg); real output is
 * parsed and saved as fixtures (build-ws-it/fixtures/{bed,hop}). The adversarial corpus goes through a printf-back probe
 * and three real builders under bash / sh / fish / zsh. Read-only on the server except: the flag probe's own temp dir
 * (/tmp/ws-core05-fp.<pid>, removed by itself), one canary hit file made by the positive control (removed), the F4
 * control's own leftover `tail` (killed), and sec-0.5's canary repos (t10/t11: /tmp/ws-it-<run>-<variant>-*, removed).
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WsLiveIT {
    companion object {
        lateinit var bed: SshSession
        val hops = LinkedHashMap<String, SshSession>()
        val hopHome = HashMap<String, String>()
        /** sec-0.5 canaries: temp roots that survived their rm -rf (added to it_cleanup_left). */
        var tmpLeft = 0

        @BeforeClass @JvmStatic fun open() {
            val t0 = System.currentTimeMillis()
            bed = connectBed()
            for (u in listOf("hopper", "hopfish", "hopzsh")) connectHop(bed, u)?.let { hops[u] = it }
            for ((u, s) in hops) hopHome[u] = s.sh("printf '%s' \"\$HOME\"")
            Metrics.num("it_connect_ms", "${System.currentTimeMillis() - t0} (bed + ${hops.size} hop users)")
        }

        @AfterClass @JvmStatic fun close() {
            var left = 0
            try {
                // anything of ours still running on the bed after every channel closed (flag probe dir, follow markers)
                for (m in listOf("ws-core05-fp.", "tail -n 37 ", "tail -n 38 ", "-n 41 ", "--tail 43 ", "--tail 44 ", "tail -n 33 ",
                        "tail -n 39 -F")) left += bed.pids(m).size
                for (h in hops.values) for (m in listOf("ws-core05-fp.", "tail -n 5 ")) left += h.pids(m).size
            } catch (_: Exception) {
            }
            left += tmpLeft
            Metrics.num("it_cleanup_left", left)
            hops.values.forEach { runCatching { it.close() } }
            runCatching { bed.close() }
        }
    }

    private fun hop(): SshSession? = hops["hopper"]

    @Test fun t01_versions() {
        val meta = StringBuilder("fx=${Bed.F}\n")
        fun v(label: String, s: SshSession, script: String) {
            val r = s.exec(WsQuote.wrap(script), 15_000)
            val t = String(r.stdout, Charsets.UTF_8).trim().lines().firstOrNull() ?: ""
            Metrics.num("version_$label", "${t.ifEmpty { "-" }} (rc ${r.exitCode})")
            meta.append("$label=$t\n")
        }
        v("bed_uname", bed, "uname -sr"); v("bed_git", bed, "git --version"); v("bed_rg", bed, "rg --version 2>&1 | head -n 1")
        v("bed_busybox", bed, "busybox 2>&1 | head -n 1"); v("bed_shell", bed, "printf '%s' \"\$SHELL\"")
        File(Bed.out, "fixtures/bed").mkdirs(); File(Bed.out, "fixtures/bed/meta.txt").writeText(meta.toString())
        hop()?.let { h ->
            val m2 = StringBuilder("fx=${hopHome["hopper"]}/ws-fixtures\n")
            for ((l, sc) in listOf("uname" to "uname -sr", "git" to "git --version", "rg" to "command -v rg || echo absent",
                    "busybox" to "busybox 2>&1 | head -n 1")) {
                val r = h.exec(WsQuote.wrap(sc), 15_000)
                val t = String(r.stdout, Charsets.UTF_8).trim().lines().firstOrNull() ?: ""
                Metrics.num("version_hop_$l", t); m2.append("$l=$t\n")
            }
            File(Bed.out, "fixtures/hop").mkdirs(); File(Bed.out, "fixtures/hop/meta.txt").writeText(m2.toString())
        }
        // core.fsmonitor: empty vs false on the bed's git (W-4 decision D1)
        for (v in listOf("", "false")) {
            val r = bed.exec(WsQuote.wrap("env GIT_OPTIONAL_LOCKS=0 git --no-pager -c core.fsmonitor=$v -C ${WsQuote.q("${Bed.G}/proj-clean")} status --porcelain=v2 --branch"), 15_000)
            Metrics.num("bed_fsmonitor_${if (v.isEmpty()) "empty" else v}", "rc ${r.exitCode}, ${r.stdout.size} B, stderr ${r.stderr.size} B")
            assertEquals(0, r.exitCode)
        }
    }

    /** grep / tail / timeout / git flag probe (test/fixtures/ws/flagprobe.sh) fed on stdin to `sh -s`. */
    @Test fun t02_flagProbe() {
        val script = File(System.getProperty("ws.it.flagprobe") ?: "test/fixtures/ws/flagprobe.sh").readBytes()
        for ((variant, s) in listOf("bed" to bed, "hop" to hop()).mapNotNull { (a, b) -> b?.let { a to it } }) {
            val raw = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("sh -s"), 15_000)
            val f = Follow(raw)
            raw.output.write(script); raw.output.flush(); raw.sendEof()
            assertTrue("$variant flag probe ended", f.waitEnd(60_000))
            val text = String(f.out(), Charsets.UTF_8)
            File(Bed.out, "fixtures/$variant").mkdirs(); File(Bed.out, "fixtures/$variant/flagprobe.txt").writeText(text)
            assertTrue("$variant: flag probe finished ($text)", text.contains("FP done"))
            for (l in text.lines().filter { it.startsWith("FP ") }) println("   [$variant] ${l.take(200)}")
            Metrics.num("flagprobe_$variant", "${text.lines().count { it.startsWith("FP ") }} lines")
        }
    }

    @Test fun t03_glance() {
        for ((variant, s) in listOf("bed" to bed, "hop" to hop()).mapNotNull { (a, b) -> b?.let { a to it } }) {
            val c = GlanceCommands.snapshot()
            val t0 = System.currentTimeMillis(); val r1 = s.run(c); val ms = System.currentTimeMillis() - t0
            Thread.sleep(1_000)
            val r2 = s.run(c)
            save(variant, "glance-1", c, r1); save(variant, "glance-2", c, r2)
            val a = GlanceParser.parse(String(r1.stdout, Charsets.UTF_8), r1.exitCode, 0)
            val b = GlanceParser.parse(String(r2.stdout, Charsets.UTF_8), r2.exitCode, 1_000)
            assertEquals("$variant glance rc", 0, r1.exitCode)
            assertNotNull(a.uptimeSec); assertNotNull(a.load1); assertNotNull(a.memTotalKiB); assertNotNull(a.os)
            assertTrue("$variant disks", a.disks.isNotEmpty())
            assertNotNull("$variant cpu % on the 2nd sample", GlanceParser.cpuPct(a.cpuTicks, b.cpuTicks))
            if (variant == "bed") {
                assertEquals(UnitsState.Failed(listOf("backup@nas\\x2d01.service", "demo-api.service"), 0), a.failedUnits)
                val ls = a.containers as ContainersState.Listed
                assertEquals(listOf("web", "worker_queue.1", "backup-nightly"), ls.items.map { it.name })
            } else {
                assertEquals(UnitsState.NotSystemd, a.failedUnits); assertEquals(ContainersState.NotInstalled, a.containers)
            }
            Metrics.num("glance_$variant", "$ms ms, ${r1.stdout.size} B, os=${a.os}, disks=${a.disks.size}, units=${a.failedUnits}, " +
                "containers=${(a.containers as? ContainersState.Listed)?.items?.size ?: a.containers.javaClass.simpleName}, cpu=${GlanceParser.cpuPct(a.cpuTicks, b.cpuTicks)}%")
        }
    }

    @Test fun t04_find() {
        val bedRoot = "${Bed.F}/findme"
        val runs = ArrayList<Triple<String, SshSession, String>>()
        runs += Triple("bed", bed, bedRoot)
        hop()?.let { runs += Triple("hop", it, "${hopHome["hopper"]}/ws-fixtures/findme") }
        for ((variant, s, root) in runs) {
            val cases = listOf(
                "find-literal" to FindQuery(root, "NEEDLE", false, true, false, null, false),
                "find-smart" to FindQuery(root, "needle", false, null, false, null, false),
                "find-hidden" to FindQuery(root, "NEEDLE", false, true, false, null, true),
                "find-glob" to FindQuery(root, "NEEDLE", false, true, false, "*.md", false),
                "find-regex-word" to FindQuery(root, "NEED(LE)?", true, true, true, null, false),
                "find-none" to FindQuery(root, "zzz-no-such-text-ws05", false, null, false, null, false),
                "find-badroot" to FindQuery("$root/no-such-dir", "NEEDLE", false, null, false, null, false),
            )
            for ((case, q) in cases) {
                val c = FindCommands.search(q)
                val t0 = System.currentTimeMillis(); val r = s.run(c); val ms = System.currentTimeMillis() - t0
                save(variant, case, c, r)
                val res = FindParser.parse(r.stdout, String(r.stderr, Charsets.UTF_8), if (r.timedOut) null else r.exitCode, q)
                assertEquals("$variant engine", if (variant == "bed") "rg" else "grep", res.engine)
                assertTrue("$variant $case caps", res.total <= FindCommands.MAX_TOTAL && res.files.all { it.matches.size <= 200 })
                for (f in res.files) assertTrue("$variant $case path under root: ${f.path}", f.path.startsWith("$root/"))
                when (case) {
                    "find-none" -> { assertEquals(0, res.total); assertNull(res.error) }
                    "find-badroot" -> assertNotNull("$variant bad root error", res.error)
                    "find-hidden" -> assertTrue("$variant hidden on", res.files.any { it.path.contains("/.hidden/") })
                    else -> {
                        assertTrue("$variant $case found something (rc ${r.exitCode}, err ${String(r.stderr).take(200)})", res.total > 0)
                        if (case != "find-hidden") assertTrue("$variant $case: no hidden or .git paths",
                            res.files.none { it.path.removePrefix(root).split('/').any { seg -> seg.startsWith(".") } })
                    }
                }
                if (case == "find-glob") assertTrue(res.files.all { it.path.endsWith(".md") })
                Metrics.num("find_${variant}_$case", "$ms ms rc=${r.exitCode} files=${res.files.size} total=${res.total} capped=${res.capped} " +
                    "skipped=${res.skippedPaths} ${r.stdout.size} B${res.error?.let { " err=" + it.take(80) } ?: ""}")
            }
        }
    }

    @Test fun t05_git() {
        val G = Bed.G
        val dirs = listOf("$G/proj-clean", "$G/proj-dirty", "$G/proj-ahead", "$G/proj-detached", "${Bed.F}/not-a-repo", "/srv/ws-other/proj-other")
        val idx0 = bed.sh("sha256sum -- ${WsQuote.q("$G/proj-dirty/.git/index")}").substringBefore(' ')
        val got = HashMap<String, GitProbe>()
        for ((i, d) in dirs.withIndex()) {
            val c = GitCommands.probe(d)
            val t0 = System.currentTimeMillis(); val r = bed.run(c); val ms = System.currentTimeMillis() - t0
            save("bed", "git-probe-${d.substringAfterLast('/')}", c, r)
            got[d] = GitParser.probe(String(r.stdout, Charsets.UTF_8), String(r.stderr, Charsets.UTF_8), r.exitCode, d)
            Metrics.num("git_bed_probe_$i", "${d.substringAfterLast('/')}: ${got[d]!!.javaClass.simpleName} $ms ms ${r.stdout.size} B")
        }
        val clean = got[dirs[0]] as GitProbe.Repo
        assertEquals("$G/proj-clean", clean.repo.top); assertNotNull(clean.repo.branch)
        val ahead = got[dirs[2]] as GitProbe.Repo
        assertNotNull("proj-ahead upstream", ahead.repo.upstream); assertTrue("ahead > 0", (ahead.repo.ahead ?: 0) > 0)
        val det = got[dirs[3]] as GitProbe.Repo
        assertNull(det.repo.branch); assertTrue(det.repo.detachedAt!!.length >= 7)
        assertEquals(GitProbe.NotARepo, got[dirs[4]])
        val dub = got[dirs[5]] as GitProbe.DubiousOwnership
        assertEquals("git config --global --add safe.directory '/srv/ws-other/proj-other'", dub.fixCommand)
        // probeMany = the same answers in one exec
        val pm = GitCommands.probeMany(dirs)
        val t0 = System.currentTimeMillis(); val rm = bed.run(pm); val pmMs = System.currentTimeMillis() - t0
        save("bed", "git-probe-many", pm, rm)
        val many = GitParser.probeMany(String(rm.stdout, Charsets.UTF_8), dirs)
        for (d in dirs) assertEquals("probeMany $d", got[d], many[d])
        Metrics.num("git_bed_probe_many", "${dirs.size} dirs in $pmMs ms, ${rm.stdout.size} B")

        val d = "$G/proj-dirty"
        for (u in listOf(true, false)) {
            val c = GitCommands.status(d, u)
            val ts = System.currentTimeMillis(); val r = bed.run(c); val ms = System.currentTimeMillis() - ts
            save("bed", if (u) "git-status-dirty" else "git-status-dirty-uno", c, r)
            assertNull("status failure", GitParser.failure(r.stdout, String(r.stderr, Charsets.UTF_8), r.exitCode, d))
            val st = GitParser.status(r.stdout, r.exitCode)
            assertTrue(st.total > 0); assertEquals(d, st.repo!!.top)
            if (!u) assertTrue(st.entries.none { it.area == GitArea.UNTRACKED })
            Metrics.num("git_bed_status_${if (u) "all" else "uno"}", "$ms ms ${r.stdout.size} B entries=${st.total} " +
                GitArea.values().joinToString(" ") { a -> "${a.name.lowercase()}=${st.entries.count { it.area == a }}" })
            if (u) {
                val changed = st.entries.first { it.area == GitArea.CHANGED }
                val dc = GitCommands.diff(d, changed.path, false); val dr = bed.run(dc); save("bed", "git-diff-unstaged", dc, dr)
                assertEquals("diff rc", 0, dr.exitCode); assertTrue("diff of ${changed.path}", dr.stdout.isNotEmpty() || changed.code == "T")
                st.entries.firstOrNull { it.area == GitArea.STAGED }?.let { s0 ->
                    val sc = GitCommands.diff(d, s0.path, true); val sr = bed.run(sc); save("bed", "git-diff-staged", sc, sr)
                    assertEquals(0, sr.exitCode)
                }
                st.entries.firstOrNull { it.area == GitArea.UNTRACKED && !it.path.endsWith("/") }?.let { u0 ->
                    val uc = GitCommands.untrackedFile(d, u0.path); val ur = bed.run(uc); save("bed", "git-untracked", uc, ur)
                    assertEquals("untracked ${u0.path}: ${String(ur.stderr).take(200)}", 0, ur.exitCode)
                }
                Metrics.num("git_bed_status_first", "changed=${changed.path} (${changed.code})")
            }
        }
        val lc = GitCommands.log(d, 20); val lr = bed.run(lc); save("bed", "git-log", lc, lr)
        val log = GitParser.log(String(lr.stdout, Charsets.UTF_8))
        assertTrue(log.isNotEmpty()); assertEquals("bc6153d53efc79c624e668d6272a386c57b2f588", log[0].hash) // testbed05 manifest HEAD
        val sc = GitCommands.show(d, log[0].hash); val sr = bed.run(sc); save("bed", "git-show", sc, sr)
        val show = GitParser.show(String(sr.stdout, Charsets.UTF_8))
        assertEquals(log[0].hash, show.commit?.hash)
        Metrics.num("git_bed_log_show", "log ${log.size} commits ${lr.stdout.size} B; show ${show.files.size} files ${sr.stdout.size} B")
        val idx1 = bed.sh("sha256sum -- ${WsQuote.q("$G/proj-dirty/.git/index")}").substringBefore(' ')
        assertEquals("proj-dirty/.git/index unchanged by every builder (F3)", idx0, idx1)
        Metrics.num("git_bed_index_unchanged", "sha256 ${idx0.take(12)}… before = after")

        hop()?.let { h ->
            val hd = "${hopHome["hopper"]}/ws-fixtures/git/proj-dirty"
            val pc = GitCommands.probe(hd); val pr = h.run(pc); save("hop", "git-probe-dirty", pc, pr)
            assertTrue(GitParser.probe(String(pr.stdout, Charsets.UTF_8), "", pr.exitCode, hd) is GitProbe.Repo)
            val sc2 = GitCommands.status(hd, true); val sr2 = h.run(sc2); save("hop", "git-status-dirty", sc2, sr2)
            val st2 = GitParser.status(sr2.stdout, sr2.exitCode)
            assertTrue(st2.total > 0)
            val lc2 = GitCommands.log(hd, 20); val lr2 = h.run(lc2); save("hop", "git-log", lc2, lr2)
            Metrics.num("git_hop", "status entries=${st2.total}, log ${GitParser.log(String(lr2.stdout, Charsets.UTF_8)).size} commits")
        }
    }

    /** testbed05's hostile repos: no canary may fire under any builder; a positive control proves the filter canary is live. */
    @Test fun t06_canary() {
        fun hits(): List<String> = bed.sh("ls -A -- ${WsQuote.q("${Bed.F}/canary")} ${WsQuote.q("${Bed.F}/canary-extra")} 2>&1").lines().filter { it.isNotBlank() }
        val before = hits()
        var calls = 0; var worked = 0
        for (repo in listOf("proj-canary", "proj-canary-filter")) {
            val d = "${Bed.G}/$repo"
            repeat(2) {
                for (c in listOf(GitCommands.probe(d), GitCommands.probeMany(listOf(d, d)), GitCommands.status(d, true), GitCommands.status(d, false),
                        GitCommands.diff(d, "a.txt", false), GitCommands.diff(d, "a.txt", true), GitCommands.log(d, 20))) {
                    val r = bed.run(c); calls++
                    // "no canary fired" proves nothing unless git really ran in the repo: status + diff must have worked
                    if (c.display.startsWith("git status") || c.display.startsWith("git diff")) {
                        assertNull("$repo ${c.display} worked (exit ${r.exitCode}): ${String(r.stderr, Charsets.UTF_8).take(200)}",
                            GitParser.failure(r.stdout, String(r.stderr, Charsets.UTF_8), r.exitCode, d))
                        assertEquals("$repo ${c.display} exit", 0, r.exitCode)
                        if (c.display.startsWith("git status")) assertEquals("$repo top", d, GitParser.status(r.stdout, r.exitCode).repo?.top)
                        worked++
                    }
                }
                val log = GitParser.log(String(bed.run(GitCommands.log(d, 1)).stdout, Charsets.UTF_8)); calls++
                if (log.isNotEmpty()) { bed.run(GitCommands.show(d, log[0].hash)); calls++ }
            }
        }
        val after = hits()
        assertEquals("canary hits after $calls builder calls", before, after)
        // rev 3 R2 header note: the filter repo's status says filtersOff (its driver was blanked); the clean repo's doesn't
        val stFilter = bed.run(GitCommands.status("${Bed.G}/proj-canary-filter", true))
        assertNull("proj-canary-filter status worked", GitParser.failure(stFilter.stdout, String(stFilter.stderr, Charsets.UTF_8), stFilter.exitCode, "${Bed.G}/proj-canary-filter"))
        val offFilter = GitParser.status(stFilter.stdout, 0).filtersOff
        val offClean = GitParser.status(bed.run(GitCommands.status("${Bed.G}/proj-clean", true)).stdout, 0).filtersOff
        Metrics.num("filters_off", "proj-canary-filter=$offFilter proj-clean=$offClean")
        assertTrue("proj-canary-filter: filtersOff", offFilter)
        assertFalse("proj-clean: filtersOff", offClean)
        assertEquals("canary hits after the filtersOff checks", before, hits())
        // positive control: the same status WITHOUT the filter blanking fires the clean filter (proves the canary is armed)
        val fd = "${Bed.G}/proj-canary-filter"
        val ctl = GitCommands.status(fd, true).let { WsCommand(it.command.replace("\"\$@\" status", "status"), it.timeoutMs, it.maxOutputBytes, it.display) }
        assertFalse(ctl.command.contains("\"\$@\" status"))
        val hitFile = "${Bed.F}/canary-extra/x-filter-clean.hit"
        fun hitFiles(): Set<String> = listOf("${Bed.F}/canary", "${Bed.F}/canary-extra").flatMap { dir ->
            bed.sh("ls -A -- ${WsQuote.q(dir)} 2>/dev/null").lines().filter { it.isNotBlank() }.map { "$dir/$it" }
        }.toSet()
        val preCtl = hitFiles()
        val pre = hitFile in preCtl
        bed.run(ctl)
        val made = hitFiles() - preCtl
        val fired = hitFile in made
        // the control's own hit files (clean AND process filter both fire, measured u4/u5): removed, nothing else touched
        for (f in made) if (f.endsWith(".hit")) bed.exec("rm -f -- ${WsQuote.q(f)}", 10_000)
        val ctlLeft = (hitFiles() - preCtl).size
        Metrics.num("canary", "$calls builder calls on proj-canary + proj-canary-filter ($worked status/diff runs checked: exit 0, no failure, right top): hits before=${before.size} after=${after.size} " +
            "(unchanged); control without blanking fired=$fired (pre-existing=$pre), control made ${made.map { it.substringAfterLast('/') }}, " +
            "left after cleanup=$ctlLeft")
        assertTrue("positive control fired the clean filter (else the test proves nothing)", fired || pre)
        assertEquals("control's hit files removed", 0, ctlLeft)
    }

    @Test fun t07_logs() {
        val L = "${Bed.F}/logs"
        fun one(variant: String, s: SshSession, case: String, src: LogSource, backlog: Int, wantLines: Int, marker: String?): Follow {
            val c = LogCommands.follow(src, backlog)
            val t0 = System.currentTimeMillis()
            val f = Follow.open(s, c)
            val n = f.waitLines(wantLines, 8_000)
            if (marker != null) f.waitEnd(5_000) // a marker script ends by itself: wait for its exit status
            val ms = System.currentTimeMillis() - t0
            val endedAlone = f.endedNow()
            if (marker == null) Thread.sleep(300)
            f.close()
            save(variant, case, c, null, f.out())
            if (endedAlone && f.exit != null) File(Bed.out, "fixtures/$variant/$case.rc").writeText("${f.exit}\n")
            Metrics.num("log_${variant}_$case", "$n lines in $ms ms, ${f.out().size} B, ended by itself=$endedAlone exit=${f.exit}")
            return f
        }
        fun leftovers(s: SshSession, mark: String): Int { Thread.sleep(1_500); return s.pids(mark).size }

        // backlog + live lines, then close: no process may outlive the channel (watcher, testbed05 F4)
        val app = one("bed", bed, "log-file-app", LogSource.File("$L/app.log"), 37, 37, null)
        assertTrue(app.lines.size >= 37)
        assertEquals("tail left after close", 0, leftovers(bed, "tail -n 37 "))
        val quiet = one("bed", bed, "log-file-empty", LogSource.File("$L/empty.log"), 38, 1, null)
        assertTrue(quiet.lines.isEmpty())
        val qLeft = leftovers(bed, "tail -n 38 ")
        assertEquals("QUIET tail left after close (F4)", 0, qLeft)
        val j = one("bed", bed, "log-journal-unit", LogSource.Journal("demo-api.service"), 41, 3, null)
        assertTrue("journal lines", j.lines.isNotEmpty())
        assertEquals("journalctl left after close", 0, leftovers(bed, "-n 41 "))
        val dk = one("bed", bed, "log-docker-web", LogSource.Docker("web"), 43, 43, null)
        assertTrue("docker lines", dk.lines.size >= 43)
        assertEquals("docker logs left after close", 0, leftovers(bed, "--tail 43 "))
        val bk = one("bed", bed, "log-docker-exited", LogSource.Docker("backup-nightly"), 44, 100, null)
        Metrics.num("log_bed_docker_exited", "${bk.lines.size} lines, ended by itself exit=${bk.exit}")
        val su = one("bed", bed, "log-file-sudo", LogSource.File("/var/log/consolu-fixture/root-only.log", sudo = true), 33, 33, null)
        assertTrue("sudo lines", su.lines.size >= 33)
        assertEquals("root tail left after close", 0, leftovers(bed, "tail -n 33 "))
        // markers (the script ends by itself)
        for ((case, src, mk) in listOf(
            Triple("log-file-noread", LogSource.File("/var/log/consolu-fixture/root-only.log"), LogMarker.NO_READ),
            Triple("log-file-missing", LogSource.File("$L/no-such.log"), LogMarker.MISSING),
            Triple("log-file-isdir", LogSource.File("$L/nginx"), LogMarker.IS_DIR))) {
            val f = one("bed", bed, case, src, 10, 1, "x")
            assertTrue("$case ended by itself", f.waitEnd(5_000) || f.endedNow())
            assertEquals(case, mk, LogCommands.marker(f.lines.firstOrNull() ?: ""))
        }
        val nc = one("bed", bed, "log-docker-nosuch", LogSource.Docker("no-such-ctr"), 10, 1, "x")
        assertEquals(LogMarker.NO_SUCH_CONTAINER, nc.lines.firstNotNullOfOrNull { LogCommands.errorOf(it) })

        // F4 control: the pre-watcher form (`exec tail -F` with no watcher) DOES outlive its channel → then our own leftover is killed
        val ctlCmd = WsQuote.wrap("exec tail -n 39 -F -- ${WsQuote.q("$L/empty.log")} 2>&1")
        val ctl = Follow(bed.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec(ctlCmd), 15_000))
        Thread.sleep(800); ctl.close()
        val ctlPids = run { Thread.sleep(1_500); bed.pids("tail -n 39 -F") }
        for (p in ctlPids) if (p.all { it.isDigit() }) bed.exec("kill $p", 10_000)
        val ctlAfter = run { Thread.sleep(500); bed.pids("tail -n 39 -F").size }
        Metrics.num("log_f4_control", "unwatched quiet tail left after close=${ctlPids.size} (expected ≥1), after kill=$ctlAfter; watched=$qLeft")
        assertEquals(0, ctlAfter)

        hop()?.let { h ->
            val hf = one("hop", h, "log-file-passwd", LogSource.File("/etc/passwd"), 5, 5, null)
            assertTrue(hf.lines.size >= 5)
            assertEquals("hop tail left after close", 0, leftovers(h, "tail -n 5 "))
            val hj = one("hop", h, "log-journal", LogSource.Journal(null), 5, 1, "x")
            assertEquals(LogMarker.NO_JOURNAL, LogCommands.marker(hj.lines.firstOrNull() ?: ""))
            val hd = one("hop", h, "log-docker", LogSource.Docker("web"), 5, 1, "x")
            assertEquals(LogMarker.NO_DOCKER, LogCommands.marker(hd.lines.firstOrNull() ?: ""))
        }
    }

    /** The corpus printed back byte-exact under every login shell (bash on the bed, sh / fish / zsh on the hop) and sudo. */
    @Test fun t08_printfBack() {
        val items = WsCorpus.ACCEPTED
        val script = "printf '%s\\n' " + items.joinToString(" ") { WsQuote.q(it) }
        val shells = ArrayList<Triple<String, SshSession, Boolean>>()
        shells += Triple("bash(consolu)", bed, false); shells += Triple("sudo(consolu)", bed, true)
        for ((u, s) in hops) shells += Triple("$u", s, false)
        for ((label, s, sudo) in shells) {
            val cmd = WsQuote.wrap(script, sudo)
            val r = s.exec(cmd, 30_000, 4 shl 20)
            assertEquals("$label rc (stderr ${String(r.stderr, Charsets.UTF_8).take(300)})", 0, r.exitCode)
            val got = String(r.stdout, Charsets.UTF_8).split('\n').dropLast(1)
            assertEquals("$label count", items.size, got.size)
            var bad = 0
            for (i in items.indices) if (items[i] != got[i]) { bad++; println("   $label item $i differs: ${items[i].take(30).map { it.code }} vs ${got[i].take(30).map { it.code }}") }
            assertEquals("$label byte-exact", 0, bad)
            Metrics.num("printf_back_$label", "${items.size}/${items.size} byte-exact, command ${cmd.toByteArray().size} B")
        }
    }

    /** Three real builders with each corpus item as the user part, under every login shell: shape never breaks. */
    @Test fun t09_adversarialBuilders() {
        val sessions = LinkedHashMap<String, Pair<SshSession, String>>()
        sessions["bash(consolu)"] = bed to "${Bed.F}/findme/regex"
        for ((u, s) in hops) sessions[u] = s to "${hopHome[u]}/ws-fixtures/findme"
        for ((label, pair) in sessions) {
            val (s, findRoot) = pair
            var n = 0; val t0 = System.currentTimeMillis()
            for (u in WsCorpus.ACCEPTED) {
                val dir = "/nonexistent-ws05/$u"
                if (dir.toByteArray().size > 4096) continue
                n++
                val gr = s.run(GitCommands.probe(dir))
                val gp = GitParser.probe(String(gr.stdout, Charsets.UTF_8), String(gr.stderr, Charsets.UTF_8), gr.exitCode, dir)
                assertTrue("$label git probe <${u.take(20)}>: $gp", gp is GitProbe.Error)
                if (dir.length < 300) assertTrue("$label git names the exact path (git's own '?' for control chars) <${u.take(20)}>: ${(gp as GitProbe.Error).text.take(200)}",
                    gp.text.contains(GitParser.gitSanitized(dir)))
                val lr = s.run(LogCommands.follow(LogSource.File(dir), 10).let { WsCommand(it.command, 10_000, 65_536, it.display) })
                assertEquals("$label log missing <${u.take(20)}> rc", 3, lr.exitCode)
                assertEquals("$label log marker <${u.take(20)}>", "@@ws missing\n", String(lr.stdout, Charsets.UTF_8))
                if (u.toByteArray().size <= 1024) {
                    val q = FindQuery(findRoot, u, false, null, false, null, false)
                    val fr = s.run(FindCommands.search(q))
                    val res = FindParser.parse(fr.stdout, String(fr.stderr, Charsets.UTF_8), fr.exitCode, q)
                    assertTrue("$label find <${u.take(20)}> rc ${fr.exitCode} err ${res.error} ${String(fr.stderr).take(200)}",
                        (fr.exitCode == 0 || fr.exitCode == 1) && res.error == null)
                }
            }
            val pw = s.exec(WsQuote.wrap("test -e /tmp/ws-pwned && echo PWNED || echo clean"), 10_000)
            assertEquals("$label: no injected command ran", "clean", String(pw.stdout, Charsets.UTF_8).trim())
            Metrics.num("adversarial_$label", "$n inputs × (git probe + log follow + find) all shaped, no injection, ${System.currentTimeMillis() - t0} ms")
        }
    }
    // ======================================================== sec-0.5 G-1 / G-2 canaries (C13, Sat Nov 14, 2026)
    // Temp repos under /tmp/ws-it-<run>-<variant>-* (the IT's own files, removed in finally; leftovers counted in it_cleanup_left).

    /** The same command with sec-0.5's new tokens stripped — the code as it was before the fold (controls only). */
    private fun without(c: WsCommand, env: Boolean = false, keys: Boolean = false, subs: Boolean = false, fmt: Boolean = false,
                        allow: Boolean = false, d22: Boolean = false): WsCommand {
        var t = c.command
        if (env) t = t.replace("GIT_NO_LAZY_FETCH=1 ", "")
        if (allow) t = t.replace("GIT_ALLOW_PROTOCOL=none ", "")
        if (allow) assertFalse("control still has GIT_ALLOW_PROTOCOL", t.contains("GIT_ALLOW_PROTOCOL"))
        if (keys) t = t.replace(Regex("-c protocol\\.(?:[a-z]+\\.)?allow=never "), "")
        if (d22) t = t.replace("-c credential.helper= -c core.askPass= -c fetch.bundleURI= ", "")
        if (subs) t = t.replace(" --ignore-submodules=dirty", "")
        if (fmt) t = t.replace(" --submodule=short", "")
        if (env) assertFalse("control still has GIT_NO_LAZY_FETCH", t.contains("GIT_NO_LAZY_FETCH"))
        if (keys) assertFalse("control still has protocol keys", t.contains("protocol."))
        if (d22) assertFalse("control still has the D22 blanks", t.contains("credential.helper") || t.contains("fetch.bundleURI") || t.contains("core.askPass"))
        if (subs) assertFalse("control still has --ignore-submodules", t.contains("--ignore-submodules"))
        if (fmt) assertFalse("control still has --submodule=", t.contains("--submodule="))
        return WsCommand(t, c.timeoutMs, c.maxOutputBytes, c.display)
    }

    private fun sessions(): List<Pair<String, SshSession>> = listOf("bed" to bed, "hop" to hop()).mapNotNull { (a, b) -> b?.let { a to it } }

    /** Runs [cmd] and returns the `.hit` files it made under [root] (then removes them). */
    private fun fired(s: SshSession, root: String, cmd: WsCommand, seen: (ExecResult) -> Unit = {}): List<String> {
        fun hits() = s.sh("ls -A -- ${WsQuote.q(root)}").lines().filter { it.endsWith(".hit") }.toSet()
        val pre = hits()
        seen(s.run(cmd))
        val made = (hits() - pre).sorted()
        for (h in made) s.sh("rm -f -- ${WsQuote.q("$root/$h")}")
        return made
    }

    /** A multi-line POSIX sh script through `sh -s` on stdin (WsQuote.wrap takes one line only); stdout + stderr; throws on exit ≠ 0. */
    private fun shStdin(s: SshSession, script: String, ms: Long): String {
        val raw = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("sh -s"), 15_000)
        val f = Follow(raw)
        raw.output.write(("exec 2>&1\n" + script + "\n").toByteArray(Charsets.UTF_8)); raw.output.flush(); raw.sendEof()
        val ended = f.waitEnd(ms)
        val text = String(f.out(), Charsets.UTF_8)
        if (!ended) { f.close(); throw AssertionError("setup timed out: ${text.takeLast(400)}") }
        if (f.exit != 0) throw AssertionError("setup exit ${f.exit}: ${text.takeLast(600)}")
        return text
    }

    private fun removeRoot(s: SshSession, root: String) {
        runCatching { s.sh("rm -rf -- ${WsQuote.q(root)}", 60_000) }
        if (runCatching { s.sh("if [ -e ${WsQuote.q(root)} ]; then echo LEFT; fi") }.getOrDefault("LEFT") == "LEFT") tmpLeft++
    }

    /**
     * G-1: three promisor repos each missing an object a builder must read — lazy-blob (HEAD:a.txt's blob; promisor URL
     * `ext::sh -c touch <hit>`), lazy-file (same blob; local URL + `remote.origin.uploadpack = touch <hit>; git-upload-pack`),
     * lazy-commit (the HEAD commit; ext URL), lazy-ftp (sec-0.5b: same blob; `ftp://u@127.0.0.1:1/x` + `http.emptyAuth=true` +
     * `credential.helper=!touch <hit>` — git's own ftp helper runs the credential helper). Each repo also allows its transport
     * itself (`protocol.<name>.allow=always`). New code: every builder, no hit file, .git/objects unchanged. Controls (the same
     * commands with the new tokens stripped) must fire, and each layer is measured alone: GIT_NO_LAZY_FETCH alone and
     * GIT_ALLOW_PROTOCOL alone must each block all four; the keys alone must block ext + file and must MISS ftp (which is why
     * the env layer exists; if git-remote-ftp is absent on a host, the ftp rows are recorded as such, not asserted).
     */
    @Test fun t10_lazyFetchCanary() {
        for ((variant, s) in sessions()) {
            val root = "/tmp/ws-it-${Bed.runId}-$variant-lazy"
            try {
                val out = shStdin(s, LAZY_SETUP.replace("@R@", WsQuote.q(root)).replace('§', '$'), 90_000)
                val rows = out.lines().filter { it.startsWith("REPO ") }.associate { l -> l.split(' ').let { it[1] to (it[2] to it[3].trim().toInt()) } }
                assertEquals("$variant: setup made 4 repos ($out)", setOf("lazy-blob", "lazy-file", "lazy-commit", "lazy-ftp"), rows.keys)
                fun objects(repo: String) = s.sh("find ${WsQuote.q("$root/$repo/.git/objects")} -type f | wc -l").trim().toInt()
                val version = s.sh("git --version").trim()
                var calls = 0; val newHits = ArrayList<String>()
                for ((repo, v) in rows) {
                    val d = "$root/$repo"; val head = v.first
                    val list = listOf(GitCommands.probe(d), GitCommands.probeMany(listOf(d, d)), GitCommands.status(d, true),
                        GitCommands.status(d, false), GitCommands.diff(d, "a.txt", false), GitCommands.diff(d, "a.txt", true),
                        GitCommands.log(d, 20), GitCommands.show(d, head))
                    for ((i, c) in list.withIndex()) {
                        val made = fired(s, root, c) { r -> if (i == 4 || i == 7) save(variant, "g1-$repo-$i", c, r) }; calls++
                        newHits += made.map { "$repo#$i:$it" }
                    }
                    assertEquals("$variant $repo: .git/objects unchanged by the new builders", v.second, objects(repo))
                }
                // controls: the commands as built before the fold
                val blob = "$root/lazy-blob"; val file = "$root/lazy-file"; val com = "$root/lazy-commit"; val ftp = "$root/lazy-ftp"
                fun showOf(d: String, repo: String) = GitCommands.show(d, rows[repo]!!.first)
                val ctlShow = fired(s, root, without(showOf(blob, "lazy-blob"), env = true, allow = true, keys = true, d22 = true))
                val ctlFile = fired(s, root, without(showOf(file, "lazy-file"), env = true, allow = true, keys = true, d22 = true))
                val ctlLog = fired(s, root, without(GitCommands.log(com, 1), env = true, allow = true, keys = true, d22 = true))
                val ctlStatus = fired(s, root, without(GitCommands.status(com, false), env = true, allow = true, keys = true, d22 = true))
                val ctlFtp = fired(s, root, without(showOf(ftp, "lazy-ftp"), env = true, allow = true, keys = true, d22 = true))
                val ftpHelper = s.sh("if PATH=\"\$(git --exec-path):\$PATH\" command -v git-remote-ftp >/dev/null 2>&1; then echo yes; else echo no; fi").trim() == "yes"
                // each layer alone (show on lazy-blob, lazy-file, lazy-ftp); the D22 blanks are stripped here (pre-D22 layers; t12 measures D22)
                fun layer(env: Boolean, allow: Boolean, keys: Boolean) = listOf(blob to "lazy-blob", file to "lazy-file", ftp to "lazy-ftp")
                    .flatMap { (d, repo) -> fired(s, root, without(showOf(d, repo), env = env, allow = allow, keys = keys, d22 = true)) }
                val keysOnly = layer(env = true, allow = true, keys = false)
                val allowOnly = layer(env = true, allow = false, keys = true)
                val envOnly = layer(env = false, allow = true, keys = true)
                val left = s.sh("ls -A -- ${WsQuote.q(root)}").lines().count { it.endsWith(".hit") }
                Metrics.num("g1_lazy_$variant", "$version: $calls new-builder calls on 4 promisor repos → hits ${newHits.size} ${newHits.take(4)}, " +
                    "objects unchanged; OLD show(ext)=$ctlShow show(file)=$ctlFile log(missing commit)=$ctlLog status=$ctlStatus " +
                    "show(ftp, helper ${if (ftpHelper) "present" else "ABSENT"})=$ctlFtp; layer keys-only=$keysOnly allow-only=$allowOnly " +
                    "env-only=$envOnly; hits left $left")
                assertEquals("$variant: no lazy fetch ran under the new builders", emptyList<String>(), newHits)
                assertTrue("$variant: control old show (ext) fired (else the canary proves nothing)", ctlShow.isNotEmpty())
                assertTrue("$variant: control old show (file/uploadpack) fired", ctlFile.isNotEmpty())
                assertTrue("$variant: control old log (missing commit) fired", ctlLog.isNotEmpty())
                assertTrue("$variant: control old status (missing commit) fired", ctlStatus.isNotEmpty())
                if (ftpHelper) assertEquals("$variant: control old show (ftp credential helper) fired", listOf("lazy-ftp.hit"), ctlFtp)
                assertEquals("$variant: protocol keys alone block ext + file", emptyList<String>(), keysOnly.filter { it != "lazy-ftp.hit" })
                if (ftpHelper) assertEquals("$variant: protocol keys alone MISS ftp (why GIT_ALLOW_PROTOCOL exists)", listOf("lazy-ftp.hit"), keysOnly)
                assertEquals("$variant: GIT_ALLOW_PROTOCOL=none alone blocks ext + file + ftp", emptyList<String>(), allowOnly)
                assertEquals("$variant: GIT_NO_LAZY_FETCH=1 alone blocks ext + file + ftp", emptyList<String>(), envOnly)
                assertEquals("$variant: control hit files removed", 0, left)
            } finally {
                removeRoot(s, root)
            }
        }
    }

    /**
     * G-2: a superproject whose populated submodule `sub` carries its OWN clean filter + textconv driver (in sub/.git/config +
     * sub/.git/info/attributes; the superproject has none, so the R2 blanking sees nothing), with a stat-dirty file; the
     * superproject sets `diff.submodule=diff` and its HEAD moves the gitlink A→B (G-2b). New code: status / diff / show / log /
     * probe, no hit. Controls: status without --ignore-submodules=dirty must fire the submodule's clean filter; show without
     * --submodule=short must run the submodule's own external diff command (e.txt diff=subext); textconv (s.txt) recorded.
     */
    @Test fun t11_submoduleCanary() {
        for ((variant, s) in sessions()) {
            val root = "/tmp/ws-it-${Bed.runId}-$variant-sub"
            try {
                val out = shStdin(s, SUB_SETUP.replace("@R@", WsQuote.q(root)).replace('§', '$'), 90_000)
                val superHead = out.lines().first { it.startsWith("SUPER ") }.substringAfter(' ').trim()
                val d = "$root/super"
                val version = s.sh("git --version").trim()
                var calls = 0; var worked = 0; val newHits = ArrayList<String>()
                val list = listOf(GitCommands.probe(d), GitCommands.status(d, true), GitCommands.status(d, false),
                    GitCommands.diff(d, "sub", false), GitCommands.diff(d, "sub", true), GitCommands.log(d, 20), GitCommands.show(d, superHead))
                for ((i, c) in list.withIndex()) {
                    var res: ExecResult? = null
                    newHits += fired(s, root, c) { res = it }.map { "#$i:$it" }; calls++
                    if (c.display.startsWith("git status") || c.display.startsWith("git diff") || c.display.startsWith("git show")) {
                        val r = res!!
                        assertNull("$variant ${c.display} worked (exit ${r.exitCode}): ${String(r.stderr, Charsets.UTF_8).take(200)}",
                            GitParser.failure(r.stdout, String(r.stderr, Charsets.UTF_8), r.exitCode, d))
                        assertEquals("$variant ${c.display} exit", 0, r.exitCode)
                        if (c.display.startsWith("git status")) assertEquals("$variant top", d, GitParser.status(r.stdout, r.exitCode).repo?.top)
                        worked++
                        save(variant, "g2-$i", c, r)
                    }
                }
                newHits += fired(s, root, GitCommands.status(d, true)).map { "again:$it" }; calls++
                val ctlStatus = fired(s, root, without(GitCommands.status(d, true), subs = true))
                val ctlDiff = fired(s, root, without(GitCommands.diff(d, "sub", false), subs = true, fmt = true))
                val ctlShow = fired(s, root, without(GitCommands.show(d, superHead), fmt = true))
                val left = s.sh("ls -A -- ${WsQuote.q(root)}").lines().count { it.endsWith(".hit") }
                Metrics.num("g2_sub_$variant", "$version: $calls new-builder calls ($worked status/diff/show checked: exit 0, no failure) → hits " +
                    "${newHits.size} ${newHits.take(4)}; OLD status=$ctlStatus diff=$ctlDiff show(diff.submodule=diff)=$ctlShow; hits left $left")
                assertEquals("$variant: no submodule filter / textconv ran under the new builders", emptyList<String>(), newHits)
                assertTrue("$variant: control old status fired the submodule's clean filter (else the canary proves nothing)",
                    ctlStatus.contains("sub-clean.hit"))
                assertTrue("$variant: control old diff fired the submodule's clean filter", ctlDiff.contains("sub-clean.hit"))
                // G-2b (measured first on this VM's git 2.43.0, 01:33 UTC): the inline submodule diff runs the SUBMODULE's own
                // external diff driver (diff.subext.command) — a real exec — unless --submodule=short overrides diff.submodule
                assertTrue("$variant: control old show ran the submodule's own diff driver command", ctlShow.contains("sub-ext.hit"))
                assertEquals("$variant: control hit files removed", 0, left)
            } finally {
                removeRoot(s, root)
            }
        }
    }
}

/** t10 setup (POSIX sh; busybox on the hop): `§` = `$`, @R@ = the quoted temp root. Prints `REPO <name> <head> <objects>`. */
private val LAZY_SETUP = """
set -e
R=@R@
rm -rf "§R"; mkdir -p "§R"
G="git -c user.email=it@lulabs.invalid -c user.name=ws-it -c commit.gpgsign=false -c init.defaultBranch=main -c core.hooksPath=/dev/null"
mk() {
  mkdir -p "§R/§1"; cd "§R/§1"
  §G init -q .
  printf 'one\n' > a.txt; §G add a.txt; §G commit -qm one
  printf 'two\n' > a.txt; §G add a.txt; §G commit -qm two
  git config core.repositoryformatversion 1
  git config extensions.partialClone origin
  git config remote.origin.promisor true
  git config remote.origin.url "§2"
  if [ -n "§3" ]; then git config remote.origin.uploadpack "§3"; fi
  git config protocol.ext.allow always
  git config protocol.file.allow always
}
loose() { p=§(printf %s "§1" | cut -c1-2); f=§(printf %s "§1" | cut -c3-); rm -f ".git/objects/§p/§f"; test ! -e ".git/objects/§p/§f"; }
count() { find .git/objects -type f | wc -l | tr -d ' '; }
mk lazy-blob "ext::sh -c touch% §R/lazy-blob.hit" ""
h=§(git rev-parse HEAD); loose "§(git rev-parse HEAD:a.txt)"; printf 'three\n' > a.txt
printf 'REPO lazy-blob %s %s\n' "§h" "§(count)"
mk lazy-file "§R" "touch §R/lazy-file.hit; git-upload-pack"
h=§(git rev-parse HEAD); loose "§(git rev-parse HEAD:a.txt)"; printf 'three\n' > a.txt
printf 'REPO lazy-file %s %s\n' "§h" "§(count)"
mk lazy-commit "ext::sh -c touch% §R/lazy-commit.hit" ""
h=§(git rev-parse HEAD); loose "§h"
printf 'REPO lazy-commit %s %s\n' "§h" "§(count)"
mk lazy-ftp "ftp://u@127.0.0.1:1/x" ""
git config protocol.ftp.allow always
git config http.emptyAuth true
git config credential.helper "!touch §R/lazy-ftp.hit; :"
h=§(git rev-parse HEAD); loose "§(git rev-parse HEAD:a.txt)"; printf 'three\n' > a.txt
printf 'REPO lazy-ftp %s %s\n' "§h" "§(count)"
""".trimIndent()

/** t11 setup: src (commits A, B) → super with gitlink `sub` (A, then B); sub's own hostile filter + textconv; prints `SUPER <head>`. */
private val SUB_SETUP = """
set -e
R=@R@
rm -rf "§R"; mkdir -p "§R/src" "§R/super"
G="git -c user.email=it@lulabs.invalid -c user.name=ws-it -c commit.gpgsign=false -c init.defaultBranch=main -c core.hooksPath=/dev/null -c protocol.file.allow=always -c advice.addEmbeddedRepo=false -c advice.detachedHead=false"
cd "§R/src"; §G init -q .
printf 'a\n' > s.txt; printf 'a\n' > e.txt; §G add s.txt e.txt; §G commit -qm A; A=§(git rev-parse HEAD)
printf 'b\n' > s.txt; printf 'b\n' > e.txt; §G commit -qam B; B=§(git rev-parse HEAD)
cd "§R/super"; §G init -q .
printf 'top\n' > top.txt
§G clone -q "§R/src" sub
(cd sub && §G checkout -q "§A")
git config -f .gitmodules submodule.sub.path sub
git config -f .gitmodules submodule.sub.url ../src
§G add top.txt .gitmodules sub; §G commit -qm super1
(cd sub && §G checkout -q "§B")
§G add sub; §G commit -qm super2
S=§(git rev-parse HEAD)
git -C sub config filter.subcanary.clean "touch §R/sub-clean.hit; cat"
git -C sub config diff.subtc.textconv "touch §R/sub-tc.hit; cat"
git -C sub config diff.subext.command "touch §R/sub-ext.hit; true"
mkdir -p sub/.git/info; printf '* filter=subcanary\ne.txt diff=subext\ns.txt diff=subtc\n' > sub/.git/info/attributes
git config diff.submodule diff
sleep 1; touch sub/s.txt
printf 'SUPER %s\n' "§S"
""".trimIndent()
