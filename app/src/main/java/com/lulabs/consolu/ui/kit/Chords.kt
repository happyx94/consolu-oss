package com.lulabs.consolu.ui.kit

/*
 * keys04 (Consolu 0.4 "Power", POWER_CONTRACT P-10): hardware-keyboard shortcuts — the pure part. No android.* here
 * (test/jvm/keys04/ChordsTest.kt + ChordSetsTest.kt via tools/keys04_test.sh). Android side: Shortcuts.kt (Stage owns one); chord tables:
 * ChordSets.kt;
 *
 * Rules ([ChordCore.decide]):
 *  - A chord fires on its FIRST key down only (repeatCount 0). That press is then "claimed" by key code + down time: its
 *    auto-repeats and its release are swallowed, whatever modifier was let go first, so a held chord acts once and nothing
 *    else sees the rest of the press (fix18/fix19's lesson: no orphan key-up may act). A spec with [ChordSpec.repeats] steps
 *    again on each repeat (none uses it today).
 *  - A repeat or a release whose first down this dispatcher did not claim (a key held across a screen change, or pressed
 *    before a sheet opened) is never fired and never swallowed: it keeps the normal path.
 *  - Never for a system key (Back, volume, media...), a bare modifier, Esc (Stage owns Esc: sheets, Back), or while a sheet /
 *    dialog is open (Stage's overlay guard owns every key then).
 *  - Where focus is decides what may fire ([ChordFocus]):
 *      TEXT     a text field: never a chord the field itself uses ([ChordRules.textOwned]: typing, caret / selection moves,
 *               Ctrl+A/C/V/X/Z/Y, Ctrl+Shift+Z/V, Ctrl/Alt+arrows, Ctrl+Backspace/Delete, Shift/Ctrl+Insert, any Meta chord);
 *               other Ctrl chords only where the table lists TEXT (P-10: "where no text field owns them");
 *      TERMINAL the shell: only Ctrl+Shift+letter / bracket chords ([ChordRules.terminalSafe]) — Ctrl+A…Z, Ctrl+C/D/Z/L and the
 *               Shift-typed control characters (Ctrl+@, Ctrl+^, Ctrl+_, Ctrl+?) always reach the shell;
 *      WEB      the editor page: never a chord its own keymap uses ([ChordRules.webOwned], editor-src/src/main.js);
 *      VIEW / NONE a button, row, list, or nothing focused.
 *  - Order ([Phase]): the terminal and the editor page eat every key, so there a chord is decided EARLY (before the IME and
 *    the view). Elsewhere a chord fires LATE (after the focused view declined the key), unless the spec is [ChordSpec.early]
 *    (Files Alt+Up: a focused ListView would take it as "jump to top").
 *  - [ChordSpec.listOnly] rows are chords another layer already handles (KeyRouting, the terminal, the page, Stage's Esc);
 *    they are listed in the Meta+/ helper and never fired here, so nothing is handled twice.
 * Main thread only.
 */

