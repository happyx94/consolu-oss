// Consolu editor: change gutter vs the opened (or last saved) text.
// Line-level diff: common prefix/suffix trim, then Myers O(ND) on the middle with a work cap; beyond the cap the
// middle counts as one changed block (the native Review screen's core/edit LineDiff stays the authority).
import { StateField, StateEffect, RangeSet } from "@codemirror/state";
import { EditorView, Decoration, GutterMarker, gutter, gutterLineClass } from "@codemirror/view";

const WORK_CAP = 2e7;      // (N+M)·D budget for the middle region
const MAX_D = 4000;

function myersPairs(a, b) {
  // returns matched index pairs [[ai, bi], ...] ascending, or null when over budget
  const N = a.length, M = b.length;
  if (!N || !M) return [];
  const maxD = Math.min(MAX_D, N + M, Math.floor(WORK_CAP / (N + M + 1)) + 1);
  const off = maxD + 1;
  const v = new Int32Array(2 * maxD + 3);
  const trace = [];
  for (let d = 0; d <= maxD; d++) {
    trace.push(v.slice(off - d - 1, off + d + 2));
    for (let k = -d; k <= d; k += 2) {
      let x = (k === -d || (k !== d && v[off + k - 1] < v[off + k + 1])) ? v[off + k + 1] : v[off + k - 1] + 1;
      let y = x - k;
      while (x < N && y < M && a[x] === b[y]) { x++; y++; }
      v[off + k] = x;
      if (x >= N && y >= M) return backtrack(trace, N, M);
    }
  }
  return null;
}
function backtrack(trace, N, M) {
  const pairs = [];
  let x = N, y = M;
  for (let d = trace.length - 1; d >= 0; d--) {
    const t = trace[d], base = d + 1;                 // t[k + base] = V[k] at the start of round d
    const k = x - y;
    let prevK;
    if (d === 0) prevK = 0;
    else prevK = (k === -d || (k !== d && t[base + k - 1] < t[base + k + 1])) ? k + 1 : k - 1;
    const prevX = d === 0 ? 0 : t[base + prevK];
    const prevY = prevX - prevK;
    while (x > prevX && y > prevY) { x--; y--; pairs.push([x, y]); }
    if (d > 0) { x = prevX; y = prevY; }
  }
  pairs.reverse();
  return pairs;
}

/** Compares baseline lines with the doc; returns {runs:[{at, mod, add, del}], stats}. `at` = 0-based new line index. */
export function diffLines(oldLines, doc) {
  const n = doc.lines, m = oldLines.length;
  let pre = 0;
  while (pre < n && pre < m && doc.line(pre + 1).text === oldLines[pre]) pre++;
  let suf = 0;
  while (suf < n - pre && suf < m - pre && doc.line(n - suf).text === oldLines[m - 1 - suf]) suf++;
  const runs = [];
  if (pre === n && pre === m) return { runs, stats: { modified: 0, added: 0, removed: 0 } };
  const a = oldLines.slice(pre, m - suf);
  const b = [];
  for (let i = pre; i < n - suf; i++) b.push(doc.line(i + 1).text);
  let pairs = myersPairs(a, b);
  if (pairs === null) pairs = [];
  let pa = -1, pb = -1;
  pairs.push([a.length, b.length]);
  for (const [ca, cb] of pairs) {
    const del = ca - pa - 1, ins = cb - pb - 1;
    if (del > 0 || ins > 0) {
      const mod = Math.min(del, ins);
      runs.push({ at: pre + pb + 1, mod, add: ins - mod, del: del - mod });
    }
    pa = ca; pb = cb;
  }
  const stats = { modified: 0, added: 0, removed: 0 };
  for (const r of runs) { stats.modified += r.mod; stats.added += r.add; stats.removed += r.del; }
  return { runs, stats };
}

class ChangeMarker extends GutterMarker {
  constructor(kind) { super(); this.kind = kind; }
  eq(o) { return o.kind === this.kind; }
  toDOM() {
    const el = document.createElement("div");
    el.className = "cm-chg cm-chg-" + this.kind;
    el.setAttribute("aria-hidden", "true");
    return el;
  }
}
const MARK = { mod: new ChangeMarker("mod"), add: new ChangeMarker("add"), del: new ChangeMarker("del"), delEnd: new ChangeMarker("delEnd"), moddel: new ChangeMarker("moddel") };
const lineDeco = Decoration.line({ class: "cm-changedLine" });
const gutterCls = new (class extends GutterMarker { constructor() { super(); this.elementClass = "cm-changedGutter"; } })();

export const setChanges = StateEffect.define();
const empty = { markers: RangeSet.empty, lines: Decoration.none, gutters: RangeSet.empty };

export const changeField = StateField.define({
  create: () => empty,
  update(value, tr) {
    for (const e of tr.effects) if (e.is(setChanges)) return e.value;
    if (tr.docChanged) {
      return { markers: value.markers.map(tr.changes), lines: value.lines.map(tr.changes), gutters: value.gutters.map(tr.changes) };
    }
    return value;
  },
  provide: f => [EditorView.decorations.from(f, v => v.lines), gutterLineClass.from(f, v => v.gutters)],
});

/** Builds the decoration sets for a diff result against `doc`. Also returns 1-based first/last affected lines. */
export function buildChanges(doc, runs) {
  const marks = [], lines = [], guts = [];
  let first = 0, last = 0;
  const touch = ln => { if (!first || ln < first) first = ln; if (ln > last) last = ln; };
  for (const r of runs) {
    for (let i = 0; i < r.mod + r.add; i++) {
      const ln = r.at + i + 1;
      if (ln > doc.lines) break;
      const pos = doc.line(ln).from;
      const kind = i < r.mod ? "mod" : "add";
      const isLast = i === r.mod + r.add - 1;
      marks.push(((kind === "mod" && isLast && r.del > 0) ? MARK.moddel : MARK[kind]).range(pos));
      lines.push(lineDeco.range(pos));
      guts.push(gutterCls.range(pos));
      touch(ln);
    }
    if (r.mod + r.add === 0 && r.del > 0) {
      // pure removal: wedge at the top of the line that now follows it (or the bottom of the last line)
      const ln = r.at + 1;
      if (ln <= doc.lines) { marks.push(MARK.del.range(doc.line(ln).from)); touch(ln); }
      else { marks.push(MARK.delEnd.range(doc.line(doc.lines).from)); touch(doc.lines); }
    }
  }
  const sort = arr => arr.sort((x, y) => x.from - y.from);
  // Two markers can land on one line (a removal right after an added block): keep one per line, the stronger.
  const dedupe = arr => { const out = []; for (const r of sort(arr)) { if (out.length && out[out.length - 1].from === r.from) continue; out.push(r); } return out; };
  return {
    value: {
      markers: RangeSet.of(dedupe(marks)),
      lines: Decoration.set(dedupe(lines)),
      gutters: RangeSet.of(dedupe(guts)),
    },
    first, last,
  };
}

export const changeGutter = gutter({
  class: "cm-changeGutter",
  markers: v => v.state.field(changeField).markers,
  initialSpacer: () => MARK.add,
});
