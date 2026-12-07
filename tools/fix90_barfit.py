#!/usr/bin/env python3
"""Consolu 1.2.27 fix90 item 1d (C62-B): host-name characters the workspace title shows, vc73 (1.2.26: 17 sp, end
ellipsis) vs vc74 (1.2.27: BarTitleFit — shrink to at most 15/17 of the size, then a MIDDLE cut), with 1.2.26's three bar
actions (Files, Disconnect, more), at 360 / 411 dp x Text size 1.0x / 1.3x / 2.0x (linear and AOSP's non-linear table),
for EN and zh-TW host names; plus the sub-line (EN / zh UI), which 1.2.27 doesn't change (fitSubLine: the timing drops
first, then the user name). Font metrics (PIL, Noto; tools/fix89_barfit.py's model and helpers), not a device.

Model (from source): title column = W - 8 - 48 - 8 - 48*3 dp (ui/kit/Nav.kt AppBar, Controls.iconButton); room for the
text = column - 12 dp (host colour pill 4 dp + 8 dp gap; WorkspaceActivity.fitTitle subtracts the TextView's compound
padding). vc74: scale = BarTitleFit.scale(width, room) = 1 if it fits, else max(15/17, room/width x 0.98 FIT_MARGIN); a title still too wide
at that size is cut by TextUtils.ellipsize(MIDDLE) — modelled as the most characters k = head + tail (head = ceil(k/2) or
floor) with head + "…" + tail <= room.
Gate (exit 1): G1 in EVERY cell (width x scale x title), vc74 shows >= the host characters vc73 showed.
Reported: each cell's characters (vc73 -> vc74), whether vc74 shows the name's last 3 characters (where host names
usually differ: -4b, -01 / -02, -primary / -replica) and the size used.
Usage: python3 tools/fix90_barfit.py
"""
import os
import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fix89_barfit import width, col, SCALES, TITLES, LONG_TITLES, SUBS, PILL_DP  # noqa: E402

MIN_SCALE = 15.0 / 17.0
FIT_MARGIN = 0.98  # BarTitleFit.FIT_MARGIN
K = 3  # 1.2.26 / 1.2.27 bar: Files, Disconnect, more


def end_shown(s, px, room):
    if width(s, px, True) <= room:
        return len(s)
    ell = width("\u2026", px, True)
    n = 0
    while n < len(s) and width(s[:n + 1], px, True) + ell <= room:
        n += 1
    return n


def mid_shown(s, px, room):
    """(characters shown, head, tail) with a middle ellipsis (all of them when it fits)."""
    if width(s, px, True) <= room:
        return len(s), len(s), 0
    ell = width("\u2026", px, True)
    best = (0, 0, 0)
    for k in range(len(s) - 1, 0, -1):
        for head in sorted({(k + 1) // 2, k // 2}, reverse=True):
            tail = k - head
            if width(s[:head], px, True) + ell + width(s[len(s) - tail:] if tail else "", px, True) <= room:
                return k, head, tail
    return best


def vc74(s, px, room):
    w = width(s, px, True)
    sc = 1.0 if (room <= 0 or w <= room) else max(MIN_SCALE, room / w * FIT_MARGIN)
    n, head, tail = mid_shown(s, px * sc, room)
    return n, head, tail, sc


def main():
    fails = []
    print("# host characters shown in the title (k=3 actions): vc73 end-cut -> vc74 shrink + middle-cut  [size used; end kept?]")
    rows = []
    for w in (360, 411):
        room = col(w, K) - PILL_DP
        print(f"\n## W={w} dp: title column {col(w, K)} dp, room {room} dp")
        for sname, f in SCALES:
            px = f(17.0)
            cells = []
            for group in (TITLES, LONG_TITLES):
                for lang, ts in group.items():
                    for t in ts:
                        a = end_shown(t, px, room)
                        b, head, tail, sc = vc74(t, px, room)
                        endk = tail >= min(3, len(t)) or b == len(t)
                        cells.append(f"{t!r} [{lang}] {a}->{b}/{len(t)} (x{sc:.3f}{'' if b == len(t) else ', end ' + ('kept' if endk else 'cut')})")
                        rows.append((w, sname, t, lang, a, b, len(t), sc, endk))
                        if b < a:
                            fails.append(f"G1 {t!r} W={w} {sname}: vc74 {b} < vc73 {a}")
            print(f"  {sname:9}: " + "; ".join(cells))
    print("\n# sub-line (12.5 sp / 400, one line; unchanged in 1.2.27): width needed vs column")
    for w in (360, 411):
        for sname, f in SCALES:
            px = f(12.5)
            parts = []
            for lang, s in SUBS.items():
                need = width(s, px, False)
                parts.append(f"{lang} need {need:.1f} dp of {col(w, K)}: {'fits' if need <= col(w, K) else 'timing drops first, then the user name'}")
            print(f"  W={w} {sname:9}: " + " | ".join(parts))
    cut73 = sum(1 for r in rows if r[4] < r[6])
    cut74 = sum(1 for r in rows if r[5] < r[6])
    gained = sum(r[5] - r[4] for r in rows)
    endkept = sum(1 for r in rows if r[5] < r[6] and r[8])
    print(f"\nSUMMARY: {len(rows)} cells; titles cut vc73 {cut73} -> vc74 {cut74}; characters gained {gained}; cut titles that keep their last 3 characters (vc74) {endkept}/{cut74} (vc73: 0, end-cut)")
    for x in fails:
        print("FAIL", x)
    print(f"FIX90 BARFIT: G1 {'ok' if not fails else 'FAIL'} ({len(rows) - len(fails)}/{len(rows)} cells vc74 >= vc73)")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
