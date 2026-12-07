// Consolu editor (Lu Labs), 1.2.22 lane C56-B (scope f): Trim trailing spaces for config files. Pure (no DOM, no
// CodeMirror) so tools/trim_js_test.mjs runs it on plain node. Why: spaces / tabs at the end of a line are invisible on a
// phone, and in configs they are not harmless: a `\` line continuation followed by a space stops continuing (systemd
// ExecStart=, Dockerfile RUN, shell scripts, sudoers), YAML / compose linters flag them, and they show up as noise in
// diffs and Review. One tap removes them; the snack says how many lines and how many broken `\` continuations.
// Rules:
//  - only spaces (U+0020) and tabs at the very end of a line are removed — never a line's text, never other
//    whitespace (no-break space, CR: the native side keeps line endings itself, the page's text is LF only);
//  - with a selection, only the lines it touches (a range ending at a line start doesn't take that line); with only
//    carets, the whole file;
//  - a line that is only spaces / tabs becomes empty;
//  - `cont` counts the trimmed lines whose text then ends in a single unescaped `\` (a continuation that the trailing
//    space had broken).
// planTrim(lines, ranges) works on 0-based line indexes and in-line columns:
//   ranges = [{ fromLine, fromCol, toLine, toCol }]; empty (or only empty ranges) = the whole file
//   → { changes: [{ line, from, to }], lines: <trimmed line count>, cont: <broken continuations fixed>, scope: "all"|"sel" }

const TRAIL = /[ \t]+$/;

export function trailFrom(text) {
  const m = TRAIL.exec(text);
  return m ? m.index : -1;
}

// a line whose text ends in an odd run of backslashes (`\`, not `\\`)
export function endsInContinuation(text) {
  let n = 0;
  for (let i = text.length - 1; i >= 0 && text[i] === "\\"; i--) n++;
  return n % 2 === 1;
}

export function linesOf(count, ranges) {
  const out = new Set();
  let any = false;
  for (const r of ranges || []) {
    let a = r.fromLine, b = r.toLine, ac = r.fromCol, bc = r.toCol;
    if (!(Number.isInteger(a) && Number.isInteger(b))) continue;
    if (b < a || (a === b && bc < ac)) { [a, b] = [b, a]; [ac, bc] = [bc, ac]; }
    if (a === b && ac === bc) continue; // a caret
    any = true;
    if (b > a && bc === 0) b--; // a selection that ends at a line start doesn't take that line
    for (let n = Math.max(0, a); n <= Math.min(count - 1, b); n++) out.add(n);
  }
  if (!any) return null; // carets only → the whole file
  return [...out].sort((x, y) => x - y);
}

// 1.2.23 C57-B (fix86, rev-vc69 NIT-3): `opts.lang` (the contract language id the native side sends) keeps text whose
// trailing spaces are content, and decides where a `\` at a line end is a continuation at all:
//  - yaml: the body of a `|` / `>` block scalar (literal / folded text: its spaces are the value) is left alone;
//  - shell: a heredoc body (`<<EOF` … `EOF`, `<<-`, quoted delimiters) is left alone, and a trailing `\ ` (an
//    escaped space: part of the word) keeps that one space;
//  - `cont` is counted only for languages where a line-end `\` continues the line (CONT_LANGS; no lang = counted, as
//    in 1.2.22). The native side mirrors CONT_LANGS (TrimRules.CONT_LANGS, pinned equal by fix86).
export const CONT_LANGS = ["shell", "dockerfile", "ini", "python", "plain"];

// 1.2.27 C62-B (fix90 item 3, bundle size): the current rules below reuse the frozen vc72 helpers where the logic is the
// same byte for byte — v72BraceEnd (the `${…}` end; was braceEnd), v72StripArith (stripArith), and the whole YAML branch
// (trimV72Kept's) — instead of a second copy each (1.2.26 grew the editor bundle by 2,108 B with the frozen copy). The
// frozen copy stays frozen (pinned to the vc72 file by tools/trim_js_test.mjs); a future change to one of these rules
// must first give the current rules their own copy again.

