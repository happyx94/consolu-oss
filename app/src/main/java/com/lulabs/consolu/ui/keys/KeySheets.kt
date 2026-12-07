package com.lulabs.consolu.ui.keys

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.vault.SecretShield
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.PickerRow
import com.lulabs.consolu.ui.kit.RadioRow
import com.lulabs.consolu.ui.kit.Segmented
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.port.ImportResult

/** Generate / import key sheets, shared by the Vault tab and the host editor's "Sign in with" picker. */
object KeySheets {
    private const val MAX_KEY_FILE = 64 * 1024

    fun generate(act: BaseActivity, onDone: (KeyEntry) -> Unit) {
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.cl_key_gen_title), act.getString(R.string.cl_auth_generate_desc),
            Controls.tile(act, R.drawable.ic_cl_key, R.color.cl_accent_text, R.color.cl_accent_soft))
        val name = FieldRow(act, act.getString(R.string.cl_key_gen_name), mono = true)
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        name.setValue(uniqueName(act, act.getString(R.string.cl_key_gen_name_default)))
        name.ime(EditorInfo.IME_ACTION_DONE) { name.edit.clearFocus() }
        val g = FieldGroup(act); g.add(name)
        sh.body.addView(g, FieldGroup.lpCard(act, 6))
        SecretShield.form(sh.body) // BUG-05: no Autofill on key forms
        sh.body.addView(Ui.text(act, act.getString(R.string.cl_key_type), Type.SECTION, R.color.cl_muted), lp(MATCH, WRAP).m(act, 22, 14, 22, 6))
        class T(val type: KeyType, val bits: Int?, val title: Int, val desc: Int)
        val types = listOf(
            T(KeyType.ED25519, null, R.string.cl_key_type_ed25519, R.string.cl_key_type_ed25519_desc),
            T(KeyType.ECDSA_P256, null, R.string.cl_key_type_ecdsa, R.string.cl_key_type_ecdsa_desc),
            T(KeyType.RSA, 4096, R.string.cl_key_type_rsa, R.string.cl_key_type_rsa_desc),
        )
        var chosen = 0
        val radios = ArrayList<RadioRow>()
        val box = FieldGroup(act)
        types.forEachIndexed { i, t ->
            val r = RadioRow(act, act.getString(t.title), act.getString(t.desc))
            r.checked = i == 0
            r.setOnClickListener { Haptics.tick(it); chosen = i; radios.forEachIndexed { j, rr -> rr.checked = j == i } }
            if (i > 0) r.visibility = View.GONE
            radios.add(r); box.add(r)
        }
        sh.body.addView(box, FieldGroup.lpCard(act, 4))
        lateinit var more: TextView
        more = Controls.textButton(act, act.getString(R.string.cl_key_more_types), R.color.cl_accent_text, Type.BUTTON_SM) {
            radios.forEach { it.visibility = View.VISIBLE }; more.visibility = View.GONE
        }
        sh.body.addView(more, lp(WRAP, WRAP).m(act, 10, 0, 0, 8))
        val status = Ui.text(act, null, Type.CAPTION, R.color.cl_err).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        sh.footer.addView(status, lp(MATCH, WRAP).m(act, 22, 0, 22, 6))
        lateinit var go: TextView
        go = Controls.primary(act, act.getString(R.string.cl_key_gen_go), R.drawable.ic_cl_key) {
            val n = name.value.trim()
            if (n.isEmpty()) { name.error(act.getString(R.string.cl_err_name_required)); Haptics.reject(it); return@primary }
            val t = types[chosen]
            go.isEnabled = false; go.text = act.getString(R.string.cl_key_generating); status.visibility = View.GONE
            sh.cancelable = false
            Backend.keyOps.generate(n, t.type, t.bits) { e, _ ->
                sh.cancelable = true
                if (e != null) {
                    Haptics.confirm(go); sh.dismiss()
                    act.stage.snack(act.getString(R.string.cl_key_generated, e.name))
                    onDone(e)
                } else {
                    go.isEnabled = true; go.text = act.getString(R.string.cl_key_gen_go)
                    status.text = act.getString(R.string.cl_key_gen_failed); status.visibility = View.VISIBLE
                    Haptics.reject(go)
                }
            }
        }
        sh.footer.addView(go, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        sh.show()
    }

    private fun uniqueName(act: Activity, base: String): String {
        val names = Backend.stores(act).keys.all().map { it.name.lowercase() }.toSet()
        if (base.lowercase() !in names) return base
        var i = 2
        while ("$base-$i".lowercase() in names) i++
        return "$base-$i"
    }

    /** Import from pasted text or a file picked with the system picker (SAF ACTION_OPEN_DOCUMENT). */
    fun import(act: BaseActivity, onDone: (KeyEntry) -> Unit) {
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.cl_key_import_title), null,
            Controls.tile(act, R.drawable.ic_cl_download, R.color.cl_accent_text, R.color.cl_accent_soft))
        var fileChars: CharArray? = null
        val seg = Segmented(act)
        seg.set(listOf(Segmented.Seg(act.getString(R.string.cl_key_import_paste), R.drawable.ic_cl_clipboard),
            Segmented.Seg(act.getString(R.string.cl_key_import_file), R.drawable.ic_cl_folder)), 0)
        sh.body.addView(seg, lp(MATCH, WRAP).m(act, 16, 0, 16, 10))
        val g = FieldGroup(act)
        val name = FieldRow(act, act.getString(R.string.cl_key_gen_name), mono = true)
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val text = FieldRow(act, act.getString(R.string.cl_key_import_field), mono = true).multiline(4)
        text.edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        text.edit.typeface = Ui.mono(act); text.edit.textSize = 12f
        text.edit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        text.edit.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        text.hint(act.getString(R.string.cl_key_import_hint))
        val file = PickerRow(act, act.getString(R.string.cl_key_import_file))
        file.setValue(PickerRow.keyChip(act, act.getString(R.string.cl_key_import_file_none), R.drawable.ic_cl_folder, R.color.cl_muted))
        file.visibility = View.GONE
        val pp = FieldRow(act, act.getString(R.string.cl_key_import_pp)).password()
        pp.visibility = View.GONE
        // BUG-05: a pasted private key and its passphrase are never Autofill data.
        SecretShield.field(pp.edit); SecretShield.field(text.edit); SecretShield.form(sh.body)
        g.add(name); g.add(text); g.add(file); g.add(pp)
        sh.body.addView(g, FieldGroup.lpCard(act, 6))
        val status = Ui.text(act, null, Type.CAPTION, R.color.cl_err).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        sh.footer.addView(status, lp(MATCH, WRAP).m(act, 22, 0, 22, 6))
        fun err(s: CharSequence?) { status.text = s; status.visibility = if (s == null) View.GONE else View.VISIBLE }

        lateinit var go: TextView
        var reading = false   // a picked file is being read (off main)
        var closed = false    // the sheet went away; a late read result is wiped, not shown
        var fileLabel: String? = null
        fun fileChip() = if (fileLabel != null) PickerRow.keyChip(act, fileLabel!!, R.drawable.ic_cl_file, R.color.cl_accent_text)
            else PickerRow.keyChip(act, act.getString(R.string.cl_key_import_file_none), R.drawable.ic_cl_folder, R.color.cl_muted)

        fun pick() {
            if (reading || !go.isEnabled) return // one pick / import at a time (double tap)
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            act.launchForResult(i) { rc, data ->
                val uri: Uri = data?.data ?: return@launchForResult
                if (rc != Activity.RESULT_OK || closed) return@launchForResult
                // Security review SHOULD-04: SAF query + read (up to 64 KiB) off the main thread — a cloud document
                // provider can block for seconds. Import is disabled and the chip says "Reading…" meanwhile.
                reading = true; go.isEnabled = false; err(null)
                file.setValue(PickerRow.keyChip(act, act.getString(R.string.cl_key_import_reading), R.drawable.ic_cl_file, R.color.cl_muted))
                Bg.run({ readKeyFile(act, uri) }) done@{ res ->
                    reading = false
                    val (label, chars, problem, rawName) = res.getOrElse { KeyFileRead("", null, act.getString(R.string.cl_key_import_unreadable)) }
                    if (closed) { Vault.zero(chars); return@done }
                    go.isEnabled = true
                    if (chars == null) { file.setValue(fileChip()); err(problem); return@done }
                    Vault.zero(fileChars); fileChars = chars; fileLabel = label
                    err(null)
                    file.setValue(fileChip())
                    // rc3-fix: the raw file name, not the localized "name・size" chip (zh-TW uses 「・」, so the
                    // old substringBefore(" ·") no longer split it).
                    if (name.value.isBlank()) name.setValue(rawName.removeSuffix(".pem").removeSuffix(".key").take(40))
                }
            }
        }
        file.onTap { pick() }
        seg.onSelect = { i ->
            text.visibility = if (i == 0) View.VISIBLE else View.GONE
            file.visibility = if (i == 1) View.VISIBLE else View.GONE
            err(null)
            if (i == 1 && fileChars == null) pick()
        }
        go = Controls.primary(act, act.getString(R.string.cl_key_import_go), R.drawable.ic_cl_download) {
            if (reading || !go.isEnabled) return@primary
            val n = name.value.trim().ifEmpty { uniqueName(act, act.getString(R.string.cl_key_gen_name_default)) }
            val src: CharArray? = if (seg.selected == 1) fileChars?.copyOf() else text.edit.text?.let { e ->
                if (e.isBlank()) null else CharArray(e.length).also { e.getChars(0, e.length, it, 0) }
            }
            if (src == null) { err(act.getString(R.string.cl_key_import_empty)); Haptics.reject(it); return@primary }
            val pass = pp.edit.text?.let { e -> if (e.isEmpty()) null else CharArray(e.length).also { e.getChars(0, e.length, it, 0) } }
            go.isEnabled = false; err(null)
            Backend.keyOps.import(n, src, pass) { r ->
                Vault.zero(src); Vault.zero(pass)
                go.isEnabled = true
                when (r) {
                    is ImportResult.Ok -> {
                        text.edit.setText(""); pp.edit.setText(""); Vault.zero(fileChars); fileChars = null
                        Haptics.confirm(go); sh.dismiss()
                        act.stage.snack(act.getString(R.string.cl_key_imported, r.key.name))
                        onDone(r.key)
                    }
                    ImportResult.NeedPassphrase -> {
                        pp.visibility = View.VISIBLE; pp.error(act.getString(R.string.cl_key_import_need_pp)); pp.focus(); Haptics.reject(go)
                    }
                    ImportResult.WrongPassphrase -> {
                        pp.visibility = View.VISIBLE; pp.error(act.getString(R.string.cl_pp_wrong)); pp.focus(); Haptics.reject(go)
                    }
                    ImportResult.NotAKey -> { err(act.getString(R.string.cl_key_import_bad)); Haptics.reject(go) }
                    ImportResult.PublicKeyOnly -> { err(act.getString(R.string.cl_key_import_public)); Haptics.reject(go) }
                    is ImportResult.Failed -> { err(r.message ?: act.getString(R.string.cl_key_import_failed)); Haptics.reject(go) }
                }
            }
        }
        sh.footer.addView(go, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        sh.onDismiss = { closed = true; Vault.zero(fileChars); fileChars = null; text.edit.setText(""); pp.edit.setText("") }
        sh.show()
    }

    /** rc3-fix: label = localized "name · 2.6 KB" chip; name = the raw display name (for the default key name). */
    private class KeyFileRead(val label: String, val chars: CharArray?, val problem: String?, val name: String = label) {
        operator fun component1() = label
        operator fun component2() = chars
        operator fun component3() = problem
        operator fun component4() = name
    }

    /** (label "name · 2.6 KB", chars, problem, name). Reads at most 64 KiB; a bigger file is refused. */
    private fun readKeyFile(act: Activity, uri: Uri): KeyFileRead {
        var name = "key"
        try {
            act.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
        } catch (_: Exception) {}
        return try {
            val ins = act.contentResolver.openInputStream(uri) ?: return KeyFileRead(name, null, act.getString(R.string.cl_key_import_unreadable))
            ins.use { s ->
                val buf = ByteArray(MAX_KEY_FILE + 1)
                var n = 0
                while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                if (n > MAX_KEY_FILE) { buf.fill(0); return KeyFileRead(name, null, act.getString(R.string.cl_key_import_file_big)) }
                val bytes = buf.copyOf(n); buf.fill(0)
                val chars = Vault.chars(bytes); bytes.fill(0)
                KeyFileRead(act.getString(R.string.cl_file_chip, name, Fmt.size(act, n.toLong())), chars, null, name)
            }
        } catch (_: Exception) {
            KeyFileRead(name, null, act.getString(R.string.cl_key_import_unreadable))
        }
    }
}
