// Consolu editor: small StreamLanguage modes written for Consolu (Lu Labs).
// nginx: the @codemirror/legacy-modes nginx mode eats digits/`$` as plain words, so numbers, sizes, variables
// and paths stay uncoloured; config editing is the main use case, so this mode follows the design mocks:
// block keywords, directives, numbers/sizes/on|off, paths/URLs/strings, $variables, comments.
// caddyfile: site addresses, directives, @matchers, {placeholders}, strings, comments, braces.

const NGINX_BLOCKS = new Set(("http server location upstream events stream mail map geo if types limit_except split_clients match").split(" "));
const NUMERIC = /^(\d+(\.\d+)*(:\d+)?|\[[0-9a-fA-F:.]*\](:\d+)?|:\d+)(ms|[kKmMgGsShHdDwWyY])?$/;
const ATOMS = new Set(["on", "off", "true", "false", "yes", "no", "none", "default", "all"]);

function eatString(stream, quote) {
  let escaped = false, ch;
  while ((ch = stream.next()) != null) {
    if (ch === quote && !escaped) return true;
    escaped = !escaped && ch === "\\";
  }
  return false;
}

export const nginxMode = {
  name: "nginx",
  startState: () => ({ depth: 0, directive: true, quote: null }),
  copyState: s => ({ depth: s.depth, directive: s.directive, quote: s.quote }),
  token(stream, state) {
    if (state.quote) {
      if (eatString(stream, state.quote)) state.quote = null;
      return "string";
    }
    if (stream.eatSpace()) return null;
    const ch = stream.peek();
    if (ch === "#") { stream.skipToEnd(); return "comment"; }
    if (ch === "\"" || ch === "'") {
      stream.next();
      if (!eatString(stream, ch)) state.quote = ch;
      state.directive = false;
      return "string";
    }
    if (ch === "{") { stream.next(); state.depth++; state.directive = true; return "brace"; }
    if (ch === "}") { stream.next(); state.depth = Math.max(0, state.depth - 1); state.directive = true; return "brace"; }
    if (ch === ";") { stream.next(); state.directive = true; return "punctuation"; }
    if (ch === "(" || ch === ")") { stream.next(); return "paren"; }
    if (ch === "$") {
      stream.next();
      if (stream.eat("{")) { stream.eatWhile(/[\w]/); stream.eat("}"); } else stream.eatWhile(/[\w]/);
      state.directive = false;
      return "variableName.special";
    }
    if (state.directive) {
      stream.eatWhile(/[^\s;{}#"'$]/);
      state.directive = false;
      const w = stream.current();
      return NGINX_BLOCKS.has(w) ? "keyword" : "propertyName";
    }
    // argument: stop at $ so "$scheme://$host$uri" colours its variables
    if (/[=~^*!]/.test(ch) && stream.match(/^(=|~\*|~|\^~|!~\*|!~|!=)(?=\s)/)) return "operator";
    stream.eatWhile(/[^\s;{}#"'$()]/);
    const w = stream.current();
    if (!w) { stream.next(); return null; }
    if (NUMERIC.test(w)) return "number";
    if (ATOMS.has(w)) return "atom";
    if (w.charAt(0) === "/" || w.charAt(0) === "~" || w.indexOf("://") > 0 || w.startsWith("unix:")) return "string";
    return null;
  },
  indent(state, textAfter, cx) {
    if (state.quote) return null;
    const close = /^\s*\}/.test(textAfter) ? 1 : 0;
    return Math.max(0, state.depth - close) * cx.unit;
  },
  languageData: { commentTokens: { line: "#" }, indentOnInput: /^\s*\}$/ },
};

export const caddyMode = {
  name: "caddyfile",
  startState: () => ({ depth: 0, first: true, quote: null }),
  copyState: s => ({ depth: s.depth, first: s.first, quote: s.quote }),
  token(stream, state) {
    if (stream.sol()) state.first = true;
    if (state.quote) {
      if (eatString(stream, state.quote)) state.quote = null;
      return "string";
    }
    if (stream.eatSpace()) return null;
    const ch = stream.peek();
    const prev = stream.pos === 0 ? " " : stream.string.charAt(stream.pos - 1);
    if (ch === "#" && /\s/.test(prev)) { stream.skipToEnd(); return "comment"; }
    if (ch === "\"" || ch === "`") {
      stream.next();
      if (!eatString(stream, ch)) state.quote = ch;
      state.first = false;
      return "string";
    }
    if (ch === "{") {
      if (stream.match(/^\{[^\s{}]+\}/)) { state.first = false; return "variableName.special"; }
      stream.next(); state.depth++; state.first = true; return "brace";
    }
    if (ch === "}") { stream.next(); state.depth = Math.max(0, state.depth - 1); state.first = true; return "brace"; }
    if (ch === "@") { stream.next(); stream.eatWhile(/[^\s{}]/); state.first = false; return "labelName"; }
    stream.eatWhile(/[^\s{}"`]/);
    let w = stream.current();
    if (!w) { stream.next(); return null; }
    // a placeholder glued inside a word, e.g. /srv/{host}/x: keep it simple, colour the whole word as a path
    if (state.first) {
      state.first = false;
      if (state.depth === 0) return /^\(.*\)$/.test(w) ? "variableName.definition" : "keyword";
      return "propertyName";
    }
    if (/^\d+(\.\d+)?(ms|s|m|h|d|[kKmMgG][bB]?|[kKmMgG]i[bB])?$/.test(w) || /^:\d+$/.test(w)) return "number";
    if (ATOMS.has(w)) return "atom";
    if (w.charAt(0) === "/" || w.charAt(0) === "*" || w.indexOf("://") > 0 || w.startsWith("unix/")) return "string";
    return null;
  },
  indent(state, textAfter, cx) {
    if (state.quote) return null;
    const close = /^\s*\}/.test(textAfter) ? 1 : 0;
    return Math.max(0, state.depth - close) * cx.unit;
  },
  languageData: { commentTokens: { line: "#" }, indentOnInput: /^\s*\}$/, closeBrackets: { brackets: ["(", "[", "{", "\"", "`"] } },
};
