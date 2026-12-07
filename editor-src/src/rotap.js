// Consolu 1.2.37 (lane C72-B, phone report 1.2.36 row 12): touch double tap selects a word in READ-ONLY mode, and
// selection events go to logcat (offsets only, never text).
//
// Why the page has to do it: Blink only lets a TOUCH multi-tap select a word where the selection sits in editable
// content (third_party/blink/renderer/core/editing/selection_controller.cc HandleMousePressEvent: "Avoid double-tap
// touch gesture confusion by restricting multi-click side effects, e.g., word selection, to editable regions"). Read-only
// mounts CodeMirror with editable=false (contenteditable=false), so on the test phone a double tap selected nothing while edit
// mode and a long-press did. A mouse double click is not restricted, which is why the desk's dblclick rows passed.
//
// What it does: two touch taps (each shorter than LONG_MS and moving at most MOVE_PX) whose second press starts within
// DBL_MS of the first release and within SLOP_PX of it, on a read-only view, select the word under the second tap
// (CodeMirror's wordAt; on punctuation, the run of punctuation, e.g. `$[`; on whitespace or past the line's end,
// nothing — C72-F: the character under the finger decides, see charUnder / charRange). It runs on that tap's click (after Blink's own
// tap handling) or FALLBACK_MS after the release, whichever comes first. Edit mode is left to Blink (it already selects
// there). Selection only: no transaction changes the document, so the read-only guard never sees it. The selection is
// drawn by drawSelection / hangSelection and read by native's Copy (getSelection).
//
// Logging (`selLog` to native, which writes `sel: from=… to=… via=… ro=…` lines under ConsoluEditor): every change of
// the main selection that is not empty -> empty, coalesced to at most one message per LOG_MS (the last state wins, `n` =
// how many changes it stands for). `via` = dbl (a double tap: this page's, or Blink's in edit mode), long (a press held
// LONG_MS or more), key (a key within KEY_MS), ptr (mouse / pen), other. A double tap that finds no word sends
// `none: true`. Only numbers and these words leave the page.
import { ViewPlugin } from "@codemirror/view";
import { EditorSelection, EditorState, StateEffect, StateField } from "@codemirror/state";

export const DBL_MS = 400, SLOP_PX = 32, MOVE_PX = 12, LONG_MS = 400, FALLBACK_MS = 300, LOG_MS = 250, KEY_MS = 300;

// 1.2.38 C73-B (fix100 item 2, test phone N1: 3 of 9 read-only double taps ended caret-only `sel: from=25 to=25 via=dbl n=2`).
// Cause (desk repro): every caret-only result came right after a double tap that HAD selected the word
// (word, caret, word, caret … on the phone and at the desk, at any height). When the word is already selected, the first
// tap's DOM caret reaches CodeMirror late, as a `select` transaction read from the DOM AFTER this plugin's selection, and
// collapses it to the tap's caret. Now this plugin's selection is guarded for GUARD_MS: a selection-only `select*`
// transaction (not ours) that would collapse it to a caret inside it is replaced by the same selection (no change, no log).
export const GUARD_MS = 500;
const guardSet = StateEffect.define();
const guardField = StateField.define({
  create: () => null,
  update(g, tr) {
    for (const e of tr.effects) if (e.is(guardSet)) return e.value;
    return tr.docChanged ? null : g;
  },
});
export function guardKeeps(g, tr, now) {
  if (!g || !tr.selection || tr.docChanged || now > g.until) return false;
  if (tr.isUserEvent("select.dbltap") || !tr.isUserEvent("select")) return false;
  const cur = tr.startState.selection.main, m = tr.selection.main;
  return cur.from === g.from && cur.to === g.to && m.empty && m.head >= g.from && m.head <= g.to;
}
const guardFilter = EditorState.transactionFilter.of(tr => {
  const g = tr.startState.field(guardField, false);
  if (!guardKeeps(g, tr, performance.now())) return tr;
  return { selection: EditorSelection.single(g.from, g.to), userEvent: "select.dbltap.keep" };
});

const isWordCh = c => /[\p{L}\p{N}_]/u.test(c);
const isPunct = c => c !== undefined && c !== "" && !/\s/.test(c) && !isWordCh(c);

