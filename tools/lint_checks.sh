#!/usr/bin/env bash
# Consolu lint gate (lane kit10, 1.0): grep-level checks the a11y tree dumps can't show, reported per owner lane.
#   bash tools/lint_checks.sh [<tree root, default this repo>] [--all]
# Gating checks (any finding → exit 1):
#   L1 getItemId that indexes data (x[p], get(p), getItem(p)) without a bounds check (in 0 until / getOrNull / indices / size)
#   L2 ListView setSelection* / smoothScrollToPosition without a rows > 0 guard nearby (index 0 is reported "low")
#   L3 contentDescription / stateDescription built with a literal ", " "、" "，" join (use A11y.join / cl_a11y_join)
#   L4 clickable ImageView / ImageButton without a contentDescription
#   P-2 code-verified (BUILD_BRIEF P-2: the observe tree has no heading / action / live-region keys):
#     H  every kit section-title factory sets isAccessibilityHeading
#     A  the host-card swipe, the Sessions swipe and the workspace session chip strip register accessibility actions
# Report-only (listed, never fail the gate; owners triage):
#   L5 hardcoded user-visible text in setText / text = / contentDescription = / Ui.text(…, "…") / title("…")
#   R  live regions: sites per file vs the vc38 list (new sites = confirm "final result only"); ASSERTIVE anywhere = gating
# Owner = the build brief §6 path map. Prints `LINT PASS` / `LINT FAIL (<n> gating)`.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TREE="$ROOT"; ALL=0
for a in "$@"; do case "$a" in --all) ALL=1 ;; *) TREE="$(cd "$a" && pwd)" ;; esac; done
python3 - "$TREE" "$ALL" <<'PY'
import os, re, sys
tree, show_all = sys.argv[1], sys.argv[2] == "1"
SRC = os.path.join(tree, "app/src/main/java/com/lulabs/consolu")
CAP = None if show_all else 25

def owner(rel):
    r = rel
    if r.startswith(("ui/edit/", "core/edit/")) or r == "ui/workspace/WorkspaceNav.kt": return "ed10"
    if r.startswith(("ui/find/", "ui/git/", "ui/logs/", "core/ws/")): return "tools10"
    if r.startswith(("ui/files/", "core/sftp/")): return "files10"
    if r.startswith(("ui/hosts/", "ui/glance/", "ui/connect/", "ui/sessions/", "ui/workspace/", "service/",
                     "core/ssh/", "core/net/", "core/cf/")) or r == "ui/MainActivity.kt": return "home10"
    if r.startswith("term/"): return "term10"
    if r.startswith(("ui/settings/", "ui/vault/", "ui/keys/", "ui/snippets/", "ui/importer/", "ui/port/", "ui/lock/",
                     "data/", "core/keys/", "core/power/", "core/fwd/")): return "settings10"
    if r.startswith(("ui/kit/", "ui/common/", "core/model/")): return "kit10"
    return "FROZEN(C19)"

files = []
for dp, dn, fn in os.walk(SRC):
    for f in fn:
        if f.endswith(".kt"):
            p = os.path.join(dp, f); files.append((os.path.relpath(p, SRC), p))
files.sort()
code = {}
for rel, p in files:
    with open(p, encoding="utf-8", errors="replace") as fh:
        code[rel] = fh.read().split("\n")

def is_comment(line):
    s = line.strip()
    return s.startswith("//") or s.startswith("*") or s.startswith("/*")

def strip_trailing_comment(line):
    # drop a trailing // comment that isn't inside a string literal (approximate: even quote count before it)
    i = 0; q = False
    while i < len(line) - 1:
        c = line[i]
        if c == '"' and (i == 0 or line[i - 1] != "\\"): q = not q
        if not q and line[i:i + 2] == "//": return line[:i]
        i += 1
    return line

def block_after(lines, i, maxlines=40):
    """Text from line i to the brace that closes the first '{' at/after line i (or the line itself if none)."""
    out = []; depth = 0; opened = False
    for j in range(i, min(len(lines), i + maxlines)):
        l = strip_trailing_comment(lines[j]); out.append(l)
        for ch in l:
            if ch == "{": depth += 1; opened = True
            elif ch == "}": depth -= 1
        if opened and depth <= 0: break
        if not opened and j > i: break
    return "\n".join(out)

