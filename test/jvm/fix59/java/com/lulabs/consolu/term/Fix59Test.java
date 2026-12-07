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
 * 1.2.6 fix59 (C39): (1) a TLS handshake that broke off (e.g. after an auto-reconnect) gets its own code and a Try again
 * card, never "Not a Cloudflare Access host — Edit host"; a certificate verdict gets the certificate card; (2) a selection
 * cut at TermSearch.MAX_QUERY shows the limit toast; (3) Tab from a focused ↑ / ↓ that just became disabled still steps
 * inside the bar. Pure rules run; the Kotlin wiring is checked by shape (sources read by path, -Dconsolu.root).
 */
public class Fix59Test {
    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));

    private static String read(String rel) throws Exception {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static final String PKG = "app/src/main/java/com/lulabs/consolu/";

    private static String rep(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(c);
        return b.toString();
    }

    @Test public void seedTruncated() {
        assertFalse(TermSearch.seedTruncated(null));
        assertFalse(TermSearch.seedTruncated(""));
        assertFalse(TermSearch.seedTruncated(rep('a', 256)));
        assertTrue(TermSearch.seedTruncated(rep('a', 257)));
        // Only the first line counts, trimmed, as seed() does.
        assertFalse(TermSearch.seedTruncated("abc\n" + rep('a', 400)));
        assertFalse(TermSearch.seedTruncated("  " + rep('a', 256) + "   "));
        assertTrue(TermSearch.seedTruncated(rep('a', 300) + "\nx"));
        // UTF-16 units (documented): 128 emoji = 256 units fit; 129 don't. seed never splits one.
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 129; i++) b.appendCodePoint(0x1F600);
        String e129 = b.toString();
        String e128 = e129.substring(0, 256);
        assertFalse(TermSearch.seedTruncated(e128));
        assertTrue(TermSearch.seedTruncated(e129));
        assertEquals(256, TermSearch.seed(e129).length());
        assertEquals(255, TermSearch.seed("a" + e129).length()); // the cut steps back over a split pair
        // Agreement with seed(): truncated ⇔ seed shorter than the trimmed first line.
        for (String s : new String[]{rep('b', 255), rep('b', 256), rep('b', 257), "a" + e129, e128, " x "}) {
            String line = s.indexOf('\n') >= 0 ? s.substring(0, s.indexOf('\n')) : s;
            assertEquals(s.length() + "", TermSearch.seedTruncated(s), TermSearch.seed(s).length() < line.trim().length());
        }
    }

    @Test public void ringNextSkipsDisabledAndStartsFromAnUnusableFocus() {
        // field · Aa · ↑ · ↓ · ✕
        boolean[] all = {true, true, true, true, true};
        assertEquals(1, TermSearchRules.ringNext(0, all, true));
        assertEquals(0, TermSearchRules.ringNext(4, all, true));
        assertEquals(4, TermSearchRules.ringNext(0, all, false));
        // ↑ (2) focused and now disabled: forward → ↓, backward → Aa (the slip case: it used to fall out to the terminal).
        boolean[] upOff = {true, true, false, true, true};
        assertEquals(3, TermSearchRules.ringNext(2, upOff, true));
        assertEquals(1, TermSearchRules.ringNext(2, upOff, false));
        // ↓ (3) focused and disabled, ↑ also disabled (one match): forward → ✕, backward → Aa.
        boolean[] bothOff = {true, true, false, false, true};
        assertEquals(4, TermSearchRules.ringNext(3, bothOff, true));
        assertEquals(1, TermSearchRules.ringNext(3, bothOff, false));
        assertEquals(4, TermSearchRules.ringNext(1, bothOff, true));
        assertEquals(0, TermSearchRules.ringNext(4, bothOff, true));
        // Not in the bar / nothing usable → -1 (Android's own search).
        assertEquals(-1, TermSearchRules.ringNext(-1, all, true));
        assertEquals(-1, TermSearchRules.ringNext(5, all, true));
        assertEquals(-1, TermSearchRules.ringNext(0, new boolean[0], true));
        assertEquals(-1, TermSearchRules.ringNext(0, null, true));
        assertEquals(-1, TermSearchRules.ringNext(2, new boolean[]{false, false, false, false, false}, true));
        // Only the focused one usable → itself.
        assertEquals(2, TermSearchRules.ringNext(2, new boolean[]{false, false, true, false, false}, true));
        // Agrees with ringStep when everything is usable.
        for (int at = 0; at < 5; at++) for (boolean f : new boolean[]{true, false})
            assertEquals(TermSearchRules.ringStep(at, 5, f), TermSearchRules.ringNext(at, all, f));
    }

    @Test public void barWiring() throws Exception {
        String bar = read(PKG + "term/TermSearchBar.java");
        assertTrue(bar.contains("int next = TermSearchRules.ringNext(at, usable, direction == View.FOCUS_FORWARD);"));
        assertTrue("the focused view is found even when disabled", bar.contains("if (v != null && v == focused) at = i;"));
        assertTrue(bar.contains("void notifyQueryLimit() {\n        onQueryLimit();\n    }"));
        String ts = read(PKG + "term/TerminalScreen.java");
        assertTrue(ts.contains("openSearchFromSelection(selectedText);"));
        assertTrue(ts.contains("if (TermSearch.seedTruncated(selectedText) && mSearchBar != null) mSearchBar.notifyQueryLimit();"));
    }

    @Test public void tlsCardsByCode() throws Exception {
        String net = read(PKG + "service/NetSshConnector.kt");
        assertTrue(net.contains("val code = netCodeOf(e)"));
        // 1.2.7 fix60 (NIT-D): the mapping moved to the pure core.net NetCodes (net_unit runs it); netCodeOf delegates.
        assertTrue(net.contains("fun netCodeOf(e: ConnectError): String = com.lulabs.consolu.core.net.NetCodes.of(e)"));
        String nt = read(PKG + "core/net/NetTypes.kt");
        assertTrue(nt.contains("TlsReason.INTERRUPTED -> TLS_HANDSHAKE"));
        assertTrue(nt.contains("TlsReason.HANDSHAKE -> TLS_REJECTED"));
        assertTrue(net.contains("else -> ConnectFailure.causeForNetCode(code, afterConnected)"));
        assertTrue(net.contains("return ConnectFailure(cause, msg, e, netCode = code)"));
        String rt = read(PKG + "ui/port/CoreRouteTester.kt");
        assertTrue(rt.contains("val code = com.lulabs.consolu.service.NetSshConnector.netCodeOf(e)"));
        String cb = read(PKG + "ui/port/CoreBinding.kt");
        assertFalse("no raw e.code mapping left", cb.contains("causeForNetCode(e.code)"));
        assertEquals(2, cb.split("ConnectFailure.causeForNetCode\\(com.lulabs.consolu.service.NetSshConnector.netCodeOf\\(e\\)\\)", -1).length - 1);
        String sc = read(PKG + "service/SshConnector.kt");
        assertTrue(sc.contains("const val NET_TLS_HANDSHAKE = \"tls_handshake\""));
        assertTrue(sc.contains("NET_TLS_HANDSHAKE -> if (afterConnected) FailureCause.CONNECTION_DROPPED else FailureCause.UNREACHABLE"));
        assertTrue(sc.contains("\"tls\" -> ErrorCard.TLS_UNTRUSTED"));
        assertTrue(sc.contains("ConnectFailure.NET_TLS_HANDSHAKE -> ErrorCard.TLS_INTERRUPTED"));
        assertTrue(sc.contains("const val NET_TLS_REJECTED = \"tls_rejected\""));
        assertFalse("SshConnector.kt stays free of core.net (core suite)", sc.contains("com.lulabs.consolu.core.net"));
        assertTrue(sc.contains("NET_TLS_REJECTED -> FailureCause.ACCESS_BAD_ORIGIN"));
        String tcp = read(PKG + "core/net/TcpTransport.kt");
        assertTrue(tcp.contains("if (interruptedTls(e)) return TlsReason.INTERRUPTED"));
        assertTrue(tcp.contains("m.contains(\"closed by peer\") || m.contains(\"connection closed\")"));
        String fmt = read(PKG + "ui/common/Fmt.kt");
        assertTrue(fmt.contains("ErrorCard.TLS_UNTRUSTED -> ErrorText(ctx.getString(R.string.cl_err_tls_t), ctx.getString(R.string.cl_err_tls_b), ErrorAction.NONE)"));
        int i = fmt.indexOf("ErrorCard.TLS_INTERRUPTED -> ");
        assertTrue(i > 0);
        String t = fmt.substring(i, fmt.indexOf('\n', fmt.indexOf('\n', i) + 1));
        assertTrue(t, t.contains("R.string.fx59_err_tls_drop_t") && t.contains("ErrorAction.RETRY") && !t.contains("EDIT"));
        assertTrue(t, t.contains("if (testRow) R.string.fx59_test_tls_drop_b else R.string.fx59_err_tls_drop_b"));
        assertTrue(fmt.contains("\"ws_rejected\", \"access_not_found\", \"access_unexpected\", ConnectFailure.NET_TLS_REJECTED -> t(R.string.cl_err_cf_none_t"));
        assertTrue(fmt.contains("accessHost(h) != null && netCode != null && netCode != \"unreachable\" ->"));
        assertTrue(fmt.contains("ErrorDetail.TLS_HANDSHAKE -> R.string.fx59_errd_tls_drop"));
        // 1.2.7 fix60 (NIT-C): the test-row proxy body says Test again
        assertTrue(fmt.contains("\"proxy\" -> t(R.string.cl_err_unreach_t, R.string.fx60_test_proxy_b, ErrorAction.RETRY, target)"));
        assertTrue(fmt.contains("netCode == \"proxy\" -> t(R.string.cl_err_unreach_t, R.string.fx59_err_proxy_b, ErrorAction.RETRY, target)"));
    }

    @Test public void stringsBothLocales() throws Exception {
        String en = read("app/src/main/res/values/fx59_strings.xml");
        String zh = read("app/src/main/res/values-zh-rTW/fx59_strings.xml");
        for (String k : new String[]{"fx59_err_tls_drop_t", "fx59_err_tls_drop_b", "fx59_test_tls_drop_b", "fx59_errd_tls_drop", "fx59_err_proxy_b"}) {
            assertTrue(k, en.contains("name=\"" + k + "\""));
            assertTrue(k, zh.contains("name=\"" + k + "\""));
        }
        assertTrue(en.contains("The secure link to %1$s broke off"));
        assertTrue(zh.contains("和 %1$s 建立加密連線時中斷了"));
        assertFalse("no Cloudflare-host wording", en.contains("Cloudflare Access host") || zh.contains("Cloudflare Access 主機"));
    }
}