/** Android KeyEvent key codes (public, frozen API values). Shortcuts.kt compares a sample with android.view.KeyEvent. */
internal object KC {
    const val D0 = 7; const val D1 = 8; const val D2 = 9; const val D3 = 10; const val D4 = 11; const val D5 = 12
    const val D6 = 13; const val D7 = 14; const val D8 = 15; const val D9 = 16
    const val DPAD_UP = 19; const val DPAD_DOWN = 20; const val DPAD_LEFT = 21; const val DPAD_RIGHT = 22
    const val A = 29; const val B = 30; const val C = 31; const val D = 32; const val E = 33; const val F = 34; const val G = 35
    const val H = 36; const val I = 37; const val J = 38; const val K = 39; const val L = 40; const val M = 41; const val N = 42
    const val O = 43; const val P = 44; const val Q = 45; const val R = 46; const val S = 47; const val T = 48; const val U = 49
    const val V = 50; const val W = 51; const val X = 52; const val Y = 53; const val Z = 54
    const val COMMA = 55; const val PERIOD = 56
    const val ALT_LEFT = 57; const val ALT_RIGHT = 58; const val SHIFT_LEFT = 59; const val SHIFT_RIGHT = 60
    const val TAB = 61; const val SPACE = 62; const val SYM = 63; const val ENTER = 66; const val DEL = 67; const val GRAVE = 68
    const val MINUS = 69; const val EQUALS = 70; const val LEFT_BRACKET = 71; const val RIGHT_BRACKET = 72
    const val BACKSLASH = 73; const val SEMICOLON = 74; const val APOSTROPHE = 75; const val SLASH = 76; const val AT = 77
    const val NUM = 78; const val PLUS = 81; const val PAGE_UP = 92; const val PAGE_DOWN = 93
    const val ESCAPE = 111; const val FORWARD_DEL = 112; const val CTRL_LEFT = 113; const val CTRL_RIGHT = 114
    const val CAPS_LOCK = 115; const val SCROLL_LOCK = 116; const val META_LEFT = 117; const val META_RIGHT = 118
    const val FUNCTION = 119; const val MOVE_HOME = 122; const val MOVE_END = 123; const val INSERT = 124
    const val F1 = 131; const val F5 = 135; const val F12 = 142; const val NUM_LOCK = 143
    const val NUMPAD_SUBTRACT = 156; const val NUMPAD_ADD = 157; const val NUMPAD_ENTER = 160

    fun letter(c: Char): Int = A + (c.uppercaseChar() - 'A')
    fun isLetter(k: Int) = k in A..Z
    fun isDigit(k: Int) = k in D0..D9
    fun isFKey(k: Int) = k in F1..F12
    fun isArrow(k: Int) = k in DPAD_UP..DPAD_RIGHT

    /** The bare modifier keys (their own downs / ups are never a chord). */
    fun isModifier(k: Int) = k == ALT_LEFT || k == ALT_RIGHT || k == SHIFT_LEFT || k == SHIFT_RIGHT || k == CTRL_LEFT ||
        k == CTRL_RIGHT || k == META_LEFT || k == META_RIGHT || k == SYM || k == NUM || k == FUNCTION || k == CAPS_LOCK ||
        k == SCROLL_LOCK || k == NUM_LOCK

    /** A short key name for tests and notes ("A", "1", "PageDown", "`" ...). */
    fun name(k: Int): String = when {
        isLetter(k) -> ('A' + (k - A)).toString()
        isDigit(k) -> ('0' + (k - D0)).toString()
        isFKey(k) -> "F" + (k - F1 + 1)
        else -> when (k) {
            DPAD_UP -> "Up"; DPAD_DOWN -> "Down"; DPAD_LEFT -> "Left"; DPAD_RIGHT -> "Right"
            COMMA -> ","; PERIOD -> "."; TAB -> "Tab"; SPACE -> "Space"; ENTER -> "Enter"; DEL -> "Backspace"; GRAVE -> "`"
            MINUS -> "-"; EQUALS -> "="; LEFT_BRACKET -> "["; RIGHT_BRACKET -> "]"; BACKSLASH -> "\\"; SEMICOLON -> ";"
            APOSTROPHE -> "'"; SLASH -> "/"; PLUS -> "+"; PAGE_UP -> "PageUp"; PAGE_DOWN -> "PageDown"; ESCAPE -> "Esc"
            FORWARD_DEL -> "Delete"; MOVE_HOME -> "Home"; MOVE_END -> "End"; INSERT -> "Insert"; NUMPAD_ENTER -> "NumEnter"
            else -> "key$k"
        }
    }
}

/** Modifier bits of a chord (not KeyEvent's META_* values; Shortcuts.kt converts). */
internal object Mods {
    const val NONE = 0; const val CTRL = 1; const val SHIFT = 2; const val ALT = 4; const val META = 8
    const val CTRL_SHIFT = CTRL or SHIFT
    fun of(ctrl: Boolean, shift: Boolean, alt: Boolean, meta: Boolean): Int =
        (if (ctrl) CTRL else 0) or (if (shift) SHIFT else 0) or (if (alt) ALT else 0) or (if (meta) META else 0)
}

