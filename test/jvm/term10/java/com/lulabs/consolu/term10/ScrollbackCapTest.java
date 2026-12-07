package com.lulabs.consolu.term10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-3 "scrollback cap documented (rows + memory)"): the app's scrollback cap (read from
 * TerminalScreen.DEFAULT_TRANSCRIPT_ROWS, which every session uses: TermSessions never overrides it) and the heap a full
 * buffer of that many rows holds at 80 and 200 columns, measured on this JVM. P-3 asks for a 10,000-row fling.
 */
public class ScrollbackCapTest {

    static int appCap() throws Exception {
        File f = new File(System.getProperty("consolu.root", "."), "app/src/main/java/com/lulabs/consolu/term/TerminalScreen.java");
        String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("public static final int DEFAULT_TRANSCRIPT_ROWS = (\\d+);").matcher(src);
        assertTrue("DEFAULT_TRANSCRIPT_ROWS in TerminalScreen.java", m.find());
        return Integer.parseInt(m.group(1));
    }

    @Test
    public void capIsTenThousandRowsAndItsMemoryIsMeasured() throws Exception {
        int cap = appCap();
        assertEquals("P-3: a 10,000-row scrollback fling needs >= 10,000 rows", 10000, cap);
        StringBuilder t = new StringBuilder("## Scrollback cap (ScrollbackCapTest)\n\n");
        t.append(String.format(Locale.ROOT, "App cap: %d rows per session (screen included), TerminalScreen.DEFAULT_TRANSCRIPT_ROWS.%n%n", cap));
        t.append("| columns | full buffer, measured MB | model B/row | per 1,000 rows MB |\n|---|---|---|---|\n");
        for (int cols : new int[]{80, 200}) {
            long bytes = FloodBench.retainedFullScrollback(cols, cap);
            long model = FloodBench.rowBytesModel(cols);
            double mb = bytes / 1048576.0;
            assertTrue(cols + " cols: measured within 40 % of the model",
                Math.abs(bytes - model * (double) cap) <= 0.4 * model * cap);
            t.append(String.format(Locale.ROOT, "| %d | %.1f | %d | %.2f |%n", cols, mb, model, mb / (cap / 1000.0)));
        }
        t.append("\nRows are allocated only as output reaches them (a fresh session holds its screen rows only; the 1.0 resize no "
            + "longer allocates the whole buffer).\n");
        System.out.print(t);
        FloodBench.appendOut(t.toString());
    }
}
