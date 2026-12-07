package com.lulabs.consolu.ui.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.fwd.ForwardErrors
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.ForwardStatus
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.hosts.HostForwards
import com.lulabs.consolu.ui.hosts.ForwardForm
import com.lulabs.consolu.ui.hosts.HostEditActivity
import com.lulabs.consolu.ui.hosts.OpenGuard
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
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
import com.lulabs.consolu.ui.port.Backend

/**
 * Lane ui04-power (0.4): live forward counts for the workspace bar and the Sessions tab (net04's ForwardControl via
 * SessionManager.forwards, POWER_CONTRACT §3). Never throws: a forwards engine that isn't up yet reads as none.
 */
internal object ForwardCounts {
    fun listening(sm: SessionManager, sessionId: String): Int =
        try { sm.forwards.list(sessionId).count { it.state == ForwardState.LISTENING } } catch (e: RuntimeException) { 0 }
}

/**
 * Lane ui04-power (0.4): the workspace ⋮ → **Port forwards** sheet for one session (POWER_CONTRACT §4). One card per
 * forward of the host: on/off switch (ForwardControl start / stop), "127.0.0.1:8080 → localhost:80" or
 * "SOCKS 127.0.0.1:1080", state, open connections + bytes up / down (refreshed every second while one is on), an error
 * with a way forward (busy port → Edit port), Copy address and **Test** (Consolu itself opens 127.0.0.1:port:
 * [ForwardTester]). "Add forward" = ui04-hosts' [HostForwards.editSheet], saved on the host (HostStore). The P-3 note
 * says any app on the phone can use an open forward. Forwards of a host that isn't saved can't be kept: the sheet says so.
 */
object ForwardsSheet {
    private const val TICK_MS = 1000L

