// Consolu editor: language table. Ids follow EDITOR_CONTRACT.md §2 `init.lang`.
import { StreamLanguage, LanguageSupport } from "@codemirror/language";
import { jsonLanguage } from "@codemirror/lang-json";
import { yamlLanguage } from "@codemirror/lang-yaml";
import { xmlLanguage } from "@codemirror/lang-xml";
import { pythonLanguage } from "@codemirror/lang-python";
import { javascriptLanguage } from "@codemirror/lang-javascript";
import { markdownLanguage } from "@codemirror/lang-markdown";
import { shell } from "@codemirror/legacy-modes/mode/shell";
import { dockerFile } from "@codemirror/legacy-modes/mode/dockerfile";
import { toml } from "@codemirror/legacy-modes/mode/toml";
import { properties } from "@codemirror/legacy-modes/mode/properties";
import { nginxMode, caddyMode } from "./modes.js";

const cache = Object.create(null);
const stream = spec => new LanguageSupport(StreamLanguage.define(spec));

const makers = {
  nginx: () => stream(nginxMode),
  caddy: () => stream(caddyMode),
  shell: () => stream(shell),
  dockerfile: () => stream(dockerFile),
  toml: () => stream(toml),
  ini: () => stream(properties),
  env: () => stream(properties),
  json: () => new LanguageSupport(jsonLanguage),
  yaml: () => new LanguageSupport(yamlLanguage),
  xml: () => new LanguageSupport(xmlLanguage),
  python: () => new LanguageSupport(pythonLanguage),
  js: () => new LanguageSupport(javascriptLanguage),
  markdown: () => new LanguageSupport(markdownLanguage),
};

export const LANG_IDS = Object.keys(makers).concat(["plain"]);

/** Returns the extension for a contract language id; unknown ids and "plain" get no highlighting. */
export function languageFor(id) {
  if (!Object.prototype.hasOwnProperty.call(makers, id)) return [];
  return cache[id] || (cache[id] = makers[id]());
}
