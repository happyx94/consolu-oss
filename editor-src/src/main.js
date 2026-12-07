// Consolu editor (Lu Labs): sealed CodeMirror 6 page driven over one WebMessagePort (EDITOR_CONTRACT.md §1 D-4, §2).
// No network, no storage, no console output of content. Everything the page does is a reply to a bridge message
// or an editor event.
import { EditorState, Compartment, Transaction, EditorSelection, Annotation, StateEffect, StateField } from "@codemirror/state";
import {
  EditorView, lineNumbers, highlightActiveLine, highlightActiveLineGutter, drawSelection, keymap, highlightSpecialChars,
  Decoration, ViewPlugin,
} from "@codemirror/view";
import {
  history, defaultKeymap, historyKeymap, undo, redo, undoDepth, redoDepth, indentMore, indentLess, cursorCharLeft,
  cursorCharRight, cursorLineBoundaryBackward, cursorLineBoundaryForward, selectAll, indentWithTab, isolateHistory,
} from "@codemirror/commands";
import { indentUnit, bracketMatching, syntaxHighlighting, indentOnInput, getIndentUnit } from "@codemirror/language";
import {
  search, SearchQuery, setSearchQuery, getSearchQuery, openSearchPanel, closeSearchPanel, findNext, findPrevious,
  replaceNext, replaceAll,
} from "@codemirror/search";
import { closeBrackets, closeBracketsKeymap, insertBracket } from "@codemirror/autocomplete";
import { languageFor } from "./langs.js";
import { highlight, baseTheme, fontTheme } from "./theme.js";
import { whenKeyFree, holdRefreshes, keepHeldEnter } from "./heldkey.js";
import { changeField, changeGutter, setChanges, diffLines, buildChanges } from "./changes.js";
import { runCheck } from "./check.js";
import { ADD_SPECIAL, renderSpecial } from "./invisible.js";
import { hangIndent, hangSelection } from "./hang.js";
import { caretAboveKeyboard } from "./imefit.js";
import { reconfigureKeepingTop, cancelKeepTop } from "./keeptop.js";
import { regexRisky } from "./regexrisk.js";
import { planComment } from "./comment.js";
import { planDuplicate, blockOf } from "./dup.js";
import { planTrim } from "./trim.js";
import { planDelete } from "./dellines.js";
import { touchSelect } from "./rotap.js";

const BRIDGE = "consolu-bridge-v1";
const CM_VERSION = __CM_VERSION__;
const SEARCH_CAP = 99999;
// review-sec-0.3 NIT-3: a regex counting pass stops after this long (checked before every RegExp.exec, i.e. per line or
// per multi-line chunk) and reports what it counted with `timedOut:true`
const SEARCH_BUDGET_MS = 1000;
const NEAR_BUDGET_MS = 300; // the same, for finding the one match to select (selectNearest, the RC18-E01 check)
const SELECTION_CAP = 65536; // getSelection (RC17-E01): at most this many UTF-16 units of the main selection
const meta = document.querySelector('meta[name="consolu-bundle"]');
const BUNDLE = meta ? meta.getAttribute("content") : "";
// Which input path CodeMirror will take (same test as @codemirror/view's DOMObserver): Android Chrome >= 126 with
// EditContext uses it, everything else uses contenteditable. Reported in `ready` for device QA (additive field).
const UA = navigator.userAgent, CHROME = /Chrome\/(\d+)/.exec(UA);
const INPUT = window.EditContext && /Android\b/.test(UA) && !(CHROME && +CHROME[1] < 126) ? "editcontext" : "contenteditable";

let port = null;
let view = null;
let dropped = 0;
let baseline = [""];          // baseline (opened / last saved) text as lines
let baselineText = "";
let searchIsOpen = false;
// search state beyond CodeMirror's: the query native asked for (searchQ), whether it is refused as too costly
// (searchBlocked, NIT-3: CodeMirror then holds an empty query), and the match last reported as current (shownMatch,
// RC18-E01: the one the find bar's 「2 of 2」 points at, mapped through edits until the next report)
let searchQ = null, searchBlocked = false, shownMatch = null;
let changeTimer = 0, cursorTimer = 0, searchTimer = 0;
let lastFocus = null;
let strings = {};
let curWrap = false, curFontPx = 13; // what the view shows now (setWrap / setFont keep the reading position, keeptop.js)
let curTheme = "dark"; // tabs05: the page-wide theme (setTheme); a stored tab is brought up to date when it is shown
let editContextOn = true; // last init/tabOpen's editContext choice (device-QA escape hatch), kept for every later view
const fontSize = px => Math.max(8, Math.min(40, Number(px) || 13)); // same clamp as theme.js fontTheme

// ---------- tabs (bridge v1 rev 4, WORKSPACE_CONTRACT §4; lane tabs05) ----------
// The page holds at most MAX_TABS documents, each a CodeMirror EditorState kept whole (document, undo history, selection,
// search query and panel, change marks) plus what the module globals above hold for the shown one (baseline, search
// bookkeeping) and its scroll position. Exactly one tab is shown: `active`, the one `view` displays; the globals belong
// to it. Switching saves the shown tab (view.state + view.scrollSnapshot()) and builds a FRESH EditorView from the saved
// state (same reason as init's comment: view.setState() keeps the old EditContext bound to the previous document).
// Native → page messages may name a tab (`tab`); without one they mean the active tab (rev 3 compatibility). Every
// page → native event carries the `tab` it is about.
const MAX_TABS = 8;
const tabs = new Map(); // key (String(id)) -> record
let active = null; // the shown tab's record (its state lives in `view` while shown)
// a tab id is a non-negative safe integer or a short token; anything else is refused (never echoed back as given)
function tabKey(id) {
  if (typeof id === "number") return Number.isSafeInteger(id) && id >= 0 ? String(id) : null;
  if (typeof id === "string") return /^[A-Za-z0-9_-]{1,32}$/.test(id) ? "s:" + id : null;
  return null;
}
const hasTab = m => Object.prototype.hasOwnProperty.call(m, "tab");

const C = {
  lang: new Compartment(), ro: new Compartment(), dark: new Compartment(), wrap: new Compartment(),
  tab: new Compartment(), font: new Compartment(), attrs: new Compartment(),
};

// tabs05: every event names its tab (the shown one unless the sender set `tab` already: replies about a stored tab, a
// refusal about a named tab); before the first document there is no tab and none is added
function post(msg) {
  if (active && !hasTab(msg)) msg.tab = active.id;
  if (port) port.postMessage(JSON.stringify(msg));
}
function fail(code, message, tab) {
  const m = { t: "error", code, message };
  if (tab !== undefined) m.tab = tab;
  post(m);
}
// 1.2.37 C72-B: one plugin instance for every tab's state (rotap.js); its `selLog` events name the shown tab like any other
const TOUCH_SELECT = touchSelect(msg => post(msg));

