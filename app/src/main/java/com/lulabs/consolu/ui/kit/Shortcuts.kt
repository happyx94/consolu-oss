package com.lulabs.consolu.ui.kit

import android.util.Log
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import com.lulabs.consolu.R

/**
 * keys04 (0.4 P-10): the hardware-keyboard shortcut dispatcher, one per [Stage] (so every BaseActivity screen has one).
 * The decisions are [ChordCore] / [ChordRules] (pure, JVM-tested); the tables are [ChordSets].
 *
 * A screen binds its table once it is built:
 * ```
 * stage.keys.bind(ChordSets.FILES, available = { true }) { id -> when (id) { ChordSets.FILES_REFRESH -> refresh() ... } }
 * ```
 * and the Activity lists it in the system helper (Meta+/) from `onProvideKeyboardShortcuts` → [provide]. Until a screen
 * binds, the table is [ChordSets.GENERAL] (listed only: nothing fires), so a screen without a table behaves as before.
 *
 * Where keys come in (no Activity change needed for the first two):
 *  - [Stage.dispatchKeyEventPreIme] → [preIme]: with something focused, before the IME. Claimed repeats / releases are
 *    swallowed here; a chord fires here when the terminal or the editor page has focus (they eat every key).
 *  - [Stage.dispatchFromActivity] → [dispatch]: every key that reaches BaseActivity.dispatchKeyEvent (nothing focused
 *    too): early decision, then the normal path, then — for a first press the focused view didn't use — the late one.
 *  - WorkspaceActivity routes keys to the terminal itself before BaseActivity; it calls [route] first (phase B wiring).
 */
class Shortcuts internal constructor(private val stage: Stage) {
    private val core = ChordCore()
    private var table: List<ChordSpec> = ChordSets.GENERAL
    private var available: (String) -> Boolean = { true }
    private var run: (String) -> Unit = {}

    /**
     * A screen's own focus kinds, asked first: WorkspaceActivity returns [ChordFocus.TERMINAL] for its terminal view
     * (null = the default rules). Without it any view that says it's a text editor counts as a text field, which never
     * loses a key it uses.
     */
    internal var classify: ((View) -> ChordFocus?)? = null

    /** [KC] mirrors android.view.KeyEvent; a mismatch (never expected) leaves the dispatcher off (every key passes). */
    private val enabled = keyCodesMatch().also { if (!it) Log.e(TAG, "KC table differs from android.view.KeyEvent: shortcuts off") }

    /**
     * The screen's chords. [table] = ChordSets.MAIN / WORKSPACE / FILES / EDITOR (GENERAL is the default); [available] =
     * whether a row is usable now (false: the key keeps its normal path and the row isn't listed in the helper); [run] =
     * do it — the same function the touch path calls, its confirmation included (P-10: nothing destructive without it).
     */
    internal fun bind(table: List<ChordSpec>, available: (String) -> Boolean = { true }, run: (String) -> Unit) {
        this.table = table
        this.available = available
        this.run = run
        core.reset()
    }

    /** Back to the default table (nothing fires). */
    internal fun unbind() { bind(ChordSets.GENERAL) {} }

    internal fun focusOf(v: View?): ChordFocus {
        if (v == null) return ChordFocus.NONE
        classify?.invoke(v)?.let { return it }
        return when {
            v is WebView || v.parent is WebView -> ChordFocus.WEB
            v is EditText -> ChordFocus.TEXT
            v.onCheckIsTextEditor() -> ChordFocus.TEXT
            else -> ChordFocus.VIEW
        }
    }

    /** [Stage.dispatchKeyEventPreIme]: claimed repeats / releases; terminal and editor-page chords. True = consumed. */
    internal fun preIme(event: KeyEvent): Boolean = decide(event, focusOf(stage.findFocus()), ChordCore.Phase.EARLY)

    /**
     * WorkspaceActivity: before its own routing hands [event] to the terminal (also when nothing is focused, where no pre-IME
     * pass runs). [focus] = where the key would go (TERMINAL when the routing would type it into the shell). True = consumed.
     */
    internal fun route(event: KeyEvent, focus: ChordFocus): Boolean = decide(event, focus, ChordCore.Phase.EARLY)

    /** [Stage.dispatchFromActivity]: early decision, the normal path, then the late decision for an unused first press. */
    internal fun dispatch(event: KeyEvent, normal: (KeyEvent) -> Boolean): Boolean {
        val focus = focusOf(stage.findFocus())
        if (decide(event, focus, ChordCore.Phase.EARLY)) return true
        if (normal(event)) return true
        val first = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        return first && decide(event, focus, ChordCore.Phase.LATE)
    }

