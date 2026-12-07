#!/usr/bin/env bash
# Consolu lane term — check that every resource name com.lulabs.consolu.term looks up by name exists, that the
# EN and zh-TW term strings match (same names, same format args) and that lane term's res files compile with aapt2.
#   tools/term_res_check.sh      (exit 0 = all OK; prints counts)
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
RES="$ROOT/app/src/main/res"
SRC="$ROOT/app/src/main/java/com/lulabs/consolu/term"
python3 - "$RES" "$SRC" <<'PY'
import os, re, sys, glob
res, src = sys.argv[1], sys.argv[2]
code = ""
for p in sorted(glob.glob(os.path.join(src, "**", "*.java"), recursive=True)):
    code += open(p, encoding="utf-8").read()
names = set(re.findall(r'"((?:term|cl_ws|ic_cl|jetbrains)_[a-z0-9_]+)"', code))
def values(kind, folder="values"):
    out = {}
    for p in glob.glob(os.path.join(res, folder, "*.xml")):
        t = open(p, encoding="utf-8").read()
        for m in re.finditer(r'<%s name="([a-z0-9_]+)"[^>]*>(.*?)</%s>' % (kind, kind), t, re.S):
            out[m.group(1)] = m.group(2)
    return out
strings, colors = values("string"), values("color")
zh = values("string", "values-zh-rTW")
drawables = {os.path.splitext(f)[0] for f in os.listdir(os.path.join(res, "drawable"))}
fonts = {os.path.splitext(f)[0] for f in os.listdir(os.path.join(res, "font"))}
missing, ok = [], 0
for n in sorted(names):
    if n.startswith("ic_cl"):
        found = n in drawables
    elif n.startswith("jetbrains"):
        found = n in fonts
    else:
        found = n in strings or n in colors
    if found:
        ok += 1
    else:
        missing.append(n)
# EN/zh-TW parity for term_* strings
fmt = re.compile(r'%\d+\$[sd]')
parity = []
en_term = {k: v for k, v in strings.items() if k.startswith("term_")}
zh_term = {k: v for k, v in zh.items() if k.startswith("term_")}
for k in sorted(set(en_term) | set(zh_term)):
    if k not in zh_term or k not in en_term:
        parity.append(k + " (missing in " + ("zh-TW" if k not in zh_term else "EN") + ")")
    elif sorted(fmt.findall(en_term[k])) != sorted(fmt.findall(zh_term[k])):
        parity.append(k + " (format args differ)")
print("names looked up by term code: %d, found: %d, missing: %d %s" % (len(names), ok, len(missing), missing))
print("term strings EN %d / zh-TW %d, parity problems: %d %s" % (len(en_term), len(zh_term), len(parity), parity))
sys.exit(1 if missing or parity else 0)
PY
TMP=$(mktemp -d /tmp/term-res-XXXXXX)
trap 'rm -rf "$TMP"' EXIT
N=0
for f in "$RES"/values*/term_*.xml; do
  "$BT/aapt2" compile -o "$TMP" "$f"
  N=$((N + 1))
done
echo "aapt2 compile: $N term_*.xml files OK"
