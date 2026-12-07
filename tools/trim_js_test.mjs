// Consolu 1.2.22 lane C56-B (scope f): node test of editor-src/src/trim.js (trailFrom / endsInContinuation / linesOf /
// planTrim / applyTrim).
//   node tools/trim_js_test.mjs [path/to/trim.js]     exit 0 only when every check passes (a missing file = exit 2).
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";
import { existsSync, readFileSync } from "node:fs";
const src = resolve(process.argv[2] || new URL("../editor-src/src/trim.js", import.meta.url).pathname);
if (!existsSync(src)) { console.log("TRIM JS: no " + src); process.exit(2); }
const mod = await import(pathToFileURL(src).href);
const { trailFrom, endsInContinuation, linesOf, applyTrim } = mod;
// 1.2.26 C61-B4: every planTrim call is recorded so the end of the file can assert, for every row, trimmed(tree) ⊆
// trimmed(vc72) and pin trimV72Kept to the vc72 file's keptLines. vc72 trim.js: TRIM_V72 env, argv[3], or the default.
const calls = [];
const planTrim = (lines, ranges, opts) => { calls.push([lines, ranges, opts]); return mod.planTrim(lines, ranges, opts); };
let pass = 0, fail = 0;
const eq = (name, got, want) => {
  const g = JSON.stringify(got), w = JSON.stringify(want);
  if (g === w) pass++; else { fail++; console.log("FAIL " + name + "\n  got  " + g + "\n  want " + w); }
};
const caret = (l, c) => ({ fromLine: l, fromCol: c, toLine: l, toCol: c });
const sel = (a, ac, b, bc) => ({ fromLine: a, fromCol: ac, toLine: b, toCol: bc });
const run = (lines, ranges) => applyTrim(lines, planTrim(lines, ranges));

// basics
eq("trailFrom: spaces", trailFrom("listen 80;   "), 10);
eq("trailFrom: tabs + spaces", trailFrom("a\t \t"), 1);
eq("trailFrom: none", trailFrom("listen 80;"), -1);
eq("trailFrom: blank-only line", trailFrom("    "), 0);
eq("trailFrom: empty", trailFrom(""), -1);
eq("trailFrom: no-break space kept", trailFrom("a\u00a0"), -1);
eq("trailFrom: CR is not touched", trailFrom("a \r"), -1);
eq("cont: single backslash", endsInContinuation("ExecStart=/usr/bin/foo \\"), true);
eq("cont: escaped backslash", endsInContinuation("path C:\\\\"), false);
eq("cont: triple backslash", endsInContinuation("x \\\\\\"), true);
eq("cont: none", endsInContinuation("x"), false);

// whole file (carets only)
const unit = ["[Service]", "ExecStart=/usr/bin/app \\ ", "    --port 8080 \\\t", "    --verbose", "Restart=always  "];
const p = planTrim(unit, [caret(0, 3)]);
eq("systemd: 3 lines trimmed", p.lines, 3);
eq("systemd: 2 broken continuations", p.cont, 2);
eq("systemd: scope all", p.scope, "all");
eq("systemd: result", applyTrim(unit, p), ["[Service]", "ExecStart=/usr/bin/app \\", "    --port 8080 \\", "    --verbose", "Restart=always"]);
eq("no carets at all → whole file", planTrim(unit, []).lines, 3);
eq("nothing to trim → 0 changes", planTrim(["a", "b"], [caret(0, 0)]), { changes: [], lines: 0, cont: 0, scope: "all" });

// YAML / compose: inner spaces and indentation untouched
const yml = ["services:", "  web:  ", "    image: nginx:1.27 ", "    ports:", "      - \"80:80\"", "   "];
eq("compose: result", run(yml, [caret(1, 0)]), ["services:", "  web:", "    image: nginx:1.27", "    ports:", "      - \"80:80\"", ""]);
eq("compose: count 3 (blank-only line counts)", planTrim(yml, []).lines, 3);
eq("compose: cont 0", planTrim(yml, []).cont, 0);

// selection scope
eq("selection over lines 1-2 → only those", run(yml, [sel(1, 0, 2, 3)]), ["services:", "  web:", "    image: nginx:1.27", "    ports:", "      - \"80:80\"", "   "]);
eq("selection scope reported", planTrim(yml, [sel(1, 0, 2, 3)]).scope, "sel");
eq("selection ending at a line start leaves that line", run(yml, [sel(1, 0, 2, 0)]), ["services:", "  web:", "    image: nginx:1.27 ", "    ports:", "      - \"80:80\"", "   "]);
eq("reversed selection", run(yml, [sel(2, 3, 1, 0)]), ["services:", "  web:", "    image: nginx:1.27", "    ports:", "      - \"80:80\"", "   "]);
eq("in-line selection takes its line", run(yml, [sel(2, 4, 2, 9)]), ["services:", "  web:  ", "    image: nginx:1.27", "    ports:", "      - \"80:80\"", "   "]);
eq("caret + a selection → only the selection's lines", planTrim(yml, [caret(5, 1), sel(1, 0, 1, 2)]).changes.map(c => c.line), [1]);
eq("two selections", planTrim(yml, [sel(1, 0, 1, 2), sel(5, 0, 5, 1)]).changes.map(c => c.line), [1, 5]);
eq("out-of-range lines ignored", planTrim(["a "], [sel(0, 0, 9, 0)]).lines, 1);
eq("selection with nothing to trim → 0 (whole file NOT used)", planTrim(["a", "b "], [sel(0, 0, 0, 1)]).lines, 0);
eq("linesOf: carets only = null", linesOf(3, [caret(0, 0), caret(2, 0)]), null);

// changes are positions in the original line (the editor maps them to the doc)
eq("change columns", planTrim(["ab  ", "c\t"], []).changes, [{ line: 0, from: 2, to: 4 }, { line: 1, from: 1, to: 2 }]);
// nginx / sshd: text never changes, only the line ends
const ng = ["server {   ", "    listen 443 ssl;\t", "    # comment   ", "}"];
eq("nginx: result", run(ng, []), ["server {", "    listen 443 ssl;", "    # comment", "}"]);
const joined = run(ng, []).join("\n");
eq("nginx: no non-space char removed", joined.replace(/\s/g, ""), ng.join("\n").replace(/\s/g, ""));
// idempotent
eq("second run → nothing", planTrim(run(unit, []), []).lines, 0);
// CRLF-like text (should never reach the page, but a stray CR is never eaten)
eq("stray CR kept", run(["a \r", "b "], []), ["a \r", "b"]);
// Markdown hard break is still 2 spaces (the native side does not offer the item for Markdown)
eq("markdown-like line still trimmed by the plan", run(["line one  "], []), ["line one"]);

// ---------------------------------------------------------------- 1.2.23 C57-B (fix86)
// (c) counts = lines actually changed: adjacent dirty lines, last line without newline, CRLF split, tabs-only lines
const appConf = "server {\n    listen 80;   \n    root /srv/www;\t \n    index index.html;\n    gzip on;  \n}\n".split("\n");
const pa = planTrim(appConf, [], { lang: "nginx" });
eq("c: test-phone app.conf fixture has 3 dirty lines (2, 3, 5), not 4", pa.changes.map(c => c.line + 1), [2, 3, 5]);
eq("c: snack count = changed lines", pa.lines, applyTrim(appConf, pa).filter((l, i) => l !== appConf[i]).length);
eq("c: bytes 87 → 80", [appConf.join("\n").length, applyTrim(appConf, pa).join("\n").length], [87, 80]);
const adj = ["a ", "b\t", "c  ", "d"];
eq("c: 3 adjacent dirty lines → 3", planTrim(adj, []).lines, 3);
eq("c: last line without newline", planTrim(["x", "y  "], []).changes, [{ line: 1, from: 1, to: 3 }]);
const crlf = "a  \r\nb\r\nc \r\n".split(/\r?\n/);
eq("c: CRLF text split as the native side does (LF lines) → same count as LF", planTrim(crlf, []).lines, planTrim("a  \nb\nc \n".split("\n"), []).lines);
eq("c: tabs-only lines count and become empty", [planTrim(["\t\t", " \t", "x"], []).lines, run(["\t\t", " \t", "x"], [])], [2, ["", "", "x"]]);
eq("c: count = number of change entries for any input", (() => { const L = ["a ", "", " ", "b\t \t", "c"]; const q = planTrim(L, []); return q.lines === q.changes.length; })(), true);
// (e) YAML block scalars keep their bodies
const yb = ["script: |", "  echo a  ", "  ", "  echo b \t", "next: v  ", "fold: >-", "    text  ", "key: x  "];
eq("e: yaml | and >- bodies untouched, keys trimmed", applyTrim(yb, planTrim(yb, [], { lang: "yaml" })).map((l, i) => l === yb[i]), [true, true, true, true, false, true, true, false]);
eq("e: yaml without lang → old behaviour (all trimmed)", planTrim(yb, []).lines, 6);
eq("e: yaml with lang → only the 2 key lines", planTrim(yb, [], { lang: "yaml" }).changes.map(c => c.line), [4, 7]);
const yl = ["steps:", "  - run: |", "      make  ", "  - name: x  "];
eq("e: yaml list-item block scalar body kept", planTrim(yl, [], { lang: "yaml" }).changes.map(c => c.line), [3]);
eq("e: yaml `- |` item", planTrim(["- |", "  a  ", "- b  "], [], { lang: "yaml" }).changes.map(c => c.line), [2]);
eq("e: yaml pipe inside a value is not a block", planTrim(["cmd: a | b  ", "x: 1  "], [], { lang: "yaml" }).lines, 2);
eq("e: yaml block with comment + indicator", planTrim(["k: |+2 # keep", "    a  ", "z: 1 "], [], { lang: "yaml" }).changes.map(c => c.line), [2]);
eq("e: keptLines exported", typeof mod.keptLines, "function");
// shell heredocs
const sh = ["cat <<EOF > /etc/x.conf", "line  ", "  two \t", "EOF", "echo done  ", "cat <<-'END'", "\tkeep  ", "\tEND", "tail  "];
eq("e: shell heredoc bodies untouched (<<EOF, <<-'END')", planTrim(sh, [], { lang: "shell" }).changes.map(c => c.line), [4, 8]);
eq("e: heredoc delimiter needs an exact line", planTrim(["cat <<EOF", "a ", "EOF ", "b "], [], { lang: "shell" }).lines, 0);
eq("e: here-string <<< is not a heredoc", planTrim(["read x <<< \"a\"  ", "y  "], [], { lang: "shell" }).lines, 2);
eq("e: arithmetic << is not a heredoc", planTrim(["echo $((1<<2))  ", "y  "], [], { lang: "shell" }).lines, 2);
eq("e: two heredocs on one line", planTrim(["paste <<A <<B", "a ", "A", "b ", "B", "z "], [], { lang: "shell" }).changes.map(c => c.line), [5]);
eq("e: a commented-out << is ignored", planTrim(["# cat <<EOF", "x  "], [], { lang: "shell" }).lines, 1);
// 1.2.24 C59-B (fix87, rev-vc70 NIT-2 iii): this 1.2.23 line pinned the gap ("not special", lines 1); BuildKit heredoc
// bodies are now kept in a Dockerfile too, so the expectation is inverted on purpose (lines 0)
eq("e: heredoc in a dockerfile body kept (1.2.24; was not special in 1.2.23)", planTrim(["RUN cat <<EOF", "a "], [], { lang: "dockerfile" }).lines, 0);
// 1.2.24 C59-B (fix87): the four rev-vc70 NIT-2 edges
eq("f87: shell <<\\EOF body kept, delimiter + after trimmed", planTrim(["cat <<\\EOF", "a ", "EOF", "b "], [], { lang: "shell" }).changes.map(c => c.line), [3]);
eq("f87: shell <<-\\END (tab-stripped) body kept", planTrim(["cat <<-\\END", "\tk  ", "\tEND", "z "], [], { lang: "shell" }).changes.map(c => c.line), [3]);
eq("f87: dockerfile RUN <<EOF body kept", planTrim(["FROM a ", "RUN <<EOF", "apt-get update  ", "EOF", "CMD x "], [], { lang: "dockerfile" }).changes.map(c => c.line), [0, 4]);
eq("f87: dockerfile COPY <<EOF /etc/x body kept", planTrim(["COPY <<EOF /etc/x.conf", "k = v  ", "EOF", "RUN y "], [], { lang: "dockerfile" }).changes.map(c => c.line), [3]);
eq("f87: dockerfile # comment line with << ignored", planTrim(["# RUN <<EOF", "RUN a  "], [], { lang: "dockerfile" }).lines, 1);
eq("f87: dockerfile # mid-line is not a comment", planTrim(["RUN echo a#b <<EOF", "x  ", "EOF"], [], { lang: "dockerfile" }).lines, 0);
eq("f87: shell # inside double quotes before <<EOF", planTrim(["echo \"a # b\" <<EOF", "x  ", "EOF", "y "], [], { lang: "shell" }).changes.map(c => c.line), [3]);
eq("f87: shell # inside single quotes before <<EOF", planTrim(["printf '%s #' <<EOF", "x  ", "EOF"], [], { lang: "shell" }).lines, 0);
eq("f87: shell real comment after code still hides <<", planTrim(["echo hi # <<EOF", "x  "], [], { lang: "shell" }).lines, 1);
eq("f87: shell escaped \\# is not a comment", planTrim(["echo \\# <<EOF", "x  ", "EOF"], [], { lang: "shell" }).lines, 0);
eq("f87: codeOf exported", typeof mod.codeOf, "function");
eq("f87: codeOf quotes", mod.codeOf("a '#x' \"#y\" #z"), "a '#x' \"#y\" ");
eq("f87: esc counts lines trimmed down to a kept \\␠", planTrim(["x\\  ", "y\\ \t", "mv a\\ ", "z  "], [], { lang: "shell" }).esc, 2);
eq("f87: esc absent when 0 (1.2.23 shape)", "esc" in planTrim(["z  "], [], { lang: "shell" }), false);
eq("f87: esc never outside shell", "esc" in planTrim(["x\\  "], [], { lang: "ini" }), false);
// shell `\ ` escaped trailing space
eq("e: shell `\\ ` keeps its one space", run(["mv a\\ ", "b"], []).length === 2 && planTrim(["mv a\\ ", "b"], [], { lang: "shell" }).lines, 0);
eq("e: shell `\\  ` (two) keeps one, trims one", applyTrim(["x\\  "], planTrim(["x\\  "], [], { lang: "shell" })), ["x\\ "]);
eq("e: shell `\\ ` is not counted as a continuation", planTrim(["x\\  "], [], { lang: "shell" }).cont, 0);
eq("e: shell `\\\\ ` (escaped backslash) is trimmed", planTrim(["x\\\\ "], [], { lang: "shell" }).lines, 1);
eq("e: ini (systemd) `\\ ` is still the broken continuation it was", [planTrim(["ExecStart=a \\ "], [], { lang: "ini" }).lines, planTrim(["ExecStart=a \\ "], [], { lang: "ini" }).cont], [1, 1]);
// continuation counted only where `\` continues a line
eq("e: CONT_LANGS", mod.CONT_LANGS, ["shell", "dockerfile", "ini", "python", "plain"]);
for (const [lang, want] of [["dockerfile", 1], ["ini", 1], ["python", 1], ["plain", 1], ["yaml", 0], ["json", 0], ["nginx", 0], ["caddy", 0], ["toml", 0], ["env", 0], ["xml", 0], ["js", 0]])
  eq("e: cont for " + lang, planTrim(["a \\ ", "b"], [], { lang }).cont, want);
