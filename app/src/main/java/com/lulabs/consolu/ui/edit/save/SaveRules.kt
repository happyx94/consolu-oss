package com.lulabs.consolu.ui.edit.save

import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.DiffLine
import com.lulabs.consolu.core.edit.Hunk
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.ValidatorSpec

/*
 * Consolu 0.3 "Edit" (lane editor-save): the pure rules behind Review and the result sheet. No android.* here, so they
 * run on a plain JVM (the lane's check harness lives outside the source tree: build-manual/editor-save-check/).
 * Nothing here logs or keeps file content.
 */

/**
 * Review renders a long diff in pages so a 1 MiB file with thousands of changed lines never freezes the screen: at most
 * [PAGE_LINES] diff rows per page (a hunk bigger than a page is split; its next part gets its own card, "continued").
 * "Show N more" adds the next page.
 */
internal object DiffPager {
    const val PAGE_LINES = 400
    /** A line longer than this is cut in the diff (the editor still has all of it): minified JSON can be one 1 MiB line. */
    const val MAX_LINE_CHARS = 2000

    /** One card's worth: lines [from, to) of hunk [hunk]; [continued] = it doesn't start at the hunk's first line. */
    class Part(val hunk: Int, val from: Int, val to: Int) {
        val continued: Boolean get() = from > 0
        override fun toString() = "Part($hunk, $from..$to)"
    }

    class Cursor(val hunk: Int = 0, val line: Int = 0)

    /** The parts of the next page starting at [at]; empty when [at] is past the end. */
    fun page(hunks: List<Hunk>, at: Cursor, budget: Int = PAGE_LINES): Pair<List<Part>, Cursor> {
        val out = ArrayList<Part>()
        var h = at.hunk
        var l = at.line
        var left = budget.coerceAtLeast(1)
        while (h < hunks.size && left > 0) {
            val n = hunks[h].lines.size
            if (l >= n) { h++; l = 0; continue }
            val take = minOf(left, n - l)
            out += Part(h, l, l + take)
            left -= take
            l += take
            if (l >= n) { h++; l = 0 }
        }
        return out to Cursor(h, l)
    }

    fun done(hunks: List<Hunk>, c: Cursor): Boolean = c.hunk >= hunks.size

    /** Hunks not yet shown at all, plus 1 when the cursor sits inside a hunk (its rest still to come). */
    fun hunksLeft(hunks: List<Hunk>, c: Cursor): Int = if (done(hunks, c)) 0 else hunks.size - c.hunk

    /** Changed (DEL/ADD) rows not yet shown. */
    fun changedLeft(hunks: List<Hunk>, c: Cursor): Int {
        var n = 0
        for (i in c.hunk until hunks.size) {
            val ls = hunks[i].lines
            for (j in (if (i == c.hunk) c.line else 0) until ls.size) if (ls[j].kind != com.lulabs.consolu.core.edit.DiffKind.SAME) n++
        }
        return n
    }

    /**
     * The line range a card header shows ("lines 11–15"): the new side, or the old side for a pure deletion. For a
     * split hunk, the part's own first..last numbered line on that side. Returns (first, last); first == last = one line.
     */
    fun range(h: Hunk, p: Part): Pair<Int, Int> {
        val ls = h.lines.subList(p.from, p.to)
        val useNew = ls.any { it.newNo > 0 }
        val nums = ls.map { if (useNew) it.newNo else it.oldNo }.filter { it > 0 }
        if (nums.isEmpty()) return 0 to 0
        return nums.first() to nums.last()
    }

    /** Gutter number for a row: DEL → old number, ADD / SAME → new number (mock 07: one number column). */
    fun number(l: DiffLine): Int = if (l.kind == com.lulabs.consolu.core.edit.DiffKind.DEL) l.oldNo else l.newNo

    /** Widest gutter number on the page (for a fixed-width column). */
    fun digits(hunks: List<Hunk>, parts: List<Part>): Int {
        var max = 1
        for (p in parts) for (i in p.from until p.to) max = maxOf(max, number(hunks[p.hunk].lines[i]))
        return max.toString().length.coerceAtLeast(2)
    }
}

internal object SaveRules {
    /** D-9 needsRoot: the save goes through the root channel, or the file's owner isn't the login user. */
    fun needsRoot(o: Opened): Boolean = o.viaRoot || !o.ownerIsLoginUser

    fun serverChecks(specs: List<ValidatorSpec>): List<ValidatorSpec> = specs.filter { it.mode != CheckMode.LOCAL }
    fun localSpec(specs: List<ValidatorSpec>): ValidatorSpec? = specs.firstOrNull { it.mode == CheckMode.LOCAL }

    /**
     * A command template as the user reads it in Review: placeholders shown as the real file / folder, `{temp}` as a
     * short marker ([tempLabel], e.g. "‹temp copy›"), and "sudo " in front when the checks run with sudo.
     * secfix03 (RC14-E04): the plain command(s) from Validators.displayCommands — never `sudo if command -v …` — with a
     * fallback joined by [orFmt] (R.string.ed_sv_cmd_or, "%1$s (or %2$s)"). What runs is unchanged (Validators.wrap).
     */
    fun display(template: String, file: String, dir: String, tempLabel: String, sudo: Boolean, orFmt: String = "%1\$s (or %2\$s)"): String {
        val cmds = com.lulabs.consolu.core.edit.Validators.displayCommands(template, sudo) {
            it.replace("{file}", file).replace("{dir}", dir).replace("{temp}", tempLabel)
        }
        return cmds.drop(1).fold(cmds.first()) { acc, alt -> String.format(orFmt, acc, alt) }
    }

