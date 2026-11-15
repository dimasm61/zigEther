package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.SharedPreferences;

/** Connection profile + persisted settings. */
public final class Profile {

    private static final String PREFS = "softether_tv";

    /** UI language code (see LocaleHelper.CODES); "en" is the base language. */
    public String language = "en";

    public static final int IP_DHCP = 0;
    public static final int IP_STATIC = 1;

    public String name = "Home";
    public String server = "";
    public int port = 443;
    public String user = "";
    public String password = "";
    public String hub = "VPN";

    /** IP_DHCP or IP_STATIC */
    public int ipMode = IP_DHCP;
    public String staticIp = "";
    public String staticMask = "255.255.255.0";
    public String staticGw = "";

    /** One TCP connection is what the desktop client uses and what the
     *  zig stack handles best: with 4 parallel connections a 10 MB transfer
     *  stalls after ~6 MB (measured on the three test devices). */
    public int maxConn = 1;
    public boolean halfDuplex = false;
    public boolean compress = false;
    public boolean udpAccel = false;
    public boolean reconnect = true;
    public int mtu = 1500;
    public String dns = "";
    public boolean autoconnect = true;
    /** Diagnostic listener (TCP 28765) - off unless the user asks for it. */
    public boolean benchServer = false;

    /** Hub auth type. Radius/NT Domain is just password auth on the client side. */
    public static final int AUTH_ANONYMOUS = 0;
    public static final int AUTH_PASSWORD = 1;
    public static final int AUTH_CERT = 3;
    public int authMode = AUTH_PASSWORD;
    /** PEM files copied into filesDir/certs when the certificate mode is on. */
    public String certPath = "";
    /** Last three addresses typed on the diagnostics screen, newest first,
     *  ';'-separated, at most 10 entries - one shared history for all fields. */
    public String diagHistory = "";
    /** Result of the last successful link test (0 = never run). */
    public long testDownBps = 0;
    public long testUpBps = 0;
    public long testAt = 0;
    public String keyPath = "";
    /** true = only the VPN subnet goes through the tunnel, everything else uses
     *  the device's own internet (split tunnel). false = full tunnel. */
    public boolean splitTunnel = true;
    /** VPN subnet in CIDR form, used in split-tunnel mode. */
    public String splitNet = "10.10.7.0/24";
    /** true if the client was connected when the device/app last stopped. */
    public boolean wasConnected = false;

    /** Known services inside the home VPN network — used by the ping buttons. */
    public String svc1 = "";
    public String svc2 = "";
    public String svc3 = "";

    public static Profile load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Profile p = new Profile();
        p.language = sp.getString("language", p.language);
        p.name = sp.getString("name", p.name);
        p.server = sp.getString("server", p.server);
        p.port = sp.getInt("port", p.port);
        p.user = sp.getString("user", p.user);
        p.password = sp.getString("password", p.password);
        p.hub = sp.getString("hub", p.hub);
        p.ipMode = sp.getInt("ipMode", p.ipMode);
        p.staticIp = sp.getString("staticIp", p.staticIp);
        p.staticMask = sp.getString("staticMask", p.staticMask);
        p.staticGw = sp.getString("staticGw", p.staticGw);
        p.maxConn = sp.getInt("maxConn", p.maxConn);
        p.halfDuplex = sp.getBoolean("halfDuplex", p.halfDuplex);
        p.compress = sp.getBoolean("compress", p.compress);
        p.udpAccel = sp.getBoolean("udpAccel", p.udpAccel);
        p.reconnect = sp.getBoolean("reconnect", p.reconnect);
        p.mtu = sp.getInt("mtu", p.mtu);
        p.dns = sp.getString("dns", p.dns);
        p.autoconnect = sp.getBoolean("autoconnect", p.autoconnect);
        p.benchServer = sp.getBoolean("benchServer", p.benchServer);
        p.authMode = sp.getInt("authMode", p.authMode);
        p.certPath = sp.getString("certPath", p.certPath != null ? p.certPath : "");
        p.diagHistory = sp.getString("diagHistory", "");
        p.testDownBps = sp.getLong("testDownBps", 0);
        p.testUpBps = sp.getLong("testUpBps", 0);
        p.testAt = sp.getLong("testAt", 0);
        p.keyPath = sp.getString("keyPath", p.keyPath != null ? p.keyPath : "");
        p.splitTunnel = sp.getBoolean("splitTunnel", p.splitTunnel);
        p.splitNet = sp.getString("splitNet", p.splitNet);
        p.wasConnected = sp.getBoolean("wasConnected", false);
        p.svc1 = sp.getString("svc1", p.svc1);
        p.svc2 = sp.getString("svc2", p.svc2);
        p.svc3 = sp.getString("svc3", p.svc3);
        return p;
    }

    public void save(Context ctx) {
        SharedPreferences.Editor e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putString("language", language);
        e.putString("name", name);
        e.putString("server", server);
        e.putInt("port", port);
        e.putString("user", user);
        e.putString("password", password);
        e.putString("hub", hub);
        e.putInt("ipMode", ipMode);
        e.putString("staticIp", staticIp);
        e.putString("staticMask", staticMask);
        e.putString("staticGw", staticGw);
        e.putInt("maxConn", maxConn);
        e.putBoolean("halfDuplex", halfDuplex);
        e.putBoolean("compress", compress);
        e.putBoolean("udpAccel", udpAccel);
        e.putBoolean("reconnect", reconnect);
        e.putInt("mtu", mtu);
        e.putString("dns", dns);
        e.putBoolean("autoconnect", autoconnect);
        e.putBoolean("benchServer", benchServer);
        e.putInt("authMode", authMode);
        e.putString("certPath", certPath);
        e.putString("diagHistory", diagHistory);
        e.putLong("testDownBps", testDownBps);
        e.putLong("testUpBps", testUpBps);
        e.putLong("testAt", testAt);
        e.putString("keyPath", keyPath);
        e.putBoolean("splitTunnel", splitTunnel);
        e.putString("splitNet", splitNet);
        e.putBoolean("wasConnected", wasConnected);
        e.putString("svc1", svc1);
        e.putString("svc2", svc2);
        e.putString("svc3", svc3);
        e.apply();
    }

    /** Mask the password for log output. Never log the real value. */
    public String describe() {
        return "name=" + name + " server=" + server + ":" + port + " hub=" + hub
                + " user=" + user + " pass=" + (password.isEmpty() ? "<empty>" : "***")
                + " ipMode=" + (ipMode == IP_STATIC ? "static" : "dhcp")
                + (ipMode == IP_STATIC ? ("(" + staticIp + "/" + staticMask + " gw " + staticGw + ")") : "")
                + " maxConn=" + maxConn + " half=" + halfDuplex + " compress=" + compress
                + " udpAccel=" + udpAccel + " reconnect=" + reconnect + " mtu=" + mtu
                + " dns=" + (dns.isEmpty() ? "<auto>" : dns);
    }
}
