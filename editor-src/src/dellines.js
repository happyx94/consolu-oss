// Consolu editor (Lu Labs), 1.2.23 lane C57-B (scope i): Delete lines for config files. Pure (no DOM, no CodeMirror) so
// tools/dellines_js_test.mjs runs it on plain node. Why: the most common config edit after changing a value is removing a
// directive (a stale proxy_set_header, an old ports: entry, a ListenAddress); on a phone that is a fiddly long-press +
// drag to select exactly one whole line including its line break. One tap removes the lines the carets / selections
// touch, as ONE undo step, and the native side offers Undo on the snack.
// Rules (like the "delete line" of common code editors):
//  - every range takes the lines it touches; a range that ends at a line start doesn't take that line;
//  - ranges whose lines touch or overlap merge into one block (dup.js mergeRanges);
//  - a block is removed with ONE line break: the one after it, or — for a block that reaches the last line — the one
//    before it, so no empty line is left behind; deleting every line leaves an empty document;
//  - afterwards each caret sits at the start of the line that followed its block (or the end of the line before it
//    when the block was at the end of the file).
// planDelete(lines, ranges) works on 0-based line indexes and in-line columns, with document offsets computed from
// `lines` joined by "\n":
//   → { blocks: [{ start, end, from, to }], lines: <deleted line count>, carets: [<offset after the change>] }
import { mergeRanges } from "./dup.js";

export function lineStarts(lines) {
  const out = [];
  let at = 0;
  for (const l of lines) { out.push(at); at += l.length + 1; }
  return out;
}

export function planDelete(lines, ranges) {
  if (!Array.isArray(lines) || !lines.length) return { blocks: [], lines: 0, carets: [] };
  // a reversed range (anchor after head) is put in order first, so its end column is the one at its end
  const ordered = (ranges || []).map(r => (r && (r.toLine < r.fromLine || (r.toLine === r.fromLine && r.toCol < r.fromCol)))
    ? { fromLine: r.toLine, fromCol: r.toCol, toLine: r.fromLine, toCol: r.fromCol } : r);
  const merged = mergeRanges(ordered).filter(([a, b]) => a >= 0 && b < lines.length);
  const starts = lineStarts(lines);
  const total = starts[lines.length - 1] + lines[lines.length - 1].length; // document length
  const blocks = [];
  let count = 0;
  for (const [start, end] of merged) {
    let from, to;
    if (end < lines.length - 1) { from = starts[start]; to = starts[end + 1]; }
    else if (start > 0) { from = starts[start] - 1; to = total; }
    else { from = 0; to = total; }
    // 1.2.23 C57-B2 (rev-vc70 NIT-3): nothing to remove (the only line of an empty document) → no block, not counted,
    // so the native side shows no "Deleted 1 line" snack with a dead Undo
    if (from === to) continue;
    blocks.push({ start, end, from, to });
    count += end - start + 1;
  }
  // carets: the position where each block was, mapped through the earlier deletions
  const carets = [];
  let removed = 0;
  for (const b of blocks) {
    carets.push(b.from - removed);
    removed += b.to - b.from;
  }
  return { blocks, lines: count, carets };
}

export function applyDelete(text, plan) {
  let out = text;
  for (let i = plan.blocks.length - 1; i >= 0; i--) { const b = plan.blocks[i]; out = out.slice(0, b.from) + out.slice(b.to); }
  return out;
}
