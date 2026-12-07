// Consolu editor: look. Colours are CSS custom properties set per theme on <html data-theme> (see template.html),
// so a theme flip is one attribute change. Token colours are measured for WCAG AA (≥ 4.5:1) on every background
// combination (editor, active line, changed line, selection and their blends) by tools/editor_test.py.
import { EditorView } from "@codemirror/view";
import { HighlightStyle } from "@codemirror/language";
import { tags as t } from "@lezer/highlight";

export const highlight = HighlightStyle.define([
  { tag: [t.keyword, t.controlKeyword, t.moduleKeyword, t.operatorKeyword, t.definitionKeyword, t.modifier, t.self], color: "var(--tk-kw)" },
  { tag: [t.propertyName, t.definition(t.variableName), t.attributeName], color: "var(--tk-prop)" },
  { tag: [t.string, t.special(t.string), t.regexp, t.quote, t.character, t.inserted], color: "var(--tk-str)" },
  { tag: [t.number, t.bool, t.atom, t.unit, t.null, t.constant(t.name), t.color], color: "var(--tk-num)" },
  { tag: [t.comment, t.lineComment, t.blockComment, t.docComment], color: "var(--tk-cm)", fontStyle: "italic" },
  { tag: [t.special(t.variableName), t.standard(t.variableName), t.labelName, t.escape, t.special(t.name)], color: "var(--tk-var)" },
  { tag: [t.heading, t.heading1, t.heading2, t.heading3, t.heading4, t.heading5, t.heading6], color: "var(--tk-head)", fontWeight: "bold" },
  { tag: [t.tagName, t.typeName, t.className, t.namespace, t.function(t.variableName), t.function(t.propertyName)], color: "var(--tk-tag)" },
  { tag: [t.operator, t.punctuation, t.bracket, t.brace, t.paren, t.squareBracket, t.angleBracket, t.separator, t.derefOperator], color: "var(--tk-op)" },
  { tag: [t.meta, t.documentMeta, t.annotation, t.processingInstruction, t.contentSeparator], color: "var(--tk-meta)" },
  { tag: [t.link, t.url], color: "var(--tk-str)", textDecoration: "underline" },
  { tag: t.emphasis, fontStyle: "italic" },
  { tag: t.strong, fontWeight: "bold" },
  { tag: t.strikethrough, textDecoration: "line-through" },
  { tag: [t.invalid, t.deleted], color: "var(--tk-err)" },
]);