eq("e: no lang = counted (1.2.22 behaviour)", planTrim(["a \\ "], []).cont, 1);
eq("e: selection scope still applies with a lang", planTrim(yb, [sel(4, 0, 4, 2)], { lang: "yaml" }).changes.map(c => c.line), [4]);

// 1.2.25 C60-B (fix88 item 7, rev-vc71c NIT-4): `#` after ; | & starts a comment; `<<` inside $(( )) / (( )) is a shift
const sh88 = (lines) => planTrim(lines, [], { lang: "shell" });
eq("f88: stripArith exported", typeof mod.stripArith, "function");
eq("f88: codeOf a;#x", mod.codeOf("a;#x"), "a;");
eq("f88: codeOf a|#x", mod.codeOf("a|#x"), "a|");
eq("f88: codeOf a&#x", mod.codeOf("a&#x"), "a&");
eq("f88: codeOf keeps a#b (mid-word)", mod.codeOf("echo a#b"), "echo a#b");
eq("f88: codeOf keeps $# (not a word start)", mod.codeOf("echo $# x"), "echo $# x");
eq("f88: `;#` comment opens no heredoc (lines after are trimmed)", sh88(["echo hi;# see <<EOF", "a  ", "b  "]).lines, 2);
eq("f88: `|#` comment opens no heredoc", sh88(["ls |# <<EOF", "a  "]).lines, 1);
eq("f88: `&#` comment opens no heredoc", sh88(["sleep 1 &# <<EOF", "a  "]).lines, 1);
eq("f88: $(( x << n )) is a shift, not a heredoc", sh88(["echo $(( x << n ))", "a  ", "n"]).lines, 1);
eq("f88: (( x << y )) is a shift", sh88(["(( x << y ))", "a  "]).lines, 1);
eq("f88: nested parens in $(( ))", sh88(["echo $(( (a+1) << b ))", "z  "]).lines, 1);
eq("f88: a real heredoc after arithmetic on the same line is still kept", sh88(["x=$((1<<2)); cat <<EOF", "keep  ", "EOF", "trim  "]).changes.map(c => c.line), [3]);
eq("f88: heredoc after `;` still kept (spaces never lost)", sh88(["cmd; cat <<EOF", "body  ", "EOF"]).lines, 0);
eq("f88: heredoc after $# still kept", sh88(["echo $# <<EOF", "k  ", "EOF"]).lines, 0);
const sa = (t) => (typeof mod.stripArith === "function" ? mod.stripArith(t) : null); // CONTROL (vc71) has none
eq("f88: quoted (( untouched", sa("echo '((<<x' "), "echo '((<<x' ");
eq("f88: stripArith keeps the length", (sa("a $((1<<n)) b") || "").length, 13);
eq("f88: stripArith blanks the inside", sa("a $((1<<n)) b"), "a $((    )) b");
eq("f88: stripArith unclosed (( is left alone (rev-vc72 N2)", sa("$(( x << y"), "$(( x << y");
eq("f88: applyTrim result with a ;# line", applyTrim(["a;# <<EOF  ", "b  "], sh88(["a;# <<EOF  ", "b  "])), ["a;# <<EOF", "b"]);

