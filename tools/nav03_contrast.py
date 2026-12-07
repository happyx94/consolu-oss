#!/usr/bin/env python3
"""Consolu 0.3 (lane nav03): contrast of the workspace bottom bar in the LIGHT workspace (terminal theme Light), which
tools/ui_contrast.py doesn't model (it loads no term_light_* tokens). The Files-screen bar (both app themes) and the dark
workspace bar are gated in ui_contrast.py via nav03.md in $CONSOLU_EXTRA_PAIRS_DIR (prefix "nav: ").

Light workspace = WorkspaceBar.workspacePalette(ctx, dark=false): bg term_light_ws_bg, labels term_light_fg (on) /
term_light_muted (off), pill cl_accent_soft + icon cl_accent_text with the DAY values (the screen forces the day there,
WorkspaceActivity.forceDay), pressed = Ui.ripple(neutral) = day cl_ripple_neutral.
    python3 tools/nav03_contrast.py          -> one line per pair, exit 1 on any failure
"""
import pathlib, sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ui_contrast as uc  # noqa: E402  (module import only defines tables; run() is not called)

RES = uc.RES
day = uc.load(RES / "values/colors.xml")
day.update(uc.load(RES / "values/term_colors.xml"))

PAIRS = [
    ("light ws bar active icon accent_text on ws_bg+accent_soft", "cl_accent_text", ["term_light_ws_bg", "cl_accent_soft"], "ui"),
    ("light ws bar active icon, pressed (ripple under the pill)", "cl_accent_text", ["term_light_ws_bg", "cl_ripple_neutral", "cl_accent_soft"], "ui"),
    ("light ws bar active label fg on ws_bg", "term_light_fg", ["term_light_ws_bg"], "text"),
    ("light ws bar inactive label muted on ws_bg", "term_light_muted", ["term_light_ws_bg"], "text"),
    ("light ws bar inactive icon muted on ws_bg", "term_light_muted", ["term_light_ws_bg"], "ui"),
    ("light ws bar inactive label muted, pressed (+ripple_neutral)", "term_light_muted", ["term_light_ws_bg", "cl_ripple_neutral"], "text"),
    ("light ws bar active label fg, pressed (+ripple_neutral)", "term_light_fg", ["term_light_ws_bg", "cl_ripple_neutral"], "text"),
    ("light ws bar top hairline line vs ws_bg (decorative)", "term_light_line", ["term_light_ws_bg"], "ui-info"),
]


def main():
    fails = 0
    for where, fg, stack, kind in PAIRS:
        c = day[stack[0]]
        if c[0] != 255:
            raise SystemExit(f"base {stack[0]} must be opaque")
        for t in stack[1:]:
            c = uc.blend(day[t], c)
        f = day[fg]
        if f[0] != 255:
            f = uc.blend(f, c)
        r = uc.ratio(f, c)
        ok = r >= uc.NEED[kind]
        fails += 0 if ok else 1
        print(f'{"ok  " if ok else "FAIL"} lightws {r:6.2f} (>= {uc.NEED[kind]}) {kind:7} {where}')
    print(f"NAV03 LIGHT-WS CONTRAST: {len(PAIRS)} pairs, {fails} failing")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
