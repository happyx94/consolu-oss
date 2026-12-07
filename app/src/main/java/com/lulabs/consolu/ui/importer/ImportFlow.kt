package com.lulabs.consolu.ui.importer

import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.power.SshConfigImport
import com.lulabs.consolu.core.power.SshConfigParser
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.newId
import com.lulabs.consolu.service.LeaseListener
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionLease
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FullScreen
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend

/** Full-screen page chrome for the import screens: ✕ · title · sub, a scrolling body, a pinned footer (thumb reach). */
internal class ImportPage(val stage: Stage, title: CharSequence) {
    val ctx: Context = stage.act
    val fs = FullScreen(stage, R.color.cl_bg)
    val titleV: TextView = Ui.text(ctx, title, Type.TITLE).apply { isAccessibilityHeading = true; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    val subV: TextView = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
    val body: LinearLayout = Ui.vbox(ctx)
    val footer: LinearLayout = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    val scroll = ScrollView(ctx).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }

    init {
        fs.title(title)
        val bar = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(bar, 4, 6, 16, 6)
        bar.addView(Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.cl_close)) { fs.dismiss() }, lp(dp(ctx, 48), dp(ctx, 48)))
        val col = Ui.vbox(ctx)
        col.addView(titleV, lp(MATCH, WRAP))
        subV.visibility = View.GONE
        col.addView(subV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        bar.addView(col, lp(0, WRAP, 1f).m(ctx, 4, 0, 0, 0))
        fs.panel.addView(bar, lp(MATCH, WRAP))
        fs.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
        Ui.pad(body, 0, 12, 0, 16)
        scroll.addView(body, Ui.flp(MATCH, WRAP))
        fs.panel.addView(scroll, lp(MATCH, 0, 1f))
        fs.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
        Ui.pad(footer, 16, 10, 16, 12)
        fs.panel.addView(footer, lp(MATCH, WRAP))
    }

    fun sub(s: CharSequence?) { subV.text = s; subV.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
    fun show() = fs.show()
    fun close() = fs.dismiss()
}

/**
 * Lane ui04-hosts (0.4, POWER_CONTRACT §4): the two ways into the Import preview.
 *  - [paste]: FAB "+" → "Import SSH config…": a monospace field + "Paste from clipboard", 256 KiB cap. Include lines
 *    can't be followed from a paste (the parser says so: INCLUDE_PASTE).
 *  - [fromServer]: host ⋮ → "Import SSH config from this server": uses the host's live session or connects first through
 *    the normal flow (prompts show as for any connect), reads `~/.ssh/config` + its Include files over SFTP
 *    ([ConfigReader] / [ConfigIncludeResolver]: ≤ 256 KiB in all, depth ≤ 3, ≤ 16 files, never a key file), then closes
 *    the SFTP channel — and the session only when the import opened it.
 * Nothing is saved until "Import N hosts" in the preview.
 */
object ImportFlow {
    // ------------------------------------------------------------------------------------------------ paste
    fun paste(act: BaseActivity) {
        val c: Context = act
        val page = ImportPage(act.stage, c.getString(R.string.p4h_imp_title))
        page.sub(c.getString(R.string.p4h_imp_paste_sub))
        // 1.0 fix42 (R3 = review-sec-vc40 SEC40-5): the kit's NoAutofillEditText (AUTOFILL_TYPE_NONE, never a fill / save
        // source: a pasted ssh config names hosts and users) and no personalised learning; input type and behaviour unchanged.
        val field = com.lulabs.consolu.ui.kit.NoAutofillEditText(c).apply {
            typeface = Ui.mono(c)
            textSize = 13f
            setTextColor(Ui.color(c, R.color.cl_text))
            setHintTextColor(Ui.color(c, R.color.cl_faint))
            hint = c.getString(R.string.p4h_imp_paste_hint)
            gravity = Gravity.TOP or Gravity.START
            minLines = 10
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setHorizontallyScrolling(false)
            setLineSpacing(0f, 1.15f)
            background = Ui.round(c, Ui.color(c, R.color.cl_surface), Ui.R_FIELD, Ui.color(c, R.color.cl_line))
            Ui.pad(this, 14, 12, 14, 12)
            contentDescription = c.getString(R.string.p4h_imp_paste_a11y)
        }
        page.body.addView(field, lp(MATCH, WRAP).m(c, 12, 4, 12, 0))
        val meta = Ui.text(c, null, Type.CAPTION, R.color.cl_muted)
        val err = Ui.text(c, null, Type.CAPTION, R.color.cl_err).apply {
            visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setLineSpacing(0f, 1.2f)
        }
        page.body.addView(err, lp(MATCH, WRAP).m(c, 18, 8, 18, 0))
        page.body.addView(meta, lp(MATCH, WRAP).m(c, 18, 6, 18, 0))
        val tip = Ui.text(c, c.getString(R.string.p4h_imp_paste_tip), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        page.body.addView(tip, lp(MATCH, WRAP).m(c, 18, 10, 18, 0))

        fun bytes(): Int = field.text?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0
        fun renderMeta() {
            val b = bytes()
            meta.text = c.getString(R.string.p4h_imp_paste_size, kb(b), kb(SshConfigParser.MAX_BYTES))
            meta.setTextColor(Ui.color(c, if (b > SshConfigParser.MAX_BYTES) R.color.cl_err else R.color.cl_muted))
        }
        fun showErr(s: CharSequence?) { err.text = s; err.visibility = if (s == null) View.GONE else View.VISIBLE }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun afterTextChanged(s: Editable?) { showErr(null); renderMeta() }
        })
        renderMeta()

