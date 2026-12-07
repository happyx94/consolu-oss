#!/usr/bin/env python3
"""Lane ui: WCAG 2 contrast for every rendered text/background pair in Consolu, both themes.

Reads res/values/colors.xml (light), res/values-night/colors.xml (dark) and res/values/colors_ws.xml (workspace,
always dark). Each pair = (where it renders, fg token, background stack bottom->top, kind). Alpha tokens in the stack
are blended over what is below them (the same way Android composites a translucent fill); an alpha fg is blended over
the final bg. kind: "text" needs >= 4.5, "large" (>= 24sp, or >= 18.66sp bold) and "ui" (icons, borders, focus,
switch rings; WCAG 1.4.11) need >= 3.0. Pressed-state rows add the ripple token on top.

  python3 tools/ui_contrast.py            # table + exit 1 on any failure
  python3 tools/ui_contrast.py --json     # machine-readable
"""
import json, re, sys, pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"


def load(p):
    out = {}
    if not p.exists():
        return out
    for name, val in re.findall(r'<color name="([^"]+)">\s*(#[0-9A-Fa-f]+)\s*</color>', p.read_text()):
        v = val[1:]
        if len(v) == 6:
            v = "FF" + v
        out[name] = (int(v[0:2], 16), int(v[2:4], 16), int(v[4:6], 16), int(v[6:8], 16))
    return out


def blend(top, under):
    a = top[0] / 255.0
    return (255,) + tuple(round(top[i] * a + under[i] * (1 - a)) for i in (1, 2, 3))


def lum(c):
    def ch(v):
        s = v / 255.0
        return s / 12.92 if s <= 0.03928 else ((s + 0.055) / 1.055) ** 2.4
    return 0.2126 * ch(c[1]) + 0.7152 * ch(c[2]) + 0.0722 * ch(c[3])


def ratio(a, b):
    x, y = lum(a), lum(b)
    return (max(x, y) + 0.05) / (min(x, y) + 0.05)


# ---------------------------------------------------------------- pairs (keep in sync with ui/ code; see ui.md)
# (where, fg, [bg stack bottom->top], kind)
P = []
def add(where, fg, stack, kind="text"):
    P.append((where, fg, stack, kind))

# page text
for t in ("cl_text", "cl_muted", "cl_faint"):
    add(f"page {t} on bg", t, ["cl_bg"])
    add(f"card {t} on surface", t, ["cl_surface"])
