package com.lulabs.consolu.ui.hosts

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.common.Fmt

/**
 * Lane ui04-hosts (0.4, P-7): group management — rename or remove a group for every host in it
 * ([com.lulabs.consolu.data.HostStore.renameGroup], one write), then a snackbar with Undo that puts exactly those hosts
 * back in the old group (a rename onto an existing group merges; Undo still only moves the hosts that were renamed).
 * Opened from the Host edit group sheet ("Manage groups") and from a group chip's long-press on the Hosts tab.
 */
object HostGroups {
    const val MAX_LEN = 40

    /** [onChanged] (old, new-or-null) runs after a rename / removal and again (new, old) after its Undo. */
    fun manageSheet(act: BaseActivity, stores: AppStores, onChanged: (String, String?) -> Unit = { _, _ -> }) {
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.p4h_group_manage_title), act.getString(R.string.p4h_group_manage_sub))
        val all = stores.hosts.all()
        val groups = stores.hosts.groups()
        val box = FieldGroup(act)
        for (g in groups) {
            val n = all.count { it.group == g }
            val row = Controls.Row(act)
            row.title.text = g
            row.sub(Fmt.plural(act, R.plurals.p4h_group_hosts, n, n), false)
            row.lead(Controls.tile(act, R.drawable.ic_cl_folder, R.color.cl_muted, R.color.cl_surface2, 36, 12f, 18), 36, 12)
            row.trail(com.lulabs.consolu.ui.kit.Ui.image(act, R.drawable.ic_cl_more, R.color.cl_faint, 18))
            row.contentDescription = act.getString(R.string.p4h_group_row_a11y, g, row.sub.text)
            row.onClick { sh.dismiss(); groupMenu(act, stores, g, onChanged) }
            box.add(row)
        }
        sh.body.addView(box, FieldGroup.lpCard(act, 14))
        sh.show()
    }

    /** The ⋮ for one group: Rename… / Remove group (hosts stay). */
    fun groupMenu(act: BaseActivity, stores: AppStores, g: String, onChanged: (String, String?) -> Unit = { _, _ -> }) {
        val n = stores.hosts.all().count { it.group == g }
        Menus.show(act.stage, g, Fmt.plural(act, R.plurals.p4h_group_hosts, n, n), listOf(
            MenuItem(R.drawable.ic_cl_rename, act.getString(R.string.p4h_group_rename)) { renameSheet(act, stores, g, onChanged) },
            MenuItem(R.drawable.ic_cl_minus, act.getString(R.string.p4h_group_remove), destructive = true) {
                apply(act, stores, g, null, onChanged)
            },
        ))
    }

    private fun renameSheet(act: BaseActivity, stores: AppStores, g: String, onChanged: (String, String?) -> Unit) {
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.p4h_group_rename_title), g)
        val f = FieldRow(act, act.getString(R.string.p4h_group_rename_label))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        f.setValue(g)
        f.edit.setSelection(f.edit.text.length)
        fun go() {
            val v = f.value.trim().take(MAX_LEN)
            if (v.isEmpty()) { f.error(act.getString(R.string.cl_err_group_empty)); Haptics.reject(f); return }
            if (v == g) { sh.dismiss(); return }
            // Same name in another case = that group (no near-duplicates like "prod" next to "Prod").
            val target = stores.hosts.groups().firstOrNull { it != g && it.equals(v, true) } ?: v
            sh.dismiss()
            apply(act, stores, g, target, onChanged)
        }
        f.ime(EditorInfo.IME_ACTION_DONE) { go() }
        sh.body.addView(FieldGroup(act).add(f), FieldGroup.lpCard(act, 8))
        sh.footer.addView(Controls.primary(act, act.getString(R.string.p4h_group_rename_cta)) { go() }, lp(MATCH, WRAP).m(act, 20, 4, 20, 10))
        sh.show()
    }

    /** Rename ([new] non-null) or remove ([new] null) + Undo for exactly the hosts that moved. */
    private fun apply(act: BaseActivity, stores: AppStores, old: String, new: String?, onChanged: (String, String?) -> Unit) {
        val moved: List<String> = stores.hosts.all().filter { it.group == old }.map { it.id }
        val n = stores.hosts.renameGroup(old, new)
        Haptics.confirm(act.stage)
        onChanged(old, new)
        val msg = if (new == null) Fmt.plural(act, R.plurals.p4h_group_removed, n, old, n)
            else Fmt.plural(act, R.plurals.p4h_group_renamed, n, old, new, n)
        act.stage.snack(msg, act.getString(R.string.cl_undo), 8_000L, onAction = {
            // Current copies (not the snapshot), so an edit made meanwhile isn't rolled back — only the group moves back.
            val back: List<Host> = moved.mapNotNull { stores.hosts.get(it) }.map { it.copy(group = old) }
            stores.hosts.saveAll(back)
            onChanged(new ?: old, old)
        })
    }
}
