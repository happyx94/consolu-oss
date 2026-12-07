#!/usr/bin/env python3
"""Consolu 1.2.10 fix66 (C43-B, rev-vc56b NIT-5): line counts of the new / longer hidden-mark lines at Largest (2.0x),
measured with font metrics (PIL), not on a device.

Model (all from source):
  * Text size: Largest = 2.0x (TextSizePrefs.LARGEST). Android 14+ scales non-linearly (AOSP FontScaleConverter table
    for 2.0: 12sp->24dp, 14sp->26dp, 18->30); pre-14 is linear. Both are measured; linear is the larger (worst) case.
  * Faces: Typeface.DEFAULT -> measured with Noto Sans (Latin; Roboto/SamsungOne are a little narrower, so this
    over-counts slightly) and Noto Sans CJK TC (zh). Bold for BUTTON_SM.
  * Widths (dp): screen W in {360, 411 (test phone 1080 px / 2.625)}.
      editor User error + inline button: FieldGroup.lpCard 12+12, FieldRow pad 16+12  -> W-52
      ask-user sheet error: same FieldRow in a card                                  -> W-52
      Quick Connect hint (qcHint): margins 30+24                                        -> W-54
      restore result note row: margins 24+24, icon 18 + 10                             -> W-76
  * Wrapping: greedy by words (EN) / by characters with no line starting on 、，。」） (zh) - close to Android's
    simple break strategy; Android's default (high quality) can only use as many or one more line.
  * Clipping: none of these TextViews has maxLines/ellipsize or a fixed height (Ui.text, FieldRow.errorV, qcHint,
    BackupSheets note rows, Controls.textButton minHeight only), so every line is shown; the check below reports lines.
  * rev-vc57 (C43-C): the inline button has no -12 dp margin any more; its padding is 0 start / 12 end, so its text gets
    W-52-12 (same width as before). The restore note gains the named one-host form (sample names of 23 and 40 chars,
    the name breaks only at its own '-' / spaces here; Android may break a long name anywhere) and the new plural text.
    The last line names the tightest fit (least spare dp) over every case.
Usage: python3 tools/fix66_hugetext.py  (prints a table; exit 0)
"""
import re, sys, os
from PIL import ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
LAT = "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"
LATB = "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"
CJK = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
CJKB = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
TC_INDEX = 3  # Noto Sans CJK TC inside the .ttc (JP, KR, SC, TC, HK)

NONLIN_2X = [(8, 16), (10, 20), (12, 24), (14, 26), (18, 30), (20, 34), (24, 36), (30, 38), (100, 100)]

def nonlin(sp):
    for (a, x), (b, y) in zip(NONLIN_2X, NONLIN_2X[1:]):
        if a <= sp <= b: return x + (y - x) * (sp - a) / (b - a)
    return sp * 2

def string(lang_dir, name):
    for f in sorted(os.listdir(os.path.join(RES, lang_dir))):
        if not f.endswith(".xml"): continue
        t = open(os.path.join(RES, lang_dir, f), encoding="utf-8").read()
        m = re.search(r'<string name="%s"[^>]*>(.*?)</string>' % re.escape(name), t, re.S)
        if m: return m.group(1)
    raise KeyError(name)

def plural(lang_dir, name, q):
    t = open(os.path.join(RES, lang_dir, "fx66_strings.xml"), encoding="utf-8").read()
    m = re.search(r'<plurals name="%s">(.*?)</plurals>' % name, t, re.S)
    return re.search(r'<item quantity="%s">(.*?)</item>' % q, m.group(1), re.S).group(1)

def core_msg():
    t = open(os.path.join(ROOT, "app/src/main/java/com/lulabs/consolu/core/model/QuickConnect.kt"), encoding="utf-8").read()
    m = re.search(r'USER_HIDDEN_MARK\("((?:[^"\\]|\\.)*)",\s*"((?:[^"\\]|\\.)*)"', t, re.S)
    return m.group(1), m.group(2)

class Measurer:
    def __init__(self, px, bold):
        self.lat = ImageFont.truetype(LATB if bold else LAT, size=px)
        self.cjk = ImageFont.truetype(CJKB if bold else CJK, size=px, index=TC_INDEX)
    def w(self, s):
        tot = 0.0
        for ch in s:
            f = self.cjk if ord(ch) >= 0x2E80 or ch in "「」，。、：；（）！？—" and ord(ch) > 0x2000 else self.lat
            tot += f.getlength(ch)
        return tot

NO_START = set("、，。」）：；！？")