add("search placeholder/text muted on surface2", "cl_muted", ["cl_surface2"])
add("search typed text on surface2", "cl_text", ["cl_surface2"])
add("field label muted on surface", "cl_muted", ["cl_surface"])
add("segmented off label muted on surface2", "cl_muted", ["cl_surface2"])
add("segmented on label access on surface (seg pill)", "cl_access", ["cl_surface"])
add("segmented on label text on surface (seg pill)", "cl_text", ["cl_surface"])
add("key chip text on surface2", "cl_text", ["cl_surface2"])
add("key chip icon accent_text on surface2", "cl_accent_text", ["cl_surface2"], "ui")
add("fingerprint box mono text on surface2", "cl_text", ["cl_surface2"])
add("fingerprint box label muted on surface2", "cl_muted", ["cl_surface2"])
add("test step timing muted on surface", "cl_muted", ["cl_surface"])
add("bighead subtitle muted on bg", "cl_muted", ["cl_bg"])
add("section header muted on bg", "cl_muted", ["cl_bg"])
add("bighead title text on bg", "cl_text", ["cl_bg"], "large")
# accent
add("primary button / FAB / chip.on: on_accent on accent", "cl_on_accent", ["cl_accent"])
add("pressed primary: on_accent on accent+ripple", "cl_on_accent", ["cl_accent", "cl_ripple_neutral"])
add("appbar Save / text button accent_text on bg", "cl_accent_text", ["cl_bg"])
add("text button accent_text on surface", "cl_accent_text", ["cl_surface"])
add("pressed text button accent_text on surface+ripple", "cl_accent_text", ["cl_surface", "cl_ripple"])
add("nav active icon accent_text on accent_soft@bg", "cl_accent_text", ["cl_bg", "cl_accent_soft"], "ui")
add("nav active label text on bg", "cl_text", ["cl_bg"])
add("nav idle label muted on bg", "cl_muted", ["cl_bg"])
add("nav badge on_accent on accent", "cl_on_accent", ["cl_accent"])
add("home tile icon accent_text on accent_soft@surface", "cl_accent_text", ["cl_surface", "cl_accent_soft"], "ui")
add("tonal button accent_text on accent_soft@surface", "cl_accent_text", ["cl_surface", "cl_accent_soft"])
add("tonal button accent_text on accent_soft@bg", "cl_accent_text", ["cl_bg", "cl_accent_soft"])
add("pressed tonal accent_text on accent_soft+ripple@surface", "cl_accent_text", ["cl_surface", "cl_accent_soft", "cl_ripple"])
# badges on host cards (surface) and in sheets (surface)
add("badge Access: access on access_soft@surface", "cl_access", ["cl_surface", "cl_access_soft"])
add("badge Access: access on access_soft@bg", "cl_access", ["cl_bg", "cl_access_soft"])
add("badge Direct: info on info_soft@surface", "cl_info", ["cl_surface", "cl_info_soft"])
add("badge tmux: ok on ok_soft@surface", "cl_ok", ["cl_surface", "cl_ok_soft"])
add("badge tag: muted on surface2", "cl_muted", ["cl_surface2"])
add("badge Access pressed card: access on access_soft@surface+ripple", "cl_access", ["cl_surface", "cl_ripple", "cl_access_soft"])
add("badge Direct pressed card", "cl_info", ["cl_surface", "cl_ripple", "cl_info_soft"])
add("badge tmux pressed card", "cl_ok", ["cl_surface", "cl_ripple", "cl_ok_soft"])
add("pressed card text", "cl_text", ["cl_surface", "cl_ripple"])
add("pressed card muted", "cl_muted", ["cl_surface", "cl_ripple"])
add("host tile cloud icon info on info_soft@surface", "cl_info", ["cl_surface", "cl_info_soft"], "ui")
# status
add("ok text on surface (signed in, all good)", "cl_ok", ["cl_surface"])
add("err text on surface (errors)", "cl_err", ["cl_surface"])
add("err text on bg (delete row / field error)", "cl_err", ["cl_bg"])
add("err text on err_soft@surface (error card)", "cl_err", ["cl_surface", "cl_err_soft"])
add("text on err_soft@surface (error card body)", "cl_text", ["cl_surface", "cl_err_soft"])
add("muted on err_soft@surface (error card hint)", "cl_muted", ["cl_surface", "cl_err_soft"])
add("text on err_soft@bg (changed-key banner)", "cl_text", ["cl_bg", "cl_err_soft"])
add("err on err_soft@bg (changed-key title)", "cl_err", ["cl_bg", "cl_err_soft"])
add("access text on surface (CF sheet title icon line)", "cl_access", ["cl_surface"])
add("info text on surface (info line)", "cl_info", ["cl_surface"])
add("muted on surface2 (hint card)", "cl_muted", ["cl_surface2"])
add("text on surface3 (seg pressed / tags)", "cl_text", ["cl_surface3"])
add("muted on surface3", "cl_muted", ["cl_surface3"])
add("status dot ok vs surface", "cl_ok", ["cl_surface"], "ui")
add("status dot err vs surface", "cl_err", ["cl_surface"], "ui")
add("status dot faint vs surface", "cl_faint", ["cl_surface"], "ui")
add("switch off ring vs surface", "cl_switch_ring_off", ["cl_surface"], "ui")
add("switch on track (accent) vs surface", "cl_accent", ["cl_surface"], "ui-info")
add("switch on thumb vs accent track", "cl_switch_thumb_on", ["cl_accent"], "ui")
add("text field focused underline accent_text vs surface", "cl_accent_text", ["cl_surface"], "ui")
add("radio on (access) vs surface", "cl_access", ["cl_surface"], "ui")
add("radio off ring faint vs surface", "cl_faint", ["cl_surface"], "ui")
add("chip outline-less idle: text on surface", "cl_text", ["cl_surface"])
add("chip count muted on surface", "cl_muted", ["cl_surface"])
add("snackbar text", "cl_snack_text", ["cl_snack_bg"])
add("snackbar action", "cl_snack_action", ["cl_snack_bg"])
add("sheet text on surface", "cl_text", ["cl_surface"])
add("dialog text on surface", "cl_text", ["cl_surface"])
add("dialog destructive err on surface", "cl_err", ["cl_surface"])
# 1.2.26 C61-B (fix89): Disconnect dialog unsaved line + editor Undo snack, both app themes
add("fx89: Disconnect dialog unsaved line text on surface", "cl_text", ["cl_surface"])
add("fx89: editor restored-draft snack Undo action", "cl_snack_action", ["cl_snack_bg"])
add("fx89: editor ended card host name text on surface", "cl_text", ["cl_surface"])
add("open-session tile ok glyph on tile_term", "cl_tile_ok", ["cl_tile_term"], "ui")
add("open-session tile accent glyph on tile_term", "cl_tile_accent", ["cl_tile_term"], "ui")
add("empty-state art accent on accent_soft@bg", "cl_accent_text", ["cl_bg", "cl_accent_soft"], "ui")
# swipe actions (translucent layer over the page bg)
add("swipe Connect label ok on ok_soft@bg", "cl_ok", ["cl_bg", "cl_ok_soft"])
add("swipe Edit label accent_text on accent_soft@bg", "cl_accent_text", ["cl_bg", "cl_accent_soft"])
add("swipe Close label err on err_soft@bg", "cl_err", ["cl_bg", "cl_err_soft"])
# ok / err soft boxes (test route all-good, trusted key, errors)
add("ok text on ok_soft@surface", "cl_ok", ["cl_surface", "cl_ok_soft"])
add("text on ok_soft@surface", "cl_text", ["cl_surface", "cl_ok_soft"])
add("ok on ok_soft@bg (hard-stop safe line)", "cl_ok", ["cl_bg", "cl_ok_soft"])
add("muted on accent_soft@surface (key tip)", "cl_muted", ["cl_surface", "cl_accent_soft"])
# test-route step icons on the card
add("test step OK check vs surface", "cl_ok", ["cl_surface"], "ui")
add("test step WARN alert accent_text vs surface", "cl_accent_text", ["cl_surface"], "ui")
add("test step FAIL x err vs surface", "cl_err", ["cl_surface"], "ui")
add("test step spinner accent_text vs surface", "cl_accent_text", ["cl_surface"], "ui")
add("test step label err (failed) on surface", "cl_err", ["cl_surface"])
# danger pill
add("danger pill err on err_soft@surface", "cl_err", ["cl_surface", "cl_err_soft"])
add("danger pill err on err_soft@bg", "cl_err", ["cl_bg", "cl_err_soft"])
add("ghost pill text on surface2", "cl_text", ["cl_surface2"])
add("pressed ghost pill text on surface2+ripple", "cl_text", ["cl_surface2", "cl_ripple"])