findings = {}   # check -> list of (owner, rel, line, note)
def add(check, rel, ln, note=""):
    findings.setdefault(check, []).append((owner(rel), rel, ln, note))

BOUNDS = re.compile(r"in 0 until|getOrNull|indices|\.size\b|coerceIn|< *count|>= *0 *&&|INVALID_ROW_ID")
# ---------------------------------------------------------------- L1
for rel, L in code.items():
    for i, l in enumerate(L):
        if "fun getItemId(" in l and not is_comment(l):
            body = block_after(L, i, 15) if "{" in l.split("getItemId(")[1] else l
            if re.search(r"\w\[\w+\]|\.get\(\w+\)|getItem\(\w+\)", body.split("getItemId(", 1)[1]):
                if not BOUNDS.search(body): add("L1", rel, i + 1, "indexes data without a bounds check")
# ---------------------------------------------------------------- L2
# The bug class (dev-emu-vc34 M1): setSelection* on an EMPTY list asks the adapter for row N's stable id; an adapter whose
# getItemId indexes data then throws. So: an unguarded call is HIGH (gating) when its index isn't the literal 0, or when the
# file's own adapter indexes data in getItemId without bounds (L1); an unguarded setSelection(0) against a position-id
# adapter is LOW (report only). Guards = a rows > 0 / size / isNotEmpty test, or an index found in the data (>= 0) within 12
# lines above. Triaged sites may carry `// lint-ok: <reason>` on the same line or the line above (listed, never gating).
GUARD = re.compile(r"size *> *0|count *> *0|isNotEmpty\(\)|isEmpty\(\)\) *return|rows *> *0|in 1 until|in 0 until|childCount *> *0|"
                   r"coerceIn\(0, *[\w.]+ *- *1\)|\.count *== *0\) *return|size *== *0\) *return|\w+ *>= *0\)|\w+ *< *0\) *\{?[^\n]*return")
SEL = re.compile(r"\b(\w+)\.(setSelection|setSelectionFromTop|smoothScrollToPosition)\(([^)]*)")
TEXTISH = re.compile(r"^(e|et|edit\w*|query|field\w*|input\w*|tv|text\w*|search\w*|super|Selection)$", re.I)
l1_files = {f[1] for f in findings.get("L1", [])}
for rel, L in code.items():
    for i, l in enumerate(L):
        if is_comment(l): continue
        for m in SEL.finditer(strip_trailing_comment(l)):
            recv, fn, arg = m.group(1), m.group(2), m.group(3).strip()
            if TEXTISH.match(recv) or "android.text" in l: continue
            k = i  # look back at most 12 lines, never past the enclosing `fun` (a guard in another function doesn't count)
            while k > max(0, i - 12) and not re.search(r"\bfun\b", L[k]): k -= 1
            ctx = "\n".join(L[k:i + 1])
            if GUARD.search(ctx): continue
            waived = "lint-ok:" in l or (i > 0 and "lint-ok:" in L[i - 1])
            low = arg.split(",")[0].strip() == "0" and rel not in l1_files
            sev = "waived" if waived else ("low" if low else "HIGH")
            add("L2" if sev == "HIGH" else "L2-report", rel, i + 1, f"{recv}.{fn}({arg}) — no rows > 0 guard [{sev}]")
# ---------------------------------------------------------------- L3
JOIN = re.compile(r'"[^"]*(?:, |、|，)[^"]*"|joinToString\("(?:, |、|，)"\)|\+ *"(?:, |、|，)" *\+')
for rel, L in code.items():
    for i, l in enumerate(L):
        if is_comment(l): continue
        c = strip_trailing_comment(l)
        if re.search(r"(contentDescription|stateDescription|accessibilityPaneTitle)\s*=", c) or re.search(r"setContentDescription\(", c):
            seg = re.split(r"(?:contentDescription|stateDescription|accessibilityPaneTitle)\s*=|setContentDescription\(", c, maxsplit=1)[1]
            # a literal separator inside a string template / concatenation / joinToString
            for m in JOIN.finditer(seg):
                s = m.group(0)
                if s.startswith('"') and "$" not in s and "+" not in seg and "joinToString" not in seg:
                    continue  # a whole literal sentence (L5 covers it), not a join
                add("L3", rel, i + 1, "literal join " + s[:40]); break
