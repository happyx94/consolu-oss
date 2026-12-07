// Consolu editor: local config checks for the bridge `check` message (EDITOR_CONTRACT.md §2, D-9 LOCAL).
// Every result is {ok, line, col, message}; line/col are 1-based (0/0 when ok). Messages never quote file content:
// JSON errors come from our own scanner, YAML from js-yaml's `reason`, TOML from the first line of smol-toml's message.
import { loadAll, parseEvents, CORE_SCHEMA, mergeTag, YAMLException } from "js-yaml";
import { parse as parseToml, TomlError } from "smol-toml";

const OK = { ok: true, line: 0, col: 0, message: "" };
const MAX_MSG = 140;

function lineCol(text, pos) {
  let line = 1, last = -1;
  for (let i = text.indexOf("\n"); i !== -1 && i < pos; i = text.indexOf("\n", i + 1)) { line++; last = i; }
  return { line, col: pos - last };
}
function bad(text, pos, message) {
  const p = Math.max(0, Math.min(pos, text.length));
  const lc = lineCol(text, p);
  return { ok: false, line: lc.line, col: lc.col, message: String(message).slice(0, MAX_MSG) };
}

// ---- JSON: strict RFC 8259 scanner that only locates the first error (JSON.parse decides validity first) ----
function jsonScan(s) {
  const n = s.length;
  let i = 0;
  const stack = [];
  const ws = () => { while (i < n) { const c = s.charCodeAt(i); if (c === 32 || c === 9 || c === 10 || c === 13) i++; else break; } };
  const err = m => ({ pos: i, message: m });
  const str = () => {
    i++;
    while (i < n) {
      const c = s.charCodeAt(i);
      if (c === 34) { i++; return null; }
      if (c === 92) {
        const e = s.charAt(i + 1);
        if (e === "u") {
          if (!/^[0-9a-fA-F]{4}$/.test(s.substr(i + 2, 4))) { i++; return err("Bad \\u escape: it needs 4 hex digits"); }
          i += 6; continue;
        }
        if ("\"\\/bfnrt".indexOf(e) < 0 || e === "") { i++; return err("Unknown escape sequence in a string"); }
        i += 2; continue;
      }
      if (c < 32) return err(c === 10 ? "Line break inside a string (use \\n)" : "Control character inside a string");
      i++;
    }
    return err("Unterminated string: a closing \" is missing");
  };
  const num = () => {
    const m = /^-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?/.exec(s.slice(i, i + 400));
    if (!m || !m[0] || m[0] === "-") return err("Invalid number");
    i += m[0].length;
    const c = s.charAt(i);
    if (/[0-9.eE+\-a-zA-Z_]/.test(c)) return err("Invalid number");
    return null;
  };
  ws();
  if (i >= n) return err("The file is empty: JSON needs a value");
  let expect = "value", comma = -1;
  for (;;) {
    ws();
    if (expect === "value") {
      if (i >= n) return err("Unexpected end of the file: a value is missing");
      const c = s.charAt(i);
      if (c === "{") { i++; ws(); if (s.charAt(i) === "}") { i++; expect = "after"; } else { stack.push("o"); expect = "key"; } continue; }
      if (c === "[") { i++; ws(); if (s.charAt(i) === "]") { i++; expect = "after"; } else { stack.push("a"); expect = "value"; } continue; }
      if (c === "\"") { const e = str(); if (e) return e; expect = "after"; continue; }
      if (c === "-" || (c >= "0" && c <= "9")) { const e = num(); if (e) return e; expect = "after"; continue; }
      let lit = false;
      for (const w of ["true", "false", "null"]) if (s.startsWith(w, i) && !/[\w$]/.test(s.charAt(i + w.length))) { i += w.length; lit = true; break; }
      if (lit) { expect = "after"; continue; }
      if (c === "]" || c === "}") return err("A value is missing here (trailing comma?)");
      if (c === ",") return err("A value is missing before this comma");
      if (c === "'") return err("Strings must use double quotes");
      if (s.startsWith("//", i) || s.startsWith("/*", i)) return err("Comments are not allowed in JSON");
      return err("Unexpected character: a value is expected");
    }
    if (expect === "key") {
      if (i >= n) return err("Unexpected end of the file inside an object: } is missing");
      const c = s.charAt(i);
      if (c === "}") { if (comma >= 0) i = comma; return err("Trailing comma before }"); }
      if (c === "'") return err("Property names must use double quotes");
      if (c !== "\"") return err(s.startsWith("//", i) || s.startsWith("/*", i) ? "Comments are not allowed in JSON" : "Expected a property name in double quotes");
      const e = str(); if (e) return e;
      ws();
      if (s.charAt(i) !== ":") return err("Expected : after the property name");
      i++; expect = "value"; continue;
    }
    // after a value
    if (!stack.length) { if (i < n) return err("Unexpected text after the end of the JSON value"); return null; }
    const top = stack[stack.length - 1];
    if (i >= n) return err(top === "o" ? "Unexpected end of the file: } is missing" : "Unexpected end of the file: ] is missing");
    const c = s.charAt(i);
    if (c === ",") {
      comma = i; i++; ws();
      if (top === "a" && s.charAt(i) === "]") { i = comma; return err("Trailing comma before ]"); }
      expect = top === "o" ? "key" : "value"; continue;
    }
    if (top === "o" && c === "}") { i++; stack.pop(); continue; }
    if (top === "a" && c === "]") { i++; stack.pop(); continue; }
    if (s.startsWith("//", i) || s.startsWith("/*", i)) return err("Comments are not allowed in JSON");
    return err(top === "o" ? "Expected , or } after the value" : "Expected , or ] after the value");
  }
}

