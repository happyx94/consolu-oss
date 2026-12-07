package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.core.model.ForwardField
import com.lulabs.consolu.core.model.ForwardFieldError
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.ParseError
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.Route

/*
 * Lane ui04-hosts (0.4 "Power"): the pure parts of the Hosts tab and Host edit — tags, filters, the Jump chain and the
 * port-forward form. No android.* here, so they are JVM-tested.
 */

/** Tag editing rules (POWER_CONTRACT §4: ≤ 8 tags of ≤ 24 characters). */
object HostTags {
    const val MAX_TAGS = 8
    const val MAX_LEN = 24

    enum class Status { OK, EMPTY, TOO_LONG, DUPLICATE, FULL }
    class AddResult(val status: Status, val tags: List<String>, val added: List<String> = emptyList())

    private val SEP = Regex("[,\\u3001\\uFF0C\\n\\r\\t]")
    private val WS = Regex("\\s+")

    /** Trimmed, whitespace runs → one space, separators dropped. */
    fun clean(raw: String): String = raw.replace(SEP, " ").trim().replace(WS, " ")

    /** Length in characters as the user sees them (code points: an emoji or a CJK character counts once). */
    fun length(t: String): Int = t.codePointCount(0, t.length)

    /** Typed text split on commas (ASCII, 、 and ，) — a pasted "web, docker" adds two tags. */
    fun pieces(raw: String): List<String> = raw.split(SEP).map { clean(it) }.filter { it.isNotEmpty() }

    /** Adds one tag. Case-insensitive duplicates are refused (the existing spelling stays). */
    fun add(tags: List<String>, raw: String): AddResult {
        val t = clean(raw)
        if (t.isEmpty()) return AddResult(Status.EMPTY, tags)
        if (length(t) > MAX_LEN) return AddResult(Status.TOO_LONG, tags)
        if (tags.any { it.equals(t, ignoreCase = true) }) return AddResult(Status.DUPLICATE, tags)
        if (tags.size >= MAX_TAGS) return AddResult(Status.FULL, tags)
        return AddResult(Status.OK, tags + t, listOf(t))
    }

    /**
     * Adds every comma-separated piece of [raw] in order. Status = OK when all were added, else the first problem met
     * (pieces before it are kept, as typed).
     */
    fun addAll(tags: List<String>, raw: String): AddResult {
        val ps = pieces(raw)
        if (ps.isEmpty()) return AddResult(Status.EMPTY, tags)
        var cur = tags
        val added = ArrayList<String>()
        var status = Status.OK
        for (p in ps) {
            val r = add(cur, p)
            if (r.status == Status.OK) { cur = r.tags; added.addAll(r.added) } else if (status == Status.OK) status = r.status
        }
        return AddResult(status, cur, added)
    }

    /** Suggestions: tags in use on other hosts, not on this one; prefix matches first, then substring; ≤ [max]. */
    fun suggest(all: List<String>, current: List<String>, typed: String, max: Int = 8): List<String> {
        val q = clean(typed).lowercase()
        val free = all.filter { a -> current.none { it.equals(a, ignoreCase = true) } }
        if (q.isEmpty()) return free.take(max)
        val pre = free.filter { it.lowercase().startsWith(q) }
        val mid = free.filter { !it.lowercase().startsWith(q) && it.lowercase().contains(q) }
        return (pre + mid).take(max)
    }

    /** Host card line: the first [max] tags and how many more ("+N"). */
    fun line(tags: List<String>, max: Int = 2): Pair<List<String>, Int> =
        tags.take(max) to (tags.size - max).coerceAtLeast(0)
}

/** Filter chip keys for the Hosts tab: All · Pinned · groups · tags. */
object HostFilters {
    const val ALL = "all"
    const val PINNED = "pinned"
    const val GROUP = "g:"
    const val TAG = "t:"

    fun matches(h: Host, f: String): Boolean = when {
        f == PINNED -> h.pinned
        f.startsWith(GROUP) -> h.group == f.removePrefix(GROUP)
        f.startsWith(TAG) -> f.removePrefix(TAG).let { t -> h.tags.any { it.equals(t, ignoreCase = true) } }
        else -> true
    }

    /** Distinct groups in use, sorted case-insensitively. */
    fun groups(hosts: List<Host>): List<String> = hosts.mapNotNull { it.group }.distinct().sortedBy { it.lowercase() }

    /** Tags in use with how many hosts carry each (case variants merged, first spelling wins), sorted by name. */
    fun tagCounts(hosts: List<Host>): List<Pair<String, Int>> {
        val name = LinkedHashMap<String, String>()
        val count = HashMap<String, Int>()
        for (h in hosts) for (t in h.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) {
            val k = t.lowercase()
            name.putIfAbsent(k, t)
            count[k] = (count[k] ?: 0) + 1
        }
        return name.entries.sortedBy { it.key }.map { it.value to (count[it.key] ?: 0) }
    }

    /** [f] if it still selects something that exists among [hosts]; else [ALL] (a renamed group, a removed tag). */
    fun valid(f: String, hosts: List<Host>): String = when {
        f == PINNED -> if (hosts.any { it.pinned }) f else ALL
        f.startsWith(GROUP) -> if (hosts.any { it.group == f.removePrefix(GROUP) }) f else ALL
        f.startsWith(TAG) -> if (hosts.any { h -> HostFilters.matches(h, f) }) f else ALL
        else -> ALL
    }

