package com.lulabs.consolu.ui.files

import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.files.model.Perms
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import java.time.ZoneId
import com.lulabs.consolu.ui.files.model.ModeMix
import com.lulabs.consolu.ui.files.model.Fmt as FFmt
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.2 Files (lane files-ui): Properties — facts (path, type, size, modified, link target), then the
 * permission grid (Owner / Group / Others × Read / Write / Execute, 48dp cells) kept in sync with an octal field,
 * the special bits, owner + group fields (name or numeric id, resolved on the server) and plain-language warnings
 * before Apply. Several items: one grid, applied to each. As root the button says so.
 */
class PropsSheet(private val a: FilesActivity, private val items: List<RemoteEntry>) {
    private val sh = Sheet(a.stage)
    private val one = items.singleOrNull()
    // fix11 N8: several items with different modes: the grid starts from the first item Apply really changes (links are
    // skipped), and [mixNote] says how many modes there are and what Apply sets them all to.
    private val mix = items.map { ModeMix.Item(it.permissions, it.type == EntryType.SYMLINK) }
    private val before = ModeMix.seed(mix)
    private val modes = ModeMix.distinct(mix)
    private var mixNote: TextView? = null
    private var perms = before
    private val isDir = items.all { it.isDirectoryLike }
    private val cells = HashMap<Pair<Perms.Who, Perms.Bit>, Cell>()
    private val special = HashMap<Int, CheckRow>()
    private lateinit var octal: FieldRow
    private lateinit var warnBox: LinearLayout
    private lateinit var owner: FieldRow
    private lateinit var group: FieldRow
    private lateinit var apply: TextView
    private lateinit var applySpin: View
    private var syncing = false
    private var busy = false

