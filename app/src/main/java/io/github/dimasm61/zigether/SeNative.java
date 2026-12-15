package io.github.dimasm61.zigether;

/** JNI facade over libsoftether.so (SoftEtherZig C API). */
public final class SeNative {

    static {
        System.loadLibrary("softether");
        System.loadLibrary("sejni");
        init();
        try {
            // Shown in the server's session window as "Client ... (Reported)"
            setClientIdentity(
                    android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                            + " (zig-client)",
                    "Android",
                    android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")");
        } catch (Throwable ignored) {
            // cosmetic only
        }
    }

    private SeNative() {
    }

    private static native void init();

    public static native String version();

    public static native long create(String server, int port, String hub, String user, String password);

    /**
     * Any auth mode: 0 anonymous, 1 password (hashed), 2 plain password
     * (Radius/NT on the server), 3 client certificate (PEM bytes).
     * The username is required in every mode - SoftEther looks the hub user up
     * by it; in the certificate mode only the password is replaced by the cert.
     */
    public static native long createAuth(String server, int port, String hub, String user,
                                         String password, int mode, byte[] certPem, byte[] keyPem);

    public static native void configure(long handle, int maxConn, boolean halfDuplex,
                                        boolean compress, boolean udpAccel, boolean reconnect,
                                        int mtu, int connectTimeoutMs);

    /** Static virtual IP; pass empty strings to clear (back to DHCP). */
    public static native void setStaticIpv4(long handle, String ip, String netmask, String gateway);

    /** Blocking: TCP connect, TLS handshake, auth, DHCP. */
    public static native int connect(long handle);

    public static native int setTunnelFd(long handle, int fd);

    public static native int replaceTunFd(long handle, int fd);

    public static native int runDataLoop(long handle);

    public static native void requestStop(long handle);

    public static native int getState(long handle);

    public static native int getAssignedIp(long handle);

    public static native int getGatewayIp(long handle);

    public static native int getAssignedMask(long handle);

    public static native int getAssignedDns1(long handle);

    public static native int getAssignedDns2(long handle);

    /** Routes: hand the engine the same network set the Builder gets (TO-9). */
    public static native void setEnableCustomRoutes(long handle, boolean on);

    public static native void setIpv4Include(long handle, String routes);

    public static native void setIpv4Exclude(long handle, String routes);

    /** Inner adapter MAC (TO-14..TO-16); mac is 6 bytes or null (= random). */
    public static native void setInnerMac(long handle, byte[] mac);

    /** The MAC the adapter uses (or will use); 6 bytes, zeros when unset. */
    public static native byte[] getInnerMac(long handle);

    public static native long[] getStats(long handle);

    public static native int disconnect(long handle);

    public static native void destroy(long handle);

    public static native void setVerbose(long handle, boolean on);

    /**
     * Server certificate verification (T1). Present in every engine release
     * since 0.3.13, but only an engine from 0.3.16 actually implements the
     * positive branch; see {@link #supportsTlsTrust()}.
     */
    public static native void setVerifyCertificate(long handle, boolean verify);

    /** Hostname for the certificate/SAN check and SNI; the dial target may be
     *  an IP literal after DNS resolution. Absent before 0.3.16. */
    public static native void setServerHostname(long handle, String hostname);

    /**
     * Trust anchors (PEM bundle, "" = system store).
     *
     * @return false when the loaded engine has no such FFI (before 0.3.16) -
     *         the setters are weak symbols in libsejni, so an old library stays
     *         loadable and simply cannot authenticate the server.
     */
    public static native boolean setCaPem(long handle, String pem);

    /** Pinned SHA-256 of the server certificate as bare hex; "" clears it. */
    public static native boolean setPinnedCert(long handle, String sha256Hex);

    /**
     * True when the engine can authenticate the server at all. Older builds
     * carry the FFI for {@code verify_certificate} but leave OpenSSL in
     * SSL_VERIFY_NONE, so turning the switch on would be a lie: the profile
     * form says so instead of pretending.
     */
    static boolean supportsTlsTrust() {
        try {
            return hasStrictTrust();
        } catch (Throwable t) {
            return false;
        }
    }

    /** "0.3.16" / "v0.3.16-zigether.1" -> at least 0.3.16. */
    static boolean versionAtLeast(String v, int major, int minor, int patch) {
        if (v == null) {
            return false;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+)\\.(\\d+)\\.(\\d+)").matcher(v);
        if (!m.find()) {
            return false;
        }
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        int c = Integer.parseInt(m.group(3));
        if (a != major) {
            return a > major;
        }
        if (b != minor) {
            return b > minor;
        }
        return c >= patch;
    }

    /**
     * Calls a trust setter only when the loaded engine has it. A missing
     * symbol must never take the whole library down: an older engine keeps
     * working, it just cannot authenticate the server.
     */
    private static native boolean hasStrictTrust();
    private static native boolean configureStrictTrust(long h, String host, String ca, String pin);

    static boolean applyTrust(final long handle, final Profile p, String caPem) {
        try {
            return ServerTrust.apply(p.tlsMode, p.server, caPem, p.tlsPin, new ServerTrust.Engine() {
                public boolean none() {
                    setVerifyCertificate(handle, false);
                    setServerHostname(handle, p.server.trim());
                    return true;
                }
                public boolean strict(String host, String ca, String pin) {
                    return configureStrictTrust(handle, host, ca, pin);
                }
            });
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    private static String safeVersion() {
        try {
            return version();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Hostname / OS name / OS version reported to the server. */
    public static native void setClientIdentity(String hostname, String osName, String osVersion);

    /** ICMP echo; returns RTT in ms or a negative code (see sejni.c). */
    public static native int ping(String host, int timeoutMs);

    /* ---- callbacks from native threads ---- */

    static void onLog(int level, String msg) {
        LogSink.nativeLog(level, msg);
    }

    static void onEvent(int event, int state) {
        SeVpnService.onNativeEvent(event, state);
    }

    /**
     * libsoftether calls this for every socket it dials to the server: the
     * socket must be exempted from the tunnel routing, otherwise the TLS
     * handshake would loop into our own tun. Returns the fd, or -1 on failure.
     */
    static int protectFd(int fd) {
        SeVpnService svc = SeVpnService.current();
        if (svc == null) {
            LogSink.w("SeNative", "protect(" + fd + "): service is null");
            return -1;
        }
        try {
            boolean ok = svc.protect(fd);
            LogSink.i("SeNative", "protect(" + fd + ") -> " + ok);
            return ok ? fd : -1;
        } catch (Throwable t) {
            LogSink.e("SeNative", "protect(" + fd + ") failed: " + t);
            return -1;
        }
    }
}