// 1.2.37 C72-F (rev-vc84 SHOULD-1): the range a double tap selects is decided by the CHARACTER under the finger, not by
// the caret boundary posAtCoords returns (that picked the word beside a single space, and the last word when the tap
// was right of a line's end). `ch` = that character's document position: a word character selects its word
// (CodeMirror's wordAt, kept only if it contains `ch`), punctuation selects its run; whitespace selects nothing (null).
export function charRange(state, ch) {
  const line = state.doc.lineAt(ch), t = line.text, i = ch - line.from;
  if (i < 0 || i >= t.length) return null;
  const c = t[i];
  if (/\s/.test(c)) return null;
  if (isPunct(c) && !(c >= "\uD800" && c <= "\uDFFF")) { // a surrogate pair goes to wordAt (whole clusters)
    let a = i, b = i + 1;
    while (a > 0 && isPunct(t[a - 1])) a--;
    while (b < t.length && isPunct(t[b])) b++;
    return { from: line.from + a, to: line.from + b };
  }
  const w = state.wordAt(ch);
  return w && !w.empty && w.from <= ch && ch < w.to ? { from: w.from, to: w.to } : null;
}

// the document position of the character under (x, y), or -1 (past a line's end, an empty line, below the last line).
// x: inside the character's box. y (C72-F2, rev-vc84b SHOULD-1): inside the character's ROW BAND, not its glyph box (that
// left the line's top and bottom leading, ~2 px each, selecting nothing): the band is the glyph box grown to the line
// height around its middle (so a wrapped line's visual rows each get their own band, and they tile), clipped to the
// line block under y.
export function charUnder(view, x, y) {
  const pos = view.posAtCoords({ x, y });
  if (pos == null) return -1;
  const lb = view.lineBlockAtHeight(y - view.documentTop);
  const lt = lb.top + view.documentTop, lbot = lb.bottom + view.documentTop;
  if (y < lt || y > lbot) return -1;
  const line = view.state.doc.lineAt(pos);
  for (const c of [pos, pos - 1]) {
    if (c < line.from || c >= line.to || c < lb.from || c >= lb.to) continue;
    const code = line.text.charCodeAt(c - line.from);
    if (code >= 0xDC00 && code <= 0xDFFF) continue; // the second half of a pair: its box is its first half's
    const a = view.coordsAtPos(c, 1), b = view.coordsAtPos(c + 1, -1);
    if (!a || !b) continue;
    const l = Math.min(a.left, b.left), r = Math.max(a.right, b.right);
    const top = Math.min(a.top, b.top), bot = Math.max(a.bottom, b.bottom);
    const mid = (top + bot) / 2, half = Math.max(view.defaultLineHeight, bot - top) / 2 + 0.5; // +0.5: rows overlap, never gap
    let bt = mid - half, bb = mid + half;
    if (bt <= lt + 1) bt = lt;   // first (or only) row: the line block's own top
    if (bb >= lbot - 1) bb = lbot; // last (or only) row: its own bottom
    if (x >= l && x <= r && y >= bt && y <= bb) return c;
  }
  return -1;
}

