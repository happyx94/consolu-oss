package com.lulabs.consolu.ui.hosts

import android.app.Activity
import android.os.SystemClock
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.kit.Stage
import java.util.WeakHashMap

/**
 * RC3-02b (fix4-flow): one opener at a time. Keyboard focus stays on the button BEHIND a sheet (the sheet hides the
 * content from TalkBack, not from the D-pad / a hardware keyboard), so each Space / Enter re-ran the opener and stacked
 * sheets (×6 on the Xiaomi 14). Sheet and dialog openers on the Hosts and Vault tabs ask [idle] first; activity launches
 * also go through [launch], which drops a REPEAT launch of the same screen inside [LAUNCH_GAP_MS] (a double Enter opened
 * two editors).
 *
 * F4-NIT-4 (fix4-rf): the debounce only ever swallows a double press, never a later, legitimate launch:
 *  - it is keyed per target activity class (opening Settings never blocks the host editor, and the reverse);
 *  - MainActivity.onResume calls [reset]: being back on the main screen means the launched screen was shown and left, so
 *    the double-press window is over (open an editor, Back at once, tap another host → it opens).
 */
internal object OpenGuard {
    const val LAUNCH_GAP_MS = 800L
    private val lastLaunch = HashMap<String, Long>()

    /** Nothing is on top of the screen's content (no sheet, dialog or full-screen overlay, including one closing). */
    fun idle(stage: Stage): Boolean = !stage.hasOverlay()

    /** true = go ahead and start [target]; false = [target] was just launched (a double press; main thread only). */
    fun launch(target: Class<out Activity>): Boolean {
        val now = SystemClock.uptimeMillis()
        val last = lastLaunch[target.name]
        if (last != null && now - last < LAUNCH_GAP_MS) return false
        lastLaunch[target.name] = now
        return true
    }

    /** The main screen is in front again (MainActivity.onResume): no launch is in flight, so none may be dropped. */
    fun reset() = lastLaunch.clear()
}

/**
 * RC3-12 (fix4-flow): snacks shown on the Hosts screen (Duplicated → Edit, Deleted → Undo, Pinned). The snack sits in
 * the same corner as the "New host" FAB; on RC3 a late tap on 編輯 (the snack had auto-hidden after 6 s) landed on the
 * FAB and opened a blank 「新增主機」 form. Now:
 *  - a snack with an action stays [ACTION_MS] (Snack.show stretches it further for users who set a longer
 *    accessibility timeout), and its action is the snack's TalkBack action as before;
 *  - the screen that shows the FAB [watch]es: the FAB hides (not tappable, not focusable) while any of these snacks is
 *    up and comes back a moment after the last one is gone (HostsTab.FAB_GRACE_MS), so a late tap lands on nothing.
 * Main thread only.
 */
internal object HostSnacks {
    const val ACTION_MS = 10_000L
    const val PLAIN_MS = 3_200L
    private val watchers = WeakHashMap<Activity, (Boolean) -> Unit>()
    private val up = WeakHashMap<Activity, Int>()

    /** [onChange] (true = a Hosts snack is showing) for snacks on [act]; one watcher per activity (the Hosts tab). */
    fun watch(act: Activity, onChange: (snackUp: Boolean) -> Unit) { watchers[act] = onChange }

    fun isUp(act: Activity): Boolean = (up[act] ?: 0) > 0

    fun show(act: BaseActivity, message: CharSequence, action: CharSequence? = null, onAction: (() -> Unit)? = null,
             action2: CharSequence? = null, onAction2: (() -> Unit)? = null, onGone: ((acted: Boolean) -> Unit)? = null) {
        val n = (up[act] ?: 0) + 1
        up[act] = n
        if (n == 1) watchers[act]?.invoke(true)
        var ended = false
        act.stage.snack(message, action, if (action != null) ACTION_MS else PLAIN_MS, onAction, action2 = action2, onAction2 = onAction2) { acted ->
            if (!ended) {
                ended = true
                val left = ((up[act] ?: 1) - 1).coerceAtLeast(0)
                up[act] = left
                if (left == 0) watchers[act]?.invoke(false)
            }
            onGone?.invoke(acted)
        }
    }
}