/** Where keyboard focus is when a key arrives (Shortcuts.focusOf). */
internal enum class ChordFocus { NONE, VIEW, TEXT, TERMINAL, WEB }

internal data class Chord(val keyCode: Int, val mods: Int = Mods.NONE) {
    val ctrl: Boolean get() = (mods and Mods.CTRL) != 0
    val shift: Boolean get() = (mods and Mods.SHIFT) != 0
    val alt: Boolean get() = (mods and Mods.ALT) != 0
    val meta: Boolean get() = (mods and Mods.META) != 0
    override fun toString(): String = buildString {
        if (ctrl) append("Ctrl+"); if (alt) append("Alt+"); if (shift) append("Shift+"); if (meta) append("Meta+")
        append(KC.name(keyCode))
    }

    companion object {
        fun ctrl(k: Int) = Chord(k, Mods.CTRL)
        fun ctrlShift(k: Int) = Chord(k, Mods.CTRL_SHIFT)
        fun alt(k: Int) = Chord(k, Mods.ALT)
        fun plain(k: Int) = Chord(k, Mods.NONE)
    }
}

/**
 * One row of a screen's shortcut table.
 * @param id       stable id; the screen's handler switches on it (ChordSets.*)
 * @param label    string resource name of the row's label in the Meta+/ helper (Shortcuts.Labels maps it to R.string)
 * @param group    helper group key (ChordSets.G_*)
 * @param focus    where it may fire ([ChordFocus]); ignored for [listOnly] rows
 * @param early    fire before a focused VIEW / nothing-focused window sees the key (never with a text field)
 * @param repeats  a held chord steps again on each auto-repeat
 * @param listOnly another layer handles it: listed in the helper, never fired here
 */
internal class ChordSpec(
    val id: String,
    val chord: Chord,
    val label: String,
    val group: String,
    val focus: Set<ChordFocus>,
    val early: Boolean = false,
    val repeats: Boolean = false,
    val listOnly: Boolean = false,
) {
    override fun toString(): String = "$id($chord)"
}

internal object ChordRules {
    /** Ctrl(+Shift) + these = text editing in a TextView / contenteditable (select all, clipboard, undo / redo). */
    private val TEXT_CTRL_KEYS = setOf(KC.A, KC.C, KC.V, KC.X, KC.Z, KC.Y, KC.INSERT, KC.DEL, KC.FORWARD_DEL, KC.MOVE_HOME,
        KC.MOVE_END, KC.PAGE_UP, KC.PAGE_DOWN, KC.DPAD_UP, KC.DPAD_DOWN, KC.DPAD_LEFT, KC.DPAD_RIGHT)
    private val NAV_KEYS = setOf(KC.DPAD_UP, KC.DPAD_DOWN, KC.DPAD_LEFT, KC.DPAD_RIGHT, KC.MOVE_HOME, KC.MOVE_END, KC.PAGE_UP,
        KC.PAGE_DOWN)

    /**
     * A chord a focused text field uses itself (P-10: a field "owning" it). Plain / Shift keys (typing, Enter, Tab, Del,
     * arrows, Esc) except F1–F12; Ctrl(+Shift) + A/C/V/X/Z/Y/Insert/Backspace/Delete/Home/End/PageUp/PageDown/arrows;
     * Alt(+Shift) + arrows / Home / End / PageUp / PageDown (ArrowKeyMovementMethod); every Meta chord (the system's).
     */
    fun textOwned(c: Chord): Boolean {
        if (c.meta) return true
        if (!c.ctrl && !c.alt) return !KC.isFKey(c.keyCode)
        if (c.ctrl && !c.alt && c.keyCode in TEXT_CTRL_KEYS) return true
        if (c.alt && !c.ctrl && c.keyCode in NAV_KEYS) return true
        return false
    }