export function touchSelect(post) {
  return [guardField, guardFilter, ViewPlugin.fromClass(class {
    constructor(view) {
      this.view = view;
      this.down = null;      // the touch press in progress {x, y, t}
      this.lastTap = null;   // the last short touch tap {x, y, up}
      this.pending = null;   // a read-only double tap waiting for its click / fallback {x, y, up, timer}
      this.dblAt = -1e9;     // when the last double tap ended (any mode), for `via`
      this.longAt = -1e9;    // when a press reached LONG_MS
      this.keyAt = -1e9;
      this.ptrAt = -1e9;
      this.wasEmpty = view.state.selection.main.empty;
      this.log = null; this.logTimer = 0; this.lastPost = -1e9;
      const d = view.contentDOM, o = { passive: true, capture: true };
      this.h = {
        pointerdown: e => this.onDown(e), pointerup: e => this.onUp(e), pointercancel: () => { this.down = null; this.lastTap = null; },
        click: e => this.onClick(e), keydown: () => { this.keyAt = performance.now(); },
      };
      for (const k in this.h) d.addEventListener(k, this.h[k], o);
    }
    onDown(e) {
      const now = performance.now();
      if (e.pointerType !== "touch") { this.ptrAt = now; this.down = null; return; }
      if (!e.isPrimary) { this.down = null; this.lastTap = null; return; }
      this.down = { x: e.clientX, y: e.clientY, t: now };
    }
    onUp(e) {
      const d = this.down, now = performance.now();
      this.down = null;
      if (!d || e.pointerType !== "touch") return;
      if (now - d.t >= LONG_MS) { this.longAt = now; this.lastTap = null; return; }
      if (Math.hypot(e.clientX - d.x, e.clientY - d.y) > MOVE_PX) { this.lastTap = null; return; }
      const prev = this.lastTap;
      if (prev && d.t - prev.up <= DBL_MS && Math.hypot(d.x - prev.x, d.y - prev.y) <= SLOP_PX) {
        this.lastTap = null;
        this.dblAt = now;
        if (this.view.state.readOnly) {
          this.cancelPending();
          const p = { x: e.clientX, y: e.clientY, up: now, timer: 0 };
          p.timer = setTimeout(() => this.fire(p), FALLBACK_MS);
          this.pending = p;
        }
        return;
      }
      this.lastTap = { x: e.clientX, y: e.clientY, up: now };
    }
    onClick() { if (this.pending) this.fire(this.pending); }
    cancelPending() { if (this.pending) { clearTimeout(this.pending.timer); this.pending = null; } }
    fire(p) {
      if (this.pending !== p) return;
      this.cancelPending();
      const v = this.view;
      if (!v.state.readOnly) return;
      const ch = charUnder(v, p.x, p.y);
      const r = ch < 0 ? null : charRange(v.state, ch);
      if (!r) { this.queue({ none: true, via: "dbl", ro: true }, true); return; }
      v.dispatch({ selection: EditorSelection.single(r.from, r.to), userEvent: "select.dbltap",
        effects: guardSet.of({ from: r.from, to: r.to, until: performance.now() + GUARD_MS }) });
    }
    viaNow(u) {
      const now = performance.now();
      if (u.transactions.some(tr => tr.isUserEvent("select.dbltap")) || now - this.dblAt < 600) return "dbl";
      if (now - this.keyAt < KEY_MS) return "key";
      if ((this.down && now - this.down.t >= LONG_MS - 50) || now - this.longAt < 600) return "long";
      if (now - this.ptrAt < 600) return "ptr";
      return "other";
    }
    update(u) {
      if (this.down && performance.now() - this.down.t >= LONG_MS) this.longAt = performance.now();
      if (!u.selectionSet) return;
      const m = u.state.selection.main;
      if (m.empty && this.wasEmpty) return; // caret moves (typing, taps) are not selection events
      // fix100 item 2: a selection the guard kept (a late DOM caret replaced by the same range) is not a new event; a
      // repeated double tap on the same word still logs (one `sel:` line per double tap, as on vc84)
      if (u.transactions.some(tr => tr.isUserEvent("select.dbltap.keep"))
          && !u.transactions.some(tr => tr.isUserEvent("select.dbltap") && !tr.isUserEvent("select.dbltap.keep"))) return;
      this.wasEmpty = m.empty;
      this.queue({ from: m.from, to: m.to, via: this.viaNow(u), ro: u.state.readOnly }, false);
    }
    queue(msg, now) {
      const n = (this.log ? this.log.n : 0) + 1;
      this.log = Object.assign(msg, { n });
      if (this.logTimer) return;
      const wait = Math.max(0, LOG_MS - (performance.now() - this.lastPost));
      if (now && wait === 0) { this.flush(); return; }
      this.logTimer = setTimeout(() => this.flush(), wait);
    }
    flush() {
      this.logTimer = 0;
      const m = this.log;
      this.log = null;
      if (!m) return;
      this.lastPost = performance.now();
      post(Object.assign({ t: "selLog" }, m));
    }
    destroy() {
      this.cancelPending();
      clearTimeout(this.logTimer);
      this.log = null; // a hidden / closed tab's last change is not reported (it would carry the next tab's id)
      const d = this.view.contentDOM, o = { passive: true, capture: true };
      for (const k in this.h) d.removeEventListener(k, this.h[k], o);
    }
  })];
}
