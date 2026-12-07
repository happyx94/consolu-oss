package com.lulabs.consolu.ui.workspace

/**
 * 1.0 (home10, M12): the pure rules behind the workspace's short "Reconnected" note (pure JVM: test/jvm/home10).
 *
 * dev-phone-vc38 (test phone, Nov 15, 2026): while the editor was in front and the phone sat idle ~4.5 min, the session dropped and the
 * service reconnected it on its own — a NEW SSH connection and a NEW login shell (the terminal text shows the old transcript, term's
 * 「── 已重新連線 · 新的 shell ──」 divider and the server's login banner again). Nothing outside the terminal text said so. Now
 * [SessionInfo.autoReconnects][com.lulabs.consolu.service.SessionInfo.autoReconnects] counts the automatic reconnects (never the first
 * connect or a user retry) and the workspace notes each increase once, for the session on screen, when the screen is resumed.
 */
object ReconnectNote {
    /** How long the note stays (before AccessibilityManager.getRecommendedTimeoutMillis stretches it for users who asked). */
    const val SHOW_MS = 3_000L

    /** Which words: a new shell (no tmux) or tmux re-attached; with or without "the network path to Cloudflare changed". */
    enum class Kind { NEW_SHELL, TMUX, PATH_NEW_SHELL, PATH_TMUX }

    fun kind(tmux: Boolean, pathChanged: Boolean): Kind = when {
        pathChanged && tmux -> Kind.PATH_TMUX
        pathChanged -> Kind.PATH_NEW_SHELL
        tmux -> Kind.TMUX
        else -> Kind.NEW_SHELL
    }

    /** What the workspace does now for the current session. */
    enum class Step {
        /** Nothing new since the last note (or no session). */
        NONE,
        /** New automatic reconnect(s), but not now: still reconnecting, or this screen isn't resumed (shown on the next resume). */
        WAIT,
        /** New reconnect(s) that came back without a shell (the ended card says enough): remember them, show nothing. */
        MARK_ONLY,
        /** Show the note once and remember the count. */
        SHOW,
    }

    /**
     * [autoReconnects] = the session's count now, [seen] = the count already noted (0 for a session never noted), [connected] = the
     * session is CONNECTED, [shellEnded] = it's connected without a shell, [onScreen] = the workspace is resumed and built.
     */
    fun step(autoReconnects: Int, seen: Int, connected: Boolean, shellEnded: Boolean, onScreen: Boolean): Step = when {
        autoReconnects <= seen -> Step.NONE
        !connected -> Step.WAIT
        shellEnded -> Step.MARK_ONLY
        !onScreen -> Step.WAIT
        else -> Step.SHOW
    }
}
