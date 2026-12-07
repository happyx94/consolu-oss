#!/usr/bin/env python3
"""RC3-14 compile-level check (lane fix4-flow; updated by lane fix4-rf for F4-SHOULD-2 / F4-NIT-12): no text field in
Consolu can be offered to Autofill / a password manager, and every secret entry uses the one MaskedInput recipe, which is
a real TEXT_PASSWORD input type again (the RC3 VISIBLE_PASSWORD recipe stays only as a documented, unused fallback).

usage: tools/autofill_input_check.py <ui classes dir> [<project root>]
  (same file as build-manual/fix4-flow-check/autofill_input_check.py; the tools/ copy is canonical)
  <ui classes dir>  the UI compile's class output (e.g. <remote build host run>/collected/build-manual/fix4-rf-check/ui/classes)
  <project root>    defaults to <checkout>

Checks (each prints PASS/FAIL with the measured value; exit 1 on any FAIL):
  S1  source: exactly one TYPE_TEXT_VARIATION_PASSWORD in app/src/main/java, inside ui/kit/Fields.kt `object MaskedInput`
      (its INPUT_TYPE); no WEB_PASSWORD / NUMBER_PASSWORD variation anywhere
  S2  source: no direct EditText(...) construction except NoAutofillEditText's own superclass call
  S3  source: every FieldRow(...).password() call site count (informational) and MaskedInput.apply in password()
  B1  bytecode: MaskedInput.INPUT_TYPE = class TEXT, variation PASSWORD (0x80), NO_SUGGESTIONS set, not multi-line
      (= 524417 / 0x80081); INPUT_TYPE_FALLBACK_VISIBLE = class TEXT, variation VISIBLE_PASSWORD, NO_SUGGESTIONS (0x80091)
  B2  bytecode: MaskedInput.IME_FLAGS has IME_FLAG_NO_PERSONALIZED_LEARNING
  B3  bytecode: NoAutofillEditText.getAutofillType() returns constant 0 (AUTOFILL_TYPE_NONE); getAutofillValue /
      getAutofillHints return null; autofill(AutofillValue) is empty; isCredential() returns false
  B4  bytecode: FieldRow and SearchBar construct NoAutofillEditText; no compiled class constructs android.widget.EditText
      except NoAutofillEditText's super call
  B5  bytecode: MaskedInput.mask(EditText, boolean) calls setTransformationMethod once, with null in the shown branch and
      PasswordTransformationMethod.getInstance() in the masked one; never setInputType / setRawInputType /
      SingleLineTransformationMethod (the eye toggle must not restart the keyboard); keeps the selection (setSelection)
  B6  bytecode: MaskedInput.apply(EditText) sets the input type from the INPUT_TYPE value (never the fallback), and calls
      setImportantForAutofill(2 = NO), setSaveEnabled, setImportantForContentCapture(8 = NO_EXCLUDE_DESCENDANTS) behind
      SDK_INT >= 30, setContentSensitivity behind SDK_INT >= 35
Constants are Android's public InputType / EditorInfo values (android-36 android.jar):
  TYPE_CLASS_TEXT 0x1, TYPE_MASK_CLASS 0xf, TYPE_MASK_VARIATION 0xff0, VARIATION_PASSWORD 0x80,
  VARIATION_VISIBLE_PASSWORD 0x90, VARIATION_WEB_PASSWORD 0xe0, TYPE_TEXT_FLAG_MULTI_LINE 0x20000,
  TYPE_TEXT_FLAG_NO_SUGGESTIONS 0x80000, IME_FLAG_NO_PERSONALIZED_LEARNING 0x1000000,
  View.IMPORTANT_FOR_AUTOFILL_NO 0x2, View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS 0x8 (javap android-36).
"""
import os, re, subprocess, sys

JAVAP = os.path.join(os.environ.get("JAVA_HOME", "/usr/lib/jvm/default-java"), "bin", "javap")
PKG = "com/lulabs/consolu"

fails = 0
def report(tag, ok, msg):
    global fails
    print(f"{tag} {'PASS' if ok else 'FAIL'}: {msg}")
    if not ok: fails += 1

def javap(args, files):
    out = []
    for i in range(0, len(files), 150):
        r = subprocess.run([JAVAP] + args + files[i:i + 150], capture_output=True, text=True)
        if r.returncode != 0:
            print(r.stderr[:2000]); raise SystemExit("javap failed")
        out.append(r.stdout)
    return "\n".join(out)