# ---------------------------------------------------------------- L4
IMG = re.compile(r"\b(?:val|var)\s+(\w+)\s*(?::\s*\w+)?\s*=\s*(ImageView|ImageButton)\(|\b(ImageView|ImageButton)\(\w+\)\.apply\s*\{")
for rel, L in code.items():
    text = "\n".join(L)
    for i, l in enumerate(L):
        if is_comment(l): continue
        m = IMG.search(l)
        if not m: continue
        blk = block_after(L, i, 30)
        name = m.group(1)
        clickable = re.search(r"setOnClickListener|isClickable\s*=\s*true|Ui\.clickable\(this", blk)
        labelled = re.search(r"contentDescription\s*=|setContentDescription|importantForAccessibility\s*=\s*View\.IMPORTANT_FOR_ACCESSIBILITY_NO", blk)
        if name:
            if re.search(rf"\b{name}\.(setOnClickListener|isClickable\s*=\s*true)|Ui\.clickable\({name}\b", text): clickable = True
            if re.search(rf"\b{name}\.contentDescription\s*=|\b{name}\.setContentDescription", text): labelled = True
        if clickable and not labelled: add("L4", rel, i + 1, f"clickable {m.group(2) or m.group(3)} without contentDescription")
# ---------------------------------------------------------------- L5 (report)
HARD = [re.compile(r'(?:\.text|\btext|contentDescription|tooltipText|hint|accessibilityPaneTitle)\s*=\s*"((?:[^"\\]|\\.)*)"'),
        re.compile(r'setText\("((?:[^"\\]|\\.)*)"'),
        re.compile(r'Ui\.(?:text|monoText)\(\s*\w+\s*,\s*"((?:[^"\\]|\\.)*)"'),
        re.compile(r'\.(?:title|message|action)\("((?:[^"\\]|\\.)*)"')]  # not .header(): HTTP header names
KEYCAPS = {"ctrl", "alt", "esc", "tab", "shift", "fn", "home", "end", "pgup", "pgdn", "del", "ins", "enter", "ssh", "sftp", "git",
           "ok", "id", "url", "utf-8", "lf", "crlf"}
def visible(s):
    t = re.sub(r"\$\{[^}]*\}|\$\w+|\\u[0-9a-fA-F]{4}|\\.", " ", s)
    if any("\u4e00" <= ch <= "\u9fff" for ch in t): return True
    words = re.findall(r"[A-Za-z]{2,}", t)
    if not words: return False
    if all(w.lower() in KEYCAPS or re.fullmatch(r"F\d+", w) for w in words): return False
    return True
for rel, L in code.items():
    for i, l in enumerate(L):
        if is_comment(l): continue
        c = strip_trailing_comment(l)
        if "Log." in c or "require(" in c or "error(" in c or "Exception(" in c: continue
        for rx in HARD:
            for m in rx.finditer(c):
                if visible(m.group(1)): add("L5", rel, i + 1, '"' + m.group(1)[:50] + '"')
# ---------------------------------------------------------------- P-2 H: heading factories
def has_after(rel, anchor, needle, window):
    L = code.get(rel)
    if L is None: return None
    for i, l in enumerate(L):
        if re.search(anchor, l):
            seg = "\n".join(L[i:i + window])
            return (i + 1, needle in seg)
    return None
HEADS = [("ui/kit/Controls.kt", r"fun section\(", 4, "Controls.section"),
         ("ui/kit/Fields.kt", r"fun groupLabel\(", 3, "groupLabel"),
         ("ui/kit/Stage.kt", r"fun header\(", 8, "Sheet.header title"),
         ("ui/kit/Stage.kt", r"class CDialog\(", 40, "CDialog title"),
         ("ui/kit/Nav.kt", r"class EmptyState\(", 4, "EmptyState title")]
