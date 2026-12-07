package com.lulabs.consolu.core.ws

/*
 * Consolu 0.5 — Glance (W-6, §3.1). One exec per refresh prints marked sections; [GlanceParser] reads them.
 * Pure JVM. Lane ws-core05.
 *
 * Script shape (one line, POSIX sh, run through WsQuote.wrap):
 *   LC_ALL=C; export LC_ALL; t=; command -v timeout >/dev/null 2>&1 && t='timeout 4';
 *   printf '@@uptime\n'; cat /proc/uptime 2>/dev/null || printf '@@na\n'; … @@load @@stat @@nproc @@mem @@disk @@os @@kernel
 *   @@failed (systemctl list-units --failed --no-legend --plain --no-pager, exit code after it) @@docker (docker ps -a --format
 *   with a fixed TAB template, exit code after it) @@end
 * Every section is guarded (`2>/dev/null || printf '@@na\n'`, `command -v`), so a missing tool or file gives a marker, never a
 * failed exec; `$t` (busybox/coreutils timeout, when present) keeps a hung df/systemctl/docker from eating the 8 s budget.
 */

/** One exec, all sections (§3.1). */
object GlanceCommands {
    /** W-6: exec timeout 8 s, output cap 256 KiB. */
    const val TIMEOUT_MS = 8_000L
    const val MAX_OUTPUT = 256 * 1024
    const val MAX_DISKS = 8
    const val MAX_UNITS = 20
    const val MAX_CONTAINERS = 50

    /** The fixed docker template: four fields separated by real TAB characters (works on every docker version). */
    internal const val DOCKER_FORMAT = "{{.Names}}\t{{.Image}}\t{{.State}}\t{{.Status}}"

    val SCRIPT: String = buildString {
        append("LC_ALL=C; export LC_ALL; t=; command -v timeout >/dev/null 2>&1 && t='timeout 4'; ")
        append("printf '@@uptime\\n'; cat /proc/uptime 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@load\\n'; cat /proc/loadavg 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@stat\\n'; head -n 1 /proc/stat 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@nproc\\n'; nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@mem\\n'; grep -E '^(MemTotal|MemFree|MemAvailable|Buffers|Cached|SwapTotal|SwapFree):' /proc/meminfo 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@disk\\n'; \$t df -P -k 2>/dev/null; printf '@@rc %s\\n' \"\$?\"; ")
        append("printf '@@os\\n'; grep -E '^(PRETTY_NAME|NAME|VERSION_ID)=' /etc/os-release 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@kernel\\n'; uname -sr 2>/dev/null || printf '@@na\\n'; ")
        append("printf '@@failed\\n'; if command -v systemctl >/dev/null 2>&1; then \$t systemctl list-units --failed --no-legend --plain --no-pager 2>&1; printf '@@rc %s\\n' \"\$?\"; else printf '@@na\\n'; fi; ")
        append("printf '@@docker\\n'; if command -v docker >/dev/null 2>&1; then \$t docker ps -a --format '")
        append(DOCKER_FORMAT)
        append("' 2>&1; printf '@@rc %s\\n' \"\$?\"; else printf '@@na\\n'; fi; ")
        append("printf '@@end\\n'")
    }

    fun snapshot(): WsCommand = WsCommand(WsQuote.wrap(SCRIPT), TIMEOUT_MS, MAX_OUTPUT, "glance")
}

data class GlanceSnapshot(
    val uptimeSec: Long?, val load1: Double?, val load5: Double?, val load15: Double?, val cores: Int?,
    /** Raw /proc/stat totals for the CPU % delta (W-6). */
    val cpuTicks: CpuTicks?,
    val memTotalKiB: Long?, val memAvailKiB: Long?, val swapTotalKiB: Long?, val swapFreeKiB: Long?,
    /** "/" first, then by use% desc, ≤ 8. */
    val disks: List<DiskUse>,
    val os: String?, val kernel: String?,
    val failedUnits: UnitsState, val containers: ContainersState,
    val takenAtMs: Long,
)

data class CpuTicks(val busy: Long, val total: Long)

data class DiskUse(val mount: String, val fs: String, val sizeKiB: Long, val usedKiB: Long, val availKiB: Long, val usePct: Int)

sealed class UnitsState {
    object NotSystemd : UnitsState() { override fun toString() = "NotSystemd" }
    data class Failed(val units: List<String>, val more: Int) : UnitsState()
    data class Error(val text: String) : UnitsState()
}