// 1.2.25 C60-B2 (rev-vc72 N1 + N2): never trim more than vc71 in a heredoc — the `;|&` comment rule is off inside
// `[[ … ]]` and nothing inside `${…}` is a comment; an unclosed `((` keeps the rest of the line as code
const keep = (lines) => sh88(lines).changes.map(c => c.line);
eq("b2 N1: [[ $x =~ a|#b ]] && cat <<EOF — body spaces kept", keep(["[[ $x =~ a|#b ]] && cat <<EOF", "body  ", "EOF", "tail  "]), [3]);
eq("b2 N1: echo ${x//b;#/Z} <<EOF — body spaces kept", keep(["echo ${x//b;#/Z} <<EOF", "body  ", "EOF", "tail  "]), [3]);
eq("b2 N1: [[ … ]] heredoc body bytes unchanged", applyTrim(["[[ $x =~ a|#b ]] && cat <<EOF", "body  ", "EOF"], sh88(["[[ $x =~ a|#b ]] && cat <<EOF", "body  ", "EOF"])), ["[[ $x =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]);
eq("b2 N1: ${x// #/Z} (space-# inside ${}) — body kept", keep(["echo ${x// #/Z} <<EOF", "body  ", "EOF"]), []);
eq("b2 N1: ${#arr[@]} then a real heredoc — body kept", keep(["n=${#arr[@]}; cat <<EOF", "k  ", "EOF"]), []);
eq("b2 N1: nested ${a:-${b#x}};# — comment after the expansion still hides <<", keep(["echo ${a:-${b#x}};# <<EOF", "a  "]), [1]);
eq("b2 N1: after ]] the ;# rule is back", keep(["[[ -n $x ]] && ls;# <<EOF", "a  "]), [1]);
eq("b2 N1: space-# inside [[ ]] is still a comment (bash agrees)", mod.codeOf("[[ $x == a ]] # c"), "[[ $x == a ]] ");
eq("b2 N1: codeOf keeps [[ a =~ b|#c ]] whole", mod.codeOf("[[ a =~ b|#c ]] && x"), "[[ a =~ b|#c ]] && x");
eq("b2 N1: codeOf keeps ${x//b;#/Z} whole", mod.codeOf("echo ${x//b;#/Z}"), "echo ${x//b;#/Z}");
eq("b2 N1: codeOf ${#a} then a comment", mod.codeOf("echo ${#a} #c"), "echo ${#a} ");
eq("b2 N1: codeOf unclosed ${ keeps the rest", mod.codeOf("echo ${x;#y"), "echo ${x;#y");
eq("b2 N1: ;# inside double quotes is not a comment", keep(["echo \"a;#b\" <<EOF", "x  ", "EOF"]), []);
eq("b2 N1: [[x (no space) is not a test opener; a|#b after it is a comment", mod.codeOf("echo [[x a|#b"), "echo [[x a|");
eq("b2 N2: unclosed $(( keeps a heredoc on the line (body kept)", keep(["echo $(( x << EOF", "body  ", "EOF"]), []);
eq("b2 N2: unclosed (( then a heredoc — body kept", keep(["(( a + (b <<EOF", "body  ", "EOF"]), []);
eq("b2 N2: closed (( )) still blanked", keep(["(( x << y ))", "a  "]), [1]);

// 1.2.26 C61-B (rev-vc72b NIT-1): `[[` opens a test only in command position. `echo [[ a;#c <<X` passes `[[` as an
// argument, so `;#c <<X` is a comment; the real Y heredoc's body (`body␠␠`, past a false `X` line) keeps its spaces.
eq("c61 NIT-1: echo [[ a;#c <<X then cat <<Y / X / body / Y — only the tail is trimmed", keep(["echo [[ a;#c <<X", "cat <<Y", "X", "body  ", "Y", "tail  "]), [5]);
eq("c61 NIT-1: codeOf echo [[ a;#c — ;# is a comment (argument [[)", mod.codeOf("echo [[ a;#c <<X"), "echo [[ a;");
eq("c61 NIT-1: if [[ a =~ b|#c ]] — keyword position still opens the test", mod.codeOf("if [[ a =~ b|#c ]]; then x; fi"), "if [[ a =~ b|#c ]]; then x; fi");
eq("c61 NIT-1: ! [[ a =~ b|#c ]] — after ! still a test", mod.codeOf("! [[ a =~ b|#c ]]"), "! [[ a =~ b|#c ]]");
eq("c61 NIT-1: x && [[ a =~ b|#c ]] — after && still a test", mod.codeOf("x && [[ a =~ b|#c ]]"), "x && [[ a =~ b|#c ]]");
eq("c61 NIT-1: while [[ … ]] — keyword", mod.codeOf("while [[ $a =~ x|#y ]]; do :; done"), "while [[ $a =~ x|#y ]]; do :; done");
eq("c61 NIT-1: printf [[ a|#b — argument [[, |# is a comment", mod.codeOf("printf [[ a|#b"), "printf [[ a|");
eq("c61 NIT-1: doif [[ a|#b — 'doif' is not the keyword do", mod.codeOf("doif [[ a|#b"), "doif [[ a|");

// 1.2.26 C61-B2 (rev-vc73 MUST-1): more command positions — after `)` (case arm, f() body), after `coproc`, after
// `time -p`. bash 5.2 opens the heredoc in each, so its body's trailing spaces must stay (vc72 kept them: []).
eq("c61b2 MUST-1: case $x in a) [[ $y =~ a|#b ]] && cat <<EOF ;; esac — body spaces kept", keep(["case $x in a) [[ $y =~ a|#b ]] && cat <<EOF ;; esac", "body  ", "EOF"]), []);
eq("c61b2 MUST-1: f() [[ $y =~ a|#b ]] && cat <<EOF — body spaces kept", keep(["f() [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
eq("c61b2 MUST-1: time -p [[ $y =~ a|#b ]] && cat <<EOF — body spaces kept", keep(["time -p [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
eq("c61b2 MUST-1: coproc [[ $y =~ a|#b ]] && cat <<EOF — body spaces kept", keep(["coproc [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
// found by the C61-B2 random comparison (bash 5.2 opens the heredoc in each; vc72 kept the body)
eq("c61b2 fuzz: coproc NAME [[ … ]] && cat <<EOF — body spaces kept", keep(["coproc N [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
eq("c61b2 fuzz: function f [[ … ]] && cat <<EOF — body spaces kept", keep(["function f [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
eq("c61b2 fuzz: time -p -- [[ … ]] && cat <<EOF — body spaces kept", keep(["time -p -- [[ $y =~ a|#b ]] && cat <<EOF", "body  ", "EOF"]), []);
eq("c61b2: exec [[ a|#b — argument [[ (bash agrees), |# is a comment", mod.codeOf("exec [[ a|#b"), "exec [[ a|");

// 1.2.26 C61-B3 (rev-vc73b MUST-1): an ESCAPED `;` `|` `&` right before `#` is part of the word, not a comment start —
// bash 5.2 opens the heredoc in each (declare -f reprints `body␠␠`), so only the tail is trimmed ([3], = vc72).
const k4 = (l0) => keep([l0, "body  ", "EOF", "tail  "]);
eq("c61b3 MUST-1: echo [[ a\\;#b <<EOF — body spaces kept", k4("echo [[ a\\;#b <<EOF"), [3]);
eq("c61b3 MUST-1: echo [[ $y =~ a\\|#b ]] && cat <<EOF — body spaces kept", k4("echo [[ $y =~ a\\|#b ]] && cat <<EOF"), [3]);
eq("c61b3 MUST-1: sudo [[ x\\&#y ]] && cat <<EOF — body spaces kept", k4("sudo [[ x\\&#y ]] && cat <<EOF"), [3]);
eq("c61b3 MUST-1: nohup [[ a\\&#b ]] && cat <<EOF — body spaces kept", k4("nohup [[ a\\&#b ]] && cat <<EOF"), [3]);
eq("c61b3 MUST-1: echo a\\|#b && cat <<EOF (no [[, an old vc72 miss) — body spaces kept", k4("echo a\\|#b && cat <<EOF"), [3]);
eq("c61b3 MUST-1: codeOf echo [[ a\\;#b — no comment", mod.codeOf("echo [[ a\\;#b <<EOF"), "echo [[ a\\;#b <<EOF");
eq("c61b3 MUST-1: echo a\\\\;#b <<EOF — escaped backslash, so ;# IS a comment (bash: no heredoc)", k4("echo a\\\\;#b <<EOF"), [1, 3]);
// rev-vc73b NIT-1: an escaped blank before `#` is part of the word too (bash reads `a #b` as one word)
eq("c61b3 NIT-1: echo a\\ #b <<EOF — body spaces kept", k4("echo a\\ #b <<EOF"), [3]);
eq("c61b3 NIT-1: echo [[ a\\ #b <<EOF — body spaces kept", k4("echo [[ a\\ #b <<EOF"), [3]);
eq("c61b3 NIT-1: if [[ a\\ #b ]]; then cat <<EOF; fi — body spaces kept", k4("if [[ a\\ #b ]]; then cat <<EOF; fi"), [3]);
eq("c61b3 NIT-1: echo a\\\\ #b <<EOF — escaped backslash, then a real comment (bash: no heredoc)", k4("echo a\\\\ #b <<EOF"), [1, 3]);
eq("c61b3 NIT-1: codeOf echo a\\ #b — no comment", mod.codeOf("echo a\\ #b"), "echo a\\ #b");

// 1.2.26 C61-B4 (rev-vc73c MUST-1): keptLines = union(current rules, frozen vc72 rules), so Trim never removes more than
// vc72 did. The 4 rev-vc73c repros: a false heredoc the current code part sees (`"<<A"` in quotes, `'<<A'`, `\<<A`, a
// `(#` comment) pulled the real `cat <<B` opener into its body, so `tail␠␠` (real B-heredoc text, bash 5.2.21 declare -f
// reprints it verbatim) was trimmed. vc72 and the union trim nothing here.
const k6 = (l0, extra) => keep([l0, "cat <<B", "body  ", "A", "tail  ", "B"].concat(extra || []));
eq("c61b4 MUST-1 r1: echo a\\;#b \"<<A\" / cat <<B … — tail kept", k6("echo a\\;#b \"<<A\""), []);
eq("c61b4 MUST-1 r2: echo a\\ #b '<<A' / cat <<B … — tail kept", k6("echo a\\ #b '<<A'"), []);
eq("c61b4 MUST-1 r3: echo a\\;#\\<<A / cat <<B … — tail kept", k6("echo a\\;#\\<<A"), []);
eq("c61b4 MUST-1 r4: (#c \\;#d <<A / cat <<B … / ) — tail kept", k6("(#c \\;#d <<A", [")"]), []);
eq("c61b4: keptLinesTree + trimV72Kept exported", [typeof mod.keptLinesTree, typeof mod.trimV72Kept], ["function", "function"]);
// 1.2.27 C62-B (fix90 item 3): RETARGETED — 1.2.26 pinned the tree's old bug here (tree alone kept only 1–2: the quote-
// blind regex saw `"<<A"`); the quote-aware heredocsOf now keeps 2–4 like vc72, and the union is still 2–4 + vc72's.
eq("c61b4/c62b: keptLines = union (r1: tree alone keeps 2–4 since fix90, vc72 keeps 2–4, union 2–4)", (() => { if (typeof mod.keptLinesTree !== "function") return null; const L = ["echo a\\;#b \"<<A\"", "cat <<B", "body  ", "A", "tail  ", "B"]; return [[...mod.keptLinesTree(L, "shell")], [...mod.trimV72Kept(L, "shell")], [...mod.keptLines(L, "shell")].sort()]; })(), [[2, 3, 4], [2, 3, 4], [2, 3, 4]]);
// two-heredoc shapes
eq("c61b4 2-heredoc: <<A then <<-B — both bodies kept, x/y trimmed", keep(["cat <<A", "a  ", "A", "x  ", "cat <<-B", "\tb  ", "\tB", "y  "]), [3, 7]);
eq("c61b4 2-heredoc: <<A; <<\\B on one line — both bodies kept", keep(["cat <<A; cat <<\\B", "a  ", "A", "b  ", "B", "z  "]), [5]);
// a 1.2.26 win the union keeps (the current rules keep MORE than vc72): escaped `\;#` is part of the word, so the A
// heredoc is real (bash reprints `body␠␠`); vc72 trimmed it ([1, 6])
eq("c61b4 2-heredoc: echo a\\;#b <<A / … / cat <<'B' — A body kept (vc72 trimmed it)", keep(["echo a\\;#b <<A", "body  ", "A", "cat <<'B'", "b  ", "B", "t  "]), [6]);
eq("c61b4 2-heredoc: echo [[ a;#c <<X / cat <<Y / X / body / Y — body kept (rev-vc72b NIT-1 win, vc72 [3, 5])", keep(["echo [[ a;#c <<X", "cat <<Y", "X", "body  ", "Y", "tail  "]), [5]);
eq("c61b4 2-heredoc: $'a\\'#b' then <<A — body kept", keep(["echo $'a\\'#b' <<A", "body  ", "A", "t  "]), [3]);
// 1.2.27 C62-B (fix90 item 3): the 1.2.26 "known vc72 gaps" (quote-blind heredoc scan; `)#`, `$(#`, `>#` comment starts
// missed) are fixed by the root fix: heredocsOf skips '…' / "…" / $'…' / `\x`, and codeOf knows the new comment starts,
// so the tree keeps the real B-heredoc text and the union with it does too. Each was [4] in 1.2.26 (= vc72).
for (const L of [["echo \"<<A\"", "cat <<B", "body  ", "A", "tail  ", "B"], ["(echo x)#c <<A", "cat <<B", "body  ", "A", "tail  ", "B"],
  ["echo x >#c <<A", "cat <<B", "body  ", "A", "tail  ", "B"], ["echo x <#c <<A", "cat <<B", "body  ", "A", "tail  ", "B"]])
  eq("c62b gap fixed (1.2.26 [4], now []): " + L[0], keep(L), []);
// `echo $(#c` with the heredoc INSIDE the substitution: `tail` is a command after B ends — trimming it is right (bash)
eq("c62b: echo $(#c / cat <<B / body / B / tail / ) — tail is a command, [4] (unchanged, correct)", keep(["echo $(#c", "cat <<B", "body  ", "B", "tail  ", ")"]), [4]);
eq("c62b gap fixed: echo $(#c <<A / cat <<B / … / ) — `#c <<A` is a comment in $( ), B is real ([] ; vc72 [4])", keep(["echo $(#c <<A", "cat <<B", "body  ", "A", "tail  ", "B", ")"]), []);
// the new comment starts don't overreach (bash 5.2.21: these heredocs are real)
eq("c62b: echo $(x)#c <<A — `)` of $( ) goes on with the word, heredoc real", keep(["echo $(x)#c <<A", "body  ", "A", "t  "]), [3]);
eq("c62b: echo `#c` <<A — a closed backtick pair, heredoc real", keep(["echo `#c` <<A", "body  ", "A", "t  "]), [3]);
eq("c62b: echo $((1))#c <<A — `#` after $(( )) is mid-word, heredoc real", keep(["echo $((1))#c <<A", "body  ", "A", "t  "]), [3]);
eq("c62b: echo a`#c <<A … ` — unclosed backtick: comment in the substitution, B real", keep(["echo a`#c <<A", "cat <<B", "body  ", "A", "tail  ", "B", "`"]), []);
eq("c62b codeOf: (#c / (echo x)#c / >#c / <#c / $(#c are comments", ["(#c", "(echo x)#c", "echo x >#c", "cat <#c", "echo $(#c"].map((t) => mod.codeOf(t)), ["(", "(echo x)", "echo x >", "cat <", "echo $("]);
eq("c62b codeOf: $(x)#c / $((1))#c / `x`#c / <(x)#c / a=(x)#c / \\(#c stay code", ["echo $(x)#c", "echo $((1))#c", "echo `x`#c", "diff <(x)#c", "a=(x)#c", "echo \\(#c"].map((t) => mod.codeOf(t)), ["echo $(x)#c", "echo $((1))#c", "echo `x`#c", "diff <(x)#c", "a=(x)#c", "echo \\(#c"]);
eq("c62b codeOf: [[ a > b ]]#… / [[ ( a ) ]] — no new comment starts inside [[ ]]", mod.codeOf("[[ ( a ) ]] && [[ a >#b ]]"), "[[ ( a ) ]] && [[ a >#b ]]");
eq("c62b codeOf: $'a\\'#b' is one quote", mod.codeOf("echo $'a\\'#b' x"), "echo $'a\\'#b' x");
// heredocsOf: quote- and escape-aware scan
const hd = (t) => (typeof mod.heredocsOf === "function" ? mod.heredocsOf(t).map((h) => (h.dash ? "-" : "") + h.word) : null); // CONTROL (vc73) has none
eq("c62b heredocsOf: <<A / <<-B / << C / <<'D' / <<\"E\" / <<\\F", ["cat <<A", "cat <<-B", "cat << C", "cat <<'D'", "cat <<\"E\"", "cat <<\\F"].map(hd), [["A"], ["-B"], ["C"], ["D"], ["E"], ["F"]]);
eq("c62b heredocsOf: none inside '…' / \"…\" / $'…' / ${…} / after \\< / in <<<", ["echo '<<A'", "echo \"<<A\"", "echo \"a\\\"<<A\"", "echo $'<<A'", "echo $'\\'<<A'", "echo ${x#<<A}", "echo \\<<A", "cat <<<A", "cat <\\<A"].map(hd), [[], [], [], [], [], [], [], [], []]);
eq("c62b heredocsOf: \\<<<A = a literal < then <<A", hd("cat \\<<<A"), ["A"]);
eq("c62b heredocsOf: quote removal — <<E\"O\"F, <<'A B', <<\\E\\O, <<$'X'", ["cat <<E\"O\"F", "cat <<'A B'", "cat <<\\E\\O", "cat <<$'X'"].map(hd), [["EOF"], ["A B"], ["EO"], ["X"]]);
eq("c62b heredocsOf: word ends at ; | & ) < > and blanks", ["cat <<A;x", "cat <<A|x", "cat <<A&", "(cat <<A)", "cat <<A>f", "cat <<A <f"].map(hd), [["A"], ["A"], ["A"], ["A"], ["A"], ["A"]]);
eq("c62b heredocsOf: empty word only when quoted; bare << opens none", ["cat <<''", "cat <<\"\"", "cat <<", "cat << ;"].map(hd), [[""], [""], [], []]);
eq("c62b heredocsOf: several on one line, in order", hd("cat <<A <<-'B'; cat <<\\C | x <<D"), ["A", "-B", "C", "D"]);
eq("c62b heredocsOf: digits / $ words as bash takes them", ["cat <<1", "cat <<$X"].map(hd), [["1"], ["$X"]]);
// multi-heredoc and backslash rows (planTrim)
eq("c62b multi: cat <<A <<'B' — both bodies kept in order, z trimmed", keep(["cat <<A <<'B'", "a  ", "A", "b  ", "B", "z  "]), [5]);
eq("c62b multi: <<A; cat <<-B / tabbed B — both kept", keep(["cat <<A; cat <<-B", "a  ", "A", "\tb  ", "\tB", "z  "]), [5]);
eq("c62b backslash: echo \\\\<<A (escaped backslash, real heredoc)", keep(["echo \\\\<<A", "a  ", "A", "t  "]), [3]);
eq("c62b backslash: echo x\\ <<A (escaped blank, real heredoc)", keep(["echo x\\ <<A", "a  ", "A", "t  "]), [3]);
eq("c62b backslash: <<E\"O\"F ends at EOF (tree; vc72 waits for E, so the union keeps all)", (() => { if (typeof mod.heredocsOf !== "function") return null; return [...mod.keptLinesTree(["cat <<E\"O\"F", "x  ", "EOF", "t  "], "shell")]; })(), [1]);
eq("c62b backslash: echo \\<<A opens no heredoc in the tree (vc72 does: the union keeps a)", (() => { if (typeof mod.heredocsOf !== "function") return null; return [[...mod.keptLinesTree(["echo \\<<A", "a  "], "shell")], keep(["echo \\<<A", "a  "])]; })(), [[], []]);
eq("c62b: frozen copy has its own YAML_BLOCK / indentOf (rev-vc73d NIT-3)", (() => { const s = readFileSync(src, "utf8"); const fz = s.slice(s.indexOf("const V72_YAML_BLOCK")); return [/const V72_YAML_BLOCK = /.test(s), /const v72IndentOf = /.test(s), /(^|[^0-9A-Za-z_])(YAML_BLOCK|indentOf)\b/.test(fz.replace(/V72_YAML_BLOCK|v72IndentOf/g, ""))]; })(), [true, true, false]);

// 1.2.27 C62-B2 (rev-vc74 SHOULD-1): the quote / backtick state carries across lines. A `#` inside a string opened on
// an earlier line is text, so the heredoc opener after the string's end is real (bash 5.2.21 declare -f reprints
// `body␠␠` verbatim in every row; vc72 = 1.2.26 trimmed it: [2, 4]). Checked with
// an older source tree
const k5 = (a, b) => keep([a, b, "body  ", "A", "t  "]);
eq("c62b2 SHOULD-1: echo \"a / #\" <<A — body kept", k5("echo \"a", "#\" <<A"), [4]);
eq("c62b2 SHOULD-1: echo 'a / #' <<A — body kept", k5("echo 'a", "#' <<A"), [4]);
eq("c62b2 SHOULD-1: echo $'a / #' <<A — body kept", k5("echo $'a", "#' <<A"), [4]);
eq("c62b2 SHOULD-1: echo `a / #` <<A — body kept", k5("echo `a", "#` <<A"), [4]);
eq("c62b2 SHOULD-1: x=\"a / b;#\" cat <<A — body kept", k5("x=\"a", "b;#\" cat <<A"), [4]);
eq("c62b2: y=`echo a / #` cat <<A — body kept", k5("y=`echo a", "#` cat <<A"), [4]);
eq("c62b2: echo \"a\\\" / #\" <<A (escaped quote keeps the string open) — body kept", k5("echo \"a\\\"", "#\" <<A"), [4]);
eq("c62b2: echo $'a\\' / #' <<A — body kept", k5("echo $'a\\'", "#' <<A"), [4]);
eq("c62b2: echo 'a\\ / #' <<A ('…' has no escapes) — body kept", k5("echo 'a\\", "#' <<A"), [4]);
eq("c62b2: echo \"${x / #}\" <<A — body kept", k5("echo \"${x", "#}\" <<A"), [4]);
eq("c62b2: echo \"a / b / #\" <<A — two lines inside the string", keep(["echo \"a", "b", "#\" <<A", "body  ", "A", "t  "]), [5]);
eq("c62b2: lines ending inside a string keep their spaces (string text)", keep(["echo \"a  ", "b  \" <<A", "body  ", "A", "t  "]), [4]);
eq("c62b2: echo 'a␠␠ / b' ; cat <<A — the string's line kept, body kept", keep(["echo 'a  ", "b' ; cat <<A", "body  ", "A", "t  "]), [4]);
eq("c62b2: openers on a line that ends inside a string wait for its end (bash order)", keep(["echo \"a", "#\" <<A; echo 'b", "#' <<B", "body  ", "A", "b2  ", "B", "t  "]), [7]);
eq("c62b2: \"a / \" #c <<A — after the string a real comment hides <<A in the tree (x trimmed; line 0 kept: it ends inside the string); vc72 keeps x, so the union does", [[...mod.keptLinesTree(["echo \"a", "\" #c <<A", "x  ", "A", "t  "], "shell")], keep(["echo \"a", "\" #c <<A", "x  ", "A", "t  "])], [[0], [4]]);
eq("c62b2: echo # 'a — a quote inside a comment opens nothing", keep(["echo # 'a", "cat <<A", "body  ", "A", "t  "]), [4]);
eq("c62b2: dockerfile — no quote carry (a line-start # is a comment)", planTrim(["RUN echo \"a", "# x  ", "y  "], [], { lang: "dockerfile" }).changes.map((c) => c.line), [1, 2]);

// 1.2.28 C63-B (rev-vc74b SHOULD-1R + the multi-line backtick item): a heredoc opened inside a backtick ends at the first
// unescaped backtick; an opener before an unclosed backtick waits for it; a '…' / "…" / $'…' spanning lines inside the
// backtick text keeps the lines that end inside it. Ground truth = bash 5.2.21 EXECUTION (an older source tree
// execcheck.mjs: a line is content when trimming it alone changes what bash prints; echo / printf / unknown commands
// also print their stdin). "bash content" = those lines; every row: the new trim touches none of them (vc74 / vc72 wrong
// trims 10 / 11 over these 17 rows), and trims ⊆ vc72 (the proof block below).
eq("c63b SHOULD-1R: rev-vc74b SHOULD-1R repro (bash content [6]; vc74 [6,8])", keep(["echo `cat <<A","x`; cat <<A","y","A","echo \"a","#\" <<B","body  ","B","t  "]), [8]);
eq("c63b tick: control: no << inside the backtick (bash content [6]; vc74 [8])", keep(["echo `cat","x`; cat <<A","y","A","echo \"a","#\" <<B","body  ","B","t  "]), [8]);
eq("c63b tick: tick heredoc body kept, ends at backtick (bash content [1,5]; vc74 [])", keep(["x=`cat <<A","hi  ","there`; echo \"[$x]\"","echo \"a","#\" <<B","body  ","B"]), []);
eq("c63b tick: tick heredoc ends at backtick mid-line, then quote (bash content [1,2]; vc74 [])", keep(["x=`cat <<A","hi  ","t` ; y=\"a  ","b\"; echo \"[$x][$y]\""]), []);
eq("c63b tick: opener before unclosed backtick waits (bash content [2,7]; vc74 [7])", keep(["cat <<A; x=`echo 1","echo 2`","body  ","A","echo \"[$x]\"","echo \"a","#\" <<B","b2  ","B"]), []);
eq("c63b tick: one-line backtick heredoc has no body (bash content [1]; vc74 [])", keep(["x=`cat <<A`","echo \"a  ","b\"","echo \"[$x]\""]), []);
eq("c63b tick: dquote inside multi-line backtick (bash content [0]; vc74 [0])", keep(["x=`echo \"a  ","b\"`","echo \"[$x]\""]), []);
eq("c63b tick: squote inside multi-line backtick (bash content [0,1]; vc74 [0,1])", keep(["x=`echo 'a  ","b  ","c'`","echo \"[$x]\""]), []);
eq("c63b tick: ansi quote inside multi-line backtick (bash content [0]; vc74 [0])", keep(["x=`echo $'a  ","b'`","echo \"[$x]\""]), []);
eq("c63b tick: backtick code lines (command whitespace) (bash content []; vc74 [0,1,3])", keep(["x=`echo a  ","echo b  ","`","echo \"[$x]\"  "]), [0,1,3]);
eq("c63b tick: quote in backtick + heredoc after it (bash content [0,2,7]; vc74 [0,2])", keep(["x=`echo \"a  ","#\"; cat <<A","in  ","A","`","echo \"[$x]\"","cat <<B","out  ","B"]), []);
eq("c63b tick: line starts in tick, quote spans 3 lines (bash content [1,2]; vc74 [1,2])", keep(["x=`","echo \"a  ","b  ","c\"`","echo \"[$x]\""]), []);
eq("c63b tick: comment quote inside backtick is not a quote (bash content [5]; vc74 [0,1])", keep(["x=`echo a # it's  ","echo b  ","`","echo \"[$x]\"","cat <<B","out  ","B"]), [0,1]);
eq("c63b tick: escaped backtick inside tick heredoc (bash content [5]; vc74 [])", keep(["x=`cat <<A","a\\` b  ","c`","echo \"[$x]\"","cat <<B","o  ","B"]), []);
eq("c63b tick: two tick heredocs end at one backtick (bash content [1,3,8]; vc74 [])", keep(["x=`cat <<A; cat <<B","a  ","A","b  ","z`","echo \"[$x]\"","echo \"q","#\" <<C","c  ","C"]), []);
eq("c63b tick: backtick closes then reopens on one line (bash content [1,6]; vc74 [])", keep(["x=`echo a` y=`cat <<A","in  ","e`","echo \"[$x][$y]\"","echo \"q","#\" <<C","c  ","C"]), []);
eq("c63b tick: pending opener + quote after backtick close (bash content [1,3]; vc74 [])", keep(["cat <<A; x=`echo 1","2` ; y=\"p  ","q\"","body  ","A","echo \"[$x][$y]\""]), []);
// tree alone (the union hides these): quote tracking is back on after the tick heredoc; a one-line `cat <<A`` opens nothing
const kt = (l) => [...mod.keptLinesTree(l, "shell")].sort((p, q) => p - q);
eq("c63b tree: SHOULD-1R repro — open clears at the backtick, B's body kept (vc74 tree [1,2])", kt(["echo `cat <<A","x`; cat <<A","y","A","echo \"a","#\" <<B","body  ","B","t  "]), [2, 4, 6]);
eq("c63b tree: x=`cat <<A` has no body (vc74 tree [1,2,3])", kt(["x=`cat <<A`","body  ","A","t  "]), []);
eq("c63b tree: cat <<A; x=`echo 1 / echo 2` — A's body starts after the backtick's line (vc74 tree [1,2])", kt(["cat <<A; x=`echo 1","echo 2`","body  ","A","t  "]), [2]);
eq("c63b tree: x=`echo \"a␠␠ — the line ends inside a string in the backtick (vc74 tree [])", kt(["x=`echo \"a  ","b\"`","t  "]), [0]);

// 1.2.28 C63-B2 (rev-vc75 SHOULD-1): a `#` comment inside a backtick that closes later on the same line ends at that
// backtick (bash ends the substitution there; the rest of the line is code again). codeOf blanks the comment to spaces up
// to the backtick and keeps scanning. Ground truth = bash 5.2.21 execution (an older source tree with the
// reviewer's rev-vc75/bashcheck.mjs judge): "bash content" = lines whose trailing blanks change what bash prints.
eq("c63b2 SHOULD-1: B2 row ifcase <<EOF{ ` #| `… (bash content [1,3]; vc75 / vc72 [3])", keep(["ifcase <<EOF{ ` #| `aesac ain!time", "body  ", "EOF", "tail  "]), []);
eq("c63b2 SHOULD-1: x=`echo a;#c`; cat <<EOF{ + body (bash content [1,2,3]; vc75 / vc74 / vc72 [1,2,3,5])", keep(["x=`echo a;#c`; cat <<EOF{", "$HOME_none ", "body  ", "a\\`b  ", "EOF{", "echo t  "]), [5]);
eq("c63b2 SHOULD-1: x=`git rev-parse HEAD # sha`; cat <<EOF + body (bash content [1]; vc75 / vc74 / vc72 [1,3])", keep(["x=`git rev-parse HEAD # sha`; cat <<EOF", "  indented  ", "EOF", "t  "]), [3]);
eq("c63b2 SHOULD-1: rev-vc75 rs7533 script (bash content [7,10,11,12]; vc75 / vc72 [0,10,11,12], vc74 [0])", keep(["x=`cat <<'W'`; echo \"[$x]\" ", "echo a  ", "W  ", "x=`cat <<B", "in ", "B", "`; cat <<'W'", "\t", "W", "x=`echo a;#c`; cat <<EOF{", "$HOME_none ", "body  ", "a\\`b  ", "EOF{", "echo t"]), [0]);
eq("c63b2 codeOf: comment in a closing backtick blanked up to it", mod.codeOf("x=`git rev-parse HEAD # sha`; cat <<EOF"), "x=`git rev-parse HEAD      `; cat <<EOF");
eq("c63b2 codeOf: ;# in a closing backtick blanked up to it", mod.codeOf("x=`echo a;#c`; cat <<EOF{"), "x=`echo a;  `; cat <<EOF{");
eq("c63b2 codeOf: control: no closing backtick on the line → cut as before", mod.codeOf("x=`echo #c"), "x=`echo ");
eq("c63b2 codeOf: control: a comment outside any backtick still cuts the rest", mod.codeOf("echo a #c `x` <<A"), "echo a ");

// 1.2.29 C64-B (scope 2a/2b): `…` and $(…) inside "…" have quotes of their own (bash 5.2.21 runs them inside double
// quotes). Each [new] row's vc75 trim was a REAL wrong trim (bash output changed 3 of 3; an older source tree).
const shT = (l) => planTrim(l, [], { lang: "shell" }).changes.map((c) => c.line);
eq("c64b a1: \"pre `echo \"in␠␠` / `ner\"` post\" — the spaces are the inner string's text", shT(["x=\"pre `echo \"in  ", "ner\"` post\"; echo \"[$x]\""]), []);
eq("c64b a4: \"`echo \"a # b\"`\"; cat <<A — the # is inside the inner string, the heredoc is real", shT(["echo \"`echo \"a # b\"`\"; cat <<A", "body  ", "A"]), []);
eq("c64b a4 codeOf: no comment cut inside `…` in \"…\"", mod.codeOf("echo \"`echo \"a # b\"`\"; cat <<A"), "echo \"`echo \"a # b\"`\"; cat <<A");
eq("c64b a5: \"$(echo \"in␠␠` / `ner\") post\" — $(…) in \"…\" too", shT(["x=\"$(echo \"in  ", "ner\") post\"; echo \"[$x]\""]), []);
eq("c64b b1: `echo \"a $(echo \"b␠␠` / `c\" )␠␠` / `d\"`` — $(…) in a multi-line \"…\" in a backtick", shT(["x=`echo \"a $(echo \"b  ", "c\" )  ", "d\"`; echo \"[$x]\""]), []);
eq("c64b keep: after the nested string closes, trailing blanks are code again", shT(["x=\"`echo 'b c", "b c  ", "'`\" \t", "echo \"[$x]\""]), [2]);
eq("c64b keep: a heredoc after a \"…`…\"…\"…`…\" string is still seen (body kept, opener line trimmed)", shT(["echo \"`echo \"q\"`\" <<E ", "b c  ", "E"]), [0]);
eq("c64b keep: a plain multi-line \"…\" as before", shT(["echo \"a ", "b\"  "]), [1]);
eq("c64b keep: \"a # b\" <<EOF as before (body kept, line after trimmed)", shT(["echo \"a # b\" <<EOF", "x  ", "EOF", "y  "]), [3]);
eq("c64b keep: backtick code lines trimmed as before", shT(["x=`echo a  ", "echo b  ", "`; echo \"[$x]\"  "]), [0, 1, 2]);
eq("c64b keep: a comment inside `…` in \"…\" hides the \" — the backtick ends it, then the heredoc", shT(["x=\"`echo a #\"c", "`\"; cat <<A", "a\t", "A"]), []);
// 1.2.29 C64-B (found by the dqn fuzz's bash check after the first vc76 build): three heredoc edges every earlier version
// (vc72 included) got wrong — each [new] row's vc75 trim was a REAL wrong trim (bash 5.2.21; an older source tree)
eq("c64b j1: unquoted heredoc body `a␠␠\\` joins the next line, so that `A` is no delimiter (body goes on)", shT(["cat <<A", "a  \\", "A", "x  ", "A"]), []);
eq("c64b w1: a quoted delimiter with blanks (<<'W␠␠'): the delimiter line keeps them", shT(["cat <<'W  '", "q", "W  ", "x  "]), [3]);
eq("c64b c2: <<A\\ at the line end — the word goes on on the next line: kept to the end", shT(["cat <<A\\", "a  ", "A", "echo q  "]), []);
eq("c64b keep: quoted delimiter — a body `\\` joins nothing", shT(["cat <<'A'", "a  \\", "A", "x  "]), [3]);
eq("c64b keep: `cat <<A \\` / `| tr a b`: the body starts after the continued line", shT(["cat <<A \\", "| tr a b", "body  ", "A", "y  "]), [4]);
eq("c64b keep: a continued command line before a heredoc is still code", shT(["echo a \\", "  b  ", "cat <<A", "x  ", "A"]), [1]);
// 1.2.29 C64-B2 (rev-vc76 SHOULD-1): bash 5.2.21 compares the JOINED body line with the delimiter (`printf 'cat <<A\n\\\nA\necho
// NOT_BODY\nA\n' | bash` prints NOT_BODY). Ground truth per line: an older source tree + rowsP.mjs (every
// trailing-blank line trimmed alone, 3 runs). Each [new] row's 4f98601e trim was a REAL wrong trim or a missed code line.
eq("c64b2 j2 [new]: `\\` / `A` ends <<A (joined = A), so `echo \"q` … `x␠␠` is inside the string (rev-vc76 R1)", shT(["cat <<A", "\\", "A", "echo \"q", "A", "x  ", "\""]), []);
eq("c64b2 j3 [new]: printf repro — `echo NOT_BODY␠␠` after `\\` / `A` is code", shT(["cat <<A", "\\", "A", "echo NOT_BODY  ", "A"]), [3]);
eq("c64b2 j4 [new]: printf repro — the second `A␠␠` is a command, not body", shT(["cat <<A", "\\", "A", "echo NOT_BODY", "A  "]), [4]);
eq("c64b2 j5 [new]: <<AB — `A\\` / `B` joins to the delimiter", shT(["cat <<AB", "A\\", "B", "echo \"q", "AB", "x  ", "\""]), []);
eq("c64b2 j6 [new]: `A\\` / empty line joins to the delimiter", shT(["cat <<A", "A\\", "", "echo \"q", "A", "x  ", "\""]), []);
eq("c64b2 j7 [new]: <<- strips the tabs of the joined text (`\\t\\` / `\\tA` ends it)", shT(["cat <<-A", "\t\\", "\tA", "echo \"q", "A", "x  ", "\""]), []);
eq("c64b2 j8 [new]: two joins `\\` / `\\` / `A` end it too", shT(["cat <<A", "\\", "\\", "A", "echo \"q", "A", "x  ", "\""]), []);
eq("c64b2 j9 [new]: inside $(…) the joined delimiter ends the heredoc too", shT(["x=$(cat <<A", "\\", "A", "echo \"q", "A", "x  ", "\"", ")", "echo \"[$x]\""]), []);
eq("c64b2 keep: <<- `\\tA\\` / `\\t` is the body line `A\\t` (not the end)", shT(["cat <<-A", "\tA\\", "\t", "x  ", "A", "y  "]), [5]);
eq("c64b2 keep: `x\\` / `y\\` / `A` is the body line `xyA`", shT(["cat <<A", "x\\", "y\\", "A", "z  ", "A", "w  "]), [6]);
eq("c64b2 keep: an even `\\\\` run joins nothing", shT(["cat <<A", "\\\\", "A", "x  ", "A", "y  "]), [3, 5]);

// 1.2.30 C65-B (rev-vc76b gaps): ${…"…"} inside "…" nests its quotes; a heredoc opened in a $(…) inside "…" is real;
// a heredoc word that runs past its line and heredocs waiting for a multi-line backtick are kept ("when unsure, keep").
// Ground truth per line: an older source tree (bash 5.2.21, every trailing-blank line trimmed alone, 3
// runs). Each [new] row's vc76 trim was a REAL wrong trim, or (c2, c3, c11) a code line vc76 kept and bash trims safely.
eq("c65b a1 [new]: ${y:-\"a␠␠ / \"}\" inside \"…\": the spaces are the inner string's text", shT(["x=\"${y:-\"a  ","\"}\"","echo \"[$x]\""]), []);
eq("c65b a2 [new]: ${…\"…\"} over 3 lines: both lines kept", shT(["x=\"${y:-\"a  ","b\"}  ","c\"","echo \"[$x]\""]), []);
eq("c65b a6 [new]: a `}` inside the inner \"…\" doesn't end the ${…}", shT(["x=\"${y:-\"}  ","\"}\"","echo \"[$x]\""]), []);
eq("c65b a9 [new]: a middle line of the inner string is kept", shT(["x=\"${y:-\"a","b  ","c\"}\"","echo \"[$x]\""]), []);
eq("c65b c2 [new]: heredoc in $(…) in \"…\": its body (it's␠␠) is kept, the line after the string is code again", shT(["x=\"$(cat <<A","it's  ","A",")\"","echo \"[$x]\"","y=1  "]), [5]);
eq("c65b c3 [new]: heredoc body with a \" in $(…) in \"…\": body kept, the quote in the body doesn't open a string", shT(["x=\"$(cat <<A","say \"hi  ","A",")\"","echo \"[$x]\"","y=1  "]), [5]);
eq("c65b c11 [new]: \"pre $(cat <<A / b ) \"␠␠ / A / ) post\": body kept, the code after it trimmed", shT(["x=\"pre $(cat <<A","b ) \"  ","A",") post\"","echo \"[$x]\"","z=1  "]), [5]);
eq("c65b d1 [new]: after a backtick heredoc: <<'A / q' (word spans lines) — kept to the end", shT(["x=\"`cat <<EOF \t","#x\\\" ","EOF","`\"; echo \"[$x]\"","x=\"`echo a #\"c ","`\"; cat <<'A","q'","A","cat ${x}<<A \t","x y","A$(("]), []);
eq("c65b d2 [new]: heredocs waiting for a multi-line backtick: its lines are kept", shT(["cat << E `# x `y `","' s","' s  ","E","echo t","x=`cat << E`; echo \"[$x]\"  ","echo a\t","E","cat <<-'W'","\t`","\t\" q","\t \t","\tW"]), []);
eq("c65b d4 [new]: <<'A / q' (the quoted word runs past the line) — kept to the end", shT(["cat <<'A","q'","A","x  ","A","q","y  "]), []);
eq("c65b d7 [new]: <<\"A / B\" (the quoted word runs past the line) — kept to the end", shT(["cat <<\"A","B\"","x  ","A","B","y  "]), []);
eq("c65b a8 keep: an escaped \\${ is plain text: the inner \" ends the string", shT(["x=\"\\${y:-\"a  ","\"}\"","echo \"[$x]\""]), [0]);
eq("c65b a11 keep: a backtick inside ${…} inside \"…\" closes on its line", shT(["x=\"${y:-`echo \"a  `}\"","z=1  ","echo \"[$x]\""]), [1]);
eq("c65b c13 keep: <<\"A\" in $(…) in \"…\": the line after the string is code", shT(["x=\"$(cat <<\"A\"","$y  ","A",")\"","echo \"[$x]\"","w=2  "]), [5]);
eq("c65b d5 keep: <<${x} is a literal word: ends at the line ${x}", shT(["cat <<${x}","a  ","${x}","b  "]), [3]);
eq("c65b d9 keep: a backtick after the word: the heredoc ends at A", shT(["cat <<A `","x  ","`","b  ","A","c  "]), [5]);
eq("c65b k1 keep: plain heredoc as before", shT(["cat <<A","a  ","A","b  "]), [3]);
eq("c65b k2 keep: plain multi-line \"…\" as before", shT(["x=\"a  ","b\"  ","echo \"[$x]\""]), [1]);
eq("c65b k3 keep: heredoc in $(…) as before", shT(["x=$(cat <<A","a  ","A",")  ","echo \"[$x]\""]), [3]);
eq("c65b k4 keep: \"${y:-a}\" on one line is code", shT(["x=\"${y:-a}\"  ","z=1  "]), [0,1]);
eq("c65b k5 keep: \"$(echo a)\" on one line is code", shT(["x=\"$(echo a)\"  ","z=1  "]), [0,1]);
eq("c65b k6 keep: \"${HOME}\" then a heredoc as before", shT(["echo \"${HOME}/x\"  ","cat <<A","b  ","A","c  "]), [0,4]);

// 1.2.31 C66-B (rev-vc77 SHOULD-1, keep-only): an unquoted ${…} is scanned with its nested quotes (open across lines =
// kept, the next line resumes inside it); ${ is a state at command level; $'…' inside ${…} is an ANSI-C string; a case
// in $(…) keeps its pattern `)`s until esac. Ground truth per line: an older source tree (bash 5.2.21, every
// trailing-blank line trimmed alone, 3 runs; 56 probes, 0 wrong trims for vc78, 15 for vc77). R1–R4 = rev-vc77's 4 REAL
// repros (vc77 trimmed a content line there). S7 trims one more line than vc77: `z=1␠␠` is code (bash), vc72 trims it too.
eq("c66b u1 [new]: unquoted multi-line ${B:-\"…␠␠ / …\"}: line 1's spaces are the inner string's text", shT(["y=${B:-\"path/to  ","hello\"}","echo \"[$y]\"","z=1  "]), [3]);
eq("c66b u4 [new]: unquoted ${…\"…\"} inside $(…) over 2 lines: line 1 kept", shT(["y=$(echo ${B:-\"a  ","b\"})","echo \"[$y]\"","z=1  "]), [3]);
eq("c66b u5 [new]: an unquoted multi-line ${…\"…\"} after a closed string: line 1 kept", shT(["msg=\"x\" ${B:-\"a  ","b\"}","echo \"[$msg]\""]), []);
eq("c66b c10 [new]: case … ) inside $(…) inside \"…\": the pattern's ) doesn't end the $(…) (kept until esac)", shT(["x=\"$(case a in a) echo \"q  ","\" ;; esac)\"","echo \"[$x]\"","z=1  "]), [3]);
eq("c66b r1 [new]: rev-vc77 repro 1 (grm 8101): $' inside ${ inside \"…\" is an ANSI-C string (\\' doesn't end it)", shT(["echo \"it${y$'}","\\''`cat '}  ","'\"#h ","-\"'\\)","1'`}\\}\"  ","echo end "]), [4,5]);
eq("c66b r2 [new]: rev-vc77 repro 2 (grm 8102): ${ at command level inside $(…) is its own state", shT(["echo \"\\\"${y/a/$(printf %s 'EOF')}","\" cat <<A | cat \t","\\","\\  ","A","w=\"pre $(ech o cat <<'EOF'  ","${y}","\"q","EOF","$(printf %s ;)$'{\\t') post\"; echo \"[$w]\" \t","y=$(${  y`cat \"{ \t","A\"q``'q \t","  ","'\"b c","x\"#\"`}$'\\\\''#h'); echo \"[$y]\"\t","echo \"tail\""]), [1,9,14]);
eq("c66b r3 [new]: rev-vc77 repro 3 (rsx 8202): a mutated $'{ then an unquoted multi-line ${B:-\"…", shT(["out=\"pre $(cat <<'A B' | cat ","a b\"","A B",") post","x\t\"","echo \"[$out]\"","out=\"$(echo \"$(cat <<'A B'","x","A B",")\")\"  ","echo \"[$out]\"","msg=\"$'{A:-\"${B:-\"path/to ","hello world\"}\"}\"","echo \"[$msg]\""]), [9]);
eq("c66b r4 [new]: rev-vc77 repro 4 (rsx 8202): a ${…} holding << that spans lines", shT(["( echo $'x\\' \t","y' )\t","z=1  ","msg=\"${A:-\"${B:-\"x","a b \t\"}\"}\"","echo \"[$msg]\"","x=`echo \"hello world","it\"`; ca${t <<A  ","a b","A","}echo \"[$x]\""]), [1,2]);
eq("c66b c10b [new]: a multi-line case in $(…) in \"…\": the pattern line's string text is kept", shT(["x=\"$(case a in","  a) echo \"q  ","\" ;;","esac)\"","echo \"[$x]\"","z=1  "]), [5]);
eq("c66b c10d [new]: keep on doubt: `case` as an argument keeps the $(…) open (bash: content)", shT(["x=\"$(echo case a) b  ","c\"","echo \"[$x]\"","z=1  "]), []);
eq("c66b s2 [new]: ${…\"…\"} at command level in $(…) over 2 lines: kept", shT(["x=$(echo ${y:-\"a  ","b\"})","echo \"[$x]\"","z=1  "]), [3]);
eq("c66b s3 [new]: unquoted ${B:-'a␠␠ / b'}: the '…' text is kept", shT(["y=${B:-'a  ","b'}","echo \"[$y]\"","z=1  "]), [3]);
eq("c66b s5 [new]: two-level unquoted ${A:-${B:-\"x␠␠: kept", shT(["y=${A:-${B:-\"x  ","y\"}}","echo \"[$y]\"","z=1  "]), [3]);
eq("c66b s6 [new]: a backtick inside an unquoted multi-line ${…}: kept", shT(["y=${B:-`echo \"a  ","b\"`}","echo \"[$y]\"","z=1  "]), [3]);
eq("c66b s7 [new]: $' inside \"${…}\" with \\': the string now ends on line 1, so `z=1␠␠` (code) is trimmed (bash: line 0 is the only content)", shT(["echo \"${y:-$'a\\'  ","b'}\"","z=1  "]), [2]);
eq("c66b s1 [keep]: a ) inside ${…} inside $(…) on one line: code, trimmed", shT(["x=$(echo ${y:-a)b}  ","z=1  ","echo \"[$x]\""]), [0,1]);
eq("c66b s4 [keep]: an unquoted ${B:-a} that closes on its line: code, trimmed", shT(["y=${B:-a}  ","z=1  "]), [0,1]);
eq("c66b s8 [keep]: a heredoc after a closed ${x}: body kept, tail trimmed", shT(["cat <<A ${x}","a  ","A","b  "]), [3]);
eq("c66b c10c [keep]: case (a) form: the line after esac)\" is code", shT(["x=\"$(case a in (a) echo \"q  ","\" ;; esac)\"","echo \"[$x]\"","z=1  "]), [3]);
eq("c66b c10e [keep]: a closed case … esac in $(…) on one line, then a multi-line string", shT(["x=\"$(case a in a) echo q;; esac)\"  ","y=\"a  ","b\"","echo \"[$x$y]\"","z=1  "]), [0,4]);
eq("c66b c10f [keep]: a top-level case (not in $(…)): unchanged", shT(["case a in","  a) echo \"q  ","\" ;;","esac","z=1  "]), [4]);
// 1.2.31 C66-B (c66b fuzz bash judge, after the first vc78 build): a heredoc word whose text runs on past the line's
// end (an unclosed backtick or quote, a line-end `\`) holds the opener line's blanks — bash 5.2.21 shows them in the
// wanted delimiter (an older source tree; /tmp probes re-run in c66b/rv/w_probes.mjs).
eq("c66b w1 [keep]: fuzz case (vc78 first build trimmed it; vc77 kept it by chance): ...`\" cat <<`\\E | cat␠␠ / ` — the opener line is kept", shT(["echo \"${y:-$'\\nit\\'s'$'\t","\\t\\n'}`echo \"}","\"`\" cat <<`\\E | cat  ","`","E","z=`echo `; echo \"[$z]\"","x=\"\t","${y:+$'\\n'}\"; echo \"[$x]\" ","echo end "]), []);
eq("c66b w2 [new]: cat <<`\\E | cat␠␠ / ` : the blanks are part of the delimiter word", shT(["cat <<`\\E | cat  ","`","E","z=1  "]), []);
eq("c66b w3 [new]: y=$(cat <<`E␠␠ / ` inside $(…): line 1 kept", shT(["y=$(cat <<`E  ","`","E",")","z=1  "]), []);
eq("c66b w4 [keep]: cat <<$(echo␠␠ / A) — bash re-reads a $( word, the blanks don't count: trimmed as before", shT(["cat <<$(echo  ","A)","x  "]), [0]);
eq("c66b w5 [keep]: cat <<$(echo A)␠␠ (closed): trimmed as before", shT(["cat <<$(echo A)  ","x  ","A","z=1  "]), [0]);
// 1.2.32 C67-B (keep-only; ground truth an older source tree on rows67.json, bash 5.2.21, every trailing-blank
// line trimmed alone 3/3: wrong trims vc79 0, vc78 4, vc72 9; rows67b.json j1–j4: vc79 0, vc78 4, vc72 5). (i) a line with a ${…} bash can't read (bad substitution:
// the error quotes the word as typed, a multi-line backtick's text included) keeps every later line that ends with
// something still open; (ii) a heredoc whose delimiter word runs into a line-end `\` keeps the lines while it waits.
eq("c67b b1 [new]: SHIP_REPORT_1.2.31 gap: lines inside a multi-line backtick after ${y\\$} are kept (vc78 trimmed 7, 8)", shT(["echo -","y=$(cat cat <<A | cat  ","$x \t","${y}  ","A","${y%%'","A  ","'`)';'`}${y\\$}`  ","cat <<'A B' | cat ","$x \t'","it's ","A <<AB"," ","`}); echo \"[$y]\"\t","echo $'\\\\a'\t","echo end\t"]), [1]);
eq("c67b b2 [new]: x=${y\\$}`echo a␠␠ / b`␠␠: line 0 is in the error text (kept)", shT(["x=${y\\$}`echo a  ","b`  ","z=1  "]), [1,2]);
eq("c67b b3 [new]: keep on doubt: echo ${a b} `echo␠␠ / x`: line 0 kept", shT(["echo ${a b} `echo  ","x`","z=1  "]), [2]);
eq("c67b h1 [new]: rev-vc77 shared case: x=\"$(cat <<\\A ␉ after a word that ran into `\\`: kept (vc78/vc77/vc72 trimmed 3)", shT(["echo \"`echo \"q\"` $(echo<<'A ' \")\")\" <<A\\","a\\ \" ","A","x=\"$(cat <<\\A \t","a\\ ","A #",")\"; echo \"[$x]\" \t"," ",": # c  "]), []);
eq("c67b b4 [keep]: a good ${y} then a multi-line backtick: as before", shT(["x=${y}`echo a  ","b`  ","z=1  "]), [0,1,2]);
eq("c67b b5 [keep]: a bad ${…} that closes on its line: as before", shT(["x=${y\\$}  ","z=1  "]), [0,1]);
eq("c67b b6 [keep]: an escaped \\${ is no substitution: as before", shT(["x=\\${ y}`echo a  ","b`  ","z=1  "]), [0,1,2]);
eq("c67b b7 [keep]: \"${ y}a␠␠ / b\": the string keeps line 0 as before", shT(["x=\"${ y}a  ","b\"","z=1  "]), [2]);
eq("c67b h2 [keep]: cat <<A\\ / B␠␠ (word AB): as before", shT(["cat <<A\\","B  ","x  ","AB","z=1  "]), []);
eq("c67b h3 [keep]: cat <<'A ␉ / q'␠␠ (quoted word over 2 lines, no `\\`): line 1 trimmed as before", shT(["cat <<'A \t"," q'  ","it ","A","hello world"]), [1]);
eq("c67b j1 [new]: disc judge case: echo a }\\ / #c <<'E␉X'␠␠ — `}#c` is a word, so a heredoc follows: every later line kept (vc78 trimmed 2, 4, 7: content)", shT(["echo a }\\","#c <<'E\tX'  ","a \t","E\t;X","catecho  <<'W  ' ","q'","W  ","printf '%s\\n' q<<A  "]), []);
eq("c67b j2 [new]: echo a\\ / #b <<E / x␠␠ / E: the heredoc body is kept (vc78 trimmed 2: content)", shT(["echo a\\","#b <<E","x  ","E","z=1  "]), []);
eq("c67b j3 [keep]: echo a \\ (blank before) / # c␠␠: a real comment, trimmed as before", shT(["echo a \\","# c  ","z=1  "]), [1,2]);
eq("c67b j4 [keep]: echo a\\ / b␠␠: trimmed as before", shT(["echo a\\","b  ","z=1  "]), [1,2]);
// 1.2.32 C67-B2 (rev-vc79 SHOULD-2 / SHOULD-3, keep-only; ground truth an older source tree = rev-vc79 rj.mjs
// (empty cwd, env -i, PATH = cat only), bash 5.2.21: each [new] row's build1 trim is REAL 3/3, each [keep] row's trims change nothing).
eq("c67b2 k1 [new]: rev-vc79 J2 (SHOULD-2): `echo a` + three backslashes / #c <<'E␉X'␠␠ — an escaped backslash glued to the continuation, so the # line is word text and a heredoc follows: kept (build1 trimmed 1, 2, 4)", shT(["echo a \\\\\\","#c <<'E\tX'  ","q  ","E\tX","z=1  "]), []);
eq("c67b2 k2 [new]: rev-vc79 J9: `echo a` + three backslashes / #c \"␠␠ / x␠␠\": the string opened on line 1 is real (build1 trimmed 1)", shT(["echo a \\\\\\","#c \"  ","x  \"","z=1  "]), []);
eq("c67b2 k3 [new]: rev-vc79 J10: the same with '…' (build1 trimmed 1)", shT(["echo a \\\\\\","#c '  ","x  '","z=1  "]), []);
eq("c67b2 k4 [new]: rev-vc79 J6 (inside a backtick): `}#c` is a word there too, so the heredoc is real (build1 trimmed 1, 2, 5)", shT(["z=`echo a}\\","#c <<E  ","q  ","E","`","echo \"[$z]\"  "]), []);
eq("c67b2 m77 [new]: rev-vc79 SHOULD-3 (m77case): the bad ${ on line 8 sits in a word that began on line 2 — bash prints it whole, so line 4 is content (build1 trimmed 4)", shT(["x=\" \"","\"; echo \"[$x]\"","x=\"$(","${y#\\'$' \t","'\\\"}$(( 2<<1 )))`echo itcat <<-A \t","'\\","\tA","b c`}\"; echo \"[$x]\" \t","echo \"${y\" \t","$(b cq-)\\}\"}\" cat <<-A","\"q","$(echo z)","\tA\t","echo \"tail\" \t"]), []);
eq("c67b2 k6 [keep]: `echo a` + two backslashes (even run: no continuation) / #c␠␠: a comment line, trimmed as before", shT(["echo a \\\\","#c  ","z=1  "]), [1,2]);
eq("c67b2 k7 [keep]: in a backtick, `echo a` + blank + one backslash / # c␠␠: a real comment, trimmed as before", shT(["z=`echo a \\","# c  ","`","z=1  "]), [1,3]);
eq("c67b2 k10 [keep]: a bad ${ y} with nothing open before it: the earlier line is trimmed as before", shT(["x=1  ","echo ${ y}  ","z=1  "]), [0,1,2]);
// 1.2.33 C68-B (rev-vc79b NIT-4 + the c67b2 jS case, keep-only; ground truth an older source tree on probes68.json,
// bash 5.2.21, fresh empty cwd per run, env -i, PATH = cat only). [new] rows fail on vc79's trim.js by design.
eq("c68b k1 [new]: rev-vc79b NIT-4: in a backtick, `echo b c` + two backslashes — bash halves them, the inner shell sees a continuation, `#c << E` is word text and a heredoc follows: kept (vc79 trimmed 1–4; bash: 2, 3 are content)", shT(["z=`echo b c\\\\", "#c << E  ", "q \t", "x y ", "`\t ", "echo \"[$z]\""]), []);
eq("c68b k2 [new]: NIT-4 with six backslashes (6 ≡ 2 mod 4): the same continuation (vc79 trimmed 1–4)", shT(["z=`echo b c\\\\\\\\\\\\", "#c << E  ", "q \t", "x y ", "`\t ", "echo \"[$z]\""]), []);
eq("c68b k3 [new]: c67b2 jS case (trimmed by every build back to vc72): a heredoc inside a backtick ends at the backtick and a bad ${y$'…'} follows in the same word — bash prints the word whole, so lines 0 and 1 are content (vc79 trimmed 0, 1)", shT(["echo \\\"`  ", "cat <<\\E  ", "E \t", "`${y$'\\n \t", "'}\t", "\" cat <<\"EOF\" | cat", "\"q", "$(echo z)", "EOF\t", "printf   '%s\\n' x"]), []);
eq("c68b k4 [new]: the jS shape reduced: `x=\\`␠␠` / heredoc in the backtick / `\\`${ y}` — lines 0, 1 kept (vc79 trimmed 0, 1)", shT(["x=`  ", "cat <<\\E  ", "E \t", "`${ y}  ", "z=1  "]), []);
eq("c68b k5 [new]: a backtick heredoc ended by `\\`${a b}`: line 0 is in the bad word (vc79 trimmed 0)", shT(["echo `cat <<E  ", "b  ", "`${a b}", "z=1  "]), []);
eq("c68b k6 [keep]: in a backtick, four backslashes (4 ≡ 0 mod 4): no continuation for the inner shell, `#c` is a comment — trimmed as before", shT(["z=`echo b c\\\\\\\\", "#c << E  ", "q \t", "x y ", "`\t ", "echo \"[$z]\""]), [1, 2, 3, 4]);
eq("c68b k7 [keep]: outside a backtick, two backslashes: no continuation — trimmed as before", shT(["echo a\\\\", "#c << E  ", "q \t", "E", "z=1  "]), [1, 2, 4]);
eq("c68b k8 [keep]: a backtick heredoc ended by a GOOD `\\`${y}`: nothing bad, trimmed as before", shT(["x=a`  ", "cat <<E  ", "E", "`${y}  ", "echo \"[$x]\"  "]), [0, 1, 3, 4]);
eq("c68b k9 [keep]: in a backtick, one backslash glued (vc79 rule iii): kept as before", shT(["z=`echo b c\\", "#c << E  ", "q \t", "x y ", "`\t ", "echo \"[$z]\""]), []);
// 1.2.33 C68-B2: the c68b fuzz judge (rv/fz/jS0, jS1: the two real wrong trims left, shared by every build since vc72) +
// probes68b.json (rj2 judge: k10–k13 real, k14/k15 not real)
eq("c68b k10 [new]: a line ending inside a backtick with blanks after two backslashes — bash halves the run, so the trimmed line would end in a continuation for the inner shell: kept (every build since vc72 trimmed 0)", shT(["x=`echo a\\\\ ", "b`", "echo \"[$x]\""]), []);
eq("c68b k11 [new]: the same with six backslashes (6 ≡ 2 mod 4): kept (vc79 trimmed 0)", shT(["x=`echo a\\\\\\\\\\\\ ", "b`", "echo \"[$x]\""]), []);
eq("c68b k12 [new]: c68b jS0 judge case: `␉`A` opens a backtick, `a` + two backslashes + blank ends inside it — kept (vc79 trimmed 1, 5, 6; bash: 5 is content)", shT(["echo \"#a`echo b`c\"", "cat <<-A \t", "\t\\", "\tA", "\t`A", "a\\\\ ", "cat <<-A  ", "\ta\\\\\\\\`  ", "\tA", "\t<<-AA", "A  "]), [1, 6]);
eq("c68b k13 [new]: c68b jS1 judge case: a heredoc opened in a backtick, its body line `x` + two backslashes + blank — kept (vc79 trimmed 0, 2, 4; bash: 2 is content)", shT(["A : # c\t", "cat <`<A", "x\\\\ ", "A", "`; ", ": # c"]), [0, 4]);
eq("c68b k14 [keep]: in a backtick, four backslashes then a blank (4 ≡ 0 mod 4): still trimmed as before", shT(["x=`echo a\\\\\\\\ ", "b`", "echo \"[$x]\""]), [0]);
eq("c68b k15 [keep]: in $( ), two backslashes then a blank (no halving there): still trimmed as before", shT(["x=$(echo a\\\\ ", "b)", "echo \"[$x]\""]), [0]);
// 1.2.34 C69-B (rev-vc80 NIT-3 + the 3 shapes in SHIP_REPORT_1.2.33 known gaps, keep-only; ground truth
// an older source tree on probesX.json, bash 5.2.21, fresh empty cwd per run, env -i, PATH = cat only).
// [new] rows fail on vc80's trim.js (66e42c3d) by design.
eq("c69b k1 [new]: rev-vc80 NIT-3 X15: a NESTED backtick, `a` + four backslashes + blank — bash halves the run once per level (4 ≡ 4 mod 8 at depth 2), a continuation for the innermost shell: kept (vc80 and vc72 trimmed 0; bash: 0 is content)", shT(["x=`echo \\`echo a\\\\\\\\ ","b\\``","echo \"[$x]\""]), []);
eq("c69b k2 [new]: X15 at depth 3 (eight backslashes, 8 ≡ 8 mod 16): kept (vc80 trimmed 0; bash: 0 is content)", shT(["x=`echo \\`echo \\\\\\`echo a\\\\\\\\\\\\\\\\ ","b\\\\\\`\\``","echo \"[$x]\""]), []);
eq("c69b k3 [new]: c68b jL0 judge shape (shared since vc72): `cat <` + a backtick text over 8 lines — bash says \"`…`: ambiguous redirect\" with the word as typed, so its blanks are content: only line 8 trimmed (vc80 trimmed 1, 3, 4, 8; bash: 1, 3–6 are content)", shT(["cat <`<'E\tX'","x\\\\\\\\ ","E\tX"," # ","cat <<\"W \"  ","\"\\\\ \t","$(W  \t","#`","W "]), [8]);
eq("c69b k4 [new]: c68b jS0 judge shape (shared since vc72): `$($((1 #<< 2))…` — bash prints \"bad substitution: no closing `)` in $((1 #<< 2))…\" over later lines: that line and every later one kept (vc80 trimmed 0–2; bash: 0–3 are content)", shT(["y=$($((1 #<< 2))\"`cat cat <<'A B' | cat  ","} ","\\A B ","'it${\t","'#`\"  ","); echo \"[$y]\"  ","printf '%s\\n' x"]), []);
eq("c69b k5 [new]: c68b jS0 judge shape (shared since vc72): `cat <` + a backtick from line 1 to line 10 (\"ambiguous redirect\" prints it whole): only line 10 trimmed (vc80 trimmed 1, 4, 10; bash: 1, 2, 4 are content)", shT(["echo \"a`echo$' b`c\"","cat <`<\\\\A\t","\"\\\\ ","A\"","#x \t","A","cat <<'W' <<\\\\A \\\\","| cat","A \t","W","`  cat ","A","echo t"]), [10]);
eq("c69b k6 [keep]: a redirection to a backtick that closes on its line: nothing open after it, trimmed as before", shT(["cat >`echo f`  ","z=1  "]), [0,1]);
eq("c69b k7 [keep]: `$((16#ff))` (a `#` after a digit is a base, not a comment): trimmed as before", shT(["echo $((16#ff))  ","z=1  "]), [0,1]);
eq("c69b k8 [keep]: a heredoc `<<A` is not a redirection target: body kept, the rest trimmed as before", shT(["cat <<A","b  ","A","z=1  "]), [3]);
eq("c69b k9 [keep]: a here-string `<<<` to a backtick: trimmed as before", shT(["cat <<<\"`echo a`\"  ","z=1  "]), [0,1]);
eq("c69b k10 [new]: c69b judge jL0 (shared since vc72): `echo a >|$(echo f` … `z=$(( 2 #<< 2))` — bash's \"no closing `)'\" text starts above the `#`: lines 0–10 (the `$(` command around it) kept, 11 trimmed (1.2.34 C69-F; build 2 kept every line; vc80 trimmed 1–4, 6, 9–11; bash: 4, 6 are content)", shT(["echo a >|$(echo f", "#x  ", " # ", "x \t", "` \t\t", "echo b c", "echo x\t", "z=$(( 2 #<< 2)) | cat", "b c", "` \t", ")\t", "echo \"[$y]\" \t"]), [11]);
eq("c69b k11 [new]: c69b judge jL1 (shared since vc72): a backtick heredoc above `y=$($((1 # c`: lines 1–9 kept (vc80 trimmed 0–5, 7, 9; bash: 1–4 are content). 1.2.35 C70-B [c70b-new]: the `$((` sits in the QUOTED `<<'A B'` body (literal), so only line 0 (the command line, not content: C70-B probe Q8) is trimmed now; the body lines stay kept", shT(["echo `$((16#ff))\"`cat <<'A B'  ", "A ", "`  ", ")\t", "echo \"[$y]\" ", "y=$($((1 # c | cat ", "}", ") ", ")", "echo \"[$y]\")\t"]), [0]);
eq("c69b k12 [new]: c69b judge jL1 (shared since vc72): `cat &>$(echo f` … `z=$(( 2 #<< 2))`: lines 4–13 (the `$(` command) kept, 2 trimmed (1.2.34 C69-F; build 2 kept every line; vc80 trimmed 2, 6, 10, 12, 13; bash: 6 is content)", shT(["x=`echo \\`echo a\\\\\\\\\\ ", "b`", "E ", "echo \"[$x]\"", "cat &>$(echo f", "`", " # ", "q r", "` cat", "echo }", "z=$(( 2 #<< 2)) | cat\t", "#h", "A B  ", ")\t", "echo \"[$y]\""]), [2]);
eq("c69b k13 [keep]: arithmetic with no `#` comment (`$(( 2 * 3 ))`, `$((16#ff))`): trimmed as before", shT(["echo $(( 2 * 3 ))  ","echo $((16#ff))  ","z=1  "]), [0,1,2]);
eq("c69b k14 [keep]: a `#` comment after `$(( ))` closed on its line is a comment, not ARITH_HASH: trimmed as before", shT(["echo $((1+2)) # c  ","z=1  "]), [0,1]);
eq("c69b k15 [new]: c69b judge fz2 jL0 (shared since vc72): `echo $(( (1)# c` runs on to `))` 3 lines down — bash's error prints the arithmetic text with its blanks: lines 4–8 (still open at the end) kept, 1–3 trimmed (1.2.34 C69-F; build 2 kept every line; vc80 trimmed 0–4; bash: 4 is content)", shT(["x=`echo \\`echo a\\\\\\\\\\\\\\\\  ", "b\\` ", "\\`` \t", "echo \"[$x]\"  ", "echo $(( (1)# c` \t", "x \t\"", "`${", "))", "echo \"[$y]\"  "]), [1,2,3]);
eq("c69b k16 [keep]: `$((` closed on its line (`x=$(( 1 + 2 ))  `), and `$( (cmd) )` with a blank: trimmed as before", shT(["x=$(( 1 + 2 ))  ","y=$( (echo a) )  ","z=1  "]), [0,1,2]);
// 1.2.34 C69-F (rev-vc81 SHOULD-2 / NIT-1): the `$((` keep narrowed from the whole file to the command around the hit
// (arithSpans); REDIR_SUB counts only an OPENING backtick; planTrim answers `held` (kept lines that end in blanks).
// Tags here are against build 2 (9d3e17cd): [new] = its answer differs. A vc80 CONTROL also fails f16 (no REDIR_SUB
// in vc80) and the rows where vc80 trims more or has no `held`.
// Each n row judged with bash 5.2.21 (an older source tree the trimmed lines are not content).
eq("c69f f1 [new]: H1 legit multi-line `total=$((` / `1 + 2` / `))`: only the arithmetic's lines kept, line 3 trimmed (build 2 kept every line; vc80 trimmed 0, 1, 3)", shT(["total=$((  ", "  1 + 2  ", "))", "echo \"[$total]\"  "]), [3]);
eq("c69f f2 [new]: H9 `x=$(( 1 +` / `2 ))`: lines 0–1 kept, 2 trimmed", shT(["x=$(( 1 +  ", " 2 ))  ", "echo \"[$x]\"  "]), [2]);
eq("c69f f3 [new]: T1 control — plain lines, a multi-line `v=$((` in the middle, plain lines after: every plain line trimmed, the 3 arithmetic lines kept", shT(["echo a  ", "echo b  ", "v=$((  ", "  2 * 3  ", "))", "echo \"[$v]\"  ", "echo c  "]), [0,1,5,6]);
eq("c69f f4 [new]: H3 `$((` inside a comment is no hit: trimmed as vc80", shT(["# usage: x=$((n+1  ", "echo hi  ", "z=1  "]), [0,1,2]);
eq("c69f f5 [new]: H6 `$((` inside '…' is no hit: trimmed as vc80", shT(["echo 's/$((/X/'  # note  ", "echo hi  ", "z=1  "]), [0,1,2]);
eq("c69f f6 [new]: H2 `$((echo a; echo b) | cat)` closes on its line (paren depth): trimmed as vc80", shT(["n=$((echo a; echo b) | cat)  ", "echo \"[$n]\"  "]), [0,1]);
eq("c69f f7 [new]: zsh `${(#)$(( #pri + 1 ))}` (the corpus _todo.sh shape): only that command's line kept", shT(["f() {  ", "  pri=${(#)$(( #pri + 1 ))}  ", "}  ", "echo a  "]), [0,2,3]);
eq("c69f f8 [new]: F3 one-line `x=$(( 1 #c ))`: its line kept, the next line trimmed (build 2 kept 1 on)", shT(["echo a  ", "x=$(( 1 #c ))  ", "echo b  "]), [0,2]);
eq("c69f f9 [new]: F6 `$(( #x ))` in a quoted heredoc body: the line after trimmed. 1.2.35 C70-B [c70b-new] (rev-vc81b NIT-3): the body is literal, so the `cat <<'E'` line is trimmed too (= vc80; bash: not content, probes A10 / Q1)", shT(["cat <<'E'  ", "$(( #x ))  ", "E", "echo a  "]), [0,3]);
// 1.2.35 C70-B (rev-vc81b NIT-3): a `$((` in a QUOTED heredoc body (literal text) no longer keeps the heredoc's command
// line; the body lines stay kept. [new] = vc81 (bbd13521) keeps that line; [keep] = same answer as vc81. Each row judged
// with bash 5.2.21 (an older source tree real wrong trims n 0; the known-bad CONTROL slot is flagged).
eq("c70b q1 [new]: `<<\"E\"` body with an open `$((`: line 0 trimmed (probe Q3)", shT(["cat <<\"E\"  ", "x $((1  ", "E", "echo a  "]), [0,3]);
eq("c70b q2 [new]: `<<\\E` body with an open `$((`: line 0 trimmed (probe Q4)", shT(["cat <<\\E  ", "x $((1  ", "E", "echo a  "]), [0,3]);
eq("c70b q3 [new]: `<<-'E'` tab body: line 0 trimmed (probe Q6)", shT(["cat <<-'E'  ", "\t$(( 1 +  ", "\tE", "echo a  "]), [0,3]);
eq("c70b q4 [new]: `<<'E' | cat` with the zsh `$(( #pri + 1 ))` shape in the body: line 0 trimmed (probe Q7)", shT(["cat <<'E' | cat  ", "n=$(( #pri + 1 ))  ", "E", "echo a  "]), [0,3]);
eq("c70b q5 [new]: `<<E\"\"` (any quoting makes the body literal): line 0 trimmed (probe Q10)", shT(["cat <<E\"\"  ", "y $(( #a  ", "E", "echo a  "]), [0,3]);
eq("c70b q6 [new]: `<<'$((E'` (the `$((` is in the quoted word, A13): line 0 trimmed (probe Q2)", shT(["cat <<'$((E'  ", "a  ", "$((E", "echo b  "]), [0,3]);
eq("c70b q7 [keep]: an UNQUOTED `<<E` body with `$((` still keeps its command line", shT(["cat <<E  ", "x $((1  ", "E", "echo a  "]), [3]);
eq("c70b q8 [keep]: a \"…\" word holding `$` (`<<\"$E\"`, bash parses it) keeps as before", shT(["cat <<\"$E\"  ", "x $((1  ", "$E", "echo a  "]), [3]);
eq("c70b q9 [keep]: a word whose quote never closes (`<<'E`) keeps every line as before", shT(["cat <<'E  ", "x $((1  ", "E'", "E", "echo a  "]), []);
eq("c70b q10 [new]: `x=$(cat <<'E'` … `)`: line 0 trimmed, the `)` line still kept (probe Q5)", shT(["x=$(cat <<'E'  ", "$(( #x ))  ", "E", ")  ", "echo \"[$x]\"  "]), [0,4]);
eq("c70b q11 [new]: held drops by 1 on the f9 shape (the command line is trimmed now)", JSON.stringify(planTrim(["cat <<'E'  ", "$(( #x ))  ", "E", "echo a  "], [], { lang: "shell" })), JSON.stringify({ changes: [{ line: 0, from: 9, to: 11 }, { line: 3, from: 6, to: 8 }], lines: 2, cont: 0, held: 1, scope: "all" }));
eq("c69f f10 [new]: F10 `$((1 #c))` inside a multi-line `$(`: the whole `$(` kept, the line after trimmed", shT(["y=$( echo a  ", "  $(( 1 #c ))  ", "  )  ", "echo \"[$y]\"  "]), [3]);
eq("c69f f11 [new]: F4 — after `$(echo $(( 1 #c )) 'q` this reader is still inside the quote where bash's text ended: every later line kept (bash: line 3 is content; vc80 trimmed it)", shT(["echo a  ", "y=$(echo $(( 1 #c )) 'q  ", "r  ')  ", "echo 'a  ", "b'  ", "echo z  "]), [0]);
eq("c69f f12 [new]: F5 `x=$(( 1 #c )) \"` + an apostrophe inside the string: every later line kept (bash: line 4 is content; vc80 trimmed it)", shT(["echo a  ", "x=$(( 1 #c )) \"  ", "it's  ", "\"  ", "echo 'a  ", "b'  "]), [0]);
eq("c69f f13 [keep]: bare `((cmd` (a nested subshell, /usr/bin/zdiff shape) is no `$((` hit: trimmed as vc80", shT(["x=$(  ", "  ((echo a  ", "  echo b) | cat)  ", ")  ", "z=1  "]), [0,1,2,3,4]);
eq("c69f f14 [new]: NIT-1 tzselect shape: `` <\"$f\"` `` closes the backtick (no redirection into a substitution): lines 0–1 trimmed down to `\\ ` as vc80", shT(["x=`echo \\  ", "  a \\  ", "  b </dev/null`", "echo \"[$x]\"  "]), [0,1,3]);
eq("c69f f15 [new]: NIT-1 the `\\ ` repair kept", applyTrim(["x=`echo \\  ", "  a \\  ", "  b </dev/null`"], planTrim(["x=`echo \\  ", "  a \\  ", "  b </dev/null`"], [], { lang: "shell" })), ["x=`echo \\ ", "  a \\ ", "  b </dev/null`"]);
eq("c69f f16 [keep]: NIT-1 an OPENING backtick after a closed `…` on the line (`echo `echo a`; cat <`echo f` …) still keeps lines 0–1 (REDIR_SUB; vc80 trimmed 0–3)", shT(["echo `echo a`; cat <`echo f  ", "b  ", "`  ", "z=1  "]), [2,3]);
eq("c69f f17 [new]: held — a heredoc body line with blanks is kept and counted, nothing else to trim", JSON.stringify(planTrim(["cat <<E", "a  ", "E"], [], { lang: "shell" })), JSON.stringify({ changes: [], lines: 0, cont: 0, held: 1, scope: "all" }));
eq("c69f f18 [new]: held counted next to trimmed lines (H1: 2 kept, 1 trimmed)", [planTrim(["total=$((  ", "  1 + 2  ", "))", "echo \"[$total]\"  "], [], { lang: "shell" }).lines, planTrim(["total=$((  ", "  1 + 2  ", "))", "echo \"[$total]\"  "], [], { lang: "shell" }).held], [1, 2]);
eq("c69f f19 [keep]: held absent when 0 (1.2.23 shape)", "held" in planTrim(["z  ", "y"], [], { lang: "shell" }), false);
eq("c69f f20 [keep]: held: a kept line ending in a lone `\\ ` (nothing to take) is not counted", "held" in planTrim(["cat <<E", "a\\ ", "E"], [], { lang: "shell" }), false);
eq("c69f f21 [new]: held in a selection: only the selected lines are counted", planTrim(["cat <<E", "a  ", "b  ", "E"], [sel(1, 0, 1, 2)], { lang: "shell" }).held, 1);
eq("c69f f22 [new]: c69f judge jO4 (shared vc80 + vc72): a heredoc delimiter `$((EOF␉` opens arithmetic that runs on into the next lines — its line kept, `cat <<\\A␠␠` (line 6) trimmed as vc80 (build 2 kept every line; vc80 trimmed 6, 9; bash: 9 is content)", shT(["cat }<<-A", "WA ", "\\", "A", "a\\", "A", "cat <<\\A  ", ")\"\t", "A", "cat << $((EOF\t", ")x\\ ", "EOF\t", "|)", "EOF"]), [6]);

// 1.2.35 C70-F (rev-vc82 SHOULD-3): the quoted-heredoc exemption fires only on a REAL heredoc (clean opener line, body on
// the very next line). r1–r4 are the reviewer's 4 judge cases (an older source tree; bash 5.2.21: the
// build #1 trim was REAL 3/3 — `<<'F'` inside `(( ))` / after a broken backtick is no heredoc): nothing trimmed, held as
// vc81 (build #1 edb462a0 trimmed attr131 line 12 and line 0 of the others, so these [new] rows fail on it). r5–r9 [keep]
// pin the real heredoc forms `<<'E'`, `<<"E"`, `<<\E`, `<<-'E'` and a selection: still [0, 3] / [0] held 1, exactly as
// build #1 (and one line more than vc81, which trimmed [3] held 2 / [] held 2).
const shTH = (l, r = []) => { const p = planTrim(l, r, { lang: "shell" }); return [p.changes.map((c) => c.line), p.held || 0]; };
eq("c70f r1 [new]: rev-vc82 attr131 — `z=`cat << 'E' | cat` after a broken backtick heredoc: line 12 kept (build #1 trimmed 12)", shTH(["cat <<-E\t","$((q","","q"," \t","v=$((16#","x=$(( ))\t","\tE  ","z=`","cat <<E ","$(\techo $((\t ","E","`))\t","echo $((2))   ","z=`cat << 'E' | cat"," ","a #c\t ","a\\ ))\t","y=$(( 1 + ","E OF","` \t","echo a "]), [[], 14]);
eq("c70f r2 [new]: rev-vc82 attr249 — `z=`cat <<E\"\" ))␉` (the heredoc is inside a backtick that never closes there): line 0 kept (build #1 trimmed 0)", shTH(["z=`cat <<E\"\" ))\t","a\\ ","E ","F","'2 )) \t","`<<'E' ","echo $((2))","(cat <<E\\ \\\t","\"E\"   ","plain\t","$(( (1)# c","F","]] \t","}","2 ))","cat <<-'' <<'F'\t","A  ","'E' ","\t","\\F ","\\ ","F","echo \"a\t"]), [[], 13]);
eq("c70f r3 [new]: rev-vc82 attr268 — `(( v = 1 <<\"`E`\" <<'F'␉`: `<<` is a shift inside `(( ))`, no heredoc: line 0 kept (build #1 trimmed 0)", shTH(["(( v = 1 <<\"`E`\" <<'F'\t","F ","2 )) \t","cat <<E\\X <<F \t"," \t","x $((1  ","${EX","p\tlain","<<-'E'\tF\t","F","x=$((` 1 + \t",": #c  "]), [[], 9]);
eq("c70f r4 [new]: rev-vc82 attr324 — `(( v = 1 <<\\$E ]␉`: a shift inside `(( ))`: line 0 kept (build #1 trimmed 0)", shTH(["(( v = 1 <<\\$E ]\t"," ","A\t","$E ",": #c","A \t","2 ))   ","echo a<< \"E\\\"\" | cat","\\","E","esac\t","F  ","fi ","f() { cat <<\"E\" ]]","E","echo a  ","]]\t","echo $(( #a ))"]), [[], 11]);
eq("c70f r5 [keep]: real `<<'E'` body with an open `$((`: [0, 3] held 1 (= build #1; vc81 [3] held 2)", shTH(["cat <<'E'  ", "x $((1  ", "E", "echo a  "]), [[0, 3], 1]);
eq("c70f r6 [keep]: real `<<\"E\"`: [0, 3] held 1 (= build #1)", shTH(["cat <<\"E\"  ", "x $((1  ", "E", "echo a  "]), [[0, 3], 1]);
eq("c70f r7 [keep]: real `<<\\E`: [0, 3] held 1 (= build #1)", shTH(["cat <<\\E  ", "x $((1  ", "E", "echo a  "]), [[0, 3], 1]);
eq("c70f r8 [keep]: real `<<-'E'` with a tab-indented body and delimiter: [0, 3] held 1 (= build #1)", shTH(["cat <<-'E'  ", "\tx $((1  ", "\tE", "echo a  "]), [[0, 3], 1]);
eq("c70f r9 [keep]: real `<<'E'`, selection lines 0–1: [0] held 1 (= build #1; vc81 [] held 2)", shTH(["cat <<'E'  ", "x $((1  ", "E", "echo a  "], [sel(0, 0, 1, 2)]), [[0], 1]);
// 1.2.35 C70-F2 (rev-vc82b SHOULD-2): rows that catch the two mutants the fuzz generators of C70-F missed (rev-vc82b
// rows_mut.json). q3a/q3b: delimiter words the two readers end differently, then a later normal hit — the skipped opener
// must be re-added (mq3, no qSkip re-add, trims line 0); the keptLinesTree ORDER pins where it comes back. nt1/nt2: a
// closed nested backtick, then a fresh open backtick with `\\\\␠␠` — the nestTick watermark must honour clr (mnt,
// `ntLast >= 0`, keeps line 2).
const shTK = (l) => [planTrim(l, [], { lang: "shell" }).changes.map((c) => c.line), [...mod.keptLinesTree(l, "shell")]];
eq("c70f2 q3a [keep]: `<<\"E\\\"\"` (readers end it differently) then a later `$((`: nothing trimmed, opener re-added (mq3 trims 0)", shTK(["<<\"E\\\"\"  ", "$((", "E\\\"", "$(("]), [[], [1, 2, 0, 3]]);
eq("c70f2 q3b [keep]: `cat <<\"E\\\"\"` … `E\"` then `echo a␠␠`: nothing trimmed, opener re-added (mq3 trims 0)", shTK(["cat <<\"E\\\"\"  ", "x $((1", "E\\\"", "y $((1 #c", "E\"", "echo a  "]), [[], [1, 2, 0, 3, 4, 5]]);
eq("c70f2 nt1 [keep]: a closed nested backtick before clr does not count for a later open backtick: line 2 trimmed (mnt keeps it)", shT(["x=`echo \\`echo a\\` b`", "echo ok", "v=`echo a\\\\\\\\  ", "b`"]), [2]);
eq("c70f2 nt2 [keep]: `echo \\``, then a fresh open backtick with `a\\\\\\\\␠␠`: line 2 trimmed (mnt keeps it)", shT(["echo \\`", "v=`", "a\\\\\\\\  ", "`"]), [2]);
// 1.2.35 C70-F2 (rev-vc82b SHOULD-1): `<<` inside `$[ … ]` is a shift for bash, no heredoc (bash 5.2.21: the blanks show in
// its "bad substitution" text), also when the `$[` opened on an earlier line (br1/br2: a case rev-vc82b's line-local fix
// still trimmed). From the first `$[` line on, no opener counts as a quoted heredoc: as vc81. [new] rows fail on build #2
// ac0a3ec7 (it trimmed the opener). br4 is the cost (a closed `$[1+1]` above a real heredoc: vc81's result, build #2
// trimmed one line more); br3 [keep] pins a `$\`-split `$[` (already kept); br5 moved to C70-F3 below (now kept, as vc81).
eq("c70f2 db_A [new]: `echo $[ 1 <<'2'␠␠` / `$(( #x ))` / `2 ]`: line 0 kept (build #2 trimmed 0)", shTH(["echo $[ 1 <<'2'  ", "$(( #x ))", "2 ]"]), [[], 1]);
eq("c70f2 db_C [new]: `x=$[ 1 <<'2'␠␠` / `+ $(( #x ))` / `]`: line 0 kept (build #2 trimmed 0)", shTH(["x=$[ 1 <<'2'  ", "+ $(( #x ))", "]", "echo $x"]), [[], 1]);
eq("c70f2 br1 [new]: `$[` opened on the line ABOVE (`echo $[ 1 +` / `1 <<'2'␠␠`): line 1 kept (build #2 and the line-local fix trimmed 1)", shTH(["echo $[ 1 +", "1 <<'2'  ", "$(( #x ))", "2 ]", "echo after"]), [[], 1]);
eq("c70f2 br2 [new]: `x=$[ 1 +` / `  2 <<\"E\"␠␠`: line 1 kept (build #2 trimmed 1)", shTH(["x=$[ 1 +", "  2 <<\"E\"  ", "$(( #x ))", "E ]", "echo a  "]), [[], 2]);
eq("c70f2 br3 [keep]: a `$[` split by a continuation (`echo $\\` / `[ 1 <<'2'␠␠`): line 1 kept (= build #2, vc81)", shTH(["echo $\\", "[ 1 <<'2'  ", "$(( #x ))", "2 ]"]), [[], 1]);
eq("c70f2 br4 [new]: the cost — a closed `$[1+1]` above a real `<<'E'`: the opener is kept as vc81 ([4] held 2; build #2 [1, 4])", shTH(["echo $[1+1]", "cat <<'E'  ", "x $((1  ", "E", "echo a  "]), [[4], 2]);
// 1.2.35 C70-F3 (rev-vc82c MUST-1 / NIT-1): any `$[` on the opener's line gives the exemption up too: a `$[` AFTER the
// opener that stays open moves bash's body below the `$[`'s end (br6/br7, bash 5.2.21: the opener's blanks show in the
// "bad substitution" text). [new] rows fail on build #3 2360f7df. br5 is the cost (a closed `$[ 1 ]` after a real
// opener: vc81's result again). br8/br9 pin the `$\` clause (a mutant without it trims line 2): br8 is a real `$[` split
// by `$\` above a clean opener line (bash 5.2.21 shows line 2's blanks in its error), br9 the over-keep (`a$\` / `b`).
eq("c70f3 br5 [new]: a closed `$[` AFTER the opener on its line (`cat <<'E' $[ 1 ]`): the opener is kept as vc81 ([3] held 2; build #3 [0, 3] held 1)", shTH(["cat <<'E' $[ 1 ]  ", "x $((1  ", "E", "echo a  "]), [[3], 2]);
eq("c70f3 br6 [new]: `cat <<'E'; echo $[ 1 +␠␠` — the `$[` runs on, the body is not the next line: line 0 kept (vc81; build #3 [0])", shTH(["cat <<'E'; echo $[ 1 +  ", "$(( #x ))", "E", "2 ]"]), [[], 1]);
eq("c70f3 br7 [new]: `cat <<'E' $[ 1 +␠␠` / `$(( #x ))` / `E ]`: line 0 kept (vc81; build #3 [0])", shTH(["cat <<'E' $[ 1 +  ", "$(( #x ))", "E ]"]), [[], 1]);
eq("c70f3 br8 [keep]: `echo $\\` / `[ 1 +` / `cat <<'E'␠␠`: a `$[` split by `$\\` holds the opener line: line 2 kept (= build #3, vc81; no-`$\\` mutant trims 2)", shTH(["echo $\\", "[ 1 +", "cat <<'E'  ", "$(( #x ))", "E ]"]), [[], 1]);
eq("c70f3 br9 [keep]: `echo a$\\` / `b` above a real `<<'E'␠␠`: the over-keep of the `$\\` clause, line 2 kept (= build #3, vc81; no-`$\\` mutant trims 2)", shTH(["echo a$\\", "b", "cat <<'E'  ", "$(( #x ))", "E"]), [[], 1]);

// 1.2.34 C69-F2 (rev-vc81b NIT-2): Trim speed on big shell files. arithSpans in b6bf134c (build 4) was quadratic under
// one long `$((` stretch: 20k lines took 6–31 s in node (vc80 ≤ 0.2 s), and a phone WebView is slower still. Each case
// must plan in under a fixed budget (best of 2 runs; default 2000 ms, TRIM_SPEED_BUDGET_MS to change it). C69-F2 tree in
// node on the dev VM (shared CPU, under fuzz load): s1 104 ms, s2 136 ms, s3 521 ms; build 4: s1 23.4 s, s2 17.5 s.
// A CONTROL on build 4's trim.js fails rows s1 and s2 (only these: [speed]).
// 1.2.35 C70-B (rev-vc81c NIT-1/NIT-2/NIT-3): s4 (P8: 20k redirect-into-backtick lines under one open `"$(`; bbd13521
// ~2.6 s, the bwDone watermark), s5 (an unclosed `"` holding 20k `$((` lines; bbd13521 and vc80 ~6 s, resumeNest's stack
// copy), s6 (the heredoc-branch badSub under one open `"$(`; bbd13521 ~1.4 s) and s7 (20k never-closed `$((`; bbd13521
// ~0.6 s, arithSpans' stack scan: a regression guard, under the budget on vc81 too). Every row also pins the plan's
// trimmed and held counts (a "speed fix" that drops the keep fails here). A CONTROL on vc81 (bbd13521) on an idle CPU
// fails s4 and s5 only (its s6 / s7 counts match; under fuzz load their times can also go over the budget: s6 4.2 s, s7 2.7 s).
// Called on mod.planTrim directly (not recorded: the vc72 PROOF below stays small).
{
  const budget = Number(process.env.TRIM_SPEED_BUDGET_MS || 2000);
  const A = (f) => Array.from({ length: 20000 }, (_, i) => f(i));
  const big = {
    "s1 [speed]: heredoc body of 20k `$((` lines": [["cat <<E", ...A((i) => `x $((${i}  `), "E", "echo a  "], [1, 20000]],
    "s2 [speed]: one `$((` left open at the top, 20k lines under it": [["v=$((  ", ...A((i) => `${i} +  `), "0 ))", "echo a  "], [1, 20001]],
    "s3 [speed]: 20k plain shell lines with closed `$(( ))`": [A((i) => `echo ${i} "a b" $(( i + 1 )) | grep x  `), [20000, 0]],
    "s4 [speed]: 20k `cat <`echo fN`` lines under one open `\"$(`": [["x=\"$(  ", ...A((i) => `cat <\`echo f${i}\`  `), ")\"", "echo z  "], [1, 20001]],
    "s5 [speed]: an unclosed `\"` holding 20k `$(( #N` lines": [["x=\"  ", ...A((i) => `$(( #${i}  `), "\"", "echo a  "], [0, 20002]],
    "s6 [speed]: heredoc-branch bad `${…}` after a backtick, 20k lines under one open `\"$(`": [["x=\"$(  ", ...A((i) => (i % 2 ? "`${ y" + i + "}  " : "z=`cat <<E  ")), ")\"", "echo z  "], [0, 20002]],
    "s7 [speed]: 20k never-closed `x=$(( N +` lines": [A((i) => `x=$(( ${i} +  `), [0, 20000]],
    // 1.2.35 C70-F (rev-vc82 NIT-3, nestTick watermark): an unclosed backtick with 20k even `\` runs (rev-vc82 A8 shape,
    // never closed). bbd13521 / edb462a0 ~14 s idle, ~44 s at load; C70-F ~0.2 s, same output.
    "s8 [speed]: an unclosed backtick holding 20k `aN\\\\\\\\␠␠` lines": [["x=`echo a  ", ...A((i) => `a${i}\\\\\\\\  `)], [20001, 0]],
  };
  for (const [name, [lines, want]] of Object.entries(big)) {
    let best = Infinity, r = null;
    for (let k = 0; k < 2; k++) { const t0 = performance.now(); r = mod.planTrim(lines, [], { lang: "shell" }); best = Math.min(best, performance.now() - t0); }
    console.log("SPEED " + name + ": " + best.toFixed(0) + " ms (budget " + budget + " ms; trimmed " + r.lines + ", held " + (r.held || 0) + ")");
    const tag = name.startsWith("s1") || name.startsWith("s2") || name.startsWith("s3") ? "c69f2 " : name.startsWith("s8") ? "c70f " : "c70b ";
    eq(tag + name + " plans in under " + budget + " ms", best < budget ? "fast" : "slow " + best.toFixed(0) + " ms", "fast");
    eq((tag === "c70f " ? tag : "c70b ") + name + ": trimmed / held counts (rev-vc81c NIT-3)", [r.lines, r.held || 0], want);
  }
}

// 1.2.26 C61-B4 proof: for EVERY planTrim call above, the lines the tree trims ⊆ the lines vc72 trims, and the frozen
// trimV72Kept equals the vc72 file's keptLines. (CONTROL runs on an old trim.js fail the rows above; this block then
// compares that file with vc72.)
// Opt-in: set TRIM_V72 (or pass argv[3]) to an older (vc72) editor-src/src/trim.js to run this proof.
const v72Path = process.env.TRIM_V72 || process.argv[3] || "";
if (!v72Path) { console.log("SKIP proof: TRIM_V72 not set (vc72 subset proof is opt-in)"); }
else if (!existsSync(v72Path)) { fail++; console.log("FAIL proof: no vc72 trim.js at " + v72Path); }
else {
  const V = await import(pathToFileURL(v72Path).href);
  let sub = 0, subBad = 0, pin = 0, pinBad = 0;
  for (const [lines, ranges, opts] of calls) {
    if (!Array.isArray(lines)) continue;
    const a = mod.planTrim(lines, ranges, opts).changes.map((c) => c.line), b = new Set(V.planTrim(lines, ranges, opts).changes.map((c) => c.line));
    const extra = a.filter((x) => !b.has(x));
    sub++; if (extra.length) { subBad++; console.log("FAIL proof subset: " + JSON.stringify(lines) + " " + JSON.stringify(opts) + " tree trims " + JSON.stringify(extra) + " vc72 keeps"); }
    const lang = opts && opts.lang;
    if (lang && typeof mod.trimV72Kept === "function") {
      const x = JSON.stringify([...mod.trimV72Kept(lines, lang)].sort((p, q) => p - q)), y = JSON.stringify([...V.keptLines(lines, lang)].sort((p, q) => p - q));
      pin++; if (x !== y) { pinBad++; console.log("FAIL proof pin: trimV72Kept " + x + " != vc72 keptLines " + y + " for " + JSON.stringify(lines)); }
    }
  }
  eq("c61b4 proof: trimmed(tree) ⊆ trimmed(vc72) on every planTrim call (" + sub + " calls)", subBad, 0);
  eq("c61b4 proof: trimV72Kept = vc72 keptLines on every lang call (" + pin + " calls)", [pinBad, pin > 0], [0, true]);
  console.log("PROOF: subset " + (sub - subBad) + "/" + sub + ", pin " + (pin - pinBad) + "/" + pin + " (vc72 = " + v72Path + ")");
}

console.log("TRIM JS: " + pass + " pass, " + fail + " fail");
process.exit(fail ? 1 : 0);
