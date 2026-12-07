#!/usr/bin/env python3
"""Consolu editor: subset JetBrains Mono Regular (OFL-1.1, already shipped for the terminal) to a small woff2 for the
sealed editor page. Output is committed (editor-src/assets/jbm-subset.woff2) so the bundle build doesn't need fontTools.
Ligature features are dropped on purpose: config text must show exactly the characters in the file."""
import sys, hashlib
from fontTools import subset, version
src, dst = sys.argv[1], sys.argv[2]
ranges = [(0x20, 0x7E), (0xA0, 0x17F), (0x2010, 0x2027), (0x2030, 0x205E), (0x20AC, 0x20AC), (0x2190, 0x21FF),
          (0x2200, 0x22FF), (0x2500, 0x259F), (0x25A0, 0x25FF), (0x2713, 0x2717), (0xFFFD, 0xFFFD)]
unicodes = [u for a, b in ranges for u in range(a, b + 1)]
opts = subset.Options()
opts.flavor = "woff2"
opts.layout_features = ["kern"]
opts.name_IDs = ["*"]           # keep copyright / licence / font name records (OFL)
opts.name_languages = ["*"]
opts.notdef_outline = True
opts.hinting = False
opts.desubroutinize = True
font = subset.load_font(src, opts)
s = subset.Subsetter(opts)
s.populate(unicodes=unicodes)
s.subset(font)
font.flavor = "woff2"
subset.save_font(font, dst, opts)
data = open(dst, "rb").read()
print("fontTools", version, "glyphs", len(font.getGlyphOrder()), "bytes", len(data), "sha256", hashlib.sha256(data).hexdigest())
