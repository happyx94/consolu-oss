package com.lulabs.consolu.data

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 0.2 lane conn-fix: connection preferences that live outside settings.json (core/model's Settings belongs to another
 * lane). Today one switch: **Background connections** — hold a partial wake lock while a session is open and Consolu
 * is in the background (service/BackgroundHold). Default on. The Settings row (ui/settings) reads/writes it here:
 *
 *   val p = ConnPrefs.get(context); sw.isChecked = p.backgroundConnections; sw.onUserToggle = { _, on -> p.backgroundConnections = on }
 */
class ConnPrefs private constructor(private val sp: SharedPreferences) {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    var backgroundConnections: Boolean
        get() = sp.getBoolean(KEY_BACKGROUND, true)
        set(v) {
            if (v == backgroundConnections) return
            sp.edit().putBoolean(KEY_BACKGROUND, v).apply()
            for (l in listeners) l()
        }

    /** Called on the thread that changed a value (the UI's main thread). */
    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    companion object {
        private const val FILE = "consolu_conn"
        const val KEY_BACKGROUND = "background_connections"

        @Volatile private var instance: ConnPrefs? = null

        fun get(context: Context): ConnPrefs = instance ?: synchronized(this) {
            instance ?: ConnPrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