export const baseTheme = EditorView.theme({
  "&": { height: "100%", color: "var(--text)", backgroundColor: "var(--bg)" },
  "&.cm-focused": { outline: "none" },
  // R-1 (fix17r): read-only mounts contenteditable=false, so a tap focuses CodeMirror's .cm-scroller (tabindex=-1) and the
  // next key makes it :focus-visible -> Chromium drew a 1 px light outline round the text area. The card border and the
  // caret / selection already show focus; no outline on the scroller or the content.
  ".cm-scroller:focus-visible, .cm-content:focus-visible": { outline: "none" },
  ".cm-scroller": {
    fontFamily: "var(--mono)", lineHeight: "1.62", overscrollBehavior: "contain",
    fontVariantLigatures: "none", WebkitTextSizeAdjust: "100%",
  },
  ".cm-content": { padding: "10px 0 56px", caretColor: "var(--caret)" },
  ".cm-line": { padding: "0 14px 0 8px" },
  ".cm-gutters": { backgroundColor: "var(--bg)", color: "var(--gut)", border: "none", userSelect: "none" },
  ".cm-lineNumbers .cm-gutterElement": { minWidth: "30px", padding: "0 4px 0 12px", textAlign: "right", cursor: "default" },
  ".cm-changeGutter": { width: "9px" },
  ".cm-changeGutter .cm-gutterElement": { position: "relative", padding: "0" },
  // Higher specificity than the base theme's "&dark .cm-activeLine" (which paints an opaque-looking blue); active =
  // a translucent image layer so it stacks on the changed-line colour and on the selection layer underneath.
  ".cm-line.cm-activeLine, .cm-gutterElement.cm-activeLineGutter": { backgroundColor: "transparent", backgroundImage: "linear-gradient(var(--active), var(--active))" },
  ".cm-gutterElement.cm-activeLineGutter": { color: "var(--gut-active)" },
  ".cm-line.cm-changedLine, .cm-gutterElement.cm-changedGutter, .cm-line.cm-changedLine.cm-activeLine, .cm-gutterElement.cm-changedGutter.cm-activeLineGutter": { backgroundColor: "var(--chg)" },
  ".cm-cursor, .cm-dropCursor": { borderLeftColor: "var(--caret)", borderLeftWidth: "2px" },
  "&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground, .cm-selectionBackground, .cm-content ::selection":
    { backgroundColor: "var(--sel) !important" },
  ".cm-searchMatch": { backgroundColor: "var(--match)", borderRadius: "2px", boxShadow: "inset 0 0 0 1px var(--match-line)" },
  ".cm-searchMatch, .cm-searchMatch *": { color: "var(--match-text) !important" },
  ".cm-searchMatch.cm-searchMatch-selected": { backgroundColor: "var(--match-cur)", boxShadow: "none" },
  ".cm-searchMatch.cm-searchMatch-selected, .cm-searchMatch.cm-searchMatch-selected *": { color: "var(--match-cur-text) !important" },
  "&.cm-focused .cm-matchingBracket, .cm-matchingBracket": { backgroundColor: "var(--bracket)", boxShadow: "inset 0 0 0 1px var(--bracket-line)", color: "var(--text) !important" },
  "&.cm-focused .cm-nonmatchingBracket, .cm-nonmatchingBracket": { backgroundColor: "transparent", color: "var(--tk-err) !important", textDecoration: "underline wavy" },
  ".cm-specialChar": { color: "var(--tk-err)" },
  // invisible / bidi / zero-width characters (invisible.js): "U+202B" in a small outlined box, same --tk-err colour
  // (AA-measured on every layer). inline-block = an atomic inline, so wrap mode can break between boxes; its height
  // (0.8em × 1.25 + 2 px border) stays under the 1.62 line height, so line heights don't change.
  ".cm-specialChar.cm-invisible": {
    display: "inline-block", fontSize: "0.8em", lineHeight: "1.25", padding: "0 0.25em", margin: "0 0.08em",
    border: "1px solid currentColor", borderRadius: "3px", fontStyle: "normal", fontWeight: "normal",
    verticalAlign: "0.08em", whiteSpace: "nowrap",
  },
  // hanging indent for wrapped lines (hang.js): first row unchanged at 8 px, continuation rows start H = --hang further
  // right (hang.js already applied the 0.4-of-a-row cap and, on lines with a tab, the tab-multiple rounding).
  // text-indent is inherited, so atomic inlines (the boxed U+XXXX placeholders) reset it.
  ".cm-line.cm-hang": { paddingLeft: "calc(8px + var(--hang))", textIndent: "calc(-1 * var(--hang))" },
  ".cm-line.cm-hang *": { textIndent: "0" },
  // the selection is drawn by hang.js's layer (pieces on continuation rows start at the hang, not in the hang area)
  ".cm-selectionLayer:not(.cm-hangSel)": { display: "none" },
  ".cm-panels": { display: "none !important" },
  ".cm-chg": { position: "absolute", left: "2px", width: "4px", top: "0", bottom: "0", borderRadius: "2px" },
  ".cm-chg-add": { backgroundColor: "var(--mark-add)" },
  // modified = dashed bar (shape differs from added's solid bar, not just colour)
  ".cm-chg-mod, .cm-chg-moddel": { backgroundImage: "repeating-linear-gradient(to bottom, var(--mark-mod) 0 4px, transparent 4px 6px)" },
  ".cm-chg-del, .cm-chg-delEnd, .cm-chg-moddel::after": { borderRadius: "0" },
  // removed = a wedge on the line boundary where lines were deleted
  ".cm-chg-del": { width: "0", height: "0", bottom: "auto", top: "-5px", left: "0", borderTop: "5px solid transparent", borderBottom: "5px solid transparent", borderLeft: "8px solid var(--mark-del)" },
  ".cm-chg-delEnd": { width: "0", height: "0", top: "auto", bottom: "-5px", left: "0", borderTop: "5px solid transparent", borderBottom: "5px solid transparent", borderLeft: "8px solid var(--mark-del)" },
  ".cm-chg-moddel::after": { content: "''", position: "absolute", left: "-2px", bottom: "-5px", width: "0", height: "0", borderTop: "5px solid transparent", borderBottom: "5px solid transparent", borderLeft: "8px solid var(--mark-del)" },
  ".cm-readOnly .cm-cursor": { display: "none" },
  // R4 (tabs05): Go to line's band on line N for ~600 ms (main.js gotoBandField): a 2 px inset outline in the caret
  // colour, no fill, so every text colour on the line keeps its measured background
  ".cm-line.cm-gotoBand": { boxShadow: "inset 0 0 0 2px var(--caret)" },
});

/** Font size: a separate small theme so a change reconfigures (and re-measures) the view. */
export function fontTheme(px) {
  const size = Math.max(8, Math.min(40, Number(px) || 13));
  return EditorView.theme({ ".cm-scroller": { fontSize: size + "px" } });
}
