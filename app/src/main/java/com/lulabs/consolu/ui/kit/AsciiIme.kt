package com.lulabs.consolu.ui.kit

import android.os.LocaleList
import android.widget.EditText
import java.util.Locale

/**
 * Lu Labs (Consolu 1.1, lane fix47 — dev-emu-vc44 N44-2): one rule for every ASCII-only field (addresses, usernames, ports
 * typed as text, paths, Access hostnames, Client IDs, the Hosts search / quick-connect field). In 繁體中文 Gboard opened such a
 * field in 注音, so `root@new.example` composed bopomofo and `@` came out full-width (＠). As the editor's Find field already
 * does (ui/edit/EditorFind.kt, ed10 O4), the field asks the keyboard for an English (en-US) layout whenever the app runs in a
 * language other than English ([AsciiImeRule.wants]). A hint only: the user can still switch layouts, and an IME that ignores
 * hints (Sogou) is unchanged. Input type, IME action and Enter handling are untouched.
 */
object AsciiIme {
    /** Pins [e]'s keyboard hint to en-US when the app's language isn't English. Idempotent; returns [e]. */
    fun pin(e: EditText): EditText {
        val lang = e.context.resources.configuration.locales[0]?.language
        if (AsciiImeRule.wants(lang)) e.imeHintLocales = LocaleList(Locale.US)
        return e
    }
}
