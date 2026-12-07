package com.lulabs.consolu.ui.kit

import com.lulabs.consolu.ui.kit.ChordFocus.NONE
import com.lulabs.consolu.ui.kit.ChordFocus.TERMINAL
import com.lulabs.consolu.ui.kit.ChordFocus.TEXT
import com.lulabs.consolu.ui.kit.ChordFocus.VIEW
import com.lulabs.consolu.ui.kit.ChordFocus.WEB

/*
 * keys04 (0.4 P-10): every screen's hardware-keyboard chords. Pure Kotlin, no android.* (test/jvm/keys04/ChordSetsTest.kt
 * requires every table to pass ChordRules.validate). Labels are string resource names: p4k_ks_* (res/values{,-zh-rTW}/
 * p4k_strings.xml) for new rows, the existing cl_ks_* / term_ks_* for chords another layer already handles. EN + zh-TW for
 * each row are in the string files.
 *
 * Conventions: desktop / Termius-style Ctrl chords on the list screens (Ctrl+N new, Ctrl+F search, Ctrl+K quick connect,
 * Ctrl+, settings, Ctrl+1…4 tabs, Ctrl+R / F5 refresh, Alt+Up parent folder, Ctrl+S / Ctrl+F / Ctrl+G in the editor);
 * GNOME-Terminal-style Ctrl+Shift chords in the terminal (Ctrl+Shift+T new session, Ctrl+Shift+W close), so the shell keeps
 * Ctrl+A…Z. The three host screens share Ctrl+Shift+E = Files and Ctrl+Shift+O = Editor (VS Code's Explorer / "open");
 * Files and the editor reach the terminal with Ctrl+` (VS Code; no shell on those screens).
 */
internal object ChordSets {
    // ---------------------------------------------------------------------------------------------------- groups
    const val G_APP = "app"                 // app_name ("Consolu")
    const val G_HOSTS = "hosts"             // p4k_ksg_hosts
    const val G_TERMINAL = "terminal"       // p4k_ksg_terminal
    const val G_FILES = "files"             // p4k_ksg_files
    const val G_EDITOR = "editor"           // p4k_ksg_editor
    const val G_EDITOR_TEXT = "editor_text" // p4k_ksg_editor_text
    const val G_GENERAL = "general"         // p4k_ksg_general

    // ------------------------------------------------------------------------------------------------- MainActivity
    const val HOSTS_NEW = "hosts_new"
    const val HOSTS_SEARCH = "hosts_search"
    const val HOSTS_QUICK = "hosts_quick"
    const val HOSTS_IMPORT = "hosts_import"
    const val MAIN_SETTINGS = "main_settings"
    const val MAIN_TAB_HOSTS = "main_tab_hosts"
    const val MAIN_TAB_SESSIONS = "main_tab_sessions"
    const val MAIN_TAB_SNIPPETS = "main_tab_snippets"
    const val MAIN_TAB_VAULT = "main_tab_vault"

    // ---------------------------------------------------------------------------------------------- WorkspaceActivity
    const val WS_NEW_SESSION = "ws_new_session"
    const val WS_CLOSE_SESSION = "ws_close_session"
    const val WS_NEXT_SESSION = "ws_next_session"
    const val WS_PREV_SESSION = "ws_prev_session"
    const val WS_FILES = "ws_files"
    const val WS_EDITOR = "ws_editor"
    const val WS_SNIPPETS = "ws_snippets"
    const val WS_FORWARDS = "ws_forwards"

    // --------------------------------------------------------------------------------------------------- FilesActivity
    const val FILES_FILTER = "files_filter"
    const val FILES_PARENT = "files_parent"
    const val FILES_REFRESH = "files_refresh"
    const val FILES_REFRESH_F5 = "files_refresh_f5"
    const val FILES_TERMINAL = "files_terminal"
    const val FILES_EDITOR = "files_editor"

    // -------------------------------------------------------------------------------------------------- EditorActivity
    const val ED_SAVE = "ed_save"
    const val ED_FIND = "ed_find"
    const val ED_GOTO = "ed_goto"
    const val ED_TERMINAL = "ed_terminal"
    const val ED_FILES = "ed_files"

    private val TYPING_OK = setOf(NONE, VIEW, TEXT)      // a list screen; its text field doesn't use the chord
    private val NO_TEXT = setOf(NONE, VIEW)
    private val SHELL = setOf(TERMINAL, NONE, VIEW)      // the workspace: terminal, chrome mode, nothing focused
    private val EDITOR_ANY = setOf(WEB, TEXT, NONE, VIEW) // the page, the find / go-to fields, the toolbar
    private val ALL = ChordFocus.values().toSet()

