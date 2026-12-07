package com.lulabs.consolu.ui.vault

import android.content.ActivityNotFoundException
import android.content.Intent
import com.lulabs.consolu.R
import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.service.KeyProbe
import com.lulabs.consolu.service.KeyProbeResult
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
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
import com.lulabs.consolu.ui.port.InstallResult

/**
 * Key detail sheet (Vault → tap a key). Shows only public material: the authorized_keys line (mono, selectable),
 * the SHA256 fingerprint, created date / origin, and which hosts sign in with it. Actions: copy / share the public
 * key, install it on a host over a live session, rename, delete. The private key is never read here.
 * [refresh] is called by the tab on store / session changes; a deleted key closes the sheet.
 */
class KeyDetailSheet(private val act: MainActivity, private val keyId: String, private val actions: Actions) {
    interface Actions {
        fun rename(k: KeyEntry)
        fun delete(k: KeyEntry)
    }

    private val sheet = Sheet(act.stage)
    private val content = Ui.vbox(act)
    var onDismiss: (() -> Unit)?
        get() = sheet.onDismiss
        set(v) { sheet.onDismiss = v }

    init {
        sheet.body.addView(content, lp(MATCH, WRAP))
        build()
    }

    fun show() = sheet.show()
    fun dismiss() = sheet.dismiss()

    fun refresh() {
        if (Backend.stores(act).keys.get(keyId) == null) { sheet.dismiss(); return }
        build()
    }

