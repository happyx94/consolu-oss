#!/usr/bin/env python3
"""Consolu editor headless tests (lane editor-web). Loads app/src/main/assets/editor/editor.html in Playwright's own headless
Chromium at 393x852 CSS px, DPR 2.75, under the base URL https://editor.consolu.invalid/ (that one URL routed to the file,
every other request logged + aborted), plays the native side over a MessageChannel ("consolu-bridge-v1" + port2), and
measures: (a) network/CSP seal, (b) bridge round trips for every message type, (c) read-only, (d) search/replace,
(e) go to line, (f) undo/redo, (g) LF-only text out, (h) IME composition / replacement / backspace / Enter indent on the
contenteditable path AND the Android EditContext path, (i) a 1 MiB nginx-like file, (j) WCAG contrast of every rendered
pair, (k) screenshots of both themes, (n) invisible / bidi characters as placeholders (lane bidi03), (w) hanging indent
for wrapped lines + a 5,000-line wrap-on timing (lane wrap03), (r) the read-only guard: no input path (EditContext,
contenteditable, paste, drop, direct dispatch incl. filter:false, undo) changes a read-only document or posts `changed`, and
the same inputs work after Edit (lane roguard03, RC14-E06), (k) the caret stays above the keyboard: a focused editor
whose page shrinks scrolls the caret's line back into view, never when unfocused or after the user scrolled away
(lane roguard03, RC16-E01), (p) soft wrap and text size changes keep the first fully visible line and an on-screen caret
(lane fix17r, RC14-P05), (fix20) 0.4 page items: `changed.lines` (RC19-P03), `getSelection` → `selection` (RC17-E01), the
first Replace after a caret move replaces the match the find bar shows (RC18-E01), costly regexes refused or stopped by a
time budget (NIT-3), and e2 go-to-line → focus → one Enter = one newline on every input path (RC19-P02 page half). Usage:
  python3 tools/editor_test.py [--out build/editor-web] [--theme light] [--only imefit,roguard,keep,hang,hangperf,...]
      [--html other/editor.html] [--perf-base old/editor.html]
Exit 0 only when every check passes. Results: <out>/editor_test_results.json, <out>/contrast-*.tsv, <out>/*.png."""
import argparse, hashlib, base64, json, os, pathlib, re, sys, time

os.environ.setdefault("PLAYWRIGHT_BROWSERS_PATH", str(pathlib.Path.home() / "workspace/tools/pw/browsers"))
from playwright.sync_api import sync_playwright  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
HTML_PATH = ROOT / "app/src/main/assets/editor/editor.html"
BASE = "https://editor.consolu.invalid/"
ANDROID_UA = ("Mozilla/5.0 (Linux; Android 15; Pixel 8 Build/AP4A.250105.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
              "Version/4.0 Chrome/142.0.0.0 Mobile Safari/537.36")

RESULTS = []
DEFAULT_THEME = "dark"  # --theme: theme used by the functional sections (contrast + screenshots always do both)


def check(name, ok, **data):
    RESULTS.append({"name": name, "pass": bool(ok), **data})
    flag = "PASS" if ok else "FAIL"
    extra = " ".join(f"{k}={v}" for k, v in data.items())
    print(f"[{flag}] {name} {extra}"[:600], flush=True)
    return ok


# ---------------------------------------------------------------- page harness
INIT_SCRIPT = r"""
(() => {
  const s = window.__seal = { csp: [], storage: 0, cookie: 0, idb: 0, console: [] };
  document.addEventListener('securitypolicyviolation', e => s.csp.push(e.violatedDirective + ' ' + (e.blockedURI || '')));
  for (const st of ['localStorage', 'sessionStorage']) {
    try { const d = Object.getOwnPropertyDescriptor(window, st);
      Object.defineProperty(window, st, { configurable: true, get() { s.storage++; return d.get.call(window); } }); } catch (_) {}
  }
  try { const d = Object.getOwnPropertyDescriptor(Document.prototype, 'cookie');
    Object.defineProperty(document, 'cookie', { configurable: true, get() { s.cookie++; return ''; }, set(v) { s.cookie++; } }); } catch (_) {}
  try { const o = indexedDB.open.bind(indexedDB); indexedDB.open = (...a) => { s.idb++; return o(...a); }; } catch (_) {}
  for (const k of ['log', 'info', 'warn', 'error', 'debug']) {
    const f = console[k].bind(console); console[k] = (...a) => { s.console.push(k + ': ' + a.map(String).join(' ').slice(0, 200)); f(...a); };
  }
})();
"""

VIS_MARKS = "[...document.querySelectorAll('.cm-chg')].filter(e => e.parentElement.style.visibility !== 'hidden')"

HARNESS = r"""
() => {
  const ch = new MessageChannel();
  const h = { msgs: [], port: ch.port1 };
  ch.port1.onmessage = e => { try { h.msgs.push(JSON.parse(e.data)); } catch (_) { h.msgs.push({ t: '__unparsable', raw: String(e.data).slice(0, 80) }); } };
  h.send = o => ch.port1.postMessage(typeof o === 'string' ? o : JSON.stringify(o));
  window.__h = h;
  window.postMessage('consolu-bridge-v1', '*', [ch.port2]);
  return true;
}
"""

WAIT = r"""
(a) => new Promise(res => { const t0 = performance.now();
  (function poll() { const list = window.__h.msgs; for (let i = a.from; i < list.length; i++) if (list[i].t === a.t) return res({ m: list[i], i, ms: performance.now() - t0 });
    if (performance.now() - t0 > a.ms) return res(null); setTimeout(poll, 5); })(); })
"""


class Ed:
    def __init__(self, page):
        self.page = page

    def n(self):
        return self.page.evaluate("window.__h.msgs.length")

    def send(self, obj):
        n = self.n()
        self.page.evaluate("o => window.__h.send(o)", obj)
        return n

    def wait(self, t, frm=0, ms=3000):
        r = self.page.evaluate(WAIT, {"t": t, "from": frm, "ms": ms})
        return r["m"] if r else None

    def rpc(self, obj, reply, ms=3000):
        n = self.send(obj)
        return self.wait(reply, n, ms)

    def text(self, ident="q"):
        m = self.rpc({"t": "getText", "id": ident}, "text")
        return m["text"] if m else None

    def init(self, text, lang="nginx", read_only=False, theme=None, **kw):
        theme = theme or DEFAULT_THEME
        msg = {"t": "init", "text": text, "lang": lang, "readOnly": read_only, "theme": theme, "fontPx": 13, "wrap": False,
               "tabSize": 4, "insertSpaces": True, "strings": {"editorLabel": "Code editor"}}
        msg.update(kw)
        n = self.send(msg)
        return self.wait("changed", n), self.wait("cursor", n)

    def cmd(self, name, args=None, reply=None, ms=3000):
        n = self.send({"t": "cmd", "name": name, "args": args or {}})
        return self.wait(reply, n, ms) if reply else n

    def last_changed(self, frm, ms=2000):
        # the debounced 'changed' (~150 ms) after `frm`
        return self.wait("changed", frm, ms)

    def msgs(self, frm=0):
        return self.page.evaluate("f => window.__h.msgs.slice(f)", frm)

    def seal(self):
        return self.page.evaluate("window.__seal")


def open_page(browser, theme_hint="dark", android=False, html=None, dpr=2.75):
    ctx_kw = dict(viewport={"width": 393 if dpr == 2.75 else round(1080 / dpr), "height": 852}, device_scale_factor=dpr,
                  is_mobile=True, has_touch=True)
    if android:
        ctx_kw["user_agent"] = ANDROID_UA
    ctx = browser.new_context(**ctx_kw)
    page = ctx.new_page()
    reqs, aborted, errors = [], [], []
    body = html if html is not None else HTML_PATH.read_text(encoding="utf-8")

    def route(r):
        reqs.append(r.request.url)
        if r.request.url == BASE and len([u for u in reqs if u == BASE]) == 1:
            r.fulfill(status=200, content_type="text/html; charset=utf-8", body=body)
        else:
            aborted.append(r.request.url)
            r.abort()
    ctx.route("**/*", route)
    page.on("pageerror", lambda e: errors.append(str(e)[:200]))
    page.on("request", lambda rq: None)
    page.add_init_script(INIT_SCRIPT)
    page.goto(BASE, wait_until="load")
    # C12 (vc32): ET_CPU_THROTTLE=<rate> slows every page's main thread (CDP Emulation.setCPUThrottlingRate) — a
    # repeatable "loaded VM" for targeted runs (e.g. `--only ime,held`). Off unless set; full runs never set it.
    rate = float(os.environ.get("ET_CPU_THROTTLE") or 0)
    if rate > 1:
        ctx.new_cdp_session(page).send("Emulation.setCPUThrottlingRate", {"rate": rate})
    return ctx, page, reqs, aborted, errors


def attach(page):
    page.evaluate(HARNESS)
    ed = Ed(page)
    ready = ed.wait("ready", 0, 3000)
    return ed, ready


def focus_wait(page, ms=1500):
    """C12 (vc32): the bridge delivers `focus` as a port message (a task), so under VM load a CDP key press could reach the
    page BEFORE the editor had focus (measured: the Enter's keydown landed on <body>, CodeMirror never saw it). A user can
    only press the keyboard's Enter once the editor has focus, so wait for that, polling every 2 ms (an immediate first
    check, no extra frame: the Enter can still land inside CodeMirror's 10 ms focus window, which section `held` gates)."""
    try:
        page.wait_for_function("document.activeElement && document.activeElement.classList.contains('cm-content')",
                               polling=2, timeout=ms)
        return True
    except Exception:
        return False


def poll_text(ed, page, want, ms=2000):
    """Bounded poll of the document (through the bridge) until it equals `want`. Returns (text, ms until it did | None).
    Used where CodeMirror delays a key (Chrome Android holds Enter for one frame) instead of a fixed sleep."""
    t0 = time.time()
    while True:
        t = ed.text()
        waited = (time.time() - t0) * 1000
        if t == want:
            return t, round(waited)
        if waited > ms:
            return t, None
        page.wait_for_timeout(15)


# ---------------------------------------------------------------- samples
NGINX_MOCK = """# api — proxied by cloudflared
server {
    listen 127.0.0.1:8080;
    server_name api.home.lan;

    access_log /var/log/nginx/api.log;
    client_max_body_size 10m;

    location / {
        proxy_pass http://127.0.0.1:8090;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_read_timeout 60s;
    }

    location /health {
        return 200 "ok";
    }
}
"""
NGINX_MOCK_EDITED = NGINX_MOCK.replace("proxy_read_timeout 60s;", "proxy_read_timeout 120s;\n        proxy_buffering off;")

SAMPLES = {
    "nginx": NGINX_MOCK + "map $http_upgrade $connection_upgrade { default upgrade; '' close; }\nif ($request_method = POST) { return 405; }\n",
    "caddy": """# Caddyfile
(common) {
    encode zstd gzip
}
api.home.lan, :8443 {
    import common
    @api path /api/* /v1/*
    reverse_proxy @api 127.0.0.1:8090 {
        header_up Host {host}
        transport http { read_timeout 30s }
    }
    respond /health "ok" 200
    log { output file /var/log/caddy/api.log }
    tls off
}
""",
    "yaml": """# compose
services:
  api:
    image: "ghcr.io/example/api:1.4"
    ports: ["8090:8090"]
    environment:
      - TZ=UTC
      - DEBUG=false
    restart: unless-stopped
    healthcheck: { test: [CMD, curl, -f, localhost], interval: 30s, retries: 3 }
x-base: &base
  logging: { driver: local }
other:
  <<: *base
  count: 12
  ratio: 0.5
  enabled: true
  nothing: null
""",
    "json": '{\n  "name": "consolu",\n  "port": 8090,\n  "debug": false,\n  "tags": ["a", "b"],\n  "nested": {"x": null, "y": 1.5e3}\n}\n',
    "toml": '# settings\ntitle = "Consolu"\n[server]\nport = 8080\nenabled = true\nratio = 0.75\nstarted = 2026-11-12T13:00:00Z\nhosts = ["a", "b"]\n[[users]]\nname = \'lu\'\n',
    "shell": '#!/bin/sh\n# deploy\nset -eu\nNAME="consolu"\nif [ -f "$HOME/.env" ]; then\n  . "$HOME/.env"\nfi\nfor i in 1 2 3; do echo "$i ${NAME}" | tr a-z A-Z; done\nexport PATH=/usr/local/bin:$PATH\n',
    "dockerfile": 'FROM alpine:3.20 AS base\n# deps\nRUN apk add --no-cache openssh nginx\nENV PORT=8080 NAME="consolu"\nCOPY ./conf /etc/nginx/\nEXPOSE 8080\nCMD ["nginx", "-g", "daemon off;"]\n',
    "ini": '[Unit]\nDescription=Demo API\nAfter=network-online.target\n; comment\n[Service]\nExecStart=/usr/bin/demo-api --port 8090\nRestart=on-failure\nUser=demo\n# another comment\n[Install]\nWantedBy=multi-user.target\n',
    "env": '# env\nDB_HOST=localhost\nDB_PORT=5432\nexport TOKEN_FILE=/run/secrets/token\nGREETING="hello world"\n',
    "xml": '<?xml version="1.0" encoding="UTF-8"?>\n<!-- config -->\n<config version="2">\n  <server host="localhost" port="8080"/>\n  <name>consolu &amp; co</name>\n  <![CDATA[ raw ]]>\n</config>\n',
    "python": '#!/usr/bin/env python3\n"""Docstring."""\nimport os\n\nclass Conf(object):\n    def __init__(self, port: int = 8080):\n        self.port = port  # comment\n        self.name = f"api-{port}"\n\n@decorator\ndef main():\n    return None if os.environ.get("X") else True\n',
    "js": '// config\nimport fs from "fs";\nconst PORT = 8080, re = /a+b/g;\nexport function start(opts = {}) {\n  let name = `api-${PORT}`;\n  if (!opts.quiet) console.log(name, null, true, 1.5);\n  return class X extends Object {};\n}\n',
    "markdown": '# Title\n\nSome *emphasis*, **strong**, `code` and a [link](x).\n\n## List\n\n- item one\n- ~~old~~ item\n\n> quote\n\n```\ncode block\n```\n\n---\n',
    "plain": "just text\nwith two lines\n",
}


# ---------------------------------------------------------------- fix20 (0.4 page items, EDITOR_CONTRACT §8b rev 3)
SEL_CAP = 65536
SEARCH_RTT_JS = r"""
(a) => new Promise(res => { const h = window.__h, from = h.msgs.length, t0 = performance.now();
  h.send({t: 'cmd', name: a.name, args: a.args});
  (function poll() { const m = h.msgs.slice(from).find(x => x.t === 'search');
    if (m) { const t1 = performance.now(); requestAnimationFrame(() => requestAnimationFrame(() => res({m, ms: t1 - t0, painted_ms: performance.now() - t0}))); return; }
    if (performance.now() - t0 > a.waitMs) return res(null); setTimeout(poll, 2); })(); })
"""


def search_rtt(page, name, args, wait_ms=120000):
    """One search command timed in the page: send → its `search` reply (ms) and → two frames later (painted_ms)."""
    return page.evaluate(SEARCH_RTT_JS, {"name": name, "args": args, "waitMs": wait_ms})


def t_fix20(browser):
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)

    # b18 RC19-P03: every `changed` carries lines = the document's line count (int)
    ch0, _ = ed.init(E2_TEXT, lang="plain")
    ed.cmd("gotoLine", {"line": 7, "col": 3})
    n = ed.send({"t": "insert", "text": "\n\n"})
    ch1 = ed.wait("changed", n, 3000)
    doc1 = ed.text()
    n = ed.send({"t": "markSaved"})
    ch2 = ed.wait("changed", n, 3000)
    n = ed.cmd("undo")
    ch3 = ed.wait("changed", n, 3000)
    ch4, _ = ed.init("", lang="plain")
    ch5, _ = ed.init("a\nb\n", lang="plain", read_only=True)
    cs = [ch0, ch1, ch2, ch3, ch4, ch5]
    got = [c and c.get("lines") for c in cs]
    ok = (got == [7, 9, 9, 7, 1, 3] and doc1 == "\n".join(E2_LINES) + "\n\n" and ch2 is not None and not ch2["dirty"]
          and ch3 is not None and ch3["dirty"] and all(c is not None and type(c.get("lines")) is int for c in cs))
    check("b18.changed_lines", ok, lines_init_insert2_marksaved_undo_empty_trailinglf=json.dumps(got),
          expected="[7, 9, 9, 7, 1, 3]", doc_lines_after_insert=doc1.count("\n") + 1)

    # b19 RC17-E01: getSelection → selection{id, text (LF), truncated}; read-only included, reads only
    ed.init("alpha beta\r\ngamma\n", lang="plain", read_only=True)
    n0 = ed.n()
    s0 = ed.rpc({"t": "getSelection", "id": 1}, "selection")
    ed.cmd("selectAll")
    s1 = ed.rpc({"t": "getSelection", "id": 2}, "selection")
    box = page.locator(".cm-line").nth(1).bounding_box()
    page.mouse.move(box["x"] + 1, box["y"] + box["height"] / 2)
    page.mouse.down()
    page.mouse.move(box["x"] + 300, box["y"] + box["height"] / 2, steps=5)
    page.mouse.up()
    page.wait_for_timeout(120)
    s2 = ed.rpc({"t": "getSelection", "id": 3}, "selection")
    side = [m for m in ed.msgs(n0) if m["t"] in ("changed", "error")]
    t_ro = ed.text()
    ed.send({"t": "setReadOnly", "readOnly": False})
    ed.cmd("focus")  # a selection made in edit mode by keys
    page.wait_for_timeout(40)
    ed.cmd("gotoLine", {"line": 1, "col": 7})
    for _ in range(4):
        page.keyboard.press("Shift+ArrowRight")
    page.wait_for_timeout(60)
    s3 = ed.rpc({"t": "getSelection", "id": 4}, "selection")
    big = "x" * 69999 + "\n"
    ed.init(big, lang="plain", read_only=True)
    ed.cmd("selectAll")
    s4 = ed.rpc({"t": "getSelection", "id": 5}, "selection", ms=5000)
    ed.init("a" * (SEL_CAP - 1) + "\U0001F600b", lang="plain", read_only=True)  # the cap falls inside the emoji's pair
    ed.cmd("selectAll")
    s5 = ed.rpc({"t": "getSelection", "id": 6}, "selection", ms=5000)
    ed.init("y" * SEL_CAP, lang="plain", read_only=True)  # exactly the cap: not truncated
    ed.cmd("selectAll")
    s6 = ed.rpc({"t": "getSelection", "id": 7}, "selection", ms=5000)
    sel_ok = (s0 is not None and s0["id"] == 1 and s0["text"] == "" and s0["truncated"] is False
              and s1 is not None and s1["id"] == 2 and s1["text"] == "alpha beta\ngamma\n" and s1["truncated"] is False
              and s2 is not None and s2["text"] == "gamma" and len(side) == 0 and t_ro == "alpha beta\ngamma\n"
              and s3 is not None and s3["text"] == "beta"
              and s4 is not None and len(s4["text"]) == SEL_CAP and s4["text"] == big[:SEL_CAP] and s4["truncated"] is True
              and s5 is not None and s5["text"] == "a" * (SEL_CAP - 1) and s5["truncated"] is True
              and s6 is not None and len(s6["text"]) == SEL_CAP and s6["truncated"] is False)
    check("b19.get_selection", sel_ok, empty=json.dumps(s0), select_all_crlf=json.dumps(s1 and s1["text"]),
          ro_drag=json.dumps(s2 and s2["text"]), ro_side_messages=len(side), ro_text_unchanged=t_ro == "alpha beta\ngamma\n",
          edit_keys=json.dumps(s3 and s3["text"]), cap_70000=f"{s4 and len(s4['text'])}/{s4 and s4['truncated']}",
          cap_in_surrogate=f"{s5 and len(s5['text'])}/{s5 and s5['truncated']}", exactly_cap=f"{s6 and len(s6['text'])}/{s6 and s6['truncated']}")

    # d6 RC18-E01: after the caret moved, the first Replace replaces the match the find bar shows as current
    def S(name, **args):
        return ed.cmd(name, args, "search")
    rows = []
    # (1) gotoLine moves the caret between the matches (no search report in between: the bar still says 2 of 2)
    ed.init("a1 b a1 c\n", lang="plain")
    q = {"query": "a1", "replace": "Z"}
    r0, r1 = S("searchOpen", **q), S("findNext", **q)
    n = ed.cmd("gotoLine", {"line": 1, "col": 4})
    page.wait_for_timeout(250)
    quiet = not [m for m in ed.msgs(n) if m["t"] == "search"]
    r2 = S("replaceNext", **q)
    t1 = ed.text()
    ok1 = (r0["current"], r0["matches"], r1["current"]) == (1, 2, 2) and quiet and t1 == "a1 b Z c\n" and (r2["matches"], r2["current"]) == (1, 1)
    rows.append(f"goto:{'ok' if ok1 else 'FAIL'} {json.dumps(t1)} after={r2['current']}/{r2['matches']}")
    # (2) a tap in the text (the device case), 3 matches, then the next Replace and Replace all still behave
    ed.init("listen 80;\nlisten 81;\nlisten 82;\n", lang="nginx")
    q = {"query": "listen", "replace": "port"}
    S("searchOpen", **q)
    rr = S("findNext", **q)
    lb = page.locator(".cm-line").nth(2).bounding_box()
    page.mouse.click(lb["x"] + lb["width"] - 4, lb["y"] + lb["height"] / 2)
    page.wait_for_timeout(120)
    r3 = S("replaceNext", **q)
    t2 = ed.text()
    r4 = S("replaceNext", **q)
    t3 = ed.text()
    ok2 = rr["current"] == 2 and t2 == "listen 80;\nport 81;\nlisten 82;\n" and (r3["current"], r3["matches"]) == (2, 2) \
        and t3 == "listen 80;\nport 81;\nport 82;\n"
    rows.append(f"tap:{'ok' if ok2 else 'FAIL'} {json.dumps(t2)} then {json.dumps(t3)}")
    # (3) regex with $1, then Replace all
    ed.init("k=1 k=2 k=3\n", lang="plain")
    q = {"query": r"k=(\d)", "replace": "v$1", "regexp": True}
    S("searchOpen", **q)
    S("findNext", **q)
    ed.cmd("gotoLine", {"line": 1, "col": 12})
    S("replaceNext", **q)
    t4 = ed.text()
    ra = S("replaceAll", **q)
    t5 = ed.text()
    ok3 = t4 == "k=1 v2 k=3\n" and t5 == "v1 v2 v3\n" and ra.get("replaced") == 2
    rows.append(f"regex:{'ok' if ok3 else 'FAIL'} {json.dumps(t4)} all={json.dumps(t5)} replaced={ra.get('replaced')}")
    # (4) literal mode: a backslash-n query is the two characters, not a newline
    ed.init("a\\nb a\\nb\n", lang="plain")
    q = {"query": "\\n", "replace": "X"}
    S("searchOpen", **q)
    S("findNext", **q)
    ed.cmd("gotoLine", {"line": 1, "col": 1})
    S("replaceNext", **q)
    t6 = ed.text()
    ok4 = t6 == "a\\nb aXb\n"
    rows.append(f"literal:{'ok' if ok4 else 'FAIL'} {json.dumps(t6)}")
    # (5) an edit re-counted with the caret outside every match (bar shows no current): old rule, first tap selects
    ed.init("a1 b a1 c\n", lang="plain")
    q = {"query": "a1", "replace": "Z"}
    S("searchOpen", **q)
    ed.cmd("gotoLine", {"line": 1, "col": 10})
    n = ed.send({"t": "insert", "text": "x"})
    upd = ed.wait("search", n, 1500)
    r5 = S("replaceNext", **q)
    t7 = ed.text()
    r6 = S("replaceNext", **q)
    t8 = ed.text()
    ok5 = upd is not None and upd["current"] == 0 and t7 == "a1 b a1 cx\n" and r5["current"] == 1 and t8 == "Z b a1 cx\n"
    rows.append(f"no_current:{'ok' if ok5 else 'FAIL'} recount={upd and upd['current']} {json.dumps(t7)} then {json.dumps(t8)}")
    # (6) read-only: still refused
    ed.init("a1 b a1 c\n", lang="plain", read_only=True)
    q = {"query": "a1", "replace": "Z"}
    S("searchOpen", **q)
    S("findNext", **q)
    ed.cmd("gotoLine", {"line": 1, "col": 4})
    n = ed.cmd("replaceNext", q)
    e = ed.wait("error", n, 1000)
    ok6 = e is not None and e["code"] == "read_only" and ed.text() == "a1 b a1 c\n"
    rows.append(f"read_only:{'ok' if ok6 else 'FAIL'}")
    S("searchClose")
    check("d6.replace_after_caret_move", ok1 and ok2 and ok3 and ok4 and ok5 and ok6, detail=" | ".join(rows))

    # d7 NIT-3: an exponential pattern is refused before it runs (22 / 26 / 30 a's; 26 took ~1 s and 30 ~21 s per exec in node)
    refused, rr7 = {}, []
    q = {"query": "(a+)+$x", "replace": "b", "regexp": True}
    for k in (22, 26, 30):
        ed.init("a" * k + "\n", lang="plain")
        r = search_rtt(page, "searchOpen", q)
        hl = page.evaluate("document.querySelectorAll('.cm-searchMatch').length")
        refused[k] = r
        rr7.append(f"{k}a: {round(r['ms'], 1) if r else None} ms" + (f" {json.dumps(r['m'])}" if r else "") + f" highlights={hl}")
    fn = S("findNext", **q)
    rn = S("replaceNext", **q)
    ra7 = S("replaceAll", **q)
    t9 = ed.text()
    safe = S("searchOpen", query="a+", regexp=True)  # an ordinary regex right after works again
    S("searchClose")
    ok7 = (all(r is not None and r["ms"] < 500 and r["m"].get("timedOut") is True and r["m"].get("complex") is True and r["m"]["matches"] == 0
               for r in refused.values())
           and t9 == "a" * 30 + "\n" and ra7.get("replaced") == 0 and ra7.get("complex") is True and fn.get("complex") is True
           and rn.get("complex") is True and safe["matches"] == 1 and "timedOut" not in safe)
    check("d7.regex_exponential_refused", ok7, detail=" | ".join(rr7), replace_all=json.dumps(ra7), safe_after=json.dumps(safe))

    # d8 NIT-3: a slow (polynomial) pattern over many long lines stops at the time budget; an ordinary one completes
    long_doc = ("a" * 2000 + "\n") * 1000  # `.*x` costs ~4 ms per such line in node (load 2.9): a full pass ~4 s
    ed.init(long_doc, lang="plain", read_only=True)
    slow = search_rtt(page, "searchOpen", {"query": ".*x", "regexp": True})
    S("searchClose")
    fast = search_rtt(page, "searchOpen", {"query": "^a", "regexp": True})
    n = ed.send({"t": "setReadOnly", "readOnly": False})
    ra8 = search_rtt(page, "replaceAll", {"query": ".*x", "replace": "y", "regexp": True})
    same = ed.text() == long_doc
    S("searchClose")
    ok8 = (slow is not None and slow["m"].get("timedOut") is True and "complex" not in slow["m"] and slow["ms"] < 6000
           and fast is not None and fast["m"]["matches"] == 1000 and "timedOut" not in fast["m"]
           and ra8 is not None and ra8["m"].get("replaced") == 0 and ra8["m"].get("timedOut") is True and same)
    check("d8.regex_time_budget", ok8, doc="1000 lines x 2000 'a'", slow_ms=slow and round(slow["ms"]), slow=json.dumps(slow and slow["m"]),
          fast_ms=fast and round(fast["ms"]), fast_matches=fast and fast["m"]["matches"], replace_all_ms=ra8 and round(ra8["ms"]),
          replace_all=json.dumps(ra8 and ra8["m"]), text_unchanged=same, budget_ms=1000)
    seal = ed.seal()
    check("fix20.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]), page_errors=len(errors),
          sample=json.dumps((seal["console"] + errors)[:3]))
    ctx.close()


# ---------------------------------------------------------------- contrast helpers
def parse_rgba(s):
    m = re.match(r"rgba?\(([^)]+)\)", s.strip())
    if not m:
        m2 = re.match(r"color\(srgb ([^)]+)\)", s.strip())
        if not m2:
            return None
        parts = m2.group(1).replace("/", " ").split()
        r, g, b = (float(x) * 255 for x in parts[:3])
        a = float(parts[3]) if len(parts) > 3 else 1.0
        return (r, g, b, a)
    parts = [p.strip() for p in m.group(1).replace("/", ",").split(",")]
    r, g, b = (float(x) for x in parts[:3])
    a = float(parts[3]) if len(parts) > 3 else 1.0
    return (r, g, b, a)


def over(fg, bg):
    """alpha-composite rgba fg over opaque bg (r,g,b)."""
    r, g, b, a = fg
    return tuple(a * f + (1 - a) * c for f, c in zip((r, g, b), bg))


def lum(c):
    def ch(v):
        v /= 255
        return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4
    r, g, b = c[:3]
    return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)


def ratio(a, b):
    la, lb = lum(a), lum(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def hexs(c):
    return "#%02x%02x%02x" % tuple(int(round(x)) for x in c[:3])


def gradient_rgba(s):
    m = re.search(r"rgba?\([^)]+\)", s or "")
    return parse_rgba(m.group(0)) if m else None


# ---------------------------------------------------------------- tests
def t_seal(browser):
    html_bytes = HTML_PATH.read_bytes()
    html = html_bytes.decode("utf-8")
    script = re.search(r"<script>(.*)</script>", html, re.S).group(1)
    digest = hashlib.sha256(script.encode("utf-8")).digest()
    csp = re.search(r'http-equiv="Content-Security-Policy" content="([^"]+)"', html).group(1)
    expect_csp = ("default-src 'none'; script-src 'sha256-%s'; style-src 'unsafe-inline'; font-src data:; img-src data:; "
                  "connect-src 'none'; base-uri 'none'; form-action 'none'") % base64.b64encode(digest).decode()
    check("a0.csp_meta_exact_D1", csp == expect_csp, csp_len=len(csp))
    urls = len(re.findall(r"https?://", html, re.I))
    srcs = len(re.findall(r"\b(src|href)\s*=\s*[\"']?(?!data:)[^\"'\s>]", html, re.I))
    cssurl = len(re.findall(r"url\(\s*(?![\"']?data:)", html, re.I))
    check("a0.static_scan", urls == 0 and srcs == 0 and cssurl == 0, http_urls=urls, non_data_src_href=srcs,
          css_url_non_data=cssurl, bytes=len(html_bytes))
    sha_file = (HTML_PATH.parent / "editor.html.sha256").read_text().split()[0]
    check("a0.sha256_file_matches", sha_file == hashlib.sha256(html_bytes).hexdigest(), sha256=sha_file)

    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    check("b0.ready", bool(ready) and ready.get("v") == 1 and ready.get("bundle") == digest.hex() and ready.get("cm") == "6.43.15"
          and ready.get("input") == "contenteditable",
          ready=json.dumps(ready))
    ed.init(SAMPLES["nginx"])
    page.wait_for_timeout(300)
    normal_reqs = list(reqs)
    check("a1.zero_requests_after_load", len(normal_reqs) == 1 and normal_reqs[0] == BASE, requests=len(normal_reqs),
          aborted=len(aborted))
    # forced subresources: every one must be blocked by CSP before reaching the network
    forced = page.evaluate(r"""async () => {
      const out = {};
      try { await fetch('https://example.invalid/f'); out.fetch = 'resolved'; } catch (e) { out.fetch = 'blocked'; }
      try { const x = new XMLHttpRequest(); x.open('GET', 'https://example.invalid/x'); x.send(); out.xhr = 'sent'; } catch (e) { out.xhr = 'blocked'; }
      const img = new Image(); img.src = 'https://example.invalid/i.png'; document.body.appendChild(img);
      const s = document.createElement('script'); s.src = 'https://example.invalid/s.js'; document.body.appendChild(s);
      const s2 = document.createElement('script'); s2.textContent = 'window.__pwned = 1'; document.body.appendChild(s2);
      const l = document.createElement('link'); l.rel = 'stylesheet'; l.href = 'https://example.invalid/c.css'; document.head.appendChild(l);
      const st = document.createElement('style'); st.textContent = '@font-face{font-family:x;src:url(https://example.invalid/f.woff2)} body{background-image:url(https://example.invalid/b.png)} .zz{font-family:x}'; document.head.appendChild(st);
      const z = document.createElement('span'); z.className = 'zz'; z.textContent = 'x'; document.body.appendChild(z);
      try { new WebSocket('wss://example.invalid/w'); out.ws = 'opened'; } catch (e) { out.ws = 'blocked'; }
      try { out.beacon = navigator.sendBeacon('https://example.invalid/b', 'x') ? 'queued' : 'refused'; } catch (e) { out.beacon = 'blocked'; }
      setTimeout("window.__evalRan = 1", 0);  // string timer = eval from page context (CDP's own evaluate is CSP-exempt)
      const f = document.createElement('iframe'); f.src = 'https://example.invalid/frame'; document.body.appendChild(f);
      await new Promise(r => setTimeout(r, 800));
      out.pwned = window.__pwned === 1; out.eval = window.__evalRan === 1 ? 'ran' : 'blocked';
      return out;
    }""")
    page.wait_for_timeout(300)
    seal = ed.seal()
    net_after = [u for u in reqs[1:]]
    dirs = sorted(set(v.split()[0] for v in seal["csp"]))
    need = {"connect-src", "img-src", "script-src-elem", "style-src-elem", "font-src", "frame-src", "script-src"}
    check("a2.forced_loads_blocked_by_csp", len(net_after) == 0 and not forced["pwned"] and forced["fetch"] == "blocked"
          and forced["eval"] == "blocked" and need <= set(dirs),
          network_requests_after_forcing=len(net_after), csp_violations=len(seal["csp"]), forced=json.dumps(forced),
          directives=json.dumps(dirs), missing=json.dumps(sorted(need - set(dirs))))
    check("a3.no_storage_jar_idb", seal["storage"] == 0 and seal["cookie"] == 0 and seal["idb"] == 0,
          web_storage_touches=seal["storage"], document_jar_touches=seal["cookie"], indexeddb_opens=seal["idb"])
    check("a4.no_console_no_errors", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]),
          page_errors=len(errors), sample=json.dumps((seal["console"] + errors)[:3]))
    ctx.close()

    # handshake strictness: wrong data / 0 ports / 2 ports ignored; second valid handshake ignored
    ctx, page, reqs, aborted, errors = open_page(browser)
    r = page.evaluate(r"""async () => {
      const got = [];
      const mk = () => { const c = new MessageChannel(); c.port1.onmessage = e => got.push(['p', e.data]); return c; };
      const a = mk(), b = mk(), b2 = mk(), c = mk(), d = mk();
      window.postMessage('consolu-bridge-v2', '*', [a.port2]);
      window.postMessage('consolu-bridge-v1', '*');
      window.postMessage('consolu-bridge-v1', '*', [b.port2, b2.port2]);
      window.postMessage({ x: 'consolu-bridge-v1' }, '*', [d.port2]);
      await new Promise(r => setTimeout(r, 200));
      const before = got.length;
      c.port1.onmessage = e => got.push(['c', e.data]);
      window.postMessage('consolu-bridge-v1', '*', [c.port2]);
      await new Promise(r => setTimeout(r, 200));
      const e2 = new MessageChannel(); let second = 0; e2.port1.onmessage = () => second++;
      window.postMessage('consolu-bridge-v1', '*', [e2.port2]);
      await new Promise(r => setTimeout(r, 200));
      return { before, after: got.length, firstIsReady: got.length ? JSON.parse(got[0][1]).t : null, second };
    }""")
    check("b1.handshake_strict", r["before"] == 0 and r["after"] == 1 and r["firstIsReady"] == "ready" and r["second"] == 0,
          **r)
    ctx.close()


