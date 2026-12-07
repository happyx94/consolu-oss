package com.lulabs.consolu.ui.kit

import android.app.Activity
import android.os.Build
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.WeakHashMap

/*
 * Back handling for android:enableOnBackInvokedCallback="true" (manifest): on API 33+ onBackPressed is not called,
 * so anything that wants Back (sheet, dialog, search field, unsaved editor) registers a callback while it is showing.
 * Same-priority callbacks run last-registered-first, which gives the natural overlay stack. On API 34+ the callback is
 * an OnBackAnimationCallback so sheets can follow the predictive-back gesture ([onProgress] 0..1, [onCancel]).
 * API 31/32: BaseActivity.onBackPressed asks [Back.handleLegacy] (same stack, top first).
 */
class BackHandle(
    private val act: Activity,
    private val onBack: () -> Unit,
    private val onProgress: ((Float) -> Unit)? = null,
    private val onCancel: (() -> Unit)? = null,
) {
    private var cb: Any? = null
    var enabled = false
        private set

    fun enable() {
        if (enabled) return
        enabled = true
        Back.push(act, this)
        if (Build.VERSION.SDK_INT >= 34) {
            val c = object : OnBackAnimationCallback {
                override fun onBackInvoked() { onBack() }
                override fun onBackProgressed(e: BackEvent) { onProgress?.invoke(e.progress) }
                override fun onBackCancelled() { onCancel?.invoke() }
            }
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, c)
            cb = c
        } else if (Build.VERSION.SDK_INT >= 33) {
            val c = OnBackInvokedCallback { onBack() }
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, c)
            cb = c
        }
    }

    fun disable() {
        if (!enabled) return
        enabled = false
        Back.remove(act, this)
        if (Build.VERSION.SDK_INT >= 33) {
            (cb as? OnBackInvokedCallback)?.let { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        cb = null
    }

    fun set(on: Boolean) { if (on) enable() else disable() }

    internal fun invokeLegacy() = onBack()
}

object Back {
    private val stacks = WeakHashMap<Activity, ArrayList<BackHandle>>()
    internal fun push(a: Activity, h: BackHandle) { stacks.getOrPut(a) { ArrayList() }.add(h) }
    internal fun remove(a: Activity, h: BackHandle) { stacks[a]?.remove(h) }
    /** API 31/32 path. true = handled. */
    fun handleLegacy(a: Activity): Boolean {
        val s = stacks[a] ?: return false
        val top = s.lastOrNull() ?: return false
        top.invokeLegacy(); return true
    }
}