export function checkJson(text) {
  try { JSON.parse(text); return OK; } catch (e) { /* locate below */ }
  const r = jsonScan(text);
  if (r) return bad(text, r.pos, r.message);
  return bad(text, 0, "Invalid JSON");
}

// ---- YAML (multi-document; merge keys allowed, as docker compose uses them) ----
const YAML_SCHEMA = CORE_SCHEMA.withTags(mergeTag);
function yamlFail(text, e) {
  if (e instanceof YAMLException || (e && e.name === "YAMLException")) {
    const m = e.mark;
    if (m && typeof m.line === "number") {
      return { ok: false, line: m.line + 1, col: (m.column || 0) + 1, message: String(e.reason || "Invalid YAML").slice(0, MAX_MSG) };
    }
    return { ok: false, line: 1, col: 1, message: String(e.reason || "Invalid YAML").slice(0, MAX_MSG) };
  }
  return { ok: false, line: 1, col: 1, message: "Invalid YAML" };
}
export function checkYaml(text) {
  try { loadAll(text, { schema: YAML_SCHEMA }); return OK; } catch (e) {
    const reason = e && String(e.reason || "");
    // Custom tags (compose !reset/!override, CloudFormation !Ref …) are fine for the tools that read them:
    // fall back to a syntax-only parse so they don't fail the check.
    if (/^unknown (scalar|sequence|mapping) tag/.test(reason)) {
      try { parseEvents(text, {}); return { ok: true, line: 0, col: 0, message: "custom tags not checked" }; } catch (e2) { return yamlFail(text, e2); }
    }
    return yamlFail(text, e);
  }
}

// ---- TOML ----
export function checkToml(text) {
  try { parseToml(text); return OK; } catch (e) {
    if (e instanceof TomlError || (e && typeof e.line === "number")) {
      let msg = String(e.message || "Invalid TOML").split("\n")[0].replace(/^Invalid TOML document:\s*/, "");
      const ln = text.split("\n")[(e.line || 1) - 1];
      if (/control character/i.test(msg) && ln !== undefined && (e.column || 1) - 1 >= ln.replace(/\r$/, "").length) {
        msg = "Line break inside a string: a closing quote is missing";
      }
      return { ok: false, line: e.line || 1, col: e.column || 1, message: (msg || "Invalid TOML").slice(0, MAX_MSG) };
    }
    return { ok: false, line: 1, col: 1, message: "Invalid TOML" };
  }
}

export function runCheck(format, text) {
  if (format === "json") return checkJson(text);
  if (format === "yaml") return checkYaml(text);
  if (format === "toml") return checkToml(text);
  return { ok: false, line: 0, col: 0, message: "Unsupported format" };
}