def t_bridge(browser):
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    # message before init is dropped
    pre = ed.rpc({"t": "getText", "id": "early"}, "error")
    check("b2.before_init_dropped", pre is not None and pre["code"] == "not_ready" and ed.wait("text", 0, 300) is None, reply=json.dumps(pre))
    ch, cu = ed.init("a\nb\nc\n", lang="plain", read_only=False)
    check("b3.init_replies", ch is not None and cu is not None and ch["dirty"] is False and cu["line"] == 1,
          changed=json.dumps(ch), cursor=json.dumps(cu))
    # unknown t, malformed JSON, non-object: dropped + counted, content never echoed
    marker = "SECRET-CONTENT-7f3a"
    n = ed.send({"t": "nope", "text": marker})
    ed.send("{not json " + marker)
    ed.send(json.dumps([marker]))
    ed.send({"t": "cmd", "name": "nope-" + marker})
    page.wait_for_timeout(200)
    errs = [m for m in ed.msgs(n) if m["t"] == "error"]
    echoed = any(marker in json.dumps(m) for m in ed.msgs(n))
    check("b4.unknown_dropped_no_echo", len(errs) == 4 and not echoed and all(e["code"] == "dropped" for e in errs),
          errors=len(errs), echoed=echoed, last=json.dumps(errs[-1]) if errs else "")
    # every message type
    m = ed.rpc({"t": "getText", "id": "g1"}, "text")
    check("b5.getText", m is not None and m["id"] == "g1" and m["text"] == "a\nb\nc\n", got=json.dumps(m))
    n = ed.send({"t": "setReadOnly", "readOnly": True})
    page.wait_for_timeout(50)
    ce = page.get_attribute(".cm-content", "contenteditable")
    ed.send({"t": "setReadOnly", "readOnly": False})
    page.wait_for_timeout(50)
    ce2 = page.get_attribute(".cm-content", "contenteditable")
    check("b6.setReadOnly", ce == "false" and ce2 == "true", ro=ce, rw=ce2)
    ed.send({"t": "setTheme", "theme": "light"})
    page.wait_for_timeout(50)
    th = page.evaluate("[document.documentElement.dataset.theme, getComputedStyle(document.querySelector('.cm-editor')).backgroundColor]")
    ed.send({"t": "setTheme", "theme": "dark"})
    page.wait_for_timeout(50)
    th2 = page.evaluate("[document.documentElement.dataset.theme, getComputedStyle(document.querySelector('.cm-editor')).backgroundColor]")
    check("b7.setTheme", th[0] == "light" and th[1] == "rgb(255, 255, 255)" and th2[0] == "dark" and th2[1] == "rgb(21, 26, 33)",
          light=json.dumps(th), dark=json.dumps(th2))
    long_line = "x" * 300 + "\n"
    ed.init(long_line, lang="plain")
    w0 = page.evaluate("document.querySelector('.cm-line').getBoundingClientRect().height")
    ed.send({"t": "setWrap", "wrap": True})
    page.wait_for_timeout(100)
    w1 = page.evaluate("document.querySelector('.cm-line').getBoundingClientRect().height")
    check("b8.setWrap", w1 > w0 * 3, line_h_nowrap=round(w0, 1), line_h_wrap=round(w1, 1))
    f0 = page.evaluate("getComputedStyle(document.querySelector('.cm-scroller')).fontSize")
    ed.send({"t": "setFont", "fontPx": 18})
    page.wait_for_timeout(100)
    f1 = page.evaluate("getComputedStyle(document.querySelector('.cm-scroller')).fontSize")
    check("b9.setFont", f0 == "13px" and f1 == "18px", before=f0, after=f1)
    # cmd set (each name once; detailed behaviour in later sections)
    ed.init("one\ntwo\nthree\n", lang="plain")
    names = ["undo", "redo", "indent", "outdent", "left", "right", "home", "end", "selectAll", "focus", "blur", "gotoLine",
             "searchOpen", "findNext", "findPrev", "replaceNext", "replaceAll", "searchClose"]
    n = ed.n()
    for nm in names:
        ed.cmd(nm, {"line": 2} if nm == "gotoLine" else {"query": "t", "replace": "T"})
    page.wait_for_timeout(300)
    errs = [m for m in ed.msgs(n) if m["t"] == "error"]
    searches = [m for m in ed.msgs(n) if m["t"] == "search"]
    check("b10.cmd_all_names_accepted", len(errs) == 0 and len(searches) >= 6, cmds=len(names), errors=len(errs),
          search_replies=len(searches))
    # insert + auto-pair
    ed.init("", lang="nginx")
    for k in ["{", "x", "}"]:
        ed.send({"t": "insert", "text": k})
    page.wait_for_timeout(50)
    t1 = ed.text()
    ed.init("abc", lang="plain")
    ed.cmd("selectAll")
    ed.send({"t": "insert", "text": "\""})
    t2 = ed.text()
    ed.init("", lang="plain")
    ed.send({"t": "insert", "text": "\t"})
    ed.send({"t": "insert", "text": "a"})
    ed.send({"t": "insert", "text": "\t"})
    t3 = ed.text()
    check("b11.insert_autopair_tab", t1 == "{x}" and t2 == "\"abc\"" and t3 == "    a   ",
          brace=json.dumps(t1), wrap_quote=json.dumps(t2), tab_stops=json.dumps(t3))
    # markSaved: clears dirty + gutter; with different text replaces the doc
    ed.init("l1\nl2\n", lang="plain")
    n = ed.send({"t": "insert", "text": "X"})
    c1 = ed.last_changed(n)
    gut1 = page.evaluate(VIS_MARKS + ".length")
    n = ed.send({"t": "markSaved", "text": "Xl1\nl2\n"})
    c2 = ed.wait("changed", n)
    gut2 = page.evaluate(VIS_MARKS + ".length")
    n = ed.send({"t": "markSaved", "text": "restored\n"})
    c3 = ed.wait("changed", n)
    t4 = ed.text()
    check("b12.markSaved", c1 and c1["dirty"] and gut1 == 1 and c2 and not c2["dirty"] and gut2 == 0 and c3 and not c3["dirty"]
          and t4 == "restored\n", dirty_before=c1 and c1["dirty"], gutter_before=gut1, dirty_after=c2 and c2["dirty"], gutter_after=gut2,
          replaced=json.dumps(t4))
    # check: json / yaml / toml, ok + errors with line/col, content-free messages
    cases = [
        ("json", '{\n  "a": 1,\n  "b": [1, 2,],\n}\n', False, 3, 13),
        ("json", '{"a": 1}', True, 0, 0),
        ("json", '{\n  "k": "SECRET-CONTENT-7f3a\n}', False, 2, 28),
        ("json", '', False, 1, 1),
        ("yaml", "a: 1\nb:\n  - x\n - y\n", False, 4, 2),
        ("yaml", SAMPLES["yaml"], True, 0, 0),
        ("yaml", "a: 1\na: 2\n", False, 2, 1),
        ("yaml", "services:\n  api:\n    environment: !reset []\n", True, 0, 0),
        ("toml", SAMPLES["toml"], True, 0, 0),
        ("toml", 'a = 1\nb = "x\n', False, 2, 7),
        ("toml", 'a = 1\na = 2\n', False, 2, 1),
    ]
    details = []
    allok = True
    for i, (fmt, txt, ok, ln, col) in enumerate(cases):
        ed.init(txt, lang=fmt)
        r = ed.rpc({"t": "check", "id": f"c{i}", "format": fmt}, "checked")
        good = r is not None and r["id"] == f"c{i}" and r["ok"] == ok and (ok or (r["line"] == ln and r["col"] == col)) \
            and "SECRET" not in (r["message"] or "") and len(r["message"] or "") <= 140
        allok &= good
        details.append(f"{fmt}:{'ok' if r and r['ok'] else 'err'}@{r and r['line']}:{r and r['col']} {r and r['message']!r}{'' if good else ' <-- FAIL'}")
    check("b13.check_json_yaml_toml", allok, cases=len(cases), detail=" | ".join(details))
    r = ed.rpc({"t": "check", "id": "x", "format": "ini"}, "checked")
    check("b14.check_unsupported_format", r is not None and r["ok"] is False and r["message"] == "Unsupported format", got=json.dumps(r))
    # focus message
    ed.init("abc\n", lang="plain")
    n = ed.n()
    ed.cmd("focus")
    f1 = ed.wait("focus", n, 1000)
    n = ed.n()
    ed.cmd("blur")
    f2 = ed.wait("focus", n, 1000)
    check("b15.focus_messages", f1 is not None and f1["focused"] is True and f2 is not None and f2["focused"] is False,
          focus=json.dumps(f1), blur=json.dumps(f2))
    # caret restore on init
    ch, cu = ed.init("\n".join(f"line {i}" for i in range(1, 201)) + "\n", lang="plain", caret={"line": 150, "col": 4})
    vis = page.evaluate("[...document.querySelectorAll('.cm-activeLine')].map(e => e.textContent).join('|')")
    check("b16.caret_restore", cu is not None and cu["line"] == 150 and cu["col"] == 4 and vis == "line 150", cursor=json.dumps(cu), active=vis)
    seal = ed.seal()
    check("b17.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]), page_errors=len(errors),
          sample=json.dumps((seal["console"] + errors)[:3]))
    ctx.close()


def t_readonly_search_goto_undo(browser):
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    # (c) read-only
    ed.init(NGINX_MOCK, lang="nginx", read_only=True)
    page.click(".cm-content", position={"x": 120, "y": 40})
    page.keyboard.type("zzz")
    page.keyboard.press("Enter")
    page.keyboard.press("Backspace")
    page.keyboard.press("Control+V")
    n = ed.send({"t": "insert", "text": "q"})
    e1 = ed.wait("error", n, 500)
    n = ed.cmd("replaceAll", {"query": "server", "replace": "X"})
    e2 = ed.wait("error", n, 500)
    t = ed.text()
    # selection still works in read-only: drag across line 3
    box = page.locator(".cm-line").nth(2).bounding_box()
    n = ed.n()
    page.mouse.move(box["x"] + 30, box["y"] + box["height"] / 2)
    page.mouse.down()
    page.mouse.move(box["x"] + 200, box["y"] + box["height"] / 2, steps=5)
    page.mouse.up()
    page.wait_for_timeout(120)
    curs = [m for m in ed.msgs(n) if m["t"] == "cursor"]
    sel = curs[-1]["sel"] if curs else 0
    kb = page.evaluate("document.querySelector('.cm-content').getAttribute('contenteditable')")
    check("c1.read_only_blocks_input", t == NGINX_MOCK and e1 and e1["code"] == "read_only" and e2 and e2["code"] == "read_only",
          text_unchanged=t == NGINX_MOCK, insert_reply=e1 and e1["code"], replace_reply=e2 and e2["code"], contenteditable=kb)
    check("c2.read_only_selection_works", sel > 5, selected_chars=sel)
    # search still works in read-only
    s = ed.cmd("searchOpen", {"query": "proxy"}, "search")
    check("c3.read_only_search", s is not None and s["matches"] == NGINX_MOCK.count("proxy"), matches=s and s["matches"])
    ed.cmd("searchClose")
    ed.send({"t": "setReadOnly", "readOnly": False})
    page.click(".cm-content", position={"x": 60, "y": 15})
    page.keyboard.press("Home")
    page.keyboard.type("ok ")
    t2 = ed.text()
    check("c4.edit_after_unlock", t2.startswith("ok # api"), head=json.dumps(t2[:12]))

    # (d) search / replace — counts compared with Python's own counts
    doc = SAMPLES["nginx"] * 3
    ed.init(doc, lang="nginx")

    def S(name, **args):
        return ed.cmd(name, args, "search")
    py = {
        "plain": doc.count("proxy"),
        "case_insensitive": len(re.findall("(?i)PROXY", doc)),
        "case_sensitive": doc.count("PROXY"),
        "regexp": len(re.findall(r"listen\s+\S+", doc)),
        "whole_word_log": len(re.findall(r"\blog\b", doc)),
        "substr_log": doc.count("log"),
    }
    r_plain = S("searchOpen", query="proxy")
    r_ci = S("searchOpen", query="PROXY")
    r_cs = S("searchOpen", query="PROXY", caseSensitive=True)
    r_re = S("searchOpen", query=r"listen\s+\S+", regexp=True)
    r_ww = S("searchOpen", query="log", wholeWord=True)
    r_sub = S("searchOpen", query="log")
    r_bad = S("searchOpen", query="([", regexp=True)
    got = {"plain": r_plain["matches"], "case_insensitive": r_ci["matches"], "case_sensitive": r_cs["matches"],
           "regexp": r_re["matches"], "whole_word_log": r_ww["matches"], "substr_log": r_sub["matches"]}
    check("d1.search_counts_match_python", got == py and r_bad["valid"] is False and r_bad["matches"] == 0,
          got=json.dumps(got), python=json.dumps(py), invalid_regex=json.dumps(r_bad))
    ed.cmd("gotoLine", {"line": 1})
    r0 = S("searchOpen", query="location")
    r1 = S("findNext", query="location")
    r2 = S("findNext", query="location")
    total = r0["matches"]
    seq = [r0["current"], r1["current"], r2["current"]]
    for _ in range(total - 2):
        rr = S("findNext", query="location")
    wrap = rr["current"]
    rp = S("findPrev", query="location")
    hl = page.evaluate("document.querySelectorAll('.cm-searchMatch').length")
    hlsel = page.evaluate("document.querySelectorAll('.cm-searchMatch-selected').length")
    check("d2.find_next_prev_wrap", seq == [1, 2, 3] and wrap == 1 and rp["current"] == total and hl > 0 and hlsel == 1,
          total=total, sequence=seq, after_wrap=wrap, prev_from_first=rp["current"], visible_highlights=hl, selected_highlight=hlsel)
    ed.init("a1 b22 c333 a1\n", lang="plain")
    S("searchOpen", query="a1")
    rn = S("replaceNext", query="a1", replace="Z")
    t1 = ed.text()
    ra = S("replaceAll", query=r"([a-c])(\d+)", replace="$2$1", regexp=True)
    t2 = ed.text()
    ed.init("log catalog log_x log\n", lang="plain")
    rw = S("replaceAll", query="log", replace="LOG", wholeWord=True)
    t3 = ed.text()
    check("d3.replace_next_all_regex_word", t1 == "Z b22 c333 a1\n" and t2 == "Z 22b 333c 1a\n" and ra.get("replaced") == 3
          and t3 == "LOG catalog log_x LOG\n" and rw.get("replaced") == 2,
          after_next=json.dumps(t1), after_regex_all=json.dumps(t2), regex_replaced=ra.get("replaced"),
          whole_word=json.dumps(t3), ww_replaced=rw.get("replaced"))
    rc = S("searchClose")
    hl2 = page.evaluate("document.querySelectorAll('.cm-searchMatch').length")
    panels = page.evaluate("[...document.querySelectorAll('.cm-panels')].map(p => getComputedStyle(p).display)")
    check("d4.search_close_and_no_cm_panel", rc["matches"] == 0 and hl2 == 0 and all(p == "none" for p in panels),
          close_reply=json.dumps(rc), highlights_after=hl2, panel_display=json.dumps(panels))
    # counts update while typing with search open
    ed.init("aaa\n", lang="plain")
    S("searchOpen", query="a")
    ed.cmd("gotoLine", {"line": 1, "col": 4})  # searchOpen selected the first match; insert at the line end instead
    n = ed.send({"t": "insert", "text": "a"})
    upd = ed.wait("search", n, 1500)
    check("d5.search_counts_follow_edits", upd is not None and upd["matches"] == 4, after_insert=json.dumps(upd))

    # (e) gotoLine
    big = "".join(f"    directive_{i} value_{i};\n" for i in range(1, 1001))
    ed.init(big, lang="nginx")
    g = ed.cmd("gotoLine", {"line": 500}, "cursor")
    page.wait_for_timeout(100)
    vis = page.evaluate("""(() => { const sc = document.querySelector('.cm-scroller'); const r = sc.getBoundingClientRect();
        const l = [...document.querySelectorAll('.cm-line')].find(e => e.textContent.includes('directive_500 '));
        if (!l) return null; const b = l.getBoundingClientRect(); return {top: b.top - r.top, h: r.height}; })()""")
    g2 = ed.cmd("gotoLine", {"line": 99999}, "cursor")
    g3 = ed.cmd("gotoLine", {"line": 0}, "cursor")
    g4 = ed.cmd("gotoLine", {"line": 7, "col": 9}, "cursor")
    check("e1.goto_line", g["line"] == 500 and g["col"] == 1 and vis is not None and 0 < vis["top"] < vis["h"]
          and g2["line"] == 1001 and g3["line"] == 1 and g4["line"] == 7 and g4["col"] == 9,
          to500=json.dumps(g), line500_top_px=vis and round(vis["top"]), viewport_h=vis and round(vis["h"]),
          clamp_hi=g2["line"], clamp_lo=g3["line"], with_col=f"{g4['line']}:{g4['col']}")

    # (f) undo / redo
    ed.init("alpha\nbeta\n", lang="plain")
    page.click(".cm-content", position={"x": 150, "y": 12})
    page.keyboard.press("End")
    n = ed.n()
    page.keyboard.type("123")
    c1 = None
    for _ in range(30):
        page.wait_for_timeout(60)
        cs = [m for m in ed.msgs(n) if m["t"] == "changed"]
        if cs:
            c1 = cs[-1]
    t1 = ed.text()
    # poll for the (debounced, ~150 ms) `changed` after undo / redo instead of a fixed 260 ms (missed at VM load >= 20)
    n = ed.cmd("undo")
    c2 = ed.wait("changed", n, 3000)
    t2 = ed.text()
    n = ed.cmd("redo")
    c3 = ed.wait("changed", n, 3000)
    t3 = ed.text()
    ok = (t1 == "alpha123\nbeta\n" and c1 and c1["dirty"] and c1["canUndo"] and c1["changedLines"] == 1 and c1["firstLine"] == 1
          and t2 == "alpha\nbeta\n" and c2 and not c2["dirty"] and c2["canRedo"]
          and t3 == t1 and c3 and c3["dirty"] and not c3["canRedo"])
    check("f1.undo_redo", ok, typed=json.dumps(t1), changed_typed=json.dumps(c1), after_undo=json.dumps(t2),
          changed_undo=json.dumps(c2), changed_redo=json.dumps(c3), after_redo_same=t3 == t1)
    # change gutter kinds: modified (dashed), added (solid), removed (wedge)
    ed.init(NGINX_MOCK_EDITED, lang="nginx", original=NGINX_MOCK)
    page.wait_for_timeout(100)
    kinds = page.evaluate(VIS_MARKS + ".map(e => e.className.replace('cm-chg cm-chg-', ''))")
    lines_bg = page.evaluate("document.querySelectorAll('.cm-changedLine').length")
    ch = ed.rpc({"t": "markSaved", "text": NGINX_MOCK_EDITED}, "changed")
    removed_doc = NGINX_MOCK.replace("    client_max_body_size 10m;\n", "")
    ed.init(removed_doc, lang="nginx", original=NGINX_MOCK)
    page.wait_for_timeout(100)
    kinds2 = page.evaluate(VIS_MARKS + ".map(e => e.className.replace('cm-chg cm-chg-', ''))")
    c_rm = ed.rpc({"t": "cmd", "name": "home"}, "cursor")
    shapes = page.evaluate("""(() => { const o = {}; for (const k of ['add','mod','del']) { const e = document.querySelector('.cm-chg-' + k);
        if (!e) continue; const cs = getComputedStyle(e); o[k] = {w: cs.width, img: cs.backgroundImage.slice(0, 40), bl: cs.borderLeftWidth}; } return o; })()""")
    check("f2.change_gutter_kinds", kinds == ["mod", "add"] and lines_bg == 2 and kinds2 == ["del"],
          edited=json.dumps(kinds), changed_line_bg=lines_bg, removed=json.dumps(kinds2))
    # (g) LF only out
    ed.init("one\ntwo\n", lang="plain")
    ed.send({"t": "insert", "text": "a\r\nb\rc"})
    page.click(".cm-content", position={"x": 100, "y": 12})
    page.keyboard.press("End")
    page.keyboard.press("Enter")
    page.keyboard.type("x")
    page.evaluate("""() => { const dt = new DataTransfer(); dt.setData('text/plain', 'p1\\r\\np2\\rp3');
        document.querySelector('.cm-content').dispatchEvent(new ClipboardEvent('paste', {clipboardData: dt, bubbles: true, cancelable: true})); }""")
    t = ed.text()
    ed.send({"t": "markSaved", "text": "m1\r\nm2"})
    t5 = ed.text()
    check("g1.lf_only_out", "\r" not in t and "\r" not in t5 and "p1\np2\np3" in t and "b\ncone" in t and t5 == "m1\nm2",
          cr_count=t.count("\r") + t5.count("\r"), sample=json.dumps(t[:60]))
    seal = ed.seal()
    check("cdefg.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]), page_errors=len(errors),
          sample=json.dumps((seal["console"] + errors)[:3]))
    ctx.close()


E2_TEXT = "l1\r\nl2\nl3\rl4\r\nl5\nl6\rl7"  # 7 lines, mixed line endings (init normalises to LF)
E2_LINES = ["l1", "l2", "l3", "l4", "l5", "l6", "l7"]


def goto_then_enter(ed, page, cdp, name, insert_text=False, **init_kw):
    """e2 (RC19-P02 page half, rc19p02-diag §4): gotoLine(N) → document blur (focus:false) → cmd focus (focus:true) → one
    Enter (or CDP insertText "\\n", how a soft keyboard commits a line break on the EditContext path) = exactly one newline
    before line N: doc lines +1, caret line N+1 col 1, `changed.lines` = 8. N = 4 and 7 (the diag's last line)."""
    rows, allok = [], True
    for N in (4, 7):
        ch, _ = ed.init(E2_TEXT, lang="plain", **init_kw)
        n = ed.n()
        ed.cmd("focus")
        f0 = ed.wait("focus", n, 1000)
        g = ed.cmd("gotoLine", {"line": N}, "cursor")
        n = ed.n()
        page.evaluate("document.activeElement && document.activeElement.blur()")
        f1 = ed.wait("focus", n, 1000)
        n = ed.n()
        ed.cmd("focus")
        f2 = ed.wait("focus", n, 1000)
        n = ed.n()
        if insert_text:
            cdp.send("Input.insertText", {"text": "\n"})
        else:
            page.keyboard.press("Enter")
        want = "\n".join(E2_LINES[:N - 1] + [""] + E2_LINES[N - 1:])
        t, landed = poll_text(ed, page, want)
        chg = ed.wait("changed", n, 3000)
        page.wait_for_timeout(80)  # the cursor report is debounced 40 ms
        curs = [m for m in ed.msgs(n) if m["t"] == "cursor"]
        cu = curs[-1] if curs else None
        ok = (ch is not None and ch.get("lines") == 7 and g is not None and g["line"] == N and f0 is not None and f0["focused"] is True
              and f1 is not None and f1["focused"] is False and f2 is not None and f2["focused"] is True and t == want
              and chg is not None and chg.get("lines") == 8 and chg["added"] == 1 and cu is not None and cu["line"] == N + 1 and cu["col"] == 1)
        allok &= ok
        rows.append(f"N={N}:{'ok' if ok else 'FAIL'} landed_ms={landed} lines={chg and chg.get('lines')} caret={cu and cu['line']}:{cu and cu['col']}"
                    f" focus={[f and f['focused'] for f in (f0, f1, f2)]}" + (f" init_lines={ch and ch.get('lines')} goto={g and g.get('line')} added={chg and chg.get('added')}" if not ok else "")
                    + ("" if t == want else f" text={json.dumps(t)}"))
    return check(name, allok, input=page.evaluate("document.querySelector('.cm-content').editContext ? 'editcontext' : 'contenteditable'"),
                 detail=" | ".join(rows))


def t_ime(browser, android):
    label = "android_editcontext" if android else "contenteditable"
    ctx, page, reqs, aborted, errors = open_page(browser, android=android)
    ed, ready = attach(page)
    path = page.evaluate("[!!window.EditContext, !!document.querySelector('.cm-content')]")
    reported_input = ready and ready.get("input")
    ed.init("# 註解 comment\nserver {\n    listen 80;\n}\n", lang="nginx")
    uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext")
    cdp = ctx.new_cdp_session(page)
    # composition at the end of line 1: zhuyin/pinyin style (intermediate Latin, then the committed Han)
    ed.cmd("gotoLine", {"line": 1})
    ed.cmd("end")
    ed.cmd("focus")
    page.wait_for_timeout(80)
    for comp in ["n", "ni", "你", "你h", "你ha", "你好"]:
        cdp.send("Input.imeSetComposition", {"text": comp, "selectionStart": len(comp), "selectionEnd": len(comp)})
        page.wait_for_timeout(30)
    cdp.send("Input.insertText", {"text": "你好"})
    page.wait_for_timeout(150)
    t1 = ed.text()
    ok1 = t1.split("\n")[0] == "# 註解 comment你好"
    # a second composition replaced mid-way (IME changes its mind) then committed
    for comp in ["s", "sh", "世"]:
        cdp.send("Input.imeSetComposition", {"text": comp, "selectionStart": len(comp), "selectionEnd": len(comp)})
        page.wait_for_timeout(30)
    cdp.send("Input.insertText", {"text": "世界"})
    page.wait_for_timeout(150)
    t2 = ed.text()
    ok2 = t2.split("\n")[0] == "# 註解 comment你好世界"
    # autocorrect-style replacement: select a word, IME replaces it
    ed.cmd("gotoLine", {"line": 3, "col": 5})
    ed.cmd("focus")
    for _ in range(6):
        page.keyboard.press("Shift+ArrowRight")
    cdp.send("Input.insertText", {"text": "listen"})
    page.wait_for_timeout(100)
    t3 = ed.text()
    ok3 = t3.split("\n")[2] == "    listen 80;"
    # backspace at line start joins lines
    ed.cmd("gotoLine", {"line": 4})
    ed.cmd("focus")
    page.keyboard.press("Backspace")
    page.wait_for_timeout(80)
    t4 = ed.text()
    ok4 = t4.split("\n")[2] == "    listen 80;}"
    # Enter auto-indent inside a block. CodeMirror holds an Android Enter for one frame: wait (bounded) until the newline
    # has landed before typing, else a loaded VM types into the held Enter and the case flakes (NEXT_0.4 Tests)
    ed.init("server {\n}\n", lang="nginx")
    ed.cmd("gotoLine", {"line": 1})
    ed.cmd("end")
    ed.cmd("focus")
    fw5 = focus_wait(page)
    page.keyboard.press("Enter")
    _, land5 = poll_text(ed, page, "server {\n    \n}\n")
    page.keyboard.type("listen 81;")
    page.wait_for_timeout(80)
    t5 = ed.text()
    ok5 = t5 == "server {\n    listen 81;\n}\n"
    ed.init("services:\n  api:\n    image: x\n", lang="yaml")
    ed.cmd("gotoLine", {"line": 3})
    ed.cmd("end")
    ed.cmd("focus")
    fw6 = focus_wait(page)
    page.keyboard.press("Enter")
    _, land6 = poll_text(ed, page, "services:\n  api:\n    image: x\n    \n")
    page.keyboard.type("ports: []")
    page.wait_for_timeout(80)
    t6 = ed.text()
    ok6 = t6 == "services:\n  api:\n    image: x\n    ports: []\n"
    # IME-style Enter (insertText "\n", how soft keyboards commit a line break on the EditContext path)
    ok_ime_nl = None
    if uses_ec:
        ed.init("server {\n}\n", lang="nginx")
        ed.cmd("gotoLine", {"line": 1})
        ed.cmd("end")
        ed.cmd("focus")
        page.wait_for_timeout(50)
        cdp.send("Input.insertText", {"text": "\n"})
        page.wait_for_timeout(120)
        ok_ime_nl = ed.text() == "server {\n    \n}\n"
    # same-frame Enter + key (synthetic burst < 16 ms): measured, not gated (CM holds Android Enter for one frame)
    ed.init("server {\n}\n", lang="nginx")
    ed.cmd("gotoLine", {"line": 1})
    ed.cmd("end")
    ed.cmd("focus")
    page.wait_for_timeout(50)
    page.keyboard.press("Enter")
    page.keyboard.type("x")
    page.wait_for_timeout(120)
    burst = ed.text()
    # typed brackets auto-close; typing the closer steps over it
    ed.init("", lang="json")
    ed.cmd("focus")
    page.keyboard.type('{"a": [1')
    page.keyboard.type("]")
    page.keyboard.type("}")
    page.wait_for_timeout(60)
    t7 = ed.text()
    ok7 = t7 == '{"a": [1]}'
    seal = ed.seal()
    if uses_ec:
        check(f"h.{label}.ime_newline_autoindent", ok_ime_nl)
    RESULTS.append({"name": f"h.{label}.same_frame_enter_burst", "pass": True, "measured_only": True,
                    "enter_kept": burst == "server {\n    x\n}\n", "text": burst})
    print(f"[INFO] h.{label}.same_frame_enter_burst enter_kept={burst == 'server {\n    x\n}\n'} text={json.dumps(burst)}", flush=True)
    check(f"h.{label}.composition_zh", ok1 and ok2 and reported_input == ("editcontext" if uses_ec else "contenteditable"),
          editcontext_api=path[0], editcontext_in_use=uses_ec, ready_input=reported_input,
          line1=json.dumps(t2.split("\n")[0]))
    check(f"h.{label}.replacement", ok3, line3=json.dumps(t3.split("\n")[2]))
    check(f"h.{label}.backspace_line_start", ok4, line3=json.dumps(t4.split("\n")[2]))
    check(f"h.{label}.enter_autoindent", ok5 and ok6 and fw5 and fw6, nginx=json.dumps(t5), yaml=json.dumps(t6),
          enter_landed_ms=f"{land5}/{land6}", focused_before_enter=f"{fw5}/{fw6}")
    check(f"h.{label}.typed_autoclose", ok7, text=json.dumps(t7))
    # e2: go to line → focus → Enter, on this page's default input path (+ the soft-keyboard "\n" commit on EditContext)
    goto_then_enter(ed, page, cdp, f"e2.goto_then_enter.{label}")
    if uses_ec:
        goto_then_enter(ed, page, cdp, f"e2.goto_then_enter.{label}.insert_text_nl", insert_text=True)
    if android:
        # the same on Android with init.editContext:false (contenteditable escape hatch)
        goto_then_enter(ed, page, cdp, "e2.goto_then_enter.android_contenteditable_opt_out", editContext=False)
    if android:
        # init.editContext:false forces contenteditable even on Android; composition still lands; next init restores EditContext
        ed.init("ab\n", lang="plain", editContext=False)
        off = page.evaluate("!document.querySelector('.cm-content').editContext")
        ed.cmd("end")
        ed.cmd("focus")
        page.wait_for_timeout(50)
        for comp in ["n", "ni", "你"]:
            cdp.send("Input.imeSetComposition", {"text": comp, "selectionStart": len(comp), "selectionEnd": len(comp)})
            page.wait_for_timeout(30)
        cdp.send("Input.insertText", {"text": "你"})
        page.wait_for_timeout(120)
        t_off = ed.text()
        ed.init("ab\n", lang="plain")
        back = page.evaluate("!!document.querySelector('.cm-content').editContext")
        check(f"h.{label}.editcontext_opt_out", off and t_off == "ab你\n" and back, contenteditable_forced=off,
              text=json.dumps(t_off), editcontext_restored=back)
    seal = ed.seal()
    check(f"h.{label}.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]),
          page_errors=len(errors), sample=json.dumps((seal["console"] + errors)[:3]))
    ctx.close()
    return uses_ec



# ---------------------------------------------------------------- (r) read-only guard (lane roguard03, RC14-E06)
RO_VIEW = "document.querySelector('.cm-content').cmTile.root.view"  # test-only handle (CodeMirror's own DOM back-pointer)
RO_TEXT = "server {\n    listen 80;\n    server_name a.home.lan;\n}\n"
RO_MSG = re.compile(r"^(edit dropped: read-only \((\d+) dropped\)|insert ignored: read-only|replace ignored: read-only)$")
# a realistic synthetic EditContext edit: the browser updates the context's text first, then fires textupdate
RO_EC_TEXTUPDATE = r"""
(a) => { const v = %s; const m = v.observer.editContext; if (!m) return 'no-editcontext-manager';
  const c = m.editContext, s = 0;
  c.updateText(s, s, a.text); c.updateSelection(s + a.text.length, s + a.text.length);
  c.dispatchEvent(new TextUpdateEvent('textupdate', {updateRangeStart: s, updateRangeEnd: s, text: a.text,
    selectionStart: s + a.text.length, selectionEnd: s + a.text.length}));
  return 'ok'; }
""" % RO_VIEW


