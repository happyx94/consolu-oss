package com.lulabs.consolu.ui.lock

import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings as SystemSettings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * The lock screen (0.4 P-9, lane ui04-sec). Not exported; started only by [AppLock.showLockScreen] from a gated screen's
 * onResume (REORDER_TO_FRONT: one instance per task). FLAG_SECURE always (AppLock.applyWindowFlags), an opaque cl_bg
 * window with nothing of the app behind it: the app mark, "Consolu is locked", a calm line that sessions keep running,
 * and the Unlock button (thumb reach) that raises the system prompt. The prompt rises by itself once per arrival; Cancel
 * keeps the screen (Unlock raises it again). Back / Esc send the whole task to the background — they never finish this
 * screen, so they can't reveal the one under it. Only a successful prompt (or, on a phone that no longer has any screen
 * lock, the user's own "Turn off App lock and open") finishes it.
 */
class LockActivity : BaseActivity() {
    override val isLockScreen: Boolean = true

    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var status: TextView
    private lateinit var unlock: TextView
    private lateinit var turnOff: TextView
    private lateinit var secondary: TextView
    private var cancel: CancellationSignal? = null
    /** The prompt already rose by itself since this screen last came to the front. */
    private var autoPrompted = false
    private var resumedNow = false
    private var mode = AppLock.Availability.READY
    private lateinit var back: BackHandle

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        build()
        // Back / predictive back / Esc (BaseActivity → Back stack): to the background, never "finish and show what's under".
        back = BackHandle(this, { leave() })
        back.enable()
    }

    private fun build() {
        val root = Ui.vbox(this)
        root.setBackgroundColor(Ui.color(this, R.color.cl_bg))
        Ui.padForInsets(root, top = true, bottom = true)
        val centre = Ui.vbox(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        Ui.pad(centre, 28, 0, 28, 0)

        // App mark: the launcher icon itself (adaptive, the same one the home screen shows), with a small lock badge.
        val mark = android.widget.FrameLayout(this)
        val icon = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher_round)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        mark.addView(icon, Ui.flp(dp(this, 88), dp(this, 88), Gravity.CENTER))
        val badge = Controls.tile(this, R.drawable.ic_cl_lock, R.color.cl_on_accent, R.color.cl_accent, 30, 15f, 16)
        Ui.quiet(badge)
        mark.addView(badge, Ui.flp(dp(this, 30), dp(this, 30), Gravity.BOTTOM or Gravity.END))
        Ui.quiet(mark)
        centre.addView(mark, lp(dp(this, 96), dp(this, 96)))

        title = Ui.text(this, getString(R.string.p4s_locked_title), Type.HEADLINE).apply {
            gravity = Gravity.CENTER; isAccessibilityHeading = true
        }
        centre.addView(title, lp(MATCH, WRAP).m(this, 0, 22, 0, 0))
        body = Ui.text(this, getString(R.string.p4s_locked_sub), Type.BODY, R.color.cl_muted).apply {
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f)
        }
        centre.addView(body, lp(MATCH, WRAP).m(this, 0, 8, 0, 0))
        status = Ui.text(this, null, Type.BODY_SM, R.color.cl_err).apply {
            gravity = Gravity.CENTER; visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        centre.addView(status, lp(MATCH, WRAP).m(this, 0, 14, 0, 0))

        // 1.0 P-1 (settings10): the mark + title + body scroll when they don't fit (Text size Largest = 2.0x on a 360 dp
        // phone in landscape) instead of pushing the buttons off screen; with room to spare they sit where they always
        // did (fillViewport + the same 1 : 1.2 spacers), and the buttons stay pinned at the bottom.
        val scroll = android.widget.ScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val holder = Ui.vbox(this)
        holder.addView(Ui.space(this, 0, 0), lp(MATCH, 0, 1f))
        holder.addView(centre, lp(MATCH, WRAP).m(this, 0, 12, 0, 12))
        holder.addView(Ui.space(this, 0, 0), lp(MATCH, 0, 1.2f))
        scroll.addView(holder, android.view.ViewGroup.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))

        // Actions at the bottom, where the thumb is (393 dp: 24 dp side margins, full width).
        // ux-0.4 N8: the fingerprint icon only when a strong biometric is enrolled; otherwise a neutral unlock icon.
        unlock = Controls.primary(this, getString(R.string.p4s_unlock),
            if (AppLock.hasStrongBiometric(this)) R.drawable.ic_cl_fingerprint else R.drawable.ic_cl_unlock) { onUnlockTap() }
        root.addView(unlock, lp(MATCH, WRAP).m(this, 24, 0, 24, 6))
        turnOff = Controls.primary(this, getString(R.string.p4s_locked_turn_off_open), R.drawable.ic_cl_unlock) { onTurnOffTap() }
        turnOff.visibility = View.GONE
        root.addView(turnOff, lp(MATCH, WRAP).m(this, 24, 0, 24, 6))
        secondary = Controls.textButton(this, getString(R.string.p4s_lock_open_security), R.color.cl_accent_text, Type.BUTTON_SM) {
            openSecuritySettings()
        }.apply { gravity = Gravity.CENTER; minHeight = dp(this@LockActivity, 48); visibility = View.GONE }
        root.addView(secondary, lp(MATCH, WRAP).m(this, 24, 0, 24, 10))
        stage.setContent(root)
        // TalkBack announces the window by its title.
        setTitle(R.string.p4s_locked_title)
    }

    override fun onStart() {
        super.onStart()
        // A new arrival (back from Home / Recents / the notification): the prompt may rise by itself again — unless one
        // is still in flight (the PIN screen of the last one stopped us; its answer is on its way).
        if (cancel == null) autoPrompted = false
    }

    override fun onResume() {
        super.onResume()
        resumedNow = true
        if (!AppLock.gated) { done(); return }
        refreshMode()
        if (hasWindowFocus()) maybeAutoPrompt()
    }

    override fun onPause() { resumedNow = false; super.onPause() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && resumedNow) maybeAutoPrompt()
    }

    override fun onDestroy() {
        cancel?.cancel(); cancel = null
        back.disable()
        super.onDestroy()
    }

    /** API 31/32 Back and anything that calls it directly: the same as the gesture. */
    @Deprecated("API 31/32 only; 33+ uses OnBackInvokedCallback (ui/kit/Back.kt)")
    override fun onBackPressed() { leave() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) { leave(); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun leave() { moveTaskToBack(true) }

    private fun refreshMode() {
        mode = AppLock.availability(this)
        val noLock = mode == AppLock.Availability.NO_SCREEN_LOCK
        // No PIN / pattern / password on the phone any more (removing one needs the old one), so there is nothing left to
        // check against: say so plainly and let the user switch the lock off — their tap, never automatic — or set a
        // screen lock in the system settings (opened only by their tap).
        body.text = getString(if (noLock) R.string.p4s_locked_no_screen_lock else R.string.p4s_locked_sub)
        unlock.visibility = if (noLock) View.GONE else View.VISIBLE
        turnOff.visibility = if (noLock) View.VISIBLE else View.GONE
        secondary.visibility = if (noLock) View.VISIBLE else View.GONE
        when (mode) {
            AppLock.Availability.READY -> {}
            AppLock.Availability.NO_SCREEN_LOCK -> showStatus(null)
            AppLock.Availability.UNAVAILABLE -> showStatus(getString(R.string.p4s_locked_unavailable))
        }
    }

    private fun maybeAutoPrompt() {
        if (autoPrompted || cancel != null || mode != AppLock.Availability.READY || isFinishing) return
        autoPrompted = true
        prompt()
    }

    private fun onUnlockTap() {
        mode = AppLock.availability(this)
        if (mode == AppLock.Availability.NO_SCREEN_LOCK) { refreshMode(); return }
        autoPrompted = true
        prompt()
    }

    /** Only offered while the phone has no screen lock at all; re-checked at the tap. */
    private fun onTurnOffTap() {
        if (AppLock.availability(this) != AppLock.Availability.NO_SCREEN_LOCK) { refreshMode(); return }
        AppLock.turnOff(this)
        Haptics.confirm(turnOff)
        done()
    }

    private fun prompt() {
        if (cancel != null) return
        showStatus(null)
        cancel = AppLock.authenticate(this, getString(R.string.p4s_prompt_unlock_title), getString(R.string.p4s_prompt_sub)) { r ->
            cancel = null
            when (r) {
                AppLock.Outcome.Success -> { AppLock.unlocked(); Haptics.confirm(unlock); done() }
                AppLock.Outcome.Canceled -> showStatus(null)
                is AppLock.Outcome.Error -> {
                    showStatus(r.message?.toString()?.takeIf { it.isNotBlank() }?.let { getString(R.string.p4s_locked_error, it) }
                        ?: getString(R.string.p4s_locked_unavailable))
                    Haptics.reject(unlock)
                }
            }
        }
    }

    private fun showStatus(s: CharSequence?) {
        status.text = s
        status.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    /** The user's own tap on a phone without a screen lock: the system's lock-screen settings (never opened by itself). */
    private fun openSecuritySettings() {
        AppLock.beginExcursion()
        val ok = listOf(SystemSettings.ACTION_SECURITY_SETTINGS, SystemSettings.ACTION_SETTINGS).any { a ->
            try { startActivity(Intent(a)); true } catch (_: Exception) { false }
        }
        if (!ok) AppLock.endExcursion()
    }

    /** Unlocked (or the lock is off): the screen underneath resumes, lifts its veil and shows itself. */
    private fun done() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
    }
}