    fun show(act: BaseActivity, sessionId: String, host: Host): Sheet {
        val c = act
        val stores = Backend.stores(c)
        val sm = Backend.sessions(c)
        val fc = sm.forwards
        val sh = Sheet(act.stage)
        sh.header(c.getString(R.string.p4p_fwd_title), host.displayName, Controls.tile(c, R.drawable.ic_p4p_forward, R.color.cl_accent_text,
            R.color.cl_accent_soft, 40, 13f, 20))
        val list = Ui.vbox(c)
        sh.body.addView(list, lp(MATCH, WRAP))
        val ui = Handler(Looper.getMainLooper())
        val statsViews = HashMap<String, TextView>()
        val results = HashMap<String, CharSequence>() // last Test result per forward id (kept across re-renders while it listens, S7)
        var open = true

        fun saved(): Host? = stores.hosts.get(host.id)
        fun specs(): List<ForwardSpec> = saved()?.forwards ?: host.forwards
        fun live(): Boolean = sm.session(sessionId)?.state == SessionState.CONNECTED
        fun statuses(): Map<String, ForwardStatus> = try { fc.list(sessionId).associateBy { it.spec.id } } catch (e: RuntimeException) { emptyMap() }

        lateinit var render: () -> Unit

        fun saveSpecs(next: List<ForwardSpec>): Boolean {
            val h = saved() ?: run { act.stage.snack(c.getString(R.string.p4p_fwd_unsaved)); return false }
            return try { stores.hosts.save(h.copy(forwards = next)); true } catch (e: RuntimeException) {
                act.stage.snack(c.getString(R.string.p4p_snip_save_failed)); false
            }
        }

        /** The card's own top line: "127.0.0.1:18081 → dest" / the SOCKS line. */
        fun cardLine(spec: ForwardSpec): String =
            if (spec.kind == ForwardKind.LOCAL) c.getString(R.string.p4p_fwd_local_line, spec.bindPort, ForwardForm.dest(spec))
            else c.getString(R.string.p4p_fwd_socks_line, spec.bindPort)

        fun edit(spec: ForwardSpec?) {
            if (saved() == null) { Haptics.reject(list); act.stage.snack(c.getString(R.string.p4p_fwd_unsaved)); return }
            val all = specs()
            if (spec == null && all.size >= ForwardSpec.MAX_PER_HOST) { Haptics.reject(list); act.stage.snack(c.getString(R.string.p4p_fwd_too_many)); return }
            HostForwards.editSheet(act, spec, all, onSave = { s ->
                val cur = specs()
                val i = cur.indexOfFirst { it.id == s.id }
                val next = if (i >= 0) cur.toMutableList().also { it[i] = s } else cur + s
                if (saveSpecs(next)) {
                    val running = statuses()[s.id]?.state.let { it == ForwardState.LISTENING || it == ForwardState.STARTING }
                    act.stage.snack(c.getString(if (running && i >= 0) R.string.p4p_fwd_restart_note else R.string.p4p_fwd_saved))
                }
                render()
            }, onDelete = if (spec == null) null else ({
                val cur = specs()
                val i = cur.indexOfFirst { it.id == spec.id }
                if (i >= 0) {
                    // 0.5 (NEXT_0.5): remember whether it was running, so Undo brings it back the way it was (was: back off)
                    val wasRunning = statuses()[spec.id]?.state.let { it == ForwardState.LISTENING || it == ForwardState.STARTING }
                    try { fc.stop(sessionId, spec.id) } catch (e: RuntimeException) {}
                    if (saveSpecs(cur.filterNot { it.id == spec.id })) {
                        // R6 (review-ux-0.4-r): name what the card showed — the user's label, else its own top line.
                        act.stage.snack(c.getString(R.string.p4h_fwd_deleted, spec.label.ifBlank { cardLine(spec) }), c.getString(R.string.cl_undo), 8000L, onAction = {
                            val now = specs()
                            if (now.none { it.id == spec.id } && saveSpecs(now.toMutableList().also { it.add(i.coerceAtMost(it.size), spec) }) &&
                                wasRunning && live()) {
                                try { fc.start(sessionId, spec) { _ -> if (open) render() } } catch (e: RuntimeException) {}
                            }
                            if (open) render()
                        })
                    }
                }
                render()
            }))
        }

        fun errorText(st: ForwardStatus): String {
            val p = st.spec.bindPort
            return when (st.errorCode) {
                ForwardErrors.PORT_IN_USE -> c.getString(R.string.p4p_fwd_err_in_use, p)
                ForwardErrors.BIND_DENIED -> c.getString(R.string.p4p_fwd_err_denied, p)
                ForwardErrors.SESSION_ENDED -> c.getString(R.string.p4p_fwd_err_ended)
                ForwardErrors.OPEN_FAILED -> c.getString(R.string.p4p_fwd_err_open, ForwardForm.dest(st.spec))
                ForwardErrors.BAD_SPEC -> c.getString(R.string.p4p_fwd_err_bad_spec)
                // ux-0.4 N14: the listener failed while running — said in the app's language (net04's phrase is English).
                ForwardErrors.FAILED -> c.getString(R.string.p4p_fwd_err_stopped)
                // unknown: net04's redacted fixed phrase (English only, never a host or server text).
                else -> st.lastError?.let { c.getString(R.string.p4p_fwd_err_other, it) } ?: c.getString(R.string.p4p_fwd_err_unknown)
            }
        }

        fun statsText(st: ForwardStatus): String =
            c.getString(R.string.p4p_fwd_stats, st.openConnections, Fmt.size(c, st.bytesUp), Fmt.size(c, st.bytesDown))

        fun resultText(r: ForwardTester.Result, spec: ForwardSpec, dest: ForwardTester.Dest?): CharSequence {
            val m = ForwardTester.message(r, spec, dest)
            fun fail(res: Int, vararg a: Any) = c.getString(R.string.p4p_fwd_test_fail, c.getString(res, *a))
            return when (m.key) {
                ForwardTester.MSG_OK_LOCAL -> c.getString(R.string.p4p_fwd_test_ok_local, m.args[0], Fmt.ms(c, m.args[1] as Long))
                ForwardTester.MSG_OK_SOCKS -> c.getString(R.string.p4p_fwd_test_ok_socks, m.args[0], Fmt.ms(c, m.args[1] as Long))
                ForwardTester.MSG_REFUSED -> fail(R.string.p4p_fwd_test_refused, m.args[0])
                ForwardTester.MSG_TIMEOUT -> fail(R.string.p4p_fwd_test_timeout, m.args[0])
                // ux-0.4 S6: a LOCAL forward closed at once = the server couldn't open the destination.
                ForwardTester.MSG_CLOSED_LOCAL -> c.getString(R.string.p4p_fwd_test_closed_local, m.args[0])
                ForwardTester.MSG_CLOSED -> fail(R.string.p4p_fwd_test_closed)
                ForwardTester.MSG_SOCKS_BAD -> fail(R.string.p4p_fwd_test_socks_bad)
                ForwardTester.MSG_SOCKS_CODE -> fail(R.string.p4p_fwd_test_socks_code, m.args[0])
                else -> fail(R.string.p4p_fwd_test_io, m.args.firstOrNull() ?: "")
            }
        }

        fun runTest(spec: ForwardSpec, dest: ForwardTester.Dest?, out: TextView) {
            out.visibility = View.VISIBLE
            out.setTextColor(Ui.color(c, R.color.cl_muted))
            out.text = c.getString(R.string.p4p_fwd_testing)
            Thread({
                val r = ForwardTester.run(spec.bindPort, dest)
                ui.post {
                    if (!open) return@post
                    val t = resultText(r, spec, dest)
                    results[spec.id] = t
                    out.setTextColor(Ui.color(c, if (r is ForwardTester.Result.Ok) R.color.cl_ok else R.color.cl_err))
                    out.text = t
                    if (r is ForwardTester.Result.Ok) Haptics.confirm(out) else Haptics.reject(out)
                }
            }, "consolu-fwd-test").apply { isDaemon = true }.start()
        }

        fun askDest(spec: ForwardSpec, out: TextView) {
            val d = Sheet(act.stage)
            d.header(c.getString(R.string.p4p_fwd_test_dest_title), c.getString(R.string.p4p_fwd_test_dest_sub, spec.bindPort))
            val f = FieldRow(c, c.getString(R.string.p4p_fwd_test_dest), mono = true).plainAscii().hint(c.getString(R.string.p4p_fwd_test_dest_hint))
            d.body.addView(FieldGroup(c).add(f), FieldGroup.lpCard(c, 8))
            fun go() {
                val dest = ForwardTester.parseDest(f.value)
                if (dest == null) { f.error(c.getString(R.string.p4p_fwd_test_dest_bad)); Haptics.reject(f); return }
                d.dismiss(); runTest(spec, dest, out)
            }
            f.ime(android.view.inputmethod.EditorInfo.IME_ACTION_GO) { go() }
            d.footer.addView(Controls.primary(c, c.getString(R.string.p4p_fwd_test)) { go() }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
            d.show()
        }

        fun card(spec: ForwardSpec, st: ForwardStatus?, connected: Boolean): View {
            val box = Controls.card(c)
            val top = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(c, 56) }
            Ui.pad(top, 16, 8, 6, 2)
            val texts = Ui.vbox(c)
            val line = cardLine(spec)
            texts.addView(Ui.monoText(c, line, 14f, R.color.cl_text).apply { maxLines = 2 }, lp(MATCH, WRAP))
            val subParts = listOfNotNull(spec.label.ifBlank { null }, if (spec.autoStart) c.getString(R.string.p4p_fwd_auto) else null)
            if (subParts.isNotEmpty()) texts.addView(Ui.oneLine(Ui.text(c, subParts.joinToString(c.getString(R.string.cl_sep)), Type.BODY_SM, R.color.cl_muted)),
                lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
            top.addView(texts, lp(0, WRAP, 1f))
            val state = st?.state ?: ForwardState.STOPPED
            val sw = CSwitch(c)
            sw.isChecked = state == ForwardState.LISTENING || state == ForwardState.STARTING
            sw.contentDescription = c.getString(R.string.p4p_fwd_switch_a11y, line)
            sw.isEnabled = connected
            sw.alpha = if (connected) 1f else 0.55f
            sw.onUserToggle = { s, on ->
                if (!live()) { s.isChecked = !on; act.stage.snack(c.getString(R.string.p4p_fwd_not_connected)) }
                else if (on) {
                    try { fc.start(sessionId, spec) { _ -> if (open) render() } } catch (e: RuntimeException) { s.isChecked = false }
                    render()
                } else {
                    try { fc.stop(sessionId, spec.id) } catch (e: RuntimeException) {}
                    results.remove(spec.id) // ux-0.4 S7: an old "Reached" never stays under a forward turned off
                    render()
                }
            }
            top.addView(sw, lp(WRAP, WRAP))
            box.addView(top, lp(MATCH, WRAP))

            // state line
            val stateRow = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
            Ui.pad(stateRow, 16, 2, 16, 4)
            val dot = Controls.StatusDot(c)
            dot.set(when (state) {
                ForwardState.LISTENING -> Controls.Dot.OK
                ForwardState.STARTING -> Controls.Dot.BUSY
                ForwardState.FAILED -> Controls.Dot.ERR
                ForwardState.STOPPED -> Controls.Dot.OFF
            })
            stateRow.addView(dot, lp(WRAP, WRAP).m(c, 0, 0, 8, 0))
            val stateLabel = c.getString(when (state) {
                ForwardState.LISTENING -> R.string.p4p_fwd_state_on
                ForwardState.STARTING -> R.string.p4p_fwd_state_starting
                ForwardState.FAILED -> R.string.p4p_fwd_state_failed
                ForwardState.STOPPED -> R.string.p4p_fwd_state_off
            })
            val stateText = Ui.text(c, stateLabel, Type.BODY_SM, if (state == ForwardState.FAILED) R.color.cl_err else R.color.cl_text)
            stateRow.addView(stateText, lp(WRAP, WRAP))
            if (state == ForwardState.LISTENING && st != null) {
                stateRow.addView(Ui.text(c, c.getString(R.string.cl_sep).trim(), Type.BODY_SM, R.color.cl_muted), lp(WRAP, WRAP).m(c, 6, 0, 6, 0))
                val stats = Ui.oneLine(Ui.text(c, statsText(st), Type.BODY_SM, R.color.cl_muted))
                statsViews[spec.id] = stats
                stateRow.addView(stats, lp(0, WRAP, 1f))
            }
            stateRow.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            box.addView(stateRow, lp(MATCH, WRAP))

            // error + a way forward
            if (state == ForwardState.FAILED && st != null) {
                val err = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
                Ui.pad(err, 16, 0, 4, 0)
                err.addView(Ui.text(c, errorText(st), Type.BODY_SM, R.color.cl_err).apply { setLineSpacing(0f, 1.15f) }, lp(0, WRAP, 1f))
                val fix = when (st.errorCode) {
                    ForwardErrors.PORT_IN_USE, ForwardErrors.BIND_DENIED -> R.string.p4p_fwd_edit_port
                    ForwardErrors.OPEN_FAILED -> R.string.p4p_fwd_edit_dest
                    ForwardErrors.BAD_SPEC -> R.string.cl_edit
                    else -> 0
                }
                if (fix != 0) err.addView(Controls.textButton(c, c.getString(fix)) { edit(spec) }, lp(WRAP, WRAP))
                box.addView(err, lp(MATCH, WRAP))
            }

            // test result (kept across re-renders)
            val result = Ui.text(c, results[spec.id], Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.15f) }
            result.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            result.visibility = if (results[spec.id] == null) View.GONE else View.VISIBLE
            Ui.pad(result, 16, 2, 16, 2)
            box.addView(result, lp(MATCH, WRAP))

            // actions: Copy address · Test · Edit
            val acts = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
            Ui.pad(acts, 4, 0, 4, 4)
            acts.addView(Controls.textButton(c, c.getString(R.string.p4p_fwd_copy), R.color.cl_accent_text, Type.BUTTON_SM) {
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(line, "127.0.0.1:${spec.bindPort}"))
                act.stage.snack(c.getString(R.string.p4p_fwd_copied, spec.bindPort))
            }, lp(WRAP, WRAP))
            val test = Controls.textButton(c, c.getString(R.string.p4p_fwd_test), R.color.cl_accent_text, Type.BUTTON_SM) {
                if (statuses()[spec.id]?.state != ForwardState.LISTENING) {
                    result.visibility = View.VISIBLE; result.setTextColor(Ui.color(c, R.color.cl_muted))
                    result.text = c.getString(R.string.p4p_fwd_test_off); Haptics.reject(it)
                } else if (spec.kind == ForwardKind.DYNAMIC) askDest(spec, result) else runTest(spec, null, result)
            }
            test.contentDescription = c.getString(R.string.p4p_fwd_test_a11y, line)
            acts.addView(test, lp(WRAP, WRAP))
            acts.addView(Controls.textButton(c, c.getString(R.string.cl_edit), R.color.cl_accent_text, Type.BUTTON_SM) { edit(spec) }
                .apply { contentDescription = c.getString(R.string.p4p_fwd_edit) }, lp(WRAP, WRAP))
            box.addView(acts, lp(MATCH, WRAP))
            return box
        }

