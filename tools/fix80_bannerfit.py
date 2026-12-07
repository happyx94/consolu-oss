#!/usr/bin/env python3
"""Consolu 1.2.18 fix80 (C52-B): the editor banner at 360 dp / 411 dp, Largest text (2.0x), EN + zh-TW, measured with
font metrics (PIL), not on a device. Compares the vc64 layout (row-1 button always beside the text) with 1.2.18's
BannerFit rule (ui/edit/BannerFit.kt: the row-1 button moves to row 2 when the text would keep < max(widest piece,
50 % of the row); row 2 stacks when its buttons don't fit side by side).

Model (all from source, EditorActivity.onCreate banner block + Controls.textButton + Type):
  * banner: col margins 10 + 10 dp, padding 12 start / 6 end -> content width W - 38.
  * row 1: [icon 18 dp + 10 dp gap][text BODY_SM 13.5 sp, weight 1][button BUTTON_SM 13 sp bold, padding 12 + 12, min 48].
  * row 2 (end-aligned): [moved row-1 button][alt][primary], same button style.
  * Largest = fontScale 2.0: linear (pre-Android 14, the wider case) and AOSP's non-linear table (Android 14+).
  * Faces: Noto Sans (Latin; Roboto/SamsungOne are a little narrower, so this over-counts) and Noto Sans CJK TC.
  * Broken word = a breakable piece (word; each CJK char) wider than the text's column: Android then breaks inside it.
  * Clip = a row's fixed content wider than the row.
Host label sample "web-01"; draft time sample "3:41 PM" / 「下午3:41」.
Usage: python3 tools/fix80_bannerfit.py   (table + summary; exit 1 if the 1.2.18 layout breaks a word or clips)
"""
import os, re, sys
from PIL import ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.environ.get("FIX80_RES", os.path.join(ROOT, "app/src/main/res"))
LAT = "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"
LATB = "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"
CJK = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
CJKB = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
TC = 3
NONLIN_2X = [(8, 16), (10, 20), (12, 24), (14, 26), (18, 30), (20, 34), (24, 36), (30, 38), (100, 100)]
MIN_TEXT_SHARE = 0.5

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

def pieces(text):  # = BannerFit.pieces
    out = []
    for w in text.split():
        cur = ""
        for ch in w:
            if cjk(ch):
                if cur: out.append(cur); cur = ""
                out.append(ch)
            else: cur += ch
        if cur: out.append(cur)
    return out

def string(lang_dir, name):
    for f in sorted(os.listdir(os.path.join(RES, lang_dir))):
        if not f.endswith(".xml"): continue
        t = open(os.path.join(RES, lang_dir, f), encoding="utf-8").read()
        m = re.search(r'<string name="%s"[^>]*>(.*?)</string>' % re.escape(name), t, re.S)
        if m: return m.group(1).replace("\\'", "'").replace('\\"', '"')
    raise KeyError(name)

def lines(text, colw, px):
    # greedy by pieces (a space between Latin words, none around CJK chars); a piece wider than the column counts 1+ lines
    n, cur = 1, 0.0
    sp = width(" ", px, False)
    prev_cjk = True
    for p in pieces(text):
        w = width(p, px, False)
        gap = 0.0 if (cur == 0 or cjk(p[0]) or prev_cjk) else sp
        if cur + gap + w <= colw: cur += gap + w
        else: n += 1; cur = w
        prev_cjk = cjk(p[-1])
    return n

