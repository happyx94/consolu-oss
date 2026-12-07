package com.lulabs.consolu.ui.settings

import android.content.Context
import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.DisplayPrefsPort
import com.lulabs.consolu.ui.common.TextSizePrefs

/**
 * Lu Labs (Consolu 1.0, P-1, lane settings10): the app's [DisplayPrefsPort] — the Text size choice
 * (Settings › Appearance › Text size, kit10's [TextSizePrefs]) in the backup's existing "settings" block as "text_size".
 * Bound once in AppStores.get with the application context (BackupIo runs off the main thread; TextSizePrefs is
 * synchronized). A restored value bumps TextSizePrefs.generation, so every open screen — Settings too — picks it up the
 * next time it resumes.
 */
object TextSizeBackup {
    fun bind(app: Context): DisplayPrefsPort = object : DisplayPrefsPort {
        override fun textSize(): String = TextSizePrefs.get(app).name

        override fun setTextSize(name: String) {
            if (name !in BackupIo.TEXT_SIZES) return
            TextSizePrefs.set(app, TextSizePrefs.parse(name))
        }
    }
}
