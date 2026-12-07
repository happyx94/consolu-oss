package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Lu Labs (Consolu, lane ux-fix M1): the selection toolbar keeps Copy + Paste and drops Termux's "More…" (dead end).
 * Tests the pure-Java {@code SelectionMenu.Ids} (SelectionMenu itself references android.view types).
 */
public class SelectionMenuTest extends TestCase {

    public void testKeepsCopyAndPasteOnly() {
        assertTrue(SelectionMenu.Ids.keep(SelectionMenu.Ids.COPY));
        assertTrue(SelectionMenu.Ids.keep(SelectionMenu.Ids.PASTE));
        assertFalse(SelectionMenu.Ids.keep(SelectionMenu.Ids.MORE));
        assertFalse(SelectionMenu.Ids.keep(0));
        assertFalse(SelectionMenu.Ids.keep(4));
    }

    /** The ids must match the vendored controller that fills the menu. */
    public void testIdsMatchVendoredController() throws Exception {
        String root = System.getProperty("consolu.root");
        if (root == null) return;
        File f = new File(root, "third_party/termux/terminal-view/src/main/java/com/termux/view/textselection/TextSelectionCursorController.java");
        if (!f.isFile()) return;
        String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertTrue(src.contains("ACTION_COPY = " + SelectionMenu.Ids.COPY + ";"));
        assertTrue(src.contains("ACTION_PASTE = " + SelectionMenu.Ids.PASTE + ";"));
        assertTrue(src.contains("ACTION_MORE = " + SelectionMenu.Ids.MORE + ";"));
    }
}
