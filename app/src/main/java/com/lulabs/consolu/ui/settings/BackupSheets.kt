package com.lulabs.consolu.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.power.BackupCodec
import com.lulabs.consolu.core.power.BackupError
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.BackupApplied
import com.lulabs.consolu.data.BackupConflict
import com.lulabs.consolu.data.BackupConflictReason
import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.BackupPayloadException
import com.lulabs.consolu.data.BackupPreview
import com.lulabs.consolu.data.BackupRecordKind
import com.lulabs.consolu.data.BackupSummary
import com.lulabs.consolu.data.SecretFallback
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.hosts.HostEditActivity
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.PickerRow
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.vault.SecretShield
import com.lulabs.consolu.ui.vault.VaultUi
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Backup (0.4 "Power", POWER_CONTRACT P-8 / §3 / §4; lane ui04-sec): the encrypted backup export and import
 * sheets. Crypto and payload are data04's (core/power/Backup.kt BackupCodec, data/BackupIo.kt); this file is the UI.
 *
 * Secret handling:
 *  - Passphrase fields are FieldRow.password() (MaskedInput: password input type, no Autofill, no saved state, no
 *    keyboard learning) inside a SecretShield.form body. The passphrase is copied out of the Editable into a CharArray
 *    only when it is used (after the file picker returns), handed to BackupCodec and zeroed in a finally; the fields are
 *    overwritten and cleared on success and when the sheet closes. It is never turned into a String, logged or stored.
 *  - The plaintext payload (BackupIo.export / BackupCodec.decrypt) lives only in a ByteArray on the worker thread or in
 *    this sheet until it is applied; it is zeroed after encrypt / apply / when the sheet closes. No temp files: the
 *    ciphertext goes straight to the document the user picked (SAF), the import file is read into memory (≤ 16 MiB).
 *  - Argon2id (~1–3 s) and all SAF I/O run off the main thread (Bg.run); the sheet can't be dismissed while they run.
 */
object BackupSheets {
    /** P-8: readers refuse files over 16 MiB. */
    private const val MAX_FILE = 16 * 1024 * 1024
    private const val MIME = "application/octet-stream"
    /** The payload/header version this build writes and reads (POWER_CONTRACT §3 "Payload v1"). */
    private const val SUPPORTED_VERSION = 1
    private const val MAX_CONFLICT_ROWS = 5
    /** ux-0.4 S8: result-page rows for hosts that need a secret again (the rest = "and N more"). */
    private const val MAX_FIX_ROWS = 20

