#!/usr/bin/env python3
"""Consolu 1.2.36 C71-B (NEXT_POST vc43b observation: 「2  個失敗」 / 「磁碟  85%」 wide gaps on the Hosts card's mono line).
Font model (PIL), not a device: the line's face is the bundled JetBrains Mono (app/src/main/res/font), whose space is a
full mono cell (600/1000 em, the same as a digit); the CJK words fall back to Noto Sans CJK TC (Android's CJK fallback).
Measures the ink gap between a digit / % and the next CJK glyph (and CJK -> digit) with the space at 1.0 (vc82) and at
MonoGap.SCALE / HostLine.GAP_SCALE (1.2.36: ScaleXSpan on that space only), next to the same pair set in Noto Sans CJK TC alone (what the
proportional zh text around the card uses). Writes before/after PNGs and a TSV. Gates (exit 1): G1 every CJK-adjacent gap
in the 1.2.36 line is within 0.10 em of the proportional gap; G2 no gap closes to <= 0 (the words never touch); G3 EN
line unchanged (no CJK, no scaled space).
Usage: python3 tools/fix98_monogap.py [out_dir]"""
import os, sys
from PIL import Image, ImageDraw, ImageFont
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MONO = os.path.join(ROOT, "app/src/main/res/font/jetbrains_mono_regular.ttf")
CJK = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
CJK_TC = 3  # index in the .ttc: JP 0, KR 1, SC 2, TC 3 (checked below by family name)
SCALE = 0.4  # = HostLine.GAP_SCALE in app/src/main/java/com/lulabs/consolu/ui/glance/GlanceLogic.kt (checked below)
PX = 80


def cjk(c):
    o = ord(c)
    return 0x2E80 <= o <= 0x9FFF or 0x3000 <= o <= 0x303F or 0xFF00 <= o <= 0xFFEF or 0xF900 <= o <= 0xFAFF


def gaps_idx(s):
    return [i for i, c in enumerate(s) if c == " " and ((i > 0 and cjk(s[i - 1])) or (i + 1 < len(s) and cjk(s[i + 1])))]


def fonts():
    m = ImageFont.truetype(MONO, PX)
    for i in range(6):
        f = ImageFont.truetype(CJK, PX, index=i)
        if "TC" in f.getname()[0]:
            return m, f, i
    return m, ImageFont.truetype(CJK, PX, index=CJK_TC), CJK_TC


def runs(s, scale, mono, cj, prop=False):
    """(char, font, advance, x) per char; prop=True sets everything in the CJK font (proportional reference)."""
    sc = set(gaps_idx(s)) if scale != 1.0 else set()
    x, out = 0.0, []
    for i, c in enumerate(s):
        f = cj if (prop or cjk(c)) else mono
        adv = f.getlength(c) * (scale if i in sc else 1.0)
        out.append((c, f, adv, x))
        x += adv
    return out, x


def ink(c, f, x):
    b = f.getbbox(c)
    return x + b[0], x + b[2]


def gaps(s, scale, mono, cj, prop=False):
    rs, _ = runs(s, scale, mono, cj, prop)
    out = []
    for i in gaps_idx(s):
        a, b = rs[i - 1], rs[i + 1]
        out.append(((s[i - 1] + "␣" + s[i + 1]), (ink(b[0], b[1], b[3])[0] - ink(a[0], a[1], a[3])[1]) / PX))
    return out


def draw(lines, path, mono, cj):
    H = 130
    img = Image.new("RGB", (1500, H * len(lines) + 20), (24, 26, 30))
    d = ImageDraw.Draw(img)
    for k, (label, s, scale, prop) in enumerate(lines):
        y = 10 + k * H
        d.text((10, y), label, fill=(150, 150, 150), font=ImageFont.truetype(MONO, 22))
        rs, _ = runs(s, scale, mono, cj, prop)
        for c, f, adv, x in rs:
            d.text((10 + x, y + 30), c, fill=(220, 220, 220), font=f)
    img.save(path)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "build/monogap")
    os.makedirs(out, exist_ok=True)
    src = open(os.path.join(ROOT, "app/src/main/java/com/lulabs/consolu/ui/glance/GlanceLogic.kt"), encoding="utf-8").read()
    want = "const val GAP_SCALE = %sf" % SCALE
    mono, cj, idx = fonts()
    print("mono", os.path.basename(MONO), "space adv %.3f em, digit %.3f em; CJK %s (ttc %d) space %.3f em"
          % (mono.getlength(" ") / PX, mono.getlength("2") / PX, cj.getname()[0], idx, cj.getlength(" ") / PX))
    print("GlanceLogic.kt has `%s`:" % want, want in src)
    zh = ["2 個失敗・磁碟 85%", "負載 0.42・記憶體 61%・磁碟 72%・運作 12 天", "磁碟 93% 滿・負載 1.50・記憶體 40%・運作 2 小時"]
    en = ["2 failed · disk 85%", "load 0.42 · mem 61% · disk 72% · up 12 d"]
    fails, rows = [], ["line\tpair\tvc82_em\tvc83_em\tproportional_em"]
    for s in zh:
        g82, g83, gp = gaps(s, 1.0, mono, cj), gaps(s, SCALE, mono, cj), gaps(s, 1.0, mono, cj, prop=True)
        for (p, a), (_, b), (_, c) in zip(g82, g83, gp):
            rows.append("%s\t%s\t%.3f\t%.3f\t%.3f" % (s, p, a, b, c))
            print("  %-34s %-6s vc82 %.3f em  1.2.36 %.3f em  proportional %.3f em" % (s, p, a, b, c))
            if abs(b - c) > 0.10: fails.append("G1 %s %s %.3f vs %.3f" % (s, p, b, c))
            if b <= 0: fails.append("G2 %s %s touches" % (s, p))
    for s in en:
        if gaps_idx(s): fails.append("G3 EN line has a scaled space: " + s)
    if want not in src: fails.append("SCALE in this tool != HostLine.GAP_SCALE in GlanceLogic.kt")
    open(os.path.join(out, "monogap.tsv"), "w", encoding="utf-8").write("\n".join(rows) + "\n")
    draw([("vc82: space = 1 mono cell", zh[0], 1.0, False), ("1.2.36: CJK-side space x%.1f" % SCALE, zh[0], SCALE, False),
          ("reference: proportional (Noto Sans CJK TC)", zh[0], 1.0, True),
          ("vc82", zh[1], 1.0, False), ("1.2.36", zh[1], SCALE, False), ("EN (unchanged)", en[1], 1.0, False)],
         os.path.join(out, "monogap_before_after.png"), mono, cj)
    print("png:", os.path.join(out, "monogap_before_after.png"))
    print("RESULT", "PASS" if not fails else "FAIL", len(fails), fails)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