sealed class ContainersState {
    object NotInstalled : ContainersState() { override fun toString() = "NotInstalled" }
    object NoPermission : ContainersState() { override fun toString() = "NoPermission" }
    object DaemonDown : ContainersState() { override fun toString() = "DaemonDown" }
    data class Listed(val items: List<Container>, val more: Int) : ContainersState()
    data class Error(val text: String) : ContainersState()
}

data class Container(val name: String, val image: String, val state: String, val status: String)

object GlanceParser {
    /** Longest error text kept for UnitsState.Error / ContainersState.Error (shown in the info sheet). */
    const val MAX_ERROR_TEXT = 400

    /** File systems that are never shown as disks (kernel/pseudo/in-memory), unless mounted at "/". */
    private val PSEUDO_FS = setOf(
        "tmpfs", "devtmpfs", "udev", "none", "shm", "overlay", "overlayfs", "proc", "sysfs", "cgroup", "cgroup2",
        "efivarfs", "ramfs", "devfs", "map", "squashfs", "run", "securityfs", "pstore", "bpf", "tracefs", "debugfs",
        "mqueue", "hugetlbfs", "fusectl", "configfs", "binfmt_misc", "nsfs", "autofs", "rootfs",
    )
    private val PSEUDO_MOUNT_PREFIX = listOf("/proc", "/sys", "/dev", "/run", "/snap/", "/var/lib/docker/", "/var/snap/",
        "/System/Volumes/", "/private/var/vm")
    private val DF_LINE = Regex("^(.*?)\\s+(\\d+)\\s+(\\d+|-)\\s+(\\d+|-)\\s+(\\d+%|-)\\s+(/.*)$")

    /**
     * Parses [stdout] of [GlanceCommands.snapshot]. Never throws: every value the server didn't give is null (the UI shows
     * "—", W-13). [exit] is informational (a cut or timed-out run still yields whatever sections arrived).
     */
    fun parse(stdout: String, exit: Int?, nowMs: Long): GlanceSnapshot {
        val sec = sections(stdout)
        fun body(name: String): List<String>? = sec[name]?.takeIf { it.isNotEmpty() && it.first() != "@@na" }

        val uptime = body("uptime")?.firstOrNull()?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toDoubleOrNull()
            ?.takeIf { it >= 0 && it < 1e11 }?.toLong()
        val load = body("load")?.firstOrNull()?.trim()?.split(Regex("\\s+"))
        fun ld(i: Int) = load?.getOrNull(i)?.toDoubleOrNull()?.takeIf { it >= 0 && !it.isNaN() && !it.isInfinite() }
        val cores = body("nproc")?.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it in 1..100_000 }
        val cpu = body("stat")?.firstOrNull()?.let { parseCpu(it) }

        val mem = HashMap<String, Long>()
        body("mem")?.forEach { l ->
            val m = MEMLINE.matchEntire(l.trim()) ?: return@forEach
            m.groupValues[2].toLongOrNull()?.let { mem[m.groupValues[1]] = it }
        }
        val total = mem["MemTotal"]
        val avail = mem["MemAvailable"] ?: run {
            val f = mem["MemFree"]; val b = mem["Buffers"]; val c = mem["Cached"]
            if (f != null && b != null && c != null) f + b + c else null
        }

        val disks = parseDisks(sec["disk"].orEmpty())
        val os = parseOs(body("os"))
        val kernel = body("kernel")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(120)

