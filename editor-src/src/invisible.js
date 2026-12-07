// Consolu editor (Lu Labs): invisible and reordering characters (sec-0.3 SHOULD-3, "Trojan Source").
// A config line like `allow 10.0.0.0/8; #<RLE> deny all <PDF>` must not look like something else on screen, so every
// character that is invisible, zero-width or changes the visual order is drawn as a labelled placeholder.
//
// CodeMirror's own highlightSpecialChars default set stays on (C0 except tab, DEL, C1, SHY, ALM, ZWSP, LRM, RLM, LS,
// PS, LRO, RLO, LRI, RLI, PDI, BOM, U+FFF9-FFFC): `addSpecialChars` is APPENDED to it as `default|added` with the
// "gu" flags (@codemirror/view 6.43 specialCharConfig). INVISIBLE adds what the default misses: LRE/RLE/PDF, FSI,
// ZWNJ, ZWJ, WJ and the other U+2060-206F format characters, CGJ, the Hangul fillers (U+115F, U+1160, U+3164,
// U+FFA0), Khmer inherent vowels, the Mongolian selectors and vowel separator, U+FFF0-FFF8, the shorthand and musical
// format controls and the TAG block (U+E0000-E007F, plus the unassigned default-ignorables up to U+E0FFF).
// The same set (minus the space-like characters, plus C0/C1) is mapped to ⟨U+XXXX⟩ tokens by the native Review diff,
// app/src/main/java/com/lulabs/consolu/ui/edit/save/InvisibleChars.kt; tools/editor_test.py checks both.
//
// Trade-offs (accepted for config files):
// - ZWJ inside an emoji sequence (👨‍👩‍👧) now shows as separate emoji with U+200D labels between them; ZWNJ/ZWJ in
//   Persian or Indic text show too. Safety beats looks in a config editor.
// - Variation selectors (U+FE00-FE0F, U+E0100-E01EF) are NOT marked: VS16 follows most emoji, and a selector can't
//   reorder text or hide a character on its own.
export const SPACES = /[\u00a0\u2000-\u200a\u202f\u205f\u3000]/u;
export const INVISIBLE =
  /[\u00ad\u034f\u061c\u115f\u1160\u17b4\u17b5\u180b-\u180f\u200b-\u200f\u202a-\u202e\u2060-\u206f\u3164\ufeff\uffa0\ufff0-\ufffb\u{1bca0}-\u{1bca3}\u{1d173}-\u{1d17a}\u{e0000}-\u{e00ff}\u{e01f0}-\u{e0fff}]/u;
/** highlightSpecialChars({addSpecialChars}): the space-like set editor-web already marked, plus INVISIBLE. */
export const ADD_SPECIAL = new RegExp(SPACES.source + "|" + INVISIBLE.source, "u");

// Unicode abbreviations (language-neutral) for the title / aria-label after the code point.
const ABBR = {
  0x0000: "NUL", 0x0007: "BEL", 0x0008: "BS", 0x000b: "VT", 0x000c: "FF", 0x000d: "CR", 0x001b: "ESC", 0x007f: "DEL",
  0x0085: "NEL", 0x00a0: "NBSP", 0x00ad: "SHY", 0x034f: "CGJ", 0x061c: "ALM", 0x180e: "MVS", 0x200b: "ZWSP",
  0x200c: "ZWNJ", 0x200d: "ZWJ", 0x200e: "LRM", 0x200f: "RLM", 0x2028: "LS", 0x2029: "PS", 0x202a: "LRE",
  0x202b: "RLE", 0x202c: "PDF", 0x202d: "LRO", 0x202e: "RLO", 0x202f: "NNBSP", 0x2060: "WJ", 0x2066: "LRI",
  0x2067: "RLI", 0x2068: "FSI", 0x2069: "PDI", 0x3000: "IDSP", 0xfeff: "BOM",
};

export function codeLabel(code) {
  return "U+" + code.toString(16).toUpperCase().padStart(4, "0");
}

/**
 * highlightSpecialChars `render`: the space-like set keeps its bullet (they draw as a space; U+3000 is common in CJK
 * comments); everything else, C0 controls included, shows its code point in a small outlined box (".cm-invisible",
 * e.g. "U+202B"; CodeMirror's Control Pictures glyph ␛ was unreadably small at 13 px on a 393 px screen). Every
 * placeholder carries title + aria-label "U+202B RLE" so TalkBack reads the code point, not "Control character".
 */
export function renderSpecial(code, _description, placeholder) {
  const span = document.createElement("span");
  const hex = codeLabel(code);
  const label = ABBR[code] ? hex + " " + ABBR[code] : hex;
  const boxed = !SPACES.test(String.fromCodePoint(code));
  span.className = boxed ? "cm-specialChar cm-invisible" : "cm-specialChar";
  span.textContent = boxed ? hex : placeholder;
  span.title = label;
  span.setAttribute("aria-label", label);
  return span;
}