// ---------- read-only guard (RC14-E06, lane roguard03) ----------
// The readOnly facet only stops the commands and input paths that check it; a transaction that reaches dispatch still
// changes the document. So no document change gets through while the START state is read-only, whatever its source
// (IME / EditContext, contenteditable, paste, drop, keymaps, commands, a direct dispatch), unless it carries
// `nativeEdit` = a replacement native asked for (markSaved). Two layers, same rule:
//  1. roGuard, a transactionFilter: every transaction built with filtering on (all of the above) is dropped (return []).
//  2. roDispatch, the view's dispatchTransactions: catches transactions built with `filter: false`, which skip every
//     filter (CodeMirror's history undo/redo today; those check readOnly themselves, so this is the backstop).
// init/reload builds a fresh state (EditorState.create: no transaction) and is never affected. Each drop is counted;
// native hears only the running count, as error{code:"read_only"} coalesced per task (never content).
const nativeEdit = Annotation.define();
let roDropped = 0, roPostTimer = 0;
const roBlocked = tr => tr.docChanged && tr.startState.readOnly && !tr.annotation(nativeEdit);
function roCount() {
  roDropped++;
  if (!roPostTimer) roPostTimer = setTimeout(() => { roPostTimer = 0; fail("read_only", "edit dropped: read-only (" + roDropped + " dropped)"); }, 0);
}
const roGuard = EditorState.transactionFilter.of(tr => {
  if (!roBlocked(tr)) return tr;
  roCount();
  return [];
});
function roDispatch(trs, v) {
  const i = trs.findIndex(roBlocked);
  if (i >= 0) { roCount(); trs = trs.slice(0, i); } // later ones in a batch start from the dropped one's state
  if (trs.length) v.update(trs);
}

// ---------- bridge handshake (exactly one window message with exactly one port) ----------
function onWindowMessage(ev) {
  if (port || ev.data !== BRIDGE || !ev.ports || ev.ports.length !== 1) return;
  window.removeEventListener("message", onWindowMessage);
  port = ev.ports[0];
  port.onmessage = onPortMessage;
  post({ t: "ready", v: 1, rev: 4, maxTabs: MAX_TABS, bundle: BUNDLE, cm: CM_VERSION, input: INPUT });
}
window.addEventListener("message", onWindowMessage);
window.addEventListener("error", e => fail("exception", (e && e.error && e.error.name) || "Error"));
window.addEventListener("unhandledrejection", e => fail("exception", (e && e.reason && e.reason.name) || "Rejection"));

function onPortMessage(ev) {
  let m = null;
  if (typeof ev.data === "string" && ev.data.length) { try { m = JSON.parse(ev.data); } catch (_) { m = null; } }
  if (!m || typeof m !== "object" || typeof m.t !== "string" || !Object.prototype.hasOwnProperty.call(HANDLERS, m.t)) {
    dropped++;
    fail("dropped", "unknown or malformed message (" + dropped + " dropped)");
    return;
  }
  try {
    if (TAB_OPS.has(m.t)) { HANDLERS[m.t](m); return; }
    if (!tabs.size) { dropped++; fail("not_ready", "init first (" + dropped + " dropped)"); return; } // = rev 3
    // which tab is this for: the named one, or the shown one (rev 3: no `tab`)
    let rec = active;
    if (hasTab(m)) {
      const key = tabKey(m.tab);
      rec = key === null ? null : tabs.get(key) || null;
      if (!rec) { fail("no_tab", m.t + ": no such tab", key === null ? null : m.tab); return; }
    }
    if (PAGE_WIDE.has(m.t)) { HANDLERS[m.t](m); return; } // theme / wrap / font are page-wide (`tab` ignored)
    if (!view || !rec) { dropped++; fail("not_ready", "init first (" + dropped + " dropped)"); return; }
    if (rec !== active) {
      // a stored tab: reads, a new baseline and read-only mode apply to its saved state; anything that types, moves the
      // caret or searches needs it shown first (so a keystroke meant for one file can never land in another)
      if (!Object.prototype.hasOwnProperty.call(STORED, m.t)) { fail("not_active", m.t + ": tab is not shown", rec.id); return; }
      STORED[m.t](rec, m);
      return;
    }
    HANDLERS[m.t](m);
  } catch (e) { fail("handler", m.t + ": " + ((e && e.name) || "Error")); }
}

// ---------- state ----------
const bool = v => v === true;
const themeName = v => (v === "light" ? "light" : "dark");

function readOnlyExt(ro) {
  return [EditorState.readOnly.of(ro), EditorView.editable.of(!ro), EditorView.editorAttributes.of({ class: ro ? "cm-readOnly" : "cm-editing" })];
}
function tabExt(size, spaces) {
  const n = Math.max(1, Math.min(16, Math.floor(Number(size) || 4)));
  return [EditorState.tabSize.of(n), indentUnit.of(spaces === false ? "\t" : " ".repeat(n))];
}
// ed10 (1.0, editor a11y "one edit behind", dev-emu-vc37 / dev-phone-vc37): the text box's accessible NAME carries the
// document's line count ("Code editor, nginx.conf, 9 lines"). Cause of the lag: Android's WebView keeps a Java-side cache of
// each AccessibilityNodeInfo and refreshes a cached node only when that node gets an event (or a child of it is deleted). An
// edit that only inserts a line (↵ past a line's end) changes no existing text leaf, so the text box itself gets no event
// in the update that carries the new line, and TalkBack / uiautomator keep reading the text the node had at its last
// event — one edit behind. A ↵ always changes the line count, so the name changes in the SAME update (CodeMirror writes
// content attributes in the same view update as the DOM), the node gets a name-changed event and its cache entry is
// rebuilt with the current text. Edits that keep the line count change a text leaf, which already fires the text box's
// value-changed event. Words come from native (`linesOne` / `linesOther` with %1$d, `a11yJoin` = cl_a11y_join).
function linesWord(n, s = strings) {
  const w = n === 1 ? s.linesOne : s.linesOther;
  return typeof w === "string" && w.includes("%1$d") ? w.replace("%1$d", String(n)) : n + (n === 1 ? " line" : " lines");
}
// 1.2.37 C72-B: the label uses the words of ITS tab ([s] = the strings its init / setStrings carried). Before, it read the
// page-wide `strings` whenever the line count changed, i.e. the words of the last shown open: a background-restored tab,
// or an edit that added a line in a tab opened before another one, got the other file's name.
function attrsExt(s = strings) {
  const label = typeof s.editorLabel === "string" ? s.editorLabel : "Code editor";
  const join = typeof s.a11yJoin === "string" ? s.a11yJoin : ", ";
  return EditorView.contentAttributes.compute(["doc"], st => ({ "aria-label": label + join + linesWord(st.doc.lines, s) }));
}
const stringsOf = m => (m && m.strings && typeof m.strings === "object" ? m.strings : null);
function applyTheme(name) {
  document.documentElement.setAttribute("data-theme", name);
}
// 1.2.36 C71-B (editor a11y): the page's words (the text box's name) come from native in the app's language, but the page
// said lang="en" always, so a zh-TW name was tagged English. Native sends `pageLang` (a BCP 47 tag); an older host sends
// none and the page keeps "en" (its English fallback words). Only a well-formed tag is applied.
function applyLang() {
  const t = strings.pageLang;
  if (typeof t === "string" && t.length <= 35 && /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$/.test(t)) document.documentElement.lang = t;
}

