// Consolu editor (Lu Labs): hanging indent for soft-wrapped lines (UX review ux-0.3 S4, lane wrap03).
// With "Wrap long lines" on, a continuation row of a long line starts under the line's own text plus HANG_EXTRA
// columns, never at column 0: in nginx / YAML a continuation at column 0 reads like a new top-level directive or key.
// The 0.2 viewer (FileViewer.kt) and the Review diff (DiffView.kt) hang-indent through HangIndent (ScreenRules.kt):
// leading whitespace in columns (space 1, tab to the next tab stop), capped at MAX_FRAC = 0.4 of the row. The editor
// uses the same column rule and the same cap, plus 2 columns so a wrapped row also stands apart from a real next line
// at the same indent (`ssl_certificate` / `  /etc/nginx/ssl/api.crt;`).
//
// How: a line decoration gives each wrapped-mode line `--hang: Hch`; theme.js turns that into `padding-left: 8px + H`
// and `text-indent: -H`, so the first visual row starts where it always did (8 px) and every continuation row starts
// H further right. H already includes the cap, so CodeMirror sees every hang change as a decoration change and
// re-measures line heights in the same measure loop (a CSS-only cap changed heights behind CodeMirror's back: the
// gutter and the height map kept the old row count, measured in wrap03). Only lines in the rendered viewport are
// decorated, rebuilt on doc / viewport / wrap / tab-size change and whenever the row width in columns changes
// (geometry updates: first layout, rotation, font size). Decorations are memoised per H, so unchanged lines keep
// identical attributes and CodeMirror leaves their DOM alone.
//
// Tabs: Chromium measures tab stops from the line's content edge (after padding), so a hang that is not a multiple of
// the tab size shifts every tab on the first row (measured: `\tfoo` with a 6ch hang drew `foo` 2 columns early). A line
// that contains a tab gets H rounded UP to a multiple of the tab size and a cap rounded DOWN to one; its tabs then draw
// exactly as without the hang.
//
// Selection: CodeMirror draws a selection that continues from the row above from the line's left padding edge, so on a
// continuation row it would also paint the empty hang area. hangSelection is the same selection layer (same
// RectangleMarker.forRange pieces) with those pieces clipped to the hang start on continuation rows; theme.js hides
// drawSelection's own selection layer. Its left-edge rule (first line's padding-left + min(0, text-indent)) stays 8 px
// on every line, so nothing else moves.
import { ViewPlugin, Decoration, EditorView, layer, RectangleMarker, BlockType } from "@codemirror/view";
import { RangeSetBuilder } from "@codemirror/state";

/** Extra columns a continuation row sits right of the line's own text. */
export const HANG_EXTRA = 2;
/** Same cap as the native HangIndent.MAX_FRAC: the hang never takes more than this share of a row. */
export const HANG_MAX_FRAC = 0.4;
/** theme.js ".cm-line" padding: 0 14px 0 8px. */
export const LINE_PAD_LEFT = 8, LINE_PAD_RIGHT = 14;
/** Leading whitespace is scanned this far at most (anything deeper is capped anyway). */
const SCAN = 512;

/**
 * Display columns of the leading whitespace of [text] (space 1, tab to the next multiple of [tab]); -1 when the line
 * is blank or whitespace only (nothing wraps under it). Same rule as HangIndent.leadingCols.
 */
export function leadingCols(text, tab) {
  let c = 0;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    if (ch === 32) c++;
    else if (ch === 9) c = (Math.floor(c / tab) + 1) * tab;
    else return c;
  }
  return text.length >= SCAN ? c : -1;
}

/** Cap in columns for a row [rowCols] text columns wide (0 when unknown), as native HangIndent.hangCols. */
export function capCols(rowCols, tab) {
  if (!(rowCols > 0)) return { max: 0, maxT: 0 };
  const max = Math.floor(rowCols * HANG_MAX_FRAC);
  return { max, maxT: Math.floor(max / tab) * tab };
}

