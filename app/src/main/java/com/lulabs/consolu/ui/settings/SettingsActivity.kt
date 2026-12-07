package com.lulabs.consolu.ui.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Bell
import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.model.Theme
import com.lulabs.consolu.data.StoreListener
import com.lulabs.consolu.term.AppLanguage
import com.lulabs.consolu.term.TermColourMode
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.TextSizePrefs
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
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
import com.lulabs.consolu.ui.lock.AppLock
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.vault.MaxWidthColumn
import com.lulabs.consolu.ui.vault.VaultUi

/**
 * Settings (lane ui-helper; DESIGN §2): Appearance (theme), Terminal (text size with a live preview, key bar, bell,
 * keep screen on), Connections (keep-alive / tmux defaults for new hosts, ask before closing), Background connections
 * (fix6: battery optimization state + the way to 「無限制」, [BatteryGuide]), Security (0.4 ui04-sec: App lock, Lock after,
 * Hide content in Recents), Backup (0.4 ui04-sec: encrypted export / import, [BackupSheets]), Privacy, About
 * (Lu Labs, version, licenses). Every control writes through `stores.settings.update` at once; open terminals pick
 * changes up through the settings listener in WorkspaceActivity. Theme goes through ThemeApply.set, and BaseActivity
 * recreates this screen when the night mode flips (scroll position is kept).
 */
class SettingsActivity : BaseActivity() {
    private val stores get() = Backend.stores(this)
    private val root by lazy { Ui.vbox(this) }
    private val scroll by lazy { ScrollView(this) }
    private val col by lazy { MaxWidthColumn(this) }

    private lateinit var themeSeg: Segmented
    private lateinit var bellSeg: Segmented
    private lateinit var fontValue: TextView
    private lateinit var fontSeek: SeekBar
    private lateinit var fontMinus: View
    private lateinit var fontPlus: View
    private lateinit var preview1: TextView
    private lateinit var preview2: TextView
    /** term-polish (0.2): Settings → Terminal → Colors, and the text-size preview box that shows them. */
    private lateinit var colourSeg: Segmented
    private lateinit var previewBox: LinearLayout
    private lateinit var keyBarValue: TextView
    private var languageRow: Controls.Row? = null
    /** 1.0 P-1 (settings10): Appearance › Text size (kit10's TextSizePrefs); its caption shows the current choice. */
    private var textSizeRow: Controls.Row? = null
    /** 1.0 (settings10): "On this phone: 4 hosts · 3 keys · 5 snippets" under Backup (refreshed in [sync]). */
    private var backupCounts: TextView? = null
    private var countsGen = 0
    private lateinit var keepAliveValue: TextView
    private lateinit var screenOn: CSwitch
    private lateinit var tmux: CSwitch
    private lateinit var confirmExit: CSwitch
    /** 1.1 (fwd11, UX10-12): Connections › Port forwards → ForwardListActivity; its caption counts saved / on (onResume). */
    private var fwdRow: Controls.Row? = null
    private lateinit var batteryRow: Controls.Row
    private lateinit var bgSwitch: CSwitch
    private lateinit var batteryHow: TextView
    // 0.4 ui04-sec: Settings → Security.
    private lateinit var lockSwitch: CSwitch
    private lateinit var lockRow: Controls.Row
    private lateinit var lockCaption: TextView
    private lateinit var lockOpen: TextView
    private lateinit var lockAfterRow: Controls.Row
    private lateinit var lockAfterValue: TextView
    private lateinit var recentsSwitch: CSwitch
    /** The App lock on/off prompt in flight (the switch shows the asked-for state until it ends). */
    private var lockPrompt: android.os.CancellationSignal? = null
    private var tracking = false
    private var keyBarSheet: KeyBarEditor? = null
    private val listener = StoreListener { sync() }
    /** 1.0 (settings10): hosts / keys / snippets / known hosts changed (e.g. a backup import) → refresh the Backup counts. */
    private val countsListener = StoreListener { syncBackupCounts() }