const lf = s => s.replace(/\r\n?/g, "\n");
function setBaseline(text) {
  text = lf(text);
  baselineText = text;
  baseline = text.split("\n");
}

// tabs05: a new tab record from an init / tabOpen message. A shown open (`globals`) also takes the page-wide theme, wrap,
// font, strings and input path native sends with every open; a background open leaves them as they are (its state is
// brought up to them when it is shown, conform()).
function newRecord(id, m, globals) {
  const text = typeof m.text === "string" ? m.text : "";
  const orig = lf(typeof m.original === "string" ? m.original : text);
  if (globals) {
    curTheme = themeName(m.theme);
    curWrap = bool(m.wrap);
    curFontPx = fontSize(m.fontPx);
    strings = m.strings && typeof m.strings === "object" ? m.strings : {};
    applyLang();
    editContextOn = m.editContext !== false;
  }
  return {
    id, key: tabKey(id), state: makeState(m, text), scroll: null, baselineText: orig, baseline: orig.split("\n"),
    searchIsOpen: false, searchQ: null, searchBlocked: false, shownMatch: null,
    applied: { theme: themeName(m.theme), wrap: bool(m.wrap), font: fontSize(m.fontPx) },
  };
}

function makeState(m, text) {
  const ro = m.readOnly !== false;
  const theme = themeName(m.theme);
  return EditorState.create({
    doc: text,
    extensions: [
      lineNumbers({ domEventHandlers: { mousedown: selectLineFromGutter } }),
      changeGutter,
      highlightActiveLineGutter(),
      highlightSpecialChars({ addSpecialChars: ADD_SPECIAL, render: renderSpecial }), // + invisible/bidi (invisible.js)
      history(),
      drawSelection(),
      indentOnInput(),
      syntaxHighlighting(highlight),
      bracketMatching(),
      closeBrackets(),
      highlightActiveLine(),
      hangIndent, // wrapped rows hang under the line's own indent + 2 columns (hang.js, ux-0.3 S4)
      hangSelection, // the selection layer, clipped to the hang on continuation rows (replaces drawSelection's)
      TOUCH_SELECT, // 1.2.37 C72-B: read-only touch double tap selects a word + `sel:` logcat lines (rotap.js)
      caretAboveKeyboard, // keyboard opens (page shrinks) while focused -> keep the caret in view (imefit.js, RC16-E01)
      gotoBandField, // R4 (tabs05): Go to line outlines line N for GOTO_BAND_MS
      gotoRecentre, // R4: ... and keeps it centred while the keyboard closes (the page grows) right after
      keymap.of([...closeBracketsKeymap, ...defaultKeymap, ...historyKeymap, indentWithTab]),
      search({ createPanel: () => { const dom = document.createElement("div"); dom.hidden = true; return { dom, top: true }; } }),
      changeField,
      baseTheme,
      C.lang.of(languageFor(String(m.lang || "plain"))),
      C.ro.of(readOnlyExt(ro)),
      roGuard, // no document change while read-only unless nativeEdit (RC14-E06)
      C.dark.of(EditorView.darkTheme.of(theme === "dark")),
      C.wrap.of(bool(m.wrap) ? EditorView.lineWrapping : []),
      C.tab.of(tabExt(m.tabSize, m.insertSpaces)),
      C.font.of(fontTheme(m.fontPx)),
      C.attrs.of(attrsExt(stringsOf(m) || strings)),
      EditorView.exceptionSink.of(e => fail("exception", (e && e.name) || "Error")),
      EditorView.updateListener.of(onUpdate),
    ],
  });
}

function selectLineFromGutter(v, line) {
  v.dispatch({ selection: EditorSelection.range(line.from, line.to), userEvent: "select.gutter" });
  if (!v.state.readOnly) v.focus();
  return true;
}

// ---------- events to native ----------
function onUpdate(u) {
  if (u.docChanged) {
    if (shownMatch) {
      const from = u.changes.mapPos(shownMatch.from, 1), to = u.changes.mapPos(shownMatch.to, -1);
      shownMatch = from <= to ? { from, to } : null;
    }
    scheduleChanged();
    if (searchIsOpen) scheduleSearchReport();
  }
  if (u.selectionSet || u.docChanged) scheduleCursor();
  if (u.focusChanged) {
    const f = u.view.hasFocus;
    if (f !== lastFocus) { lastFocus = f; post({ t: "focus", focused: f }); }
  }
}
function scheduleChanged() { clearTimeout(changeTimer); changeTimer = setTimeout(reportChanged, 150); }
function scheduleCursor() { clearTimeout(cursorTimer); cursorTimer = setTimeout(reportCursor, 40); }
function scheduleSearchReport() { clearTimeout(searchTimer); searchTimer = setTimeout(reportSearch, 160); }

