package com.lulabs.consolu.ui.connect

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.vault.SecretShield
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.service.Prompt
import com.lulabs.consolu.service.PromptHandler
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.UiPrefs
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Overlay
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
import com.lulabs.consolu.ui.port.AccessBeginError
import com.lulabs.consolu.ui.port.AccessLoginSession
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceActivity

/**
 * The connect flow shared by every screen (lane ui, DESIGN §3/§4): starting a connect (host tap, quick connect,
 * reconnect), and answering the pipeline's prompts while this activity is visible — new host key, password,
 * keyboard-interactive, Cloudflare Access sign-in. Changed host keys are a FAILED session with HOST_KEY_CHANGED and
 * get the full-screen hard stop ([HostKeyChangedScreen]), opened by the workspace.
 */
class ConnectFlow(private val act: Activity, private val stage: Stage) : PromptHandler {
    private val shown = HashMap<Prompt, Overlay>()
    private var paused = true

    /** 0.2 (conn-fix, OBS-RC7-1): one prompt sheet at a time, the others wait in arrival order. */
    private val queue = PromptQueue<Prompt> { it.isDone }

    /** The open password sheet's "Use for N waiting sessions" row, refreshed when the queue changes. */
    private var onQueueChanged: (() -> Unit)? = null

    /** NIT-D10: Access sign-ins in flight, cancelled in [destroy] (a recreate re-shows the prompt and starts afresh). */
    private val accessLogins = HashMap<Prompt, AccessLoginSession>()

