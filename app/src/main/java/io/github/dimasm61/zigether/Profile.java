package io.github.dimasm61.zigether;

import android.content.Context;

/**
 * One connection profile: everything that decides "where and how we connect".
 *
 * <p>Language, diagnostics, benchmark and metrics are app-wide and live in
 * {@link AppPrefs}; a profile carries only the connection fields. Reading and
 * writing goes through {@link Profiles} - this class is a plain value object so
 * the VPN engine and the form contract keep working unchanged.
 */
public final class Profile {

    public static final int IP_DHCP = 0;
    public static final int IP_STATIC = 1;

    /** Hub auth type. Radius/NT Domain is just password auth on the client side. */
    public static final int AUTH_ANONYMOUS = 0;
    public static final int AUTH_PASSWORD = 1;
    public static final int AUTH_CERT = 3;

    /** Storage id ("p1".."p5"); empty on a profile that was never saved. */
    public String id = "";

    public String name = "profile-1";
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
    /** Connect at app/boot start; at most one profile carries this flag. */
    public boolean autoconnect = false;

    public int authMode = AUTH_PASSWORD;
    /** PEM files copied into files/certs/<profile name> when the certificate mode is on. */
    public String certPath = "";
    public String keyPath = "";

    /** true = only the VPN subnet goes through the tunnel, everything else uses
     *  the device's own internet (split tunnel). false = full tunnel. */
    public boolean splitTunnel = true;
    /** VPN subnet in CIDR form, used in split-tunnel mode. */
    public String splitNet = "10.10.7.0/24";

    /** The active profile; kept for the call sites that predate profiles. */
    public static Profile load(Context ctx) {
        return Profiles.active(ctx);
    }

    public static Profile load(Context ctx, String id) {
        return Profiles.load(ctx, id);
    }

    public void save(Context ctx) {
        Profiles.save(ctx, this);
    }

    /** Mask the password for log output. Never log the real value. */
    public String describe() {
        return "id=" + id + " name=" + name + " server=" + server + ":" + port + " hub=" + hub
                + " user=" + user + " pass=" + (password.isEmpty() ? "<empty>" : "***")
                + " ipMode=" + (ipMode == IP_STATIC ? "static" : "dhcp")
                + (ipMode == IP_STATIC ? ("(" + staticIp + "/" + staticMask + " gw " + staticGw + ")") : "")
                + " maxConn=" + maxConn + " half=" + halfDuplex + " compress=" + compress
                + " udpAccel=" + udpAccel + " reconnect=" + reconnect + " mtu=" + mtu
                + " dns=" + (dns.isEmpty() ? "<auto>" : dns);
    }
}