// what `changed` says about state `st` against baseline lines `base`, and the change-mark value for the gutter
function changeReport(st, base) {
  const { runs, stats } = diffLines(base, st.doc);
  const built = buildChanges(st.doc, runs);
  const changedLines = stats.modified + stats.added + stats.removed;
  // `lines` (RC19-P03, additive): the document's line count now, so native can check a goto/Enter result
  // `changes` (ed10, 1.0, additive): how many separate places changed (one block of touched lines = 1), so one line
  // split ("abc|def" + Enter: 1 changed + 1 added line) reads "1 change" / 「1 處變更」, not 2 (dev-phone-vc38)
  return {
    value: built.value,
    fields: {
      dirty: runs.length > 0, changedLines, changes: runs.length, firstLine: built.first, lastLine: built.last,
      canUndo: undoDepth(st) > 0, canRedo: redoDepth(st) > 0,
      modified: stats.modified, added: stats.added, removed: stats.removed, lines: st.doc.lines,
    },
  };
}
// `kind` = "changed" (edits, init, markSaved) or "tabState" (tabs05: the shown tab after tabOpen / tabSwitch, `extra`
// adds active/open); setTimeout calls it with no argument
function reportChanged(kind, extra) {
  clearTimeout(changeTimer);
  changeTimer = 0;
  if (!view) return;
  const st = view.state, rec = active;
  const r = changeReport(st, baseline);
  // C12 (vc32): a timer-driven report must not drop a held Android Enter/Backspace (heldkey.js). The marks are for this
  // view and this document; a later edit schedules its own report.
  // ed10 (1.0, sec-0.5 N-4): and for this TAB — two empty documents share CodeMirror's Text.empty, so the document check
  // alone can't tell tab A's report from tab B's; the record (and the view, a new one per shown tab) must match too.
  whenKeyFree(view, v => {
    if (v !== view || active !== rec || v.state.doc !== st.doc) return;
    v.dispatch({ effects: setChanges.of(r.value), annotations: Transaction.addToHistory.of(false) });
  });
  post(Object.assign({ t: typeof kind === "string" ? kind : "changed" }, r.fields, extra || null));
}
// tabs05: the same report for a stored (not shown) tab, from its saved state; its change marks are updated in that state
function reportStored(rec) {
  const r = changeReport(rec.state, rec.baseline);
  rec.state = rec.state.update({ effects: setChanges.of(r.value), annotations: Transaction.addToHistory.of(false) }).state;
  post(Object.assign({ t: "tabState", tab: rec.id }, r.fields, { active: false, open: tabs.size }));
}
function reportCursor() {
  clearTimeout(cursorTimer);
  cursorTimer = 0;
  if (!view) return;
  const st = view.state, sel = st.selection.main, line = st.doc.lineAt(sel.head);
  let n = 0;
  for (const r of st.selection.ranges) n += r.to - r.from;
  post({ t: "cursor", line: line.number, col: sel.head - line.from + 1, sel: n });
}
// NIT-3: a regex cursor (CodeMirror's RegExpCursor / MultilineRegExpCursor keep their RegExp in `re` and call exec once
// per line or chunk) gets a deadline checked before each exec; past it the pass throws TIMED_OUT. One exec itself can't
// be interrupted (a polynomial pattern on one huge line; exponential ones never get here, regexrisk.js). Plain-text
// cursors are linear and run unbudgeted.
const TIMED_OUT = { timedOut: true };
function budgeted(cur, end) {
  const re = cur && cur.re;
  if (re instanceof RegExp) {
    re.exec = function (s) { if (performance.now() > end) throw TIMED_OUT; return RegExp.prototype.exec.call(this, s); };
  }
  return cur;
}
const deadline = ms => performance.now() + ms;
function countMatches(st, q) {
  let n = 0, current = 0, range = null, timedOut = false;
  const sel = st.selection.main;
  const cur = budgeted(q.getCursor(st), deadline(SEARCH_BUDGET_MS));
  try {
    for (let r = cur.next(); !r.done; r = cur.next()) {
      n++;
      if (!current && r.value.from === sel.from && r.value.to === sel.to) { current = n; range = { from: r.value.from, to: r.value.to }; }
      if (n >= SEARCH_CAP) break;
    }
  } catch (e) {
    if (e !== TIMED_OUT) throw e;
    timedOut = true;
  }
  return { n, current, range, timedOut };
}
// `counted` = a countMatches result for the current state (replaceAll's), so a slow pass isn't run twice
function reportSearch(extra, counted) {
  clearTimeout(searchTimer);
  searchTimer = 0;
  if (!view) return;
  const q = getSearchQuery(view.state);
  const msg = { t: "search", matches: 0, current: 0, valid: true };
  shownMatch = null;
  if (searchIsOpen && searchBlocked) {
    // refused before it ran (regexrisk.js): nothing counted, nothing highlighted
    msg.timedOut = true; msg.complex = true;
  } else if (searchIsOpen && q.search) {
    if (!q.valid) msg.valid = false;
    else {
      const c = counted || countMatches(view.state, q);
      msg.matches = c.n; msg.current = c.current;
      shownMatch = c.range;
      if (c.n >= SEARCH_CAP) msg.capped = true;
      if (c.timedOut) msg.timedOut = true; // matches = what was counted before the budget ran out
    }
  }
  if (extra) Object.assign(msg, extra);
  post(msg);
}