# workspace chrome (always dark; same tokens in both themes)
WS = [
    ("ws title text on ws_bg", "cl_ws_text", ["cl_ws_bg"], "text"),
    ("ws subtitle muted on ws_bg", "cl_ws_muted", ["cl_ws_bg"], "text"),
    ("ws chip text on ws_chip", "cl_ws_chip_text", ["cl_ws_chip"], "text"),
    ("ws chip on text on ws_chip_on", "cl_ws_chip_text_on", ["cl_ws_chip_on"], "text"),
    ("ws ok dot on ws_chip", "cl_ws_ok", ["cl_ws_chip"], "ui"),
    ("ws warn dot on ws_chip", "cl_ws_warn", ["cl_ws_chip"], "ui"),
    ("ws err dot on ws_chip", "cl_ws_err", ["cl_ws_chip"], "ui"),
    ("ws status card text on ws_card", "cl_ws_text", ["cl_ws_card"], "text"),
    ("ws status card muted on ws_card", "cl_ws_muted", ["cl_ws_card"], "text"),
    ("ws err text on ws_card", "cl_ws_err", ["cl_ws_card"], "text"),
    ("ws button on_accent on accent", "cl_ws_on_accent", ["cl_ws_accent"], "text"),
    ("ws pressed chip text", "cl_ws_chip_text", ["cl_ws_chip", "cl_ws_ripple"], "text"),
    ("ws icon text on ws_bg", "cl_ws_text", ["cl_ws_bg"], "ui"),
    ("ws disabled folder icon muted on ws_bg (disabled, exempt; shown)", "cl_ws_muted", ["cl_ws_bg"], "ui"),
    ("ws Details / Try now accent on ws_card", "cl_ws_accent", ["cl_ws_card"], "text"),
    ("ws reconnect spinner warn on ws_card", "cl_ws_warn", ["cl_ws_card"], "ui"),
    ("ws cover spinner accent on ws_card", "cl_ws_accent", ["cl_ws_card"], "ui"),
    ("ws card title text on ws_card", "cl_ws_text", ["cl_ws_card"], "large"),
    ("ws pressed chip on text", "cl_ws_chip_text_on", ["cl_ws_chip_on", "cl_ws_ripple"], "text"),
    ("ws muted dot (ended) on ws_chip", "cl_ws_muted", ["cl_ws_chip"], "ui"),
    ("ws ok dot on ws_chip_on", "cl_ws_ok", ["cl_ws_chip_on"], "ui"),
    ("ws warn dot on ws_chip_on", "cl_ws_warn", ["cl_ws_chip_on"], "ui"),
    ("ws err dot on ws_chip_on", "cl_ws_err", ["cl_ws_chip_on"], "ui"),
    ("ws muted dot on ws_chip_on", "cl_ws_muted", ["cl_ws_chip_on"], "ui"),
    ("ws chip line_on vs ws_bg (selected outline)", "cl_ws_chip_line_on", ["cl_ws_bg"], "ui-info"),
    ("ws pressed back/more icon on ws_bg+ripple", "cl_ws_text", ["cl_ws_bg", "cl_ws_ripple"], "ui"),
    # 1.2 term12 (UX45-9, C31): search highlights, dark terminal (cl_ws_bg) + light terminal (term_light_bg)
    ("search match text on match bg (dark term)", "term_search_match_fg", ["term_search_match_bg"], "text"),
    ("search current text on current bg (dark term)", "term_search_current_fg", ["term_search_current_bg"], "text"),
    ("search match bg vs dark terminal bg", "term_search_match_bg", ["cl_ws_bg"], "ui"),
    ("search current bg vs dark terminal bg", "term_search_current_bg", ["cl_ws_bg"], "ui"),
    ("search match text on match bg (light term)", "term_light_search_match_fg", ["term_light_search_match_bg"], "text"),
    ("search current text on current bg (light term)", "term_light_search_current_fg", ["term_light_search_current_bg"], "text"),
    ("search match bg vs light terminal bg (TermPalette.LIGHT bg = term_light_ws_bg)", "term_light_search_match_bg", ["term_light_ws_bg"], "ui"),
    ("search current bg vs light terminal bg (TermPalette.LIGHT bg = term_light_ws_bg)", "term_light_search_current_bg", ["term_light_ws_bg"], "ui"),
    # 1.2.26 C61-B (fix89 item 1): the bar's one-tap Disconnect (ic_cl_power tinted wc(cl_ws_text)): dark terminal =
    # cl_ws_text on cl_ws_bg; light terminal = WorkspaceActivity.wc → term_light_fg on term_light_ws_bg; pressed adds the ripple
    ("fx89: ws Disconnect power icon cl_ws_text on ws_bg (dark terminal)", "cl_ws_text", ["cl_ws_bg"], "ui"),
    ("fx89: ws Disconnect power icon pressed on ws_bg+ws_ripple (dark terminal)", "cl_ws_text", ["cl_ws_bg", "cl_ws_ripple"], "ui"),
    ("fx89: light-terminal Disconnect power icon term_light_fg on term_light_ws_bg", "term_light_fg", ["term_light_ws_bg"], "ui"),
    ("fx89: light-terminal Disconnect power icon pressed on term_light_ws_bg+term_light_ripple", "term_light_fg", ["term_light_ws_bg", "term_light_ripple"], "ui"),
]

