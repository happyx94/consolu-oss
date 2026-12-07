package com.lulabs.consolu.ui.edit

/**
 * Consolu 1.2.27 C62-B2 (rev-vc74 NIT-1): EditorActivity.closeForLastSession finishes only after the page's last text of
 * every dirty tab was read (bridge.getText is async) and queued as its draft — or after [FALLBACK_MS], if the page
 * doesn't answer. [pending] = the reads started; each answer calls [one]; [start] after starting them (fires at once
 * when there were none); the fallback calls [timeout]. [onDone] runs exactly once, whatever arrives later.
 * Pure Kotlin (JVM-tested by tools/fix90_test.sh).
 */
class CloseWait(private var pending: Int, private val onDone: () -> Unit) {
    var fired = false
        private set

    fun one() { if (pending > 0) pending--; if (pending == 0) fire() }
    fun start() { if (pending <= 0) fire() }
    fun timeout() = fire()

    private fun fire() { if (fired) return; fired = true; onDone() }

    companion object {
        /** ~1.5 s: long enough for a live page's answer (milliseconds), short enough not to hold Hosts back. */
        const val FALLBACK_MS = 1500L

        /**
         * 1.2.28 C63-B (rev-vc74b NIT-1b): a configuration recreate (rotation, dark mode, language) inside the wait used to
         * drop the close — the old instance's finish() lands on a destroyed screen and the new one stayed open on a host
         * whose last session is gone. [carry]: the destroyed instance hands the close on when it was closing and the wait
         * hadn't fired. [resume]: the new instance finishes the close when either carrier says so (Retained for a
         * same-process recreate, savedInstanceState otherwise).
         */
        fun carry(closing: Boolean, fired: Boolean): Boolean = closing && !fired
        fun resume(retained: Boolean, saved: Boolean): Boolean = retained || saved
    }
}