    /**
     * The editor page's own keys (CodeMirror closeBracketsKeymap + defaultKeymap + historyKeymap + indentWithTab, "Mod" =
     * Ctrl on Android; editor-src/src/main.js:168), on top of [textOwned].
     */
    private val WEB_CHORDS = setOf(
        Chord.ctrl(KC.ENTER), Chord.ctrl(KC.I), Chord.ctrl(KC.LEFT_BRACKET), Chord.ctrl(KC.RIGHT_BRACKET),
        Chord(KC.BACKSLASH, Mods.CTRL or Mods.ALT), Chord.ctrlShift(KC.K), Chord.ctrlShift(KC.BACKSLASH), Chord.ctrl(KC.SLASH),
        Chord(KC.A, Mods.ALT or Mods.SHIFT), Chord.alt(KC.A), Chord.ctrl(KC.M), Chord.alt(KC.L), Chord.ctrl(KC.U), Chord.alt(KC.U),
        Chord.ctrlShift(KC.Z), Chord.ctrl(KC.Y), Chord.ctrl(KC.Z),
        Chord(KC.DPAD_UP, Mods.ALT or Mods.SHIFT), Chord(KC.DPAD_DOWN, Mods.ALT or Mods.SHIFT),
    )

    fun webOwned(c: Chord): Boolean = textOwned(c) || c in WEB_CHORDS

    /** Ctrl+Shift chords that type a control character on a US layout (Ctrl+@, Ctrl+^, Ctrl+_, Ctrl+?, Ctrl+Space, Ctrl+~). */
    private val SHELL_SHIFTED = setOf(KC.D2, KC.D6, KC.MINUS, KC.SLASH, KC.SPACE, KC.GRAVE)

    fun shellShifted(c: Chord): Boolean = c.ctrl && c.shift && !c.alt && !c.meta && c.keyCode in SHELL_SHIFTED

    /** P-10: the only chords an app may take from the terminal: Ctrl+Shift + a letter / bracket / digit key, not [shellShifted]. */
    fun terminalSafe(c: Chord): Boolean = c.mods == Mods.CTRL_SHIFT && !shellShifted(c) &&
        (KC.isLetter(c.keyCode) || KC.isDigit(c.keyCode) || c.keyCode == KC.LEFT_BRACKET || c.keyCode == KC.RIGHT_BRACKET)

    /** Whether [s] may fire with focus [f] (defence in depth on top of the table's own focus set). */
    fun mayFire(s: ChordSpec, f: ChordFocus): Boolean {
        if (s.listOnly || f !in s.focus) return false
        val c = s.chord
        if (c.meta || c.keyCode == KC.ESCAPE || KC.isModifier(c.keyCode)) return false
        return when (f) {
            ChordFocus.TEXT -> !textOwned(c) && (c.ctrl || KC.isFKey(c.keyCode))
            ChordFocus.TERMINAL -> terminalSafe(c)
            ChordFocus.WEB -> !webOwned(c)
            ChordFocus.VIEW, ChordFocus.NONE -> c.ctrl || c.alt || KC.isFKey(c.keyCode)
        }
    }

    /** Problems in a screen's table (empty = valid); the JVM suite requires every table to be valid. */
    fun validate(table: List<ChordSpec>): List<String> {
        val out = ArrayList<String>()
        val ids = HashSet<String>()
        for (s in table) {
            if (!ids.add(s.id)) out.add("duplicate id ${s.id}")
            if (!Regex("[a-z0-9_]+").matches(s.label)) out.add("${s.id}: bad label name ${s.label}")
            if (s.listOnly) continue
            if (s.focus.isEmpty()) out.add("${s.id}: no focus")
            for (f in s.focus) if (!mayFire(s, f)) out.add("${s.id}: ${s.chord} may not fire in $f")
            // early = before a focused view; never before a text field (it would take the field's key).
            if (s.early && ChordFocus.TEXT in s.focus) out.add("${s.id}: early with a text field")
        }
        for (i in table.indices) for (j in i + 1 until table.size) {
            val a = table[i]; val b = table[j]
            if (a.chord != b.chord) continue
            // Two rows on one chord: a conflict unless both are list-only rows of different layers' distinct focus.
            if (a.listOnly && b.listOnly) out.add("${a.id} and ${b.id}: same chord ${a.chord} listed twice")
            else if (a.listOnly || b.listOnly) out.add("${a.id} and ${b.id}: ${a.chord} is already handled elsewhere")
            else if (a.focus.intersect(b.focus).isNotEmpty()) out.add("${a.id} and ${b.id}: same chord ${a.chord}")
        }
        return out
    }
}