// ---------- commands ----------
function queryFrom(args) {
  const a = args && typeof args === "object" ? args : {};
  return new SearchQuery({
    search: typeof a.query === "string" ? a.query : "",
    replace: typeof a.replace === "string" ? a.replace : "",
    caseSensitive: bool(a.caseSensitive), regexp: bool(a.regexp), wholeWord: bool(a.wholeWord), literal: true,
  });
}
function ensureSearch(args) {
  if (!searchIsOpen) { openSearchPanel(view); searchIsOpen = true; }
  const q = queryFrom(args);
  if (!searchQ || !searchQ.eq(q)) shownMatch = null; // a new query: the old 「n of m」 no longer applies
  searchQ = q;
  // NIT-3: a pattern that can backtrack exponentially never reaches CodeMirror (its highlighter runs the query on every
  // update); CodeMirror gets an empty query and every search report says {matches:0, timedOut:true, complex:true}
  searchBlocked = q.regexp && q.valid && regexRisky(q.search, !q.caseSensitive);
  const target = searchBlocked
    ? new SearchQuery({ search: "", replace: q.replace, caseSensitive: q.caseSensitive, regexp: true, wholeWord: q.wholeWord, literal: true })
    : q;
  if (!getSearchQuery(view.state).eq(target)) view.dispatch({ effects: setSearchQuery.of(target) });
  return q;
}
/** Incremental: select the first match at or after the selection start (wrapping), without taking focus. */
function selectNearest(q) {
  if (!q.search || !q.valid || searchBlocked) return;
  const st = view.state, from = st.selection.main.from;
  let r;
  try {
    const end = deadline(NEAR_BUDGET_MS);
    r = budgeted(q.getCursor(st, from), end).next();
    if (r.done) r = budgeted(q.getCursor(st), end).next();
  } catch (e) {
    if (e !== TIMED_OUT) throw e;
    return;
  }
  if (r.done) return;
  view.dispatch({ selection: EditorSelection.range(r.value.from, r.value.to), effects: EditorView.scrollIntoView(r.value.from, { y: "center" }), userEvent: "select.search" });
}
// RC18-E01: CodeMirror's replaceNext replaces only when the selection IS a match; after the caret moved into the text
// the first Replace tap only selected the next one while the find bar still showed 「2 of 2」. When the selection
// isn't a match but the match last shown as current still is one, select it first so this tap replaces it.
function isMatch(st, q, from, to) {
  try {
    const r = budgeted(q.getCursor(st, from), deadline(NEAR_BUDGET_MS)).next();
    return !r.done && r.value.from === from && r.value.to === to;
  } catch (e) {
    if (e !== TIMED_OUT) throw e;
    return false;
  }
}
function adoptShownMatch(q) {
  const sm = shownMatch, st = view.state, sel = st.selection.main;
  if (!sm || !q.search || !q.valid) return;
  if (sel.from === sm.from && sel.to === sm.to) return;
  if (isMatch(st, q, sel.from, sel.to) || !isMatch(st, q, sm.from, sm.to)) return;
  view.dispatch({ selection: EditorSelection.range(sm.from, sm.to), userEvent: "select.search" });
}
// R4 (tabs05, NEXT_0.5 "UX re-check NITs"): Go to line marked line N only faintly (an unfocused view draws no caret, and
// after Go to line closed the keyboard the page grew, so line N ended on the 3rd row). Now a native Go to line (the `cmd`,
// not init's caret) outlines line N in the caret colour for GOTO_BAND_MS after it was last placed, and for
// GOTO_HOLD_MS keeps it centred when the page's height changes (the keyboard closing or opening) until the caret moves.
// The band is a 2 px inset outline (no background), so no text colour changes on it.
const GOTO_BAND_MS = 600;
const GOTO_HOLD_MS = 1500;
const gotoBand = Decoration.line({ class: "cm-gotoBand" });
const setGotoBand = StateEffect.define(); // value: a document position (its line gets the band) or null (none)
const gotoBandField = StateField.define({
  create: () => Decoration.none,
  update(deco, tr) {
    deco = deco.map(tr.changes);
    for (const e of tr.effects) {
      if (e.is(setGotoBand)) deco = e.value == null ? Decoration.none : Decoration.set([gotoBand.range(tr.state.doc.lineAt(e.value).from)]);
    }
    return deco;
  },
  provide: f => EditorView.decorations.from(f),
});
let gotoHold = null; // { view, pos, h, until } while the goto line is held centred
let bandTimer = 0;
function bandOff() {
  clearTimeout(bandTimer);
  bandTimer = 0;
  // C12 (vc32): the band's timer must not drop a held Android Enter/Backspace (heldkey.js)
  whenKeyFree(view, v => {
    if (v === view && v.state.field(gotoBandField, false) && v.state.field(gotoBandField).size) {
      v.dispatch({ effects: setGotoBand.of(null), annotations: Transaction.addToHistory.of(false) });
    }
  });
}
function bandFor(ms) { clearTimeout(bandTimer); bandTimer = setTimeout(bandOff, ms); }
const gotoRecentre = ViewPlugin.fromClass(class {
  constructor(v) { this.view = v; this.timer = -1; }
  update(u) {
    const g = gotoHold;
    if (!g || g.view !== this.view) return;
    if (performance.now() > g.until || u.state.selection.main.head !== g.pos || u.docChanged) { gotoHold = null; return; }
    if (!u.geometryChanged) return;
    const h = this.view.scrollDOM.clientHeight;
    if (Math.abs(h - g.h) <= 1) return;
    g.h = h;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = -1;
      if (gotoHold !== g || !view || view !== this.view) return;
      // C12 (vc32): not while an Android Enter/Backspace is held (heldkey.js); the caret moving ends the hold
      whenKeyFree(view, v => {
        if (gotoHold !== g || v !== view || v.state.selection.main.head !== g.pos) return;
        v.dispatch({ effects: [EditorView.scrollIntoView(g.pos, { y: "center" }), setGotoBand.of(g.pos)], annotations: Transaction.addToHistory.of(false) });
        bandFor(GOTO_BAND_MS);
      });
    }, 0);
  }
  destroy() { clearTimeout(this.timer); }
});
// ed10 (1.0, ux05-N13): {line, col, len} — 1-based line + column (UTF-16 units), len = chars to select from there (Find's
// match; 0 / absent = caret only). Everything is clamped to the line: a match never selects into the next line, and a stale
// position (the file changed since Find ran) lands on the line's end instead of failing. Read-only shows it too (drawSelection).
function gotoRange(doc, args) {
  const line = Math.max(1, Math.min(doc.lines, Math.floor(Number(args && args.line) || 1)));
  const l = doc.line(line);
  const col = Math.max(1, Math.floor(Number(args && args.col) || 1));
  const anchor = Math.min(l.to, l.from + col - 1);
  const len = Math.max(0, Math.floor(Number(args && args.len) || 0));
  return { anchor, head: Math.min(l.to, anchor + len) };
}
function gotoLine(args, band) {
  const sel = gotoRange(view.state.doc, args), pos = sel.anchor;
  const effects = [EditorView.scrollIntoView(pos, { y: "center" })];
  if (band) effects.push(setGotoBand.of(pos));
  view.dispatch({ selection: sel, effects, userEvent: "select.goto" });
  if (band) {
    bandFor(GOTO_BAND_MS);
    gotoHold = { view, pos: sel.head, h: view.scrollDOM.clientHeight, until: performance.now() + GOTO_HOLD_MS };
  }
}
// D-3 (tabs05): closing search left the last match selected, so the next letter typed replaced it. On searchClose a
// selection that is a match of the query (or the match last reported as current) collapses to its end.
function collapseSearchSelection() {
  const st = view.state, sel = st.selection.main;
  if (sel.empty || st.selection.ranges.length > 1) return false;
  const shown = shownMatch && shownMatch.from === sel.from && shownMatch.to === sel.to;
  const q = searchQ;
  if (!shown && !(q && q.search && q.valid && !searchBlocked && isMatch(st, q, sel.from, sel.to))) return false;
  view.dispatch({ selection: EditorSelection.cursor(sel.to), userEvent: "select.search" });
  return true;
}
function insertTabLike() {
  const st = view.state;
  if (st.selection.ranges.some(r => !r.empty && st.doc.lineAt(r.from).number !== st.doc.lineAt(r.to).number)) {
    indentMore(view); return;
  }
  const unit = st.facet(indentUnit);
  if (unit === "\t") { view.dispatch(st.replaceSelection("\t"), { scrollIntoView: true, userEvent: "input.type" }); return; }
  const n = getIndentUnit(st);
  view.dispatch(st.changeByRange(r => {
    const line = st.doc.lineAt(r.from);
    let col = 0;
    for (let i = line.from; i < r.from; i++) col = st.doc.sliceString(i, i + 1) === "\t" ? col + st.tabSize - (col % st.tabSize) : col + 1;
    const pad = " ".repeat(n - (col % n));
    return { changes: { from: r.from, to: r.to, insert: pad }, range: EditorSelection.cursor(r.from + pad.length) };
  }), { scrollIntoView: true, userEvent: "input.type" });
}
function doInsert(text) {
  if (view.state.readOnly) { fail("read_only", "insert ignored: read-only"); return; }
  if (typeof text !== "string" || !text.length) return;
  text = text.replace(/\r\n?/g, "\n");
  if (text === "\t") { insertTabLike(); return; }
  if (text.length === 1 && "([{\"'`)]}".indexOf(text) >= 0) {
    const tr = insertBracket(view.state, text);
    if (tr) { view.dispatch(tr); view.dispatch({ effects: EditorView.scrollIntoView(view.state.selection.main.head) }); return; }
  }
  view.dispatch(view.state.replaceSelection(text), { scrollIntoView: true, userEvent: "input.type" });
}