# workspace with kit controls (night palette forced by BaseActivity.attachBaseContext) over ws surfaces
WSN = [
    ("ws cover primary on_accent on accent", "cl_on_accent", ["cl_accent"], "text"),
    ("ws cover ghost text on surface2 (over ws_card)", "cl_text", ["cl_ws_card", "cl_surface2"], "text"),
    ("ws cover danger err on err_soft@ws_card", "cl_err", ["cl_ws_card", "cl_err_soft"], "text"),
    ("ws cover failed tile err icon on err_soft@ws_card", "cl_err", ["cl_ws_card", "cl_err_soft"], "ui"),
    ("ws cover ended tile muted icon on surface2", "cl_muted", ["cl_surface2"], "ui"),
    ("ws cover empty tile ok glyph on tile_term", "cl_tile_ok", ["cl_tile_term"], "ui"),
    ("ws sheet text on surface (night)", "cl_text", ["cl_surface"], "text"),
    ("ws sheet muted caption on surface (night)", "cl_muted", ["cl_surface"], "text"),
    ("ws host-info tile accent_text on accent_soft@surface", "cl_accent_text", ["cl_surface", "cl_accent_soft"], "ui"),
    ("ws snackbar text", "cl_snack_text", ["cl_snack_bg"], "text"),
    ("ws snackbar action", "cl_snack_action", ["cl_snack_bg"], "text"),
    # 1.2.26 C61-B (fix89 item 1): the Disconnect confirm opened from the workspace (night palette): title/body incl. the
    # new unsaved-files line, and the destructive Disconnect button
    ("fx89: Disconnect dialog unsaved line text on surface (night)", "cl_text", ["cl_surface"], "text"),
    ("fx89: Disconnect dialog destructive err on surface (night)", "cl_err", ["cl_surface"], "text"),
    ("fx89: Undo action on the restored-draft snack (ws snack colours)", "cl_snack_action", ["cl_snack_bg"], "text"),
]

