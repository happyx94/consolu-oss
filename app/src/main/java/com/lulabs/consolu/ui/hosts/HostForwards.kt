package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.ForwardField
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.data.newId
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Segmented
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Lane ui04-hosts (0.4): the port-forward add/edit sheet and its text, PUBLIC so the workspace Port forwards sheet
 * (lane ui04-power) opens the same form ("Add forward" there saves to the host).
 *
 *     HostForwards.editSheet(act, existing = null, others = host.forwards, onSave = { spec -> … })
 *
 * Kind segmented Local / Dynamic (SOCKS); local port (127.0.0.1 on this phone, 1024–65535); destination host + port
 * (Local only, as the server sees them); label; "Start when connected" switch; inline errors from
 * [ForwardSpec.validate] + a duplicate local port among [others] ([ForwardForm]); a one-line note that other apps on the
 * phone can use an open forward (P-3). Enter: Next through the fields (fix19 default), the label's Done saves.
 */
object HostForwards {
    /** "Local 8080 → localhost:80" / "SOCKS 1080" (the list row title). */
    fun title(ctx: Context, s: ForwardSpec): String = when (s.kind) {
        ForwardKind.LOCAL -> ctx.getString(R.string.p4h_fwd_row_local, s.bindPort, ForwardForm.dest(s))
        ForwardKind.DYNAMIC -> ctx.getString(R.string.p4h_fwd_row_socks, s.bindPort)
    }

    /** Second line: the label and/or "Starts when connected"; null when neither. */
    fun sub(ctx: Context, s: ForwardSpec): String? {
        val parts = ArrayList<String>()
        if (s.label.isNotBlank()) parts.add(s.label)
        if (s.autoStart) parts.add(ctx.getString(R.string.p4h_fwd_autostart_short))
        return if (parts.isEmpty()) null else parts.joinToString(ctx.getString(R.string.cl_sep))
    }

    /** TalkBack: "Local forward, port 8080 on this phone to localhost port 80, Web admin, starts when connected". */
    fun a11y(ctx: Context, s: ForwardSpec): String {
        val head = when (s.kind) {
            ForwardKind.LOCAL -> ctx.getString(R.string.p4h_fwd_a11y_local, s.bindPort, s.destHost, s.destPort)
            ForwardKind.DYNAMIC -> ctx.getString(R.string.p4h_fwd_a11y_socks, s.bindPort)
        }
        return listOfNotNull(head, s.label.ifBlank { null }, if (s.autoStart) ctx.getString(R.string.p4h_fwd_autostart_short) else null)
            .joinToString(ctx.getString(R.string.cl_a11y_join))
    }

