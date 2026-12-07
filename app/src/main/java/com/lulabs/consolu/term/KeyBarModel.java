package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Lu Labs (Consolu, lane ux-fix M2): the key bar's layout maths, pure Java (no android.* at runtime) so the JVM tests
 * can prove key sizes at 360 / 393 / 600 dp, the compact D-pad mapping and the saved-layout migration.
 * <p>
 * A layout is a list of key ids (TermKeyBar's vocabulary: esc tab ctrl alt home end pgup pgdn del ins kbd f1..f12,
 * {@code arrows}, or a short literal such as "|"). {@link #plan} turns it into rows of cells for a bar of a given
 * width:
 * <ul>
 *   <li>Every key is at least {@link #MIN_VISUAL_DP} wide; with the {@link #GAP_DP} gap and the nearest-key hit test
 *       that makes every touch target at least {@link #MIN_TOUCH_DP} wide.</li>
 *   <li>Rows = the fewest (1..{@link #MAX_ROWS}) that keep that minimum. Portrait phones get two rows.</li>
 *   <li>With two or more rows the arrows form an inverted T (← ↓ → on the last row, ↑ above ↓), anchored right, or left
 *       when {@code arrows} sits in the first half of the list; the other keys fill the free cells row by row in list
 *       order.</li>
 *   <li>Compact mode turns the four arrows into one D-pad key (at least {@link #DPAD_MIN_DP} wide) so the bar fits one
 *       row; a key set too wide for one row still wraps rather than shrinking keys below the minimum.</li>
 * </ul>
 */
public final class KeyBarModel {

    private KeyBarModel() {
    }

    public static final String ARROWS = "arrows";

    /**
     * Long-press / swipe-up alternate of a literal key, or null (pure, so the JVM suite checks it). RC3-03: {@code ~} gives
     * {@code `} (backtick: shell command substitution, Markdown code), not {@code -}, which has its own key on the bar.
     */
    public static String alternateFor(String t) {
        if (t == null) return null;
        switch (t) {
            case "|":
                return "&";
            case "/":
                return "\\";
            case "~":
                return "`";
            case "-":
                return "_";
            default:
                return null;
        }
    }

    /** Portrait phone default: row 1 {@code esc / - | ↑ ~}, row 2 {@code tab ctrl alt ← ↓ →} (Termux-style). */
    public static final String LAYOUT_PHONE = "esc / - | ~ tab ctrl alt arrows";
    /** Compact one-row default (arrows = one D-pad key). */
    public static final String LAYOUT_COMPACT = "esc tab ctrl alt | / arrows";
    /** Landscape / tablet sets, widest first. */
    public static final String LAYOUT_WIDE = "esc tab ctrl alt - / | ~ home end pgup pgdn arrows kbd";
    public static final String LAYOUT_LAND = "esc tab ctrl alt - / | ~ home end arrows";
    public static final String LAYOUT_LAND_SMALL = "esc tab ctrl alt - / | ~ arrows";

    /** What the 0.1 editor seeded and saved before ux-fix: treated as "Automatic" (migrates to the new default). */
    public static final List<String> OLD_DEFAULT_V1 = Collections.unmodifiableList(Arrays.asList("esc", "tab", "ctrl", "alt", "|", "/", "~", ARROWS));

    // ------------------------------------------------------------------ metrics (dp)
    public static final float MIN_VISUAL_DP = 44f;
    public static final float MIN_TOUCH_DP = 48f;
    public static final float DPAD_MIN_DP = 56f;
    /** D-pad width relative to a normal key when there is room. */
    public static final float DPAD_WEIGHT = 1.25f;
    public static final float GAP_DP = 4f;
    public static final float PAD_SIDE_DP = 6f;
    public static final float PAD_TOP_DP = 4f;
    public static final float PAD_BOTTOM_DP = 6f;
    /** Key height including its 2 dp bottom edge. */
    public static final float KEY_H_DP = 42f;
    public static final float ROW_GAP_DP = 4f;
    public static final int MAX_ROWS = 4;
    /** Auto mode switches to the wide sets from this bar width. */
    public static final float WIDE_FROM_DP = 560f;

    // ------------------------------------------------------------------ cells
    public static final int K_KEY = 0, K_LEFT = 1, K_UP = 2, K_DOWN = 3, K_RIGHT = 4, K_DPAD = 5;
    public static final int DIR_LEFT = 0, DIR_UP = 1, DIR_DOWN = 2, DIR_RIGHT = 3;

    public static final class Cell {
        /** The key id ("esc", "|", ...); "arrows" for arrow / D-pad cells. */
        public final String id;
        public final int kind;
        public final int row;
        /** Left edge and width in dp, measured from the bar's left edge. */
        public final float x, w;

        Cell(String id, int kind, int row, float x, float w) {
            this.id = id;
            this.kind = kind;
            this.row = row;
            this.x = x;
            this.w = w;
        }

        public float top() {
            return PAD_TOP_DP + row * (KEY_H_DP + ROW_GAP_DP);
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "%s@r%d[%.1f+%.1f]", kind == K_KEY ? id : KIND_NAMES[kind], row, x, w);
        }
    }

    static final String[] KIND_NAMES = {"key", "←", "↑", "↓", "→", "dpad"};

    public static final class Plan {
        public final float widthDp;
        public final int rows;
        public final boolean compact;
        /** True when every key meets the minimum (false only for absurdly long custom sets on narrow screens). */
        public final boolean fits;
        public final List<Cell> cells;

        Plan(float widthDp, int rows, boolean compact, boolean fits, List<Cell> cells) {
            this.widthDp = widthDp;
            this.rows = rows;
            this.compact = compact;
            this.fits = fits;
            this.cells = Collections.unmodifiableList(cells);
        }

        public float heightDp() {
            return heightForRows(rows);
        }

        public float minVisualDp() {
            float m = Float.MAX_VALUE;
            for (Cell c : cells) m = Math.min(m, c.w);
            return cells.isEmpty() ? 0 : m;
        }

        /** Narrowest touch target: a key's touch area runs to the middle of each gap (or the bar edge). */
        public float minTouchDp() {
            float m = Float.MAX_VALUE;
            for (Cell c : cells) m = Math.min(m, touchWidth(c));
            return cells.isEmpty() ? 0 : m;
        }

        public float touchWidth(Cell c) {
            float l = c.x - GAP_DP / 2f, r = c.x + c.w + GAP_DP / 2f;
            if (c.x <= PAD_SIDE_DP + 0.01f) l = 0;
            if (c.x + c.w >= widthDp - PAD_SIDE_DP - 0.01f) r = widthDp;
            return r - l;
        }

        public List<Cell> row(int r) {
            List<Cell> out = new ArrayList<>();
            for (Cell c : cells) if (c.row == r) out.add(c);
            return out;
        }

        /** Human-readable rows for logs: "esc / - | ↑ ~ / tab ctrl alt ← ↓ →". */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            for (int r = 0; r < rows; r++) {
                if (r > 0) sb.append(" / ");
                boolean first = true;
                for (Cell c : row(r)) {
                    if (!first) sb.append(' ');
                    first = false;
                    sb.append(c.kind == K_KEY ? c.id : KIND_NAMES[c.kind]);
                }
            }
            return sb.toString();
        }
    }

    public static float heightForRows(int rows) {
        int r = Math.max(1, rows);
        return PAD_TOP_DP + r * KEY_H_DP + (r - 1) * ROW_GAP_DP + PAD_BOTTOM_DP;
    }

    // ------------------------------------------------------------------ tokens / migration

    public static List<String> tokens(String spec) {
        List<String> out = new ArrayList<>();
        if (spec == null) return out;
        for (String t : spec.trim().split("\\s+")) if (!t.isEmpty()) out.add(t);
        return out;
    }

    public static String join(List<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String s : ids) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }

    static final List<String> NAMED = Arrays.asList("esc", "tab", "ctrl", "alt", "home", "end", "pgup", "pgdn", "del", "ins", "kbd", ARROWS, "snip");

    /**
     * 0.4 (net04, ui04-power R1): app-action keys — they don't type anything; the bar hands their id to
     * {@code TermKeyBar.Listener.onAppAction} and TerminalScreen routes it to its Host ("snip" → onSnippetsRequested).
     */
    public static final String SNIP = "snip";
    static final List<String> APP_ACTIONS = Collections.singletonList(SNIP);

    /** True for an app-action id ({@link #SNIP}). */
    public static boolean isAppAction(String id) {
        return id != null && APP_ACTIONS.contains(id);
    }

    /** True for ids the key bar understands (named keys, f1..f12, arrows, or a 1–2 character literal). */
    public static boolean isKnown(String id) {
        if (id == null || id.isEmpty()) return false;
        if (NAMED.contains(id)) return true;
        if (id.length() >= 2 && id.length() <= 3 && id.charAt(0) == 'f') {
            try {
                int n = Integer.parseInt(id.substring(1));
                return n >= 1 && n <= 12;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (id.length() > 2) return false;
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) return false;
        }
        return true;
    }

    /**
     * A saved layout (Settings.keyBarLayout, oldest builds included) → the ids to use, or {@code null} for Automatic.
     * Non-destructive: callers never write the result back. Blank and duplicate ids are dropped, unknown ids longer
     * than two characters are dropped (they would type literally), and the 0.1 editor's seeded default
     * ({@link #OLD_DEFAULT_V1}) means Automatic, so it picks up the new two-row default.
     */
    public static List<String> migrate(List<String> saved) {
        if (saved == null) return null;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String s : saved) {
            if (s == null) continue;
            String t = s.trim();
            if (t.isEmpty() || !isKnown(t)) continue;
            seen.add(t);
        }
        List<String> out = new ArrayList<>(seen);
        if (out.isEmpty() || out.equals(OLD_DEFAULT_V1)) return null;
        return out;
    }

    /** {@link #migrate} for a space-separated spec string ({@code null} / blank = Automatic). */
    public static List<String> migrateSpec(String spec) {
        if (spec == null || spec.trim().isEmpty()) return null;
        return migrate(tokens(spec));
    }

    // ------------------------------------------------------------------ automatic layout

    /** The key set Automatic mode uses for a bar {@code widthDp} wide. */
    public static String autoSpec(float widthDp, boolean landscape, boolean compact) {
        if (widthDp < WIDE_FROM_DP) return compact ? LAYOUT_COMPACT : LAYOUT_PHONE;
        if (landscape || compact) {
            for (String s : new String[]{LAYOUT_WIDE, LAYOUT_LAND, LAYOUT_LAND_SMALL}) {
                if (fitsOneRow(tokens(s), widthDp, compact)) return s;
            }
            return compact ? LAYOUT_COMPACT : LAYOUT_LAND_SMALL;
        }
        return LAYOUT_WIDE;
    }

    public static boolean fitsOneRow(List<String> ids, float widthDp, boolean compact) {
        Plan p = plan(ids, widthDp, compact, 1);
        return p.fits;
    }

    // ------------------------------------------------------------------ planning

    public static Plan plan(List<String> ids, float widthDp, boolean compact) {
        Plan last = null;
        for (int r = 1; r <= MAX_ROWS; r++) {
            Plan p = plan(ids, widthDp, compact, r);
            if (p.fits) return p;
            last = p;
        }
        return last;
    }

    /** Layout with exactly {@code rows} rows (fewer when there aren't enough keys to fill them). */
    static Plan plan(List<String> ids, float widthDp, boolean compact, int rows) {
        List<String> keys = new ArrayList<>();
        int arrowsAt = -1;
        int n = 0;
        for (String id : ids) {
            if (ARROWS.equals(id)) {
                if (arrowsAt < 0) arrowsAt = n;
            } else {
                keys.add(id);
            }
            n++;
        }
        boolean hasArrows = arrowsAt >= 0;
        float avail = widthDp - 2 * PAD_SIDE_DP;
        List<Cell> cells = new ArrayList<>();

        if (rows <= 1 || (keys.size() + (hasArrows ? (compact ? 1 : 4) : 0)) <= 1) {
            // ---- one row, list order.
            int items = keys.size() + (hasArrows ? (compact ? 1 : 4) : 0);
            if (items == 0) return new Plan(widthDp, 1, compact, true, cells);
            float space = avail - (items - 1) * GAP_DP;
            float unit, dpad = 0;
            if (hasArrows && compact) {
                unit = space / (keys.size() + DPAD_WEIGHT);
                dpad = unit * DPAD_WEIGHT;
                if (dpad < DPAD_MIN_DP) {
                    dpad = Math.min(DPAD_MIN_DP, space);
                    unit = keys.size() > 0 ? (space - dpad) / keys.size() : 0;
                }
            } else {
                unit = space / items;
            }
            float x = PAD_SIDE_DP;
            int ki = 0;
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                if (ARROWS.equals(id)) {
                    if (i != idIndex(ids, ARROWS)) continue; // a duplicate "arrows" counts once
                    if (compact) {
                        cells.add(new Cell(ARROWS, K_DPAD, 0, x, dpad));
                        x += dpad + GAP_DP;
                    } else {
                        int[] order = {K_LEFT, K_UP, K_DOWN, K_RIGHT};
                        for (int k : order) {
                            cells.add(new Cell(ARROWS, k, 0, x, unit));
                            x += unit + GAP_DP;
                        }
                    }
                } else {
                    cells.add(new Cell(keys.get(ki++), K_KEY, 0, x, unit));
                    x += unit + GAP_DP;
                }
            }
            boolean keysOk = unit >= MIN_VISUAL_DP - 0.001f;
            boolean fits;
            if (hasArrows && compact) fits = (keys.isEmpty() || keysOk) && dpad >= DPAD_MIN_DP - 0.001f;
            else fits = keysOk;
            return new Plan(widthDp, 1, compact, fits, cells);
        }

        // ---- grid of `rows` rows.
        boolean tee = hasArrows && !compact;
        int dpadSpan = 0;
        int cols;
        float colW;
        if (tee) {
            cols = Math.max(3, ceilDiv(keys.size() + 4, rows));
            colW = colWidth(avail, cols);
        } else if (hasArrows) {
            cols = Math.max(1, ceilDiv(keys.size() + 1, rows));
            colW = colWidth(avail, cols);
            dpadSpan = colW >= DPAD_MIN_DP ? 1 : 2;
            if (dpadSpan == 2) {
                cols = Math.max(2, ceilDiv(keys.size() + 2, rows));
                colW = colWidth(avail, cols);
            }
        } else {
            cols = Math.max(1, ceilDiv(keys.size(), rows));
            colW = colWidth(avail, cols);
        }
        int usedRows = rows;
        // Arrows early in the list → the T sits at the left edge; otherwise (the default) at the right.
        boolean anchorLeft = hasArrows && arrowsAt < (ids.size() - 1) / 2.0;
        // Occupancy grid: null = free, "" = taken by arrows / D-pad.
        String[][] grid;
        int[][] kind;
        boolean dropped;
        int widened = 0;
        while (true) {
            grid = new String[rows][cols];
            kind = new int[rows][cols];
            dropped = false;
            if (tee) {
                int last = rows - 1;
                int c0 = anchorLeft ? 0 : cols - 3;
                grid[last][c0] = "";
                kind[last][c0] = K_LEFT;
                grid[last][c0 + 1] = "";
                kind[last][c0 + 1] = K_DOWN;
                grid[last][c0 + 2] = "";
                kind[last][c0 + 2] = K_RIGHT;
                grid[last - 1][c0 + 1] = "";
                kind[last - 1][c0 + 1] = K_UP;
            }
            // Fill keys (and the D-pad at its list position) row-major.
            int r = 0, c = 0;
            int ki = 0;
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                boolean isArrows = ARROWS.equals(id);
                if (isArrows && (tee || i != idIndex(ids, ARROWS))) continue;
                int span = isArrows ? dpadSpan : 1;
                // next free run of `span` cells
                while (r < rows) {
                    if (c + span <= cols && free(grid[r], c, span)) break;
                    c++;
                    if (c >= cols) {
                        c = 0;
                        r++;
                    }
                }
                if (r >= rows) {
                    dropped = true; // out of cells (see below): never silently lose a key
                    break;
                }
                for (int s = 0; s < span; s++) {
                    grid[r][c + s] = isArrows ? "" : id;
                    kind[r][c + s] = isArrows ? (s == 0 ? K_DPAD : -1) : K_KEY;
                }
                if (!isArrows) ki++;
                c += span;
                if (c >= cols) {
                    c = 0;
                    r++;
                }
            }
            // NIT-D12 (security delta review): a 2-wide D-pad that doesn't fit at the end of a row skips that cell, so the
            // last key could run out of cells while the plan still said it fits. Count the skipped cell: widen the grid by
            // one column and lay it out again; the column-width check below then decides `fits` (too narrow → plan()
            // tries one more row). One skipped cell at most, so one extra column always holds every key.
            if (!dropped || widened >= 2) break;
            widened++;
            cols++;
            colW = colWidth(avail, cols);
        }
        // Rows actually used (a short set may not need them all).
        int lastUsed = 0;
        for (int rr = 0; rr < rows; rr++) {
            for (int cc = 0; cc < cols; cc++) if (grid[rr][cc] != null) lastUsed = rr;
        }
        usedRows = lastUsed + 1;
        boolean fits = !dropped && colW >= MIN_VISUAL_DP - 0.001f;
        for (int rr = 0; rr < usedRows; rr++) {
            boolean hasFixed = false;
            int count = 0;
            for (int cc = 0; cc < cols; cc++) {
                if (grid[rr][cc] == null) continue;
                if (grid[rr][cc].isEmpty()) hasFixed = true;
                count++;
            }
            boolean stretch = !hasFixed && count > 0 && count < cols && trailingFree(grid[rr]);
            if (stretch) {
                // A short last row of plain keys: share the row's width evenly.
                float w = (avail - (count - 1) * GAP_DP) / count;
                float x = PAD_SIDE_DP;
                for (int cc = 0; cc < cols; cc++) {
                    if (grid[rr][cc] == null) continue;
                    cells.add(new Cell(grid[rr][cc], K_KEY, rr, x, w));
                    x += w + GAP_DP;
                }
                continue;
            }
            for (int cc = 0; cc < cols; cc++) {
                String id = grid[rr][cc];
                if (id == null || kind[rr][cc] < 0) continue;
                float x = PAD_SIDE_DP + cc * (colW + GAP_DP);
                if (kind[rr][cc] == K_DPAD) {
                    float w = dpadSpan * colW + (dpadSpan - 1) * GAP_DP;
                    cells.add(new Cell(ARROWS, K_DPAD, rr, x, w));
                    if (w < DPAD_MIN_DP - 0.001f) fits = false;
                } else if (id.isEmpty()) {
                    cells.add(new Cell(ARROWS, kind[rr][cc], rr, x, colW));
                } else {
                    cells.add(new Cell(id, K_KEY, rr, x, colW));
                }
            }
        }
        return new Plan(widthDp, usedRows, compact, fits, cells);
    }

    private static int idIndex(List<String> ids, String id) {
        return ids.indexOf(id);
    }

    private static boolean free(String[] row, int c, int span) {
        for (int s = 0; s < span; s++) if (row[c + s] != null) return false;
        return true;
    }

    private static boolean trailingFree(String[] row) {
        boolean seenFree = false;
        for (String s : row) {
            if (s == null) seenFree = true;
            else if (seenFree) return false;
        }
        return true;
    }

    private static float colWidth(float avail, int cols) {
        return (avail - (cols - 1) * GAP_DP) / cols;
    }

    private static int ceilDiv(int a, int b) {
        return (a + b - 1) / b;
    }

    // ------------------------------------------------------------------ D-pad

    /**
     * Which arrow a D-pad touch means: the dominant axis of the offset from the key's centre (screen y grows down).
     * Ties go vertical (up/down are the most used in shells: history).
     */
    public static int dpadDirection(float dx, float dy) {
        if (Math.abs(dx) > Math.abs(dy)) return dx < 0 ? DIR_LEFT : DIR_RIGHT;
        return dy <= 0 ? DIR_UP : DIR_DOWN;
    }

    // ------------------------------------------------------------------ vertical space (lane notes)

    /**
     * Terminal rows left on screen: {@code screenH} minus the IME, status bar, workspace bar, suggestion row and key bar,
     * divided by the terminal's line height (all dp).
     */
    public static int terminalRows(float screenHDp, float imeDp, float statusBarDp, float topBarDp, float suggestionsDp,
                                   int keyRows, float lineHeightDp) {
        float h = screenHDp - imeDp - statusBarDp - topBarDp - suggestionsDp - heightForRows(keyRows);
        return (int) Math.floor(h / lineHeightDp);
    }
}