/** Final continuation indent in columns for [text] (0 = none). */
export function hangCols(text, tab, cap) {
  const lead = leadingCols(text, tab);
  if (lead < 0) return 0;
  if (text.indexOf("\t") >= 0) return Math.min(Math.ceil((lead + HANG_EXTRA) / tab) * tab, cap.maxT);
  return Math.min(lead + HANG_EXTRA, cap.max);
}

/** Wrap mode from the state (the same test CodeMirror uses for its first guess), so a setWrap reconfigure takes effect
 *  in the same update instead of after the next measure. */
export function wrapping(state) {
  return state.facet(EditorView.contentAttributes).some(v => typeof v != "function" && v.class == "cm-lineWrapping");
}

const memo = new Map();
function deco(n) {
  let d = memo.get(n);
  if (!d) memo.set(n, d = Decoration.line({ class: "cm-hang", attributes: { style: "--hang:" + n + "ch" } }));
  return d;
}

function build(view, cap) {
  if (!cap || !wrapping(view.state)) return Decoration.none;
  const b = new RangeSetBuilder();
  const doc = view.state.doc, tab = view.state.tabSize;
  const { from, to } = view.viewport;
  for (let pos = from; pos <= to;) {
    const line = doc.lineAt(pos);
    const n = hangCols(doc.sliceString(line.from, Math.min(line.to, line.from + SCAN)), tab, cap);
    if (n > 0) b.add(line.from, line.from, deco(n));
    pos = line.to + 1;
  }
  return b.finish();
}

/** Text columns per row, from the laid-out content width and CodeMirror's measured character width. */
function rowCols(view) {
  const cw = view.defaultCharacterWidth;
  return cw > 0 ? Math.floor((view.contentDOM.clientWidth - LINE_PAD_LEFT - LINE_PAD_RIGHT) / cw) : 0;
}

/** A no-op measure request: queued from a measure-loop update whose decorations changed row counts, it makes the
 *  same loop run once more, so line heights (gutter, height map) are re-measured in this frame, not the next one. */
const REMEASURE = { key: "cm-hang-remeasure", read() {} };

export const hangIndent = ViewPlugin.fromClass(class {
  constructor(view) {
    this.wrap = wrapping(view.state);
    this.cols = -1;   // unknown until the first measured geometry update
    this.cw = 0;
    this.cap = null;
    this.decorations = Decoration.none;
  }
  update(u) {
    const view = u.view, wrap = wrapping(u.state), tabChanged = u.startState.tabSize !== u.state.tabSize;
    let rebuild = u.docChanged || u.viewportChanged || wrap !== this.wrap || tabChanged;
    // The row width in columns changes only with geometry (first layout, resize, gutter width, font size), which
    // CodeMirror reports from its measure loop with layout clean. Never read while wrap is just turning on (the DOM
    // still has the unwrapped, as-wide-as-the-longest-line content box; the measure that follows reports the new width)
    // or on a doc change (geometryChanged is true for every keystroke; a real width change arrives as geometry later).
    let capChanged = false;
    if (wrap && this.wrap && !u.docChanged &&
        (u.geometryChanged || this.cols < 0 || this.cw !== view.defaultCharacterWidth || tabChanged)) {
      const cols = rowCols(view);
      if (cols !== this.cols || tabChanged) {
        const cap = cols > 0 ? capCols(cols, u.state.tabSize) : null;
        capChanged = !this.cap || !cap || cap.max !== this.cap.max || cap.maxT !== this.cap.maxT;
        this.cols = cols;
        this.cap = cap;
      }
      this.cw = view.defaultCharacterWidth;
    }
    if (rebuild || capChanged) this.decorations = build(view, this.cap);
    if (capChanged) view.requestMeasure(REMEASURE);
    this.wrap = wrap;
  }
}, { decorations: v => v.decorations });

// ---------- selection layer that respects the hang ----------
function lineHangPx(view, from, cache) {
  if (cache.has(from)) return cache.get(from);
  let px = 0;
  try {
    let el = view.domAtPos(from).node;
    if (el && el.nodeType === 3) el = el.parentNode;
    while (el && el !== view.contentDOM && !(el.classList && el.classList.contains("cm-line"))) el = el.parentNode;
    if (el && el.classList && el.classList.contains("cm-hang")) px = Math.max(0, parseFloat(getComputedStyle(el).paddingLeft) - LINE_PAD_LEFT);
  } catch (_) { px = 0; }
  cache.set(from, px);
  return px;
}

