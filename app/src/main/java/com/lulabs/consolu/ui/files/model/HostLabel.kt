package com.lulabs.consolu.ui.files.model

/*
 * files10 (Consolu 1.0, dev-emu-vc34 NIT N1): the server name Files shows in its header chip and in its ended /
 * reconnecting states. After a crash restart the session is gone with the old process, so the live name is empty
 * ("The session to  ended", ". Switch server"). Order: the live session's host → the saved host's current label (it
 * may have been renamed meanwhile) → the name saved with the screen (onSaveInstanceState) → null, and the screen says
 * "this server" / 「這台伺服器」 (p10f strings). Pure Kotlin (JVM-tested: test/jvm/files10/EndedLabelTest).
 */
object HostLabel {
    fun pick(sessionName: String?, storedName: String?, savedName: String?): String? =
        sequenceOf(sessionName, storedName, savedName).firstOrNull { !it.isNullOrBlank() }
}