// 1.2.19 C53-B (scope h): Comment / uncomment the lines the selection touches (every range), with the token the native
// side picked (CommentRules.kt). One transaction = one undo step; refused in read-only; plan in comment.js (pure).
function toggleComment(a) {
  const st = view.state;
  if (st.readOnly) { fail("read_only", "comment ignored: read-only"); return; }
  const token = a && typeof a.token === "string" ? a.token : "";
  const doc = st.doc, nums = new Set();
  for (const r of st.selection.ranges) {
    const l1 = doc.lineAt(r.from).number;
    let l2 = doc.lineAt(r.to).number;
    if (l2 > l1 && r.to === doc.line(l2).from) l2--; // a selection that ends at a line start doesn't take that line
    for (let n = l1; n <= l2; n++) nums.add(n);
  }
  const list = [...nums].sort((x, y) => x - y);
  const plan = planComment(list.map(n => doc.line(n).text), token);
  if (!plan.changes.length) return;
  const changes = plan.changes.map(c => { const L = doc.line(list[c.line]); return { from: L.from + c.from, to: L.from + c.to, insert: c.insert }; });
  view.dispatch({ changes, scrollIntoView: true, userEvent: "input.comment" });
}

// 1.2.20 C54-B (scope i): Duplicate lines — copy the lines each selection touches right below them and move the carets
// into the copy. One transaction = one undo step; refused in read-only; plan in dup.js (pure).
function duplicateLines() {
  const st = view.state;
  if (st.readOnly) { fail("read_only", "duplicate ignored: read-only"); return; }
  const doc = st.doc;
  const lines = [];
  for (let n = 1; n <= doc.lines; n++) lines.push(doc.line(n).text);
  const rs = st.selection.ranges.map(r => {
    const a = doc.lineAt(r.from), b = doc.lineAt(r.to);
    return { fromLine: a.number - 1, fromCol: r.from - a.from, toLine: b.number - 1, toCol: r.to - b.from };
  });
  const plan = planDuplicate(lines, rs);
  if (!plan.blocks.length) return;
  const changes = plan.blocks.map(b => { const L = doc.line(b.end + 1); return { from: L.to, to: L.to, insert: b.insert }; });
  const move = pos => {
    const i = blockOf(plan.blocks, doc.lineAt(pos).number - 1);
    // a range end at the start of the line after its block (toCol 0) moves with that block
    const j = i >= 0 ? i : blockOf(plan.blocks, doc.lineAt(pos).number - 2);
    return j >= 0 ? pos + plan.blocks[j].shift : pos;
  };
  const ranges = st.selection.ranges.map(r => EditorSelection.range(move(r.anchor), move(r.head)));
  view.dispatch({ changes, selection: EditorSelection.create(ranges, st.selection.mainIndex), scrollIntoView: true, userEvent: "input.duplicate" });
}

// 1.2.22 C56-B (scope f): Trim trailing spaces — spaces / tabs at line ends go (the lines the selection touches, or the
// whole file when there are only carets). One transaction = one undo step; refused in read-only; the answer
// `trimmed{lines, cont, scope}` lets the native side say how many lines changed (0 = nothing to do, no transaction).
// Carets keep their place (CodeMirror maps them through the deletions). Plan in trim.js (pure).
function trimTrailing(a) {
  const st = view.state;
  if (st.readOnly) { fail("read_only", "trim ignored: read-only"); return; }
  const doc = st.doc;
  const lines = [];
  for (let n = 1; n <= doc.lines; n++) lines.push(doc.line(n).text);
  const rs = st.selection.ranges.map(r => {
    const a = doc.lineAt(r.from), b = doc.lineAt(r.to);
    return { fromLine: a.number - 1, fromCol: r.from - a.from, toLine: b.number - 1, toCol: r.to - b.from };
  });
  // 1.2.23 C57-B (fix86, rev-vc69 NIT-3): the file's language decides kept text (YAML block scalars, shell heredocs,
  // `\ `) and where a line-end `\` counts as a continuation (trim.js keptLines / CONT_LANGS)
  const plan = planTrim(lines, rs, { lang: a && typeof a.lang === "string" ? a.lang : undefined });
  if (plan.changes.length) {
    const changes = plan.changes.map(c => { const L = doc.line(c.line + 1); return { from: L.from + c.from, to: L.from + c.to }; });
    view.dispatch({ changes, userEvent: "input.trim", annotations: isolateHistory.of("full") });
  }
  post({ t: "trimmed", lines: plan.lines, cont: plan.cont, scope: plan.scope, esc: plan.esc || 0, held: plan.held || 0 }); // 1.2.24 C59-B: + esc (kept `\ `); 1.2.34 C69-F: + held (kept lines with blanks)
}

// 1.2.23 C57-B (scope i): Delete lines — the lines the carets / selections touch go with one line break each (dellines.js,
// pure). One transaction = one undo step (not merged with typing before it); refused in read-only; the answer
// `deleted{lines}` lets the native side say how many and offer Undo. Carets land where the lines were.
function deleteLines() {
  const st = view.state;
  if (st.readOnly) { fail("read_only", "delete ignored: read-only"); return; }
  const doc = st.doc;
  const lines = [];
  for (let n = 1; n <= doc.lines; n++) lines.push(doc.line(n).text);
  const rs = st.selection.ranges.map(r => {
    const a = doc.lineAt(r.from), b = doc.lineAt(r.to);
    return { fromLine: a.number - 1, fromCol: r.from - a.from, toLine: b.number - 1, toCol: r.to - b.from };
  });
  const plan = planDelete(lines, rs);
  if (plan.blocks.length) {
    const changes = plan.blocks.map(b => ({ from: b.from, to: b.to }));
    const ranges = plan.carets.map(p => EditorSelection.cursor(p));
    view.dispatch({ changes, selection: EditorSelection.create(ranges, 0), scrollIntoView: true, userEvent: "delete.line",
      annotations: isolateHistory.of("full") });
  }
  post({ t: "deleted", lines: plan.lines });
}

