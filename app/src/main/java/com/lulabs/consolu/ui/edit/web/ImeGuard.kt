package com.lulabs.consolu.ui.edit.web

/*
 * Consolu 0.5 "Workspace" (lane ime05, NEXT_0.5 P02-W): the decision core of the editor's InputConnection guard.
 * Pure Kotlin, no android.* (tools/ime05_test.sh runs it on the JVM). SealedWebView.GuardedConnection — an
 * InputConnectionWrapper around the WebView's own InputConnection — tells this core about every IME call that opens,
 * changes or ends a composing span, and asks before each Enter. [Act.FINISH_FIRST] = call the WebView's
 * finishComposingText() once, then forward the Enter unchanged; [Act.FORWARD] = forward it. The guard never creates,
 * drops, repeats or alters an Enter (one Enter in = one Enter out) and never touches EditorInfo.
 *
 * Why (dev-phone-vc31 P02-W, test phone + Sogou, vc31): a tap ON a word makes Sogou re-compose it (underline + candidates) and
 * its next Enter left no newline (「尚無變更」); a tap past the end of the line's text (no composing span) worked. An Enter
 * that reaches the page while a composition is open is the one the page can drop: CodeMirror 6 ignores key events while
 * its composition has changes, and Chromium turns a "\n" commit and an Enter-type editor action into that same key press.
 * Ending the composition first is what Gboard does by itself (commit the word, then the key).
 *
 * Diagnostics (logcat tag ConsoluIme) are content-free BY CONSTRUCTION: no method here takes user text, a position or a
 * key code (isEnterText / isEnterKeyCode / isEnterAction only answer yes/no and keep nothing); every line is built from
 * the enums, booleans and counters below:
 *   ic on inputType=0x… imeOptions=0x…     one per wrapped connection: the field's EditorInfo flags as the WebView set them
 *   enter path=key|commit|action composing=<bool> last=<kind> guard=finish|none n=<int> guarded=<int> since=<kinds>
 *                                          one per Enter (key DOWN, line-break commit, Enter-type editor action), logged
 *                                          BEFORE the guard acts, so it names the arrival path even when the guard misses
 *   region start | region end via=<kind>   a composition the IME opened over existing text (a tap on a word) and what
 *                                          ended it — unless an Enter's guard did (that Enter's line says so)
 *   after guard: <kind>                    the IME's first call after a guarded Enter (an IME that follows its Enter with
 *                                          its own commit shows up here)
 *   totals …                               per WebView, from SealedWebView.destroySealed ([Totals.line])
 * Never: text, words, lengths, positions, selection, key codes other than "an Enter".
 * Release builds (not debuggable; ed10, 1.0, sec-0.5 N-5): only `ic on` and `totals` — the per-input lines above
 * (`enter`, `region`, `after guard`) need perKey = true, which SealedWebView sets from debuggable(context).
 */
