package com.lulabs.consolu.wstest.unit

/** The adversarial argument corpus (lane ws-core05): every builder gets each of these as each user part. */
object WsCorpus {
    /** Accepted by WsQuote.checkArg (they must arrive byte-exact and never change the command's shape). */
    val ACCEPTED: List<String> = listOf(
        "'", "\"", "''", "\"\"", "'\"'\"'", "\\'", "a'b\"c\$d`e",
        "\$(id)", "\$(touch /tmp/ws-pwned)", "`id`", "`touch /tmp/ws-pwned`", "\${IFS}", "\$HOME", "\$0", "\$?",
        "; id", ";", "&&", "||", "a|b", "|", "a&b", "&", "a;b", "(", ")", "{", "}", "<", ">", ">out", "<in", "2>&1",
        "\\", "\\\\", "a\\b", "\\n", "\\0",
        "!", "!!", "!\$", "a!b", "%s%n", "%",
        "-", "--", "-rf", "-e", "--help", "-n 1", "--output=/tmp/x", "-c core.fsmonitor=touch",
        "a b", " lead", "trail ", "  ", "\t tab", "\u000b vt", "\u000c ff",
        "*", "?", "[a]", "**/x", "~", "~root", "#comment", "a#b", "=", "x=y", "PATH=/tmp",
        ":(top)", ":(glob)*", ":/", ".", "..", "../..",
        "中文路徑", "目錄/檔案 名.txt", "😀🎉", "e\u0301", "\u202Eevil\u202C.txt", "\u200F", "\u200B", "\uFEFFbom",
        "\u0007bell", "\u001b[31mred", "\u007fdel", "\u0085nel", "\u2028ls",
        "a".repeat(4096), "目".repeat(1365), "x/".repeat(2000) + "y",
    )

    /** Refused by every builder (WsArgError before any command exists). */
    val REFUSED: List<String> = listOf(
        "", "a\u0000b", "\u0000", "a\nb", "\n", "a\rb", "\r", "a\r\nb", "trail\n",
        "a".repeat(4097), "目".repeat(1366), "\uDC80bad", "x\uDCFFy", "\uD800", "a\uDFFF",
    )

    /** A benign stand-in with the same "has an upper-case letter" property (grep's smart case adds/drops -i). */
    fun benignFor(u: String): String = if (u.any { Character.isUpperCase(it) }) "Zqbenign9" else "zqbenign9"
}
