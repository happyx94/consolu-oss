package com.lulabs.consolu.ui.files

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.files.model.DeleteRule
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.2 Files (lane files-ui): the small dialogs — new file / folder, rename (stem pre-selected), the
 * conflict choice (Replace / Keep both / Skip) and the delete confirm, which asks for the typed name (or count)
 * whenever a folder (recursive) or anything under /etc is involved.
 */
object FilesDialogs {

    private fun problemText(a: FilesActivity, p: Names.Problem): String = a.getString(when (p) {
        Names.Problem.EMPTY -> R.string.fl_name_empty
        Names.Problem.SLASH -> R.string.fl_name_slash
        Names.Problem.NUL -> R.string.fl_name_nul
        Names.Problem.DOT -> R.string.fl_name_dot
        Names.Problem.TOO_LONG -> R.string.fl_name_long
        Names.Problem.EXISTS -> R.string.fl_name_exists
        Names.Problem.LEADING_SPACE, Names.Problem.TRAILING_SPACE -> R.string.fl_name_space
    })

    /** Shared name field dialog. [submit] runs off main and throws on failure; the dialog stays open on error. */
    private fun nameDialog(a: FilesActivity, title: String, sub: String?, initial: String, selection: IntRange?, positive: String,
                           existing: Set<String>, current: String?, submit: (String) -> Unit, done: (String) -> Unit,
                           failText: (String, Throwable?) -> String) {
        val d = CDialog(a.stage).title(title)
        if (sub != null) d.message(sub)
        val field = FieldRow(a, a.getString(R.string.fl_name), mono = true).input(NAME_INPUT)
        field.edit.setText(initial)
        if (selection != null && selection.last < initial.length) field.edit.setSelection(selection.first, selection.last + 1)
        else field.edit.setSelection(initial.length)
        d.custom.addView(field, lp(MATCH, WRAP).m(a, 0, 4, 0, 0))
        var busy = false
        lateinit var go: TextView
        fun validate(show: Boolean): Boolean {
            val n = field.edit.text?.toString() ?: ""
            val p = Names.validate(n, existing, current)
            if (p != null) {
                if (show || p != Names.Problem.EMPTY) field.error(problemText(a, p)) else field.error(null)
                go.alpha = 0.45f
                go.stateDescription = problemText(a, p) // files10 P-2: the faded button says why it waits
                return false
            }
            field.error(null)
            field.helper(if (Names.hints(n).isNotEmpty()) a.getString(R.string.fl_name_space) else null)
            go.alpha = if (n == current) 0.45f else 1f
            go.stateDescription = if (n == current) a.getString(R.string.p10f_name_unchanged) else null
            return n != current
        }
        val submitNow = submitNow@{
            if (busy) return@submitNow
            if (!validate(true)) { Haptics.reject(field); return@submitNow }
            val n = field.edit.text.toString()
            busy = true; go.alpha = 0.45f
            Bg.run({ submit(n) }) { r ->
                busy = false
                val e = r.exceptionOrNull()
                if (e == null) { d.dismiss(); done(n) } else { go.alpha = 1f; field.error(failText(n, e)) }
            }
        }
        field.ime(EditorInfo.IME_ACTION_DONE) { submitNow() }
        d.action(a.getString(R.string.cl_cancel))
        go = d.action(positive, primary = true, dismissOnTap = false) { submitNow() }
        field.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable?) { validate(false) }
        })
        validate(false)
        d.show()
        field.focus()
    }

    fun newItem(a: FilesActivity, folder: Boolean) {
        val dir = a.path
        val fs = a.requireClient() ?: return
        if (dir.isEmpty()) return
        nameDialog(a, a.getString(if (folder) R.string.fl_new_folder else R.string.fl_new_file),
            a.getString(R.string.fl_new_in, FsPath.tilde(dir, a.conn?.home)), "", null, a.getString(R.string.fl_create),
            a.existingNames(), null,
            submit = { n ->
                val p = FsPath.join(dir, n)
                if (folder) fs.mkdir(p) else fs.upload(java.io.ByteArrayInputStream(ByteArray(0)), 0, p, ConflictPolicy.FAIL)
            },
            done = { n ->
                a.stage.snack(a.getString(R.string.fl_created, n))
                a.focusPath = null
                if (a.path == dir) { a.go(dir, highlight = FsPath.join(dir, n)) }
            },
            failText = { n, e -> a.getString(R.string.fl_create_failed, n, FilesUi.errText(a, e)) })
    }

    fun rename(a: FilesActivity, e: RemoteEntry) {
        val fs = a.requireClient() ?: return
        val dir = FsPath.parent(e.path)
        nameDialog(a, a.getString(R.string.fl_rename_title), null, e.name, Names.stemSelection(e.name, e.isDirectoryLike),
            a.getString(R.string.fl_act_rename), if (dir == a.path) a.existingNames() else emptySet(), e.name,
            submit = { n -> fs.rename(e.path, FsPath.join(dir, n), false) },
            done = { n ->
                a.stage.snack(a.getString(R.string.fl_renamed, n))
                if (a.path == dir) a.go(dir, highlight = FsPath.join(dir, n))
            },
            failText = { _, x -> a.getString(R.string.fl_rename_failed, Names.visible(e.name), FilesUi.errText(a, x)) })
    }

    /**
     * Replace / Keep both / Skip for names already in the target folder.
     * fix10 S7: the clashing names are listed (first 5, mono, then "and N more"), so he sees which configs he'd
     * overwrite. fix10 SHOULD-2-05: [replaceAllowed] = false (Move onto an existing folder) drops Replace and says why;
     * Keep both / Skip stay.
     */
    fun conflict(a: FilesActivity, names: List<String>, replaceAllowed: Boolean = true, done: (ConflictPolicy) -> Unit) {
        val title = if (names.size == 1) a.getString(R.string.fl_conflict_title_one, Names.visible(names[0]))
            else Fmt.plural(a, R.plurals.fl_conflict_title_many, names.size, names.size)
        val d = CDialog(a.stage).title(title)
            .message(a.getString(when { // fix10b RC9-E09: singular wording for one clashing item
                replaceAllowed && names.size == 1 -> R.string.fl_conflict_body_one
                replaceAllowed -> R.string.fl_conflict_body
                names.size == 1 -> R.string.fl_conflict_folder_body_one
                else -> R.string.fl_conflict_folder_body
            }))
        if (names.size > 1) {
            val (shown, more) = Names.clashSummary(names)
            val sb = StringBuilder(shown.joinToString("\n"))
            if (more > 0) sb.append("\n").append(Fmt.plural(a, R.plurals.fl_conflict_more, more, more))
            d.custom.addView(Ui.monoText(a, sb, 12.5f, R.color.cl_muted).apply { setLineSpacing(0f, 1.18f) },
                lp(MATCH, WRAP).m(a, 0, 0, 0, 4))
        }
        d.action(a.getString(R.string.fl_conflict_skip)) { done(ConflictPolicy.SKIP) }
        if (replaceAllowed) d.action(a.getString(R.string.fl_conflict_replace), destructive = true) { done(ConflictPolicy.REPLACE) }
        d.action(a.getString(R.string.fl_conflict_keep), primary = true) { done(ConflictPolicy.KEEP_BOTH) }
        d.show()
    }

    /** fix10 N7: names in any language (no URI variation: zh-TW keyboards drop to English-only on URI fields). */
    private const val NAME_INPUT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    /**
     * Delete confirm. No trash on a server, so: a plain confirm for files; for folders (recursive) or anything under
     * /etc, the button stays off until the exact name (or the item count) is typed. Root adds its own warning line.
     */
    fun delete(a: FilesActivity, items: List<RemoteEntry>) {
        if (items.isEmpty()) return
        val plan = DeleteRule.plan(items, a.asRoot)
        if (plan.blocked) { a.stage.snack(a.getString(R.string.fl_delete_blocked)); return }
        val one = items.singleOrNull()
        val byName = one != null && plan.typedTarget == one.name
        val title = if (one != null) a.getString(R.string.fl_delete_title_one, Names.visible(one.name))
            else Fmt.plural(a, R.plurals.fl_delete_title_many, items.size, items.size)
        val body = StringBuilder(a.getString(when {
            one == null -> R.string.fl_delete_body_many
            one.type == EntryType.DIRECTORY -> R.string.fl_delete_body_folder
            else -> R.string.fl_delete_body_file
        }))
        val d = CDialog(a.stage).title(title).message(body)
        val warn = ArrayList<String>()
        if (plan.underEtc) warn += a.getString(R.string.fl_delete_etc)
        if (plan.asRoot) warn += a.getString(R.string.fl_delete_root)
        for (w in warn) {
            val row = Ui.hbox(a).apply { gravity = Gravity.TOP }
            row.background = Ui.round(a, Ui.over(Ui.color(a, R.color.cl_err_soft), Ui.color(a, R.color.cl_surface)), 12f)
            Ui.pad(row, 12, 10, 12, 10)
            row.addView(Ui.image(a, R.drawable.ic_cl_alert, R.color.cl_err, 18), lp(dp(a, 18), dp(a, 18)).m(a, 0, 1, 10, 0))
            row.addView(Ui.text(a, w, Type.BODY_SM, R.color.cl_err), lp(0, WRAP, 1f))
            d.custom.addView(row, lp(MATCH, WRAP).m(a, 0, 0, 0, 8))
        }
        var field: FieldRow? = null
        if (plan.typed) {
            // fix10 NIT-2-01: a single name with hidden characters asks for the count ("1"), so say that.
            val label = if (byName) a.getString(R.string.fl_delete_type_name, plan.typedTarget)
                else a.getString(R.string.fl_delete_type_count, plan.typedTarget)
            // fix10b RC9-E06: the count ("3") gets the number keyboard; a name keeps the text keyboard.
            val f = FieldRow(a, label, mono = true).input(if (byName) NAME_INPUT else InputType.TYPE_CLASS_NUMBER).hint(plan.typedTarget)
            d.custom.addView(f, lp(MATCH, WRAP).m(a, 0, 4, 0, 0))
            field = f
        }
        d.action(a.getString(R.string.cl_cancel))
        val go = d.action(a.getString(if (plan.asRoot) R.string.fl_delete_do_root else R.string.fl_delete_do), destructive = true, dismissOnTap = false) {}
        fun armed() = DeleteRule.matches(plan, field?.edit?.text?.toString() ?: "")
        // fix10 S6: while unarmed the faded button says what it waits for (stateDescription + spoken on a tap).
        val waitFor = field?.let { if (byName) a.getString(R.string.fl_delete_type_name, plan.typedTarget)
            else a.getString(R.string.fl_delete_type_count, plan.typedTarget) }
        fun render() { val on = armed(); go.alpha = if (on) 1f else 0.38f; go.stateDescription = if (on) null else waitFor }
        go.setOnClickListener {
            if (!armed()) { Haptics.reject(it); waitFor?.let { w -> it.announceForAccessibility(w) }; field?.focus(); return@setOnClickListener }
            Haptics.confirm(it)
            d.dismiss()
            a.runDelete(items)
        }
        field?.edit?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable?) { render() }
        })
        field?.ime(EditorInfo.IME_ACTION_DONE) { if (armed()) go.performClick() }
        render()
        d.show()
        field?.focus()
        if (field == null) go.contentDescription = go.text
        go.visibility = View.VISIBLE
    }
}