    /**
     * The short tool command for titles ("Saved, but nginx -t found a problem"): the first two words of the template,
     * leaving out placeholders and the options after the first one ("sshd -t -f {temp}" → "sshd -t",
     * "caddy validate --config {temp} …" → "caddy validate", "docker compose -f {temp} …" → "docker compose").
     */
    fun shortTool(template: String): String {
        val words = template.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val out = ArrayList<String>()
        out += words[0]
        if (words.size > 1 && !words[1].contains('{') && !words[1].contains('/') && words[1].length <= 24) out += words[1]
        return out.joinToString(" ").take(40)
    }

    /** "644" from a mode (permission bits only). */
    fun octal(mode: Int): String = Integer.toOctalString(mode and 0xFFF).padStart(3, '0')

    /** "root:root", "consolu:consolu", or uid:gid when the names are unknown (0 → root). */
    fun owner(name: String?, group: String?, uid: Int, gid: Int): String {
        val u = name ?: if (uid == 0) "root" else uid.toString()
        val g = group ?: if (gid == 0) "root" else gid.toString()
        return "$u:$g"
    }

    fun basename(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

    fun parent(path: String): String {
        val p = path.trimEnd('/')
        val i = p.lastIndexOf('/')
        return when { i < 0 -> "."; i == 0 -> "/"; else -> p.substring(0, i) }
    }

    /** The steps the progress list shows for these options, in run order (D-10). */
    fun plannedSteps(local: Boolean, pre: Boolean, backup: Boolean, post: Boolean): List<StepId> {
        val s = ArrayList<StepId>()
        s += StepId.CONFLICT
        if (local) s += StepId.LOCAL_CHECK
        if (pre) s += StepId.PRE_CHECK
        if (backup) s += StepId.BACKUP
        s += StepId.WRITE
        if (post) s += StepId.POST_CHECK
        s += StepId.VERIFY
        return s
    }

    /** The first server check step that said FAILED (pre or post), else null. */
    fun failedCheck(steps: List<Step>): Step? =
        steps.firstOrNull { (it.id == StepId.PRE_CHECK || it.id == StepId.POST_CHECK) && it.status == StepStatus.FAILED }

    /** The server check that couldn't run because the tool is missing (D-9 NOT_AVAILABLE), else null. */
    fun missingCheck(steps: List<Step>): Step? =
        steps.firstOrNull { (it.id == StepId.PRE_CHECK || it.id == StepId.POST_CHECK) && it.status == StepStatus.NOT_AVAILABLE }

    fun passedChecks(steps: List<Step>): List<Step> =
        steps.filter { (it.id == StepId.PRE_CHECK || it.id == StepId.POST_CHECK) && it.status == StepStatus.OK }

    /**
     * saveux03 S5: the service that keeps running the old config until it reloads, for "The new version is on the server
     * now. nginx keeps running the old one until it reloads." (not ValidatorSpec.tool: systemd's tool is systemd-analyze).
     */
    fun serviceName(spec: ValidatorSpec?): String = when (spec?.id) {
        null -> ""
        "sshd", "sshd-dropin" -> "sshd"
        "systemd" -> "systemd"
        else -> spec.tool
    }

    /** saveux03 S7: the "when it runs" lines under the check command (pre-save first, one per distinct mode). */
    enum class CheckWhen { PRE, POST, POST_NO_BACKUP }

    fun checkTiming(specs: List<ValidatorSpec>, backup: Boolean): List<CheckWhen> {
        val out = ArrayList<CheckWhen>()
        if (specs.any { it.mode == CheckMode.PRE_SAVE_TEMP }) out += CheckWhen.PRE
        if (specs.any { it.mode == CheckMode.POST_SAVE }) out += if (backup) CheckWhen.POST else CheckWhen.POST_NO_BACKUP
        return out
    }

    /**
     * saveux03 N9: the Review breakdown, in order changed · added · removed, zero counts dropped. Kind 0/1/2 = changed /
     * added / removed. The first item carries the unit ("1 line changed · 2 added"); totals elsewhere say "changes".
     */
    fun statItems(changed: Int, added: Int, removed: Int): List<Pair<Int, Int>> =
        listOf(0 to changed, 1 to added, 2 to removed).filter { it.second > 0 }

    /** Output box text: capped so a runaway tool can't build a 10 MB TextView (the engine caps at 64 KiB already). */
    const val OUTPUT_CAP = 64 * 1024

    fun capOutput(s: String?): Pair<String, Boolean> {
        if (s == null) return "" to false
        return if (s.length > OUTPUT_CAP) s.substring(0, OUTPUT_CAP) to true else s to false
    }

    /** Output line tone for the box: 1 = good ("syntax is ok", "test is successful"), -1 = problem, 0 = plain. */
    fun tone(line: String): Int {
        val l = line.lowercase()
        return when {
            l.contains("[emerg]") || l.contains("[error]") || l.contains("error") || l.contains("failed") ||
                l.contains("invalid") || l.contains("bad configuration") || l.contains("unknown directive") -> -1
            l.contains("successful") || l.contains("syntax is ok") || l.contains("valid configuration") || l.endsWith(" ok") -> 1
            else -> 0
        }
    }
}
