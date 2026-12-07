package com.lulabs.consolu.ui.kit

import android.animation.TimeInterpolator
import android.os.Build
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView

/** Consolu type scale. Weights: the platform sans resolves 600/700 natively. */
object Type {
    class Style(val sp: Float, val weight: Int, val letterSpacingEm: Float = 0f, val caps: Boolean = false, val lineMult: Float = 1f)

    /** "Hosts" big header (31px/700, -0.4px). */
    val DISPLAY = Style(31f, 700, -0.013f)
    /** Sheet / dialog / screen titles. */
    val HEADLINE = Style(21f, 700, -0.005f)
    /** App-bar title (17px/650). */
    val TITLE = Style(17f, 600)
    /** Host name, row title (15.5px/650). */
    val CARD_TITLE = Style(15.5f, 600)
    /** Radio / row title (14.5px/600). */
    val ROW_TITLE = Style(14.5f, 600)
    /** Body copy: line height 1.33 (mock body 1.35; ux-fix N1, zh-TW readability). */
    val BODY = Style(15f, 400, lineMult = 1.33f)
    val BODY_SM = Style(13.5f, 400, lineMult = 1.15f)
    val CAPTION = Style(12.5f, 400, lineMult = 1.1f)
    /** Field label above a value (12px). */
    val LABEL = Style(12f, 400)
    /** Section header ("OPEN NOW", 13px/650 uppercase +.3px). */
    val SECTION = Style(13f, 600, 0.023f, caps = true)
    val BADGE = Style(11.5f, 600, 0.008f)
    val CHIP = Style(13.5f, 500)
    val BUTTON = Style(15.5f, 700)
    val BUTTON_SM = Style(13f, 700)
    val NAV = Style(12f, 500)

    fun apply(tv: TextView, s: Style) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.sp)
        tv.typeface = Ui.font(s.weight)
        if (s.letterSpacingEm != 0f) tv.letterSpacing = s.letterSpacingEm
        tv.isAllCaps = s.caps
        if (s.lineMult != 1f) tv.setLineSpacing(0f, s.lineMult)
    }
}

/** Motion: short, interruptible (every animation goes through ViewPropertyAnimator / ValueAnimator and is cancelled
 *  before a new one starts). Durations follow Material's standard set, trimmed for a snappy feel. */
object Motion {
    const val FAST = 120L
    const val STD = 200L
    const val EMPH = 280L
    /** Standard easing (decelerate-ish). */
    val standard: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    /** Entering elements. */
    val decel: TimeInterpolator = PathInterpolator(0f, 0f, 0f, 1f)
    /** Leaving elements. */
    val accel: TimeInterpolator = PathInterpolator(0.3f, 0f, 1f, 1f)

    /** System "remove animations" honoured: true when the user turned animations off. */
    fun reduced(v: View): Boolean = android.provider.Settings.Global.getFloat(
        v.context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

/** Haptics: all through performHapticFeedback, so the system "Touch feedback" setting is respected. */
object Haptics {
    fun toggle(v: View, on: Boolean) {
        val c = if (Build.VERSION.SDK_INT >= 34) {
            if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        } else if (on) HapticFeedbackConstants.CLOCK_TICK else HapticFeedbackConstants.KEYBOARD_TAP
        v.performHapticFeedback(c)
    }
    fun tick(v: View) { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun tap(v: View) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    fun confirm(v: View) { v.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
    fun reject(v: View) { v.performHapticFeedback(HapticFeedbackConstants.REJECT) }
    fun longPress(v: View) { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    /** Swipe crossed its action threshold. */
    fun threshold(v: View) {
        v.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
            else HapticFeedbackConstants.CLOCK_TICK)
    }
}