const CMDS = {
  undo: () => undo(view), redo: () => redo(view),
  indent: () => indentMore(view), outdent: () => indentLess(view),
  left: () => cursorCharLeft(view), right: () => cursorCharRight(view),
  home: () => cursorLineBoundaryBackward(view), end: () => cursorLineBoundaryForward(view),
  selectAll: () => selectAll(view),
  focus: () => view.focus(),
  blur: () => view.contentDOM.blur(),
  gotoLine: a => gotoLine(a, true),
  toggleComment: a => toggleComment(a),
  duplicateLines: () => duplicateLines(),
  trimTrailing: a => trimTrailing(a),
  deleteLines: () => deleteLines(),
  searchOpen: a => { const q = ensureSearch(a); selectNearest(q); reportSearch(); },
  searchClose: () => { if (searchIsOpen) { collapseSearchSelection(); closeSearchPanel(view); searchIsOpen = false; } reportSearch(); },
  findNext: a => { ensureSearch(a); if (!searchBlocked) findNext(view); reportSearch(); },
  findPrev: a => { ensureSearch(a); if (!searchBlocked) findPrevious(view); reportSearch(); },
  replaceNext: a => {
    const q = ensureSearch(a);
    if (view.state.readOnly) { fail("read_only", "replace ignored: read-only"); reportSearch(); return; }
    if (searchBlocked) { reportSearch(); return; }
    adoptShownMatch(q);
    replaceNext(view); reportSearch();
  },
  replaceAll: a => {
    const q = ensureSearch(a);
    if (view.state.readOnly) { fail("read_only", "replace ignored: read-only"); reportSearch(); return; }
    if (searchBlocked) { reportSearch({ replaced: 0 }); return; }
    const c = q.valid && q.search ? countMatches(view.state, q) : null;
    // NIT-3: a count that ran out of time means CodeMirror's unbudgeted replace-all pass could run far longer:
    // refuse (nothing changes) and say so
    if (c && c.timedOut) { reportSearch({ replaced: 0 }, c); return; }
    replaceAll(view);
    reportSearch({ replaced: c ? c.n : 0 });
  },
};

const HANDLERS = {
  // rev 3 `init` = open/replace the shown tab (a page with no tab yet gets tab 0); with a `tab` it is tabOpen
  init(m) { openTab(m, hasTab(m) ? m.tab : active ? active.id : 0, "changed"); },
  // rev 4 (tabs05): open a tab (a 9th id is refused: error too_many_tabs), or replace an open one (a reload) and show
  // it; `background: true` (additive) stores it without showing it when another tab is shown (renderer-loss restore)
  tabOpen(m) { openTab(m, hasTab(m) ? m.tab : active ? active.id : 0, "tabState"); },
  tabSwitch(m) {
    const rec = recFor(m, "tabSwitch");
    if (!rec) return;
    if (rec !== active) show(rec);
    reportShown();
  },
  tabClose(m) {
    const rec = recFor(m, "tabClose");
    if (!rec) return;
    if (rec === active) {
      hideActive(false);
    }
    tabs.delete(rec.key);
    post({ t: "tabState", tab: rec.id, closed: true, open: tabs.size });
  },
  setReadOnly(m) { view.dispatch({ effects: C.ro.reconfigure(readOnlyExt(m.readOnly !== false)) }); },
  // 1.2.37 C72-B (rev-vc83 SHOULD-1): the app language changed while the file stayed open (a retained recreate): the
  // page's words, <html lang> and the text box's name follow without a reopen. Words only; no document or selection change.
  setStrings(m) {
    const s = stringsOf(m);
    if (!s) { dropped++; fail("dropped", "setStrings without strings (" + dropped + " dropped)"); return; }
    strings = s;
    applyLang();
    view.dispatch({ effects: C.attrs.reconfigure(attrsExt(s)), annotations: Transaction.addToHistory.of(false) });
  },
  setTheme(m) {
    const th = themeName(m.theme);
    curTheme = th;
    applyTheme(th);
    if (!view) return;
    view.dispatch({ effects: C.dark.reconfigure(EditorView.darkTheme.of(th === "dark")) });
    active.applied.theme = th;
  },
  // RC14-P05: both change every line's height; the first fully visible line stays at the top (and an on-screen caret
  // stays on screen) instead of CodeMirror's anchor landing far above it (keeptop.js)
  setWrap(m) {
    const on = bool(m.wrap), fx = C.wrap.reconfigure(on ? EditorView.lineWrapping : []);
    if (!view) { curWrap = on; return; }
    active.applied.wrap = on;
    if (on === curWrap) { view.dispatch({ effects: fx }); return; }
    curWrap = on;
    reconfigureKeepingTop(view, fx, { scrollLeft: 0 });
  },
  setFont(m) {
    const px = fontSize(m.fontPx), fx = C.font.reconfigure(fontTheme(px));
    if (!view) { curFontPx = px; return; }
    active.applied.font = px;
    if (px === curFontPx) { view.dispatch({ effects: fx }); return; }
    const ratio = px / curFontPx;
    curFontPx = px;
    reconfigureKeepingTop(view, fx, { rowScale: ratio, scrollLeft: curWrap ? 0 : Math.round(view.scrollDOM.scrollLeft * ratio) });
  },
  cmd(m) {
    const f = Object.prototype.hasOwnProperty.call(CMDS, m.name) ? CMDS[m.name] : null;
    if (!f) { dropped++; fail("dropped", "unknown cmd (" + dropped + " dropped)"); return; }
    f(m.args);
  },
  insert(m) { doInsert(m.text); },
  getText(m) { post({ t: "text", id: m.id, text: view.state.doc.toString() }); },
  // RC17-E01: native Copy (read-only views included). Reads only: no transaction, so the read-only guard never sees it.
  // The main selection in LF form, at most SELECTION_CAP UTF-16 units (never ending in half a surrogate pair).
  getSelection(m) {
    post(Object.assign({ t: "selection", id: m.id }, selectionOf(view.state)));
  },
  markSaved(m) {
    const text = typeof m.text === "string" ? lf(m.text) : view.state.doc.toString();
    if (text !== view.state.doc.toString()) {
      // nativeEdit: native's new baseline (after a save / restore) applies even while read-only (roGuard)
      view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: text }, annotations: [Transaction.addToHistory.of(false), nativeEdit.of(true)] });
    }
    setBaseline(text);
    reportChanged();
  },
  check(m) {
    post(Object.assign({ t: "checked", id: m.id }, checkOf(m, view.state)));
  },
};

// RC17-E01 selection read and the format check, for the shown view or a stored state (tabs05)
function selectionOf(st) {
  const r = st.selection.main;
  let text = r.empty ? "" : st.sliceDoc(r.from, Math.min(r.to, r.from + SELECTION_CAP + 1));
  let truncated = false;
  if (text.length > SELECTION_CAP) {
    const c = text.charCodeAt(SELECTION_CAP - 1);
    text = text.slice(0, c >= 0xd800 && c <= 0xdbff ? SELECTION_CAP - 1 : SELECTION_CAP);
    truncated = true;
  }
  return { text, truncated };
}
function checkOf(m, st) {
  let r;
  try { r = runCheck(String(m.format || ""), st.doc.toString()); } catch (e) { r = { ok: false, line: 0, col: 0, message: "Checker failed" }; }
  return { format: String(m.format || ""), ok: r.ok, line: r.line, col: r.col, message: r.message };
}

// ---------- tabs (tabs05) ----------
const TAB_OPS = new Set(["init", "tabOpen", "tabSwitch", "tabClose"]);
const PAGE_WIDE = new Set(["setTheme", "setWrap", "setFont"]);