    /** Chips show when there is anything to filter by (pins, groups or tags). */
    fun chipsWanted(hosts: List<Host>): Boolean = hosts.any { it.pinned || it.group != null || it.tags.isNotEmpty() }
}

/** Jump-route editing (P-5: ≤ 3 hops; a hop can't itself use a Jump route; never the host itself). */
object JumpChain {
    const val MAX = Route.Jump.MAX_HOPS

    /** Hosts offered as the next hop: saved, not [selfId], not already in [chosen], own route not Jump; by name. */
    fun candidates(all: List<Host>, selfId: String, chosen: List<String>): List<Host> =
        all.filter { it.id != selfId && it.id !in chosen && it.route !is Route.Jump }
            .sortedBy { it.displayName.lowercase() }

    fun add(via: List<String>, id: String): List<String> = if (via.size >= MAX || id in via) via else via + id

    fun remove(via: List<String>, index: Int): List<String> =
        if (index !in via.indices) via else via.filterIndexed { i, _ -> i != index }

    /** Moves the hop at [from] by [delta] (−1 = earlier, +1 = later); out of range = unchanged. */
    fun move(via: List<String>, from: Int, delta: Int): List<String> {
        val to = from + delta
        if (from !in via.indices || to !in via.indices) return via
        val m = via.toMutableList()
        val x = m.removeAt(from)
        m.add(to, x)
        return m
    }

    /** Labels for the live chain line: phone, each hop (null = no longer saved), the target. */
    fun parts(via: List<String>, lookup: (String) -> Host?): List<Host?> = via.map(lookup)
}

/** The port-forward add/edit form: text fields → a [ForwardSpec] + field errors (ForwardSpec.validate + duplicates). */
object ForwardForm {
    const val MAX_LABEL = 40

    class Result(val spec: ForwardSpec, val errors: List<ForwardFieldError>) {
        fun error(f: ForwardField): ParseError? = errors.firstOrNull { it.field == f }?.error
        val ok: Boolean get() = errors.isEmpty()
    }

    /** Digits only (spaces trimmed); anything else = −1, which validate() reports as out of range. */
    fun port(text: String): Int {
        val t = text.trim()
        if (t.isEmpty() || t.length > 5 || t.any { it !in '0'..'9' }) return -1
        return t.toInt()
    }

    /** "[::1]" / "host" as typed, brackets dropped for storage. */
    fun destHost(text: String): String = text.trim().removePrefix("[").removeSuffix("]")

    fun build(
        id: String, kind: ForwardKind, bind: String, destHost: String, destPort: String, label: String,
        autoStart: Boolean, others: List<ForwardSpec>,
    ): Result {
        val local = kind == ForwardKind.LOCAL
        val spec = ForwardSpec(
            id = id, kind = kind, bindPort = port(bind),
            destHost = if (local) destHost(destHost) else "",
            destPort = if (local) port(destPort).coerceAtLeast(0) else 0,
            label = label.trim().take(MAX_LABEL), autoStart = autoStart,
        )
        val errs = ArrayList(spec.validate())
        if (errs.none { it.field == ForwardField.BIND_PORT } && others.any { it.id != id && it.bindPort == spec.bindPort }) {
            errs.add(ForwardFieldError(ForwardField.BIND_PORT, ParseError(ParseErrorCode.FORWARD_DUP_PORT, spec.bindPort.toString())))
        }
        return Result(spec, errs)
    }

    /** Destination as shown: IPv6 in brackets. */
    fun dest(spec: ForwardSpec): String =
        (if (spec.destHost.contains(':')) "[${spec.destHost}]" else spec.destHost) + ":" + spec.destPort

    /** Suggested local port for a new forward: the first free one from 8080 (Local) / 1080 (SOCKS), then upwards. */
    fun suggestPort(kind: ForwardKind, others: List<ForwardSpec>): Int {
        val used = others.map { it.bindPort }.toHashSet()
        var p = if (kind == ForwardKind.DYNAMIC) 1080 else 8080
        while (p in used && p < 65535) p++
        return p
    }

    /** polish04: what the add / edit form holds, as typed (the text of each field, the kind, the switch). */
    data class Draft(
        val kind: ForwardKind, val bind: String, val destHost: String, val destPort: String, val label: String,
        val autoStart: Boolean,
    )

    /**
     * polish04 (discard guard): true when closing the form would drop something — a field differs from what the form
     * opened with (a new form: anything typed; an edit: any field changed). Text is compared trimmed, as [build] reads it,
     * and the destination only for a Local forward (SOCKS hides it and never saves it). The local port's hint (the
     * suggested port) is not text, so an untouched new form is unchanged.
     */
    fun changed(start: Draft, now: Draft): Boolean {
        if (start.kind != now.kind || start.autoStart != now.autoStart) return true
        if (start.bind.trim() != now.bind.trim() || start.label.trim() != now.label.trim()) return true
        return now.kind == ForwardKind.LOCAL &&
            (start.destHost.trim() != now.destHost.trim() || start.destPort.trim() != now.destPort.trim())
    }
}