/**
 * Pieces that start at the line's left padding edge (CodeMirror's "this selection continues from the row above") are
 * split per line block; on a hanging line, the part below its first row starts at the hang instead.
 */
function clipToHang(view, markers) {
  if (!markers.length) return markers;
  // Same coordinate base as CodeMirror's own pieces (getBase in @codemirror/view: scroller rect minus scroll offset).
  const sd = view.scrollDOM, sr = sd.getBoundingClientRect();
  const baseLeft = sr.left - sd.scrollLeft * view.scaleX, baseTop = sr.top - sd.scrollTop * view.scaleY;
  const left0 = view.contentDOM.getBoundingClientRect().left - baseLeft + LINE_PAD_LEFT;
  const off = view.documentTop - baseTop;   // layer y - off = document height (lineBlockAtHeight)
  const cache = new Map();
  // Every visual row is one line-height tall (the placeholder boxes stay inside it, theme.js), so a line's first row
  // ends one defaultLineHeight below its block top; that is also where CodeMirror joins a top and bottom piece within
  // one line (midway between the rows' glyph boxes).
  const rowH = view.defaultLineHeight;
  const out = [];
  for (const m of markers) {
    if (m.width == null || Math.abs(m.left - left0) > 1) { out.push(m); continue; }
    const right = m.left + m.width, y1 = m.top + m.height;
    const segs = [];
    for (let y = m.top, guard = 0; y < y1 - 0.5 && guard < 2000; guard++) {
      const b = view.lineBlockAtHeight(y - off + 0.5);
      const bTop = b.top + off, bBot = b.bottom + off;
      const end = Math.min(y1, bBot);
      if (end <= y + 0.01) break;
      const h = b.type === BlockType.Text ? lineHangPx(view, b.from, cache) : 0;
      const firstEnd = bTop + rowH;
      if (h > 0 && bBot - bTop > rowH * 1.5 && end > firstEnd + 0.5) {
        if (y < firstEnd - 0.5) segs.push([m.left, y, firstEnd]);
        segs.push([Math.min(right, left0 + h), Math.max(y, firstEnd), end]);
      } else segs.push([m.left, y, end]);
      y = end;
    }
    if (!segs.length) { out.push(m); continue; }
    // merge neighbours with the same left edge back into one piece
    let cur = segs[0];
    for (let i = 1; i <= segs.length; i++) {
      const s = segs[i];
      if (s && Math.abs(s[0] - cur[0]) < 0.01 && Math.abs(s[1] - cur[2]) < 0.01) { cur = [cur[0], cur[1], s[2]]; continue; }
      out.push(new RectangleMarker("cm-selectionBackground", cur[0], cur[1], Math.max(0, right - cur[0]), cur[2] - cur[1]));
      cur = s;
    }
  }
  return out;
}

export const hangSelection = layer({
  above: false,
  markers(view) {
    const markers = [];
    for (const r of view.state.selection.ranges)
      if (!r.empty) for (const m of RectangleMarker.forRange(view, "cm-selectionBackground", r)) markers.push(m);
    return wrapping(view.state) ? clipToHang(view, markers) : markers;
  },
  update(u) {
    // as drawSelection's layer (geometry changes redraw every layer anyway), plus wrap / tab-size reconfigures
    return u.docChanged || u.selectionSet || u.viewportChanged || u.startState.tabSize !== u.state.tabSize ||
      wrapping(u.startState) !== wrapping(u.state);
  },
  // same class as drawSelection's layer, so the selection colours in theme.js apply unchanged; theme.js hides the
  // stock layer (`.cm-selectionLayer:not(.cm-hangSel)`). classList.add takes one token, hence the mount.
  class: "cm-selectionLayer",
  mount(dom) { dom.classList.add("cm-hangSel"); },
});
