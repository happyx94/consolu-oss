# third_party/termux — Termux terminal engine, vendored for Consolu (Lu Labs)

- Upstream: https://github.com/termux/termux-app, release **v0.118.3**, commit `5b657c6adf4304e5198951ce815fe0205dcac29c`;
  tarball `termux-app-v0.118.3.tar.gz` (871314 B, sha256 `5511ed1b9470be051181173d7571b6b66faea56c79a5fe7e2fc613cc432dd394`).
- Modules: `terminal-emulator` (package `com.termux.terminal`, main + upstream tests) and `terminal-view` (package `com.termux.view`).
  No other Termux code (the GPLv3 app/termux-shared) is included.
- License: Apache-2.0 (exception stated in upstream root LICENSE.md, copied as `UPSTREAM_LICENSE.md`); full text `LICENSE`;
  attribution `NOTICE`. Every changed file carries a `MODIFIED BY LU LABS` note; new files say `ADDED BY LU LABS`.
- Built by `tools/term_build.sh` (javac -source/-target 8 against android.jar → `build-term/termux.jar`); tested by
  `tools/term_test.sh` (all upstream emulator tests + Consolu tests, plain JVM).

## Removed from upstream
- `build.gradle`, `proguard-rules.pro`, `consumer-rules.pro`, `AndroidManifest.xml` (no Gradle in Consolu).
- `terminal-emulator/src/main/jni/` (libtermux.so: forkpty/exec of a local shell) and `JNI.java` — Consolu has no local
  processes; sessions are fed by an SSH channel through `com.lulabs.consolu.term.TerminalTransport`.
- `terminal-view/src/main/res/` (handle drawables + strings) — replaced in code (no R class in the engine jar).
- `androidx.annotation.*` imports (Consolu ships no AndroidX).

## Modified
- `TerminalSession` — rewritten as a stream-backed session: reader thread → ByteQueue(256 KiB) → main-thread batches
  (≤64 KiB) → emulator; writer thread + unbounded queue (UI never blocks); `updateSize` → `TerminalTransport.resize`;
  exit reasons via `com.lulabs.consolu.term.TerminalExit` (EXITED / DISCONNECTED / CLOSED / ERROR); OSC 7 cwd; injectable
  main-thread `Executor` for tests. Public methods used by `TerminalView` kept.
- `TerminalEmulator` — OSC 7 (working directory) parsed and reported; OSC 52 uses `java.util.Base64`; `Locale.US` in
  `String.format` for SGR mouse/DCS replies; fix for the ITU T.416 truecolor form `ESC[38:2::R:G:Bm`.
  0.4 F-1: EL (`CSI K`) and ED (`CSI J`) clear the soft-wrap flag of every row whose last cell they erase (readline's
  Ctrl-U on a wrapped input line left the flag set, joining the old row with the next prompt in logical-line reads).
  0.4 F-3: a wide character wrapping from a last cell it never wrote marks that row's padding cell.
  0.5 (term05) W-1: DCH (`CSI P`) clears the soft-wrap flag of the row it shortens (readline re-wraps a continuing row
  by printing through the margin), so a deleted-from row no longer joins the next prompt. F-3z: a wide character that
  wraps after zsh's inverse-space pad in the last cell marks that cell as padding too. `isAboutToAutoWrap()` getter: the
  cursor is logically past the last column (a command typed exactly to the edge).
- `TerminalBuffer` — 0.4 F-3: `getLineWidePad` / `setLineWidePad`. 0.5 (term05): `getSelectedText` (copy and the
  accessibility transcript) drops a wrapped row's padding cell instead of reading it as a space (F-3); `resize` reflow
  skips the old padding cell and marks a new one where a wide character wraps (W-3).
- `TerminalRow` — 0.4 F-1: `clear()` also resets the soft-wrap flag, so rows recycled after the scrollback fills start
  unwrapped. 0.4 F-3: `mWidePad` marks a row whose last cell is padding because a wide character wrapped to the next
  row (set by `TerminalEmulator`, read via `TerminalBuffer.getLineWidePad`, cleared when the cell is written).
- `TerminalOutput`, `TerminalSessionClient` — `onWorkingDirectoryChanged` default hooks.
- `TerminalColors` — bit operations instead of `android.graphics.Color` (JVM-testable).
- `Logger` — no `android.util.Log` fallback; messages without a client are dropped (terminal text may contain secrets).
- `TerminalView` — selection labels/actions/handle colour set by the host, typefaces (regular/bold/italic), cell metrics,
  scroll helpers, background while the session starts; fix9-bind (RC7-E02): `setInputBlocked` — a host input gate that
  keeps keys, IME text, middle-click paste, mouse / wheel reports, fling scrolls and autofill from the attached session
  and stops exposing its transcript as the accessibility text (system keys pass).
- `TerminalRenderer` — optional real bold/italic typefaces; single glyphs narrower than their cells (e.g. CJK from a
  fallback font) are centred rather than stretched.
- `textselection/TextSelectionCursorController`, `TextSelectionHandleView` — labels from the view; handles drawn by the new
  `SelectionHandleDrawable` (same 48×24 dp geometry and hotspots as upstream).
