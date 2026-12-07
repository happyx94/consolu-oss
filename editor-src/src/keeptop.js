// Keep the reading position when soft wrap or the text size changes (RC14-P05, lane fix17).
//
// Bug: at line 200 of a 400-line file, turning 自動換行 (wrap) off jumped the view to lines 89–105 on the test phone (headless,
// bundle f6d1616f: 200 → 135). Cause, read from @codemirror/view 6.43.15's measure loop: a wrapping change rebuilds the
// height map, the rows that just got shorter make the browser clamp scrollTop, and CodeMirror's scroll-anchor
// correction then adds its (correct) difference to the clamped value instead of the one it measured, landing far above
// the anchor. A text-size change can do the same (smaller text = shorter document).
//
// Rule: right before the reconfigure, read the first FULLY visible line F and the gap between the top edge and F (the
// visible part of the line above it). Send the reconfigure together with a scroll snapshot for F (CodeMirror's own
// isSnapshot scroll target: once the new layout is measured it sets scrollTop = F's new top - margin, an absolute value,
// so the clamp no longer matters). The gap is kept, but never more than ~0.9 of one new row, so the line above F stays
// partly hidden and F is again the first fully visible line (it moves up by at most that trim). If no line starts on
// screen (deep inside one long wrapped line), the character at the top edge is kept at the top instead, its whole row
// visible (the glyph box is offset by the row's half-leading, lane fix17r). Two frames later
// (after the measure loop and any follow-up measure such as the hanging-indent cap): if the caret was fully on screen
// before and isn't now, scroll it back into view (nearest edge, one line of margin) — the only case where F moves.
// Effects only: no document change, never reaches the read-only guard, no message to native.
import { EditorView } from "@codemirror/view";
import { EditorSelection } from "@codemirror/state";

let gen = 0; // a newer reconfigure supersedes the pending caret check of an older one
let caretPending = false; // that older check was still owed (the caret was on screen before the older reconfigure)

/** Layout reads only (call outside an update). */
export function readingPosition(view) {
  view.lineBlockAtHeight(0); // flushes a measure still pending from a previous reconfigure before anything is read
  const sd = view.scrollDOM, doc = view.state.doc;
  const box = sd.getBoundingClientRect();
  const visTop = box.top + sd.clientTop, visH = sd.clientHeight;
  const hTop = visTop - view.documentTop; // the visible top edge in height-map coordinates
  const P = sd.scrollTop - hTop; // scrollTop minus height-map offset (the content's top padding)
  let b = view.lineBlockAtHeight(Math.max(0, hTop));
  if (b.top < hTop - 0.5 && b.to < doc.length) b = view.lineBlockAt(b.to + 1); // partly hidden: the next line is F
  const row = view.defaultLineHeight;
  const gap = Math.max(0, b.top - hTop);
  let charPos = -1, lead = 0;
  if (gap > visH - row) { // no line starts on screen: keep the text at the top edge instead
    const cr = view.contentDOM.getBoundingClientRect();
    const p = view.posAtCoords({ x: cr.left + 12, y: visTop + Math.min(row / 2, 6) }, false);
    if (typeof p === "number") {
      charPos = p;
      // the glyph box sits centred in its row (CSS half-leading); keep the whole ROW at the top, not just the glyphs
      const cc = view.coordsAtPos(p, 1);
      if (cc && cc.bottom > cc.top) lead = Math.max(0, (row - (cc.bottom - cc.top)) / 2);
    }
  }
  const sel = view.state.selection.main;
  let caretVisible = false;
  const c = view.coordsAtPos(sel.head, sel.assoc || 1);
  if (c) caretVisible = c.top >= visTop - 1 && c.bottom <= visTop + visH + 1;
  return { pos: b.from, line: doc.lineAt(b.from).number, gap, P, charPos, lead, row, scrollLeft: sd.scrollLeft, caretVisible };
}

/** The scroll effect that brings the reading position back once the new layout is measured. */
function restoreEffect(view, rp, newRow, scrollLeft) {
  if (rp.charPos >= 0) {
    const lead = rp.row > 0 ? rp.lead * (newRow / rp.row) : 0; // same font metrics, scaled with the text size
    return EditorView.scrollIntoView(rp.charPos, { y: "start", yMargin: Math.ceil(lead + 0.5) });
  }
  const gap = Math.min(rp.gap, Math.max(0, newRow * 0.9));
  const snap = view.scrollSnapshot(); // public API; its value is CodeMirror's ScrollTarget with isSnapshot = true
  const T = snap && snap.value && snap.value.isSnapshot === true ? snap.value.constructor : null;
  // snapshot convention: scrollTop = lineBlockAt(pos).top - yMargin, so yMargin = wanted gap - P
  if (T) return snap.type.of(new T(EditorSelection.cursor(rp.pos), "start", "start", gap - rp.P, scrollLeft, true));
  // fallback (only if a future CodeMirror changes the snapshot's shape): the public scroll target, F at the top edge
  return EditorView.scrollIntoView(rp.pos, { y: "start", yMargin: 0 });
}

/** Dispatch `effects` (a reconfigure that changes line heights) keeping the reading position.
 *  opts.rowScale = new row height / old (text size ratio; 1 for wrap), opts.scrollLeft = horizontal offset afterwards. */
export function reconfigureKeepingTop(view, effects, opts = {}) {
  const rp = readingPosition(view);
  const wantCaret = rp.caretVisible || caretPending; // back-to-back toggles: the first one's caret promise carries over
  const my = ++gen;
  const newRow = rp.row * (typeof opts.rowScale === "number" && opts.rowScale > 0 ? opts.rowScale : 1);
  const left = typeof opts.scrollLeft === "number" ? opts.scrollLeft : rp.scrollLeft;
  view.dispatch({ effects: [].concat(effects, restoreEffect(view, rp, newRow, left)) });
  caretPending = wantCaret;
  if (!wantCaret) return rp;
  const win = view.dom.ownerDocument.defaultView || window;
  win.requestAnimationFrame(() => win.requestAnimationFrame(() => {
    if (my !== gen || !view.dom.isConnected) return;
    caretPending = false;
    if (readingPosition(view).caretVisible) return;
    view.dispatch({ effects: EditorView.scrollIntoView(view.state.selection.main.head, { y: "nearest", yMargin: Math.round(view.defaultLineHeight) }) });
  }));
  return rp;
}

/** A fresh view (init) supersedes any pending caret check. */
export function cancelKeepTop() { gen++; caretPending = false; }
