package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkInfo;
import android.net.VpnService;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MCP endpoint (JSON-RPC over HTTP) for LLM agents, living inside the app.
 *
 * <p>Two levels, exactly like the spec:
 * <ul>
 *   <li><b>metadata</b> — {@code initialize} / {@code tools/list} / {@code ping}
 *       as soon as the listener is up (the ⚙ checkbox decides whether it lives
 *       from app start);</li>
 *   <li><b>execution</b> — {@code tools/call}, only inside a window the user
 *       opened explicitly (5 or 10 minutes) and only with the session key that
 *       {@code initialize} handed out in that window.</li>
 * </ul>
 *
 * <p>Deliberately no SDK and no dependency: {@code org.json} is in the
 * framework, HTTP is the same hand-rolled code as {@link ConfigServer}, and the
 * fixed port keeps the agent's config stable between sessions.
 */
final class McpServer {

    static final String TAG = "McpServer";

    /** Fixed, stable ports: the agent scans these and keeps one URL. */
    static final int[] PORTS = {9701, 9702, 9703};

    static final int MINUTES_5 = 5;
    static final int MINUTES_15 = 15;
    static final int MINUTES_30 = 30;

    /**
     * Protocol revisions we answer for. A request that states {@link #V_MODERN}
     * gets the 2026-07-28 path; anything older must not see a single byte change.
     */
    static final String V_MODERN = "2026-07-28";
    static final String V_LEGACY = "2025-11-25";
    static final String[] SUPPORTED = {V_MODERN, V_LEGACY, "2024-11-05"};

    /** The one text both {@code initialize} and {@code server/discover} hand out. */
    static final String INSTRUCTIONS = "zigEther VPN client control (SoftEther). Reads and "
            + "changes work only inside a session the user opens on the device: call "
            + "zigether_pair every 5-8 seconds until it answers \"issued\" - the user picks "
            + "this host and presses Start in Settings > MCP first - then pass the returned "
            + "key as the \"key\" argument on every other tool (the X-MCP-Key header works "
            + "too). Call zigether_extend before the session runs out. Start with "
            + "zigether_state, then zigether_get_profile / zigether_profiles; diagnostics "
            + "(zigether_routes, zigether_interfaces, zigether_ping, zigether_tcp_probe, "
            + "zigether_http, zigether_server_check) work with the tunnel down as well. "
            + "zigether_apps lists the installed apps a per-app filter can name - the same list "
            + "the phone picker draws - so appMode/appsAllow/appsBlock in zigether_set_profile "
            + "never rely on guessed package names. zigether_metrics (action=status|enable|"
            + "disable) turns the Prometheus endpoint on port 9710 on or off inside this "
            + "session and reports its URL and metric names.";

    /** A host that polled zigether_pair within this window is offered to the user. */
    static final int PAIR_WINDOW_MS = 20000;
    /** Action log ring behind the session window. */
    static final int LOG_MAX = 50;

    /** App-level setting (SharedPreferences "mcp"), never part of the profile. */
    private static final String PREFS = "mcp";
    private static final String KEY_AT_START = "atStart";

    private static final int MAX_BODY = 65536;
    private static final int KEY_LEN = 12;
    private static final char[] KEY_ALPHABET =
            "abcdefghijkmnopqrstuvwxyz23456789".toCharArray();

    /** versionName of the running app; the MCP identity, read once at start. */
    private static volatile String sVersion = "";

    private static final Object LOCK = new Object();
    private static volatile McpServer sInstance;

    private final Context app;
    private final ServerSocket serverSocket;
    private final int port;
    private final SecureRandom random = new SecureRandom();

    /** End of the execution window; 0 = closed. */
    private volatile long windowUntil;
    /** Key handed out by initialize in the current window. */
    private volatile String sessionKey;
    /** Last successful tool call: drives the "an agent is connected" badge. */
    private volatile long lastCallAt;
    private volatile String lastCallTool = "";
    private volatile String lastCallFrom = "";
    private volatile boolean stopped;

    /** IP the session key was issued to; empty while nobody is paired. */
    private volatile String pairedIp = "";
    /** Chosen session length, echoed to the agent and to the session window. */
    private volatile int sessionMinutes;
    /** Hosts that called zigether_pair recently: ip -> last seen (ms). */
    private final java.util.Map<String, Long> pairSeen =
            new java.util.LinkedHashMap<String, Long>();
    /** Ring of what the agent did in this session (newest first). */
    private final java.util.List<String> actions = new java.util.ArrayList<String>();
    /** Set when the agent asks for more time: the window grabs the focus and beeps. */
    private volatile long extendAskedAt;
    /** True while the session window is on screen (drives extend's "shown"). */
    private static volatile boolean windowVisible;
    /** Last clientInfo we logged, so the session window shows the agent's name. */
    private volatile String clientSeen = "";

    private McpServer(Context app, ServerSocket ss, int port) {
        this.app = app;
        this.serverSocket = ss;
        this.port = port;
    }

    // ------------------------------------------------------------- lifecycle

    static McpServer current() {
        return sInstance;
    }

    static boolean atStart(Context c) {
        return prefs(c).getBoolean(KEY_AT_START, false);
    }

