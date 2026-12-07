// Lu Labs — Consolu 1.2.33 vc80, lane C68-B: fix96 goto — the vc79 test phone run-1 note (phone report 1.2.32 row 3, R2 G3
// `main.c:12:5: error: x`: the Go to line dialog stayed up with "Enter a line from 1 to 61.").
// EditorActivity.gotoLine() reads the field ONCE per Go tap (go(): EditLines.gotoTarget(f.value)) against a max fixed when
// the dialog opened (61 there), and never writes the field. So that error shows exactly when the field's text, at the tap,
// does not parse to a line in 1..max. These rows pin the parser side: the full text parses to 12:5 (closes the dialog) and
// every partial text the harness's text action could have left (each prefix, the empty field, a cleared-then-partial field)
// either parses (closes) or gives null (the error) — and which prefixes give null. Result: only a field holding "" … "main.c:"
// (≤ 7 of the 21 chars) gives that error, i.e. a Go tap before the injected text settled; no app path changes the text.
// All rows are [keep]: they pass on vc79 too (nothing in EditLines changed).
package com.lulabs.consolu.ui.edit

private var pass = 0
private var fail = 0
private fun eq(name: String, got: Any?, want: Any?) {
    if (got == want) { pass++; println("PASS [keep] $name") } else { fail++; println("FAIL [keep] $name: got $got want $want") }
}

fun main() {
    val full = "main.c:12:5: error: x"
    eq("goto: the run-1 text parses to 12:5", EditLines.gotoTarget(full), EditLines.GotoTarget(12, 5))
    eq("goto: with blanks round it", EditLines.gotoTarget("  $full  "), EditLines.GotoTarget(12, 5))
    eq("goto: empty field = null (the error)", EditLines.gotoTarget(""), null)
    eq("goto: null field = null (the error)", EditLines.gotoTarget(null), null)
    val nulls = ArrayList<Int>()
    for (k in 1..full.length) {
        val t = EditLines.gotoTarget(full.substring(0, k))
        if (t == null) nulls.add(k) else if (t.line < 1 || t.line > 61) { fail++; println("FAIL [keep] goto: prefix $k out of 1..61: $t") }
    }
    eq("goto: the prefixes giving null (the error) are exactly lengths 1..7 (\"m\" … \"main.c:\")", nulls, (1..7).toList())
    eq("goto: prefix \"main.c:1\" parses to line 1 (would close)", EditLines.gotoTarget("main.c:1")?.line, 1)
    eq("goto: prefix \"main.c:12\" parses to line 12", EditLines.gotoTarget("main.c:12")?.line, 12)
    // the 4 other run-1/run-2 texts that closed every time
    eq("goto: 42:7", EditLines.gotoTarget("42:7"), EditLines.GotoTarget(42, 7))
    eq("goto: 12:5:", EditLines.gotoTarget("12:5:")?.line, 12)
    eq("goto: line 8", EditLines.gotoTarget("line 8")?.line, 8)
    eq("goto: 17:5", EditLines.gotoTarget("17:5"), EditLines.GotoTarget(17, 5))
    // a text left over before the clear landed + the new text (clear racing the insert) still parses: the old case's
    // number leads, so it closes (no error) — the error needs a field without any leading number
    eq("goto: leftover \"17:5\" + new text parses (no error)", EditLines.gotoTarget("17:5" + full) != null, true)
    println("tags: keep $pass/$fail")
    println("FIX96 GOTO: $pass pass, $fail fail")
    if (fail > 0) kotlin.system.exitProcess(1)
}
