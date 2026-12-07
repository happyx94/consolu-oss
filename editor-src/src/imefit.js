// Keep the caret above the soft keyboard (RC16-E01, lane roguard03).
//
// EditorActivity is adjustResize and pads the editor column by the IME inset, so opening the keyboard makes the WebView,
// and with it CodeMirror's scroller, shorter. CodeMirror keeps the top of the view where it was, so a caret tapped on a
// line low on the screen (keyboard down) ends up behind the keyboard until a key is typed (typing scrolls on its own).
//
// Rule: when a geometry update shows the scroller's visible height SHRANK, the editor has focus, and the caret was on
// screen just before the shrink, scroll the caret into view (nearest edge, about one line of margin). Nothing happens
// when the height grows, when focus is elsewhere (the native find bar lives outside the page), or when the caret was
// already off screen before the shrink: a user who scrolled away with the keyboard up is never snapped back, even if the
// keyboard then changes height (suggestion strip, emoji panel). The scroll is an effects-only transaction (no document
// change), so it runs the same in read-only mode and the read-only guard never sees it.
import { ViewPlugin, EditorView } from "@codemirror/view";
import { whenKeyFree } from "./heldkey.js";

export const caretAboveKeyboard = ViewPlugin.fromClass(class {
  constructor(view) {
    this.view = view;
    // no layout reads here (the view is mounting): the first geometry update records the real height (a growth from 0)
    this.h = 0;
    this.top = 0;
    this.timer = -1;
    // scroll events land before CodeMirror's measure frame, so this is the offset the user last saw
    this.onScroll = () => { this.top = view.scrollDOM.scrollTop; };
    view.scrollDOM.addEventListener("scroll", this.onScroll, { passive: true });
  }

  update(u) {
    if (!u.geometryChanged) return;
    const h = this.view.scrollDOM.clientHeight, prevH = this.h, prevTop = this.top;
    this.h = h;
    if (!(h < prevH - 1) || !this.view.hasFocus) return;
    // layout reads belong in the measure phase; the scroll itself goes out as a transaction from the next task
    this.view.requestMeasure({
      key: this,
      read: v => {
        const sd = v.scrollDOM, box = sd.getBoundingClientRect(), st = sd.scrollTop, sel = v.state.selection.main;
        let top, bottom;
        const c = v.coordsAtPos(sel.head, sel.assoc || 1);
        if (c) { top = c.top - box.top + st; bottom = c.bottom - box.top + st; } else {
          const b = v.lineBlockAt(sel.head), off = v.documentTop - box.top + st;
          top = b.top + off; bottom = b.bottom + off;
        }
        const wasVisible = bottom > prevTop + 1 && top < prevTop + prevH - 1; // the caret was on screen before the shrink
        const fits = top >= st - 1 && bottom <= st + sd.clientHeight + 1; // ... and is it still?
        return wasVisible && !fits;
      },
      write: (go, v) => { if (go) this.scroll(v); },
    });
  }

  scroll(v) {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = -1;
      if (!v.hasFocus) return;
      // C12 (vc32): not while an Android Enter/Backspace is held (heldkey.js); the held key's own edit scrolls the caret
      whenKeyFree(v, w => {
        if (!w.hasFocus) return;
        w.dispatch({
          effects: EditorView.scrollIntoView(w.state.selection.main.head, { y: "nearest", yMargin: Math.round(w.defaultLineHeight) }),
        });
      });
    }, 0);
  }

  destroy() {
    clearTimeout(this.timer);
    this.view.scrollDOM.removeEventListener("scroll", this.onScroll);
  }
});
