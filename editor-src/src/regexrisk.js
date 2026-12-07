// Consolu editor (Lu Labs): refuse search patterns whose matching time can grow exponentially with the text
// (review-sec-0.3 NIT-3). A JavaScript regex runs to completion on the page's only thread, so the per-pass time
// budget in main.js (countMatches) can stop a long pass between two matches but never one runaway match:
// `(a+)+$x` doubles its time with every extra "a" (22 a's ~0.2 s, 30 a's ~a minute). CodeMirror's own search
// highlighter would run such a pattern too, so main.js checks the pattern HERE, before CodeMirror ever sees it.
// Static check only (the pattern is never run). It flags the classic ambiguous-loop shapes:
//  A. a repeated group whose body holds a variable-count loop that can absorb everything else the body must
//     match, so one run of text splits across iterations in exponentially many ways:
//     (a+)+   (a*)*   (\w+\s?)+   (.*,)*   ((ab)+)+   (a{1,9})+   (a?a)+   (\d+,?)+
//  B. a repeated alternation with two branches that start with the same character, one of them a single
//     character (or empty):  (\w|\d)+   (.|\s)*   (a|a)*   (a|b|ab)+
// Not flagged (one way to split): (\w+\.)+  (\S+\s+)+  ([^,]*,)+  (\d{1,3}\.){3}  (?:[^"\\]|\\.)*  (ab|ac)+.
// Polynomial patterns (.*x, a*a*x) are left to the time budget. The source has already compiled with CodeMirror's
// "gmu" flags, so this parser follows the Unicode-mode grammar; anything it doesn't understand counts as not risky.

const MAXCP = 0x10ffff;

// ---------- code point sets: sorted, merged [lo, hi] intervals ----------
function norm(iv) {
  const s = iv.map(r => [r[0], r[1]]).sort((a, b) => a[0] - b[0]);
  const out = [];
  for (const [a, b] of s) {
    const last = out[out.length - 1];
    if (last && a <= last[1] + 1) last[1] = Math.max(last[1], b);
    else out.push([a, b]);
  }
  return out;
}
const union = (a, b) => (a.length ? (b.length ? norm(a.concat(b)) : a) : b);
function complement(a) {
  const out = [];
  let next = 0;
  for (const [lo, hi] of a) {
    if (lo > next) out.push([next, lo - 1]);
    next = hi + 1;
  }
  if (next <= MAXCP) out.push([next, MAXCP]);
  return out;
}
function overlaps(a, b) {
  for (let i = 0, j = 0; i < a.length && j < b.length;) {
    if (a[i][1] < b[j][0]) i++;
    else if (b[j][1] < a[i][0]) j++;
    else return true;
  }
  return false;
}
// case-insensitive: an ASCII letter also stands for its other case (non-ASCII folding is ignored, which can only
// hide an overlap, never invent one)
function fold(cs) {
  const add = [];
  for (const [lo, hi] of cs) {
    const a = Math.max(lo, 0x41), b = Math.min(hi, 0x5a);
    if (a <= b) add.push([a + 32, b + 32]);
    const c = Math.max(lo, 0x61), d = Math.min(hi, 0x7a);
    if (c <= d) add.push([c - 32, d - 32]);
  }
  return add.length ? union(cs, add) : cs;
}

const EMPTY = [];
const ANY = [[0, MAXCP]];
const DIGIT = [[0x30, 0x39]];
const WORD = [[0x30, 0x39], [0x41, 0x5a], [0x5f, 0x5f], [0x61, 0x7a]];
const SPACE = norm([[9, 13], [32, 32], [0xa0, 0xa0], [0x1680, 0x1680], [0x2000, 0x200a], [0x2028, 0x2029],
  [0x202f, 0x202f], [0x205f, 0x205f], [0x3000, 0x3000], [0xfeff, 0xfeff]]);
