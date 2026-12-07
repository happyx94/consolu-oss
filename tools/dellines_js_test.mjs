// Consolu 1.2.23 lane C57-B (scope i): node test of editor-src/src/dellines.js (lineStarts / planDelete / applyDelete).
//   node tools/dellines_js_test.mjs [path/to/dellines.js]     exit 0 only when every check passes (a missing file = exit 2).
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";
import { existsSync } from "node:fs";
const src = resolve(process.argv[2] || new URL("../editor-src/src/dellines.js", import.meta.url).pathname);
if (!existsSync(src)) { console.log("DELLINES JS: no " + src); process.exit(2); }
const { lineStarts, planDelete, applyDelete } = await import(pathToFileURL(src).href);
let pass = 0, fail = 0;
const eq = (name, got, want) => {
  const g = JSON.stringify(got), w = JSON.stringify(want);
  if (g === w) pass++; else { fail++; console.log("FAIL " + name + "\n  got  " + g + "\n  want " + w); }
};
const caret = (l, c) => ({ fromLine: l, fromCol: c, toLine: l, toCol: c });
const sel = (a, ac, b, bc) => ({ fromLine: a, fromCol: ac, toLine: b, toCol: bc });
const del = (text, ranges) => { const L = text.split("\n"); const p = planDelete(L, ranges); return { out: applyDelete(text, p), p }; };

const conf = "server {\n    listen 80;\n    proxy_set_header X-Old 1;\n    root /srv;\n}";
eq("lineStarts", lineStarts(conf.split("\n")), [0, 9, 24, 54, 69]);
let r = del(conf, [caret(2, 5)]);
eq("caret on a middle line: that line + its newline go", r.out, "server {\n    listen 80;\n    root /srv;\n}");
eq("count 1", r.p.lines, 1);
eq("caret lands at the start of the next line", r.p.carets, [24]);
eq("next line starts at the caret", r.out.slice(r.p.carets[0]).startsWith("    root"), true);
r = del(conf, [caret(4, 1)]);
eq("last line: the newline BEFORE it goes (no empty line left)", r.out, "server {\n    listen 80;\n    proxy_set_header X-Old 1;\n    root /srv;");
eq("last line: caret at the end of the previous line", r.p.carets, [r.out.length]);
r = del(conf, [caret(0, 0)]);
eq("first line", r.out, "    listen 80;\n    proxy_set_header X-Old 1;\n    root /srv;\n}");
eq("first line caret 0", r.p.carets, [0]);
r = del(conf, [sel(1, 2, 3, 4)]);
eq("selection over 3 lines", [r.out, r.p.lines], ["server {\n}", 3]);
r = del(conf, [sel(1, 0, 3, 0)]);
eq("selection ending at a line start leaves that line", [r.out, r.p.lines], ["server {\n    root /srv;\n}", 2]);
r = del(conf, [sel(3, 4, 1, 0)]);
eq("reversed selection", r.p.lines, 3);
r = del(conf, [caret(1, 0), caret(3, 0)]);
eq("two carets, two blocks", [r.out, r.p.lines], ["server {\n    proxy_set_header X-Old 1;\n}", 2]);
eq("two carets: each lands where its line was", r.p.carets, [9, 9 + "    proxy_set_header X-Old 1;\n".length]);
r = del(conf, [caret(1, 0), caret(2, 3)]);
eq("adjacent carets merge into one block", [r.p.blocks.length, r.p.lines, r.out], [1, 2, "server {\n    root /srv;\n}"]);
r = del(conf, [caret(2, 0), caret(2, 5)]);
eq("two carets on one line delete it once", r.p.lines, 1);
r = del(conf, [sel(0, 0, 4, 1)]);
eq("every line → empty document", [r.out, r.p.lines, r.p.carets], ["", 5, [0]]);
r = del("only", [caret(0, 2)]);
eq("single-line document → empty", [r.out, r.p.lines], ["", 1]);
r = del("a\n", [caret(1, 0)]);
eq("empty last line after a trailing newline", r.out, "a");
r = del("a\n\nb", [caret(1, 0)]);
eq("a blank line", r.out, "a\nb");
eq("empty input", planDelete([], [caret(0, 0)]), { blocks: [], lines: 0, carets: [] });
eq("out-of-range range ignored", planDelete(["a", "b"], [caret(5, 0)]).lines, 0);
r = del("x\r\ny", [caret(0, 0)]);
eq("a stray CR stays with its line text (page text is LF only)", r.out, "y");
r = del(conf, [caret(1, 0), caret(4, 0)]);
eq("a middle block + the last line", r.out, "server {\n    proxy_set_header X-Old 1;\n    root /srv;");
eq("text of lines not touched never changes", del(conf, [caret(2, 0)]).out.split("\n").every(l => conf.split("\n").includes(l)), true);
// 1.2.23 C57-B2 (rev-vc70 NIT-3): a one-line EMPTY document has nothing to delete → no block, 0 lines (no snack / Undo)
eq("empty one-line document: no block, 0 lines", planDelete([""], [caret(0, 0)]), { blocks: [], lines: 0, carets: [] });
eq("empty one-line document: text stays empty", del("", [caret(0, 0)]).out, "");
eq("empty one-line document, two carets: still 0", planDelete([""], [caret(0, 0), caret(0, 0)]).lines, 0);
eq("one-line document with text still deletes (1)", planDelete(["x"], [caret(0, 1)]).lines, 1);
eq("blank first line of two still deletes (newline goes)", [del("\nb", [caret(0, 0)]).out, planDelete(["", "b"], [caret(0, 0)]).lines], ["b", 1]);

console.log("DELLINES JS: " + pass + " pass, " + fail + " fail");
process.exit(fail ? 1 : 0);
