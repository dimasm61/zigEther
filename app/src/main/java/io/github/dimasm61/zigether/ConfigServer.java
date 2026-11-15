package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The phone-facing settings page: a tiny HTTP server that lives only while the
 * QR screen is open.
 *
 * <p>Every session gets a random port from {@link #PORT_MIN}..{@link #PORT_MAX}
 * and a random path token, so a phone in the same Wi-Fi has to scan the QR code
 * instead of discovering the service by port scanning. The whole thing is
 * single-session, single-purpose: the {@code Завершить} button (or the
 * {@link #SESSION_SEC}-second deadline) shuts the server down and only a new QR
 * code on the TV starts a new one.
 *
 * <p>No external HTTP library on purpose: the TV build is Java + View with a
 * hard APK size budget, and the surface is a handful of routes.
 */
final class ConfigServer {

    /** Range for the random port; deliberately far from 443/5555/28765. */
    static final int PORT_MIN = 9801;
    static final int PORT_MAX = 9899;
    /** How long a session may live; the page shows the countdown. */
    static final int SESSION_SEC = 5 * 60;
    /** Random path alphabet: no characters that must be escaped in a URL. */
    private static final char[] TOKEN_ALPHABET =
            "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int TOKEN_LEN = 8;
    private static final String TAG = "ConfigServer";
    private static final int MAX_BODY = 16384;
    private static final int SERVER_SO_TIMEOUT_MS = 3000;

    /** Bumped whenever the page saves something, so the TV form can refresh. */
    private static final AtomicInteger sRevision = new AtomicInteger(0);
    /** The language the page asked for, if it changed it. */
    private static volatile int sLangVersion = 0;
    private static volatile ConfigServer sCurrent;

    interface Callback {
        /** Session over (finish button or deadline); called on the main thread. */
        void onSessionEnded(String reason);
    }

    private final Context app;
    private final String token;
    private final ServerSocket serverSocket;
    private final int port;
    private final long deadlineMs;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private volatile boolean stopped;
    private Thread acceptThread;
    private Thread watchdogThread;

    private ConfigServer(Context app, String token, ServerSocket ss, int port,
                         long deadlineMs, Callback callback) {
        this.app = app;
        this.token = token;
        this.serverSocket = ss;
        this.port = port;
        this.deadlineMs = deadlineMs;
        this.callback = callback;
    }

    /** Ports/timers of the live session, or null. */
    static ConfigServer current() {
        ConfigServer s = sCurrent;
        return s != null && s.isRunning() ? s : null;
    }

    static int revision() {
        return sRevision.get();
    }

    /** Language the web page switched to, consumed (and cleared) by the TV UI. */
    /**
     * Counter of language changes made from the page. Every screen remembers
     * the value it was built with and rebuilds itself when it differs — a
     * one-shot flag was consumed by whichever activity polled first, so the
     * screen underneath (the QR page) swallowed it and the form stayed in the
     * old language.
     */
    static int langVersion() {
        return sLangVersion;
    }

    /**
     * Binds a random port and starts accepting. Throws if no port in the range
     * is free (a stale session) - the caller shows that as an error.
     */
    static ConfigServer start(Context anyContext, Callback cb) throws IOException {
        stopCurrent();
        Context app = anyContext.getApplicationContext();
        SecureRandom rnd = new SecureRandom();
        ServerSocket ss = null;
        int port = 0;
        IOException last = null;
        int span = PORT_MAX - PORT_MIN + 1;
        int first = rnd.nextInt(span);
        for (int i = 0; i < span; i++) {
            int candidate = PORT_MIN + (first + i) % span;
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(candidate), 4);
                s.setSoTimeout(SERVER_SO_TIMEOUT_MS);
                ss = s;
                port = candidate;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (ss == null) {
            throw last != null ? last : new IOException("no free port in "
                    + PORT_MIN + "-" + PORT_MAX);
        }
        String token = randomToken(rnd);
        long deadline = System.currentTimeMillis() + SESSION_SEC * 1000L;
        ConfigServer server = new ConfigServer(app, token, ss, port, deadline, cb);
        sCurrent = server;
        server.startThreads();
        LogSink.i(TAG, "session " + server.pathRoot() + " on port " + port
                + ", " + SESSION_SEC + " s");
        return server;
    }

    private static void stopCurrent() {
        ConfigServer s = sCurrent;
        if (s != null) {
            s.stop();
        }
    }

    private static String randomToken(SecureRandom rnd) {
        StringBuilder sb = new StringBuilder(TOKEN_LEN);
        for (int i = 0; i < TOKEN_LEN; i++) {
            sb.append(TOKEN_ALPHABET[rnd.nextInt(TOKEN_ALPHABET.length)]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ state

    String token() {
        return token;
    }

    String pathRoot() {
        return "/" + token;
    }

    int port() {
        return port;
    }

    int remainingSec() {
        long left = deadlineMs - System.currentTimeMillis();
        return left <= 0 ? 0 : (int) ((left + 999) / 1000);
    }

    boolean isRunning() {
        return !stopped && !serverSocket.isClosed();
    }

    /** The URL the QR code encodes; null when the device has no LAN address. */
    String url() {
        String ip = localIpv4();
        return ip == null ? null : "http://" + ip + ":" + port + pathRoot();
    }

    /** Stops serving; idempotent. Does not fire the callback. */
    void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        if (sCurrent == this) {
            sCurrent = null;
        }
        LogSink.i(TAG, "session closed (port " + port + ")");
    }

    /** Our own access point / router address: what the phone must be able to reach. */
    static String localIpv4() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            List<NetworkInterface> list = new ArrayList<NetworkInterface>();
            while (ifs != null && ifs.hasMoreElements()) {
                list.add(ifs.nextElement());
            }
            // wlan0 first (TV over Wi-Fi), then wired, then anything else
            Collections.sort(list, (a, b) -> rank(a.getName()) - rank(b.getName()));
            for (NetworkInterface ni : list) {
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.startsWith("tun") || name.startsWith("ppp")
                        || name.startsWith("rmnet") || name.startsWith("dummy")) {
                    continue;   // the VPN itself must never appear in the QR
                }
                for (Enumeration<InetAddress> e = ni.getInetAddresses(); e.hasMoreElements(); ) {
                    InetAddress a = e.nextElement();
                    if (a.isLoopbackAddress() || a.isLinkLocalAddress()
                            || a.getAddress() == null || a.getAddress().length != 4) {
                        continue;
                    }
                    String ip = a.getHostAddress();
                    if (name.startsWith("wlan") || name.startsWith("eth")) {
                        return ip;
                    }
                    if (fallback == null) {
                        fallback = ip;
                    }
                }
            }
        } catch (Exception e) {
            LogSink.w(TAG, "localIpv4: " + e);
        }
        return fallback;
    }

    private static int rank(String name) {
        if (name == null) {
            return 9;
        }
        if (name.startsWith("wlan")) {
            return 0;
        }
        if (name.startsWith("eth")) {
            return 1;
        }
        return 5;
    }

    /**
     * Keeps the page reachable when a full-tunnel VPN is up: an accepted socket
     * that is not protected from the tunnel would send its replies into the tun
     * and the phone's browser would hang. {@code VpnService.protect()} marks the
     * socket as VPN-exempt, so the answer goes back over Wi-Fi.
     */
    private void protectFromTunnel(Socket s) {
        SeVpnService svc = SeVpnService.current();
        if (svc == null) {
            return;
        }
        try {
            svc.protect(s);
        } catch (Throwable t) {
            LogSink.w(TAG, "protect(accepted socket): " + t);
        }
    }

    // ------------------------------------------------------------------ threads

    private void startThreads() {
        acceptThread = new Thread(this::acceptLoop, "cfg-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();

        watchdogThread = new Thread(() -> {
            while (!stopped) {
                long left = deadlineMs - System.currentTimeMillis();
                if (left <= 0) {
                    finish("timeout");
                    return;
                }
                try {
                    Thread.sleep(Math.min(1000, left));
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "cfg-watchdog");
        watchdogThread.setDaemon(true);
        watchdogThread.start();
    }

    private void acceptLoop() {
        while (!stopped) {
            Socket s = null;
            try {
                s = serverSocket.accept();
            } catch (SocketTimeoutException e) {
                continue;   // just a chance to notice stop()
            } catch (IOException e) {
                if (!stopped) {
                    LogSink.w(TAG, "accept: " + e);
                    finish("accept_error");
                }
                return;
            }
            final Socket sock = s;
            Thread h = new Thread(() -> handle(sock), "cfg-req");
            h.setDaemon(true);
            h.start();
        }
    }

    private void finish(String reason) {
        stop();
        LogSink.i(TAG, "session finished: " + reason);
        main.post(() -> {
            if (callback != null) {
                callback.onSessionEnded(reason);
            }
        });
    }

    // ------------------------------------------------------------------ http

    private void handle(Socket s) {
        protectFromTunnel(s);
        try {
            s.setSoTimeout(15000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                respond(out, 400, "text/plain; charset=utf-8", "bad request");
                return;
            }
            String method = parts[0];
            String target = parts[1];

            int contentLength = 0;
            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon > 0 && header.substring(0, colon).trim()
                        .equalsIgnoreCase("content-length")) {
                    try {
                        contentLength = Integer.parseInt(header.substring(colon + 1).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (contentLength < 0 || contentLength > MAX_BODY) {
                respond(out, 413, "text/plain; charset=utf-8", "too large");
                return;
            }
            String body = contentLength > 0 ? readBody(in, contentLength) : "";

            if (!isAllowedClient(s)) {
                LogSink.w(TAG, "rejected request from " + s.getInetAddress());
                respond(out, 403, "text/plain; charset=utf-8", "forbidden");
                return;
            }
            route(method, target, body, out);
        } catch (Exception e) {
            LogSink.w(TAG, "request: " + e);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Only the local network may talk to the page (plus the check on the token). */
    private boolean isAllowedClient(Socket s) {
        InetAddress a = s.getInetAddress();
        if (a == null) {
            return false;
        }
        if (a.isLoopbackAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b == null || b.length != 4) {
            return false;
        }
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        if (first == 10) {
            return true;
        }
        if (first == 192 && second == 168) {
            return true;
        }
        if (first == 172 && second >= 16 && second <= 31) {
            return true;
        }
        // 169.254.x.x (link-local) and anything else is refused
        return false;
    }

    private void route(String method, String target, String body, OutputStream out)
            throws IOException {
        String path = target;
        String query = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            query = target.substring(q + 1);
        }
        String root = pathRoot();
        if (!path.equals(root) && !path.startsWith(root + "/")) {
            respond(out, 404, "text/plain; charset=utf-8", "not found");
            return;
        }
        String action = path.length() > root.length() ? path.substring(root.length() + 1) : "";
        Map<String, String> params = new HashMap<String, String>();
        params.putAll(parseForm(query));
        if (!body.isEmpty()) {
            params.putAll(parseForm(body));
        }

        if (action.isEmpty() || action.equals("index.html")) {
            Context c = LocaleHelper.wrapCurrent(app);
            respond(out, 200, "text/html; charset=utf-8",
                    WebPage.render(c, Profile.load(app), pathRoot(), remainingSec(),
                            localIpv4(), port));
        } else if (action.equals("state")) {
            respond(out, 200, "application/json; charset=utf-8", stateJson());
        } else if (!"POST".equals(method)) {
            respond(out, 405, "text/plain; charset=utf-8", "POST only");
        } else if (action.equals("save")) {
            respond(out, 200, "application/json; charset=utf-8", save(params));
        } else if (action.equals("connect")) {
            // the page saves the form first, then posts an empty body here -
            // never overwrite the profile with an empty field map
            if (!params.isEmpty()) {
                save(params);
            }
            boolean needPermission = false;
            try {
                needPermission = android.net.VpnService.prepare(app) != null;
            } catch (Throwable ignored) {
            }
            if (needPermission) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"err\":\"" + jsonEscape(
                                app.getString(R.string.web_err_vpn_permission)) + "\"}");
                return;
            }
            app.startService(new Intent(app, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_CONNECT));
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
        } else if (action.equals("disconnect")) {
            app.startService(new Intent(app, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_DISCONNECT));
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
        } else if (action.equals("ping")) {
            String host = trimToEmpty(params.get("host"));
            int rtt = host.isEmpty() ? -1 : Diag.ping(host);
            Context c = LocaleHelper.wrapCurrent(app);
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":" + Diag.pingOk(rtt) + ",\"rtt\":" + rtt
                            + ",\"text\":\"" + jsonEscape(Diag.pingText(c, rtt)) + "\"}");
        } else if (action.equals("test")) {
            String host = trimToEmpty(params.get("host"));
            if (host.isEmpty()) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"text\":\"\"}");
                return;
            }
            SpeedTest.Result r = Diag.tunnelUp()
                    ? SpeedTest.run(host) : SpeedTest.noTunnel();
            Context c = LocaleHelper.wrapCurrent(app);
            String bits = r.ok
                    ? String.valueOf((r.txBytes + r.rxBytes) * 8L
                        / Math.max(1L, r.txMs + r.rxMs) * 1000L) : "0";
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":" + Diag.testOk(r) + ",\"mbps\":" + bits
                            + ",\"text\":\"" + jsonEscape(Diag.testText(c, r)) + "\"}");
        } else if (action.equals("lang")) {
            String code = trimToEmpty(params.get("code"));
            if (LocaleHelper.isValid(code)) {
                Profile p = Profile.load(app);
                p.language = code;
                p.save(app);
                sLangVersion++;
                sRevision.incrementAndGet();
                LogSink.i(TAG, "page set language " + code);
            }
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
        } else if (action.equals("finish")) {
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
            finish("finish");
        } else {
            respond(out, 404, "text/plain; charset=utf-8", "not found");
        }
    }

    // ------------------------------------------------------------------ model

    private String save(Map<String, String> f) {
        Profile old = Profile.load(app);
        Profile p = new Profile();
        p.language = LocaleHelper.isValid(f.get("language")) ? f.get("language") : old.language;
        p.name = def(trimToEmpty(f.get("name")), old.name);
        // A form that does not render a field must not wipe it: the page is
        // split into sub-pages and older revisions post fewer fields. Missing
        // key = keep what the profile already had.
        p.server = f.containsKey("server") ? trimToEmpty(f.get("server")) : old.server;
        p.port = clamp(parseInt(f.get("port"), old.port), 1, 65535);
        p.user = f.containsKey("user") ? trimToEmpty(f.get("user")) : old.user;
        String pass = f.get("password");
        // the page never receives the saved password; an empty field means "keep it"
        p.password = (pass == null || pass.isEmpty()) ? old.password : pass;
        p.hub = f.containsKey("hub") ? def(trimToEmpty(f.get("hub")), old.hub) : old.hub;
        p.ipMode = f.containsKey("ipMode")
                ? ("static".equals(f.get("ipMode")) ? Profile.IP_STATIC : Profile.IP_DHCP)
                : old.ipMode;
        p.staticIp = f.containsKey("staticIp") ? trimToEmpty(f.get("staticIp")) : old.staticIp;
        p.staticMask = f.containsKey("staticMask")
                ? def(trimToEmpty(f.get("staticMask")), "255.255.255.0") : old.staticMask;
        p.staticGw = f.containsKey("staticGw") ? trimToEmpty(f.get("staticGw")) : old.staticGw;
        p.maxConn = clamp(parseInt(f.get("maxConn"), old.maxConn), 1, 32);
        p.mtu = clamp(parseInt(f.get("mtu"), old.mtu), 576, 1500);
        p.dns = f.containsKey("dns") ? trimToEmpty(f.get("dns")) : old.dns;
        p.authMode = f.containsKey("authMode")
                ? clamp(parseInt(f.get("authMode"), old.authMode), 0, 3) : old.authMode;
        // cert paths are managed by the app (uploads land in filesDir), the page
        // only says that files were sent
        p.certPath = old.certPath;
        p.keyPath = old.keyPath;
        // The page reads the two PEM files with FileReader and posts their text,
        // so no multipart parsing is needed and it works in old browsers too.
        if (f.containsKey("certPem") && f.get("certPem").contains("BEGIN CERTIFICATE")) {
            String saved = writePem("client-cert.pem", f.get("certPem"));
            if (saved != null) {
                p.certPath = saved;
            }
        }
        if (f.containsKey("keyPem") && f.get("keyPem").contains("PRIVATE KEY")) {
            String saved = writePem("client-key.pem", f.get("keyPem"));
            if (saved != null) {
                p.keyPath = saved;
            }
        }
        p.halfDuplex = flag(f, "halfDuplex", old.halfDuplex);
        p.compress = flag(f, "compress", old.compress);
        // the box on the page is labelled "no UDP acceleration"
        p.udpAccel = f.containsKey("noUdp") ? !on(f.get("noUdp")) : old.udpAccel;
        p.reconnect = flag(f, "reconnect", old.reconnect);
        p.autoconnect = flag(f, "autoconnect", old.autoconnect);
        p.benchServer = flag(f, "benchServer", old.benchServer);
        p.splitTunnel = flag(f, "splitTunnel", old.splitTunnel);
        p.splitNet = def(trimToEmpty(f.get("splitNet")), old.splitNet);
        p.wasConnected = old.wasConnected;
        p.svc1 = f.containsKey("svc1") ? trimToEmpty(f.get("svc1")) : old.svc1;
        p.svc2 = f.containsKey("svc2") ? trimToEmpty(f.get("svc2")) : old.svc2;
        p.svc3 = f.containsKey("svc3") ? trimToEmpty(f.get("svc3")) : old.svc3;
        if (p.halfDuplex && p.maxConn < 2) {
            p.maxConn = 2;   // half duplex needs two TCP channels, see Profile
        }
        p.save(app);
        sRevision.incrementAndGet();
        LogSink.i(TAG, "page saved " + p.describe());
        String warn = null;
        if (p.server.isEmpty()) {
            warn = app.getString(R.string.web_err_need_server);
        }
        StringBuilder sb = new StringBuilder("{\"ok\":true");
        if (warn != null) {
            sb.append(",\"warn\":\"").append(jsonEscape(warn)).append('"');
        }
        return sb.append('}').toString();
    }

    private String stateJson() {
        Profile p = Profile.load(app);
        Context c = LocaleHelper.wrapCurrent(app);
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"s\":").append(SeVpnService.sState)
                .append(",\"detail\":\"").append(jsonEscape(SeVpnService.sDetail)).append('"')
                .append(",\"ip\":\"").append(jsonEscape(SeVpnService.sIp)).append('"')
                .append(",\"rx\":").append(SeVpnService.sRx)
                .append(",\"tx\":").append(SeVpnService.sTx)
                .append(",\"rxs\":").append(SeVpnService.sRxSpeed)
                .append(",\"txs\":").append(SeVpnService.sTxSpeed)
                .append(",\"left\":").append(remainingSec())
                .append(",\"lang\":\"").append(jsonEscape(LocaleHelper.current(app))).append('"')
                .append(",\"label\":\"").append(jsonEscape(statusLabel(c, SeVpnService.sState)))
                .append("\"}");
        return sb.toString();
    }

    private static String statusLabel(Context c, int st) {
        switch (st) {
            case SeVpnService.STATE_CONNECTED:
                return c.getString(R.string.status_connected);
            case SeVpnService.STATE_CONNECTING:
                return c.getString(R.string.status_connecting);
            case SeVpnService.STATE_ERROR:
                return c.getString(R.string.status_error);
            case SeVpnService.STATE_DISCONNECTING:
                return c.getString(R.string.status_disconnecting);
            default:
                return c.getString(R.string.status_disconnected);
        }
    }

    // ------------------------------------------------------------------ utils

    /** Writes a PEM into filesDir/certs; returns the path or null on failure. */
    private String writePem(String name, String pem) {
        try {
            java.io.File dir = new java.io.File(app.getFilesDir(), "certs");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return null;
            }
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream os = new java.io.FileOutputStream(out);
            try {
                os.write(pem.getBytes("UTF-8"));
            } finally {
                os.close();
            }
            LogSink.i(TAG, "pem saved: " + out.getName() + " (" + out.length() + " B)");
            return out.getAbsolutePath();
        } catch (Exception e) {
            LogSink.e(TAG, "pem save failed", e);
            return null;
        }
    }

    /** Present in the form -> its value; absent -> keep the old one. */
    private static boolean flag(Map<String, String> f, String key, boolean prev) {
        return f.containsKey(key) ? on(f.get(key)) : prev;
    }

    private static boolean on(String v) {
        return "on".equals(v) || "true".equals(v) || "1".equals(v);
    }

    private static String def(String v, String def) {
        return v == null || v.isEmpty() ? def : v;
    }

    private static String trimToEmpty(String v) {
        return v == null ? "" : v.trim();
    }

    private static int parseInt(String v, int def) {
        try {
            return Integer.parseInt(trimToEmpty(v));
        } catch (Exception e) {
            return def;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    static String jsonEscape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }

    private static Map<String, String> parseForm(String s) {
        Map<String, String> map = new HashMap<String, String>();
        if (s == null || s.isEmpty()) {
            return map;
        }
        for (String pair : s.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                map.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                Log.w(TAG, "bad form field " + pair);
            }
        }
        return map;
    }

    private static void respond(OutputStream out, int code, String type, String body)
            throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        StringBuilder head = new StringBuilder(160);
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
                .append("Content-Type: ").append(type).append("\r\n")
                .append("Content-Length: ").append(bytes.length).append("\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 413:
                return "Payload Too Large";
            default:
                return "Error";
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') {
                    sb.setLength(len - 1);
                }
                return sb.toString();
            }
            sb.append((char) c);
            if (sb.length() > 4096) {
                throw new IOException("header line too long");
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String readBody(InputStream in, int len) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(len);
        byte[] buf = new byte[Math.min(len, 4096)];
        int left = len;
        while (left > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) {
                break;
            }
            bos.write(buf, 0, n);
            left -= n;
        }
        return bos.toString("UTF-8");
    }
}
