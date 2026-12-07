#!/usr/bin/env python3
"""Consolu 1.2.28 scope 4 (C63-B): host-name characters the workspace title shows, vc74 (1.2.27: BarTitleFit floor 15/17)
vs vc75 (1.2.28: floor 14/17), same bar (Files, Disconnect, more), same 64 cells as tools/fix90_barfit.py (360 / 411 dp x
Text size 1.0x / 1.3x / 2.0x linear / 2.0x AOSP, EN + zh-TW names). Font metrics (PIL, Noto; tools/fix89_barfit.py's
model), not a device. Both models = fix90_barfit.vc74 with only MIN_SCALE changed (shrink, then a MIDDLE cut).
Gates (exit 1): G1 in EVERY cell vc75 shows >= the characters vc74 showed; G2 the number of cut titles doesn't rise.
Usage: python3 tools/fix91_barfit.py
"""
import os
import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fix89_barfit import width, col, SCALES, TITLES, LONG_TITLES, PILL_DP  # noqa: E402
from fix90_barfit import mid_shown, FIT_MARGIN, K  # noqa: E402

MIN74 = 15.0 / 17.0
MIN75 = 14.0 / 17.0  # BarTitleFit.MIN_SCALE (1.2.28)


def fit(s, px, room, floor):
    w = width(s, px, True)
    sc = 1.0 if (room <= 0 or w <= room) else max(floor, room / w * FIT_MARGIN)
    n, head, tail = mid_shown(s, px * sc, room)
    return n, tail, sc


def main():
    fails, rows = [], []
    print("# host characters shown in the title (k=3 actions): vc74 (floor 15/17) -> vc75 (floor 14/17)  [scale used]")
    for w in (360, 411):
        room = col(w, K) - PILL_DP
        print(f"\n## W={w} dp: title column {col(w, K)} dp, room {room} dp")
        for sname, f in SCALES:
            px = f(17.0)
            cells = []
            for group in (TITLES, LONG_TITLES):
                for lang, ts in group.items():
                    for t in ts:
                        a, _, sa = fit(t, px, room, MIN74)
                        b, tail, sb = fit(t, px, room, MIN75)
                        endk = b == len(t) or tail >= min(3, len(t))
                        cells.append(f"{t!r} [{lang}] {a}->{b}/{len(t)} (x{sa:.3f}->x{sb:.3f}{'' if b == len(t) else ', end ' + ('kept' if endk else 'cut')})")
                        rows.append((w, sname, t, a, b, len(t), endk))
                        if b < a:
                            fails.append(f"G1 {t!r} W={w} {sname}: vc75 {b} < vc74 {a}")
            print(f"  {sname:9}: " + "; ".join(cells))
    cut74 = sum(1 for r in rows if r[3] < r[5])
    cut75 = sum(1 for r in rows if r[4] < r[5])
    gained = sum(r[4] - r[3] for r in rows)
    endkept = sum(1 for r in rows if r[4] < r[5] and r[6])
    if cut75 > cut74:
        fails.append(f"G2 cut titles rose {cut74} -> {cut75}")
    c13 = [(r[2], r[3], r[4], r[5]) for r in rows if r[0] == 360 and r[1].strip() == "1.3x" and 13 <= r[5] <= 15]
    print(f"\n360 dp x 1.3x, 13-15-character names: " + "; ".join(f"{t!r} {a}->{b}/{n}" for t, a, b, n in c13))
    print(f"SUMMARY: {len(rows)} cells; titles cut vc74 {cut74} -> vc75 {cut75}; characters gained {gained}; cut titles keeping their last 3 characters (vc75) {endkept}/{cut75}")
    for x in fails:
        print("FAIL", x)
    print(f"FIX91 BARFIT: {'ok' if not fails else 'FAIL'} (G1 {len(rows) - sum(1 for x in fails if x.startswith('G1'))}/{len(rows)} cells vc75 >= vc74; G2 cut {cut74} -> {cut75})")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
