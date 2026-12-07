// Consolu 1.2.19 lane C53-B (scope h): node test of editor-src/src/comment.js (planComment / applyPlan), no browser.
//   node tools/comment_js_test.mjs [path/to/comment.js]     exit 0 only when every check passes.
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";
const src = resolve(process.argv[2] || new URL("../editor-src/src/comment.js", import.meta.url).pathname);
const { planComment, applyPlan } = await import(pathToFileURL(src).href);
let pass = 0, fail = 0;
const eq = (name, got, want) => {
  const g = JSON.stringify(got), w = JSON.stringify(want);
  if (g === w) pass++; else { fail++; console.log("FAIL " + name + "\n  got  " + g + "\n  want " + w); }
};
const run = (lines, tok) => applyPlan(lines, planComment(lines, tok));

// nginx block: comment at the smallest indent, blank kept, then back exactly
const ng = ["    location /api/ {", "        proxy_pass http://127.0.0.1:8080;", "", "    }"];
const ngC = run(ng, "#");
eq("nginx: comment keeps the block's shape", ngC, ["    # location /api/ {", "    #     proxy_pass http://127.0.0.1:8080;", "", "    # }"]);
eq("nginx: mode comment", planComment(ng, "#").mode, "comment");
eq("nginx: uncomment brings it back byte for byte", run(ngC, "#"), ng);
eq("nginx: mode uncomment", planComment(ngC, "#").mode, "uncomment");
// sshd single line
eq("sshd: one directive", run(["PasswordAuthentication yes"], "#"), ["# PasswordAuthentication yes"]);
eq("sshd: already commented without a space", run(["#PasswordAuthentication yes"], "#"), ["PasswordAuthentication yes"]);
eq("sshd: indent kept when uncommenting", run(["  # Port 22"], "#"), ["  Port 22"]);
// mixed: some commented → comment all (second marker), undo path exact
const mix = ["# Port 22", "ListenAddress 0.0.0.0"];
const mixC = run(mix, "#");
eq("mixed → comment every line", mixC, ["# # Port 22", "# ListenAddress 0.0.0.0"]);
eq("mixed: uncomment restores", run(mixC, "#"), mix);
// YAML / compose
const y = ["services:", "  web:", "    image: nginx:1.27"];
eq("compose: two nested lines", run(y.slice(1), "#"), ["  # web:", "  #   image: nginx:1.27"]);
eq("compose: round trip", run(run(y, "#"), "#"), y);
// ini
eq("ini: ; token", run(["[mysqld]", "max_connections = 200"], ";"), ["; [mysqld]", "; max_connections = 200"]);
eq("ini: ; uncomment", run(["; max_connections = 200"], ";"), ["max_connections = 200"]);
// blanks / tabs / edges
eq("only blank lines → nothing", planComment(["", "   ", "\t"], "#"), { mode: "none", changes: [] });
eq("no token → nothing", planComment(["a"], ""), { mode: "none", changes: [] });
eq("whitespace token refused", planComment(["a"], "# "), { mode: "none", changes: [] });
eq("tab indent", run(["\tExecStart=/usr/bin/app"], "#"), ["\t# ExecStart=/usr/bin/app"]);
eq("tab indent back", run(["\t# ExecStart=/usr/bin/app"], "#"), ["\tExecStart=/usr/bin/app"]);
eq("a '#' later in the line isn't a comment", planComment(["color: '#fff'"], "#").mode, "comment");
eq("uncomment drops only ONE space", run(["#   indented note"], "#"), ["  indented note"]);
eq("empty input", planComment([], "#"), { mode: "none", changes: [] });
// systemd unit, whole file round trip
const unit = ["[Unit]", "Description=App", "", "[Service]", "ExecStart=/usr/bin/app --port 8080", "Restart=always"];
eq("systemd: whole file round trip", run(run(unit, "#"), "#"), unit);
// big block (timing sanity: 20,000 lines)
const big = Array.from({ length: 20000 }, (_, i) => "  key" + i + " = " + i);
const t0 = Date.now(); const bigC = run(big, "#"); const ms = Date.now() - t0;
eq("20,000 lines commented", bigC[19999], "  # key19999 = 19999");
eq("20,000 lines round trip", run(bigC, "#").every((l, i) => l === big[i]), true);
console.log("20k-line plan+apply: " + ms + " ms");
eq("20k under 2 s", ms < 2000, true);
console.log("COMMENT JS: " + pass + " pass, " + fail + " fail");
process.exit(fail ? 1 : 0);
