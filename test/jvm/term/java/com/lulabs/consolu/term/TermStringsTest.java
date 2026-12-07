package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Lu Labs (Consolu) F4-NIT-6 / F4-NIT-9: wording guards for the connect card strings (needs -Dconsolu.root, set by
 * tools/term_test.sh).
 * <ul>
 *   <li>F4-NIT-6: the app calls it the "host key" / 主機金鑰 everywhere; "server key" / 伺服器金鑰 must not come back.</li>
 *   <li>F4-NIT-9: the "Sign-in timed out" card says Consolu waited 10 minutes; that must stay equal to
 *       SessionRegistry's default prompt timeout, so this fails if one changes without the other.</li>
 * </ul>
 */
public class TermStringsTest {

    private static File root() {
        String r = System.getProperty("consolu.root");
        assertNotNull("run through tools/term_test.sh (-Dconsolu.root)", r);
        return new File(r);
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String string(String xml, String name) {
        Matcher m = Pattern.compile("<string name=\"" + Pattern.quote(name) + "\">([^<]*)</string>").matcher(xml);
        return m.find() ? m.group(1) : null;
    }

    private static List<File> valueFiles() {
        List<File> out = new ArrayList<>();
        File[] dirs = new File(root(), "app/src/main/res").listFiles();
        if (dirs != null) for (File d : dirs) {
            if (!d.isDirectory() || !d.getName().startsWith("values")) continue;
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) if (f.getName().endsWith(".xml")) out.add(f);
        }
        return out;
    }

    @Test
    public void hostKeyTerminology() throws IOException {
        int files = 0;
        for (File f : valueFiles()) {
            String t = read(f);
            assertTrue(f + ": say \"host key\"", !t.toLowerCase(java.util.Locale.ROOT).contains("server key"));
            assertTrue(f + ": 說「主機金鑰」", !t.contains("伺服器金鑰"));
            files++;
        }
        assertTrue(files >= 4);
        String en = read(new File(root(), "app/src/main/res/values/term_strings.xml"));
        String zh = read(new File(root(), "app/src/main/res/values-zh-rTW/term_strings.xml"));
        assertEquals("Waiting for you to check the host key", string(en, "term_stage_hostkey"));
        assertEquals("正在等你確認主機金鑰", string(zh, "term_stage_hostkey"));
    }

    @Test
    public void promptTimeoutCardMatchesTheRegistry() throws IOException {
        String en = read(new File(root(), "app/src/main/res/values/term_strings.xml"));
        String zh = read(new File(root(), "app/src/main/res/values-zh-rTW/term_strings.xml"));
        for (String name : new String[]{"term_prompt_timeout_title", "term_prompt_timeout_body"}) {
            assertNotNull(name + " (en)", string(en, name));
            assertNotNull(name + " (zh-TW)", string(zh, name));
        }
        String bodyEn = string(en, "term_prompt_timeout_body"), bodyZh = string(zh, "term_prompt_timeout_body");
        assertTrue(bodyEn.contains("%1$s") && bodyZh.contains("%1$s"));
        assertTrue(bodyEn.contains("10 minutes") && bodyZh.contains("10 分鐘"));
        // Neither says the user cancelled.
        assertTrue(!bodyEn.toLowerCase(java.util.Locale.ROOT).contains("cancel") && !bodyZh.contains("取消"));
        // R1 (fix4-rf moved the literals into constants): accept the literal form or the constant form.
        String reg = read(new File(root(), "app/src/main/java/com/lulabs/consolu/service/SessionRegistry.kt"));
        String con = read(new File(root(), "app/src/main/java/com/lulabs/consolu/service/SshConnector.kt"));
        String ws = read(new File(root(), "app/src/main/java/com/lulabs/consolu/ui/workspace/WorkspaceActivity.kt"));
        assertTrue("SessionRegistry's default prompt timeout is no longer 10 minutes: update term_prompt_timeout_body",
            reg.contains("promptTimeoutMs: Long = 10 * 60_000L")
                || (reg.contains("promptTimeoutMs: Long = PROMPT_TIMEOUT_MIN * 60_000L") && reg.contains("const val PROMPT_TIMEOUT_MIN = 10L")));
        assertTrue("SessionRegistry no longer reports netCode \"prompt_timeout\" (WorkspaceActivity.NET_PROMPT_TIMEOUT)",
            reg.contains("\"prompt_timeout\"")
                || (reg.contains("ConnectFailure.NET_PROMPT_TIMEOUT") && con.contains("const val NET_PROMPT_TIMEOUT = \"prompt_timeout\"")));
        assertTrue("WorkspaceActivity's NET_PROMPT_TIMEOUT no longer matches the connector's netCode",
            ws.contains("NET_PROMPT_TIMEOUT = \"prompt_timeout\"") || ws.contains("ConnectFailure.NET_PROMPT_TIMEOUT"));
    }
}
