#!/usr/bin/env python3
"""Consolu 1.2.26 fix89 (C61-B): the workspace top bar with the one-tap Disconnect, at 360 dp / 411 dp, Text size
1.0x / 1.3x / 2.0x (linear, the wider pre-Android-14 case, and AOSP's non-linear 2.0x table), EN + zh-TW, measured with font
metrics (PIL), not on a device. Compares vc72's 2 actions (Files, more) with 1.2.26's 3 (Files, Disconnect, more).

Model (all from source):
  * AppBar (ui/kit/Nav.kt): padding 4 dp each side; nav (Back) = Controls.iconButton 48 dp; the text column has
    marginStart 4 dp (after nav) + marginEnd 4 dp, weight 1; actions = 48 dp icon buttons (Controls.iconButton:
    minimumWidth/Height 48 dp, layoutParams 48 x 48).  Title column = W - 8 - 48 - 8 - 48 * k.
  * title Type.TITLE 17 sp / 600, one line (titleWrap = false) + host colour pill 4 dp + 8 dp gap (coloured host).
  * sub-line Type.CAPTION 12.5 sp / 400: "<user> · <route> · tmux · shell open <ms>" (WorkspaceActivity.renderBar;
    fitSubLine drops the timing with " …" first when the whole line doesn't fit; at >= 1.5x it may take 2 lines).
  * Faces: Noto Sans (Latin; Roboto / SamsungOne are a little narrower, so this over-counts) + Noto Sans CJK TC; weight
    600 measured with the Bold face (over-counts).
Gates (exit 1 on any): G1 every action >= 48 dp; G2 at 360 dp 1.0x with 3 actions the common sample titles (up to 14
Latin / 6 CJK characters: TITLES) fit whole with the pill on; G3 at 360 dp 1.0x the sub-line is no worse with 3 actions than
with vc72's 2 (fits / drops the timing). Reported, not gated (each row printed, disclosed in the ship report): the long
title LONG_TITLES, 1.3x / 2.0x (the title ellipsizes at its end as before, with fewer characters), and 411 dp.
Usage: python3 tools/fix89_barfit.py
"""
import sys
from PIL import ImageFont

LAT = "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"
LATB = "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"
CJK = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
CJKB = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
TC = 3
NONLIN_2X = [(8, 16), (10, 20), (12, 24), (14, 26), (18, 30), (20, 34), (24, 36), (30, 38), (100, 100)]
ACTION_DP = 48  # Controls.iconButton
NAV_DP = 48
PILL_DP = 4 + 8

def nonlin(sp):
    for (a, x), (b, y) in zip(NONLIN_2X, NONLIN_2X[1:]):
        if a <= sp <= b: return x + (y - x) * (sp - a) / (b - a)
    return sp * 2

_cache = {}
def font(path, px, idx=0):
    k = (path, round(px * 4), idx)
    if k not in _cache: _cache[k] = ImageFont.truetype(path, size=max(1, round(px * 4)), index=idx)
    return _cache[k]

def cjk(c): o = ord(c); return 0x2E80 <= o <= 0x9FFF or 0x3000 <= o <= 0x303F or 0xFF00 <= o <= 0xFFEF or 0xF900 <= o <= 0xFAFF

def width(s, px, bold):
    tot = 0.0
    for ch in s:
        f = font(CJKB if bold else CJK, px, TC) if cjk(ch) else font(LATB if bold else LAT, px)
        tot += f.getlength(ch) / 4.0
    return tot

def shown(s, px, bold, room):
    """How many characters of [s] show in [room] dp with an end ellipsis (all of them when it fits)."""
    if width(s, px, bold) <= room: return len(s)
    ell = width("\u2026", px, bold)
    n = 0
    while n < len(s) and width(s[:n + 1], px, bold) + ell <= room: n += 1
    return n

def col(w, k): return w - 8 - NAV_DP - 8 - ACTION_DP * k

TITLES = {"en": ["web-01", "lab box 2", "raspberrypi", "homeassistant", "raspberrypi-4b"], "zh": ["家裡的伺服器", "工作站 2"]}
LONG_TITLES = {"en": ["prod-db-primary"]}
SUBS = {"en": "pi \u00b7 Direct \u00b7 tmux \u00b7 shell open 120 ms", "zh": "pi\u30fb直接連線\u30fbtmux\u30fbshell 開啟耗時 120 ms"}
SCALES = [("1.0x", lambda sp: sp), ("1.3x", lambda sp: sp * 1.3), ("2.0x lin", lambda sp: sp * 2), ("2.0x AOSP", nonlin)]

def main():
    fails = []
    if ACTION_DP < 48 or NAV_DP < 48: fails.append("G1 touch target < 48 dp")
    print(f"G1 touch targets: actions {ACTION_DP} dp, nav {NAV_DP} dp (Controls.iconButton) -> {'ok' if ACTION_DP >= 48 else 'FAIL'}")
    print("\n# title column (dp) = W - 8 - 48 - 8 - 48 k")
    for w in (360, 411):
        print(f"  W={w}: vc72 k=2 -> {col(w, 2)} dp; 1.2.26 k=3 -> {col(w, 3)} dp (-{ACTION_DP} dp)")
    print("\n# title (17 sp / 600, pill 12 dp): characters shown, vc72 (k=2) -> 1.2.26 (k=3)")
    for w in (360, 411):
        for sname, f in SCALES:
            px = f(17.0)
            row = []
            for gated, group in ((True, TITLES), (False, LONG_TITLES)):
              for lang, ts in group.items():
                for t in ts:
                    a = shown(t, px, True, col(w, 2) - PILL_DP); b = shown(t, px, True, col(w, 3) - PILL_DP)
                    tag = "whole" if b == len(t) else f"{b}/{len(t)}+…"
                    row.append(f"{t!r}{'' if gated else ' [reported]'} {a}->{b} ({tag})")
                    if gated and w == 360 and sname == "1.0x" and b < len(t):
                        fails.append(f"G2 title {t!r} cut at 360 dp 1.0x (3 actions): {b}/{len(t)}")
            print(f"  W={w} {sname:9}: " + "; ".join(row))
    print("\n# sub-line (12.5 sp / 400, one line): width needed vs column; timing kept?")
    for w in (360, 411):
        for sname, f in SCALES:
            px = f(12.5)
            row = []
            for lang, s in SUBS.items():
                need = width(s, px, False)
                k2 = need <= col(w, 2); k3 = need <= col(w, 3)
                row.append(f"{lang} need {need:.1f} dp: k2 {'fits' if k2 else 'drops timing/2 lines'}, k3 {'fits' if k3 else 'drops timing/2 lines'}")
                if w == 360 and sname == "1.0x" and k2 and not k3:
                    fails.append(f"G3 {lang} sub-line {need:.1f} dp fits with 2 actions but not 3 at 360 dp 1.0x")
                if k2 and not k3:
                    row[-1] += " [REGRESSION vs vc72]"
            print(f"  W={w} {sname:9}: " + " | ".join(row))
    print()
    for f_ in fails: print("FAIL", f_)
    print(f"FIX89 BARFIT: {3 - len({x[:2] for x in fails})}/3 gates ok, {len(fails)} failing rows")
    return 1 if fails else 0

if __name__ == "__main__":
    sys.exit(main())