    private fun decide(e: KeyEvent, focus: ChordFocus, phase: ChordCore.Phase): Boolean {
        if (!enabled) return false
        val down = when (e.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false
        }
        val r = core.decide(table, available, e.keyCode, Mods.of(e.isCtrlPressed, e.isShiftPressed, e.isAltPressed, e.isMetaPressed),
            down, e.repeatCount, e.downTime, focus, stage.hasOverlay(), e.isSystem, phase)
        return when (r.verdict) {
            ChordCore.Verdict.FIRE -> {
                val s = r.spec
                if (s != null) {
                    // No content: the row id, where focus was, and the phase (device rounds read these in logcat).
                    Log.i(TAG, "fire ${s.id} focus=$focus phase=$phase")
                    run(s.id)
                }
                true
            }
            ChordCore.Verdict.SWALLOW -> true
            ChordCore.Verdict.PASS -> false
        }
    }

    /** Activity.onProvideKeyboardShortcuts: the bound table, grouped ([ChordSets.GROUP_ORDER]); unavailable rows left out. */
    internal fun provide(data: MutableList<KeyboardShortcutGroup>?) {
        if (data == null || !enabled) return
        val ctx = stage.context
        val groups = LinkedHashMap<String, MutableList<KeyboardShortcutInfo>>()
        for (g in ChordSets.GROUP_ORDER) groups[g] = ArrayList()
        for (s in table) {
            if (!s.listOnly && !available(s.id)) continue
            val label = Labels.label(s.label)
            if (label == 0) { Log.w(TAG, "no label for ${s.id}"); continue }
            groups.getOrPut(s.group) { ArrayList() }.add(KeyboardShortcutInfo(ctx.getString(label), s.chord.keyCode, meta(s.chord.mods)))
        }
        for ((g, items) in groups) {
            if (items.isEmpty()) continue
            val title = Labels.group(g)
            if (title != 0) data.add(KeyboardShortcutGroup(ctx.getString(title), items))
        }
    }

    private fun meta(m: Int): Int =
        (if ((m and Mods.CTRL) != 0) KeyEvent.META_CTRL_ON else 0) or (if ((m and Mods.SHIFT) != 0) KeyEvent.META_SHIFT_ON else 0) or
            (if ((m and Mods.ALT) != 0) KeyEvent.META_ALT_ON else 0) or (if ((m and Mods.META) != 0) KeyEvent.META_META_ON else 0)

    /** String resources for [ChordSpec.label] / [ChordSpec.group] names (tools/keys04_test.sh checks every name is here). */
    internal object Labels {
        fun group(g: String): Int = when (g) {
            ChordSets.G_APP -> R.string.app_name
            ChordSets.G_HOSTS -> R.string.p4k_ksg_hosts
            ChordSets.G_TERMINAL -> R.string.p4k_ksg_terminal
            ChordSets.G_FILES -> R.string.p4k_ksg_files
            ChordSets.G_EDITOR -> R.string.p4k_ksg_editor
            ChordSets.G_EDITOR_TEXT -> R.string.p4k_ksg_editor_text
            ChordSets.G_GENERAL -> R.string.p4k_ksg_general
            else -> 0
        }

