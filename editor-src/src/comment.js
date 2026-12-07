// Consolu editor (Lu Labs), 1.2.19 lane C53-B (scope h): Comment / uncomment lines for config files. Pure (no DOM, no
// CodeMirror): planComment(lines, token) → { mode, changes } so tools/comment_js_test.mjs runs it on plain node.
// The native side picks the token (CommentRules.kt: "#" for nginx / sshd / systemd / compose / YAML / TOML / Caddy /
// shell / .conf, ";" for .ini; none for JSON). Rules (like the line-comment toggles of common code editors):
//  - blank lines are skipped and never change;
//  - if EVERY non-blank line already starts (after its indent) with the token → UNCOMMENT: drop the token and one space
//    right after it;
//  - else → COMMENT: put "token " at the smallest indent of the non-blank lines (so a block keeps its shape), on every
//    non-blank line (already-commented ones get a second marker, so uncommenting brings the block back exactly).
// A change is {line (0-based index into lines), from (char offset), to, insert}.

export function planComment(lines, token) {
  if (typeof token !== "string" || !token.length || /\s/.test(token)) return { mode: "none", changes: [] };
  const isBlank = s => /^\s*$/.test(s);
  const indentOf = s => s.length - s.replace(/^[ \t]*/, "").length;
  const work = [];
  for (let i = 0; i < lines.length; i++) if (!isBlank(lines[i])) work.push(i);
  if (!work.length) return { mode: "none", changes: [] };
  const all = work.every(i => lines[i].slice(indentOf(lines[i])).startsWith(token));
  const changes = [];
  if (all) {
    for (const i of work) {
      const s = lines[i], at = indentOf(s);
      let to = at + token.length;
      if (s.charAt(to) === " ") to++;
      changes.push({ line: i, from: at, to, insert: "" });
    }
    return { mode: "uncomment", changes };
  }
  let min = Infinity;
  for (const i of work) min = Math.min(min, indentOf(lines[i]));
  for (const i of work) changes.push({ line: i, from: min, to: min, insert: token + " " });
  return { mode: "comment", changes };
}

/** Applies a plan to the lines (tests; the editor applies the same changes as one transaction). */
export function applyPlan(lines, plan) {
  const out = lines.slice();
  for (const c of plan.changes) {
    const s = out[c.line];
    out[c.line] = s.slice(0, c.from) + c.insert + s.slice(c.to);
  }
  return out;
}
