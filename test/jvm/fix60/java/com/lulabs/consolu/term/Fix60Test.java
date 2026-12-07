package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * 1.2.7 fix60 (C40): (1) Tab / Shift+Tab from the find bar's query field step inside the bar (Shift+Tab from the field
 * used to leave for the terminal); (2) rev-vc53b NIT-A: Conscrypt's protocol "Read error" isn't "cut off"; (3) NIT-C:
 * the test-row proxy body says Test again; (4) NIT-D: the reason → code mapping lives in the pure core.net NetCodes
 * (net_unit runs it) and agrees with ConnectFailure's constants. Pure rules run; wiring checked by shape.
 */
public class Fix60Test {
    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));
    private static final String PKG = "app/src/main/java/com/lulabs/consolu/";

    private static String read(String rel) throws Exception {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    @Test public void fieldTabStepRule() {
        assertEquals(61, TermSearchRules.KEYCODE_TAB);
        assertEquals(KeyRouting.KEYCODE_TAB, TermSearchRules.KEYCODE_TAB);
        assertEquals(1, TermSearchRules.fieldTabStep(61, false, false, false, false));
        assertEquals(-1, TermSearchRules.fieldTabStep(61, true, false, false, false));
        assertEquals(0, TermSearchRules.fieldTabStep(61, false, true, false, false)); // Ctrl/Alt/Meta+Tab: left to the normal path (from the field Ctrl+Tab does nothing, as in base)
        assertEquals(0, TermSearchRules.fieldTabStep(61, true, true, false, false)); // Ctrl+Shift+Tab
        assertEquals(0, TermSearchRules.fieldTabStep(61, false, false, true, false));
        assertEquals(0, TermSearchRules.fieldTabStep(61, false, false, false, true));
        assertEquals(0, TermSearchRules.fieldTabStep(66, false, false, false, false)); // Enter
        assertEquals(0, TermSearchRules.fieldTabStep(29, true, false, false, false)); // Shift+A
        // the ring a Shift+Tab from the field (index 0) walks: ✕ when ↑ / ↓ are disabled, ✕ too when they're usable
        assertEquals(4, TermSearchRules.ringNext(0, new boolean[]{true, true, false, false, true}, false));
        assertEquals(4, TermSearchRules.ringNext(0, new boolean[]{true, true, true, true, true}, false));
        assertEquals(1, TermSearchRules.ringNext(0, new boolean[]{true, true, false, false, true}, true));
    }

    @Test public void fieldTabWiring() throws Exception {
        String bar = read(PKG + "term/TermSearchBar.java");
        int hk = bar.indexOf("private boolean handleKey(int keyCode, KeyEvent event)");
        assertTrue(hk > 0);
        int end = bar.indexOf("void setListener(Listener l)", hk);
        String body = bar.substring(hk, end);
        assertTrue(body.contains("int step = TermSearchRules.fieldTabStep(keyCode, event.isShiftPressed(), event.isCtrlPressed(), event.isAltPressed(),"));
        assertTrue(body.contains("View next = focusSearch(mField, dir);"));
        assertTrue(body.contains("if (next != null && next != mField) next.requestFocus(dir);"));
        int i = body.indexOf("if (step != 0) {");
        assertTrue(i > 0 && body.indexOf("return true;", i) > i);
        assertTrue(bar.contains("mField.setOnKeyListener((v, keyCode, event) -> handleKey(keyCode, event));"));
    }

    @Test public void findBarModifierRule() throws Exception {
        for (int k : new int[]{57, 58, 59, 60, 113, 114, 117, 118}) {
            assertTrue(KeyRouting.isModifierKey(k));
            assertTrue(KeyRouting.findBarModifier(false, k, false, true, false));   // on a bar button: kept from the shell
            assertFalse(KeyRouting.findBarModifier(false, k, false, false, false)); // outside the bar: unchanged
            assertFalse(KeyRouting.findBarModifier(false, k, false, true, true));   // the field: unchanged
            assertFalse(KeyRouting.findBarModifier(false, k, true, true, false));   // a sheet on top
            assertFalse(KeyRouting.findBarModifier(true, k, false, true, false));
        }
        // 1.2.8 fix61 (rev-vc54b NIT-5): Fn / Sym / Num and the lock keys joined the set (115 CAPS, 116 SCROLL now true)
        for (int k : new int[]{61, 66, 62, 29, 19, 111}) assertFalse(KeyRouting.isModifierKey(k));
        for (int k : new int[]{63, 78, 119, 115, 116, 143}) assertTrue(KeyRouting.isModifierKey(k));
        String ws = read(PKG + "ui/workspace/WorkspaceActivity.kt");
        int m = ws.indexOf("if (KeyRouting.findBarModifier(event.isSystem, event.keyCode, stage.hasOverlay(),");
        int nav = ws.indexOf("if (KeyRouting.findBarNav(");
        int to = ws.indexOf("KeyRouting.TO_TERMINAL -> {", nav);
        assertTrue(m > 0 && m < nav && nav < to);
        assertTrue(ws.substring(m, nav).contains("f?.onCheckIsTextEditor() == true)) return false"));
    }

    @Test public void readErrorNarrowed() throws Exception {
        String tcp = read(PKG + "core/net/TcpTransport.kt");
        assertTrue(tcp.contains("m.contains(\"read error\") && m.contains(\"i/o error\") ||"));
        assertFalse(tcp.contains("m.contains(\"read error\") || "));
    }

    @Test public void proxyTestRowWording() throws Exception {
        String fmt = read(PKG + "ui/common/Fmt.kt");
        assertTrue(fmt.contains("\"proxy\" -> t(R.string.cl_err_unreach_t, R.string.fx60_test_proxy_b, ErrorAction.RETRY, target)"));
        // the live (non-test) cause path keeps Try again
        assertTrue(fmt.contains("netCode == \"proxy\" -> t(R.string.cl_err_unreach_t, R.string.fx59_err_proxy_b, ErrorAction.RETRY, target)"));
        String en = read("app/src/main/res/values/fx60_strings.xml");
        String zh = read("app/src/main/res/values-zh-rTW/fx60_strings.xml");
        assertTrue(en.contains("name=\"fx60_test_proxy_b\"") && en.contains("Test again"));
        assertTrue(zh.contains("name=\"fx60_test_proxy_b\"") && zh.contains("請再測一次"));
    }

    @Test public void netCodesAgree() throws Exception {
        String nt = read(PKG + "core/net/NetTypes.kt");
        String sc = read(PKG + "service/SshConnector.kt");
        assertTrue(nt.contains("const val TLS_HANDSHAKE = \"tls_handshake\""));
        assertTrue(nt.contains("const val TLS_REJECTED = \"tls_rejected\""));
        assertTrue(sc.contains("const val NET_TLS_HANDSHAKE = \"tls_handshake\""));
        assertTrue(sc.contains("const val NET_TLS_REJECTED = \"tls_rejected\""));
        String net = read(PKG + "service/NetSshConnector.kt");
        assertTrue(net.contains("fun netCodeOf(e: ConnectError): String = com.lulabs.consolu.core.net.NetCodes.of(e)"));
    }
}