def method_body(dump, sig_regex):
    """Instructions of the first method whose header matches sig_regex (javap -c -p text)."""
    lines = dump.splitlines()
    for i, l in enumerate(lines):
        if re.search(sig_regex, l):
            body = []
            for l2 in lines[i + 1:]:
                if l2.strip() == "" or re.match(r"^  \S", l2) and "Code:" not in l2: break
                m = re.match(r"^\s+\d+: (\w+)", l2)
                if m: body.append(m.group(1))
            return body
    return None

def method_lines(dump, sig_regex):
    """Instruction lines (opcode + operands + javap comment) of the first method whose header matches sig_regex."""
    lines = dump.splitlines()
    for i, l in enumerate(lines):
        if re.search(sig_regex, l):
            body = []
            for l2 in lines[i + 1:]:
                if l2.strip() == "" or re.match(r"^  \S", l2) and "Code:" not in l2: break
                m = re.match(r"^\s+\d+: (.*)$", l2)
                if m: body.append(m.group(1).strip())
            return body
    return None

def main():
    if len(sys.argv) < 2: raise SystemExit(__doc__)
    classes = sys.argv[1]
    root = sys.argv[2] if len(sys.argv) > 2 else os.path.expanduser("<checkout>")
    src = os.path.join(root, "app/src/main/java")

    # ---- source checks
    var_re = re.compile(r"\b(TYPE_TEXT_VARIATION_PASSWORD|TYPE_TEXT_VARIATION_WEB_PASSWORD|TYPE_NUMBER_VARIATION_PASSWORD)\b")
    fields_p = os.path.join(src, PKG, "ui/kit/Fields.kt")
    fl = open(fields_p, encoding="utf-8").read().splitlines()
    mi_start = next(i for i, l in enumerate(fl, 1) if l.startswith("object MaskedInput"))
    mi_end = next(i for i, l in enumerate(fl, 1) if i > mi_start and l.startswith("}"))
    edit_re = re.compile(r"(?<![\w.])(?:android\.widget\.)?EditText\s*\(")
    var_hits, edit_hits, pw_sites = [], [], []
    for dp, _, fs in os.walk(src):
        for f in fs:
            if not f.endswith((".kt", ".java")): continue
            p = os.path.join(dp, f)
            for n, line in enumerate(open(p, encoding="utf-8"), 1):
                code = line.split("//", 1)[0]
                if code.lstrip().startswith("*"): continue
                if var_re.search(code): var_hits.append(f"{os.path.relpath(p, root)}:{n}")
                for m in edit_re.finditer(code):
                    allowed = re.search(r"class\s+NoAutofillEditText\b.*:\s*EditText\s*\(", code)
                    if not allowed: edit_hits.append(f"{os.path.relpath(p, root)}:{n}")
                if "/ui/" in p and re.search(r"\)\s*\.password\(|\bit\.password\(", code):
                    pw_sites.append(f"{os.path.relpath(p, root)}:{n}")
    fields_rel = os.path.relpath(fields_p, root)
    in_mi = [h for h in var_hits if h.rsplit(":", 1)[0] == fields_rel and mi_start <= int(h.rsplit(":", 1)[1]) <= mi_end]
    pw_only = all("TYPE_TEXT_VARIATION_PASSWORD" in open(fields_p, encoding="utf-8").read().splitlines()[int(h.rsplit(":", 1)[1]) - 1]
                  for h in in_mi)
    report("S1", len(var_hits) == 1 and len(in_mi) == 1 and pw_only,
           f"password-variation constants in app/src/main/java = {len(var_hits)} {var_hits}; inside object MaskedInput "
           f"(Fields.kt:{mi_start}-{mi_end}) = {len(in_mi)} (want exactly 1, TYPE_TEXT_VARIATION_PASSWORD, nothing elsewhere)")
    report("S2", not edit_hits, f"direct EditText(...) constructions = {len(edit_hits)} {edit_hits}")
    fields = open(os.path.join(src, PKG, "ui/kit/Fields.kt"), encoding="utf-8").read()
    pw_fun = fields[fields.index("fun password("):]
    pw_fun = pw_fun[:pw_fun.index("\n    fun multiline(")]
    report("S3", "MaskedInput.apply(edit)" in pw_fun and "inputType" not in pw_fun.replace("input type", ""),
           f"FieldRow.password() uses MaskedInput.apply and never sets an input type itself; .password() call sites = "
           f"{len(pw_sites)} {pw_sites}")

    # ---- bytecode checks
    kit = os.path.join(classes, PKG, "ui/kit")
    si = os.path.join(kit, "MaskedInput.class")
    na = os.path.join(kit, "NoAutofillEditText.class")
    for p in (si, na):
        if not os.path.exists(p): report("B0", False, f"missing {p}"); return
    d = javap(["-p", "-constants"], [si])
    m = re.search(r"INPUT_TYPE = (-?\d+);", d); it = int(m.group(1)) if m else None
    m2 = re.search(r"IME_FLAGS = (-?\d+);", d); ime = int(m2.group(1)) if m2 else None
    m3 = re.search(r"INPUT_TYPE_FALLBACK_VISIBLE = (-?\d+);", d); fb = int(m3.group(1)) if m3 else None
    ok = it is not None and (it & 0xf) == 0x1 and (it & 0xff0) == 0x80 and (it & 0x80000) and not (it & 0x20000) \
        and it == 0x80081
    report("B1", bool(ok), f"MaskedInput.INPUT_TYPE = {it} (0x{(it or 0):x}): class=0x{(it or 0) & 0xf:x} "
           f"variation=0x{(it or 0) & 0xff0:x} (want 0x80 = PASSWORD; 0x90 = VISIBLE_PASSWORD was the RC3 recipe) "
           f"no_suggestions={bool((it or 0) & 0x80000)} multi_line={bool((it or 0) & 0x20000)}")
    report("B1", fb == 0x80091, f"MaskedInput.INPUT_TYPE_FALLBACK_VISIBLE = {fb} (0x{(fb or 0):x}) (want 0x80091 = TEXT + "
           f"VISIBLE_PASSWORD + NO_SUGGESTIONS, documented fallback)")
    report("B2", ime is not None and bool(ime & 0x1000000), f"MaskedInput.IME_FLAGS = {ime} (0x{(ime or 0):x}), "
           f"NO_PERSONALIZED_LEARNING={bool((ime or 0) & 0x1000000)}")
    d = javap(["-p", "-c"], [na])
    bodies = {
        # fix44 (fix43 REQUEST R1): NoAutofillEditText.getAutofillType is final now (javap prints `public final int …`)
        "getAutofillType": (method_body(d, r"public (final )?int getAutofillType\(\);"), ["iconst_0", "ireturn"]),
        "getAutofillValue": (method_body(d, r"AutofillValue getAutofillValue\(\);"), ["aconst_null", "areturn"]),
        "getAutofillHints": (method_body(d, r"String\[\] getAutofillHints\(\);"), ["aconst_null", "areturn"]),
        "autofill(AutofillValue)": (method_body(d, r"void autofill\(android\.view\.autofill\.AutofillValue\);"), ["return"]),
        "isCredential": (method_body(d, r"boolean isCredential\(\);"), ["iconst_0", "ireturn"]),
    }
    for name, (got, want) in bodies.items():
        report("B3", got == want, f"NoAutofillEditText.{name} bytecode = {got} (want {want})")

    d = javap(["-p", "-c"], [si])
    mk = method_lines(d, r"void mask\(android\.widget\.EditText, boolean\);") or []
    mk_txt = "\n".join(mk)
    n_tm = len([l for l in mk if "setTransformationMethod" in l])
    ok5 = (mk and n_tm == 1 and any(l.startswith("aconst_null") for l in mk)
           and "android/text/method/PasswordTransformationMethod.getInstance" in mk_txt
           and "setInputType" not in mk_txt and "setRawInputType" not in mk_txt
           and "SingleLineTransformationMethod" not in mk_txt and "setSelection" in mk_txt)
    report("B5", bool(ok5), f"MaskedInput.mask: {len(mk)} instructions; setTransformationMethod calls = {n_tm}; "
           f"aconst_null = {sum(1 for l in mk if l.startswith('aconst_null'))}; PasswordTransformationMethod.getInstance = "
           f"{'android/text/method/PasswordTransformationMethod.getInstance' in mk_txt}; setInputType/setRawInputType = "
           f"{'setInputType' in mk_txt or 'setRawInputType' in mk_txt}; SingleLineTransformationMethod = "
           f"{'SingleLineTransformationMethod' in mk_txt}; setSelection = {'setSelection' in mk_txt}")
    ap = method_lines(d, r"void apply\(android\.widget\.EditText\);") or []
    def idx(pat):
        return next((i for i, l in enumerate(ap) if re.search(pat, l)), -1)
    i_in = idx(r"setInputType"); i_cc = idx(r"setImportantForContentCapture"); i_cs = idx(r"setContentSensitivity")
    i_af = idx(r"setImportantForAutofill"); i_sv = idx(r"setSaveEnabled")
    in_const = re.search(r"int (\d+)$", ap[i_in - 1]).group(1) if i_in > 0 and re.search(r"int (\d+)$", ap[i_in - 1]) else None
    cc_arg = ap[i_cc - 1] if i_cc > 0 else None
    af_arg = ap[i_af - 1] if i_af > 0 else None
    def guarded(i, level):
        # the nearest SDK_INT read before the call is compared with `level`
        sdk = [k for k in range(i) if "android/os/Build$VERSION.SDK_INT" in ap[k]]
        return bool(sdk) and re.match(rf"bipush\s+{level}$", ap[sdk[-1] + 1] or "") is not None
    ok6 = (in_const == str(it) and in_const != str(fb) and af_arg == "iconst_2" and i_sv >= 0
           and cc_arg is not None and re.match(r"bipush\s+8$", cc_arg) and guarded(i_cc, 30) and i_cs >= 0 and guarded(i_cs, 35))
    report("B6", bool(ok6), f"MaskedInput.apply: setInputType({in_const}) (INPUT_TYPE={it}, fallback={fb}); "
           f"setImportantForAutofill({af_arg}); setSaveEnabled present={i_sv >= 0}; setImportantForContentCapture({cc_arg}) "
           f"guarded SDK_INT>=30={guarded(i_cc, 30) if i_cc >= 0 else None}; setContentSensitivity present={i_cs >= 0} "
           f"guarded SDK_INT>=35={guarded(i_cs, 35) if i_cs >= 0 else None}")

    allc = []
    for dp, _, fs in os.walk(os.path.join(classes, PKG)):
        allc += [os.path.join(dp, f) for f in fs if f.endswith(".class")]
    allc.sort()
    d = javap(["-p", "-c"], allc)
    cur, news_edit, news_na, news_lu, super_of = None, [], {}, {}, {}
    for l in d.splitlines():
        h = re.match(r"^(?:public |final |abstract |private |protected |static |open )*(?:class|interface|enum) (\S+)(?: extends (\S+))?", l)
        if h: cur = h.group(1); super_of[cur] = h.group(2); continue
        if re.search(r"\bnew\b.*// class android/widget/EditText$", l): news_edit.append(cur)
        if re.search(r"\bnew\b.*// class com/lulabs/consolu/ui/kit/NoAutofillEditText$", l):
            news_na[cur] = news_na.get(cur, 0) + 1
        # fix42b (C22's R-1 grant): every app class a class constructs, so FieldRow's own NoAutofillEditText subclass counts
        m = re.search(r"\bnew\b.*// class (com/lulabs/consolu/\S+)$", l)
        if m: news_lu.setdefault(cur, []).append(m.group(1).replace("/", "."))
    supers = re.findall(r"invokespecial.*Method android/widget/EditText\.\"<init>\"", javap(["-p", "-c"], [na]))
    # R-1 (fix42b, granted by C22 for this one change): since fix19 (RC18-E03) FieldRow builds `new FieldEditText`, a
    # NoAutofillEditText subclass. FieldRow's clause accepts a `new X` whose DIRECT superclass, read from the compiled classes
    # above (javap header `extends`, never a hard-coded class name), is NoAutofillEditText. Every other clause is unchanged.
    na_name = "com.lulabs.consolu.ui.kit.NoAutofillEditText"
    fr_name = "com.lulabs.consolu.ui.kit.FieldRow"
    fr_sub = sorted({x for x in news_lu.get(fr_name, []) if super_of.get(x) == na_name})
    fr_ok = news_na.get(fr_name, 0) >= 1 or len(fr_sub) >= 1
    report("B4", not news_edit and fr_ok
           and news_na.get("com.lulabs.consolu.ui.kit.SearchBar", 0) >= 1 and len(supers) == 1,
           f"classes scanned = {len(allc)}; `new android/widget/EditText` sites = {len(news_edit)} {news_edit}; "
           f"`new NoAutofillEditText` sites = {news_na}; FieldRow's `new` of a direct NoAutofillEditText subclass = {fr_sub}; "
           f"NoAutofillEditText super calls = {len(supers)}")
    print(f"TOTAL fails = {fails}")

if __name__ == "__main__":
    main()
    sys.exit(1 if fails else 0)
