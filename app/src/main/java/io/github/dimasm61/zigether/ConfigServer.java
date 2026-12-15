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
    /**
     * T2: a log line may name the session, but the only name that is safe to
     * print is a counter. The path token is a bearer credential - it must not
     * appear in logcat, in the in-app log or in an export, masked or not.
     */
    private static final java.util.concurrent.atomic.AtomicInteger SESSION_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private final int sid = SESSION_SEQ.incrementAndGet();
    /**
     * T3: whether this session may carry the profile's secrets (hub password,
     * client certificate) over plain HTTP.
     *
     * <p>Default is NO: the page can do everything else, and the password is
     * typed on the device itself. The QR screen offers an explicit opt-in for
     * the case the feature exists for (a user who does not want to type a
     * password with a TV remote); a private address is not proof that the
     * Wi-Fi is trusted, so the decision belongs to the person holding the
     * remote and is made per session.
     */
    private volatile boolean allowSecrets = false;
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

    /**
     * Marks a store change made outside the web page (an MCP tool, for one) so
     * every screen that polls the revision reloads its form. The page bumps the
     * same counter after its own saves; without this an agent's
     * {@code zigether_set_profile} stayed invisible in the UI until a restart.
     */
    static void bumpRevision() {
        sRevision.incrementAndGet();
    }

    /** Marks a language switch made outside the page (MCP), same contract. */
    static void bumpLangVersion() {
        sLangVersion++;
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
        return start(anyContext, cb, false);
    }

    /** T3: {@code allowSecrets} is the explicit opt-in of the QR screen. */
    static ConfigServer start(Context anyContext, Callback cb, boolean allowSecrets)
            throws IOException {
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
        server.allowSecrets = allowSecrets;
        sCurrent = server;
        server.startThreads();
        // T2: pathRoot() is the authorising token; only the non-secret id and
        // the port belong in a log line (QR-9/QR-10).
        LogSink.i(TAG, "session " + server.shortId() + " on port " + port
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

    /** T3: true when this session may accept the hub password (never PEM). */
    boolean allowsSecrets() {
        return allowSecrets;
    }

    /** Non-secret session name for logs and the QR screen ("#3"). */
    String shortId() {
        return "#" + sid;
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
        // T4: end the sessions that are still talking, not just the listener
        pool.close();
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

    private final ReqPool pool = new ReqPool("cfg-req");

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
            // T4: bounded pool - a saturated listener refuses at once instead
            // of allocating one thread per connection on a TV
            pool.submit(sock, () -> handle(sock));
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

        boolean page = action.isEmpty() || action.equals("index.html");
        boolean transaction = action.equals("profile") || action.equals("newprofile")
                || action.equals("dupprofile") || action.equals("delprofile") || action.equals("save")
                || action.equals("connect") || action.equals("disconnect");
        if (page || transaction) {
            // Pair the rendered snapshot with its revision and serialize compare-and-write
            // with native storage mutations. Never hold the store lock on a socket write.
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            synchronized (Profiles.class) {
                if (stopped || remainingSec() == 0) {
                    respond(result, 410, "application/json", "{\"ok\":false,\"err\":\"Session expired\"}");
                } else if (transaction && (!Profiles.ids(app).contains(params.get("profile"))
                        || !String.valueOf(Profiles.revision(app, params.get("profile"))).equals(params.get("revision")))) {
                    respond(result, 409, "application/json", "{\"ok\":false,\"err\":\"Profile changed or deleted. Reload before retrying.\"}");
                } else {
                    dispatch(method, action, params, result);
                }
            }
            result.writeTo(out);
        } else {
            dispatch(method, action, params, out);
        }
    }

    private void dispatch(String method, String action, Map<String, String> params, OutputStream out)
            throws IOException {
        if (action.isEmpty() || action.equals("index.html")) {
            Context c = LocaleHelper.wrapCurrent(app);
            String pid = params.containsKey("profile") ? params.get("profile") : Profiles.activeId(app);
            if (!Profiles.ids(app).contains(pid)) {
                respond(out, 404, "text/plain; charset=utf-8", "Profile deleted. Reopen the QR page.");
                return;
            }
            java.util.List<Profile> all = new java.util.ArrayList<Profile>();
            for (String id : Profiles.ids(app)) {
                all.add(Profiles.load(app, id));
            }
            respond(out, 200, "text/html; charset=utf-8",
                    WebPage.render(c, Profiles.load(app, pid), all, pid, readOnly(app),
                            pathRoot(), remainingSec(), localIpv4(), port, allowSecrets));
        } else if (action.equals("state")) {
            respond(out, 200, "application/json; charset=utf-8", stateJson());
        } else if (!"POST".equals(method)) {
            respond(out, 405, "text/plain; charset=utf-8", "POST only");
        } else if (action.equals("profile")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            String id = params.get("select");
            if (!Profiles.ids(app).contains(id)) {
                respond(out, 409, "application/json", "{\"ok\":false,\"err\":\"Unknown profile\"}");
                return;
            }
            if (!Profiles.setActive(app, id)) { writeFailure(out); return; }
            bumpRevision();
            respond(out, 200, "application/json", "{\"ok\":true,\"id\":\"" + id + "\"}");
        } else if (action.equals("newprofile")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            if (Profiles.count(app) >= Profiles.MAX) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"err\":\"" + jsonEscape(
                                app.getString(R.string.web_err_profile_limit)) + "\"}");
                return;
            }
            Profile created = Profiles.create(app);
            if (created == null) { writeFailure(out); return; }
            sRevision.incrementAndGet();
            LogSink.i(TAG, "page created " + created.id);
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":true,\"id\":\"" + created.id + "\"}");
        } else if (action.equals("delprofile")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            String id = trimToEmpty(params.get("profile"));
            if (Profiles.count(app) <= 1) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"err\":\"" + jsonEscape(
                                app.getString(R.string.web_err_last_profile)) + "\"}");
                return;
            }
            boolean live = SeVpnService.busy() && id.equals(SeVpnService.profileId());
            if (live) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"err\":\"" + jsonEscape(
                                app.getString(R.string.web_err_profile_connected)) + "\"}");
                return;
            }
            if (!Profiles.delete(app, id)) { writeFailure(out); return; }
            sRevision.incrementAndGet();
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
        } else if (action.equals("save")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            if (refuseIfSecretsOverHttp(params, out)) {
                return;
            }
            respond(out, 200, "application/json; charset=utf-8", save(params));
        } else if (action.equals("connect")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            if (refuseIfSecretsOverHttp(params, out)) {
                return;
            }
            // A command identifies an already saved profile; it is never a form write.
            if (params.size() != (params.containsKey("replace") ? 3 : 2)) {
                respond(out, 400, "application/json", "{\"ok\":false,\"err\":\"Unexpected connect fields\"}");
                return;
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
            String target = params.get("profile"), replace = params.get("replace");
            String owner = SeVpnService.profileId();
            if (replace != null && (!SeVpnService.busy() || !replace.equals(owner) || target.equals(owner))) {
                respond(out, 409, "application/json", "{\"ok\":false,\"err\":\"Session owner changed\"}");
                return;
            }
            if (replace == null && SeVpnService.busy() && !target.equals(owner)) {
                String question = app.getString(R.string.dlg_other_connected_text,
                        Profiles.load(app, owner).name, Profiles.load(app, target).name);
                respond(out, 409, "application/json; charset=utf-8", "{\"ok\":false,\"replace\":\""
                        + jsonEscape(owner) + "\",\"err\":\"" + jsonEscape(question) + "\"}");
                return;
            }
            app.startService(SeVpnService.connectIntent(app, target,
                    Long.parseLong(params.get("revision")), replace));
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true}");
        } else if (action.equals("disconnect")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            if (!params.get("profile").equals(SeVpnService.profileId())) {
                respond(out, 409, "application/json", "{\"ok\":false,\"err\":\"Session owner changed\"}");
                return;
            }
            app.startService(new Intent(app, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_DISCONNECT).putExtra("owner", params.get("profile")));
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
            AppPrefs.setBenchTarget(app, host);   // the native screen remembers the target too
            SpeedTest.Result r = Diag.tunnelUp()
                    ? SpeedTest.run(host) : SpeedTest.noTunnel();
            Context c = LocaleHelper.wrapCurrent(app);
            String bits = r.ok
                    ? String.valueOf((r.txBytes + r.rxBytes) * 8L
                        / Math.max(1L, r.txMs + r.rxMs) * 1000L) : "0";
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":" + Diag.testOk(r) + ",\"mbps\":" + bits
                            + ",\"text\":\"" + jsonEscape(Diag.testText(c, r)) + "\"}");
        } else if (action.equals("newmac")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            // The page asks the device to generate the adapter MAC (the native
            // Extended screen does it locally); it is only stored on the next save.
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"mac\":\"" + Profile.generateMac() + "\"}");
        } else if (action.equals("dupprofile")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            // PROF-15..18: full copy of the selected profile (same as the
            // native Duplicate button); the copy becomes active, so the page
            // reloads into it.
            String id = trimToEmpty(params.get("profile"));
            Profile copy = Profiles.duplicate(app, id);
            if (copy == null) { writeFailure(out); return; }
            sRevision.incrementAndGet();
            LogSink.i(TAG, "page duplicated " + id + " -> " + copy.id);
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":true,\"id\":\"" + copy.id + "\"}");
        } else if (action.equals("curl")) {
            // The device-side HTTP probe (the native Diagnostics row): the
            // scheme-less host tries https, then http; the port belongs to
            // curl only - ping never sees it.
            String host = trimToEmpty(params.get("host"));
            String port = trimToEmpty(params.get("port"));
            if (host.isEmpty()) {
                respond(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":false,\"text\":\"\"}");
                return;
            }
            HttpProbe.Result r = HttpProbe.curl(host, port.isEmpty() ? "" : port, 3000);
            // the same text the native Diagnostics row shows (status · ms · B,
            // url, first body line; or the failure line)
            String txt;
            if (r.ok) {
                txt = r.status + " \u00b7 " + r.ms + " ms \u00b7 " + r.bytes + " B\n"
                        + r.url + "\n" + firstLine(r.body);
            } else {
                txt = r.line(LocaleHelper.wrapCurrent(app))
                        + (r.url == null ? "" : "\n" + r.url);
            }
            respond(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":" + r.ok + ",\"text\":\"" + jsonEscape(txt) + "\"}");
        } else if (action.equals("bench")) {
            if (refuseIfReadOnly(app, params, out)) {
                return;
            }
            // Opt-in benchmark listener (port fixed, SpeedTest.PORT) - the same
            // toggle the native Diagnostics screen carries.
            boolean on = "on".equals(params.get("on")) || "true".equals(params.get("on"));
            AppPrefs.setBenchServer(app, on);
            if (on) {
                SpeedTest.ensureServer(app);
            } else {
                SpeedTest.stopServer();
            }
            LogSink.i(TAG, "page bench listener -> " + on);
            respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"on\":" + on + "}");
        } else if (action.equals("lang")) {
            String code = trimToEmpty(params.get("code"));
            if (LocaleHelper.isValid(code)) {
                AppPrefs.setLang(app, code);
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

    private static void writeFailure(OutputStream out) throws IOException {
        respond(out, 409, "application/json", "{\"ok\":false,\"err\":\"Profile write failed\"}");
    }

    // ------------------------------------------------------------------ model

    /** True while an MCP session is running: the agent owns the client. */
    static boolean readOnly(Context c) {
        return McpServer.windowActive();
    }

    /**
     * T3: refuses a write that would move a password or a private key over the
     * plain-HTTP session. Hiding the fields is not enough - the request has to
     * be rejected on this side, otherwise an old page or a hand-written POST
     * still lands.
     */
    private boolean refuseIfSecretsOverHttp(Map<String, String> params, OutputStream out)
            throws IOException {
        if (!RemoteProfilePolicy.secretInput(params, allowSecrets)) {
            return false;
        }
        LogSink.w(TAG, "refused a secret over plain HTTP (session " + shortId() + ")");
        respond(out, 200, "application/json; charset=utf-8",
                "{\"ok\":false,\"err\":\"" + jsonEscape(
                        app.getString(R.string.web_err_secrets_local)) + "\"}");
        return true;
    }

    /** The page cannot do anything while an agent configures the client. */
    private boolean refuseIfReadOnly(Context c, Map<String, String> params, OutputStream out)
            throws IOException {
        if (!readOnly(c)) {
            return false;
        }
        respond(out, 200, "application/json; charset=utf-8",
                "{\"ok\":false,\"err\":\"" + jsonEscape(
                        app.getString(R.string.web_err_readonly)) + "\"}");
        return true;
    }

    private String save(Map<String, String> f) {
        String id = trimToEmpty(f.get("profile"));
        if (SeVpnService.busy() && id.equals(SeVpnService.profileId())) {
            return "{\"ok\":false,\"err\":\"" + jsonEscape(
                    app.getString(R.string.web_err_profile_connected)) + "\"}";
        }
        Profile old = Profiles.load(app, id);
        String denial = RemoteProfilePolicy.check(old, f, allowSecrets);
        if (denial != null) { return "{\"ok\":false,\"err\":\"" + jsonEscape(denial) + "\"}"; }
        if (f.containsKey("name") && Profiles.validateName(app, id, trimToEmpty(f.get("name"))) != 0) {
            return "{\"ok\":false,\"err\":\"Invalid or duplicate profile name\"}";
        }
        Profile p;
        try {
            p = ProfileForm.save(app, id, f);
        } catch (IllegalArgumentException invalidTrust) {
            return "{\"ok\":false,\"err\":\"" + jsonEscape(invalidTrust.getMessage()) + "\"}";
        }
        sRevision.incrementAndGet();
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
        String pid = SeVpnService.profileId();
        Profile p = Profiles.load(app, pid == null || pid.isEmpty()
                ? Profiles.activeId(app) : pid);
        Context c = LocaleHelper.wrapCurrent(app);
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"s\":").append(SeVpnService.sState)
                .append(",\"detail\":\"").append(jsonEscape(SeVpnService.sDetail)).append('"')
                .append(",\"trustId\":\"").append(jsonEscape(p.id)).append('"')
                .append(",\"verifiedLabel\":\"").append(jsonEscape(SeVpnService.verifiedMode(p) == Profile.TLS_NONE
                        ? "" : c.getString(SeVpnService.trustLabel(p)))).append('"')
                .append(",\"ip\":\"").append(jsonEscape(SeVpnService.sIp)).append('"')
                .append(",\"gw\":\"").append(jsonEscape(SeVpnService.sGw)).append('"')
                .append(",\"filterDropped\":").append(SeVpnService.sFilterDropped)
                .append(",\"filterTotal\":").append(SeVpnService.sFilterTotal)
                .append(",\"filterFailed\":").append(SeVpnService.sFilterFailed)
                .append(",\"liveId\":\"").append(jsonEscape(pid)).append('"')
                .append(",\"filterDropped\":").append(SeVpnService.sFilterDropped)
                .append(",\"filterTotal\":").append(SeVpnService.sFilterTotal)
                .append(",\"filterFailed\":").append(SeVpnService.sFilterFailed)
                .append(",\"prefix\":").append(SeVpnService.sPrefix)
                .append(",\"ipmode\":").append(p.ipMode)
                .append(",\"rx\":").append(SeVpnService.sRx)
                .append(",\"tx\":").append(SeVpnService.sTx)
                .append(",\"rxs\":").append(SeVpnService.sRxSpeed)
                .append(",\"txs\":").append(SeVpnService.sTxSpeed)
                .append(",\"left\":").append(remainingSec())
                .append(",\"lang\":\"").append(jsonEscape(LocaleHelper.current(app))).append('"')
                .append(",\"label\":\"").append(jsonEscape(statusLabel(c, SeVpnService.sState)))
                .append("\",\"profile\":\"").append(jsonEscape(p.name))
                .append("\",\"readonly\":").append(readOnly(app))
                .append("}");
        return sb.toString();
    }

    static String statusLabel(Context c, int st) {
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

    private static String trimToEmpty(String v) {
        return v == null ? "" : v.trim();
    }

    /** First line of a curl body, capped like the native Diagnostics row. */
    private static String firstLine(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        int nl = body.indexOf('\n');
        String line = nl > 0 ? body.substring(0, nl) : body;
        return line.length() > 120 ? line.substring(0, 120) + "\u2026" : line;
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
            case 409: return "Conflict";
            case 410: return "Gone";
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