        fun label(name: String): Int = when (name) {
            "p4k_ks_close_or_back" -> R.string.p4k_ks_close_or_back
            "p4k_ks_new_host" -> R.string.p4k_ks_new_host
            "p4k_ks_search_hosts" -> R.string.p4k_ks_search_hosts
            "p4k_ks_quick_connect" -> R.string.p4k_ks_quick_connect
            "p4k_ks_import_ssh" -> R.string.p4k_ks_import_ssh
            "p4k_ks_tab_hosts" -> R.string.p4k_ks_tab_hosts
            "p4k_ks_tab_sessions" -> R.string.p4k_ks_tab_sessions
            "p4k_ks_tab_snippets" -> R.string.p4k_ks_tab_snippets
            "p4k_ks_tab_vault" -> R.string.p4k_ks_tab_vault
            "p4k_ks_settings" -> R.string.p4k_ks_settings
            "p4k_ks_new_session" -> R.string.p4k_ks_new_session
            "p4k_ks_disconnect_session" -> R.string.p4k_ks_disconnect_session
            "p4k_ks_open_files" -> R.string.p4k_ks_open_files
            "p4k_ks_open_editor" -> R.string.p4k_ks_open_editor
            "p4k_ks_snippets" -> R.string.p4k_ks_snippets
            "p4k_ks_port_forwards" -> R.string.p4k_ks_port_forwards
            "p4k_ks_filter_folder" -> R.string.p4k_ks_filter_folder
            "p4k_ks_parent_folder" -> R.string.p4k_ks_parent_folder
            "p4k_ks_open_item" -> R.string.p4k_ks_open_item
            "p4k_ks_refresh" -> R.string.p4k_ks_refresh
            "p4k_ks_go_terminal" -> R.string.p4k_ks_go_terminal
            "p4k_ks_review_save" -> R.string.p4k_ks_review_save
            "p4k_ks_find_replace" -> R.string.p4k_ks_find_replace
            "p4k_ks_goto_line" -> R.string.p4k_ks_goto_line
            "p4k_ks_undo" -> R.string.p4k_ks_undo
            "p4k_ks_redo" -> R.string.p4k_ks_redo
            "p4k_ks_indent" -> R.string.p4k_ks_indent
            "p4k_ks_outdent" -> R.string.p4k_ks_outdent
            "p4k_ks_line_up" -> R.string.p4k_ks_line_up
            "p4k_ks_line_down" -> R.string.p4k_ks_line_down
            "p4k_ks_delete_line" -> R.string.p4k_ks_delete_line
            "p4k_ks_toggle_comment" -> R.string.p4k_ks_toggle_comment
            // existing rows (WorkspaceActivity's 0.3 list; strings unchanged)
            "cl_ks_next_session" -> R.string.cl_ks_next_session
            "cl_ks_prev_session" -> R.string.cl_ks_prev_session
            "cl_ks_focus_toolbar" -> R.string.cl_ks_focus_toolbar
            "cl_ks_focus_toolbar_end" -> R.string.cl_ks_focus_toolbar_end
            "cl_ks_back_to_terminal" -> R.string.cl_ks_back_to_terminal
            "term_ks_scroll_up" -> R.string.term_ks_scroll_up
            "term_ks_scroll_down" -> R.string.term_ks_scroll_down
            "cl_ks_font_larger" -> R.string.cl_ks_font_larger
            "cl_ks_font_smaller" -> R.string.cl_ks_font_smaller
            "cl_ks_copy" -> R.string.cl_ks_copy
            "cl_ks_paste" -> R.string.cl_ks_paste
            else -> 0
        }
    }

    private companion object {
        const val TAG = "ConsoluKeys"

        /** [KC] mirrors KeyEvent's frozen key codes; a mismatch (never expected) turns the dispatcher off. */
        fun keyCodesMatch(): Boolean = KC.A == KeyEvent.KEYCODE_A && KC.Z == KeyEvent.KEYCODE_Z && KC.D0 == KeyEvent.KEYCODE_0 &&
            KC.D9 == KeyEvent.KEYCODE_9 && KC.DPAD_UP == KeyEvent.KEYCODE_DPAD_UP && KC.DPAD_RIGHT == KeyEvent.KEYCODE_DPAD_RIGHT &&
            KC.COMMA == KeyEvent.KEYCODE_COMMA && KC.TAB == KeyEvent.KEYCODE_TAB && KC.ENTER == KeyEvent.KEYCODE_ENTER &&
            KC.GRAVE == KeyEvent.KEYCODE_GRAVE && KC.MINUS == KeyEvent.KEYCODE_MINUS && KC.LEFT_BRACKET == KeyEvent.KEYCODE_LEFT_BRACKET &&
            KC.RIGHT_BRACKET == KeyEvent.KEYCODE_RIGHT_BRACKET && KC.SLASH == KeyEvent.KEYCODE_SLASH &&
            KC.PAGE_UP == KeyEvent.KEYCODE_PAGE_UP && KC.PAGE_DOWN == KeyEvent.KEYCODE_PAGE_DOWN && KC.ESCAPE == KeyEvent.KEYCODE_ESCAPE &&
            KC.CTRL_LEFT == KeyEvent.KEYCODE_CTRL_LEFT && KC.META_RIGHT == KeyEvent.KEYCODE_META_RIGHT &&
            KC.INSERT == KeyEvent.KEYCODE_INSERT && KC.F5 == KeyEvent.KEYCODE_F5 && KC.F12 == KeyEvent.KEYCODE_F12 &&
            KC.NUMPAD_ENTER == KeyEvent.KEYCODE_NUMPAD_ENTER && KC.FUNCTION == KeyEvent.KEYCODE_FUNCTION
    }
}