const DOT = complement(norm([[10, 10], [13, 13], [0x2028, 0x2029]]));
const CLASS = { d: DIGIT, D: complement(DIGIT), w: WORD, W: complement(WORD), s: SPACE, S: complement(SPACE) };
// \p{…} / \P{…}: the exact set, asked from the engine once per escape (cached; ~1.1M tests, measured in the lane file)
const propCache = new Map();
function propSet(esc) {
  if (propCache.has(esc)) return propCache.get(esc);
  let re;
  try { re = new RegExp("^" + esc + "$", "u"); } catch (e) { return ANY; }
  const iv = [];
  let lo = -1;
  for (let c = 0; c <= MAXCP + 1; c++) {
    const inSet = c <= MAXCP && re.test(String.fromCodePoint(c));
    if (inSet) { if (lo < 0) lo = c; } else if (lo >= 0) { iv.push([lo, c - 1]); lo = -1; }
  }
  const out = norm(iv);
  if (propCache.size < 32) propCache.set(esc, out);
  return out;
}

// ---------- parser (Unicode-mode grammar) → { k: seq|alt|atom|group|quant|assert|backref } ----------
const BAD = {};
function parse(src, ignoreCase) {
  let i = 0;
  const n = src.length;
  const cs = c => (ignoreCase ? fold(c) : c);
  const cp = () => { const c = src.codePointAt(i); i += c > 0xffff ? 2 : 1; return c; };
  const upto = ch => { const e = src.indexOf(ch, i); if (e < 0) throw BAD; i = e + 1; };

  function disjunction() {
    const alts = [alternative()];
    while (src[i] === "|") { i++; alts.push(alternative()); }
    return alts.length === 1 ? alts[0] : { k: "alt", alts };
  }
  function alternative() {
    const items = [];
    while (i < n && src[i] !== "|" && src[i] !== ")") items.push(term());
    return { k: "seq", items };
  }
  function term() {
    const c = src[i];
    if (c === "^" || c === "$") { i++; return { k: "assert" }; }
    if (c === "\\" && (src[i + 1] === "b" || src[i + 1] === "B")) { i += 2; return { k: "assert" }; }
    let atom;
    if (c === "(") atom = group();
    else if (c === "[") atom = { k: "atom", cs: charClass() };
    else if (c === ".") { i++; atom = { k: "atom", cs: cs(DOT) }; }
    else if (c === "\\") atom = atomEscape();
    else { const v = cp(); atom = { k: "atom", cs: cs([[v, v]]) }; }
    return quantifier(atom);
  }
  function quantifier(atom) {
    let min, max;
    const c = src[i];
    if (c === "*") { min = 0; max = Infinity; i++; }
    else if (c === "+") { min = 1; max = Infinity; i++; }
    else if (c === "?") { min = 0; max = 1; i++; }
    else if (c === "{") {
      const m = /^\{(\d+)(,(\d*))?\}/.exec(src.slice(i));
      if (!m) throw BAD;
      min = +m[1];
      max = m[2] ? (m[3] === "" ? Infinity : +m[3]) : min;
      i += m[0].length;
    } else return atom;
    if (src[i] === "?") i++; // lazy: same ambiguity as greedy
    return { k: "quant", body: atom, min, max };
  }
  function group() {
    i++;
    let look = false;
    if (src[i] === "?") {
      const a = src[i + 1], b = src[i + 2];
      if (a === ":") i += 2;
      else if (a === "=" || a === "!") { i += 2; look = true; }
      else if (a === "<" && (b === "=" || b === "!")) { i += 3; look = true; }
      else if (a === "<") upto(">"); // named group
      else { // modifiers group (?i:...) / (?-i:...)
        const m = /^\?[a-z]*(-[a-z]*)?:/.exec(src.slice(i));
        if (!m) throw BAD;
        i += m[0].length;
      }
    }
    const body = disjunction();
    if (src[i] !== ")") throw BAD;
    i++;
    return { k: "group", body, look };
  }
  function atomEscape() {
    i++;
    const c = src[i];
    if (c && Object.prototype.hasOwnProperty.call(CLASS, c)) { i++; return { k: "atom", cs: cs(CLASS[c]) }; }
    if (c === "p" || c === "P") { const s = i - 1; upto("}"); return { k: "atom", cs: cs(propSet(src.slice(s, i))) }; }
    if (c === "k") { upto(">"); return { k: "backref" }; }
    if (c >= "1" && c <= "9") { while (i < n && src[i] >= "0" && src[i] <= "9") i++; return { k: "backref" }; }
    const v = charEscape();
    return { k: "atom", cs: cs([[v, v]]) };
  }
  function charEscape() { // just after the backslash; returns one code point
    const c = src[i];
    switch (c) {
      case "t": i++; return 9;
      case "n": i++; return 10;
      case "v": i++; return 11;
      case "f": i++; return 12;
      case "r": i++; return 13;
      case "0": i++; return 0;
      case "c": i += 2; return src.charCodeAt(i - 1) % 32;
      case "x": { const v = parseInt(src.substr(i + 1, 2), 16); i += 3; if (isNaN(v)) throw BAD; return v; }
      case "u": {
        if (src[i + 1] === "{") { const e = src.indexOf("}", i); if (e < 0) throw BAD; const v = parseInt(src.slice(i + 2, e), 16); i = e + 1; return v; }
        let v = parseInt(src.substr(i + 1, 4), 16);
        i += 5;
        if (isNaN(v)) throw BAD;
        if (v >= 0xd800 && v <= 0xdbff && src[i] === "\\" && src[i + 1] === "u") {
          const lo = parseInt(src.substr(i + 2, 4), 16);
          if (lo >= 0xdc00 && lo <= 0xdfff) { i += 6; v = 0x10000 + ((v - 0xd800) << 10) + (lo - 0xdc00); }
        }
        return v;
      }
      default: return cp(); // identity escape of a syntax character: \. \/ \\ \( …
    }
  }
  function classAtom() {
    if (src[i] !== "\\") return { cp: cp() };
    i++;
    const c = src[i];
    if (c && Object.prototype.hasOwnProperty.call(CLASS, c)) { i++; return { set: CLASS[c] }; }
    if (c === "p" || c === "P") { const s = i - 1; upto("}"); return { set: propSet(src.slice(s, i)) }; }
    if (c === "b") { i++; return { cp: 8 }; }
    if (c === "-") { i++; return { cp: 45 }; }
    return { cp: charEscape() };
  }
  function charClass() {
    i++;
    let neg = false;
    if (src[i] === "^") { neg = true; i++; }
    let set = EMPTY;
    while (i < n && src[i] !== "]") {
      const a = classAtom();
      if (a.cp !== undefined && src[i] === "-" && i + 1 < n && src[i + 1] !== "]") {
        i++;
        const b = classAtom();
        if (b.cp === undefined || b.cp < a.cp) throw BAD;
        set = union(set, [[a.cp, b.cp]]);
        continue;
      }
      set = union(set, a.set || [[a.cp, a.cp]]);
    }
    if (src[i] !== "]") throw BAD;
    i++;
    set = cs(set);
    return neg ? complement(set) : set;
  }

  const tree = disjunction();
  if (i !== n) throw BAD;
  return tree;
}