/** The dispatcher's decision state (one per Stage). */
internal class ChordCore {
    enum class Verdict { FIRE, SWALLOW, PASS }
    enum class Phase { EARLY, LATE }

    class Result(val verdict: Verdict, val spec: ChordSpec? = null) {
        override fun toString(): String = if (spec != null) "$verdict(${spec.id})" else verdict.toString()
    }

    private class Claim(val keyCode: Int, val downTime: Long, val spec: ChordSpec)
    private val claims = ArrayList<Claim>(MAX_CLAIMS)

    /** A press this dispatcher claimed and whose release hasn't come yet (tests, diagnostics). */
    fun claimed(keyCode: Int): Boolean = claims.any { it.keyCode == keyCode }

    /** Forget every claim (the window lost focus for good, e.g. the screen closed). */
    fun reset() { claims.clear() }

    /**
     * @param table      the screen's rows (ChordSets.*), already including any shared group
     * @param available  whether row id is usable now (another tab / no session → false: the key keeps its normal path)
     * @param down       ACTION_DOWN (false = ACTION_UP)
     * @param downTime   KeyEvent.getDownTime (the press's identity; repeats and the release carry it)
     * @param overlayUp  a sheet / dialog / menu is open (Stage.hasOverlay)
     * @param systemKey  KeyEvent.isSystem (Back, Home, volume, media...)
     */
    fun decide(table: List<ChordSpec>, available: (String) -> Boolean, keyCode: Int, mods: Int, down: Boolean, repeat: Int,
               downTime: Long, focus: ChordFocus, overlayUp: Boolean, systemKey: Boolean, phase: Phase): Result {
        if (KC.isModifier(keyCode)) return PASS
        if (!down) {
            val i = claims.indexOfFirst { it.keyCode == keyCode }
            if (i < 0) return PASS
            val c = claims.removeAt(i)
            return if (c.downTime == downTime) SWALLOW else PASS // a stale claim (its release went elsewhere): not ours
        }
        if (repeat > 0) {
            val c = claims.firstOrNull { it.keyCode == keyCode && it.downTime == downTime } ?: return PASS
            return if (c.spec.repeats && !overlayUp && available(c.spec.id) && ChordRules.mayFire(c.spec, focus))
                Result(Verdict.FIRE, c.spec) else SWALLOW
        }
        // A new press of this key: an older claim on it is stale (its release never came here).
        claims.removeAll { it.keyCode == keyCode }
        if (systemKey || overlayUp) return PASS
        val chord = Chord(keyCode, mods)
        val spec = table.firstOrNull { !it.listOnly && it.chord == chord && focus in it.focus } ?: return PASS
        if (!ChordRules.mayFire(spec, focus) || !available(spec.id)) return PASS
        val earlyOk = focus == ChordFocus.TERMINAL || focus == ChordFocus.WEB || spec.early
        if (phase == Phase.EARLY && !earlyOk) return PASS
        if (claims.size >= MAX_CLAIMS) claims.removeAt(0)
        claims.add(Claim(keyCode, downTime, spec))
        return Result(Verdict.FIRE, spec)
    }

    companion object {
        const val MAX_CLAIMS = 4
        private val PASS = Result(Verdict.PASS)
        private val SWALLOW = Result(Verdict.SWALLOW)
    }
}
