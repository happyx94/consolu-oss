package com.lulabs.consolu.ui.vault

import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.VaultItemInfo
import com.lulabs.consolu.data.VaultKind
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.Tab
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.hosts.BreakText
import com.lulabs.consolu.ui.hosts.OpenGuard
import com.lulabs.consolu.ui.keys.KeySheets
import com.lulabs.consolu.ui.kit.BigHeader
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.OverlayFocus
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.settings.SettingsActivity

/**
 * Vault tab (lane ui-helper; DESIGN §2/§6): everything secret Consolu keeps on this phone, shown WITHOUT the
 * secrets. Four sections in surface cards:
 *  - Keys: name, type, how many hosts use it, short fingerprint → detail sheet (public key, fingerprint, copy/share,
 *    install on a live session, rename, delete).
 *  - Passwords: only the saved item's name and the hosts that use it; Forget switches those hosts to "ask every time".
 *    The password value is never read.
 *  - Cloudflare identities: browser sign-ins (email + time left) and service tokens (client ID hint, secret always
 *    "••••"); sign out / remove.
 *  - Known hosts: trusted server keys with type, fingerprint and first-seen date; forget = TOFU prompt next time.
 * Every destructive action goes through CDialog.confirm(destructive = true). MainActivity's store listeners call
 * [onStoresChanged], so the lists stay current while visible (and re-render on the next show otherwise).
 */
class VaultTab(main: MainActivity) : Tab(main) {
    private val act = main
    private val root = FrameLayout(act)
    private val scroll = ScrollView(act)
    private val col = MaxWidthColumn(act)
    private val header = BigHeader(act, act.getString(R.string.cl_vault_title))
    private val keysBox = Ui.vbox(act)
    private val pwBox = Ui.vbox(act)
    private val cfBox = Ui.vbox(act)
    private val khBox = Ui.vbox(act)
    private var visible = false
    /** fix4-rf H-1: the row currently marked isFocusedByDefault (declared before init, which calls render()). */
    private var defaultFocus: View? = null
    private var openKeyId: String? = null
    private var keySheet: KeyDetailSheet? = null
    override val view: View get() = root

    private val stores: AppStores get() = Backend.stores(act)