    fun show() {
        val ctx = a
        if (one != null) {
            sh.header(a.getString(R.string.fl_props_title), null, FilesUi.tile(ctx, one, 52, 15f, R.color.cl_surface))
            // 1.0 fix41 (fix40 REQUEST, SEC39-3 class): the path is server text too — shown through Names.visible (display only;
            // operations keep one.path)
            fact(R.string.fl_props_path, com.lulabs.consolu.ui.files.model.Names.visible(one.path), mono = true)
            fact(R.string.fl_props_type, FilesUi.kindLabel(ctx, one), mono = false)
            if (one.type == EntryType.FILE) fact(R.string.fl_props_size, a.getString(R.string.fl_props_size_value, FFmt.size(one.size), FFmt.grouped(one.size)), mono = false)
            fact(R.string.fl_props_modified, FFmt.fullDate(one.mtimeSec, ZoneId.systemDefault()), mono = false)
            // fix40 (SEC39-3): server text, shown through Names.visible (display only)
            one.linkTarget?.let { fact(R.string.fl_props_link, com.lulabs.consolu.ui.files.model.Names.visible(it), mono = true) }
        } else {
            sh.header(Fmt.plural(a, R.plurals.fl_props_many, items.size, items.size), a.getString(R.string.fl_props_many_note))
        }

        // permissions grid
        section(R.string.fl_props_perms)
        val grid = Ui.vbox(ctx)
        // files10 (1.0 P-1, Text size Largest = 2.0×): the Owner / Group / Others column fits its longest label (76 dp at
        // 1.0×, where 「擁有者」 / "Others" wrapped mid-word at 2.0×), at most 40 % of the screen so the 48 dp cells keep room.
        val whoViews = Perms.Who.values().map { w -> Ui.text(ctx, whoLabel(w), Type.Style(14f, 600)) }
        val unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val labelW = minOf(maxOf(dp(ctx, 76), whoViews.maxOf { it.measure(unspec, unspec); it.measuredWidth + dp(ctx, 6) }),
            (ctx.resources.displayMetrics.widthPixels * 0.4f).toInt())
        val head = Ui.hbox(ctx)
        head.addView(View(ctx), lp(labelW, 1))
        for (b in Perms.Bit.values()) head.addView(FilesUi.shrinkToFit(Ui.text(ctx, bitLabel(b), Type.Style(12.5f, 600), R.color.cl_muted).apply {
            // files10 (P-1): a column name wider than its cell at 2.0× ("Execute") shrinks to fit instead of breaking mid-word
            gravity = Gravity.CENTER
        }), lp(0, WRAP, 1f))
        grid.addView(head, lp(MATCH, WRAP).m(ctx, 0, 0, 0, 2))
        for ((i, w) in Perms.Who.values().withIndex()) {
            val r = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
            r.addView(whoViews[i], lp(labelW, WRAP))
            for (b in Perms.Bit.values()) {
                val c = Cell(w, b)
                cells[w to b] = c
                r.addView(c, lp(0, dp(ctx, 48), 1f).m(ctx, 3, 3, 3, 3))
            }
            grid.addView(r, lp(MATCH, WRAP))
        }
        sh.body.addView(grid, lp(MATCH, WRAP).m(ctx, 20, 0, 20, 6))
        if (items.size > 1 && modes > 1) mixNote = Ui.text(ctx, "", Type.BODY_SM, R.color.cl_muted).also {
            sh.body.addView(it, lp(MATCH, WRAP).m(ctx, 20, 0, 20, 4))
        }

        // octal + specials
        octal = FieldRow(ctx, a.getString(R.string.fl_props_octal), mono = true).number().ime(EditorInfo.IME_ACTION_DONE)
        octal.edit.filters = arrayOf<android.text.InputFilter>(android.text.InputFilter.LengthFilter(4))
        // fix10b RC9-E07: Sheet.announce() focuses (and opens the keyboard on) the first EditText not tagged "nofocus". The
        // grid is the main control here; Octal / Owner / Group take focus only when tapped.
        octal.edit.tag = "nofocus"
        octal.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (syncing) return
                val v = Perms.parseOctal(s?.toString() ?: "")
                if (v == null) { octal.error(if ((s?.length ?: 0) >= 3) a.getString(R.string.fl_octal_invalid) else null); renderApply(); return }
                octal.error(null); perms = v; render(fromOctal = true)
            }
        })
        sh.body.addView(octal, lp(MATCH, WRAP).m(ctx, 20, 6, 20, 0))
        section(R.string.fl_perm_special)
        for ((bit, label) in listOf(Perms.SETUID to R.string.fl_perm_setuid, Perms.SETGID to R.string.fl_perm_setgid, Perms.STICKY to R.string.fl_perm_sticky)) {
            val cr = CheckRow(a.getString(label)) { on -> perms = Perms.withSpecial(perms, bit, on); render() }
            special[bit] = cr
            sh.body.addView(cr, lp(MATCH, WRAP))
        }

        // owner / group
        section(R.string.fl_props_owner)
        val ownerRow = Ui.hbox(ctx)
        owner = FieldRow(ctx, a.getString(R.string.fl_props_owner), mono = true).plainAscii().hint(a.getString(R.string.fl_owner_hint))
        group = FieldRow(ctx, a.getString(R.string.fl_props_group), mono = true).plainAscii().hint(a.getString(R.string.fl_owner_hint))
        owner.edit.tag = "nofocus"; group.edit.tag = "nofocus" // fix10b RC9-E07
        val first = items.first()
        val sameOwner = items.all { it.uid == first.uid }
        val sameGroup = items.all { it.gid == first.gid }
        // fix40 (SEC39-3): the start values are server names, shown through Names.visible; ownerStart / groupStart are read
        // back from the fields, so an untouched field is still "no change", and resolve() keeps comparing the RAW names
        if (sameOwner) owner.setValue(com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(first.ownerName, first.uid)))
        if (sameGroup) group.setValue(com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(first.groupName, first.gid)))
        val ownerStart = owner.edit.text.toString(); val groupStart = group.edit.text.toString()
        ownerRow.addView(owner, lp(0, WRAP, 1f).m(ctx, 0, 0, 6, 0))
        ownerRow.addView(group, lp(0, WRAP, 1f).m(ctx, 6, 0, 0, 0))
        sh.body.addView(ownerRow, lp(MATCH, WRAP).m(ctx, 20, 0, 20, 0))
        val tw = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable?) { renderApply() }
        }
        owner.edit.addTextChangedListener(tw); group.edit.addTextChangedListener(tw)

        // fix10 SHOULD-2-02: links are never changed (chmod AND chown would follow them to their target); say so up front.
        if (items.any { it.type == EntryType.SYMLINK }) sh.body.addView(Ui.text(ctx, a.getString(R.string.fl_props_links_note),
            Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 20, 8, 20, 0))

        warnBox = Ui.vbox(ctx)
        sh.body.addView(warnBox, lp(MATCH, WRAP).m(ctx, 20, 10, 20, 0))
        sh.body.addView(Ui.space(ctx, 0, 6))

        apply = Controls.primary(ctx, a.getString(if (a.asRoot) R.string.fl_props_apply_root else R.string.fl_props_apply)) {
            submit(ownerStart, groupStart)
        }
        // fix10 N9: while Apply runs it keeps full contrast and shows a spinner instead of fading.
        val applyBox = FrameLayout(ctx)
        applyBox.addView(apply, Ui.flp(MATCH, WRAP))
        applySpin = com.lulabs.consolu.ui.kit.spinner(ctx, 20, R.color.cl_on_accent).apply { visibility = View.GONE }
        applyBox.addView(applySpin, Ui.flp(dp(ctx, 20), dp(ctx, 20), Gravity.CENTER_VERTICAL or Gravity.END).m(ctx, 0, 0, 18, 0))
        sh.footer.addView(applyBox, lp(MATCH, WRAP).m(ctx, 20, 8, 20, 12))
        render()
        sh.show()
    }

    private fun bitLabel(b: Perms.Bit) = a.getString(when (b) {
        Perms.Bit.READ -> R.string.fl_perm_read; Perms.Bit.WRITE -> R.string.fl_perm_write
        Perms.Bit.EXEC -> if (isDir) R.string.fl_perm_exec_dir else R.string.fl_perm_exec
    })
    private fun whoLabel(w: Perms.Who) = a.getString(when (w) {
        Perms.Who.USER -> R.string.fl_perm_user; Perms.Who.GROUP -> R.string.fl_perm_group; Perms.Who.OTHER -> R.string.fl_perm_other
    })

    /**
     * 1.0 fix41 (dev-phone-vc39b FAIL-7 「Modifie / d」 at 2.0×, from a fixed 92 dp label column): the column fits the longest
     * WORD of any fact label (+ 6 dp, at least 92 dp), at most 40 % of the screen (the permissions grid's rule); when even that
     * is too narrow, each label goes above its value instead of breaking a word. null = stacked.
     */
    private val factLabelW: Int? by lazy {
        val probe = Ui.text(a, "", Type.BODY_SM)
        val longest = FACT_LABELS.flatMap { com.lulabs.consolu.ui.kit.FitRules.words(a.getString(it)) }
            .maxOfOrNull { kotlin.math.ceil(probe.paint.measureText(it).toDouble()).toInt() } ?: 0
        com.lulabs.consolu.ui.kit.FitRules.labelColumn(longest, dp(a, 6), dp(a, 92), (a.resources.displayMetrics.widthPixels * 0.4f).toInt())
    }

    private fun fact(label: Int, value: String, mono: Boolean) {
        val w = factLabelW
        val r = if (w != null) Ui.hbox(a).apply { gravity = Gravity.TOP } else Ui.vbox(a)
        Ui.pad(r, 20, 6, 20, 6)
        r.addView(Ui.text(a, a.getString(label), Type.BODY_SM, R.color.cl_muted), if (w != null) lp(w, WRAP) else lp(MATCH, WRAP).m(a, 0, 0, 0, 2))
        val v = if (mono) Ui.monoText(a, value, 13f, R.color.cl_text) else Ui.text(a, value, Type.BODY_SM)
        v.setTextIsSelectable(true)
        r.addView(v, if (w != null) lp(0, WRAP, 1f) else lp(MATCH, WRAP))
        sh.body.addView(r, lp(MATCH, WRAP))
    }

    private companion object {
        /** 1.0 fix41: every label [fact] can show (the column fits the longest word of all of them, so the rows line up). */
        val FACT_LABELS = intArrayOf(R.string.fl_props_path, R.string.fl_props_type, R.string.fl_props_size,
            R.string.fl_props_modified, R.string.fl_props_link)
    }

    private fun section(label: Int) {
        sh.body.addView(Ui.text(a, a.getString(label), Type.SECTION, R.color.cl_muted).apply { isAccessibilityHeading = true },
            lp(MATCH, WRAP).m(a, 20, 14, 20, 6))
    }

    private fun render(fromOctal: Boolean = false) {
        for ((k, c) in cells) c.set(Perms.has(perms, k.first, k.second))
        for ((bit, cr) in special) cr.set(perms and bit != 0)
        if (!fromOctal) { syncing = true; octal.setValue(Perms.octal(perms)); octal.error(null); syncing = false }
        mixNote?.text = Fmt.plural(a, R.plurals.fl_props_mixed, modes, modes, Perms.octal(perms))
        warnBox.removeAllViews()
        for (w in Perms.warnings(before, perms, isDir)) {
            val row = Ui.hbox(a).apply { gravity = Gravity.TOP }
            row.background = Ui.round(a, Ui.over(Ui.color(a, R.color.cl_access_soft), Ui.color(a, R.color.cl_surface)), 12f)
            Ui.pad(row, 12, 10, 12, 10)
            row.addView(Ui.image(a, R.drawable.ic_cl_alert, R.color.cl_access, 18), lp(dp(a, 18), dp(a, 18)).m(a, 0, 1, 10, 0))
            row.addView(Ui.text(a, a.getString(when (w) {
                Perms.Warning.WORLD_WRITABLE -> R.string.fl_warn_world
                Perms.Warning.LOSES_OWNER_READ -> R.string.fl_warn_owner_read
                Perms.Warning.SPECIAL_BITS -> R.string.fl_warn_special
            }), Type.BODY_SM, R.color.cl_access), lp(0, WRAP, 1f))
            warnBox.addView(row, lp(MATCH, WRAP).m(a, 0, 0, 0, 8))
        }
        renderApply()
    }

    private fun renderApply() {
        if (!::apply.isInitialized) return
        val ok = Perms.parseOctal(octal.edit.text?.toString() ?: "") != null
        apply.alpha = if (ok || busy) 1f else 0.45f
        if (::applySpin.isInitialized) applySpin.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun submit(ownerStart: String, groupStart: String) {
        if (busy) return
        val o = Perms.parseOctal(octal.edit.text?.toString() ?: "") ?: run { Haptics.reject(apply); octal.focus(); return }
        perms = o
        val ownerNew = owner.edit.text.toString().trim().takeIf { it.isNotEmpty() && it != ownerStart }
        val groupNew = group.edit.text.toString().trim().takeIf { it.isNotEmpty() && it != groupStart }
        val permsChanged = items.any { (it.permissions and Perms.MASK) != perms }
        if (!permsChanged && ownerNew == null && groupNew == null) { a.stage.snack(a.getString(R.string.fl_props_nothing)); sh.dismiss(); return }
        val fs = a.requireClient() ?: return
        busy = true; renderApply()
        val target = perms
        Bg.run({ applyAll(fs, target, permsChanged, ownerNew, groupNew) }) { r ->
            busy = false; renderApply()
            val msg = r.getOrNull()
            if (msg == null) {
                val e = r.exceptionOrNull()
                val text = when (e) {
                    is NoSuchId -> a.getString(if (e.group) R.string.fl_no_group else R.string.fl_no_user, e.name)
                    is ChownFailed -> a.getString(R.string.fl_chown_failed, FilesUi.errText(a, e.cause))
                    else -> a.getString(R.string.fl_chmod_failed, FilesUi.errText(a, e))
                }
                a.stage.snack(text)
                return@run
            }
            sh.dismiss()
            a.stage.snack(msg)
            a.refresh()
        }
    }

    private class NoSuchId(val name: String, val group: Boolean) : RuntimeException()
    private class ChownFailed(cause: Throwable) : RuntimeException(cause)

    /** Off main. Returns the snack text. Names resolve through the server (idNames on uid/gid candidates, else numeric). */
    private fun applyAll(fs: RemoteFs, target: Int, permsChanged: Boolean, ownerNew: String?, groupNew: String?): String {
        // fix10 SHOULD-2-02: chown / chgrp skip links exactly like chmod (SETSTAT follows a link to its target, which in
        // root mode could be any file). lsetstat isn't exposed by core this round, so links are skipped and the snack says so.
        val links = items.count { it.type == EntryType.SYMLINK }
        if (links == items.size) return a.getString(R.string.fl_props_links_only)
        val skipped = if (links > 0) FilesUi.sep(a) + Fmt.plural(a, R.plurals.fl_links_skipped, links, links) else ""
        if (permsChanged) for (e in items) {
            if (e.type == EntryType.SYMLINK) continue // chmod follows links on most servers: never change a target by accident
            fs.setPermissions(e.path, (e.permissions and Perms.MASK.inv()) or target)
        }
        var uid = -1; var gid = -1
        if (ownerNew != null) uid = resolve(ownerNew, group = false)
        if (groupNew != null) gid = resolve(groupNew, group = true)
        if (uid >= 0 || gid >= 0) {
            try {
                for (e in items) { if (e.type == EntryType.SYMLINK) continue; fs.setOwner(e.path, uid, gid) }
            } catch (x: Exception) { throw ChownFailed(x) }
            return a.getString(R.string.fl_owner_applied, listOfNotNull(ownerNew, groupNew).joinToString(":")) + skipped
        }
        return a.getString(R.string.fl_props_applied, Perms.octal(target)) + skipped
    }

    /** Numeric = as is. A name: match it against names the listing already knows, else ask the server via `id`. */
    private fun resolve(s: String, group: Boolean): Int {
        s.toIntOrNull()?.let { if (it >= 0) return it }
        for (e in a.all) {
            if (!group && e.ownerName == s) return e.uid
            if (group && e.groupName == s) return e.gid
        }
        val c = a.conn
        if (c != null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var out: String? = null
            val cmd = (if (group) "getent group " else "id -u ") + com.lulabs.consolu.core.sftp.SftpPaths.shellQuote(s)
            a.runOnUiThread { FilesHub.exec(c, cmd, 8_000) { o -> out = o; latch.countDown() } }
            latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
            val v = out?.trim()
            val id = if (group) v?.split(':')?.getOrNull(2)?.toIntOrNull() else v?.toIntOrNull()
            if (id != null) return id
        }
        throw NoSuchId(s, group)
    }

    /** One permission cell: 48dp, check glyph on accent-text when on, outlined when off. */
    private inner class Cell(val who: Perms.Who, val bit: Perms.Bit) : FrameLayout(a) {
        private val iv = ImageView(a)
        private var on = false
        init {
            addView(iv, Ui.flp(dp(a, 20), dp(a, 20), android.view.Gravity.CENTER))
            isClickable = true; isFocusable = true
            setOnClickListener {
                perms = Perms.with(perms, who, bit, !on); Haptics.toggle(it, !on); render()
            }
        }
        fun set(v: Boolean) {
            on = v
            val ctx = a
            background = Ui.ripple(ctx, if (v) Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 12f)
                else Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 12f, Ui.color(ctx, R.color.cl_muted), 1.5f), 12f, true)
            iv.setImageDrawable(if (v) Ui.icon(ctx, R.drawable.ic_cl_check_b, R.color.cl_surface) else null)
            contentDescription = a.getString(R.string.fl_perm_cell_a11y, whoLabel(who), bitLabel(bit))
            // fix10b RC9-E08: a checkable cell (TalkBack: "Owner, Read, checkbox, checked"); no stateDescription, which would
            // replace the checked / not checked state TalkBack reads from the node.
            stateDescription = null
        }

        override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = android.widget.CheckBox::class.java.name
            info.isCheckable = true
            info.isChecked = on
        }

        override fun onInitializeAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent) {
            super.onInitializeAccessibilityEvent(event)
            event.className = android.widget.CheckBox::class.java.name
            event.isChecked = on // the click event (sent after the listener ran) carries the new state
        }
    }

    private inner class CheckRow(label: String, val onToggle: (Boolean) -> Unit) : LinearLayout(a) {
        private val sw = com.lulabs.consolu.ui.kit.CSwitch(a)
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            Ui.pad(this, 20, 0, 8, 0)
            minimumHeight = dp(a, 52)
            addView(Ui.monoText(a, label, 14f, R.color.cl_text), lp(0, WRAP, 1f))
            addView(sw)
            sw.onUserToggle = { _, v -> onToggle(v) }
            Ui.clickable(this, 0f, neutral = true) { sw.toggle(); onToggle(sw.isChecked) }
        }
        fun set(v: Boolean) { if (sw.isChecked != v) sw.isChecked = v }
    }
}