    private val themes = listOf(Theme.SYSTEM, Theme.DARK, Theme.LIGHT)
    private val bells = listOf(Bell.OFF, Bell.HAPTIC)

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        build()
        sync()
        stores.settings.addListener(listener)
        stores.hosts.addListener(countsListener); stores.keys.addListener(countsListener)
        stores.snippets.addListener(countsListener); stores.knownHosts.addListener(countsListener)
        savedInstanceState?.getInt(KEY_SCROLL, 0)?.takeIf { it > 0 }?.let { y -> scroll.post { scroll.scrollTo(0, y) } }
    }

    override fun onResume() { super.onResume(); sync(); syncFwdRow() }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SCROLL, scroll.scrollY)
    }

    override fun onDestroy() {
        stores.settings.removeListener(listener)
        stores.hosts.removeListener(countsListener); stores.keys.removeListener(countsListener)
        stores.snippets.removeListener(countsListener); stores.knownHosts.removeListener(countsListener)
        lockPrompt?.let { try { it.cancel() } catch (_: Exception) {} }
        lockPrompt = null
        super.onDestroy()
    }

    // --------------------------------------------------------------------------------------------- layout
    private fun build() {
        val bar = AppBar(this).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
            .title(getString(R.string.cl_settings_title))
        Ui.padForInsets(bar, top = true, bottom = false)
        root.addView(bar, lp(MATCH, WRAP))
        scroll.addView(col, MaxWidthColumn.lpInScroll())
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        Ui.padForInsets(col, top = false, bottom = true)
        root.addView(scroll, lp(MATCH, 0, 1f))
        stage.setContent(root)

        buildAppearance()
        buildTerminal()
        buildConnections()
        buildBackground()
        buildSecurity()
        buildBackup()
        buildPrivacy()
        buildAbout()
        col.addView(Ui.space(this, 0, 20))
    }

    private fun section(title: Int) = col.addView(Controls.section(this, getString(title)), lp(MATCH, WRAP).m(this, 0, 6, 0, 0))

    private fun card(): LinearLayout = Controls.card(this).also { col.addView(it, Controls.cardLp(this)) }

    /** A labelled block inside a card (title above a full-width control). */
    private fun block(card: LinearLayout, title: CharSequence, control: View, top: Int = 14) {
        val b = Ui.vbox(this)
        Ui.pad(b, 16, top, 16, 14)
        b.addView(Ui.text(this, title, Type.ROW_TITLE), lp(MATCH, WRAP))
        b.addView(control, lp(MATCH, WRAP).m(this, 0, 10, 0, 0))
        card.addView(b, lp(MATCH, WRAP))
    }

    /*
     * 0.3 polish03 (UX N17): one rule for every Settings row type. A list row (navigation, value or switch) = 22 dp
     * leading icon + ROW_TITLE title (14.5 sp / 600) + muted caption + trailing control, so titles share one weight and
     * one inset (16 + 22 + 16 dp). A full-width control (theme / colours / bell / font segmented and slider blocks) keeps
     * its ROW_TITLE title above the control at the card's 16 dp inset — the same weight. Settings only: the kit's
     * Controls.row (BODY title, app-wide) and ConnectFlow.switchRow are untouched.
     */
    private fun row(title: CharSequence, sub: CharSequence?, icon: Int): Controls.Row =
        Controls.row(this, title, sub, icon).also { Type.apply(it.title, Type.ROW_TITLE) }

    /** A switch row in the [row] style; TalkBack as ConnectFlow.switchRow (UX N16): one stop, the switch, title + summary. */
    private fun switchRow(title: CharSequence, desc: CharSequence?, icon: Int, sw: CSwitch): View {
        val r = row(title, desc, icon)
        r.trail(sw)
        sw.contentDescription = SettingsText.a11y(getString(R.string.cl_a11y_join), listOf(title, desc))
        r.onClick { sw.performClick() }
        Ui.quiet(r.texts, r.title, r.sub)
        r.leading?.let { Ui.quiet(it) }
        r.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return r
    }

    private fun buildAppearance() {
        section(R.string.cl_set_appearance)
        val c = card()
        themeSeg = Segmented(this)
        themeSeg.set(listOf(
            Segmented.Seg(getString(R.string.cl_theme_system), R.drawable.ic_cl_screen),
            Segmented.Seg(getString(R.string.cl_theme_dark), R.drawable.ic_cl_moon),
            Segmented.Seg(getString(R.string.cl_theme_light), R.drawable.ic_cl_sun),
        ), themes.indexOf(stores.settings.get().theme).coerceAtLeast(0))
        themeSeg.contentDescription = getString(R.string.cl_set_theme)
        themeSeg.onSelect = { i -> setTheme(themes[i]) }
        block(c, getString(R.string.cl_set_theme), themeSeg)
        c.addView(Ui.text(this, getString(R.string.vs_theme_system_note), Type.CAPTION, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(this, 16, -6, 16, 14))

        // Language (lane ux-fix L1): System default / English / 繁體中文, applied at once. API 33+: the system's per-app
        // language (persisted by the system; it recreates every open screen). API 31-32: LanguagePrefs + BaseActivity's
        // attachBaseContext override; screens behind this one recreate when they resume. Running sessions live in
        // SessionService and survive either way (WorkspaceActivity.onDestroy only detaches).
        c.addView(Ui.divider(this, 16, 0))
        val row = row(getString(R.string.term_lang_title), languageLabel(LanguagePrefs.current(this)), R.drawable.ic_cl_globe)
        row.trail(Controls.chevron(this))
        row.onClick { openLanguage() }
        languageRow = row
        c.addView(row, lp(MATCH, WRAP))

        // 1.0 P-1 (settings10): Text size = Follow system / Large 1.3x / Largest 2.0x, applied at once. kit10's TextSizePrefs
        // stores it and BaseActivity applies it (fontScale = max(system, chosen)); this screen recreates itself like the
        // language row on API 31-32, the screens behind it recreate when they resume. Running sessions live in SessionService
        // and survive (WorkspaceActivity.onDestroy only detaches). The terminal's own text size (Terminal below) stays apart.
        c.addView(Ui.divider(this, 16, 0))
        val ts = row(getString(R.string.p10s_textsize_title), textSizeLabel(TextSizePrefs.get(this)), R.drawable.ic_cl_textsize)
        ts.trail(Controls.chevron(this))
        ts.onClick { openTextSize() }
        textSizeRow = ts
        c.addView(ts, lp(MATCH, WRAP))
        c.addView(Ui.text(this, getString(R.string.p10s_textsize_note), Type.CAPTION, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(this, 54, -4, 16, 14))
    }

    private fun textSizeLabel(size: TextSizePrefs.Size): String = getString(when (size) {
        TextSizePrefs.Size.LARGE -> R.string.p10s_textsize_large
        TextSizePrefs.Size.LARGEST -> R.string.p10s_textsize_largest
        else -> R.string.p10s_textsize_follow
    })

    private fun textSizeDesc(size: TextSizePrefs.Size): String = getString(when (size) {
        TextSizePrefs.Size.LARGE -> R.string.p10s_textsize_large_desc
        TextSizePrefs.Size.LARGEST -> R.string.p10s_textsize_largest_desc
        else -> R.string.p10s_textsize_follow_desc
    })

    /** 1.0 P-1 (settings10): the Text size sheet (radio rows like Language); a new choice applies at once. */
    private fun openTextSize() {
        val sheet = Sheet(stage)
        sheet.header(getString(R.string.p10s_textsize_title), getString(R.string.p10s_textsize_sheet_body),
            Controls.tile(this, R.drawable.ic_cl_textsize, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
        val card = Controls.card(this)
        val cur = TextSizePrefs.get(this)
        val sizes = SettingsText.TEXT_SIZE_ORDER.map { TextSizePrefs.parse(it) }
        sizes.forEachIndexed { i, size ->
            if (i > 0) card.addView(Ui.divider(this, 52, 0))
            val r = RadioRow(this, textSizeLabel(size), textSizeDesc(size))
            r.checked = size == cur
            r.setOnClickListener {
                if (size == TextSizePrefs.get(this)) { sheet.dismiss(); return@setOnClickListener }
                Haptics.tick(it)
                for (j in 0 until card.childCount) (card.getChildAt(j) as? RadioRow)?.checked = false
                r.checked = true
                sheet.dismiss()
                // kit10: set() persists + bumps TextSizePrefs.generation (screens behind recreate on resume); this one now.
                TextSizePrefs.set(this, size)
                recreate()
            }
            card.addView(r, lp(MATCH, WRAP))
        }
        sheet.body.addView(card, Controls.cardLp(this, 4, 12))
        sheet.show()
    }

    private fun languageLabel(choice: Int): String = getString(when (choice) {
        AppLanguage.ENGLISH -> R.string.term_lang_en
        AppLanguage.ZH_TW -> R.string.term_lang_zh_tw
        else -> R.string.term_lang_system
    })

    private fun openLanguage() {
        val sheet = Sheet(stage)
        sheet.header(getString(R.string.term_lang_title), null,
            Controls.tile(this, R.drawable.ic_cl_globe, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
        val card = Controls.card(this)
        val cur = LanguagePrefs.current(this)
        AppLanguage.CHOICES.forEachIndexed { i, choice ->
            if (i > 0) card.addView(Ui.divider(this, 52, 0))
            val r = RadioRow(this, languageLabel(choice), null)
            r.checked = choice == cur
            r.setOnClickListener {
                if (choice == LanguagePrefs.current(this)) { sheet.dismiss(); return@setOnClickListener }
                Haptics.tick(it)
                for (j in 0 until card.childCount) (card.getChildAt(j) as? RadioRow)?.checked = false
                r.checked = true
                sheet.dismiss()
                // Applies at once. API 33+: the system recreates every open activity in the new language.
                // API 31-32: this screen recreates now; the ones behind it on resume (BaseActivity checks the generation).
                LanguagePrefs.set(this, choice)
                if (Build.VERSION.SDK_INT < 33) recreate()
            }
            card.addView(r, lp(MATCH, WRAP))
        }
        sheet.body.addView(card, Controls.cardLp(this, 4, 12))
        sheet.show()
    }

    private fun setTheme(t: Theme) {
        stores.settings.update { it.copy(theme = t) }
        // May flip night mode → BaseActivity.onConfigurationChanged recreates every visible screen.
        ThemeApply.set(this, t)
    }

    private fun buildTerminal() {
        section(R.string.cl_set_terminal)
        val c = card()

        // term-polish (0.2, DESIGN §8 / OBS-01): Colors = Match app (default) / Dark / Light, in TermColoursPrefs. The
        // workspace resolves it when it is created and rebuilds itself in the new colours when it next resumes.
        colourSeg = Segmented(this)
        colourSeg.set(listOf(
            Segmented.Seg(getString(R.string.term_colours_follow), R.drawable.ic_cl_screen),
            Segmented.Seg(getString(R.string.cl_theme_dark), R.drawable.ic_cl_moon),
            Segmented.Seg(getString(R.string.cl_theme_light), R.drawable.ic_cl_sun),
        ), TermColourMode.index(TermColoursPrefs.get(this)))
        colourSeg.contentDescription = getString(R.string.term_colours_title)
        colourSeg.onSelect = { i -> TermColoursPrefs.set(this, TermColourMode.ORDER[i]); showPreviewColours() }
        block(c, getString(R.string.term_colours_title), colourSeg)
        c.addView(Ui.text(this, getString(R.string.term_colours_note), Type.CAPTION, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(this, 16, -6, 16, 14))
        c.addView(Ui.divider(this, 16, 0))

        // Text size: value, − [slider] +, live preview in the terminal's own colours + font.
        val fontBox = Ui.vbox(this)
        Ui.pad(fontBox, 16, 14, 8, 14)
        val head = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        // 1.0 (settings10): "Terminal text size", so it never shares a name with Appearance › Text size.
        head.addView(Ui.text(this, getString(R.string.p10s_term_font_title), Type.ROW_TITLE), lp(0, WRAP, 1f))
        fontValue = Ui.text(this, null, Type.BODY_SM, R.color.cl_muted).apply { typeface = Ui.mono(this@SettingsActivity) }
        head.addView(fontValue, lp(WRAP, WRAP).m(this, 8, 0, 8, 0))
        fontBox.addView(head, lp(MATCH, WRAP))
        val stepRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fontMinus = Controls.iconButton(this, R.drawable.ic_cl_minus, getString(R.string.cl_set_font_smaller), R.color.cl_text) { step(-1) }
        fontPlus = Controls.iconButton(this, R.drawable.ic_cl_plus, getString(R.string.cl_set_font_larger), R.color.cl_text) { step(+1) }
        fontSeek = SeekBar(this).apply {
            min = Settings.FONT_MIN_SP.toInt(); max = Settings.FONT_MAX_SP.toInt()
            progressTintList = ColorStateList.valueOf(Ui.color(context, R.color.cl_accent_text))
            thumbTintList = ColorStateList.valueOf(Ui.color(context, R.color.cl_accent_text))
            progressBackgroundTintList = ColorStateList.valueOf(Ui.color(context, R.color.cl_faint))
            minimumHeight = dp(context, 48)
            contentDescription = getString(R.string.p10s_term_font_title)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    Haptics.tick(sb)
                    showFont(p.toFloat())
                    // Keyboard / TalkBack adjustments don't "track": save those at once.
                    if (!tracking) saveFont(p.toFloat())
                }
                override fun onStartTrackingTouch(sb: SeekBar) { tracking = true }
                override fun onStopTrackingTouch(sb: SeekBar) { tracking = false; saveFont(sb.progress.toFloat()) }
            })
        }
        stepRow.addView(fontMinus, lp(dp(this, 48), dp(this, 48)))
        stepRow.addView(fontSeek, lp(0, dp(this, 48), 1f))
        stepRow.addView(fontPlus, lp(dp(this, 48), dp(this, 48)))
        fontBox.addView(stepRow, lp(MATCH, WRAP).m(this, -8, 6, 0, 0))
        val pv = Ui.vbox(this)
        previewBox = pv
        Ui.pad(pv, 14, 12, 14, 12)
        preview1 = Ui.monoText(this, getString(R.string.cl_set_font_preview), 13f, R.color.cl_ws_fg)
        preview2 = Ui.monoText(this, getString(R.string.vs_font_preview_out), 13f, R.color.cl_ws_muted)
        showPreviewColours()
        pv.addView(preview1, lp(MATCH, WRAP))
        pv.addView(preview2, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        pv.contentDescription = getString(R.string.vs_font_preview_a11y)
        pv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        Ui.quiet(preview1, preview2)
        fontBox.addView(pv, lp(MATCH, WRAP).m(this, 0, 8, 8, 0))
        c.addView(fontBox, lp(MATCH, WRAP))

        // Key bar → editor sheet.
        c.addView(Ui.divider(this, 16, 0))
        keyBarValue = Controls.value(this, "")
        val kb = row(getString(R.string.cl_set_keybar), getString(R.string.cl_set_keybar_desc), R.drawable.ic_cl_keyboard)
        kb.trail(trailValue(keyBarValue))
        kb.onClick { openKeyBar() }
        c.addView(kb, lp(MATCH, WRAP))

        // Bell.
        c.addView(Ui.divider(this, 16, 0))
        bellSeg = Segmented(this)
        bellSeg.set(listOf(Segmented.Seg(getString(R.string.cl_bell_off)), Segmented.Seg(getString(R.string.cl_bell_haptic))),
            bells.indexOf(stores.settings.get().bell).coerceAtLeast(0))
        bellSeg.contentDescription = getString(R.string.cl_set_bell)
        bellSeg.onSelect = { i ->
            stores.settings.update { it.copy(bell = bells[i]) }
            if (bells[i] == Bell.HAPTIC) Haptics.confirm(bellSeg)
        }
        block(c, getString(R.string.cl_set_bell), bellSeg)

        // Keep screen on (app-core Settings.keepScreenOn; WorkspaceActivity reads it through its settings listener).
        c.addView(Ui.divider(this, 16, 0))
        screenOn = CSwitch(this)
        screenOn.onUserToggle = { _, on -> stores.settings.update { it.copy(keepScreenOn = on) } }
        c.addView(switchRow(getString(R.string.cl_set_screen_on), getString(R.string.vs_screen_on_desc), R.drawable.ic_cl_screen, screenOn), lp(MATCH, WRAP))
    }

    private fun buildConnections() {
        section(R.string.cl_set_connections)
        val c = card()
        keepAliveValue = Controls.value(this, "")
        val ka = row(getString(R.string.cl_set_keepalive), getString(R.string.vs_keepalive_desc), R.drawable.ic_cl_activity)
        ka.trail(trailValue(keepAliveValue))
        ka.onClick { pickKeepAlive() }
        c.addView(ka, lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        tmux = CSwitch(this)
        tmux.onUserToggle = { _, on -> stores.settings.update { it.copy(tmuxDefault = on) } }
        c.addView(switchRow(getString(R.string.cl_set_tmux), getString(R.string.vs_tmux_desc), R.drawable.ic_cl_layers, tmux), lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        confirmExit = CSwitch(this)
        confirmExit.onUserToggle = { _, on -> stores.settings.update { it.copy(confirmOnExit = on) } }
        c.addView(switchRow(getString(R.string.cl_set_confirm_exit), getString(R.string.vs_confirm_exit_desc), R.drawable.ic_cl_power, confirmExit), lp(MATCH, WRAP))
        // 1.1 (lane fwd11, UX10-12 remainder): every host's port forwards in one list.
        c.addView(Ui.divider(this, 16, 0))
        val fw = row(getString(R.string.p4p_fwd_title), getString(R.string.p11f_set_sub_none), R.drawable.ic_p4p_forward)
        fw.trail(Controls.chevron(this))
        fw.onClick { startActivity(com.lulabs.consolu.ui.forwards.ForwardListActivity.intent(this)) }
        c.addView(fw, lp(MATCH, WRAP))
        fwdRow = fw
    }

    /** 1.1 (fwd11): 「已儲存 3 個・已開啟 1 個」 under Port forwards; the plain description while there are none. */
    private fun syncFwdRow() {
        val r = fwdRow ?: return
        val saved = try { stores.hosts.all().sumOf { h -> h.forwards.distinctBy { it.id }.size } } catch (_: RuntimeException) { 0 }
        val on = try { com.lulabs.consolu.ui.port.Backend.sessions(this).forwardCount() } catch (_: RuntimeException) { 0 }
        val sub = if (saved == 0 && on == 0) getString(R.string.p11f_set_sub_none) else getString(R.string.p11f_set_sub_count, saved, on)
        r.sub(sub)
        // fix48b (review-ux-vc45 UX45-12a): spoken with the app's join (", " / 「，」), not the visual 「·」 / 「・」
        r.contentDescription = getString(R.string.p11f_set_a11y,
            com.lulabs.consolu.ui.forwards.ForwardListRules.spokenSub(sub, getString(R.string.cl_a11y_join)))
    }

    /**
     * fix6 / RC4-03: Background connections → Battery. Battery-optimized (the phone's default): "Sessions may drop when
     * the screen is off" (access colour) + the phone maker's path to 「無限制」; exempt: "無限制・可在背景保持連線" (ok
     * colour). The tap opens Consolu's App info page (BatteryGuide.open; no permission needed). Re-read in [sync], so
     * coming back from the system page (onResume) shows the new state at once.
     */
    private fun buildBackground() {
        section(R.string.cl_bat_section)
        val c = card()
        // conn-fix S-BG (gap 9, applied by C03): "Stay connected in the background" above the Battery row. Default on;
        // SessionManager follows ConnPrefs live (its listener), no restart needed.
        val bgPrefs = com.lulabs.consolu.data.ConnPrefs.get(this)
        bgSwitch = CSwitch(this)
        bgSwitch.onUserToggle = { _, on -> bgPrefs.backgroundConnections = on }
        c.addView(switchRow(getString(R.string.cn_set_bg_title), getString(R.string.cn_set_bg_summary), R.drawable.ic_cl_wifi, bgSwitch), lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        batteryRow = row(getString(R.string.cl_bat_title), null, R.drawable.ic_cl_zap)
        batteryHow = Ui.text(this, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.15f) }
        batteryRow.texts.addView(batteryHow, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        batteryRow.trail(Ui.image(this, R.drawable.ic_cl_external, R.color.cl_faint, 18))
        batteryRow.onClick { BatteryGuide.openOrSay(this) }
        c.addView(batteryRow, lp(MATCH, WRAP))
    }

    private fun syncBattery() {
        val optimized = BatteryGuide.optimized(this)
        if (optimized) {
            batteryRow.sub(getString(R.string.cl_bat_state_optimized))
            batteryRow.sub.setTextColor(Ui.color(this, R.color.cl_access))
            batteryHow.text = BatteryGuide.howTo(this)
            batteryHow.visibility = View.VISIBLE
        } else {
            batteryRow.sub(getString(R.string.cl_bat_state_ok, BatteryGuide.unrestrictedLabel(this)))
            batteryRow.sub.setTextColor(Ui.color(this, R.color.cl_ok))
            batteryHow.visibility = View.GONE
        }
    }

    // --------------------------------------------------------------------------------------------- 0.4 Security / Backup
    /**
     * 0.4 ui04-sec (POWER_CONTRACT P-9 / §4): App lock (+ "Set a screen lock…" caption and a button the USER may tap to
     * open the phone's security settings — never opened by itself), Lock after (Immediately / 1 / 5 / 15 min; dimmed while
     * the lock is off), Hide content in Recents (FLAG_SECURE, default off). Turning the lock on or off asks for the
     * fingerprint / screen lock first (AppLock.authenticate): the switch moves at once and moves back if the prompt is
     * cancelled or fails. A phone with no screen lock any more can turn the lock off with the tap alone (nothing to check).
     */
    private fun buildSecurity() {
        section(R.string.p4s_set_security)
        val c = card()
        lockSwitch = CSwitch(this)
        lockSwitch.onUserToggle = { _, on -> toggleLock(on) }
        lockRow = row(getString(R.string.p4s_lock_title), getString(R.string.p4s_lock_desc), R.drawable.ic_cl_lock)
        lockRow.trail(lockSwitch)
        lockCaption = Ui.text(this, null, Type.CAPTION, R.color.cl_access).apply { setLineSpacing(0f, 1.15f); visibility = View.GONE }
        lockRow.texts.addView(lockCaption, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        // CompoundButton.performClick toggles even when disabled: the row only forwards taps to an enabled switch.
        // ux-0.4 N12 (ux04fix): a tap on the unavailable switch repeats why in a snack (the switch is dimmed in syncSecurity).
        lockRow.onClick {
            if (lockSwitch.isEnabled) lockSwitch.performClick()
            else lockCaption.text?.takeIf { it.isNotEmpty() }?.let { why -> Haptics.reject(it); stage.snack(why.toString()) }
        }
        Ui.quiet(lockRow.texts, lockRow.title, lockRow.sub, lockCaption)
        lockRow.leading?.let { Ui.quiet(it) }
        lockRow.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        c.addView(lockRow, lp(MATCH, WRAP))
        // Text inset 16 + 22 + 16 = 54 dp; the text button pads 12 dp itself.
        lockOpen = Controls.textButton(this, getString(R.string.p4s_lock_open_security), R.color.cl_accent_text, Type.BUTTON_SM) {
            openSecuritySettings()
        }
        lockOpen.visibility = View.GONE
        c.addView(lockOpen, lp(WRAP, WRAP).m(this, 42, -6, 16, 6))
        c.addView(Ui.divider(this, 16, 0))
        lockAfterValue = Controls.value(this, "")
        // secfix04 L-3: the excursion grace (LockCore.EXCURSION_GRACE_MS = 3 min) said where the delay is chosen.
        lockAfterRow = row(getString(R.string.p4s_lock_after_title),
            getString(R.string.p4s_lock_after_desc) + "\n" + getString(R.string.p4s_lock_grace_caption), R.drawable.ic_cl_history)
        lockAfterRow.trail(trailValue(lockAfterValue))
        // ux-0.4 N13 (ux04fix): with App lock off the row is dimmed but still answers a tap (it said nothing before), and the
        // 3-minute grace caption only shows once the lock is on (syncSecurity), so the off row is 2 lines, not 5.
        lockAfterRow.onClick {
            if (stores.settings.get().appLock) pickLockAfter()
            else { Haptics.reject(it); stage.snack(getString(R.string.p4s_lock_after_off)) }
        }
        c.addView(lockAfterRow, lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        recentsSwitch = CSwitch(this)
        recentsSwitch.onUserToggle = { _, on -> stores.settings.update { it.copy(hideInRecents = on) } }
        c.addView(switchRow(getString(R.string.p4s_recents_title), getString(R.string.p4s_recents_desc), R.drawable.ic_cl_eyeoff, recentsSwitch),
            lp(MATCH, WRAP))
    }

    private fun toggleLock(on: Boolean) {
        if (lockPrompt != null) { lockSwitch.isChecked = !on; return }
        val mode = AppLock.availability(this)
        if (!on && mode == AppLock.Availability.NO_SCREEN_LOCK) {
            AppLock.turnOff(this); lockChanged(false); return
        }
        if (mode != AppLock.Availability.READY) {
            lockSwitch.setCheckedAnimated(!on); syncSecurity()
            Haptics.reject(lockSwitch)
            stage.snack(getString(R.string.p4s_lock_failed_plain))
            return
        }
        val title = getString(if (on) R.string.p4s_prompt_on_title else R.string.p4s_prompt_off_title)
        // A null return means the prompt couldn't start; its callback has already run with an Error.
        lockPrompt = AppLock.authenticate(this, title, getString(R.string.p4s_prompt_sub)) { r ->
            lockPrompt = null
            if (isDestroyed) return@authenticate
            when (r) {
                AppLock.Outcome.Success -> {
                    if (on) AppLock.turnOn(this) else AppLock.turnOff(this)
                    lockChanged(on)
                }
                AppLock.Outcome.Canceled -> lockSwitch.setCheckedAnimated(!on)
                is AppLock.Outcome.Error -> {
                    lockSwitch.setCheckedAnimated(!on)
                    Haptics.reject(lockSwitch)
                    val m = r.message
                    stage.snack(if (m.isNullOrBlank()) getString(R.string.p4s_lock_failed_plain) else getString(R.string.p4s_lock_failed, m))
                }
            }
            syncSecurity()
        }
    }

    private fun lockChanged(on: Boolean) {
        Haptics.confirm(lockSwitch)
        stage.snack(getString(if (on) R.string.p4s_lock_turned_on else R.string.p4s_lock_turned_off))
        syncSecurity()
    }

    /** The user's own tap on "Open security settings" (P-9: Consolu never opens it by itself). Consolu's own errand. */
    private fun openSecuritySettings() {
        AppLock.beginExcursion()
        val ok = listOf(android.provider.Settings.ACTION_SECURITY_SETTINGS, android.provider.Settings.ACTION_SETTINGS).any { a ->
            try { startActivity(Intent(a)); true } catch (_: Exception) { false }
        }
        if (!ok) AppLock.endExcursion()
    }

    private fun lockAfterLabel(sec: Int, short: Boolean): String = getString(when (Settings.snapLockAfter(sec)) {
        0 -> if (short) R.string.p4s_lock_after_short_0 else R.string.p4s_lock_after_0
        300 -> if (short) R.string.p4s_lock_after_short_300 else R.string.p4s_lock_after_300
        900 -> if (short) R.string.p4s_lock_after_short_900 else R.string.p4s_lock_after_900
        else -> if (short) R.string.p4s_lock_after_short_60 else R.string.p4s_lock_after_60
    })

    private fun pickLockAfter() {
        val cur = Settings.snapLockAfter(stores.settings.get().lockAfterSec)
        val sh = Sheet(stage)
        sh.header(getString(R.string.p4s_lock_after_title), getString(R.string.p4s_lock_after_sheet_body))
        val card = Controls.card(this)
        Settings.LOCK_AFTER_CHOICES.forEachIndexed { i, sec ->
            if (i > 0) card.addView(Ui.divider(this, 52, 0))
            val rr = RadioRow(this, lockAfterLabel(sec, short = false), null)
            rr.checked = sec == cur
            rr.setOnClickListener {
                Haptics.tick(it)
                stores.settings.update { s -> s.copy(lockAfterSec = sec) }
                sh.dismiss()
            }
            card.addView(rr, lp(MATCH, WRAP))
        }
        sh.body.addView(card, Controls.cardLp(this, 0, 16))
        sh.show()
    }

    private fun syncSecurity() {
        val s = stores.settings.get()
        val mode = AppLock.availability(this)
        if (lockPrompt == null && lockSwitch.isChecked != s.appLock) lockSwitch.isChecked = s.appLock
        // Off + no usable prompt = disabled with a caption; on stays usable so it can always be turned off.
        lockSwitch.isEnabled = s.appLock || mode == AppLock.Availability.READY
        val caption = when {
            mode == AppLock.Availability.NO_SCREEN_LOCK -> getString(R.string.p4s_lock_unavailable)
            !s.appLock && mode == AppLock.Availability.UNAVAILABLE -> getString(R.string.p4s_lock_unavailable_hw)
            else -> null
        }
        lockCaption.text = caption
        lockCaption.visibility = if (caption == null) View.GONE else View.VISIBLE
        lockOpen.visibility = if (mode == AppLock.Availability.NO_SCREEN_LOCK) View.VISIBLE else View.GONE
        val title = getString(R.string.p4s_lock_title)
        val desc = getString(R.string.p4s_lock_desc)
        lockSwitch.contentDescription = SettingsText.a11y(getString(R.string.cl_a11y_join), listOf(title, desc, caption))
        lockAfterValue.text = lockAfterLabel(s.lockAfterSec, short = true)
        lockAfterRow.alpha = if (s.appLock) 1f else 0.38f
        lockAfterRow.sub(if (s.appLock) getString(R.string.p4s_lock_after_desc) + "\n" + getString(R.string.p4s_lock_grace_caption)
            else getString(R.string.p4s_lock_after_desc))
        lockSwitch.alpha = if (lockSwitch.isEnabled) 1f else 0.38f // ux-0.4 N12: looks unavailable, not just Off
        if (recentsSwitch.isChecked != s.hideInRecents) recentsSwitch.isChecked = s.hideInRecents
    }

    /** 0.4 ui04-sec (P-8 / §4): Export encrypted backup… and Import backup… ([BackupSheets]). */
    private fun buildBackup() {
        section(R.string.p4s_set_backup)
        val c = card()
        val ex = row(getString(R.string.p4s_export_row), getString(R.string.p4s_export_row_desc), R.drawable.ic_cl_upload)
        ex.trail(Controls.chevron(this))
        ex.onClick { BackupSheets.export(this) }
        c.addView(ex, lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        val im = row(getString(R.string.p4s_import_row), getString(R.string.p4s_import_row_desc), R.drawable.ic_cl_download)
        im.trail(Controls.chevron(this))
        im.onClick { BackupSheets.import(this) }
        c.addView(im, lp(MATCH, WRAP))
        // 1.0 (settings10, NEXT_1.0 "Backup counts"): what this phone holds, before an export and after an import.
        c.addView(Ui.divider(this, 16, 0))
        val counts = Ui.text(this, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f); visibility = View.GONE }
        counts.isFocusable = true
        c.addView(counts, lp(MATCH, WRAP).m(this, 16, 12, 16, 12))
        backupCounts = counts
    }

    /** Re-reads the counts off the main thread (store listener, resume, after an import); the newest request wins. */
    private fun syncBackupCounts() {
        val v = backupCounts ?: return
        val gen = ++countsGen
        com.lulabs.consolu.ui.common.Bg.run({ BackupSheets.phoneCounts(this, stores) }) { r ->
            if (isDestroyed || gen != countsGen) return@run
            val text = r.getOrNull() ?: return@run
            v.text = getString(R.string.p10s_backup_on_phone, text)
            v.visibility = View.VISIBLE
        }
    }

    private fun buildPrivacy() {
        section(R.string.cl_set_privacy)
        val c = card()
        val r = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 14, 14, 16, 14)
        r.addView(Controls.tile(this, R.drawable.ic_cl_shieldcheck, R.color.cl_ok, R.color.cl_ok_soft, 40, 12f, 20), lp(dp(this, 40), dp(this, 40)))
        r.addView(Ui.text(this, getString(R.string.cl_privacy_line), Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.25f) },
            lp(0, WRAP, 1f).m(this, 12, 0, 0, 0))
        r.isFocusable = true
        c.addView(r, lp(MATCH, WRAP))
    }

    private fun buildAbout() {
        section(R.string.cl_set_about)
        val c = card()
        val r = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 14, 14, 16, 14)
        r.addView(Controls.tile(this, R.drawable.ic_cl_terminal, R.color.cl_tile_accent, R.color.cl_tile_term, 44, 14f, 22), lp(dp(this, 44), dp(this, 44)))
        val t = Ui.vbox(this)
        t.addView(Ui.text(this, getString(R.string.app_name), Type.CARD_TITLE), lp(MATCH, WRAP))
        t.addView(Ui.text(this, getString(R.string.cl_about_made), Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
        t.addView(Ui.text(this, getString(R.string.cl_about_version, versionName()), Type.CAPTION, R.color.cl_muted).apply {
            typeface = Ui.mono(this@SettingsActivity)
        }, lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
        r.addView(t, lp(0, WRAP, 1f).m(this, 12, 0, 0, 0))
        r.isFocusable = true
        // 1.0 About polish (settings10): one TalkBack item, joined the zh way 「，」 (the three lines wrap freely at 2.0x).
        r.contentDescription = SettingsText.a11y(getString(R.string.cl_a11y_join),
            listOf(getString(R.string.app_name), getString(R.string.cl_about_made), getString(R.string.cl_about_version, versionName())))
        c.addView(r, lp(MATCH, WRAP))
        c.addView(Ui.divider(this, 16, 0))
        val lic = row(getString(R.string.cl_about_licenses), null, R.drawable.ic_cl_filetext)
        lic.trail(Controls.chevron(this))
        lic.onClick { startActivity(Intent(this, LicensesActivity::class.java)) }
        c.addView(lic, lp(MATCH, WRAP))
        // Connection self-test (lane net's SshSelfTest on this phone's runtime; no network).
        c.addView(Ui.divider(this, 16, 0))
        val st = row(getString(R.string.cl_selftest_title), getString(R.string.cl_selftest_desc), R.drawable.ic_cl_shieldcheck)
        st.trail(Controls.chevron(this))
        st.onClick { SelfTestSheet(this, versionName()).show() }
        c.addView(st, lp(MATCH, WRAP))
        // 0.3 polish03 (conn03 REQUEST b): the last DropLog.CAPACITY connection drops of every host, Copy all.
        c.addView(Ui.divider(this, 16, 0))
        val dg = row(getString(R.string.p3_diag_title), getString(R.string.p3_set_diag_desc), R.drawable.ic_cl_history)
        dg.trail(Controls.chevron(this))
        dg.onClick { DiagnosticsSheet(this, versionName()).show() }
        c.addView(dg, lp(MATCH, WRAP))
    }

    private fun trailValue(v: TextView): LinearLayout = Ui.hbox(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(v, lp(WRAP, WRAP).m(this@SettingsActivity, 0, 0, 4, 0))
        addView(Controls.chevron(this@SettingsActivity), lp(dp(this@SettingsActivity, 18), dp(this@SettingsActivity, 18)))
        // Long values must not push the row title out: the value gets at most ~40% of the row.
        v.maxWidth = (resources.displayMetrics.widthPixels * 0.36f).toInt()
    }

    /**
     * "0.1.0 (2)": versionName + versionCode (ux-fix NIT-02: release candidates share a versionName, so About and the
     * self-test report show the build number too).
     */
    private fun versionName(): String = try {
        val info = if (Build.VERSION.SDK_INT >= 33) packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") packageManager.getPackageInfo(packageName, 0)
        val name = info.versionName ?: getString(R.string.vs_version_unknown)
        "$name (${info.longVersionCode})"
    } catch (_: Exception) { getString(R.string.vs_version_unknown) }

    // --------------------------------------------------------------------------------------------- state
    /** Pull every control from the stores (on start, resume and any settings change, e.g. pinch-zoom in a terminal). */
    private fun sync() {
        val s = stores.settings.get()
        themes.indexOf(s.theme).takeIf { it >= 0 && it != themeSeg.selected }?.let { themeSeg.select(it) }
        bells.indexOf(s.bell).takeIf { it >= 0 && it != bellSeg.selected }?.let { bellSeg.select(it) }
        TermColourMode.index(TermColoursPrefs.get(this)).takeIf { it != colourSeg.selected }?.let { colourSeg.select(it); showPreviewColours() }
        if (!tracking) {
            fontSeek.progress = Math.round(s.terminalFontSizeSp)
            showFont(s.terminalFontSizeSp)
        }
        keyBarValue.text = KeyBarEditor.summary(this, s.keyBarLayout)
        languageRow?.sub(languageLabel(LanguagePrefs.current(this)))
        textSizeRow?.sub(textSizeLabel(TextSizePrefs.get(this)))
        syncBackupCounts()
        keepAliveValue.text = keepAliveLabel(s.keepAliveSecDefault)
        if (screenOn.isChecked != s.keepScreenOn) screenOn.isChecked = s.keepScreenOn
        if (tmux.isChecked != s.tmuxDefault) tmux.isChecked = s.tmuxDefault
        if (confirmExit.isChecked != s.confirmOnExit) confirmExit.isChecked = s.confirmOnExit
        com.lulabs.consolu.data.ConnPrefs.get(this).backgroundConnections.let { if (bgSwitch.isChecked != it) bgSwitch.isChecked = it }
        syncBattery()
        syncSecurity()
        keyBarSheet?.sync()
    }

    /**
     * term-polish: the preview in the terminal colours Colors resolves to (dark: cl_ws_bg / ws_fg / ws_muted; light:
     * term_light_ws_bg / fg / muted with a cl_line edge so it still reads as a box on a white card).
     */
    private fun showPreviewColours() {
        val dark = TermColourMode.isDark(TermColoursPrefs.get(this), Ui.isNight(this))
        previewBox.background = if (dark) Ui.round(this, Ui.color(this, R.color.cl_ws_bg), 14f)
            else Ui.round(this, Ui.color(this, R.color.term_light_ws_bg), 14f, Ui.color(this, R.color.cl_line))
        preview1.setTextColor(Ui.color(this, if (dark) R.color.cl_ws_fg else R.color.term_light_fg))
        preview2.setTextColor(Ui.color(this, if (dark) R.color.cl_ws_muted else R.color.term_light_muted))
    }

    private fun showFont(sp: Float) {
        val n = Math.round(sp)
        val label = getString(R.string.cl_set_font_value, n)
        fontValue.text = label
        fontSeek.stateDescription = label
        // 1.0 (term10's request): the terminal applies its font as dp (density only, not Text size / system scale),
        // so the preview does too — it shows what the terminal shows at Text size Large / Largest.
        preview1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, n.toFloat())
        preview2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, n.toFloat())
        fontMinus.isEnabled = n > Settings.FONT_MIN_SP; fontMinus.alpha = if (fontMinus.isEnabled) 1f else 0.38f
        fontPlus.isEnabled = n < Settings.FONT_MAX_SP; fontPlus.alpha = if (fontPlus.isEnabled) 1f else 0.38f
    }

    private fun saveFont(sp: Float) {
        val v = sp.coerceIn(Settings.FONT_MIN_SP, Settings.FONT_MAX_SP)
        stores.settings.update { it.copy(terminalFontSizeSp = v) }
    }

    private fun step(d: Int) {
        val n = (Math.round(stores.settings.get().terminalFontSizeSp) + d).coerceIn(Settings.FONT_MIN_SP.toInt(), Settings.FONT_MAX_SP.toInt())
        fontSeek.progress = n
        showFont(n.toFloat())
        saveFont(n.toFloat())
        Haptics.tick(fontSeek)
        VaultUi.announce(fontSeek, getString(R.string.cl_set_font_value, n))
    }

    private fun keepAliveLabel(sec: Int): String =
        if (sec <= 0) getString(R.string.cl_keepalive_off) else getString(R.string.cl_keepalive_every, sec)

    private fun pickKeepAlive() {
        val cur = stores.settings.get().keepAliveSecDefault
        val options = (KEEPALIVE_CHOICES + cur).distinct().sorted()
        val sh = Sheet(stage)
        sh.header(getString(R.string.cl_keepalive_sheet_title), getString(R.string.vs_keepalive_sheet_body))
        val card = Controls.card(this)
        options.forEachIndexed { i, sec ->
            if (i > 0) card.addView(Ui.divider(this, 52, 0))
            val desc = when (sec) { 0 -> getString(R.string.vs_keepalive_off_desc); 30 -> getString(R.string.vs_keepalive_recommended); else -> null }
            val rr = RadioRow(this, keepAliveLabel(sec), desc)
            rr.checked = sec == cur
            rr.setOnClickListener {
                Haptics.tick(it)
                stores.settings.update { s -> s.copy(keepAliveSecDefault = sec) }
                sh.dismiss()
            }
            card.addView(rr, lp(MATCH, WRAP))
        }
        sh.body.addView(card, Controls.cardLp(this, 0, 16))
        sh.show()
    }

    private fun openKeyBar() {
        val e = KeyBarEditor(this)
        keyBarSheet = e
        e.onCompactChanged = { keyBarValue.text = KeyBarEditor.summary(this, stores.settings.get().keyBarLayout) }
        e.onDismiss = { if (keyBarSheet === e) keyBarSheet = null }
        e.show()
    }

    companion object {
        private const val KEY_SCROLL = "vs_settings_scroll"
        private val KEEPALIVE_CHOICES = listOf(0, 15, 30, 60, 120)
    }
}