    init {
        SecretShield.form(act.window.decorView) // BUG-05 (lane polish): see HostsTab
        header.sub(act.getString(R.string.cl_vault_sub))
        header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_gear, act.getString(R.string.cl_settings), R.color.cl_text) {
            if (OpenGuard.idle(act.stage) && OpenGuard.launch(SettingsActivity::class.java)) main.openSettings() // RC3-02b
        })
        col.addView(header, lp(MATCH, WRAP))

        val keyActions = VaultUi.actions(act,
            Controls.textButton(act, act.getString(R.string.cl_key_import), R.color.cl_accent_text, Type.BUTTON_SM) { importKey() },
            Controls.textButton(act, act.getString(R.string.cl_key_generate), R.color.cl_accent_text, Type.BUTTON_SM) { generateKey() })
        col.addView(Controls.section(act, act.getString(R.string.cl_vault_keys), keyActions), lp(MATCH, WRAP))
        col.addView(keysBox, lp(MATCH, WRAP))
        col.addView(Controls.section(act, act.getString(R.string.cl_vault_passwords)), lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
        col.addView(pwBox, lp(MATCH, WRAP))
        col.addView(Controls.section(act, act.getString(R.string.cl_vault_cf)), lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
        col.addView(cfBox, lp(MATCH, WRAP))
        col.addView(Controls.section(act, act.getString(R.string.cl_vault_known)), lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
        col.addView(khBox, lp(MATCH, WRAP))
        col.addView(Ui.space(act, 0, 28))

        scroll.addView(col, MaxWidthColumn.lpInScroll())
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        Ui.padForInsets(scroll, top = true, bottom = false) // S1 (review-ux-0.5): scrolled rows stop under the status bar
        root.addView(scroll, Ui.flp(MATCH, MATCH))
    }

    // ------------------------------------------------------------------------------------------------ Tab hooks
    override fun onShown() { visible = true; render() }
    override fun onHidden() { visible = false; applyDefaultFocus() }
    override fun onReselect() { scroll.smoothScrollTo(0, 0) }
    override fun onResumeTab() { if (visible) render() }
    override fun onStoresChanged() {
        if (visible) render()
        keySheet?.refresh()
    }
    override fun onSessions(list: List<SessionInfo>) { keySheet?.refresh() }
    override fun destroy() { keySheet?.dismiss(); keySheet = null }

    // ------------------------------------------------------------------------------------------------ render
    private fun render() {
        // fix4-rf H-1: with a keyboard, a re-render (store change, resume) keeps focus on the same row; it used to fall to
        // the first focusable view in the window (the Settings gear) once the focused row was rebuilt.
        val keep = if (root.isInTouchMode) -1 else rowFocusables().indexOfFirst { it.hasFocus() }
        val s = stores
        val hosts = s.hosts.all()
        renderKeys(s, hosts)
        renderPasswords(s, hosts)
        renderCf(s)
        renderKnown(s)
        applyDefaultFocus()
        if (keep < 0 || rowFocusables().any { it.hasFocus() }) return
        val now = rowFocusables()
        (now.getOrNull(keep) ?: now.lastOrNull())?.requestFocus()
    }

    /** The rows (or, in an empty section, its button) of the four sections, in order. */
    private fun rowFocusables(): List<View> = ArrayList<View>().also { out ->
        for (b in listOf(keysBox, pwBox, cfBox, khBox)) OverlayFocus.collect(b, out)
    }

    /**
     * fix4-rf H-1: the first row is the Vault tab's default keyboard focus while the tab is shown (Android puts focus
     * there when touch mode ends), not the Settings gear in the header. No rows: the first section's button.
     */
    private fun applyDefaultFocus() {
        defaultFocus?.let { if (it.isFocusedByDefault) it.isFocusedByDefault = false }
        defaultFocus = null
        if (!visible) return
        defaultFocus = rowFocusables().firstOrNull()?.also { it.isFocusedByDefault = true }
    }

    private fun renderKeys(s: AppStores, hosts: List<Host>) {
        keysBox.removeAllViews()
        val keys = s.keys.newest()
        if (keys.isEmpty()) {
            val cta = Controls.textButton(act, act.getString(R.string.cl_key_gen_title), R.color.cl_accent_text, Type.BUTTON_SM) { generateKey() }
            keysBox.addView(VaultUi.emptyCard(act, R.drawable.ic_cl_key, act.getString(R.string.cl_keys_empty), cta), Controls.cardLp(act))
            return
        }
        val rows = keys.map { k -> keyRow(k, hosts.count { (it.auth as? HostAuth.Key)?.keyId == k.id }) }
        keysBox.addView(VaultUi.cardOf(act, rows), Controls.cardLp(act))
    }

    private fun keyRow(k: KeyEntry, used: Int): View {
        val r = ItemRow(act)
        r.lead(Controls.tile(act, R.drawable.ic_cl_key, R.color.cl_accent_text, R.color.cl_accent_soft, 40, 12f, 20))
        r.title(k.name)
        val usedLine = if (used == 0) act.getString(R.string.vs_key_unused)
            else Fmt.plural(act, R.plurals.vs_key_used_by_short, used, used)
        r.line(VaultUi.dot(act, Fmt.keyTypeLabel(k.type), usedLine))
        r.line(VaultUi.fpShort(act, k.fingerprint), R.color.cl_muted, mono = true)
        r.trail(Controls.chevron(act))
        r.onTap { if (OpenGuard.idle(act.stage)) openKey(k.id) } // RC3-02b: Space / Enter behind a sheet opened another
        r.onLong { if (OpenGuard.idle(act.stage)) keyMenu(k) }
        r.describe(act.getString(R.string.vs_key_details), listOf(
            act.getString(R.string.cl_key_copy_public) to { copyPublic(k, r) },
            act.getString(R.string.cl_key_share_public) to { KeyDetailSheet.share(act, k) },
            act.getString(R.string.cl_key_install) to { KeyDetailSheet.installPicker(act, k) },
            act.getString(R.string.cl_rename) to { renameKey(k) },
            act.getString(R.string.cl_delete) to { deleteKey(k) },
        ))
        return r
    }

    private fun renderPasswords(s: AppStores, hosts: List<Host>) {
        pwBox.removeAllViews()
        val items = s.vault.list().filter { it.kind == VaultKind.PASSWORD }.sortedBy { it.label.lowercase() }
        if (items.isEmpty()) {
            pwBox.addView(VaultUi.emptyCard(act, R.drawable.ic_cl_lock, act.getString(R.string.cl_passwords_empty)), Controls.cardLp(act))
            return
        }
        val rows = items.map { info -> passwordRow(info, hosts.filter { (it.auth as? HostAuth.Password)?.secretRef == info.ref }) }
        pwBox.addView(VaultUi.cardOf(act, rows), Controls.cardLp(act))
    }

    private fun passwordRow(info: VaultItemInfo, users: List<Host>): View {
        val r = ItemRow(act)
        r.lead(Controls.tile(act, R.drawable.ic_cl_lock, R.color.cl_muted, R.color.cl_surface2, 40, 12f, 20))
        val name = info.label.ifBlank { users.firstOrNull()?.displayName ?: act.getString(R.string.vs_password_unnamed) }
        r.title(name)
        r.line(if (users.isEmpty()) act.getString(R.string.vs_unused)
            else act.getString(R.string.cl_password_for, VaultUi.joinNames(act, users.map { it.displayName })), R.color.cl_muted, maxLines = 2)
        // Only that a password exists is shown, never its value or length.
        r.line(act.getString(R.string.vs_cf_secret_masked), R.color.cl_muted, mono = true).contentDescription =
            act.getString(R.string.vs_password_saved_a11y) // TalkBack says "Password saved", not four bullets (fix4-rf H-2)
        val forget = { forgetPassword(info, name, users) }
        val menu = { passwordMenu(name, forget) }
        r.trail(VaultUi.moreButton(act) { if (OpenGuard.idle(act.stage)) menu() })
        r.onTap { if (OpenGuard.idle(act.stage)) menu() }
        r.describe(act.getString(R.string.vs_row_actions), listOf(act.getString(R.string.cl_password_forget) to forget))
        return r
    }

    private fun renderCf(s: AppStores) {
        cfBox.removeAllViews()
        val ids = s.cfIdentities.all().sortedWith(compareBy<CfIdentity>({ it.kind != CfIdentityKind.BROWSER }, { cfTitle(it).lowercase() }))
        if (ids.isEmpty()) {
            cfBox.addView(VaultUi.emptyCard(act, R.drawable.ic_cl_cloud, act.getString(R.string.cl_cf_empty)), Controls.cardLp(act))
            return
        }
        val now = System.currentTimeMillis()
        val rows = ids.map { cfRow(it, now, if (it.kind == CfIdentityKind.SERVICE_TOKEN) s.hosts.usingServiceToken(it.id) else emptyList()) }
        cfBox.addView(VaultUi.cardOf(act, rows), Controls.cardLp(act))
    }

    private fun cfTitle(c: CfIdentity): String = when (c.kind) {
        CfIdentityKind.BROWSER -> c.accessHostname
        CfIdentityKind.SERVICE_TOKEN -> c.label.ifBlank { c.accessHostname }
    }

    private fun cfRow(c: CfIdentity, now: Long, tokenUsers: List<Host>): View {
        val r = ItemRow(act)
        r.lead(Controls.tile(act, R.drawable.ic_cl_cloud, R.color.cl_access, R.color.cl_access_soft, 40, 12f, 20))
        r.title(BreakText.shown(cfTitle(c))) // 1.2 host12 (rev-vc46b SHOULD-1): display-only break marks; TalkBack/menus get the clean title
        val run: () -> Unit
        val actionLabel: String
        val icon: Int
        if (c.kind == CfIdentityKind.BROWSER) {
            c.email?.takeIf { it.isNotBlank() }?.let { r.line(act.getString(R.string.cl_cf_signed_as, it)) }
            val exp = c.expiresAt
            when {
                c.isExpired(now) -> r.line(act.getString(R.string.cl_cf_expired_short), R.color.cl_err)
                exp != null -> r.line(act.getString(R.string.cl_cf_expires_in, Fmt.span(act, exp - now)), R.color.cl_ok)
            }
            r.badge(Controls.badge(act, act.getString(R.string.cl_cf_browser), Controls.Tone.ACCESS))
            actionLabel = act.getString(R.string.cl_cf_sign_out)
            icon = R.drawable.ic_cl_logout
            run = { signOut(c) }
        } else {
            val hint = c.clientIdHint?.takeIf { it.isNotBlank() }
            if (hint != null) r.line(act.getString(R.string.cl_cf_token_row, hint), R.color.cl_muted, mono = true)
            // The client secret is never read; the mask only says "there is one".
            r.line(act.getString(R.string.vs_cf_secret_line, act.getString(R.string.vs_cf_secret_masked)), R.color.cl_muted, mono = true)
                .contentDescription = act.getString(R.string.vs_cf_secret_saved_a11y) // fix4-rf H-2: no bullets for TalkBack
            val usedLine = if (tokenUsers.isEmpty()) act.getString(R.string.vs_unused)
                else act.getString(R.string.vs_used_by_names, VaultUi.joinNames(act, tokenUsers.map { it.displayName }))
            r.line(BreakText.shown(usedLine), R.color.cl_muted, maxLines = 2).contentDescription = usedLine
            r.badge(Controls.badge(act, act.getString(R.string.cl_cf_token), Controls.Tone.ACCESS))
            actionLabel = act.getString(R.string.cl_cf_token_remove)
            icon = R.drawable.ic_cl_trash
            run = { removeToken(c) }
        }
        val menu = { Menus.show(act.stage, cfTitle(c), null, listOf(MenuItem(icon, actionLabel, destructive = true) { run() })) }
        r.trail(VaultUi.moreButton(act) { if (OpenGuard.idle(act.stage)) menu() })
        r.onTap { if (OpenGuard.idle(act.stage)) menu() }
        r.describe(act.getString(R.string.vs_row_actions), listOf(actionLabel to run))
        r.contentDescription = BreakText.clean(r.contentDescription) // 1.2 host12: the row's TalkBack text has no break marks
        return r
    }

    private fun renderKnown(s: AppStores) {
        khBox.removeAllViews()
        val list = s.knownHosts.all().sortedBy { khTitle(it).lowercase() }
        if (list.isEmpty()) {
            khBox.addView(VaultUi.emptyCard(act, R.drawable.ic_cl_shieldcheck, act.getString(R.string.cl_kh_empty)), Controls.cardLp(act))
            return
        }
        khBox.addView(VaultUi.cardOf(act, list.map { khRow(it) }), Controls.cardLp(act))
    }

    private fun khTitle(k: KnownHost): String = k.label.ifBlank { khAddress(k) }

    /** "cf:ssh.example.com" → "ssh.example.com"; "server.example:22" stays. */
    private fun khAddress(k: KnownHost): String = if (k.id.startsWith("cf:")) k.id.removePrefix("cf:") else k.id

    private fun khRow(k: KnownHost): View {
        val r = ItemRow(act)
        r.lead(Controls.tile(act, R.drawable.ic_cl_shieldcheck, R.color.cl_ok, R.color.cl_ok_soft, 40, 12f, 20))
        r.title(khTitle(k))
        if (k.label.isNotBlank()) r.line(khAddress(k), R.color.cl_muted, mono = true)
        r.line(VaultUi.dot(act, Fmt.hostKeyTypeLabel(k.keyType), act.getString(R.string.cl_kh_first_seen, Fmt.date(act, k.firstSeen))))
        r.line(k.fingerprint, R.color.cl_muted, mono = true, maxLines = 2)
        if (k.id.startsWith("cf:")) r.badge(Controls.badge(act, act.getString(R.string.cl_route_cf_short), Controls.Tone.ACCESS, R.drawable.ic_cl_cloud))
        val copyFp = { VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_fingerprint), k.fingerprint, r) }
        val forget = { forgetKnown(k) }
        val menu = {
            Menus.show(act.stage, khTitle(k), k.fingerprint, listOf(
                MenuItem(R.drawable.ic_cl_copy, act.getString(R.string.vs_copy_fp)) { copyFp() },
                MenuItem(R.drawable.ic_cl_trash, act.getString(R.string.cl_kh_forget), destructive = true) { forget() },
            ))
        }
        r.trail(VaultUi.moreButton(act) { if (OpenGuard.idle(act.stage)) menu() })
        r.onTap { if (OpenGuard.idle(act.stage)) menu() }
        r.describe(act.getString(R.string.vs_row_actions), listOf(
            act.getString(R.string.vs_copy_fp) to copyFp,
            act.getString(R.string.cl_kh_forget) to forget,
        ))
        return r
    }

    // ------------------------------------------------------------------------------------------------ keys
    // RC3-02b: the openers return while any sheet / dialog is up (onDone's openKey runs as the generate sheet closes: unguarded).
    private fun generateKey() { if (OpenGuard.idle(act.stage)) KeySheets.generate(act) { k -> if (visible) render(); openKey(k.id) } }
    private fun importKey() { if (OpenGuard.idle(act.stage)) KeySheets.import(act) { k -> if (visible) render(); openKey(k.id) } }

    private fun openKey(id: String) {
        if (stores.keys.get(id) == null) return
        keySheet?.dismiss()
        openKeyId = id
        val sh = KeyDetailSheet(act, id, object : KeyDetailSheet.Actions {
            override fun rename(k: KeyEntry) = renameKey(k)
            override fun delete(k: KeyEntry) = deleteKey(k)
        })
        sh.onDismiss = { if (keySheet === sh) { keySheet = null; openKeyId = null } }
        keySheet = sh
        sh.show()
    }

    private fun keyMenu(k: KeyEntry) {
        Menus.show(act.stage, k.name, VaultUi.fpShort(act, k.fingerprint), listOf(
            MenuItem(R.drawable.ic_cl_copy, act.getString(R.string.cl_key_copy_public)) { copyPublic(k, keysBox) },
            MenuItem(R.drawable.ic_cl_share, act.getString(R.string.cl_key_share_public)) { KeyDetailSheet.share(act, k) },
            MenuItem(R.drawable.ic_cl_upload, act.getString(R.string.cl_key_install)) { KeyDetailSheet.installPicker(act, k) },
            MenuItem(R.drawable.ic_cl_rename, act.getString(R.string.cl_rename)) { renameKey(k) },
            MenuItem(R.drawable.ic_cl_trash, act.getString(R.string.cl_delete), destructive = true) { deleteKey(k) },
        ))
    }

    private fun copyPublic(k: KeyEntry, anchor: View) =
        VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_public), k.publicKeyOpenSsh, anchor)

    private fun renameKey(k: KeyEntry) {
        val d = CDialog(act.stage).title(act.getString(R.string.cl_key_rename_title))
        val field = FieldRow(act, act.getString(R.string.cl_key_gen_name))
        field.setValue(k.name)
        SecretShield.form(d.custom) // BUG-05: no Autofill on any Vault form
        d.custom.addView(FieldGroup(act).add(field), lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
        val save = {
            val name = field.value.trim()
            if (name.isEmpty()) { field.error(act.getString(R.string.vs_name_empty)); Haptics.reject(field) }
            else {
                d.dismiss()
                if (name != k.name) stores.keys.rename(k.id, name)
                Haptics.confirm(root)
            }
        }
        field.ime(EditorInfo.IME_ACTION_DONE) { save() }
        d.action(act.getString(R.string.cl_cancel))
        d.action(act.getString(R.string.cl_save), primary = true, dismissOnTap = false) { save() }
        d.show()
        field.focus()
    }

    private fun deleteKey(k: KeyEntry) {
        val users = stores.hosts.usingKey(k.id)
        val body = StringBuilder(act.getString(R.string.cl_key_delete_body))
        if (users.isNotEmpty()) {
            body.append("\n\n").append(Fmt.plural(act, R.plurals.cl_key_used_by, users.size, users.size))
                .append("\n").append(VaultUi.joinNames(act, users.map { it.displayName }))
                .append("\n\n").append(act.getString(R.string.vs_key_delete_hosts_note))
        }
        CDialog.confirm(act.stage, act.getString(R.string.cl_key_delete_title, k.name), body, act.getString(R.string.cl_delete), destructive = true) {
            val s = stores
            // Hosts that signed in with this key fall back to "ask every time" instead of pointing at a deleted key.
            for (h in s.hosts.usingKey(k.id)) s.hosts.save(h.copy(auth = HostAuth.AskEveryTime))
            if (s.keys.delete(k.id)) {
                if (openKeyId == k.id) keySheet?.dismiss()
                Haptics.confirm(root)
                act.stage.snack(act.getString(R.string.cl_key_deleted, k.name))
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ passwords
    private fun passwordMenu(name: String, forget: () -> Unit) {
        Menus.show(act.stage, name, null, listOf(
            MenuItem(R.drawable.ic_cl_trash, act.getString(R.string.cl_password_forget), destructive = true) { forget() }))
    }

    private fun forgetPassword(info: VaultItemInfo, name: String, users: List<Host>) {
        val body = StringBuilder(act.getString(R.string.cl_password_forget_body))
        if (users.isNotEmpty()) body.append("\n\n").append(act.getString(R.string.cl_password_for, VaultUi.joinNames(act, users.map { it.displayName })))
        CDialog.confirm(act.stage, act.getString(R.string.cl_password_forget_title), body, act.getString(R.string.cl_password_forget), destructive = true) {
            val s = stores
            // Re-read at confirm time: a host may have changed while the dialog was open.
            for (h in s.hosts.all()) if ((h.auth as? HostAuth.Password)?.secretRef == info.ref) s.hosts.save(h.copy(auth = HostAuth.AskEveryTime))
            s.vault.delete(info.ref)
            Haptics.confirm(root)
            act.stage.snack(act.getString(R.string.cl_password_forgot, users.firstOrNull()?.displayName ?: name))
        }
    }

    // ------------------------------------------------------------------------------------------------ Cloudflare
    private fun signOut(c: CfIdentity) {
        CDialog.confirm(act.stage, act.getString(R.string.vs_cf_signout_title, c.accessHostname), act.getString(R.string.vs_cf_signout_body),
            act.getString(R.string.cl_cf_sign_out), destructive = true) {
            if (stores.cfIdentities.delete(c.id)) {
                Haptics.confirm(root)
                act.stage.snack(act.getString(R.string.cl_cf_signed_out, c.accessHostname))
            }
        }
    }

    private fun removeToken(c: CfIdentity) {
        val users = stores.hosts.usingServiceToken(c.id)
        // conn-fix U4 (applied by C03): "Hosts that use it can't connect…" only when a host does use it.
        val body = StringBuilder(act.getString(if (users.isEmpty()) R.string.cn_vault_token_remove_unused else R.string.cl_cf_token_remove_body))
        if (users.isNotEmpty()) {
            body.append("\n\n").append(Fmt.plural(act, R.plurals.vs_cf_token_used_by, users.size, users.size))
                .append(act.getString(R.string.vs_colon)).append(VaultUi.joinNames(act, users.map { it.displayName }))
        }
        CDialog.confirm(act.stage, act.getString(R.string.cl_cf_token_remove_title), body, act.getString(R.string.cl_cf_token_remove), destructive = true) {
            if (stores.cfIdentities.delete(c.id)) {
                Haptics.confirm(root)
                act.stage.snack(act.getString(R.string.cl_cf_token_removed, cfTitle(c)))
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ known hosts
    private fun forgetKnown(k: KnownHost) {
        CDialog.confirm(act.stage, act.getString(R.string.cl_kh_forget_title, khTitle(k)), act.getString(R.string.cl_kh_forget_body),
            act.getString(R.string.cl_kh_forget), destructive = true) {
            if (stores.knownHosts.forget(k.id)) {
                Haptics.confirm(root)
                act.stage.snack(act.getString(R.string.cl_kh_forgot, khTitle(k)))
            }
        }
    }
}
