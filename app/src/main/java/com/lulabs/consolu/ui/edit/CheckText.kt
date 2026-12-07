package com.lulabs.consolu.ui.edit

/**
 * 1.2.19 C53-B (scope d): zh-TW text for the parser detail of Check syntax / Review / a blocked save's local check. The
 * framing around it ("Line %1$d: %2$s", "Check failed", Go to line…) was already localized (ed_check_*); the detail itself
 * comes from the editor bundle and is English: our own JSON scanner (editor-src/src/check.js), js-yaml 5.5.0's `reason`
 * and the first line of smol-toml 1.9.1's message. Those are FIXED sets, so every known message has a zh-TW line here
 * (exact match, a few known prefixes). A message not in the table (a future library version, a templated js-yaml text
 * that quotes a tag name) stays English — [zh] returns null and the caller shows the original. Pure (no android.*);
 * pinned by tools/fix81_test.sh (every err("…") literal in check.js has an entry).
 * C53-B2 (rev-vc66 NIT-3): tools/fix82_test.sh also reads js-yaml's dist and pins every fixed throwError reason.
 * 1.2.20 C54-B (scope f): js-yaml's TEMPLATED reasons (a tag, an alias name or a limit quoted inside) get zh-TW too via
 * [TEMPLATES] — a finite list read from the shipped bundle; the quoted part is kept as it is. A cut message (check.js
 * MAX_MSG) or any other text stays English. Also the 6 fixed texts js-yaml's own types return (ordered map / pairs / set).
 * Pinned by tools/fix83_test.sh (every templated reason in the shipped bundle has a template).
 */
object CheckText {

    /** The zh-TW line for [message], or null when it isn't a known parser message (show it as it is). */
    fun zh(message: String?): String? {
        val m = message?.trim() ?: return null
        if (m.isEmpty()) return null
        EXACT[m]?.let { return it }
        for ((p, z) in PREFIX) if (m.startsWith(p) && m.length > p.length) return z + m.substring(p.length)
        for ((re, z) in TEMPLATES) {
            val g = re.matchEntire(m) ?: continue
            var out = z
            for (i in 1 until g.groupValues.size) out = out.replace("{$i}", g.groupValues[i])
            return out
        }
        return null
    }

    /** [message] for a zh-TW screen ([zhUi]): its translation when known, else the original. */
    fun show(message: String, zhUi: Boolean): String = if (zhUi) zh(message) ?: message else message

    /**
     * C54-B (scope f): js-yaml 5.5.0's templated reasons, whole-message regexes → zh-TW with {1}, {2} = the quoted parts.
     * The source templates (js-yaml.mjs) are listed beside each so tools/fix83_test.sh can tie them to the shipped bundle.
     */
    val TEMPLATES: List<Pair<Regex, String>> = listOf(
        // `cannot resolve a node with !<${s}> explicit tag`
        Regex("cannot resolve a node with !<(.+)> explicit tag") to "無法解析帶有明確標籤 !<{1}> 的節點",
        // `unknown scalar tag !<${s}>` / `unknown sequence tag !<${r}>` / `unknown mapping tag !<${r}>`
        Regex("unknown scalar tag !<(.+)>") to "不認得的純量標籤 !<{1}>",
        Regex("unknown sequence tag !<(.+)>") to "不認得的序列標籤 !<{1}>",
        Regex("unknown mapping tag !<(.+)>") to "不認得的對應標籤 !<{1}>",
        // `merge keys exceeded maxTotalMergeKeys (${t.maxTotalMergeKeys})`
        Regex("merge keys exceeded maxTotalMergeKeys \\((\\d+)\\)") to "合併鍵超過上限 maxTotalMergeKeys（{1}）",
        // `aliases exceeded maxAliases (${i.maxAliases})`
        Regex("aliases exceeded maxAliases \\((\\d+)\\)") to "別名數量超過上限 maxAliases（{1}）",
        // `nesting exceeded maxDepth (${t.maxDepth})`
        Regex("nesting exceeded maxDepth \\((\\d+)\\)") to "巢狀層數超過上限 maxDepth（{1}）",
        // `unidentified alias "${r}"`
        Regex("unidentified alias \"(.*)\"") to "找不到別名「{1}」",
        // `recursive alias "${r}" is not supported for tag ${s.tag.tagName} because it uses finalize()`
        Regex("recursive alias \"(.*)\" is not supported for tag (.+) because it uses finalize\\(\\)") to
            "標籤 {2} 不支援遞迴別名「{1}」（它使用 finalize()）",
        // `tag name cannot contain such characters: ${h}`
        Regex("tag name cannot contain such characters: (.+)") to "標籤名稱不能包含這些字元：{1}",
        // `undeclared tag handle "${o}"`
        Regex("undeclared tag handle \"(.*)\"") to "未宣告的標籤代稱「{1}」",
        // `there is a previously declared suffix for "${r}" tag handle`
        Regex("there is a previously declared suffix for \"(.*)\" tag handle") to "標籤代稱「{1}」先前已宣告過後綴",
    )