        return GlanceSnapshot(
            uptimeSec = uptime, load1 = ld(0), load5 = ld(1), load15 = ld(2), cores = cores, cpuTicks = cpu,
            memTotalKiB = total, memAvailKiB = avail?.let { if (total != null) minOf(it, total) else it },
            swapTotalKiB = mem["SwapTotal"], swapFreeKiB = mem["SwapFree"],
            disks = disks, os = os, kernel = kernel,
            failedUnits = parseUnits(sec["failed"]), containers = parseContainers(sec["docker"]),
            takenAtMs = nowMs,
        )
    }

    /** CPU % from two consecutive refreshes (W-6); null for the first refresh, a counter reset or no time passed. */
    fun cpuPct(prev: CpuTicks?, cur: CpuTicks?): Int? {
        if (prev == null || cur == null) return null
        val dt = cur.total - prev.total
        val db = cur.busy - prev.busy
        if (dt <= 0 || db < 0) return null
        return ((db * 100.0 / dt) + 0.5).toInt().coerceIn(0, 100)
    }

    private val MEMLINE = Regex("^([A-Za-z_()]+):\\s+(\\d+)(\\s+kB)?$")

    /** "@@name" lines start sections; "@@end" closes. Unknown markers are ignored. */
    internal fun sections(stdout: String): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (raw in stdout.split('\n')) {
            val l = raw.trimEnd('\r')
            if (l.startsWith("@@") && l.length > 2 && l.substring(2).all { it.isLetter() } && l != "@@na") {
                val name = l.substring(2)
                if (name == "end") { cur = null; continue }
                cur = ArrayList<String>().also { out[name] = it }
                continue
            }
            cur?.add(l)
        }
        return out
    }

    /** "cpu  user nice system idle iowait irq softirq steal guest guest_nice" → busy/total (guest is already in user). */
    internal fun parseCpu(line: String): CpuTicks? {
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 5 || p[0] != "cpu") return null
        val n = p.drop(1).take(8).map { it.toLongOrNull() ?: return null }
        val total = n.sum()
        val idle = n[3] + (n.getOrNull(4) ?: 0L)
        if (total <= 0) return null
        return CpuTicks(busy = total - idle, total = total)
    }

    /** `df -P -k` → real mounts; "/" first, then by use% desc; ≤ 8; a repeated mount point keeps its last line. */
    internal fun parseDisks(lines: List<String>): List<DiskUse> {
        val byMount = LinkedHashMap<String, DiskUse>()
        for (raw in lines) {
            val l = raw.trimEnd()
            if (l.startsWith("@@") || l.startsWith("Filesystem")) continue
            val m = DF_LINE.matchEntire(l) ?: continue
            val fs = m.groupValues[1].trim()
            val size = m.groupValues[2].toLongOrNull() ?: continue
            val used = m.groupValues[3].toLongOrNull() ?: continue
            val availK = m.groupValues[4].toLongOrNull() ?: continue
            val mount = m.groupValues[6]
            if (mount != "/") {
                if (size <= 0) continue
                if (fs in PSEUDO_FS || fs.startsWith("/dev/loop")) continue
                if (PSEUDO_MOUNT_PREFIX.any { mount == it.trimEnd('/') || mount.startsWith(it.trimEnd('/') + "/") }) continue
            }
            // POSIX df rounds use% up; recompute from used/(used+avail) so it matches what the header shows
            val pct = m.groupValues[5].removeSuffix("%").toIntOrNull()
                ?: if (used + availK > 0) Math.ceil(used * 100.0 / (used + availK)).toInt() else 0
            byMount[mount] = DiskUse(mount, fs, size, used, availK, pct.coerceIn(0, 100))
        }
        val root = byMount["/"]
        // bind mounts (a container's /etc/hosts, /run/secrets/x, …; measured on the bed: 5 such rows of /dev/sda1) repeat one
        // filesystem's exact numbers: keep one row per (device, size, used, avail) — the shortest mount point — and drop rows with
        // exactly the root's numbers (an overlay "/" reports its backing disk). Two different empty disks differ by device name.
        fun nums(d: DiskUse) = Triple(d.sizeKiB, d.usedKiB, d.availKiB)
        val seen = HashMap<Pair<String, Triple<Long, Long, Long>>, DiskUse>()
        for (d in byMount.values) {
            if (d.mount == "/" || (root != null && nums(d) == nums(root))) continue
            val k = d.fs to nums(d)
            val prev = seen[k]
            if (prev == null || d.mount.length < prev.mount.length || (d.mount.length == prev.mount.length && d.mount < prev.mount)) seen[k] = d
        }
        val rest = seen.values.sortedWith(compareByDescending<DiskUse> { it.usePct }.thenBy { it.mount })
        return (listOfNotNull(root) + rest).take(GlanceCommands.MAX_DISKS)
    }

    internal fun parseOs(lines: List<String>?): String? {
        if (lines == null) return null
        val kv = HashMap<String, String>()
        for (l in lines) {
            val i = l.indexOf('=')
            if (i <= 0) continue
            var v = l.substring(i + 1).trim()
            if (v.length >= 2 && (v.first() == '"' && v.last() == '"' || v.first() == '\'' && v.last() == '\'')) v = v.substring(1, v.length - 1)
            v = v.replace("\\\"", "\"").replace("\\\\", "\\")
            kv[l.substring(0, i)] = v
        }
        val s = kv["PRETTY_NAME"]?.takeIf { it.isNotBlank() }
            ?: listOfNotNull(kv["NAME"], kv["VERSION_ID"]).joinToString(" ").takeIf { it.isNotBlank() }
        return s?.take(120)
    }

    /** Last "@@rc N" line of a section, and the lines before it. */
    private fun rcSplit(lines: List<String>): Pair<List<String>, Int?> {
        val i = lines.indexOfLast { it.startsWith("@@rc ") }
        if (i < 0) return lines to null
        return lines.subList(0, i) to lines[i].substring(5).trim().toIntOrNull()
    }

    internal fun parseUnits(sec: List<String>?): UnitsState {
        if (sec == null) return UnitsState.Error("No answer")
        if (sec.firstOrNull() == "@@na") return UnitsState.NotSystemd
        val (lines, rc) = rcSplit(sec)
        val text = lines.joinToString("\n").trim()
        if (rc != 0) {
            val low = text.lowercase()
            return when {
                "not been booted with systemd" in low || "failed to connect to bus" in low ||
                    "system has not been booted" in low || "running in chroot" in low -> UnitsState.NotSystemd
                rc == 124 -> UnitsState.Error("systemctl didn't answer in time")
                rc == null -> UnitsState.Error("No answer")
                else -> UnitsState.Error(text.ifEmpty { "systemctl failed (exit $rc)" }.take(MAX_ERROR_TEXT))
            }
        }
        val units = ArrayList<String>()
        for (l in lines) {
            val t = l.trim().removePrefix("●").removePrefix("*").trim()
            if (t.isEmpty()) continue
            val name = t.split(Regex("\\s+")).first()
            if (WsArgs.isUnit(name)) units.add(name)
        }
        val shown = units.take(GlanceCommands.MAX_UNITS)
        return UnitsState.Failed(shown, units.size - shown.size)
    }

    internal fun parseContainers(sec: List<String>?): ContainersState {
        if (sec == null) return ContainersState.Error("No answer")
        if (sec.firstOrNull() == "@@na") return ContainersState.NotInstalled
        val (lines, rc) = rcSplit(sec)
        val text = lines.joinToString("\n").trim()
        val low = text.lowercase()
        if (rc != 0) {
            return when {
                "permission denied" in low -> ContainersState.NoPermission
                "cannot connect to the docker daemon" in low || "is the docker daemon running" in low ||
                    "failed to connect to the docker api" in low || "error during connect" in low -> ContainersState.DaemonDown
                rc == 124 -> ContainersState.Error("Docker didn't answer in time")
                rc == null -> ContainersState.Error("No answer")
                else -> ContainersState.Error(text.ifEmpty { "docker failed (exit $rc)" }.take(MAX_ERROR_TEXT))
            }
        }
        val items = ArrayList<Container>()
        for (l in lines) {
            if (l.isBlank()) continue
            val f = l.split('\t')
            if (f.size < 4) continue
            val name = f[0].split(',').first().trim() // old docker could list "a,b/link" names
            val state = f[2].trim().lowercase().ifEmpty { stateFromStatus(f[3]) }
            items.add(Container(name, f[1].trim(), state, f.subList(3, f.size).joinToString("\t").trim()))
        }
        // a template the server's docker doesn't know (no .State before docker 20.10) prints an error with exit 0? no: exit != 0
        val shown = items.take(GlanceCommands.MAX_CONTAINERS)
        return ContainersState.Listed(shown, items.size - shown.size)
    }

    /** "Up 3 hours" → running, "Exited (0) 2 days ago" → exited, "Created" → created, … (fallback when .State is empty). */
    internal fun stateFromStatus(status: String): String {
        val s = status.trim().lowercase()
        return when {
            s.startsWith("up") && "paused" in s -> "paused"
            s.startsWith("up") -> "running"
            s.startsWith("exited") -> "exited"
            s.startsWith("created") -> "created"
            s.startsWith("restarting") -> "restarting"
            s.startsWith("removal") -> "removing"
            s.startsWith("dead") -> "dead"
            else -> "unknown"
        }
    }
}

/** Short "load 0.42 · mem 61% · disk 72% · up 12 d" parts (the UI localises). */
object GlanceText {
    fun cardLine(s: GlanceSnapshot): GlanceLine {
        val memPct = if (s.memTotalKiB != null && s.memTotalKiB > 0 && s.memAvailKiB != null)
            (((s.memTotalKiB - s.memAvailKiB) * 100.0 / s.memTotalKiB) + 0.5).toInt().coerceIn(0, 100) else null
        val worst = s.disks.maxOfOrNull { it.usePct }
        val failed = (s.failedUnits as? UnitsState.Failed)?.let { it.units.size + it.more }
        return GlanceLine(s.load1, memPct, worst, s.uptimeSec, failed)
    }
}

data class GlanceLine(val load1: Double?, val memPct: Int?, val worstDiskPct: Int?, val uptimeSec: Long?, val failed: Int?)
