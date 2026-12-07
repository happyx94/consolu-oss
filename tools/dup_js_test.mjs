// Consolu 1.2.20 lane C54-B (scope i): node test of editor-src/src/dup.js (mergeRanges / planDuplicate / blockOf / applyDup).
//   node tools/dup_js_test.mjs [path/to/dup.js]     exit 0 only when every check passes (a missing file = exit 2).
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";
import { existsSync } from "node:fs";
const src = resolve(process.argv[2] || new URL("../editor-src/src/dup.js", import.meta.url).pathname);
if (!existsSync(src)) { console.log("DUP JS: no " + src); process.exit(2); }
const { mergeRanges, planDuplicate, blockOf, applyDup } = await import(pathToFileURL(src).href);
let pass = 0, fail = 0;
const eq = (name, got, want) => {
  const g = JSON.stringify(got), w = JSON.stringify(want);
  if (g === w) pass++; else { fail++; console.log("FAIL " + name + "\n  got  " + g + "\n  want " + w); }
};
const caret = (l, c) => ({ fromLine: l, fromCol: c, toLine: l, toCol: c });
const sel = (a, ac, b, bc) => ({ fromLine: a, fromCol: ac, toLine: b, toCol: bc });
const run = (lines, ranges) => applyDup(lines, planDuplicate(lines, ranges));

// nginx: one directive under the caret
const ng = ["server {", "    listen 80;", "    server_name example.com;", "}"];
eq("caret on listen → listen copied below", run(ng, [caret(1, 6)]), ["server {", "    listen 80;", "    listen 80;", "    server_name example.com;", "}"]);
const p1 = planDuplicate(ng, [caret(1, 6)]);
eq("one block, insert = \\n + the line", p1.blocks.map(b => [b.start, b.end, b.insert]), [[1, 1, "\n    listen 80;"]]);
eq("shift = the copy's length (+1 newline)", p1.blocks[0].shift, "\n    listen 80;".length);
// a selection over 2 lines
eq("selection over 2 lines → both copied once", run(ng, [sel(1, 2, 2, 5)]),
  ["server {", "    listen 80;", "    server_name example.com;", "    listen 80;", "    server_name example.com;", "}"]);
// a selection ending at the next line's start doesn't take that line
eq("selection ending at a line start (col 0) leaves that line", run(ng, [sel(1, 0, 2, 0)]),
  ["server {", "    listen 80;", "    listen 80;", "    server_name example.com;", "}"]);
// several carets: separate blocks, each copied below itself; shifts accumulate
const multi = planDuplicate(ng, [caret(0, 0), caret(2, 3)]);
eq("two carets on lines 0 and 2 → two blocks", multi.blocks.map(b => [b.start, b.end]), [[0, 0], [2, 2]]);
eq("second block's shift includes the first copy", multi.blocks[1].shift, "\nserver {".length + "\n    server_name example.com;".length);
eq("two carets → both copied", applyDup(ng, multi), ["server {", "server {", "    listen 80;", "    server_name example.com;", "    server_name example.com;", "}"]);
// overlapping / touching ranges merge
eq("adjacent ranges merge", mergeRanges([caret(1, 0), caret(2, 0)]), [[1, 2]]);
eq("overlapping ranges merge", mergeRanges([sel(0, 0, 2, 1), sel(1, 0, 3, 1)]), [[0, 3]]);
eq("unsorted ranges sorted", mergeRanges([caret(3, 0), caret(0, 0)]), [[0, 0], [3, 3]]);
eq("reversed selection (to < from) is normalised", mergeRanges([sel(2, 1, 1, 1)]), [[1, 2]]);
// YAML / compose: indentation kept byte for byte
const y = ["services:", "  web:", "    ports:", "      - \"80:80\""];
eq("compose port line copied with its indent", run(y, [caret(3, 8)]), ["services:", "  web:", "    ports:", "      - \"80:80\"", "      - \"80:80\""]);
// last line without a trailing newline, empty line, tabs
eq("last line copied", run(["a", "b"], [caret(1, 1)]), ["a", "b", "b"]);
eq("empty line copied", run(["a", "", "b"], [caret(1, 0)]), ["a", "", "", "b"]);
eq("tabs kept", run(["\tlisten 80;"], [caret(0, 3)]), ["\tlisten 80;", "\tlisten 80;"]);
eq("a single empty document line", run([""], [caret(0, 0)]), ["", ""]);
// blockOf
eq("blockOf finds the block / -1", [blockOf(multi.blocks, 0), blockOf(multi.blocks, 1), blockOf(multi.blocks, 2)], [0, -1, 1]);
// guards
eq("no lines → nothing", planDuplicate([], [caret(0, 0)]), { blocks: [] });
eq("out-of-range line ignored", planDuplicate(["a"], [caret(5, 0)]), { blocks: [] });
eq("non-integer lines ignored", planDuplicate(["a"], [{ fromLine: "x", toLine: 0 }]), { blocks: [] });
eq("no ranges → nothing", planDuplicate(["a"], []), { blocks: [] });
// caret moves into the copy: position p in a block → p + shift lands on the same column of the copy
{
  const lines = ["server {", "    listen 80;", "}"], text = lines.join("\n");
  const plan = planDuplicate(lines, [caret(1, 11)]);
  const p = lines[0].length + 1 + 11; // offset of col 11 in line 1
  const out = applyDup(lines, plan).join("\n");
  const q = p + plan.blocks[0].shift;
  eq("caret maps into the copy at the same column", [out.slice(q - 11, q), out.charAt(q)], [text.slice(p - 11, p), text.charAt(p)]);
  const line2start = out.split("\n").slice(0, 2).join("\n").length + 1;
  eq("…on the copy (line 2), not the original", q >= line2start && q < line2start + lines[1].length + 1, true);
}

console.log(`DUP JS: ${pass} pass, ${fail} fail`);
process.exit(fail ? 1 : 0);