NEED = {"text": 4.5, "large": 3.0, "ui": 3.0, "ui-info": 0.0}


# ---- 0.3 editor (lane editor-host; append-only section — editor-save appends its own below) ----
# EditorActivity (mock 06) app bar / chips / banner / code card states / save bar
add("ed: app bar file name text on bg", "cl_text", ["cl_bg"], "large")
add("ed: app bar folder path mono muted on bg", "cl_muted", ["cl_bg"])
add("ed: app bar undo/search/more icons text on bg", "cl_text", ["cl_bg"], "ui")
add("ed: modified dot accent_text on bg (plain accent measured 1.65 light: fails)", "cl_accent_text", ["cl_bg"], "ui")
add("ed: chip Editing on_accent on accent", "cl_on_accent", ["cl_accent"])
add("ed: chip Read-only / language / sudo muted on surface2", "cl_muted", ["cl_surface2"])
add("ed: chip icon muted on surface2", "cl_muted", ["cl_surface2"], "ui")
add("ed: banner text on surface2", "cl_text", ["cl_surface2"])
add("ed: banner icon muted on surface2", "cl_muted", ["cl_surface2"], "ui")
add("ed: banner action (Copy all / Retry) accent_text on surface2", "cl_accent_text", ["cl_surface2"])
add("ed: code card busy/opening text muted on surface", "cl_muted", ["cl_surface"])
add("ed: code card spinner accent_text on surface", "cl_accent_text", ["cl_surface"], "ui")
add("ed: refusal/failure title text on surface", "cl_text", ["cl_surface"], "large")
add("ed: refusal/failure body muted on surface", "cl_muted", ["cl_surface"])
add("ed: failure icon err on err_soft@surface", "cl_err", ["cl_surface", "cl_err_soft"], "ui")
add("ed: save bar summary muted on bg", "cl_muted", ["cl_bg"])
add("ed: save bar change count (bold) text on bg", "cl_text", ["cl_bg"])
add("ed: Edit / Review & save on_accent on accent", "cl_on_accent", ["cl_accent"])
# EditorKeys (coding keys row above the IME)
add("ed: coding key glyph text on surface2@bg", "cl_text", ["cl_bg", "cl_surface2"])
add("ed: coding key icon (indent/outdent/arrows) text on surface2", "cl_text", ["cl_surface2"], "ui")
add("ed: pressed coding key text on surface2+ripple", "cl_text", ["cl_surface2", "cl_ripple_neutral"])
# EditorFind (native search bar on bg)
add("ed: find query text on surface2", "cl_text", ["cl_surface2"])
add("ed: find hint muted on surface2", "cl_muted", ["cl_surface2"])
add("ed: find box search icon muted on surface2", "cl_muted", ["cl_surface2"], "ui")
add("ed: find count muted on bg", "cl_muted", ["cl_bg"])
add("ed: find count no-matches err on bg", "cl_err", ["cl_bg"])
add("ed: find prev/next icons text on bg", "cl_text", ["cl_bg"], "ui")
add("ed: find close icon muted on bg", "cl_muted", ["cl_bg"], "ui")
add("ed: find toggle on (Aa .* W) on_accent on accent", "cl_on_accent", ["cl_accent"])
add("ed: find toggle off muted on surface2", "cl_muted", ["cl_surface2"])
add("ed: Replace / Replace all accent_text on bg", "cl_accent_text", ["cl_bg"])
# Text size sheet (sheet panel = surface)
add("ed: text size sample text on surface2@surface", "cl_text", ["cl_surface", "cl_surface2"])
add("ed: text size row px muted on surface", "cl_muted", ["cl_surface"])
add("ed: text size selected check accent_text on surface", "cl_accent_text", ["cl_surface"], "ui")
# Files entry points
add("ed: viewer Edit icon accent_text on bg", "cl_accent_text", ["cl_bg"], "ui")
add("ed: file sheet Edit tile icon on_accent on accent", "cl_on_accent", ["cl_accent"], "ui")
# ---- end editor-host section ----