    private fun row(id: String, c: Chord, label: String, group: String, focus: Set<ChordFocus>, early: Boolean = false) =
        ChordSpec(id, c, label, group, focus, early = early)

    private fun listed(id: String, c: Chord, label: String, group: String) =
        ChordSpec(id, c, label, group, ALL, listOnly = true)

    /** Every screen (BaseActivity's default until a screen binds its own table): Esc as Stage handles it. */
    val GENERAL: List<ChordSpec> = listOf(
        listed("gen_escape", Chord.plain(KC.ESCAPE), "p4k_ks_close_or_back", G_GENERAL),
    )

    /** MainActivity: the Hosts rows (only while the Hosts tab shows) and the app rows (every tab). */
    val MAIN: List<ChordSpec> = listOf(
        row(HOSTS_NEW, Chord.ctrl(KC.N), "p4k_ks_new_host", G_HOSTS, TYPING_OK),
        row(HOSTS_SEARCH, Chord.ctrl(KC.F), "p4k_ks_search_hosts", G_HOSTS, TYPING_OK),
        row(HOSTS_QUICK, Chord.ctrl(KC.K), "p4k_ks_quick_connect", G_HOSTS, TYPING_OK),
        row(HOSTS_IMPORT, Chord.ctrl(KC.I), "p4k_ks_import_ssh", G_HOSTS, TYPING_OK),
        row(MAIN_TAB_HOSTS, Chord.ctrl(KC.D1), "p4k_ks_tab_hosts", G_APP, TYPING_OK),
        row(MAIN_TAB_SESSIONS, Chord.ctrl(KC.D2), "p4k_ks_tab_sessions", G_APP, TYPING_OK),
        row(MAIN_TAB_SNIPPETS, Chord.ctrl(KC.D3), "p4k_ks_tab_snippets", G_APP, TYPING_OK),
        row(MAIN_TAB_VAULT, Chord.ctrl(KC.D4), "p4k_ks_tab_vault", G_APP, TYPING_OK),
        row(MAIN_SETTINGS, Chord.ctrl(KC.COMMA), "p4k_ks_settings", G_APP, TYPING_OK),
    ) + GENERAL

    /**
     * WorkspaceActivity (terminal). Fired rows are all Ctrl+Shift (P-10). Listed rows are the existing chords, unchanged:
     * KeyRouting (session switch, chrome mode, Esc), termux (Shift+PageUp / PageDown), TerminalScreen (font, copy, paste).
     * No GENERAL row: the workspace's Esc is the shell's / chrome mode's (Stage.escapeIsBack = false there).
     */
    val WORKSPACE: List<ChordSpec> = listOf(
        listed("ws_ks_next", Chord.ctrl(KC.PAGE_DOWN), "cl_ks_next_session", G_TERMINAL),
        listed("ws_ks_prev", Chord.ctrl(KC.PAGE_UP), "cl_ks_prev_session", G_TERMINAL),
        row(WS_NEXT_SESSION, Chord.ctrlShift(KC.RIGHT_BRACKET), "cl_ks_next_session", G_TERMINAL, SHELL),
        row(WS_PREV_SESSION, Chord.ctrlShift(KC.LEFT_BRACKET), "cl_ks_prev_session", G_TERMINAL, SHELL),
        row(WS_NEW_SESSION, Chord.ctrlShift(KC.T), "p4k_ks_new_session", G_TERMINAL, SHELL),
        row(WS_CLOSE_SESSION, Chord.ctrlShift(KC.W), "p4k_ks_disconnect_session", G_TERMINAL, SHELL),
        row(WS_FILES, Chord.ctrlShift(KC.E), "p4k_ks_open_files", G_TERMINAL, SHELL),
        row(WS_EDITOR, Chord.ctrlShift(KC.O), "p4k_ks_open_editor", G_TERMINAL, SHELL),
        row(WS_SNIPPETS, Chord.ctrlShift(KC.S), "p4k_ks_snippets", G_TERMINAL, SHELL),
        row(WS_FORWARDS, Chord.ctrlShift(KC.P), "p4k_ks_port_forwards", G_TERMINAL, SHELL),
        listed("ws_ks_toolbar", Chord.ctrl(KC.TAB), "cl_ks_focus_toolbar", G_TERMINAL),
        listed("ws_ks_toolbar_end", Chord.ctrlShift(KC.TAB), "cl_ks_focus_toolbar_end", G_TERMINAL),
        listed("ws_ks_back", Chord.plain(KC.ESCAPE), "cl_ks_back_to_terminal", G_TERMINAL),
        listed("ws_ks_scroll_up", Chord(KC.PAGE_UP, Mods.SHIFT), "term_ks_scroll_up", G_TERMINAL),
        listed("ws_ks_scroll_down", Chord(KC.PAGE_DOWN, Mods.SHIFT), "term_ks_scroll_down", G_TERMINAL),
        listed("ws_ks_font_larger", Chord.ctrlShift(KC.EQUALS), "cl_ks_font_larger", G_TERMINAL),
        listed("ws_ks_font_smaller", Chord.ctrlShift(KC.MINUS), "cl_ks_font_smaller", G_TERMINAL),
        listed("ws_ks_copy", Chord.ctrlShift(KC.C), "cl_ks_copy", G_TERMINAL),
        listed("ws_ks_paste", Chord.ctrlShift(KC.V), "cl_ks_paste", G_TERMINAL),
    )

