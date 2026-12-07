// kit10 lint_checks.sh self-test fixture (never compiled: lives under test/jvm/kit10/lint_fixture/, scanned only by
// tools/kit10_test.sh → `bash tools/lint_checks.sh test/jvm/kit10/lint_fixture`). Each BAD line must be reported.
package com.lulabs.consolu.ui.files

class BadAdapter {
    override fun getItemId(p: Int) = items[p].id                                   // BAD L1
}

class GoodAdapter {
    override fun getItemId(p: Int) = if (p in 0 until rows.size) rows[p].id else -1L  // ok (bounds)
}

fun scroll() {
    list.setSelection(keep)                                                         // BAD L2 (HIGH)
}

fun scrollGuarded() {
    if (rows.size > 0) list.setSelection(rows.size - 1)                             // ok (guard)
}

fun scrollTop() {
    list.setSelection(0)                                                            // L2-report (low)
}

fun scrollWaived() {
    // lint-ok: caller only passes an index found in the data
    list.setSelectionFromTop(row, 72)                                               // L2-report (waived)
}

fun labels() {
    row.contentDescription = "${name.text}, $state"                                 // BAD L3
    chip.contentDescription = listOf(a, b).joinToString("、")                        // BAD L3
    card.contentDescription = A11y.join(ctx, a, b)                                  // ok
}

fun images() {
    val close = ImageButton(ctx)                                                    // BAD L4
    close.setOnClickListener { dismiss() }
    val open = ImageView(ctx)                                                       // ok (labelled)
    open.setOnClickListener { go() }
    open.contentDescription = getString(R.string.cl_open)
}

fun visible() {
    title.text = "Connect now"                                                      // L5 (report)
    status.setText("正在連線")                                                       // L5 (report)
    keycap.text = "Ctrl"                                                            // ok (key cap)
    hint.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE        // BAD R-assertive
}