    /**
     * RC3-10 (fix4-flow): a prompt can end without its sheet — the server gave up waiting (LoginGraceTime), the
     * network went, the prompt timed out, a newer attempt replaced it. The registry publishes a change then; any sheet
     * whose prompt is done closes at once, so nobody types a password into a connection that is gone. Registered
     * while this screen is visible (onResume → onPause / destroy); callbacks arrive on the main thread.
     */
    private val sessionsWatch = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) = dropFinished()
    }
    private var watching = false

    private fun dropFinished() {
        queue.prune()
        if (shown.isNotEmpty()) shown.keys.filter { it.isDone }.forEach { k -> shown.remove(k)?.let { quietDismiss(it) } }
        if (queue.current?.isDone == true) showNext() else onQueueChanged?.invoke()
    }

    /** The sheet on screen ended: show the next waiting prompt (none while paused; onResume re-offers them). */
    private fun showNext() {
        onQueueChanged = null
        if (paused) return
        val n = queue.advance() ?: return
        present(n)
    }

    private fun watchSessions(on: Boolean) {
        if (on == watching) return
        watching = on
        val sm = Backend.sessions(act)
        if (on) sm.addListener(sessionsWatch) else sm.removeListener(sessionsWatch)
    }

    /** sessionId → fingerprint the user approved on the changed-key screen (auto-accepted once on the retry). */
    internal val approvedKeys = HashMap<String, String>()

    // ------------------------------------------------------------------------------------------ starting connects
    /**
     * Tap on a host: opens its live session, or connects and opens the workspace (progress shows there).
     * 1.1 fix48b (review-sec-vc45 SEC45-4 / review-ux-vc45 UX45-3): [bringToFront] = the caller is a screen a Workspace may
     * sit below (Settings › Port forwards, opened from a Workspace's sheet): an open Workspace comes to the front
     * (REORDER_TO_FRONT + SINGLE_TOP → onNewIntent selects the session, as [connectAndOpen]) instead of a second one stacking
     * above the caller; Back from it returns to the caller. The gone-host and username checks are the same either way.
     */
    fun connect(host: Host, bringToFront: Boolean = false) {
        if (goneHost(host)) { hostGoneConnectSnack(host); return }
        if (host.username.isBlank()) { askUser(host) { connect(it, bringToFront) }; return }
        if (ConnectRoute.of(bringToFront) == ConnectRoute.REORDER_TO_FRONT) openFront(host) else open(host)
    }

    /** fix48b (SEC45-4): [connect] with bringToFront — the workspace intent [connectAndOpen] sends (no old-settings note). */
    private fun openFront(host: Host) {
        val s = Backend.sessions(act).open(host)
        act.startActivity(frontIntent(s.id))
    }

    /** The workspace for [sessionId], an open one brought to the front (REORDER_TO_FRONT, never CLEAR_TOP; SINGLE_TOP). */
    private fun frontIntent(sessionId: String): android.content.Intent {
        val i = WorkspaceActivity.intent(act, sessionId)
        i.removeFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return i
    }

    /**
     * 1.0 fix42 (review-sec-vc40 SEC40-1): [host] was saved, has been deleted and its Undo window is over (a session's own
     * host snapshot, e.g. Workspace › Reconnect of a live card). Never dialled again: the registry refuses it too.
     */
    private fun goneHost(host: Host): Boolean =
        !com.lulabs.consolu.service.HostGoneGuard.mayConnect(host.id, saved = Backend.stores(act).hosts.get(host.id) != null)

    /** A gone host's session was removed ([retry]). */
    private fun hostGoneSnack(host: Host) = stage.snack(act.getString(R.string.p10x_session_host_gone, host.displayName))

    /** fix43 (review-ux-vc41 UX41-3): a connect to a gone host — nothing was dialled or removed, so it says just that. */
    private fun hostGoneConnectSnack(host: Host) = stage.snack(act.getString(R.string.p10x_host_gone_connect, host.displayName))

    private fun open(host: Host) {
        val sm = Backend.sessions(act)
        val s = sm.open(host)
        openWorkspace(s.id)
    }

    /**
     * rc3-fix (UX review S6): connect from a screen that closes right after (Add/Edit host "Save & connect"). An open
     * workspace below is brought back (CLEAR_TOP + SINGLE_TOP → onNewIntent) instead of stacking a second one.
     */
    fun connectAndOpen(host: Host, oldSettings: ((SessionInfo) -> Boolean)? = null) {
        val s = Backend.sessions(act).open(host)
        // 0.3 C06 (nav03 REQUEST 2): REORDER_TO_FRONT instead of CLEAR_TOP, as WorkspaceEntry does: an open workspace
        // comes to the front (onNewIntent selects the new session) without finishing Files or an editor above it.
        val i = frontIntent(s.id) // fix48b: the same intent [connect] (bringToFront) sends
        // 1.0 fix44 (review-ux-vc42 UX42-1): open() hands back the host's LIVE session when it has one — when that session
        // still runs on the settings from before this save, the Workspace says so (snack + Reconnect).
        if (oldSettings?.invoke(s) == true) i.putExtra(WorkspaceActivity.EXTRA_OLD_SETTINGS, s.id)
        act.startActivity(i)
    }

    /** True when [askNotificationsOnce] would show its rationale (API 33+, not granted, never asked). */
    fun notificationsAskDue(): Boolean {
        val perm = android.Manifest.permission.POST_NOTIFICATIONS
        return act is BaseActivity && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            act.checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            UiPrefs.get(act).notifAsk.isEmpty()
    }

    /**
     * Security review SHOULD-01: Android 13+ starts a fresh install with notifications off, so the sessions
     * notification (status, Disconnect all) never shows. rc3-fix (UX review S12): asked after the first successful
     * session, the first time the user leaves the workspace with a connected session (WorkspaceActivity.finish), not
     * before the first connect. A one-line rationale, then the system ask; [then] runs whatever the answer. Asked once
     * (UiPrefs.notifAsk); denied → the Sessions screen stays the control, no nagging. API 31/32 have no runtime
     * permission → nothing to ask.
     */
    fun askNotificationsOnce(then: () -> Unit) {
        val base = act as? BaseActivity
        val perm = android.Manifest.permission.POST_NOTIFICATIONS
        val prefs = UiPrefs.get(act)
        if (base == null || !notificationsAskDue()) {
            then(); return
        }
        prefs.notifAsk = "asked"
        var decided = false
        val d = CDialog(stage).title(act.getString(R.string.cl_notif_ask_t)).message(act.getString(R.string.cl_notif_ask_b))
        d.action(act.getString(R.string.cl_not_now)) { decided = true; prefs.notifAsk = "not_now"; then() }
        d.action(act.getString(R.string.cl_continue), primary = true) {
            decided = true
            base.requestPermissionFor(perm) { granted -> prefs.notifAsk = if (granted) "granted" else "denied"; then() }
        }
        // Back / scrim tap = "not now" (still asked once).
        d.onDismiss = { if (!decided) { decided = true; prefs.notifAsk = "not_now"; then() } }
        d.show()
    }

    /** Retry a FAILED session; a changed host key goes to the hard-stop screen instead of retrying. */
    fun retry(s: SessionInfo) {
        // fix42 (SEC40-1): a deleted host's card (Undo over) is removed with the reason, never reconnected — every Workspace
        // reconnect path comes through here.
        // fix43 (review-ux-vc41 UX41-2): this snack is the session's one host-gone notice (an open Workspace's sync() then
        // doesn't say it again when the session leaves the registry).
        if (goneHost(s.host)) com.lulabs.consolu.service.HostGoneGuard.firstNotice(s.id)
        if (goneHost(s.host)) { Backend.sessions(act).close(s.id); hostGoneSnack(s.host); return }
        if (s.failure == com.lulabs.consolu.service.FailureCause.HOST_KEY_CHANGED) { showHostKeyChanged(s) {}; return }
        Backend.sessions(act).retry(s.id)
    }

    fun openWorkspace(sessionId: String) {
        act.startActivity(WorkspaceActivity.intent(act, sessionId))
    }

    /** Quick connect from the Hosts search bar (`user@host[:port]`, not saved). */
    fun quickConnect(text: String): Boolean {
        val r = QuickConnect.parse(text)
        if (r !is QuickConnect.Result.Ok) return false
        val now = System.currentTimeMillis()
        val existing = Backend.stores(act).hosts.findSame(r.target.username, r.target.hostname, r.target.port)
        val host = existing ?: r.target.toHost("quick-" + r.target.toString(), now)
        // 1.0 fix43 (review-sec-vc41 SEC41-1): only a host made here is a quick connect for HostGoneGuard (a saved host whose
        // id happens to start with "quick-" — Remember, a backup restore — is guarded like any saved host).
        if (existing == null) com.lulabs.consolu.service.HostGoneGuard.markQuick(host.id)
        connect(host)
        return true
    }

    private fun askUser(host: Host, then: (Host) -> Unit) {
        val sh = Sheet(stage)
        val idn = idnCaption(host)
        val hdr = sh.header(act.getString(R.string.cl_field_user), joinLines(Fmt.address(host), idn))
        if (idn != null) cleanSubA11y(hdr)
        val f = FieldRow(act, act.getString(R.string.cl_field_user)).plainAscii().hint(act.getString(R.string.cl_field_user_hint))
        val g = FieldGroup(act).add(f)
        sh.body.addView(g, FieldGroup.lpCard(act, 6))
        SecretShield.form(sh.body) // BUG-05: a lone user-name field is exactly what Autofill tries to "save"
        val go = {
            val u = f.value.trim()
            val err = QuickConnect.validateUsername(u, required = true)
            if (err != null) f.error(Fmt.parseError(act, err))
            else { sh.dismiss(); then(host.copy(username = u)) }
        }
        f.ime(EditorInfo.IME_ACTION_GO) { go() }
        sh.footer.addView(Controls.primary(act, act.getString(R.string.cl_connect)) { go() }, footerLp())
        sh.show()
    }

    // ------------------------------------------------------------------------------------------------- IDN caption
    /**
     * 1.2 int12 (host12 R-2): "Connects as xn--…" for an international address (Direct / Jump: [HostIdn.connectsAsFor]),
     * the same words as the host editor (fx52_idn_connects_as). Only the ASCII value is monospace (the label stays the UI
     * font, so 「連線時使用」 isn't drawn in a Latin mono fallback); the value gets display-only break marks
     * ([com.lulabs.consolu.ui.hosts.BreakText]) so a long punycode name wraps after a `.` / `-` group at Largest instead of
     * at an arbitrary character.
     * Muted by the sheet header's sub-line (cl_muted on the sheet surface, the existing pair).
     */
    private fun idnCaption(host: Host): CharSequence? {
        val idn = com.lulabs.consolu.ui.hosts.HostIdn.connectsAsFor(host) ?: return null
        val shown = com.lulabs.consolu.ui.hosts.BreakText.shown(idn)
        val line = act.getString(R.string.fx52_idn_connects_as, shown)
        val sb = android.text.SpannableStringBuilder(line)
        val at = line.indexOf(shown)
        if (at >= 0) sb.setSpan(android.text.style.TypefaceSpan(Ui.mono(act)), at, at + shown.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** Non-empty [parts] on their own lines, spans kept; null when nothing is left. */
    private fun joinLines(vararg parts: CharSequence?): CharSequence? {
        val sb = android.text.SpannableStringBuilder()
        for (p in parts) {
            if (p.isNullOrEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(p)
        }
        return if (sb.isEmpty()) null else sb
    }

    /** TalkBack hears the header's sub-line without the display-only break marks (host12 A-1). */
    private fun cleanSubA11y(row: View) {
        fun walk(v: View) {
            if (v is TextView) {
                val t = v.text
                if (t != null && t.contains(com.lulabs.consolu.ui.hosts.BreakText.ZWSP)) v.contentDescription = com.lulabs.consolu.ui.hosts.BreakText.clean(t)
            } else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(row)
    }

    // ------------------------------------------------------------------------------------------------- prompts
    override fun onPrompt(prompt: Prompt) {
        if (paused || prompt.isDone || shown.containsKey(prompt)) return
        if (prompt is Prompt.HostKey) {
            val approved = approvedKeys.remove(prompt.session.id)
            if (approved != null && approved == prompt.fingerprint) { prompt.accept(); return }
        }
        // OBS-RC7-1: a sheet is already up → this one waits its turn (the open password sheet may offer to answer it).
        if (!queue.offer(prompt)) { onQueueChanged?.invoke(); return }
        present(prompt)
    }

    private fun present(prompt: Prompt) {
        when (prompt) {
            is Prompt.HostKey -> showHostKey(prompt)
            is Prompt.Password -> showPassword(prompt)
            is Prompt.KeyboardInteractive -> showKi(prompt)
            is Prompt.AccessSignIn -> showAccess(prompt)
        }
    }

    fun onResume() {
        paused = false
        watchSessions(true)
        dropFinished()
        for (p in Backend.sessions(act).pendingPrompts()) onPrompt(p)
    }

    /** Leaving the screen: hide our prompt sheets WITHOUT answering them; the next visible screen re-shows them. */
    fun onPause() {
        paused = true
        dropFinished()
        // The Cloudflare sheet stays: its Custom Tab pauses us, and the token wait must survive that.
        for ((p, o) in shown.entries.toList()) if (p !is Prompt.AccessSignIn) { shown.remove(p); quietDismiss(o) }
        // Waiting prompts are re-offered by onResume (registry order = arrival order); only a kept Access sheet stays current.
        val keep = queue.current.let { it is Prompt.AccessSignIn && shown.containsKey(it) }
        queue.clear(keepCurrent = keep)
        if (!keep) onQueueChanged = null
    }

    fun destroy() {
        paused = true
        watchSessions(false)
        for (o in shown.values.toList()) quietDismiss(o)
        shown.clear()
        queue.clear()
        onQueueChanged = null
        // NIT-D10: a recreate (language change…) during an Access sign-in must not orphan its login session; the prompt
        // itself stays pending, so the new screen shows it again and starts a fresh sign-in.
        for (s in accessLogins.values.toList()) try { s.cancel() } catch (_: Exception) {}
        accessLogins.clear()
    }

    private fun quietDismiss(o: Overlay) { o.onDismiss = null; o.dismiss() }

    private fun track(p: Prompt, o: Overlay) {
        shown[p] = o
        o.onDismiss = { shown.remove(p); if (!p.isDone) p.cancel(); if (queue.current === p) showNext() }
        o.show()
    }

    private fun answered(p: Prompt) {
        shown.remove(p)?.let { quietDismiss(it) }
        accessLogins.remove(p)
        if (queue.current === p) showNext()
    }

    /**
     * OBS-RC7-1: the user@host[:port] a password prompt signs in to, and over which route (what "Use for N waiting
     * sessions" compares; fix10-core SHOULD-2-06: an Access host's server is chosen by its Access hostname).
     */
    private fun targetOf(p: Prompt): PromptTargets.Target? {
        // 0.4 (net04, P-5): a jump host's prompt signs in to the HOP: its user@host, and the route that reaches it (hop 1
        // its own route; hop 2..n the hops before it), so it's shared only with prompts for that same server.
        val hop = p.hop
        val h = hop?.host ?: p.session.host
        if (h.username.isBlank() || h.hostname.isBlank()) return null
        val key = when {
            hop == null -> PromptTargets.routeKey(h.route)
            hop.viaIds.isEmpty() -> PromptTargets.routeKey(h.route)
            else -> "jump:" + hop.viaIds.joinToString(",")
        }
        return PromptTargets.target(h.username, h.hostname, h.port, key)
    }

    /** The host a prompt is about: the jump host it came from, else the session's own host. */
    private fun promptHost(p: Prompt): Host = p.hop?.host ?: p.session.host

    /** "Jump host 1 of 2 · on the way to web" for a hop's prompt; null for the session's own host. */
    private fun hopLine(p: Prompt): String? = p.hop?.let { HopText.prompt(act, it, p.session.host.displayName) }

    private fun footerLp(top: Int = 0) = lp(MATCH, WRAP).m(act, 20, top, 20, 10)

    private fun hostTile(icon: Int, fg: Int, bg: Int) = Controls.tile(act, icon, fg, bg, 52, 16f, 26)

    // ------------------------------------------------------------------------------------------- new host key
    private fun showHostKey(p: Prompt.HostKey) {
        val host = promptHost(p)
        val sh = Sheet(stage)
        sh.cancelable = true
        val body = act.getString(R.string.cl_hk_new_body, host.displayName)
        sh.header(act.getString(R.string.cl_hk_new_title), hopLine(p)?.let { it + "\n" + body } ?: body,
            hostTile(R.drawable.ic_cl_fingerprint, R.color.cl_access, R.color.cl_access_soft))
        sh.body.addView(fingerprintBox(act.getString(R.string.cl_hk_type, Fmt.hostKeyTypeLabel(p.keyType)), p.fingerprint, R.color.cl_surface2),
            lp(MATCH, WRAP).m(act, 20, 0, 20, 12))
        sh.body.addView(howToCheck(p.keyType), lp(MATCH, WRAP).m(act, 20, 0, 20, 8))
        sh.footer.addView(Controls.primary(act, act.getString(R.string.cl_hk_trust_connect), R.drawable.ic_cl_check) {
            Haptics.confirm(it); p.accept(); answered(p)
        }, footerLp(4))
        sh.footer.addView(Controls.ghost(act, act.getString(R.string.cl_cancel)) { p.cancel(); answered(p) }, footerLp())
        track(p, sh)
    }

    /** Fingerprint card (mock 02 .fp): small label + big mono fingerprint, selectable, long-press copies. */
    fun fingerprintBox(label: CharSequence, fp: String, bgId: Int, labelColor: Int = R.color.cl_muted): View {
        val box = Ui.vbox(act)
        box.background = Ui.round(act, Ui.color(act, bgId), 14f)
        Ui.pad(box, 14, 12, 14, 12)
        box.addView(Ui.text(act, label, Type.CAPTION, labelColor))
        val code = Ui.monoText(act, prettyFp(fp), 15f).apply {
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.2f)
            contentDescription = fp
        }
        box.addView(code, lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        return box
    }

    /** SHA256:abcd… split in 4-char groups after the prefix so it can be compared by eye. */
    private fun prettyFp(fp: String): String {
        val i = fp.indexOf(':')
        if (i < 0) return fp
        val body = fp.substring(i + 1).chunked(4).joinToString(" ")
        return fp.substring(0, i + 1) + "\n" + body
    }

    private fun howToCheck(keyType: String): View {
        val col = Ui.vbox(act)
        val head = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.image(act, R.drawable.ic_cl_info, R.color.cl_accent_text, 18))
        head.addView(Ui.text(act, act.getString(R.string.cl_hk_how), Type.BUTTON_SM, R.color.cl_accent_text), lp(0, WRAP, 1f).m(act, 8, 0, 0, 0))
        val chev = Ui.image(act, R.drawable.ic_cl_chevd, R.color.cl_muted, 18)
        head.addView(chev)
        val detail = Ui.vbox(act).apply { visibility = View.GONE }
        detail.addView(Ui.text(act, act.getString(R.string.cl_hk_how_body), Type.BODY_SM, R.color.cl_muted))
        val cmd = if (keyType.contains("rsa")) "ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub"
            else if (keyType.contains("ecdsa")) "ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub"
            else act.getString(R.string.cl_hk_how_cmd)
        detail.addView(Ui.monoText(act, cmd, 12.5f, R.color.cl_text).apply {
            setTextIsSelectable(true)
            background = Ui.round(act, Ui.color(act, R.color.cl_surface2), 10f); Ui.pad(this, 10, 8, 10, 8)
        }, lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        Ui.clickable(head, 12f, neutral = true) {
            val open = detail.visibility != View.VISIBLE
            detail.visibility = if (open) View.VISIBLE else View.GONE
            chev.rotation = if (open) 180f else 0f
        }
        head.minimumHeight = dp(act, 48)
        col.addView(head, lp(MATCH, WRAP))
        col.addView(detail, lp(MATCH, WRAP))
        return col
    }

    // ------------------------------------------------------------------------------------------------ password
    private fun showPassword(p: Prompt.Password) {
        val host = promptHost(p)
        val sh = Sheet(stage)
        // OBS-RC7-1: the session's name in the title (two sessions to one server look different), its address below.
        // 0.4 (net04): a jump host's prompt names the hop in the title and says which hop of which session it is.
        // 1.2 int12 (host12 R-2): + "Connects as xn--…" (mono) under the address when the typed name is international.
        val idn = idnCaption(host)
        val sub = joinLines(hopLine(p), Fmt.address(host).takeIf { it != host.displayName }, idn, cleanPrompt(p.prompt))
        val hdr = sh.header(act.getString(R.string.cl_pw_title, host.displayName), sub,
            hostTile(R.drawable.ic_cl_lock, R.color.cl_accent_text, R.color.cl_accent_soft))
        if (idn != null) cleanSubA11y(hdr)
        val f = FieldRow(act, act.getString(R.string.cl_pw_field)).password()
        SecretShield.field(f.edit); SecretShield.form(sh.body) // BUG-05
        if (p.retry) f.error(act.getString(R.string.cl_pw_wrong))
        val remember = CSwitch(act).apply { isChecked = false }
        val g = FieldGroup(act).add(f)
        sh.body.addView(g, FieldGroup.lpCard(act, 4))
        sh.body.addView(switchRow(act.getString(R.string.cl_pw_remember), act.getString(R.string.cl_pw_remember_desc), remember),
            lp(MATCH, WRAP).m(act, 12, 0, 12, 4))
        // OBS-RC7-1: "Use for N waiting sessions of user@host" — on by default, shown only while such prompts wait.
        val share = CSwitch(act).apply { isChecked = true }
        val target = targetOf(p)
        val shareRow = switchRow(" ", act.getString(R.string.cn_pw_share_desc), share).apply { visibility = View.GONE }
        val shareTitle = ((shareRow as android.view.ViewGroup).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as TextView
        sh.body.addView(shareRow, lp(MATCH, WRAP).m(act, 12, 0, 12, 4))
        fun sharedNow(): List<Prompt.Password> = if (target == null) emptyList()
            else PromptTargets.shareable(p as Prompt, queue.waiting(), ::targetOf) { (it as? Prompt.Password)?.prompt }.filterIsInstance<Prompt.Password>()
        val refresh = {
            val n = sharedNow().size
            shareRow.visibility = if (n > 0) View.VISIBLE else View.GONE
            if (n > 0 && target != null) {
                val t = Fmt.plural(act, R.plurals.cn_pw_share, n, n, target.toString())
                shareTitle.text = t; share.contentDescription = t
            }
        }
        refresh()
        onQueueChanged = refresh
        val submit = {
            val e = f.edit.text
            if (e.isNullOrEmpty()) f.error(act.getString(R.string.cl_pw_field))
            else {
                val chars = CharArray(e.length); e.getChars(0, e.length, chars, 0)
                f.edit.text.clear()
                SecretShield.dropSession(act)
                // Read before answering: the others still waiting for the same user@host and the same question.
                val others = if (share.isChecked && shareRow.visibility == View.VISIBLE) sharedNow() else emptyList()
                p.submit(chars, remember.isChecked)
                // Each prompt keeps its own copy only until its attempt sends it; ours is wiped right after. Never saved twice.
                for (o in others) if (!o.isDone) { o.submit(chars, false); queue.remove(o) }
                chars.fill('\u0000')
                answered(p)
            }
        }
        f.ime(EditorInfo.IME_ACTION_GO) { submit() }
        sh.footer.addView(Controls.primary(act, act.getString(R.string.cl_sign_in)) { submit() }, footerLp(4))
        // RC13-D01 (conn03): a visible Cancel like the host-key and Access sheets (was: Back twice with the IME up, or a
        // drag down). Same path as Back: p.cancel() ends the attempt with the neutral "sign-in cancelled" card
        // (RC11-R02: no empty answer reaches the server); the typed text is wiped first.
        sh.footer.addView(Controls.ghost(act, act.getString(R.string.cl_cancel)) {
            f.edit.text.clear(); SecretShield.dropSession(act); p.cancel(); answered(p)
        }, footerLp())
        track(p, sh)
    }

    /** Server prompt text ("Password:") is noise; show it only when it says more than that. */
    private fun cleanPrompt(s: String?): String? {
        val t = s?.trim()?.trimEnd(':')?.trim() ?: return null
        return if (t.isEmpty() || t.equals("password", true) || t.endsWith("'s password", true)) null else s.trim()
    }

    fun switchRow(title: CharSequence, desc: CharSequence?, sw: CSwitch): View {
        val row = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 16, 10, 12, 10)
        val col = Ui.vbox(act)
        col.addView(Ui.text(act, title, Type.ROW_TITLE))
        if (desc != null) col.addView(Ui.text(act, desc, Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        row.addView(col, lp(0, WRAP, 1f))
        Ui.quiet(col)
        // UX N16: the summary is spoken too; 1.0 home10: cl_a11y_join (zh 「，」), was "$title. $desc"
        sw.contentDescription = if (desc != null) com.lulabs.consolu.ui.common.A11y.join(act, title, desc) else title
        row.addView(sw)
        Ui.clickable(row, 16f, neutral = true) { sw.performClick() }
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return row
    }

    // -------------------------------------------------------------------------------------- keyboard-interactive
    private fun showKi(p: Prompt.KeyboardInteractive) {
        val host = promptHost(p)
        val sh = Sheet(stage)
        val title = if (p.name.isNotBlank()) p.name else act.getString(R.string.cl_ki_title, host.displayName)
        val sub = listOfNotNull(hopLine(p), p.instruction.ifBlank { null }).joinToString("\n").ifEmpty { null }
        sh.header(title, sub, hostTile(R.drawable.ic_cl_shield, R.color.cl_accent_text, R.color.cl_accent_soft))
        val g = FieldGroup(act)
        val fields = p.prompts.map { kp ->
            FieldRow(act, kp.text.trim().trimEnd(':').ifBlank { act.getString(R.string.cl_pw_field) }).also {
                if (!kp.echo) it.password() else it.input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                SecretShield.field(it.edit) // BUG-05: one-time codes and answers are secrets too
                g.add(it)
            }
        }
        sh.body.addView(g, FieldGroup.lpCard(act, 6))
        SecretShield.form(sh.body)
        val submit = {
            val answers = fields.map { f -> val e = f.edit.text; CharArray(e.length).also { e.getChars(0, e.length, it, 0) } }
            fields.forEach { it.edit.text.clear() }
            SecretShield.dropSession(act)
            p.submit(answers)
            answers.forEach { it.fill('\u0000') }
            answered(p)
        }
        fields.lastOrNull()?.ime(EditorInfo.IME_ACTION_GO) { submit() }
        sh.footer.addView(Controls.primary(act, act.getString(R.string.cl_sign_in)) { submit() }, footerLp(4))
        // RC13-D01 (conn03): the keyboard-interactive sheet had no Cancel either (one-time codes, 2FA answers).
        sh.footer.addView(Controls.ghost(act, act.getString(R.string.cl_cancel)) {
            fields.forEach { it.edit.text.clear() }; SecretShield.dropSession(act); p.cancel(); answered(p)
        }, footerLp())
        track(p, sh)
    }

    // ------------------------------------------------------------------------------- Cloudflare Access sign-in
    private fun showAccess(p: Prompt.AccessSignIn) {
        val sh = Sheet(stage)
        val host = p.accessHostname
        val cfBody = if (p.expired) act.getString(R.string.cl_cf_expired) else act.getString(R.string.cl_cf_sheet_body)
        sh.header(act.getString(R.string.cl_cf_sheet_title, host), hopLine(p)?.let { it + "\n" + cfBody } ?: cfBody,
            hostTile(R.drawable.ic_cl_cloud, R.color.cl_access, R.color.cl_access_soft))
        val status = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        val statusText = Ui.text(act, act.getString(R.string.cl_cf_sheet_waiting), Type.BODY_SM, R.color.cl_muted)
        status.addView(spinner(act, 18), lp(dp(act, 18), dp(act, 18)))
        status.addView(statusText, lp(0, WRAP, 1f).m(act, 12, 0, 0, 0))
        sh.body.addView(status, lp(MATCH, WRAP).m(act, 20, 0, 20, 12))
        val where = Ui.text(act, act.getString(R.string.cl_cf_sheet_where, host), Type.CAPTION, R.color.cl_muted).apply { gravity = Gravity.CENTER }
        var session: AccessLoginSession? = null
        lateinit var openBtn: TextView
        val reopen = Controls.textButton(act, act.getString(R.string.cl_cf_sheet_reopen)) { session?.let { openCustomTab(it.url, host, p, sh) } }
        reopen.visibility = View.GONE

        fun finish(jwt: CharArray) {
            p.complete(jwt); jwt.fill('\u0000')
            statusText.text = act.getString(R.string.cl_cf_sheet_done)
            Haptics.confirm(sh)
            sh.postDelayed({ answered(p) }, 500)
            bringToFront()
        }

        // Security review MUST-02: an error card in the sheet when begin() fails — never the WebView fallback.
        val errBox = Ui.vbox(act).apply {
            visibility = View.GONE
            background = Ui.round(act, Ui.color(act, R.color.cl_err_soft), 14f)
            Ui.pad(this, 14, 12, 14, 12)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val errTitle = Ui.text(act, null, Type.ROW_TITLE, R.color.cl_err)
        val errBody = Ui.text(act, null, Type.BODY_SM, R.color.cl_text)
        errBox.addView(errTitle, lp(MATCH, WRAP))
        errBox.addView(errBody, lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
        sh.body.addView(errBox, lp(MATCH, WRAP).m(act, 20, 0, 20, 12))

        fun showBeginError(e: AccessBeginError?) {
            status.visibility = View.GONE
            val (t, b) = when (e) {
                is AccessBeginError.Failed -> Fmt.error(act, e.cause, p.session.host).let { it.title to it.body }
                else -> act.getString(R.string.cl_cf_unverified_t) to act.getString(R.string.cl_cf_unverified_b)
            }
            errTitle.text = t; errBody.text = b
            errBox.visibility = View.VISIBLE
            errBox.contentDescription = com.lulabs.consolu.ui.common.A11y.join(act, t, b) // 1.0 home10: cl_a11y_join, was "$t. $b"
            Haptics.reject(sh)
            // The button stays as "Try again": a host that can't prove it's an Access app keeps failing the same way.
            openBtn.text = act.getString(R.string.cl_retry)
            openBtn.isEnabled = true; openBtn.alpha = 1f
        }

        fun start() {
            openBtn.isEnabled = false; openBtn.alpha = 0.6f
            errBox.visibility = View.GONE
            status.visibility = View.VISIBLE
            val login = Backend.accessLogin
            // No in-app sign-in engine at all: the in-app page is the only way (same as "no browser").
            if (!login.available) { openWebView(host, p) { finish(it) }; return }
            login.begin(host) { s, err ->
                if (p.isDone || !sh.isAttachedToWindow) { s?.cancel(); return@begin }
                if (s == null) { showBeginError(err); return@begin }
                session = s
                accessLogins[p] = s
                reopen.visibility = View.VISIBLE
                openCustomTab(s.url, host, p, sh)
                s.awaitToken { jwt, _ ->
                    if (jwt != null) finish(jwt)
                    else if (!p.isDone) { status.visibility = View.GONE; openBtn.isEnabled = true; openBtn.alpha = 1f }
                }
            }
        }
        openBtn = Controls.primary(act, act.getString(R.string.cl_cf_sheet_open), R.drawable.ic_cl_external) { start() }
        sh.footer.addView(openBtn, footerLp(4))
        sh.footer.addView(where, lp(MATCH, WRAP).m(act, 20, 0, 20, 6))
        sh.footer.addView(reopen, lp(MATCH, WRAP).m(act, 20, 0, 20, 0))
        sh.footer.addView(Controls.ghost(act, act.getString(R.string.cl_cancel)) { session?.cancel(); p.cancel(); answered(p) }, footerLp(4))
        sh.onDismiss = null
        shown[p] = sh
        sh.onDismiss = { shown.remove(p); accessLogins.remove(p); session?.cancel(); if (!p.isDone) p.cancel(); if (queue.current === p) showNext() }
        sh.show()
    }

    /** Custom Tab via a raw intent (no AndroidX): ACTION_VIEW + the customtabs SESSION extra; WebView if no browser. */
    private fun openCustomTab(url: String, host: String, p: Prompt.AccessSignIn, sh: Sheet) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https") return
        val i = Intent(Intent.ACTION_VIEW, uri)
        val extras = Bundle()
        extras.putBinder("android.support.customtabs.extra.SESSION", null)
        i.putExtras(extras)
        i.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", Ui.color(act, R.color.cl_bg))
        i.putExtra("androidx.browser.customtabs.extra.SHARE_STATE", 2) // share off
        i.putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
        i.addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            // 0.4 (net04, ui04-sec REQUEST via C08 13:40): the sign-in tab is an excursion Consolu waits on, so app lock
            // "Immediately" doesn't ask for an unlock in the middle of the Cloudflare sign-in.
            com.lulabs.consolu.ui.lock.AppLock.beginExcursion()
            act.startActivity(i)
        } catch (_: ActivityNotFoundException) {
            com.lulabs.consolu.ui.lock.AppLock.endExcursion()
            stage.snack(act.getString(R.string.cl_cf_no_browser))
            openWebView(host, p) { jwt -> p.complete(jwt); jwt.fill('\u0000'); answered(p) }
        }
    }

    private fun openWebView(host: String, p: Prompt.AccessSignIn, done: (CharArray) -> Unit) {
        CfWebLogin(act, stage, host, onToken = { done(it) }, onCancel = { }).show()
    }

    /**
     * After a Custom Tab sign-in, bring Consolu back on top (best effort: may be blocked from the background).
     * fix6 / RC4-04: CLEAR_TOP | SINGLE_TOP closes the Custom Tab (it runs in our task, above [act]) and reuses [act]
     * (onNewIntent). REORDER_TO_FRONT left the tab below [act], so Back revealed the browser page; with MainActivity no
     * longer singleTask, that would now happen on Hosts too.
     */
    private fun bringToFront() {
        try {
            val i = Intent(act, act.javaClass).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            act.startActivity(i)
        } catch (_: Exception) { }
    }

    // --------------------------------------------------------------------------------------- changed host key
    /**
     * The hard stop for HOST_KEY_CHANGED. [presented] fingerprint/type come from the session's serverInfo when the
     * pipeline provides them (keys `hostkey.presented.fingerprint` / `.type`, requested from app-core).
     */
    fun showHostKeyChanged(s: SessionInfo, onClose: () -> Unit) {
        HostKeyChangedScreen(act, stage, this, s, onClose).show()
    }

    fun knownHostFor(h: Host): KnownHost? = Backend.stores(act).knownHosts.get(KnownHost.idFor(h))

    /** 0.4 (net04): the known-host entry a FAILED HOST_KEY_CHANGED session is about (a jump hop's id, else its host's). */
    fun knownHostIdFor(s: SessionInfo): String = s.serverInfo[SI_PRESENTED_ID] ?: KnownHost.idFor(s.host)

    companion object {
        const val SI_PRESENTED_FP = "hostkey.presented.fingerprint"
        const val SI_PRESENTED_TYPE = "hostkey.presented.type"
        /** 0.4 (net04): = ServerInfoKeys.PRESENTED_KNOWN_HOST_ID. */
        const val SI_PRESENTED_ID = "hostkey.presented.id"
    }
}