def wrap(text, width, m, zh):
    if zh:
        lines, cur = [], ""
        for ch in text:
            if cur and m.w(cur + ch) > width:
                if ch in NO_START and len(cur) > 1:  # no line starts on closing punctuation: carry the last char down
                    lines.append(cur[:-1]); cur = cur[-1] + ch
                else:
                    lines.append(cur); cur = ch
            else: cur += ch
        if cur: lines.append(cur)
        return lines
    # rev-vc57: a word may also break after '-' (Android's line breaker does); a word still wider than the line is broken
    # by characters, as a TextView does for an unbreakable word (counted in BROKEN_WORDS, never clipped).
    words, lines, cur = [], [], ""
    for sp in text.split(" "):
        parts = re.findall(r"[^-]*-|[^-]+", sp)
        for j, p in enumerate(parts): words.append((p, j == 0))
    for wd, new_word in words:
        sep = " " if new_word else ""
        t = (cur + sep + wd) if cur else wd
        if cur and m.w(t) > width: lines.append(cur); cur = wd
        else: cur = t
        while m.w(cur) > width:  # unbreakable: character break
            BROKEN_WORDS.append(wd)
            k = len(cur)
            while k > 1 and m.w(cur[:k]) > width: k -= 1
            lines.append(cur[:k]); cur = cur[k:]
    if cur: lines.append(cur)
    return lines

BROKEN_WORDS = []

def main():
    en_err = string("values", "fx65_user_marks_error"); zh_err = string("values-zh-rTW", "fx65_user_marks_error")
    en_btn = string("values", "fx64_user_marks_remove"); zh_btn = string("values-zh-rTW", "fx64_user_marks_remove")
    core_en, core_zh = core_msg()
    items = [
        ("editor line EN", en_err, False, 12.5, False, 52),
        ("editor line zh", zh_err, True, 12.5, False, 52),
        ("inline button EN", en_btn, False, 13.0, True, 52 + 12),   # rev-vc57: no margin, button pad 0 start + 12 end
        ("inline button zh", zh_btn, True, 13.0, True, 52 + 12),
        ("core msg EN (ask-user sheet)", core_en, False, 12.5, False, 52),
        ("core msg zh (ask-user sheet)", core_zh, True, 12.5, False, 52),
        ("core msg EN (Quick Connect)", core_en, False, 12.5, False, 54),
        ("core msg zh (Quick Connect)", core_zh, True, 12.5, False, 54),
        ("restore note EN one", plural("values", "fx66_imp_hidden_marks", "one").replace("%d", "1"), False, 13.5, False, 76),
        ("restore note EN other", plural("values", "fx66_imp_hidden_marks", "other").replace("%d", "12"), False, 13.5, False, 76),
        ("restore note zh", plural("values-zh-rTW", "fx66_imp_hidden_marks", "other").replace("%d", "12"), True, 13.5, False, 76),
    ]
    en_named = string("values", "fx66_imp_hidden_mark_named"); zh_named = string("values-zh-rTW", "fx66_imp_hidden_mark_named")
    for nm in ("build-runner-staging-02", "office nas backup target (second floor)"):
        items.append(("restore named EN %dch" % len(nm), en_named.replace("%1$s", nm), False, 13.5, False, 76))
        items.append(("restore named zh %dch" % len(nm), zh_named.replace("%1$s", nm), True, 13.5, False, 76))
    print("fix66 hugeText (Largest 2.0x) line counts — font-metric model, not a device")
    print("%-30s %5s %4s %-9s %6s %5s %s" % ("item", "chars", "W", "scale", "px/dp", "lines", "longest line (dp / avail)"))
    worst = 0
    tight = None
    for name, text, zh, sp, bold, pad in items:
        for W in (360, 411):
            for mode, size in (("linear", sp * 2), ("android14", nonlin(sp))):
                m = Measurer(size * 4, bold)  # measure at 4 px per dp for precision, divide back
                avail = (W - pad) * 4
                ls = wrap(text, avail, m, zh)
                longest = max(m.w(l) for l in ls) / 4
                over = longest > (W - pad) + 0.01
                worst = max(worst, len(ls))
                spare = (W - pad) - longest
                if tight is None or spare < tight[0]: tight = (spare, name, W, mode, longest, W - pad)
                print("%-30s %5d %4d %-9s %6.1f %5d %.0f / %d%s" % (name, len(text), W, mode, size, len(ls), longest, W - pad,
                      "  OVERFLOW(one word wider than the line)" if over else ""))
    print("max lines:", worst, "| clipping: none possible (no maxLines / ellipsize / fixed height on these views, by code)")
    print("character-broken words (an unbreakable word wider than the line; Android breaks it, nothing clipped): %d" % len(BROKEN_WORDS))
    print("tightest fit: %s at %d dp %s: longest line %.0f of %d dp (%.1f dp spare)" % (tight[1], tight[2], tight[3], tight[4], tight[5], tight[0]))

if __name__ == "__main__":
    main()