        render = {
            list.removeAllViews(); statsViews.clear()
            val specs = specs()
            val st = statuses()
            val connected = live()
            // ux-0.4 S7: a kept Test result only stays under a forward that is still listening in a connected session.
            for (id in ForwardTester.staleResults(results.keys, st.filterValues { it.state == ForwardState.LISTENING }.keys, connected)) results.remove(id)
            val on = st.values.count { it.state == ForwardState.LISTENING }
            sh.title(c.getString(R.string.p4p_fwd_title))
            if (!connected) {
                list.addView(Ui.text(c, c.getString(R.string.p4p_fwd_not_connected), Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(c, 24, 0, 24, 8))
            } else if (on > 0) {
                list.addView(Ui.text(c, Fmt.plural(c, R.plurals.p4p_fwd_on_badge, on, on), Type.LABEL, R.color.cl_ok)
                    .apply { contentDescription = Fmt.plural(c, R.plurals.p4p_fwd_on_a11y, on, on) }, lp(MATCH, WRAP).m(c, 24, 0, 24, 8))
            }
            if (specs.isEmpty()) {
                val e = Ui.vbox(c)
                Ui.pad(e, 24, 4, 24, 10)
                e.addView(Ui.text(c, c.getString(R.string.p4p_fwd_empty_title), Type.ROW_TITLE), lp(MATCH, WRAP))
                e.addView(Ui.text(c, c.getString(if (saved() == null) R.string.p4p_fwd_unsaved else R.string.p4p_fwd_empty_body), Type.BODY_SM,
                    R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
                saved()?.let { h ->
                    // 1.0 UX10-12 (ux-1.0a, Termius parity; settings10r2b under C19's approval): the host's rules live in its
                    // editor ("Local or SOCKS · up to 16") — open it at its Port forwards section. Not for an unsaved host.
                    e.addView(Controls.textButton(c, c.getString(R.string.p10s_fwd_edit_host, h.displayName), R.color.cl_accent_text, Type.BUTTON_SM) {
                        Haptics.tap(it)
                        if (OpenGuard.launch(HostEditActivity::class.java)) {
                            sh.dismiss()
                            act.startActivity(HostEditActivity.intent(act, h.id, focus = HostEditActivity.FOCUS_FORWARDS))
                        }
                    }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; Ui.pad(this, 0, 0, 12, 0) }, lp(WRAP, WRAP).m(c, 0, 6, 0, 0))
                }
                list.addView(e, lp(MATCH, WRAP))
            }
            for (s in specs) list.addView(card(s, st[s.id], connected), Controls.cardLp(c, 0, 8))
            // P-3: any app on the phone can use an open forward.
            val note = Ui.hbox(c).apply { gravity = Gravity.TOP }
            note.addView(Ui.image(c, R.drawable.ic_cl_info, R.color.cl_muted, 16), lp(dp(c, 16), dp(c, 16)).m(c, 0, 2, 8, 0))
            note.addView(Ui.text(c, c.getString(R.string.p4p_fwd_note), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }, lp(0, WRAP, 1f))
            list.addView(note, lp(MATCH, WRAP).m(c, 24, 4, 24, 8))
            // 1.1 (lane fwd11, UX10-12 remainder): every host's forwards in one list (Settings › Port forwards).
            list.addView(Controls.textButton(c, c.getString(R.string.p11f_sheet_all), R.color.cl_accent_text, Type.BUTTON_SM) {
                Haptics.tap(it)
                if (OpenGuard.launch(com.lulabs.consolu.ui.forwards.ForwardListActivity::class.java)) {
                    sh.dismiss()
                    act.startActivity(com.lulabs.consolu.ui.forwards.ForwardListActivity.intent(act))
                }
            }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; Ui.pad(this, 0, 0, 12, 0) }, lp(WRAP, WRAP).m(c, 24, 0, 24, 8))
        }

        val tick = object : Runnable {
            override fun run() {
                if (!open) return
                if (statsViews.isNotEmpty()) {
                    val st = statuses()
                    for ((id, v) in statsViews) st[id]?.let { if (it.state == ForwardState.LISTENING) v.text = statsText(it) }
                }
                ui.postDelayed(this, TICK_MS)
            }
        }
        val listener: (String) -> Unit = { sid -> if (sid == sessionId) ui.post { if (open) render() } }
        try { fc.addListener(listener) } catch (e: RuntimeException) {}
        sh.onDismiss = {
            open = false
            ui.removeCallbacks(tick)
            try { fc.removeListener(listener) } catch (e: RuntimeException) {}
        }
        sh.footer.addView(Controls.ghost(c, c.getString(R.string.p4p_fwd_add), R.drawable.ic_cl_plus) { edit(null) }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        render()
        sh.show()
        ui.postDelayed(tick, TICK_MS)
        return sh
    }
}