# ---- 1.0 kit10 N15 (review-ux-0.5): 0.5's own tools / Glance / tab-strip pairs, measured in the RC gate (were by hand) ----
# p5t_* tokens: res/values{,-night}/p5t_colors.xml (tools10's file; loaded in run()). Rows sit as they render (tools05.md
# "Contrast" table): Find preview rows on cl_surface, the log pane on p5t_log_bg, tag chips / separator fills on the log pane.
add("p5t: Find match highlight text on hl bg over a row", "p5t_hl_fg", ["cl_surface", "p5t_hl_bg"])
add("p5t: Log line text on the log pane", "cl_text", ["p5t_log_bg"])
add("p5t: Log debug line muted on the log pane", "cl_muted", ["p5t_log_bg"])
for lv in ("err", "warn", "info", "debug"):
    add(f"p5t: Log level tag {lv} on its chip", f"p5t_lv_{lv}_fg", ["p5t_log_bg", f"p5t_lv_{lv}_bg"])
    add(f"p5t: Log level stripe {lv} vs the log pane", f"p5t_lv_{lv}_fg", ["p5t_log_bg"], "ui")
add("p5t: Log Resumed separator text on its fill", "p5t_sep_fg", ["p5t_log_bg", "p5t_sep_bg"])
# Glance (GlanceActivity.kt:619/628/630/655/661/714): the warn word / % / failed count in cl_err on the section card + page
add("p5g: Glance disk warn / failed unit (err) on card", "cl_err", ["cl_surface"])
add("p5g: Glance disk warn / failed unit (err) on page", "cl_err", ["cl_bg"])
add("p5g: Glance host chip muted on surface2", "cl_muted", ["cl_bg", "cl_surface2"])
# Editor tab strip (EditorTabStrip.kt:71-99): name + ✕ on the inactive surface2 pill / the active accent pill, over cl_bg
add("p5e: tab strip name on inactive pill", "cl_text", ["cl_bg", "cl_surface2"])
add("p5e: tab strip name on active pill", "cl_on_accent", ["cl_bg", "cl_accent"])
add("p5e: tab strip close ✕ muted on inactive pill", "cl_muted", ["cl_bg", "cl_surface2"], "ui")
add("p5e: tab strip close ✕ on active pill", "cl_on_accent", ["cl_bg", "cl_accent"], "ui")
add("p5e: tab strip dirty dot accent_text on inactive pill", "cl_accent_text", ["cl_bg", "cl_surface2"], "ui")
add("p5e: tab strip dirty dot on active pill", "cl_on_accent", ["cl_bg", "cl_accent"], "ui")