    /**
     * Opens the add ([existing] null) or edit sheet on [act]'s stage. [others] = the host's other forwards (duplicate
     * local ports are refused; the edited one is matched by id). [onSave] gets the validated spec (a new id for a new
     * forward); [onDelete] non-null adds "Delete forward" (the caller removes it and offers Undo).
     */
    fun editSheet(act: BaseActivity, existing: ForwardSpec?, others: List<ForwardSpec>, onSave: (ForwardSpec) -> Unit,
                  onDelete: (() -> Unit)? = null): Sheet {
        val c: Context = act
        val sh = Sheet(act.stage)
        sh.header(c.getString(if (existing == null) R.string.p4h_fwd_add_title else R.string.p4h_fwd_edit_title),
            c.getString(R.string.p4h_fwd_sheet_sub))
        var kind = existing?.kind ?: ForwardKind.LOCAL
        val id = existing?.id ?: newId()

        val seg = Segmented(c)
        seg.set(listOf(
            Segmented.Seg(c.getString(R.string.p4h_fwd_kind_local), R.drawable.ic_p4h_forward),
            Segmented.Seg(c.getString(R.string.p4h_fwd_kind_socks), R.drawable.ic_cl_globe),
        ), if (kind == ForwardKind.DYNAMIC) 1 else 0)
        sh.body.addView(seg, lp(MATCH, WRAP).m(c, 20, 0, 20, 0))
        val kindDesc = Ui.text(c, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        sh.body.addView(kindDesc, lp(MATCH, WRAP).m(c, 24, 8, 24, 8))

        val bind = FieldRow(c, c.getString(R.string.p4h_fwd_local_port), mono = true).number()
            .hint(ForwardForm.suggestPort(kind, others.filter { it.id != id }).toString())
            .helper(c.getString(R.string.p4h_fwd_local_port_helper))
        val host = FieldRow(c, c.getString(R.string.p4h_fwd_dest_host), mono = true).plainAscii()
            .hint(c.getString(R.string.p4h_fwd_dest_host_hint)).helper(c.getString(R.string.p4h_fwd_dest_host_helper))
        val port = FieldRow(c, c.getString(R.string.p4h_fwd_dest_port), mono = true).number().hint("80")
        val label = FieldRow(c, c.getString(R.string.p4h_fwd_label))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            .hint(c.getString(R.string.p4h_fwd_label_hint))
        val g = FieldGroup(c)
        g.add(bind); g.addPair(host, port, 0.5f); g.add(label)
        sh.body.addView(g, FieldGroup.lpCard(c, 8))
        // The destination row (host | port) and the hairline above it hide together for SOCKS. 1.0 (home10b, settings10's
        // REQUEST): at Text size ≥ 1.5× on a < 600 dp screen kit10's addPair STACKS host and port as two rows of [g] itself
        // (host.parent === g) — then hide each of them with its own hairline, never [g] (that hid Local port + Label too).
        val destViews: List<View?> = if (host.parent === g)
            listOf(g.getChildAt(g.indexOfChild(host) - 1), host, g.getChildAt(g.indexOfChild(port) - 1), port)
        else (host.parent as View).let { listOf(g.getChildAt(g.indexOfChild(it) - 1), it) }

        val auto = CSwitch(c)
        auto.isChecked = existing?.autoStart ?: false
        val autoBox = FieldGroup(c).add(act.flow.switchRow(c.getString(R.string.p4h_fwd_autostart), c.getString(R.string.p4h_fwd_autostart_desc), auto))
        sh.body.addView(autoBox, FieldGroup.lpCard(c, 8))

        // P-3: loopback only, but any app on the phone can reach 127.0.0.1 — say so once, plainly.
        val note = Ui.hbox(c).apply { gravity = Gravity.TOP }
        note.addView(Ui.image(c, R.drawable.ic_cl_info, R.color.cl_muted, 16), lp(dp(c, 16), dp(c, 16)).m(c, 0, 1, 0, 0))
        note.addView(Ui.text(c, c.getString(R.string.p4h_fwd_note_apps), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(0, WRAP, 1f).m(c, 8, 0, 0, 0))
        sh.body.addView(note, lp(MATCH, WRAP).m(c, 24, 2, 24, 10))

        if (existing != null) {
            bind.setValue(existing.bindPort.toString())
            if (existing.kind == ForwardKind.LOCAL) { host.setValue(existing.destHost); port.setValue(existing.destPort.toString()) }
            label.setValue(existing.label)
        }

        fun renderKind() {
            val local = kind == ForwardKind.LOCAL
            destViews.forEach { it?.visibility = if (local) View.VISIBLE else View.GONE }
            kindDesc.text = c.getString(if (local) R.string.p4h_fwd_kind_local_desc else R.string.p4h_fwd_kind_socks_desc)
            if (existing == null) bind.hint(ForwardForm.suggestPort(kind, others.filter { it.id != id }).toString())
        }
        seg.onSelect = { i -> Haptics.tick(seg); kind = if (i == 1) ForwardKind.DYNAMIC else ForwardKind.LOCAL; renderKind() }
        renderKind()

        // polish04 (vc21 emulator note): Back / scrim / Esc / drag-down with a changed form asks first; an untouched form
        // closes at once. Save and Delete call dismiss(), which never asks (Overlay.holdClose).
        fun draft() = ForwardForm.Draft(kind, bind.value, host.value, port.value, label.value, auto.isChecked)
        val start = draft()
        sh.holdClose = { ForwardForm.changed(start, draft()) }
        sh.onHeldClose = {
            CDialog(act.stage).title(c.getString(R.string.cl_discard_title))
                .message(c.getString(if (existing == null) R.string.p4p_fwd_discard_new else R.string.p4p_fwd_discard_edit)).apply {
                    action(c.getString(R.string.cl_keep_editing))
                    action(c.getString(R.string.cl_discard), primary = true, destructive = true) { sh.dismiss() }
                    show()
                }
        }

        fun submit() {
            for (f in listOf(bind, host, port)) f.error(null)
            // An empty local port takes the suggested one shown as the hint (a new forward only).
            val bindText = bind.value.ifBlank { if (existing == null) bind.edit.hint?.toString() ?: "" else "" }
            val r = ForwardForm.build(id, kind, bindText, host.value, port.value, label.value, auto.isChecked, others)
            if (!r.ok) {
                var first: FieldRow? = null
                for (e in r.errors) {
                    val f = when (e.field) { ForwardField.BIND_PORT -> bind; ForwardField.DEST_HOST -> host; ForwardField.DEST_PORT -> port }
                    if (f.errorV.visibility != View.VISIBLE) f.error(Fmt.parseError(c, e.error))
                    if (first == null) first = f
                }
                Haptics.reject(seg)
                first?.edit?.requestFocus()
                return
            }
            Haptics.confirm(seg)
            sh.dismiss()
            onSave(r.spec)
        }
        label.ime(EditorInfo.IME_ACTION_DONE) { submit() }

        val save: TextView = Controls.primary(c, c.getString(if (existing == null) R.string.p4h_fwd_add_cta else R.string.cl_save)) { submit() }
        sh.footer.addView(save, lp(MATCH, WRAP).m(c, 20, 4, 20, if (onDelete != null) 4 else 10))
        if (onDelete != null) {
            sh.footer.addView(Controls.danger(c, c.getString(R.string.p4h_fwd_delete), R.drawable.ic_cl_trash) { sh.dismiss(); onDelete() },
                lp(MATCH, WRAP).m(c, 20, 0, 20, 10))
        }
        sh.show()
        return sh
    }
}
