// Held Android keys (C12, 0.5 vc32; found by editor_test h.android_editcontext.enter_autoindent under load).
//
// On Chrome for Android, CodeMirror holds an Enter or Backspace keydown until the next animation frame
// (DOMObserver.delayAndroidKey) and then runs it. Any view.dispatch() that lands in between clears the held key
// (EditorView.update → clearDelayedAndroidKey) and only replays a DOM change; with EditContext there is none, so the key
// is lost: the user's Enter does nothing. The page's own timer-driven dispatches (change marks 150 ms after an edit, the
// Go to line band, re-centring, keeping the caret above the keyboard) could hit that one-frame window, so they go through
// whenKeyFree(): run now when no key is held, else on a later frame once CodeMirror has run it (its frame callback was
// requested first, at keydown, so it runs before ours).
//
// `observer.delayedAndroidKey` is CodeMirror-internal; the version is pinned by editor-src/package-lock.json and the
// editor test checks the behaviour (section `held`). If the field ever disappears this falls back to running at once,
// which is exactly the 0.4 behaviour.
export function keyHeld(v) {
  return !!(v && v.observer && v.observer.delayedAndroidKey);
}

// Run fn(v) now, or (while v holds an Android key) on a later frame; never on a destroyed view. At most 10 frames, then
// it runs anyway (a key held that long is not a user's key press).
export function whenKeyFree(v, fn, tries = 10) {
  if (!v || v.destroyed) return;
  if (!keyHeld(v) || tries <= 0) { fn(v); return; }
  v.win.requestAnimationFrame(() => whenKeyFree(v, fn, tries - 1));
}

// CodeMirror's own refreshes clear a held key the same way: view.update([]) with no transactions, run from its timers
// (the focus-change notice 10 ms after the editor takes focus; the composition clean-up 50 ms after compositionend).
// Measured: the flaky h.android_editcontext.enter_autoindent yaml case (focus, then Enter at once) lost its Enter to
// exactly one update([]) from a timer while the key was held. A refresh carries no change, so on this view it waits
// until the held key has run (same frame budget as whenKeyFree). Updates WITH transactions pass straight through:
// CodeMirror relies on them (an IME's own text for the same key) to drop the held key, so the newline isn't doubled.
export function holdRefreshes(v) {
  if (!v || v.__c12HoldRefreshes || typeof v.update !== "function") return;
  const orig = v.update;
  v.__c12HoldRefreshes = true;
  v.update = function (trs) {
    if ((!trs || trs.length === 0) && keyHeld(this)) {
      whenKeyFree(this, w => orig.call(w, []));
      return;
    }
    return orig.call(this, trs);
  };
}

// C17 (vc38, P02-W): on the test phone with Sogou, an Enter tapped ON a word was lost (0/3 on vc37; the line-end Enter
// worked). Device log: the IME finishes the word, commits the newline (Chromium turns it into an Enter keydown, held
// by CodeMirror for one frame as above), then at once re-composes the word. Each composition change fires the
// EditContext's textformatupdate, which CodeMirror answers with view.dispatch({effects}) (its underline decorations);
// that update clears the held Enter, and with EditContext there is no DOM change to replay, so the newline never
// came. An update that changes neither the document nor the selection hasn't done the Enter's work, so on this view
// the held Enter stays held through it: re-armed (same key object, so CodeMirror's own `force` choice is kept) for
// the next frame, where CodeMirror runs it as usual. Only an Enter (keyCode 13), only on the EditContext path, only
// when CodeMirror found no DOM change either (it replays the key itself then); an update that inserts the IME's own
// "\n" changes the document, so that Enter is dropped as before and the newline is never doubled.
// Gate: editor test section `p02w` (replays the device's event order at the middle and the end of a word).
// ed10 (1.0, review-sec-vc38 NITs 1/2/4): at most KEEP_REARMS re-arms per key object (the same budget as whenKeyFree;
// after that the vc37 behaviour: the update clears the key), a reconfigure (read-only, theme, wrap, font, phrases) passes
// straight through (it never re-arms, so an Enter held across setReadOnly(false) stays dropped), and every CodeMirror
// internal this needs is checked with typeof first, so a renamed one falls back to stock behaviour instead of throwing.
// NIT 3 (re-compose, then the IME's own "\n" as TEXT more than a frame later = 2 newlines) is deliberately NOT
// de-duplicated here: see the design notes (test p02w.recompose_late_imetext, INFO).
export const KEEP_REARMS = 10;
export function keepHeldEnter(v) {
  if (!v || v.__c17KeepEnter || typeof v.update !== "function") return;
  const inner = v.update;
  v.__c17KeepEnter = true;
  v.update = function (trs) {
    const obs = this.observer, k = obs && obs.delayedAndroidKey;
    if (!k || k.keyCode !== 13 || !obs.editContext || !trs || trs.length === 0 ||
        typeof obs.delayAndroidKey !== "function" || typeof obs.readChange !== "function" ||
        trs.some(tr => tr.docChanged || tr.selection || tr.reconfigured)) return inner.call(this, trs);
    const doc = this.state.doc, sel = this.state.selection;
    let read = false, change = null;
    const own = Object.prototype.hasOwnProperty.call(obs, "readChange"), origRead = obs.readChange;
    obs.readChange = function () { read = true; change = origRead.call(this); return change; };
    let r;
    try { r = inner.call(this, trs); }
    finally { if (own) obs.readChange = origRead; else delete obs.readChange; }
    if (read && !change && !obs.delayedAndroidKey && !this.destroyed &&
        this.state.doc.eq(doc) && this.state.selection.eq(sel)) {
      if ((k.__ed10Rearms = (k.__ed10Rearms || 0) + 1) > KEEP_REARMS) return r; // NIT 1: capped, then dropped as stock
      obs.delayAndroidKey(k.key, k.keyCode);
      obs.delayedAndroidKey = k;
    }
    return r;
  };
}
