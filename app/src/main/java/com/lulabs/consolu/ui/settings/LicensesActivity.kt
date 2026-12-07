package com.lulabs.consolu.ui.settings

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.vault.MaxWidthColumn
import java.util.concurrent.Executors
import com.lulabs.consolu.ui.common.Fmt

/**
 * Open-source licenses (Settings → About). Renders every file in assets/licenses/ (bundled by the build: the
 * terminal engine's Apache-2.0 + NOTICE, JetBrains Mono's OFL, the SSH stack's licences) as expandable cards with the
 * full text in mono. Files are read off the main thread; an empty or missing folder shows `cl_licenses_missing`.
 */
class LicensesActivity : BaseActivity() {
    private class Doc(val file: String, val title: String, val text: String)

    private val col by lazy { MaxWidthColumn(this) }
    private val list by lazy { Ui.vbox(this) }
    private val expanded = HashSet<String>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var docs: List<Doc> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(KEY_OPEN)?.let { expanded.addAll(it) }
        val root = Ui.vbox(this)
        val bar = AppBar(this).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
            .title(getString(R.string.cl_licenses_title))
        Ui.padForInsets(bar, top = true, bottom = false)
        root.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        col.addView(Ui.text(this, getString(R.string.vs_licenses_intro), Type.BODY_SM, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(MATCH, WRAP).m(this, 22, 4, 22, 12))
        col.addView(list, lp(MATCH, WRAP))
        col.addView(Ui.space(this, 0, 16))
        scroll.addView(col, MaxWidthColumn.lpInScroll())
        Ui.padForInsets(col, top = false, bottom = true)
        root.addView(scroll, lp(MATCH, 0, 1f))
        stage.setContent(root)

        val wait = FrameLayout(this)
        wait.addView(spinner(this, 28), Ui.flp(dp(this, 28), dp(this, 28), Gravity.CENTER))
        list.addView(wait, lp(MATCH, dp(this, 120)))
        io.execute {
            val loaded = load()
            main.post { if (!isDestroyed) { docs = loaded; render() } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_OPEN, ArrayList(expanded))
    }

    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun load(): List<Doc> = try {
        val names = assets.list(DIR)?.filter { !it.startsWith(".") }?.sortedWith(compareBy<String>({ order(it) }, { it.lowercase() })) ?: emptyList()
        names.mapNotNull { n ->
            try {
                val text = assets.open("$DIR/$n").use { it.readBytes() }.toString(Charsets.UTF_8).replace("\r\n", "\n").trimEnd()
                if (text.isBlank()) null else Doc(n, titleOf(n, text), text)
            } catch (_: Exception) { null }
        }
    } catch (_: Exception) { emptyList() }

    /** Licence files before NOTICE files of the same component, otherwise alphabetical. */
    private fun order(n: String): Int = if (n.contains("NOTICE", ignoreCase = true)) 1 else 0

    /** "Termux-terminal-Apache-2.0.txt" → "Termux terminal · Apache 2.0" (file names are the component's own names). */
    private fun titleOf(n: String, text: String): String {
        val base = n.substringBeforeLast('.')
        // 0.3: the sealed editor's bundle (29 packages: 28 MIT + smol-toml BSD-3), written by tools/editor_build.sh.
        if (base.equals("editor-LICENSES", ignoreCase = true))
            return getString(R.string.vs_license_title, getString(R.string.vs_license_editor), getString(R.string.vs_license_editor_kinds))
        val m = Regex("^(.*?)-(Apache-[\\d.]+|OFL|MIT|BSD[\\w.-]*|LICENSE|NOTICE)$", RegexOption.IGNORE_CASE).find(base)
        if (m != null) {
            val comp = m.groupValues[1].replace('-', ' ').replace('_', ' ').trim()
            // 1.0 (settings10): "JSch · LICENSE" → "JSch · BSD", read from the text itself (SettingsText.licenceKind).
            val kind = SettingsText.licenceKind(m.groupValues[2].replace('-', ' ').trim(), text)
            if (comp.isNotEmpty()) return getString(R.string.vs_license_title, comp, kind)
        }
        return base.replace('-', ' ').replace('_', ' ')
    }

    private fun render() {
        list.removeAllViews()
        if (docs.isEmpty()) {
            val es = EmptyState(this).set(R.drawable.ic_cl_filetext, getString(R.string.cl_licenses_missing), null,
                R.color.cl_muted, R.color.cl_surface2)
            val wrap = FrameLayout(this); wrap.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL)) // BUG-01: MATCH (see HostsTab.firstRun)
            list.addView(wrap, lp(MATCH, WRAP).m(this, 0, 12, 0, 0))
            return
        }
        list.addView(Controls.section(this, Fmt.plural(this@LicensesActivity, R.plurals.vs_licenses_count, docs.size, docs.size)), lp(MATCH, WRAP))
        for (d in docs) list.addView(card(d), Controls.cardLp(this))
    }

    private fun card(d: Doc): View {
        val card = Controls.card(this)
        val head = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(head, 14, 12, 12, 12)
        head.minimumHeight = dp(this, 64)
        head.addView(Controls.tile(this, R.drawable.ic_cl_filetext, R.color.cl_muted, R.color.cl_surface2, 40, 12f, 20), lp(dp(this, 40), dp(this, 40)))
        val t = Ui.vbox(this)
        // 1.0 P-1 (settings10): the title wraps freely (maxLines = 2 without an ellipsis clipped "Editor (CodeMirror and
        // parsers) · MIT, BSD 3-Clause" at 2.0x / 360 dp); the file name stays one ellipsized line (the title says it all).
        t.addView(Ui.text(this, d.title, Type.CARD_TITLE), lp(MATCH, WRAP))
        t.addView(Ui.oneLine(Ui.monoText(this, d.file, 12f, R.color.cl_muted)), lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
        head.addView(t, lp(0, WRAP, 1f).m(this, 12, 0, 8, 0))
        val chev = Ui.image(this, R.drawable.ic_cl_chevd, R.color.cl_muted, 20)
        head.addView(chev, lp(dp(this, 20), dp(this, 20)))
        card.addView(head, lp(MATCH, WRAP))

        val body: TextView = Ui.monoText(this, d.text, 11.5f, R.color.cl_text).apply {
            setLineSpacing(0f, 1.3f)
            setTextIsSelectable(true)
        }
        val bodyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyBox.addView(Ui.divider(this), lp(MATCH, Math.max(1, dp(this, 1f))))
        bodyBox.addView(body, lp(MATCH, WRAP).m(this, 16, 12, 16, 16))
        card.addView(bodyBox, lp(MATCH, WRAP))

        fun apply(open: Boolean) {
            bodyBox.visibility = if (open) View.VISIBLE else View.GONE
            chev.rotation = if (open) 180f else 0f
        }
        apply(d.file in expanded)
        head.background = Ui.ripple(this, null, 0f, neutral = true)
        head.isClickable = true; head.isFocusable = true
        head.contentDescription = d.title
        head.setOnClickListener {
            val open = d.file !in expanded
            if (open) expanded.add(d.file) else expanded.remove(d.file)
            Haptics.tick(it)
            apply(open)
        }
        head.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val open = d.file in expanded
                info.addAction(if (open) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
                info.stateDescription = getString(if (open) R.string.vs_expanded else R.string.vs_collapsed)
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) { host.performClick(); return true }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        return card
    }

    companion object {
        private const val DIR = "licenses"
        private const val KEY_OPEN = "vs_licenses_open"
    }
}
