// Consolu editor (Lu Labs), 1.2.20 lane C54-B (scope i): Duplicate lines for config files. Pure (no DOM, no CodeMirror) so
// tools/dup_js_test.mjs runs it on plain node. Why: on a phone, "copy this directive and change the copy" (listen 80 →
// listen 443, one more proxy_set_header, a second server_name) is select + copy + move + new line + paste; with Comment it
// also gives the safe "keep the old line commented, edit a copy" habit. Token-free, so no wrong comment marker is possible.
// Rules (like the "copy line down" of common code editors):
//  - every selection range takes the lines it touches; a range that ends at a line start doesn't take that line;
//  - ranges whose lines touch or overlap merge into one block (each block is copied once);
//  - each block is inserted again right BELOW itself ("\n" + the block's text after its last line);
//  - every caret / selection moves into the copy (same column), so typing edits the copy and the original stays.
// planDuplicate(lines, ranges) works on 0-based line indexes and in-line columns:
//   ranges = [{ fromLine, fromCol, toLine, toCol }] (anchor-free; the editor maps positions itself with blockShift)
//   → { blocks: [{ start, end, insert, shift }] } where insert = text to add after line `end`, and shift = how many
//     characters any position inside that block moves (all earlier copies + its own copy + the "\n").

export function mergeRanges(ranges) {
  const spans = [];
  for (const r of ranges || []) {
    let a = r.fromLine, b = r.toLine;
    if (!(Number.isInteger(a) && Number.isInteger(b))) continue;
    if (b < a) { const t = a; a = b; b = t; }
    if (b > a && r.toCol === 0) b--; // ends at a line start: not that line
    spans.push([a, b]);
  }
  spans.sort((x, y) => x[0] - y[0] || x[1] - y[1]);
  const out = [];
  for (const s of spans) {
    const last = out[out.length - 1];
    if (last && s[0] <= last[1] + 1) last[1] = Math.max(last[1], s[1]);
    else out.push([s[0], s[1]]);
  }
  return out;
}

export function planDuplicate(lines, ranges) {
  if (!Array.isArray(lines) || !lines.length) return { blocks: [] };
  const merged = mergeRanges(ranges).filter(([a, b]) => a >= 0 && b < lines.length);
  const blocks = [];
  let before = 0;
  for (const [start, end] of merged) {
    const text = lines.slice(start, end + 1).join("\n");
    const insert = "\n" + text;
    before += insert.length;
    blocks.push({ start, end, insert, shift: before });
  }
  return { blocks };
}

/** Which block (index) a line belongs to, or -1. */
export function blockOf(blocks, line) {
  for (let i = 0; i < blocks.length; i++) if (line >= blocks[i].start && line <= blocks[i].end) return i;
  return -1;
}

/** Applies a plan to the lines (tests; the editor applies the same inserts as one transaction). */
export function applyDup(lines, plan) {
  const out = [];
  for (let i = 0; i < lines.length; i++) {
    out.push(lines[i]);
    const b = plan.blocks.find(x => x.end === i);
    if (b) for (const l of b.insert.slice(1).split("\n")) out.push(l);
  }
  return out;
}