    /** Known prefixes (the rest is quoted text from the parser, e.g. a character it found). */
    val PREFIX: List<Pair<String, String>> = listOf(
        "expected the node content, but found " to "這裡應該有內容，卻遇到 ",
    )

    val EXACT: Map<String, String> = linkedMapOf(
        // ---- JSON: our own scanner (editor-src/src/check.js)
        "Bad \\u escape: it needs 4 hex digits" to "\\u 跳脫字元有誤：後面需要 4 個十六進位數字",
        "Unknown escape sequence in a string" to "字串裡有不認得的跳脫字元",
        "Line break inside a string (use \\n)" to "字串裡有換行（請改用 \\n）",
        "Control character inside a string" to "字串裡有控制字元",
        "Unterminated string: a closing \" is missing" to "字串沒有結束：少了收尾的 \"",
        "Invalid number" to "數字格式不正確",
        "The file is empty: JSON needs a value" to "檔案是空的：JSON 至少需要一個值",
        "Unexpected end of the file: a value is missing" to "檔案意外結束：少了一個值",
        "A value is missing here (trailing comma?)" to "這裡少了一個值（多了結尾的逗號？）",
        "A value is missing before this comma" to "這個逗號前面少了一個值",
        "Strings must use double quotes" to "字串必須用雙引號",
        "Comments are not allowed in JSON" to "JSON 不能有註解",
        "Unexpected character: a value is expected" to "意外的字元：這裡應該是一個值",
        "Unexpected end of the file inside an object: } is missing" to "物件還沒結束檔案就結束了：少了 }",
        "Trailing comma before }" to "} 前面多了一個逗號",
        "Property names must use double quotes" to "屬性名稱必須用雙引號",
        "Expected a property name in double quotes" to "這裡應該是用雙引號括起來的屬性名稱",
        "Expected : after the property name" to "屬性名稱後面應該有 :",
        "Unexpected text after the end of the JSON value" to "JSON 值結束後還有多餘的文字",
        "Unexpected end of the file: } is missing" to "檔案意外結束：少了 }",
        "Unexpected end of the file: ] is missing" to "檔案意外結束：少了 ]",
        "Trailing comma before ]" to "] 前面多了一個逗號",
        "Expected , or } after the value" to "值的後面應該是 , 或 }",
        "Expected , or ] after the value" to "值的後面應該是 , 或 ]",
        "Invalid JSON" to "JSON 格式不正確",
        "Unsupported format" to "不支援這種格式",
        // ---- YAML: js-yaml 5.5.0 `reason` (fixed texts)
        "Invalid YAML" to "YAML 格式不正確",
        "custom tags not checked" to "自訂標籤沒有檢查",
        "TAG directive accepts exactly two arguments" to "%TAG 指令需要剛好兩個參數",
        "YAML directive accepts exactly one argument" to "%YAML 指令需要剛好一個參數",
        "a line break is expected" to "這裡應該換行",
        "a whitespace character is expected after the key-value separator within a block mapping" to "鍵值分隔符號 : 後面需要一個空白",
        "alias node should not have any properties" to "別名節點不能有屬性",
        "bad explicit indentation width of a block scalar; it cannot be less than one" to "區塊純量指定的縮排寬度不正確：不能小於 1",
        "bad indentation of a mapping entry" to "對應項目的縮排不正確",
        "bad indentation of a sequence entry" to "清單項目的縮排不正確",
        "can not read a block mapping entry; a multiline key may not be an implicit key" to "無法讀取對應項目：多行的鍵不能當隱含鍵",
        "can not read a document" to "無法讀取文件",
        "deficient indentation" to "縮排不夠",
        "directive name must not be less than one character in length" to "指令名稱至少要有一個字元",
        "directives end mark is expected" to "這裡應該有指令結束標記 ---",
        "duplication of %YAML directive" to "%YAML 指令重複了",
        "duplication of a tag property" to "標籤屬性重複了",
        "duplication of an anchor property" to "錨點屬性重複了",
        "end of the stream or a document separator is expected" to "這裡應該是檔案結尾或文件分隔符號",
        "expected ':' after a mapping key" to "對應的鍵後面應該有 :", // C53-B2 (rev-vc66 NIT-3)
        "expected hexadecimal character" to "這裡應該是十六進位字元",
        "expected valid JSON character" to "這裡應該是有效的 JSON 字元",
        "ill-formed argument of the YAML directive" to "%YAML 指令的參數格式不正確",
        "ill-formed tag handle (first argument) of the TAG directive" to "%TAG 指令的標籤代號（第一個參數）格式不正確",
        "ill-formed tag prefix (second argument) of the TAG directive" to "%TAG 指令的標籤前綴（第二個參數）格式不正確",
        "missed comma between flow collection entries" to "行內集合的項目之間少了逗號",
        "name of an alias node must contain at least one character" to "別名名稱至少要有一個字元",
        "name of an anchor node must contain at least one character" to "錨點名稱至少要有一個字元",
        "named tag handle cannot contain such characters" to "具名標籤代號不能有這些字元",
        "repeat of a chomping mode identifier" to "區塊純量的結尾換行模式重複了",
        "repeat of an indentation width identifier" to "區塊純量的縮排寬度重複了",
        "tab characters must not be used in indentation" to "縮排不能用 Tab 字元",
        "tag suffix cannot contain exclamation marks" to "標籤後綴不能有驚嘆號",
        "tag suffix cannot contain flow indicator characters" to "標籤後綴不能有 , [ ] { } 這類字元",
        "the stream contains non-printable characters" to "檔案裡有無法顯示的字元",
        "unacceptable YAML version of the document" to "不支援這個文件的 YAML 版本",
        "unexpected end of the document within a double quoted scalar" to "雙引號字串還沒結束文件就結束了",
        "unexpected end of the document within a single quoted scalar" to "單引號字串還沒結束文件就結束了",
        "unexpected end of the stream within a double quoted scalar" to "雙引號字串還沒結束檔案就結束了",
        "unexpected end of the stream within a flow collection" to "行內集合還沒結束檔案就結束了",
        "unexpected end of the stream within a single quoted scalar" to "單引號字串還沒結束檔案就結束了",
        "unexpected end of the stream within a verbatim tag" to "逐字標籤還沒結束檔案就結束了",
        "unknown escape sequence" to "不認得的跳脫字元",
        "abnormal merge sequence size" to "合併清單的大小異常",
        "cannot merge mappings; the provided source object is unacceptable" to "無法合併對應：提供的來源不能合併",
        "duplicated mapping key" to "鍵重複了",
        "incomplete mapping pair in event stream" to "對應項目不完整",
        // C54-B (scope f): js-yaml 5.5.0's own types (!!omap / !!pairs / !!set / map keys)
        "cannot resolve an ordered map item" to "無法解析有序對應（!!omap）的項目",
        "duplicate key in ordered map" to "有序對應（!!omap）裡的鍵重複了",
        "cannot resolve a pairs item" to "無法解析鍵值對清單（!!pairs）的項目",
        "object-based map does not support complex keys" to "這種對應不支援複合鍵",
        "cannot resolve a set item" to "無法解析集合（!!set）的項目",
        "nested arrays are not supported inside keys" to "鍵裡不支援巢狀陣列",
        // ---- TOML: smol-toml 1.9.1 (first line, "Invalid TOML document: " removed) + our own text
        "Invalid TOML" to "TOML 格式不正確",
        "Line break inside a string: a closing quote is missing" to "字串裡有換行：少了收尾的引號",
        "control characters are not allowed in comments" to "註解裡不能有控制字元",
        "control characters are not allowed in strings" to "字串裡不能有控制字元",
        "document contains an unsafe property" to "文件裡有不安全的屬性",
        "document contains excessively nested structures. aborting." to "文件的巢狀層數太深，已停止檢查",
        "each key-value declaration must be followed by an end-of-line" to "每個鍵值宣告後面都要換行",
        "expected comma or end of structure" to "這裡應該是逗號或結構的結尾",
        "expected end of table array declaration" to "這裡應該是表格陣列宣告的結尾 ]]",
        "illegal character in key" to "鍵裡有不允許的字元",
        "illegal character in numeric literal" to "數字裡有不允許的字元",
        "illegal empty bare key" to "不能用空的裸鍵",
        "illegal leading zero" to "數字不能以 0 開頭",
        "illegal quoted key: multiline strings are not allowed" to "引號鍵不正確：不能用多行字串",
        "illegal underscore" to "底線位置不正確",
        "incomplete key-value: cannot find end of key" to "鍵值不完整：找不到鍵的結尾",
        "integer value cannot be represented losslessly" to "整數太大，無法精確表示",
        "invalid date" to "日期不正確",
        "invalid date-time: date part is malformed" to "日期時間不正確：日期部分格式有誤",
        "invalid date-time: time part is malformed" to "日期時間不正確：時間部分格式有誤",
        "invalid escape: only line-ending whitespace may be escaped" to "跳脫字元不正確：只有行尾的空白可以跳脫",
        "invalid non-hex character in unicode escape" to "Unicode 跳脫字元裡有非十六進位的字元",
        "invalid unicode escape" to "Unicode 跳脫字元不正確",
        "invalid value" to "值不正確",
        "trying to redefine an already defined table or value" to "重複定義了已經定義過的表格或值",
        "trying to redefine an already defined value" to "重複定義了已經定義過的值",
        "unexpected end of key" to "鍵意外結束",
        "unfinished array" to "陣列沒有結束",
        "unfinished numeric value" to "數字沒有結束",
        "unfinished string" to "字串沒有結束",
        "unfinished table" to "表格沒有結束",
        "unrecognised escape sequence" to "不認得的跳脫字元",
    )
}
