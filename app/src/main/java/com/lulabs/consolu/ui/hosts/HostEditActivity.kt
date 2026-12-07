package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.vault.SecretShield
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostColor
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.ServiceTokenSave
import com.lulabs.consolu.data.SharedSecretChoice
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultKind
import com.lulabs.consolu.data.newId
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.edit.EditorBack
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.files.model.LeaveGate
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.CSwitch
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
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.groupLabel
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.sessions.SessionCardRules
import com.lulabs.consolu.ui.port.RouteStep
import com.lulabs.consolu.ui.port.RouteSummary
import com.lulabs.consolu.ui.vault.VaultUi
import com.lulabs.consolu.ui.port.StepKind
import com.lulabs.consolu.ui.port.StepState
import com.lulabs.consolu.ui.keys.KeySheets

/**
 * Add / Edit host (mock 02): name + group chip, address, username + port, sign-in picker, Route segmented control
 * (Direct / Cloudflare / Jump), Cloudflare section, Jump "Via" hops (0.4), Test route card with host-key Trust, port
 * forwards, tags and colour (0.4, lane ui04-hosts), options, notes.
 * Save validates inline (first error scrolled into view + announced); back with edits asks before discarding.
 */
class HostEditActivity : BaseActivity() {
    private lateinit var stores: AppStores
    private var original: Host? = null
    private lateinit var hostId: String

    private val root by lazy { Ui.vbox(this) }
    private val scroll by lazy { ScrollView(this) }
    private val col by lazy { Ui.vbox(this) }
    private lateinit var appBar: AppBar
    private lateinit var saveBtn: TextView
    private var saving = false
    private lateinit var bottomSave: TextView
    private lateinit var bottomConnect: TextView

    private lateinit var name: FieldRow
    private lateinit var address: FieldRow
    private lateinit var user: FieldRow
    private lateinit var port: FieldRow
    private lateinit var signIn: PickerRow
    private lateinit var password: FieldRow
    private lateinit var groupChip: TextView
    private lateinit var routeSeg: Segmented
    private lateinit var routeDesc: TextView
    private lateinit var cfBox: LinearLayout
    private lateinit var cfHost: FieldRow
    private lateinit var cfBrowser: RadioRow
    private lateinit var cfToken: RadioRow
    private lateinit var cfStatus: TextView
    private lateinit var cfId: FieldRow
    private lateinit var cfSecret: FieldRow
    /** 1.1.1 fix50 (E45-1): Service token → which saved token ([HostTokenChoice]); null = "New service token". */
    private var tokenChoice: String? = null
    private lateinit var tokenPickBox: View
    private lateinit var tokenPick: PickerRow
    private lateinit var tokFieldsView: View
    private lateinit var tokenLocked: TextView
    /** fix51 (ux-vc46 SHOULD-2): "The token this host used was removed from Vault…" (muted caption). */
    private lateinit var tokenGone: TextView
    /** 1.2 host12: "Picked for you: the only saved token…" (muted caption) while the auto-picked token is still the choice. */
    private lateinit var tokenAuto: TextView
    /** 1.2 host12: the token [HostTokenChoice.preselect] picked (null = none); the rule runs at most once per screen. */
    private var autoPicked: String? = null
    private var preselectTried = false
    /** 1.2 host12 (ux-vc46 NIT-5): typed values a pick cleared, kept in memory only while their Undo snack shows. */
    private var clearedTyped: ClearedTyped? = null
    private class ClearedTyped(val choice: String?, val id: CharArray?, val key: CharArray?) {
        fun wipe() { id?.fill('\u0000'); key?.fill('\u0000') }
    }
    private lateinit var tmuxSw: CSwitch
    private lateinit var keepAliveRow: PickerRow
    private lateinit var notes: FieldRow

    private var group: String? = null
    private var auth: HostAuth = HostAuth.AskEveryTime
    private var cf = false
    /** 0.4: Route = Jump (segment 2); [jumpSec] holds the hop ids. cf and jump are never both true. */
    private var jump = false
    private var color: HostColor? = null
    private lateinit var routeError: TextView
    private lateinit var jumpSec: JumpSection
    private lateinit var tagsSec: TagsSection
    private lateinit var fwdSec: ForwardsSection
    /** 1.0 UX10-12 (settings10r2b, C19-approved REQUEST): the "Port forwards" group heading, the [FOCUS_FORWARDS] anchor. */
    private var fwdLabel: TextView? = null
    private lateinit var swatches: HostColors.Swatches
    private lateinit var colorCaption: TextView
    private var cfUseToken = false
    private var tmux = false
    private var keepAlive: Int? = null
    private var snapshot = ""
    private lateinit var back: BackHandle