// 1.2.26 C61-B (rev-vc72b NIT-1): `[[` opens a test only in COMMAND position — at the line start or after `;`, `|`,
// `&`, `(`, `!`, `{` or a keyword that a command follows (`if`, `elif`, `while`, `until`, `then`, `do`, `else`, `time`).
// `echo [[ a;#c <<X` passes `[[` as an argument, so `;#c <<X` is a comment there (bash agrees).
// 1.2.26 C61-B2 (rev-vc73 MUST-1): also after `)` (case arms `a)`, `f()` bodies), after a backtick, after `coproc` and
// after `time -p`. Keep on doubt: a false command position only falls back to vc72's result (test on = fewer comments =
// more heredocs kept). The C61-B2 random comparison against vc72 + bash 5.2 also found `function NAME`, `coproc NAME` and
// `time [-p] --` (all open a real `[[` test in bash), added here too. These rules (with C61-B3's escAt) do NOT on their
// own guarantee "never trims more than vc72 inside a real heredoc": rev-vc73b and rev-vc73c each found a new case (the
// last one: a false heredoc the wider code part now shows pulls the NEXT real heredoc's opener into its body, two-heredoc
// shapes only). Since 1.2.26 C61-B4 the guarantee comes from keptLines, which keeps the UNION of these rules' kept lines
// and the frozen vc72 rules' (trimV72Kept below), so a line is trimmed only when both would trim it.
function cmdPos(t, i) {
  const before = t.slice(0, i).replace(/\s+$/, "");
  if (before === "" || /[;|&(!{)`]$/.test(before)) return true;
  return /(^|[\s;|&(!{)`])(if|elif|while|until|then|do|else|time|coproc)$|(^|[\s;|&(!{)`])time(\s+-p)?(\s+--)?$|(^|[\s;|&(!{)`])(function|coproc)\s+\S+$/.test(before);
}

// 1.2.24 C59-B (fix87, rev-vc70 NIT-2 iv): the code part of a shell line — a `#` that starts a word OUTSIDE quotes
// starts a comment; a `#` inside '…' / "…" (or escaped) doesn't, so `echo "a # b" <<EOF` still opens its heredoc.
// [lineStartOnly] (Dockerfile): only a `#` at the start of the line is a comment.
export function codeOf(t, lineStartOnly) {
  if (lineStartOnly) return /^[ \t]*#/.test(t) ? "" : t;
  let q = null;
  let cond = false; // inside a `[[ … ]]` test
  // 1.2.26 C61-B3 (rev-vc73b MUST-1 / NIT-1): index of the last character taken literally by a `\` escape. An escaped
  // `;`, `|`, `&` or blank right before `#` is part of the word (`a\;#b`, `a\ #b`), so that `#` starts no comment.
  let escAt = -1;
  // 1.2.27 C62-B (fix90 item 3): more comment starts, each checked with bash 5.2.21 (a `#` that starts a word after an
  // operator). Parentheses open on the line, innermost last: "g" a subshell / group `(` at a word start — a `#` right
  // after it, or right after its `)`, starts a comment (`(#c`, `(echo x)#c`); "c" a `$(` — a `#` right after it starts a
  // comment inside it (`echo $(#c <<A`: bash reads `#c <<A` as a comment), but after its `)` the word goes on
  // (`$(x)#c` prints `#c`); "s" anything else (`$((`, `((`, `<(`, `>(`, `a=(`, extglob `@(`) — never a comment start
  // (keep on doubt: fewer comments = more heredocs seen = more lines kept). A `)` with nothing open (a case arm `a)`)
  // counts as "g". `<#` / `>#` (a redirection with a comment for its target: bash ends the command there) and a `#`
  // right after an opening backtick whose closing one isn't on this line (bash reads the rest as the substitution's
  // text) start a comment too. Outside `[[ … ]]` only.
  const par = [];
  let shut = "", tick = -1, bq = false; // kind of the last `)`; an opening backtick with no closing one on the line; inside `…`
  // 1.2.28 C63-B2 (rev-vc75 SHOULD-1): a comment inside a backtick that closes later on this line ends at that backtick
  // (bash ends the substitution, and its comment, there; the rest of the line is code again). bqEnd = index of that
  // unescaped backtick, or -1; the comment is blanked to spaces (same length) and scanning goes on from the backtick.
  const bqEnd = (u, i) => { if (!bq) return -1; for (let k = i; k < u.length; k++) { if (u[k] === "\\") k++; else if (u[k] === "`") return k; } return -1; };
  for (let i = 0; i < t.length; i++) {
    const ch = t[i];
    if (q === "'") { if (ch === "'") q = null; continue; }
    if (ch === "\\") { i++; escAt = i; continue; }
    if (q === '"') { if (ch === '"') q = null; continue; }
    if (ch === "$" && t[i + 1] === "'") { i = ansiEnd(t, i + 2); continue; } // fix90: $'…' (`\'` inside) is one quote
    if (ch === '"') { const e = dqEndN(t, i + 1); if (e >= t.length) return t; i = e; continue; } // 1.2.29 C64-B: `…` / $(…) inside
    if (ch === "'") { q = ch; continue; }
    // 1.2.25 C60-B2 (rev-vc72 N1): nothing inside a `${…}` parameter expansion is a comment (`${#a}`, `${x#p}`,
    // `${x//b;#/Z}`, `${x// #/}`: bash reads them all as part of the word, and a heredoc later on the line is real)
    if (ch === "$" && t[i + 1] === "{") { i = v72BraceEnd(t, i + 1); continue; }
    const wordStart = i === 0 || /[\s;|&(]/.test(t[i - 1]);
    // 1.2.25 C60-B2 (rev-vc72 N1): `[[ … ]]` — inside it `;`, `|`, `&` are pattern / regex text (`[[ $x =~ a|#b ]]`),
    // so the `;|&` rule below is off there; a `#` after whitespace is still a comment inside it (bash agrees)
    if (!cond && wordStart && t.startsWith("[[", i) && (i + 2 === t.length || /\s/.test(t[i + 2])) && cmdPos(t, i)) { cond = true; i++; continue; }
    if (cond && /\s/.test(t[i - 1] || "") && t.startsWith("]]", i) && (i + 2 === t.length || /[\s;|&)]/.test(t[i + 2]))) { cond = false; i++; continue; }
    if (ch === "(") {
      if (t[i + 1] === "(") { par.push("s", "s"); i++; continue; }
      par.push(t[i - 1] === "$" && i - 1 !== escAt ? "c" : wordStart && !cond ? "g" : "s");
      continue;
    }
    if (ch === ")") { shut = par.length ? par.pop() : "g"; continue; }
    if (ch === "`") { bq = !bq; tick = bq && t.indexOf("`", i + 1) < 0 ? i : -1; continue; }
    if (ch !== "#" || (i > 0 && i - 1 === escAt)) continue;
    const p = t[i - 1];
    if (!cond && ((p === "(" && /[gc]/.test(par[par.length - 1] || "")) || (p === ")" && shut === "g") || p === "<" || p === ">" || (tick >= 0 && tick === i - 1))) { const k = bqEnd(t, i); if (k < 0) return t.slice(0, i); t = t.slice(0, i) + " ".repeat(k - i) + t.slice(k); i = k - 1; continue; }
    // 1.2.25 C60-B (fix88 item 7, rev-vc71c NIT-4): a `#` right after `;`, `|` or `&` starts a word too (`a;#x`,
    // `a|#x`, `a&#x` are comments), so `echo hi;# see <<EOF` opens no heredoc — outside `[[ … ]]` and `${…}` only
    if (i === 0 || /\s/.test(p) || (!cond && /[;|&]/.test(p))) { const k = bqEnd(t, i); if (k < 0) return t.slice(0, i); t = t.slice(0, i) + " ".repeat(k - i) + t.slice(k); i = k - 1; continue; }
  }
  return t;
}

// 1.2.27 C62-B: index of the `'` that closes a $'…' whose text starts at [s] (`\` escapes the next character, `\'`
// included); unclosed = t.length. quoteEnd: a plain '…' (no escapes). dqEnd: a "…" (`\` escapes the next character).
function ansiEnd(t, s) {
  for (let k = s; k < t.length; k++) { if (t[k] === "\\") k++; else if (t[k] === "'") return k; }
  return t.length;
}
function quoteEnd(t, s) { const k = t.indexOf("'", s); return k < 0 ? t.length : k; }
function dqEnd(t, s) {
  for (let k = s; k < t.length; k++) { if (t[k] === "\\") k++; else if (t[k] === '"') return k; }
  return t.length;
}
// 1.2.29 C64-B (scope 2a/2b), each shape checked with bash 5.2.21: bash runs `…` and $(…) inside "…", and their text
// has quotes of its own (`x="pre `echo "in␠␠` / `ner"` post"`: the spaces are the inner string's text; dqEnd ended the
// outer string at the inner `"`). scanNest scans from [s] with the context stack [st] (innermost last: '"' a string,
// "`" a backtick — it ends at the first unescaped backtick, quotes don't hide it — "$(" / "(" a command substitution
// and its parentheses, "'" a '…' inside one) and returns { end: the index where the stack empties (t.length = not on
// this line), st: the stack left at the line end }. A `#` that starts a word inside $(…) makes the rest of the line a
// comment: the substitution goes on to the next line (keep on doubt: a substitution that seems to go on keeps lines).
// 1.2.30 C65-B (rev-vc76b gaps, each shape checked with bash 5.2.21, an older source tree):
// - "${" (a `${…}` inside "…"): bash nests its quotes — `x="${y:-"a␠␠` / `"}"`: the spaces are the inner string's text
//   (before, the inner `"` ended the outer string). Inside it `"` and `'` open strings, `}` ends it, `$(`, `${` and
//   backticks nest. "$'" (a $'…' in a command context): `\` escapes, so `\'` doesn't end it (`"$(echo $'a\'␠␠` / `b')"`).
// - [hd] (optional array): every `<<` heredoc opener met in a command context ("$(" / "(") is pushed as the index just
//   after the `<<` (heredocsOf reads its word; bash reads that body from the next line, inside the substitution).
// 1.2.31 C66-B (rev-vc77 SHOULD-1, keep-only, each shape checked with bash 5.2.21 — an older source tree):
// - "${" at command level (inside $(…) / (…)) is its own state too (`y=$(${␠␠y`cat "{` — before, the `}`/quotes inside
//   it were read as the substitution's own text), and openAt (below) scans an UNQUOTED `${` with this function, so a
//   `${B:-"a␠␠` / `b"}` that spans lines keeps line 1 and the next line resumes inside it (resumeNest).
// - "$'" inside "${": bash (extquote, on by default) reads `$'…'` there as an ANSI-C string, `\'` doesn't end it.
// - "case" (C10, keep on doubt): inside a $(…), the word `case` starts a case statement whose pattern `)`s don't end
//   the substitution; that state ends at the word `esac`. A `case` that is only an argument (`echo case`) keeps the
//   substitution open longer than bash does — more lines kept, never fewer.
function scanNest(t, s, st, hd) {
  for (let k = s; k < t.length; k++) {
    const top = st[st.length - 1], ch = t[k];
    if (top === "'") { if (ch === "'") st.pop(); }
    else if (ch === "\\") k++;
    else if (top === "$'") { if (ch === "'") st.pop(); }
    else if (top === '"') {
      if (ch === '"') st.pop();
      else if (ch === "`") st.push("`");
      else if (ch === "$" && t[k + 1] === "(") { st.push("$("); k++; }
      else if (ch === "$" && t[k + 1] === "{") { st.push("${"); k++; }
    } else if (top === "`") { if (ch === "`") st.pop(); }
    else if (top === "${") {
      if (ch === "}") st.pop();
      else if (ch === "$" && t[k + 1] === "'") { st.push("$'"); k++; } // 1.2.31 C66-B
      else if (ch === '"' || ch === "'" || ch === "`") st.push(ch);
      else if (ch === "$" && (t[k + 1] === "(" || t[k + 1] === "{")) { st.push("$" + t[k + 1]); k++; }
    }
    else if (ch === ")") { if (top !== "case") st.pop(); } // 1.2.31 C66-B (C10): a case pattern's `)`
    else if (ch === "(") st.push(t[k - 1] === "(" ? "((" : "("); // "((": arithmetic ($(( … )), (( … ))): its `<<` is a shift
    else if (ch === "$" && t[k + 1] === "'") { st.push("$'"); k++; }
    else if (ch === "'" || ch === '"' || ch === "`") st.push(ch);
    else if (ch === "$" && t[k + 1] === "(") { st.push("$("); k++; }
    else if (ch === "$" && t[k + 1] === "{") { st.push("${"); k++; } // 1.2.31 C66-B: `${…}` at command level
    else if (ch === "#" && (k === 0 || /[\s;|&(]/.test(t[k - 1]))) return { end: t.length, st };
    else if (hd && ch === "<" && t[k + 1] === "<" && t[k + 2] !== "<" && t[k - 1] !== "<" && !st.includes("((")) { hd.push(k + 2); k++; }
    else if ((top === "$(" || top === "case") && caseWord(t, k, "case")) { st.push("case"); k += 3; } // 1.2.31 C66-B (C10)
    else if (top === "case" && caseWord(t, k, "esac")) { st.pop(); k += 3; }
    if (!st.length) return { end: k, st };
  }
  return { end: t.length, st };
}
// 1.2.31 C66-B (C10): the reserved word [w] ("case" / "esac") as a whole word at [k] (a word start before it, a blank,
// `;`, `)`, `|`, `&` or the line's end after it)
function caseWord(t, k, w) {
  return t.startsWith(w, k) && (k === 0 || /[\s;|&(]/.test(t[k - 1])) && (k + 4 >= t.length || /[\s;|&)]/.test(t[k + 4]));
}
// the end of a "…" whose text starts at [s], `…` and $(…) inside it skipped as bash reads them (t.length = unclosed)
function dqEndN(t, s) { return scanNest(t, s, ['"']).end; }
// a line that starts inside [open] ('"' or a scanNest stack): where it closes, and the open state left otherwise
// 1.2.35 C70-B (same output): a stack [open] is scanned IN PLACE (was open.slice() per line: an unclosed `"` holding 20k
// `$((` lines grows the stack by 2 per line, ~6 s in node). Safe: every caller replaces its open state with the result
// (r.end < t.length → null, else the same array / '"') and keeps no other reference to the old one.
function resumeNest(t, open, hd) {
  const r = scanNest(t, 0, Array.isArray(open) ? open : ['"'], hd);
  return { end: r.end, open: r.end < t.length ? null : r.st.length === 1 && r.st[0] === '"' ? '"' : r.st };
}
// 1.2.30 C65-B: the heredocs opened at [ats] (indexes just after their `<<`, from scanNest) in [t], marked n (nested)
function nestedHds(t, ats) {
  const out = [];
  for (const at of ats) { const w = hdWord(t, at); if (w.ok) out.push({ dash: w.dash, word: w.c ? "\n" : w.word, at: at - 2, q: w.q, c: w.c, n: true, past: w.past, bs: w.bs }); }
  return out;
}
// does a line that ends with [open] still open end in a command context of a $(…) / (…) (bash reads a heredoc body
// opened there from the next line)? Inside a string, a backtick or ${…} at the line's end it can't be known here.
function inCmdNest(open) { return Array.isArray(open) && (open[open.length - 1] === "$(" || open[open.length - 1] === "("); }

// 1.2.27 C62-B (fix90 item 3, the root fix left open by 1.2.26): the heredocs a line's CODE part opens, in order —
// quote- and escape-aware, unlike the 1.2.24–1.2.26 regex, which also found `<<A` inside '…', "…", $'…' and after a `\`
// (`echo "<<A"`: a false heredoc that then pulled the next real opener into its "body"). '…', "…", $'…', `${…}` and every
// `\x` are skipped; `<<` (not `<<<`, not after an unescaped `<`), an optional `-`, blanks, then the delimiter word as
// bash reads it: up to an unquoted blank or `;|&<>()`, with quote removal (`<<'EOF'`, `<<"EOF"`, `<<\EOF`, `<<E"O"F` all
// end at a line `EOF`). An empty word opens one only when it was quoted (`<<''`: ends at the first empty line).
// [code] = stripArith(codeOf(line)): comments gone, `<<` shifts inside $(( )) / (( )) blanked.
export function heredocsOf(code) {
  const out = [];
  let escAt = -1;
  for (let i = 0; i < code.length; i++) {
    const ch = code[i];
    if (ch === "\\") { i++; escAt = i; continue; }
    if (ch === "'") { i = quoteEnd(code, i + 1); continue; }
    if (ch === '"') { // 1.2.29 C64-B: `…` / $(…) inside "…" (their quotes nest)
      // 1.2.30 C65-B: a heredoc opened in a $(…) inside "…" is real (bash 5.2.21: `x="$(cat <<A` / `body␠␠` / `A` / `)"`
      // keeps the body); its opener is marked [n] (nested) so the body is read from the next line, quote open or not
      const hd = [], e = scanNest(code, i + 1, ['"'], hd).end;
      out.push(...nestedHds(code, hd));
      i = e; continue;
    }
    if (ch === "$" && code[i + 1] === "'") { i = ansiEnd(code, i + 2); continue; }
    if (ch === "$" && code[i + 1] === "{") { i = v72BraceEnd(code, i + 1); continue; }
    if (ch !== "<" || code[i + 1] !== "<" || code[i + 2] === "<" || (code[i - 1] === "<" && i - 1 !== escAt)) continue;
    const w = hdWord(code, i + 2);
    if (w.ok) out.push({ dash: w.dash, word: w.word, at: i, q: w.q, c: w.c, past: w.past, bs: w.bs }); // at (1.2.28 C63-B): where the `<<` stands, for the backtick test; q (1.2.29 C64-B): quoted delimiter (no `\` joins); c = the word runs into a line-end `\`
    i = w.j - 1;
  }
  return out;
}
// the delimiter word of a `<<` whose `-` / blanks / word start at [j] → { ok, dash, word, q, c, j: the index after it };
// ok = false when there is no word (an empty word opens a heredoc only when it was quoted: `<<''`).
// 1.2.30 C65-B (rev-vc76b hde rows, bash 5.2.21): a word whose quote doesn't close on the line (`<<'A` / `q'`: the word is
// "A\nq") and a word with `$(` or a backtick in it (`<<$((A`: bash reads the expansion's text across lines) can't be
// known here → c (such a heredoc never ends: its "body" is kept to the end of the file — keep on doubt).
function hdWord(code, j) {
  const dash = code[j] === "-";
  if (dash) j++;
  while (code[j] === " " || code[j] === "\t") j++;
  let word = "", quoted = false, cont = false, past = "", bs = false; // bs (1.2.32 C67-B): the word runs into a line-end `\` (bash joins the next line into it) // past (1.2.31 C66-B): the word's text runs on past the line's end — "q" a quote / line-end `\`, "t" a backtick
  while (j < code.length && !/[\s;|&<>()]/.test(code[j])) {
    const c = code[j], d = c === "$" ? code[j + 1] : c;
    if (c === "\\") { if (j + 1 >= code.length) { cont = true; past = past || "q"; bs = true; } word += code[j + 1] || ""; j += 2; quoted = true; continue; }
    if (d === "'" || d === '"') {
      const s = j + (c === "$" ? 2 : 1), e = d === '"' ? dqEnd(code, s) : c === "$" ? ansiEnd(code, s) : quoteEnd(code, s);
      if (e >= code.length) { cont = true; past = past || "q"; }
      word += d === '"' ? code.slice(s, e).replace(/\\([$`"\\])/g, "$1") : code.slice(s, e);
      j = e + 1; quoted = true; continue;
    }
    if (c === "`" || (c === "$" && code[j + 1] === "(")) {
      cont = true;
      if (!past && c === "`" && tickEnd(code, j + 1) >= code.length) past = "t"; // a `$(` word: bash 5.2.21 re-reads its text (blanks don't count)
    }
    word += c; j++;
  }
  return { ok: word !== "" || quoted, dash, word, q: quoted, c: cont, j, past, bs };
}

// 1.2.25 C60-B (fix88 item 7, rev-vc71c NIT-4): `<<` inside arithmetic — `$(( x << n ))` or `(( x <<= 2 ))` — is a shift,
// not a heredoc. Blanks the inside of every `$((` … `))` / `((` … `))` (outside quotes, nested parentheses counted) so
// the heredoc scan doesn't see it. Same length as the input.
// 1.2.25 C60-B2 (rev-vc72 N2): an unclosed `((` is left alone — the rest of the line stays code for the heredoc scan
// (keep on doubt: a missed heredoc would delete spaces that matter, a false one only keeps some).
// 1.2.27 C62-B: the same logic as the frozen v72StripArith, so it is that function (bundle size, see above).
export function stripArith(t) { return v72StripArith(t); }

// 1.2.32 C67-B: does [t] hold a `${` (not after an escaping `\`) whose parameter bash 5.2 can't read — not a name, a
// number or a special parameter (`@*#?$!-`, with an optional `#` / `!` before it), followed by `}` or an operator?
// Lexical and quote-blind on purpose (keep on doubt: a false hit only keeps lines).
const GOOD_SUB = /\$\{(?:[#!]?(?:[A-Za-z_][A-Za-z0-9_]*|[0-9]+|[@*#?$!-])|[#!])(?=[}:\-=?+#%\/^,@\[*])/y;
function badSub(t) {
  for (let k = t.indexOf("${"); k >= 0; k = t.indexOf("${", k + 1)) {
    let b = 0; while (k - 1 - b >= 0 && t[k - 1 - b] === "\\") b++;
    if (b % 2) continue;
    GOOD_SUB.lastIndex = k;
    if (!GOOD_SUB.test(t)) return true;
  }
  return false;
}

// 1.2.34 C69-B (keep-only; the c68b judge's 3 shapes shared since vc72, checked with bash 5.2.21 in an older source tree):
// two more errors whose text quotes a whole word as typed, blanks and later lines included — same keep as badSub (rule (i)):
//  - REDIR_SUB: a redirection target holding a backtick / `$(` (`cat <`<'E␉X'` … `#``): when it doesn't expand to exactly one
//    word bash says "`<'E␉X'⏎x\\␠⏎…`: ambiguous redirect" (the `<<` / `<<<` operators are not matched: no `<` / `>` before).
//  - ARITH_HASH: a `#` after a blank or `(` before the `))` of a `$((` (`$($((1 #<< 2))"`cat …`): bash reads the rest as a
//    comment and prints "bad substitution: no closing `)' in $((1 #<< 2))"`cat …" up to where it gave up — which this
//    reader can't tell (it reads that `#` as a comment itself). 1.2.34 C69-F: kept by arithSpans (the command around it).
// Lexical and quote-blind on purpose (keep on doubt).
const REDIR_SUB = /(?:^|[^<>])(?:<|>|>>|>\||<>|&>|&>>)[ \t]*[^ \t;|&<>()]*(?:`|\$\()/;
const ARITH_HASH = /\$\(\((?:(?!\)\)).)*[ \t(]#/;
// 1.2.34 C69-B (c69b judge fz2 jL0, shared since vc72; keep-only): a `$((` with no `))` after it on its line — the
// arithmetic text runs on into the next lines, and bash's expression errors print that text, blanks included
// (`echo $(( (1)# c` … `))`: "(1)# c`␠␉…: syntax error"). 1.2.34 C69-F: kept by arithSpans, like ARITH_HASH.
const ARITH_OPEN = /\$\(\((?!.*\)\))/;
// 1.2.34 C69-F (rev-vc81 NIT-1, keep-only vs vc80): REDIR_SUB counts a backtick only when it OPENS a substitution — an even
// number of unescaped backticks before it on the line, one more when the line starts inside a backtick text ([tick0] 1;
// the reader's other open states (-1) can't be told, so there every match counts, as before). /usr/bin/tzselect's
// `` <"$TZ_COUNTRY_TABLE"` `` is the CLOSING backtick of a multi-line substitution, not a redirection into one.
const REDIR_SUB_G = new RegExp(REDIR_SUB.source, "g");
function redirSub(t, tick0) {
  REDIR_SUB_G.lastIndex = 0;
  for (let m; (m = REDIR_SUB_G.exec(t)); REDIR_SUB_G.lastIndex = m.index + 1) {
    const k = m.index + m[0].length - 1;
    if (t[k] !== "`" || tick0 < 0) return true;
    let c = tick0;
    for (let j = 0; j < k; j++) { if (t[j] === "\\") j++; else if (t[j] === "`") c++; }
    if (c % 2 === 0) return true;
  }
  return false;
}
function badWord(t, tick0) { return badSub(t) || redirSub(t, tick0); }

// 1.2.34 C69-F (rev-vc81 SHOULD-2, keep-only vs vc80): build 2 kept EVERY line of a file with any ARITH_HASH / ARITH_OPEN
// line (quote-, comment- and heredoc-blind): legit multi-line `$((`, a `$((` in a comment or '…', zsh `$(( #x ))` — the
// whole file came back untouched. Bash prints the text of the WORD that holds the bad `$((` (bash 5.2.21: "bad
// substitution: no closing `)' in $(( #pri + 1 ))", "… in \"$(( 1 # c ))\"") — a word can't reach past the command it is
// in, so only that command's lines are kept now. arithSpans is a second, bash-like reader for that alone: it follows
// '…', "…", $'…', `…` (only its closing backtick, as bash), $(…), (…) (case patterns), ${…}, $((…)) / ((…)) (paren
// depth, no comments inside, as bash's lexer) and heredocs (`<<` in a command context; body from the next line that ends
// outside quotes; a word with `$` / a backtick / an open quote never ends), and marks each line that starts outside
// all of them ("clean"). A hit = a `#` after a blank or `(` inside $((…)) (ARITH_HASH), or a $((…)) still open at the
// line's end (ARITH_OPEN); in a comment or '…' it is none. Inside a backtick text or a heredoc body (bash reads them
// later) the line regexes count, as before. Keep: from the last clean line at or above the hit to the line before the
// next clean one (to the end of the file when none). keptLinesTree adds (a) the reader's own clr..hit and (b) every line
// from that span's end on when the reader is still inside something there (its state may differ from bash's from then
// on: it reads such a `#` as a comment) — keep on doubt.
function arithSpans(lines) {
  const n = lines.length, clean = [], hits = [];
  let st = [], pend = [], body = [], cont = false, prevEnd = "", jp = null;
  // 1.2.35 C70-B (rev-vc81c NIT-2, same output): running counts of the backtick frames (nT) and `$((` frames (nD) on st,
  // instead of st.some() per line / per `#` (the stack only grows with never-closed openers: 20k of them took ~0.5 s)
  let nT = 0, nD = 0;
  const qhits = [], qop = new Map();
  // 1.2.35 C70-F2 (rev-vc82b SHOULD-1, keep-only vs C70-F): bash reads `<<` inside `$[ … ]` (the old form of `$(( ))`)
  // as a shift, not a heredoc, and a `$[` can open lines above the `<<` (`echo $[ 1 +` / `1 <<'E'␠␠`: no heredoc either,
  // bash 5.2.21). This reader doesn't follow `$[`, so from the first line holding a `$[` (or ending in `$\`: a `$[` split
  // by a continuation) on, no opener counts as a quoted heredoc (xq: as vc81 there); on that line, every opener too
  // (1.2.35 C70-F3, rev-vc82c MUST-1: a `$[` AFTER the opener that stays open moves bash's body below the `$[`'s end,
  // so the opener line's blanks sit inside the `$[` text). Over-approximate on purpose (a `$[` that already closed, or
  // in a comment / '…', only keeps more: br5).
  let brAt = -1;
  for (let j = 0; j < n; j++) { const l = lines[j]; if (typeof l === "string" && (l.includes("$[") || l.endsWith("$\\"))) { brAt = j; break; } }
  const ws = (t, k) => (k > 0 ? /[ \t;|&]/.test(t[k - 1]) : !cont || /[ \t;|&]/.test(prevEnd));
  for (let i = 0; i < n; i++) {
    const t = typeof lines[i] === "string" ? lines[i] : "";
    if (body.length) { // a heredoc body line (bash 5.2.21 compares the `\`-joined text of an unquoted body)
      clean.push(false);
      const h = body[0], full = jp === null ? t : jp + t;
      // 1.2.35 C70-B (rev-vc81b NIT-3, the one output change: trims more, only lines bash can't see): a QUOTED delimiter
      // (`<<'E'`, `<<"E"`, `<<\E`, `<<E""` …) makes the body literal — no expansion, so a `$((` there starts no arithmetic
      // and its command line (the clean line above) isn't kept for it. Such a line (qhits) still keeps the body's lines
      // (literal text the command reads — kept even when the main reader missed this heredoc, c69b k11) and records the
      // span end (arithTail when the main reader is still busy there), but adds no clr..hit. As before (keep on doubt)
      // when the word never ends (an open quote / line-end `\`: the "body" is the word's own text) or a "…" part of it
      // holds `$` / a backtick (bash parses $(…) / `…` inside it).
      // 1.2.35 C70-F (rev-vc82 SHOULD-3, keep-only vs C70-B): only a REAL heredoc counts — its opener line (h.at) is
      // clean (starts outside everything) and the body starts on the very next line (h.b0, the line the opener's command
      // context ended on). `<<'F'` read inside `(( ))`, after a broken backtick etc. is no heredoc for bash: a normal hit,
      // as in vc81. A qhit stays a hit (clr..hit is kept as in vc81) minus that one opener line (qop: hit -> opener).
      if (ARITH_HASH.test(t) || ARITH_OPEN.test(t)) { if (h.q && !h.never && !h.xq && h.at === h.b0 && clean[h.at]) { qhits.push(i); qop.set(i, h.at); } hits.push(i); }
      if (!h.never && (h.dash ? full.replace(/^\t+/, "") : full) === h.word) { body.shift(); jp = null; }
      else jp = !h.q && endsInContinuation(t) ? full.slice(0, -1) : null;
      continue;
    }
    clean.push(!st.length && !cont);
    let blind = nT > 0, hit = false, cmt = false;
    for (let k = 0; k < t.length; k++) {
      const f = st[st.length - 1], top = f ? f.k : "", ch = t[k], c1 = t[k + 1];
      if (top === "'") { if (ch === "'") st.pop(); continue; }
      if (ch === "\\") { k++; continue; }
      if (top === "$'") { if (ch === "'") st.pop(); continue; }
      if (top === "`") { if (ch === "`") { st.pop(); nT--; } continue; }
      if (ch === "$" && c1 === "(" && t[k + 2] === "(") { st.push({ k: "A", d: 2, $: true }); nD++; k += 2; continue; }
      if (ch === "$" && c1 === "(") { st.push({ k: "$(", cs: 0 }); k++; continue; }
      if (ch === "$" && c1 === "{") { st.push({ k: "${" }); k++; continue; }
      if (ch === "`") { st.push({ k: "`" }); nT++; blind = true; continue; }
      if (top === '"') { if (ch === '"') st.pop(); continue; }
      if (ch === "$" && c1 === "'") { st.push({ k: "$'" }); k++; continue; }
      if (ch === "'" || ch === '"') { st.push({ k: ch }); continue; }
      if (top === "${") { if (ch === "}") st.pop(); continue; }
      if (top === "A") {
        if (ch === "(") f.d++;
        else if (ch === ")") { if (--f.d === 0) { st.pop(); if (f.$) nD--; } }
        else if (ch === "#" && (k === 0 || /[ \t(]/.test(t[k - 1])) && nD > 0) hit = true;
        continue;
      }
      // a command context: the top level, $(…) or (…)
      if (ch === ")") { if (f && !f.cs) st.pop(); continue; }
      if (ch === "(") { if (c1 === "(" && (k === 0 || ws(t, k) || t[k - 1] === "(")) { st.push({ k: "A", d: 2 }); k++; } else st.push({ k: "(", cs: 0 }); continue; }
      if (ch === "#" && ws(t, k)) { cmt = true; break; }
      if (f && caseWord(t, k, "case")) { f.cs++; k += 3; continue; }
      if (f && f.cs && caseWord(t, k, "esac")) { f.cs--; k += 3; continue; }
      if (ch === "<" && c1 === "<" && t[k + 2] !== "<" && t[k - 1] !== "<") {
        let j = k + 2, w = "", q = false, never = false, xq = false;
        const dash = t[j] === "-";
        if (dash) j++;
        while (t[j] === " " || t[j] === "\t") j++;
        while (j < t.length && !/[\s;|&<>()]/.test(t[j])) {
          const c = t[j];
          if (c === "\\") { if (j + 1 >= t.length) never = true; w += t[j + 1] || ""; j += 2; q = true; continue; }
          if (c === "'" || c === '"') { const e = c === "'" ? quoteEnd(t, j + 1) : dqEnd(t, j + 1); if (e >= t.length) never = true; if (c === '"' && /[$`]/.test(t.slice(j + 1, e))) xq = true; w += t.slice(j + 1, e); j = e + 1; q = true; continue; }
          // 1.2.34 C69-F (judge jO4): a `$` or backtick in the delimiter word: the word never matches a body line, and the
          // main reader goes on from here so a `$((`/`$(`/backtick in it opens its frame (`cat << $((EOF␉` runs on)
          if (c === "$" || c === "`") { never = true; break; }
          w += c; j++;
        }
        if (w !== "" || q || never) pend.push({ word: w, dash, q, never, xq: xq || (brAt >= 0 && brAt <= i), at: i });
        k = j - 1;
      }
    }
    const top = st.length ? st[st.length - 1].k : "";
    cont = !cmt && top !== "'" && endsInContinuation(t);
    prevEnd = t.length > 1 ? t[t.length - 2] : "";
    if (pend.length && !cont && (top === "" || top === "$(" || top === "(")) { body = pend; pend = []; jp = null; for (const h of body) h.b0 = i; }
    if (hit || nD > 0 || (blind && (ARITH_HASH.test(t) || ARITH_OPEN.test(t)))) hits.push(i);
  }
  const keep = new Set(), hitSet = new Set(hits), ends = new Set();
  // 1.2.34 C69-F2 (rev-vc81b NIT-2, same output): hits are increasing, and a hit before the last span's end e lies in
  // that span (no clean line between them), so its span is the same one: skip it. Each line is then walked at most a
  // couple of times (was once per hit: 20k `$((` lines in one heredoc body took ~30 s in node).
  let lastE = -1;
  const qs = new Set(qhits);
  for (const i of hits) {
    if (qs.has(i)) continue;
    if (i < lastE) continue;
    let s = i; while (s > 0 && !clean[s]) s--;
    let e = i + 1; while (e < n && !clean[e]) e++;
    for (let k = s; k < e; k++) keep.add(k);
    ends.add(e);
    lastE = e;
  }
  // 1.2.35 C70-B: quoted-heredoc-body hits keep their span minus its first (clean) line; same skip as above
  let qE = -1;
  for (const i of qhits) {
    if (i < qE) continue;
    let s = i; while (s > 0 && !clean[s]) s--;
    let e = i + 1; while (e < n && !clean[e]) e++;
    for (let k = clean[s] ? s + 1 : s; k < e; k++) keep.add(k);
    ends.add(e);
    qE = e;
  }
  return { keep, hits: hitSet, ends, qop };
}

/** 1.2.32 C67-B: [p] ends in a line-continuation `\` (an odd run) right after a non-blank: the next line is glued to a word.
 *  1.2.32 C67-B2 (rev-vc79 SHOULD-2, keep-only): an odd run longer than 1 (`echo a \\\`) ends in an escaped `\` — word
 *  text — glued to the continuation, whatever stands before it.
 *  1.2.33 C68-B (rev-vc79b NIT-4, keep-only): [tick] = [p] ends inside a backtick text. Bash first turns each `\\` there
 *  into `\`, so an even run of 2 (mod 4) leaves an odd run for the inner shell: a line continuation glued to word text.
 *  1.2.34 C69-B (rev-vc80 NIT-3, keep-only): [nest] = that backtick text may hold a NESTED backtick (`\``). Each level
 *  halves the run again (depth d: a run ≡ 2^d mod 2^(d+1) ends in a continuation), so there any even run ≥ 2 counts. */
function gluedCont(p, tick, nest) {
  if (typeof p !== "string") return false;
  let b = 0; while (b < p.length && p[p.length - 1 - b] === "\\") b++;
  if (tick && (b % 4 === 2 || (nest && b >= 2 && b % 2 === 0))) return true;
  if (b % 2 === 0) return false;
  if (b > 1) return true;
  const c = p[p.length - 1 - b];
  return c !== undefined && c !== " " && c !== "\t";
}

// line indexes whose trailing spaces / tabs are content for [lang], by the CURRENT rules (1.2.27: quote/escape-aware
// heredocsOf, the fix90 comment starts; 1.2.26: escAt, command-position `[[`). Not used alone: keptLines below unions it
// with trimV72Kept. YAML: the current rules are vc72's (one copy, trimV72Kept's).
export function keptLinesTree(lines, lang) {
  if (lang === "yaml") return trimV72Kept(lines, lang);
  const kept = new Set();
  if (lang === "shell" || lang === "dockerfile") {
    // 1.2.24 C59-B (fix87, rev-vc70 NIT-2 iii): Dockerfile (BuildKit) `RUN <<EOF` / `COPY <<EOF` heredoc bodies are kept
    // like shell ones; a Dockerfile comment is only a line that starts with `#`
    const queue = [];
    // 1.2.27 C62-B2 (rev-vc74 SHOULD-1): the quote open at this line's start — "'", '"', "$'" or "`" (shell only; a
    // Dockerfile comment is a line-start `#` whatever came before). Before this the heredoc scan was per line, so a quote or backtick
    // opened on an earlier line hid a `#` and a real heredoc opener after it (`echo "a` / `#" <<A` / `body␠␠` / `A`:
    // bash 5.2 reads `#" <<A` as the string's end, then a heredoc). The quoted head of the line becomes `x`s (same
    // length, no special characters), and the rest is scanned as code. A line whose end lies inside '…', "…" or $'…'
    // is kept: its trailing spaces are the string's text. A line inside an open backtick is still scanned as code
    // (a heredoc inside the substitution is real). The tree can now also see FEWER heredocs (a `<<A` inside a
    // multi-line string is text); the union with trimV72Kept (keptLines below) still bounds what is trimmed by vc72's.
    // 1.2.28 C63-B (rev-vc74b SHOULD-1R + the multi-line backtick item), each rule checked with bash 5.2.21: a heredoc
    // opened inside a backtick (`tick`) ends at the first unescaped backtick — the substitution's text ends there
    // (`x=`cat <<A` / `hi␠␠` / `there`` gives "hi␠␠\nthere"), so the line holding that backtick is passed on as code and
    // `open` clears (before, the queue swallowed it and quote tracking stayed off for the rest of the file). A heredoc
    // inside a backtick that closes on its own line has no body at all. An opener BEFORE an unclosed backtick on its line
    // waits (`pend`) until the backtick closes, like one before an open quote (`cat <<A; x=`echo 1` / `echo 2`` / A's
    // body …). Inside the backtick text, a '…' / "…" / $'…' that spans lines (`tq`) keeps the lines that end inside it
    // (`x=`echo "a␠␠` / `b"``: the spaces are the string's text); heredocs opened there wait for it (`tpend`). Quotes
    // don't hide a backtick (bash ends the substitution at the first unescaped one), so tickEnd ignores them.
    // 1.2.29 C64-B: in an unquoted heredoc's body a line ending in an odd run of `\` joins the next one (bash 5.2.21
    // removes the `\`+newline before it looks for the delimiter: `a\` / `A` is the body line `aA`, not the end), so the
    // line after it is not compared alone. Quoted delimiters (`<<'A'`, `<<"A"`, `<<\A`) don't join.
    // 1.2.29 C64-B2 (rev-vc76 SHOULD-1): bash compares the JOINED text with the delimiter (`\` / `A` ends a `<<A`, so do
    // `A\` / `` and, for `<<AB`, `A\` / `B`), so the joined prefix (`jp`, the `\` removed) is carried forward and tested;
    // `<<-` strips the leading tabs of the joined text (bash 5.2.21: `\tA\` / `\t` is the body line `A\t`).
    // 1.2.32 C67-B (keep-only, each shape checked with bash 5.2.21 — an older source tree): (i) `bad`: a line with a
    // `${…}` bash can't expand (`${y\$}`, `${ x}`: "bad substitution") — bash's error text quotes the whole word as typed,
    // blanks included, also where that word runs on over later lines inside a backtick, quote or `${…}` (a $(…) text is
    // re-printed by bash, its blanks don't count: checked). From such a line on, a line is kept when something is still
    // open at its end (seen at the next line's start: a heredoc, quote, backtick or waiting opener; the last line: at the
    // end); the first line after which nothing is open ends it. (ii) a line while an opener from an earlier line whose
    // delimiter word runs into a line-end `\` (bs: bash joins the next line into the word, so where the word ends can't
    // be told) still waits (pend / tpend): the word itself can run on through those lines (`cat <<A\` / `a\ " ` … the
    // joined word opens a quote). Both only keep.
    let open = null, pend = [], tq = null, tpend = [], jp = null, bad = false, hashJoin = false, clr = 0;
    const unk = (h) => h.bs;
    const busy = () => queue.length || open || pend.length || tq || tpend.length || jp !== null;
    // 1.2.33 C68-B2 (c68b judge jS0/jS1, keep-only): a line that ENDS inside a backtick text (seen at the next line's
    // start: an open "`", or a heredoc opened in a backtick still reading its body) whose blanks follow a `\` run ≡ 2
    // (mod 4): bash first turns each `\\` there into `\`, so trimming the blanks would leave an odd run, a line
    // continuation for the inner shell (`` `A `` / `a\\␠` …, `cat <`<A` / `x\\␠` / `A` …: both outputs change). Keep it.
    const tickNow = () => open === "`" || (queue.length > 0 && queue[0].tick);
    // 1.2.34 C69-B (rev-vc80 NIT-3, keep-only): lines clr..k hold a `\`` — maybe a nested backtick inside the open one
    // (over-approximate on purpose: a `\`` outside it only keeps more). Bash halves a `\` run once per level, so at depth 2
    // `a\\\\␠` (4 ≡ 4 mod 8) still ends in a continuation (X15: x=`echo \`echo a\\\\␠ / b\`` keeps line 0). There, any
    // even run ≥ 2 is kept.
    // 1.2.35 C70-F (rev-vc82 NIT-3, same output): each line is scanned once (ntSeen); clr only grows, so [clr, k] holds a
    // `\`` iff the last one seen (ntLast) is >= clr (was a rescan of clr..k per call: a 20k-line unclosed backtick took ~44 s)
    // 1.2.35 C70-F2 (rev-vc82b NIT-2): the watermark relies on k never going down between calls (today only
    // tickBs(i - 1) and nestTick(i - 1), i increasing): a call with a smaller k would need a rescan of clr..k.
    let ntSeen = -1, ntLast = -1;
    const nestTick = (k) => { for (let j = Math.max(ntSeen + 1, 0); j <= k; j++) { if (typeof lines[j] === "string" && lines[j].includes("\\`")) ntLast = j; ntSeen = j; } return ntLast >= clr; };
    // 1.2.34 C69-B, narrowed by 1.2.34 C69-F (rev-vc81 SHOULD-2): bash's "bad substitution: no closing `)'" text for an
    // ARITH_HASH `$((…#` (and an expression error's text for an ARITH_OPEN `$((`) is the text of the word that holds it,
    // which can start lines ABOVE it (`echo a >|$(echo f` … `z=$(( 2 #<< 2))`). Build 2 kept every line of such a file;
    // now arithSpans keeps the command around each hit (see there), plus clr..hit, plus every line from a span's end on
    // when this reader is still inside something there (arithTail).
    const ar = lang === "shell" ? arithSpans(lines) : null;
    let arithTail = false;
    // 1.2.34 C69-F2 (rev-vc81b NIT-2, same output): clr only grows and each hit adds clr..hit-1, so lines below the last
    // hit are already in (arDone); start from there instead of from clr each time (quadratic under one long busy stretch)
    let arDone = 0;
    // 1.2.35 C70-B (rev-vc81c NIT-1, same output): the bad-word keep (rule (i), both the code-line and the heredoc-branch
    // badSub loop) adds clr..i-1 too; same watermark (bwDone: [clr, bwDone) is already in, clr only grows), so 20k
    // redirect-into-backtick / bad `${…}` lines under one open `"$(` are linear again (was 2.8 s in node)
    let bwDone = 0;
    // 1.2.35 C70-F (rev-vc82 SHOULD-3): opener lines a quoted-heredoc-body hit left out; a later normal hit in the same
    // open stretch puts them back (vc81 kept them there)
    const qSkip = [];
    const tickBs = (k) => {
      const p = typeof lines[k] === "string" ? lines[k] : "", f = trailFrom(p);
      if (f < 0) return;
      let b = 0; while (b < f && p[f - 1 - b] === "\\") b++;
      if (b % 4 === 2 || (b >= 2 && b % 2 === 0 && nestTick(k))) kept.add(k);
    };
    for (let i = 0; i < lines.length; i++) {
      if (lang === "shell" && i > 0 && tickNow()) tickBs(i - 1);
      const t = typeof lines[i] === "string" ? lines[i] : "";
      let s = t, inTick = false;
      // 1.2.32 C67-B2 (rev-vc79 SHOULD-3, keep-only): clr = the first line of the word / construct still open at this
      // line's start (the line after the last one that ended with nothing open)
      const b0 = busy();
      if (!b0) clr = i;
      if (bad) { if (b0) kept.add(i - 1); else bad = false; }
      if (lang === "shell" && !queue.length && badWord(t, open === null ? 0 : open === "`" ? 1 : -1)) {
        bad = true;
        // bash's "bad substitution" text prints the whole word from where it began, earlier lines included (bash 5.2.21,
        // rev-vc79 m77case: the word starts 6 lines above the bad `${`): those earlier lines' blanks are content too
        if (b0) { for (let k = Math.max(clr, bwDone); k < i; k++) kept.add(k); bwDone = i; }
      }
      if (pend.some(unk) || tpend.some(unk)) kept.add(i);
      // (iii) 1.2.32 C67-B (disc judge, judgeS: the one real wrong trim left that a keep-only rule can reach): a line that
      // starts with `#` right after a line ending in a `\` glued to a word (`echo a }\` / `#c <<'E␉X'`) is word text, not a
      // comment — bash reads `}#c` and then a heredoc this reader never saw. Keep on doubt: that line and every later one.
      // 1.2.32 C67-B2 (rev-vc79 SHOULD-2, keep-only): also inside a backtick text (open "`", any quote state tq there:
      // `` z=`echo a}\ `` / `#c <<E␠␠` — bash reads `}#c` as a word there too), and after `\\\` (see gluedCont).
      if (lang === "shell" && !hashJoin && i > 0 && (!open || open === "`") && t[0] === "#" && gluedCont(lines[i - 1], open === "`", open === "`" && nestTick(i - 1))) hashJoin = true;
      if (ar) { // 1.2.34 C69-F (see arithSpans)
        if (ar.ends.has(i) && b0) arithTail = true;
        if (ar.hits.has(i)) { const sk = ar.qop.get(i), k0 = Math.max(clr, arDone); for (let k = k0; k < i; k++) if (k !== sk) kept.add(k); if (sk !== undefined) { if (sk >= k0 && sk < i) qSkip.push(sk); } else { for (const z of qSkip) if (z >= clr) kept.add(z); qSkip.length = 0; } arDone = i; }
        if (arithTail || ar.keep.has(i)) kept.add(i);
      }
      if (hashJoin) kept.add(i);
      if (queue.length) {
        const d = queue[0];
        const full = jp === null ? t : jp + t;
        const body = d.dash ? full.replace(/^\t+/, "") : full;
        if (body === d.word) { if (/[ \t]$/.test(t)) kept.add(i); queue.shift(); jp = null; continue; } // the delimiter line itself (exact, as the shell wants it; 1.2.29 C64-B: blanks in a quoted word `<<'W␠␠'` are the word)
        const e = d.tick ? tickEnd(t, 0) : t.length;
        if (e >= t.length) { kept.add(i); jp = !d.q && endsInContinuation(t) ? full.slice(0, -1) : null; continue; }
        jp = null;
        // 1.2.33 C68-B (keep-only; c67b2 jS case, trimmed back to vc72): a heredoc inside a backtick ends at the backtick,
        // and a bad `${…}` right after it (`` `${y$'\n…'} ``) belongs to the word the backtick text is part of — rule (i)
        // never saw it (it only checks lines with no heredoc open at their start). Same keep: lines clr..i-1 and on.
        if (lang === "shell" && badSub(t.slice(e + 1))) { bad = true; for (let k = Math.max(clr, bwDone); k < i; k++) kept.add(k); bwDone = i; }
        while (queue.length && queue[0].tick) queue.shift(); // the substitution ends: so do its heredocs
        s = "x".repeat(e + 1) + t.slice(e + 1); open = null; tq = null; tpend = [];
      } else if (open) {
        // 1.2.29 C64-B: a line that starts inside "…" (or inside `…` / $(…) nested in one) resumes the nested scan
        // 1.2.30 C65-B: heredocs opened in a $(…) on such a line are real too (nh); when the line still ends inside the
        // $(…) their bodies start on the next line (bash 5.2.21), otherwise where they end can't be told: kept to the end
        const nh = [];
        const n = open === '"' || Array.isArray(open) ? resumeNest(t, open, nh) : null;
        const e = n ? n.end : closeOf(t, open);
        const nhs = nestedHds(t, nh);
        if (e < t.length) { s = "x".repeat(e + 1) + t.slice(e + 1); open = null; tq = null; tpend = []; if (nhs.some((h) => h.past)) kept.add(i); for (const h of nhs) h.word = "\n"; queue.push(...nhs); }
        else if (nhs.length) {
          if (!inCmdNest(n.open)) for (const h of nhs) h.word = "\n";
          open = n.open; kept.add(i); queue.push(...nhs); continue;
        }
        else if (open === "`") {
          inTick = true;
          if (tq) {
            const m = tq === '"' || Array.isArray(tq) ? resumeNest(t, tq) : null; // 1.2.29 C64-B (scope 2b)
            const f = m ? m.end : closeOf(t, tq);
            if (f >= t.length) { if (m) tq = m.open; kept.add(i); continue; } // the whole line is inside a string in the backtick text
            s = "x".repeat(f + 1) + t.slice(f + 1); tq = null;
          }
        }
        else { if (n) open = n.open; kept.add(i); continue; } // the whole line is inside '…' / "…" / $'…'
      }
      const code = stripArith(codeOf(s, lang === "dockerfile"));
      const hs = heredocsOf(code); // fix88 item 7: no heredoc inside $(( ))
      // 1.2.29 C64-B: a delimiter word that runs into a line-end `\` goes on on the next line (bash joins them), so it is
      // not known here: such a heredoc never ends (keep on doubt: its "body" is kept to the end of the file)
      for (const h of hs) if (h.c) h.word = "\n";
      // 1.2.31 C66-B (bash 5.2.21, c66b fuzz judge): a word whose text runs on past this line's end (`cat <<`\E | cat␠␠` /
      // "`": the blanks are part of the delimiter word) keeps the opener line itself too (keep-only). Inside a backtick
      // text a backtick in the word ends that text instead, so there only a quote / line-end `\` counts; on a code line
      // an opener inside a backtick span that closes on the line is skipped (as `inside a closed` below).
      const runsOn = (h) => h.past === "q" || (h.past === "t" && !inTick);
      // 1.2.30 C65-B: a heredoc opened in a $(…) inside "…" (n) — certain only when it is the line's only kind of opener
      // and the line ends in that $(…)'s command text (its body is then read from the next line, the "…" still open)
      const hn = hs.filter((h) => h.n);
      if (hn.length && (inTick || hn.length < hs.length)) for (const h of hs) h.word = "\n";
      if (inTick) {
        tq = openAfter(code); // no unescaped backtick on this line, so a quote kind or null
        for (const h of hs) h.tick = true;
        if (pend.length) kept.add(i); // 1.2.30 C65-B: see `if (open === "`")` below
        if (hs.some(runsOn)) kept.add(i); // 1.2.31 C66-B
        if (tq) { kept.add(i); tpend.push(...hs); } else { queue.push(...tpend, ...hs); tpend = []; }
        continue;
      }
      const o = lang === "shell" ? openAt(code) : null;
      open = o ? o.kind : null;
      if (hs.some((h) => runsOn(h) && !(o && o.ticks.some(([a, b]) => a < h.at && h.at < b && b < code.length)))) kept.add(i); // 1.2.31 C66-B
      const now = [], pend0 = pend.length;
      if (hn.length) {
        if (!inCmdNest(open) && open) for (const h of hs) h.word = "\n";
        if (open) { kept.add(i); queue.push(...hs); continue; }
      }
      for (const h of hs) {
        if (o && o.ticks.some(([a, b]) => a < h.at && h.at < b && b < code.length)) continue; // inside a closed `…`
        if (open === "`" && h.at > o.at) { h.tick = true; now.push(h); } else pend.push(h);
      }
      // bash reads a heredoc's body after the first newline outside quotes: openers on a line that ends inside
      // '…' / "…" / $'…' (or a backtick) wait for the line that closes it (`echo "a` / `#" <<A; echo 'b` / `#' <<B` / A's body …)
      if (open === "`") {
        // 1.2.30 C65-B (rev-vc76b, "when unsure, keep"): a line that ends inside a multi-line backtick while heredoc
        // openers from EARLIER lines still wait (pend) is kept, and so is every line of that backtick text: where bash starts those bodies
        // (and what the text then is) depends on how it reads the substitution, which this scan can't tell (bash 5.2.21:
        // `cat << E `# x `y `` … `x=`cat << E`; echo "[$x]"␠␠` / `echo a\t`: both lines' blanks change the output)
        if (pend0) kept.add(i);
        tq = openAfter(code.slice(o.at + 1));
        if (tq) { kept.add(i); tpend.push(...now); } else queue.push(...now);
      } else if (open) kept.add(i);
      // 1.2.29 C64-B: a command line that ends in a `\` continuation goes on on the next line, and its heredocs' bodies
      // start after the line that ends it (`cat <<A \` / `| tr a b` / A's body …): the openers wait in `pend`
      else if (endsInContinuation(code)) { /* the command goes on */ }
      else { queue.push(...pend); pend = []; }
    }
    if (bad && busy()) kept.add(lines.length - 1); // 1.2.32 C67-B: the bad word is still open at the end of the file
    if (lang === "shell" && lines.length && tickNow()) tickBs(lines.length - 1); // 1.2.33 C68-B2: the last line too
  }
  return kept;
}

// 1.2.27 C62-B2: index of the character that closes [open] in a line that starts inside it (t.length = not on this
// line). '…' has no escapes; "…", $'…' and `…` skip the character after a `\`.
function closeOf(t, open) {
  if (open === "'") return quoteEnd(t, 0);
  if (open === '"') return dqEnd(t, 0);
  if (open === "$'") return ansiEnd(t, 0);
  return tickEnd(t, 0);
}
function tickEnd(t, s) {
  for (let k = s; k < t.length; k++) { if (t[k] === "\\") k++; else if (t[k] === "`") return k; }
  return t.length;
}
// the quote still open at the end of a line's code part (null = none), scanned like heredocsOf
function openAfter(code) { const o = openAt(code); return o ? o.kind : null; }
// 1.2.28 C63-B: the same scan, also telling where that quote opens (at) and every backtick span on the line (ticks:
// [start, end]; end = code.length when it doesn't close on the line)
function openAt(code) {
  const ticks = [];
  for (let i = 0; i < code.length; i++) {
    const ch = code[i];
    if (ch === "\\") { i++; continue; }
    let e = -1, kind = null;
    if (ch === "'") { e = quoteEnd(code, i + 1); kind = "'"; }
    else if (ch === '"') { const r = scanNest(code, i + 1, ['"']); e = r.end; kind = r.st.length === 1 && r.st[0] === '"' ? '"' : r.st; } // 1.2.29 C64-B
    else if (ch === "$" && code[i + 1] === "'") { e = ansiEnd(code, i + 2); kind = "$'"; }
    else if (ch === "`") { e = tickEnd(code, i + 1); kind = "`"; ticks.push([i, e]); }
    // 1.2.31 C66-B (rev-vc77 SHOULD-1, U1/U4/U5): an unquoted `${…}` is scanned with its nested quotes; one that doesn't
    // close on the line is an open kind (the stack), so the line is kept and the next one resumes inside it (resumeNest)
    else if (ch === "$" && code[i + 1] === "{") { const r = scanNest(code, i + 2, ["${"]); e = r.end; kind = r.st; }
    else continue;
    if (e >= code.length) return { kind, at: i, ticks };
    i = e;
  }
  return ticks.length ? { kind: null, at: -1, ticks } : null;
}

// ---------------------------------------------------------------- 1.2.26 C61-B4 (rev-vc73c MUST-1, option (a))
// FROZEN COPY of the shipped 1.2.25 vc72 kept-line rules (vc72's codeOf / braceEnd / stripArith / HEREDOC / keptLines,
// byte-for-byte logic; source: the vc72 tree's editor-src/src/trim.js). Why it exists: three reviews in a row
// (rev-vc73, rev-vc73b, rev-vc73c) found new inputs where the newer comment / heredoc rules removed trailing spaces inside
// a real bash heredoc that vc72 kept. The bar is "never trim more than vc72 inside a real bash heredoc"; keeping the union
// of both kept sets meets it by construction, whatever gaps the newer parser still has (a line is trimmed only when BOTH
// rule sets would trim it). The newer rules can still keep MORE than vc72 (the 1.2.25/1.2.26 wins stay); where they
// would trim more (e.g. `echo [[ a;#c <<X`, an argument `[[`), the result is vc72's. DO NOT EDIT these functions to fix a
// parser gap: fix the current rules above instead (1.2.27 C62-B did: heredocsOf + the new comment starts).
// 1.2.27 C62-B (rev-vc73d NIT-3): the copy now has its own YAML_BLOCK / indentOf (V72_YAML_BLOCK, v72IndentOf, vc72's
// text), so nothing outside this block can change what it keeps.
// tools/trim_js_test.mjs pins this copy against the vc72 file and asserts trimmed(tree) ⊆ trimmed(vc72).
const V72_YAML_BLOCK = /(?::|^[ \t]*-|^)[ \t]*[|>][1-9]?[+-]?[1-9]?(?:[ \t]+#.*)?$/;
const v72IndentOf = t => /^[ \t]*/.exec(t)[0].length;
const V72_HEREDOC = /(?<!<)<<(-?)[ \t]*\\?(["']?)([A-Za-z_][A-Za-z0-9_]*)\2/g;
function v72BraceEnd(t, open) {
  let depth = 1, q = null;
  for (let k = open + 1; k < t.length; k++) {
    const c = t[k];
    if (q === "'") { if (c === "'") q = null; continue; }
    if (c === "\\") { k++; continue; }
    if (q === '"') { if (c === '"') q = null; continue; }
    if (c === "'" || c === '"') { q = c; continue; }
    if (c === "{") depth++;
    else if (c === "}" && --depth === 0) return k;
  }
  return t.length - 1;
}
export function v72CodeOf(t, lineStartOnly) {
  if (lineStartOnly) return /^[ \t]*#/.test(t) ? "" : t;
  let q = null;
  let cond = false;
  for (let i = 0; i < t.length; i++) {
    const ch = t[i];
    if (q === "'") { if (ch === "'") q = null; continue; }
    if (ch === "\\") { i++; continue; }
    if (q === '"') { if (ch === '"') q = null; continue; }
    if (ch === "'" || ch === '"') { q = ch; continue; }
    if (ch === "$" && t[i + 1] === "{") { i = v72BraceEnd(t, i + 1); continue; }
    const wordStart = i === 0 || /[\s;|&(]/.test(t[i - 1]);
    if (!cond && wordStart && t.startsWith("[[", i) && (i + 2 === t.length || /\s/.test(t[i + 2]))) { cond = true; i++; continue; }
    if (cond && /\s/.test(t[i - 1] || "") && t.startsWith("]]", i) && (i + 2 === t.length || /[\s;|&)]/.test(t[i + 2]))) { cond = false; i++; continue; }
    if (ch === "#" && (i === 0 || /\s/.test(t[i - 1]) || (!cond && /[;|&]/.test(t[i - 1])))) return t.slice(0, i);
  }
  return t;
}
function v72StripArith(t) {
  let out = "";
  let q = null;
  for (let i = 0; i < t.length; i++) {
    const ch = t[i];
    if (q === "'") { out += ch; if (ch === "'") q = null; continue; }
    if (ch === "\\") { out += t.slice(i, i + 2); i++; continue; }
    if (q === '"') { out += ch; if (ch === '"') q = null; continue; }
    if (ch === "'" || ch === '"') { q = ch; out += ch; continue; }
    if (ch === "(" && t[i + 1] === "(") {
      let depth = 2, j = i + 2;
      for (; j < t.length && depth > 0; j++) { if (t[j] === "(") depth++; else if (t[j] === ")") depth--; }
      if (depth !== 0) { out += ch; continue; }
      const end = j - 2;
      out += "((" + " ".repeat(Math.max(0, end - (i + 2))) + "))";
      i = j - 1;
      continue;
    }
    out += ch;
  }
  return out;
}
export function trimV72Kept(lines, lang) {
  const kept = new Set();
  if (lang === "yaml") {
    for (let i = 0; i < lines.length; i++) {
      const t = typeof lines[i] === "string" ? lines[i] : "";
      const head = t.replace(/[ \t]+$/, "");
      if (!V72_YAML_BLOCK.test(head)) continue;
      const ind = v72IndentOf(t);
      let j = i + 1;
      for (; j < lines.length; j++) {
        const b = typeof lines[j] === "string" ? lines[j] : "";
        if (b.trim() !== "" && v72IndentOf(b) <= ind) break;
        kept.add(j);
      }
      i = j - 1;
    }
  } else if (lang === "shell" || lang === "dockerfile") {
    const queue = [];
    for (let i = 0; i < lines.length; i++) {
      const t = typeof lines[i] === "string" ? lines[i] : "";
      if (queue.length) {
        const d = queue[0];
        const body = d.dash ? t.replace(/^\t+/, "") : t;
        if (body === d.word) { queue.shift(); continue; }
        kept.add(i);
        continue;
      }
      const code = v72StripArith(v72CodeOf(t, lang === "dockerfile"));
      V72_HEREDOC.lastIndex = 0;
      let m;
      while ((m = V72_HEREDOC.exec(code)) !== null) queue.push({ dash: m[1] === "-", word: m[3] });
    }
  }
  return kept;
}

// line indexes whose trailing spaces / tabs are content for [lang]: the union of the current rules and the frozen vc72
// rules (1.2.26 C61-B4) — a line is trimmed only when both rule sets would trim it.
export function keptLines(lines, lang) {
  const kept = keptLinesTree(lines, lang);
  for (const i of trimV72Kept(lines, lang)) kept.add(i);
  return kept;
}

export function planTrim(lines, ranges, opts) {
  const lang = opts && typeof opts.lang === "string" ? opts.lang : null;
  const pick = linesOf(lines.length, ranges);
  const idx = pick || lines.map((_, i) => i);
  const kept = lang ? keptLines(lines, lang) : new Set();
  const countCont = !lang || CONT_LANGS.includes(lang);
  const changes = [];
  let cont = 0;
  // 1.2.24 C59-B (fix87, rev-vc70 NIT-2 i): shell lines trimmed down to a kept `\ ` (an escaped space, part of the word —
  // not a continuation); the snack says how many, so a `cmd \␠␠` that stays `cmd \␠` isn't a silent surprise
  let esc = 0;
  // 1.2.34 C69-F (rev-vc81 SHOULD-2): lines in scope that end in spaces / tabs but are KEPT (their blanks may be content:
  // a heredoc body, a string, a command around a bad `$((`…) — the snack says so instead of "No trailing spaces"
  let held = 0;
  for (const i of idx) {
    const t = lines[i];
    if (typeof t !== "string") continue;
    if (kept.has(i)) {
      const f = trailFrom(t);
      if (f >= 0 && f + (lang === "shell" && endsInContinuation(t.slice(0, f)) ? 1 : 0) < t.length) held++;
      continue;
    }
    let from = trailFrom(t);
    if (from < 0) continue;
    // shell: `word\ ` = an escaped space (part of the word) — keep that one space
    const keepEsc = lang === "shell" && endsInContinuation(t.slice(0, from));
    if (keepEsc) from++;
    if (from >= t.length) continue;
    changes.push({ line: i, from, to: t.length });
    if (keepEsc) esc++;
    if (countCont && endsInContinuation(t.slice(0, from))) cont++;
  }
  // `esc` / `held` only when > 0 (the 1.2.23 answer shape stays the same otherwise)
  const out = { changes, lines: changes.length, cont };
  if (esc) out.esc = esc;
  if (held) out.held = held;
  out.scope = pick ? "sel" : "all";
  return out;
}

export function applyTrim(lines, plan) {
  const out = lines.slice();
  for (const c of plan.changes) out[c.line] = out[c.line].slice(0, c.from) + out[c.line].slice(c.to);
  return out;
}