# Helper lanes' pairs, read from their own lane files (they don't add rows here). Format, one per line inside the
# "## NEW COLOUR PAIRS" section of <lane>.md in $CONSOLU_EXTRA_PAIRS_DIR (optional; unset = 0 extra pairs):
#   - pair: <where> | <fg token> | <bottom token>+<next>+... | <text|large|ui|ui-info>      (both themes)
#   - wspair: ...    (workspace ws_* tokens, always dark)      - wsnpair: ...   (ws + night kit tokens)
# Lanes read: ui-helper (prefix "helper: ") and ui-wire (prefix "wire: "; added by lane ui-wire, Nov 11 2026).
HELPER_LANES = (("editor-save.md", "save: "), ("ui-helper.md", "helper: "), ("ui-wire.md", "wire: "), ("rc3-fix.md", "rc3: "), ("ux-fix.md", "uxfix: "), ("polish03.md", "p3: "), ("bidi03.md", "bidi: "), ("nav03.md", "nav: "), ("editux03.md", "ux3: "), ("fix17r.md", "fx17: "), ("ui04-power.md", "p4p: "), ("ui04-hosts.md", "p4h: "), ("ui04-sec.md", "p4s: "), ("fix20-host.md", "fx20: "), ("net04.md", "n4: "), ("ux04fix.md", "ux4f: "), ("polish04.md", "pl4: "),
                ("files05.md", "p5: "), ("glance05.md", "p5: "), ("tools05.md", "p5: "), ("tabs05.md", "p5: "), ("term05.md", "p5: "),
                ("ed10.md", "ed10: "), ("tools10.md", "t10: "), ("files10.md", "f10: "), ("home10.md", "h10: "), ("term10.md", "term10: "),
                ("settings10.md", "s10: "), ("kit10.md", "k10: "))  # 1.0 lanes (kit10, Nov 15 2026; no section = 0 pairs)  # rc3-fix, ux-fix: Nov 11 2026; polish03, bidi03, nav03, editux03, fix17r: Nov 12 2026; 0.4 lanes (C08, Nov 13 2026); 0.5 lanes (C11, Nov 14 2026; a lane file without the section adds 0)


def helper_pairs():
    return sum(lane_pairs(f, prefix) for f, prefix in HELPER_LANES)


# Pairs from closed lane files whose UI changed later (the lane file stays as history). where -> (new where, fg, stack).
# NEXT_0.5: since ux-0.4 N11 the hosts swipe that ui04-power measured as "Delete" (err on err_soft) is Edit (HostsTab.kt
# SwipeRow.Action ic_cl_pencil, cl_accent_text on cl_accent_soft over the page bg).
REBASED = {
    "p4p: swipe Delete label + icon": ("p4p: swipe Edit label + icon (re-based 0.5)", "cl_accent_text", ["cl_bg", "cl_accent_soft"]),
}


def lane_pairs(fname, prefix):
    import os, re
    d = os.environ.get("CONSOLU_EXTRA_PAIRS_DIR")
    if not d:
        return 0
    hp = os.path.join(d, fname)
    if not os.path.exists(hp):
        return 0
    txt = open(hp, encoding="utf-8").read()
    m = re.search(r"^## NEW COLOUR PAIRS[^\n]*\n(.*?)(?=^## |\Z)", txt, re.S | re.M)
    if not m:
        return 0
    n = 0
    for line in m.group(1).splitlines():
        mm = re.match(r"\s*[-*]\s*(pair|wspair|wsnpair):\s*(.+)$", line)
        if not mm:
            continue
        parts = [x.strip().strip("`") for x in mm.group(2).split("|")]
        if len(parts) < 3:
            raise SystemExit(f"{fname}: bad pair line: {line!r}")
        where, fg, stack = prefix + parts[0], parts[1], [t.strip() for t in parts[2].split("+")]
        if where in REBASED:  # 0.5 (C11): a pair whose UI changed after its lane closed is measured as it renders now
            where, fg, stack = REBASED[where]
        kind = parts[3] if len(parts) > 3 and parts[3] else "text"
        if kind not in NEED:
            raise SystemExit(f"{fname}: bad kind {kind!r} in {line!r}")
        if mm.group(1) == "pair":
            P.append((where, fg, stack, kind))
        elif mm.group(1) == "wspair":
            WS.append((where, fg, stack, kind))
        else:
            WSN.append((where, fg, stack, kind))
        n += 1
    return n


