package io.github.dimasm61.zigether;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.VpnService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

/**
 * VPN engine host: owns the libsoftether client and the Android tun interface.
 *
 * Connect sequence (see docs/2_state.md for the rationale):
 *   1. softether_create + configure
 *   2. a pipe is handed over as the tunnel fd - no VpnService routes exist yet,
 *      so the client's own TLS connection to the server cannot loop into the tun
 *   3. softether_connect() blocks until auth + virtual DHCP are done
 *   4. the real VpnService interface is established with the DHCP-assigned
 *      address, default route and DNS, our own package is disallowed (so the
 *      control channel keeps using the physical network)
 *   5. softether_replace_tun_fd() swaps the pipe for the tun fd, then the data
 *      loop runs on its own thread
 */
public class SeVpnService extends VpnService {

    public static final String ACTION_CONNECT =
            "io.github.dimasm61.zigether.action.CONNECT";
    public static final String ACTION_DISCONNECT =
            "io.github.dimasm61.zigether.action.DISCONNECT";
    /** Sent on every state change; the QS tile and the widget listen (QSW-1). */
    public static final String ACTION_STATE_CHANGED =
            "io.github.dimasm61.zigether.action.STATE_CHANGED";

    public static final int STATE_IDLE = 0;
    public static final int STATE_CONNECTING = 1;
    public static final int STATE_CONNECTED = 2;
    public static final int STATE_ERROR = 3;
    public static final int STATE_DISCONNECTING = 4;
    /** Tunnel is down, a reconnect is scheduled (backoff). */
    public static final int STATE_RECONNECTING = 5;

    private static final String TAG = "SeVpnService";
    private static final int NOTIF_ID = 1;
    private static final String CHANNEL_ID = "vpn";
    private static final int CONNECT_TIMEOUT_MS = 20000;
    /** No native progress for this long while CONNECTING -> abandon and retry. */
    private static final int CONNECT_STALL_MS = 45000;
    private static final int WATCHDOG_TICK_MS = 5000;
    /** A tunnel that stays CONNECTED without a single inbound byte for this
     *  long is dead (a healthy session always trickles keepalives). */
    private static final long DEAD_CHANNEL_WINDOW_MS = 45000;
    /** Gap between two automatic recoveries, and the healthy time that gives
     *  the recovery budget back. */
    private static final long DEAD_CHANNEL_COOLDOWN_MS = 120000;
    /** Stop recovering (and tell the user) after this many dead streaks. */
    private static final int DEAD_CHANNEL_MAX_HEALS = 2;

    /** Last time the native side reported progress; ticks the connect watchdog. */
    private static volatile long sLastProgress = System.currentTimeMillis();

    /* process-wide snapshot polled by MainActivity */
    public static volatile int sState = STATE_IDLE;
    public static volatile String sDetail = "";
    public static volatile String sIp = "";
    public static volatile long sRx = 0;
    public static volatile long sTx = 0;

    /** Monotonic counters behind /metrics: they survive disconnect and reconnect. */
    public static volatile long sReconnectsTotal = 0;
    /** Automatic recoveries of a dead channel (tunnel up, nothing inbound). */
    public static volatile long sDeadChannelHealsTotal = 0;
    /** How often the recoveries did not stick and the app had to give up. */
    public static volatile long sDeadChannelGiveupsTotal = 0;
    /** Wall clock of the newest dead-channel event (0 = never). */
    public static volatile long sDeadChannelLastAt = 0;
    public static volatile long sErrorsTotal = 0;
    public static volatile long sRxTotal = 0;
    public static volatile long sTxTotal = 0;
    /** Profile the live tunnel belongs to; empty when nothing is up. */
    public static volatile String sProfileId = "";
    /** Its display name; survives for the tile/widget after a state flip. */
    public static volatile String sProfileName = "";
    /** Inner MAC of the newest tunnel ("AA:BB:...", empty when none). */
    public static volatile String sInnerMac = "";

    /**
     * Profile the UI is about to connect with, unsaved edits included: it is
     * written to storage only once the tunnel is really up, so a failed attempt
     * does not overwrite what the user had.
     */
    private static volatile Profile sPending;
    /** Live throughput in bit/s, recomputed by the ticker (0 when idle). */
    public static volatile long sRxSpeed = 0;
    /** What the app asked VpnService to route ("10.10.8.0/24"), newest tunnel.
     *  The kernel side of the same question lives in /proc/net/route; the MCP
     *  tool compares the two - LinkProperties reports what the framework
     *  accepted, not what we requested. */
    public static volatile java.util.List<String> sRoutes =
            java.util.Collections.emptyList();
    /** Prefix length of the assigned address (28/24/16 as the server said). */
    public static volatile int sPrefix = 0;
    /** Gateway and DNS the SoftEther server handed out ("0.0.0.0" = none). */
    public static volatile String sGw = "";
    public static volatile String sDns = "";
    public static volatile long sTxSpeed = 0;

    private volatile long handle = 0;
    /** Guards {@link #handle}: a destroyed client must never be touched again. */
    private final Object hLock = new Object();
    private volatile ParcelFileDescriptor tun = null;
    private volatile ParcelFileDescriptor[] bootstrap = null;
    private volatile Thread connectThread = null;
    private volatile Thread loopThread = null;
    private volatile boolean stopRequested = false;
    private volatile int lastNativeState = -1;
    /** Detects "CONNECTED but nothing comes back" and asks for a recovery. */
    private final DeadChannelWatchdog deadChannel = new DeadChannelWatchdog(
            DEAD_CHANNEL_WINDOW_MS, DEAD_CHANNEL_COOLDOWN_MS, DEAD_CHANNEL_MAX_HEALS);
    private volatile long lastPktsSent = -1;
    private volatile long lastPktsRecv = -1;
    private long speedTxBase = -1;
    private long speedRxBase = -1;
    private long speedAt = 0;
    private volatile boolean autoRestart = true;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean foreground = false;
    private BroadcastReceiver netReceiver;
    /** Network the live tunnel was built on (null until connected). */
    private Object lastNetwork;   // android.net.Network only exists from API 21
    /** Context bound to the UI language picked in settings. */
    private volatile Context localized;

    private void refreshLocale() {
        localized = LocaleHelper.wrapCurrent(this);
        if (sDetail == null || sDetail.isEmpty()) {
            sDetail = str(R.string.detail_idle);
        }
    }

    private Context lctx() {
        Context c = localized;
        return c != null ? c : this;
    }

    private String str(int id, Object... args) {
        return lctx().getString(id, args);
    }