    private fun build() {
        val k = Backend.stores(act).keys.get(keyId) ?: return
        content.removeAllViews()
        sheet.title(k.name)
        // Header (same layout as Sheet.header, rebuilt in place so a rename updates it).
        val head = Ui.hbox(act)
        Ui.pad(head, 20, 2, 20, 14)
        head.addView(Controls.tile(act, R.drawable.ic_cl_key, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26),
            lp(dp(act, 52), dp(act, 52)).m(act, 0, 0, 14, 0))
        val hc = Ui.vbox(act)
        hc.addView(Ui.text(act, k.name, Type.HEADLINE).apply { isAccessibilityHeading = true; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, lp(MATCH, WRAP))
        hc.addView(Ui.text(act, VaultUi.dot(act, typeLabel(act, k), originLabel(act, k)), Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
        if (k.hasPassphrase) {
            hc.addView(Ui.hbox(act).apply {
                addView(Controls.badge(act, act.getString(R.string.vs_key_had_pp), Controls.Tone.INFO, R.drawable.ic_cl_lock), lp(WRAP, WRAP))
            }, lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
        }
        head.addView(hc, lp(0, WRAP, 1f))
        content.addView(head, lp(MATCH, WRAP))

        // Public material card.
        val g = FieldGroup(act)
        val (pubRow, _) = VaultUi.infoRow(act, act.getString(R.string.cl_key_public), k.publicKeyOpenSsh, mono = true, selectable = true,
            trail = Controls.iconButton(act, R.drawable.ic_cl_copy, act.getString(R.string.cl_key_copy_public), R.color.cl_muted) { v ->
                VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_public), k.publicKeyOpenSsh, v)
            })
        g.add(pubRow)
        val (fpRow, _) = VaultUi.infoRow(act, act.getString(R.string.cl_key_fingerprint), k.fingerprint, mono = true, selectable = true,
            trail = Controls.iconButton(act, R.drawable.ic_cl_copy, act.getString(R.string.vs_copy_fp), R.color.cl_muted) { v ->
                VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_fingerprint), k.fingerprint, v)
            })
        g.add(fpRow)
        val users = Backend.stores(act).hosts.usingKey(k.id)
        val usedText = if (users.isEmpty()) act.getString(R.string.vs_key_unused_long)
            else Fmt.plural(act, R.plurals.vs_key_used_by_short, users.size, users.size) +
                act.getString(R.string.vs_colon) + VaultUi.joinNames(act, users.map { it.displayName })
        g.add(VaultUi.infoRow(act, act.getString(R.string.cl_key_created, Fmt.date(act, k.createdAt)), usedText).first)
        content.addView(g, FieldGroup.lpCard(act, 8))

        // Actions.
        val list = Ui.vbox(act)
        list.addView(VaultUi.actionRow(act, R.drawable.ic_cl_copy, act.getString(R.string.cl_key_copy_public)) {
            VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_public), k.publicKeyOpenSsh, list)
        }, lp(MATCH, WRAP))
        list.addView(VaultUi.actionRow(act, R.drawable.ic_cl_share, act.getString(R.string.cl_key_share_public)) { share(act, k) }, lp(MATCH, WRAP))
        list.addView(VaultUi.actionRow(act, R.drawable.ic_cl_upload, act.getString(R.string.cl_key_install)) { installPicker(act, k) }, lp(MATCH, WRAP))
        list.addView(VaultUi.actionRow(act, R.drawable.ic_cl_rename, act.getString(R.string.cl_rename)) { actions.rename(k) }, lp(MATCH, WRAP))
        list.addView(VaultUi.actionRow(act, R.drawable.ic_cl_trash, act.getString(R.string.cl_delete), destructive = true) { actions.delete(k) }, lp(MATCH, WRAP))
        content.addView(list, lp(MATCH, WRAP).m(act, 0, 4, 0, 8))
    }

    companion object {
        fun typeLabel(act: MainActivity, k: KeyEntry): String =
            if (k.type == KeyType.RSA && k.bits > 0) act.getString(R.string.vs_key_type_bits, Fmt.keyTypeLabel(k.type), k.bits)
            else Fmt.keyTypeLabel(k.type)

        private fun originLabel(act: MainActivity, k: KeyEntry): String =
            act.getString(if (k.origin == "imported") R.string.vs_key_origin_imported else R.string.vs_key_origin_generated)

        /** Share sheet with the PUBLIC key line only. */
        fun share(act: MainActivity, k: KeyEntry) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, k.publicKeyOpenSsh)
                putExtra(Intent.EXTRA_SUBJECT, act.getString(R.string.cl_key_share_subject))
                putExtra(Intent.EXTRA_TITLE, k.name)
            }
            try {
                act.startActivity(Intent.createChooser(send, act.getString(R.string.cl_key_share_public)))
            } catch (_: ActivityNotFoundException) {
                act.stage.snack(act.getString(R.string.vs_share_none))
            }
        }

        /**
         * "Install on a host…": pick one of the live sessions. With an exec channel (Backend.keyOps.canInstallOnHost)
         * the key is appended directly; otherwise the idempotent install command is copied and the terminal opened so
         * the user pastes it (the command only carries the public key).
         */
        fun installPicker(act: MainActivity, k: KeyEntry) {
            val live = act.sessions().filter { it.isLive }
                .sortedWith(compareBy<SessionInfo>({ it.state != SessionState.CONNECTED }, { it.host.displayName.lowercase() }))
            if (live.isEmpty()) {
                // No live session: keep the copy-the-command route (paste it in any terminal on the server).
                val d = CDialog(act.stage).title(act.getString(R.string.cl_key_install_title)).message(act.getString(R.string.cl_key_install_none))
                d.custom.addView(Controls.textButton(act, act.getString(R.string.cl_key_install_copy), R.color.cl_accent_text, Type.BUTTON_SM) {
                    d.dismiss(); copyCommand(act, k)
                }.apply { gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START; Ui.pad(this, 0, 0, 12, 0) },
                    lp(WRAP, WRAP).m(act, 0, 2, 0, 0))
                d.action(act.getString(R.string.cl_close))
                // RC3-08: a tab switch keeps the activity's Stage, so the key sheet (and this dialog) must close first —
                // left up, it sat over the Hosts list and swallowed every tap until Back.
                d.action(act.getString(R.string.cl_sessions_go_hosts), primary = true) { act.stage.dismissAll(); act.goTo(0) }
                d.show(); return
            }
            val sh = Sheet(act.stage)
            sh.header(act.getString(R.string.cl_key_install_title), act.getString(R.string.cl_key_install_body),
                Controls.tile(act, R.drawable.ic_cl_upload, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
            val rows = live.map { s ->
                val r = ItemRow(act)
                val ok = s.state == SessionState.CONNECTED
                r.lead(Controls.tile(act, R.drawable.ic_cl_terminal, if (ok) R.color.cl_tile_ok else R.color.cl_tile_accent, R.color.cl_tile_term, 40, 12f, 20))
                r.title(s.host.displayName)
                r.line(VaultUi.dot(act, Fmt.address(s.host), Fmt.stateLabel(act, s)))
                r.trail(Controls.chevron(act))
                r.onTap { sh.dismiss(); install(act, k, s) }
                r.describe(act.getString(R.string.cl_key_install))
                r
            }
            sh.body.addView(VaultUi.cardOf(act, rows), Controls.cardLp(act, 0, 16))
            sh.show()
        }

        private fun install(act: MainActivity, k: KeyEntry, s: SessionInfo) {
            val name = s.host.displayName
            val ops = Backend.keyOps
            // Exec needs a CONNECTED session; one that's (re)connecting gets the paste route for when it's back.
            if (ops.canInstallOnHost && s.state == SessionState.CONNECTED) {
                act.stage.snack(act.getString(R.string.cl_key_installing, name))
                // 1.2.17 fix78c (fix74 pattern): the answer takes down only this "Installing…" snack, never a newer one
                val installing = act.stage.currentSnack
                ops.installOnHost(s.id, k) { res, why ->
                    act.runOnUiThread {
                        if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                        when (res) {
                            InstallResult.INSTALLED, InstallResult.ALREADY -> {
                                Haptics.confirm(act.stage)
                                act.stage.hideSnack(installing)
                                installed(act, k, s, res == InstallResult.INSTALLED)
                            }
                            InstallResult.FAILED -> {
                                Haptics.reject(act.stage)
                                act.stage.hideSnack(installing)
                                installFailed(act, k, s, why)
                            }
                        }
                    }
                }
                return
            }
            pasteRoute(act, k, s)
        }

        /**
         * NIT-10 (lane polish): a result the user can't miss (a dialog sits above the key sheet; the old snack could go
         * unseen) naming the host and the account, then — for a saved host that doesn't sign in with this key yet —
         * "Use this key for <host>", so the key's "used by" line follows (the open key sheet refreshes on the store change).
         */
        private fun installed(act: MainActivity, k: KeyEntry, s: SessionInfo, fresh: Boolean) {
            val name = s.host.displayName
            val user = s.host.username
            val d = CDialog(act.stage)
                .title(act.getString(if (fresh) R.string.cl_key_installed else R.string.cl_key_install_already, name))
                .message(act.getString(if (fresh) R.string.cl_key_installed_body else R.string.cl_key_install_already_body, user, name))
            val stores = Backend.stores(act)
            val saved = stores.hosts.get(s.host.id)
            val usesIt = (saved?.auth as? HostAuth.Key)?.keyId == k.id
            if (saved == null || usesIt) {
                if (usesIt) d.custom.addView(Ui.text(act, act.getString(R.string.cl_key_already_used_by, saved!!.displayName), Type.CAPTION, R.color.cl_muted),
                    lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
                d.action(act.getString(R.string.cl_done), primary = true)
                d.show(); return
            }
            val dropsPw = saved.auth is HostAuth.Password
            // RC3-09: promise only what the check will prove.
            d.custom.addView(Ui.text(act, act.getString(if (dropsPw) R.string.cl_key_use_drops_pw else R.string.cl_key_use_checks),
                Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
            d.action(act.getString(R.string.cl_not_now))
            d.action(act.getString(R.string.cl_key_use_for_host, saved.displayName), primary = true) { checkThenUse(act, k, saved.id) }
            d.show()
        }

        /**
         * RC3-09 (fix4-flow): "Use this key for <host>" first proves the key signs in — a key-only check over the host's
         * own route (SessionRegistry.probeKeyLogin: the password is never sent, nothing is asked, no shell). Only an
         * accepted check switches the host and removes its saved password; a refusal or a failed check changes nothing
         * and says so. Back / Cancel stops the check (its result is dropped).
         */
        private fun checkThenUse(act: MainActivity, k: KeyEntry, hostId: String) {
            val h = Backend.stores(act).hosts.get(hostId) ?: return
            val d = CDialog(act.stage).title(act.getString(R.string.cl_key_check_title))
                .message(act.getString(R.string.cl_key_check_body, h.displayName, h.username))
            d.custom.addView(com.lulabs.consolu.ui.kit.spinner(act, 22), lp(dp(act, 22), dp(act, 22)).m(act, 0, 6, 0, 2))
            var over = false
            var handle: Cancellable? = null
            var unhook: (() -> Unit)? = null
            fun stop() { if (!over) { over = true; handle?.cancel() }; unhook?.invoke(); unhook = null }
            d.action(act.getString(R.string.cl_cancel)) { stop() }
            d.onDismiss = { stop() }
            d.show()
            handle = Backend.sessions(act).registry.probeKeyLogin(hostId, k.id) { r ->
                unhook?.invoke(); unhook = null
                if (over || act.isFinishing || act.isDestroyed) return@probeKeyLogin
                over = true
                d.onDismiss = null
                d.dismiss()
                when (r.verdict) {
                    KeyProbe.ACCEPTED -> useForHost(act, k, hostId)
                    KeyProbe.REJECTED -> { Haptics.reject(act.stage); keyRefused(act, h, r) }
                    KeyProbe.FAILED -> { Haptics.reject(act.stage); keyCheckFailed(act, k, h, r) }
                }
            }
            // F4-NIT-11 (fix4-rf): a recreate (theme / locale / font scale) destroys this activity mid-check; stop the probe
            // then, instead of letting its connection run up to KEY_PROBE_TIMEOUT_MS for a result nobody can see.
            if (!over) unhook = cancelOnDestroy(act) { stop() }
        }

        /**
         * Runs [onDestroyed] once if [act] is destroyed before the returned unhook is called (per-activity lifecycle
         * callbacks, API 29+; minSdk 31). No MainActivity change: the hook lives and dies with this one check.
         */
        private fun cancelOnDestroy(act: android.app.Activity, onDestroyed: () -> Unit): () -> Unit {
            val cb = object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityDestroyed(a: android.app.Activity) { act.unregisterActivityLifecycleCallbacks(this); onDestroyed() }
                override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
                override fun onActivityStarted(a: android.app.Activity) {}
                override fun onActivityResumed(a: android.app.Activity) {}
                override fun onActivityPaused(a: android.app.Activity) {}
                override fun onActivityStopped(a: android.app.Activity) {}
                override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            }
            act.registerActivityLifecycleCallbacks(cb)
            return { act.unregisterActivityLifecycleCallbacks(cb) }
        }

        /** The server refused the key: nothing changed (the saved password stays), with the likely reasons and Details. */
        private fun keyRefused(act: MainActivity, h: com.lulabs.consolu.core.model.Host, r: KeyProbeResult) {
            val hadPw = h.auth is HostAuth.Password
            val d = CDialog(act.stage).title(act.getString(R.string.cl_key_check_refused_t, h.displayName))
                .message(act.getString(if (hadPw) R.string.cl_key_check_refused_pw else R.string.cl_key_check_refused_b, h.displayName, h.username))
            d.custom.addView(Ui.text(act, act.getString(R.string.cl_key_check_refused_hint), Type.CAPTION, R.color.cl_muted).apply {
                setLineSpacing(0f, 1.2f)
            }, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
            detailsAction(act, d, r)
            d.action(act.getString(R.string.cl_close), primary = true)
            d.show()
        }

        /**
         * The check couldn't tell (route, network, host key, Access…): nothing changed; the reason in plain words; Try
         * again. F4-NIT-1 / F4-NIT-2 (fix4-rf): when it stopped only because a key check never asks — the server's host key
         * isn't trusted yet, or the Access browser sign-in is missing / expired — trying again can't help: the dialog says
         * so and its primary action is Connect, which closes the key sheet and goes to that host the way a tap on it in
         * Hosts does.
         * RC4-05 (fix6): with a session to this host already up, the primary used to be Open, which showed that session —
         * it was trusted (and signed in) when it connected, so no host-key sheet or sign-in ever came and the user had no
         * way to do what the dialog asks. Now it is Reconnect ([reconnectFresh]): a fresh connection, which shows the
         * host-key sheet (or the Access sign-in) exactly as the body says.
         */
        private fun keyCheckFailed(act: MainActivity, k: KeyEntry, h: com.lulabs.consolu.core.model.Host, r: KeyProbeResult) {
            val untrusted = r.netCode == KeyProbeResult.NET_UNTRUSTED_HOST
            val signIn = r.netCode == KeyProbeResult.NET_NEEDS_SIGN_IN
            val liveSession = act.sessions().firstOrNull { it.host.id == h.id && it.isLive }
            val live = liveSession != null
            val (whyTitle, whyBody) = when {
                untrusted -> act.getString(R.string.cl_key_check_hk_new_t) to
                    act.getString(if (live) R.string.cl_key_check_hk_live_b else R.string.cl_key_check_hk_new_b, h.displayName)
                signIn -> act.getString(R.string.cl_key_check_signin_t) to
                    act.getString(if (live) R.string.cl_key_check_signin_live_b else R.string.cl_key_check_signin_b, h.displayName)
                else -> Fmt.error(act, r.failure, h, r.netCode).let { it.title to it.body }
            }
            val d = CDialog(act.stage).title(act.getString(R.string.cl_key_check_failed_t))
                .message(act.getString(R.string.cl_key_check_failed_b, h.displayName))
            d.custom.addView(Ui.text(act, whyTitle, Type.ROW_TITLE), lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
            d.custom.addView(Ui.text(act, whyBody, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
            detailsAction(act, d, r)
            d.action(act.getString(R.string.cl_close))
            if (untrusted || signIn) {
                d.action(act.getString(if (live) R.string.cl_reconnect else R.string.cl_connect), primary = true) {
                    val now = Backend.stores(act).hosts.get(h.id) ?: return@action
                    if (liveSession != null) { reconnectFresh(act, liveSession, now); return@action }
                    act.stage.dismissAll() // RC3-08: no key sheet left behind the workspace
                    act.flow.connect(now)
                }
            } else {
                d.action(act.getString(R.string.cl_retry), primary = true) { checkThenUse(act, k, h.id) }
            }
            d.show()
        }

        /**
         * RC4-05 (fix6): a fresh connection to [host] in place of its live session [s], so the host-key sheet / Access
         * sign-in comes up. Same as the workspace's Reconnect: a connected (or connecting) session is closed and opened
         * again — the shell ends, tmux keeps running, so it asks first when "Ask before closing" is on and tmux isn't in
         * use; one that is already reconnecting just tries now. Either way the workspace opens on it.
         */
        private fun reconnectFresh(act: MainActivity, s: SessionInfo, host: com.lulabs.consolu.core.model.Host) {
            val go = {
                act.stage.dismissAll() // RC3-08: no key sheet left behind the workspace
                val sm = act.sessionManager()
                val cur = sm.sessions().firstOrNull { it.id == s.id }
                if (cur != null && cur.state == SessionState.RECONNECTING) {
                    sm.retry(cur.id)
                    act.flow.openWorkspace(cur.id)
                } else {
                    if (cur != null && cur.isLive) sm.close(cur.id)
                    act.flow.connect(host)
                }
            }
            if (s.state != SessionState.RECONNECTING && act.confirmOnExit() && !s.tmux) {
                CDialog.confirm(act.stage, act.getString(R.string.cl_key_reconnect_q, host.displayName),
                    act.getString(R.string.cl_ws_disconnect_body), act.getString(R.string.cl_reconnect)) { go() }
            } else go()
        }

        /** "Details": the localized sentence + the engine's line (redacted, ErrorReport) shown in the dialog itself. */
        private fun detailsAction(act: MainActivity, d: CDialog, r: KeyProbeResult) {
            if (r.message.isNullOrBlank() && r.failure == null) return
            val box = VaultUi.monoBox(act, Fmt.errorDetails(act, r.failure, r.netCode, r.message), 11.5f, maxLines = 8, selectable = true)
            box.visibility = android.view.View.GONE
            d.custom.addView(box, lp(MATCH, WRAP).m(act, 0, 10, 0, 0))
            var btn: android.view.View? = null
            btn = d.action(act.getString(R.string.cl_err_details), dismissOnTap = false) { box.visibility = android.view.View.VISIBLE; btn?.visibility = android.view.View.GONE }
        }

        /**
         * Switches saved host [hostId] to sign in with [k] (off main: fsync'd store write); a saved password it stops using
         * is erased, as in the editor. RC3-09: only called after [checkThenUse]'s key check was accepted.
         */
        private fun useForHost(act: MainActivity, k: KeyEntry, hostId: String) {
            val stores = Backend.stores(act)
            Bg.run(work@{
                val h = stores.hosts.get(hostId) ?: return@work null
                val oldPw = (h.auth as? HostAuth.Password)?.secretRef
                val saved = stores.hosts.save(h.copy(auth = HostAuth.Key(k.id)))
                if (oldPw != null) stores.vault.delete(oldPw)
                saved to (oldPw != null)
            }) done@{ res ->
                if (act.isFinishing || act.isDestroyed) return@done
                val (h, droppedPw) = res.getOrNull() ?: run {
                    Haptics.reject(act.stage); act.stage.snack(act.getString(R.string.cl_err_save_failed)); return@done
                }
                Haptics.confirm(act.stage)
                act.stage.snack(act.getString(if (droppedPw) R.string.cl_key_now_used_by_pw else R.string.cl_key_now_used_by, h.displayName))
            }
        }

        /** "Couldn't install on X" + the reason (the server's own words in mono when it gave some), with the paste route. */
        private fun installFailed(act: MainActivity, k: KeyEntry, s: SessionInfo, why: String?) {
            val d = CDialog(act.stage).title(act.getString(R.string.cl_key_install_failed, s.host.displayName))
            if (!why.isNullOrBlank()) {
                d.custom.addView(Ui.text(act, act.getString(R.string.cl_key_install_reason), Type.CAPTION, R.color.cl_muted),
                    lp(MATCH, WRAP).m(act, 0, 0, 0, 0))
                d.custom.addView(VaultUi.monoBox(act, why, 12f, maxLines = 4, selectable = true), lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
            }
            d.action(act.getString(R.string.cl_close))
            d.action(act.getString(R.string.cl_key_install_copy_short), primary = true) { pasteRoute(act, k, s) }
            d.show()
        }

        /** Copies the install command (public key only) and offers to open the session's terminal to paste it. */
        private fun pasteRoute(act: MainActivity, k: KeyEntry, s: SessionInfo) {
            val name = s.host.displayName
            val cmd = try { SshKeys.installCommand(k.publicKeyOpenSsh) } catch (_: Exception) { null }
            if (cmd == null) { Haptics.reject(act.stage); act.stage.snack(act.getString(R.string.cl_key_install_failed, name)); return }
            VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_install), cmd, null)
            val d = CDialog(act.stage).title(act.getString(R.string.vs_install_paste_title))
                .message(act.getString(R.string.vs_install_paste_body, name))
            d.custom.addView(VaultUi.monoBox(act, cmd, 11.5f, maxLines = 5), lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
            d.custom.addView(Ui.text(act, act.getString(R.string.vs_install_paste_note), Type.CAPTION, R.color.cl_muted).apply {
                setLineSpacing(0f, 1.2f)
            }, lp(MATCH, WRAP).m(act, 0, 10, 0, 0))
            d.action(act.getString(R.string.cl_cancel))
            d.action(act.getString(R.string.vs_install_open), primary = true) {
                act.flow.openWorkspace(s.id)
            }
            d.show()
        }

        /** No live session: copy the install command to paste in any terminal on the server. */
        private fun copyCommand(act: MainActivity, k: KeyEntry) {
            val cmd = try { SshKeys.installCommand(k.publicKeyOpenSsh) } catch (_: Exception) { null }
            if (cmd == null) { Haptics.reject(act.stage); act.stage.snack(act.getString(R.string.cl_key_install_why_key)); return }
            VaultUi.copy(act, act.stage, act.getString(R.string.cl_key_install), cmd, act.stage)
            act.stage.snack(act.getString(R.string.cl_key_install_copied))
        }
    }
}
