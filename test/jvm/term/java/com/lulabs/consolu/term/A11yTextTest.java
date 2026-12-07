package com.lulabs.consolu.term;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * Lu Labs (Consolu) RC3-17: screen-reader text never carries the object replacement character (U+FFFC). An ImageSpan
 * over that character made the workspace sub-line's accessibility text read "consolu · ￼ · shell open 179 ms"; icons in
 * text must be drawn over real words (or be compound drawables), so the node text stays readable. Scans the app's
 * sources and string resources (needs -Dconsolu.root, set by tools/term_test.sh).
 */
public class A11yTextTest {

    private static final char OBJ = (char) 0xFFFC;
    /** The Java / Kotlin escape spelled without writing it (Java would decode it inside this source file). */
    private static final String OBJ_ESCAPE = "\\" + "u" + "FFFC";

    private static File root() {
        String r = System.getProperty("consolu.root");
        return r == null ? null : new File(r);
    }

    private static void collect(File dir, String suffix, List<File> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, suffix, out);
            else if (f.getName().endsWith(suffix)) out.add(f);
        }
    }

    private static List<String> offenders(List<File> files) throws IOException {
        List<String> bad = new ArrayList<>();
        for (File f : files) {
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (s.indexOf(OBJ) >= 0 || s.toUpperCase(java.util.Locale.ROOT).contains(OBJ_ESCAPE.toUpperCase(java.util.Locale.ROOT))) {
                bad.add(f.getPath());
            }
        }
        return bad;
    }

    @Test
    public void appSourcesHaveNoObjectReplacementChar() throws IOException {
        File root = root();
        if (root == null) {
            System.out.println("A11Y sources: skipped (no -Dconsolu.root)");
            return;
        }
        File src = new File(root, "app/src/main/java");
        assertTrue(src.isDirectory());
        List<File> files = new ArrayList<>();
        collect(src, ".kt", files);
        collect(src, ".java", files);
        assertTrue("found " + files.size() + " sources", files.size() > 50);
        List<String> bad = offenders(files);
        System.out.println("A11Y sources scanned: " + files.size() + ", with U+FFFC: " + bad.size());
        assertTrue("U+FFFC in " + bad, bad.isEmpty());
    }

    @Test
    public void stringResourcesHaveNoObjectReplacementChar() throws IOException {
        File root = root();
        if (root == null) {
            System.out.println("A11Y strings: skipped (no -Dconsolu.root)");
            return;
        }
        File res = new File(root, "app/src/main/res");
        File[] dirs = res.listFiles();
        assertNotNull(dirs);
        List<File> files = new ArrayList<>();
        for (File d : dirs) if (d.isDirectory() && d.getName().startsWith("values")) collect(d, ".xml", files);
        assertTrue("found " + files.size() + " value files", files.size() >= 4);
        List<String> bad = offenders(files);
        System.out.println("A11Y value files scanned: " + files.size() + ", with U+FFFC: " + bad.size());
        assertTrue("U+FFFC in " + bad, bad.isEmpty());
    }
}
