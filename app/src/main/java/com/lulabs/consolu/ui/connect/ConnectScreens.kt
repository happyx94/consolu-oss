package com.lulabs.consolu.ui.connect

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FullScreen
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend

/**
 * In-app Cloudflare Access sign-in (fallback when no browser can run the token-transfer login): loads
 * https://<hostname>/ in a WebView and reads the CF_Authorization cookie through CookieManager (net's AccessCookie
 * contract). No JS bridge, no file access, https only; WebView cookies are cleared once the token is read.
 */
class CfWebLogin(
    private val act: Activity, stage: Stage, private val hostname: String,
    private val onToken: (CharArray) -> Unit, private val onCancel: () -> Unit,
) {
    private val screen = FullScreen(stage)
    private var web: WebView? = null
    private var done = false
    /**
     * 1.2 int12 (host12 R-1): the URL / cookie host is the IDN ASCII form; the titles keep what the user typed.
     * 1.2 fix52 (sec-vc47 MUST-1): null = the name can't be converted safely → [show] cancels without loading anything.
     */
    private val wireHost: String? = com.lulabs.consolu.core.cf.AccessHost.asciiOrNull(hostname)

    @SuppressLint("SetJavaScriptEnabled")
    fun show() {
        if (wireHost == null) { onCancel(); return }
        val bar = AppBar(act)
            .nav(R.drawable.ic_cl_x, act.getString(R.string.cl_cancel)) { screen.dismiss() }
            .title(act.getString(R.string.cl_cf_web_title), act.getString(R.string.cl_cf_web_sub, hostname))
        screen.panel.addView(bar, lp(MATCH, WRAP))
        val progress = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.color(act, R.color.cl_accent))
            indeterminateTintList = progressTintList
        }
        screen.panel.addView(progress, lp(MATCH, dp(act, 3)))
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val w = WebView(act)
        web = w
        cm.setAcceptThirdPartyCookies(w, true)
        w.settings.javaScriptEnabled = true // Access + identity-provider login pages need JS
        w.settings.domStorageEnabled = true
        w.settings.allowFileAccess = false
        w.settings.allowContentAccess = false
        w.settings.setSupportMultipleWindows(false)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https"
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { progress.visibility = View.VISIBLE }
            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.INVISIBLE
                check()
            }
        }
        screen.panel.addView(w, lp(MATCH, 0, 1f))
        screen.title(act.getString(R.string.cl_cf_web_sub, hostname))
        screen.onDismiss = {
            web?.let { it.stopLoading(); it.destroy() }
            web = null
            // Security review NIT-12: a cancelled / dismissed sign-in must not leave team or identity-provider session
            // cookies in the app's WebView store either (the success path clears them in check()).
            CookieManager.getInstance().let { c -> c.removeAllCookies(null); c.flush() }
            if (!done) onCancel()
        }
        screen.show()
        w.loadUrl("https://$wireHost/")
    }

    private fun check() {
        if (done) return
        val host = wireHost ?: return
        val cm = CookieManager.getInstance()
        val header = cm.getCookie("https://$host") ?: return
        val token = header.split(';').map { it.trim() }.firstOrNull { it.startsWith("CF_Authorization=") }
            ?.substringAfter('=')?.trim()?.takeIf { it.count { c -> c == '.' } == 2 } ?: return
        done = true
        val chars = token.toCharArray()
        cm.removeAllCookies(null); cm.flush()
        onToken(chars)
        chars.fill('\u0000')
        screen.dismiss()
    }
}

/**
 * CHANGED host key: full-screen hard stop (DESIGN §3, mock language of 07-review): what happened, that nothing was
 * sent, trusted vs presented fingerprint. The safe action (Go back) is the big one; replacing the key sits behind a
 * second, deliberate confirm with a "I checked" box.
 */