hres = []
for rel, anchor, win, label in HEADS:
    r = has_after(rel, anchor, "isAccessibilityHeading = true", win)
    if r is None: hres.append((label, rel, 0, "MISSING factory")); add("H", rel, 0, f"{label}: factory not found")
    else:
        hres.append((label, rel, r[0], "ok" if r[1] else "NO HEADING"))
        if not r[1]: add("H", rel, r[0], f"{label}: no isAccessibilityHeading")
# AppBar / BigHeader titles (Nav.kt): every titleV in Nav.kt is a heading
navL = code.get("ui/kit/Nav.kt", [])
tv = [i + 1 for i, l in enumerate(navL) if re.search(r"\bval\s+titleV\b[^=]*=\s*Ui\.text\(", l)]
th = [i + 1 for i, l in enumerate(navL) if "titleV" in l and "isAccessibilityHeading = true" in l
      or re.search(r"\bval\s+titleV\b.*isAccessibilityHeading = true", l)]
th = sorted(set(th))
hres.append(("Nav.kt titleV (AppBar / BigHeader / EmptyState)", "ui/kit/Nav.kt", 0, f"{len(th)} heading sets for {len(tv)} titleV builders (lines {', '.join(map(str, th))})"))
if len(th) < len(tv): add("H", "ui/kit/Nav.kt", 0, f"{len(tv)} titleV builders, {len(th)} heading sets")
# ---------------------------------------------------------------- P-2 A: swipe / chip-strip actions
def fn_has(rel, fn_rx, needle, window=60):
    L = code.get(rel)
    if L is None: return None
    for i, l in enumerate(L):
        if re.search(fn_rx, l):
            seg = "\n".join(L[i:i + window])
            j = next((k for k in range(i, min(len(L), i + window)) if needle in L[k]), None)
            return (i + 1, j + 1 if j is not None else None)
    return None
ACTS = [("host-card swipe", "ui/hosts/HostsTab.kt", r"SwipeRow\(", "Ui.a11yActions(", 120),
        ("Sessions swipe", "ui/sessions/SessionsTab.kt", r"SwipeRow\(", "Ui.a11yActions(", 120),
        ("workspace session chip strip", "ui/workspace/WorkspaceActivity.kt", r"private fun chip\(", "Ui.a11yActions(", 40)]
ares = []
for label, rel, rx, needle, win in ACTS:
    r = fn_has(rel, rx, needle, win)
    if r is None:
        # SwipeRow may be built before / after the actions: accept a11yActions anywhere in the file next to SwipeRow use
        L = code.get(rel, [])
        sw = [i + 1 for i, l in enumerate(L) if "SwipeRow(" in l]; ac = [i + 1 for i, l in enumerate(L) if needle in l]
        if sw and ac: ares.append((label, rel, f"ok (SwipeRow :{sw[0]}, a11yActions :{ac[0]})"))
        else: ares.append((label, rel, "MISSING")); add("A", rel, 0, f"{label}: no accessibility actions")
    elif r[1] is None:
        L = code.get(rel, []); ac = [i + 1 for i, l in enumerate(L) if needle in l]
        if ac: ares.append((label, rel, f"ok (builder :{r[0]}, a11yActions :{ac[0]})"))
        else: ares.append((label, rel, "MISSING")); add("A", rel, r[0], f"{label}: no accessibility actions")
    else: ares.append((label, rel, f"ok (builder :{r[0]}, a11yActions :{r[1]})"))