def run():
    helper_pairs()
    light = load(RES / "values/colors.xml"); light.update(load(RES / "values/ed_save_colors.xml"))  # editor-save colours (0.3)
    dark = load(RES / "values-night/colors.xml"); dark.update(load(RES / "values/ed_save_colors.xml")); dark.update(load(RES / "values-night/ed_save_colors.xml"))
    # 0.4 host colours (ui04-hosts p4h_colors.xml; C08 Nov 13 2026): light file, then night overrides on top of it
    light.update(load(RES / "values/p4h_colors.xml"))
    dark.update(load(RES / "values/p4h_colors.xml")); dark.update(load(RES / "values-night/p4h_colors.xml"))
    # 1.0 kit10 (N15): tools10's p5t_colors.xml + every 1.0 lane's p10*_colors.xml (light file, then night overrides on top)
    extra = ["p5t_colors.xml"] + sorted(x.name for x in (RES / "values").glob("p10*_colors.xml"))
    for fn in extra:
        light.update(load(RES / "values" / fn))
        dark.update(load(RES / "values" / fn)); dark.update(load(RES / "values-night" / fn))
    ws = load(RES / "values/colors_ws.xml")
    ws.update(load(RES / "values/term_colors.xml"))  # term_light_* etc. for Light-terminal workspace pairs (ui04-power REQUEST; 0 name overlap, C08 Nov 13 2026)
    rows, fails = [], 0
    for theme, pal in (("dark", dark), ("light", light)):
        for where, fg, stack, kind in P:
            pr = dict(pal)
            miss = [t for t in [fg] + stack if t not in pr]
            if miss:  # 1.0 kit10: a token no colour file defines is a FAIL row, not a crash
                fails += 1
                rows.append({"theme": theme, "where": where + " [MISSING " + ",".join(miss) + "]", "fg": fg, "bg": "+".join(stack),
                             "kind": kind, "ratio": 0.0, "need": NEED[kind], "pass": False})
                continue
            base = pr[stack[0]]
            if base[0] != 255:
                raise SystemExit(f"base {stack[0]} must be opaque")
            c = base
            for t in stack[1:]:
                c = blend(pr[t], c)
            f = pr[fg]
            if f[0] != 255:
                f = blend(f, c)
            r = ratio(f, c)
            ok = r >= NEED[kind]
            fails += 0 if ok else 1
            rows.append({"theme": theme, "where": where, "fg": fg, "bg": "+".join(stack), "kind": kind,
                         "ratio": round(r, 2), "need": NEED[kind], "pass": ok})
    for where, fg, stack, kind in WS:
        c = ws[stack[0]]
        for t in stack[1:]:
            c = blend(ws[t], c)
        r = ratio(ws[fg], c)
        ok = r >= NEED[kind]
        fails += 0 if ok else 1
        rows.append({"theme": "ws", "where": where, "fg": fg, "bg": "+".join(stack), "kind": kind,
                     "ratio": round(r, 2), "need": NEED[kind], "pass": ok})
    wsn = dict(dark); wsn.update(ws)
    for where, fg, stack, kind in WSN:
        c = wsn[stack[0]]
        if c[0] != 255:
            raise SystemExit(f"base {stack[0]} must be opaque")
        for t in stack[1:]:
            c = blend(wsn[t], c)
        f = wsn[fg]
        if f[0] != 255:
            f = blend(f, c)
        r = ratio(f, c)
        ok = r >= NEED[kind]
        fails += 0 if ok else 1
        rows.append({"theme": "wsn", "where": where, "fg": fg, "bg": "+".join(stack), "kind": kind,
                     "ratio": round(r, 2), "need": NEED[kind], "pass": ok})
    return rows, fails


if __name__ == "__main__":
    rows, fails = run()
    if "--json" in sys.argv:
        print(json.dumps(rows, indent=1))
    else:
        for r in rows:
            mark = "ok  " if r["pass"] else "FAIL"
            print(f'{mark} {r["theme"]:5} {r["ratio"]:6.2f} (>= {r["need"]}) {r["kind"]:7} {r["where"]}')
        tot = len(rows)
        mins = {}
        for r in rows:
            if r["kind"] == "text":
                k = r["theme"]
                mins[k] = min(mins.get(k, 99), r["ratio"])
        print(f"\n{tot} pairs, {fails} failing; min text ratio per theme: " +
              ", ".join(f"{k} {v:.2f}" for k, v in mins.items()))
    sys.exit(1 if fails else 0)
