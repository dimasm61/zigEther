package io.github.dimasm61.zigether;

import android.content.Context;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * The HTTP probe behind both {@code zigether_http} and the diagnostics "curl"
 * button: one implementation, so the app and an agent cannot disagree about
 * what the device can reach.
 *
 * <p>The diagnostics screen adds one rule of its own - when the user typed no
 * scheme, https is tried first and http second, because a home service on 8080
 * answers http while https just hangs.
 */
final class HttpProbe {

    /** Result of one request; the counters are already numbers. */
    static final class Result {
        boolean ok;
        int status;
        long ms;
        int bytes;
        String contentType = "";
        String body = "";
        String error = "";
        String url = "";

        String line(Context c) {
            if (!ok) {
                return error == null || error.isEmpty()
                        ? c.getString(R.string.curl_failed) : error;
            }
            return status + " · " + ms + " ms · " + bytes + " B";
        }
    }

    private HttpProbe() {
    }

    static Result fetch(String url, String method, int timeoutMs, int maxBytes) {
        Result r = new Result();
        r.url = url;
        if (url == null || url.trim().isEmpty()) {
            r.error = "url is required";
            return r;
        }
        String u = url.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            r.error = "only http:// and https:// are supported";
            return r;
        }
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setRequestMethod(method == null || method.isEmpty() ? "GET"
                    : method.toUpperCase(Locale.US));
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "zigEther-diag/1");
            int code = c.getResponseCode();
            r.status = code;
            r.ms = System.currentTimeMillis() - t0;
            r.contentType = String.valueOf(c.getContentType());
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder body = new StringBuilder();
            int total = 0;
            if (in != null) {
                byte[] buf = new byte[512];
                while (total < maxBytes) {
                    int n = in.read(buf, 0, Math.min(buf.length, maxBytes - total));
                    if (n <= 0) {
                        break;
                    }
                    total += n;
                    for (int i = 0; i < n; i++) {
                        char ch = (char) (buf[i] & 0xFF);
                        body.append(ch >= 32 || ch == '\n' || ch == '\r' || ch == '\t' ? ch : '.');
                    }
                }
                in.close();
            }
            r.bytes = total;
            r.body = body.toString();
            r.ok = code >= 200 && code < 400;
        } catch (java.net.SocketTimeoutException e) {
            r.ms = System.currentTimeMillis() - t0;
            r.error = "timeout after " + timeoutMs + " ms";
        } catch (Exception e) {
            r.ms = System.currentTimeMillis() - t0;
            r.error = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return r;
    }

    /**
     * Diagnostics "curl": a URL with a scheme goes as typed, otherwise https is
     * tried first (3 s) and http second. The port from the row is used for both.
     */
    static Result curl(String host, String port, int timeoutMs) {
        String h = host == null ? "" : host.trim();
        String p = port == null ? "" : port.trim();
        if (h.isEmpty()) {
            Result r = new Result();
            r.error = "host is required";
            return r;
        }
        boolean hasScheme = h.startsWith("http://") || h.startsWith("https://");
        String hostPart = h;
        String path = "";
        int slash = indexOfPath(hostPart);
        if (!hasScheme && slash >= 0) {
            path = hostPart.substring(slash);
            hostPart = hostPart.substring(0, slash);
        }
        if (!p.isEmpty() && !hasScheme && !hostPart.contains(":") && !path.contains(":")) {
            hostPart = hostPart + ":" + p;
        }
        if (hasScheme) {
            return fetch(h, "GET", timeoutMs, 512);
        }
        Result first = fetch("https://" + hostPart + path, "GET", timeoutMs, 512);
        if (first.ok) {
            return first;
        }
        Result second = fetch("http://" + hostPart + path, "GET", timeoutMs, 512);
        if (second.ok) {
            return second;
        }
        // report the https attempt: it is the one the user asked for first
        return first.status > 0 ? first : second;
    }

    /** Index of the first '/' that starts a path (after host[:port]). */
    private static int indexOfPath(String s) {
        int idx = s.indexOf('/');
        // "host:8080/x" - the port colon is fine, http:// is handled above
        return idx > 0 ? idx : -1;
    }

    /** Host only - what ping must be given when the user typed a full URL. */
    static String hostOnly(String input) {
        String s = input == null ? "" : input.trim();
        if (s.startsWith("http://")) {
            s = s.substring(7);
        } else if (s.startsWith("https://")) {
            s = s.substring(8);
        }
        int slash = s.indexOf('/');
        if (slash > 0) {
            s = s.substring(0, slash);
        }
        int colon = s.indexOf(':');
        if (colon > 0) {
            s = s.substring(0, colon);
        }
        return s;
    }
}