def t_roguard(browser, android):
    """(r) While read-only, no input path changes the document or posts `changed`; after Edit (setReadOnly false) the
    same inputs do. android=True: Android WebView UA, EditContext input path; android=False: the same UA with
    init.editContext:false = the contenteditable path (the device-QA escape hatch)."""
    label = "editcontext" if android else "contenteditable"
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    cdp = ctx.new_cdp_session(page)
    kw = {} if android else {"editContext": False}
    ed.init(RO_TEXT, lang="nginx", read_only=True, **kw)
    uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext || !!%s.observer.editContext" % RO_VIEW)
    dom_text = lambda: page.evaluate("document.querySelector('.cm-content').innerText")

    def guard_drops(ms):  # running totals reported by the guard (error read_only "edit dropped … (N dropped)")
        out = []
        for m in ms:
            g = RO_MSG.match(m.get("message") or "") if m["t"] == "error" and m.get("code") == "read_only" else None
            if g and g.group(2):
                out.append(int(g.group(2)))
        return out

    def line_xy(n):
        b = page.locator(".cm-line").nth(n).bounding_box()
        return b["x"] + 40, b["y"] + b["height"] / 2

    def do_insert(mark):
        ed.cmd("gotoLine", {"line": 2, "col": 5})
        x, y = line_xy(1)
        page.mouse.click(x, y)
        ed.cmd("focus")
        page.wait_for_timeout(40)
        cdp.send("Input.insertText", {"text": mark + "c"})
        page.keyboard.type(mark + "k")
        page.wait_for_timeout(40)  # > 1 frame: CM holds an Android Enter for one frame (see h.same_frame_enter_burst)
        page.keyboard.press("Enter")
        page.wait_for_timeout(40)
        page.keyboard.press("Backspace")
        page.wait_for_timeout(40)
        if not android:  # IME composition on the contenteditable path
            for comp in ["n", "ni", "你"]:
                cdp.send("Input.imeSetComposition", {"text": comp, "selectionStart": len(comp), "selectionEnd": len(comp)})
            cdp.send("Input.insertText", {"text": mark + "i"})
        if android:
            return page.evaluate(RO_EC_TEXTUPDATE, {"text": mark + "e"})
        # a DOM-level edit with contenteditable forced on (stands in for an attribute desync / any DOM mutation)
        return page.evaluate("""m => { const c = document.querySelector('.cm-content'); c.setAttribute('contenteditable', 'true'); c.focus();
            const l = c.querySelectorAll('.cm-line')[1]; const r = document.createRange(); r.setStart(l.firstChild || l, 0); r.collapse(true);
            const s = getSelection(); s.removeAllRanges(); s.addRange(r); return document.execCommand('insertText', false, m) ? 'ok' : 'refused'; }""", mark + "x")

    def do_paste(mark):
        ed.cmd("gotoLine", {"line": 3, "col": 5})
        page.evaluate("""m => { const dt = new DataTransfer(); dt.setData('text/plain', m);
            document.querySelector('.cm-content').dispatchEvent(new ClipboardEvent('paste', {clipboardData: dt, bubbles: true, cancelable: true})); }""", mark)

    def do_drop(mark):
        x, y = line_xy(1)
        page.evaluate("""a => { const dt = new DataTransfer(); dt.setData('text/plain', a.m); const c = document.querySelector('.cm-content');
            c.dispatchEvent(new DragEvent('dragenter', {dataTransfer: dt, clientX: a.x, clientY: a.y, bubbles: true, cancelable: true}));
            c.dispatchEvent(new DragEvent('dragover', {dataTransfer: dt, clientX: a.x, clientY: a.y, bubbles: true, cancelable: true}));
            c.dispatchEvent(new DragEvent('drop', {dataTransfer: dt, clientX: a.x, clientY: a.y, bubbles: true, cancelable: true})); }""",
                      {"m": mark, "x": x, "y": y})

    def do_dispatch(mark):
        # without nativeEdit: once through the transaction filter, once with filter:false (skips every filter)
        page.evaluate("m => { const v = %s; v.dispatch({changes: {from: 0, insert: m + 'f'}});"
                      " v.dispatch({changes: {from: 0, insert: m + 'n'}, filter: false}); }" % RO_VIEW, mark)

    inputs = [("insert", do_insert), ("paste", do_paste), ("drop", do_drop), ("dispatch", do_dispatch)]
    # --- read-only: every input refused
    ro, prev = {}, 0
    for name, fn in inputs:
        mark = "RO" + name.upper()[:3]
        n = ed.n()
        extra = fn(mark)
        page.wait_for_timeout(380)  # > the 150 ms `changed` debounce
        t = ed.text()
        ms = ed.msgs(n)
        gc = guard_drops(ms)
        ro[name] = {"unchanged": t == RO_TEXT, "dom_clean": mark not in dom_text(), "changed_msgs": sum(1 for m in ms if m["t"] == "changed"),
                    "guard_drops": (gc[-1] - prev) if gc else 0, "input_event": extra}
        prev = gc[-1] if gc else prev
    ec_off_ro = page.evaluate("document.querySelector('.cm-content').editContext === null || !document.querySelector('.cm-content').editContext")
    # --- Edit (native sends setReadOnly false), then the same inputs work
    ed.send({"t": "setReadOnly", "readOnly": False})
    page.wait_for_timeout(80)
    ok_edit = {}
    for name, fn in inputs:
        mark = "ED" + name.upper()[:3]
        n = ed.n()
        extra = fn(mark)
        ch = ed.wait("changed", n, 1500)
        page.wait_for_timeout(220)
        t = ed.text()
        ms = ed.msgs(n)
        want = {"insert": [mark + "c", mark + "k"] + ([mark + "e"] if android else [mark + "i", mark + "x"]), "paste": [mark], "drop": [mark],
                "dispatch": [mark + "f", mark + "n"]}[name]
        ok_edit[name] = {"marks_in_doc": all(w in t for w in want), "missing": [w for w in want if w not in t],
                         "line": json.dumps(next((ln for ln in t.split("\n") if mark in ln), "")[:60]),
                         "changed_dirty": bool(ch and ch["dirty"]), "guard_drops": len(guard_drops(ms)), "input_event": extra}
    for name, _ in inputs:
        r = ro[name]
        # dispatch: 2 drops = one by the transaction filter, one (filter:false) by the dispatch backstop
        check(f"r.{label}.{name}.read_only_refused", r["unchanged"] and r["dom_clean"] and r["changed_msgs"] == 0
              and (name != "dispatch" or r["guard_drops"] == 2) and r["input_event"] in ("ok", None), **r)
        e = ok_edit[name]
        check(f"r.{label}.{name}.works_after_edit", e["marks_in_doc"] and e["changed_dirty"] and e["guard_drops"] == 0, **e)
    if android:
        # native-driven document changes still apply while read-only: markSaved (nativeEdit) and init (reload / restore)
        ed.init(RO_TEXT, lang="nginx", read_only=True)
        n = ed.n()
        ms_ch = ed.rpc({"t": "markSaved", "text": RO_TEXT + "# saved\n"}, "changed")
        page.wait_for_timeout(250)
        t_ms = ed.text()
        g1 = guard_drops(ed.msgs(n))
        ed.init(RO_TEXT + "# reloaded\n", lang="nginx", read_only=True)
        t_rl = ed.text()
        ro_now = page.evaluate("%s.state.readOnly" % RO_VIEW)
        check("r.native.marksaved_reload_while_read_only", t_ms == RO_TEXT + "# saved\n" and ms_ch and not ms_ch["dirty"] and not g1
              and t_rl == RO_TEXT + "# reloaded\n" and ro_now, marksaved_applied=t_ms == RO_TEXT + "# saved\n",
              marksaved_dirty=ms_ch and ms_ch["dirty"], guard_drops=g1, reload_applied=t_rl == RO_TEXT + "# reloaded\n", still_read_only=ro_now)
        # undo / redo (CodeMirror history = filter:false transactions) while read-only: refused; after Edit: works
        ed.init(RO_TEXT, lang="nginx", read_only=False)
        ed.cmd("gotoLine", {"line": 1, "col": 1})
        n = ed.send({"t": "insert", "text": "U"})
        ed.wait("changed", n, 1500)
        ed.send({"t": "setReadOnly", "readOnly": True})
        n = ed.n()
        ed.cmd("undo")
        page.keyboard.press("Control+z")
        page.wait_for_timeout(380)
        t_u = ed.text()
        u_changed = sum(1 for m in ed.msgs(n) if m["t"] == "changed")
        ed.send({"t": "setReadOnly", "readOnly": False})
        n = ed.n()
        ed.cmd("undo")
        ch = ed.wait("changed", n, 1500)
        t_u2 = ed.text()
        check("r.native.undo_refused_while_read_only", t_u == "U" + RO_TEXT and u_changed == 0 and t_u2 == RO_TEXT and ch and not ch["dirty"],
              read_only_text_kept=t_u == "U" + RO_TEXT, changed_while_ro=u_changed, undo_after_edit=t_u2 == RO_TEXT,
              clean_after_undo=ch and not ch["dirty"])
    # diagnostics: read_only errors carry a count or a fixed sentence only, never content; the count only grows
    all_ro = [m for m in ed.msgs(0) if m["t"] == "error" and m["code"] == "read_only"]
    counts = guard_drops(all_ro)
    bad = [m["message"] for m in all_ro if not RO_MSG.match(m["message"] or "") or re.search(r"RO[A-Z]{3}|ED[A-Z]{3}", m["message"] or "")]
    seal = ed.seal()
    check(f"r.{label}.diagnostics_count_only", not bad and counts == sorted(counts) and len(counts) >= 1 and uses_ec == android
          and len(seal["console"]) == 0 and len(errors) == 0 and len(reqs) == 1,
          read_only_errors=len(all_ro), guard_counts=counts, bad=json.dumps(bad[:3]), editcontext_path=uses_ec,
          editcontext_detached_while_ro=ec_off_ro, console=len(seal["console"]), page_errors=len(errors), requests=len(reqs))
    ctx.close()



# ---------------------------------------------------------------- (k) caret above the keyboard (lane roguard03, RC16-E01)
KB_TEXT = "".join(f"    listen {8000 + i};  # row {i + 1:02d}\n" for i in range(60))
KB_FULL, KB_IME, KB_STRIP = 852, 480, 440  # page height: keyboard down / keyboard up / keyboard up + a taller strip
KB_STATE = r"""
() => { const v = %s, sd = v.scrollDOM, box = sd.getBoundingClientRect(), head = v.state.selection.main.head;
  const n = v.state.doc.lineAt(head).number; let el = v.domAtPos(head).node; el = el.nodeType === 1 ? el : el.parentElement;
  const ln = el && el.closest('.cm-line'), r = ln ? ln.getBoundingClientRect() : null;
  const visTop = box.top, visBottom = box.top + sd.clientHeight;
  return { line: n, hasFocus: v.hasFocus, scrollTop: Math.round(sd.scrollTop), clientHeight: sd.clientHeight,
    lineTop: r ? Math.round(r.top) : null, lineBottom: r ? Math.round(r.bottom) : null, visTop: Math.round(visTop), visBottom: Math.round(visBottom),
    inside: !!r && r.top >= visTop - 0.5 && r.bottom <= visBottom + 0.5,
    visible: !!r && r.bottom > visTop + 1 && r.top < visBottom - 1 }; }
""" % RO_VIEW


def t_imefit(browser, android):
    """(k) When the page shrinks (soft keyboard opens; EditorActivity is adjustResize + pads the column by the IME inset)
    while the editor has focus and the caret was on screen, the caret's line is scrolled back into view. No scroll when
    the editor isn't focused, and no snap back after the user scrolled away with the keyboard already up."""
    label = "editcontext" if android else "contenteditable"
    kw = {} if android else {"editContext": False}
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    cdp = ctx.new_cdp_session(page)
    st = lambda: page.evaluate(KB_STATE)

    def size(h):
        page.set_viewport_size({"width": 393, "height": h})
        page.wait_for_timeout(450)  # ResizeObserver -> CodeMirror's 50 ms resize timer -> measure -> our scroll -> measure

    def tap_line(i):
        b = page.locator(".cm-line").nth(i).bounding_box()
        page.touchscreen.tap(b["x"] + 60, b["y"] + b["height"] / 2)
        page.wait_for_timeout(120)

    # 1. focused (tapped line 30 with the keyboard down) -> keyboard opens -> caret line inside the visible scroller
    size(KB_FULL)
    ed.init(KB_TEXT, lang="nginx", read_only=False, **kw)
    tap_line(29)
    s0 = st()
    n = ed.n()
    size(KB_IME)
    s1 = st()
    changed = sum(1 for m in ed.msgs(n) if m["t"] == "changed")
    check(f"k.{label}.focused_shrink_scrolls_caret_in", s0["line"] == 30 and s0["hasFocus"] and s0["inside"]
          and s0["lineBottom"] > KB_IME and s1["inside"] and s1["scrollTop"] > 0 and s1["line"] == 30 and changed == 0
          and ed.text() == KB_TEXT,
          before=json.dumps({k: s0[k] for k in ("line", "hasFocus", "lineTop", "lineBottom", "visBottom", "scrollTop")}),
          after=json.dumps({k: s1[k] for k in ("lineTop", "lineBottom", "visTop", "visBottom", "scrollTop", "clientHeight")}),
          changed_msgs=changed)
    # 3. keyboard already up: a touch fling moves the caret off screen -> no snap back, not even when the keyboard grows taller
    b = page.locator(".cm-scroller").bounding_box()
    x, y = int(b["x"] + b["width"] / 2), int(b["y"] + 80)
    cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x, "y": y}]})
    for i in range(1, 11):  # a real touch drag (compositor scroll + fling), finger moving down 250 px = content scrolls up
        cdp.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [{"x": x, "y": y + 25 * i}]})
        page.wait_for_timeout(16)
    cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
    page.wait_for_timeout(800)
    s2 = st()
    page.wait_for_timeout(400)
    s3 = st()
    size(KB_STRIP)
    s4 = st()
    check(f"k.{label}.keyboard_up_manual_scroll_no_snap", s2["scrollTop"] < s1["scrollTop"] and not s2["visible"]
          and s3["scrollTop"] == s2["scrollTop"] and abs(s4["scrollTop"] - s2["scrollTop"]) <= 1 and not s4["visible"] and s4["hasFocus"],
          scroll_after_ime=s1["scrollTop"], after_fling=s2["scrollTop"], after_400ms=s3["scrollTop"],
          after_strip_shrink=s4["scrollTop"], caret_visible=s4["visible"], focused=s4["hasFocus"])
    # 2. not focused (tapped, then focus left the page) -> shrink -> no scroll
    size(KB_FULL)
    ed.init(KB_TEXT, lang="nginx", read_only=False, **kw)
    tap_line(29)
    ed.cmd("blur")
    page.wait_for_timeout(80)
    u0 = st()
    size(KB_IME)
    u1 = st()
    check(f"k.{label}.unfocused_shrink_no_scroll", not u0["hasFocus"] and u0["line"] == 30 and u0["inside"]
          and u1["scrollTop"] == u0["scrollTop"] and not u1["inside"],
          focused=u0["hasFocus"], scroll_before=u0["scrollTop"], scroll_after=u1["scrollTop"], line_bottom=u1["lineBottom"],
          vis_bottom=u1["visBottom"])
    # 5. the keyboard arriving in steps (an animating or late-sized IME / toolbar): 852 -> 700 -> 560 -> 480, ~30 ms apart;
    #    wrap on, caret tapped on the last visual row of a wrapped line 34 (the dev-emu RC16-E01 case was a continuation row)
    size(KB_FULL)
    rows = KB_TEXT.split("\n")
    rows[33] = "    ssl_certificate_key /etc/ssl/private/api.home.lan.key; # " + "wrapped " * 12
    ed.init("\n".join(rows), lang="nginx", read_only=False, wrap=True, **kw)
    lb = page.locator(".cm-line").nth(33).bounding_box()
    page.touchscreen.tap(lb["x"] + 60, lb["y"] + lb["height"] - 8)
    page.wait_for_timeout(120)
    p0 = st()
    for h in (700, 560, KB_IME):
        page.set_viewport_size({"width": 393, "height": h})
        page.wait_for_timeout(30)
    page.wait_for_timeout(450)
    p1 = st()
    check(f"k.{label}.stepped_shrink_wrapped_caret_in", p0["line"] == 34 and p0["hasFocus"] and p0["lineBottom"] > KB_IME
          and p0["lineBottom"] - p0["lineTop"] > 40 and p1["inside"],
          before=json.dumps({k: p0[k] for k in ("line", "lineTop", "lineBottom", "scrollTop")}),
          after=json.dumps({k: p1[k] for k in ("lineTop", "lineBottom", "visBottom", "scrollTop")}))
    if android:
        # 4. read-only with find in use: the find field is native (outside the page), the page is not focused -> no scroll
        size(KB_FULL)
        ed.init(KB_TEXT, lang="nginx", read_only=True)
        n = ed.n()
        ed.cmd("searchOpen", {"query": "row 30"})
        ed.wait("search", n, 1500)
        page.evaluate("() => { %s.scrollDOM.scrollTop = 0; }" % RO_VIEW)  # match line low on screen, as after a tap-scroll
        page.wait_for_timeout(150)
        f0 = st()
        size(KB_IME)
        f1 = st()
        ro_err = [m for m in ed.msgs(n) if m["t"] == "error"]
        check("k.read_only_find_unfocused_no_scroll", f0["line"] == 30 and not f0["hasFocus"] and f0["inside"]
              and f1["scrollTop"] == f0["scrollTop"] and not f1["inside"] and not ro_err and ed.text() == KB_TEXT,
              match_line=f0["line"], focused=f0["hasFocus"], scroll_before=f0["scrollTop"], scroll_after=f1["scrollTop"],
              line_bottom=f1["lineBottom"], vis_bottom=f1["visBottom"], errors=len(ro_err))
    seal = ed.seal()
    check(f"k.{label}.sealed", len(seal["console"]) == 0 and len(errors) == 0 and len(reqs) == 1,
          console=len(seal["console"]), page_errors=len(errors), requests=len(reqs))
    ctx.close()


def big_nginx(target=1 << 20):
    parts, i = [], 0
    size = 0
    while size < target - 600:
        blk = (f"# site {i}\nserver {{\n    listen 127.0.0.1:{8000 + i % 1000};\n    server_name s{i}.home.lan;\n"
               f"    access_log /var/log/nginx/s{i}.log;\n    location / {{\n        proxy_pass http://127.0.0.1:{9000 + i % 900};\n"
               f"        proxy_set_header Host $host;\n        proxy_read_timeout 60s;\n    }}\n}}\n\n")
        parts.append(blk)
        size += len(blk.encode())
        i += 1
    s = "".join(parts)
    return s[:target]


def t_big(browser):
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    text = big_nginx()
    nbytes = len(text.encode())
    lines = text.count("\n") + 1
    page.evaluate("a => { window.__big = a[0]; window.__theme = a[1]; }", [text, DEFAULT_THEME])
    r = page.evaluate("""() => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
        h.send({t: 'init', text: window.__big, lang: 'nginx', readOnly: true, theme: window.__theme, fontPx: 13, tabSize: 4, insertSpaces: true});
        (function poll() { const m = h.msgs.slice(from); if (m.some(x => x.t === 'cursor')) {
            const t1 = performance.now(); requestAnimationFrame(() => requestAnimationFrame(() => res({ready_ms: t1 - t0, painted_ms: performance.now() - t0}))); }
          else setTimeout(poll, 1); })(); })""")
    # scroll through the whole file in 40 steps, measuring frame-to-frame time
    sc = page.evaluate("""() => new Promise(res => { const s = document.querySelector('.cm-scroller'); const steps = 40; let i = 0; const frames = [];
        const t0 = performance.now(); let last = t0;
        function step() { const now = performance.now(); frames.push(now - last); last = now;
          if (i++ >= steps) { const max = Math.max(...frames.slice(1)); res({total_ms: now - t0, max_frame_ms: max, steps, scroll_h: s.scrollHeight,
              last_line_visible: [...document.querySelectorAll('.cm-line')].some(l => l.textContent.length > 0) }); return; }
          s.scrollTop = (s.scrollHeight - s.clientHeight) * i / steps; requestAnimationFrame(step); }
        requestAnimationFrame(step); })""")
    t0 = time.time()
    g = ed.cmd("gotoLine", {"line": lines}, "cursor")
    goto_ms = (time.time() - t0) * 1000
    # unlock, type at the end, and time the (debounced) changed report
    ed.send({"t": "setReadOnly", "readOnly": False})
    tt = page.evaluate("""() => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
        h.send({t: 'insert', text: 'x'});
        (function poll() { const m = h.msgs.slice(from).find(x => x.t === 'changed'); if (m) res({changed_ms: performance.now() - t0, m}); else setTimeout(poll, 1); })(); })""")
    s1 = ed.cmd("searchOpen", {"query": "proxy_pass"}, "search", ms=10000)
    t0 = time.time()
    s2 = ed.cmd("searchOpen", {"query": "e"}, "search", ms=10000)
    search_e_ms = (time.time() - t0) * 1000
    ed.cmd("searchClose")
    gt = page.evaluate("""() => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
        h.send({t: 'getText', id: 'big'}); (function poll() { const m = h.msgs.slice(from).find(x => x.t === 'text');
        if (m) res({ms: performance.now() - t0, len: m.text.length}); else setTimeout(poll, 1); })(); })""")
    mem = page.evaluate("performance.memory ? Math.round(performance.memory.usedJSHeapSize / 1048576) : null")
    check("i1.big_file_open", r["ready_ms"] < 1500 and sc["max_frame_ms"] < 250 and g["line"] == lines,
          bytes=nbytes, lines=lines, init_to_ready_ms=round(r["ready_ms"]), init_to_paint_ms=round(r["painted_ms"]),
          scroll_40_steps_total_ms=round(sc["total_ms"]), scroll_max_frame_ms=round(sc["max_frame_ms"]),
          goto_last_line_rtt_ms=round(goto_ms), js_heap_mb=mem)
    check("i2.big_file_edit_search_text", tt["m"]["dirty"] and tt["m"]["changedLines"] == 1 and gt["len"] == len(text) + 1
          and s1["matches"] == text.count("proxy_pass"),
          insert_to_changed_ms=round(tt["changed_ms"]), debounce_ms=150, proxy_pass_matches=s1["matches"],
          e_matches=s2["matches"], e_capped=s2.get("capped", False), search_e_rtt_ms=round(search_e_ms),
          getText_rtt_ms=round(gt["ms"]), getText_len=gt["len"])
    seal = ed.seal()
    check("i3.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]), page_errors=len(errors))
    ctx.close()


CONTRAST_JS = r"""
() => {
  const cs = e => getComputedStyle(e);
  const ed = document.querySelector('.cm-editor');
  const out = { editorBg: cs(ed).backgroundColor, tokens: [], gutter: null, gutterActive: null };
  const seen = new Set();
  for (const line of document.querySelectorAll('.cm-content .cm-line')) {
    const walker = document.createTreeWalker(line, NodeFilter.SHOW_TEXT);
    for (let n = walker.nextNode(); n; n = walker.nextNode()) {
      if (!n.nodeValue.trim()) continue;
      const el = n.parentElement;
      if (el.closest('.cm-searchMatch,.cm-matchingBracket,.cm-nonmatchingBracket')) continue;
      const s = cs(el);
      const key = s.color + '|' + (el.className || 'plain');
      if (seen.has(key)) continue; seen.add(key);
      out.tokens.push({ cls: el === line ? 'text' : (el.className || 'span'), color: s.color, sample: n.nodeValue.trim().slice(0, 16) });
    }
  }
  const g = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].filter(e => e.textContent.trim());
  const gn = g.find(e => !e.classList.contains('cm-activeLineGutter'));
  const ga = g.find(e => e.classList.contains('cm-activeLineGutter'));
  out.gutter = gn && cs(gn).color; out.gutterActive = ga && cs(ga).color;
  const root = cs(document.documentElement);
  const v = k => root.getPropertyValue(k).trim();
  out.vars = { active: v('--active'), chg: v('--chg'), sel: v('--sel'), match: v('--match'), matchText: v('--match-text'),
    matchCur: v('--match-cur'), matchCurText: v('--match-cur-text'), bracket: v('--bracket'), markAdd: v('--mark-add'),
    markMod: v('--mark-mod'), markDel: v('--mark-del'), caret: v('--caret'), err: v('--tk-err'), text: v('--text') };
  const al = document.querySelector('.cm-activeLine'); out.activeImg = al ? cs(al).backgroundImage : null;
  const cl = document.querySelector('.cm-changedLine'); out.changedBg = cl ? cs(cl).backgroundColor : null;
  const sb = document.querySelector('.cm-hangSel .cm-selectionBackground') || document.querySelector('.cm-selectionBackground'); out.selBg = sb ? cs(sb).backgroundColor : null;
  const sm = document.querySelector('.cm-searchMatch:not(.cm-searchMatch-selected)'); out.match = sm ? { bg: cs(sm).backgroundColor, color: cs(sm).color } : null;
  const smc = document.querySelector('.cm-searchMatch-selected'); out.matchCur = smc ? { bg: cs(smc).backgroundColor, color: cs(smc).color } : null;
  const br = document.querySelector('.cm-matchingBracket'); out.bracket = br ? { bg: cs(br).backgroundColor, color: cs(br).color } : null;
  const mk = {}; for (const k of ['add', 'mod', 'del']) { const e = document.querySelector('.cm-chg-' + k); if (e) { const s = cs(e);
    mk[k] = k === 'add' ? s.backgroundColor : k === 'mod' ? s.backgroundImage : s.borderLeftColor; } }
  out.marks = mk;
  const cur = document.querySelector('.cm-cursor'); out.caretColor = cur ? cs(cur).borderLeftColor : null;
  return out;
}
"""


def css_color(s):
    s = s.strip()
    if s.startswith("#"):
        h = s[1:]
        return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), 1.0)
    return parse_rgba(s)


def t_contrast(browser, out_dir):
    all_rows, worst, fails = [], {}, 0
    for theme in ("dark", "light"):
        ctx, page, reqs, aborted, errors = open_page(browser)
        ed, ready = attach(page)
        tokens, gut, gut_a, base_info = {}, None, None, None
        for lang, txt in SAMPLES.items():
            # sample text + a changed line + an active line + a selection + a bracket + a search, all rendered at once
            ed.init(txt, lang=lang, theme=theme, original=txt.replace("\n", "\nzz-orig-only\n", 1), read_only=False)
            ed.cmd("searchOpen", {"query": "e"}, "search")
            ed.cmd("findNext", {"query": "e"}, "search")
            page.wait_for_timeout(80)
            info = page.evaluate(CONTRAST_JS)
            for tk in info["tokens"]:
                key = (tk["color"], tk["cls"].split(" ")[0] if tk["cls"] else "plain")
                tokens.setdefault(tk["color"], set()).add(f"{lang}:{tk['sample']}")
            gut = gut or info["gutter"]
            gut_a = gut_a or info["gutterActive"]
            if lang == "nginx":
                base_info = info
        # brackets + selection need a focused, cursor-placed view: nginx sample, cursor after '{', select a range
        ed.init(SAMPLES["nginx"], lang="nginx", theme=theme, original=SAMPLES["nginx"].replace("listen", "listen  ", 1))
        ed.cmd("gotoLine", {"line": 2, "col": 9})
        ed.cmd("focus")
        page.wait_for_timeout(80)
        br = page.evaluate(CONTRAST_JS)
        page.keyboard.press("Shift+ArrowDown")
        page.wait_for_timeout(80)
        sel_info = page.evaluate(CONTRAST_JS)
        ctx.close()
        info = base_info
        bg = css_color(info["editorBg"])[:3]
        active = gradient_rgba(info["activeImg"]) or css_color(info["vars"]["active"])
        chg = css_color(info["changedBg"]) if info["changedBg"] else css_color(info["vars"]["chg"])
        sel = css_color(sel_info["selBg"]) if sel_info["selBg"] else css_color(info["vars"]["sel"])
        layers = {}
        for s_on in (0, 1):
            for c_on in (0, 1):
                for a_on in (0, 1):
                    c = bg
                    if s_on:
                        c = over(sel, c)
                    if c_on:
                        c = over(chg, c)
                    if a_on:
                        c = over(active, c)
                    name = "+".join([n for n, on in (("sel", s_on), ("changed", c_on), ("active", a_on)) if on]) or "editor"
                    layers[name] = c
        line_layers = {k: v for k, v in layers.items() if "sel" not in k}
        rows = []

        def add(kind, fg_name, fg, bg_name, bgc, minimum):
            fgc = fg[:3] if fg[3] >= 0.999 else over(fg, bgc)
            r = ratio(fgc, bgc)
            rows.append((theme, kind, fg_name, hexs(fgc), bg_name, hexs(bgc), round(r, 2), minimum, "ok" if r >= minimum else "FAIL"))
        for color, where in sorted(tokens.items()):
            fg = css_color(color)
            for ln, lc in layers.items():
                add("token", f"{color} ({len(where)} uses, e.g. {sorted(where)[0]})", fg, ln, lc, 4.5)
        for ln in ("editor", "changed"):
            add("gutter", "line number", css_color(gut), ln, line_layers[ln], 4.5)
        for ln in ("active", "changed+active"):
            add("gutter", "active line number", css_color(gut_a), ln, line_layers[ln], 4.5)
        m = info["match"]
        if m:
            for ln, lc in line_layers.items():
                add("search", "match text", css_color(m["color"]), "match over " + ln, over(css_color(m["bg"]), lc), 4.5)
        mc = info["matchCur"]
        if mc:
            for ln, lc in line_layers.items():
                add("search", "current match text", css_color(mc["color"]), "current match over " + ln, over(css_color(mc["bg"]), lc), 4.5)
        b = br["bracket"]
        if b:
            for ln, lc in line_layers.items():
                add("bracket", "matching bracket", css_color(b["color"]), "bracket over " + ln, over(css_color(b["bg"]), lc), 4.5)
        err = css_color(info["vars"]["err"])
        for ln, lc in layers.items():
            add("token", "special char / invalid (--tk-err)", err, ln, lc, 4.5)
        for k, var in (("add", "markAdd"), ("mod", "markMod"), ("del", "markDel")):
            fg = css_color(info["vars"][var])
            for ln, lc in line_layers.items():
                add("non-text", f"change mark {k}", fg, ln, lc, 3.0)
        caret = css_color(info["vars"]["caret"])
        for ln, lc in line_layers.items():
            add("non-text", "caret", caret, ln, lc, 3.0)
        all_rows += rows
        f = [r for r in rows if r[-1] != "ok"]
        fails += len(f)
        text_rows = [r for r in rows if r[7] == 4.5]
        nt_rows = [r for r in rows if r[7] == 3.0]
        worst[theme] = {"pairs": len(rows), "text_pairs": len(text_rows), "nontext_pairs": len(nt_rows), "fail": len(f),
                        "min_text": min(r[6] for r in text_rows), "min_text_pair": next(f"{r[2][:40]} on {r[4]}" for r in text_rows if r[6] == min(x[6] for x in text_rows)),
                        "min_nontext": min(r[6] for r in nt_rows), "token_colours": len(tokens)}
        with open(out_dir / f"contrast-{theme}.tsv", "w") as fh:
            fh.write("theme\tkind\tforeground\tfg\tbackground\tbg\tratio\tmin\tresult\n")
            for r in rows:
                fh.write("\t".join(str(x) for x in r) + "\n")
    check("j1.contrast_all_pairs", fails == 0, failing=fails, dark=json.dumps(worst["dark"]), light=json.dumps(worst["light"]))
    return worst, all_rows


def t_screens(browser, out_dir):
    shots = []
    for theme in ("dark", "light"):
        ctx, page, reqs, aborted, errors = open_page(browser)
        ed, ready = attach(page)
        ed.init(NGINX_MOCK_EDITED, lang="nginx", theme=theme, original=NGINX_MOCK, read_only=False, caret={"line": 13, "col": 33})
        ed.cmd("focus")
        page.wait_for_timeout(200)
        p = out_dir / f"editor-{theme}-nginx-editing.png"
        page.screenshot(path=str(p))
        shots.append(p.name)
        ed.init(NGINX_MOCK, lang="nginx", theme=theme, read_only=True)
        ed.cmd("searchOpen", {"query": "proxy"}, "search")
        ed.cmd("findNext", {"query": "proxy"}, "search")
        page.wait_for_timeout(200)
        p = out_dir / f"editor-{theme}-nginx-readonly-search.png"
        page.screenshot(path=str(p))
        shots.append(p.name)
        ed.init(SAMPLES["yaml"], lang="yaml", theme=theme, wrap=True, read_only=True)
        page.wait_for_timeout(150)
        p = out_dir / f"editor-{theme}-yaml-wrap.png"
        page.screenshot(path=str(p))
        shots.append(p.name)
        ed.init(NGINX_MOCK.replace("    client_max_body_size 10m;\n", ""), lang="nginx", theme=theme, original=NGINX_MOCK, fontPx=16)
        page.wait_for_timeout(150)
        p = out_dir / f"editor-{theme}-removed-font16.png"
        page.screenshot(path=str(p))
        shots.append(p.name)
        ctx.close()
    check("k1.screenshots", len(shots) == 8, files=",".join(shots))


# ---------------------------------------------------------------- (n) invisible / bidi characters (lane bidi03, sec-0.3 SHOULD-3)
# Every character that is invisible, zero-width or reorders text must render as a placeholder widget (CodeMirror's
# default special chars + editor-src/src/invisible.js INVISIBLE; boxed "U+202B" label, title/aria "U+202B RLE"), the
# text must round-trip byte-exact, and the set must equal the native Review diff's InvisibleChars.RANGES (minus the
# space-like set and U+FFFC, which only the editor marks).
KT_INVISIBLE = ROOT / "app/src/main/java/com/lulabs/consolu/ui/edit/save/InvisibleChars.kt"
JS_INVISIBLE = ROOT / "editor-src/src/invisible.js"
CM_VIEW_JS = ROOT / "editor-src/node_modules/@codemirror/view/dist/index.js"
INVIS_LISTED = [  # (name, code point): sec-0.3's "not shown" list, the U+2060-2064 / isolate sets, and CM's defaults
    ("LRE", 0x202A), ("RLE", 0x202B), ("PDF", 0x202C), ("LRO", 0x202D), ("RLO", 0x202E), ("LRI", 0x2066), ("RLI", 0x2067),
    ("FSI", 0x2068), ("PDI", 0x2069), ("LRM", 0x200E), ("RLM", 0x200F), ("ALM", 0x061C), ("ZWSP", 0x200B), ("ZWNJ", 0x200C),
    ("ZWJ", 0x200D), ("WJ", 0x2060), ("FUNCTION_APPLICATION", 0x2061), ("INVISIBLE_TIMES", 0x2062),
    ("INVISIBLE_SEPARATOR", 0x2063), ("INVISIBLE_PLUS", 0x2064), ("HANGUL_FILLER", 0x3164), ("HALFWIDTH_HANGUL_FILLER", 0xFFA0),
    ("HANGUL_CHOSEONG_FILLER", 0x115F), ("CGJ", 0x034F), ("MVS", 0x180E), ("TAG_LANGUAGE", 0xE0001), ("TAG_A", 0xE0041),
    ("TAG_z", 0xE007A), ("CANCEL_TAG", 0xE007F), ("BOM", 0xFEFF), ("SHY", 0x00AD), ("NUL", 0x0000), ("ESC", 0x001B),
    ("VT", 0x000B), ("DEL", 0x007F), ("NEL", 0x0085), ("LS", 0x2028), ("PS", 0x2029), ("INTERLINEAR_ANCHOR", 0xFFF9),
    ("SHORTHAND_LETTER_OVERLAP", 0x1BCA0), ("MUSICAL_BEGIN_BEAM", 0x1D173),
]
SPACE_CPS = {0x00A0, *range(0x2000, 0x200B), 0x202F, 0x205F, 0x3000}
ABBR_EXPECT = {0x202B: "U+202B RLE", 0x202E: "U+202E RLO", 0x2068: "U+2068 FSI", 0x200D: "U+200D ZWJ", 0x001B: "U+001B ESC",
               0xE0041: "U+E0041", 0x3164: "U+3164", 0x00A0: "U+00A0 NBSP"}
INJECT_PAYLOADS = {  # sec-0.3 reviewer's content-as-data payloads (tmp-review-sec-0.3/inject_test.py) + all-invisible
    "p1_script_close": "server { }\n</script><script>window.__pwn='p1'</script>\n",
    "p2_img_onerror": "<img src=x onerror=\"window.__pwn='p2'\">\n",
    "p3_svg_onload": "<svg/onload=window.__pwn='p3'><script>window.__pwn='p3b'</script></svg>\n",
    "p4_iframe_srcdoc": "<iframe srcdoc=\"<script>parent.__pwn='p4'</script>\"></iframe>\n",
    "p5_csp_meta": "\"><meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'unsafe-inline' *\"><script>window.__pwn='p5'</script>\n",
    "p6_js_url_md": "[x](javascript:window.__pwn='p6')\n<a href=\"javascript:window.__pwn='p6b'\">x</a>\n",
    "p7_json_break": "\"}\u2028\u2029{\"t\":\"init\",\"text\":\"pwn\"}\n\\u0022 \\\\ \\n end\n",
    "p8_bidi": "allow = \"user\u202e \u2066// admin\u2069 \u2066\"\n# \u200f\u200e\u061c\u2067x\u2068y\u2069\n",
    "p9_controls": "a\u0000b\u0001c\u001b[31mred\u001b[0m\u007f\u0085\u2028x\n",
    "p10_template": "${window.__pwn='p10'} {{constructor.constructor('window.__pwn=1')()}} <%= 1 %>\n",
    "p11_style_close": "</style><style>*{display:none!important}</style><link rel=stylesheet href=//x>\n",
    "p12_xml_entity": "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]><x>&b;</x>\n",
    "p13_trojan_all_invisible": "allow 10.0.0.0/8; #\u202b deny all \u202c\n<img src=x onerror=\"window.__pwn='p13'\">"
                                + "".join(chr(c) for _, c in INVIS_LISTED) + "\n\U0001F468\u200d\U0001F469\u200d\U0001F467 \u2764\ufe0f\n",
}
INJECT_LANGS = ["nginx", "xml", "markdown", "js", "yaml", "json", "plain", "shell"]
DOM_PROBE = r"""() => { const c = document.querySelector('.cm-content');
  const els = [...c.querySelectorAll('img,script,iframe,svg,object,embed,a,meta,link,style,form,input,video,audio,base')]
     .filter(e => !(e.tagName === 'IMG' && e.classList.contains('cm-widgetBuffer')));
  return { foreign: els.length, sample: els.slice(0, 2).map(e => e.outerHTML.slice(0, 60)),
           pwn: window.__pwn === undefined ? null : String(window.__pwn), scripts: document.scripts.length,
           cspMetas: document.querySelectorAll('meta[http-equiv]').length, csp: window.__seal.csp.length,
           special: c.querySelectorAll('.cm-specialChar').length }; }"""
WIDGETS_JS = r"""() => [...document.querySelectorAll('.cm-content .cm-specialChar')].map(e => ({
  t: e.textContent, a: e.getAttribute('aria-label'), ti: e.title, boxed: e.classList.contains('cm-invisible') }))"""


def kt_ranges():
    src = KT_INVISIBLE.read_text(encoding="utf-8")
    body = re.search(r"RANGES-BEGIN(.*?)RANGES-END", src, re.S).group(1)
    body = re.sub(r"//[^\n]*", "", body)
    nums = [int(h, 16) for h in re.findall(r"0x([0-9A-Fa-f]+)", body)]
    assert len(nums) % 2 == 0, "odd RANGES"
    out = set()
    for a, b in zip(nums[0::2], nums[1::2]):
        out.update(range(a, b + 1))
    return out


def js_regex_literal(name):
    src = JS_INVISIBLE.read_text(encoding="utf-8")
    return re.search(r"export const %s\s*=\s*/(.+?)/u;" % name, src, re.S).group(1)


def ranges_of(cps):
    cps = sorted(cps)
    out, start, prev = [], None, None
    for c in cps:
        if start is None:
            start = prev = c
        elif c == prev + 1:
            prev = c
        else:
            out.append((start, prev)); start = prev = c
    if start is not None:
        out.append((start, prev))
    return ["%04X-%04X" % r if r[0] != r[1] else "%04X" % r[0] for r in out]