    // Test route
    private lateinit var testHead: TextView
    private lateinit var testBtn: TextView
    private lateinit var testRows: LinearLayout
    private lateinit var trustBox: LinearLayout
    private lateinit var testFacts: LinearLayout
    private var test: Cancellable? = null
    private var testStale = false
    private val testStates = HashMap<StepKind, StepState>()
    private val testRowViews = HashMap<StepKind, View>()
    private var testDraft: Host? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        com.lulabs.consolu.ui.common.ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        stores = Backend.stores(this)
        val id = intent.getStringExtra(EXTRA_ID)
        original = id?.let { stores.hosts.get(it) }
        hostId = original?.id ?: newId()
        build()
        // BUG-05: nothing on this screen is for Autofill (the whole window, incl. its sheets).
        SecretShield.form(window.decorView)
        SecretShield.form(root)
        load(original)
        if (original == null) {
            intent.getStringExtra(EXTRA_HOST)?.let { address.setValue(it) }
            intent.getStringExtra(EXTRA_USER)?.let { user.setValue(it) }
            intent.getIntExtra(EXTRA_PORT, 0).takeIf { it in 1..65535 && it != 22 }?.let { port.setValue(it.toString()) }
        }
        snapshot = draftSignature()
        back = BackHandle(this, onBack = { onSystemBack() }) // fix42b (A-S1): keyboard first (EditorBack); the app bar ✕ = leave
        updateDirty()
        if (original == null && address.value.isEmpty()) address.edit.post { if (name.value.isEmpty()) name.focus() }
        // 1.0 UX10-12 (settings10r2b): opened from the live Port forwards sheet's empty state ("Edit port forwards for <host>")
        // → scroll to the Port forwards section and put TalkBack on its heading; first open only (not on a re-create).
        if (savedInstanceState == null && intent.getStringExtra(EXTRA_FOCUS) == FOCUS_FORWARDS) fwdLabel?.let { v ->
            scroll.post {
                scroll.smoothScrollTo(0, (top(v) - dp(this, 24)).coerceAtLeast(0))
                v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    override fun onStop() {
        // Leaving the screen (Home, another app, the sign-in tab) stops a running test; results stay for when they're back.
        test?.let { it.cancel(); test = null; testDone(null, cancelled = true) }
        // 1.2 fix52 (sec-vc47 NIT-4): typed values held for Undo are wiped when the screen goes to the background.
        window.decorView.removeCallbacks(wipeTypedRun)
        clearedTyped?.wipe(); clearedTyped = null
        super.onStop()
    }

    override fun onDestroy() { test?.cancel(); test = null; cancelDiscardWait(); clearedTyped?.wipe(); clearedTyped = null; super.onDestroy() }

    // fix51 (sec NIT-2): the token pick (an identity id, never a secret) survives a re-create (Text size / language
    // change re-runs load()). Restored after the snapshot, so a changed pick still counts as an unsaved change.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_TOKEN_SET, true)
        outState.putString(STATE_TOKEN, tokenChoice)
        saveAutoPick(outState)
    }

    override fun onRestoreInstanceState(state: Bundle) {
        super.onRestoreInstanceState(state)
        if (!state.getBoolean(STATE_TOKEN_SET, false)) return
        val saved = state.getString(STATE_TOKEN)
        // Re-checked against the Vault: a token removed (or whose secret went) meanwhile falls back to New.
        tokenChoice = HostTokenChoice.restore(saved, originalTokenRef(), stores.cfIdentities.serviceTokens(), ::hasSecret)
        autoPicked = state.getString(STATE_AUTO); preselectTried = state.getBoolean(STATE_AUTO_TRIED, false)
        renderCf(); updateDirty()
        // 1.2 host12 (rev-vc46b NIT-2): only the route load() restored shows the Token row; a snack about a pick that
        // isn't on screen (Browser / Direct came back) would name a hidden control.
        if (saved != null && tokenChoice == null && saved != originalTokenRef() && cf && cfUseToken) stage.snack(getString(vanishedMsg()))
    }

    /** BUG-05: leaving the form must never end in a "save password?" sheet. */
    override fun finish() { SecretShield.dropSession(this); super.finish() }

    // --------------------------------------------------------------------------------------------- layout
    private fun build() {
        val editing = original != null
        appBar = AppBar(this)
            .nav(R.drawable.ic_cl_x, getString(R.string.cl_close)) { leave() }
            // "Edit & retry" from a failed quick connect (unsaved) reuses the Hosts tab's "Save as host" wording.
            .title(getString(when {
                editing -> R.string.cl_host_edit_title
                intent.hasExtra(EXTRA_REPLACE) -> R.string.cl_quick_connect_save
                else -> R.string.cl_host_new_title
            }))
        saveBtn = Controls.textButton(this, getString(R.string.cl_save), R.color.cl_accent_text) { save() }
        appBar.action(saveBtn)
        Ui.padForInsets(appBar, top = true, bottom = false)
        root.addView(appBar, lp(MATCH, WRAP))
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        Ui.padForInsets(col, top = false, bottom = false, ime = false)
        root.addView(scroll, lp(MATCH, 0, 1f))
        root.addView(bottomBar(), lp(MATCH, WRAP))
        stage.setContent(root)

        // --- identity
        name = FieldRow(this, getString(R.string.cl_field_name)).hint(getString(R.string.cl_field_name_hint))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        groupChip = Ui.text(this, null, Type.BADGE).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(this@HostEditActivity, 28)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(this@HostEditActivity, 140)
        }
        val chipWrap = FrameLayout(this).apply {
            minimumHeight = dp(this@HostEditActivity, 48); minimumWidth = dp(this@HostEditActivity, 48)
            addView(groupChip, Ui.flp(WRAP, WRAP, Gravity.CENTER))
            background = Ui.ripple(this@HostEditActivity, null, 16f, true)
            isClickable = true; isFocusable = true
            setOnClickListener { groupSheet() }
        }
        name.trail(chipWrap)
        address = FieldRow(this, getString(R.string.cl_field_address), mono = true).hint(getString(R.string.cl_field_address_hint)).plainAscii()
        user = FieldRow(this, getString(R.string.cl_field_user), mono = true).hint(getString(R.string.cl_field_user_hint))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            .asciiIme() // 1.1 fix47 (N44-2): en-US keyboard hint in 繁體中文
        user.edit.typeface = Ui.mono(this)
        port = FieldRow(this, getString(R.string.cl_field_port), mono = true).number().hint("22")
        signIn = PickerRow(this, getString(R.string.cl_field_signin)).onTap { authSheet() }
        password = FieldRow(this, getString(R.string.cl_auth_password_field)).password()
        SecretShield.field(password.edit)
        password.ime(EditorInfo.IME_ACTION_DONE) { password.edit.clearFocus(); hideImeNow() }
        val g1 = FieldGroup(this)
        g1.add(name); g1.add(address); g1.addPair(user, port, 0.55f); g1.add(signIn); g1.add(password)
        col.addView(g1, FieldGroup.lpCard(this, 6).m(this, 12, 6, 12, 6))

        // --- route
        col.addView(groupLabel(this, getString(R.string.cl_section_route)), lp(MATCH, WRAP))
        routeSeg = Segmented(this)
        routeSeg.set(listOf(
            Segmented.Seg(getString(R.string.cl_route_direct), R.drawable.ic_cl_plug),
            Segmented.Seg(getString(R.string.cl_route_cf_short), R.drawable.ic_cl_cloud, selectedColor = R.color.cl_access),
            // 0.4 (ui04-hosts): Jump is live; the old "soon" note and its snack (cl_jump_soon_toast) are gone.
            Segmented.Seg(getString(R.string.cl_route_jump), R.drawable.ic_cl_hop, selectedColor = R.color.cl_accent_text),
        ), 0)
        routeSeg.onSelect = { i ->
            Haptics.tick(routeSeg)
            val was = routeMode()
            cf = i == 1; jump = i == 2
            routeError.showError(null)
            renderRoute(); updateDirty()
            if (was != routeMode()) invalidateTest()
            if (jump && jumpSec.via.isEmpty()) jumpSec.render()
        }
        routeSeg.onDisabledTap = null
        col.addView(routeSeg, lp(MATCH, WRAP).m(this, 12, 0, 12, 0))
        routeError = sectionError(this)
        col.addView(routeError, lp(MATCH, WRAP).m(this, 22, 8, 22, 0))
        routeDesc = Ui.text(this, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        col.addView(routeDesc, lp(MATCH, WRAP).m(this, 22, 8, 22, 4))

        cfBox = Ui.vbox(this)
        cfHost = FieldRow(this, getString(R.string.cl_cf_hostname), mono = true).plainAscii().helper(getString(R.string.cl_cf_hostname_helper))
        cfBrowser = RadioRow(this, getString(R.string.cl_cf_browser), getString(R.string.cl_cf_browser_desc), R.color.cl_access)
        cfStatus = Ui.text(this, null, Type.Style(13f, 600), R.color.cl_ok)
        cfBrowser.extra.addView(cfStatus, lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        cfToken = RadioRow(this, getString(R.string.cl_cf_token), getString(R.string.cl_cf_token_desc), R.color.cl_access)
        cfId = FieldRow(this, getString(R.string.cl_cf_client_id), mono = true).hint(getString(R.string.cl_cf_client_id_hint))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            .asciiIme() // 1.1 fix47 (N44-2)
        cfId.edit.typeface = Ui.mono(this)
        cfId.edit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        cfSecret = FieldRow(this, getString(R.string.cl_cf_client_key), mono = true).password()
        SecretShield.field(cfSecret.edit); SecretShield.field(cfId.edit)
        // fix9-bind (OBS-RC7-2): hardware Enter on a single-line field moves focus DOWN by geometry (TextView), which picked
        // the secret's eye toggle; Enter / Down / IME Next from the Client ID now go to the Client secret field itself.
        cfId.edit.nextFocusDownId = cfSecret.edit.id; cfId.edit.nextFocusForwardId = cfSecret.edit.id
        // 1.1.1 fix50 (E45-1): with a service token already in the Vault, a "Token" picker (a saved token, or New service
        // token) sits above the Client ID / secret fields; a picked shared token hides them (nothing to type).
        tokenPick = PickerRow(this, getString(R.string.fx50_token_pick)).onTap { tokenSheet() }
        tokenPickBox = FieldGroup(this).apply { add(tokenPick) }
        cfToken.extra.addView(tokenPickBox, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        // fix51 (SHOULD-2): under the Token row when it shows, else above the fields (the row hides with no token left).
        tokenGone = Ui.text(this, getString(R.string.fx51_token_gone), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        cfToken.extra.addView(tokenGone, lp(MATCH, WRAP).m(this, 4, 8, 4, 0))
        // 1.2 host12: says why a token is already picked (the sole unused saved token for this Access hostname).
        tokenAuto = Ui.text(this, getString(R.string.fx52_token_auto), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f); visibility = View.GONE }
        cfToken.extra.addView(tokenAuto, lp(MATCH, WRAP).m(this, 4, 8, 4, 0))
        val tokFields = FieldGroup(this).apply { add(cfId); add(cfSecret) }
        tokFieldsView = tokFields
        cfToken.extra.addView(tokFields, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        tokenLocked = Ui.text(this, getString(R.string.fx50_token_locked), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        cfToken.extra.addView(tokenLocked, lp(MATCH, WRAP).m(this, 4, 8, 4, 0))
        cfBrowser.setOnClickListener { Haptics.tick(it); if (cfUseToken) invalidateTest(); cfUseToken = false; renderCf(); updateDirty() }
        // fix51 (ux NIT-6): with the Token picker showing, the tap doesn't jump to the Client ID (keyboard would push the
        // picker out of view); an explicit "New service token" pick still focuses it.
        cfToken.setOnClickListener { Haptics.tick(it); if (!cfUseToken) invalidateTest(); cfUseToken = true
            val auto = maybePreselect()
            renderCf(); updateDirty()
            if (auto) announceAutoPick()
            else if (tokenPickBox.visibility != View.VISIBLE && tokenFields() != HostTokenChoice.Fields.LOCKED) cfId.edit.post { if (cfId.value.isEmpty()) cfId.focus() } }
        val g2 = FieldGroup(this)
        g2.add(cfHost); g2.add(cfBrowser); g2.add(cfToken)
        cfBox.addView(g2, lp(MATCH, WRAP))
        col.addView(cfBox, FieldGroup.lpCard(this, 0).m(this, 12, 8, 12, 0))

        // --- 0.4 Jump route: "Via" hops + chain line (P-5)
        jumpSec = JumpSection(this, stores, hostId, targetLabel = { chainTarget() }, onChange = { updateDirty(); invalidateTest(); routeError.showError(null) })
        col.addView(jumpSec.view, FieldGroup.lpCard(this, 0).m(this, 12, 8, 12, 0))

        // --- test route
        col.addView(testCard(), lp(MATCH, WRAP).m(this, 12, 12, 12, 0))

        // --- 0.4 port forwards (P-3)
        col.addView(groupLabel(this, getString(R.string.p4h_section_forwards)).also { fwdLabel = it }, lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        fwdSec = ForwardsSection(this, onChange = { updateDirty() })
        col.addView(fwdSec.view, FieldGroup.lpCard(this, 0))

        // --- 0.4 tags + colour (P-7)
        col.addView(groupLabel(this, getString(R.string.p4h_section_tags)), lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        tagsSec = TagsSection(this, stores, onChange = { updateDirty() })
        col.addView(tagsSec.view, FieldGroup.lpCard(this, 0))
        col.addView(groupLabel(this, getString(R.string.p4h_section_color)), lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
        swatches = HostColors.Swatches(this, null) { c -> color = c; updateDirty(); renderColorCaption() }
        val colorCard = Ui.vbox(this).apply {
            background = Ui.round(this@HostEditActivity, Ui.color(this@HostEditActivity, R.color.cl_surface), Ui.R_FIELD,
                Ui.color(this@HostEditActivity, R.color.cl_line))
            Ui.pad(this, 10, 8, 10, 10)
        }
        colorCaption = Ui.text(this, null, Type.CAPTION, R.color.cl_muted)
        colorCard.addView(swatches.view, lp(MATCH, WRAP))
        colorCard.addView(colorCaption, lp(MATCH, WRAP).m(this, 6, 4, 6, 0))
        col.addView(colorCard, FieldGroup.lpCard(this, 0))

        // --- options
        col.addView(groupLabel(this, getString(R.string.cl_section_options)), lp(MATCH, WRAP))
        tmuxSw = CSwitch(this)
        tmuxSw.onUserToggle = { _, on -> tmux = on; updateDirty() }
        keepAliveRow = PickerRow(this, getString(R.string.cl_opt_keepalive)).onTap { keepAliveSheet() }
        notes = FieldRow(this, getString(R.string.cl_field_notes)).hint(getString(R.string.cl_field_notes_hint)).multiline(2)
        val g3 = FieldGroup(this)
        g3.add(flow.switchRow(getString(R.string.cl_opt_tmux), getString(R.string.cl_opt_tmux_desc), tmuxSw))
        g3.add(keepAliveRow); g3.add(notes)
        col.addView(g3, FieldGroup.lpCard(this, 0).m(this, 12, 0, 12, 0))

        if (editing) {
            col.addView(Controls.danger(this, getString(R.string.cl_delete_host), R.drawable.ic_cl_trash) { confirmDelete() },
                lp(MATCH, WRAP).m(this, 16, 22, 16, 0))
        }
        col.addView(Ui.space(this, 0, 28))

        val w = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { updateDirty() }
        }
        for (f in listOf(name, address, user, port, password, cfHost, cfId, cfSecret, notes)) f.edit.addTextChangedListener(w)
        // Anything the route test depends on (not name / user / password / notes: the test never signs in).
        val routeW = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!cleaningFields) invalidateTest() } // fix63 (rev-vc55b NIT-1)
        }
        for (f in listOf(address, port, cfHost, cfId, cfSecret)) f.edit.addTextChangedListener(routeW)
        address.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                cfHost.hint(address.value.ifEmpty { getString(R.string.cl_field_address_hint) }); renderCfStatus()
                renderAddressHelper() // 1.2 host12 (IDN gap)
                renderCfHostHelper(); dropStaleAutoPick(atAction = false) // 1.2 fix52 (MUST-1 caption, SHOULD-2)
                if (jump) jumpSec.refreshChain()
            }
        })
        name.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (jump) jumpSec.refreshChain() }
        })
        cfHost.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { renderCfStatus(); renderCfHostHelper(); dropStaleAutoPick(atAction = false) } // fix52
        })
    }

    /**
     * rc3-fix (UX review S6): a sticky bottom bar in thumb reach, primary "Save & connect" + ghost "Save" (the app-bar
     * Save stays as the second path). It rides above the IME; in landscape with the IME up its buttons step aside so
     * the form keeps its rows.
     */
    private fun bottomBar(): View {
        val c = this
        val box = Ui.vbox(c).apply { setBackgroundColor(Ui.color(c, R.color.cl_bg)) }
        box.addView(View(c).apply { setBackgroundColor(Ui.color(c, R.color.cl_line)) }, lp(MATCH, Math.max(1, dp(c, 1) / 2)))
        val actions: LinearLayout
        bottomSave = Controls.ghost(c, getString(R.string.cl_save)) { save() }
        bottomConnect = Controls.primary(c, getString(R.string.cl_save_connect), R.drawable.ic_cl_terminal) { save(connect = true) }
        if (Ui.hugeText(c)) {
            // 1.0 fix43 (review-ux-vc41 UX41-4 = dev-emu-vc40c N-1): at Text size Largest the 1 : 1.6 split left 「儲存並連線」
            // ≈130 dp of text room at 360 dp (≈137 dp needed) → 「儲存並連 / 線」. Save now takes only its own width, Save &
            // connect the rest (≈155 dp of room), and [BarRow] stacks the two when even that would break inside a word.
            val row = BarRow(c, bottomSave, bottomConnect).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 12, 8, 12, 8) }
            row.addView(bottomSave, lp(WRAP, WRAP).m(c, 0, 0, 8, 0))
            row.addView(bottomConnect, lp(0, WRAP, 1f))
            actions = row
        } else {
            actions = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 12, 8, 12, 8) }
            actions.addView(bottomSave, lp(0, WRAP, 1f).m(c, 0, 0, 8, 0))
            actions.addView(bottomConnect, lp(0, WRAP, 1.6f))
        }
        box.addView(actions, lp(MATCH, WRAP))
        Ui.padForInsets(box, top = false, bottom = true, ime = true) { ins ->
            val imeUp = ins.isVisible(android.view.WindowInsets.Type.ime())
            val hide = Ui.isLandscape(c) && imeUp
            val v = if (hide) View.GONE else View.VISIBLE
            if (actions.visibility != v) actions.post { actions.visibility = v }
            // fix42b (A-S1): a keyboard visibility change ends an earlier Back's "hide asked" (see onSystemBack).
            imeHideAsked = EditorBack.afterInsets(imeHideAsked, imeSeenUp, imeUp)
            imeSeenUp = imeUp
        }
        return box
    }

    /**
     * fix42b (A-S1): the keyboard's last state seen by the bottom bar's insets listener, and whether a system Back already
     * asked it to hide and no keyboard change has been reported since ([EditorBack.afterInsets]).
     */
    private var imeSeenUp = false
    private var imeHideAsked = false

    private fun load(h: Host?) {
        val settings = stores.settings.get()
        if (h != null) {
            name.setValue(h.name); address.setValue(h.hostname); user.setValue(h.username)
            if (h.port != 22) port.setValue(h.port.toString())
            notes.setValue(h.notes)
        }
        group = h?.group
        auth = h?.auth ?: defaultAuth()
        val r = h?.route
        cf = r is Route.CloudflareAccess
        jump = r is Route.Jump
        if (r is Route.CloudflareAccess) {
            if (!r.accessHostname.equals(h.hostname, true)) cfHost.setValue(r.accessHostname)
            cfUseToken = r.auth is AccessAuth.ServiceToken
        }
        // fix50: a host that already uses a token keeps it preselected; a new host starts on "New service token".
        tokenChoice = HostTokenChoice.initial(originalTokenRef(), stores.cfIdentities.serviceTokens())
        jumpSec.set((r as? Route.Jump)?.via ?: emptyList())
        fwdSec.set(h?.forwards ?: emptyList())
        tagsSec.set(h?.tags ?: emptyList())
        color = h?.color
        swatches.select(color)
        renderColorCaption()
        tmux = h?.effectiveTmux(settings) ?: settings.tmuxDefault
        tmuxSw.isChecked = tmux
        keepAlive = h?.keepAliveSec
        routeSeg.select(when { cf -> 1; jump -> 2; else -> 0 })
        cfHost.hint(address.value.ifEmpty { getString(R.string.cl_field_address_hint) })
        renderGroup(); renderAuth(); renderRoute(); renderKeepAlive()
        showKnownKey()
    }

    /** New hosts default to the newest key in the Vault, else "ask each time". */
    private fun defaultAuth(): HostAuth = stores.keys.newest().firstOrNull()?.let { HostAuth.Key(it.id) } ?: HostAuth.AskEveryTime

    private fun renderGroup() {
        val g = group
        if (g == null) {
            groupChip.text = getString(R.string.cl_group_add)
            groupChip.setTextColor(Ui.color(this, R.color.cl_accent_text))
            groupChip.background = Ui.round(this, Ui.color(this, R.color.cl_accent_soft), 14f)
        } else {
            groupChip.text = g
            groupChip.setTextColor(Ui.color(this, R.color.cl_muted))
            groupChip.background = Ui.round(this, Ui.color(this, R.color.cl_surface2), 14f)
        }
        Ui.pad(groupChip, 10, 3, 10, 3)
        (groupChip.parent as? View)?.contentDescription = if (g == null) getString(R.string.cl_group_add) else getString(R.string.cl_group_a11y, g)
    }

    private fun renderAuth() {
        val a = auth
        password.visibility = if (a is HostAuth.Password) View.VISIBLE else View.GONE
        when (a) {
            is HostAuth.Key -> {
                val k = stores.keys.get(a.keyId)
                signIn.setValue(if (k != null) PickerRow.keyChip(this, getString(R.string.cl_auth_key_chip, k.name, Fmt.keyTypeLabel(k.type)))
                    else PickerRow.keyChip(this, getString(R.string.cl_auth_choose_key), R.drawable.ic_cl_alert, R.color.cl_err))
            }
            is HostAuth.Password -> {
                val saved = stores.vault.contains(a.secretRef)
                signIn.setValue(PickerRow.keyChip(this, getString(if (saved) R.string.cl_auth_password_saved else R.string.cl_auth_password_new),
                    R.drawable.ic_cl_lock, R.color.cl_accent_text))
                password.helper(if (saved) getString(R.string.cl_auth_password_keep) else null)
            }
            else -> signIn.setValue(PickerRow.keyChip(this, getString(R.string.cl_auth_ask), R.drawable.ic_cl_unlock, R.color.cl_muted))
        }
        signIn.error(null)
    }

    private fun renderRoute() {
        routeDesc.text = getString(when { cf -> R.string.cl_route_cf_desc; jump -> R.string.p4h_route_jump_desc; else -> R.string.cl_route_direct_desc })
        // ux-0.4 S3 (ux04fix): with Jump the address is resolved by the last jump host, not this phone — say so under it.
        renderAddressHelper()
        cfBox.visibility = if (cf) View.VISIBLE else View.GONE
        jumpSec.view.visibility = if (jump) View.VISIBLE else View.GONE
        if (jump) jumpSec.render()
        if (::testHead.isInitialized && test == null && testRows.childCount == 0) {
            testHead.text = getString(if (jump) R.string.p4h_test_jump_desc else R.string.cl_test_desc)
            testHead.setTextColor(Ui.color(this, R.color.cl_muted))
        }
        renderCf()
    }

    /** 0 Direct, 1 Cloudflare, 2 Jump — what the route test depends on. */
    private fun routeMode(): Int = when { cf -> 1; jump -> 2; else -> 0 }

    /**
     * The Address helper: the Jump note (ux-0.4 S3) and, 1.2 host12 (IDN gap), "Connects as xn--…" when an international
     * name is dialled in its ASCII (punycode) form ([HostIdn]; the xn-- part monospace, muted like every helper). Direct and
     * Jump only: over Cloudflare the address isn't what this phone dials. TalkBack reads the clean text (no break marks).
     */
    private fun renderAddressHelper() {
        val jumpTxt = if (jump) getString(R.string.p4h_jump_address_helper) else null
        val idn = if (cf) null else HostIdn.connectsAs(address.value)
        if (idn == null) { address.helper(jumpTxt); address.helperV.contentDescription = null; return }
        val shown = BreakText.shown(idn)
        val line = getString(R.string.fx52_idn_connects_as, shown)
        val sb = android.text.SpannableStringBuilder()
        if (jumpTxt != null) sb.append(jumpTxt).append('\n')
        val start = sb.length
        sb.append(line)
        val at = line.indexOf(shown)
        if (at >= 0) sb.setSpan(android.text.style.TypefaceSpan(Ui.mono(this)), start + at, start + at + shown.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        address.helper(sb)
        address.helperV.contentDescription = listOfNotNull(jumpTxt, getString(R.string.fx52_idn_connects_as, idn)).joinToString("\n")
    }

    /** The chain line's last part: the name being typed, else the address, else "this host". */
    private fun chainTarget(): String =
        name.value.trim().ifEmpty { address.value.trim() }.ifEmpty { getString(R.string.p4h_jump_this_host) }

    private fun renderColorCaption() {
        if (!::colorCaption.isInitialized) return
        colorCaption.text = getString(R.string.p4h_color_caption, HostColors.name(this, color)) +
            // ux-0.4 S5 (ux04fix): colour is never the only signal — once one is picked, suggest a tag as well.
            (if (color != null) "\n" + getString(R.string.p4h_color_tag_hint) else "")
    }

    private fun renderCf() {
        cfBrowser.checked = !cfUseToken
        cfToken.checked = cfUseToken
        cfStatus.visibility = if (cfUseToken) View.GONE else View.VISIBLE
        val all = stores.cfIdentities.serviceTokens()
        // fix51 (sec NIT-3/4): a pick removed meanwhile (or another host's token whose secret is gone) falls back to New;
        // results for it are stale. Quiet here (load / route re-render); Test and Save say why ([dropVanishedPick]).
        if (pickVanished(all)) { tokenChoice = null; invalidateTest() }
        val mode = tokenFields()
        // 1.2 host12 (rev-vc46b NIT-3): the host's own token stays offered even when its secret is missing.
        val chooser = HostTokenChoice.showChooser(all, ::hasSecret, tokenChoice, originalTokenRef())
        tokenPickBox.visibility = if (cfUseToken && chooser) View.VISIBLE else View.GONE
        tokenGone.visibility = if (cfUseToken && HostTokenChoice.ownTokenGone(originalTokenRef(), tokenChoice, all)) View.VISIBLE else View.GONE
        // 1.2 host12 (rev-vc46b NIT-1): with nothing left to pick, the caption doesn't say "Pick another one".
        tokenGone.setText(if (chooser) R.string.fx51_token_gone else R.string.fx52_token_gone_none)
        tokenAuto.visibility = if (cfUseToken && autoPicked != null && tokenChoice == autoPicked) View.VISIBLE else View.GONE
        tokFieldsView.visibility = if (cfUseToken && mode != HostTokenChoice.Fields.LOCKED) View.VISIBLE else View.GONE
        tokenLocked.visibility = if (cfUseToken && mode == HostTokenChoice.Fields.LOCKED) View.VISIBLE else View.GONE
        renderTokenPick()
        val existing = existingToken()
        // 1.2 fix52 (ux-vc47 UX47-3): the host's own token whose Vault entry is gone keeps nothing if left empty — say so
        // under both fields (Save / Test then require both, see needsTyped(…, ownSecretMissing())).
        val missing = ownSecretMissing()
        cfSecret.helper(when {
            missing -> getString(R.string.fx55_cf_secret_missing)
            existing != null -> getString(R.string.cl_cf_client_key_saved)
            else -> null
        })
        // 1.2.8 fix61 (C40 DC-14 side finding): the placeholder is the picked token's own ID prefix, else the generic one —
        // set every render, so switching to New never leaves the previous token's prefix behind.
        cfId.hint(HostText.clientIdHint(existing?.clientIdHint, existing != null, getString(R.string.cl_cf_client_id_hint)))
        // NIT-11 (lane polish): the ID is kept in the Vault too — say so, like the secret, instead of a blank-looking required field.
        val idHint = existing?.clientIdHint?.takeIf { it.isNotBlank() }
        cfId.helper(when {
            existing == null -> null
            missing -> getString(R.string.fx55_cf_id_missing)
            idHint != null -> getString(R.string.cl_cf_client_id_saved, idHint)
            else -> getString(R.string.cl_cf_client_key_saved)
        })
        renderCfStatus()
        renderCfHostHelper() // 1.2 fix52
    }

    /** 1.2 fix52 (ux-vc47 UX47-3): Service token on the host's own token, and its Client ID + secret are gone from Vault. */
    private fun ownSecretMissing(): Boolean = HostTokenChoice.secretMissing(tokenFields(), existingToken(), ::hasSecret)

    // 1.2.8 fix61 (DC-13/17): harmless invisible characters never reach the saved / dialled names (fix62: ZWNJ / ZWJ and
    // bidi controls are no longer removed — they're refused; see HostText).
    private fun accessHostDraft(): String = HostText.stripInvisible(cfHost.value).trim().ifEmpty { HostText.stripInvisible(address.value).trim() }

    private fun renderCfStatus() {
        if (!::cfStatus.isInitialized) return
        val h = accessHostDraft()
        val id = if (h.isEmpty()) null else stores.cfIdentities.browserFor(h)
        val now = System.currentTimeMillis()
        when {
            id == null || id.expiresAt == null && id.email == null -> {
                cfStatus.text = getString(R.string.cl_cf_not_signed); cfStatus.setTextColor(Ui.color(this, R.color.cl_muted))
            }
            id.isExpired(now) -> {
                cfStatus.text = getString(R.string.cl_cf_expired); cfStatus.setTextColor(Ui.color(this, R.color.cl_muted))
            }
            else -> {
                val left = Fmt.span(this, (id.expiresAt ?: now) - now)
                cfStatus.text = if (id.email != null) getString(R.string.cl_cf_signed_in_as, id.email, left) else getString(R.string.cl_cf_signed_in, left)
                cfStatus.setTextColor(Ui.color(this, R.color.cl_ok))
            }
        }
    }

    private fun originalTokenRef(): String? = ((original?.route as? Route.CloudflareAccess)?.auth as? AccessAuth.ServiceToken)?.tokenRef

    /** fix50 (E45-1): the saved token the Service token option uses: this host's own, or one picked from the Vault. */
    private fun existingToken(): CfIdentity? = HostTokenChoice.resolve(tokenChoice, stores.cfIdentities.serviceTokens())

    private fun tokenFields(): HostTokenChoice.Fields = HostTokenChoice.fields(existingToken()?.id, originalTokenRef())

    /** fix51 (sec NIT-4): the token's Client ID + secret are still in the Vault. */
    private fun hasSecret(c: CfIdentity): Boolean = stores.vault.contains(c.vaultRef)

    private fun pickVanished(all: List<CfIdentity> = stores.cfIdentities.serviceTokens()): Boolean {
        val c = HostTokenChoice.resolve(tokenChoice, all)
        return HostTokenChoice.vanished(tokenChoice, c, HostTokenChoice.fields(c?.id, originalTokenRef()), ::hasSecret)
    }

    /**
     * fix51 (sec NIT-3): before Test / Save, a pick that can't be used any more resets to New: the token section
     * re-renders (the Client ID / secret fields show again, no error on hidden fields) and a snack says why.
     * Returns true when it reset (the caller stops; nothing is tested or saved).
     */
    private fun dropVanishedPick(): Boolean {
        if (!(cf && cfUseToken) || !pickVanished()) return false
        tokenChoice = null
        cfId.error(null); cfSecret.error(null)
        renderCf(); invalidateTest(); updateDirty()
        stage.snack(getString(if (chooserLeft()) R.string.fx51_token_vanished else R.string.fx52_token_vanished_none))
        return true
    }

    /** 1.2 host12 (rev-vc46b NIT-1): "Pick another one" only while there is another one to pick. */
    private fun chooserLeft(): Boolean =
        HostTokenChoice.showChooser(stores.cfIdentities.serviceTokens(), ::hasSecret, tokenChoice, originalTokenRef())

    private fun vanishedMsg(): Int = if (chooserLeft()) R.string.fx51_token_vanished else R.string.fx52_token_vanished_none

    /**
     * 1.2 host12 (PLAN host12-5): on the Service token tap, pick the sole unused saved token for this Access hostname
     * ([HostTokenChoice.preselect]; never when 2+ match). Runs once per screen, and only once the Access hostname is known.
     * Returns true when it picked one.
     */
    private fun maybePreselect(): Boolean {
        if (preselectTried) return false
        val h = accessHostDraft()
        if (h.isEmpty()) return false
        preselectTried = true
        val typed = cfId.value.isNotEmpty() || cfSecret.value.isNotEmpty()
        val id = HostTokenChoice.preselect(originalTokenRef(), tokenChoice, typed, h, stores.cfIdentities.serviceTokens(), ::hasSecret) {
            stores.hosts.usingServiceToken(it).size
        } ?: return false
        tokenChoice = id; autoPicked = id
        invalidateTest()
        return true
    }

    /**
     * 1.2 fix52 (sec-vc47 SHOULD-2): the token [maybePreselect] picked was for the Access hostname as it was then. When
     * the Access hostname (or the address it falls back to) changes so the pick no longer fits
     * ([HostTokenChoice.autoPickStale]), the pick goes back to New — caption gone, results stale, a snack + TalkBack say
     * why — so it is never tested with, or saved for, the new host. Runs from the two watchers ([atAction] false) and
     * first thing in Test / Save ([atAction] true: the caller stops when it returns true).
     */
    private fun dropStaleAutoPick(atAction: Boolean): Boolean {
        if (!::tokenAuto.isInitialized || saving) return false
        val c = HostTokenChoice.resolve(tokenChoice, stores.cfIdentities.serviceTokens())
        if (!HostTokenChoice.autoPickStale(autoPicked, tokenChoice, c?.accessHostname, accessHostDraft())) return false
        tokenChoice = null; autoPicked = null; preselectTried = false
        cfId.error(null); cfSecret.error(null)
        renderCf(); invalidateTest(); updateDirty()
        // 1.2 fix53 (rev-vc47b NIT-3): a token deleted in Vault gets the vanished wording, not "another hostname" (b);
        // the snack is the only announcement — Stage's snack is already spoken, so no second VaultUi.announce (a).
        val msg = if (c == null) getString(vanishedMsg()) else getString(R.string.fx55_token_auto_dropped)
        stage.snack(msg)
        return true
    }

    /**
     * 1.2 fix52 (sec-vc47 MUST-1): under the Access hostname, "Connects to xn--…" when an international name is sent to
     * Cloudflare in its ASCII (punycode) form (int12 R-1), like the Address caption for Direct / Jump hosts; the
     * "Usually the same as the address" helper stays above it. The xn-- part monospace; TalkBack reads the clean text.
     */
    private fun renderCfHostHelper() {
        if (!::cfHost.isInitialized) return
        val base = getString(R.string.cl_cf_hostname_helper)
        val idn = HostIdn.connectsAs(accessHostDraft())
        if (idn == null) { cfHost.helper(base); cfHost.helperV.contentDescription = null; return }
        val shown = BreakText.shown(idn)
        val line = getString(R.string.fx52_idn_connects_as, shown)
        val sb = android.text.SpannableStringBuilder().append(base).append('\n')
        val start = sb.length
        sb.append(line)
        val at = line.indexOf(shown)
        if (at >= 0) sb.setSpan(android.text.style.TypefaceSpan(Ui.mono(this)), start + at, start + at + shown.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        cfHost.helper(sb)
        cfHost.helperV.contentDescription = base + "\n" + getString(R.string.fx52_idn_connects_as, idn)
    }

    /** TalkBack hears the picked value and why it was picked (the caption under the Token row). */
    private fun announceAutoPick() {
        val what = tokenPick.contentDescription ?: return
        VaultUi.announce(tokenPick, what.toString() + getString(R.string.cl_a11y_join) + getString(R.string.fx52_token_auto))
    }

    private fun renderTokenPick() {
        val c = existingToken()
        val title = c?.let { HostTokenChoice.title(it) } ?: getString(R.string.fx50_token_new)
        // 1.2 host12 (rev-vc46b SHOULD-1): the chip shows break marks after . - _ / @ : (no mid-word break at Largest);
        // TalkBack and the announce read the clean title.
        val text = BreakText.shown(title)
        // fix51 (ux-vc46 MUST-1): this chip wraps (keyChip is one line + ellipsis): 「New service token」 and long Vault names
        // stay whole at Largest on 360 dp; ellipsis only past 4 lines.
        tokenPick.setValue(PickerRow.keyChip(this, text, R.drawable.ic_cl_cloud, R.color.cl_access).apply { maxLines = 4; setLineSpacing(0f, 1.1f) })
        tokenPick.contentDescription = getString(R.string.fx50_token_pick_a11y, title)
    }

    /** fix50 (E45-1): pick a saved service token (by its Vault name) or "New service token" (type a Client ID + secret). */
    private fun tokenSheet() {
        if (saving) return // fix51 (sec NIT-1)
        val sh = Sheet(stage)
        sh.header(getString(R.string.fx50_token_sheet_title), getString(R.string.fx50_token_sheet_desc))
        val box = FieldGroup(this)
        fun pick(id: String?) {
            if (saving) { sh.dismiss(); return } // fix51 (sec NIT-1): a save in progress keeps its token
            var cleared: ClearedTyped? = null
            if (id != tokenChoice) {
                // 1.2 host12 (ux-vc46 NIT-5): what was typed is held in memory (never saved, logged or put in the
                // instance state) only while the Undo snack shows, then wiped.
                if (HostTokenChoice.clearsTyped(tokenChoice, id, cfId.value.isNotEmpty(), cfSecret.value.isNotEmpty()))
                    cleared = ClearedTyped(tokenChoice, chars(cfId), chars(cfSecret))
                tokenChoice = id
                // Typed values never carry across tokens: a picked shared token must not get this host's typed secret.
                cfId.edit.setText(""); cfSecret.edit.setText(""); cfId.error(null); cfSecret.error(null)
                invalidateTest()
            }
            renderCf(); updateDirty(); sh.dismiss()
            // fix51 (ux NIT-1): TalkBack hears the new value ("Token: E42 bed"). 1.2 host12 (rev-vc46b NIT-4): not on a New
            // pick — the Client ID field takes focus right away and its own speech would cut the announcement off.
            if (HostTokenChoice.announcePick(id)) VaultUi.announce(tokenPick, tokenPick.contentDescription ?: "")
            if (id == null) cfId.edit.post { cfId.focus() }
            if (cleared != null) offerTypedUndo(cleared)
        }
        // fix51 (sec NIT-4): tokens whose Vault secret is missing aren't offered (the current choice still shows).
        // 1.2 host12 (rev-vc46b NIT-3): nor is the host's own token dropped once the choice moves off it.
        for (c in HostTokenChoice.withOwn(HostTokenChoice.options(stores.cfIdentities.all(), ::hasSecret, tokenChoice), stores.cfIdentities.all(), originalTokenRef())) {
            val users = stores.hosts.usingServiceToken(c.id)
            val title = HostTokenChoice.title(c)
            // 1.2 host12 (rev-vc46b SHOULD-1): break marks in the shown title only; TalkBack reads the clean one.
            val r = RadioRow(this, BreakText.shown(title), null, R.color.cl_access)
            cleanTitleA11y(r, title)
            // fix51 (ux NIT-4): the Client ID hint is monospace, like the Vault row; then "Used by …" / "Not used by any host".
            c.clientIdHint?.takeIf { it.isNotBlank() }?.let {
                r.extra.addView(Ui.monoText(this, getString(R.string.cl_cf_token_row, it), 12.5f, R.color.cl_muted), lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            }
            val used = if (users.isEmpty()) getString(R.string.vs_unused)
                else getString(R.string.vs_used_by_names, VaultUi.joinNames(this, users.map { it.displayName }))
            r.extra.addView(Ui.text(this, BreakText.shown(used), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f); contentDescription = used }, lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            // 1.2 fix52 (ux-vc47 UX47-3): the host's own token offered without its Vault secret says so (muted, existing pair).
            if (!hasSecret(c)) r.extra.addView(Ui.text(this, getString(R.string.fx55_token_secret_missing), Type.CAPTION, R.color.cl_muted),
                lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            r.checked = c.id == tokenChoice
            r.setOnClickListener { Haptics.tick(it); pick(c.id) }
            box.add(r)
        }
        val nw = RadioRow(this, getString(R.string.fx50_token_new), getString(R.string.fx50_token_new_desc), R.color.cl_access)
        nw.checked = tokenChoice == null
        nw.setOnClickListener { Haptics.tick(it); pick(null) }
        box.add(nw)
        sh.body.addView(box, FieldGroup.lpCard(this, 14))
        sh.show()
    }

    /**
     * 1.2 host12 (SHOULD-1): RadioRow (kit) sets no contentDescription, so TalkBack reads its title TextView's text; give
     * that view the clean title (no break marks). Kit layout: the ring, then a column whose first child is the title.
     */
    private fun cleanTitleA11y(r: RadioRow, clean: String) {
        for (i in 0 until r.childCount) {
            val col = r.getChildAt(i) as? LinearLayout ?: continue
            (col.getChildAt(0) as? TextView)?.contentDescription = clean
            return
        }
    }

    /** 1.2 host12: the auto-pick caption's state (ids only) survives a re-create with the pick itself. */
    private fun saveAutoPick(outState: Bundle) {
        outState.putString(STATE_AUTO, autoPicked); outState.putBoolean(STATE_AUTO_TRIED, preselectTried)
    }

    /**
     * 1.2 host12 (ux-vc46 NIT-5): a pick emptied a typed Client ID / secret → "Cleared what you typed…" with Undo. Undo puts
     * the previous choice (re-checked against the Vault) and the typed values back. The values live only in [clearedTyped]
     * (CharArrays, never a String copy here, never saved or logged) and are wiped when the snack goes or the screen ends.
     */
    private fun offerTypedUndo(c: ClearedTyped) {
        clearedTyped?.wipe()
        clearedTyped = c
        // 1.2 fix52 (sec-vc47 NIT-4): a deterministic wipe too — not only the snack's own end callback: a timer a little
        // past the snack's (accessibility-adjusted) life, and onStop. After it, Undo does nothing (clearedTyped !== c).
        window.decorView.removeCallbacks(wipeTypedRun)
        window.decorView.postDelayed(wipeTypedRun, typedUndoWipeMs())
        // 1.2.8 fix61 (DC-14): an explicit 8 s (HostText.TYPED_UNDO_MS; was the 6 s default, gone by ~6.5 s after the tap)
        stage.snack(getString(R.string.fx52_typed_cleared), getString(R.string.cl_undo), durationMs = HostText.TYPED_UNDO_MS, onAction = {
            if (clearedTyped === c && !saving) {
                tokenChoice = HostTokenChoice.resolve(c.choice, stores.cfIdentities.serviceTokens())?.id
                cfUseToken = true
                // 1.2 fix52 (sec-vc47 NIT-5): the typed values come back only into fields still empty since the pick —
                // never over what was typed after it (then only the choice comes back).
                if (cfId.value.isEmpty() && cfSecret.value.isEmpty()) {
                    c.id?.let { cfId.edit.setText(it, 0, it.size) }
                    c.key?.let { cfSecret.edit.setText(it, 0, it.size) }
                }
                renderCf(); invalidateTest(); updateDirty()
            }
        }, onGone = { c.wipe(); if (clearedTyped === c) clearedTyped = null })
    }

    /** 1.2 fix52 (NIT-4): wipes the held typed values (timer / onStop). */
    private val wipeTypedRun = Runnable { clearedTyped?.wipe(); clearedTyped = null }

    /** 1.2 fix52 (NIT-4): the Undo snack's time (fix61: HostText.TYPED_UNDO_MS, 8 s), as the accessibility settings stretch it (Stage.Snack.show), plus 1 s. */
    private fun typedUndoWipeMs(): Long {
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        val base = HostText.TYPED_UNDO_MS.toInt()
        val t = am?.getRecommendedTimeoutMillis(base, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS) ?: base
        return t.toLong() + 1000L
    }

    private fun renderKeepAlive() {
        val def = stores.settings.get().keepAliveSecDefault
        fun label(s: Int) = if (s <= 0) getString(R.string.cl_keepalive_off) else getString(R.string.cl_keepalive_every, s)
        val text = keepAlive?.let { label(it) } ?: getString(R.string.cl_keepalive_default, label(def))
        keepAliveRow.setValue(Ui.text(this, text, Type.BODY))
    }

    // ------------------------------------------------------------------------------------------- sheets
    private fun groupSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.cl_group_sheet_title))
        val groups = stores.hosts.groups()
        val box = FieldGroup(this)
        fun pick(g: String?) { group = g; renderGroup(); updateDirty(); sh.dismiss() }
        val none = RadioRow(this, getString(R.string.cl_group_none), null).apply { checked = group == null; setOnClickListener { pick(null) } }
        box.add(none)
        for (g in groups) box.add(RadioRow(this, g, null).apply { checked = g == group; setOnClickListener { pick(g) } })
        sh.body.addView(box, FieldGroup.lpCard(this, 10))
        val nf = FieldRow(this, getString(R.string.cl_group_new)).hint(getString(R.string.cl_group_new_hint))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        fun addNew() {
            val v = nf.value.trim().take(40)
            if (v.isEmpty()) { nf.error(getString(R.string.cl_err_group_empty)); return }
            pick(groups.firstOrNull { it.equals(v, true) } ?: v)
        }
        nf.ime(EditorInfo.IME_ACTION_DONE) { addNew() }
        nf.trail(Controls.smallPrimary(this, getString(R.string.cl_add)) { addNew() })
        sh.body.addView(FieldGroup(this).add(nf), FieldGroup.lpCard(this, 14))
        // 0.4 (P-7): rename / remove a group for every host in it (HostStore.renameGroup), with Undo.
        if (groups.isNotEmpty()) {
            val manage = Controls.textButton(this, getString(R.string.p4h_group_manage)) {
                sh.dismiss()
                HostGroups.manageSheet(this, stores, onChanged = { old, new ->
                    // This draft follows the rename / removal too (it isn't saved yet, so the store didn't move it).
                    if (group != null && group.equals(old, true)) { group = new; renderGroup(); updateDirty() }
                })
            }
            sh.body.addView(manage, lp(WRAP, WRAP).m(this, 14, 0, 14, 10))
        }
        sh.show()
    }

    private fun authSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.cl_auth_sheet_title))
        val keys = stores.keys.newest()
        sh.body.addView(groupLabel(this, getString(R.string.cl_auth_keys_section)), lp(MATCH, WRAP))
        val kb = FieldGroup(this)
        fun choose(a: HostAuth) { auth = a; renderAuth(); updateDirty(); sh.dismiss(); if (a is HostAuth.Password && !stores.vault.contains(a.secretRef)) password.edit.post { password.focus() } }
        if (keys.isEmpty()) kb.add(Ui.text(this, getString(R.string.cl_auth_no_keys), Type.BODY_SM, R.color.cl_muted).apply { Ui.pad(this, 16, 14, 16, 14) })
        for (k in keys) {
            val r = RadioRow(this, k.name, getString(R.string.cl_auth_key_chip, Fmt.keyTypeLabel(k.type), shortFp(k.fingerprint)))
            r.checked = (auth as? HostAuth.Key)?.keyId == k.id
            r.setOnClickListener { choose(HostAuth.Key(k.id)) }
            kb.add(r)
        }
        val gen = Controls.Row(this).apply {
            title.text = getString(R.string.cl_auth_generate); sub(getString(R.string.cl_auth_generate_desc), false)
            lead(Controls.tile(this@HostEditActivity, R.drawable.ic_cl_plus, R.color.cl_accent_text, R.color.cl_accent_soft, 36, 12f, 18))
            onClick { sh.dismiss(); KeySheets.generate(this@HostEditActivity) { e -> auth = HostAuth.Key(e.id); renderAuth(); updateDirty() } }
        }
        val imp = Controls.Row(this).apply {
            title.text = getString(R.string.cl_auth_import)
            lead(Controls.tile(this@HostEditActivity, R.drawable.ic_cl_download, R.color.cl_muted, R.color.cl_surface2, 36, 12f, 18))
            onClick { sh.dismiss(); KeySheets.import(this@HostEditActivity) { e -> auth = HostAuth.Key(e.id); renderAuth(); updateDirty() } }
        }
        kb.add(gen); kb.add(imp)
        sh.body.addView(kb, FieldGroup.lpCard(this, 8))
        sh.body.addView(groupLabel(this, getString(R.string.cl_auth_other_section)), lp(MATCH, WRAP))
        val ob = FieldGroup(this)
        val pw = RadioRow(this, getString(R.string.cl_auth_password), getString(R.string.cl_auth_password_desc))
        pw.checked = auth is HostAuth.Password
        pw.setOnClickListener { choose((auth as? HostAuth.Password) ?: (original?.auth as? HostAuth.Password) ?: HostAuth.Password(PENDING_REF)) }
        val ask = RadioRow(this, getString(R.string.cl_auth_ask), getString(R.string.cl_auth_ask_desc))
        ask.checked = auth is HostAuth.AskEveryTime
        ask.setOnClickListener { choose(HostAuth.AskEveryTime) }
        ob.add(pw); ob.add(ask)
        sh.body.addView(ob, FieldGroup.lpCard(this, 14))
        sh.show()
    }

    private fun keepAliveSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.cl_keepalive_sheet_title), getString(R.string.cl_opt_keepalive_desc))
        val def = stores.settings.get().keepAliveSecDefault
        fun label(s: Int) = if (s <= 0) getString(R.string.cl_keepalive_off) else getString(R.string.cl_keepalive_every, s)
        val opts: List<Int?> = listOf(null, 15, 30, 60, 120, 0)
        val box = FieldGroup(this)
        for (o in opts) {
            val r = RadioRow(this, if (o == null) getString(R.string.cl_keepalive_default, label(def)) else label(o), null)
            r.checked = keepAlive == o
            r.setOnClickListener { keepAlive = o; renderKeepAlive(); updateDirty(); sh.dismiss() }
            box.add(r)
        }
        sh.body.addView(box, FieldGroup.lpCard(this, 14))
        sh.show()
    }

    // ---------------------------------------------------------------------------------------- test route
    private fun testCard(): View {
        val card = Controls.card(this)
        val head = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(head, 16, 10, 8, 6)
        val tcol = Ui.vbox(this)
        tcol.addView(Ui.text(this, getString(R.string.cl_test_title), Type.CARD_TITLE).apply { isAccessibilityHeading = true })
        testHead = Ui.text(this, getString(R.string.cl_test_desc), Type.CAPTION, R.color.cl_muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        tcol.addView(testHead, lp(MATCH, WRAP).m(this, 0, 2, 0, 0))
        head.addView(tcol, lp(0, WRAP, 1f))
        testBtn = Controls.smallPrimary(this, getString(R.string.cl_test_run)) { runTest() }
        head.addView(testBtn)
        card.addView(head, lp(MATCH, WRAP))
        testRows = Ui.vbox(this)
        Ui.pad(testRows, 16, 0, 16, 4)
        card.addView(testRows, lp(MATCH, WRAP))
        testFacts = Ui.vbox(this)
        Ui.pad(testFacts, 48, 0, 16, 8)
        card.addView(testFacts, lp(MATCH, WRAP))
        trustBox = Ui.vbox(this)
        Ui.pad(trustBox, 12, 0, 12, 12)
        card.addView(trustBox, lp(MATCH, WRAP))
        return card
    }

    /**
     * Test route (lane ui-wire): net's RouteTest for the host AS EDITED, off the main thread (CoreRouteTester). The 7
     * rows are drawn up front (pending), then go live: spinner → ✓ / ! / ✕ with the error card's wording, ms or HTTP
     * status on the right; AUTH is always "not attempted" (no password or key is read or sent). Each finished step is
     * announced to TalkBack. Editing the address / port / route / Access fields, or leaving the screen, cancels it.
     */
    private fun runTest() {
        test?.let { it.cancel(); test = null; testDone(null, cancelled = true); return }
        if (dropVanishedPick()) { Haptics.reject(testBtn); return } // fix51 (sec NIT-3)
        if (dropStaleAutoPick(atAction = true)) { Haptics.reject(testBtn); return } // 1.2 fix52 (sec-vc47 SHOULD-2)
        // 0.4 (P-5): the route test can't go through hops (it would need each hop's sign-in, and net04's RouteTestRunner
        // refuses Jump). For a Jump host it tests Phone → first jump host honestly and says the rest is checked on connect.
        val jumpTest = jump
        val firstHop: Host? = if (jumpTest) jumpSec.via.firstOrNull()?.let { stores.hosts.get(it) } else null
        if (jumpTest && firstHop == null) {
            testHead.text = getString(R.string.p4h_test_jump_needs); testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn); return
        }
        if (!jumpTest) cleanNameFields() // 1.2.8 fix62 (rev-vc55 SHOULD-1): the field shows what is tested
        val draft = (if (jumpTest) firstHop else buildDraft(strict = false)) ?: run {
            testHead.text = getString(R.string.cl_test_needs); testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn); return
        }
        if (!Backend.routeTester.available) {
            testHead.text = getString(R.string.cl_test_unavailable); testHead.setTextColor(Ui.color(this, R.color.cl_muted)); return
        }
        val typedOk = cf && cfUseToken && tokenFields() != HostTokenChoice.Fields.LOCKED // fix50: a picked token types nothing
        val tid = if (typedOk) chars(cfId) else null
        val tkey = if (typedOk) chars(cfSecret) else null
        if (cf && cfUseToken && (tid == null || tkey == null) && (existingToken() == null || ownSecretMissing())) { // fix52 (UX47-3)
            Vault.zero(tid); Vault.zero(tkey)
            testHead.text = getString(if (tid == null) R.string.cl_err_cf_id else R.string.cl_err_cf_key)
            testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn); return
        }
        hideImeNow()
        testRows.removeAllViews(); trustBox.removeAllViews(); testFacts.removeAllViews()
        testStale = false
        testHead.text = if (firstHop != null) getString(R.string.p4h_test_jump_running, firstHop.displayName) else getString(R.string.cl_test_running)
        testHead.setTextColor(Ui.color(this, R.color.cl_muted))
        testBtn.text = getString(R.string.cl_cancel)
        testBtn.contentDescription = getString(R.string.cl_test_cancel_a11y)
        testStates.clear(); testRowViews.clear()
        testDraft = draft
        for (k in StepKind.values()) putRow(draft, RouteStep(k, StepState.PENDING))
        test = Backend.routeTester.test(draft, tid, tkey, onStep = { st ->
            val was = testStates[st.kind]
            val v = putRow(draft, st)
            // Announce each step once when it finishes (not the spinner, not the final pass repeating a live result, not
            // the "not reached" rows after a failure — the head line already says it stopped).
            if (st.state != StepState.RUNNING && st.state != StepState.PENDING && st.state != StepState.NOT_REACHED && was != st.state)
                VaultUi.announce(v, v.contentDescription ?: "")
            // Trust is offered for this host's own key only: a jump-host test shows the hop's key, trusted from its own screen.
            if (st.kind == StepKind.HOSTKEY && st.hostKeyFingerprint != null && st.state != StepState.RUNNING && firstHop == null) showHostKey(draft, st)
        }, onDone = { sum ->
            test = null
            testDone(sum)
            if (sum.ok || sum.transportMs != null || sum.banner != null) showFacts(sum)
            if (firstHop != null) showJumpNote(firstHop)
        })
        // The tester copied what it needs; wipe ours now (it never keeps a reference).
        Vault.zero(tid); Vault.zero(tkey)
    }

    /** Draws (or replaces in place) the row for [st.kind]. */
    private fun putRow(h: Host, st: RouteStep): View {
        val v = stepRow(h, st)
        val old = testRowViews[st.kind]
        val i = if (old != null) testRows.indexOfChild(old) else -1
        if (i >= 0) { testRows.removeViewAt(i); testRows.addView(v, i) } else testRows.addView(v)
        testRowViews[st.kind] = v
        testStates[st.kind] = st.state
        return v
    }

    /** A stopped test: rows still pending / spinning become "not reached" (no spinner left turning). */
    private fun markUnfinished() {
        val h = testDraft ?: return
        for (k in StepKind.values()) {
            val st = testStates[k] ?: continue
            if (st == StepState.RUNNING || st == StepState.PENDING) putRow(h, RouteStep(k, StepState.NOT_REACHED))
        }
    }

    private fun testDone(sum: RouteSummary?, cancelled: Boolean = false) {
        if (cancelled || sum == null) markUnfinished()
        testBtn.text = getString(R.string.cl_test_again)
        testBtn.contentDescription = null
        val signInOnly = sum != null && !sum.ok && signInWarnShown()
        when {
            cancelled || sum == null -> { testHead.text = getString(R.string.cl_test_cancelled); testHead.setTextColor(Ui.color(this, R.color.cl_muted)) }
            sum.tokenUnreadable -> {
                testRows.removeAllViews(); testStates.clear(); testRowViews.clear()
                testHead.text = getString(R.string.cl_test_token_unreadable); testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn)
            }
            sum.secretNeeded -> {
                testRows.removeAllViews(); testStates.clear(); testRowViews.clear()
                testHead.text = getString(R.string.cn_rt_secret_needed); testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn)
                cfSecret.error(getString(R.string.cn_err_cf_secret_needed))
            }
            sum.jumpRoute -> { // never expected (runTest sends the first hop), but never shown as a network failure either
                testRows.removeAllViews(); testStates.clear(); testRowViews.clear()
                testHead.text = getString(R.string.cn_rt_jump); testHead.setTextColor(Ui.color(this, R.color.cl_muted)); Haptics.reject(testBtn)
            }
            sum.ok -> { testHead.text = getString(R.string.cl_test_ok, Fmt.ms(this, sum.totalMs)); testHead.setTextColor(Ui.color(this, R.color.cl_ok)); Haptics.confirm(testBtn) }
            signInOnly -> { testHead.text = getString(R.string.cl_test_signin_first, Fmt.ms(this, sum.totalMs)); testHead.setTextColor(Ui.color(this, R.color.cl_accent_text)) }
            else -> { testHead.text = getString(R.string.cl_test_failed, Fmt.ms(this, sum.totalMs)); testHead.setTextColor(Ui.color(this, R.color.cl_err)); Haptics.reject(testBtn) }
        }
    }

    private fun signInWarnShown(): Boolean = testStates.values.any { it == StepState.WARN } && testStates.values.none { it == StepState.FAIL }

    /** Jump host test: says exactly what was checked (Phone → first hop) and what wasn't (the rest, checked on connect). */
    private fun showJumpNote(first: Host) {
        val rest = jumpSec.via.drop(1).mapNotNull { stores.hosts.get(it)?.displayName } + chainTarget()
        val note = Ui.text(this, getString(R.string.p4h_test_jump_note, first.displayName, rest.joinToString(" → ")),
            Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        testFacts.addView(note, lp(MATCH, WRAP).m(this, 0, 6, 0, 0))
    }

    /** Under the rows: "Route open in 38 ms" (start → SSH byte stream, i.e. DNS + TCP (+ TLS + Access)) and the banner. */
    private fun showFacts(sum: RouteSummary) {
        testFacts.removeAllViews()
        sum.transportMs?.let {
            testFacts.addView(Ui.text(this, getString(R.string.cl_test_fact_transport, Fmt.ms(this, it)), Type.CAPTION, R.color.cl_muted),
                lp(MATCH, WRAP).m(this, 0, 2, 0, 0))
        }
        sum.banner?.takeIf { it.isNotBlank() }?.let { b ->
            val line = Ui.hbox(this).apply { gravity = Gravity.TOP }
            line.addView(Ui.text(this, getString(R.string.cl_test_fact_banner), Type.CAPTION, R.color.cl_muted), lp(WRAP, WRAP))
            line.addView(Ui.monoText(this, b.take(200), 12f, R.color.cl_text).apply { setTextIsSelectable(true); setLineSpacing(0f, 1.15f) },
                lp(0, WRAP, 1f).m(this, 6, 0, 0, 0))
            line.contentDescription = getString(R.string.cl_test_fact_banner) + " " + b.take(200)
            testFacts.addView(line, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        }
    }

    /**
     * An edit to anything the route depends on makes the shown results stale: a running test is cancelled, the head line
     * says the results are for the earlier route (rows stay full-contrast, not dimmed: WCAG), and the Trust button and
     * facts go (they were for the old route).
     */
    private fun invalidateTest() {
        if (!::testRows.isInitialized) return
        val running = test != null
        if (!running && (testRows.childCount == 0 || testStale)) return
        test?.cancel(); test = null
        if (running) markUnfinished()
        testStale = true
        testBtn.text = getString(R.string.cl_test_again); testBtn.contentDescription = null
        trustBox.removeAllViews(); testFacts.removeAllViews()
        testHead.text = getString(if (running) R.string.cl_test_stopped_edit else R.string.cl_test_stale)
        testHead.setTextColor(Ui.color(this, R.color.cl_muted))
        if (testRows.childCount == 0) showKnownKey()
    }

    private fun stepRow(h: Host, s: RouteStep): View {
        val row = Ui.hbox(this).apply { gravity = Gravity.TOP }
        Ui.pad(row, 0, 7, 0, 7)
        row.minimumHeight = dp(this, 36)
        val iconBox = FrameLayout(this)
        when (s.state) {
            StepState.RUNNING -> iconBox.addView(spinner(this, 16), Ui.flp(dp(this, 16), dp(this, 16), Gravity.CENTER))
            else -> {
                val (ic, colr) = when (s.state) {
                    StepState.OK -> R.drawable.ic_cl_check to R.color.cl_ok
                    StepState.WARN -> R.drawable.ic_cl_alert to R.color.cl_accent_text
                    StepState.FAIL -> R.drawable.ic_cl_x to R.color.cl_err
                    StepState.SKIPPED -> R.drawable.ic_cl_minus to R.color.cl_faint
                    else -> R.drawable.ic_cl_dot to R.color.cl_faint
                }
                iconBox.addView(Ui.image(this, ic, colr, 18), Ui.flp(dp(this, 18), dp(this, 18), Gravity.CENTER))
            }
        }
        row.addView(iconBox, lp(dp(this, 22), dp(this, 20)))
        val t = Ui.vbox(this)
        val err = if (s.state == StepState.FAIL || s.state == StepState.WARN) routeErr(h, s) else null
        val title = err?.title ?: stepText(h, s)
        val titleColor = when (s.state) {
            StepState.FAIL -> R.color.cl_err
            StepState.WARN -> R.color.cl_accent_text
            StepState.PENDING, StepState.NOT_REACHED, StepState.SKIPPED -> R.color.cl_muted
            else -> R.color.cl_text
        }
        t.addView(Ui.text(this, title, Type.BODY_SM, titleColor))
        val body = err?.body
        if (body != null) {
            t.addView(Ui.text(this, body, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(this, 0, 2, 0, 0))
        }
        row.addView(t, lp(0, WRAP, 1f).m(this, 10, 0, 8, 0))
        val right = when {
            s.state == StepState.RUNNING || s.state == StepState.PENDING || s.state == StepState.NOT_REACHED -> null
            s.kind == StepKind.ACCESS && s.httpStatus != null -> getString(R.string.cl_test_http, s.httpStatus)
            !s.detail.isNullOrEmpty() && s.kind == StepKind.DNS && h.route !is Route.CloudflareAccess && s.ms == null -> s.detail
            s.ms != null -> Fmt.ms(this, s.ms)
            else -> null
        }
        if (right != null) row.addView(Ui.oneLine(Ui.monoText(this, right, 12f, R.color.cl_muted)).apply { maxWidth = dp(this@HostEditActivity, 130) })
        val stateWord = getString(when (s.state) {
            StepState.OK -> R.string.cl_test_a11y_ok
            StepState.WARN -> R.string.cl_test_a11y_warn
            StepState.FAIL -> R.string.cl_test_a11y_fail
            StepState.SKIPPED -> R.string.cl_test_a11y_skipped
            StepState.RUNNING -> R.string.cl_test_a11y_running
            else -> R.string.cl_test_a11y_pending
        })
        row.contentDescription = listOfNotNull(stateWord, title, body, right).joinToString(getString(R.string.cl_a11y_join))
        row.isScreenReaderFocusable = true
        Ui.quiet(t, iconBox)
        return row
    }

    private fun routeErr(h: Host, s: RouteStep): Fmt.ErrorText? = when {
        s.kind == StepKind.HOSTKEY && s.hostKeyChanged -> Fmt.ErrorText(getString(R.string.cl_step_hostkey_changed),
            getString(R.string.cl_hk_changed_body, h.displayName), Fmt.ErrorAction.NONE)
        s.code != null || s.failure != null -> Fmt.routeError(this, s.code, s.failure, h)
        else -> null
    }

    private fun stepText(h: Host, s: RouteStep): String {
        val host = if (h.route is Route.CloudflareAccess) (Fmt.accessHost(h) ?: h.hostname) else h.hostname
        val p = if (h.route is Route.CloudflareAccess) 443 else h.port
        if (s.state == StepState.PENDING) return stepName(s.kind)
        if (s.state == StepState.NOT_REACHED) return getString(R.string.cl_step_not_reached, stepName(s.kind))
        val run = s.state == StepState.RUNNING; val ok = s.state == StepState.OK
        return when (s.kind) {
            StepKind.DNS -> if (run) getString(R.string.cl_step_dns_run, host) else if (ok) {
                if (h.route is Route.CloudflareAccess) getString(R.string.cl_step_dns_cf) else getString(R.string.cl_step_dns_ok, s.detail ?: host)
            } else getString(R.string.cl_step_dns_fail, host)
            StepKind.TCP -> getString(if (run) R.string.cl_step_tcp_run else if (ok) R.string.cl_step_tcp_ok else R.string.cl_step_tcp_fail, p)
            StepKind.TLS -> getString(when (s.state) {
                StepState.RUNNING -> R.string.cl_step_tls_run; StepState.OK -> R.string.cl_step_tls_ok
                StepState.SKIPPED -> R.string.cl_step_tls_skip; else -> R.string.cl_step_tls_fail })
            StepKind.ACCESS -> getString(when (s.state) {
                StepState.RUNNING -> R.string.cl_step_access_run; StepState.OK -> R.string.cl_step_access_ok
                StepState.SKIPPED -> R.string.cl_step_access_skip
                StepState.WARN -> R.string.cl_step_access_login; else -> R.string.cl_step_access_fail })
            StepKind.BANNER -> getString(if (run) R.string.cl_step_banner_run else if (ok) R.string.cl_step_banner_ok else R.string.cl_step_banner_fail)
            StepKind.HOSTKEY -> getString(when {
                run -> R.string.cl_step_hostkey_run
                s.hostKeyChanged -> R.string.cl_step_hostkey_changed
                s.hostKeyKnown -> R.string.cl_step_hostkey_ok
                else -> R.string.cl_step_hostkey_new })
            StepKind.AUTH -> getString(when (s.state) {
                StepState.RUNNING -> R.string.cl_step_auth_run; StepState.OK -> R.string.cl_step_auth_ok
                StepState.SKIPPED -> R.string.cl_step_auth_skip; else -> R.string.cl_step_auth_fail })
        }
    }

    private fun stepName(k: StepKind): String = getString(when (k) {
        StepKind.DNS -> R.string.cl_step_name_dns
        StepKind.TCP -> R.string.cl_step_name_tcp
        StepKind.TLS -> R.string.cl_step_name_tls
        StepKind.ACCESS -> R.string.cl_step_name_access
        StepKind.BANNER -> R.string.cl_step_name_banner
        StepKind.HOSTKEY -> R.string.cl_step_name_hostkey
        StepKind.AUTH -> R.string.cl_step_name_auth
    })

    /** Trust row (mock 02 .fp): "New host key · ED25519", big mono fingerprint, Trust → Trusted. CHANGED = err tone, no Trust. */
    private fun showHostKey(h: Host, s: RouteStep) {
        trustBox.removeAllViews()
        val fp = s.hostKeyFingerprint ?: return
        val type = Fmt.hostKeyTypeLabel(s.hostKeyType)
        val box = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val label = when {
            s.hostKeyChanged -> getString(R.string.cl_test_hk_changed_label, type)
            s.hostKeyKnown -> getString(R.string.cl_hostkey_known_label, type)
            else -> getString(R.string.cl_hostkey_new_label, type)
        }
        val fpView = flow.fingerprintBox(label, fp, if (s.hostKeyChanged) R.color.cl_err_soft else R.color.cl_surface2,
            if (s.hostKeyChanged) R.color.cl_err else R.color.cl_muted)
        box.addView(fpView, lp(0, WRAP, 1f))
        trustBox.addView(box, lp(MATCH, WRAP))
        if (s.hostKeyChanged && s.trustedFingerprint != null) {
            (fpView as? LinearLayout)?.addView(Ui.text(this, getString(R.string.cl_test_hk_was, s.trustedFingerprint), Type.CAPTION, R.color.cl_text).apply {
                setLineSpacing(0f, 1.2f); setTextIsSelectable(true)
            }, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        }
        if (!s.hostKeyKnown && !s.hostKeyChanged && s.hostKeyBlob != null && s.hostKeyType != null) {
            lateinit var b: TextView
            b = Controls.smallPrimary(this, getString(R.string.cl_trust)) {
                stores.knownHosts.trust(KnownHost.idFor(h), s.hostKeyType, s.hostKeyBlob, h.displayName)
                Haptics.confirm(b)
                b.isEnabled = false
                b.text = getString(R.string.cl_trusted)
                b.background = null
                b.setTextColor(Ui.color(this, R.color.cl_ok))
                stage.snack(getString(R.string.cl_trusted_toast, h.displayName))
            }
            b.contentDescription = getString(R.string.cl_trust_a11y, h.displayName)
            (fpView as? LinearLayout)?.let { fpBox ->
                val r = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
                r.addView(b)
                fpBox.addView(r, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
            }
        }
    }

    /** Edit mode, before any test: show the key we already trust for this host. */
    private fun showKnownKey() {
        val h = original ?: return
        val k = stores.knownHosts.get(KnownHost.idFor(h)) ?: return
        trustBox.removeAllViews()
        trustBox.addView(flow.fingerprintBox(getString(R.string.cl_hostkey_known_label, Fmt.hostKeyTypeLabel(k.keyType)), k.fingerprint,
            R.color.cl_surface2), lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
    }

    private fun shortFp(fp: String): String {
        val i = fp.indexOf(':'); val b = if (i >= 0) fp.substring(i + 1) else fp
        return (if (i >= 0) fp.substring(0, i + 1) else "") + b.take(8) + "…"
    }

    private fun chars(f: FieldRow): CharArray? = f.edit.text?.let { e -> if (e.isEmpty()) null else CharArray(e.length).also { e.getChars(0, e.length, it, 0) } }

    /**
     * 1.2.8 fix62 (rev-vc55 SHOULD-1): before Save / Test, delete the harmless invisible characters ([HostText.invisibleAt])
     * from the Address, User and Access hostname fields themselves, so each field shows exactly what is saved and dialled.
     * Deleting in place (highest index first) keeps the cursor where it was. Bidi controls / ZWNJ / ZWJ are left in the
     * field and refused by the validation below.
     * 1.2.8 fix63 (rev-vc55b NIT-6): each field's deletes are one batch edit: one IME update and one undo step.
     * 1.2.9 fix64 (rev-vc55c NIT-1): each contiguous run of invisibles is ONE delete(start, end) ([HostText.invisibleRuns]),
     * so TalkBack gets one text change per run (TextView reports every Editable change, batch or not), not one per
     * character. rev-vc55b NIT-1: while cleaning, the route watcher doesn't stop or stale a test: the stripped values a
     * test uses are the same before and after ([cleaningFields]).
     */
    private fun cleanNameFields() {
        val rows = if (::cfHost.isInitialized) listOf(address, user, cfHost) else listOf(address, user)
        cleaningFields = true
        try {
            for (f in rows) {
                val e = f.edit.text ?: continue
                val runs = HostText.invisibleRuns(e)
                if (runs.isEmpty()) continue
                f.edit.beginBatchEdit()
                try {
                    for (r in runs) e.delete(r[0], r[1])
                } finally {
                    f.edit.endBatchEdit()
                }
            }
        } finally {
            cleaningFields = false
        }
    }

    /**
     * 1.2.9 fix64 (SHIP_REPORT_1.2.8 NIT-2): the one-tap fix for a user name refused for a hidden text-direction mark
     * (ParseErrorCode.USER_HIDDEN_MARK, e.g. a host saved by vc54, which accepted it). Deletes the bidi controls from the
     * User FIELD only (one batch edit, one delete per run) — nothing is saved until the user taps Save, so saved data never
     * changes behind their back. The error clears, the field gets focus with the cursor where the first mark was.
     */
    private fun removeUserMarks() {
        val e = user.edit.text ?: return
        val runs = HostText.bidiRuns(e)
        if (runs.isEmpty()) { user.error(null); return }
        val at = runs.last()[0]
        user.edit.beginBatchEdit()
        try {
            for (r in runs) e.delete(r[0], r[1])
        } finally {
            user.edit.endBatchEdit()
        }
        user.error(null)
        user.edit.requestFocus()
        user.edit.setSelection(at.coerceAtMost(e.length))
        stage.snack(getString(R.string.fx64_user_marks_removed))
    }

    /** 1.2.8 fix63 (rev-vc55b NIT-1): [cleanNameFields] is deleting invisible characters (route watcher: no invalidate). */
    private var cleaningFields = false

    // --------------------------------------------------------------------------------------- save / back
    /** The host as typed (no secrets written). strict=false → null only when there's no address at all. */
    private fun buildDraft(strict: Boolean): Host? {
        val hn = HostText.stripInvisible(address.value).trim() // 1.2.8 fix61 (DC-13/17)
        if (hn.isEmpty() && !strict) return null
        val p = port.value.trim().let { if (it.isEmpty()) 22 else it.toIntOrNull() ?: -1 }
        val settings = stores.settings.get()
        val origTmux = original?.tmuxAutoAttach
        val tmuxVal: Boolean? = if (origTmux == null && tmux == settings.tmuxDefault) null else tmux
        val route: Route = when {
            cf -> Route.CloudflareAccess(accessHostDraft(),
                if (cfUseToken) AccessAuth.ServiceToken(HostTokenChoice.routeRef(existingToken()?.id, PENDING_REF)) else AccessAuth.BrowserSignIn)
            jump -> Route.Jump(jumpSec.via)
            else -> Route.Direct
        }
        val base = original ?: Host(id = hostId, name = "", hostname = "", username = "")
        return base.copy(name = name.value.trim(), hostname = hn, port = p, username = HostText.stripInvisible(user.value).trim(), group = group,
            route = route, auth = auth, tmuxAutoAttach = tmuxVal, keepAliveSec = keepAlive, notes = notes.value.trim(),
            tags = tagsSec.tags, color = color, forwards = fwdSec.forwards)
    }

    private fun draftSignature(): String {
        val d = buildDraft(strict = true) ?: return ""
        return listOf(d.name, d.hostname, port.value.trim(), d.username, d.group, d.route.toString(), d.auth.toString(), d.tmuxAutoAttach,
            d.keepAliveSec, d.notes, password.value.isNotEmpty(), cfId.value.isNotEmpty(), cfSecret.value.isNotEmpty(),
            d.tags.joinToString("\u0002"), d.color?.name, d.forwards.toString()).joinToString("\u0001")
    }

    private fun dirty(): Boolean = snapshot.isNotEmpty() && draftSignature() != snapshot

    private fun updateDirty() { if (::back.isInitialized) back.set(dirty()) }

    /**
     * fix42b (A-S1 = the real A1-20 cause, dev-emu-vc40 row 7 trace, 5/5 dirty tries, 2/2 clean): the SYSTEM Back (gesture /
     * key / Esc → Back). [back] is enabled by [updateDirty] when the form turns dirty — after the keyboard opened, since
     * typing is what makes it dirty — so Android handed it the Back meant for the keyboard (newest same-priority callback
     * first): one Back hid the keyboard AND [leave] put up 「Discard changes?」, and the next 「Save & connect」 tap landed on
     * the dialog's scrim and only closed it (field + bar rects byte-identical before/after; the 2nd tap connected). That is
     * the editor's RC14-E05, so the same rule ([EditorBack.step], JVM-tested): with the keyboard up, Back only hides it; a
     * Back after a lost hide (insets still say up) goes on to [leave], so two Backs can never both do nothing. A clean
     * form has no handle and the platform does the same. The app bar's ✕ stays an explicit leave (LeaveGate hide-then-ask).
     */
    private fun onSystemBack() {
        // 1.0 fix43 (review-sec-vc41 SEC41-5): an overlay counts only while it is SHOWING — one that is closing (its exit
        // animation still in the stage's list) no longer swallows the Back (NONE → topShowing() null → nothing happened).
        when (EditorBack.step(stage.topShowing() != null, imeVisible(), imeHideAsked, findOpen = false)) {
            // An overlay's own callback normally sits above this one; if this one got the Back anyway (enabled later, e.g.
            // a sheet's pick made the form dirty), it goes to the top overlay as its Back/Esc would.
            EditorBack.Step.NONE -> stage.topShowing()?.escape()
            EditorBack.Step.HIDE_IME -> { imeHideAsked = true; hideImeNow() }
            EditorBack.Step.CLOSE_FIND, EditorBack.Step.LEAVE -> leave()
        }
    }

    /**
     * fix10b RC9-E14 → fix12-ui RC10-E03 (MUST): Close / Back on this screen always answers. The decision is
     * [LeaveGate.onLeave] (pure, JVM-tested in test/jvm/files/LeaveGateTest): saving → 「Saving…」 snack (the save
     * finishes the screen itself); not dirty → leave; dirty → 「Discard changes?」, shown opaque at once ([CDialog.instant]).
     * The keyboard is put away first and the dialog waits for it (≤ [LeaveGate.IME_WAIT_MS] + one tick). Nothing is
     * trusted blindly any more (RC10-E03: after a plain edit + Back, Close ×3 and Back did nothing): an open dialog that
     * isn't attached, on top and opaque is stale → removed and shown fresh; one that is up is re-asserted once, then
     * replaced; a second tap during the keyboard wait shows the dialog now.
     */
    private fun leave() {
        val now = android.os.SystemClock.uptimeMillis()
        val dlg = dialogState()
        val pendingAge = discardWaitAt?.let { now - it }
        when (LeaveGate.onLeave(saving, dirty(), imeVisible(), dlg, pendingAge, discardReasserted)) {
            LeaveGate.Action.SNACK_SAVING -> stage.snack(getString(R.string.cl_saving))
            LeaveGate.Action.FINISH -> { cancelDiscardWait(); finish() }
            LeaveGate.Action.REASSERT_DIALOG -> { discardReasserted = true; discardDlg?.reassert() }
            LeaveGate.Action.SHOW_DIALOG -> { cancelDiscardWait(); hideImeNow(); showDiscard() }
            LeaveGate.Action.WAIT_IME -> {
                hideImeNow()
                discardWaitAt = now
                ui.removeCallbacks(discardWait)
                ui.postDelayed(discardWait, LeaveGate.TICK_MS)
            }
        }
    }

    private var discardDlg: CDialog? = null
    /** The open dialog was re-asserted once already (a second ask replaces it). */
    private var discardReasserted = false
    /** Uptime ms when the keyboard wait started; null = no wait. */
    private var discardWaitAt: Long? = null
    /** Main-looper handler: unlike View.postDelayed it never parks the tick while a view is detached. */
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val discardWait = object : Runnable {
        override fun run() {
            val at = discardWaitAt ?: return
            val age = android.os.SystemClock.uptimeMillis() - at
            when (LeaveGate.onTick(saving, dirty(), imeVisible(), age, dialogState(), isFinishing || isDestroyed)) {
                LeaveGate.Tick.KEEP_WAITING -> ui.postDelayed(this, LeaveGate.TICK_MS)
                LeaveGate.Tick.SHOW_DIALOG -> { cancelDiscardWait(); showDiscard() }
                LeaveGate.Tick.FINISH -> { cancelDiscardWait(); finish() }
                LeaveGate.Tick.DROP -> cancelDiscardWait()
            }
        }
    }

    private fun cancelDiscardWait() { discardWaitAt = null; ui.removeCallbacks(discardWait) }

    private fun imeVisible(): Boolean = window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true

    /**
     * fix12-ui RC10-E03: the discard dialog as it really is. VISIBLE only when it is showing, on this stage, attached,
     * the top overlay and opaque (or still inside its enter time); a dismissed one still on the stage, a detached one,
     * one under another overlay or a transparent one is STALE. A dialog that is gone (detached, onDismiss lost) is
     * forgotten.
     */
    private fun dialogState(): LeaveGate.Dialog {
        val d = discardDlg ?: return LeaveGate.Dialog.NONE
        if (!d.isShowing && d.parent == null) { discardDlg = null; discardReasserted = false; return LeaveGate.Dialog.NONE }
        if (!d.isShowing) return LeaveGate.Dialog.STALE
        val age = android.os.SystemClock.uptimeMillis() - d.openedAt
        val up = d.parent === stage && d.isAttachedToWindow && stage.topShowing() === d &&
            (age in 0 until LeaveGate.ENTER_MS || d.looksVisible())
        return if (up) LeaveGate.Dialog.VISIBLE else LeaveGate.Dialog.STALE
    }

    /** A fresh 「Discard changes?」, opaque at once; any older one leaves the stage first (never two, never a ghost). */
    private fun showDiscard() {
        discardDlg?.let { old -> discardDlg = null; old.removeNow() }
        discardReasserted = false
        val d = CDialog(stage).title(getString(R.string.cl_discard_title)).message(getString(if (original != null) R.string.cl_discard_body else R.string.cl_discard_body_new))
            .apply {
                action(getString(R.string.cl_keep_editing))
                action(getString(R.string.cl_discard), primary = true, destructive = true) { cancelDiscardWait(); back.disable(); finish() }
            }
        d.instant = true
        d.onDismiss = { if (discardDlg === d) { discardDlg = null; discardReasserted = false } }
        discardDlg = d
        d.show()
    }

    private fun save(connect: Boolean = false) {
        if (saving) return
        if (dropVanishedPick()) { Haptics.reject(appBar); return } // fix51 (sec NIT-3/4): fields show again, a snack says why
        if (dropStaleAutoPick(atAction = true)) { Haptics.reject(appBar); return } // 1.2 fix52 (sec-vc47 SHOULD-2)
        cleanNameFields() // 1.2.8 fix62 (rev-vc55 SHOULD-1): the fields show exactly what is saved
        val d = buildDraft(strict = true) ?: return
        val errors = LinkedHashMap<View, CharSequence>()
        for (f in listOf(name, address, user, port, cfHost, cfId, cfSecret)) f.error(null)
        signIn.error(null)
        routeError.showError(null); fwdSec.error.showError(null)
        // 1.2.8 fix62 (rev-vc55 NIT-6): blank as saved (an address of only invisible characters is "required", not MISSING_HOST).
        if (HostText.stripInvisible(address.value).isBlank()) errors[address] = getString(R.string.cl_err_address_required)
        // 0.4 (P-5): hops are checked against the saved hosts (unknown / itself a Jump host).
        for (e in d.validate(hopLookup = { stores.hosts.get(it) })) {
            val v: View = when (e.field) {
                HostField.HOSTNAME -> address; HostField.PORT -> port; HostField.USERNAME -> user
                HostField.ACCESS_HOSTNAME -> if (HostText.stripInvisible(cfHost.value).isBlank()) address else cfHost // fix62 (NIT-6)
                HostField.NAME -> name; HostField.KEEPALIVE -> continue
                // data04 → C08 routed REQUEST (13:13): Jump errors under the Route segment, forward errors under Port forwards.
                HostField.ROUTE -> routeError
                HostField.FORWARDS -> fwdSec.error
            }
            if (v !in errors) errors[v] = when {
                e.field == HostField.USERNAME && user.value.isBlank() -> getString(R.string.cl_err_user_required)
                e.field == HostField.PORT -> getString(R.string.cl_err_port)
                // fix65 (rev-vc56 NIT-4): here the line names this screen's one-tap fix (Quick Connect has none).
                e.field == HostField.USERNAME && e.error.code == ParseErrorCode.USER_HIDDEN_MARK -> getString(R.string.fx65_user_marks_error)
                else -> Fmt.parseError(this, e.error)
            }
        }
        // 1.2.8 fix62 (rev-vc55 SHOULD-1): a bidi control in the user name is refused, never silently removed — an override
        // there can reorder how "user@host" reads. 1.2.9 fix64: Host.validate (QuickConnect.validateUsername) refuses it
        // now with its own code, USER_HIDDEN_MARK, the same as Quick Connect; this screen adds the one-tap fix below.
        // rev-vc57 NIT-7: only when the User error shown IS the hidden-mark one (another message, e.g. too long, wins the
        // field and then gets no Remove hidden marks button under it).
        val userMarks = user in errors && HostText.hasBidiControl(user.value) &&
            errors[user]?.toString() == getString(R.string.fx65_user_marks_error)
        // P-5: a host other hosts jump through can't be a Jump host itself (their chains would break).
        if (jump && routeError !in errors) {
            val users = stores.hosts.usingAsHop(d.id)
            if (users.isNotEmpty()) errors[routeError] = getString(R.string.p4h_err_hop_in_use, users.joinToString(getString(R.string.p4h_list_sep)) { it.displayName })
        }
        val nm = d.displayName
        if (d.name.isNotEmpty() && stores.hosts.all().any { it.id != d.id && it.displayName.equals(nm, true) }) errors[name] = getString(R.string.cl_err_name_taken)
        val a = auth
        if (a is HostAuth.Key && stores.keys.get(a.keyId) == null) errors[signIn] = getString(R.string.cl_err_key_required)
        if (a is HostAuth.Password && !stores.vault.contains(a.secretRef) && password.value.isEmpty()) errors[password] = getString(R.string.cl_err_password_required)
        if (cf && cfUseToken) {
            val existing = existingToken()
            val typedId = cfId.value.isNotBlank(); val typedKey = cfSecret.value.isNotBlank()
            // BUG-07 (lane polish): with a saved token, each field is "leave empty to keep" on its own — rotating only the
            // secret no longer demands the Client ID again. A new token needs both.
            // fix50 (E45-1): a saved token (this host's own, or one picked from the Vault) needs nothing typed.
            if (HostTokenChoice.needsTyped(HostTokenChoice.fields(existing?.id, originalTokenRef())) || ownSecretMissing()) { // fix52 (UX47-3)
                if (!typedId) errors[cfId] = getString(R.string.cl_err_cf_id)
                if (!typedKey) errors[cfSecret] = getString(R.string.cl_err_cf_key)
            }
        }
        if (errors.isNotEmpty()) {
            for ((v, msg) in errors) when (v) { is FieldRow -> v.error(msg); is PickerRow -> v.error(msg); is TextView -> v.showError(msg) }
            // 1.2.10 fix66 (rev-vc56b NIT-1): the one-tap fix sits under the User field's error for as long as the error
            // shows (the message names it), not only on the ~8 s snack it used to live on.
            if (userMarks) errors[user]?.let { user.error(it, getString(R.string.fx64_user_marks_remove)) { removeUserMarks() } }
            Haptics.reject(appBar)
            val first = errors.keys.first()
            scroll.post { scroll.smoothScrollTo(0, (top(first) - dp(this, 24)).coerceAtLeast(0)) }
            if (first is FieldRow) first.edit.requestFocus()
            // fix64: the field's cursor goes to the first hidden mark (it can't be seen, so this is where it is).
            if (userMarks && first === user) user.edit.setSelection(user.value.indexOfFirst { HostIdn.isBidiControl(it) }.coerceAtLeast(0))
            val fixMsg = Fmt.plural(this@HostEditActivity, R.plurals.cl_err_fix_fields, errors.size, errors.size)
            stage.snack(fixMsg) // fix66: no snack action any more — one Remove hidden marks button, under the field
            return
        }
        // Secrets → Vault (only now, after validation). Security review SHOULD-04: the Keystore AES-GCM seals, Vault
        // deletes and fsync'd store writes run off the main thread (first use also generates the Keystore key). The
        // field values are copied here on main; the copies are wiped when the work ends. Save is disabled meanwhile
        // ("Saving…"), and a second tap / back / delete is ignored until it finishes.
        val pw: CharArray? = if (a is HostAuth.Password && password.value.isNotEmpty()) chars(password) else null
        val r0 = d.route
        val tokenTyped = r0 is Route.CloudflareAccess && r0.auth is AccessAuth.ServiceToken &&
            HostTokenChoice.tokenTyped(tokenFields(), cfId.value.isNotBlank(), cfSecret.value.isNotBlank())
        val tokId: CharArray? = if (tokenTyped && cfId.value.isNotBlank()) chars(cfId) else null
        val tokKey: CharArray? = if (tokenTyped && cfSecret.value.isNotBlank()) chars(cfSecret) else null
        val old = existingToken()
        val orig = original
        setSaving(true)
        fun wipe() { Vault.zero(pw); Vault.zero(tokId); Vault.zero(tokKey) }
        // SHOULD-D1 (security delta review, lane sec-fix): the token step runs first. If the typed Client ID belongs to an
        // identity other hosts use and the typed secret differs, nothing is written: the dialog asks "Update for all N
        // hosts" / "Save as a separate identity" (Cancel = nothing changed), then this runs again with that choice.
        // saveServiceToken gets copies (it zeroes its input); ours are wiped only when the save ends or is cancelled.
        fun commit(choice: SharedSecretChoice) {
            Bg.run({
                var route = r0
                var ask: ServiceTokenSave.NeedsChoice? = null
                if (tokenTyped && route is Route.CloudflareAccess) {
                    // BUG-07 + NIT-12: an empty half keeps the saved one; a Client ID that's already saved reuses that
                    // identity instead of adding a duplicate.
                    val users = { c: CfIdentity -> stores.hosts.usingServiceToken(c.id).filter { it.id != d.id }.map { it.displayName } }
                    // conn-fix U1 (NIT-D1, applied by C03): a NEW Client ID with the secret left empty is refused before anything
                    // is written (CfIdentityStore.SecretRequired) → a field error on the secret, never "save failed".
                    val res0 = try {
                        stores.cfIdentities.saveServiceToken(nm, route.accessHostname, tokId?.copyOf(), tokKey?.copyOf(),
                            keep = old, otherHosts = users, choice = choice)
                    } catch (_: com.lulabs.consolu.data.CfIdentityStore.SecretRequired) { return@run SaveStep(null, null, secretNeeded = true) }
                    when (val r = res0) {
                        is ServiceTokenSave.NeedsChoice -> ask = r
                        is ServiceTokenSave.Saved -> {
                            val c = r.identity
                            route = route.copy(auth = AccessAuth.ServiceToken(c.id))
                            // fix51 (SHOULD-1): the token this host used before is never deleted here — it stays in
                            // Vault ("Not used by any host") until Vault → Remove, as on host delete.
                        }
                    }
                }
                if (ask != null) SaveStep(null, ask) else {
                    var finalAuth = a
                    if (pw != null && a is HostAuth.Password) {
                        finalAuth = if (stores.vault.contains(a.secretRef)) { stores.vault.replace(a.secretRef, Vault.utf8(pw), zeroInput = true); a }
                            else HostAuth.Password(stores.vault.putChars(VaultKind.PASSWORD, pw, label = nm))
                    }
                    // A password saved for this host stops being used → erase it.
                    val oldPw = (orig?.auth as? HostAuth.Password)?.secretRef
                    if (oldPw != null && (finalAuth as? HostAuth.Password)?.secretRef != oldPw) stores.vault.delete(oldPw)
                    val saved = stores.hosts.save(d.copy(auth = finalAuth, route = route))
                    // fix51 (sec-vc46 / ux-vc46 SHOULD-1): no service-token cleanup after the save. A token no host uses any more
                    // stays in Vault ("Not used by any host", confirmed Remove there) — its secret can't be shown again by Cloudflare.
                    SaveStep(saved, null)
                }
            }) done@{ res ->
                val step = res.getOrNull()
                if (step?.secretNeeded == true) {
                    wipe(); setSaving(false)
                    if (isDestroyed) return@done
                    cfSecret.error(getString(R.string.cn_err_cf_secret_needed))
                    Haptics.reject(appBar)
                    scroll.post { scroll.smoothScrollTo(0, (top(cfSecret) - dp(this, 24)).coerceAtLeast(0)) }
                    cfSecret.edit.requestFocus()
                    stage.snack(Fmt.plural(this@HostEditActivity, R.plurals.cl_err_fix_fields, 1, 1))
                    return@done
                }
                val ask = step?.ask
                if (ask != null && !isDestroyed) {
                    askSharedSecret(ask.otherHosts, onPick = { commit(it) }, onCancel = { wipe(); setSaving(false) })
                    return@done
                }
                wipe()
                val saved = step?.saved
                if (isDestroyed) return@done
                if (saved == null) {
                    // Exception type only — never a message that could carry field contents.
                    setSaving(false)
                    Haptics.reject(appBar)
                    stage.snack(getString(R.string.cl_err_save_failed))
                    return@done
                }
                password.edit.setText(""); cfSecret.edit.setText("")
                if (orig != null && KnownHost.idFor(orig) != KnownHost.idFor(saved)) LastResults.forget(this, saved.id)
                Haptics.confirm(appBar)
                back.disable()
                setResult(RESULT_OK, Intent().putExtra(EXTRA_ID, saved.id))
                if (connect) {
                    // "Edit & retry" / Edit host from a failed card: the new session replaces the failed one (never a live one).
                    intent.getStringExtra(EXTRA_REPLACE)?.let { old ->
                        val sm = Backend.sessions(this)
                        sm.sessions().firstOrNull { it.id == old && !it.isLive }?.let { sm.close(it.id) }
                    }
                    // 1.0 fix44 (review-ux-vc42 UX42-1): Save & connect opens the host's LIVE session when it has one
                    // (SessionRegistry.open). If a connection field changed and that session already runs on the old ones,
                    // the Workspace says so with a Reconnect (each attempt re-reads the saved host). Name / colour / notes
                    // alone: no hint.
                    val liveBefore = Backend.sessions(this).sessions().filter { it.host.id == saved.id && it.isLive }.map { it.id }.toSet()
                    val changed = orig != null && SessionCardRules.connectionChanged(connFields(orig), connFields(saved))
                    // 1.2 int12 (misc12 O-1): + an auto-reconnect attempt that already started on the old fields (no retry
                    // waiting on its timer, which would re-read the saved host) gets the same note.
                    flow.connectAndOpen(saved) { s ->
                        s.id in liveBefore && SessionCardRules.oldSettingsHintFor(changed,
                            connected = s.state == com.lulabs.consolu.service.SessionState.CONNECTED,
                            connecting = s.state == com.lulabs.consolu.service.SessionState.CONNECTING,
                            reconnecting = s.state == com.lulabs.consolu.service.SessionState.RECONNECTING,
                            attemptUsesOld = connFields(s.host) != connFields(saved),
                            retryScheduled = s.nextRetryAtMs != null)
                    }
                } else if (orig != null) {
                    // 1.1 fix47 (review-ux-vc43 UX43-7): a plain Save while the host has a live session is no longer silent —
                    // the screen we return to (Workspace or Hosts) says the session keeps the old settings until it
                    // reconnects (same rule as Save & connect's UX42-1 note: a connection field changed; name / colour /
                    // notes alone say nothing). No Reconnect action here: the Workspace's own session menu has it.
                    val changed = SessionCardRules.connectionChanged(connFields(orig), connFields(saved))
                    val running = Backend.sessions(this).sessions().any {
                        it.host.id == saved.id && it.isLive && SessionCardRules.oldSettingsHintFor(changed,
                            connected = it.state == com.lulabs.consolu.service.SessionState.CONNECTED,
                            connecting = it.state == com.lulabs.consolu.service.SessionState.CONNECTING,
                            reconnecting = it.state == com.lulabs.consolu.service.SessionState.RECONNECTING,
                            attemptUsesOld = connFields(it.host) != connFields(saved),
                            retryScheduled = it.nextRetryAtMs != null)
                    }
                    if (running) HostUndo.noteOnReturn(getString(R.string.p11a_saved_old_settings))
                }
                finish()
            }
        }
        commit(SharedSecretChoice.ASK)
    }

    /** fix44 (UX42-1): the fields a session connects with ([SessionCardRules.ConnFields]; route carries the jump hops). */
    private fun connFields(h: Host) = SessionCardRules.ConnFields(h.hostname, h.port, h.username, h.route, h.auth)

    /** One pass of [save]'s background work: the saved host, or the shared-identity question to ask first. */
    private class SaveStep(val saved: Host?, val ask: ServiceTokenSave.NeedsChoice?, val secretNeeded: Boolean = false)

    /**
     * SHOULD-D1 (lane sec-fix): the typed Client secret differs from the one saved for a Client ID that [others] (host
     * names) also use. Names how many hosts and which; stacked text buttons (long labels, both languages). Back, a tap
     * outside or Cancel → [onCancel] (nothing was written). No secret value is shown.
     */
    private fun askSharedSecret(others: List<String>, onPick: (SharedSecretChoice) -> Unit, onCancel: () -> Unit) {
        var picked = false
        val dlg = CDialog(stage).title(getString(R.string.cl_cf_shared_title))
            .message(getString(R.string.cl_cf_shared_body, VaultUi.joinNames(this, others)))
        val upd = dlg.action(getString(R.string.cl_cf_shared_update, others.size + 1), primary = true) { picked = true; onPick(SharedSecretChoice.UPDATE_ALL) }
        dlg.action(getString(R.string.cl_cf_shared_separate)) { picked = true; onPick(SharedSecretChoice.SEPARATE) }
        dlg.action(getString(R.string.cl_cancel))
        (upd.parent as? LinearLayout)?.let { row ->
            row.orientation = LinearLayout.VERTICAL
            row.gravity = Gravity.END
            for (k in 0 until row.childCount) (row.getChildAt(k).layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.END
        }
        dlg.onDismiss = { if (!picked) onCancel() }
        dlg.show()
    }

    /** Save in progress: the app-bar Save shows "Saving…" and is disabled (inactive control). */
    private fun setSaving(on: Boolean) {
        saving = on
        saveBtn.isEnabled = !on
        saveBtn.text = getString(if (on) R.string.cl_saving else R.string.cl_save)
        saveBtn.alpha = if (on) 0.6f else 1f
        for (b in listOf(bottomSave, bottomConnect)) { b.isEnabled = !on; b.alpha = if (on) 0.6f else 1f }
    }

    private fun top(v: View): Int {
        var y = 0; var c: View? = v
        while (c != null && c !== col) { y += c.top; c = c.parent as? View }
        return y
    }

    /**
     * rc3-fix (UX review S8): same as the Hosts list — soft delete now, and the screen this returns to shows the
     * "Deleted" snack with Undo ([HostUndo]); the saved password / last results go only when the snack ends unused.
     */
    private fun confirmDelete() {
        if (saving) return
        val h = original ?: return
        // 0.4: other hosts jumping through this one are named first (their route would break).
        HostUndo.confirmIfHop(this, h) {
            // 1.0 fix44 (review-sec-vc42 SEC42-4): hold, then remove (released again if the host was already gone).
            if (!com.lulabs.consolu.service.HostGoneGuard.holdThenRemove(h.id) { stores.hosts.remove(h.id) }) return@confirmIfHop
            Haptics.confirm(appBar)
            HostUndo.handOff(this, h)
            back.disable()
            finish()
        }
    }

    private fun hideImeNow() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
        // fix10b RC9-E14: also through the window's controller (hideSoftInputFromWindow is ignored when the token isn't
        // the one the IME is bound to, e.g. right after focus moved to the secret field).
        window.insetsController?.hide(android.view.WindowInsets.Type.ime())
    }

    companion object {
        const val EXTRA_ID = "com.lulabs.consolu.extra.HOST_ID"
        private const val EXTRA_USER = "com.lulabs.consolu.extra.PREFILL_USER"
        private const val EXTRA_HOST = "com.lulabs.consolu.extra.PREFILL_HOST"
        private const val EXTRA_PORT = "com.lulabs.consolu.extra.PREFILL_PORT"
        /** rc3-fix (M3): the failed session a "Save & connect" from this screen replaces. */
        private const val EXTRA_REPLACE = "com.lulabs.consolu.extra.REPLACE_SESSION"
        /** Placeholder ref for "password / token chosen but not stored yet" (never written: save replaces it). */
        private const val PENDING_REF = "pending"
        /** fix51 (sec NIT-2): instance-state keys for the token pick (an identity id or "New"; never a secret). */
        private const val STATE_TOKEN_SET = "fx51.token_choice_set"
        private const val STATE_AUTO = "fx52.auto_picked"
        private const val STATE_AUTO_TRIED = "fx52.auto_tried"
        private const val STATE_TOKEN = "fx51.token_choice"

        /** 1.0 UX10-12 (settings10r2b): [intent]'s `focus` value that opens the editor at its Port forwards section. */
        const val FOCUS_FORWARDS = "forwards"
        private const val EXTRA_FOCUS = "com.lulabs.consolu.extra.FOCUS_SECTION"

        fun intent(ctx: Context, id: String?, replaceSession: String? = null, focus: String? = null): Intent = Intent(ctx, HostEditActivity::class.java).apply {
            if (id != null) putExtra(EXTRA_ID, id)
            if (replaceSession != null) putExtra(EXTRA_REPLACE, replaceSession)
            if (focus != null) putExtra(EXTRA_FOCUS, focus)
        }

        fun prefill(ctx: Context, user: String?, host: String?, port: Int?, replaceSession: String? = null): Intent =
            Intent(ctx, HostEditActivity::class.java).apply {
                putExtra(EXTRA_USER, user); putExtra(EXTRA_HOST, host); if (port != null) putExtra(EXTRA_PORT, port)
                if (replaceSession != null) putExtra(EXTRA_REPLACE, replaceSession)
            }
    }
}

/**
 * 1.0 fix43 (UX41-4 = N-1): the host editor's bottom bar at Text size Largest. Save takes its own width and Save & connect
 * the rest; when Save & connect's label would still break inside a word there (a narrow screen or a larger Display size —
 * 「儲存並連 / 線」; a CJK run is one word, ui/kit/FitRules.wordBreaksOnly), the two stack, each the full row, Save & connect
 * below in thumb reach. Decided once per row width (a re-decision only when the width changes, so no layout loop).
 */
private class BarRow(ctx: Context, private val save: TextView, private val go: TextView) : LinearLayout(ctx) {
    private var decidedFor = -1
    private var stacked = false

    init { orientation = HORIZONTAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && w != decidedFor) {
            decidedFor = w
            arrange(false)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val l = go.layout
            val whole = l == null || com.lulabs.consolu.ui.kit.FitRules.wordBreaksOnly(go.text, IntArray(l.lineCount) { l.getLineEnd(it) })
            if (whole) return
            arrange(true)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun arrange(stack: Boolean) {
        if (stack == stacked && orientation == (if (stack) VERTICAL else HORIZONTAL)) return
        stacked = stack
        val m = Ui.dp(context, 8)
        (save.layoutParams as? LayoutParams)?.apply {
            width = if (stack) MATCH else WRAP; weight = 0f
            setMargins(0, 0, if (stack) 0 else m, if (stack) m else 0) // the same physical margins as Ui.m (setMargins)
        }
        (go.layoutParams as? LayoutParams)?.apply { width = if (stack) MATCH else 0; weight = if (stack) 0f else 1f }
        orientation = if (stack) VERTICAL else HORIZONTAL
    }
}