    private static volatile SeVpnService sInstance;

    /** Hand the connect attempt the values from the form (saved on success). */
    static void setPending(Profile p) {
        sPending = p;
    }

    static void clearPending() {
        sPending = null;
    }

    /** The live service; libsoftether needs it to call VpnService.protect(fd). */
    static SeVpnService current() {
        return sInstance;
    }

    /**
     * True while a tunnel exists or is being brought up. The UI must not start
     * another connect in this state: two clients on one tun is what produced
     * the "Connected -> Connecting -> Connected" churn (and sometimes a broken
     * tunnel) when the form was reopened from the notification.
     */
    static boolean busy() {
        if (sInstance == null) {
            return false;
        }
        int s = sState;
        return s == STATE_CONNECTING || s == STATE_CONNECTED || s == STATE_RECONNECTING;
    }

    /**
     * A network that came back is the best moment to retry: skip the rest of
     * the backoff instead of waiting up to a minute.
     */
    private void registerNetReceiver() {
        if (netReceiver != null) {
            return;   // never double-register: the old one would leak
        }
        netReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                onNetworkEvent();
            }
        };
        IntentFilter f = new IntentFilter("android.net.conn.CONNECTIVITY_CHANGE");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(netReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(netReceiver, f);
            }
        } catch (Throwable t) {
            LogSink.w(TAG, "connectivity receiver not registered: " + t);
            netReceiver = null;
        }
    }

    private void unregisterNetReceiver() {
        BroadcastReceiver r = netReceiver;
        netReceiver = null;
        if (r != null) {
            try {
                unregisterReceiver(r);
            } catch (Throwable t) {
                LogSink.w(TAG, "receiver already unregistered: " + t);
            }
        }
    }

    /**
     * The framework keeps a VpnService alive across a network switch, but on
     * Android 6/7 the tun keeps pointing at the old network: the control
     * channel still answers (keepalives continue) while nothing is routed any
     * more. That silent half-dead state is what looked like "connected but
     * dead" in the field, so a changed underlying network forces a reconnect.
     */
    private void onNetworkEvent() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        Object cur = null;          // held as Object: the class is API 21+
        if (cm != null && Build.VERSION.SDK_INT >= 23) {
            try {
                cur = cm.getActiveNetwork();
            } catch (Throwable ignored) {
            }
        }
        boolean changed = cur != null && lastNetwork != null && !cur.equals(lastNetwork);
        LogSink.i(TAG, "network changed, state=" + stateName(sState) + " changed=" + changed);
        lastNetwork = cur;
        if (stopRequested) {
            return;
        }
        if (sState == STATE_RECONNECTING) {
            // a network that came back is the best moment to retry
            handler.removeCallbacks(reconnectTask);
            handler.post(reconnectTask);
        } else if (sState == STATE_CONNECTED && changed) {
            reconnect("underlying network changed");
        }
    }

    // ------------------------------------------------------------------ life

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        LogSink.init(this);
        refreshLocale();
        // The bench listener is OFF unless the user asked for it (AppPrefs):
        // it opens a port on every interface, so it must never be implicit.
        if (AppPrefs.benchServer(this)) {
            SpeedTest.ensureServer(getApplicationContext());
            LogSink.i(TAG, "bench server enabled by settings");
        }
        registerNetReceiver();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        LogSink.init(this);
        refreshLocale();
        String action = intent != null ? intent.getAction() : null;
        LogSink.i(TAG, "onStartCommand action=" + action + " startId=" + startId);
        if (ACTION_CONNECT.equals(action) || ACTION_DISCONNECT.equals(action)) {
            // A user action starts a new streak: give the recovery budget back.
            deadChannel.reset();
        }
        if (ACTION_DISCONNECT.equals(action)) {
            disconnectAsync();
            return START_NOT_STICKY;
        }
        if (busy()) {
            if (ACTION_CONNECT.equals(action) && sState == STATE_RECONNECTING) {
                // the user pressed Connect (maybe right after fixing the
                // profile): do not make them wait out the backoff
                LogSink.i(TAG, "connect requested while reconnecting, retrying now");
                cancelReconnect();
                long h = handle;
                if (h != 0) {
                    shutdown(h, false);
                }
                startVpnForeground(buildNotification(str(R.string.notif_connecting)));
                ensureConnecting();
                return START_STICKY;
            }
            // already up (or coming up): just make sure the notification is fresh
            LogSink.i(TAG, "connect ignored, already " + stateName(sState));
            startVpnForeground(buildNotification(sDetail));
            return START_STICKY;
        }
        startVpnForeground(buildNotification(str(R.string.notif_connecting)));
        ensureConnecting();
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        LogSink.w(TAG, "VPN permission revoked by the system");
        autoRestart = false;
        stopRequested = true;
        cancelReconnect();
        long h = handle;
        if (h != 0 && owns(h)) {
            SeNative.requestStop(h);
        }
        new Thread(() -> shutdown(h, true), "se-revoke").start();
    }

    @Override
    public void onDestroy() {
        LogSink.i(TAG, "onDestroy");
        autoRestart = false;
        stopRequested = true;
        cancelReconnect();
        long h = handle;
        if (h != 0 && owns(h)) {
            SeNative.requestStop(h);
        }
        shutdown(h, false);
        unregisterNetReceiver();
        if (sInstance == this) {
            sInstance = null;
        }
        super.onDestroy();
    }

    // --------------------------------------------------------------- connect

    private void ensureConnecting() {
        Thread t = connectThread;
        if (t != null && t.isAlive()) {
            LogSink.i(TAG, "connect already in progress");
            return;
        }
        if (handle != 0) {
            LogSink.i(TAG, "connect ignored: a client handle is still alive");
            return;
        }
        stopRequested = false;
        sLastProgress = System.currentTimeMillis();
        connectThread = new Thread(this::doConnect, "se-connect");
        connectThread.start();
        handler.removeCallbacks(connectWatchdog);
        handler.postDelayed(connectWatchdog, WATCHDOG_TICK_MS);
    }

    /**
     * A connect that stops making progress is abandoned and retried. Without it
     * the client can hang right after "TLS connected with TLSv1.3" during an
     * automatic reconnect (seen on Android 16 after Wi-Fi came back): the
     * thread stays inside softether_connect, "connect already in progress"
     * blocks every later attempt and the tunnel never returns. Manual
     * Disconnect+Connect always recovered, which is exactly what this does.
     */
    private final Runnable connectWatchdog = new Runnable() {
        @Override
        public void run() {
            if (sState != STATE_CONNECTING) {
                return;
            }
            long idle = System.currentTimeMillis() - sLastProgress;
            if (idle < CONNECT_STALL_MS) {
                handler.postDelayed(this, WATCHDOG_TICK_MS);
                return;
            }
            LogSink.e(TAG, "connect stalled for " + (idle / 1000) + " s, abandoning the client");
            Thread stuck = connectThread;
            connectThread = null;
            requestStopIfOwned();
            long h = handle;
            shutdown(h, false);
            if (stuck != null && stuck.isAlive()) {
                LogSink.w(TAG, "leaving a stuck " + stuck.getName() + " thread behind");
            }
            reconnect("connect stalled");
        }
    };

    private void doConnect() {
        // The tunnel belongs to one profile: remember which one it was started
        // for, so a switch in the UI (allowed while connected) cannot make the
        // reconnect use someone else's server.
        if (sProfileId == null || sProfileId.isEmpty()) {
            sProfileId = Profiles.activeId(this);
        }
        Profile pending = sPending;
        Profile p = pending != null && sProfileId != null && sProfileId.equals(pending.id)
                ? pending : Profiles.load(this, sProfileId);
        LogSink.i(TAG, "connect: " + p.describe()
                + (p == pending ? " (unsaved form values)" : ""));
        // The dead-channel thresholds live in the profile (Extended parameters):
        // dial this session's watchdog in before the first sample can arrive.
        deadChannel.configure(p.deadWindowSec * 1000L, p.deadCooldownSec * 1000L,
                p.deadMaxHeals);
        if (p.server.trim().isEmpty()) {
            fail(str(R.string.err_no_server));
            return;
        }
        setState(STATE_CONNECTING, str(R.string.st_creating));
        // libsoftether принимает только IP: резолвим DNS-имя средствами Android
        String serverAddr = p.server.trim();
        try {
            serverAddr = java.net.InetAddress.getByName(serverAddr).getHostAddress();
            LogSink.i(TAG, "server " + p.server + " -> " + serverAddr);
        } catch (Exception e) {
            LogSink.e(TAG, "DNS resolve failed for " + p.server, e);
            failRetry(str(R.string.err_dns_failed, p.server));
            return;
        }
        long h;
        if (p.authMode == Profile.AUTH_CERT) {
            byte[] cert = readPem(p.certPath);
            byte[] key = readPem(p.keyPath);
            if (cert == null || key == null) {
                fail(str(R.string.err_cert_missing));
                return;
            }
            LogSink.i(TAG, "auth: certificate (" + cert.length + "+" + key.length + " bytes)");
            h = SeNative.createAuth(serverAddr, p.port, p.hub.trim(), p.user, "",
                    Profile.AUTH_CERT, cert, key);
        } else if (p.authMode == Profile.AUTH_ANONYMOUS) {
            LogSink.i(TAG, "auth: anonymous");
            h = SeNative.createAuth(serverAddr, p.port, p.hub.trim(), p.user, "",
                    Profile.AUTH_ANONYMOUS, null, null);
        } else {
            h = SeNative.createAuth(serverAddr, p.port, p.hub.trim(), p.user, p.password,
                    Profile.AUTH_PASSWORD, null, null);
        }
        if (h == 0) {
            fail(str(R.string.err_create_failed));
            return;
        }
        publish(h);
        if (stopRequested) {
            // the user pressed Disconnect while the client was being created
            LogSink.i(TAG, "connect cancelled before it started");
            shutdown(h, false);
            return;
        }
        SeNative.configure(h, p.maxConn, p.halfDuplex, p.compress, p.udpAccel,
                p.reconnect, p.mtu, CONNECT_TIMEOUT_MS);

        // The engine must know the same network set the tun will get (TO-9):
        // without it the self-healing route logic would pull an excluded
        // subnet right back into the tunnel. After configure(), before connect().
        applyEngineRoutes(h, p);
        // Stable MAC by default (TO-14): neighbours keep their ARP entries.
        applyInnerMac(h, p);
        if (p.ipv6) {
            // TO-11/TO-12: the engine has no IPv6 getters in this build yet;
            // storing the settings must never endanger the IPv4 tunnel
            LogSink.w(TAG, "IPv6 requested but not available in this engine "
                    + "build: staying IPv4-only on this connect");
        }

        final boolean staticMode = p.ipMode == Profile.IP_STATIC && !p.staticIp.trim().isEmpty();
        if (staticMode) {
            // The home server has no DHCP (addresses are assigned by hand), so
            // the profile may pin the virtual address explicitly.
            SeNative.setStaticIpv4(h, p.staticIp.trim(), p.staticMask.trim(), p.staticGw.trim());
            LogSink.i(TAG, "static ip: " + p.staticIp + " mask " + p.staticMask
                    + " gw " + p.staticGw);
        } else {
            SeNative.setStaticIpv4(h, "", "", "");
        }

        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (Exception e) {
            LogSink.e(TAG, "createPipe failed", e);
            failRetry(str(R.string.err_bootstrap_failed, String.valueOf(e)));
            return;
        }
        bootstrap = pipe;
        SeNative.setTunnelFd(h, pipe[0].getFd());

        setState(STATE_CONNECTING, str(R.string.st_connecting_to, p.server, p.port));
        sLastProgress = System.currentTimeMillis();
        int rc = SeNative.connect(h);
        LogSink.i(TAG, "softether_connect rc=" + rc);
        if (!owns(h)) {
            // the watchdog abandoned this client while the call was in flight
            LogSink.w(TAG, "client abandoned during connect, dropping this attempt");
            return;
        }
        if (rc != 0) {
            if (rc == -5) {
                // AUTH_FAILED: wrong hub user, wrong auth type, or the server
                // does not trust our certificate. Retrying cannot fix that.
                fail(str(R.string.err_auth_hint, errText(rc),
                        p.hub.trim(), p.user, authModeName(p.authMode)));
            } else {
                failRetry(str(R.string.err_connect_failed, errText(rc)));
            }
            return;
        }
        if (stopRequested) {
            LogSink.i(TAG, "stop requested during connect, aborting");
            shutdown(h, true);
            return;
        }

        // SoftEther's DHCP exchange runs inside the data loop (DISCOVER/REQUEST go
        // over the control channel, not through the tun), so the loop has to run
        // before we can learn the assigned address.
        setState(STATE_CONNECTING, str(staticMode ? R.string.st_static_address : R.string.st_wait_dhcp));
        loopThread = new Thread(() -> dataLoop(h), "se-loop");
        loopThread.start();

        int ip = 0;
        int dhcpWait = staticMode ? 15 : 100; // static: just give the adapter a moment
        for (int i = 0; i < dhcpWait && !stopRequested; i++) {
            if (!owns(h)) {
                LogSink.w(TAG, "client abandoned while waiting for the address");
                return;
            }
            ip = SeNative.getAssignedIp(h);
            if (ip != 0) {
                break;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
            }
        }
        if (!owns(h)) {
            LogSink.w(TAG, "client abandoned before establishing the tunnel");
            return;
        }
        if (stopRequested) {
            LogSink.i(TAG, "stop requested while waiting for the address");
            return;
        }
        int gw = SeNative.getGatewayIp(h);
        int mask = SeNative.getAssignedMask(h);
        if (staticMode) {
            // The library applies the static address itself, but may leave the
            // mask/gateway empty — fall back to the profile values per field.
            if (ip == 0) {
                ip = ipToInt(p.staticIp.trim());
            }
            if (mask == 0) {
                mask = maskToInt(p.staticMask.trim());
            }
            if (gw == 0) {
                gw = ipToInt(p.staticGw.trim());
            }
        }
        String ipStr = ipString(ip);
        String gwStr = ipString(gw);
        int prefix = mask == 0 ? 32 : Integer.bitCount(mask);
        LogSink.i(TAG, (staticMode ? "static: ip=" : "dhcp: ip=") + ipStr + "/" + prefix
                + " gw=" + gwStr + " mask=" + Integer.toHexString(mask));
        if (ip == 0) {
            failRetry(str(staticMode ? R.string.err_no_static_ip : R.string.err_no_dhcp_ip));
            return;
        }

        setState(STATE_CONNECTING, str(R.string.st_tunnel, ipStr));
        Builder b = new Builder();
        b.setSession(p.name + " · " + p.hub);
        b.addAddress(ipStr, prefix);

        // Routes by routing mode (TO-5..TO-8). The network address is always
        // handed to addRoute(): on API 24 LinkAddress rejects non-zero host
        // bits ("Bad address") and the service crash-loops on every reconnect.
        java.util.List<String> routed = new java.util.ArrayList<>();
        java.util.List<String> bad4 = new java.util.ArrayList<>();
        java.util.List<NetLists.Cidr> include4 = NetLists.parse(p.include4, bad4);
        java.util.List<NetLists.Cidr> exclude4 = NetLists.parse(p.exclude4, bad4);
        for (String junk : bad4) {
            LogSink.w(TAG, "routing: invalid entry dropped: '" + junk + "'");
        }
        if (p.routingMode == Profile.ROUTE_ONLY) {
            if (include4.isEmpty()) {
                // defensive: the UI blocks an empty "only" list (TO-7); a
                // profile edited by hand must still get a usable tunnel
                LogSink.w(TAG, "route: only-list empty, falling back to " + ipStr + "/" + prefix);
                b.addRoute(ipStr, prefix);
                routed.add(ipStr + "/" + prefix);
            } else {
                for (NetLists.Cidr c : include4) {
                    b.addRoute(SeVpnService.ipString(c.network), c.prefix);
                    routed.add(NetLists.fmt(c));
                }
            }
        } else if (p.routingMode == Profile.ROUTE_EXCEPT && !exclude4.isEmpty()) {
            if (Build.VERSION.SDK_INT >= 33) {
                b.addRoute("0.0.0.0", 0);
                for (NetLists.Cidr c : exclude4) {
                    try {
                        b.excludeRoute(new android.net.IpPrefix(
                                java.net.InetAddress.getByName(SeVpnService.ipString(c.network)),
                                c.prefix));
                        routed.add("!" + NetLists.fmt(c));
                    } catch (Exception e) {
                        LogSink.w(TAG, "excludeRoute(" + NetLists.fmt(c) + ") failed: " + e);
                    }
                }
            } else {
                // no excludeRoute below API 33: carve the complement out of
                // 0.0.0.0/0 (TO-8), capped at NetLists.MAX_PREFIXES
                java.util.List<NetLists.Cidr> comp = NetLists.complement(exclude4);
                if (comp == null) {
                    LogSink.w(TAG, "route: exclude list too large for prefix "
                            + "subtraction (>" + NetLists.MAX_PREFIXES
                            + " prefixes), falling back to full tunnel");
                    comp = java.util.Collections.singletonList(new NetLists.Cidr(0, 0));
                }
                for (NetLists.Cidr c : comp) {
                    b.addRoute(SeVpnService.ipString(c.network), c.prefix);
                    routed.add(NetLists.fmt(c));
                }
                LogSink.i(TAG, "route: " + routed.size() + " prefixes from "
                        + exclude4.size() + " exclusions (no excludeRoute below API 33)");
            }
        } else {
            b.addRoute("0.0.0.0", 0);
            routed.add("0.0.0.0/0");
        }
        sRoutes = routed;
        sGw = gwStr;
        sPrefix = prefix;
        LogSink.i(TAG, "route: " + android.text.TextUtils.join(", ", routed)
                + " (mode " + Profile.routingModeName(p.routingMode) + ")");

        // DNS: explicit override > DHCP option > virtual gateway.
        // When only listed subnets go through the tunnel the device keeps its
        // own DNS unless the user pinned one, otherwise every lookup would
        // detour through the VPN.
        java.util.List<String> dnsServers = new java.util.ArrayList<>();
        String dns = p.dns.trim();
        if (!dns.isEmpty()) {
            dnsServers.add(dns);
        } else if (p.routingMode != Profile.ROUTE_ONLY) {
            int d1 = SeNative.getAssignedDns1(h);
            int d2 = SeNative.getAssignedDns2(h);
            if (d1 != 0) {
                dnsServers.add(ipString(d1));
            }
            if (d2 != 0) {
                dnsServers.add(ipString(d2));
            }
            if (dnsServers.isEmpty() && gw != 0) {
                dnsServers.add(gwStr);
            }
        }
        for (String server : dnsServers) {
            try {
                b.addDnsServer(server);
            } catch (Exception e) {
                LogSink.w(TAG, "addDnsServer(" + server + ") failed: " + e);
            }
        }
        dns = dnsServers.isEmpty() ? "" : android.text.TextUtils.join(", ", dnsServers);
        sDns = dns;
        // Builder.setMtu() only exists from API 21: on 4.x the tun keeps
        // the default MTU, so the engine is told 1500 (see Profile.mtu).
        if (Build.VERSION.SDK_INT >= 21) {
            b.setMtu(p.mtu);
        }
        // NOTE: the app itself stays *inside* the tunnel (the per-app picker
        // pins our own package, PAR-4) so the built-in ping/HTTP probes and MCP
        // keep working; libsoftether protects its own sockets via
        // softether_set_android_protect -> VpnService.protect(fd).
        applyPerAppFilters(b, p);
        b.setConfigureIntent(PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), piFlags()));

        ParcelFileDescriptor t;
        try {
            t = b.establish();
        } catch (Exception e) {
            LogSink.e(TAG, "establish threw", e);
            fail(str(R.string.err_establish_failed, String.valueOf(e)));
            return;
        }
        if (t == null) {
            fail(str(R.string.err_no_permission));
            return;
        }
        tun = t;
        if (p.routingMode == Profile.ROUTE_ONLY) {
            schedulePlatformRouteCheck(true, p.include4);
        }
        sProfileName = p.name;
        sInnerMac = p.innerMac;
        int rrc = SeNative.replaceTunFd(h, t.getFd());
        LogSink.i(TAG, "replace_tun_fd -> " + rrc);
        if (rrc != 0) {
            fail(str(R.string.err_replace_fd, rrc));
            return;
        }
        closeBootstrap();

        reconnectAttempt = 0;
        lastNetwork = null;   // pick it up on the next connectivity event
        sIp = ipStr;
        // the tunnel is up: what the user typed is now worth keeping
        if (pending != null && sProfileId != null && sProfileId.equals(pending.id)) {
            Profiles.save(this, pending);
            if (pending.autoconnect) {
                Profiles.setAutoconnect(this, pending.id);
            }
            sPending = null;
            LogSink.i(TAG, "connected: profile " + pending.id + " saved");
        }
        setState(STATE_CONNECTED, dns.isEmpty()
                ? str(R.string.st_connected, ipStr, gwStr)
                : str(R.string.st_connected_dns, ipStr, gwStr, dns));

        handler.postDelayed(ticker, 1000);
    }

    private void dataLoop(long h) {
        LogSink.i(TAG, "data loop start");
        int rc = SeNative.runDataLoop(h);
        LogSink.i(TAG, "data loop end rc=" + rc);
        if (stopRequested) {
            return;
        }
        // The loop is gone: this client is dead, so release it and back off.
        setState(STATE_ERROR, str(R.string.st_interrupted, rc));
        reconnect("data loop end rc=" + rc);
    }

    // ------------------------------------------------------------ reconnect

    /** 1, 2, 5, 10, 30, 60 s, then forever every 60 s. */
    private static final int[] BACKOFF_SEC = {1, 2, 5, 10, 30, 60};

    private int reconnectAttempt = 0;

    private final Runnable reconnectTask = new Runnable() {
        @Override
        public void run() {
            if (stopRequested || !autoRestart) {
                return;
            }
            LogSink.i(TAG, "reconnect attempt " + (reconnectAttempt + 1));
            long h = handle;
            if (h != 0) {
                shutdown(h, false);
            }
            ensureConnecting();
        }
    };

    /**
     * One policy for every unexpected drop: config errors do not come here.
     * The user's "Disconnect" cancels the pending attempt.
     */
    private boolean reconnect(String reason) {
        sReconnectsTotal++;
        Profile p = Profiles.load(this, sProfileId == null || sProfileId.isEmpty()
                ? Profiles.activeId(this) : sProfileId);
        if (stopRequested || !autoRestart || !p.reconnect) {
            LogSink.i(TAG, "no reconnect (" + reason + "): stop=" + stopRequested
                    + " auto=" + autoRestart + " pref=" + p.reconnect);
            return false;
        }
        int idx = Math.min(reconnectAttempt, BACKOFF_SEC.length - 1);
        int delay = BACKOFF_SEC[idx];
        reconnectAttempt++;
        LogSink.i(TAG, "reconnect in " + delay + " s (" + reason + ")");
        setState(STATE_RECONNECTING, str(R.string.st_reconnecting, delay));
        updateNotification();
        handler.removeCallbacks(reconnectTask);
        handler.postDelayed(reconnectTask, delay * 1000L);
        return true;
    }

    private void cancelReconnect() {
        handler.removeCallbacks(reconnectTask);
        reconnectAttempt = 0;
    }

    /**
     * Recover a dead channel the way a manual Disconnect + Connect does: the hub
     * keeps a session it no longer feeds, and only a new one starts getting
     * traffic again. The inner MAC stays as it is - the neighbours' ARP entries
     * are the very thing the stable MAC exists for (T8/TO-16).
     */
    private void healDeadChannel() {
        sDeadChannelHealsTotal++;
        sDeadChannelLastAt = System.currentTimeMillis();
        LogSink.e(TAG, "dead channel: no inbound byte for " + (deadChannel.windowMs() / 1000)
                + " s while CONNECTED, reconnect " + deadChannel.heals()
                + "/" + deadChannel.maxHeals());
        long h = handle;
        if (h != 0) {
            requestStopIfOwned();
            shutdown(h, false);
        }
        reconnectAttempt = 0;   // the user is waiting: first attempt without backoff
        if (!reconnect("dead channel")) {
            // Reconnect is switched off for this profile or the user asked to
            // stop: never leave a shut-down client behind a "CONNECTED" label.
            failDeadChannel();
        }
    }

    /** The recoveries did not stick: say it plainly instead of looping forever. */
    private void failDeadChannel() {
        sDeadChannelGiveupsTotal++;
        sDeadChannelLastAt = System.currentTimeMillis();
        LogSink.e(TAG, "dead channel: giving up (budget of " + deadChannel.maxHeals()
                + " reconnect(s) is spent, or reconnects are switched off)");
        fail(str(R.string.st_dead_channel));
    }


    private void fail(String reason) {
        LogSink.e(TAG, "FAIL: " + reason);
        setState(STATE_ERROR, reason);
        long h = handle;
        shutdown(h, false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(str(R.string.notif_error, reason)));
        }
        // keep the service (foreground) so the message stays visible; user can retry
    }

    /**
     * A network-ish failure (DNS, connect, DHCP, fd swap): report it and let the
     * backoff retry. Configuration errors use {@link #fail} instead - retrying a
     * typo in the server name forever would only hide it.
     */
    private void failRetry(String reason) {
        LogSink.e(TAG, "FAIL (retry scheduled): " + reason);
        setState(STATE_ERROR, reason);
        long h = handle;
        if (h != 0) {
            shutdown(h, false);
        }
        reconnect("failed: " + reason);
    }

    // ------------------------------------------------------------- disconnect

    private void disconnectAsync() {
        stopRequested = true;
        autoRestart = false;
        cancelReconnect();
        setState(STATE_DISCONNECTING, str(R.string.st_disconnecting));
        long h = handle;
        if (h != 0 && owns(h)) {
            SeNative.requestStop(h);
        }
        new Thread(() -> shutdown(h, true), "se-stop").start();
    }

    /** Makes h the live client; the connect thread owns it from here. */
    private void publish(long h) {
        synchronized (hLock) {
            handle = h;
        }
    }

    /** True while h is still the live client this service owns. */
    private boolean owns(long h) {
        synchronized (hLock) {
            return h != 0 && handle == h;
        }
    }

    /** Signals the live client to stop, if there is one. */
    private void requestStopIfOwned() {
        synchronized (hLock) {
            if (handle != 0) {
                SeNative.requestStop(handle);
            }
        }
    }

    private synchronized void shutdown(long h0, boolean userInitiated) {
        long h = h0;
        boolean mine;
        synchronized (hLock) {
            if (h == 0) {
                h = handle;                 // caller did not capture it
            }
            // Claim the handle: from here it belongs to this call only, so a
            // second shutdown - or a late fail() on the connect thread - can no
            // longer reach into a client that was already destroyed. That race
            // showed up as a hard SIGSEGV in softether_request_stop.
            mine = h != 0 && handle == h;
            if (mine) {
                handle = 0;
            }
        }
        LogSink.i(TAG, "shutdown handle=" + h + " user=" + userInitiated
                + (mine ? "" : " (not owned)"));
        if (mine) {
            // idempotent: some paths (onDestroy, fail) get here without it
            SeNative.requestStop(h);
        }
        Thread lt = loopThread;
        boolean loopStopped = true;
        if (lt != null && lt != Thread.currentThread()) {
            try {
                lt.join(10000);
            } catch (InterruptedException ignored) {
            }
            loopStopped = !lt.isAlive();
            loopThread = null;
        }
        Thread ct = connectThread;
        boolean connectStopped = true;
        if (ct != null && ct != Thread.currentThread()) {
            try {
                ct.join(5000);
            } catch (InterruptedException ignored) {
            }
            connectStopped = !ct.isAlive();
            connectThread = null;
        }
        if (mine && h != 0 && !loopStopped) {
            // The data loop is still inside the library (a blocked socket read
            // does not obey requestStop at once). Destroying the client under a
            // live loop is a use-after-free: observed as SIGSEGV in
            // libsoftether on the loop thread right after a long transfer. Leak
            // the client instead - the process is the one that owns it.
            LogSink.w(TAG, "data loop still alive after 10 s: client leaked, not destroyed");
        } else if (mine && h != 0 && !connectStopped) {
            // Same story as the loop above: a connect() still blocked inside the
            // library must not see its client freed under it.
            LogSink.w(TAG, "connect still running after 5 s: client leaked, not destroyed");
        } else if (mine && h != 0) {
            try {
                SeNative.disconnect(h);
            } catch (Throwable t) {
                LogSink.e(TAG, "disconnect failed", t);
            }
            try {
                SeNative.destroy(h);
            } catch (Throwable t) {
                LogSink.e(TAG, "destroy failed", t);
            }
        }
        closeBootstrap();
        ParcelFileDescriptor t = tun;
        tun = null;
        if (t != null) {
            try {
                t.close();
            } catch (Exception ignored) {
            }
        }
        handler.removeCallbacks(ticker);
        sRx = 0;
        sTx = 0;
        sRxSpeed = 0;
        sTxSpeed = 0;
        speedAt = 0;
        speedRxBase = -1;
        speedTxBase = -1;
        sIp = "";
        lastNativeState = -1;
        if (userInitiated) {
            sProfileId = "";
            setState(STATE_IDLE, str(R.string.detail_idle));
            stopForeground(true);
            stopSelf();
        }
    }

    private void closeBootstrap() {
        ParcelFileDescriptor[] p = bootstrap;
        bootstrap = null;
        if (p != null) {
            for (ParcelFileDescriptor fd : p) {
                try {
                    fd.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------- status/UI

    /**
     * The framework installs routes when establish() returns, but some ROMs add
     * a default route on top of the ones we asked for. Look at the kernel table
     * twice (immediately and after a few seconds) and remember the verdict.
     */
    private void schedulePlatformRouteCheck(final boolean splitRequested, final String splitNet) {
        if (!splitRequested) {
            return;
        }
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable check = () -> {
            try {
                boolean forced = PlatformNotes.kernelRoutesEverything(this, splitNet);
                boolean known = PlatformNotes.forcesFullTunnel(this);
                if (forced && !known) {
                    LogSink.i(TAG, "platform note: tun carries a default route although split "
                            + splitNet + " was requested - this ROM ignores split routing");
                }
                if (forced) {
                    PlatformNotes.setForcesFullTunnel(this, true);
                }
            } catch (Throwable e) {
                LogSink.w(TAG, "platform route check: " + e);
            }
        };
        h.postDelayed(check, 1500);
        h.postDelayed(check, 6000);
    }

    private static void setState(int state, String detail) {
        if (state == STATE_ERROR) {
            sErrorsTotal++;
        }
        if (sState == STATE_CONNECTED && state != STATE_CONNECTED) {
            SeVpnService live = sInstance;
            if (live != null) {
                live.deadChannel.sessionLost();
            }
        }
        sState = state;
        sDetail = detail;
        LogSink.i(TAG, "state=" + stateName(state) + " :: " + detail);
        SeVpnService inst = sInstance;
        if (inst != null) {
            // one broadcast per state change: the tile and the widget just
            // re-render from the static snapshot (QSW-1)
            try {
                inst.sendBroadcast(new Intent(ACTION_STATE_CHANGED)
                        .setPackage(inst.getPackageName()));
            } catch (Throwable t) {
                LogSink.w(TAG, "state broadcast failed: " + t);
            }
            if (state != STATE_CONNECTING) {
                inst.handler.removeCallbacks(inst.connectWatchdog);
            }
            inst.updateNotification();
        }
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long h = handle;
            if (h == 0 || stopRequested || !owns(h)) {
                return;
            }
            try {
                long[] st = SeNative.getStats(h);
                if (st != null && st.length >= 4) {
                    // session numbers for the UI, monotonic sums for /metrics
                    if (st[0] >= sTx) {
                        sTxTotal += st[0] - sTx;
                    }
                    if (st[1] >= sRx) {
                        sRxTotal += st[1] - sRx;
                    }
                    sTx = st[0];
                    sRx = st[1];
                    updateSpeed();
                    long ps = st[2];
                    long pr = st[3];
                    if (ps != lastPktsSent || pr != lastPktsRecv) {
                        lastPktsSent = ps;
                        lastPktsRecv = pr;
                        LogSink.i(TAG, "stats: bytes_sent=" + st[0] + " bytes_recv=" + st[1]
                                + " pkts_sent=" + ps + " pkts_recv=" + pr);
                    }
                }
                int ns = SeNative.getState(h);
                if (ns != lastNativeState) {
                    lastNativeState = ns;
                    LogSink.i(TAG, "native state -> " + nativeStateName(ns));
                }
                // Dead channel: CONNECTED, yet not one inbound byte for a whole
                // window. Ask the watchdog; it holds the budget and the cooldown.
                int act = deadChannel.observe(SystemClock.elapsedRealtime(),
                        sState == STATE_CONNECTED, sRx);
                if (act == DeadChannelWatchdog.HEAL) {
                    healDeadChannel();
                } else if (act == DeadChannelWatchdog.GIVE_UP) {
                    failDeadChannel();
                }
            } catch (Throwable t) {
                LogSink.e(TAG, "ticker", t);
            }
            updateNotification();
            handler.postDelayed(this, 2000);
        }
    };

    /** Bit/s over the last ticker interval; formatted by {@link Units#speed}. */
    private void updateSpeed() {
        long now = System.currentTimeMillis();
        if (speedAt != 0 && now > speedAt) {
            long dt = now - speedAt;
            sRxSpeed = Math.max(0, (sRx - speedRxBase) * 8000 / dt);
            sTxSpeed = Math.max(0, (sTx - speedTxBase) * 8000 / dt);
        }
        speedRxBase = sRx;
        speedTxBase = sTx;
        speedAt = now;
    }

    String fmtSpeed(long bitsPerSec) {
        return Units.speed(lctx(), bitsPerSec);
    }

    /** Android 13+ hides the notification unless the permission is granted. */
    private static int piFlags() {
        return Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    /** Notification channel is mandatory from Android 8 (targetSdk 34). */
    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, str(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(str(R.string.notif_channel_desc));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    /**
     * From Android 14 (API 34) a foreground service must declare its type.
     * VPN apps qualify for {@code systemExempted}; everything older keeps the
     * plain two-argument call, and a failure never kills the tunnel.
     */
    private void startVpnForeground(Notification n) {
        foreground = true;
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
                return;
            } catch (Throwable t) {
                LogSink.w(TAG, "startForeground(systemExempted) failed: " + t);
            }
        }
        try {
            startForeground(NOTIF_ID, n);
        } catch (Throwable t) {
            LogSink.w(TAG, "startForeground failed: " + t);
        }
    }

    private Notification buildNotification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), piFlags());
        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            ensureChannel();
            nb = new Notification.Builder(this, CHANNEL_ID);
        } else {
            nb = new Notification.Builder(this);
            nb.setPriority(Notification.PRIORITY_LOW);
        }
        nb.setSmallIcon(R.drawable.ic_stat_vpn)
                .setContentTitle(str(R.string.app_name))
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(sState != STATE_IDLE);
        return nb.build();
    }

    private void updateNotification() {
        if (!foreground || sState == STATE_IDLE) {
            return;
        }
        String text = sDetail;
        if (sState == STATE_CONNECTED) {
            text = sDetail + " · ↓" + fmt(sRx) + " ↑" + fmt(sTx);
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }

    /** Called from the native event callback (any thread). */
    static void onNativeEvent(int event, int state) {
        sLastProgress = System.currentTimeMillis();
        LogSink.i(TAG, "event=" + event + " state=" + nativeStateName(state));
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The engine must see the same network set the tun gets (TO-9): only-list
     * goes in as include, except-list as exclude, full traffic needs neither.
     */
    private void applyEngineRoutes(long h, Profile p) {
        switch (p.routingMode) {
            case Profile.ROUTE_ONLY:
                SeNative.setEnableCustomRoutes(h, true);
                SeNative.setIpv4Include(h, p.include4.trim());
                SeNative.setIpv4Exclude(h, "");
                LogSink.i(TAG, "engine routes: only [" + p.include4.trim() + "]");
                break;
            case Profile.ROUTE_EXCEPT:
                SeNative.setEnableCustomRoutes(h, true);
                SeNative.setIpv4Include(h, "");
                SeNative.setIpv4Exclude(h, p.exclude4.trim());
                LogSink.i(TAG, "engine routes: except [" + p.exclude4.trim() + "]");
                break;
            default:
                SeNative.setEnableCustomRoutes(h, false);
                SeNative.setIpv4Include(h, "");
                SeNative.setIpv4Exclude(h, "");
                LogSink.i(TAG, "engine routes: full tunnel");
                break;
        }
    }

    /**
     * Stable MAC (TO-14..TO-16): the engine would randomize on every adapter
     * creation, which leaves the hub neighbours holding a stale ARP entry for
     * a minute or so. The MAC is generated once, stored in the profile and
     * reused; "randomize" restores the old behaviour per connect.
     */
    private void applyInnerMac(long h, Profile p) {
        if (p.randomMacPerConnect) {
            SeNative.setInnerMac(h, null);   // null = engine randomizes
            LogSink.i(TAG, "mac: random per connect");
            return;
        }
        byte[] mac = Profile.macToBytes(p.innerMac);
        if (mac == null) {
            mac = Profile.macToBytes(Profile.generateMac());
            p.innerMac = Profile.macToString(mac);
            // The unsaved form (pending) carries the MAC to the post-success
            // save; a stored profile gets it right away so a reconnect keeps it.
            if (p != sPending && p.id != null && !p.id.isEmpty()) {
                Profiles.save(this, p);
            }
            LogSink.i(TAG, "mac: generated " + p.innerMac + " (stable, saved to profile)");
        } else {
            LogSink.i(TAG, "mac: stable " + p.innerMac);
        }
        SeNative.setInnerMac(h, mac);
    }

    /**
     * Per-app membership (PAR-3, PAR-4): allow = our package (always, so the
     * probes and MCP stay alive) + the chosen list; block = the chosen list
     * minus our package. Unknown packages are dropped here as well: the picker
     * cleans on open, but a stale entry in the prefs would make
     * addAllowedApplication throw and kill the connect.
     */
    private void applyPerAppFilters(Builder b, Profile p) {
        if (Build.VERSION.SDK_INT < 21 || p.appMode == Profile.APP_OFF) {
            return;
        }
        android.content.pm.PackageManager pm = getPackageManager();
        java.util.List<String> allow = installedOnly(splitPackages(p.appsAllow), pm);
        java.util.List<String> block = installedOnly(splitPackages(p.appsBlock), pm);
        try {
            if (p.appMode == Profile.APP_ALLOW) {
                b.addAllowedApplication(getPackageName());
                for (String pkg : allow) {
                    if (!pkg.equals(getPackageName())) {
                        b.addAllowedApplication(pkg);
                    }
                }
                LogSink.i(TAG, "per-app: allow " + allow.size() + " + self");
            } else {
                for (String pkg : block) {
                    if (!pkg.equals(getPackageName())) {
                        b.addDisallowedApplication(pkg);
                    }
                }
                LogSink.i(TAG, "per-app: block " + block.size()
                        + " (self always stays inside, PAR-4)");
            }
        } catch (Exception e) {
            // never kill the tunnel over a filter: fall back to "no filter",
            // the user sees the warning in the log
            LogSink.w(TAG, "per-app filter failed, continuing without: " + e);
        }
    }

    /** Keeps only packages really installed on this device. */
    private java.util.List<String> installedOnly(java.util.List<String> pkgs,
            android.content.pm.PackageManager pm) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String pkg : pkgs) {
            try {
                pm.getPackageInfo(pkg, 0);
                out.add(pkg);
            } catch (Exception e) {
                LogSink.w(TAG, "per-app: package not installed, dropped: " + pkg);
            }
        }
        return out;
    }

    /** Kept for symmetry: the real parser lives in {@link NetLists}. */
    static java.util.List<String> splitPackages(String text) {
        return NetLists.splitPackages(text);
    }

    /** Packages that are installed right now (picker hygiene, PAR-10). */
    static String dropUninstalled(Context c, String text) {
        android.content.pm.PackageManager pm = c.getPackageManager();
        StringBuilder sb = new StringBuilder();
        for (String pkg : splitPackages(text)) {
            try {
                pm.getPackageInfo(pkg, 0);
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(pkg);
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    private static String authModeName(int mode) {
        switch (mode) {
            case Profile.AUTH_ANONYMOUS: return "anonymous";
            case Profile.AUTH_CERT: return "certificate";
            default: return "password";
        }
    }

    /** Reads a PEM file from app storage; null when missing or implausibly big. */
    private byte[] readPem(String path) {
        if (path == null || path.trim().isEmpty()) {
            return null;
        }
        java.io.File f = new java.io.File(path);
        if (!f.isFile() || f.length() <= 0 || f.length() > 65536) {
            LogSink.w(TAG, "cert file unusable: " + path);
            return null;
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            return off == buf.length ? buf : java.util.Arrays.copyOf(buf, off);
        } catch (Exception e) {
            LogSink.e(TAG, "cert read failed: " + path, e);
            return null;
        }
    }

    static String ipString(int hostOrderIp) {
        if (hostOrderIp == 0) {
            return "0.0.0.0";
        }
        return ((hostOrderIp >>> 24) & 0xFF) + "." + ((hostOrderIp >>> 16) & 0xFF) + "."
                + ((hostOrderIp >>> 8) & 0xFF) + "." + (hostOrderIp & 0xFF);
    }

    /** "10.10.7.40" -> 0x0A0A0728 (host order); 0 if the text is not an IPv4 literal. */
    static int ipToInt(String s) {
        if (s == null) {
            return 0;
        }
        s = s.trim();
        String[] parts = s.split("\\.");
        if (parts.length != 4) {
            return 0;
        }
        int v = 0;
        try {
            for (String part : parts) {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) {
                    return 0;
                }
                v = (v << 8) | octet;
            }
        } catch (Exception e) {
            return 0;
        }
        return v;
    }

    /** "255.255.255.0" or "24" or "/24" -> mask in host order (0 if unparsable). */
    static int maskToInt(String s) {
        if (s == null) {
            return 0;
        }
        s = s.trim();
        if (s.isEmpty()) {
            return 0;
        }
        if (s.startsWith("/")) {
            s = s.substring(1);
        }
        if (s.indexOf('.') < 0) {
            try {
                int prefix = Integer.parseInt(s);
                if (prefix < 0 || prefix > 32) {
                    return 0;
                }
                return prefix == 0 ? 0 : (int) (0xFFFFFFFFL << (32 - prefix));
            } catch (Exception e) {
                return 0;
            }
        }
        return ipToInt(s);
    }

    /** "24" -> 24, clamped to 0..32; `def` when unparsable. */
    static int parseSmallInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(0, Math.min(32, v));
        } catch (Exception e) {
            return def;
        }
    }

    /** Traffic volume in binary units (KiB/MiB/GiB), localized. */
    String fmt(long bytes) {
        return Units.bytes(lctx(), bytes);
    }

    static String stateName(int s) {
        switch (s) {
            case STATE_CONNECTING: return "CONNECTING";
            case STATE_CONNECTED: return "CONNECTED";
            case STATE_ERROR: return "ERROR";
            case STATE_DISCONNECTING: return "DISCONNECTING";
            case STATE_RECONNECTING: return "RECONNECTING";
            default: return "IDLE";
        }
    }

    static String nativeStateName(int s) {
        switch (s) {
            case 0: return "DISCONNECTED";
            case 1: return "CONNECTING_TCP";
            case 2: return "SSL_HANDSHAKE";
            case 3: return "AUTHENTICATING";
            case 4: return "ESTABLISHING";
            case 5: return "CONFIGURING";
            case 6: return "CONNECTED";
            case 7: return "RECONNECTING";
            case 8: return "DISCONNECTING";
            case 9: return "ERROR";
            default: return "?" + s;
        }
    }

    String errText(int rc) {
        switch (rc) {
            case -1: return "INVALID_ARG";
            case -2: return "ALREADY_CONNECTED";
            case -3: return "NOT_CONNECTED";
            case -4: return str(R.string.err_conn_failed);
            case -5: return str(R.string.err_auth_failed);
            case -6: return "DNS_FAILED";
            case -7: return "TIMEOUT";
            case -8: return "PROTOCOL";
            case -9: return "ADAPTER";
            case -10: return "SESSION";
            case -11: return "OUT_OF_MEMORY";
            case -12: return "CANCELLED";
            case -99: return "INTERNAL";
            default: return "rc=" + rc;
        }
    }
}