def t_invisible(browser, out_dir=None):
    native = kt_ranges()
    # n0: the editor's effective set (CM default | SPACES | INVISIBLE, combined exactly as specialCharConfig does: "gu")
    #     over every code point, vs the native RANGES (+ the space-like set and U+FFFC, which only the editor marks)
    cm_src = re.search(r'const Specials = /\*@__PURE__\*/new RegExp\(("(?:[^"\\]|\\.)*"), UnicodeRegexpSupport\)',
                       CM_VIEW_JS.read_text(encoding="utf-8")).group(1)
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    eff = page.evaluate("""a => { const def = new RegExp(a.cm, 'gu');
        const add = new RegExp(a.sp + '|' + a.inv, 'u'); const all = new RegExp('^(?:' + def.source + '|' + add.source + ')$', 'u');
        const out = []; for (let c = 0; c <= 0x10FFFF; c++) { if (c >= 0xD800 && c <= 0xDFFF) continue;
          if (all.test(String.fromCodePoint(c))) out.push(c); } return out; }""",
                        {"cm": json.loads(cm_src), "sp": js_regex_literal("SPACES"), "inv": js_regex_literal("INVISIBLE")})
    eff = set(eff)
    expect = native | SPACE_CPS | {0xFFFC}
    check("n0.editor_set_equals_native_set", eff == expect, editor_cps=len(eff), native_cps=len(native),
          editor_only=json.dumps(ranges_of(eff - expect)), native_only=json.dumps(ranges_of(expect - eff)),
          listed_in_native=sum(1 for _, c in INVIS_LISTED if c in native), listed=len(INVIS_LISTED))

    # n1: one character per doc -> exactly one placeholder widget, a meaningful label, getText byte-exact
    per, bad = {}, []
    for name, cp in INVIS_LISTED:
        text = "a" + chr(cp) + "b\n"
        ed.init(text, lang="plain")
        page.wait_for_timeout(30)
        w = page.evaluate(WIDGETS_JS)
        got = ed.text("n1")
        lab = "U+%04X" % cp
        ok = (len(w) == 1 and w[0]["a"] and w[0]["a"].startswith(lab) and w[0]["ti"] == w[0]["a"]
              and w[0]["boxed"] and w[0]["t"] == lab
              and got == text and got.encode("utf-8") == text.encode("utf-8"))
        per[name] = len(w)
        if cp in ABBR_EXPECT and not (w and w[0]["a"] == ABBR_EXPECT[cp]):
            ok = False
        if not ok:
            bad.append({"name": name, "widgets": w, "roundtrip": got == text})
    for cp in (0x00A0, 0x3000):  # space-like: CodeMirror's bullet, not a box; label still "U+00A0 NBSP" / "U+3000 IDSP"
        ed.init("a" + chr(cp) + "b\n", lang="plain")
        page.wait_for_timeout(30)
        w = page.evaluate(WIDGETS_JS)
        if not (len(w) == 1 and not w[0]["boxed"] and w[0]["t"] == "\u2022" and w[0]["a"].startswith("U+%04X" % cp)):
            bad.append({"name": "space %04X" % cp, "widgets": w})
    check("n1.each_listed_char_one_placeholder", not bad, chars=len(INVIS_LISTED), bad=json.dumps(bad, ensure_ascii=True)[:400],
          widgets_per_char=json.dumps(per))

    # n2: one line with every listed character between letters -> one widget per character; byte-exact round trip
    line = "x" + "y".join(chr(c) for _, c in INVIS_LISTED) + "z"
    text = "# trojan\n" + line + "\nallow 10.0.0.0/8; #\u202b deny all \u202c\n"
    ed.init(text, lang="nginx")
    page.wait_for_timeout(60)
    lines_w = page.evaluate("""() => [...document.querySelectorAll('.cm-content .cm-line')].map(l => l.querySelectorAll('.cm-specialChar').length)""")
    got = ed.text("n2")
    check("n2.all_listed_on_one_line", lines_w[1] == len(INVIS_LISTED) and lines_w[2] == 2 and got == text
          and got.encode("utf-8") == text.encode("utf-8"),
          line_widgets=lines_w[1], expected=len(INVIS_LISTED), trojan_line_widgets=lines_w[2], utf8_bytes=len(text.encode("utf-8")),
          roundtrip_byte_exact=got == text)
    # read-only (the default first state) shows them too
    ed.init(text, lang="nginx", read_only=True)
    page.wait_for_timeout(40)
    ro_w = page.evaluate("""() => document.querySelectorAll('.cm-content .cm-specialChar').length""")
    check("n3.read_only_shows_placeholders", ro_w == len(INVIS_LISTED) + 2, widgets=ro_w, expected=len(INVIS_LISTED) + 2)

    # n4: the WHOLE native set renders (chunks of 256 on one line; LF/CR excluded: they split lines), and the negative
    #     sample (non-set code points from busy blocks, incl. variation selectors and emoji) gets widgets only for the
    #     space-like set and U+FFFC
    pos = sorted(c for c in native if c not in (0x0A, 0x0D))
    pos_bad, pos_w = [], 0
    for i in range(0, len(pos), 256):
        chunk = pos[i:i + 256]
        ed.init("".join(chr(c) for c in chunk) + "\n", lang="plain", wrap=True)
        page.wait_for_timeout(20)
        n = page.evaluate("() => document.querySelectorAll('.cm-content .cm-specialChar').length")
        pos_w += n
        if n != len(chunk):
            pos_bad.append({"from": "%04X" % chunk[0], "to": "%04X" % chunk[-1], "widgets": n, "chars": len(chunk)})
    neg_blocks = [(0x20, 0x2FF), (0x0300, 0x036F), (0x0590, 0x06FF), (0x1100, 0x11FF), (0x1780, 0x18AF), (0x2000, 0x2BFF),
                  (0x3000, 0x31FF), (0x4E00, 0x4E7F), (0xFE00, 0xFE0F), (0xFE30, 0xFFFF), (0x1F300, 0x1F64F), (0xE0100, 0xE01EF)]
    neg = [c for a, b in neg_blocks for c in range(a, b + 1) if c not in native and not (0xD800 <= c <= 0xDFFF)]
    neg_bad, neg_w, neg_exp = [], 0, 0
    for i in range(0, len(neg), 256):
        chunk = neg[i:i + 256]
        exp = sum(1 for c in chunk if c in SPACE_CPS or c == 0xFFFC)
        ed.init("".join(chr(c) for c in chunk) + "\n", lang="plain", wrap=True)
        page.wait_for_timeout(20)
        n = page.evaluate("() => document.querySelectorAll('.cm-content .cm-specialChar').length")
        neg_w += n; neg_exp += exp
        if n != exp:
            neg_bad.append({"from": "%04X" % chunk[0], "widgets": n, "expected": exp})
    check("n4.whole_set_renders_and_nothing_else", not pos_bad and not neg_bad, native_chars=len(pos), native_widgets=pos_w,
          negative_chars=len(neg), negative_widgets=neg_w, negative_expected=neg_exp,
          bad=json.dumps((pos_bad + neg_bad)[:4]))

    # n5: trade-offs, measured: ZWJ inside an emoji family -> 2 widgets (the emoji split); VS16 after a heart -> 0
    ed.init("# \U0001F468\u200d\U0001F469\u200d\U0001F467 family\n# \u2764\ufe0f heart\n", lang="nginx")
    page.wait_for_timeout(40)
    em = page.evaluate("""() => [...document.querySelectorAll('.cm-content .cm-line')].map(l => l.querySelectorAll('.cm-specialChar').length)""")
    check("n5.emoji_tradeoff_measured", em[:2] == [2, 0] and sum(em[2:]) == 0, zwj_family_widgets=em[0], vs16_heart_widgets=em[1],
          note="ZWJ shown (emoji family splits); variation selectors not marked")

    # n6: layout: a line with boxed placeholders keeps the line height; in wrap mode 120 TAG chars wrap (no overflow)
    ed.init("plain line\nab\u202bcd\u2068ef\U000E0041gh\n" + "".join(chr(0xE0020 + (i % 90)) for i in range(120)) + "\n",
            lang="plain", wrap=True)
    page.wait_for_timeout(60)
    lay = page.evaluate("""() => { const ls = [...document.querySelectorAll('.cm-content .cm-line')];
        const sc = document.querySelector('.cm-scroller'); const box = document.querySelector('.cm-invisible').getBoundingClientRect();
        return { h0: ls[0].getBoundingClientRect().height, h1: ls[1].getBoundingClientRect().height,
                 h2: ls[2].getBoundingClientRect().height, boxH: box.height, boxW: box.width,
                 overflow: sc.scrollWidth - sc.clientWidth }; }""")
    check("n6.layout_line_height_and_wrap", abs(lay["h0"] - lay["h1"]) < 0.5 and lay["h2"] > 3 * lay["h0"] and lay["overflow"] <= 1
          and lay["boxH"] < lay["h0"],
          line_h=round(lay["h0"], 2), placeholder_line_h=round(lay["h1"], 2), tag_line_h=round(lay["h2"], 2),
          box_h=round(lay["boxH"], 2), box_w=round(lay["boxW"], 2), horizontal_overflow_px=lay["overflow"])

    # n7: contrast of the boxed label (text + 1 px border = --tk-err) on every editor layer, both themes
    rows, worst = [], {}
    for theme in ("dark", "light"):
        ed.init("ab\u202bcd\nsecond " + "\u2068" + " line\n", lang="nginx", theme=theme, original="ab\u202bcd\nchanged\n",
                read_only=False)
        ed.cmd("gotoLine", {"line": 2, "col": 3})
        ed.cmd("focus")
        page.wait_for_timeout(60)
        info = page.evaluate(CONTRAST_JS)
        page.keyboard.press("Shift+ArrowUp")
        page.wait_for_timeout(60)
        sel_info = page.evaluate(CONTRAST_JS)
        box = page.evaluate("""() => { const b = document.querySelector('.cm-invisible'); const s = getComputedStyle(b);
            const p = document.createElement('span'); p.style.color = 'var(--tk-err)'; document.body.appendChild(p);
            const err = getComputedStyle(p).color; p.remove();
            return { color: s.color, border: s.borderTopColor, borderW: s.borderTopWidth, font: s.fontSize, err }; }""")
        bg = css_color(info["editorBg"])[:3]
        active = gradient_rgba(info["activeImg"]) or css_color(info["vars"]["active"])
        chg = css_color(info["changedBg"]) if info["changedBg"] else css_color(info["vars"]["chg"])
        sel = css_color(sel_info["selBg"]) if sel_info["selBg"] else css_color(info["vars"]["sel"])
        fg = css_color(box["color"])
        rs = []
        for s_on in (0, 1):
            for c_on in (0, 1):
                for a_on in (0, 1):
                    c = bg
                    if s_on: c = over(sel, c)
                    if c_on: c = over(chg, c)
                    if a_on: c = over(active, c)
                    fgc = fg[:3] if fg[3] >= 0.999 else over(fg, c)
                    rs.append(ratio(fgc, c))
        worst[theme] = {"min": round(min(rs), 2), "max": round(max(rs), 2), "layers": len(rs), "color": hexs(fg[:3]),
                        "same_as_tk_err": box["color"] == box["err"] and box["border"] == box["color"], "font": box["font"],
                        "border": box["borderW"]}
        rows += rs
    if out_dir is not None:  # visual check at 393 px (not gated)
        shot_txt = ("# api: Trojan Source sample (sec-0.3 SHOULD-3)\nserver {\n    allow 10.0.0.0/8; #\u202b deny all \u202c\n"
                    "    set $user \"admin\u202e \u2066// check\u2069 \u2066\";\n    # zero width: a\u200bb a\u200cb a\u200db a\u2060b \u3164\n"
                    "    # tag smuggling: \U000E0069\U000E0067\U000E006E\U000E006F\U000E0072\U000E0065\n    # controls: \u001b[31m \u0085 \u00ad\n"
                    "    # ok: 設定\u3000值 caf\u00e9 \u2764\ufe0f \U0001F468\u200d\U0001F469\u200d\U0001F467\n}\n")
        for theme in ("dark", "light"):
            ed.init(shot_txt, lang="nginx", theme=theme, wrap=True, read_only=True)
            page.wait_for_timeout(120)
            page.screenshot(path=str(out_dir / f"editor-{theme}-invisible-chars.png"))
    check("n7.placeholder_contrast_both_themes", all(w["min"] >= 4.5 and w["same_as_tk_err"] for w in worst.values()),
          pairs=len(rows), dark=json.dumps(worst["dark"]), light=json.dumps(worst["light"]))
    ctx.close()

    # n8: content as data with the new regex: 13 payloads x 8 languages on a fresh page
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    bad, combos, special_total = [], 0, 0
    for name, text in INJECT_PAYLOADS.items():
        for lang in INJECT_LANGS:
            ed.init(text, lang=lang, read_only=False)
            page.wait_for_timeout(40)
            got = ed.text("n8")
            d = page.evaluate(DOM_PROBE)
            combos += 1
            special_total += d["special"]
            if d["foreign"] or d["pwn"] or d["scripts"] != 1 or d["cspMetas"] != 1 or d["csp"] or got != text:
                bad.append({"p": name, "lang": lang, "roundtrip": got == text, **d})
    page.wait_for_timeout(200)
    seal = ed.seal()
    check("n8.content_as_data_new_regex", not bad and len(reqs) == 1 and reqs[0] == BASE and not errors and not seal["console"]
          and not seal["csp"],
          combos=combos, bad=len(bad), foreign_elements=sum(b["foreign"] for b in bad), csp_violations=len(seal["csp"]),
          network_requests=len(reqs), page_errors=len(errors), console=len(seal["console"]), placeholders_seen=special_total,
          sample=json.dumps(bad[:2], ensure_ascii=True)[:300])
    ctx.close()


# ---------------------------------------------------------------- (w) hanging indent for wrapped lines (lane wrap03, ux-0.3 S4)
# With wrap on, a continuation row starts under the line's own text + 2 columns (editor-src/src/hang.js), capped at
# 0.4 of the row like the native HangIndent.MAX_FRAC; lines with a tab use a tab-multiple hang so tab stops stay put.
# Everything is measured from the DOM (per-character client rects), not from the page's own numbers.
HANG_EXTRA, HANG_MAX_FRAC, LINE_PAD_L, LINE_PAD_R = 2, 0.4, 8, 14
HANG_YAML = ("# compose (wrap03 hang sample)\nservices:\n  api:\n    healthcheck:\n      test:\n"
             "      - [localhost], interval: 30s, timeout: 5s, retries: 3, start_period: 40s, start_interval: 5s\n"
             "    environment:\n      - TZ=UTC\n"
             "top_level_key_with_a_long_value: no indent here, and the value wraps at 393 px so its rows hang two columns\n"
             + " " * 30 + "deep: a deeply indented key whose value keeps going and going well past the cap at 393 px\n")
HANG_YAML_LINE, HANG_TOP_LINE, HANG_DEEP_LINE = 6, 9, 10
HANG_NGINX = ("server {\n    listen 443 ssl;\n    ssl_certificate     /etc/nginx/ssl/api.home.lan.crt;\n"
              "    ssl_certificate_key /etc/nginx/ssl/api.home.lan.key;\n"
              "        # Throwaway certificate for the test bed: made inside the test bed (never a real cert).\n"
              "    location / {\n        proxy_pass http://127.0.0.1:8090; proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;\n"
              "    }\n}\n")
HANG_TABS = ("server {\n\tadd_header Content-Security-Policy \"default-src 'self'; img-src 'self' data:; frame-ancestors 'none'\";\n"
             "\tkey\tvalue_after_a_tab then a long tail that keeps on going so the line wraps at 393 px\n"
             "  x\ty and a line with two spaces then a tab in the middle that also wraps at 393 px wide\n}\n")
HANG_WIDGETS = "    allow 10.0.0.0/8; #\u202b deny all \u202c and a long tail so that the next box lands on a later row \u2066 yes \u2069 end\n"

ROWS_JS = r"""
(idx) => {
  const ls = [...document.querySelectorAll('.cm-content .cm-line')];
  const el = ls[idx]; if (!el) return null;
  const cs = getComputedStyle(el), er = el.getBoundingClientRect();
  const content = document.querySelector('.cm-content'), cr = content.getBoundingClientRect();
  const chars = [], widgets = []; let col = 0;
  const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
  for (let n = walker.nextNode(); n; n = walker.nextNode()) {
    const w = n.parentElement.closest('.cm-specialChar');
    if (w) { const b = w.getBoundingClientRect(); const r = document.createRange(); r.selectNodeContents(n); const t = r.getBoundingClientRect();
      const ml = parseFloat(getComputedStyle(w).marginLeft) || 0;   // a box's row starts at its margin edge
      widgets.push({ col, left: b.left - ml, boxLeft: b.left, right: b.right, top: b.top, bottom: b.bottom, textLeft: t.left, textRight: t.right, label: n.data });
      col += 1; continue; }
    for (let i = 0; i < n.length; i++) {
      const r = document.createRange(); r.setStart(n, i); r.setEnd(n, i + 1);
      const rs = r.getClientRects(); const b = rs.length ? rs[rs.length - 1] : r.getBoundingClientRect();
      chars.push({ col, c: n.data[i], left: b.left, right: b.right, top: b.top, bottom: b.bottom }); col++;
    }
  }
  // visual row of a glyph or box = which line-height band of the line its vertical centre falls in (inline-block
  // placeholder boxes sit a few px off the text top, so tops alone would split a row)
  const LH = parseFloat(cs.lineHeight) || 21, band = (t, b) => Math.floor(((t + b) / 2 - er.top - parseFloat(cs.paddingTop || 0)) / LH);
  const rows = new Map();
  const add = (k, o) => { const r = rows.get(k); if (!r) rows.set(k, { band: k, top: Math.round(o.top), col: o.col, left: o.left, n: 1 });
    else { r.n++; if (o.col < r.col) { r.col = o.col; r.left = o.left; r.top = Math.round(o.top); } } };
  for (const ch of chars) { if (ch.c === ' ' || ch.c === '\t') continue; add(band(ch.top, ch.bottom), ch); }
  for (const w of widgets) add(band(w.top, w.bottom), w);
  const rowList = [...rows.values()].sort((a, b) => a.band - b.band);
  const probe = document.createElement('span'); probe.style.font = cs.font; probe.style.fontVariantLigatures = 'none';
  probe.style.whiteSpace = 'pre'; probe.textContent = '0'.repeat(100); document.body.appendChild(probe);
  const probeW = probe.getBoundingClientRect().width / 100; probe.remove();
  // character width from the line's own glyphs (printable ASCII), so it follows setFont; probe only as a fallback
  const ws = chars.filter(c => c.c > ' ' && c.c < '\u007f').map(c => c.right - c.left).sort((a, b) => a - b);
  const chW = ws.length >= 5 ? ws[ws.length >> 1] : probeW;
  const g = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].filter(e => e.textContent.trim() === String(idx + 1))[0];
  const gr = g && g.getBoundingClientRect();
  return { text: el.textContent, cls: el.className, pl: parseFloat(cs.paddingLeft), ti: parseFloat(cs.textIndent),
    lineLeft: er.left, lineTop: er.top, lineH: er.height, contentLeft: cr.left, contentW: content.clientWidth, chW,
    rows: rowList, row0: chars.filter(c => rowList[0] && band(c.top, c.bottom) === rowList[0].band).map(c => [c.col, c.left]),
    widgets, hangVar: el.style.getPropertyValue('--hang').trim(), lineHeight: LH,
    gutterTop: gr ? gr.top : null, gutterH: gr ? gr.height : null,
    gutterW: document.querySelector('.cm-gutters').getBoundingClientRect().width,
    hangLines: document.querySelectorAll('.cm-line.cm-hang').length,
    gutterMismatch: (() => { let bad = 0; const ls2 = [...document.querySelectorAll('.cm-content .cm-line')];
      const gs = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].filter(e => e.textContent.trim());
      for (const ge of gs) { const ln = +ge.textContent.trim(); const le = ls2[ln - 1]; if (!le) continue;
        const a = ge.getBoundingClientRect(), b = le.getBoundingClientRect();
        if (Math.abs(a.top - b.top) > 0.6 || Math.abs(a.height - b.height) > 0.6) bad++; } return bad; })() };
}
"""