// what a stored (not shown) tab accepts; everything else is refused with error not_active
const STORED = {
  getText(rec, m) { post({ t: "text", id: m.id, text: rec.state.doc.toString(), tab: rec.id }); },
  getSelection(rec, m) { post(Object.assign({ t: "selection", id: m.id, tab: rec.id }, selectionOf(rec.state))); },
  markSaved(rec, m) {
    const st = rec.state, text = typeof m.text === "string" ? lf(m.text) : st.doc.toString();
    if (text !== st.doc.toString()) {
      rec.state = st.update({ changes: { from: 0, to: st.doc.length, insert: text }, annotations: [Transaction.addToHistory.of(false), nativeEdit.of(true)] }).state;
      rec.scroll = null; // positions moved: the tab opens at its (mapped) selection's top instead
      rec.shownMatch = null;
    }
    rec.baselineText = text;
    rec.baseline = text.split("\n");
    reportStored(rec);
  },
  setReadOnly(rec, m) { rec.state = rec.state.update({ effects: C.ro.reconfigure(readOnlyExt(m.readOnly !== false)) }).state; },
  // 1.2.37 C72-B: a stored tab's name words (shown later with them; <html lang> follows the shown tab's message)
  setStrings(rec, m) {
    const s = stringsOf(m);
    if (!s) { dropped++; fail("dropped", "setStrings without strings (" + dropped + " dropped)", rec.id); return; }
    rec.state = rec.state.update({ effects: C.attrs.reconfigure(attrsExt(s)), annotations: Transaction.addToHistory.of(false) }).state;
  },
  check(rec, m) { post(Object.assign({ t: "checked", id: m.id, tab: rec.id }, checkOf(m, rec.state))); },
};

// the tab a tabSwitch / tabClose names (none = the shown one); refused with error no_tab when there is no such tab
function recFor(m, what) {
  const key = hasTab(m) ? tabKey(m.tab) : active ? active.key : null;
  const rec = key === null ? null : tabs.get(key) || null;
  if (!rec) fail("no_tab", what + ": no such tab", hasTab(m) && key !== null ? m.tab : null);
  return rec;
}


function openTab(m, id, kind) {
  const key = tabKey(id);
  if (key === null) { fail("no_tab", m.t + ": bad tab id", null); return; }
  const old = tabs.get(key) || null;
  if (!old && tabs.size >= MAX_TABS) {
    // the page never holds more than MAX_TABS documents; native closes one first (WORKSPACE_CONTRACT W-10)
    post({ t: "error", code: "too_many_tabs", message: "at most " + MAX_TABS + " tabs (" + tabs.size + " open)", tab: id, open: tabs.size });
    return;
  }
  const background = m.background === true && active !== null && active !== old;
  const rec = newRecord(id, m, !background);
  const caret = m.caret && typeof m.caret === "object" ? m.caret : null;
  if (background) {
    if (caret) {
      const sel = gotoRange(rec.state.doc, caret);
      rec.state = rec.state.update({ selection: sel }).state;
      rec.scroll = EditorView.scrollIntoView(sel.anchor, { y: "center" });
    }
    tabs.set(key, rec);
    reportStored(rec);
    return;
  }
  if (active) hideActive(active !== old); // replacing the shown tab (a reload) drops its old view unsaved
  tabs.set(key, rec);
  show(rec);
  if (caret) gotoLine({ line: caret.line, col: caret.col, len: caret.len }, false);
  if (kind === "changed") { reportChanged(); reportCursor(); } // rev 3 init: exactly changed + cursor
  else reportShown();
}

// save the shown tab (save=true) or drop its view (a close / reload), and leave nothing shown. What it still owes
// native (debounced changed / cursor / search reports) goes out first, about that tab.
function hideActive(save) {
  if (!active) return;
  if (save) {
    if (changeTimer) reportChanged();
    if (cursorTimer) reportCursor();
    if (searchTimer) reportSearch();
  }
  clearTimeout(changeTimer); clearTimeout(cursorTimer); clearTimeout(searchTimer);
  changeTimer = cursorTimer = searchTimer = 0;
  cancelKeepTop();
  clearTimeout(bandTimer); bandTimer = 0; gotoHold = null;
  if (save) {
    let st = view.state;
    if (st.field(gotoBandField).size) st = st.update({ effects: setGotoBand.of(null), annotations: Transaction.addToHistory.of(false) }).state;
    active.state = st;
    active.scroll = view.scrollSnapshot();
    active.baseline = baseline; active.baselineText = baselineText;
    active.searchIsOpen = searchIsOpen; active.searchQ = searchQ; active.searchBlocked = searchBlocked; active.shownMatch = shownMatch;
  }
  if (lastFocus) { lastFocus = false; post({ t: "focus", focused: false }); }
  view.destroy();
  view = null;
  active = null;
}

// bring a stored tab's state up to the page-wide theme / wrap / font
function conform(rec) {
  const fx = [];
  if (rec.applied.theme !== curTheme) fx.push(C.dark.reconfigure(EditorView.darkTheme.of(curTheme === "dark")));
  if (rec.applied.wrap !== curWrap) fx.push(C.wrap.reconfigure(curWrap ? EditorView.lineWrapping : []));
  if (rec.applied.font !== curFontPx) fx.push(C.font.reconfigure(fontTheme(curFontPx)));
  if (fx.length) rec.state = rec.state.update({ effects: fx, annotations: Transaction.addToHistory.of(false) }).state;
  rec.applied = { theme: curTheme, wrap: curWrap, font: curFontPx };
}

// show a stored tab: a fresh EditorView from its saved state, scrolled where it was (init's reason for a fresh view)
function show(rec) {
  if (active) hideActive(true);
  conform(rec);
  active = rec;
  baseline = rec.baseline; baselineText = rec.baselineText;
  searchIsOpen = rec.searchIsOpen; searchQ = rec.searchQ; searchBlocked = rec.searchBlocked; shownMatch = rec.shownMatch;
  applyTheme(curTheme);
  // Optional additive field: init.editContext === false forces the contenteditable input path (device-QA escape hatch).
  EditorView.EDIT_CONTEXT = editContextOn;
  const cfg = { state: rec.state, parent: document.getElementById("ed"), dispatchTransactions: roDispatch };
  if (rec.scroll) cfg.scrollTo = rec.scroll;
  view = new EditorView(cfg);
  holdRefreshes(view); // C12 (vc32): CodeMirror's own refreshes wait for a held Android key (heldkey.js)
  keepHeldEnter(view); // C17 (vc38): P02-W — an effects-only update keeps a held Enter (heldkey.js)
  rec.state = null; // lives in `view` while shown
  rec.scroll = null;
}

// what native hears about the newly shown tab: tabState (= changed's fields + active/open), cursor, and its search
function reportShown() {
  reportChanged("tabState", { active: true, open: tabs.size });
  reportCursor();
  if (searchIsOpen) reportSearch();
}