CASES = [  # (id, text key, fmt arg, row-1 button key, row-2 keys)
    ("drift-changed", "ed_drift_changed", None, "ed_drift_keep", ["ed_drift_compare", "ed_drift_reload"]),
    ("drift-removed", "ed_drift_removed", None, "ed_drift_keep", []),
    ("drift-notfile", "ed_drift_notfile", None, "ed_drift_keep", []),
    ("ended-ready", "ed_ended", "web-01", None, ["ed_copy_all", "cl_reconnect"]),
    ("ended-notready", "ed_ended", "web-01", "cl_reconnect", []),
    ("ended-clean-notready", "ed_ended_clean", "web-01", "cl_reconnect", []),
    ("failed", "ed_not_connected", None, "cl_retry", []),
    ("open-failed", "ed_open_not_connected", None, "cl_retry", []),  # 1.2.21 C55-B (NIT-A): the open's own text
    ("nosudo-root", "ed_no_sudo_root", None, "ed_terminal_here", []),
    ("nosudo-other", "ed_no_sudo_other", None, "ed_terminal_here", []),
    ("nosudo-noanswer", "ed_sudo_no_answer", None, "cl_retry", []),  # 1.2.23 C57-B2 (rev-vc70 SHOULD-1)
    ("draft-found", "ed_draft_found", "TIME", None, ["cl_discard", "ed_draft_restore"]),
    ("draft-stale", "ed_draft_stale", "TIME", None, ["cl_discard", "ed_copy_all"]),
    ("drift-readonly", "ed_drift_changed", None, None, ["ed_drift_keep", "ed_drift_reload"]),  # 1.2.24 C59-B (fix87 item 4)
    ("sudo-checking", "ed_sudo_checking", None, None, []),  # 1.2.24 C59-B (fix87 item 2, busy)
]
LANGS = [("en", "values", "3:41 PM"), ("zh-TW", "values-zh-rTW", "下午3:41")]
SCALES = [("1.0", lambda sp: sp), ("1.3", lambda sp: sp * 1.3), ("2.0lin", lambda sp: sp * 2), ("2.0nl", nonlin)]

def btn(label, px): return max(width(label, px, True) + 24, 48)

def main():
    worst_new = []; old_bad = 0; new_bad = 0; rows = 0; default_spare = []
    print("case | lang | scale | W | vc64: textcol widest broken clip | 1.2.18: top row1? row2 stacked? textcol broken clip lines")
    for cid, tk, arg, topk, r2k in CASES:
        for lang, d, tm in LANGS:
            text = string(d, tk)
            if arg is not None: text = text.replace("%1$s", tm if arg == "TIME" else arg)
            top_l = string(d, topk) if topk else None
            r2_l = [string(d, k) for k in r2k]
            for sname, f in SCALES:
                tpx, bpx = f(13.5), f(13.0)
                for W in (360, 411):
                    rows += 1
                    avail = W - 38; lead = 28
                    widest = max(width(p, tpx, False) for p in pieces(text))
                    top = btn(top_l, bpx) if top_l else 0
                    r2 = [btn(x, bpx) for x in r2_l]
                    # vc64
                    col_old = avail - lead - top
                    o_broken = widest > col_old + 0.5
                    o_clip = (lead + top > avail) or (sum(r2) > avail)
                    old_bad += o_broken or o_clip
                    # 1.2.18
                    text_min = max(widest, avail * MIN_TEXT_SHARE)
                    top1 = top <= 0 or lead + text_min + top <= avail
                    row = r2 if top1 else ([top] + r2)
                    stacked = len(row) > 1 and sum(row) > avail
                    col_new = avail - lead - (top if top1 else 0)
                    n_broken = widest > col_new + 0.5
                    n_clip = (max(row) > avail if row else False) or (not stacked and sum(row) > avail)
                    new_bad += n_broken or n_clip
                    spare = col_new - widest
                    worst_new.append((spare, cid, lang, sname, W))
                    if sname == "1.0" and top_l: default_spare.append((avail - lead - text_min - top, cid, lang, W, top1))
                    print(f"{cid} | {lang} | {sname} | {W} | {col_old:.0f} {widest:.0f} {'BROKEN' if o_broken else 'ok'} {'CLIP' if o_clip else 'ok'}"
                          f" | {'row1' if top1 else 'row2'} {'stacked' if stacked else 'side'} {col_new:.0f} {'BROKEN' if n_broken else 'ok'}"
                          f" {'CLIP' if n_clip else 'ok'} {lines(text, col_new, tpx)}")
    worst_new.sort()
    print(f"rows {rows}; vc64 rows with a broken word or clip: {old_bad}; 1.2.18 rows with a broken word or clip: {new_bad}")
    print("tightest 1.2.18 text column (spare dp over the widest piece): %.1f (%s %s %s W=%d)" % worst_new[0])
    ds = sorted(default_spare)
    print("default text size (1.0): every row-1 button stays on row 1: %s; least spare %.1f dp (%s %s W=%d)" %
          (all(x[4] for x in ds), ds[0][0], ds[0][1], ds[0][2], ds[0][3]))
    print("bannerfit rc=%d" % (1 if new_bad else 0))
    return 1 if new_bad else 0

if __name__ == "__main__":
    sys.exit(main())