// ---------- analysis ----------
function minLen(nd) {
  switch (nd.k) {
    case "atom": return 1;
    case "seq": return nd.items.reduce((s, x) => s + minLen(x), 0);
    case "alt": return Math.min(...nd.alts.map(minLen));
    case "group": return nd.look ? 0 : minLen(nd.body);
    case "quant": return nd.min * minLen(nd.body);
    default: return 0; // assert, backref (a backreference can be empty)
  }
}
// every character the node can consume
function alpha(nd) {
  switch (nd.k) {
    case "atom": return nd.cs;
    case "seq": return nd.items.reduce((s, x) => union(s, alpha(x)), EMPTY);
    case "alt": return nd.alts.reduce((s, x) => union(s, alpha(x)), EMPTY);
    case "group": return nd.look ? EMPTY : alpha(nd.body);
    case "quant": return nd.max > 0 ? alpha(nd.body) : EMPTY;
    case "backref": return ANY;
    default: return EMPTY;
  }
}
// characters a match of the node can start with
function first(nd) {
  switch (nd.k) {
    case "atom": return nd.cs;
    case "seq": {
      let s = EMPTY;
      for (const x of nd.items) { s = union(s, first(x)); if (minLen(x) > 0) break; }
      return s;
    }
    case "alt": return nd.alts.reduce((s, x) => union(s, first(x)), EMPTY);
    case "group": return nd.look ? EMPTY : first(nd.body);
    case "quant": return nd.max > 0 ? first(nd.body) : EMPTY;
    case "backref": return ANY;
    default: return EMPTY;
  }
}
// one character set per character that every match of the node must consume
function mand(nd) {
  switch (nd.k) {
    case "atom": return [nd.cs];
    case "seq": return nd.items.flatMap(mand);
    case "alt": return nd.alts.every(b => minLen(b) > 0) ? [first(nd)] : [];
    case "group": return nd.look ? [] : mand(nd.body);
    case "quant": return nd.min > 0 ? mand(nd.body) : [];
    default: return [];
  }
}
// variable-count loops inside `nd`, each with the mandatory characters the rest of `nd` consumes around it
// (lookarounds are atomic in JavaScript: no re-splitting across their edge, so they're not entered)
function innerLoops(nd, outside, out) {
  switch (nd.k) {
    case "seq":
      nd.items.forEach((x, j) => innerLoops(x, outside.concat(nd.items.filter((_, k) => k !== j).flatMap(mand)), out));
      break;
    case "alt": for (const b of nd.alts) innerLoops(b, outside, out); break;
    case "group": if (!nd.look) innerLoops(nd.body, outside, out); break;
    case "quant":
      if (nd.max > nd.min) out.push({ loop: nd, outside });
      innerLoops(nd.body, outside, out);
      break;
  }
  return out;
}
// rule A
function ambiguousLoop(outer) {
  for (const { loop, outside } of innerLoops(outer.body, [], [])) {
    const a = alpha(loop.body);
    if (!a.length) continue;
    if (loop.max === 1 && !outside.length) continue; // (a?)+: an empty iteration ends the loop, one split only
    if (outside.every(m => overlaps(m, a))) return true;
  }
  return false;
}
// rule B
function ambiguousAlt(outer) {
  let b = outer.body;
  for (;;) {
    if (b.k === "group" && !b.look) b = b.body;
    else if (b.k === "seq" && b.items.length === 1) b = b.items[0];
    else break;
  }
  if (b.k !== "alt") return false;
  const br = b.alts;
  for (let x = 0; x < br.length; x++) {
    for (let y = x + 1; y < br.length; y++) {
      if (Math.min(minLen(br[x]), minLen(br[y])) <= 1 && overlaps(first(br[x]), first(br[y]))) return true;
    }
  }
  return false;
}
function walk(nd, f) {
  f(nd);
  if (nd.k === "seq") for (const x of nd.items) walk(x, f);
  else if (nd.k === "alt") for (const x of nd.alts) walk(x, f);
  else if (nd.k === "group" || nd.k === "quant") walk(nd.body, f);
}

/** True when `source` (a regex that already compiled with CodeMirror's flags) has an ambiguous repeated part that
 *  can make one match attempt take exponential time. `ignoreCase` = the search isn't case-sensitive. */
export function regexRisky(source, ignoreCase) {
  const src = String(source);
  // both rules need a repeated group: without one there's nothing to analyse (keeps the common case free)
  if (!/\)[*+{]/.test(src)) return false;
  let tree;
  try { tree = parse(src, !!ignoreCase); } catch (e) { return false; }
  let risky = false;
  walk(tree, nd => {
    if (!risky && nd.k === "quant" && nd.max >= 3 && (ambiguousLoop(nd) || ambiguousAlt(nd))) risky = true;
  });
  return risky;
}
