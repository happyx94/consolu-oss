// Lane net spike — shared helpers for the probes (no library imports).
import java.io.*;

public class ProbeUtil {
  public static String lastSize(String s) {
    String[] lines = s.split("\r?\n");
    for (int i = lines.length - 1; i >= 0; i--) if (lines[i].trim().matches("\\d+ \\d+")) return lines[i].trim();
    return "?";
  }

  public static String readUntil(InputStream in, String marker, long timeoutMs) throws Exception {
    // A PTY echoes the typed command, so the marker must appear twice (echo + output).
    StringBuilder sb = new StringBuilder(); long end = System.currentTimeMillis() + timeoutMs; byte[] b = new byte[4096];
    String m = marker.trim();
    while (System.currentTimeMillis() < end) {
      if (in.available() > 0) {
        int n = in.read(b); if (n < 0) break; sb.append(new String(b, 0, n, "UTF-8"));
        if (sb.toString().split(java.util.regex.Pattern.quote(m), -1).length > 2) break;
      } else Thread.sleep(10);
    }
    return sb.toString();
  }

  public static String readLine(InputStream in, long timeoutMs) throws Exception {
    StringBuilder sb = new StringBuilder(); long end = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < end) { int c = in.read(); if (c < 0 || c == '\n') break; if (c != '\r') sb.append((char) c); }
    return sb.toString();
  }
}