class HostKeyChangedScreen(
    private val act: Activity, private val stage: Stage, private val flow: ConnectFlow,
    private val s: SessionInfo, private val onClose: () -> Unit,
) {
    private val screen = FullScreen(stage)

    fun show() {
        // 0.4 (net04, P-5): a jump host's changed key names the hop and is compared / replaced under the hop's id.
        val host = s.hop?.host ?: s.host
        val knownId = flow.knownHostIdFor(s)
        val known: KnownHost? = Backend.stores(act).knownHosts.get(knownId)
        val presentedFp = s.serverInfo[ConnectFlow.SI_PRESENTED_FP]
        val presentedType = s.serverInfo[ConnectFlow.SI_PRESENTED_TYPE] ?: known?.keyType
        screen.title(act.getString(R.string.cl_hk_changed_title))
        val bar = AppBar(act).nav(R.drawable.ic_cl_x, act.getString(R.string.cl_hk_go_back)) { screen.dismiss() }
        screen.panel.addView(bar, lp(MATCH, WRAP))

        val scroll = ScrollView(act)
        val col = Ui.vbox(act)
        Ui.pad(col, 20, 4, 20, 16)
        col.addView(Controls.tile(act, R.drawable.ic_cl_alert, R.color.cl_err, R.color.cl_err_soft, 56, 18f, 28), lp(dp(act, 56), dp(act, 56)))
        col.addView(Ui.text(act, act.getString(R.string.cl_hk_changed_title), Type.DISPLAY).apply { isAccessibilityHeading = true },
            lp(MATCH, WRAP).m(act, 0, 16, 0, 0))
        col.addView(Ui.text(act, act.getString(R.string.cl_hk_changed_body, host.displayName), Type.BODY, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
        s.hop?.let { hop ->
            col.addView(Ui.text(act, HopText.prompt(act, hop, s.host.displayName), Type.CAPTION, R.color.cl_muted),
                lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        }

        val safe = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        safe.background = Ui.round(act, Ui.color(act, R.color.cl_ok_soft), 14f)
        Ui.pad(safe, 14, 12, 14, 12)
        safe.addView(Ui.image(act, R.drawable.ic_cl_shield, R.color.cl_ok, 20))
        safe.addView(Ui.text(act, act.getString(R.string.cl_hk_changed_safe), Type.BODY_SM, R.color.cl_ok), lp(0, WRAP, 1f).m(act, 10, 0, 0, 0))
        col.addView(safe, lp(MATCH, WRAP).m(act, 0, 16, 0, 0))

        if (known != null) {
            col.addView(flow.fingerprintBox(act.getString(R.string.cl_hk_old, Fmt.hostKeyTypeLabel(known.keyType)), known.fingerprint, R.color.cl_surface2),
                lp(MATCH, WRAP).m(act, 0, 16, 0, 0))
            col.addView(Ui.text(act, act.getString(R.string.cl_hk_first_seen, Fmt.date(act, known.firstSeen)), Type.CAPTION, R.color.cl_muted),
                lp(MATCH, WRAP).m(act, 4, 6, 0, 0))
        }
        val newBox = flow.fingerprintBox(act.getString(R.string.cl_hk_new, Fmt.hostKeyTypeLabel(presentedType)),
            presentedFp ?: act.getString(R.string.cl_hk_new_unknown), R.color.cl_err_soft, R.color.cl_err)
        col.addView(newBox, lp(MATCH, WRAP).m(act, 0, 12, 0, 0))
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        screen.panel.addView(scroll, lp(MATCH, 0, 1f))

        val foot = Ui.vbox(act)
        Ui.pad(foot, 20, 8, 20, 12)
        foot.addView(Controls.primary(act, act.getString(R.string.cl_hk_go_back)) { screen.dismiss() }, lp(MATCH, WRAP))
        foot.addView(Controls.textButton(act, act.getString(R.string.cl_hk_replace), R.color.cl_err) { confirmReplace(presentedFp) },
            lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        screen.panel.addView(foot, lp(MATCH, WRAP))
        screen.onDismiss = { onClose() }
        screen.show()
        Haptics.reject(screen)
    }

    private fun confirmReplace(presentedFp: String?) {
        val d = CDialog(stage).title(act.getString(R.string.cl_hk_confirm_title)).message(act.getString(R.string.cl_hk_confirm_body))
        var box: CheckBox? = null
        var hint: TextView? = null
        if (presentedFp != null) {
            box = CheckBox(act).apply {
                text = act.getString(R.string.cl_hk_check_box)
                setTextColor(Ui.color(act, R.color.cl_text))
                textSize = 14.5f
                minHeight = dp(act, 48)
                buttonTintList = android.content.res.ColorStateList.valueOf(Ui.color(act, R.color.cl_accent_text))
            }
            d.custom.addView(box, lp(MATCH, WRAP).m(act, 0, 8, 0, 0))
            // UX review N9: say why "Replace and connect" is dimmed (helper hides once the box is ticked).
            hint = Ui.text(act, act.getString(R.string.cl_hk_check_hint), Type.CAPTION, R.color.cl_muted)
            d.custom.addView(hint, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        }
        d.action(act.getString(R.string.cl_cancel))
        val yes = d.action(act.getString(R.string.cl_hk_confirm_yes), primary = true, destructive = true) {
            val sm = Backend.sessions(act)
            Backend.stores(act).knownHosts.forget(flow.knownHostIdFor(s))
            if (presentedFp != null) flow.approvedKeys[s.id] = presentedFp
            sm.retry(s.id)
            screen.dismiss()
        }
        if (box != null) {
            yes.isEnabled = false; yes.alpha = DISABLED_ALPHA
            box.setOnCheckedChangeListener { _, on ->
                yes.isEnabled = on; yes.alpha = if (on) 1f else DISABLED_ALPHA
                hint?.visibility = if (on) View.GONE else View.VISIBLE
            }
        }
        d.show()
    }
}

/** UX review N9: disabled-but-visible "Replace and connect" (was 0.45, too faint to read). */
private const val DISABLED_ALPHA = 0.6f
