package com.lulabs.consolu.ui.port

import android.content.Context
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.ui.common.UiPrefs

/**
 * Lane ui's single entry to the other lanes. Stores + sessions are app-core's real API (data/AppStores,
 * service/SessionManager); the net / key pieces (the terminal is lane term's real `term.TerminalScreen`, hosted by ui/workspace) are [Ports] interfaces with "unavailable" defaults until
 * their lane installs a real one (e.g. `Backend.routeTester = NetRouteTester(...)` in its init) — see ui.md
 * "API STUBS". [init] is called by every ui activity's onCreate (idempotent).
 */
object Backend {
    @Volatile private var app: Context? = null

    @Volatile var routeTester: RouteTester = RouteTester.Unavailable
    @Volatile var accessLogin: AccessLogin = AccessLogin.Unavailable
    @Volatile var keyOps: KeyOps = KeyOps.Unavailable
    @Volatile var terminals: TerminalScreens = TerminalScreens.Unavailable

    /** Other lanes register their bindings here (run once on first [init]); keeps ui free of their init order. */
    private val initHooks = ArrayList<(Context) -> Unit>()
    private var hooksRan = false

    fun onInit(hook: (Context) -> Unit) = synchronized(this) {
        initHooks.add(hook)
        app?.let { if (hooksRan) hook(it) }
    }

    fun init(ctx: Context) {
        val run: List<(Context) -> Unit>
        synchronized(this) {
            if (app == null) app = ctx.applicationContext
            if (hooksRan) return
            hooksRan = true
            run = ArrayList(initHooks)
        }
        // Lane bindings discovered by name so ui compiles without them (each lane may add an object with
        // `fun bind(ctx: android.content.Context)` at these class names).
        for (cn in BINDINGS) try {
            val c = Class.forName(cn)
            val inst = c.getField("INSTANCE").get(null)
            c.getMethod("bind", Context::class.java).invoke(inst, app)
        } catch (_: ClassNotFoundException) {
        } catch (_: ReflectiveOperationException) {
        }
        for (h in run) h(app!!)
        // One-time move of the old UiPrefs "keep screen on" value into Settings (no-op once done).
        try { UiPrefs.get(app!!).migrateKeepScreenOn(AppStores.get(app!!)) } catch (_: Exception) { }
        // C06 0.3 (drafts03 REQUEST, review-r3 NIT-3): drop expired editor drafts once per process at app start, on the
        // drafts thread (no Keystore use), instead of waiting for the first editor open.
        try { com.lulabs.consolu.ui.edit.drafts.Drafts.sweepAtStart(app!!) } catch (_: Throwable) { }
        // 1.2.18 C52-B (fix78e open item): Files settings of hosts that no longer exist (a process killed in an Undo window)
        try { com.lulabs.consolu.ui.files.FilesHub.sweepOrphans(app!!) } catch (_: Throwable) { }
    }

    /**
     * Known lane binding objects (`INSTANCE` + `bind(Context)`). Kept by tools/ui_keep.pro. The core packages are pure
     * Kotlin (no android imports), so their adapters live in ui's [CoreBinding], not in core UiBinding classes.
     */
    private val BINDINGS = listOf(
        "com.lulabs.consolu.term.UiBinding",
        "com.lulabs.consolu.ui.port.CoreBinding",
    )

    fun stores(ctx: Context): AppStores = AppStores.get(ctx)
    fun sessions(ctx: Context): SessionManager = SessionManager.get(ctx)
}