class ImeGuard(
    private val totals: Totals = Totals(),
    /** ed10 (1.0, sec-0.5 N-5): per-input lines (`enter …`, `region …`, `after guard: …`) are written only when true —
     *  SealedWebView passes debuggable(context), so a release build logs no per-keystroke trail (only `ic on` per
     *  connection and the `totals` line per WebView). Counters and the guard's decisions are the same either way. */
    private val perKey: Boolean = true,
    private val log: (String) -> Unit = { },
) {

    /** How an Enter arrived at the connection. */
    enum class Path(val tag: String) { KEY("key"), COMMIT("commit"), ACTION("action") }

    /** What the IME did (a kind, never content). */
    enum class Kind(val tag: String) {
        NONE("none"), COMPOSE("compose"), REGION("region"), FINISH("finish"), COMMIT("commit"), REPLACE("replace"),
        DEL("del"), SEL("sel"), KEY("key"), ENTER("enter"), EMPTY("empty"), CLOSE("close"),
    }

    /** What the connection does with an Enter: forward it, or end the open composition first and then forward it. */
    enum class Act { FORWARD, FINISH_FIRST }

    /** Counters across every connection of one WebView (numbers only; the IME thread writes, the UI thread reads). */
    class Totals {
        private var ics = 0
        private var noIc = 0
        private var enters = 0
        private var guarded = 0
        private var key = 0
        private var commit = 0
        private var action = 0
        private var up = 0
        private var orphanUp = 0
        private var regions = 0

        /** One onCreateInputConnection: [wrapped] = the WebView returned a connection (and we wrapped it). */
        @Synchronized fun connection(wrapped: Boolean) { if (wrapped) ics++ else noIc++ }
        @Synchronized internal fun enter(path: Path, finished: Boolean) {
            enters++
            if (finished) guarded++
            when (path) { Path.KEY -> key++; Path.COMMIT -> commit++; Path.ACTION -> action++ }
        }
        @Synchronized internal fun up(orphan: Boolean) { if (orphan) orphanUp++ else up++ }
        @Synchronized internal fun region() { regions++ }
        @Synchronized fun enters(): Int = enters
        @Synchronized fun guarded(): Int = guarded
        @Synchronized fun connections(): Int = ics
        @Synchronized fun line(): String =
            "totals ics=$ics noIc=$noIc enters=$enters guarded=$guarded key=$key commit=$commit action=$action " +
                "up=$up orphanUp=$orphanUp regions=$regions"
    }

    // ---- state of this connection (one guard per InputConnection; a fresh connection starts clean)
    private var composing = false
    /** The open composition was opened by setComposingRegion over existing text (Sogou's re-composition of a tapped word). */
    private var regionOpen = false
    private var last = Kind.NONE
    /** Kinds seen since the last Enter line (bit = Kind.ordinal). */
    private var since = 0
    /** An Enter DOWN was forwarded and its UP hasn't come yet. */
    private var downOpen = false
    /** The last Enter was guarded and the IME hasn't made another call since (→ one `after guard:` line). */
    private var afterGuard = false
    private var enters = 0
    private var guarded = 0
    private var orphanUps = 0
    private var closed = false

    @get:Synchronized val isComposing: Boolean get() = composing
    @get:Synchronized val enterCount: Int get() = enters
    @get:Synchronized val guardedCount: Int get() = guarded
    @get:Synchronized val orphanUpCount: Int get() = orphanUps
    @get:Synchronized val isClosed: Boolean get() = closed

    /** The wrapped connection is live; [inputType] / [imeOptions] = EditorInfo's flags as the WebView set them (unchanged). */
    @Synchronized fun opened(inputType: Int, imeOptions: Int) {
        totals.connection(true)
        log("ic on inputType=0x${Integer.toHexString(inputType)} imeOptions=0x${Integer.toHexString(imeOptions)}")
    }

    // ---- IME calls that open / change / end a composition (forwarded unchanged by the connection)
    /** setComposingText; [empty] = the new composing text is empty (that ends the composition). */
    @Synchronized fun composingText(empty: Boolean) {
        note(Kind.COMPOSE)
        if (empty) end(Kind.EMPTY) else composing = true
    }

    /** setComposingRegion; [empty] = start == end (no span: ends the composition). */
    @Synchronized fun composingRegion(empty: Boolean) {
        note(Kind.REGION)
        if (empty) { end(Kind.EMPTY); return }
        if (!composing) {
            regionOpen = true
            totals.region()
            keyLog { "region start" }
        }
        composing = true
    }

    /** finishComposingText from the IME itself (the guard's own call goes straight to the WebView, not through here). */
    @Synchronized fun finish() { note(Kind.FINISH); end(Kind.FINISH) }

    /** commitText / commitCompletion with anything but line breaks (it replaces the composing text and ends it). */
    @Synchronized fun commit() { note(Kind.COMMIT); end(Kind.COMMIT) }

    /** replaceText (API 34): ends the composition by contract. */
    @Synchronized fun replace() { note(Kind.REPLACE); end(Kind.REPLACE) }

    /** deleteSurroundingText(InCodePoints): leaves the composing span in place (Android contract). */
    @Synchronized fun delete() { note(Kind.DEL) }

    /** setSelection: leaves the composing span in place. */
    @Synchronized fun selection() { note(Kind.SEL) }

    /** A key event that isn't an Enter DOWN / UP (which key is never kept). */
    @Synchronized fun otherKey() { note(Kind.KEY) }

    /** closeConnection: this connection is finished. */
    @Synchronized fun close() {
        note(Kind.CLOSE)
        end(Kind.CLOSE)
        afterGuard = false
        downOpen = false
        closed = true
    }

    // ---- Enters
    /** sendKeyEvent with KEYCODE_ENTER / KEYCODE_NUMPAD_ENTER, ACTION_DOWN ([down]) or ACTION_UP. An UP never acts. */
    @Synchronized fun enterKey(down: Boolean): Act {
        if (!down) {
            val orphan = !downOpen
            if (orphan) orphanUps++
            downOpen = false
            totals.up(orphan)
            return Act.FORWARD
        }
        downOpen = true
        return enter(Path.KEY)
    }

    /** commitText whose text is only line breaks ([isEnterText]); Chromium turns "\n" into an Enter key press. */
    @Synchronized fun enterCommit(): Act = enter(Path.COMMIT)

    /** performEditorAction with an Enter-type action ([isEnterAction]); Chromium turns it into an Enter key press. */
    @Synchronized fun enterAction(): Act = enter(Path.ACTION)

    private fun enter(path: Path): Act {
        if (afterGuard) { afterGuard = false; keyLog { "after guard: ${Kind.ENTER.tag}" } }
        val was = composing
        enters++
        if (was) guarded++
        totals.enter(path, was)
        // Logged before the connection acts on the answer (diag + fix in one device round).
        keyLog { "enter path=${path.tag} composing=$was last=${last.tag} guard=${if (was) "finish" else "none"} n=$enters " +
            "guarded=$guarded since=${sinceTags()}" }
        if (was) {
            // The connection now ends the composition itself; state follows at once, so a second Enter (or a nested one
            // arriving while that finish runs) is forwarded without another finish.
            composing = false
            regionOpen = false
        }
        since = 0
        last = Kind.ENTER
        afterGuard = was
        return if (was) Act.FINISH_FIRST else Act.FORWARD
    }

    /**
     * A per-input diagnostic line: only when [perKey] (debuggable builds); see the class header. The line is a lambda, so a
     * release build never even builds it (and the ime05 struct rule "only isEnterText takes text" holds).
     */
    private inline fun keyLog(line: () -> CharSequence) { if (perKey) log(line().toString()) }

    private fun note(kind: Kind) {
        if (afterGuard) { afterGuard = false; keyLog { "after guard: ${kind.tag}" } }
        since = since or (1 shl kind.ordinal)
        last = kind
    }

    private fun end(via: Kind) {
        if (composing && regionOpen) keyLog { "region end via=${via.tag}" }
        composing = false
        regionOpen = false
    }

    private fun sinceTags(): String {
        if (since == 0) return Kind.NONE.tag
        val sb = StringBuilder()
        for (k in Kind.values()) if (since and (1 shl k.ordinal) != 0) { if (sb.isNotEmpty()) sb.append('+'); sb.append(k.tag) }
        return sb.toString()
    }

    companion object {
        /** Mirrors of the Android constants the connection classifies with (tools/ime05_test.sh checks them against
         *  android.jar): KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, EditorInfo.IME_ACTION_NEXT / _PREVIOUS. */
        const val KEYCODE_ENTER = 66
        const val KEYCODE_NUMPAD_ENTER = 160
        const val IME_ACTION_NEXT = 5
        const val IME_ACTION_PREVIOUS = 7

        /** An Enter key (either Enter key). */
        fun isEnterKeyCode(keyCode: Int): Boolean = keyCode == KEYCODE_ENTER || keyCode == KEYCODE_NUMPAD_ENTER

        /** Chromium turns every editor action except NEXT / PREVIOUS (focus moves) into an Enter key press. */
        fun isEnterAction(actionCode: Int): Boolean = actionCode != IME_ACTION_NEXT && actionCode != IME_ACTION_PREVIOUS

        /** A commit that is only line breaks ("\n", also "\r" / "\r\n"): an Enter, not text. Anything else is text that
         *  replaces the composition — finishing first would duplicate it, so it is never guarded. Keeps nothing. */
        fun isEnterText(text: CharSequence?): Boolean {
            if (text == null || text.isEmpty()) return false
            for (i in 0 until text.length) { val c = text[i]; if (c != '\n' && c != '\r') return false }
            return true
        }
    }
}
