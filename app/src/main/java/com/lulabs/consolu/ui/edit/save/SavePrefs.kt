package com.lulabs.consolu.ui.edit.save

import android.content.Context
import android.content.SharedPreferences

/*
 * Consolu 0.3 "Edit" (lane editor-save): what Review remembers per host. Its own SharedPreferences file
 * ("consolu_edit"), so FilesHub's per-host prefs ("consolu_files") are never touched.
 *
 *  - The edited validator command template, per host + validator id (D-9: "the command is editable in Review and
 *    remembered per host + validator id"). An override equal to the default is removed, so a later default change
 *    reaches the user.
 *  - "Then offer a reload", per host + validator id (off sticks: someone who never reloads from the phone isn't asked
 *    again). "Keep a backup" and "Check the config" are NOT remembered: both start on for every save (D-7: a backup is
 *    the default; turning a safety net off is a one-save decision).
 *
 * Nothing here holds file content or secrets: only ids, command templates and booleans.
 */
internal class SavePrefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun command(hostId: String, validatorId: String): String? = sp.getString(cmdKey(hostId, validatorId), null)

    /** Saves [template] for this host + validator; [default] (or blank) clears the override. */
    fun setCommand(hostId: String, validatorId: String, template: String, default: String) {
        val t = template.trim()
        val e = sp.edit()
        if (t.isEmpty() || t == default.trim()) e.remove(cmdKey(hostId, validatorId)) else e.putString(cmdKey(hostId, validatorId), t)
        e.apply()
    }

    fun offerReload(hostId: String, validatorId: String): Boolean = sp.getBoolean(reloadKey(hostId, validatorId), true)

    fun setOfferReload(hostId: String, validatorId: String, on: Boolean) {
        sp.edit().putBoolean(reloadKey(hostId, validatorId), on).apply()
    }

    companion object {
        const val FILE = "consolu_edit"
        private fun cmdKey(h: String, v: String) = "cmd.$h.$v"
        private fun reloadKey(h: String, v: String) = "reload.$h.$v"
    }
}