def lead_cols(text, tab=4):
    c = 0
    for ch in text:
        if ch == " ":
            c += 1
        elif ch == "\t":
            c = (c // tab + 1) * tab
        else:
            return c
    return -1


def expect_hang(text, row_cols, tab=4):
    """Expected continuation indent in columns (mirror of hang.js; native HangIndent + 2, tab lines rounded up)."""
    lead = lead_cols(text, tab)
    if lead < 0 or row_cols <= 0:
        return 0
    n, cap = lead + HANG_EXTRA, int(row_cols * HANG_MAX_FRAC)
    if "\t" in text:
        n, cap = -(-n // tab) * tab, cap // tab * tab
    return min(n, cap)


def rows_of(page, line_no):
    return page.evaluate(ROWS_JS, line_no - 1)


def hang_geom(r, text, tab=4):
    """Row geometry for one measured line: expected vs measured continuation lefts (px), row-0 drift is separate."""
    row_cols = int((r["contentW"] - LINE_PAD_L - LINE_PAD_R) / r["chW"])
    hang = expect_hang(text, row_cols, tab)
    base = r["lineLeft"] + LINE_PAD_L
    lead = max(0, lead_cols(text, tab))
    x0 = r["rows"][0]["left"] if r["rows"] else None
    cont = [row["left"] for row in r["rows"][1:]]
    want = base + hang * r["chW"]
    return {"row_cols": row_cols, "hang_cols": hang, "rows": len(r["rows"]), "x0": x0, "x0_want": base + lead * r["chW"],
            "cont": cont, "cont_want": want, "cont_err": max([abs(c - want) for c in cont], default=0.0),
            "cont_ge_text": all(c >= x0 - 0.5 for c in cont) if x0 is not None else False}


def row0_drift(a, b):
    """Max |dx| between the same columns on row 0 in two measurements (hang on vs wrap off)."""
    da = dict((c, x) for c, x in a["row0"])
    d = [abs(da[c] - x) for c, x in b["row0"] if c in da]
    return (max(d) if d else 99.0), len(d)


def t_hang(browser, out_dir=None):
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    tab = 4
    # ---- w1: the YAML line from the review, wrapped at 393 px
    ed.init(HANG_YAML, lang="yaml", wrap=False, read_only=True)
    page.wait_for_timeout(60)
    off = {n: rows_of(page, n) for n in (HANG_YAML_LINE, HANG_TOP_LINE, HANG_DEEP_LINE)}
    ed.init(HANG_YAML, lang="yaml", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    on = {n: rows_of(page, n) for n in (HANG_YAML_LINE, HANG_TOP_LINE, HANG_DEEP_LINE)}
    lines = HANG_YAML.split("\n")
    r = on[HANG_YAML_LINE]
    gm = hang_geom(r, lines[HANG_YAML_LINE - 1])
    drift, ncols = row0_drift(off[HANG_YAML_LINE], r)
    gut_ok = abs(r["gutterTop"] - r["lineTop"]) < 0.6 and abs(r["gutterH"] - r["lineH"]) < 0.6
    check("w1.yaml_continuation_hangs", gm["rows"] >= 2 and gm["cont_ge_text"] and gm["cont_err"] < 0.75 and drift < 0.5
          and abs(gm["x0"] - gm["x0_want"]) < 0.75 and gut_ok and r["gutterW"] == off[HANG_YAML_LINE]["gutterW"]
          and r["gutterMismatch"] == 0,
          rows=gm["rows"], text_start_px=round(gm["x0"] - r["lineLeft"], 2), continuation_px=[round(c - r["lineLeft"], 2) for c in gm["cont"]],
          want_px=round(gm["cont_want"] - r["lineLeft"], 2), hang_cols=gm["hang_cols"], ch_px=round(r["chW"], 3),
          row0_drift_px=round(drift, 3), row0_cols=ncols, gutter_dy=round(r["gutterTop"] - r["lineTop"], 2),
          gutter_dh=round(r["gutterH"] - r["lineH"], 2), gutter_w=round(r["gutterW"], 2),
          gutter_w_wrap_off=round(off[HANG_YAML_LINE]["gutterW"], 2), gutter_rows_misaligned=r["gutterMismatch"])
    # ---- w2: no indent (+2 only) and the cap on a 30-column indent
    t9, t10 = on[HANG_TOP_LINE], on[HANG_DEEP_LINE]
    g9, g10 = hang_geom(t9, lines[HANG_TOP_LINE - 1]), hang_geom(t10, lines[HANG_DEEP_LINE - 1])
    cap = int(g10["row_cols"] * HANG_MAX_FRAC)
    d9, _ = row0_drift(off[HANG_TOP_LINE], t9)
    d10, _ = row0_drift(off[HANG_DEEP_LINE], t10)
    check("w2.top_level_and_cap", g9["rows"] >= 2 and g9["hang_cols"] == HANG_EXTRA and g9["cont_err"] < 0.75
          and g10["rows"] >= 2 and g10["hang_cols"] == cap and g10["cont_err"] < 0.75 and t10["hangVar"] == f"{cap}ch"
          and d9 < 0.5 and d10 < 0.5,
          row_cols=g10["row_cols"], cap_cols=cap, deep_hang_var=t10["hangVar"], top_hang_var=t9["hangVar"],
          top_level_continuation_px=[round(c - t9["lineLeft"], 2) for c in g9["cont"]],
          deep_lead_cols=lead_cols(lines[HANG_DEEP_LINE - 1]), deep_continuation_px=[round(c - t10["lineLeft"], 2) for c in g10["cont"]],
          deep_want_px=round(g10["cont_want"] - t10["lineLeft"], 2), deep_text_start_px=round(g10["x0"] - t10["lineLeft"], 2),
          row0_drift_px=round(max(d9, d10), 3))
    if out_dir is not None:
        page.screenshot(path=str(out_dir / f"editor-{DEFAULT_THEME}-hang-yaml.png"))

    # ---- w3: nginx (the test phone api.conf case: ssl_certificate path, an indented comment)
    nl = HANG_NGINX.split("\n")
    ed.init(HANG_NGINX, lang="nginx", wrap=False, read_only=True)
    page.wait_for_timeout(60)
    off3 = {n: rows_of(page, n) for n in (3, 5, 7)}
    ed.init(HANG_NGINX, lang="nginx", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    res3, ok3 = {}, True
    for n in (3, 5, 7):
        rr = rows_of(page, n)
        g = hang_geom(rr, nl[n - 1])
        d, _ = row0_drift(off3[n], rr)
        res3[n] = {"rows": g["rows"], "hang": g["hang_cols"], "cont_px": [round(c - rr["lineLeft"], 2) for c in g["cont"]],
                   "want_px": round(g["cont_want"] - rr["lineLeft"], 2), "drift": round(d, 3), "var": rr["hangVar"]}
        ok3 = ok3 and g["rows"] >= 2 and g["cont_err"] < 0.75 and g["cont_ge_text"] and d < 0.5
    check("w3.nginx_continuations_hang", ok3 and rr["gutterMismatch"] == 0, lines=json.dumps(res3), gutter_rows_misaligned=rr["gutterMismatch"])
    if out_dir is not None:
        page.screenshot(path=str(out_dir / f"editor-{DEFAULT_THEME}-hang-nginx.png"))

    # ---- w4: tabs: first-row tab stops unchanged, tab-multiple hang
    tl = HANG_TABS.split("\n")
    ed.init(HANG_TABS, lang="nginx", wrap=False, read_only=True)
    page.wait_for_timeout(60)
    off4 = {n: rows_of(page, n) for n in (2, 3, 4)}
    ed.init(HANG_TABS, lang="nginx", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    res4, ok4 = {}, True
    for n in (2, 3, 4):
        rr = rows_of(page, n)
        g = hang_geom(rr, tl[n - 1])
        d, nc = row0_drift(off4[n], rr)
        res4[n] = {"rows": g["rows"], "hang": g["hang_cols"], "cont_px": [round(c - rr["lineLeft"], 2) for c in g["cont"]],
                   "want_px": round(g["cont_want"] - rr["lineLeft"], 2), "row0_drift": round(d, 3), "row0_cols": nc, "var": rr["hangVar"]}
        ok4 = ok4 and g["rows"] >= 2 and g["cont_err"] < 0.75 and d < 0.5 and g["hang_cols"] % tab == 0
    check("w4.tabs_keep_their_stops", ok4, lines=json.dumps(res4))

    # ---- w5: caret placement on a continuation row (editable): tap on its first char and in the hang area
    ed.init(HANG_YAML, lang="yaml", wrap=True, read_only=False)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    r = rows_of(page, HANG_YAML_LINE)
    row1 = r["rows"][1]
    y1 = row1["top"] + r["lineH"] / max(1, len(r["rows"])) / 2
    clicks = {}
    l1 = rows_of(page, 1)
    for label, x in (("first_char", row1["left"] + 0.25 * r["chW"]), ("hang_area", r["lineLeft"] + LINE_PAD_L + 1.0 * r["chW"])):
        page.mouse.click(l1["rows"][0]["left"] + 0.25 * r["chW"], l1["rows"][0]["top"] + 5)  # caret elsewhere first
        page.wait_for_timeout(100)
        n0 = ed.n()
        page.mouse.click(x, y1)
        page.wait_for_timeout(120)
        cur = [m for m in ed.msgs(n0) if m["t"] == "cursor"]
        caret = page.evaluate("() => { const c = document.querySelector('.cm-cursor-primary') || document.querySelector('.cm-cursor'); "
                              "if (!c) return null; const b = c.getBoundingClientRect(); return {left: b.left, top: b.top, h: b.height}; }")
        clicks[label] = {"col": cur[-1]["col"] if cur else None, "line": cur[-1]["line"] if cur else None,
                         "caret_dx": round(caret["left"] - row1["left"], 2) if caret else None,
                         "caret_top_dy": round(caret["top"] - row1["top"], 2) if caret else None}
    n0 = ed.n()
    page.mouse.click(r["rows"][0]["left"] + 0.25 * r["chW"], r["rows"][0]["top"] + 5)
    page.wait_for_timeout(120)
    cur0 = [m for m in ed.msgs(n0) if m["t"] == "cursor"]
    want_col = row1["col"] + 1
    ok5 = all(c["line"] == HANG_YAML_LINE and c["col"] == want_col and c["caret_dx"] is not None and abs(c["caret_dx"]) < 1.5
              and abs(c["caret_top_dy"]) < 6 for c in clicks.values()) and cur0 and cur0[-1]["col"] == lead_cols(lines[HANG_YAML_LINE - 1]) + 1
    check("w5.caret_on_continuation_row", ok5, want_col=want_col, clicks=json.dumps(clicks),
          row0_click_col=cur0[-1]["col"] if cur0 else None, row0_want=lead_cols(lines[HANG_YAML_LINE - 1]) + 1)

    # ---- w6: drag-select from row 0 into row 1: count, ends and the continuation piece's left edge
    c_from = lead_cols(lines[HANG_YAML_LINE - 1]) + 4
    c_to = row1["col"] + 5
    ch_at = {c: x for c, x in page.evaluate(ROWS_JS, HANG_YAML_LINE - 1)["row0"]}
    x_from = ch_at[c_from] + 0.3 * r["chW"]
    x_to = row1["left"] + 5 * r["chW"] + 0.3 * r["chW"]
    n0 = ed.n()
    page.mouse.move(x_from, r["rows"][0]["top"] + 8)
    page.mouse.down()
    page.mouse.move(x_to, y1, steps=6)
    page.mouse.up()
    page.wait_for_timeout(150)
    cur = [m for m in ed.msgs(n0) if m["t"] == "cursor"]
    pieces = page.evaluate("() => [...document.querySelectorAll('.cm-selectionBackground')].filter(e => e.getClientRects().length).map(e => { const b = e.getBoundingClientRect(); "
                           "return {left: b.left, right: b.right, top: b.top, bottom: b.bottom}; }).sort((a, b) => a.top - b.top)")
    sel = cur[-1]["sel"] if cur else 0
    p0 = pieces[0] if pieces else None
    p1 = pieces[-1] if len(pieces) > 1 else None
    want_r1 = row1["left"] + 5 * r["chW"]
    ok6 = sel == (c_to - c_from) and p0 and abs(p0["left"] - ch_at[c_from]) < 1.0 and p1 and abs(p1["right"] - want_r1) < 1.0 \
        and abs(p1["left"] - row1["left"]) < 1.0
    check("w6.selection_aligns", ok6, selected=sel, want=c_to - c_from, pieces=len(pieces),
          row0_piece_left_dx=round(p0["left"] - ch_at[c_from], 2) if p0 else None,
          row1_piece_right_dx=round(p1["right"] - want_r1, 2) if p1 else None,
          row1_piece_left_dx=round(p1["left"] - row1["left"], 2) if p1 else None)

    # ---- w6b: a selection over whole hanging lines (CodeMirror's "between" piece): continuation rows are painted from
    # their text, never in the empty hang area; first rows and non-hanging lines from the 8 px edge as before; with wrap
    # off the hang layer draws exactly the stock drawSelection pieces (compared marker by marker)
    page.keyboard.press("Control+a")
    page.wait_for_timeout(150)
    cover = page.evaluate("""(a) => { const ps = [...document.querySelectorAll('.cm-hangSel .cm-selectionBackground')].map(e => e.getBoundingClientRect());
        const hit = (x, y) => ps.some(b => x >= b.left && x <= b.right && y >= b.top && y <= b.bottom); const out = [];
        const ls = [...document.querySelectorAll('.cm-content .cm-line')];
        for (const i of a.lines) { const el = ls[i - 1]; if (!el) continue; const er = el.getBoundingClientRect();
          const lh = parseFloat(getComputedStyle(el).lineHeight); const pl = parseFloat(getComputedStyle(el).paddingLeft);
          const rows = Math.round(er.height / lh);
          for (let r = 0; r < rows; r++) { const y = er.top + (r + 0.5) * lh;
            const yLo = er.top + (r + 1) * lh - 1.5, yHi = er.top + r * lh + 1.5;   // also near the row's own edges
            out.push({ line: i, row: r, edge: hit(er.left + a.pad + 2, y) && hit(er.left + a.pad + 2, yLo) && (r > 0 || i === 1 || hit(er.left + a.pad + 2, yHi)),
              hangEnd: hit(er.left + pl + 2, y) && hit(er.left + pl + 2, yLo),
              hangArea: pl - a.pad > 4 ? hit(er.left + (a.pad + pl) / 2, y) || hit(er.left + (a.pad + pl) / 2, yHi) : null }); } }
        return out; }""", {"lines": list(range(1, len(lines))), "pad": LINE_PAD_L})
    bad6b = [c for c in cover if (c["row"] == 0 and not c["edge"]) or (c["row"] > 0 and (not c["hangEnd"] or c["hangArea"]))]
    cont_rows = [c for c in cover if c["row"] > 0]
    ed.send({"t": "setWrap", "wrap": False})
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    page.wait_for_timeout(60)
    same = page.evaluate("""() => { const st = e => e.getAttribute('style') || '';
        const mine = [...document.querySelectorAll('.cm-hangSel .cm-selectionBackground')].map(st);
        const stock = [...document.querySelectorAll('.cm-selectionLayer:not(.cm-hangSel) .cm-selectionBackground')].map(st);
        return { mine: mine.length, stock: stock.length, equal: mine.length > 0 && mine.join('|') === stock.join('|') }; }""")
    ed.send({"t": "setWrap", "wrap": True})
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    check("w6b.selection_skips_hang_area", not bad6b and len(cont_rows) >= 6 and same["equal"],
          rows_checked=len(cover), continuation_rows=len(cont_rows), hang_area_painted=sum(1 for c in cont_rows if c["hangArea"]),
          continuation_text_unpainted=sum(1 for c in cont_rows if not c["hangEnd"]),
          first_rows_unpainted=sum(1 for c in cover if c["row"] == 0 and not c["edge"]),
          wrap_off_pieces_mine=same["mine"], wrap_off_pieces_stock=same["stock"], wrap_off_identical=same["equal"])
    if out_dir is not None:
        page.keyboard.press("Control+a")
        page.wait_for_timeout(150)
        page.screenshot(path=str(out_dir / f"editor-{DEFAULT_THEME}-hang-selection.png"))

    # ---- w7: search highlight on a continuation row lines up with its characters
    ed.init(HANG_YAML, lang="yaml", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    s = ed.cmd("searchOpen", {"query": "start_interval"}, "search")
    page.wait_for_timeout(80)
    rr = rows_of(page, HANG_YAML_LINE)
    col_si = lines[HANG_YAML_LINE - 1].index("start_interval")
    chars = page.evaluate("""(a) => { const el = [...document.querySelectorAll('.cm-content .cm-line')][a.i]; const m = el.querySelector('.cm-searchMatch');
        if (!m) return null; const b = m.getBoundingClientRect(); return {left: b.left, right: b.right, top: b.top, text: m.textContent}; }""",
                          {"i": HANG_YAML_LINE - 1})
    row_of_match = [row for row in rr["rows"] if chars and abs(row["top"] - chars["top"]) < 4]
    # the match's own first character rect vs its box
    inner = page.evaluate("""(a) => { const el = [...document.querySelectorAll('.cm-content .cm-line')][a.i]; const m = el.querySelector('.cm-searchMatch');
        if (!m) return null; const w = document.createTreeWalker(m, NodeFilter.SHOW_TEXT); const n = w.nextNode(); const r = document.createRange();
        r.setStart(n, 0); r.setEnd(n, 1); const b = r.getBoundingClientRect(); return {left: b.left, top: b.top}; }""", {"i": HANG_YAML_LINE - 1})
    on_cont = bool(row_of_match) and row_of_match[0] is not rr["rows"][0]
    ok7 = s and s["matches"] == 1 and chars and inner and abs(chars["left"] - inner["left"]) < 1.0 and chars["text"] == "start_interval"
    check("w7.search_highlight_aligns", ok7, matches=s and s["matches"], match_on_continuation_row=on_cont,
          box_vs_char_dx=round(chars["left"] - inner["left"], 2) if chars and inner else None,
          match_left_px=round(chars["left"] - rr["lineLeft"], 2) if chars else None)
    ed.cmd("searchClose")

    # ---- w8: bidi03's boxed placeholders keep their label inside the box on a hanging line (text-indent reset)
    ed.init(HANG_WIDGETS, lang="nginx", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    rw = rows_of(page, 1)
    gw = hang_geom(rw, HANG_WIDGETS.split("\n")[0])
    inside = [w["textLeft"] >= w["boxLeft"] - 0.5 and w["textRight"] <= w["right"] + 0.5 for w in rw["widgets"]]
    w_rows = sorted(set(round(w["top"]) for w in rw["widgets"]))
    ok8 = len(rw["widgets"]) == 4 and all(inside) and gw["rows"] >= 2 and gw["cont_err"] < 0.75 and len(w_rows) >= 2
    check("w8.placeholders_on_hanging_line", ok8, widgets=len(rw["widgets"]), labels=",".join(w["label"] for w in rw["widgets"]),
          label_inside_box=sum(inside), widget_rows=len(w_rows), rows=gw["rows"],
          continuation_px=[round(c - rw["lineLeft"], 2) for c in gw["cont"]], want_px=round(gw["cont_want"] - rw["lineLeft"], 2))

    # ---- w9: setWrap off/on and setFont keep it consistent; cap follows the font
    ed.init(HANG_YAML, lang="yaml", wrap=True, read_only=True)
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    ed.send({"t": "setWrap", "wrap": False})
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    a_off = rows_of(page, HANG_YAML_LINE)
    ed.send({"t": "setWrap", "wrap": True})
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    a_on = rows_of(page, HANG_YAML_LINE)
    g_on = hang_geom(a_on, lines[HANG_YAML_LINE - 1])
    ed.send({"t": "setFont", "fontPx": 18})
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
    page.wait_for_timeout(60)
    a18 = rows_of(page, HANG_YAML_LINE)
    g18 = hang_geom(a18, lines[HANG_YAML_LINE - 1])
    d18 = rows_of(page, HANG_DEEP_LINE)
    gd18 = hang_geom(d18, lines[HANG_DEEP_LINE - 1])
    cap18 = int(gd18["row_cols"] * HANG_MAX_FRAC)
    ok9 = (a_off["hangLines"] == 0 and len(a_off["rows"]) == 1 and a_on["hangLines"] > 0 and g_on["cont_err"] < 0.75
           and g18["cont_err"] < 0.75 and gd18["hang_cols"] == cap18 and d18["hangVar"] == f"{cap18}ch" and gd18["cont_err"] < 0.75
           and a18["gutterMismatch"] == 0)
    check("w9.setWrap_setFont_consistent", ok9, hang_lines_wrap_off=a_off["hangLines"], hang_lines_wrap_on=a_on["hangLines"],
          cont_err_px=round(g_on["cont_err"], 3), font18_ch_px=round(a18["chW"], 3), font18_row_cols=gd18["row_cols"],
          font18_cap=cap18, font18_deep_hang_var=d18["hangVar"], font18_cont_err_px=round(max(g18["cont_err"], gd18["cont_err"]), 3),
          gutter_rows_misaligned=a18["gutterMismatch"])
    seal = ed.seal()
    check("w10.console_and_network_clean", len(seal["console"]) == 0 and len(errors) == 0 and len(reqs) == 1 and not seal["csp"],
          console=len(seal["console"]), page_errors=len(errors), requests=len(reqs), csp_violations=len(seal["csp"]))
    ctx.close()

    # ---- w11: IME composition on a hanging continuation row, contenteditable and Android EditContext paths
    res = {}
    for android in (False, True):
        ctx, page, reqs, aborted, errors = open_page(browser, android=android)
        ed, ready = attach(page)
        ed.init(HANG_YAML, lang="yaml", wrap=True, read_only=False)
        page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")
        uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext")
        r = rows_of(page, HANG_YAML_LINE)
        row1 = r["rows"][1]
        page.mouse.click(row1["left"] + 0.25 * r["chW"], row1["top"] + 5)
        page.wait_for_timeout(100)
        cdp = ctx.new_cdp_session(page)
        for comp in ["n", "ni", "你", "你h", "你ha", "你好"]:
            cdp.send("Input.imeSetComposition", {"text": comp, "selectionStart": len(comp), "selectionEnd": len(comp)})
            page.wait_for_timeout(30)
        cdp.send("Input.insertText", {"text": "你好"})
        page.wait_for_timeout(200)
        t = ed.text()
        want = lines[HANG_YAML_LINE - 1][:row1["col"]] + "你好" + lines[HANG_YAML_LINE - 1][row1["col"]:]
        r2 = rows_of(page, HANG_YAML_LINE)
        g2 = hang_geom(r2, want)
        res["editcontext" if android else "contenteditable"] = {
            "edit_context_in_use": uses_ec, "text_ok": t.split("\n")[HANG_YAML_LINE - 1] == want, "errors": len(errors),
            "still_hangs": "cm-hang" in r2["cls"] and g2["cont_err"] < 0.75}
        ctx.close()
    check("w11.ime_on_continuation_row", all(v["text_ok"] and v["errors"] == 0 and v["still_hangs"] for v in res.values())
          and res["editcontext"]["edit_context_in_use"], paths=json.dumps(res))


# ---------------------------------------------------------------- (w) perf: 5,000-line config with long lines, wrap on
def big_wrapped_conf(lines=5000):
    out, k = [], 0
    while len(out) < lines:
        out += [f"# site {k}: a long comment that explains what this server block does and why it exists, wrapping at 393 px",
                "server {",
                f"    server_name s{k}.home.lan www.s{k}.home.lan api.s{k}.home.lan static.s{k}.home.lan;",
                f"    ssl_certificate     /etc/nginx/ssl/s{k}.home.lan/fullchain-with-intermediate.crt;",
                f"    add_header Content-Security-Policy \"default-src 'self'; img-src 'self' data:; script-src 'self' 'sha256-{k:08d}'; frame-ancestors 'none'\";",
                "    location / {",
                f"        proxy_pass http://127.0.0.1:{9000 + k % 900}; proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for; proxy_read_timeout 60s;",
                f"        log_format main_{k} '$remote_addr - $remote_user [$time_local] \"$request\" $status $body_bytes_sent \"$http_referer\"';",
                "\t\tkeepalive_timeout\t65; # a tab-indented line with a tab in the middle and a tail long enough to wrap twice at 393 px",
                "    }",
                "}"]
        k += 1
    return "\n".join(out[:lines]) + "\n"


PERF_JS = r"""
(a) => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
  h.send({t: 'init', text: window.__big, lang: 'nginx', readOnly: true, theme: a.theme, fontPx: 13, tabSize: 4, insertSpaces: true, wrap: a.wrap});
  (function poll() { const m = h.msgs.slice(from); if (m.some(x => x.t === 'cursor')) {
      const t1 = performance.now(); requestAnimationFrame(() => requestAnimationFrame(() => res({ready_ms: t1 - t0, painted_ms: performance.now() - t0}))); }
    else setTimeout(poll, 1); })(); })
"""
SCROLL_JS = r"""
() => new Promise(res => { const s = document.querySelector('.cm-scroller'); const steps = 40; let i = 0; const frames = [];
  const t0 = performance.now(); let last = t0;
  function step() { const now = performance.now(); frames.push(now - last); last = now;
    if (i++ >= steps) { const f = frames.slice(1); res({total_ms: now - t0, max_frame_ms: Math.max(...f), long_frames: f.filter(x => x > 20).length,
      scroll_h: s.scrollHeight}); return; }
    s.scrollTop = (s.scrollHeight - s.clientHeight) * i / steps; requestAnimationFrame(step); }
  requestAnimationFrame(step); })
"""
TO_END_JS = r"""
(a) => new Promise(res => { const s = document.querySelector('.cm-scroller'); s.scrollTop = 0;
  requestAnimationFrame(() => { const t0 = performance.now(); let frames = 0, last = t0, maxf = 0;
    s.scrollTop = s.scrollHeight;
    function tick() { const now = performance.now(); maxf = Math.max(maxf, now - last); last = now; frames++;
      // done = scrolled to the bottom AND the document's last line is rendered with its line number, inside the view
      const gs = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].filter(e => e.textContent.trim() === String(a.lastLine));
      const atEnd = s.scrollTop + s.clientHeight >= s.scrollHeight - 2;
      const shown = gs.length === 1 && gs[0].getBoundingClientRect().bottom <= s.getBoundingClientRect().bottom + 2;
      if (atEnd && shown) { res({ms: now - t0, frames, max_frame_ms: maxf}); return; }
      if (frames > 240) { res({ms: now - t0, frames, max_frame_ms: maxf, stuck: true}); return; }
      if (!atEnd) s.scrollTop = s.scrollHeight; requestAnimationFrame(tick); }
    requestAnimationFrame(tick); }); })
"""


def perf_once(browser, html, text, wrap=True):
    ctx, page, reqs, aborted, errors = open_page(browser, html=html)
    ed, ready = attach(page)
    page.evaluate("t => { window.__big = t; }", text)
    o = page.evaluate(PERF_JS, {"theme": DEFAULT_THEME, "wrap": wrap})
    sc = page.evaluate(SCROLL_JS)
    te = page.evaluate(TO_END_JS, {"lastLine": text.count("\n") + 1})
    t0 = time.time()
    g = ed.cmd("gotoLine", {"line": text.count("\n")}, "cursor")
    goto_ms = (time.time() - t0) * 1000
    hang_lines = page.evaluate("document.querySelectorAll('.cm-line.cm-hang').length")
    mem = page.evaluate("performance.memory ? Math.round(performance.memory.usedJSHeapSize / 1048576) : null")
    ctx.close()
    return {"init_to_ready_ms": o["ready_ms"], "init_to_paint_ms": o["painted_ms"], "scroll40_total_ms": sc["total_ms"],
            "scroll40_max_frame_ms": sc["max_frame_ms"], "scroll40_long_frames": sc["long_frames"], "scroll_h_px": sc["scroll_h"], "to_end_ms": te["ms"], "to_end_frames": te["frames"],
            "to_end_max_frame_ms": te["max_frame_ms"], "to_end_stuck": bool(te.get("stuck")), "goto_last_ms": goto_ms,
            "goto_ok": bool(g) and g["line"] == text.count("\n"), "hang_lines_rendered": hang_lines, "heap_mb": mem,
            "errors": len(errors), "requests": len(reqs)}


def t_hang_perf(browser, out_dir, base_html_path=None, rounds=3, goto_n=20):
    text = big_wrapped_conf()
    nlines, nbytes = text.count("\n"), len(text.encode())
    cur_html = HTML_PATH.read_text(encoding="utf-8")
    bundles = [("after", cur_html)]
    if base_html_path:
        bundles.insert(0, ("before", pathlib.Path(base_html_path).read_text(encoding="utf-8")))
    runs = {name: [] for name, _ in bundles}
    for _ in range(rounds):  # interleaved so the VM's load hits both bundles alike
        for name, html in bundles:
            runs[name].append(perf_once(browser, html, text, wrap=True))
    wrap_off = perf_once(browser, cur_html, text, wrap=False)
    goto = goto_trials(browser, bundles, text, goto_n)

    def med(name, k):
        v = sorted(x[k] for x in runs[name])
        return round(v[len(v) // 2], 1)
    keys = ["init_to_ready_ms", "init_to_paint_ms", "scroll40_total_ms", "scroll40_max_frame_ms", "scroll40_long_frames", "scroll_h_px",
            "to_end_ms", "to_end_max_frame_ms", "goto_last_ms"]
    summary = {name: {k: med(name, k) for k in keys} for name in runs}
    mins = {name: {k: round(min(x[k] for x in runs[name]), 1) for k in keys} for name in runs}
    for name in runs:
        summary[name]["max_scroll_frame_any_run"] = round(max(x["scroll40_max_frame_ms"] for x in runs[name]), 1)
        summary[name]["hang_lines_rendered"] = runs[name][-1]["hang_lines_rendered"]
        summary[name]["heap_mb"] = runs[name][-1]["heap_mb"]
    a = summary["after"]
    ok = (a["init_to_ready_ms"] < 1500 and a["max_scroll_frame_any_run"] < 250 and not any(x["to_end_stuck"] for x in runs["after"])
          and all(x["goto_ok"] and x["errors"] == 0 and x["requests"] == 1 for x in runs["after"]) and a["hang_lines_rendered"] > 0)
    check("w12.perf_5000_lines_wrap_on", ok, lines=nlines, bytes=nbytes, rounds=rounds, medians=json.dumps(summary), mins=json.dumps(mins),
          wrap_off_after=json.dumps({k: round(wrap_off[k], 1) for k in keys}))
    # goto_last is bimodal per round (~100 or ~180-275 ms in both bundles): the timing that counts is goto_trials' >= 20
    # interleaved trials (median + p90). Gated on correctness only (every reply lands on the last line); budgets unchanged.
    gok = all(v["missing"] == 0 for k, v in goto.items() if isinstance(v, dict))
    check("w12.goto_last_trials", gok, **{k: (json.dumps(v) if isinstance(v, dict) else v) for k, v in goto.items()})
    if out_dir is not None:
        (out_dir / f"hang_perf-{DEFAULT_THEME}.json").write_text(json.dumps({"lines": nlines, "bytes": nbytes, "rounds": rounds,
            "summary": summary, "min": mins, "runs": runs, "wrap_off_after": wrap_off, "goto_trials": goto}, indent=1) + "\n")


GOTO_TRIAL_JS = r"""
(a) => new Promise(res => { const h = window.__h, from = h.msgs.length, s = document.querySelector('.cm-scroller');
  s.scrollTop = 0; requestAnimationFrame(() => requestAnimationFrame(() => { const t0 = performance.now();
    h.send({t: 'cmd', name: 'gotoLine', args: {line: a.line}});
    (function poll() { const m = h.msgs.slice(from).find(x => x.t === 'cursor' && x.line === a.line);
      if (m) return res({ms: performance.now() - t0}); if (performance.now() - t0 > 3000) return res(null); setTimeout(poll, 1); })(); })); })
"""


def pctl(v, p):
    """Nearest-rank percentile of a non-empty list."""
    s = sorted(v)
    return s[max(0, min(len(s) - 1, -(-len(s) * p // 100) - 1))]


def goto_trials(browser, bundles, text, n=20):
    """(w12) go to the last line n times per bundle, bundles open side by side, order alternating per trial (method of
    the QA captures): scroll top, 2 frames, gotoLine(last) → its `cursor` reply, timed in the page (send →
    reply) and in Python (wall, incl. IPC). Returns per-bundle median / p90 / missing (+ before→after ratios)."""
    last = text.count("\n")
    pages = {}
    for name, html in bundles:
        ctx, page, reqs, aborted, errors = open_page(browser, html=html)
        attach(page)
        page.evaluate("t => { window.__big = t; }", text)
        page.evaluate(PERF_JS, {"theme": DEFAULT_THEME, "wrap": True})
        pages[name] = (ctx, page)
    raw = {name: {"page_ms": [], "wall_ms": []} for name in pages}
    order = list(pages)
    for i in range(n):
        for name in (order if i % 2 == 0 else order[::-1]):
            page = pages[name][1]
            t0 = time.time()
            r = page.evaluate(GOTO_TRIAL_JS, {"line": last})
            raw[name]["page_ms"].append(round(r["ms"], 1) if r else None)
            raw[name]["wall_ms"].append(round((time.time() - t0) * 1000, 1))
    for ctx, _ in pages.values():
        ctx.close()
    out = {"trials": n, "load1": open("/proc/loadavg").read().split()[0]}
    for name, v in raw.items():
        pm = [x for x in v["page_ms"] if x is not None]
        out[name] = {"page_median_ms": pctl(pm, 50) if pm else None, "page_p90_ms": pctl(pm, 90) if pm else None,
                     "wall_median_ms": pctl(v["wall_ms"], 50), "wall_p90_ms": pctl(v["wall_ms"], 90),
                     "missing": v["page_ms"].count(None), "page_ms": v["page_ms"]}
    if "before" in out and "after" in out and out["before"]["page_median_ms"]:
        out["ratio_page_median"] = round(out["after"]["page_median_ms"] / out["before"]["page_median_ms"], 3)
        out["ratio_page_p90"] = round(out["after"]["page_p90_ms"] / out["before"]["page_p90_ms"], 3)
    return out


# ---------------------------------------------------------------- (p) keep the reading position (lane fix17r, RC14-P05)
# test phone vc15: at line 200 of a 400-line file (go to line 200), 自動換行 off jumped the view to lines 89-105. The page must
# keep the first fully visible line (±1) across setWrap / setFont, and keep an on-screen caret on screen. The first fully
# visible line is read from the line-number gutter's DOM (independent of keeptop.js); the caret from coordsAtPos.
KEEP_TEXT = "".join(f"# line {i:03d} of a long sample config for go-to-line checks (dev-phone-0.3)\n" for i in range(1, 401))
KEEP_LONG_LINE = 61  # (p6) one 9,000-char wrapped comment line taller than the page
KEEP_LONG = ("".join(f"    listen {8000 + i};  # row {i + 1:02d}\n" for i in range(KEEP_LONG_LINE - 1))
             + "# " + " ".join(f"w{i:04d}" for i in range(1, 1501)) + "\n"
             + "".join(f"    listen {9000 + i};  # tail {i + 1:02d}\n" for i in range(60)))
KEEP_STATE = r"""
() => { const v = %s, sd = v.scrollDOM, box = sd.getBoundingClientRect(), visTop = box.top + sd.clientTop, visBottom = visTop + sd.clientHeight;
  let first = null, edge = null;
  for (const g of document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')) {
    const t = g.textContent.trim(); if (!/^\d+$/.test(t) || getComputedStyle(g).visibility === 'hidden') continue;
    const r = g.getBoundingClientRect(); if (r.height < 1) continue;
    const n = +t;
    if (r.top >= visTop - 0.5 && r.top < visBottom - 1 && (first === null || n < first)) first = n;
    if (r.top < visTop - 0.5 && r.bottom > visTop + 0.5) edge = n;
  }
  const head = v.state.selection.main.head, c = v.coordsAtPos(head, 1);
  return { first, edge, caretLine: v.state.doc.lineAt(head).number,
    caretVisible: !!c && c.top >= visTop - 1 && c.bottom <= visBottom + 1,
    scrollTop: Math.round(sd.scrollTop * 10) / 10, scrollLeft: Math.round(sd.scrollLeft), scrollH: sd.scrollHeight, clientH: sd.clientHeight,
    rowPx: Math.round(v.defaultLineHeight * 100) / 100, wrap: v.lineWrapping }; }
""" % RO_VIEW
# scroll so the given line's top sits `gap` px below the visible top edge (the line above it stays partly visible)
KEEP_SCROLL_TO = r"""
(a) => new Promise(res => { const v = %s, sd = v.scrollDOM; let tries = 0;
  const step = () => { const box = sd.getBoundingClientRect(), visTop = box.top + sd.clientTop;
    const g = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].find(e => e.textContent.trim() === String(a.line)
      && e.getBoundingClientRect().height >= 1 && getComputedStyle(e).visibility !== 'hidden');
    if (g) { const d = g.getBoundingClientRect().top - visTop - a.gap; if (Math.abs(d) < 0.75) return res(true); sd.scrollTop += d; }
    else sd.scrollTop = (sd.scrollHeight - sd.clientHeight) * (a.line - 1) / a.lines;
    if (++tries > 40) return res(false); requestAnimationFrame(() => requestAnimationFrame(step)); };
  step(); })
""" % RO_VIEW
# (p6) the word of the long line drawn at the top-left of the visible area (browser hit test, not CodeMirror's)
KEEP_TOP_WORD = r"""
() => { const v = %s, sd = v.scrollDOM, box = sd.getBoundingClientRect(), visTop = box.top + sd.clientTop;
  const cr = v.contentDOM.getBoundingClientRect(), x = Math.max(cr.left, box.left) + 40, y = visTop + 4;
  const r = document.caretRangeFromPoint(x, y); if (!r || r.startContainer.nodeType !== 3) return { word: null };
  const s = r.startContainer.textContent, o = r.startOffset; const m = /w(\d{4})/.exec(s.slice(Math.max(0, o - 6), o + 12));
  return { word: m ? +m[1] : null, scrollTop: Math.round(sd.scrollTop), scrollLeft: Math.round(sd.scrollLeft) }; }
""" % RO_VIEW
KEEP_WORD_SHOWN = r"""
(a) => { const v = %s, sd = v.scrollDOM, box = sd.getBoundingClientRect(), visTop = box.top + sd.clientTop;
  const p = v.state.doc.toString().indexOf(a.word); const c = p >= 0 ? v.coordsAtPos(p, 1) : null;
  return { pos: p, shown: !!c && c.left >= box.left - 1 && c.right <= box.left + sd.clientWidth + 1 && c.top >= visTop - 1
    && c.bottom <= visTop + sd.clientHeight + 1 }; }
""" % RO_VIEW
KEEP_STEPS_WRAP = [("wrap_off", {"t": "setWrap", "wrap": False}), ("wrap_on", {"t": "setWrap", "wrap": True})]
KEEP_STEPS_FONT = [("font_12", {"t": "setFont", "fontPx": 12}), ("font_19", {"t": "setFont", "fontPx": 19}),
                   ("font_14", {"t": "setFont", "fontPx": 14})]
KEEP_STEPS_OFF_SIZES = [("wrap_off", {"t": "setWrap", "wrap": False}), ("font_12", {"t": "setFont", "fontPx": 12}),
                        ("font_19", {"t": "setFont", "fontPx": 19}), ("font_13.5", {"t": "setFont", "fontPx": 13.5}),
                        ("wrap_on", {"t": "setWrap", "wrap": True})]


def keep_settle(page):
    # the reconfigure is measured in the next frame; keeptop's caret check runs two frames after that
    page.evaluate("() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(() => requestAnimationFrame(r))))")
    page.wait_for_timeout(120)


def keep_run(ed, page, steps):
    out = []
    for label, msg in steps:
        ed.send(msg)
        keep_settle(page)
        a = page.evaluate(KEEP_STATE)
        page.wait_for_timeout(400)  # no late jump (a follow-up measure, the hang cap, a late anchor fix)
        b = page.evaluate(KEEP_STATE)
        out.append({"step": label, "first": a["first"], "first_400ms": b["first"], "edge": a["edge"], "row_px": a["rowPx"],
                    "scroll_top": a["scrollTop"], "caret_visible": a["caretVisible"] and b["caretVisible"]})
    return out


def keep_start(ed, page, text, line, gap=6, read_only=True, **kw):
    ed.init(text, lang="nginx", read_only=read_only, wrap=True, fontPx=13.5, **kw)
    keep_settle(page)
    ok = page.evaluate(KEEP_SCROLL_TO, {"line": line, "gap": gap, "lines": text.count("\n")})
    keep_settle(page)
    return ok, page.evaluate(KEEP_STATE)


KEEP_FOCUS_RING = """() => {
  const a = document.activeElement, outlined = [];
  for (const el of document.querySelectorAll('*')) {
    const cs = getComputedStyle(el);
    if (cs.outlineStyle !== 'none' && parseFloat(cs.outlineWidth) > 0) outlined.push(el.className || el.tagName);
  }
  const c = document.querySelector('.cm-cursorLayer .cm-cursor-primary'), lay = document.querySelector('.cm-cursorLayer');
  const cr = c ? c.getBoundingClientRect() : null;
  return { active: a && a.classList ? (a.classList.contains('cm-scroller') ? 'cm-scroller' : a.classList.contains('cm-content') ? 'cm-content' : a.tagName) : null,
           fv: !!(a && a.matches(':focus-visible')), outlined,
           focused: !!document.querySelector('.cm-editor.cm-focused'),
           caret_px: cr && lay && getComputedStyle(lay).display !== 'none' && getComputedStyle(lay).visibility !== 'hidden' ? Math.round(cr.height) : 0 };
}"""


def t_keep(browser):
    """(p) RC14-P05: soft wrap and text size changes keep the reading position (lane fix17r)."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    n0 = ed.n()
    near = lambda rows, want: all(r["first"] is not None and abs(r["first"] - want) <= 1 and r["first_400ms"] is not None
                                  and abs(r["first_400ms"] - want) <= 1 for r in rows)
    brief = lambda rows: json.dumps([[r["step"], r["first"], r["first_400ms"]] for r in rows])
    # p1-p3: read-only (as opened), line 200 the first fully visible line (6 px of line 199 above it), caret on line 1 (off screen)
    for name, steps in (("p1.wrap_toggle_keeps_top", KEEP_STEPS_WRAP), ("p2.text_size_keeps_top_wrap_on", KEEP_STEPS_FONT),
                        ("p3.wrap_off_sizes_keep_top", KEEP_STEPS_OFF_SIZES)):
        ok0, s0 = keep_start(ed, page, KEEP_TEXT, 200)
        rows = keep_run(ed, page, steps)
        check(name, ok0 and s0["first"] == 200 and near(rows, 200), start_first=s0["first"], start_row_px=s0["rowPx"],
              steps=brief(rows), row_px=json.dumps([r["row_px"] for r in rows]))
    # p4: the phone's case: 前往行 200 (centred, caret on line 200), then wrap off / on and sizes 12 / 19 / 14 in a row.
    #     The caret stays on screen every time; the first full line stays (±1) unless it has to move forward to show the caret.
    ed.init(KEEP_TEXT, lang="nginx", read_only=True, wrap=True, fontPx=13.5)
    keep_settle(page)
    g = ed.cmd("gotoLine", {"line": 200}, "cursor")
    keep_settle(page)
    s0 = page.evaluate(KEEP_STATE)
    rows = keep_run(ed, page, KEEP_STEPS_WRAP + KEEP_STEPS_FONT)
    f0 = s0["first"] or 0
    ok = (bool(g) and g["line"] == 200 and s0["caretVisible"] and all(
        r["caret_visible"] and r["first"] is not None and f0 - 1 <= r["first"] <= 200 and r["first_400ms"] == r["first"] for r in rows))
    check("p4.goto_line_case_caret_stays_on_screen", ok, start_first=f0, start_caret_visible=s0["caretVisible"], steps=brief(rows),
          caret_visible=json.dumps([r["caret_visible"] for r in rows]))
    # p5: editing (not read-only), same rule as p1/p2
    ok0, s0 = keep_start(ed, page, KEEP_TEXT, 200, read_only=False)
    rows = keep_run(ed, page, KEEP_STEPS_WRAP + [("font_19", {"t": "setFont", "fontPx": 19}), ("font_13.5", {"t": "setFont", "fontPx": 13.5})])
    check("p5.editing_keeps_top", ok0 and s0["first"] == 200 and near(rows, 200), start_first=s0["first"], steps=brief(rows))
    # p6: deep inside one long wrapped line (no line starts on screen): the text at the top edge stays at the top
    ed.init(KEEP_LONG, lang="nginx", read_only=True, wrap=True, fontPx=13.5)
    keep_settle(page)
    page.evaluate(KEEP_SCROLL_TO, {"line": KEEP_LONG_LINE, "gap": 0, "lines": KEEP_LONG.count("\n")})
    keep_settle(page)
    page.evaluate("() => { %s.scrollDOM.scrollTop += 2400; }" % RO_VIEW)
    keep_settle(page)
    w0, st0 = page.evaluate(KEEP_TOP_WORD), page.evaluate(KEEP_STATE)
    seq = []
    for label, msg in (("font_19", {"t": "setFont", "fontPx": 19}), ("font_12", {"t": "setFont", "fontPx": 12}),
                       ("font_13.5", {"t": "setFont", "fontPx": 13.5})):
        ed.send(msg)
        keep_settle(page)
        page.wait_for_timeout(300)
        w, st = page.evaluate(KEEP_TOP_WORD), page.evaluate(KEEP_STATE)
        seq.append({"step": label, "word": w["word"], "edge": st["edge"], "first": st["first"]})
    ed.send({"t": "setWrap", "wrap": False})
    keep_settle(page)
    page.wait_for_timeout(300)
    stw = page.evaluate(KEEP_STATE)
    shown = page.evaluate(KEEP_WORD_SHOWN, {"word": "w%04d" % (w0["word"] or 0)}) if w0["word"] else {"shown": False}
    # ±10 words: a 19 px row holds ~5 of them, so this allows two rows of slack against the jump to another part of the line
    ok = (st0["edge"] == KEEP_LONG_LINE and st0["first"] is None and w0["word"] is not None and w0["word"] > 100
          and all(x["word"] is not None and abs(x["word"] - w0["word"]) <= 10 and x["edge"] == KEEP_LONG_LINE for x in seq)
          and stw["first"] == KEEP_LONG_LINE and shown["shown"])
    check("p6.inside_long_line_keeps_text", ok, start_word=w0["word"], start_edge=st0["edge"],
          steps=json.dumps([[x["step"], x["word"], x["edge"]] for x in seq]), wrap_off_first=stw["first"], wrap_off_word_shown=shown["shown"])
    # p7: no-op values (same wrap, same size) leave the scroll position alone
    ok0, s0 = keep_start(ed, page, KEEP_TEXT, 200)
    rows = keep_run(ed, page, [("wrap_on_again", {"t": "setWrap", "wrap": True}), ("font_13.5_again", {"t": "setFont", "fontPx": 13.5})])
    check("p7.noop_values_no_scroll", ok0 and all(abs(r["scroll_top"] - s0["scrollTop"]) <= 1 and r["first"] == 200 for r in rows),
          start_scroll=s0["scrollTop"], scrolls=json.dumps([r["scroll_top"] for r in rows]))
    # p8: effects only: no document change, no error message, nothing reaches the network, no console output
    txt = ed.text()
    msgs = ed.msgs(n0)
    dirty = [m for m in msgs if m["t"] == "changed" and m.get("dirty")]
    errs = [m for m in msgs if m["t"] == "error"]
    seal = ed.seal()
    check("p8.no_edit_no_error_sealed", txt == KEEP_TEXT and not dirty and not errs and len(seal["console"]) == 0
          and len(seal["csp"]) == 0 and len(errors) == 0 and len(reqs) == 1,
          dirty_changed=len(dirty), errors=len(errs), console=len(seal["console"]), csp=len(seal["csp"]), page_errors=len(errors),
          requests=len(reqs))
    # p9 (R-1, vc17 emulator): after a tap then a hardware key, no focus outline is drawn anywhere on the editor page
    #     (read-only focuses .cm-scroller, editing .cm-content); read-only still refuses the key, editing still shows the caret
    p9 = {}
    for ro in (True, False):
        ed.init(NGINX_MOCK, lang="nginx", read_only=ro, wrap=True, fontPx=13.5)
        keep_settle(page)
        xy = page.evaluate("() => { const r = document.querySelector('.cm-line:nth-child(4)').getBoundingClientRect(); return [r.left + 40, r.top + r.height / 2]; }")
        page.touchscreen.tap(xy[0], xy[1])
        page.wait_for_timeout(250)
        page.keyboard.press("ArrowRight")
        if ro:
            page.keyboard.press("x")
        page.wait_for_timeout(250)
        p9["ro" if ro else "edit"] = page.evaluate(KEEP_FOCUS_RING)
        p9["ro" if ro else "edit"]["text_same"] = ed.text() == NGINX_MOCK
    r, e = p9["ro"], p9["edit"]
    check("p9.no_focus_outline_after_key", r["active"] == "cm-scroller" and r["fv"] and not r["outlined"] and r["text_same"]
          and e["active"] == "cm-content" and e["fv"] and not e["outlined"] and e["caret_px"] >= 1 and e["focused"],
          read_only=json.dumps(r), editing=json.dumps(e))
    ctx.close()


# ---------------------------------------------------------------- tabs05 (0.5): bridge rev 4 tabs, R4, D-3
TAB_TEXT = lambda i, n=40: "".join(f"# tab {i} line {k + 1}\nserver_name t{i}-{k}.home.lan;\n" for k in range(n))


def tab_open(ed, tab, text, frm=None, **kw):
    msg = {"t": "tabOpen", "tab": tab, "text": text, "lang": "nginx", "readOnly": False, "theme": DEFAULT_THEME, "fontPx": 13,
           "wrap": False, "tabSize": 4, "insertSpaces": True, "strings": {"editorLabel": "Code editor"}}
    msg.update(kw)
    n = ed.send(msg)
    return n


def first_after(ed, frm, pred, ms=3000):
    t0 = time.time()
    while (time.time() - t0) * 1000 < ms:
        for m in ed.msgs(frm):
            if pred(m):
                return m
        ed.page.wait_for_timeout(10)
    return None


def heap_mb(cdp):
    cdp.send("HeapProfiler.collectGarbage")
    u = cdp.send("Runtime.getHeapUsage")
    return round(u["usedSize"] / 1048576, 1)


def t_tabs(browser):
    """(t) WORKSPACE_CONTRACT §4 bridge rev 4: the page holds ≤ 8 tabs (one EditorState each: text, undo, selection,
    scroll, search), switches without losing any of it, refuses a 9th, answers reads / markSaved / check / setReadOnly for
    a stored tab, refuses typing into one, and tags every event with its tab. Rev 3 (no `tab`) keeps working."""
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    check("t0.ready_rev4", ready is not None and ready.get("rev") == 4 and ready.get("maxTabs") == 8,
          rev=(ready or {}).get("rev"), maxTabs=(ready or {}).get("maxTabs"))
    # rev 3 compatibility: init without `tab` = tab 0, events carry tab 0, getText without tab answers
    ch, cu = ed.init("listen 80;\n", lang="nginx")
    t = ed.text("r3")
    check("t1.rev3_init_compat", ch is not None and cu is not None and ch.get("tab") == 0 and cu.get("tab") == 0 and t == "listen 80;\n",
          changed_tab=(ch or {}).get("tab"), cursor_tab=(cu or {}).get("tab"), text_ok=t == "listen 80;\n")
    ctx.close()

    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    cdp = ctx.new_cdp_session(page)
    texts = {i: TAB_TEXT(i) for i in range(1, 9)}
    texts[2] = TAB_TEXT(2, 1200)  # a long one for the scroll check
    states, t_open = [], []
    for i in range(1, 9):
        t0 = time.time()
        n = tab_open(ed, i, texts[i])
        m = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == i)
        t_open.append(round((time.time() - t0) * 1000))
        states.append(m)
    ok8 = all(s and s.get("active") is True and s.get("open") == i + 1 and s.get("dirty") is False for i, s in enumerate(states))
    check("t2.open_8_tabs", ok8 and ed.text("o8") == texts[8], open_counts=[(s or {}).get("open") for s in states],
          open_rtt_ms=t_open)
    n = tab_open(ed, 9, "ninth\n")
    err = first_after(ed, n, lambda x: x["t"] == "error")
    shown = ed.text("after9")
    check("t3.ninth_refused", err is not None and err.get("code") == "too_many_tabs" and err.get("tab") == 9 and err.get("open") == 8
          and shown == texts[8], code=(err or {}).get("code"), err_tab=(err or {}).get("tab"), still_shown_8=shown == texts[8])
    # switch: text, tabState fields, every event tagged
    n = ed.send({"t": "tabSwitch", "tab": 3})
    s3 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 3)
    c3 = first_after(ed, n, lambda x: x["t"] == "cursor")
    t3 = ed.text("s3")
    check("t4.switch_shows_tab", s3 is not None and s3.get("active") is True and t3 == texts[3] and c3 and c3.get("tab") == 3,
          tabState=s3 and {k: s3.get(k) for k in ("tab", "active", "open", "dirty", "lines")}, cursor_tab=(c3 or {}).get("tab"))
    # undo per tab: type in 3, flush-on-switch, type in 5, undo each separately
    ed.cmd("gotoLine", {"line": 1})
    n = ed.send({"t": "insert", "text": "A3"})
    n2 = ed.send({"t": "tabSwitch", "tab": 5})  # before the 150 ms debounce: tab 3's changed must still go out, as tab 3
    flushed = first_after(ed, n, lambda x: x["t"] == "changed" and x.get("tab") == 3)
    s5 = first_after(ed, n2, lambda x: x["t"] == "tabState" and x.get("tab") == 5)
    order_ok = False
    if flushed and s5:
        ms = ed.msgs(n)
        order_ok = ms.index(flushed) < ms.index(s5)
    check("t5.switch_flushes_outgoing_report", flushed is not None and flushed.get("dirty") is True and order_ok,
          flushed_tab=(flushed or {}).get("tab"), dirty=(flushed or {}).get("dirty"), before_new_tabState=order_ok)
    ed.cmd("gotoLine", {"line": 1})
    ed.send({"t": "insert", "text": "B5"})
    page.wait_for_timeout(250)
    n = ed.send({"t": "tabSwitch", "tab": 3})
    s3b = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 3)
    n = ed.cmd("undo")
    u3 = ed.last_changed(n)
    t3u = ed.text("u3")
    n = ed.send({"t": "tabSwitch", "tab": 5})
    s5b = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 5)
    t5 = ed.text("t5")
    n = ed.cmd("undo")
    u5 = ed.last_changed(n)
    t5u = ed.text("u5")
    check("t6.undo_per_tab", s3b and s3b.get("dirty") is True and s3b.get("canUndo") is True and t3u == texts[3] and u3
          and u3.get("dirty") is False and u3.get("tab") == 3 and s5b and s5b.get("dirty") is True and t5 == "B5" + texts[5]
          and t5u == texts[5] and u5 and u5.get("tab") == 5,
          tab3_back_dirty=(s3b or {}).get("dirty"), tab3_undone=t3u == texts[3], tab5_kept_B5=t5 == "B5" + texts[5],
          tab5_undone=t5u == texts[5])
    # selection + scroll survive a switch (tab 2, 2400 lines)
    ed.send({"t": "tabSwitch", "tab": 2})
    page.wait_for_timeout(150)
    ed.cmd("gotoLine", {"line": 1500, "col": 3}, "cursor")
    page.wait_for_timeout(250)
    top0 = page.evaluate("document.querySelector('.cm-scroller').scrollTop")
    ed.send({"t": "tabSwitch", "tab": 4})
    page.wait_for_timeout(150)
    top4 = page.evaluate("document.querySelector('.cm-scroller').scrollTop")
    n = ed.send({"t": "tabSwitch", "tab": 2})
    c2 = first_after(ed, n, lambda x: x["t"] == "cursor" and x.get("tab") == 2)
    page.wait_for_timeout(250)
    top1 = page.evaluate("document.querySelector('.cm-scroller').scrollTop")
    check("t7.selection_scroll_kept", c2 and c2.get("line") == 1500 and c2.get("col") == 3 and abs(top1 - top0) <= 2 and top4 < 50,
          line=(c2 or {}).get("line"), col=(c2 or {}).get("col"), scrollTop_before=round(top0), scrollTop_after=round(top1),
          scrollTop_other_tab=round(top4))
    # find state survives: open search in 6, switch away and back -> the search is re-reported without a new searchOpen
    ed.send({"t": "tabSwitch", "tab": 6})
    s = ed.cmd("searchOpen", {"query": "server_name"}, "search")
    ed.send({"t": "tabSwitch", "tab": 7})
    page.wait_for_timeout(100)
    n = ed.send({"t": "tabSwitch", "tab": 6})
    s6 = first_after(ed, n, lambda x: x["t"] == "search" and x.get("tab") == 6)
    hl = page.evaluate("document.querySelectorAll('.cm-searchMatch').length")
    check("t8.find_kept_per_tab", s and s6 and s6.get("matches") == s.get("matches") == 40 and hl > 0,
          matches_before=(s or {}).get("matches"), matches_after=(s6 or {}).get("matches"), highlighted=hl)
    ed.cmd("searchClose")
    # a stored tab: typing / commands refused (not_active), reads + markSaved + check + setReadOnly answered
    n = ed.send({"t": "cmd", "name": "undo", "tab": 5})
    e1 = first_after(ed, n, lambda x: x["t"] == "error")
    n = ed.send({"t": "insert", "text": "ZZ", "tab": 5})
    e2 = first_after(ed, n, lambda x: x["t"] == "error")
    m5 = ed.rpc({"t": "getText", "id": "g5", "tab": 5}, "text")
    check("t9.stored_tab_refuses_typing", e1 and e1.get("code") == "not_active" and e1.get("tab") == 5 and e2 and e2.get("code") == "not_active"
          and m5 and m5.get("tab") == 5 and m5.get("text") == texts[5],
          undo_code=(e1 or {}).get("code"), insert_code=(e2 or {}).get("code"), text_tab=(m5 or {}).get("tab"), tab5_unchanged=(m5 or {}).get("text") == texts[5])
    n = ed.send({"t": "markSaved", "tab": 5, "text": "saved five\n"})
    ts5 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 5)
    ck = ed.rpc({"t": "check", "id": "c7", "format": "json", "tab": 7}, "checked")
    ed.send({"t": "setReadOnly", "tab": 7, "readOnly": True})
    sel = ed.rpc({"t": "getSelection", "id": "sel5", "tab": 5}, "selection")
    n = ed.send({"t": "tabSwitch", "tab": 7})
    first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 7)
    n = ed.send({"t": "insert", "text": "nope"})
    e3 = first_after(ed, n, lambda x: x["t"] == "error")
    t7 = ed.text("t7")
    check("t10.stored_tab_reads_and_baseline", ts5 and ts5.get("active") is False and ts5.get("dirty") is False and ck and ck.get("tab") == 7
          and ck.get("ok") is False and sel and sel.get("tab") == 5 and e3 and e3.get("code") == "read_only" and t7 == texts[7]
          and ed.rpc({"t": "getText", "id": "g5b", "tab": 5}, "text").get("text") == "saved five\n",
          markSaved_tabState=ts5 and {k: ts5.get(k) for k in ("tab", "active", "dirty", "open")}, check_tab=(ck or {}).get("tab"),
          readOnly_after_show=(e3 or {}).get("code"))
    # every event since the first tabOpen carries a tab
    untagged = [m["t"] for m in ed.msgs(1) if "tab" not in m]
    check("t11.events_carry_tab", not untagged, untagged=untagged[:8])
    # close: a stored one, the shown one, then reuse the slot; bad ids refused without echo
    n = ed.send({"t": "tabClose", "tab": 5})
    cl = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 5)
    n = ed.send({"t": "tabSwitch", "tab": 5})
    e4 = first_after(ed, n, lambda x: x["t"] == "error")
    n = tab_open(ed, 9, "ninth\n")
    s9 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 9)
    n = ed.send({"t": "tabClose", "tab": 9})
    cl9 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 9)
    n = ed.send({"t": "cmd", "name": "undo"})
    e5 = first_after(ed, n, lambda x: x["t"] == "error")
    n = ed.send({"t": "tabSwitch", "tab": "../x"})
    e6 = first_after(ed, n, lambda x: x["t"] == "error")
    n = ed.send({"t": "tabSwitch", "tab": -1})
    e7 = first_after(ed, n, lambda x: x["t"] == "error")
    n = ed.send({"t": "tabSwitch", "tab": 4})
    s4 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 4)
    check("t12.close_and_reuse", cl and cl.get("closed") is True and cl.get("open") == 7 and e4 and e4.get("code") == "no_tab"
          and s9 and s9.get("open") == 8 and cl9 and cl9.get("open") == 7 and e5 and e5.get("code") == "not_ready"
          and e6 and e6.get("code") == "no_tab" and e6.get("tab") is None and e7 and e7.get("tab") is None
          and s4 and s4.get("active") is True and ed.text("t4") == texts[4],
          closed_open=(cl or {}).get("open"), switch_closed=(e4 or {}).get("code"), reopen_slot=(s9 or {}).get("open"),
          after_close_shown=(e5 or {}).get("code"), bad_id_echo=[(e6 or {}).get("tab"), (e7 or {}).get("tab")])
    # page-wide theme while tabs are stored: switching shows the current theme
    other = "light" if DEFAULT_THEME == "dark" else "dark"
    ed.send({"t": "setTheme", "theme": other})
    ed.send({"t": "tabSwitch", "tab": 1})
    page.wait_for_timeout(150)
    bg = page.evaluate("getComputedStyle(document.querySelector('.cm-editor')).backgroundColor")
    ed.send({"t": "setTheme", "theme": DEFAULT_THEME})
    check("t13.theme_follows_to_stored_tab", bg == ("rgb(255, 255, 255)" if other == "light" else "rgb(21, 26, 33)"), theme=other, bg=bg)
    # background open (renderer-loss restore): stored with its caret, nothing shown changes
    n = tab_open(ed, 5, TAB_TEXT(5, 200), background=True, caret={"line": 150, "col": 1})
    b5 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 5)
    still1 = ed.text("still1")
    n = ed.send({"t": "tabSwitch", "tab": 5})
    c5 = first_after(ed, n, lambda x: x["t"] == "cursor" and x.get("tab") == 5)
    check("t14.background_open", b5 and b5.get("active") is False and still1 == texts[1] and c5 and c5.get("line") == 150,
          bg_tabState=b5 and {k: b5.get(k) for k in ("active", "open")}, shown_unchanged=still1 == texts[1], caret_line=(c5 or {}).get("line"))
    seal = ed.seal()
    check("t15.tabs_seal_clean", not reqs[1:] and not errors and not seal["csp"] and not seal["console"],
          requests=len(reqs), page_errors=errors[:3], csp=seal["csp"][:3])
    ctx.close()

    # memory: 8 × 1 MiB documents held, plus switch time between them
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    cdp = ctx.new_cdp_session(page)
    h0 = heap_mb(cdp)
    big = big_nginx()
    page.evaluate("t => { window.__big = t; }", big)
    heaps, opens = [], []
    for i in range(1, 9):
        r = page.evaluate("""(i) => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
            h.send({t: 'tabOpen', tab: i, text: '# big ' + i + '\\n' + window.__big, lang: 'nginx', readOnly: false, theme: 'dark', fontPx: 13,
                    wrap: false, tabSize: 4, insertSpaces: true});
            (function poll() { if (h.msgs.slice(from).some(x => x.t === 'cursor')) res(performance.now() - t0); else setTimeout(poll, 2); })(); })""", i)
        opens.append(round(r))
        if i in (1, 8):
            heaps.append(heap_mb(cdp))
    sw = []
    for i in [3, 6, 1, 8, 2, 7]:
        r = page.evaluate("""(i) => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
            h.send({t: 'tabSwitch', tab: i});
            (function poll() { if (h.msgs.slice(from).some(x => x.t === 'cursor')) requestAnimationFrame(() => res(performance.now() - t0)); else setTimeout(poll, 2); })(); })""", i)
        sw.append(round(r))
    h8 = heap_mb(cdp)
    lens = [ed.rpc({"t": "getText", "id": f"L{i}", "tab": i}, "text", ms=10000) for i in (2, 5)]
    per_tab = round((h8 - heaps[0]) / 7, 1)
    check("t16.memory_8x1MiB", h8 < 400 and all(x and len(x["text"]) == len(big) + len(f"# big {i}\n") for x, i in zip(lens, (2, 5))),
          heap_empty_mb=h0, heap_1_tab_mb=heaps[0], heap_8_tabs_mb=h8, per_extra_tab_mb=per_tab, open_ms=opens, switch_ms=sw,
          switch_median_ms=sorted(sw)[len(sw) // 2], budget_mb=400, doc_bytes=len(big.encode()))
    ctx.close()


GOTO_GEOM = r"""
(n) => { const s = document.querySelector('.cm-scroller'); const box = s.getBoundingClientRect();
  const lines = [...document.querySelectorAll('.cm-line')]; let el = null;
  for (const l of lines) { if (l.textContent.startsWith('    listen ' + (8000 + n - 1) + ';')) { el = l; break; } }
  if (!el) return { found: false, band: document.querySelectorAll('.cm-gotoBand').length };
  const r = el.getBoundingClientRect(); const visTop = box.top, visH = s.clientHeight;
  return { found: true, center_off: (r.top + r.height / 2) - (visTop + visH / 2), row: r.height, band: el.classList.contains('cm-gotoBand'),
           bands: document.querySelectorAll('.cm-gotoBand').length, shadow: getComputedStyle(el).boxShadow, visH };
}
"""


ARM_JS = r"""
(([ms, lead]) => {
  // C12 (vc32, section `held`): the next setTimeout(…, ms) the page registers gets an Enter keydown `lead` ms before it,
  // so the page's timer runs while CodeMirror holds that Enter for a frame (Chrome Android path). The keydown is built
  // like CodeMirror's own dispatchKey, without `synthetic`, so it takes the held-key route.
  const orig = window.__origSetTimeout || (window.__origSetTimeout = window.setTimeout);
  window.__armHit = 0;
  window.setTimeout = function (fn, t, ...rest) {
    const id = orig.call(window, fn, t, ...rest);
    if (t === ms && !window.__armHit) {
      window.__armHit = performance.now();
      window.setTimeout = orig;
      orig.call(window, () => {
        const d = document.querySelector(".cm-content");
        const e = document.createEvent("Event");
        e.initEvent("keydown", true, true);
        e.key = "Enter"; e.keyCode = 13; e.which = 13;
        d.dispatchEvent(e);
      }, Math.max(0, ms - lead));
    }
    return id;
  };
})
"""


def t_held(browser):
    """C12 (vc32): a page timer that dispatches while CodeMirror holds an Android Enter for one frame dropped that Enter
    (EditorView.update clears the held key; with EditContext there is no DOM change to replay). Found as the flaky
    h.android_editcontext.enter_autoindent under VM load: the rev-4 Go to line band's 600 ms timer. Gate: every armed
    Enter lands, for the change-marks report (150 ms after an edit) and the Go to line band (600 ms)."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    uses_ec = None
    results = {"report": [], "band": []}
    leads = [1, 1, 2, 2, 3, 3]
    for lead in leads:
        # (a) change marks: typing schedules reportChanged in 150 ms; the Enter comes `lead` ms before it
        ed.init("", lang="nginx")
        if uses_ec is None:
            uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext")
        ed.cmd("focus")
        page.wait_for_timeout(60)
        page.evaluate(ARM_JS, [150, lead])
        page.keyboard.type("x")
        _, landed = poll_text(ed, page, "x\n", ms=1500)
        hit = page.evaluate("window.__armHit")
        page.evaluate("window.__origSetTimeout && (window.setTimeout = window.__origSetTimeout)")
        results["report"].append({"lead": lead, "armed": bool(hit), "landed_ms": landed, "text": ed.text()})
        # (b) Go to line band: a native gotoLine sets a 600 ms band timer; the Enter comes `lead` ms before it
        ed.init("server {\n}\n", lang="nginx")
        ed.cmd("focus")
        page.wait_for_timeout(60)
        page.evaluate(ARM_JS, [600, lead])
        ed.cmd("gotoLine", {"line": 1, "col": 9})
        _, landed = poll_text(ed, page, "server {\n    \n}\n", ms=2000)
        hit = page.evaluate("window.__armHit")
        page.evaluate("window.__origSetTimeout && (window.setTimeout = window.__origSetTimeout)")
        results["band"].append({"lead": lead, "armed": bool(hit), "landed_ms": landed, "text": ed.text()})
        # (c) CodeMirror's own refresh: 10 ms after the editor takes focus it runs view.update([]) (the focus-change
        # notice); an Enter in that window was dropped the same way (h.android_editcontext.enter_autoindent's yaml case:
        # focus, then Enter at once). The caret is placed while unfocused; the Enter comes `lead` ms before that timer.
        ed.init("server {\n}\n", lang="nginx")
        ed.cmd("gotoLine", {"line": 1, "col": 9})
        n = ed.n()
        page.evaluate("document.activeElement && document.activeElement.blur()")
        ed.wait("focus", n, 500)
        page.wait_for_timeout(700)  # the Go to line band is over
        page.evaluate(ARM_JS, [10, lead])
        ed.cmd("focus")
        _, landed = poll_text(ed, page, "server {\n    \n}\n", ms=2000)
        hit = page.evaluate("window.__armHit")
        page.evaluate("window.__origSetTimeout && (window.setTimeout = window.__origSetTimeout)")
        results.setdefault("focus", []).append({"lead": lead, "armed": bool(hit), "landed_ms": landed, "text": ed.text()})
    seal = ed.seal()
    ctx.close()
    for k, rows in results.items():
        armed = [r for r in rows if r["armed"]]
        landed = [r for r in armed if r["landed_ms"] is not None]
        check(f"held.{k}_enter_kept", uses_ec and len(armed) == len(rows) and len(landed) == len(armed),
              armed=f"{len(armed)}/{len(rows)}", landed=f"{len(landed)}/{len(armed)}",
              landed_ms=[r["landed_ms"] for r in rows], editcontext_in_use=uses_ec,
              dropped_texts=[json.dumps(r["text"]) for r in armed if r["landed_ms"] is None][:3])
    check("held.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]),
          page_errors=len(errors), network_requests=len(aborted), sample=json.dumps((seal["console"] + errors)[:3]))


# C17 (vc38, section `p02w`): the test phone + Sogou on-word Enter (P02-W) replayed at the EditContext level. Device log
#: per ↵ the IME finishes the re-composed word, commits "\n"
# (Chromium turns it into an Enter keydown, which CodeMirror holds for one frame on Chrome Android), then at once
# re-composes the word (setComposingRegion → compositionstart + textformatupdate with the underline), then finishes it
# again (textformatupdate without formats + compositionend). CodeMirror answers every textformatupdate with
# view.dispatch({effects}), and any update clears a held Android key; with EditContext there's no DOM change to replay,
# so the Enter was lost (case (c): `composing=false guard=none`, no newline). The events below are what Chromium's
# EditContext fires for those IME calls (CodeMirror's handlers read only the fields set here).
P02W_JS = r"""
(() => { const v = %s; const m = v.observer.editContext; if (!m) return 'no-editcontext-manager';
  const c = m.editContext;
  const fmtEv = ranges => { const ev = new Event('textformatupdate');
    ev.getTextFormats = () => ranges.map(([s, e]) => ({ rangeStart: m.toContextPos(s), rangeEnd: m.toContextPos(e),
      underlineStyle: 'solid', underlineThickness: 'thin' }));
    return ev; };
  const fire = {
    none: () => {},
    // setComposingRegion over the word [s, e)
    recompose: (s, e) => { c.dispatchEvent(new Event('compositionstart')); c.dispatchEvent(fmtEv([[s, e]])); },
    // finishComposingText
    finish: () => { c.dispatchEvent(fmtEv([])); c.dispatchEvent(new Event('compositionend')); },
    // the device order after the commit: re-compose, finish, re-compose
    sogou: (s, e) => { fire.recompose(s, e); fire.finish(); fire.recompose(s, e); },
    // an IME that ALSO sends the newline as text for the same key (must stay ONE newline)
    imetext: () => { const q = m.toContextPos(v.state.selection.main.head);
      c.updateText(q, q, '\n'); c.updateSelection(q + 1, q + 1);
      c.dispatchEvent(new TextUpdateEvent('textupdate', { updateRangeStart: q, updateRangeEnd: q, text: '\n',
        selectionStart: q + 1, selectionEnd: q + 1 })); },
  };
  window.__p02w = fire;
  // One Enter keydown built like the IME's (no `synthetic`: CodeMirror's held-key route), then `kind` fired
  // synchronously while the key is held (before CodeMirror's next frame).
  window.__p02wEnter = (kind, s, e) => {
    const d = v.contentDOM, ev = document.createEvent('Event');
    ev.initEvent('keydown', true, true); ev.key = 'Enter'; ev.keyCode = 13; ev.which = 13;
    d.dispatchEvent(ev);
    const heldAtKey = !!(v.observer && v.observer.delayedAndroidKey);
    fire[kind](s, e);
    return { heldAtKey, heldAfter: !!(v.observer && v.observer.delayedAndroidKey) };
  };
  return 'ok'; })()
"""


def t_p02w(browser):
    """C17 (vc38): P02-W on the EditContext path. Gate: an on-word Enter lands exactly once (one newline at the caret,
    no letter lost or doubled, one undo step back to the original) when the IME's re-compose / finish events arrive while
    CodeMirror holds the Enter, at the word's middle and at its end; an IME that also sends "\\n" as text for the same
    key still gives ONE newline; a re-compose with no Enter changes nothing."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    base = "a CRLF b\nCR line\n"
    # (case, caret offset, in-hold events, expected text)
    cases = [("mid_recompose", 4, "recompose", "a CR\nLF b\nCR line\n"),
             ("mid_finish", 4, "finish", "a CR\nLF b\nCR line\n"),
             ("mid_sogou", 4, "sogou", "a CR\nLF b\nCR line\n"),
             ("mid_sogou_c1", 3, "sogou", "a C\nRLF b\nCR line\n"),
             ("end_sogou", 6, "sogou", "a CRLF\nb\nCR line\n"),  # CodeMirror's Enter drops the space after the caret
             ("end_plain", 6, "none", "a CRLF\nb\nCR line\n"),
             ("mid_imetext", 4, "imetext", "a CR\nLF b\nCR line\n"),
             ("mid_plain", 4, "none", "a CR\nLF b\nCR line\n")]
    rows = []
    uses_ec = None
    for name, off, kind, want in cases:
        for rep in range(3):
            ed.init(base, lang="plain")
            if uses_ec is None:
                uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext")
            ed.cmd("gotoLine", {"line": 1, "col": off + 1})
            page.wait_for_timeout(700)  # the Go to line band is over
            ed.cmd("focus")
            focus_wait(page)
            page.wait_for_timeout(60)  # past CodeMirror's 10 ms focus notice
            ok_js = page.evaluate(P02W_JS % RO_VIEW)
            # the tap: the IME re-composes the word around the caret, then on ↵ finishes it before the Enter
            page.evaluate("([s, e]) => { window.__p02w.recompose(s, e); window.__p02w.finish(); }", [2, 6])
            hit = page.evaluate("([k, s, e]) => window.__p02wEnter(k, s, e)", [kind, 2, 6])
            text, landed = poll_text(ed, page, want, ms=1500)
            page.wait_for_timeout(80)  # a late second newline would show here
            text2 = ed.text()
            n = ed.cmd("undo")
            page.wait_for_timeout(60)
            back = ed.text()
            rows.append({"case": name, "rep": rep, "js": ok_js, "held_at_key": hit.get("heldAtKey"), "landed_ms": landed,
                         "stable": text2 == want, "undo_back": back == base, "text": text2})
    # no Enter at all: a re-compose + finish must not change the text
    ed.init(base, lang="plain")
    ed.cmd("gotoLine", {"line": 1, "col": 5})
    page.wait_for_timeout(700)
    ed.cmd("focus")
    focus_wait(page)
    page.wait_for_timeout(60)
    page.evaluate(P02W_JS % RO_VIEW)
    page.evaluate("([s, e]) => { const f = window.__p02w; f.recompose(s, e); f.finish(); f.recompose(s, e); f.finish(); }",
                  [2, 6])
    page.wait_for_timeout(120)
    no_enter_text = ed.text()
    seal = ed.seal()
    ctx.close()
    for name, *_ in cases:
        rs = [r for r in rows if r["case"] == name]
        good = [r for r in rs if r["js"] == "ok" and r["held_at_key"] and r["landed_ms"] is not None and r["stable"]
                and r["undo_back"]]
        check(f"p02w.{name}", bool(uses_ec) and len(good) == len(rs), good=f"{len(good)}/{len(rs)}",
              held_at_key=[r["held_at_key"] for r in rs], landed_ms=[r["landed_ms"] for r in rs],
              undo_back=[r["undo_back"] for r in rs], editcontext_in_use=uses_ec,
              bad_texts=[json.dumps(r["text"]) for r in rs if r not in good][:3])
    check("p02w.recompose_without_enter_no_change", no_enter_text == base, text=json.dumps(no_enter_text))
    check("p02w.console_clean", len(seal["console"]) == 0 and len(errors) == 0, console=len(seal["console"]),
          page_errors=len(errors), network_requests=len(aborted), sample=json.dumps((seal["console"] + errors)[:3]))


def t_r4d3(browser):
    """(r) R4: Go to line centres line N and outlines it for ~600 ms, also when the page grows right after (the keyboard
    closing: the 0.4 path left line N on the 3rd row); D-3: closing search collapses a selected match, so the next letter
    doesn't replace it; a selection that isn't a match is left alone."""
    text = "".join(f"    listen {8000 + i};  # row {i + 1}\n" for i in range(600))
    for path, h_from, h_to in (("keyboard_down", 852, 852), ("keyboard_closing", 480, 852)):
        ctx, page, reqs, aborted, errors = open_page(browser, android=True)
        ed, ready = attach(page)
        page.set_viewport_size({"width": 393, "height": h_from})
        ed.init(text, lang="nginx", read_only=False)
        page.wait_for_timeout(200)
        ed.cmd("gotoLine", {"line": 300}, "cursor")
        page.wait_for_timeout(60)
        g0 = page.evaluate(GOTO_GEOM, 300)
        if h_to != h_from:
            page.set_viewport_size({"width": 393, "height": h_to})
        page.wait_for_timeout(450)
        g1 = page.evaluate(GOTO_GEOM, 300)
        page.wait_for_timeout(700)
        g2 = page.evaluate(GOTO_GEOM, 300)
        ok = (g0.get("found") and g0.get("band") and g1.get("found") and abs(g1["center_off"]) <= g1["row"]
              and g2.get("found") and not g2.get("band") and g2.get("bands") == 0)
        if h_to != h_from:
            ok = ok and g1.get("band")  # the band was renewed when the page grew and line N was re-centred
        check(f"r1.goto_centred_banded_{path}", ok, page_h=f"{h_from}->{h_to}", band_at_60ms=g0.get("band"),
              center_off_px=round(g1.get("center_off", 9999), 1), row_px=round(g1.get("row", 0), 1), band_after_resize=g1.get("band"),
              band_gone_after_1150ms=not g2.get("band"), shadow=g0.get("shadow"))
        ctx.close()
    # band colour vs the editor background (non-text contrast, WCAG 1.4.11: ≥ 3:1), both themes
    out = {}
    for th in ("dark", "light"):
        ctx, page, reqs, aborted, errors = open_page(browser)
        ed, ready = attach(page)
        ed.init(text, lang="nginx", theme=th)
        ed.cmd("gotoLine", {"line": 20}, "cursor")
        page.wait_for_timeout(50)
        cols = page.evaluate("""() => { const cs = getComputedStyle(document.documentElement);
            return { caret: cs.getPropertyValue('--caret').trim(), bg: cs.getPropertyValue('--bg').trim(),
                     band: document.querySelectorAll('.cm-gotoBand').length }; }""")
        r = ratio(css_color(cols["caret"]), css_color(cols["bg"]))
        out[th] = {"caret": cols["caret"], "bg": cols["bg"], "ratio": round(r, 2), "band": cols["band"]}
        ctx.close()
    check("r2.goto_band_nontext_contrast", all(v["ratio"] >= 3.0 and v["band"] == 1 for v in out.values()), **out)
    # D-3
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    ed.init("listen 80;\nlisten 443;\nserver_name a;\n", lang="nginx")
    s = ed.cmd("searchOpen", {"query": "listen"}, "search")
    ed.cmd("findNext", {"query": "listen"}, "search")
    n = ed.cmd("searchClose")
    page.wait_for_timeout(120)
    cur = [m for m in ed.msgs(n) if m["t"] == "cursor"]
    ed.send({"t": "insert", "text": "X"})
    t1 = ed.text("d3")
    # a selection that is not a match stays selected when search closes
    ed.init("alpha beta gamma\n", lang="plain")
    ed.cmd("searchOpen", {"query": "zeta"}, "search")
    ed.cmd("selectAll")
    page.wait_for_timeout(80)
    n = ed.cmd("searchClose")
    page.wait_for_timeout(120)
    sel_after = ed.rpc({"t": "getSelection", "id": "s"}, "selection")
    check("r3.searchClose_collapses_match", s and s.get("matches") == 2 and cur and cur[-1]["sel"] == 0
          and t1 == "listen 80;\nlistenX 443;\nserver_name a;\n" and sel_after and sel_after.get("text") == "alpha beta gamma\n",
          matches=(s or {}).get("matches"), sel_after_close=cur[-1]["sel"] if cur else None, text_after_X=t1,
          non_match_selection_kept=(sel_after or {}).get("text") == "alpha beta gamma\n")
    ctx.close()


# ---------------------------------------------------------------- ed10 (Consolu 1.0 Polish)
ED10_STR_EN = {"editorLabel": "Code editor, mixed-eol.txt", "linesOne": "%1$d line", "linesOther": "%1$d lines", "a11yJoin": ", "}
ED10_STR_ZH = {"editorLabel": "程式碼編輯器，a.conf", "linesOne": "%1$d 行", "linesOther": "%1$d 行", "a11yJoin": "，"}
# Every MutationObserver batch on .cm-content: was a line element added / removed, and did aria-label change in it?
ED10_MO_JS = r"""
(() => { const d = document.querySelector('.cm-content'); window.__ed10mo = [];
  if (window.__ed10obs) window.__ed10obs.disconnect();
  const o = window.__ed10obs = new MutationObserver(rs => {
    let lines = 0, label = false;
    for (const r of rs) {
      if (r.type === 'childList' && r.target === d) lines += r.addedNodes.length + r.removedNodes.length;
      if (r.type === 'attributes' && r.attributeName === 'aria-label' && r.target === d) label = true;
    }
    window.__ed10mo.push({ lines, label, now: d.getAttribute('aria-label') });
  });
  o.observe(d, { childList: true, attributes: true, attributeFilter: ['aria-label'], subtree: false });
  return d.getAttribute('aria-label'); })()
"""


# visible change marks (gutter markers outside CodeMirror's hidden width spacer, plus changed-line backgrounds)
ED10_MARKS_JS = r"""[...document.querySelectorAll('.cm-chg')].filter(e => { const g = e.closest('.cm-gutterElement');
  return !g || getComputedStyle(g).visibility !== 'hidden'; }).length + document.querySelectorAll('.cm-changedLine').length"""


def ed10_ax_name(cdp):
    doc = cdp.send("DOM.getDocument", {"depth": 0})
    nid = cdp.send("DOM.querySelector", {"nodeId": doc["root"]["nodeId"], "selector": ".cm-content"})["nodeId"]
    for n in cdp.send("Accessibility.getPartialAXTree", {"nodeId": nid, "fetchRelatives": False})["nodes"]:
        return {"role": (n.get("role") or {}).get("value"), "name": (n.get("name") or {}).get("value"),
                "value": (n.get("value") or {}).get("value")}
    return {}


def t_ed10_a11y(browser):
    """ed10 (1.0, dev-emu-vc37 / dev-phone-vc37 "editor a11y text one edit behind"): the text box's accessible name carries
    the document's line count and changes in the SAME DOM mutation batch as the line that an Enter adds (or a Backspace /
    Undo removes), on the key path and the EditContext (IME commit) path, so Android's WebView gets an event on the text
    box in the update that carries the new text (its cached AccessibilityNodeInfo is rebuilt; see main.js attrsExt).
    zh-TW joins with 「，」. Section `a11y`."""
    rows = {}
    for android in (True, False):
        ctx, page, reqs, aborted, errors = open_page(browser, android=android)
        ed, ready = attach(page)
        cdp = ctx.new_cdp_session(page)
        cdp.send("DOM.enable"); cdp.send("Accessibility.enable")
        base = "".join(f"line {i}\n" for i in range(1, 8))  # 7 lines + the empty 8th
        ed.init(base, lang="plain", strings=ED10_STR_EN)
        uses_ec = page.evaluate("!!document.querySelector('.cm-content').editContext")
        lab0 = page.evaluate(ED10_MO_JS)
        ed.cmd("gotoLine", {"line": 2, "col": 7})
        page.wait_for_timeout(700)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
        steps = []

        def step(name, want_lines, act):
            page.evaluate("window.__ed10mo = []")
            act()
            page.wait_for_timeout(250)
            mo = page.evaluate("window.__ed10mo")
            ax = ed10_ax_name(cdp)
            text = ed.text()
            want = f"Code editor, mixed-eol.txt, {want_lines} lines"
            batch = [b for b in mo if b["lines"] > 0]
            steps.append({"step": name, "lines": text.count("\n") + 1 if text is not None else None,
                          "label_now": ax.get("name"), "same_batch": bool(batch) and all(b["label"] for b in batch),
                          "ok": ax.get("name") == want and bool(batch) and all(b["label"] for b in batch)
                          and text is not None and text.count("\n") + 1 == want_lines})
        step("enter_past_line_end_key", 9, lambda: page.keyboard.press("Enter"))
        step("undo", 8, lambda: ed.cmd("undo"))
        if android and uses_ec:
            step("ime_commit_newline", 9, lambda: page.evaluate(
                r"""(() => { const v = %s; const m = v.observer.editContext, c = m.editContext;
                  const q = m.toContextPos(v.state.selection.main.head);
                  c.updateText(q, q, '\n'); c.updateSelection(q + 1, q + 1);
                  c.dispatchEvent(new TextUpdateEvent('textupdate', { updateRangeStart: q, updateRangeEnd: q, text: '\n',
                    selectionStart: q + 1, selectionEnd: q + 1 })); })()""" % RO_VIEW))
        else:
            step("enter_again_key", 9, lambda: page.keyboard.press("Enter"))
        step("backspace_joins_lines", 8, lambda: page.keyboard.press("Backspace"))
        rows[android] = {"uses_ec": uses_ec, "label0": lab0, "steps": steps}
        seal = ed.seal()
        rows[android]["clean"] = len(seal["console"]) == 0 and len(errors) == 0 and len(aborted) == 0
        ctx.close()
    for android, r in rows.items():
        path = "android_editcontext" if android else "desktop"
        check(f"a11y.{path}.name_tracks_lines_same_batch", r["label0"] == "Code editor, mixed-eol.txt, 8 lines"
              and all(s["ok"] for s in r["steps"]) and r["clean"] and (r["uses_ec"] if android else True),
              label0=r["label0"], editcontext_in_use=r["uses_ec"],
              steps=[(s["step"], s["lines"], s["label_now"], s["same_batch"]) for s in r["steps"]])
    # zh-TW join, one line, and a tab's own label
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    ed.init("server {}\n", lang="nginx", strings=ED10_STR_ZH)
    zh = page.evaluate("document.querySelector('.cm-content').getAttribute('aria-label')")
    ed.init("one line, no newline", lang="plain", strings=ED10_STR_EN)
    one = page.evaluate("document.querySelector('.cm-content').getAttribute('aria-label')")
    n = tab_open(ed, 2, "a\nb\nc\n", strings=dict(ED10_STR_EN, editorLabel="Code editor, b.conf"))
    first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 2)
    tab2 = page.evaluate("document.querySelector('.cm-content').getAttribute('aria-label')")
    ed.init("x\n", lang="plain")  # no line words from native (an older host): English fallback, no crash
    fb = page.evaluate("document.querySelector('.cm-content').getAttribute('aria-label')")
    ctx.close()
    check("a11y.zh_join_one_line_tab_fallback", zh == "程式碼編輯器，a.conf，2 行" and one == "Code editor, mixed-eol.txt, 1 line"
          and tab2 == "Code editor, b.conf, 4 lines" and fb == "Code editor, 2 lines", zh=zh, one=one, tab2=tab2, fallback=fb)


def t_ed10_held(browser):
    """ed10 (1.0, review-sec-vc38 NITs 1–4 + sec-0.5 N-4). storm_capped: an effects-only update every frame (the IME
    re-composing) keeps a held Enter for at most KEEP_REARMS = 10 re-arms, then it is dropped as stock CodeMirror does (text
    unchanged, key not held after frame 11). reconfigure: an Enter held across setReadOnly(false) leaves the text
    unchanged (NIT 2, the review's case E2). INFO recompose_late_imetext: re-compose, then the IME's own "\\n" as text 80 ms
    later (NIT 3) — newline count measured next to the same late text without a re-compose (stock parity, not deduped).
    n4: two empty tabs with a report deferred across a switch — the shown tab gets no change marks, its state is clean."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    base = "a CRLF b\nCR line\n"
    storm = []
    for rep in range(3):
        ed.init(base, lang="plain")
        ed.cmd("gotoLine", {"line": 1, "col": 5})
        page.wait_for_timeout(700)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
        page.evaluate(P02W_JS % RO_VIEW)
        r = page.evaluate(r"""(() => new Promise(done => { const v = %s, held = [];
            window.__p02wEnter('none', 2, 6);
            // the next tick is registered BEFORE the re-compose re-arms the key, so every frame runs it ahead of
            // CodeMirror's own flush (the review's case D: an effects-only update every frame, before CM's callback)
            let f = 0; const tick = () => { const more = ++f < 30; if (more) requestAnimationFrame(tick);
              window.__p02w.recompose(2, 6); held.push(!!(v.observer && v.observer.delayedAndroidKey));
              if (!more) setTimeout(() => done(held), 120); };
            tick(); }))()""" % RO_VIEW)
        page.wait_for_timeout(150)
        storm.append({"held": r, "text": ed.text()})
    first_free = [s["held"].index(False) if False in s["held"] else None for s in storm]
    check("p02w.storm_capped", all(s["text"] == base for s in storm) and all(ff is not None and ff <= 11 for ff in first_free)
          and all(not any(s["held"][11:]) for s in storm), frames_held=[sum(s["held"]) for s in storm],
          first_free_frame=first_free, text_unchanged=[s["text"] == base for s in storm])
    # NIT 2 / E2 (review-sec-vc38): an Enter held while read-only, setReadOnly(false) posted inside the hold → no newline
    e2 = []
    for rep in range(3):
        ed.init(base, lang="plain")
        ed.cmd("gotoLine", {"line": 1, "col": 5})
        page.wait_for_timeout(700)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
        ok_js = page.evaluate(P02W_JS % RO_VIEW)  # installed while editable (the EditContext exists)
        ed.send({"t": "setReadOnly", "readOnly": True})
        page.wait_for_timeout(200)
        held = page.evaluate(r"""(() => { const v = %s; window.__p02wEnter('none', 2, 6);
            const h = !!(v.observer && v.observer.delayedAndroidKey);
            window.__h.send({ t: 'setReadOnly', readOnly: false }); return h; })()""" % RO_VIEW)
        page.wait_for_timeout(300)
        e2.append({"js": ok_js, "held_at_send": held, "text": ed.text()})
    check("roguard.enter_held_across_setReadOnly_false_dropped", all(r["text"] == base for r in e2),
          texts=[json.dumps(r["text"]) for r in e2], held_at_send=[r["held_at_send"] for r in e2], js=[r["js"] for r in e2])
    # NIT 3 INFO: late "\n" text after a re-compose vs after a plain Enter
    late = {"recompose": [], "plain": []}
    for kind in ("recompose", "plain"):
        for rep in range(3):
            ed.init(base, lang="plain")
            ed.cmd("gotoLine", {"line": 1, "col": 5})
            page.wait_for_timeout(700)
            ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
            page.evaluate(P02W_JS % RO_VIEW)
            page.evaluate("([k]) => window.__p02wEnter(k === 'recompose' ? 'sogou' : 'none', 2, 6)", [kind])
            page.wait_for_timeout(80)
            page.evaluate("window.__p02w.imetext()")
            page.wait_for_timeout(200)
            t = ed.text()
            late[kind].append(t.count("\n") - base.count("\n"))
    check("p02w.info_recompose_late_imetext", True, info=True, newlines_after_recompose=late["recompose"],
          newlines_plain_stock=late["plain"], parity=late["recompose"] == late["plain"])
    seal = ed.seal()
    ctx.close()
    # N-4: two empty tabs, the outgoing tab's report deferred by a held Enter across the switch
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    n4 = []
    for rep in range(3):
        n = tab_open(ed, 1, "keep\n")
        first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 1)
        n = tab_open(ed, 2, "")
        first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 2)
        n = tab_open(ed, 3, "", frm=None)
        first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 3)
        ed.send({"t": "tabSwitch", "tab": 2})
        page.wait_for_timeout(120)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
        page.keyboard.type("z")  # tab 2 (was empty) now has one added line; its report is pending (150 ms)
        page.evaluate(P02W_JS % RO_VIEW)
        n = ed.n()
        # a held key, and the switch posted inside the hold: the switch flushes tab 2's report while the key is held,
        # so its change marks wait (whenKeyFree) until after tab 3 is shown
        page.evaluate("window.__p02wEnter('none', 0, 0); window.__h.send({ t: 'tabSwitch', tab: 3 })")
        s3 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 3)
        page.wait_for_timeout(400)
        marks = page.evaluate(ED10_MARKS_JS)
        t3 = ed.text("n4t3")
        n = ed.send({"t": "tabSwitch", "tab": 2})
        s2 = first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 2)
        page.wait_for_timeout(250)
        marks2 = page.evaluate(ED10_MARKS_JS)
        n4.append({"s3_dirty": (s3 or {}).get("dirty"), "marks": marks, "t3": t3, "s2_dirty": (s2 or {}).get("dirty"),
                   "marks2": marks2, "t2": ed.text("n4t2")})
        for t in (1, 2, 3):
            ed.send({"t": "tabClose", "tab": t})
        page.wait_for_timeout(80)
    seal2 = ed.seal()
    ctx.close()
    check("n4.two_empty_tabs_report_stays_with_its_tab", all(r["s3_dirty"] is False and r["marks"] == 0 and r["t3"] == ""
          and r["s2_dirty"] is True and r["marks2"] >= 1 and r["t2"] in ("z", "z\n") for r in n4), rows=n4)
    check("ed10held.console_clean", len(seal["console"]) + len(seal2["console"]) == 0 and len(errors) == 0,
          console=len(seal["console"]) + len(seal2["console"]), page_errors=len(errors),
          sample=json.dumps((seal["console"] + seal2["console"] + errors)[:3]))



# ed10 (1.0, BUILD_BRIEF P-3 editor budgets). Headless numbers are recorded with the CPU unthrottled and throttled 4×
# (CDP Emulation.setCPUThrottlingRate; a mid-range phone runs this page roughly 3–5× slower than the test VM — the test phone
# vc38 1 MiB open is the device check). Budgets: 1 MiB open → painted ≤ 1,500 ms at 4× (best of 3); 5,000-line scroll
# top → bottom in 60 jumps (~83 lines each), wrap off and on: the page's main-thread CPU per jump ≤ 16 ms at 1× (one 60 Hz
# frame) and the last line drawn at the end; typing at line 4,000: main-thread CPU per key ≤ 16 ms at 1×. CPU = CDP
# Performance.getMetrics ThreadTime: the VM is shared with other work (wall-clock frames there swing 3× with its load, so
# wall numbers are recorded, not gated).
def thread_ms(cdp):
    m = {x["name"]: x["value"] for x in cdp.send("Performance.getMetrics")["metrics"]}
    return m.get("ThreadTime", 0) * 1000
def five_k_lines(n=5000):
    return "".join(f"    location /app{i}/ {{ proxy_pass http://127.0.0.1:{9000 + i % 900}/; proxy_set_header Host $host; }}  # row {i + 1}\n"
                   for i in range(n))


P3_OPEN_JS = r"""(ro) => new Promise(res => { const h = window.__h; const from = h.msgs.length; const t0 = performance.now();
  h.send({t: 'init', text: window.__p3, lang: 'nginx', readOnly: ro, theme: window.__p3theme, fontPx: 13, tabSize: 4, insertSpaces: true});
  (function poll() { const m = h.msgs.slice(from); if (m.some(x => x.t === 'cursor')) {
      const t1 = performance.now(); requestAnimationFrame(() => requestAnimationFrame(() => res({ready_ms: t1 - t0, painted_ms: performance.now() - t0}))); }
    else setTimeout(poll, 1); })(); })"""
P3_SCROLL_JS = r"""(steps) => new Promise(res => { const s = document.querySelector('.cm-scroller'); let i = 0; const frames = [];
  const t0 = performance.now(); let last = t0;
  function step() { const now = performance.now(); frames.push(now - last); last = now;
    if (i++ >= steps) { const f = frames.slice(1).sort((a, b) => a - b);
      const lines = [...document.querySelectorAll('.cm-line')].map(l => l.textContent);
      res({ total_ms: now - t0, max_frame_ms: f[f.length - 1], p95_frame_ms: f[Math.floor(f.length * 0.95)],
            last_row_drawn: lines.some(t => t.includes('# row 5000')), at_bottom: Math.abs(s.scrollTop + s.clientHeight - s.scrollHeight) < 4 });
      return; }
    s.scrollTop = (s.scrollHeight - s.clientHeight) * i / steps; requestAnimationFrame(step); }
  requestAnimationFrame(step); })"""
# per key: keydown timeStamp → the first .cm-content mutation after it
P3_KEYLAT_JS = r"""(() => { const d = document.querySelector('.cm-content'); window.__p3lat = []; let pend = null;
  d.addEventListener('keydown', e => { pend = e.timeStamp; }, true);
  new MutationObserver(() => { if (pend !== null) { window.__p3lat.push(performance.now() - pend); pend = null; } })
    .observe(d, { childList: true, subtree: true, characterData: true }); return true; })()"""


def t_perf(browser):
    """ed10 (1.0, P-3): editor budgets — 1 MiB open, 5,000-line scroll (wrap off / on), typing latency at line 4,000."""
    big = big_nginx()
    res = {}
    for rate in (1, 4):
        ctx, page, reqs, aborted, errors = open_page(browser, android=True)
        ed, ready = attach(page)
        cdp = ctx.new_cdp_session(page)
        if rate > 1:
            cdp.send("Emulation.setCPUThrottlingRate", {"rate": rate})
        page.evaluate("a => { window.__p3 = a[0]; window.__p3theme = a[1]; }", [big, DEFAULT_THEME])
        ro = [page.evaluate(P3_OPEN_JS, True) for _ in range(3)]
        rw = page.evaluate(P3_OPEN_JS, False)
        res[rate] = {"ro_ready": sorted(r["ready_ms"] for r in ro), "ro_paint": sorted(r["painted_ms"] for r in ro),
                     "rw_ready": rw["ready_ms"]}
        ctx.close()
    med = lambda xs: xs[len(xs) // 2]
    check("p3.open_1mib_ready", res[4]["ro_paint"][0] <= 1500 and res[4]["rw_ready"] <= 1500,  # best of 3: load only adds
          bytes=len(big.encode()), lines=big.count("\n") + 1,
          ready_ms_1x=[round(x) for x in res[1]["ro_ready"]], paint_ms_1x=[round(x) for x in res[1]["ro_paint"]],
          ready_ms_4x=[round(x) for x in res[4]["ro_ready"]], paint_ms_4x=[round(x) for x in res[4]["ro_paint"]],
          paint_median_ms_4x=round(med(res[4]["ro_paint"])), editable_ready_ms_1x=round(res[1]["rw_ready"]),
          editable_ready_ms_4x=round(res[4]["rw_ready"]), budget_ms=1500)
    text = five_k_lines()
    for wrap in (False, True):
        out = {}
        for rate in (1, 4):
            ctx, page, reqs, aborted, errors = open_page(browser, android=True)
            ed, ready = attach(page)
            cdp = ctx.new_cdp_session(page)
            if rate > 1:
                cdp.send("Emulation.setCPUThrottlingRate", {"rate": rate})
            cdp.send("Performance.enable")
            ed.init(text, lang="nginx", read_only=True, wrap=wrap)
            page.wait_for_timeout(300)
            a = thread_ms(cdp)
            out[rate] = page.evaluate(P3_SCROLL_JS, 60)
            out[rate]["cpu_per_step"] = (thread_ms(cdp) - a) / 60
            ctx.close()
        r1 = out[1]
        check(f"p3.scroll_5000_lines_wrap_{'on' if wrap else 'off'}", r1["cpu_per_step"] <= 16
              and r1["last_row_drawn"] and r1["at_bottom"] and out[4]["last_row_drawn"],
              steps=60, cpu_ms_per_jump_1x=round(r1["cpu_per_step"], 1), cpu_ms_per_jump_4x=round(out[4]["cpu_per_step"], 1),
              total_ms_1x=round(r1["total_ms"]), p95_frame_ms_1x=round(r1["p95_frame_ms"], 1),
              max_frame_ms_1x=round(r1["max_frame_ms"], 1), total_ms_4x=round(out[4]["total_ms"]),
              p95_frame_ms_4x=round(out[4]["p95_frame_ms"], 1), max_frame_ms_4x=round(out[4]["max_frame_ms"], 1),
              last_row_drawn=r1["last_row_drawn"])
    # typing: the same 41 keys at line 4,000 of the 5,000-line file (1× and 4×) and at line 400 of a 500-line copy (1×).
    # Gate: every key lands (P-3 "no dropped input"), main-thread CPU per key ≤ 33 ms at 1× (two 60 Hz frames), and line
    # 4,000 costs no more than the small file (≤ 1.3× + 2 ms): CodeMirror only draws the viewport, so the cost must not grow
    # with the document. keydown → DOM latency is recorded (wall clock, VM-load sensitive), not gated.
    lat = {}
    keys = "server_name_x.lan; proxy_read_timeout 9s;"
    for rate, n_lines, at in ((1, 5000, 4000), (4, 5000, 4000), (1, 500, 400)):
        ctx, page, reqs, aborted, errors = open_page(browser, android=True)
        ed, ready = attach(page)
        cdp = ctx.new_cdp_session(page)
        if rate > 1:
            cdp.send("Emulation.setCPUThrottlingRate", {"rate": rate})
        ed.init(text if n_lines == 5000 else five_k_lines(n_lines), lang="nginx")
        ed.cmd("gotoLine", {"line": at, "col": 5}, "cursor")
        page.wait_for_timeout(800)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(80)
        page.evaluate(P3_KEYLAT_JS)
        cdp.send("Performance.enable")
        a0 = thread_ms(cdp)
        for ch in keys:
            page.keyboard.type(ch)
            page.wait_for_timeout(40)
        page.wait_for_timeout(250)  # the debounced change report is part of the cost
        cpu = (thread_ms(cdp) - a0) / len(keys)
        xs = sorted(page.evaluate("window.__p3lat"))
        row = (ed.text() or "").split("\n")[at - 1]
        lat[(rate, n_lines)] = {"n": len(xs), "p50": xs[len(xs) // 2] if xs else 0, "p95": xs[int(len(xs) * 0.95)] if xs else 0,
                                "max": xs[-1] if xs else 0, "cpu": cpu, "landed": row.startswith("    " + keys)}
        ctx.close()
    L1, L4, S1 = lat[(1, 5000)], lat[(4, 5000)], lat[(1, 500)]
    check("p3.typing_latency_line_4000", L1["landed"] and L4["landed"] and S1["landed"] and L1["cpu"] <= 33
          and L1["cpu"] <= S1["cpu"] * 1.3 + 2,
          keys=len(keys), landed=[L1["landed"], L4["landed"], S1["landed"]], cpu_ms_per_key_1x=round(L1["cpu"], 1),
          cpu_ms_per_key_4x=round(L4["cpu"], 1), cpu_ms_per_key_500_lines_1x=round(S1["cpu"], 1),
          p50_ms_1x=round(L1["p50"], 1), p95_ms_1x=round(L1["p95"], 1), max_ms_1x=round(L1["max"], 1),
          p50_ms_4x=round(L4["p50"], 1), p95_ms_4x=round(L4["p95"], 1), max_ms_4x=round(L4["max"], 1))



ED10_SEL_JS = """(() => { const v = %s; const s = v.state.selection.main;
  return { anchor: s.anchor, head: s.head, bg: document.querySelectorAll('.cm-selectionLayer .cm-selectionBackground').length,
           text: v.state.sliceDoc(s.from, s.to) }; })()""" % RO_VIEW


def t_ed10_changes(browser):
    """ed10 (1.0, dev-phone-vc38 「2 處變更」): `changed.changes` counts the places the user changed (one block of touched
    lines = 1), so one line split reads "1 change"; `changedLines` (lines touched) is unchanged for older readers."""
    ctx, page, reqs, aborted, errors = open_page(browser)
    ed, ready = attach(page)
    cases = [
        ("split", "alpha beta\ngamma\n", "alpha\n beta\ngamma\n", 1, 2),
        ("two_places", "a\nb\nc\nd\ne\n", "A\nb\nc\nd\nE\n", 2, 2),
        ("one_block_3_lines", "a\nb\nc\nd\n", "A\nB\nC\nd\n", 1, 3),
        ("removed_line", "a\nb\nc\n", "a\nc\n", 1, 1),
        ("unchanged", "a\nb\n", "a\nb\n", 0, 0),
    ]
    for name, base, new, want_changes, want_lines in cases:
        c, _ = ed.init(new, original=base)
        check("changes." + name, bool(c) and c.get("changes") == want_changes and c.get("changedLines") == want_lines
              and bool(c.get("dirty")) == (want_changes > 0), changed=json.dumps(c))
    # live: Enter inside a word (desktop key path) = one split = changes 1, changedLines 2; one undo = 0
    ed.init("alpha beta\ngamma\n", read_only=False)
    page.click(".cm-content", position={"x": 60, "y": 10})
    n = ed.cmd("gotoLine", {"line": 1, "col": 6}); ed.wait("cursor", n)
    n0 = ed.n()
    page.keyboard.press("Enter")
    c1 = None
    for _ in range(40):
        page.wait_for_timeout(60)
        cs = [m for m in ed.msgs(n0) if m.get("t") == "changed" and m.get("dirty")]
        if cs:
            c1 = cs[-1]; break
    t1 = ed.text()
    n = ed.cmd("undo"); c2 = ed.wait("changed", n, 3000)
    # (CodeMirror's insertNewlineAndIndent drops the space at the split point: "alpha" / "beta")
    check("changes.live_enter_split_is_one", t1 == "alpha\nbeta\ngamma\n" and bool(c1) and c1.get("changes") == 1
          and c1.get("changedLines") == 2 and bool(c2) and c2.get("changes") == 0 and not c2.get("dirty"),
          text=json.dumps(t1), changed=json.dumps(c1), after_undo=json.dumps(c2))
    check("changes.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_duplicate(browser):
    """1.2.20 C54-B (scope i): cmd duplicateLines — copies the lines each selection touches right below them (one undo step),
    the caret moves into the copy (typing edits the copy, the original stays), a selection ending at a line start leaves
    that line, read-only refuses it (error read_only, text same)."""
    text = "server {\n    listen 80;\n    server_name a.home;\n\n    root /srv;\n}\n"
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    ed.init(text, read_only=False)
    # (1) caret on line 2 → that line copied below; typing goes into the copy
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    n = ed.cmd("duplicateLines"); ch = ed.last_changed(n)
    t1 = ed.text("d1")
    check("dup.caret_line", t1 == text.replace("    listen 80;\n", "    listen 80;\n    listen 80;\n", 1), text=t1, changed=bool(ch))
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("End"); page.keyboard.type(" #new"); page.wait_for_timeout(200)
    t1b = ed.text("d1b")
    check("dup.caret_in_copy", t1b == text.replace("    listen 80;\n", "    listen 80;\n    listen 80; #new\n", 1), text=t1b)
    # (2) undo the typing, then one undo removes the copy
    n = ed.cmd("undo"); ed.last_changed(n)
    t1c = ed.text("d1c")
    if t1c != t1:  # typing may be split into several undo steps by the editor's grouping
        n = ed.cmd("undo"); ed.last_changed(n); t1c = ed.text("d1c2")
    n = ed.cmd("undo"); ed.last_changed(n)
    t2 = ed.text("d2")
    check("dup.one_undo_step", t1c == t1 and t2 == text, after_typing_undo=t1c, text=t2)
    # (3) Shift+Down twice from line 2 → lines 2-3 copied once (the selection ends at line 4's start: line 4 untouched)
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("Shift+ArrowDown"); page.keyboard.press("Shift+ArrowDown"); page.wait_for_timeout(120)
    n = ed.cmd("duplicateLines"); ed.last_changed(n)
    t3 = ed.text("d3")
    want3 = "server {\n    listen 80;\n    server_name a.home;\n    listen 80;\n    server_name a.home;\n\n    root /srv;\n}\n"
    check("dup.two_lines_shift_down", t3 == want3, text=t3)
    # (4) read-only: refused, text unchanged, no `changed`
    ed.init(text, read_only=True)
    page.wait_for_timeout(200)
    n = ed.cmd("duplicateLines")
    err = ed.wait("error", n, 1500)
    page.wait_for_timeout(250)
    t4 = ed.text("d4")
    chg = [m for m in ed.msgs(n) if m.get("t") == "changed"]
    check("dup.read_only_refused", t4 == text and err is not None and err.get("code") == "read_only" and not chg,
          error=err, changed=len(chg))
    check("dup.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_trim86(browser):
    """1.2.23 C57-B (fix86, rev-vc69 NIT-3 + test phone finding 3): cmd trimTrailing with {lang}: YAML block-scalar bodies and
    shell heredoc bodies stay, a shell `\ ` keeps its one space, `cont` only where `\` continues a line; the answer's
    `lines` = lines actually changed (the test phone app.conf fixture: 3 lines, 2 change blocks in `changed`); no lang = 1.2.22."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    # (1) YAML: compose-ish file with a `|` block whose lines end in spaces
    y = "services:\n  web:  \n    command: |\n      echo a  \n      echo b \t\n    image: nginx  \n"
    ed.init(y, lang="yaml", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "yaml"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t1 = ed.text("y1")
    check("trim86.yaml_block_kept", t1 == "services:\n  web:\n    command: |\n      echo a  \n      echo b \t\n    image: nginx\n", text=t1)
    check("trim86.yaml_counts", tm is not None and tm.get("lines") == 2 and tm.get("cont") == 0, answer=tm)
    # (2) shell: heredoc body kept; a trailing `\ ` is an escaped space (kept, never a continuation → cont 0)
    sh = "cat <<EOF > /etc/motd\nhello  \nEOF\nmv a\\ \nls -l \\ \necho ok  \n"
    ed.init(sh, lang="shell", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "shell"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t2 = ed.text("s1")
    check("trim86.shell_heredoc_and_escape", t2 == "cat <<EOF > /etc/motd\nhello  \nEOF\nmv a\\ \nls -l \\ \necho ok\n", text=t2)
    check("trim86.shell_counts", tm is not None and tm.get("lines") == 1 and tm.get("cont") == 0, answer=tm)
    # (2b) python: `x = 1 + \  ` → the `\` now continues the line: trimmed AND counted
    ed.init("x = 1 + \\  \n    2\ny = 3 \n", lang="python", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "python"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t2b = ed.text("p1")
    check("trim86.python_cont_counted", t2b == "x = 1 + \\\n    2\ny = 3\n" and tm is not None and tm.get("lines") == 2 and tm.get("cont") == 1, text=t2b, answer=tm)
    # (3) nginx: a trailing `\ ` is trimmed but not counted as a continuation
    ed.init("location / {  \n  return 200 'a\\ ';\n  # x \\ \n}\n", lang="nginx", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "nginx"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    check("trim86.nginx_no_cont", tm is not None and tm.get("lines") == 2 and tm.get("cont") == 0, answer=tm)
    # (4) the test phone fixture: 3 changed lines in 2 blocks — the answer and `changed` agree with the text
    conf = "server {\n    listen 80;   \n    root /srv/www;\t \n    index index.html;\n    gzip on;  \n}\n"
    ed.init(conf, lang="nginx", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "nginx"}); tm = ed.wait("trimmed", n); ch = ed.last_changed(n)
    t4 = ed.text("c1")
    diff = sum(1 for a, b in zip(conf.split("\n"), t4.split("\n")) if a != b)
    check("trim86.fixture_lines_eq_changed_lines", tm is not None and tm.get("lines") == 3 and diff == 3, answer=tm, diff=diff)
    check("trim86.fixture_changed_report", ch is not None and ch.get("changes") == 2 and ch.get("changedLines") == 3
          and ch.get("firstLine") == 2 and ch.get("lastLine") == 5, changed=ch)
    # (5) no lang → 1.2.22 behaviour (YAML body trimmed too)
    ed.init(y, lang="yaml", read_only=False)
    n = ed.cmd("trimTrailing"); tm = ed.wait("trimmed", n); ed.last_changed(n)
    check("trim86.no_lang_compat", tm is not None and tm.get("lines") == 4, answer=tm)
    check("trim86.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_trim87(browser):
    """1.2.24 C59-B (fix87 9b + 9g): trimTrailing {lang} answers `esc` (lines trimmed down to a kept `\ `); `cat <<\\EOF`
    and Dockerfile `RUN <<EOF` bodies stay; a `#` inside quotes doesn't hide the heredoc; gotoLine {line, col} lands on the
    column (Go to line now takes 42:7)."""
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    # (1) shell: two lines trimmed down to `\ ` → esc 2; a quoted # before <<\EOF; the body kept
    sh = "mv a\\  \ncp b\\ \t\necho \"x # y\" <<\\EOF\nbody  \nEOF\nls  \n"
    ed.init(sh, lang="shell", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "shell"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t1 = ed.text("e1")
    check("trim87.shell_esc_heredoc", t1 == "mv a\\ \ncp b\\ \necho \"x # y\" <<\\EOF\nbody  \nEOF\nls\n", text=t1)
    check("trim87.shell_esc_answer", tm is not None and tm.get("lines") == 3 and tm.get("esc") == 2 and tm.get("cont") == 0, answer=tm)
    # (2) Dockerfile: RUN <<EOF body kept, lines outside trimmed, esc 0
    df = "FROM alpine  \nRUN <<EOF\napk add curl  \nEOF\nCMD [\"sh\"] \n"
    ed.init(df, lang="dockerfile", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "dockerfile"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t2 = ed.text("e2")
    check("trim87.dockerfile_heredoc_kept", t2 == "FROM alpine\nRUN <<EOF\napk add curl  \nEOF\nCMD [\"sh\"]\n" and tm is not None
          and tm.get("lines") == 2 and tm.get("esc", 0) == 0, text=t2, answer=tm)
    # (2b) 1.2.34 C69-F (rev-vc81 SHOULD-2): the answer counts kept lines that still end in blanks (`held`) so the app never
    # says "No trailing spaces" while blanks are on screen: the Dockerfile body line → held 1; a heredoc-only file → lines 0,
    # held 1, text unchanged; a plain file → no held key
    check("trim97.held_dockerfile", tm is not None and tm.get("held") == 1, answer=tm)
    hd = "cat <<E\nbody  \nE\n"
    ed.init(hd, lang="shell", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "shell"}); tm = ed.wait("trimmed", n)
    t2b = ed.text("e2b")
    check("trim97.held_only", tm is not None and tm.get("lines") == 0 and tm.get("held") == 1 and t2b == hd, text=t2b, answer=tm)
    ed.init("a  \nb\n", lang="shell", read_only=False)
    n = ed.cmd("trimTrailing", {"lang": "shell"}); tm = ed.wait("trimmed", n); ed.last_changed(n)
    check("trim97.held_absent", tm is not None and tm.get("lines") == 1 and tm.get("held", 0) == 0, answer=tm)
    # (3) Go to line 3, column 5 → the cursor answer says line 3 col 5
    ed.init("a\nbb\nlisten 80;\n", lang="nginx", read_only=True)
    page.wait_for_timeout(150)
    n = ed.cmd("gotoLine", {"line": 3, "col": 5}); cm = ed.wait("cursor", n)
    check("trim87.goto_line_col", cm is not None and cm.get("line") == 3 and cm.get("col") == 5, answer=cm)
    check("trim87.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_dellines(browser):
    """1.2.23 C57-B (scope i): cmd deleteLines — the lines each caret / selection touches go with one line break, ONE undo
    step (not merged with typing before it), the caret lands where the line was, answer deleted{lines}, read-only refuses."""
    text = "server {\n    listen 80;\n    proxy_set_header X-Old 1;\n    root /srv;\n}\n"
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    ed.init(text, lang="nginx", read_only=False)
    # (1) type on line 2, then delete line 3: one undo brings only line 3 back
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("End"); page.keyboard.type("x"); page.wait_for_timeout(250)
    typed = ed.text("l0")
    n = ed.cmd("gotoLine", {"line": 3}); ed.wait("cursor", n)
    n = ed.cmd("deleteLines"); dm = ed.wait("deleted", n); ed.last_changed(n)
    t1 = ed.text("l1")
    check("del.middle_line", t1 == typed.replace("    proxy_set_header X-Old 1;\n", ""), text=t1)
    check("del.answer", dm is not None and dm.get("lines") == 1, answer=dm)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.type("#"); page.wait_for_timeout(200)
    t1b = ed.text("l1b")
    check("del.caret_at_next_line_start", t1b == t1.replace("    root /srv;", "#    root /srv;"), text=t1b)
    n = ed.cmd("undo"); ed.last_changed(n)
    if ed.text("l1c") != t1:
        n = ed.cmd("undo"); ed.last_changed(n)
    n = ed.cmd("undo"); ed.last_changed(n)
    t2 = ed.text("l2")
    check("del.one_undo_step", t2 == typed, text=t2)
    # (2) Shift+Down then Shift+End from line 2 → a selection over lines 2-3 (line 4 stays)
    ed.init(text, lang="nginx", read_only=False)
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("Home"); page.keyboard.press("Shift+ArrowDown"); page.keyboard.press("Shift+End"); page.wait_for_timeout(120)
    n = ed.cmd("deleteLines"); dm = ed.wait("deleted", n); ed.last_changed(n)
    t3 = ed.text("l3")
    check("del.selection_two_lines", t3 == "server {\n    root /srv;\n}\n" and dm is not None and dm.get("lines") == 2, text=t3, answer=dm)
    # (3) read-only: refused, text unchanged, no `changed`, no `deleted`
    ed.init(text, lang="nginx", read_only=True)
    page.wait_for_timeout(200)
    n = ed.cmd("deleteLines")
    err = ed.wait("error", n, 1500)
    page.wait_for_timeout(250)
    ms = ed.msgs(n)
    chg = [m for m in ms if m.get("t") == "changed"]; dl = [m for m in ms if m.get("t") == "deleted"]
    check("del.read_only_refused", ed.text("l4") == text and err is not None and err.get("code") == "read_only" and not chg and not dl,
          error=err, changed=len(chg), deleted=len(dl))
    # (4) 1.2.23 C57-B2 (rev-vc70 NIT-3): a one-line EMPTY document → deleted{lines: 0}, no `changed`, text still empty
    ed.init("", lang="nginx", read_only=False)
    page.wait_for_timeout(200)
    n = ed.cmd("deleteLines"); dm = ed.wait("deleted", n)
    page.wait_for_timeout(350)
    ms = ed.msgs(n)
    chg = [m for m in ms if m.get("t") == "changed"]
    check("del.empty_doc_noop", dm is not None and dm.get("lines") == 0 and not chg and ed.text("l5") == "",
          answer=dm, changed=len(chg))
    check("del.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_trim(browser):
    """1.2.22 C56-B (scope f): cmd trimTrailing — spaces / tabs at line ends go (carets only = whole file; a selection = the
    lines it touches, a range ending at a line start leaves that line), ONE undo step (not merged with typing before it),
    the page answers trimmed{lines, cont, scope}, 0 = no change, read-only refuses it (error read_only, text same)."""
    text = "[Service]\nExecStart=/usr/bin/app \\ \n  --port 8080 \t\nUser=app\n\n# note   \n"
    want_all = "[Service]\nExecStart=/usr/bin/app \\\n  --port 8080\nUser=app\n\n# note\n"
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    ed.init(text, lang="ini", read_only=False)
    # (1) type something first, then trim: one undo takes only the trim back
    n = ed.cmd("gotoLine", {"line": 4}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("End"); page.keyboard.type("x"); page.wait_for_timeout(250)
    typed = ed.text("t0")
    n = ed.cmd("trimTrailing"); tm = ed.wait("trimmed", n); ed.last_changed(n)
    t1 = ed.text("t1")
    check("trim.whole_file", t1 == want_all.replace("User=app\n", "User=appx\n"), text=t1)
    check("trim.answer_counts", tm is not None and tm.get("lines") == 3 and tm.get("cont") == 1 and tm.get("scope") == "all", answer=tm)
    n = ed.cmd("undo"); ed.last_changed(n)
    t2 = ed.text("t2")
    check("trim.one_undo_step", t2 == typed and typed == text.replace("User=app\n", "User=appx\n"), text=t2)
    n = ed.cmd("redo"); ed.last_changed(n)
    check("trim.redo", ed.text("t2r") == t1)
    # (2) nothing left: answer lines 0, no `changed`
    n = ed.cmd("trimTrailing"); tm0 = ed.wait("trimmed", n)
    page.wait_for_timeout(300)
    chg0 = [m for m in ed.msgs(n) if m.get("t") == "changed"]
    check("trim.nothing_to_do", tm0 is not None and tm0.get("lines") == 0 and not chg0 and ed.text("t3") == t1, answer=tm0, changed=len(chg0))
    # (3) selection: Shift+Down from line 2 ends at line 3's start → only line 2
    ed.init(text, lang="ini", read_only=False)
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("Home"); page.keyboard.press("Shift+ArrowDown"); page.wait_for_timeout(120)
    n = ed.cmd("trimTrailing"); tms = ed.wait("trimmed", n); ed.last_changed(n)
    t4 = ed.text("t4")
    check("trim.selection_lines_only", t4 == text.replace("app \\ \n", "app \\\n", 1), text=t4)
    check("trim.selection_answer", tms is not None and tms.get("lines") == 1 and tms.get("cont") == 1 and tms.get("scope") == "sel", answer=tms)
    # (4) read-only: refused, text unchanged, no `changed`, no `trimmed`
    ed.init(text, lang="ini", read_only=True)
    page.wait_for_timeout(200)
    n = ed.cmd("trimTrailing")
    err = ed.wait("error", n, 1500)
    page.wait_for_timeout(250)
    t5 = ed.text("t5")
    ms = ed.msgs(n)
    chg = [m for m in ms if m.get("t") == "changed"]; trd = [m for m in ms if m.get("t") == "trimmed"]
    check("trim.read_only_refused", t5 == text and err is not None and err.get("code") == "read_only" and not chg and not trd,
          error=err, changed=len(chg), trimmed=len(trd))
    check("trim.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_comment(browser):
    """1.2.19 C53-B (scope h): cmd toggleComment {token} — comments / uncomments the lines the selection touches (one undo
    step), a selection ending at a line start leaves that line alone, read-only refuses it (error read_only, text same)."""
    text = "server {\n    listen 80;\n    server_name a.home;\n\n    root /srv;\n}\n"
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    ed.init(text, read_only=False)
    # (1) caret on line 2 → that line only
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    n = ed.cmd("toggleComment", {"token": "#"}); ch = ed.last_changed(n)
    t1 = ed.text("c1")
    check("comment.caret_line", t1 == text.replace("    listen 80;", "    # listen 80;"), text=t1, changed=bool(ch))
    n = ed.cmd("toggleComment", {"token": "#"}); ed.last_changed(n)
    t2 = ed.text("c2")
    check("comment.caret_line_back", t2 == text, text=t2)
    # (2) Shift+Down twice from line 2 → lines 2-3 (the selection ends at line 4's start: line 4 untouched)
    n = ed.cmd("gotoLine", {"line": 2}); ed.wait("cursor", n)
    ed.cmd("focus"); focus_wait(page)
    page.keyboard.press("Shift+ArrowDown"); page.keyboard.press("Shift+ArrowDown"); page.wait_for_timeout(120)
    n = ed.cmd("toggleComment", {"token": "#"}); ed.last_changed(n)
    t3 = ed.text("c3")
    want3 = "server {\n    # listen 80;\n    # server_name a.home;\n\n    root /srv;\n}\n"
    check("comment.two_lines_shift_down", t3 == want3, text=t3)
    # (3) one undo brings both lines back
    n = ed.cmd("undo"); ed.last_changed(n)
    t4 = ed.text("c4")
    check("comment.one_undo_step", t4 == text, text=t4)
    # (4) select all → every non-blank line at indent 0, blank line kept; again → back
    ed.cmd("selectAll")
    n = ed.cmd("toggleComment", {"token": "#"}); ed.last_changed(n)
    t5 = ed.text("c5")
    want5 = "".join(("# " + l if l.strip() else l) + "\n" for l in text.split("\n")[:-1])
    check("comment.select_all", t5 == want5, text=t5)
    ed.cmd("selectAll")
    n = ed.cmd("toggleComment", {"token": "#"}); ed.last_changed(n)
    t6 = ed.text("c6")
    check("comment.select_all_back", t6 == text, text=t6)
    # (5) ; token
    ed.init("[mysqld]\nmax_connections = 200\n", read_only=False)
    ed.cmd("selectAll")
    n = ed.cmd("toggleComment", {"token": ";"}); ed.last_changed(n)
    t7 = ed.text("c7")
    check("comment.semicolon", t7 == "; [mysqld]\n; max_connections = 200\n", text=t7)
    # (6) read-only: refused, text unchanged, no `changed`
    ed.init(text, read_only=True)
    page.wait_for_timeout(200)
    n = ed.cmd("toggleComment", {"token": "#"})
    err = ed.wait("error", n, 1500)
    page.wait_for_timeout(250)
    t8 = ed.text("c8")
    chg = [m for m in ed.msgs(n) if m.get("t") == "changed"]
    check("comment.read_only_refused", t8 == text and err is not None and err.get("code") == "read_only" and not chg,
          error=err, changed=len(chg))
    # (7) bad / missing token: nothing changes
    ed.init(text, read_only=False)
    n = ed.cmd("toggleComment", {}); page.wait_for_timeout(250)
    n2 = ed.cmd("toggleComment", {"token": "# "}); page.wait_for_timeout(250)
    t9 = ed.text("c9")
    check("comment.no_token_no_change", t9 == text, text=t9)
    check("comment.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()


def t_ed10_goto(browser):
    """ed10 (1.0, ux05-N13): Find → editor selects the match — init `caret` {line, col, len}, cmd gotoLine {line, col, len},
    a background tab's caret; clamped to the line; shown in read-only; defaults (no col / len) as before."""
    text = "server {\n    listen 80;\n    server_name a.home.lan;\n}\n"
    l3 = len("server {\n") + len("    listen 80;\n")  # offset of line 3
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    # (1) the first init selects Find's match in a read-only file (col 5 = "server_name", len 11)
    ed.init(text, read_only=True, caret={"line": 3, "col": 5, "len": 11})
    page.wait_for_timeout(250)
    r1 = page.evaluate(ED10_SEL_JS)
    check("n13.init_caret_selects_match_read_only", r1["anchor"] == l3 + 4 and r1["head"] == l3 + 15 and r1["text"] == "server_name"
          and r1["bg"] >= 1, **r1)
    # (2) cmd gotoLine {line, col, len} in an editable file
    ed.init(text, read_only=False)
    n = ed.cmd("gotoLine", {"line": 3, "col": 17, "len": 6}); ed.wait("cursor", n)
    page.wait_for_timeout(150)
    r2 = page.evaluate(ED10_SEL_JS)
    cur = [m for m in ed.msgs(n) if m.get("t") == "cursor"]
    check("n13.cmd_gotoLine_selects_range", r2["text"] == "a.home" and r2["anchor"] == l3 + 16 and bool(cur) and cur[-1].get("sel") == 6,
          **r2, cursor=cur[-1] if cur else None)
    # (3) clamping: len past the line end stops at the line end; col past the end → caret at the end; line past the end → last line
    n = ed.cmd("gotoLine", {"line": 2, "col": 12, "len": 50}); ed.wait("cursor", n); page.wait_for_timeout(80)
    a = page.evaluate(ED10_SEL_JS)
    n = ed.cmd("gotoLine", {"line": 2, "col": 99, "len": 3}); ed.wait("cursor", n); page.wait_for_timeout(80)
    b = page.evaluate(ED10_SEL_JS)
    n = ed.cmd("gotoLine", {"line": 99, "col": 1, "len": 1}); ed.wait("cursor", n); page.wait_for_timeout(80)
    c = page.evaluate(ED10_SEL_JS)
    l2end = len("server {\n") + len("    listen 80;")
    check("n13.clamped_to_the_line", a["text"] == "80;" and a["head"] == l2end and b["anchor"] == b["head"] == l2end
          and c["anchor"] == len(text) and c["head"] == len(text), a=a, b=b, c=c)
    # (4) defaults: {line} only = caret at the line's start, nothing selected (the 0.5 behaviour)
    n = ed.cmd("gotoLine", {"line": 3}); ed.wait("cursor", n); page.wait_for_timeout(80)
    d = page.evaluate(ED10_SEL_JS)
    check("n13.default_caret_only", d["anchor"] == d["head"] == l3 and d["bg"] == 0, **d)
    ctx.close()
    # (5) a tab opened in the background keeps its match; switching to it shows the selection
    ctx, page, reqs, aborted, errors = open_page(browser, android=True)
    ed, ready = attach(page)
    n = tab_open(ed, 1, "keep\n"); first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 1)
    n = tab_open(ed, 2, text, background=True, readOnly=True, caret={"line": 3, "col": 5, "len": 11})
    first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 2)
    n = ed.send({"t": "tabSwitch", "tab": 2}); first_after(ed, n, lambda x: x["t"] == "tabState" and x.get("tab") == 2)
    page.wait_for_timeout(250)
    e = page.evaluate(ED10_SEL_JS)
    check("n13.background_tab_keeps_match", e["text"] == "server_name" and e["bg"] >= 1, **e)
    check("n13.no_network_no_errors", not errors and not aborted, errors=errors[:3], aborted=aborted[:3])
    ctx.close()



def t_c71_a11y_sel(browser):
    """1.2.36 C71-B (editor a11y at the desk). lang: native's `pageLang` sets <html lang> (zh-TW page words were tagged "en"
    before), an init without it keeps the last tag, a malformed tag is ignored. roles: the AX tree TalkBack sees has
    exactly one named text box (role textbox, multiline, its name = the label), readonly tracks read-only, and the only
    other focusable nodes are the page root and CodeMirror's scroller (tabindex -1). dblclick: a double click on a word
    selects exactly that word (edit + read-only, desktop + Android EditContext path). multiline: a press-drag from line 1
    to line 3, a shift-click, and Shift+Down x2 each select across 3 lines. Section `c71`."""
    def sel(ed):
        s = ed.rpc({"t": "getSelection", "id": "c71"}, "selection")
        return (s or {}).get("text")

    def xy(page, pos, side=1):
        return page.evaluate("(() => { const v = %s; const c = v.coordsAtPos(%d, %d); return c && [c.left, (c.top + c.bottom) / 2]; })()"
                             % (RO_VIEW, pos, side))

    text = "alpha beta gamma\nsecond line here\nthird row ends\n"
    for android in (True, False):
        path = "android_editcontext" if android else "desktop"
        ctx, page, reqs, aborted, errors = open_page(browser, android=android)
        ed, ready = attach(page)
        cdp = ctx.new_cdp_session(page)
        cdp.send("DOM.enable"); cdp.send("Accessibility.enable")
        if android:
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_ZH, pageLang="zh-Hant-TW"))
            lang_zh = page.evaluate("document.documentElement.lang")
            ed.init(text, lang="plain", read_only=False, strings=ED10_STR_ZH)
            lang_kept = page.evaluate("document.documentElement.lang")
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_EN, pageLang="en x<"))
            lang_bad = page.evaluate("document.documentElement.lang")
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_EN, pageLang="en"))
            lang_en = page.evaluate("document.documentElement.lang")
            check("c71.lang.page_lang_from_native", lang_zh == "zh-Hant-TW" and lang_kept == "zh-Hant-TW"
                  and lang_bad == "zh-Hant-TW" and lang_en == "en",
                  zh=lang_zh, no_tag_keeps=lang_kept, malformed_ignored=lang_bad, en=lang_en)
        # roles TalkBack sees
        roles = {}
        for ro in (False, True):
            ed.init(text, lang="plain", read_only=ro, strings=ED10_STR_EN)
            page.wait_for_timeout(150)
            foc, boxes = [], []
            for n in cdp.send("Accessibility.getFullAXTree")["nodes"]:
                if n.get("ignored"):
                    continue
                pr = {q["name"]: (q.get("value") or {}).get("value") for q in n.get("properties", [])}
                role, name = (n.get("role") or {}).get("value"), (n.get("name") or {}).get("value")
                if role == "textbox":
                    boxes.append((name, pr.get("multiline"), pr.get("readonly")))
                if pr.get("focusable"):
                    bid = n.get("backendDOMNodeId")
                    a = cdp.send("DOM.describeNode", {"backendNodeId": bid})["node"].get("attributes", []) if bid else []
                    foc.append((role, dict(zip(a[::2], a[1::2])).get("class", "")))
            roles[ro] = {"boxes": boxes, "focusable": foc}
        want_name = "Code editor, mixed-eol.txt, 4 lines"
        # read-only: CodeMirror sets contenteditable=false, so the text box is not input-focusable (TalkBack's own
        # accessibility focus still reaches it by swipe; the optional phone row checks that). Pinned as measured.
        want_foc = {False: sorted(["", "cm-scroller", "cm-content"]), True: sorted(["", "cm-scroller"])}
        ok_roles = all(len(r["boxes"]) == 1 and r["boxes"][0][0] == want_name and r["boxes"][0][1] is True
                       and bool(r["boxes"][0][2]) == ro
                       and sorted(c for _, c in r["focusable"]) == want_foc[ro]
                       for ro, r in roles.items())
        check(f"c71.roles.{path}.one_named_textbox", ok_roles,
              edit=roles[False]["boxes"], read_only=roles[True]["boxes"], focusable=roles[False]["focusable"],
              focusable_ro=roles[True]["focusable"])
        # double click on a word
        dbl = {}
        for ro in (False, True):
            ed.init(text, lang="plain", read_only=ro, strings=ED10_STR_EN)
            page.wait_for_timeout(200)
            p = xy(page, 8)  # inside "beta" (6..10)
            page.mouse.dblclick(p[0] + 1, p[1])
            page.wait_for_timeout(200)
            dbl["l1_%d" % ro] = sel(ed)
            p = xy(page, 25)  # inside "line" on line 2 (24..28)
            page.mouse.dblclick(p[0] + 1, p[1])
            page.wait_for_timeout(200)
            dbl["l2_%d" % ro] = sel(ed)
        check(f"c71.dblclick.{path}.selects_word", dbl["l1_0"] == "beta" and dbl["l1_1"] == "beta"
              and dbl["l2_0"] == "line" and dbl["l2_1"] == "line", **dbl)
        # multi-line selection three ways
        ml = {}
        for ro in (False, True):
            ed.init(text, lang="plain", read_only=ro, strings=ED10_STR_EN)
            page.wait_for_timeout(200)
            a, b = xy(page, 0), xy(page, 39)  # start of line 1 .. end of "third" (line 3 starts at 34)
            page.mouse.move(a[0] + 0.5, a[1]); page.mouse.down()
            page.mouse.move((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, steps=4); page.mouse.move(b[0], b[1], steps=4)
            page.mouse.up(); page.wait_for_timeout(200)
            ml["drag_%d" % ro] = sel(ed)
            c = xy(page, 6)
            page.mouse.click(c[0] + 0.5, c[1]); page.wait_for_timeout(120)
            d = xy(page, 41)
            page.keyboard.down("Shift"); page.mouse.click(d[0], d[1]); page.keyboard.up("Shift")
            page.wait_for_timeout(200)
            ml["shift_%d" % ro] = sel(ed)
            if not ro:
                ed.cmd("gotoLine", {"line": 1, "col": 7}); page.wait_for_timeout(400)
                ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
                page.keyboard.press("Shift+ArrowDown"); page.keyboard.press("Shift+ArrowDown"); page.wait_for_timeout(200)
                ml["keys_0"] = sel(ed)
        want_drag, want_shift = "alpha beta gamma\nsecond line here\nthird", "beta gamma\nsecond line here\nthird r"
        want_keys = "beta gamma\nsecond line here\nthird "
        seal = ed.seal()
        check(f"c71.multiline.{path}.drag_shiftclick_keys", ml.get("drag_0") == want_drag and ml.get("drag_1") == want_drag
              and ml.get("shift_0") == want_shift and ml.get("shift_1") == want_shift and ml.get("keys_0") == want_keys
              and len(errors) == 0 and len(aborted) == 0 and len(seal["console"]) == 0,
              **ml, errors=len(errors), aborted=len(aborted), console=len(seal["console"]))
        ctx.close()


def t_c72(browser):
    """1.2.37 C72-B. dbltap (phone report 1.2.36 row 12): a TOUCH double tap (CDP Input.dispatchTouchEvent, 2 taps 200 ms
    apart) selects the word under it in read-only mode too (Blink limits touch multi-tap word selection to editable
    content; read-only is contenteditable=false, so vc83 selected nothing — the test phone's result), a punctuation run selects
    the run, a space selects nothing; edit mode unchanged. sellog: the page's `selLog` events (offsets + via + ro only,
    never text). strings (rev-vc83 SHOULD-1): `setStrings` updates <html lang> and the text box's name in place, for the
    shown and a stored tab, with no document or undo change. label: a background-opened tab's name is its own (vc83 gave it
    the shown tab's). Section `c72`."""
    def sel(ed):
        s = ed.rpc({"t": "getSelection", "id": "c72"}, "selection")
        return (s or {}).get("text")

    def xy(page, pos, side=1):
        return page.evaluate("(() => { const v = %s; const c = v.coordsAtPos(%d, %d); return c && [c.left, (c.top + c.bottom) / 2]; })()"
                             % (RO_VIEW, pos, side))

    def label(page):
        return page.evaluate("document.querySelector('.cm-content').getAttribute('aria-label')")

    text = "alpha beta gamma\nsecond line here\nthird row ends\n"
    text2 = "run --opt=val  next\n"
    allowed = {"t", "from", "to", "via", "ro", "n", "none", "tab"}
    for android in (True, False):
        path = "android_editcontext" if android else "desktop"
        ctx, page, reqs, aborted, errors = open_page(browser, android=android)
        ed, ready = attach(page)
        cdp = ctx.new_cdp_session(page)

        def tap(x, y, hold=40):
            cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x, "y": y}]})
            page.wait_for_timeout(hold)
            cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})

        def dbl(pos, gap=200):
            p = xy(page, pos)
            tap(p[0] + 1, p[1]); page.wait_for_timeout(gap); tap(p[0] + 1, p[1])
            page.wait_for_timeout(450)

        got, logs = {}, {}
        for ro in (False, True):
            ed.init(text, lang="plain", read_only=ro, strings=ED10_STR_EN)
            page.wait_for_timeout(250)
            n0 = ed.n(); dbl(8); got["l1_%d" % ro] = sel(ed)
            logs["l1_%d" % ro] = [m for m in ed.msgs(n0) if m.get("t") == "selLog"]
            dbl(25); got["l2_%d" % ro] = sel(ed)
        check(f"c72.dbltap.{path}.touch_selects_word_ro_and_edit", got["l1_1"] == "beta" and got["l2_1"] == "line"
              and got["l1_0"] == "beta" and got["l2_0"] == "line", **got)
        ed.init(text2, lang="plain", read_only=True, strings=ED10_STR_EN)
        page.wait_for_timeout(250)
        dbl(4); punct = sel(ed)
        sp = text2.index("  ") + 1
        ed.init(text2, lang="plain", read_only=True, strings=ED10_STR_EN)
        page.wait_for_timeout(250)
        n1 = ed.n(); dbl(sp); space = sel(ed)
        none_logs = [m for m in ed.msgs(n1) if m.get("t") == "selLog"]
        check(f"c72.dbltap.{path}.punct_run_and_space", punct == "--" and space == ""
              and any(m.get("none") is True and m.get("via") == "dbl" for m in none_logs),
              punct=punct, space=space, none_logs=none_logs)
        # 1.2.37 C72-F (rev-vc84 SHOULD-1): the CHARACTER under the finger decides. Taps at a fraction of one
        # character's box (left 20 % / centre / right 80 %), or right of a line's end; each from a fresh read-only init.
        def box(pos):
            return page.evaluate("(() => { const v = %s; const a = v.coordsAtPos(%d, 1), b = v.coordsAtPos(%d, -1);"
                                 " return a && b && [a.left, b.right, (a.top + a.bottom) / 2]; })()" % (RO_VIEW, pos, pos + 1))

        def dbl_at(x, y, gap=200):
            tap(x, y); page.wait_for_timeout(gap); tap(x, y)
            page.wait_for_timeout(450)

        def ro_tap(doc, where):
            ed.init(doc, lang="plain", read_only=True, strings=ED10_STR_EN)
            page.wait_for_timeout(300)
            n = ed.n()
            x, y = where()
            dbl_at(x, y)
            lg = [m for m in ed.msgs(n) if m.get("t") == "selLog"]
            return sel(ed), any(m.get("none") is True and m.get("via") == "dbl" and m.get("ro") is True for m in lg)

        def frac(pos, f):
            return lambda: (lambda b: (b[0] + (b[1] - b[0]) * f, b[2]))(box(pos))

        one = {}
        for name, f in (("left", 0.2), ("centre", 0.5), ("right", 0.8)):
            one[name] = ro_tap(text, frac(5, f))  # the single space between `alpha` and `beta`
        check(f"c72f.dbltap.{path}.single_space_left_centre_right_none",
              all(s == "" and nl for s, nl in one.values()), **{k: list(v) for k, v in one.items()})
        past = {}
        past["30px"] = ro_tap(text, lambda: (lambda b: (b[1] + 30, b[2]))(box(15)))  # right of `gamma` (line 1 ends in a word)
        past["3px"] = ro_tap(text, lambda: (lambda b: (b[1] + 3, b[2]))(box(15)))
        check(f"c72f.dbltap.{path}.past_line_end_none", all(s == "" and nl for s, nl in past.values()),
              **{k: list(v) for k, v in past.items()})
        two = {}
        two["first_left"] = ro_tap(text2, frac(13, 0.2))   # `val␠␠next`: the first space, left part
        two["second_right"] = ro_tap(text2, frac(14, 0.8))  # the second space, right part
        two["boundary"] = ro_tap(text2, frac(14, 0.0))      # the old row's spot (the boundary between the two spaces)
        check(f"c72f.dbltap.{path}.double_space_none", all(s == "" and nl for s, nl in two.values()),
              **{k: list(v) for k, v in two.items()})
        word = {}
        word["beta_left"] = ro_tap(text, frac(6, 0.2))     # the first char of a word, left part -> the word
        word["alpha_right"] = ro_tap(text, frac(4, 0.8))   # the last char of a word, right part -> the word
        word["punct_right"] = ro_tap(text2, frac(5, 0.8))  # `--`'s second dash -> the run
        check(f"c72f.dbltap.{path}.word_and_punct_edges_kept", word["beta_left"][0] == "beta"
              and word["alpha_right"][0] == "alpha" and word["punct_right"][0] == "--",
              **{k: list(v) for k, v in word.items()})
        # 1.2.37 C72-F2 (rev-vc84b SHOULD-1): the vertical test is the line's band (its visual row when wrapped), not the
        # glyph box: taps at 5 % / 95 % of the band select the word (build #2 gave none: the glyph box leaves ~2 px of
        # leading top and bottom). Band = the line block for a one-row line; for a wrapped line, block height / rows.
        def band(pos):
            return page.evaluate("(() => { const v = %s; const a = v.coordsAtPos(%d, 1), b = v.coordsAtPos(%d, -1);"
                                 " const lb = v.lineBlockAt(%d), t = lb.top + v.documentTop;"
                                 " const rows = Math.max(1, Math.round(lb.height / v.defaultLineHeight)), h = lb.height / rows;"
                                 " const k = Math.floor(((a.top + a.bottom) / 2 - t) / h);"
                                 " return [(a.left + b.right) / 2, t + k * h, t + (k + 1) * h, k, rows]; })()"
                                 % (RO_VIEW, pos, pos + 1, pos))

        def at_band(pos, f):
            return lambda: (lambda b: (b[0], b[1] + (b[2] - b[1]) * f))(band(pos))

        vb = {}
        for name, f in (("top5", 0.05), ("bot95", 0.95)):
            vb["beta_" + name] = ro_tap(text, at_band(7, f))       # `beta` (line 1)
            vb["line_" + name] = ro_tap(text, at_band(25, f))      # `line` (line 2: band shared with line 1's bottom)
        check(f"c72f2.dbltap.{path}.line_band_top_bottom_selects_word",
              all(vb[k][0] == "beta" for k in ("beta_top5", "beta_bot95"))
              and all(vb[k][0] == "line" for k in ("line_top5", "line_bot95")), **{k: list(v) for k, v in vb.items()})
        wtext = " ".join("wd%02d" % i for i in range(60)) + "\nend\n"

        def ro_tap_w(where):
            ed.init(wtext, lang="plain", read_only=True, strings=ED10_STR_EN, wrap=True)
            page.wait_for_timeout(300)
            n = ed.n()
            x, y = where()
            dbl_at(x, y)
            lg = [m for m in ed.msgs(n) if m.get("t") == "selLog"]
            return sel(ed), any(m.get("none") is True and m.get("via") == "dbl" and m.get("ro") is True for m in lg)

        ed.init(wtext, lang="plain", read_only=True, strings=ED10_STR_EN, wrap=True)
        page.wait_for_timeout(300)
        row2 = None  # the first word wholly on the second visual row
        for i in range(60):
            p0 = i * 5
            b0, b1 = band(p0), band(p0 + 3)
            if b0[3] == 1 and b1[3] == 1 and b0[4] >= 3:
                row2 = (i, p0); break
        wb = {"row2_word": None if row2 is None else "wd%02d" % row2[0]}
        if row2:
            for name, f in (("top5", 0.05), ("bot95", 0.95)):
                wb[name] = list(ro_tap_w(at_band(row2[1] + 1, f)))
        check(f"c72f2.dbltap.{path}.wrap_row2_band_top_bottom_selects_word", row2 is not None
              and all(wb[k][0] == wb["row2_word"] for k in ("top5", "bot95")), **wb)
        # guard (passes on build #2 too, by design): the band never makes a space, past-the-end or below-the-last-line tap
        # select anything
        gb = {}
        for name, f in (("top5", 0.05), ("bot95", 0.95)):
            gb["space_" + name] = ro_tap(text, at_band(5, f))
            gb["past_" + name] = ro_tap(text, lambda f=f: (lambda b: (b[0] + 60, b[1] + (b[2] - b[1]) * f))(band(15)))
        gb["below_last"] = ro_tap(text, lambda: (lambda b: (b[0], b[2] + 40))(band(text.index("ends") + 1)))
        check(f"c72f2.dbltap.{path}.band_space_past_end_below_none", all(s == "" and nl for s, nl in gb.values()),
              **{k: list(v) for k, v in gb.items()})
        # sellog: shape + via
        ed.init(text, lang="plain", read_only=False, strings=ED10_STR_EN)
        page.wait_for_timeout(250)
        ed.cmd("gotoLine", {"line": 1, "col": 1}); page.wait_for_timeout(300)
        ed.cmd("focus"); focus_wait(page); page.wait_for_timeout(60)
        n2 = ed.n()
        page.keyboard.press("Shift+ArrowRight"); page.keyboard.press("Shift+ArrowRight"); page.wait_for_timeout(500)
        key_logs = [m for m in ed.msgs(n2) if m.get("t") == "selLog"]
        all_logs = [m for m in ed.msgs(0) if m.get("t") == "selLog"]
        ro1, ed1 = logs["l1_1"], logs["l1_0"]
        ok_log = (len(ro1) >= 1 and ro1[-1].get("from") == 6 and ro1[-1].get("to") == 10 and ro1[-1].get("via") == "dbl"
                  and ro1[-1].get("ro") is True
                  and len(ed1) >= 1 and ed1[-1].get("via") == "dbl" and ed1[-1].get("ro") is False
                  and len(key_logs) >= 1 and key_logs[-1].get("via") == "key" and key_logs[-1].get("to") == 2
                  and all(set(m) <= allowed for m in all_logs) and len(all_logs) <= 40)
        check(f"c72.sellog.{path}.offsets_via_ro_no_text", ok_log, ro=ro1, edit=ed1, key=key_logs, total=len(all_logs),
              extra_keys=sorted({k for m in all_logs for k in m} - allowed))
        if android:
            # strings: shown tab, in place
            zh = dict(ED10_STR_ZH, pageLang="zh-Hant-TW")
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_EN, pageLang="en"), tab=1)
            page.wait_for_timeout(200)
            before = (label(page), page.evaluate("document.documentElement.lang"), ed.text("c72a"))
            n3 = ed.n()
            ed.send({"t": "setStrings", "tab": 1, "strings": zh}); page.wait_for_timeout(250)
            after = (label(page), page.evaluate("document.documentElement.lang"), ed.text("c72b"))
            errs = [m for m in ed.msgs(n3) if m.get("t") == "error"]
            changed = [m for m in ed.msgs(n3) if m.get("t") in ("changed", "tabState")]
            check("c72.strings.shown_tab_in_place", before[0] == "Code editor, mixed-eol.txt, 4 lines" and before[1] == "en"
                  and after[0] == "程式碼編輯器，a.conf，4 行" and after[1] == "zh-Hant-TW" and after[2] == before[2] == text
                  and not errs and not any(m.get("dirty") for m in changed),
                  before=before[:2], after=after[:2], errors=errs)
            # stored tab + a background tab's own name
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_EN, editorLabel="Code editor, A.conf"), tab=1)
            page.wait_for_timeout(200)
            tab_open(ed, 2, text, background=True, strings=dict(ED10_STR_EN, editorLabel="Code editor, B.conf"))
            page.wait_for_timeout(250)
            n4 = ed.n()
            ed.send({"t": "setStrings", "tab": 2, "strings": dict(ED10_STR_ZH, editorLabel="程式碼編輯器，B.conf")})
            page.wait_for_timeout(150)
            ed.send({"t": "tabSwitch", "tab": 2}); page.wait_for_timeout(300)
            stored = label(page)
            ed.send({"t": "setStrings", "tab": 2}); page.wait_for_timeout(150)
            bad = [m.get("code") for m in ed.msgs(n4) if m.get("t") == "error"]
            check("c72.strings.stored_tab", stored == "程式碼編輯器，B.conf，4 行" and bad == ["dropped"], stored=stored, errors=bad)
            # label: background open keeps its own name; an edit in an older tab keeps that tab's name
            ed.init(text, lang="plain", read_only=False, strings=dict(ED10_STR_EN, editorLabel="Code editor, A.conf"), tab=1)
            page.wait_for_timeout(200)
            tab_open(ed, 2, text, background=True, strings=dict(ED10_STR_EN, editorLabel="Code editor, B.conf"))
            page.wait_for_timeout(250)
            ed.send({"t": "tabSwitch", "tab": 2}); page.wait_for_timeout(300)
            bg = label(page)
            tab_open(ed, 3, text, strings=dict(ED10_STR_EN, editorLabel="Code editor, C.conf"))
            page.wait_for_timeout(250)
            ed.send({"t": "tabSwitch", "tab": 1}); page.wait_for_timeout(300)
            ed.cmd("gotoLine", {"line": 1, "col": 1}); page.wait_for_timeout(200)
            ed.send({"t": "insert", "text": "\n"}); page.wait_for_timeout(300)
            older = label(page)
            check("c72.label.each_tab_its_own_name", bg == "Code editor, B.conf, 4 lines" and older == "Code editor, A.conf, 5 lines",
                  background_tab=bg, older_tab_after_edit=older)
        seal = ed.seal()
        check(f"c72.clean.{path}", len(errors) == 0 and len(aborted) == 0 and len(seal["console"]) == 0,
              errors=errors[:3], aborted=len(aborted), console=len(seal["console"]))
        ctx.close()