    /** FilesActivity. Alt+Up is early: a focused ListView would take Alt+Up as "jump to the top". */
    val FILES: List<ChordSpec> = listOf(
        row(FILES_FILTER, Chord.ctrl(KC.F), "p4k_ks_filter_folder", G_FILES, TYPING_OK),
        row(FILES_PARENT, Chord.alt(KC.DPAD_UP), "p4k_ks_parent_folder", G_FILES, NO_TEXT, early = true),
        listed("files_ks_open", Chord.plain(KC.ENTER), "p4k_ks_open_item", G_FILES),
        row(FILES_REFRESH, Chord.ctrl(KC.R), "p4k_ks_refresh", G_FILES, TYPING_OK),
        row(FILES_REFRESH_F5, Chord.plain(KC.F5), "p4k_ks_refresh", G_FILES, TYPING_OK),
        row(FILES_TERMINAL, Chord.ctrl(KC.GRAVE), "p4k_ks_go_terminal", G_FILES, TYPING_OK),
        row(FILES_EDITOR, Chord.ctrlShift(KC.O), "p4k_ks_open_editor", G_FILES, TYPING_OK),
    ) + GENERAL

    /**
     * EditorActivity: the native side (the page's keymap has no Ctrl+S / F / G); the "editor text" rows are the page's own
     * CodeMirror keys (main.js:168), listed only.
     */
    val EDITOR: List<ChordSpec> = listOf(
        row(ED_SAVE, Chord.ctrl(KC.S), "p4k_ks_review_save", G_EDITOR, EDITOR_ANY),
        row(ED_FIND, Chord.ctrl(KC.F), "p4k_ks_find_replace", G_EDITOR, EDITOR_ANY),
        row(ED_GOTO, Chord.ctrl(KC.G), "p4k_ks_goto_line", G_EDITOR, EDITOR_ANY),
        row(ED_TERMINAL, Chord.ctrl(KC.GRAVE), "p4k_ks_go_terminal", G_EDITOR, EDITOR_ANY),
        row(ED_FILES, Chord.ctrlShift(KC.E), "p4k_ks_open_files", G_EDITOR, EDITOR_ANY),
        listed("ed_ks_undo", Chord.ctrl(KC.Z), "p4k_ks_undo", G_EDITOR_TEXT),
        listed("ed_ks_redo", Chord.ctrlShift(KC.Z), "p4k_ks_redo", G_EDITOR_TEXT),
        listed("ed_ks_redo_y", Chord.ctrl(KC.Y), "p4k_ks_redo", G_EDITOR_TEXT),
        listed("ed_ks_indent", Chord.ctrl(KC.RIGHT_BRACKET), "p4k_ks_indent", G_EDITOR_TEXT),
        listed("ed_ks_outdent", Chord.ctrl(KC.LEFT_BRACKET), "p4k_ks_outdent", G_EDITOR_TEXT),
        listed("ed_ks_line_up", Chord.alt(KC.DPAD_UP), "p4k_ks_line_up", G_EDITOR_TEXT),
        listed("ed_ks_line_down", Chord.alt(KC.DPAD_DOWN), "p4k_ks_line_down", G_EDITOR_TEXT),
        listed("ed_ks_delete_line", Chord.ctrlShift(KC.K), "p4k_ks_delete_line", G_EDITOR_TEXT),
        listed("ed_ks_comment", Chord.ctrl(KC.SLASH), "p4k_ks_toggle_comment", G_EDITOR_TEXT),
    ) + GENERAL

    /** Every table by screen (the JVM suite validates each; notes list them). */
    val TABLES: Map<String, List<ChordSpec>> = linkedMapOf(
        "general" to GENERAL, "main" to MAIN, "workspace" to WORKSPACE, "files" to FILES, "editor" to EDITOR,
    )

    /** Helper group order in the Meta+/ list. */
    val GROUP_ORDER = listOf(G_HOSTS, G_APP, G_TERMINAL, G_FILES, G_EDITOR, G_EDITOR_TEXT, G_GENERAL)
}
