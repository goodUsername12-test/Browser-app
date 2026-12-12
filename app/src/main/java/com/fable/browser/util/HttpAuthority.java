package com.fable.browser.util;

/** Conservative positive subset of UrlUtils.host(url) == docHost, not a security decision. */
public final class HttpAuthority {
    private HttpAuthority() {}
    public static boolean samePlainHost(String url, String docHost) {
        if (docHost == null || docHost.isEmpty()) return false;
        final int start;
        if (url.startsWith("https://")) start = 8;
        else if (url.startsWith("http://")) start = 7;
        else return false;
        int n = docHost.length();
        if (n > 253 || !url.startsWith(docHost, start)) return false;
        int end = start + n;
        if (end != url.length()) {
            char c = url.charAt(end);
            if (c != '/' && c != '?' && c != '#') return false;
        }
        for (int i = 0; i < n; i++) {
            char c = docHost.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.')) return false;
        }
        return true;
    }
}
