#!/usr/bin/env python3
"""Consolu RC gate: EN = zh-TW string parity (lane kit10, 1.0; folded from C14's QA checks).

Counts the translatable <string> / <plurals> / <string-array> names in res/values/*.xml and res/values-zh-rTW/*.xml, lists
names found on one side only, and compares format specifiers (%s %d %1$s %2$d …, as an order-insensitive multiset) per
name. Plurals are compared by their `other` item (zh-TW has only quantity="other"); an EN plural without an `other` item
is an error. String arrays must have the same item count on both sides.

  python3 tools/parity_check.py [--res app/src/main/res] [--all]
Prints one summary line `parity EN <n> zh-TW <n> (string a/b, plurals c/d, array e/f) only_en .. only_zh .. fmt_mismatch ..
plural_no_other .. array_len ..` then up to 20 offenders per class (--all: every one). Exit 0 = parity, 1 = mismatch,
2 = a resource file didn't parse.
"""
import argparse, glob, os, re, sys, xml.etree.ElementTree as ET
from collections import Counter

FMT = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc%]")  # same pattern as parity32 (comparable counts)


def text_of(el):
    return "".join(el.itertext())


def load(res, d):
    out, kinds, no_other, arrays = {}, Counter(), [], {}
    files = sorted(glob.glob(os.path.join(res, d, "*.xml")))
    for f in files:
        try:
            root = ET.parse(f).getroot()
        except ET.ParseError as e:
            print("PARSE ERROR", f, e)
            sys.exit(2)
        for el in root:
            if el.tag not in ("string", "plurals", "string-array"):
                continue
            if el.get("translatable") == "false":
                continue
            name = el.get("name")
            if el.tag == "plurals":
                other = [i for i in el if i.get("quantity") == "other"]
                if not other:
                    no_other.append(f"{d}:{name}")
                text = text_of(other[0]) if other else ""
            elif el.tag == "string-array":
                items = [i for i in el if i.tag == "item"]
                arrays[name] = len(items)
                text = "\u0001".join(text_of(i) for i in items)
            else:
                text = text_of(el)
            key = f"{el.tag}:{name}"
            out[key] = Counter(m for m in FMT.findall(text) if m != "%%")
            kinds[el.tag] += 1
    return out, kinds, no_other, arrays, len(files)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--res", default="app/src/main/res")
    ap.add_argument("--all", action="store_true")
    a = ap.parse_args()
    en, ke, ne, ae, fe = load(a.res, "values")
    zh, kz, nz, az, fz = load(a.res, "values-zh-rTW")
    only_en = sorted(set(en) - set(zh))
    only_zh = sorted(set(zh) - set(en))
    fmt = sorted(k for k in set(en) & set(zh) if en[k] != zh[k])
    no_other = ne + nz
    alen = sorted(n for n in set(ae) & set(az) if ae[n] != az[n])
    print(f"parity EN {len(en)} zh-TW {len(zh)} (string {ke['string']}/{kz['string']}, plurals {ke['plurals']}/{kz['plurals']}, "
          f"array {ke['string-array']}/{kz['string-array']}; files {fe}/{fz}) only_en {len(only_en)} only_zh {len(only_zh)} "
          f"fmt_mismatch {len(fmt)} plural_no_other {len(no_other)} array_len {len(alen)}")
    cap = None if a.all else 20
    for k in only_en[:cap]:
        print("  only EN:", k)
    for k in only_zh[:cap]:
        print("  only zh:", k)
    for k in fmt[:cap]:
        print("  fmt:", k, dict(en[k]), dict(zh[k]))
    for k in no_other[:cap]:
        print("  plural without other:", k)
    for n in alen[:cap]:
        print(f"  array length: {n} EN {ae[n]} zh {az[n]}")
    bad = only_en or only_zh or fmt or no_other or alen
    print("PARITY", "FAIL" if bad else "OK")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