def t_c73(browser):
    """1.2.38 C73-B (fix100 item 2, phone report 1.2.37 N1: 3 of 9 read-only double taps ended caret-only, `sel: from=25
    to=25 via=dbl n=2`). Every caret-only result followed a double tap that had already selected that word: the first tap's
    DOM caret reached CodeMirror after rotap's selection and collapsed it. Rows: REPEATED touch double taps on one word
    (no re-init between them) at band top / centre / bottom, at DPR 2.75 (test phone 393 CSS px) and 2.625 (411 CSS px), each
    keep the word and log one `via=dbl` line with the word's offsets; two single taps inside the word 900 ms and
    1.4 s after the double tap end with a caret inside it (guard expired; C73-T, rev-vc85 NIT-7); edit mode's repeated double taps still select the word. Section `c73`."""
    text = "#!/bin/bash\nx=1\necho $[1+1]  \necho done\n"
    pos = text.index("echo") + 2
    w0, w1 = text.index("echo"), text.index("echo") + 4

    for dpr in (2.75, 2.625):
        for android in (True, False):
            path = ("android_editcontext" if android else "desktop") + ".dpr%s" % dpr
            ctx, page, reqs, aborted, errors = open_page(browser, android=android, dpr=dpr)
            ed, ready = attach(page)
            cdp = ctx.new_cdp_session(page)

            def sel():
                s = ed.rpc({"t": "getSelection", "id": "c73"}, "selection")
                return (s or {}).get("text")

            def band(p):
                return page.evaluate("(() => { const v = %s; const a = v.coordsAtPos(%d, 1), b = v.coordsAtPos(%d, -1);"
                                     " const lb = v.lineBlockAt(%d), t = lb.top + v.documentTop;"
                                     " return [(a.left + b.right) / 2, t, t + lb.height]; })()" % (RO_VIEW, p, p + 1, p))

            def tap(x, y, hold=40):
                cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x, "y": y}]})
                page.wait_for_timeout(hold)
                cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})

            res = {}
            for ro in (True, False):
                for name, f in (("top10", 0.10), ("centre", 0.5), ("bot90", 0.90)):
                    ed.init(text, lang="plain", read_only=ro, strings=ED10_STR_EN)
                    page.wait_for_timeout(300)
                    b = band(pos)
                    x, y = b[0], b[1] + (b[2] - b[1]) * f
                    seq = []
                    for k in range(4):
                        n0 = ed.n()
                        tap(x, y); page.wait_for_timeout(150); tap(x, y)
                        page.wait_for_timeout(900)
                        lg = [m for m in ed.msgs(n0) if m.get("t") == "selLog"]
                        seq.append((sel(), [(m.get("from"), m.get("to"), m.get("via")) for m in lg]))
                    res["%s_%s" % ("ro" if ro else "ed", name)] = seq
            ro_ok = all(s == "echo" and (not lg or lg[-1][:2] == (w0, w1))
                        for k, v in res.items() if k.startswith("ro_") for s, lg in v)
            ro_logs = all(any(t == (w0, w1, "dbl") for t in lg) for k, v in res.items() if k.startswith("ro_") for s, lg in v)
            check(f"c73.dbltap.{path}.ro_repeat_keeps_word_band_top_centre_bottom", ro_ok and ro_logs,
                  **{k: v for k, v in res.items() if k.startswith("ro_")})
            check(f"c73.dbltap.{path}.edit_repeat_selects_word", all(s == "echo" for k, v in res.items()
                                                                       if k.startswith("ed_") for s, lg in v),
                  **{k: [s for s, lg in v] for k, v in res.items() if k.startswith("ed_")})
            # guard expiry (C73-T, rev-vc85 NIT-7): two single taps INSIDE the selected word, both >= 650 ms after the
            # double tap (900 ms, then 500 ms more); the second one gives a caret inside the word (= rev-vc85 probe D).
            # The first single tap is recorded, not judged (desk Chromium keeps the word there in vc84 too, probe A).
            ed.init(text, lang="plain", read_only=True, strings=ED10_STR_EN)
            page.wait_for_timeout(300)
            b = band(pos)
            cx, cy = b[0], (b[1] + b[2]) / 2
            tap(cx, cy); page.wait_for_timeout(150); tap(cx, cy)
            page.wait_for_timeout(900)
            first = sel()
            tap(cx, cy); page.wait_for_timeout(500)
            mid = sel()
            tap(cx, cy); page.wait_for_timeout(700)
            after = sel()
            caret = page.evaluate("(() => { const m = %s.state.selection.main; return [m.from, m.to]; })()" % RO_VIEW)
            check(f"c73.dbltap.{path}.single_tap_after_guard_clears",
                  first == "echo" and after == "" and caret[0] == caret[1] and w0 <= caret[0] <= w1,
                  first=first, mid=mid, after=after, caret=caret)
            seal = ed.seal()
            check(f"c73.clean.{path}", len(errors) == 0 and len(aborted) == 0 and len(seal["console"]) == 0,
                  errors=errors[:3], aborted=len(aborted), console=len(seal["console"]))
            ctx.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT / "build/editor-web"))
    ap.add_argument("--only", default="")
    ap.add_argument("--theme", default="dark", choices=["dark", "light"])
    ap.add_argument("--html", default="", help="test this editor.html instead of the app asset (its .sha256 must sit beside it)")
    ap.add_argument("--perf-rounds", type=int, default=5, help="(w12) interleaved rounds per bundle (median + min reported)")
    ap.add_argument("--perf-base", default="", help="(w12) also time this older editor.html, interleaved, as 'before'")
    args = ap.parse_args()
    global DEFAULT_THEME, HTML_PATH
    DEFAULT_THEME = args.theme
    if args.html:
        HTML_PATH = pathlib.Path(args.html).resolve()
    out_dir = pathlib.Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    only = set(filter(None, args.only.split(",")))
    t_start = time.time()
    with sync_playwright() as p:
        browser = p.chromium.launch(args=["--no-sandbox"])
        info = {"chromium": browser.version, "functional_theme": DEFAULT_THEME, "html_bytes": HTML_PATH.stat().st_size,
                "html_sha256": hashlib.sha256(HTML_PATH.read_bytes()).hexdigest()}
        print("chromium", browser.version, "editor.html", info["html_bytes"], "B sha256", info["html_sha256"], flush=True)
        if not only or "seal" in only:
            t_seal(browser)
        if not only or "bridge" in only:
            t_bridge(browser)
        if not only or "edit" in only:
            t_readonly_search_goto_undo(browser)
        if not only or "fix20" in only:
            t_fix20(browser)
        if not only or "ime" in only:
            t_ime(browser, android=False)
            info["android_editcontext_in_use"] = t_ime(browser, android=True)
        if not only or "roguard" in only:
            t_roguard(browser, android=True)
            t_roguard(browser, android=False)
        if not only or "imefit" in only:
            t_imefit(browser, android=True)
            t_imefit(browser, android=False)
        if not only or "keep" in only:
            t_keep(browser)
        if not only or "tabs" in only:
            t_tabs(browser)
        if not only or "held" in only:
            t_held(browser)
        if not only or "p02w" in only:
            t_p02w(browser)
        if not only or "ed10held" in only:
            t_ed10_held(browser)
        if not only or "a11y" in only:
            t_ed10_a11y(browser)
        if not only or "c71" in only:  # 1.2.36 C71-B (editor a11y + selection)
            t_c71_a11y_sel(browser)
        if not only or "c72" in only:  # 1.2.37 C72-B (read-only touch double tap, sel log, in-place words)
            t_c72(browser)
        if not only or "c73" in only:  # 1.2.38 C73-B (read-only repeated double tap keeps the word, fix100 item 2)
            t_c73(browser)
        if not only or "n13" in only:
            t_ed10_goto(browser)
        if not only or "comment" in only:  # 1.2.19 C53-B (scope h)
            t_comment(browser)
        if not only or "duplicate" in only:  # 1.2.20 C54-B (scope i)
            t_duplicate(browser)
        if not only or "trim" in only:  # 1.2.22 C56-B (scope f)
            t_trim(browser)
        if not only or "trim86" in only:  # 1.2.23 C57-B (fix86)
            t_trim86(browser)
        if not only or "trim87" in only:  # 1.2.24 C59-B (fix87)
            t_trim87(browser)
        if not only or "dellines" in only:  # 1.2.23 C57-B (scope i)
            t_dellines(browser)
        if not only or "changes" in only:
            t_ed10_changes(browser)
        if not only or "perf" in only:
            t_perf(browser)
        if not only or "r4d3" in only:
            t_r4d3(browser)
        if not only or "big" in only:
            t_big(browser)
        if not only or "invis" in only:
            t_invisible(browser, out_dir)
        if not only or "hang" in only:
            t_hang(browser, out_dir)
        if not only or "hangperf" in only:
            t_hang_perf(browser, out_dir, args.perf_base or None, rounds=max(1, args.perf_rounds))
        if not only or "contrast" in only:
            info["contrast"] = t_contrast(browser, out_dir)[0]
        if not only or "screens" in only:
            t_screens(browser, out_dir)
        browser.close()
    info["seconds"] = round(time.time() - t_start, 1)
    passed = sum(1 for r in RESULTS if r["pass"])
    info["passed"], info["failed"] = passed, len(RESULTS) - passed
    stem = "editor_test_results" + ("" if not only else "-" + "-".join(sorted(only))) + ("" if DEFAULT_THEME == "dark" else "-" + DEFAULT_THEME)
    (out_dir / (stem + ".json")).write_text(
        json.dumps({"info": info, "results": RESULTS}, indent=1, ensure_ascii=False) + "\n")
    print(f"SUMMARY {passed}/{len(RESULTS)} passed in {info['seconds']} s", flush=True)
    return 0 if passed == len(RESULTS) else 1


if __name__ == "__main__":
    sys.exit(main())
