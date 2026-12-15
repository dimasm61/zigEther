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
    /**
     * A4: whether the engine may accelerate the tunnel over UDP. Kept as a
     * switch so the profile checkbox keeps its meaning, but it stays false
     * until the engine refuses to send a frame without confidentiality and
     * integrity (see auth_handler.zig / udp_accel.zig).
     */
    static final boolean UDP_ACCEL_SAFE = false;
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
    private static volatile String sProfileId = "";
    static String profileId() { return sProfileId; }
    /** Its display name; survives for the tile/widget after a state flip. */
    public static volatile String sProfileName = "";
    /** Inner MAC of the newest tunnel ("AA:BB:...", empty when none). */
    public static volatile String sInnerMac = "";
    /** PAR-15: how many saved per-app entries did not make it into the filter,
     *  and how many were saved. Both 0 when the filter applied as stored. */
    public static volatile int sFilterDropped = 0;
    public static volatile int sFilterTotal = 0;
    /** B4: the platform refused the whole filter (not "a few packages were
     *  invisible"). Saying "N of N dropped" here was a lie about the policy
     *  that actually got applied. */
    public static volatile boolean sFilterFailed = false;
    /** Published only after a successful handshake; never inferred from saved settings. */
    private static volatile Profile authenticatedPeer;

    static int verifiedMode(Profile p) {
        Profile live = authenticatedPeer;
        return sState == STATE_CONNECTED && live != null && live.id.equals(p.id)
                && live.server.equals(p.server) && live.port == p.port && live.tlsMode == p.tlsMode
                && (live.tlsMode != Profile.TLS_PIN || live.tlsPin.equalsIgnoreCase(p.tlsPin))
                ? live.tlsMode : Profile.TLS_NONE;
    }

    static int trustLabel(Profile p) {
        int actual = verifiedMode(p);
        if (actual == Profile.TLS_PIN) return R.string.val_pinned;
        if (actual == Profile.TLS_VERIFY) return R.string.val_verified;
        if (p.tlsMode == Profile.TLS_PIN) return R.string.tls_pin_required;
        if (p.tlsMode == Profile.TLS_VERIFY) return R.string.tls_ca_required;
        return R.string.val_not_verified;
    }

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

    /** Main-looper slot shared across Service recreation. A successor waits for release. */
    private static volatile Attempt slot;
    private static final ThreadLocal<Attempt> worker = new ThreadLocal<>();
    private long wantedRevision;
    private Profile wanted;
    private boolean retryDue, stopping;
    private int reconnectAttempt;
    private final class Attempt {
        final Profile profile;
        volatile long handle, progress;
        ParcelFileDescriptor tun;
        ParcelFileDescriptor[] bootstrap;
        final AttemptLifetime life = new AttemptLifetime(this::dispose, () -> handler.post(() -> {
            if (slot != this) return;
            slot = null;
            SeVpnService service = current();
            if (service != null) service.advance();
        }));
        Attempt(Profile p) { profile = p; }
        void dispose() {
            try {
                if (handle != 0) {
                    try { SeNative.disconnect(handle); } finally { SeNative.destroy(handle); }
                }
            } finally {
                closeBootstrap();
                closeFd(tun);
            }
        }
        void closeBootstrap() {
            if (bootstrap != null) for (ParcelFileDescriptor fd : bootstrap) closeFd(fd);
            bootstrap = null;
        }
        void post(Runnable action) {
            handler.post(() -> { if (current() == SeVpnService.this && slot == this && life.active()) action.run(); });
        }
    }
    private static void closeFd(ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (java.io.IOException ignored) { }
    }
    private volatile int lastNativeState = -1;
    /** Detects "CONNECTED but nothing comes back" and asks for a recovery. */
    private final DeadChannelWatchdog deadChannel = new DeadChannelWatchdog(
            DEAD_CHANNEL_WINDOW_MS, DEAD_CHANNEL_COOLDOWN_MS, DEAD_CHANNEL_MAX_HEALS);
    private volatile long lastPktsSent = -1;
    private volatile long lastPktsRecv = -1;
    private long speedTxBase = -1;
    private long speedRxBase = -1;
    private long speedAt = 0;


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

    /** Explicit target, store revision and the owner whose replacement was approved. */
    static Intent connectIntent(Context ctx, String target, long revision, String replace) {
        return new Intent(ctx, SeVpnService.class).setAction(ACTION_CONNECT)
                .putExtra("target", target).putExtra("revision", revision).putExtra("replace", replace);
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
        if (stopping) return;
        if (sState == STATE_RECONNECTING) {
            // a network that came back is the best moment to retry
            handler.removeCallbacks(reconnectTask);
            handler.post(reconnectTask);
        } else if (sState == STATE_CONNECTED && changed) {
            end(slot, "Underlying network changed", true);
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

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        refreshLocale();
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            String owner = intent.getStringExtra("owner");
            if (owner == null || owner.equals(sProfileId)) disconnectAsync();
            else if (!foreground && slot == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (!foreground && !startVpnForeground()) {
            wanted = null; stopping = false;
            retire(); clearSnapshot();
            setState(STATE_ERROR, "Foreground service unavailable");
            stopSelf(startId); return START_NOT_STICKY;
        }
        boolean explicit = intent != null && ACTION_CONNECT.equals(intent.getAction());
        String id = explicit ? intent.getStringExtra("target") : Profiles.activeId(this);
        long rev = explicit ? intent.getLongExtra("revision", -1) : Profiles.revision(this, id);
        String replace = explicit ? intent.getStringExtra("replace") : null;
        Profile target;
        synchronized (Profiles.class) {
        if (!Profiles.ids(this).contains(id) || rev != Profiles.revision(this, id)
                || sState == STATE_DISCONNECTING
                || (replace != null && (!busy() || !replace.equals(sProfileId)))
                || (busy() && replace == null && !id.equals(sProfileId))) {
            LogSink.w(TAG, "refused stale or conflicting connect command");
            if (!busy() && wanted == null && slot == null) {
                setState(STATE_ERROR, "Profile changed; reconnect from the profile list"); stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        if (busy() && replace == null && id.equals(sProfileId) && sState != STATE_RECONNECTING) return START_STICKY;
        target = Profiles.load(this, id);
        }
        if (target.server.trim().isEmpty()) {
            if (!busy()) { setState(STATE_ERROR, str(R.string.err_no_server)); stopSelf(startId); }
            return START_NOT_STICKY;
        }
        deadChannel.reset(); stopping = false;
        handler.removeCallbacks(reconnectTask); reconnectAttempt = 0;
        wanted = target; wantedRevision = rev; retryDue = true;
        if (slot != null) {
            setState(STATE_DISCONNECTING, str(R.string.st_disconnecting)); retire();
        }
        advance(); return START_STICKY;
    }

    @Override public void onRevoke() { handler.post(() -> { if (current() == this) disconnectAsync(); }); }

    @Override public void onDestroy() {
        if (current() == this) {
            wanted = null; retire(); clearSnapshot();
            if (sState != STATE_ERROR) setState(STATE_IDLE, str(R.string.detail_idle));
            sInstance = null;
        }
        handler.removeCallbacks(ticker); handler.removeCallbacks(connectWatchdog); handler.removeCallbacks(reconnectTask);
        // The lifetime callback is posted on this handler even after destruction;
        // do not remove a release event that may already be queued.
        unregisterNetReceiver(); super.onDestroy();
    }

    /** Both the backoff deadline and release event call here; neither consumes the other. */
    private void advance() {
        if (slot != null) return;
        if (stopping) {
            clearSnapshot(); setState(STATE_IDLE, str(R.string.detail_idle));
            foreground = false; stopForeground(true); stopSelf(); return;
        }
        if (wanted == null || !retryDue) return;
        retryDue = false;
        clearSnapshot();
        synchronized (Profiles.class) {
            if (!Profiles.ids(this).contains(wanted.id) || Profiles.revision(this, wanted.id) != wantedRevision) {
                wanted = null; clearSnapshot(); setState(STATE_ERROR, "Profile changed; reconnect from the profile list"); return;
            }
            sProfileId = wanted.id;
            setState(STATE_CONNECTING, str(R.string.st_creating));
        }
        Attempt a = new Attempt(wanted); slot = a;
        sProfileName = wanted.name;
        deadChannel.configure(wanted.deadWindowSec * 1000L, wanted.deadCooldownSec * 1000L, wanted.deadMaxHeals);
        a.progress = SystemClock.elapsedRealtime();
        handler.postDelayed(connectWatchdog, WATCHDOG_TICK_MS);
        a.life.acquire();
        new Thread(() -> {
            try { worker.set(a); doConnect(a); } catch (RuntimeException | LinkageError e) { failed(a, e.toString(), false); }
            finally { worker.remove(); a.life.release(); }
        }, "se-connect").start();
    }
    private final Runnable connectWatchdog = new Runnable() {
        public void run() {
            Attempt a = slot;
            if (a == null || !a.life.active() || sState != STATE_CONNECTING) return;
            if (SystemClock.elapsedRealtime() - a.progress >= CONNECT_STALL_MS) end(a, "Connect stalled", true);
            else handler.postDelayed(this, WATCHDOG_TICK_MS);
        }
    };
    private void doConnect(Attempt a) {
        Profile p = a.profile;
        LogSink.sec(TAG, "connect: " + p.describe());
        if (p.server.trim().isEmpty()) {
            failed(a, str(R.string.err_no_server), false);
            return;
        }
        if (p.tlsMode == Profile.TLS_PIN && ServerTrust.pin(p.tlsPin) == null) {
            failed(a, str(R.string.tls_bad_pin), false);
            return;
        }
        if (p.tlsMode != Profile.TLS_NONE && !SeNative.supportsTlsTrust()) {
            failed(a, str(R.string.tls_policy_failed), false);
            return;
        }
        // libsoftether принимает только IP: резолвим DNS-имя средствами Android
        String serverAddr = p.server.trim();
        try {
            serverAddr = java.net.InetAddress.getByName(serverAddr).getHostAddress();
            LogSink.sec(TAG, "server " + p.server + " -> " + serverAddr);
        } catch (Exception e) {
            LogSink.secE(TAG, "DNS resolve failed for " + p.server, e);
            failed(a, str(R.string.err_dns_failed, p.server), true);
            return;
        }
        long h;
        if (p.authMode == Profile.AUTH_CERT) {
            byte[] cert = readPem(p.certPath);
            byte[] key = readPem(p.keyPath);
            if (cert == null || key == null) {
                failed(a, str(R.string.err_cert_missing), false);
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
            failed(a, str(R.string.err_create_failed), false);
            return;
        }
        a.handle = h;
        if (!a.life.active()) return;
        // A4: UDP acceleration stays off no matter what the profile says. In
        // the engine's UDP path a server that refuses encryption still gets the
        // inner frame in the clear, and the receive branch can hand out a slice
        // of a temporary buffer. Until the engine proves confidentiality and
        // integrity per frame, the protected TCP channel is the only transport.
        boolean udpAccel = p.udpAccel && UDP_ACCEL_SAFE;
        if (p.udpAccel && !udpAccel) {
            LogSink.secW(TAG, "udp accel requested by this profile, refused: "
                    + "protected TCP only until the engine can guarantee "
                    + "confidentiality and integrity for every UDP frame");
        }
        SeNative.configure(h, p.maxConn, p.halfDuplex, p.compress, udpAccel,
                p.reconnect, p.mtu, CONNECT_TIMEOUT_MS);

        // The engine must know the same network set the tun will get (TO-9):
        // without it the self-healing route logic would pull an excluded
        // subnet right back into the tunnel. After configure(), before connect().
        applyEngineRoutes(h, p);
        // T1: authenticate the server before any hub credentials go out. The
        // engine checks the certificate during its own TLS handshake, which is
        // inside softether_connect() below.
        authenticatedPeer = null;
        if (!SeNative.applyTrust(h, p, p.tlsMode == Profile.TLS_VERIFY ? caBundlePem() : "")) {
            failed(a, str(R.string.tls_policy_failed), false);
            return;
        }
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
            LogSink.sec(TAG, "static ip: " + p.staticIp + " mask " + p.staticMask
                    + " gw " + p.staticGw);
        } else {
            SeNative.setStaticIpv4(h, "", "", "");
        }

        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (Exception e) {
            LogSink.e(TAG, "createPipe failed", e);
            failed(a, str(R.string.err_bootstrap_failed, String.valueOf(e)), true);
            return;
        }
        a.bootstrap = pipe;
        SeNative.setTunnelFd(h, pipe[0].getFd());

        a.post(() -> setState(STATE_CONNECTING, str(R.string.st_connecting_to, p.server, p.port), true));
        if (!a.life.enterConnect()) return;
        int rc = SeNative.connect(h);
        if (!a.life.leaveConnect()) return;
        if (rc != 0) {
            if (rc == -13) { // SOFTETHER_ERR_PEER_CERT: peer was reached and rejected.
                failed(a, str(R.string.tls_peer_rejected), false);
            } else if (rc == -5) {
                // AUTH_FAILED: wrong hub user, wrong auth type, or the server
                // does not trust our certificate. Retrying cannot fix that.
                failed(a, str(R.string.err_auth_hint, errText(rc),
                        p.hub.trim(), p.user, authModeName(p.authMode)), false);
            } else {
                failed(a, str(R.string.err_connect_failed, errText(rc)), true);
            }
            return;
        }
        // SoftEther's DHCP exchange runs inside the data loop (DISCOVER/REQUEST go
        // over the control channel, not through the tun), so the loop has to run
        // before we can learn the assigned address.
        a.post(() -> setState(STATE_CONNECTING, str(staticMode ? R.string.st_static_address : R.string.st_wait_dhcp)));
        if (!a.life.acquire()) return;
        new Thread(() -> {
            try {
                int result = SeNative.runDataLoop(h);
                failed(a, str(R.string.st_interrupted, result), true);
            } catch (RuntimeException | LinkageError e) { failed(a, e.toString(), true); }
            finally { a.life.release(); }
        }, "se-loop").start();

        int ip = 0;
        int dhcpWait = staticMode ? 15 : 100; // static: just give the adapter a moment
        for (int i = 0; i < dhcpWait && a.life.active(); i++) {
            if (!a.life.active()) {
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
        if (!a.life.active()) {
            LogSink.w(TAG, "client abandoned before establishing the tunnel");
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
        LogSink.sec(TAG, (staticMode ? "static: ip=" : "dhcp: ip=") + ipStr + "/" + prefix
                + " gw=" + gwStr + " mask=" + Integer.toHexString(mask));
        if (ip == 0) {
            failed(a, str(staticMode ? R.string.err_no_static_ip : R.string.err_no_dhcp_ip), true);
            return;
        }

        a.post(() -> setState(STATE_CONNECTING, str(R.string.st_tunnel, ipStr), true));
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
        if (!bad4.isEmpty() && ((p.routingMode == Profile.ROUTE_ONLY && hasBadRoute(p.include4))
                || (p.routingMode == Profile.ROUTE_EXCEPT && hasBadRoute(p.exclude4)))) {
            failed(a, str(R.string.err_establish_failed, "invalid IPv4 route"), false);
            return;
        }
        if (p.routingMode == Profile.ROUTE_ONLY) {
            if (include4.isEmpty()) {
                // defensive: the UI blocks an empty "only" list (TO-7); a
                // profile edited by hand must still get a usable tunnel
                LogSink.secW(TAG, "route: only-list empty, falling back to " + ipStr + "/" + prefix);
                addRouteChecked(b, routed, ip, prefix);
            } else {
                for (NetLists.Cidr c : include4) {
                    if (!addRouteChecked(b, routed, c.network, c.prefix)) {
                        failed(a, str(R.string.err_establish_failed, "route rejected: " + NetLists.fmt(c)), false);
                        return;
                    }
                }
            }
        } else if (p.routingMode == Profile.ROUTE_EXCEPT && !exclude4.isEmpty()) {
            if (Build.VERSION.SDK_INT >= 33) {
                if (!addRouteChecked(b, routed, 0, 0)) {
                    failed(a, str(R.string.err_establish_failed, "default route rejected"), false);
                    return;
                }
                for (NetLists.Cidr c : exclude4) {
                    try {
                        b.excludeRoute(new android.net.IpPrefix(
                                java.net.InetAddress.getByName(SeVpnService.ipString(c.network)),
                                c.prefix));
                        routed.add("!" + NetLists.fmt(c));
                    } catch (Exception e) {
                        failed(a, str(R.string.err_establish_failed, "excludeRoute: " + NetLists.fmt(c)), false);
                        return;
                    }
                }
            } else {
                // no excludeRoute below API 33: carve the complement out of
                // 0.0.0.0/0 (TO-8), capped at NetLists.MAX_PREFIXES
                java.util.List<NetLists.Cidr> comp = NetLists.complement(exclude4);
                if (comp == null) {
                    failed(a, str(R.string.err_establish_failed, "route exclusion exceeds prefix limit"), false);
                    return;
                }
                for (NetLists.Cidr c : comp) {
                    if (!addRouteChecked(b, routed, c.network, c.prefix)) {
                        failed(a, str(R.string.err_establish_failed, "route rejected: " + NetLists.fmt(c)), false);
                        return;
                    }
                }
                LogSink.i(TAG, "route: " + routed.size() + " prefixes from "
                        + exclude4.size() + " exclusions (no excludeRoute below API 33)");
            }
        } else {
            if (!addRouteChecked(b, routed, 0, 0)) {
                failed(a, str(R.string.err_establish_failed, "0.0.0.0/0 rejected"), false);
                return;
            }
        }
        if (routed.isEmpty()) {
            // A tunnel without a single route silently protects nothing: say so
            // instead of reporting a healthy session.
            failed(a, str(R.string.err_establish_failed, "no usable route"), false);
            return;
        }
        LogSink.sec(TAG, "route: " + android.text.TextUtils.join(", ", routed)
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
                LogSink.secW(TAG, "addDnsServer(" + server + ") failed: " + e);
            }
        }
        dns = dnsServers.isEmpty() ? "" : android.text.TextUtils.join(", ", dnsServers);
        final String assignedDns = dns;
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
        if (sFilterFailed || sFilterDropped > 0) {
            failed(a, str(R.string.err_establish_failed, "per-app filter not fully applied"), false);
            return;
        }
        b.setConfigureIntent(PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), piFlags()));

        ParcelFileDescriptor t;
        try {
            t = b.establish();
        } catch (Exception e) {
            LogSink.e(TAG, "establish threw", e);
            failed(a, str(R.string.err_establish_failed, String.valueOf(e)), false);
            return;
        }
        if (t == null) {
            failed(a, str(R.string.err_no_permission), false);
            return;
        }
        a.tun = t;
        int rrc = SeNative.replaceTunFd(h, t.getFd());
        LogSink.i(TAG, "replace_tun_fd -> " + rrc);
        if (rrc != 0) {
            failed(a, str(R.string.err_replace_fd, rrc), false);
            return;
        }
        a.closeBootstrap();
        a.post(() -> {
            reconnectAttempt = 0; lastNetwork = null;
            sIp = ipStr; sGw = gwStr; sDns = assignedDns; sPrefix = prefix; sRoutes = routed;
            sInnerMac = p.innerMac; authenticatedPeer = p.tlsMode == Profile.TLS_NONE ? null : p;
            if (p.routingMode == Profile.ROUTE_ONLY) schedulePlatformRouteCheck(a, true, p.include4);
            setState(STATE_CONNECTED, assignedDns.isEmpty() ? str(R.string.st_connected, ipStr, gwStr)
                    : str(R.string.st_connected_dns, ipStr, gwStr, assignedDns), true);
            handler.postDelayed(ticker, 1000);
        });
    }

    private static final int[] BACKOFF_SEC = {1, 2, 5, 10, 30, 60};
    private final Runnable reconnectTask = () -> { retryDue = true; advance(); };
    private void failed(Attempt a, String message, boolean retry) { a.post(() -> end(a, message, retry)); }
    private void end(Attempt a, String reason, boolean retry) {
        if (a == null || slot != a || !a.life.active()) return;
        retire();
        sIp = sGw = sDns = ""; sPrefix = 0; sRoutes = java.util.Collections.emptyList();
        if (retry && a.profile.reconnect) {
            sReconnectsTotal++; retryDue = false;
            int delay = BACKOFF_SEC[Math.min(reconnectAttempt++, BACKOFF_SEC.length - 1)];
            setState(STATE_RECONNECTING, str(R.string.st_reconnecting, delay));
            handler.postDelayed(reconnectTask, delay * 1000L);
        } else {
            wanted = null; clearSnapshot(); setState(STATE_ERROR, reason, true);
        }
    }
    private void disconnectAsync() {
        stopping = true; wanted = null; retryDue = false; handler.removeCallbacks(reconnectTask);
        setState(STATE_DISCONNECTING, str(R.string.st_disconnecting)); retire(); advance();
    }
    private void retire() {
        handler.removeCallbacks(ticker); handler.removeCallbacks(connectWatchdog);
        Attempt a = slot;
        if (a == null || !a.life.retire()) return;
        new Thread(() -> {
            try { long h = a.handle; if (h != 0) SeNative.requestStop(h); }
            finally { a.life.stopped(); }
        }, "se-stop").start();
    }
    private void clearSnapshot() {
        sIp = sGw = sDns = sProfileId = sProfileName = sInnerMac = "";
        authenticatedPeer = null;
        sPrefix = 0; sRoutes = java.util.Collections.emptyList();
        sRx = sTx = sRxSpeed = sTxSpeed = speedAt = 0;
        speedRxBase = speedTxBase = -1; lastNativeState = -1;
    }

    // ------------------------------------------------------------- status/UI

    /**
     * The framework installs routes when establish() returns, but some ROMs add
     * a default route on top of the ones we asked for. Look at the kernel table
     * twice (immediately and after a few seconds) and remember the verdict.
     */
    private void schedulePlatformRouteCheck(Attempt a, final boolean splitRequested, final String splitNet) {
        if (!splitRequested) {
            return;
        }
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable check = () -> {
            if (slot != a || !a.life.active()) return;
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
        setState(state, detail, false);
    }

    /**
     * @param sensitive the detail carries an address, a hub or a login: written
     *                  with the {@code @>} marker so the export masks it first
     *                  and verifies it afterwards (LOG-7)
     */
    private static void setState(int state, String detail, boolean sensitive) {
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
        if (sensitive) {
            LogSink.sec(TAG, "state=" + stateName(state) + " :: " + detail);
        } else {
            LogSink.i(TAG, "state=" + stateName(state) + " :: " + detail);
        }
        SeVpnService inst = sInstance;
        if (inst != null) {
            // one broadcast per state change: the tile and the widget just
            // re-render from the static snapshot (QSW-1)
            try {
                inst.sendBroadcast(new Intent(ACTION_STATE_CHANGED)
                        .setPackage(inst.getPackageName())
                        // PAR-15: the warning line listens for this too
                        .putExtra("filterDropped", sFilterDropped)
                        .putExtra("filterTotal", sFilterTotal));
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
            Attempt a = slot;
            if (a == null || !a.life.acquire()) return;
            long h = a.handle;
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
                        LogSink.d(TAG, "stats: bytes_sent=" + st[0] + " bytes_recv=" + st[1]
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
                    sDeadChannelHealsTotal++; sDeadChannelLastAt = System.currentTimeMillis();
                    failed(a, str(R.string.st_dead_channel), true);
                } else if (act == DeadChannelWatchdog.GIVE_UP) {
                    sDeadChannelGiveupsTotal++; sDeadChannelLastAt = System.currentTimeMillis();
                    failed(a, str(R.string.st_dead_channel), false);
                }
            } catch (Throwable t) {
                LogSink.e(TAG, "ticker", t);
            } finally { a.life.release(); }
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
    private boolean startVpnForeground() {
        try {
            Notification n = buildNotification(str(R.string.notif_connecting));
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foreground = true;
            return true;
        } catch (RuntimeException e) {
            LogSink.e(TAG, "Foreground promotion failed", e);
            return false;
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
        if (sFilterFailed) {
            // B4: the whole filter was refused - not the same as a few
            // packages the system could not see
            text = text + " · app filter not applied";
        } else if (sFilterDropped > 0) {
            // PAR-15: the tunnel is up, but the app filter is not what the
            // profile says - English, a technical tail like "rc="
            text = text + " · app filter incomplete";
        }
        if (sState == STATE_CONNECTED && authenticatedPeer == null) {
            text = text + " · " + str(R.string.val_not_verified);
        }
        if (sState == STATE_CONNECTED) {
            text = text + " · ↓" + fmt(sRx) + " ↑" + fmt(sTx);
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }

    /** Called from the native event callback (any thread). */
    static void onNativeEvent(int event, int state) {
        Attempt a = worker.get();
        if (a != null && a == slot && a.life.active()) a.progress = SystemClock.elapsedRealtime();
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
            LogSink.sec(TAG, "mac: random per connect");
            return;
        }
        byte[] mac = Profile.macToBytes(p.innerMac);
        if (mac == null) {
            mac = Profile.macToBytes(Profile.generateMac());
            p.innerMac = Profile.macToString(mac);
            // The unsaved form (pending) carries the MAC to the post-success
            // save; a stored profile gets it right away so a reconnect keeps it.
            synchronized (Profiles.class) {
                if (Profiles.revision(this, p.id) == wantedRevision && Profiles.ids(this).contains(p.id)
                        && Profiles.save(this, p)) wantedRevision = Profiles.revision(this, p.id);
            }
            LogSink.sec(TAG, "mac: generated " + p.innerMac + " (stable, saved to profile)");
        } else {
            LogSink.sec(TAG, "mac: stable " + p.innerMac);
        }
        SeNative.setInnerMac(h, mac);
    }

    /**
     * Per-app membership (PAR-3, PAR-4): allow = our package (always, so the
     * probes and MCP stay alive) + the chosen list; block = the chosen list
     * minus our package. Unknown packages are dropped here as well: the picker
     * cleans on open, but a stale entry in the prefs would make
     * addAllowedApplication throw and kill the connect.
     *
     * <p>PAR-15: whatever did not make it into the filter is counted, and the
     * count travels to the status card and the notification. A tunnel whose
     * filter silently did not apply is worse than no tunnel: the user believes
     * one app is excluded while everything goes through.
     */
    private static boolean hasBadRoute(String text) {
        java.util.List<String> bad = new java.util.ArrayList<>();
        NetLists.parse(text, bad);
        return !bad.isEmpty();
    }

    private void applyPerAppFilters(Builder b, Profile p) {
        sFilterDropped = 0;
        sFilterTotal = 0;
        sFilterFailed = false;
        if (p.appMode == Profile.APP_OFF) return;
        if (Build.VERSION.SDK_INT < 21) {
            sFilterFailed = true;
            return;
        }
        android.content.pm.PackageManager pm = getPackageManager();
        java.util.List<String> saved = splitPackages(
                p.appMode == Profile.APP_ALLOW ? p.appsAllow : p.appsBlock);
        sFilterTotal = saved.size();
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
            sFilterDropped = Math.max(0, sFilterTotal
                    - (p.appMode == Profile.APP_ALLOW ? allow.size() : block.size()));
        } catch (Exception e) {
            // The caller discards the partially configured Builder.
            sFilterDropped = sFilterTotal;
            sFilterFailed = true;
            LogSink.w(TAG, "per-app filter failed: " + e);
        }
        if (sFilterDropped > 0) {
            LogSink.i(TAG, "per-app: dropped " + sFilterDropped + " of " + sFilterTotal);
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

    static String tlsModeName(int mode) {
        switch (mode) {
            case Profile.TLS_VERIFY: return "verify";
            case Profile.TLS_PIN: return "pin";
            default: return "off";
        }
    }

    /** Mozilla CA bundle shipped in assets; cached, "" when missing. */
    private String caBundlePem() {
        String cached = sCaPem;
        if (cached != null) {
            return cached;
        }
        String pem = "";
        try (java.io.InputStream in = getAssets().open("ca-bundle.pem")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            pem = bos.toString("UTF-8");
        } catch (Exception e) {
            LogSink.w(TAG, "no CA bundle in assets: " + e);
        }
        sCaPem = pem;
        return pem;
    }

    private static volatile String sCaPem;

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
        return NetLists.ipText(hostOrderIp);
    }

    /** Network address of {@code ip/prefix} (host order); see {@link NetLists}. */
    static int networkOf(int ip, int prefix) {
        return NetLists.networkOf(ip, prefix);
    }

    /**
     * {@code Builder.addRoute()} on the network address of the pair.
     *
     * <p>A3: from API 24 LinkAddress rejects host bits ("Bad address"), so a
     * fallback route built from the assigned address (192.0.2.37/24) crashed
     * the service on every reconnect. The address is masked first; /32 stays
     * /32 and keeps all four octets.
     *
     * @return true when the route went in, false when the platform refused it
     *         (logged, and the caller decides whether an empty set is fatal)
     */
    private boolean addRouteChecked(Builder b, java.util.List<String> routed, int ip, int prefix) {
        int p = Math.max(0, Math.min(32, prefix));
        String net = ipString(networkOf(ip, p));
        try {
            b.addRoute(net, p);
            routed.add(net + "/" + p);
            return true;
        } catch (IllegalArgumentException e) {
            LogSink.secW(TAG, "route " + net + "/" + p + " rejected by the platform: " + e);
            return false;
        } catch (Throwable t) {
            LogSink.secW(TAG, "route " + net + "/" + p + " failed: " + t);
            return false;
        }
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