    static void setAtStart(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_AT_START, on).apply();
        LogSink.i(TAG, "mcpAtStart=" + on);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Binds the first free port of {@link #PORTS} and serves metadata. Returns
     * the running instance; idempotent.
     */
    static McpServer start(Context anyContext) throws IOException {
        synchronized (LOCK) {
            McpServer cur = sInstance;
            if (cur != null && cur.isRunning()) {
                return cur;
            }
            Context app = anyContext.getApplicationContext();
            ServerSocket ss = null;
            int port = 0;
            IOException last = null;
            for (int candidate : PORTS) {
                try {
                    ServerSocket s = new ServerSocket();
                    s.setReuseAddress(true);
                    s.bind(new InetSocketAddress(candidate), 8);
                    s.setSoTimeout(3000);
                    ss = s;
                    port = candidate;
                    break;
                } catch (IOException e) {
                    last = e;
                }
            }
            if (ss == null) {
                throw last != null ? last : new IOException("no free port in 9701-9703");
            }
            sVersion = appVersion(app);
            McpServer server = new McpServer(app, ss, port);
            sInstance = server;
            server.startThreads();
            LogSink.i(TAG, "listening on " + port + "/mcp");
            return server;
        }
    }

    static void stop() {
        synchronized (LOCK) {
            McpServer cur = sInstance;
            sInstance = null;
            if (cur != null) {
                cur.close();
            }
        }
    }

    /** The checkbox in ⚙: bring the listener up or take it down at once. */
    static void applyAtStart(Context c, boolean on) {
        setAtStart(c, on);
        if (on) {
            try {
                start(c);
            } catch (IOException e) {
                LogSink.e(TAG, "start failed", e);
            }
        } else {
            closeWindow("disabled");
            stop();
        }
    }

    /**
     * Issues the session key to one host: this is the pairing step the user
     * performs from the MCP form ("start session"). The key only answers calls
     * coming from that address, so a second agent cannot ride along.
     */
    static void beginSession(Context c, String ip, int minutes) {
        try {
            McpServer s = start(c);
            s.pairedIp = ip == null ? "" : ip;
            s.sessionMinutes = minutes;
            s.sessionKey = randomKey(s.random);
            s.windowUntil = System.currentTimeMillis() + minutes * 60000L;
            s.lastCallAt = 0;
            s.extendAskedAt = 0;
            synchronized (s.actions) {
                s.actions.clear();
            }
            s.log("session started for " + s.pairedIp + ", " + minutes + " min");
            // T2: the session key is a bearer credential and the path carries
            // it; the diagnostic line keeps only what an operator needs to see
            // that a window exists - never the key, never the URL.
            LogSink.i(TAG, "window open for " + minutes + " min, paired to "
                    + (s.pairedIp.isEmpty() ? "any LAN host" : s.pairedIp)
                    + ", port " + s.port);
        } catch (IOException e) {
            LogSink.e(TAG, "window: start failed", e);
        }
    }

    /** The old entry point: no pairing, any LAN host may use the key. */
    static void openWindow(Context c, int minutes) {
        beginSession(c, "", minutes);
    }

    /** Adds time to the live session; makes no sense without one. */
    static void extend(int minutes) {
        McpServer s = sInstance;
        if (s == null || s.windowLeft() <= 0) {
            return;
        }
        s.windowUntil = System.currentTimeMillis() + minutes * 60000L;
        s.extendAskedAt = 0;
        s.log("extended by " + minutes + " min");
        LogSink.i(TAG, "window extended by " + minutes + " min");
    }

    /** IP the key belongs to; "" when the window was opened without pairing. */
    static String pairedIp() {
        McpServer s = sInstance;
        return s == null ? "" : s.pairedIp;
    }

    static int sessionMinutes() {
        McpServer s = sInstance;
        return s == null ? 0 : s.sessionMinutes;
    }

    /** Hosts seen in the pairing window, newest first (20 s ring). */
    static java.util.List<String> pairRequests() {
        McpServer s = sInstance;
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (s == null) {
            return out;
        }
        long now = System.currentTimeMillis();
        synchronized (s.pairSeen) {
            for (java.util.Iterator<java.util.Map.Entry<String, Long>> it =
                 s.pairSeen.entrySet().iterator(); it.hasNext(); ) {
                java.util.Map.Entry<String, Long> e = it.next();
                if (now - e.getValue() > PAIR_WINDOW_MS) {
                    it.remove();
                }
            }
            // most recent first
            java.util.List<java.util.Map.Entry<String, Long>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, Long>>(
                            s.pairSeen.entrySet());
            java.util.Collections.sort(list, (a, b) -> Long.compare(b.getValue(), a.getValue()));
            for (java.util.Map.Entry<String, Long> e : list) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    /** Action log of the current session, newest first. */
    static java.util.List<String> actionLog() {
        McpServer s = sInstance;
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (s == null) {
            return out;
        }
        synchronized (s.actions) {
            out.addAll(s.actions);
        }
        return out;
    }

    /** True when the agent asked for more time and nobody answered yet. */
    static boolean extendRequested() {
        McpServer s = sInstance;
        return s != null && s.extendAskedAt > 0;
    }

    /** Called by the session window from onResume/onPause. */
    static void setWindowVisible(boolean visible) {
        windowVisible = visible;
    }

    static void clearExtendRequest() {
        McpServer s = sInstance;
        if (s != null) {
            s.extendAskedAt = 0;
        }
    }

    private void log(String line) {
        String stamp = android.text.format.DateFormat.format("HH:mm:ss",
                System.currentTimeMillis()).toString();
        synchronized (actions) {
            actions.add(0, stamp + "  " + line);
            while (actions.size() > LOG_MAX) {
                actions.remove(actions.size() - 1);
            }
        }
    }

    static void closeWindow(String reason) {
        McpServer s = sInstance;
        if (s == null) {
            return;
        }
        s.windowUntil = 0;
        s.sessionKey = null;
        LogSink.i(TAG, "window closed (" + reason + ")");
        if (!atStart(s.app)) {
            // the listener only existed for the window
            stop();
        }
    }

    static boolean windowActive() {
        McpServer s = sInstance;
        return s != null && s.windowLeftSec() > 0;
    }

    static int windowLeftSec() {
        McpServer s = sInstance;
        return s == null ? 0 : s.windowLeft();
    }

    static long agentLastCallAt() {
        McpServer s = sInstance;
        return s == null ? 0 : s.lastCallAt;
    }

    static String agentLastTool() {
        McpServer s = sInstance;
        return s == null ? "" : s.lastCallTool;
    }

    static String agentLastFrom() {
        McpServer s = sInstance;
        return s == null ? "" : s.lastCallFrom;
    }

    /** The key handed out by initialize; empty when the window is closed. */
    static String sessionKey() {
        McpServer s = sInstance;
        return s == null || s.windowLeft() <= 0 || s.sessionKey == null ? "" : s.sessionKey;
    }

    static int port() {
        McpServer s = sInstance;
        return s == null ? 0 : s.port;
    }

    private static String randomKey(SecureRandom rnd) {
        StringBuilder sb = new StringBuilder(KEY_LEN);
        for (int i = 0; i < KEY_LEN; i++) {
            sb.append(KEY_ALPHABET[rnd.nextInt(KEY_ALPHABET.length)]);
        }
        return sb.toString();
    }

    /** Kept to make the "window open" log line easy to read. */
    private String url() {
        String ip = ConfigServer.localIpv4();
        return ip == null ? ("http://<ip>:" + port + "/mcp") : ("http://" + ip + ":" + port + "/mcp");
    }

    String listenUrl() {
        return url();
    }

    int windowLeft() {
        long left = windowUntil - System.currentTimeMillis();
        return left <= 0 ? 0 : (int) ((left + 999) / 1000);
    }

    boolean isRunning() {
        return !stopped && !serverSocket.isClosed();
    }

    private void close() {
        stopped = true;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        pool.close();
        LogSink.i(TAG, "listener closed (port " + port + ")");
    }

    // --------------------------------------------------------------- threads

    private final ReqPool pool = new ReqPool("mcp-req");

    private void startThreads() {
        Thread accept = new Thread(this::acceptLoop, "mcp-accept");
        accept.setDaemon(true);
        accept.start();

        Thread watchdog = new Thread(() -> {
            while (!stopped) {
                long left = windowUntil - System.currentTimeMillis();
                if (windowUntil != 0 && left <= 0) {
                    closeWindow("timeout");
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "mcp-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private void acceptLoop() {
        while (!stopped) {
            Socket s = null;
            try {
                s = serverSocket.accept();
            } catch (SocketTimeoutException e) {
                continue;
            } catch (IOException e) {
                if (!stopped) {
                    LogSink.w(TAG, "accept: " + e);
                }
                return;
            }
            final Socket sock = s;
            pool.submit(sock, () -> handle(sock));
        }
    }

    // ------------------------------------------------------------------ http

    /** The headers of one request that the protocol layer acts on. */
    private static final class Req {
        String http = "";
        String path = "";
        String host = "";
        String origin = "";
        String contentType = "";
        /** MCP-Protocol-Version: empty on a legacy client. */
        String version = "";
        String mcpMethod = "";
        String mcpName = "";
        String key = "";
        int length;
        boolean modern;
    }

    /** HTTP status plus body: the 2026-07-28 path needs more than 200/error. */
    private static final class Reply {
        final int status;
        final String body;

        Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }

        static Reply ok(String body) {
            return new Reply(200, body);
        }

        static Reply fail(int status, String body) {
            return new Reply(status, body);
        }
    }

    private void handle(Socket s) {
        protect(s);
        try {
            s.setSoTimeout(20000);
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
            Req req = new Req();
            req.http = parts[0];
            String target = parts[1];
            int q = target.indexOf('?');
            req.path = q >= 0 ? target.substring(0, q) : target;

            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = header.substring(0, colon).trim().toLowerCase(Locale.US);
                String value = header.substring(colon + 1).trim();
                switch (name) {
                    case "content-length":
                        try {
                            req.length = Integer.parseInt(value);
                        } catch (NumberFormatException ignored) {
                        }
                        break;
                    case "content-type":
                        req.contentType = value;
                        break;
                    case "host":
                        req.host = value;
                        break;
                    case "origin":
                        req.origin = value;
                        break;
                    case "x-mcp-key":
                        req.key = value;
                        break;
                    case "mcp-protocol-version":
                        req.version = value;
                        break;
                    case "mcp-method":
                        req.mcpMethod = value;
                        break;
                    case "mcp-name":
                        req.mcpName = value;
                        break;
                    default:
                        break;
                }
            }
            if (req.length < 0 || req.length > MAX_BODY) {
                respond(out, 413, "text/plain; charset=utf-8", "too large");
                return;
            }
            String body = req.length > 0 ? readBody(in, req.length) : "";

            if (!isAllowedClient(s)) {
                LogSink.w(TAG, "rejected " + s.getInetAddress());
                respond(out, 403, "text/plain; charset=utf-8", "forbidden");
                return;
            }
            if (!originAllowed(req, s)) {
                respond(out, 403, "text/plain; charset=utf-8", "forbidden origin");
                return;
            }

            // /mcp/status: the smoke test that used to be a GET on /mcp.
            if ("/mcp/status".equals(req.path)) {
                if (!"GET".equals(req.http)) {
                    respond(out, 405, "text/plain; charset=utf-8", "GET only", "Allow: GET");
                    return;
                }
                respond(out, 200, "application/json; charset=utf-8", infoJson());
                return;
            }
            if (!"/mcp".equals(req.path) && !"/mcp/".equals(req.path)) {
                respond(out, 404, "application/json; charset=utf-8",
                        "{\"error\":\"not found, use /mcp\"}");
                return;
            }
            // The standalone GET stream is gone in 2026-07-28: the endpoint is
            // request/response only, and saying so beats a 200 with a JSON blob.
            if (!"POST".equals(req.http)) {
                respond(out, 405, "text/plain; charset=utf-8", "POST only", "Allow: POST");
                return;
            }
            Reply r = rpc(req, body, s);
            if (r == null) {
                respond(out, 202, "text/plain; charset=utf-8", "");
            } else {
                respond(out, r.status, "application/json; charset=utf-8", r.body);
            }
        } catch (Exception e) {
            LogSink.w(TAG, "request: " + e);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String ipOf(Socket s) {
        return s != null && s.getInetAddress() != null
                ? s.getInetAddress().getHostAddress() : "";
    }

    /**
     * DNS-rebinding guard: a browser sends Origin, an agent or curl does not.
     * No Origin is the normal case; a present one has to name this very host.
     */
    private boolean originAllowed(Req req, Socket s) {
        if (req.origin.isEmpty()) {
            return true;
        }
        String o = req.origin;
        if ("null".equalsIgnoreCase(o)) {
            LogSink.w(TAG, "rejected origin null from " + ipOf(s));
            return false;
        }
        String authority = o;
        int scheme = o.indexOf("://");
        if (scheme > 0) {
            authority = o.substring(scheme + 3);
        }
        int slash = authority.indexOf('/');
        if (slash >= 0) {
            authority = authority.substring(0, slash);
        }
        String hostPart = authority;
        int colon = hostPart.lastIndexOf(':');
        if (colon > 0) {
            hostPart = hostPart.substring(0, colon);
        }
        if (!hostPart.isEmpty()) {
            if (hostPart.equalsIgnoreCase(hostOnly(req.host))) {
                return true;
            }
            String local = ConfigServer.localIpv4();
            if (local != null && hostPart.equals(local)) {
                return true;
            }
        }
        LogSink.w(TAG, "rejected origin " + o + " from " + ipOf(s));
        return false;
    }

    private static String hostOnly(String hostHeader) {
        if (hostHeader == null) {
            return "";
        }
        int colon = hostHeader.lastIndexOf(':');
        return colon > 0 ? hostHeader.substring(0, colon) : hostHeader;
    }


    /** LAN-only, same rule as the phone page: RFC1918 plus loopback. */
    private static boolean isAllowedClient(Socket s) {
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
        return first == 10
                || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31);
    }

    /** An accepted socket must not answer through the tunnel it feeds. */
    private static void protect(Socket s) {
        SeVpnService svc = SeVpnService.current();
        if (svc == null) {
            return;
        }
        try {
            svc.protect(s);
        } catch (Throwable t) {
            LogSink.w(TAG, "protect: " + t);
        }
    }

    // ------------------------------------------------------------------- rpc

    private Reply rpc(Req req, String body, Socket s) {
        JSONObject root;
        try {
            root = new JSONObject(body);
        } catch (JSONException e) {
            return Reply.ok(error(null, -32700, "parse error: " + e.getMessage()));
        }
        String method = root.optString("method", "");
        Object id = root.has("id") ? root.opt("id") : null;
        JSONObject params = root.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        JSONObject meta = params.optJSONObject("_meta");
        String bodyVersion = metaString(meta, "protocolVersion");

        // ---- era (MCP-16). The header decides; the body has to agree with it.
        // A legacy client sends neither, and then not a single check applies.
        String hv = req.version;
        if (hv.isEmpty() && !bodyVersion.isEmpty()) {
            return Reply.fail(400, error(id, -32020, "MCP-Protocol-Version header is required "
                    + "when params._meta.protocolVersion is present"));
        }
        if (!hv.isEmpty()) {
            if (!isSupported(hv)) {
                return Reply.fail(400, error(id, -32022, "Unsupported protocol version: " + hv,
                        dataSupported(hv)));
            }
            // A body that is not JSON is refused before any of it is trusted: a
            // browser can post text/plain without a CORS preflight.
            if (!isJson(req.contentType)) {
                return Reply.fail(415, "{\"error\":\"unsupported media type: send "
                        + "Content-Type: application/json\"}");
            }
            if (!bodyVersion.isEmpty() && !bodyVersion.equals(hv)) {
                return Reply.fail(400, error(id, -32020, "MCP-Protocol-Version (" + hv
                        + ") does not match params._meta.protocolVersion (" + bodyVersion + ")"));
            }
        }
        req.modern = V_MODERN.equals(hv);
        if (req.modern && (bodyVersion.isEmpty()
                || metaObject(meta, "clientCapabilities") == null)) {
            return Reply.fail(400, error(id, -32602, "a " + V_MODERN + " request must carry "
                    + "params._meta.{protocolVersion, clientCapabilities}"));
        }
        if (req.modern) {
            Reply bad = headersAgree(req, id, method, params);
            if (bad != null) {
                return bad;
            }
            noteClient(meta);
        }
        // notifications get no body: 202 with an empty reply
        if (method.startsWith("notifications/")) {
            if (method.equals("notifications/initialized")) {
                LogSink.i(TAG, "client initialized");
            }
            return null;
        }
        switch (method) {
            case "":
                return Reply.ok(error(id, -32600, "invalid request: no method"));
            case "initialize":
                return Reply.ok(initialize(id, params));
            case "server/discover":
                return Reply.ok(discover(id));
            case "tools/list":
                return Reply.ok(toolsList(id));
            case "tools/call":
                return Reply.ok(toolsCall(id, params, req, s));
            case "ping":
                return Reply.ok(result(id, new JSONObject()));
            default:
                // 2026-07-28 turned "unknown method" into an HTTP 404; a legacy
                // client still expects the JSON-RPC error inside a 200.
                return req.modern
                        ? Reply.fail(404, error(id, -32601, "unknown method: " + method))
                        : Reply.ok(error(id, -32601, "unknown method: " + method));
        }
    }

    /** {@code _meta} fields are namespaced; the bare name is tolerated. */
    private static String metaString(JSONObject meta, String field) {
        if (meta == null) {
            return "";
        }
        String v = meta.optString("io.modelcontextprotocol/" + field, "");
        return v.isEmpty() ? meta.optString(field, "") : v;
    }

    private static JSONObject metaObject(JSONObject meta, String field) {
        if (meta == null) {
            return null;
        }
        JSONObject o = meta.optJSONObject("io.modelcontextprotocol/" + field);
        return o == null ? meta.optJSONObject(field) : o;
    }

    private static boolean isSupported(String v) {
        for (String s : SUPPORTED) {
            if (s.equals(v)) {
                return true;
            }
        }
        return false;
    }

    private static JSONObject dataSupported(String requested) {
        JSONObject data = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (String v : SUPPORTED) {
                arr.put(v);
            }
            data.put("supported", arr);
            if (requested != null) {
                data.put("requested", requested);
            }
        } catch (JSONException ignored) {
        }
        return data;
    }

    private static boolean isJson(String contentType) {
        if (contentType == null || contentType.isEmpty()) {
            return false;
        }
        String c = contentType.toLowerCase(Locale.US);
        return c.startsWith("application/json");
    }

    /** Headers carry non-ASCII values as {@code =?base64?…?=}. */
    private static String decodeSentinel(String v) {
        if (v.startsWith("=?base64?") && v.endsWith("?=")) {
            try {
                byte[] raw = android.util.Base64.decode(
                        v.substring(9, v.length() - 2), android.util.Base64.DEFAULT);
                return new String(raw, "UTF-8");
            } catch (Throwable t) {
                return v;
            }
        }
        return v;
    }

    private Reply headersAgree(Req req, Object id, String method, JSONObject params) {
        if (req.mcpMethod.isEmpty()) {
            return Reply.fail(400, error(id, -32020, "Mcp-Method header is required"));
        }
        String m = decodeSentinel(req.mcpMethod);
        if (!m.equals(method)) {
            return Reply.fail(400, error(id, -32020, "Mcp-Method (" + m
                    + ") does not match the method in the body (" + method + ")"));
        }
        if ("tools/call".equals(method)) {
            String bodyName = params.optString("name", "");
            if (req.mcpName.isEmpty()) {
                return Reply.fail(400, error(id, -32020,
                        "Mcp-Name header is required for tools/call"));
            }
            String n = decodeSentinel(req.mcpName);
            if (!n.equals(bodyName)) {
                return Reply.fail(400, error(id, -32020, "Mcp-Name (" + n
                        + ") does not match params.name (" + bodyName + ")"));
            }
        }
        return null;
    }

    /** Remembers which agent is talking: the session window shows it, nothing else. */
    private void noteClient(JSONObject meta) {
        JSONObject info = metaObject(meta, "clientInfo");
        if (info == null) {
            return;
        }
        String name = info.optString("name", "");
        String version = info.optString("version", "");
        String line = name + (version.isEmpty() ? "" : "/" + version);
        if (line.isEmpty() || line.equals(clientSeen)) {
            return;
        }
        clientSeen = line;
        log("agent " + line);
        LogSink.i(TAG, "agent " + line);
    }

    private String initialize(Object id, JSONObject params) {
        try {
            JSONObject r = new JSONObject();
            String want = params.optString("protocolVersion", "");
            // 2026-07-28 removed the handshake: a client that says it is newer is
            // not asking for an echo, it has to be told to send _meta instead.
            if (!want.isEmpty() && !want.equals(V_LEGACY) && !want.equals("2024-11-05")) {
                JSONObject data = dataSupported(want);
                data.put("handshake", false);
                return error(id, -32022, "Unsupported protocol version: " + want
                        + " - " + V_MODERN + " clients do not call initialize, they send "
                        + "params._meta with every request", data);
            }
            r.put("protocolVersion", want.isEmpty() ? "2024-11-05" : want);
            r.put("capabilities", capabilities());
            r.put("serverInfo", serverInfo());
            r.put("instructions", INSTRUCTIONS);
            r.put("activated", windowActive());
            r.put("session", sessionJson());
            return result(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "initialize: " + e.getMessage());
        }
    }

    /** The 2026-07-28 "who are you": no window, no key, works on a cold server. */
    private String discover(Object id) {
        try {
            JSONObject r = new JSONObject();
            JSONArray versions = new JSONArray();
            for (String v : SUPPORTED) {
                versions.put(v);
            }
            r.put("supportedVersions", versions);
            r.put("capabilities", capabilities());
            r.put("instructions", INSTRUCTIONS);
            JSONObject vendor = new JSONObject();
            vendor.put("port", port);
            vendor.put("url", url());
            vendor.put("tools", TOOLS.length);
            JSONObject meta = new JSONObject();
            meta.put("io.modelcontextprotocol/serverInfo", serverInfo());
            meta.put("io.github.dimasm61/zigether", vendor);
            r.put("_meta", meta);
            // zero: the window state inside tools/list goes stale at once and we
            // have no listChanged to invalidate it
            r.put("ttlMs", 0);
            r.put("cacheScope", "private");
            return result(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "server/discover: " + e.getMessage());
        }
    }

    private static JSONObject serverInfo() throws JSONException {
        JSONObject info = new JSONObject();
        info.put("name", "zigether");
        info.put("version", sVersion);
        return info;
    }

    /** BuildConfig is off in this project, so the version comes from the package. */
    private static String appVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static JSONObject capabilities() throws JSONException {
        JSONObject caps = new JSONObject();
        JSONObject tools = new JSONObject();
        tools.put("listChanged", false);
        caps.put("tools", tools);
        return caps;
    }

    private JSONObject sessionJson() throws JSONException {
        JSONObject s = new JSONObject();
        boolean active = windowActive();
        // no key here on purpose: this answer goes to any host in the LAN that
        // can reach the port, the only key source is zigether_pair to its owner
        s.put("activated", active);
        s.put("left_sec", windowLeft());
        s.put("url", active ? url() : JSONObject.NULL);
        s.put("agent_connected", lastCallAt > 0);
        return s;
    }

    private String infoJson() {
        try {
            JSONObject r = new JSONObject();
            r.put("server", "zigether");
            r.put("version", sVersion);
            r.put("endpoint", "/mcp");
            r.put("status", "/mcp/status");
            r.put("protocols", new JSONArray().put(V_MODERN).put(V_LEGACY).put("2024-11-05"));
            r.put("activated", windowActive());
            r.put("left_sec", windowLeft());
            r.put("tools", TOOLS.length);
            return r.toString();
        } catch (JSONException e) {
            return "{\"server\":\"zigether\"}";
        }
    }

    private String toolsList(Object id) {
        try {
            JSONArray arr = new JSONArray();
            boolean active = windowActive();
            for (Tool t : TOOLS) {
                JSONObject o = new JSONObject();
                o.put("name", t.name);
                o.put("description", t.description);
                o.put("inputSchema", schemaWithKey(t));
                JSONObject ann = new JSONObject();
                ann.put("category", t.category);
                ann.put("activated", active);
                o.put("annotations", ann);
                arr.put(o);
            }
            JSONObject r = new JSONObject();
            r.put("tools", arr);
            r.put("activated", active);
            r.put("session", sessionJson());
            r.put("ttlMs", 0);
            r.put("cacheScope", "private");
            return result(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "tools/list: " + e.getMessage());
        }
    }

    /**
     * Every tool but the pairing tier takes the session key as an argument, so a
     * client needs nothing but the URL in its config.
     */
    private static JSONObject schemaWithKey(Tool t) throws JSONException {
        JSONObject schema = new JSONObject(t.schema.toString());
        if (!"pairing".equals(t.category)) {
            JSONObject props = schema.optJSONObject("properties");
            if (props == null) {
                props = new JSONObject();
                schema.put("properties", props);
            }
            if (!props.has("key")) {
                JSONObject key = new JSONObject();
                key.put("type", "string");
                key.put("description", "Session key returned by zigether_pair in this session "
                        + "(the X-MCP-Key header is accepted as well)");
                props.put("key", key);
            }
        }
        return schema;
    }

    private String toolsCall(Object id, JSONObject params, Req req, Socket s) {
        String name = params.optString("name", "");
        JSONObject args = params.optJSONObject("arguments");
        if (args == null) {
            args = new JSONObject();
        }
        String fromIp = ipOf(s);
        boolean loopback = s != null && s.getInetAddress() != null
                && s.getInetAddress().isLoopbackAddress();
        // tier "pair": the key request itself, outside both gates. It registers
        // the caller so the user can pick an IP, and answers waiting/issued/taken.
        if ("zigether_pair".equals(name)) {
            return pairReply(id, fromIp, loopback);
        }
        if ("zigether_extend".equals(name)) {
            return extendReply(id, fromIp, loopback, args);
        }
        // the key: argument first (a client that only knows the URL), header as
        // the second way in (curl, older agents). Both and different is an error.
        String keyArg = args.optString("key", "");
        String key = keyArg.isEmpty() ? req.key : keyArg;
        if (!keyArg.isEmpty() && !req.key.isEmpty() && !keyArg.equals(req.key)) {
            log("refused " + name + " (key argument != header)");
            LogSink.i(TAG, "call " + name + " refused: key argument differs from header");
            return refuse(id, req.modern, "bad_key", "The key argument and X-MCP-Key header "
                    + "disagree: send one of them, with the value zigether_pair returned.");
        }
        // gate 1: execution only inside the window
        if (!windowActive()) {
            log("refused " + name + " (no session)");
            LogSink.i(TAG, "call " + name + " refused: not activated");
            return refuse(id, req.modern, "no_session", "No MCP session. Ask the user to open "
                    + "Settings > MCP in the zigEther app, pick this host and press "
                    + "'Start configuration session'; then call zigether_pair for the key.");
        }
        // gate 2: the key handed out in this window, from the address it was issued to
        String want = sessionKey;
        if (want != null && !want.isEmpty() && !want.equals(key)) {
            log("refused " + name + " (bad key)");
            LogSink.i(TAG, "call " + name + " refused: missing session key");
            return refuse(id, req.modern, "bad_key", "Missing or wrong session key: pass the "
                    + "value returned by zigether_pair as the \"key\" argument (or as the "
                    + "X-MCP-Key header) in this session.");
        }
        if (!loopback && pairedIp != null && !pairedIp.isEmpty() && !pairedIp.equals(fromIp)) {
            log("refused " + name + " (key issued to " + pairedIp + ")");
            LogSink.sec(TAG, "call " + name + " refused: key issued to " + pairedIp);
            JSONObject extra = new JSONObject();
            try {
                extra.put("holder", pairedIp);
            } catch (JSONException ignored) {
            }
            return refuse(id, req.modern, "key_issued_to", "The key was issued to "
                    + pairedIp + ": this session belongs to another host. Finish it on the "
                    + "device or wait for a new session.", extra);
        }
        Tool tool = null;
        for (Tool t : TOOLS) {
            if (t.name.equals(name)) {
                tool = t;
                break;
            }
        }
        if (tool == null) {
            return error(id, -32602, "unknown tool: " + name);
        }
        try {
            JSONObject data = tool.run(app, args);
            lastCallAt = System.currentTimeMillis();
            lastCallTool = name;
            lastCallFrom = fromIp;
            log(name + " ok");
            LogSink.sec(TAG, "call " + name + " ok from " + lastCallFrom);
            JSONObject r = new JSONObject();
            r.put("content", new JSONArray().put(new JSONObject()
                    .put("type", "text").put("text", data.toString(2))));
            r.put("structuredContent", data);
            r.put("isError", false);
            return result(id, r);
        } catch (Exception e) {
            LogSink.w(TAG, "tool " + name + ": " + e);
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            try {
                JSONObject r = new JSONObject();
                r.put("content", new JSONArray().put(new JSONObject()
                        .put("type", "text").put("text", msg)));
                JSONObject sc = new JSONObject();
                sc.put("error", "tool_failed");
                sc.put("message", msg);
                r.put("structuredContent", sc);
                r.put("isError", true);
                return result(id, r);
            } catch (JSONException ignored) {
                return error(id, -32603, msg);
            }
        }
    }

    /**
     * A business refusal: a normal result with {@code ok:false}, so the model sees
     * it and the client does not count it as a server failure (an {@code isError}
     * answer trips the circuit breaker of at least one real client, after which
     * even {@code zigether_pair} is refused for a minute). The legacy path keeps
     * -32001/-32002 bit for bit.
     */
    private String refuse(Object id, boolean modern, String code, String hint) {
        return refuse(id, modern, code, hint, null);
    }

    private String refuse(Object id, boolean modern, String code, String hint, JSONObject extra) {
        if (!modern) {
            return error(id, "no_session".equals(code) ? -32001 : -32002, hint);
        }
        try {
            JSONObject sc = new JSONObject();
            sc.put("ok", false);
            sc.put("error", code);
            sc.put("hint", hint);
            if (extra != null) {
                java.util.Iterator<String> it = extra.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    sc.put(k, extra.opt(k));
                }
            }
            JSONObject r = new JSONObject();
            r.put("content", new JSONArray().put(new JSONObject()
                    .put("type", "text").put("text", hint)));
            r.put("structuredContent", sc);
            // NOT isError: "no session yet" is an expected state, and a client that counts
            // isError results as failures opens its circuit breaker and refuses even
            // zigether_pair for the next minute.
            r.put("isError", false);
            return result(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "refuse: " + e.getMessage());
        }
    }

    /**
     * A tools/call result has to carry both shapes: {@code structuredContent} for
     * the machine and {@code content} for the model. The pairing answers are flat
     * JSON, so they are copied into both here.
     */
    private String toolReply(Object id, JSONObject r) {
        try {
            if (!r.has("structuredContent")) {
                JSONObject sc = new JSONObject();
                java.util.Iterator<String> it = r.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!"content".equals(k) && !"isError".equals(k)) {
                        sc.put(k, r.opt(k));
                    }
                }
                r.put("structuredContent", sc);
            }
            if (!r.has("content")) {
                r.put("content", new JSONArray().put(new JSONObject()
                        .put("type", "text").put("text", r.optJSONObject("structuredContent") == null
                                ? r.toString(2) : r.optJSONObject("structuredContent").toString(2))));
            }
            if (!r.has("isError")) {
                r.put("isError", false);
            }
        } catch (JSONException ignored) {
        }
        return result(id, r);
    }

    /** Answer to "give me the pairing key": waiting / issued / taken. */
    private String pairReply(Object id, String fromIp, boolean loopback) {
        long now = System.currentTimeMillis();
        synchronized (pairSeen) {
            pairSeen.put(fromIp, now);
        }
        try {
            JSONObject r = new JSONObject();
            r.put("your_ip", fromIp);
            r.put("port", port);
            if (windowLeft() <= 0 || pairedIp == null || pairedIp.isEmpty()) {
                r.put("state", "waiting");
                r.put("hint", "The user has to open Settings > MCP in the zigEther app, "
                        + "pick this host from the access requests and press start. "
                        + "Poll again in 5-8 seconds.");
                return toolReply(id, r);
            }
            if (loopback || pairedIp.equals(fromIp)) {
                r.put("state", "issued");
                r.put("key", sessionKey);
                r.put("expires_sec", windowLeft());
                r.put("minutes", sessionMinutes);
                r.put("url", url());
                r.put("hint", "Pass this key as the \"key\" argument of every other tool "
                        + "(the X-MCP-Key header works too). Ask for more time with "
                        + "zigether_extend before it runs out.");
                return toolReply(id, r);
            }
            r.put("state", "taken");
            r.put("holder", pairedIp);
            r.put("hint", "The key is issued to another host. Ask the user to finish that "
                    + "session or to start a new one for this address.");
            return toolReply(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "pair: " + e.getMessage());
        }
    }

    /** "I need more time": raises the flag the session window reacts to. */
    private String extendReply(Object id, String fromIp, boolean loopback, JSONObject args) {
        try {
            JSONObject r = new JSONObject();
            if (windowLeft() <= 0) {
                r.put("state", "expired");
                r.put("hint", "The session is over. Ask the user to start a new one.");
                return toolReply(id, r);
            }
            if (!loopback && pairedIp != null && !pairedIp.isEmpty()
                    && !pairedIp.equals(fromIp)) {
                r.put("state", "denied");
                r.put("hint", "This session belongs to " + pairedIp + ".");
                return toolReply(id, r);
            }
            extendAskedAt = System.currentTimeMillis();
            log("extend requested");
            boolean shown = windowVisible;
            r.put("state", "asked");
            r.put("left_sec", windowLeft());
            r.put("shown", shown);
            r.put("tell_user", !shown);
            r.put("hint", shown
                    ? "The device shows the request and highlights the extend buttons "
                            + "(5, 15 or 30 minutes)."
                    : "The session window is closed on the device: tell the user in chat "
                            + "that they have to open Settings > MCP and extend.");
            return toolReply(id, r);
        } catch (JSONException e) {
            return error(id, -32603, "extend: " + e.getMessage());
        }
    }

    private static String result(Object id, JSONObject r) {
        try {
            JSONObject o = new JSONObject();
            o.put("jsonrpc", "2.0");
            o.put("id", id == null ? JSONObject.NULL : id);
            // both eras: the old clients ignore the field, the code stops caring
            if (!r.has("resultType")) {
                r.put("resultType", "complete");
            }
            JSONObject meta = r.optJSONObject("_meta");
            if (meta == null) {
                meta = new JSONObject();
                r.put("_meta", meta);
            }
            if (!meta.has("io.modelcontextprotocol/serverInfo")) {
                meta.put("io.modelcontextprotocol/serverInfo", serverInfo());
            }
            o.put("result", r);
            return o.toString();
        } catch (JSONException e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,"
                    + "\"message\":\"encode\"}}";
        }
    }

    private static String error(Object id, int code, String message) {
        return error(id, code, message, null);
    }

    private static String error(Object id, int code, String message, JSONObject data) {
        try {
            JSONObject e = new JSONObject();
            e.put("code", code);
            e.put("message", message);
            if (data != null) {
                e.put("data", data);
            }
            JSONObject o = new JSONObject();
            o.put("jsonrpc", "2.0");
            o.put("id", id == null ? JSONObject.NULL : id);
            o.put("error", e);
            return o.toString();
        } catch (JSONException ex) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,"
                    + "\"message\":\"encode\"}}";
        }
    }

    // ------------------------------------------------------------------ tools

    /** One entry of tools/list: name, description, JSON schema, category, runner. */
    private interface Runner {
        JSONObject run(Context app, JSONObject args) throws Exception;
    }

    private static final class Tool {
        final String name;
        final String description;
        final String category;
        final JSONObject schema;
        final Runner runner;

        Tool(String name, String category, String description, String schemaJson, Runner r) {
            this.name = name;
            this.category = category;
            this.description = "[" + category + "] " + description;
            JSONObject s;
            try {
                s = new JSONObject(schemaJson);
            } catch (JSONException e) {
                s = new JSONObject();
            }
            this.schema = s;
            this.runner = r;
        }

        JSONObject run(Context app, JSONObject args) throws Exception {
            return runner.run(app, args);
        }
    }

    private static final Tool[] TOOLS = new Tool[]{
            new Tool("zigether_pair", "pairing",
                    "Ask for the pairing key. Call this every 5-8 seconds until it answers "
                            + "\"issued\" - the user has to pick this host from the access "
                            + "requests on the device first. Answers {state:waiting} while "
                            + "nobody started a session, {state:issued, key, expires_sec} for "
                            + "the chosen host, or {state:taken, holder} for any other. Works "
                            + "without a session key; LAN only.",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> {
                        throw new IllegalStateException("handled before the tool table");
                    }),
            new Tool("zigether_extend", "pairing",
                    "Ask the user for more time in the current session (they see a request "
                            + "on the device and can extend by 5, 15 or 30 minutes). Answer "
                            + "carries shown/tell_user: when shown is false the window is "
                            + "closed and you have to tell the user in chat.",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> {
                        throw new IllegalStateException("handled before the tool table");
                    }),
            new Tool("zigether_state", "read-only",
                    "Tunnel state: numeric state, localized label, detail line, assigned IP and "
                            + "mask, ip mode, gateway, DNS, split subnet, route list the app "
                            + "asked for, rx/tx bytes and speeds, MCP window state.",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> toolState(app)),
            new Tool("zigether_get_profile", "read-only",
                    "Saved connection profile without the password (password_set says whether "
                            + "one is stored). Field names match the phone web form. profile "
                            + "picks one by id (p1..p5) or name; without it the active profile "
                            + "is returned.",
                    "{\"type\":\"object\",\"properties\":{\"profile\":{\"type\":\"string\"}}}",
                    (app, args) -> toolGetProfile(app, args)),
            new Tool("zigether_apps", "read-only",
                    "Installed apps the per-app picker can offer - the same list the phone screen "
                            + "shows, from the same code. Returns label, package and system flag "
                            + "for every user app with a launcher icon (plus whatever else the "
                            + "system keeps visible); includeSystem adds the system apps, filter "
                            + "matches label or package, limit caps the rows. Also returns the "
                            + "profile's appMode and its allow/block lists, so the answer can be "
                            + "turned into zigether_set_profile(appMode=allow|block, "
                            + "appsAllow=\"pkg1,pkg2\") directly; the list is the same before and "
                            + "after the tunnel comes up.",
                    "{\"type\":\"object\",\"properties\":{"
                            + "\"profile\":{\"type\":\"string\"},"
                            + "\"includeSystem\":{\"type\":\"boolean\"},"
                            + "\"filter\":{\"type\":\"string\"},"
                            + "\"limit\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":2000}}}",
                    (app, args) -> toolApps(app, args)),
            new Tool("zigether_set_profile", "mutation",
                    "Save profile fields. Same contract as the phone web form: camelCase keys, "
                            + "booleans as true/false, ipMode static|dhcp, noUdp instead of "
                            + "udpAccel. Missing keys retain their values. Set passwords and PEM locally. "
                            + "With stored credentials, edit destination and trust on the device. Per-app routing: appMode off|allow|block plus "
                            + "appsAllow / appsBlock as comma-separated packages (take them from "
                            + "zigether_apps); they apply on the next connect.",
                    "{\"type\":\"object\",\"properties\":{"
                            + "\"profile\":{\"type\":\"string\"},"
                            + "\"server\":{\"type\":\"string\"},\"port\":{\"type\":\"integer\"},"
                            + "\"user\":{\"type\":\"string\"},"
                            + "\"hub\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},"
                            + "\"ipMode\":{\"type\":\"string\",\"enum\":[\"dhcp\",\"static\"]},"
                            + "\"staticIp\":{\"type\":\"string\"},\"staticMask\":{\"type\":\"string\"},"
                            + "\"staticGw\":{\"type\":\"string\"},\"splitTunnel\":{\"type\":\"boolean\"},"
                            + "\"splitNet\":{\"type\":\"string\"},\"mtu\":{\"type\":\"integer\"},"
                            + "\"maxConn\":{\"type\":\"integer\"},\"halfDuplex\":{\"type\":\"boolean\"},"
                            + "\"compress\":{\"type\":\"boolean\"},\"noUdp\":{\"type\":\"boolean\"},"
                            + "\"reconnect\":{\"type\":\"boolean\"},\"autoconnect\":{\"type\":\"boolean\"},"
                            + "\"dns\":{\"type\":\"string\"},\"authMode\":{\"type\":\"integer\"},"
                            + "\"language\":{\"type\":\"string\"},"
                            + "\"appMode\":{\"type\":\"string\",\"enum\":[\"off\",\"allow\",\"block\"]},"
                            + "\"appsAllow\":{\"type\":\"string\"},\"appsBlock\":{\"type\":\"string\"},"
                            + "\"include4\":{\"type\":\"string\"},\"exclude4\":{\"type\":\"string\"},"
                            + "\"routingMode\":{\"type\":\"string\",\"enum\":[\"all\",\"only\",\"except\"]}}}",
                    (app, args) -> toolSetProfile(app, args)),
            new Tool("zigether_profiles", "mutation",
                    "List, create or delete connection profiles. action=list (default) | create "
                            + "| delete; profile identifies one by id (p1..p5) or name. Names "
                            + "must match ^[A-Za-z0-9][A-Za-z0-9_-]{0,11}$ and be unique; at "
                            + "most 5 profiles. A connected profile cannot be deleted or "
                            + "edited - disconnect first.",
                    "{\"type\":\"object\",\"properties\":{\"action\":{\"type\":\"string\","
                            + "\"enum\":[\"list\",\"create\",\"delete\"]},"
                            + "\"profile\":{\"type\":\"string\"}}}",
                    (app, args) -> toolProfiles(app, args)),
            new Tool("zigether_connect", "mutation",
                    "Connect the named saved profile (default: active). Never replaces another live profile.",
                    "{\"type\":\"object\",\"properties\":{\"profile\":{\"type\":\"string\"}}}",
                    (app, args) -> toolConnect(app, args)),
            new Tool("zigether_disconnect", "mutation",
                    "Tear the tunnel down.", "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> toolDisconnect(app)),
            new Tool("zigether_logs", "read-only",
                    "Tail of the app log (logcat mirror), newest last. Also says whether an MCP "
                            + "agent has already called a tool in this window.",
                    "{\"type\":\"object\",\"properties\":{\"lines\":{\"type\":\"integer\","
                            + "\"minimum\":1,\"maximum\":400,\"default\":100}}}",
                    (app, args) -> toolLogs(args)),
            new Tool("zigether_routes", "diagnostics",
                    "Routing verdict: what the app asked VpnService to route, what the kernel has "
                            + "on tun, and whether the tun address and the split subnet agree. "
                            + "Works with the tunnel down.",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> toolRoutes(app)),
            new Tool("zigether_interfaces", "diagnostics",
                    "Everything about addressing: per-interface IPs with prefix/network/mask/MAC, the "
                            + "session address and mask, the gateway and DNS from the server, the "
                            + "default network and the physical (non-VPN) network with their DNS. "
                            + "Fields that cannot be read are listed under \"unknown\".",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> toolInterfaces(app)),
            new Tool("zigether_ping", "diagnostics",
                    "ICMP echo through whatever routing the app has (works with the tunnel down too). "
                            + "host=\"gateway\" pings the VPN gateway; reports the resolved address, "
                            + "RTTs, loss and whether the tunnel was up. Always callable; on a ROM "
                            + "that denies ping sockets to apps it answers with icmp_denied and "
                            + "inconclusive instead of a fake 100% loss.",
                    "{\"type\":\"object\",\"properties\":{\"host\":{\"type\":\"string\"},"
                            + "\"count\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10,"
                            + "\"default\":3}},\"required\":[\"host\"]}",
                    (app, args) -> toolPing(args)),
            new Tool("zigether_tcp_probe", "diagnostics",
                    "TCP connect to host:port through whatever route the device uses - the usual "
                            + "check for SMB (445/139) inside the VPN.",
                    "{\"type\":\"object\",\"properties\":{\"host\":{\"type\":\"string\"},"
                            + "\"port\":{\"type\":\"integer\"},\"timeout_ms\":{\"type\":\"integer\","
                            + "\"default\":3000}},\"required\":[\"host\",\"port\"]}",
                    (app, args) -> toolTcpProbe(args)),
            new Tool("zigether_arp", "diagnostics",
                    "Neighbour (ARP) table: which hosts answered on the directly attached "
                            + "networks, with MAC and interface. Honest about being "
                            + "unavailable on newer Android (procfs closed for apps).",
                    "{\"type\":\"object\",\"properties\":{}}",
                    (app, args) -> toolArp()),
            new Tool("zigether_http", "diagnostics",
                    "Fetch a URL through whatever route the device uses (curl-like): status, "
                            + "elapsed ms, byte count and the first bytes of the body. An "
                            + "independent probe, not a replacement for zigether_ping - it tells "
                            + "whether the application path works, ICMP tells whether the host "
                            + "answers at the network layer; both are always available.",
                    "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"},"
                            + "\"method\":{\"type\":\"string\",\"enum\":[\"GET\",\"HEAD\",\"POST\"]},"
                            + "\"timeout_ms\":{\"type\":\"integer\",\"default\":5000},"
                            + "\"max_bytes\":{\"type\":\"integer\",\"default\":2048}},"
                            + "\"required\":[\"url\"]}",
                    (app, args) -> toolHttp(args)),
            new Tool("zigether_server_check", "diagnostics",
                    "Is the SoftEther server from the profile alive: DNS resolve plus TCP to "
                            + "server:port. Works with the tunnel down.",
                    "{\"type\":\"object\",\"properties\":{\"host\":{\"type\":\"string\"},"
                            + "\"port\":{\"type\":\"integer\"}}}",
                    (app, args) -> toolServerCheck(app, args)),
            new Tool("zigether_metrics", "mutation",
                    "Prometheus endpoint control (port 9710, LAN only, no auth). action=status "
                            + "(default) | enable | disable. The same switch as Settings -> "
                            + "Metrics: enable binds the listener now and stores the preference, "
                            + "disable closes it and clears the preference. Answers {ok, enabled, "
                            + "pref, port, url, names}: enabled is the live listener, pref is "
                            + "the stored switch. A bind failure answers ok:false with "
                            + "error=bind_failed instead of a silent no-op.",
                    "{\"type\":\"object\",\"properties\":{\"action\":{\"type\":\"string\","
                            + "\"enum\":[\"status\",\"enable\",\"disable\"]}}}",
                    (app, args) -> toolMetrics(app, args)),
    };

    private static JSONObject toolState(Context app) throws JSONException {
        JSONObject r = new JSONObject();
        int st = SeVpnService.sState;
        r.put("s", st);
        r.put("state", SeVpnService.stateName(st));
        r.put("connected", st == SeVpnService.STATE_CONNECTED);
        r.put("detail", SeVpnService.sDetail == null ? "" : SeVpnService.sDetail);
        String ip = SeVpnService.sIp == null ? "" : SeVpnService.sIp;
        r.put("ip", ip);
        r.put("prefix", SeVpnService.sPrefix);
        r.put("net", ipv4Network(ip, SeVpnService.sPrefix));
        String liveId = SeVpnService.profileId();
        Profile prof = Profiles.load(app, liveId == null || liveId.isEmpty()
                ? Profiles.activeId(app) : liveId);
        r.put("ip_mode", prof.ipMode == Profile.IP_STATIC ? "static" : "dhcp");
        r.put("gateway", SeVpnService.sGw == null ? "" : SeVpnService.sGw);
        r.put("dns", SeVpnService.sDns == null ? "" : SeVpnService.sDns);
        r.put("split_tunnel", prof.splitTunnel);
        r.put("split_net", prof.splitNet);
        // Extended parameters (TO-18, PAR-11): read-only view
        r.put("routing_mode", Profile.routingModeName(prof.routingMode));
        r.put("include4", prof.include4);
        r.put("exclude4", prof.exclude4);
        r.put("app_mode", Profile.appModeName(prof.appMode));
        r.put("app_count_allow", NetLists.splitPackages(prof.appsAllow).size());
        r.put("app_count_block", NetLists.splitPackages(prof.appsBlock).size());
        r.put("inner_mac", SeVpnService.sInnerMac == null ? "" : SeVpnService.sInnerMac);
        r.put("routes_requested", new JSONArray(SeVpnService.sRoutes));
        r.put("rx", SeVpnService.sRx);
        r.put("tx", SeVpnService.sTx);
        // Dead channel (LIFE-12/13): tunnel up, nothing comes back. Counters plus
        // the thresholds this profile really runs with, so an agent can tell a
        // recovered session from one that gave up.
        JSONObject dead = new JSONObject();
        dead.put("heals", SeVpnService.sDeadChannelHealsTotal);
        dead.put("giveups", SeVpnService.sDeadChannelGiveupsTotal);
        dead.put("last_at", SeVpnService.sDeadChannelLastAt);
        dead.put("window_s", prof.deadWindowSec);
        dead.put("cooldown_s", prof.deadCooldownSec);
        dead.put("max_heals", prof.deadMaxHeals);
        r.put("dead_channel", dead);
        r.put("rx_speed", SeVpnService.sRxSpeed);
        r.put("tx_speed", SeVpnService.sTxSpeed);
        r.put("label", ConfigServer.statusLabel(app, st));
        JSONObject mcp = new JSONObject();
        mcp.put("activated", windowActive());
        mcp.put("left_sec", windowLeftSec());
        mcp.put("agent_connected", agentLastCallAt() > 0);
        mcp.put("last_tool", agentLastTool());
        mcp.put("last_from", agentLastFrom());
        r.put("mcp", mcp);
        r.put("profile", new JSONObject()
                .put("id", prof.id).put("name", prof.name));
        JSONObject metrics = new JSONObject();
        metrics.put("enabled", MetricsServer.running());
        metrics.put("pref", AppPrefs.metrics(app));
        metrics.put("port", MetricsServer.PORT);
        String metricsUrl = MetricsServer.url(app);
        metrics.put("url", metricsUrl == null ? JSONObject.NULL : metricsUrl);
        JSONArray names = new JSONArray();
        for (String n : MetricsServer.METRIC_NAMES) {
            names.put(n);
        }
        metrics.put("names", names);
        r.put("metrics", metrics);
        return r;
    }

    /**
     * MCP-28 / MET-10: the Settings -> Metrics switch for an agent. The window
     * gate is already enforced by toolsCall before the runner runs; this method
     * flips the same app preference the checkbox uses and reports the live
     * listener separately from the stored preference, so "pref on but process
     * restarted" cannot masquerade as an open port.
     */
    private static JSONObject toolMetrics(Context app, JSONObject args) throws JSONException {
        String action = args.optString("action", "status");
        action = action == null ? "status" : action.trim().toLowerCase(Locale.US);
        if (action.isEmpty()) {
            action = "status";
        }
        JSONObject r = new JSONObject();
        if ("enable".equals(action)) {
            MetricsServer started = MetricsServer.start(app);
            if (started == null) {
                r.put("ok", false);
                r.put("error", "bind_failed");
                r.put("detail", MetricsServer.lastError());
                r.put("hint", "port " + MetricsServer.PORT + " is busy or not permitted; "
                        + "check the app log");
            } else {
                r.put("ok", true);
                r.put("enabled", true);
            }
        } else if ("disable".equals(action)) {
            AppPrefs.setMetrics(app, false);
            MetricsServer.stop();
            r.put("ok", true);
            r.put("enabled", false);
        } else if ("status".equals(action)) {
            r.put("ok", true);
        } else {
            r.put("ok", false);
            r.put("error", "unknown_action");
            r.put("hint", "action must be status, enable or disable");
        }
        if (!r.has("enabled")) {
            r.put("enabled", MetricsServer.running());
        }
        r.put("pref", AppPrefs.metrics(app));
        r.put("port", MetricsServer.PORT);
        String url = MetricsServer.url(app);
        r.put("url", url == null ? JSONObject.NULL : url);
        JSONArray names = new JSONArray();
        for (String n : MetricsServer.METRIC_NAMES) {
            names.put(n);
        }
        r.put("names", names);
        return r;
    }

    /** Id for an id-or-name argument; the active profile when it is absent. */
    static String resolveProfileId(Context app, JSONObject args) throws Exception {
        String want = args == null ? "" : args.optString("profile", "");
        if (want == null || want.trim().isEmpty()) {
            return Profiles.activeId(app);
        }
        want = want.trim();
        for (String id : Profiles.ids(app)) {
            if (id.equals(want) || want.equals(Profiles.load(app, id).name)) {
                return id;
            }
        }
        throw new Exception("unknown profile: " + want);
    }

    private static boolean isLive(String id) {
        return SeVpnService.busy() && id != null && id.equals(SeVpnService.profileId());
    }

    private static JSONObject toolProfiles(Context app, JSONObject args) throws Exception {
        synchronized (Profiles.class) { return toolProfilesLocked(app, args); }
    }

    private static JSONObject toolProfilesLocked(Context app, JSONObject args) throws Exception {
        String action = args.optString("action", "list");
        JSONObject r = new JSONObject();
        if ("create".equals(action)) {
            if (Profiles.count(app) >= Profiles.MAX) {
                throw new Exception("limit of " + Profiles.MAX + " profiles reached");
            }
            Profile created = Profiles.create(app);
            if (created == null) throw new Exception("profile creation failed");
            ConfigServer.bumpRevision();
            r.put("created", created.id);
            r.put("name", created.name);
        } else if ("delete".equals(action)) {
            String id = resolveProfileId(app, args);
            if (isLive(id)) {
                throw new Exception("profile connected: disconnect first");
            }
            if (Profiles.count(app) <= 1) {
                throw new Exception("the last profile is reset, not deleted");
            }
            if (!Profiles.delete(app, id)) throw new Exception("profile delete failed");
            ConfigServer.bumpRevision();
            r.put("deleted", id);
        }
        JSONArray list = new JSONArray();
        for (String id : Profiles.ids(app)) {
            Profile p = Profiles.load(app, id);
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", p.name);
            o.put("active", id.equals(Profiles.activeId(app)));
            o.put("connected", isLive(id));
            o.put("autoconnect", p.autoconnect);
            o.put("server", p.server);
            list.put(o);
        }
        r.put("profiles", list);
        r.put("active", Profiles.activeId(app));
        r.put("limit", Profiles.MAX);
        return r;
    }

    private static JSONObject toolGetProfile(Context app, JSONObject args) throws Exception {
        Profile p = Profiles.load(app, resolveProfileId(app, args));
        JSONObject r = new JSONObject();
        for (Map.Entry<String, Object> e : ProfileForm.visible(p).entrySet()) {
            r.put(e.getKey(), e.getValue());
        }
        return r;
    }

    /**
     * PAR-14 for agents: the very list the picker draws, plus what the profile
     * already filters - so an agent can say "route only these two" without
     * guessing package names it cannot see.
     */
    private static JSONObject toolApps(Context app, JSONObject args) throws Exception {
        boolean includeSystem = args.optBoolean("includeSystem", false);
        String filter = args.optString("filter", "").trim().toLowerCase(Locale.US);
        int limit = args.optInt("limit", 0);
        List<AppList.Item> all = AppList.items(app);
        int[] counts = AppList.counts(all);
        JSONArray rows = new JSONArray();
        int matched = 0;
        for (AppList.Item it : all) {
            if (it.system && !includeSystem) {
                continue;
            }
            if (!filter.isEmpty() && !it.label.toLowerCase(Locale.US).contains(filter)
                    && !it.pkg.toLowerCase(Locale.US).contains(filter)) {
                continue;
            }
            matched++;
            if (limit > 0 && rows.length() >= limit) {
                continue;
            }
            JSONObject row = new JSONObject();
            row.put("label", it.label);
            row.put("package", it.pkg);
            if (it.system) {
                row.put("system", true);
            }
            rows.put(row);
        }
        Profile p = Profiles.load(app, resolveProfileId(app, args));
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("self", app.getPackageName());
        // the counter on the phone screen with "system apps" off
        r.put("user_total", counts[0]);
        r.put("system_total", counts[1]);
        r.put("matched", matched);
        r.put("apps", rows);
        r.put("id", p.id);
        r.put("name", p.name);
        r.put("appMode", Profile.appModeName(p.appMode));
        r.put("appsAllow", new JSONArray(NetLists.splitPackages(p.appsAllow)));
        r.put("appsBlock", new JSONArray(NetLists.splitPackages(p.appsBlock)));
        // PAR-10/PAR-15: names that will be dropped on connect are worth seeing
        List<String> missing = AppList.missing(all, p.appsAllow);
        for (String pkg : AppList.missing(all, p.appsBlock)) {
            if (!missing.contains(pkg)) {
                missing.add(pkg);
            }
        }
        if (!missing.isEmpty()) {
            r.put("missing", new JSONArray(missing));
        }
        r.put("hint", "zigether_set_profile with appMode=allow|block and appsAllow/appsBlock"
                + " takes effect on the next connect");
        return r;
    }

    private static JSONObject toolSetProfile(Context app, JSONObject args) throws Exception {
        synchronized (Profiles.class) { return toolSetProfileLocked(app, args); }
    }

    private static JSONObject toolSetProfileLocked(Context app, JSONObject args) throws Exception {
        Map<String, String> f = new java.util.LinkedHashMap<String, String>();
        java.util.Iterator<String> it = args.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = args.opt(k);
            if (v == null || v == JSONObject.NULL) {
                continue;
            }
            if (v instanceof Boolean) {
                f.put(k, ((Boolean) v) ? "on" : "");
            } else {
                f.put(k, String.valueOf(v));
            }
        }
        String id = resolveProfileId(app, args);
        if (isLive(id)) {
            JSONObject busy = new JSONObject();
            busy.put("error", "profile connected");
            busy.put("hint", "disconnect, update, connect");
            busy.put("id", id);
            return busy;
        }
        String denial = RemoteProfilePolicy.check(Profiles.load(app, id), f, false);
        if (denial != null) { return new JSONObject().put("ok", false).put("error", denial); }
        Profile p = ProfileForm.save(app, id, f);
        // the form on screen must show what the agent just wrote
        ConfigServer.bumpRevision();
        if (f.containsKey("language")) {
            ConfigServer.bumpLangVersion();
        }
        JSONObject r = new JSONObject();
        r.put("ok", true);
        String wantName = f.get("name");
        if (wantName != null && !wantName.trim().isEmpty()
                && !wantName.trim().equals(p.name)) {
            r.put("ok", false);
            r.put("error", "invalid or duplicate name");
            r.put("hint", "1-12 chars from [A-Za-z0-9_-], unique, not starting with -");
        }
        for (Map.Entry<String, Object> e : ProfileForm.visible(p).entrySet()) {
            r.put(e.getKey(), e.getValue());
        }
        // surface the same warning the page shows
        if (p.server == null || p.server.trim().isEmpty()) {
            r.put("warn", "server is empty");
        }
        return r;
    }

    private static JSONObject toolConnect(Context app, JSONObject args) throws Exception {
        JSONObject r = new JSONObject();
        final Profile target;
        synchronized (Profiles.class) { target = Profiles.load(app, resolveProfileId(app, args)); }
        if (SeVpnService.busy() && !target.id.equals(SeVpnService.profileId())) {
            return r.put("ok", false).put("error", "another_profile_connected");
        }
        boolean needPermission = false;
        try {
            needPermission = VpnService.prepare(app) != null;
        } catch (Throwable ignored) {
        }
        if (needPermission) {
            r.put("ok", false);
            r.put("error", "need_permission");
            r.put("hint", "open the zigEther app once and accept the system VPN dialog");
            return r;
        }
        app.startService(SeVpnService.connectIntent(app, target.id, target.storedRevision, null));
        r.put("ok", true);
        r.put("state", SeVpnService.stateName(SeVpnService.sState));
        return r;
    }

    private static JSONObject toolDisconnect(Context app) throws Exception {
        app.startService(new Intent(app, SeVpnService.class)
                .setAction(SeVpnService.ACTION_DISCONNECT));
        JSONObject r = new JSONObject();
        r.put("ok", true);
        return r;
    }

    private static JSONObject toolLogs(JSONObject args) throws JSONException {
        int lines = args.optInt("lines", 100);
        if (lines < 1) {
            lines = 1;
        }
        if (lines > 400) {
            lines = 400;
        }
        JSONObject r = new JSONObject();
        r.put("lines", lines);
        r.put("text", LogSink.tail(lines));
        r.put("agent_connected", agentLastCallAt() > 0);
        r.put("last_call_at", agentLastCallAt());
        return r;
    }

    private static JSONObject toolRoutes(Context app) throws Exception {
        JSONObject r = new JSONObject();
        JSONArray requested = new JSONArray();
        for (String s : SeVpnService.sRoutes) {
            requested.put(s);
        }
        r.put("requested", requested);
        r.put("split_net", Profile.load(app).splitNet);
        r.put("platform_full_tunnel", PlatformNotes.forcesFullTunnel(app));
        r.put("platform_full_tunnel_note", PlatformNotes.forcesFullTunnel(app)
                ? "this ROM installs a default route into the tun even for a split "
                        + "profile: all traffic goes through the VPN"
                : "");
        r.put("dhcp_gateway", SeVpnService.sGw == null ? "" : SeVpnService.sGw);
        r.put("dns", SeVpnService.sDns == null ? "" : SeVpnService.sDns);

        // The framework's view of our VPN: what VpnService actually registered.
        JSONArray framework = new JSONArray();
        String tun = "";
        if (Build.VERSION.SDK_INT >= 21) {   // android.net.Network is API 21+
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    app.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                LinkProperties lp = cm.getLinkProperties(n);
                if (nc == null || lp == null
                        || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                    continue;
                }
                if (tun.isEmpty() && lp.getInterfaceName() != null) {
                    tun = lp.getInterfaceName();
                }
                for (android.net.RouteInfo ri : lp.getRoutes()) {
                    if (ri.getDestination() == null) {
                        continue;
                    }
                    framework.put(ri.getDestination().getAddress().getHostAddress()
                            + "/" + ri.getDestination().getPrefixLength());
                }
                for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                    if (la.getAddress() != null && (la.getAddress().getAddress() != null)
                            && la.getAddress().getAddress().length == 4) {
                        r.put("tun_address", la.getAddress().getHostAddress()
                                + "/" + la.getPrefixLength());
                    }
                }
            }
        } catch (Throwable t) {
            r.put("framework_error", String.valueOf(t));
        }
        }
        r.put("framework", framework);

        // The kernel's view. procfs is closed for apps on Android 10+, so this
        // is best-effort: the framework list above is the reliable source.
        JSONArray kernelTun = new JSONArray();
        try {
            List<String[]> rows = ProcNetRoute.read();
            JSONArray kernel = new JSONArray();
            for (String[] row : rows) {
                JSONObject o = new JSONObject();
                o.put("iface", row[0]);
                o.put("dest", row[1]);
                o.put("gateway", row[2]);
                int prefix = ProcNetRoute.prefix(row[3]);
                o.put("mask", row[3]);
                o.put("prefix", prefix);
                kernel.put(o);
                if (!tun.isEmpty() && tun.equals(row[0])) {
                    kernelTun.put(row[1] + "/" + prefix);
                }
            }
            r.put("kernel", kernel);
        } catch (Exception e) {
            r.put("kernel_error", "procfs closed for apps: " + e.getMessage());
        }
        r.put("kernel_tun", kernelTun);

        // verdict: every route we asked for must show up on the VPN interface,
        // and the tun address must sit inside that subnet - the 2026-11-25 bug
        // was address 10.10.8.x with a 10.10.9.0/24 route, visible only in logcat
        JSONArray missing = new JSONArray();
        for (String want : SeVpnService.sRoutes) {
            boolean found = false;
            for (int i = 0; i < framework.length() && !found; i++) {
                found = want.equals(framework.optString(i));
            }
            for (int i = 0; i < kernelTun.length() && !found; i++) {
                found = want.equals(kernelTun.optString(i));
            }
            if (!found) {
                missing.put(want);
            }
        }
        r.put("missing", missing);
        boolean down = SeVpnService.sState != SeVpnService.STATE_CONNECTED;
        boolean ok = missing.length() == 0;
        r.put("consistent", ok);
        if (down) {
            r.put("verdict", "tunnel is down: nothing is routed right now");
        } else if (!ok) {
            r.put("verdict", "route missing: requested " + requested
                    + ", framework has " + framework + " (kernel " + kernelTun + ")");
        } else {
            r.put("verdict", "address " + r.optString("tun_address")
                    + " and routes " + framework + " agree");
        }
        return r;
    }

    private static JSONObject toolInterfaces(Context app) throws Exception {
        JSONObject r = new JSONObject();
        JSONArray unknown = new JSONArray();
        Profile p = Profile.load(app);

        // what the session has: address, mask, gateway - the first thing an
        // agent needs when "connected but nothing works"
        JSONObject ses = new JSONObject();
        ses.put("state", SeVpnService.stateName(SeVpnService.sState));
        ses.put("ip_mode", p.ipMode == Profile.IP_STATIC ? "static" : "dhcp");
        String addr = SeVpnService.sIp == null ? "" : SeVpnService.sIp.trim();
        ses.put("address", addr);
        int prefix = SeVpnService.sPrefix;
        if (addr.contains("/")) {
            try {
                prefix = Integer.parseInt(addr.substring(addr.indexOf('/') + 1));
            } catch (Exception ignored) {
            }
            addr = addr.substring(0, addr.indexOf('/'));
        }
        ses.put("prefix", prefix);
        ses.put("network", ipv4Network(addr, prefix));
        ses.put("mask", ipv4Mask(prefix));
        ses.put("gateway", SeVpnService.sGw == null ? "" : SeVpnService.sGw);
        ses.put("dns", SeVpnService.sDns == null ? "" : SeVpnService.sDns);
        ses.put("split_tunnel", p.splitTunnel);
        ses.put("split_net", p.splitNet);
        r.put("session", ses);
        if (!"0.0.0.0".equals(ses.optString("gateway"))) {
            // nothing to add: the server handed a usable gateway
        } else if (SeVpnService.sState == SeVpnService.STATE_CONNECTED) {
            unknown.put("gateway is 0.0.0.0: the server handed out none, "
                    + "so 'ping gateway' is not possible - ping a known host instead");
        }

        JSONArray ifs = new JSONArray();
        List<NetworkInterface> list = collectInterfaces();
        for (NetworkInterface ni : list) {
            JSONObject o = new JSONObject();
            o.put("name", ni.getName());
            o.put("up", ni.isUp());
            o.put("mtu", ni.getMTU());
            String mac = null;
            try {
                byte[] hw = ni.getHardwareAddress();
                if (hw != null && hw.length == 6) {
                    StringBuilder sb = new StringBuilder();
                    for (byte b : hw) {
                        if (sb.length() > 0) {
                            sb.append(':');
                        }
                        sb.append(String.format(Locale.US, "%02x", b & 0xff));
                    }
                    mac = sb.toString();
                }
            } catch (Exception ignored) {
            }
            o.put("mac", mac == null ? JSONObject.NULL : mac);
            JSONArray addrs = new JSONArray();
            boolean hasV4 = false;
            for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                InetAddress a = ia.getAddress();
                if (a == null) {
                    continue;
                }
                JSONObject ao = new JSONObject();
                ao.put("addr", a.getHostAddress());
                ao.put("prefix", ia.getNetworkPrefixLength());
                byte[] raw = a.getAddress();
                if (raw != null && raw.length == 4) {
                    hasV4 = true;
                    ao.put("family", "ipv4");
                    ao.put("network", ipv4Network(a.getHostAddress(),
                            ia.getNetworkPrefixLength()));
                    ao.put("mask", ipv4Mask(ia.getNetworkPrefixLength()));
                    if (ia.getBroadcast() != null) {
                        ao.put("broadcast", ia.getBroadcast().getHostAddress());
                    }
                } else {
                    ao.put("family", "ipv6");
                }
                addrs.put(ao);
            }
            o.put("addresses", addrs);
            String nm = ni.getName() == null ? "" : ni.getName();
            if (ni.isUp() && !ni.isLoopback() && !hasV4
                    && !nm.startsWith("p2p") && !nm.startsWith("dummy")
                    && !nm.startsWith("tun")) {
                // p2p0 (Wi-Fi Direct) and dummy* are permanently empty on most
                // devices: reporting them would only be noise for the agent
                unknown.put("interface " + nm + ": no IPv4 address");
            }
            ifs.put(o);
        }
        r.put("interfaces", ifs);

        // default network (the VPN once connected) and the physical one under it
        ConnectivityManager cm = (ConnectivityManager)
                app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (Build.VERSION.SDK_INT < 23) {
            // android.net.Network (API 21) and getActiveNetwork() (API 23)
            // do not exist on Android 4.x: report nothing instead of crashing
            // the MCP server that the whole app shares.
            r.put("default_network", JSONObject.NULL);
            r.put("physical_network", JSONObject.NULL);
            r.put("unknown", unknown);
            r.put("local_ipv4", ConfigServer.localIpv4() == null ? "" : ConfigServer.localIpv4());
            return r;
        }
        try {
            Network active = cm.getActiveNetwork();
            r.put("default_network", describeNetwork(cm, active));
        } catch (Throwable t) {
            r.put("default_network_error", String.valueOf(t));
        }
        try {
            JSONObject physical = null;
            for (Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasCapability(
                        android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                    continue;
                }
                physical = describeNetwork(cm, n);
                if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    break;
                }
            }
            r.put("physical_network", physical == null ? JSONObject.NULL : physical);
            if (physical == null) {
                unknown.put("no non-VPN network with internet access was found");
            }
        } catch (Throwable t) {
            r.put("physical_network_error", String.valueOf(t));
        }

        r.put("unknown", unknown);
        r.put("local_ipv4", ConfigServer.localIpv4() == null ? "" : ConfigServer.localIpv4());
        return r;
    }

    @android.annotation.TargetApi(21)   // android.net.Network is API 21+
    private static JSONObject describeNetwork(ConnectivityManager cm, Network n)
            throws JSONException {
        JSONObject d = new JSONObject();
        if (n == null) {
            d.put("present", false);
            return d;
        }
        LinkProperties lp = cm.getLinkProperties(n);
        android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
        NetworkInfo ni = cm.getNetworkInfo(n);
        d.put("present", true);
        d.put("type", ni == null || ni.getTypeName() == null ? "" : ni.getTypeName());
        d.put("interface", lp == null || lp.getInterfaceName() == null
                ? "" : lp.getInterfaceName());
        boolean vpn = nc != null
                && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
        d.put("is_vpn", vpn);
        JSONArray dns = new JSONArray();
        JSONArray addrs = new JSONArray();
        JSONArray routes = new JSONArray();
        if (lp != null) {
            for (InetAddress a : lp.getDnsServers()) {
                dns.put(a.getHostAddress());
            }
            for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() != null) {
                    addrs.put(la.getAddress().getHostAddress() + "/" + la.getPrefixLength());
                }
            }
            for (android.net.RouteInfo ri : lp.getRoutes()) {
                if (ri.getDestination() != null) {
                    routes.put(ri.getDestination().getAddress().getHostAddress()
                            + "/" + ri.getDestination().getPrefixLength());
                }
            }
        }
        d.put("dns", dns);
        d.put("addrs", addrs);
        d.put("routes", routes);
        return d;
    }

    private static String ipv4Mask(int prefix) {
        if (prefix <= 0) {
            return "0.0.0.0";
        }
        if (prefix >= 32) {
            return "255.255.255.255";
        }
        long m = (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        return String.format(Locale.US, "%d.%d.%d.%d",
                (m >> 24) & 0xFF, (m >> 16) & 0xFF, (m >> 8) & 0xFF, m & 0xFF);
    }

    private static String ipv4Network(String addr, int prefix) {
        if (addr == null || addr.isEmpty()) {
            return "";
        }
        try {
            String[] p = addr.split("\\.");
            if (p.length != 4) {
                return "";
            }
            long v = 0;
            for (String part : p) {
                v = (v << 8) | (Long.parseLong(part) & 0xFF);
            }
            long mask = prefix <= 0 ? 0L : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
            long net = v & mask;
            return String.format(Locale.US, "%d.%d.%d.%d",
                    (net >> 24) & 0xFF, (net >> 16) & 0xFF, (net >> 8) & 0xFF, net & 0xFF)
                    + "/" + prefix;
        } catch (Exception e) {
            return "";
        }
    }

    private static JSONObject toolPing(JSONObject args) throws Exception {
        String host = args.optString("host", "").trim();
        int count = args.optInt("count", 3);
        if (count < 1) {
            count = 1;
        }
        if (count > 10) {
            count = 10;
        }
        JSONObject r = new JSONObject();
        if ("gateway".equalsIgnoreCase(host)) {
            host = SeVpnService.sGw == null ? "" : SeVpnService.sGw;
            if (host.isEmpty() || "0.0.0.0".equals(host)) {
                r.put("host", "gateway");
                r.put("ok", false);
                r.put("error", "the server handed out no gateway (0.0.0.0) - "
                        + "ping a known host inside the VPN instead");
                return r;
            }
        }
        if (host.isEmpty()) {
            r.put("ok", false);
            r.put("error", "host is required (use 'gateway' for the VPN gateway)");
            return r;
        }
        r.put("host", host);
        r.put("tunnel_up", Diag.tunnelUp());
        // The echo goes out through whatever routing the app has; that is the
        // interesting question when "connected but nothing answers"
        try {
            r.put("resolved", InetAddress.getByName(host).getHostAddress());
        } catch (Exception e) {
            r.put("ok", false);
            r.put("error", "cannot resolve: " + e.getMessage());
            return r;
        }
        JSONArray rtts = new JSONArray();
        int ok = 0;
        int lastCode = 0;
        for (int i = 0; i < count; i++) {
            int rtt = SeNative.ping(host, 2000);
            // a negative value is the engine's error code, not a round trip: keeping it in
            // rtts made "0 received" look like a 4 ms reply
            if (rtt >= 0) {
                rtts.put(rtt);
                ok++;
            } else {
                lastCode = rtt;
            }
        }
        boolean icmpAllowed = Diag.icmpAllowed();
        r.put("rtts", rtts);
        r.put("ok", ok > 0);
        r.put("received", ok);
        r.put("sent", count);
        r.put("loss_percent", (count - ok) * 100 / count);
        r.put("icmp_allowed", icmpAllowed);
        if (lastCode != 0 && ok == 0) {
            r.put("ping_code", lastCode);
        }
        if (!icmpAllowed) {
            // The probe stays available: on a ROM that denies ping sockets to apps it simply
            // cannot answer for the path, and saying so beats reporting a fake 100% loss.
            r.put("icmp_denied", true);
            r.put("inconclusive", true);
            r.put("hint", "this ROM denies raw ICMP to apps (net.ipv4.ping_group_range), so "
                    + "these numbers say nothing about the host or the route. Prove the path "
                    + "with zigether_tcp_probe or zigether_http, which do not need ICMP.");
        } else if (ok == 0) {
            r.put("hint", "no reply: check routes (zigether_routes) and the gateway; ICMP may "
                    + "also be filtered further along the path - TCP may still work, try "
                    + "zigether_tcp_probe");
        }
        return r;
    }


    /** curl-like fetch: an application-path probe, independent of zigether_ping. */
    private static JSONObject toolHttp(JSONObject args) throws Exception {
        String url = args.optString("url", "").trim();
        String method = args.optString("method", "GET").trim().toUpperCase(java.util.Locale.US);
        int timeout = Math.max(200, args.optInt("timeout_ms", 5000));
        int maxBytes = Math.min(Math.max(args.optInt("max_bytes", 2048), 0), 8192);
        // one implementation with the diagnostics "curl" button
        HttpProbe.Result p = HttpProbe.fetch(url, method, timeout, maxBytes);
        JSONObject r = new JSONObject();
        r.put("ok", p.ok);
        r.put("url", p.url);
        if (p.status > 0) {
            r.put("status", p.status);
        }
        r.put("ms", p.ms);
        if (p.bytes > 0) {
            r.put("bytes", p.bytes);
            r.put("content_type", p.contentType);
            r.put("body", p.body);
        }
        if (p.error != null && !p.error.isEmpty()) {
            r.put("error", p.error);
        }
        return r;
    }

    /** Neighbour table: who is on the directly attached networks. */
    private static JSONObject toolArp() throws Exception {
        JSONObject r = new JSONObject();
        JSONArray entries = new JSONArray();
        java.io.File f = new java.io.File("/proc/net/arp");
        if (!f.exists() || !f.canRead()) {
            r.put("ok", false);
            r.put("source", "/proc/net/arp");
            r.put("error", "not readable on this Android version (procfs is closed "
                    + "for apps since Android 10)");
            r.put("note", "nothing to show - this does not mean the network is broken");
            return r;
        }
        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
        try {
            String line = br.readLine();
            if (line != null && !line.contains("IP address")) {
                // header has changed/absent: still try to parse from here
                entries.put(parseArpLine(line));
            }
            while ((line = br.readLine()) != null) {
                JSONObject o = parseArpLine(line);
                if (o != null) {
                    entries.put(o);
                }
            }
        } finally {
            br.close();
        }
        r.put("ok", true);
        r.put("source", "/proc/net/arp");
        r.put("entries", entries);
        r.put("note", "ARP/neighbour entries exist only for directly attached "
                + "networks; hosts behind the VPN gateway never appear here");
        return r;
    }

    private static JSONObject parseArpLine(String line) {
        if (line == null || line.trim().isEmpty()) {
            return null;
        }
        String[] f = line.trim().split("\\s+");
        if (f.length < 6) {
            return null;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("ip", f[0]);
            o.put("hw_type", f[1]);
            o.put("flags", f[2]);
            o.put("mac", f[3]);
            o.put("device", f[5]);
            return o;
        } catch (JSONException e) {
            return null;
        }
    }

    private static JSONObject toolTcpProbe(JSONObject args) throws Exception {
        String host = args.optString("host", "").trim();
        int port = args.optInt("port", 0);
        int timeout = args.optInt("timeout_ms", 3000);
        if (timeout < 200) {
            timeout = 200;
        }
        if (timeout > 15000) {
            timeout = 15000;
        }
        JSONObject r = new JSONObject();
        r.put("host", host);
        r.put("port", port);
        long t0 = System.currentTimeMillis();
        Socket s = new Socket();
        try {
            protect(s);
            s.connect(new InetSocketAddress(host, port), timeout);
            r.put("ok", true);
            r.put("ms", System.currentTimeMillis() - t0);
            r.put("remote", String.valueOf(s.getInetAddress()));
        } catch (Exception e) {
            r.put("ok", false);
            r.put("ms", System.currentTimeMillis() - t0);
            r.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        return r;
    }

    private static JSONObject toolServerCheck(Context app, JSONObject args) throws Exception {
        Profile p = Profile.load(app);
        String host = args.optString("host", "").trim();
        int port = args.optInt("port", 0);
        if (host.isEmpty()) {
            host = p.server;
        }
        if (port == 0) {
            port = p.port;
        }
        JSONObject r = new JSONObject();
        r.put("host", host);
        r.put("port", port);
        JSONArray addrs = new JSONArray();
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                addrs.put(a.getHostAddress());
            }
        } catch (Exception e) {
            r.put("ok", false);
            r.put("resolve_error", String.valueOf(e));
            return r;
        }
        r.put("addresses", addrs);
        long t0 = System.currentTimeMillis();
        Socket s = new Socket();
        try {
            protect(s);
            s.connect(new InetSocketAddress(host, port), 4000);
            r.put("ok", true);
            r.put("ms", System.currentTimeMillis() - t0);
        } catch (Exception e) {
            r.put("ok", false);
            r.put("ms", System.currentTimeMillis() - t0);
            r.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        return r;
    }

    // ------------------------------------------------------------------ utils

    private static List<NetworkInterface> collectInterfaces() {
        List<NetworkInterface> list = new ArrayList<NetworkInterface>();
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            while (e != null && e.hasMoreElements()) {
                list.add(e.nextElement());
            }
        } catch (Exception ignored) {
        }
        Collections.sort(list, (a, b) -> String.valueOf(a.getName())
                .compareTo(String.valueOf(b.getName())));
        return list;
    }

    private static String firstIpv4(String iface) {
        try {
            NetworkInterface ni = NetworkInterface.getByName(iface);
            if (ni == null) {
                return null;
            }
            for (Enumeration<InetAddress> e = ni.getInetAddresses(); e.hasMoreElements(); ) {
                InetAddress a = e.nextElement();
                byte[] b = a.getAddress();
                if (b != null && b.length == 4) {
                    return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** /proc/net/route: the kernel's IPv4 main table, no root needed. */
    private static final class ProcNetRoute {

        static List<String[]> read() {
            List<String[]> out = new ArrayList<String[]>();
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.FileReader("/proc/net/route"));
                try {
                    String line = r.readLine();   // header
                    if (line != null && !line.contains("\t")) {
                        line = null;
                    }
                    while ((line = r.readLine()) != null) {
                        String[] f = line.trim().split("\\s+");
                        if (f.length < 8) {
                            continue;
                        }
                        out.add(new String[]{f[0], hexToIp(f[1]), hexToIp(f[2]),
                                hexToIp(f[7]), f[3]});
                    }
                } finally {
                    r.close();
                }
            } catch (Exception e) {
                LogSink.w(TAG, "read /proc/net/route: " + e);
            }
            return out;
        }

        /** /proc/net/route prints the address as a little-endian hex word:
         *  the LOWEST byte is the first octet ("0005A8C0" = 192.168.5.0). */
        static String hexToIp(String hex) {
            try {
                long v = Long.parseLong(hex, 16);
                return String.format(Locale.US, "%d.%d.%d.%d",
                        v & 0xFF, (v >> 8) & 0xFF, (v >> 16) & 0xFF, (v >> 24) & 0xFF);
            } catch (Exception e) {
                return "0.0.0.0";
            }
        }

        static int prefix(String mask) {
            try {
                // the caller hands us the already-converted dotted mask
                String dotted = mask.contains(".") ? mask : hexToIp(mask);
                int bits = 0;
                for (String part : dotted.split("\\.")) {
                    bits += Integer.bitCount(Integer.parseInt(part));
                }
                return bits;
            } catch (Exception e) {
                return 0;
            }
        }
    }

    // ------------------------------------------------------------------- http

    private static void respond(OutputStream out, int code, String type, String body)
            throws IOException {
        respond(out, code, type, body, null);
    }

    private static void respond(OutputStream out, int code, String type, String body,
                               String extraHeader) throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        StringBuilder head = new StringBuilder(160);
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
                .append("Content-Type: ").append(type).append("\r\n")
                .append("Content-Length: ").append(bytes.length).append("\r\n")
                .append("Cache-Control: no-store\r\n");
        if (extraHeader != null) {
            head.append(extraHeader).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 202:
                return "Accepted";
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
            case 415:
                return "Unsupported Media Type";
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
            if (sb.length() > 8192) {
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