        val pasteBtn = Controls.ghost(c, c.getString(R.string.p4h_imp_paste_clip), R.drawable.ic_cl_clipboard) {
            val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c)?.toString()
            when {
                t.isNullOrEmpty() -> { showErr(c.getString(R.string.p4h_imp_clip_empty)); Haptics.reject(it) }
                t.toByteArray(Charsets.UTF_8).size > SshConfigParser.MAX_BYTES -> { showErr(c.getString(R.string.p4h_imp_too_big, kb(SshConfigParser.MAX_BYTES))); Haptics.reject(it) }
                else -> { field.setText(t); field.setSelection(0); Haptics.tick(it) }
            }
        }
        // secfix04 I-1: parse + plan run off the main thread (a hostile config could keep a phone busy for seconds);
        // while they run the button shows "Reading…" and ignores taps.
        var planning = false
        var nextBtn: TextView? = null
        fun busy(on: Boolean) {
            val b = nextBtn ?: return
            planning = on
            b.text = c.getString(if (on) R.string.p4h_imp_planning else R.string.p4h_imp_preview_cta)
            b.isEnabled = !on
            b.alpha = if (on) 0.6f else 1f
            pasteBtn.isEnabled = !on
            field.isEnabled = !on
        }
        val next = Controls.primary(c, c.getString(R.string.p4h_imp_preview_cta)) { v ->
            if (planning) return@primary
            val text = field.text?.toString() ?: ""
            when {
                text.isBlank() -> { showErr(c.getString(R.string.p4h_imp_paste_empty)); Haptics.reject(v); field.requestFocus() }
                bytes() > SshConfigParser.MAX_BYTES -> { showErr(c.getString(R.string.p4h_imp_too_big, kb(SshConfigParser.MAX_BYTES))); Haptics.reject(v) }
                else -> {
                    busy(true)
                    Bg.run({
                        val parsed = SshConfigParser.parse(text, "pasted")
                        val stores = Backend.stores(c)
                        SshConfigImport.plan(parsed, stores.hosts.all(), stores.keys.all(), ::newId)
                    }) { r ->
                        busy(false)
                        if (!page.fs.isShowing) return@run
                        val plan = r.getOrNull()
                        if (plan == null) { showErr(c.getString(R.string.p4h_imp_plan_failed)); Haptics.reject(v); return@run }
                        ImportPreview.show(act, plan, ImportPreview.Source(c.getString(R.string.p4h_imp_source_paste), skippedKeys = 0),
                            onImported = { page.close() })
                    }
                }
            }
        }
        nextBtn = next
        // 1.0 fix46b (item 10): the two pills in a PairRow — stacked at large text when 「Paste from clipboard」 / 「Preview」
        // would break inside a word (「clip|board」 at Largest EN)
        val pair = com.lulabs.consolu.ui.kit.PairRow(c)
        pair.addView(pasteBtn, lp(0, WRAP, 1f))
        pair.addView(next, lp(0, WRAP, 1f).m(c, 10, 0, 0, 0))
        page.footer.addView(pair, lp(MATCH, WRAP))
        page.show()
        field.post { field.requestFocus() }
    }

    internal fun kb(bytes: Int): String = if (bytes < 1024 && bytes > 0) "<1" else ((bytes + 1023) / 1024).toString()

    // ----------------------------------------------------------------------------------------------- server
    fun fromServer(act: BaseActivity, host: Host) {
        val c: Context = act
        val sm = Backend.sessions(c)
        val live = sm.sessionForHost(host.id)?.takeIf { it.isLive }
        if (live == null && host.username.isBlank()) {
            act.stage.snack(c.getString(R.string.p4h_imp_srv_need_user, host.displayName))
            return
        }
        val opened = live == null
        val s: SessionInfo = live ?: sm.open(host)
        var done = false
        var lease: SessionLease? = null

        // Progress sheet: spinner + what's happening + Cancel. The connect prompts (password, host key, Access sign-in)
        // come up over it from the normal flow.
        val sh = Sheet(act.stage)
        sh.header(c.getString(R.string.p4h_imp_srv_title), host.displayName)
        val row = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(spinner(c, 20), lp(dp(c, 20), dp(c, 20)))
        val status = Ui.text(c, c.getString(if (s.state == SessionState.CONNECTED) R.string.p4h_imp_srv_reading else R.string.p4h_imp_srv_connecting),
            Type.BODY, R.color.cl_text).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setLineSpacing(0f, 1.2f) }
        row.addView(status, lp(0, WRAP, 1f).m(c, 14, 0, 0, 0))
        sh.body.addView(row, lp(MATCH, WRAP).m(c, 24, 4, 24, 8))
        sh.body.addView(Ui.text(c, c.getString(R.string.p4h_imp_srv_note), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP).m(c, 24, 0, 24, 8))

        fun finish(close: Boolean = true) {
            if (done) return
            done = true
            lease?.release(); lease = null
            if (opened && close) sm.close(s.id)
        }
        sh.footer.addView(Controls.ghost(c, c.getString(R.string.cl_cancel)) { finish(); sh.dismiss() }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        sh.onDismiss = { finish() }

        fun fail(msg: CharSequence) {
            if (done) return
            finish()
            sh.dismiss()
            com.lulabs.consolu.ui.kit.CDialog(act.stage).title(c.getString(R.string.p4h_imp_srv_failed_title)).message(msg)
                .apply { action(c.getString(R.string.cl_close), primary = true) }.show()
        }

        // A drop mid-read ends the SFTP channel: the old read is abandoned (its result ignored) and the next
        // onReconnected reads again on the new connection, instead of failing with "connection lost".
        var reading = false
        var gen = 0
        fun read() {
            if (done || reading) return
            reading = true
            val my = ++gen
            status.text = c.getString(R.string.p4h_imp_srv_reading)
            sm.openRaw(s.id, RawChannelRequest.Subsystem("sftp")) { raw, failure ->
                if (done || my != gen) { try { raw?.close() } catch (_: Exception) { }; return@openRaw }
                if (raw == null) {
                    fail(c.getString(if (failure?.netCode == "channel_failed") R.string.p4h_imp_srv_no_sftp else R.string.p4h_imp_srv_failed))
                    return@openRaw
                }
                Bg.run({
                    val cl = SftpClient.start(raw)
                    try {
                        val cfs = SftpConfigFs(cl)
                        when (val m = ConfigReader.readMain(cfs)) {
                            is MainConfig.Missing -> ServerRead.Missing(m.path)
                            is MainConfig.TooBig -> ServerRead.TooBig(m.path)
                            is MainConfig.Ok -> {
                                val res = ConfigIncludeResolver(cfs, m.text.toByteArray(Charsets.UTF_8).size)
                                val parsed = SshConfigParser.parse(m.text, m.path, res)
                                // secfix04 I-1: the plan too runs here, off the main thread (a server-supplied config).
                                val stores = Backend.stores(c)
                                val plan = SshConfigImport.plan(parsed, stores.hosts.all(), stores.keys.all(), ::newId)
                                ServerRead.Ok(m.path, plan, res.skippedKeys, res.filesRead)
                            }
                        }
                    } finally {
                        try { cl.close() } catch (_: Exception) { }
                    }
                }) { r ->
                    if (done || my != gen) return@run
                    val v = r.getOrNull()
                    if (v == null) {
                        val e = r.exceptionOrNull()
                        fail(when {
                            e is FsException && e.error == FsError.PERMISSION_DENIED -> c.getString(R.string.p4h_imp_srv_denied)
                            e is FsException && e.error == FsError.CONNECTION_LOST -> c.getString(R.string.p4h_imp_srv_lost)
                            else -> c.getString(R.string.p4h_imp_srv_failed)
                        })
                        return@run
                    }
                    when (v) {
                        is ServerRead.Missing -> fail(c.getString(R.string.p4h_imp_srv_missing, host.displayName))
                        is ServerRead.TooBig -> fail(c.getString(R.string.p4h_imp_too_big, kb(SshConfigParser.MAX_BYTES)))
                        is ServerRead.Ok -> {
                            finish()
                            sh.onDismiss = null
                            sh.dismiss()
                            ImportPreview.show(act, v.plan, ImportPreview.Source(
                                c.getString(R.string.p4h_imp_source_server, host.displayName), skippedKeys = v.skippedKeys,
                                includedFiles = v.included))
                        }
                    }
                }
            }
        }

        val l = sm.acquireLease(s.id, "import")
        if (l == null) { fail(c.getString(R.string.p4h_imp_srv_failed)); return }
        lease = l
        l.setListener(object : LeaseListener {
            override fun onReconnected(sessionId: String, epoch: Int) { if (!done) read() }
            override fun onConnectionLost(sessionId: String) {
                if (done) return
                gen++; reading = false // abandon the in-flight read; onReconnected starts a fresh one
                status.text = c.getString(R.string.p4h_imp_srv_connecting)
            }
            override fun onEnded(sessionId: String, info: SessionInfo?) {
                if (!done) fail(c.getString(R.string.p4h_imp_srv_not_connected, host.displayName))
            }
        })
        sh.show()
        if (sm.session(s.id)?.state == SessionState.CONNECTED) read()
    }

    private sealed class ServerRead {
        class Ok(val path: String, val plan: com.lulabs.consolu.core.power.ImportPlan, val skippedKeys: Int, val included: Int) : ServerRead()
        class Missing(val path: String) : ServerRead()
        class TooBig(val path: String) : ServerRead()
    }
}
