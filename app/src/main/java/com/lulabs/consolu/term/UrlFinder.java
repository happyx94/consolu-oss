package com.lulabs.consolu.term;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lu Labs (Consolu): finds the http(s) URL under a tapped character. Pure Java (JVM-tested). */
public final class UrlFinder {

    // Not \b: on Android (ICU) and JDK 17 a CJK letter counts as a word char, so "請看https://..." would never match.

    private static final Pattern URL = Pattern.compile("(?i)(?<![A-Za-z0-9])(?:https?://|www\\.)[^\\s<>\"'`\\u0000-\\u001f\\u3000-\\u303f\\uff01-\\uff0f]+");

    private UrlFinder() {
    }

    /** The URL covering char {@code index} of {@code text}, normalised to start with http(s)://, or null. */
    public static String urlAt(String text, int index) {
        if (text == null || index < 0 || index >= text.length()) return null;
        Matcher m = URL.matcher(text);
        while (m.find()) {
            int start = m.start();
            int end = trimEnd(text, start, m.end());
            if (index >= start && index < end) {
                String url = text.substring(start, end);
                if (url.regionMatches(true, 0, "www.", 0, 4)) url = "https://" + url;
                return isPlausible(url) ? url : null;
            }
            if (start > index) break;
        }
        return null;
    }

    /** Drop trailing punctuation that is almost never part of a URL; keep balanced closing brackets. */
    static int trimEnd(String text, int start, int end) {
        while (end > start) {
            char c = text.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == '\'' || c == '"' || c == '…') {
                end--;
            } else if (c == ')' || c == ']' || c == '}' || c == '>') {
                char open = c == ')' ? '(' : c == ']' ? '[' : c == '}' ? '{' : '<';
                int opens = 0, closes = 0;
                for (int i = start; i < end; i++) {
                    char d = text.charAt(i);
                    if (d == open) opens++;
                    else if (d == c) closes++;
                }
                if (closes > opens) end--;
                else break;
            } else {
                break;
            }
        }
        return end;
    }

    private static boolean isPlausible(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) return false;
        String rest = url.substring(scheme + 3);
        if (rest.isEmpty()) return false;
        char first = rest.charAt(0);
        return Character.isLetterOrDigit(first) || first == '[';
    }
}
