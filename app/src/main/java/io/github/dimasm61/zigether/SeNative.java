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