# ---------------------------------------------------------------- R: live regions
VC38_LIVE = {  # file -> live-region sites at vc38; a higher count = new site(s) to confirm
"ui/connect/ConnectFlow.kt": 1, "ui/edit/EditorActivity.kt": 3, "ui/edit/EditorFind.kt": 1, "ui/edit/recent/RecentSheet.kt": 1,
"ui/edit/save/BackupsSheet.kt": 1, "ui/edit/save/SaveSheet.kt": 3, "ui/files/FilesActivity.kt": 5, "ui/files/TransfersSheet.kt": 1,
"ui/find/FindActivity.kt": 1, "ui/git/GitActivity.kt": 3, "ui/glance/GlanceActivity.kt": 1, "ui/hosts/HostEditActivity.kt": 1,
"ui/hosts/HostEditPower.kt": 2, "ui/hosts/HostsTab.kt": 1, "ui/importer/ImportFlow.kt": 2, "ui/importer/ImportPreview.kt": 1,
"ui/keys/KeySheets.kt": 2, "ui/kit/Fields.kt": 1, "ui/kit/Stage.kt": 1, "ui/lock/LockActivity.kt": 1, "ui/logs/LogActivity.kt": 1,
"ui/settings/BackupSheets.kt": 1, "ui/settings/SelfTestSheet.kt": 1, "ui/snippets/SnippetEditor.kt": 1,
"ui/snippets/SnippetSheets.kt": 2, "ui/workspace/ForwardsSheet.kt": 2, "ui/workspace/WorkspaceActivity.kt": 4,
}  # 45 sites in 27 files, counted on this tree at vc38 (comments excluded)
live = {}; assertive = []
for rel, L in code.items():
    for i, l in enumerate(L):
        if is_comment(l): continue
        if re.search(r"accessibilityLiveRegion\s*=|setAccessibilityLiveRegion\(", l):
            live.setdefault(rel, []).append(i + 1)
            if "ASSERTIVE" in l: assertive.append((rel, i + 1))
for rel, ass in assertive: add("R-assertive", rel, ass, "ASSERTIVE live region")
newsites = []
for rel, lines in sorted(live.items()):
    allowed = VC38_LIVE.get(rel, 0)
    if len(lines) > allowed: newsites.append((rel, len(lines), allowed, lines))
# ---------------------------------------------------------------- print
GATING = ["L1", "L2", "L3", "L4", "H", "A", "R-assertive"]
TITLES = {"L1": "getItemId indexes data without a bounds check", "L2": "setSelection* without a rows > 0 guard",
          "L3": "literal a11y join (use A11y.join / cl_a11y_join)", "L4": "clickable image without contentDescription",
          "H": "section-title factory without isAccessibilityHeading", "A": "swipe / chip strip without accessibility actions",
          "R-assertive": "ASSERTIVE live region", "L5": "hardcoded user-visible text (report)",
          "L2-report": "setSelection* unguarded, LOW (index 0, position-id adapter) or waived (report)"}
print(f"== lint_checks on {tree} ({len(files)} .kt files under app/src/main/java)")
ng = 0
for k in GATING + ["L2-report", "L5"]:
    lst = findings.get(k, [])
    if k in GATING: ng += len(lst)
    per = {}
    for o, rel, ln, note in lst: per[o] = per.get(o, 0) + 1
    print(f"{k:12s} {len(lst):4d}  {TITLES[k]}" + ("  by owner: " + ", ".join(f"{o} {n}" for o, n in sorted(per.items())) if per else ""))
    for o, rel, ln, note in lst[:CAP]:
        print(f"    {o:11s} {rel}:{ln}  {note}")
    if CAP is not None and len(lst) > CAP: print(f"    … {len(lst) - CAP} more (--all)")
print("P-2 code-verified — headings:")
for label, rel, ln, st in hres: print(f"    {label}: {rel}{':' + str(ln) if ln else ''} {st}")  # kit10b: no ':0' for file-wide rows
print("P-2 code-verified — accessibility actions:")
for label, rel, st in ares: print(f"    {label}: {rel} {st}")
print(f"P-2 code-verified — live regions: {sum(len(v) for v in live.values())} sites in {len(live)} files; ASSERTIVE {len(assertive)}; "
      f"files above the vc38 count: {len(newsites)}")
for rel, n, allowed, lines in newsites:
    print(f"    {owner(rel):11s} {rel}: {n} sites (vc38 {allowed}) lines {lines} — confirm each announces a final result only")
print("LINT PASS" if ng == 0 else f"LINT FAIL ({ng} gating)")
sys.exit(0 if ng == 0 else 1)
PY