    // ===================================================================================================== export
    fun export(act: BaseActivity) {
        val stores = Backend.stores(act)
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.p4s_exp_title), act.getString(R.string.p4s_exp_sub),
            Controls.tile(act, R.drawable.ic_cl_upload, R.color.cl_accent_text, R.color.cl_accent_soft))
        SecretShield.form(sh.body)

        // What goes in: the include-secrets switch (default on) and the live counts it gives.
        val incGroup = FieldGroup(act)
        val incSw = CSwitch(act).apply { isChecked = true }
        val incRow = switchRow(act, act.getString(R.string.p4s_exp_include_title), act.getString(R.string.p4s_exp_include_on),
            R.drawable.ic_cl_key, incSw)
        incGroup.add(incRow)
        sh.body.addView(incGroup, FieldGroup.lpCard(act, 8))
        val contents = Ui.text(act, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        sh.body.addView(contents, lp(MATCH, WRAP).m(act, 24, 0, 24, 4))
        sh.body.addView(Ui.text(act, act.getString(R.string.p4s_exp_signins), Type.CAPTION, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(act, 24, 0, 24, 14))

        var closed = false
        var summaryTicket = 0
        fun refreshSummary() {
            val ticket = ++summaryTicket
            val include = incSw.isChecked
            Bg.run({ BackupIo(stores).summary(include) }) { r ->
                if (closed || ticket != summaryTicket) return@run
                val s = r.getOrNull()
                contents.text = if (s == null) null else act.getString(R.string.p4s_exp_contents, summaryCounts(act, s))
                contents.visibility = if (s == null) View.GONE else View.VISIBLE
            }
        }
        incSw.onUserToggle = { _, on ->
            val d = act.getString(if (on) R.string.p4s_exp_include_on else R.string.p4s_exp_include_off)
            incRow.sub(d)
            incSw.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(act.getString(R.string.p4s_exp_include_title), d))
            refreshSummary()
        }

        // Passphrase ×2 (P-8), strength hint under the first field.
        val g = FieldGroup(act)
        val pass = FieldRow(act, act.getString(R.string.p4s_pass_field)).password()
        val confirm = FieldRow(act, act.getString(R.string.p4s_pass_confirm)).password()
        SecretShield.field(pass.edit); SecretShield.field(confirm.edit)
        pass.helper(act.getString(R.string.p4s_pass_helper))
        pass.ime(EditorInfo.IME_ACTION_NEXT) { confirm.focus() }
        confirm.ime(EditorInfo.IME_ACTION_DONE) { confirm.edit.clearFocus() }
        pass.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { pass.helper(strengthHint(act, s)) }
        })
        g.add(pass); g.add(confirm)
        sh.body.addView(g, FieldGroup.lpCard(act, 10))
        sh.body.addView(warning(act, act.getString(R.string.p4s_pass_warning)), lp(MATCH, WRAP).m(act, 12, 0, 12, 10))

        val status = statusLine(act)
        sh.footer.addView(status, lp(MATCH, WRAP).m(act, 22, 0, 22, 6))
        fun err(s: CharSequence?) { status.text = s; status.visibility = if (s == null) View.GONE else View.VISIBLE }

        lateinit var go: TextView
        var busy = false
        fun setBusy(on: Boolean, label: Int = R.string.p4s_exp_go) {
            busy = on
            sh.cancelable = !on
            go.isEnabled = !on
            go.text = act.getString(label)
            pass.setEnabledField(!on); confirm.setEnabledField(!on)
            incSw.isEnabled = !on
            if (on) VaultUi.announce(go, go.text)
        }
        go = Controls.primary(act, act.getString(R.string.p4s_exp_go), R.drawable.ic_cl_upload) { v ->
            if (busy) return@primary
            val p = pass.edit.text
            // Code points, the way BackupCodec counts (an emoji is one character).
            val n = PassStrength.length(p)
            when {
                n == 0 -> { pass.error(act.getString(R.string.p4s_pass_empty)); pass.focus(); Haptics.reject(v); return@primary }
                n < PassStrength.MIN_LEN -> { pass.error(act.getString(R.string.p4s_pass_short, n)); pass.focus(); Haptics.reject(v); return@primary }
                !sameText(p, confirm.edit.text) -> { confirm.error(act.getString(R.string.p4s_pass_mismatch)); confirm.focus(); Haptics.reject(v); return@primary }
            }
            err(null)
            val pick = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(MIME)
                .putExtra(Intent.EXTRA_TITLE, fileName())
            val launched = act.launchForResult(pick) { rc, data ->
                val uri: Uri = data?.data ?: return@launchForResult
                if (rc != Activity.RESULT_OK || closed || busy) return@launchForResult
                // The passphrase leaves the field only now, as a CharArray (zeroed in the worker's finally).
                val pw = chars(pass.edit.text) ?: return@launchForResult
                val include = incSw.isChecked
                setBusy(true, R.string.p4s_exp_encrypting)
                Bg.run({
                    try {
                        val io = BackupIo(stores)
                        val payload = try { io.export(include) } catch (t: Throwable) { Vault.zero(pw); throw t }
                        // secfix04 B-2: the message counts what export actually wrote, not the pre-export estimate.
                        val summary = ExportResult(io.lastExportWritten ?: io.summary(include), io.lastExportUnreadable)
                        val file = try {
                            BackupCodec.encrypt(payload, pw, System.currentTimeMillis() / 1000L, stores.appVersion, SecureRandom())
                        } finally {
                            Vault.zero(payload); Vault.zero(pw)
                        }
                        act.runOnUiThread { if (!closed && busy) go.text = act.getString(R.string.p4s_exp_saving) }
                        try { writeDocument(act, uri, file) } catch (t: Throwable) { throw SaveFailed(t) }
                        finally { Vault.zero(file) }
                        summary
                    } catch (t: Throwable) {
                        // The picker already created the (empty) document: never leave it behind on any failure.
                        Vault.zero(pw)
                        deleteQuietly(act, uri)
                        throw t
                    }
                }) { r ->
                    if (act.isDestroyed) return@run
                    setBusy(false)
                    val s = r.getOrNull()
                    if (s == null) {
                        val e = r.exceptionOrNull()
                        Haptics.reject(go)
                        if ((e as? BackupError)?.code == BackupError.Code.PASSPHRASE_TOO_SHORT) {
                            // Only if the sheet's own check and the codec ever disagree: say it on the field.
                            pass.error(act.getString(R.string.p4s_pass_short, PassStrength.length(pass.edit.text))); pass.focus()
                        } else {
                            err(act.getString(exportProblem(e)))
                        }
                        return@run
                    }
                    wipe(pass); wipe(confirm)
                    Haptics.confirm(go)
                    sh.dismiss()
                    var msg = act.getString(R.string.p4s_exp_saved, summaryCounts(act, s.written))
                    if (s.unreadable > 0) msg += act.getString(R.string.cl_sep) +
                        Fmt.plural(act, R.plurals.p4s_exp_unreadable, s.unreadable, s.unreadable)
                    act.stage.snack(msg, durationMs = if (s.unreadable > 0) 8000 else 5000)
                }
            }
            if (!launched) { err(act.getString(R.string.p4s_no_picker)); Haptics.reject(v) }
        }
        sh.footer.addView(go, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        sh.onDismiss = { closed = true; wipe(pass); wipe(confirm); SecretShield.dropSession(act) }
        refreshSummary()
        sh.show()
    }

    // ===================================================================================================== import
    fun import(act: BaseActivity) {
        val stores = Backend.stores(act)
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.p4s_imp_title), act.getString(R.string.p4s_imp_sub),
            Controls.tile(act, R.drawable.ic_cl_download, R.color.cl_accent_text, R.color.cl_accent_soft))
        SecretShield.form(sh.body)

        val g = FieldGroup(act)
        val file = PickerRow(act, act.getString(R.string.p4s_imp_file))
        val pass = FieldRow(act, act.getString(R.string.p4s_pass_field)).password()
        SecretShield.field(pass.edit)
        pass.visibility = View.GONE
        g.add(file); g.add(pass)
        sh.body.addView(g, FieldGroup.lpCard(act, 6))
        val info = Ui.text(act, null, Type.CAPTION, R.color.cl_muted).apply { visibility = View.GONE }
        sh.body.addView(info, lp(MATCH, WRAP).m(act, 24, 0, 24, 8))
        val previewBox = Ui.vbox(act).apply { visibility = View.GONE }
        sh.body.addView(previewBox, lp(MATCH, WRAP))

        val status = statusLine(act)
        sh.footer.addView(status, lp(MATCH, WRAP).m(act, 22, 0, 22, 6))
        fun err(s: CharSequence?) { status.text = s; status.visibility = if (s == null) View.GONE else View.VISIBLE }

        var fileBytes: ByteArray? = null
        var fileLabel: String? = null
        var payload: ByteArray? = null
        var preview: BackupPreview? = null
        var busy = false
        var closed = false
        lateinit var decryptBtn: TextView
        lateinit var importBtn: TextView
        var replaceSw: CSwitch? = null

        fun chip(label: String?, reading: Boolean = false) = file.setValue(when {
            reading -> PickerRow.keyChip(act, act.getString(R.string.p4s_imp_reading), R.drawable.ic_cl_file, R.color.cl_muted)
            label != null -> PickerRow.keyChip(act, label, R.drawable.ic_cl_file, R.color.cl_accent_text)
            else -> PickerRow.keyChip(act, act.getString(R.string.p4s_imp_file_none), R.drawable.ic_cl_folder, R.color.cl_muted)
        })
        fun dropPayload() { Vault.zero(payload); payload = null; preview = null; replaceSw = null; previewBox.removeAllViews(); previewBox.visibility = View.GONE }
        fun setStage() {
            val havePreview = preview != null
            pass.visibility = if (fileBytes != null && !havePreview) View.VISIBLE else View.GONE
            decryptBtn.visibility = if (havePreview) View.GONE else View.VISIBLE
            importBtn.visibility = if (havePreview) View.VISIBLE else View.GONE
            decryptBtn.isEnabled = !busy && fileBytes != null
            importBtn.isEnabled = !busy
            sh.cancelable = !busy
            pass.setEnabledField(!busy)
            replaceSw?.isEnabled = !busy
        }
        chip(null)

        fun pick() {
            if (busy) return
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            val launched = act.launchForResult(i) { rc, data ->
                val uri: Uri = data?.data ?: return@launchForResult
                if (rc != Activity.RESULT_OK || closed || busy) return@launchForResult
                busy = true; err(null); dropPayload(); fileBytes = null; fileLabel = null; info.visibility = View.GONE
                chip(null, reading = true); setStage()
                Bg.run({ readBackupFile(act, uri) }) { r ->
                    busy = false
                    if (closed || act.isDestroyed) return@run
                    val fr = r.getOrElse { FileRead(null, null, null, R.string.p4s_imp_unreadable) }
                    if (fr.bytes == null) {
                        chip(null); setStage(); err(act.getString(fr.problem)); Haptics.reject(file)
                        return@run
                    }
                    fileBytes = fr.bytes; fileLabel = fr.label
                    chip(fr.label)
                    info.text = fr.info; info.visibility = if (fr.info.isNullOrEmpty()) View.GONE else View.VISIBLE
                    setStage()
                    pass.focus()
                }
            }
            if (!launched) err(act.getString(R.string.p4s_no_picker))
        }
        file.onTap { pick() }

        decryptBtn = Controls.primary(act, act.getString(R.string.p4s_imp_decrypt), R.drawable.ic_cl_unlock) { v ->
            if (busy) return@primary
            val fb = fileBytes ?: run { pick(); return@primary }
            val pw = chars(pass.edit.text)
            if (pw == null) { pass.error(act.getString(R.string.p4s_pass_empty)); pass.focus(); Haptics.reject(v); return@primary }
            busy = true; err(null); setStage()
            decryptBtn.text = act.getString(R.string.p4s_imp_decrypting); VaultUi.announce(decryptBtn, decryptBtn.text)
            Bg.run({
                val pt = try { BackupCodec.decrypt(fb, pw) } finally { Vault.zero(pw) }
                try { Pair(pt, BackupIo(stores).preview(pt)) } catch (t: Throwable) { Vault.zero(pt); throw t }
            }) { r ->
                busy = false
                decryptBtn.text = act.getString(R.string.p4s_imp_decrypt)
                val res = r.getOrNull()
                if (closed || act.isDestroyed) { res?.first?.let { Vault.zero(it) }; return@run }
                if (res == null) {
                    val e = r.exceptionOrNull()
                    val msg = importProblem(e)
                    setStage(); err(act.getString(msg)); Haptics.reject(decryptBtn)
                    if (msg == R.string.p4s_imp_wrong) pass.focus()
                    return@run
                }
                wipe(pass)
                payload = res.first; preview = res.second
                replaceSw = showPreview(act, previewBox, res.second)
                previewBox.visibility = View.VISIBLE
                setStage()
                Haptics.confirm(decryptBtn)
                VaultUi.announce(previewBox, act.getString(R.string.p4s_imp_contents))
            }
        }
        importBtn = Controls.primary(act, act.getString(R.string.p4s_imp_go), R.drawable.ic_cl_download) { _ ->
            if (busy) return@primary
            val pt = payload ?: return@primary
            val replace = replaceSw?.isChecked == true
            busy = true; err(null); setStage()
            importBtn.text = act.getString(R.string.p4s_imp_applying); VaultUi.announce(importBtn, importBtn.text)
            Bg.run({
                // P-9: App lock, its timing and Hide content in Recents belong to THIS phone. A restored backup never
                // switches the lock off (that needs a successful prompt) nor on (it may come from a phone with a screen
                // lock): whatever BackupIo applied, those three are put back as they were (REQUEST to data04 to skip them).
                val before = stores.settings.get()
                val a = BackupIo(stores).apply(pt, replace)
                if (a.settingsApplied) keepDeviceSecurity(stores, before)
                a
            }) { r ->
                busy = false
                importBtn.text = act.getString(R.string.p4s_imp_go)
                // The plaintext is spent either way: a failed apply asks for the passphrase again.
                Vault.zero(pt); payload = null
                if (act.isDestroyed) return@run
                val applied = r.getOrNull()
                if (applied == null) {
                    val msg = if (r.exceptionOrNull() is OutOfMemoryError) R.string.p4s_imp_memory else R.string.p4s_imp_failed
                    dropPayload(); setStage(); err(act.getString(msg)); Haptics.reject(importBtn)
                    return@run
                }
                Vault.zero(fileBytes); fileBytes = null
                Haptics.confirm(importBtn)
                // ux-0.4 S8 (ux04fix): only a plain restore ends in a snack; when hosts need a key / password / token
                // again, host keys were kept or items were skipped, the same sheet turns into a short result page.
                if (closed || plainResult(applied)) {
                    if (!closed) sh.dismiss()
                    act.stage.snack(appliedMessage(act, applied), durationMs = 6000)
                } else showResult(act, sh, applied)
            }
        }
        sh.footer.addView(decryptBtn, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        sh.footer.addView(importBtn, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        pass.ime(EditorInfo.IME_ACTION_DONE) { if (decryptBtn.isEnabled) decryptBtn.performClick() }
        sh.onDismiss = {
            closed = true
            wipe(pass)
            if (!busy) { Vault.zero(payload); payload = null }
            Vault.zero(fileBytes); fileBytes = null
            SecretShield.dropSession(act)
        }
        setStage()
        sh.show()
        // Straight to the picker: choosing the file is the first step either way.
        pick()
    }

    // ===================================================================================================== preview
    /** Fills [box] with the counts, the no-secrets note, the conflicts and the Replace existing switch (returned). */
    private fun showPreview(act: BaseActivity, box: LinearLayout, p: BackupPreview): CSwitch? {
        box.removeAllViews()
        val s = p.summary
        box.addView(sectionLabel(act, act.getString(R.string.p4s_imp_contents)), lp(MATCH, WRAP).m(act, 22, 8, 22, 6))
        val countRows = FieldGroup(act)
        val rows = listOf(
            R.string.p4s_imp_hosts to s.hosts, R.string.p4s_imp_keys to s.keys, R.string.p4s_imp_passwords to s.passwords,
            R.string.p4s_imp_tokens to s.serviceTokens, R.string.p4s_imp_known to s.knownHosts, R.string.p4s_imp_snippets to s.snippets,
            R.string.p10s_imp_projects to s.projects, // 1.0 (settings10): the 0.5 pins were counted but never shown
        )
        for ((label, n) in rows) if (n > 0 || label == R.string.p4s_imp_hosts) countRows.add(valueRow(act, act.getString(label), n.toString()))
        countRows.add(valueRow(act, act.getString(R.string.p4s_imp_settings),
            act.getString(if (s.hasSettings) R.string.p4s_imp_included else R.string.p4s_imp_not_included)))
        box.addView(countRows, FieldGroup.lpCard(act, 6))
        if (!s.includesSecrets) {
            val note = if (s.hostsWithoutSecret > 0)
                Fmt.plural(act, R.plurals.p4s_imp_no_secrets, s.hostsWithoutSecret, s.hostsWithoutSecret)
            else act.getString(R.string.p4s_imp_no_secrets_none)
            box.addView(Ui.text(act, note, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(act, 24, 0, 24, 8))
        }
        if (p.conflicts.isEmpty()) return null
        box.addView(sectionLabel(act, act.getString(R.string.p4s_imp_conflicts_title)), lp(MATCH, WRAP).m(act, 22, 10, 22, 6))
        val list = FieldGroup(act)
        for (c in p.conflicts.take(MAX_CONFLICT_ROWS)) list.add(conflictRow(act, c))
        box.addView(list, FieldGroup.lpCard(act, 4))
        val more = p.conflicts.size - MAX_CONFLICT_ROWS
        if (more > 0) box.addView(Ui.text(act, act.getString(R.string.p4s_imp_conflict_more, more), Type.CAPTION, R.color.cl_muted),
            lp(MATCH, WRAP).m(act, 24, 0, 24, 6))
        val sw = CSwitch(act) // "Replace existing", default off (§4)
        val swGroup = FieldGroup(act)
        val row = switchRow(act, act.getString(R.string.p4s_imp_replace_title), act.getString(R.string.p4s_imp_replace_off), R.drawable.ic_cl_layers, sw)
        sw.onUserToggle = { _, on ->
            val d = act.getString(if (on) R.string.p4s_imp_replace_on else R.string.p4s_imp_replace_off)
            row.sub(d)
            sw.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(act.getString(R.string.p4s_imp_replace_title), d))
        }
        swGroup.add(row)
        box.addView(swGroup, FieldGroup.lpCard(act, 8).m(act, 12, 6, 12, 8))
        return sw
    }

    private fun conflictRow(act: Context, c: BackupConflict): View {
        val r = Ui.vbox(act)
        Ui.pad(r, 16, 11, 16, 11)
        r.addView(Ui.text(act, c.label, Type.BODY_SM, R.color.cl_text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            lp(MATCH, WRAP))
        val why = when (c.reason) {
            BackupConflictReason.SAME_FINGERPRINT -> act.getString(R.string.p4s_imp_conflict_fp)
            BackupConflictReason.DIFFERENT_HOST_KEY -> act.getString(R.string.p4s_imp_conflict_hostkey)
            BackupConflictReason.SAME_ID -> kindLabel(act, c.kind)
        }
        r.addView(Ui.text(act, why, Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        r.isFocusable = true
        r.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(c.label, why))
        Ui.quiet(*Array(r.childCount) { r.getChildAt(it) })
        return r
    }

    private fun kindLabel(ctx: Context, k: BackupRecordKind): String = ctx.getString(when (k) {
        BackupRecordKind.HOST -> R.string.p4s_imp_hosts
        BackupRecordKind.KEY -> R.string.p4s_imp_keys
        BackupRecordKind.PASSWORD -> R.string.p4s_imp_passwords
        BackupRecordKind.SERVICE_TOKEN -> R.string.p4s_imp_tokens
        BackupRecordKind.KNOWN_HOST -> R.string.p4s_imp_known
        BackupRecordKind.SNIPPET -> R.string.p4s_imp_snippets
        BackupRecordKind.SETTINGS -> R.string.p4s_imp_settings
    })

    // ===================================================================================================== messages
    /** "4 hosts, 3 keys, 2 passwords, 5 snippets" (zh: 「4 台主機、3 把金鑰…」); zero counts are left out. */
    internal fun counts(ctx: Context, parts: List<Pair<Int, Int>>): String {
        val items = SettingsText.shownCounts(parts).map { (id, n) -> Fmt.plural(ctx, id, n, n) }
        return if (items.isEmpty()) ctx.getString(R.string.p4s_n_nothing) else items.joinToString(ctx.getString(R.string.p4s_list_sep))
    }

    /** 1.0 (settings10): + known hosts and project folders, so the export sheet names everything the backup carries. */
    private fun summaryCounts(ctx: Context, s: BackupSummary): String = counts(ctx, listOf(
        R.plurals.p4s_n_hosts to s.hosts, R.plurals.p4s_n_keys to s.keys, R.plurals.p4s_n_passwords to s.passwords,
        R.plurals.p4s_n_tokens to s.serviceTokens, R.plurals.p4s_n_snippets to s.snippets,
        R.plurals.p4s_n_known to s.knownHosts, R.plurals.p10s_n_projects to s.projects,
    ))

    /**
     * 1.0 (settings10, NEXT_1.0 "Backup counts"): what this phone holds ("4 hosts, 3 keys, 1 password, 5 snippets, 2 known
     * hosts"), for the counts line under Settings › Backup — shown before an export and refreshed after an import. The same
     * counts as the export sheet with secrets included ([BackupIo.summary]: no Vault decrypts). Call off the main thread.
     */
    fun phoneCounts(ctx: Context, stores: AppStores): String = summaryCounts(ctx, BackupIo(stores).summary(true))

    private fun appliedMessage(ctx: Context, a: BackupApplied): String {
        var msg = appliedSummary(ctx, a)
        val fb = a.hostFallbacks.size
        if (fb > 0) msg += ctx.getString(R.string.cl_sep) + Fmt.plural(ctx, R.plurals.p4s_imp_fallbacks, fb, fb)
        // secfix04 B-1 / B-5: say what was deliberately not restored.
        if (a.serverKeysKept > 0) msg += ctx.getString(R.string.cl_sep) +
            Fmt.plural(ctx, R.plurals.p4s_imp_keys_kept, a.serverKeysKept, a.serverKeysKept)
        val bad = a.invalidTotal + a.forwardsDropped
        if (bad > 0) msg += ctx.getString(R.string.cl_sep) + Fmt.plural(ctx, R.plurals.p4s_imp_invalid, bad, bad)
        // 1.2.10 fix66 (rev-vc56b NIT-2): restored as stored, but say which hosts the editor will ask to fix.
        if (a.hiddenMarkUsers > 0) msg += ctx.getString(R.string.cl_sep) + hiddenMarkNote(ctx, a)
        return msg
    }

    /** A host name as the note shows it: no invisible or text-direction characters (they could reorder the line). */
    private fun shownName(s: String): String =
        s.filterNot { com.lulabs.consolu.ui.hosts.HostIdn.isInvisible(it) || com.lulabs.consolu.ui.hosts.HostIdn.isBidiControl(it) }.trim()

    /**
     * 1.2.10 fix66 (rev-vc56b NIT-2) + rev-vc57 NIT-3/NIT-4: the restore note for hosts whose user name has a hidden mark.
     * Exactly one → it is named (“name” / 「name」), several → the count with "open each". The name is shown without
     * invisible or text-direction characters; a name that is empty after that falls back to the count form.
     */
    private fun hiddenMarkNote(ctx: Context, a: BackupApplied): String {
        val n = a.hiddenMarkUsers
        val one = if (n == 1) a.hiddenMarkNames.singleOrNull()?.let { shownName(it) }?.takeIf { it.isNotEmpty() } else null
        // rev-vc57b NIT-3: the cleaned name is direction-isolated, so a right-to-left name can't move the quotes / dash.
        return if (one != null) ctx.getString(R.string.fx66_imp_hidden_mark_named, android.text.BidiFormatter.getInstance().unicodeWrap(one))
        else Fmt.plural(ctx, R.plurals.fx66_imp_hidden_marks, n, n)
    }

    /** "Imported: 3 hosts · 2 keys" (or "Nothing new"): the head of the snack and the result page's subtitle. */
    private fun appliedSummary(ctx: Context, a: BackupApplied): String {
        fun n(k: BackupRecordKind) = a.added(k) + a.replaced(k)
        val parts = listOf(
            R.plurals.p4s_n_hosts to n(BackupRecordKind.HOST), R.plurals.p4s_n_keys to n(BackupRecordKind.KEY),
            R.plurals.p4s_n_passwords to n(BackupRecordKind.PASSWORD), R.plurals.p4s_n_tokens to n(BackupRecordKind.SERVICE_TOKEN),
            R.plurals.p4s_n_snippets to n(BackupRecordKind.SNIPPET), R.plurals.p4s_n_known to n(BackupRecordKind.KNOWN_HOST),
            R.plurals.p10s_n_projects to a.projects, // 1.0 (settings10)
        )
        val any = parts.any { it.second > 0 }
        val what = if (any) counts(ctx, parts) else ctx.getString(R.string.p4s_imp_settings)
        return if (!any && !a.settingsApplied) ctx.getString(R.string.p4s_imp_nothing_new) else ctx.getString(R.string.p4s_imp_done, what)
    }

    /** ux-0.4 S8: nothing to follow up = the 6 s snack is enough. */
    private fun plainResult(a: BackupApplied): Boolean =
        a.hostFallbacks.isEmpty() && a.serverKeysKept == 0 && a.invalidTotal + a.forwardsDropped == 0 &&
            a.hiddenMarkUsers == 0 // fix66 (NIT-2): the note needs the result page, not only the 6 s snack

    /**
     * 0.5 R12: does [h] still need what the restore couldn't bring back? The restore set a key / password host to
     * ask-every-time and a service-token route to browser sign-in; the user fixing it in the host editor puts a key,
     * password or service token back.
     */
    private fun stillNeeds(h: com.lulabs.consolu.core.model.Host, why: SecretFallback): Boolean = when (why) {
        SecretFallback.KEY_MISSING, SecretFallback.PASSWORD_MISSING -> h.auth is com.lulabs.consolu.core.model.HostAuth.AskEveryTime
        SecretFallback.SERVICE_TOKEN_MISSING ->
            (h.route as? com.lulabs.consolu.core.model.Route.CloudflareAccess)?.auth !is com.lulabs.consolu.core.model.AccessAuth.ServiceToken
    }

    /**
     * ux-0.4 S8 (ux04fix): the import sheet's result page. Header = "Backup restored" + the counts; hosts that need their
     * key, password or service token again are rows that open that host's editor (the sheet stays, so the next one is
     * one tap away); then kept host keys and skipped items as plain lines; Done closes. A host deleted meanwhile is
     * left out. The page is cancelable again (the apply finished).
     */
    private fun showResult(act: BaseActivity, sh: Sheet, a: BackupApplied) {
        val stores = Backend.stores(act)
        sh.body.removeAllViews(); sh.footer.removeAllViews()
        sh.cancelable = true
        sh.header(act.getString(R.string.p4s_res_title), appliedSummary(act, a),
            Controls.tile(act, R.drawable.ic_cl_check, R.color.cl_ok, R.color.cl_ok_soft))
        val fixesAtStart = a.hostFallbacks.mapNotNull { (id, why) -> stores.hosts.get(id)?.let { it to why } }
        if (fixesAtStart.isNotEmpty()) {
            // 0.5 R12 (review-ux-0.4-r): the rows live in their own box, refilled whenever the sheet's window gets focus back
            // (the user returns from a host's editor), so a host whose key, password or token is set again drops out.
            val box = Ui.vbox(act)
            sh.body.addView(box, lp(MATCH, WRAP))
            fun fill() {
                val fixes = a.hostFallbacks.mapNotNull { (id, why) -> stores.hosts.get(id)?.takeIf { stillNeeds(it, why) }?.let { it to why } }
                    .sortedBy { it.first.displayName.lowercase() }
                box.removeAllViews()
                if (fixes.isEmpty()) return
                box.addView(sectionLabel(act, act.getString(R.string.p4s_res_needs_title)), lp(MATCH, WRAP).m(act, 22, 4, 22, 6))
                val list = FieldGroup(act)
                for ((h, why) in fixes.take(MAX_FIX_ROWS)) {
                    val sub = act.getString(when (why) {
                        SecretFallback.KEY_MISSING -> R.string.p4s_res_fix_key
                        SecretFallback.PASSWORD_MISSING -> R.string.p4s_res_fix_password
                        SecretFallback.SERVICE_TOKEN_MISSING -> R.string.p4s_res_fix_token
                    })
                    val r = Controls.Row(act)
                    r.title.text = h.displayName; Ui.oneLine(r.title)
                    r.sub(sub)
                    r.lead(Ui.image(act, if (why == SecretFallback.PASSWORD_MISSING) R.drawable.ic_cl_lock else R.drawable.ic_cl_key,
                        R.color.cl_access, 22), 22, 14)
                    r.trail(Controls.chevron(act))
                    r.onClick { Haptics.tap(it); act.startActivity(HostEditActivity.intent(act, h.id)) }
                    r.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(h.displayName, sub))
                    Ui.a11yActions(r, click = act.getString(R.string.cl_edit))
                    list.add(r)
                }
                box.addView(list, FieldGroup.lpCard(act, 4))
                val more = fixes.size - MAX_FIX_ROWS
                if (more > 0) box.addView(Ui.text(act, act.getString(R.string.p4s_imp_conflict_more, more), Type.CAPTION, R.color.cl_muted),
                    lp(MATCH, WRAP).m(act, 24, 0, 24, 6))
            }
            fill()
            box.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (focused && box.isAttachedToWindow) fill() }
        }
        val notes = ArrayList<String>()
        if (a.serverKeysKept > 0) notes.add(Fmt.plural(act, R.plurals.p4s_imp_keys_kept, a.serverKeysKept, a.serverKeysKept))
        val bad = a.invalidTotal + a.forwardsDropped
        if (bad > 0) notes.add(Fmt.plural(act, R.plurals.p4s_imp_invalid, bad, bad))
        if (a.hiddenMarkUsers > 0) notes.add(hiddenMarkNote(act, a))
        for (n in notes) {
            val r = Ui.hbox(act).apply { gravity = Gravity.TOP }
            r.addView(Ui.image(act, R.drawable.ic_cl_info, R.color.cl_info, 18), lp(dp(act, 18), dp(act, 18)).m(act, 0, 1, 10, 0))
            r.addView(Ui.text(act, n, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }, lp(0, WRAP, 1f))
            r.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; r.isFocusable = true; r.contentDescription = n
            Ui.quiet(r.getChildAt(0), r.getChildAt(1))
            sh.body.addView(r, lp(MATCH, WRAP).m(act, 24, 8, 24, 4))
        }
        val done = Controls.primary(act, act.getString(R.string.cl_done)) { Haptics.tap(it); sh.dismiss() }
        sh.footer.addView(done, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        VaultUi.announce(sh.body, SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(act.getString(R.string.p4s_res_title), appliedMessage(act, a))))
    }

    /** secfix04 B-2: what export wrote + Vault items it couldn't read. */
    private class ExportResult(val written: BackupSummary, val unreadable: Int)

    private fun strengthHint(ctx: Context, s: CharSequence?): String {
        val n = PassStrength.length(s)
        return when {
            n == 0 -> ctx.getString(R.string.p4s_pass_helper)
            n < PassStrength.MIN_LEN -> ctx.getString(R.string.p4s_pass_short, n)
            else -> ctx.getString(when (PassStrength.level(s!!)) {
                PassStrength.Level.WEAK -> R.string.p4s_strength_weak
                PassStrength.Level.FAIR -> R.string.p4s_strength_fair
                PassStrength.Level.GOOD -> R.string.p4s_strength_good
                PassStrength.Level.STRONG -> R.string.p4s_strength_strong
            })
        }
    }

    /**
     * Import: BackupError code (or a raw failure) → one message (C08 13:36 routing of data04's codes). Exhaustive on purpose:
     * a new code must get a deliberate message here. WRONG_OR_DAMAGED stays ONE combined message — the app never tells a
     * wrong passphrase apart from a damaged file (P-8). PASSPHRASE_TOO_SHORT can't come from decrypt today; if it ever does,
     * it is "wrong passphrase" too (no backup was made with a short one) and gets the same combined message. BAD_HEADER,
     * PARAMS_OUT_OF_RANGE, BAD_MAGIC, TOO_BIG and NEWER_VERSION are found in the header, before the passphrase is used, so
     * naming them tells nobody anything about the passphrase.
     */
    private fun importProblem(e: Throwable?): Int {
        if (e is OutOfMemoryError) return R.string.p4s_imp_memory
        if (e is BackupPayloadException) return if (e.newer) R.string.p4s_imp_newer else R.string.p4s_imp_wrong
        val code = (e as? BackupError)?.code ?: return R.string.p4s_imp_unreadable // I/O, anything else
        return when (code) {
            BackupError.Code.BAD_MAGIC -> R.string.p4s_imp_not_backup
            BackupError.Code.TOO_BIG -> R.string.p4s_imp_too_big
            BackupError.Code.BAD_HEADER -> R.string.p4s_imp_damaged
            BackupError.Code.PARAMS_OUT_OF_RANGE -> R.string.p4s_imp_params
            BackupError.Code.WRONG_OR_DAMAGED -> R.string.p4s_imp_wrong
            BackupError.Code.NEWER_VERSION -> R.string.p4s_imp_newer
            BackupError.Code.PASSPHRASE_TOO_SHORT -> R.string.p4s_imp_wrong
            BackupError.Code.OUT_OF_MEMORY -> R.string.p4s_imp_memory
        }
    }

    /** Export: failure → message. PASSPHRASE_TOO_SHORT is shown on the field by the caller (p4s_pass_short). */
    private fun exportProblem(e: Throwable?): Int {
        if (e is SaveFailed) return R.string.p4s_exp_failed
        if (e is OutOfMemoryError) return R.string.p4s_exp_memory
        val code = (e as? BackupError)?.code ?: return R.string.p4s_exp_make_failed
        return when (code) {
            BackupError.Code.OUT_OF_MEMORY -> R.string.p4s_exp_memory
            BackupError.Code.TOO_BIG -> R.string.p4s_exp_too_big
            BackupError.Code.PASSPHRASE_TOO_SHORT -> R.string.p4s_pass_min
            BackupError.Code.BAD_MAGIC, BackupError.Code.BAD_HEADER, BackupError.Code.PARAMS_OUT_OF_RANGE,
            BackupError.Code.WRONG_OR_DAMAGED, BackupError.Code.NEWER_VERSION -> R.string.p4s_exp_make_failed
        }
    }

    /** The device-local security settings (P-9) survive a restore unchanged; no write when nothing differs. */
    private fun keepDeviceSecurity(stores: AppStores, before: Settings) {
        val now = stores.settings.get()
        if (now.appLock == before.appLock && now.lockAfterSec == before.lockAfterSec && now.hideInRecents == before.hideInRecents) return
        stores.settings.update { it.copy(appLock = before.appLock, lockAfterSec = before.lockAfterSec, hideInRecents = before.hideInRecents) }
    }

    /** The encrypted bytes couldn't be written to the picked place (the document is deleted; "try another place"). */
    private class SaveFailed(cause: Throwable) : Exception(cause.javaClass.simpleName, cause)

    // ===================================================================================================== files
    /** `consolu-backup-YYYYMMDD-HHMM.consolu` in local time (§4). */
    private fun fileName(): String = "consolu-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".consolu"

    private fun writeDocument(act: Activity, uri: Uri, bytes: ByteArray) {
        val cr = act.contentResolver
        val os = (try { cr.openOutputStream(uri, "wt") } catch (_: Exception) { null }) ?: cr.openOutputStream(uri, "w")
            ?: throw IOException("no output stream")
        os.use { it.write(bytes); it.flush() }
    }

    private fun deleteQuietly(act: Activity, uri: Uri) {
        try { DocumentsContract.deleteDocument(act.contentResolver, uri) } catch (_: Exception) {}
    }

    private class FileRead(val label: String?, val info: String?, val bytes: ByteArray?, val problem: Int)

    /** SAF read (off main): name + size query, ≤ 16 MiB into memory, then the header (no passphrase needed). */
    private fun readBackupFile(act: Activity, uri: Uri): FileRead {
        var name = "backup"
        var size = -1L
        try {
            act.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        } catch (_: Exception) {}
        if (size > MAX_FILE) return FileRead(null, null, null, R.string.p4s_imp_too_big)
        val bytes = try {
            val ins = act.contentResolver.openInputStream(uri) ?: return FileRead(null, null, null, R.string.p4s_imp_unreadable)
            ins.use { s ->
                val out = ByteArrayOutputStream(if (size in 1..MAX_FILE.toLong()) size.toInt() else 64 * 1024)
                val buf = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val r = s.read(buf)
                    if (r < 0) break
                    total += r
                    if (total > MAX_FILE) return FileRead(null, null, null, R.string.p4s_imp_too_big)
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            return FileRead(null, null, null, R.string.p4s_imp_unreadable)
        }
        val label = act.getString(R.string.cl_file_chip, name, Fmt.size(act, bytes.size.toLong()))
        val h = try { BackupCodec.peekHeader(bytes) } catch (e: Exception) {
            return FileRead(null, null, null, if (e is BackupError) importProblem(e) else R.string.p4s_imp_not_backup)
        }
        if (h.version > SUPPORTED_VERSION) return FileRead(null, null, null, R.string.p4s_imp_newer)
        val created = h.created.toLong()
        val ms = if (created < 100_000_000_000L) created * 1000L else created // contract: epoch seconds
        val whenText = Fmt.dateTime(act, ms, DateFormat.MEDIUM, DateFormat.SHORT) // 1.2.13 fix69: text language, not locales[0]
        return FileRead(label, act.getString(R.string.p4s_imp_file_info, whenText, h.app), bytes, 0)
    }

    // ===================================================================================================== views
    /** A Settings-style switch row (one TalkBack stop: the switch, read with title + summary). */
    private fun switchRow(act: Context, title: CharSequence, desc: CharSequence, icon: Int, sw: CSwitch): Controls.Row {
        val r = Controls.row(act, title, desc, icon)
        Type.apply(r.title, Type.ROW_TITLE)
        r.trail(sw)
        sw.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join), listOf(title, desc))
        r.onClick { if (sw.isEnabled) sw.performClick() }
        Ui.quiet(r.texts, r.title, r.sub)
        r.leading?.let { Ui.quiet(it) }
        r.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return r
    }

    private fun valueRow(act: Context, label: String, value: String): View {
        val r = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 16, 11, 16, 11)
        r.addView(Ui.text(act, label, Type.BODY_SM, R.color.cl_text), lp(0, WRAP, 1f))
        r.addView(Ui.text(act, value, Type.BODY_SM, R.color.cl_muted).apply { typeface = Ui.mono(act) }, lp(WRAP, WRAP).m(act, 12, 0, 0, 0))
        r.isFocusable = true
        r.contentDescription = label + act.getString(R.string.vs_colon) + value // 1.0 (settings10): 「：」 in zh
        Ui.quiet(r.getChildAt(0), r.getChildAt(1))
        return r
    }

    private fun sectionLabel(act: Context, s: String): TextView =
        Ui.text(act, s, Type.SECTION, R.color.cl_muted).apply { isAccessibilityHeading = true }

    private fun statusLine(act: Context): TextView = Ui.text(act, null, Type.CAPTION, R.color.cl_err).apply {
        visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    /** The "can't be recovered" note: shield in access colour, text in cl_text on access_soft (contrast in the lane file). */
    private fun warning(act: Context, s: String): View {
        val r = Ui.hbox(act).apply { gravity = Gravity.TOP }
        r.background = Ui.round(act, Ui.color(act, R.color.cl_access_soft), 14f)
        Ui.pad(r, 14, 12, 14, 12)
        r.addView(Ui.image(act, R.drawable.ic_cl_shield, R.color.cl_access, 18), lp(dp(act, 18), dp(act, 18)).m(act, 0, 1, 10, 0))
        r.addView(Ui.text(act, s, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }, lp(0, WRAP, 1f))
        r.isFocusable = true
        r.contentDescription = s
        Ui.quiet(r.getChildAt(0), r.getChildAt(1))
        return r
    }

    // ===================================================================================================== secrets
    /** The field's text as a fresh CharArray (null when empty). Never a String. */
    private fun chars(e: Editable?): CharArray? {
        if (e == null || e.isEmpty()) return null
        return CharArray(e.length).also { e.getChars(0, e.length, it, 0) }
    }

    /** Constant-time-ish comparison of two fields without making Strings. */
    private fun sameText(a: CharSequence?, b: CharSequence?): Boolean {
        val x = a ?: ""; val y = b ?: ""
        if (x.length != y.length) return false
        var diff = 0
        for (i in 0 until x.length) diff = diff or (x[i].code xor y[i].code)
        return diff == 0
    }

    /** Overwrites the field's buffer, then clears it (best effort: the IME may hold its own copy). */
    private fun wipe(f: FieldRow) {
        val e = f.edit.text ?: return
        val n = e.length
        if (n > 0) e.replace(0, n, " ".repeat(n))
        e.clear()
    }
}
