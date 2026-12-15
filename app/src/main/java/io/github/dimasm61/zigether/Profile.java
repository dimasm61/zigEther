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
public final class Profile implements Cloneable, java.io.Serializable {
    private static final long serialVersionUID = 1L;

    long storedRevision; // captured with the fields, never chosen by a caller

    Profile snapshot() {
        try { return (Profile) super.clone(); }
        catch (CloneNotSupportedException impossible) { throw new AssertionError(impossible); }
    }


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

    /* ---- Extended parameters (all per-profile, TO-3 / PAR-1) ---- */

    /** Routing mode: one choice, never two independent checkboxes (TO-5). */
    public static final int ROUTE_ALL = 0;
    public static final int ROUTE_ONLY = 1;
    public static final int ROUTE_EXCEPT = 2;

    /** ROUTE_ALL / ROUTE_ONLY / ROUTE_EXCEPT. */
    public int routingMode = ROUTE_ALL;
    /** Subnets through the VPN (active in ROUTE_ONLY), CIDR list text. */
    public String include4 = "";
    /** Subnets outside the VPN (active in ROUTE_EXCEPT), CIDR list text. */
    public String exclude4 = "";

    /** IPv6 block, off until the user asks (TO-10); needs an engine release
     *  with the IPv6 getters, until then the connect path ignores it. */
    public boolean ipv6 = false;
    public boolean ipv6Dhcp = true;
    public String ipv6Addr = "";
    public int ipv6Prefix = 64;
    public String ipv6Gw = "";
    public String ipv6Dns1 = "";
    public String ipv6Dns2 = "";
    public int ipv6RouteMode = ROUTE_ALL;
    public String include6 = "";
    public String exclude6 = "";

    /** Per-app membership: off / only chosen / except chosen (PAR-1). */
    public static final int APP_OFF = 0;
    public static final int APP_ALLOW = 1;
    public static final int APP_BLOCK = 2;

    public int appMode = APP_OFF;
    /** Package names, comma/space separated. Both lists live at once (PAR-2). */
    public String appsAllow = "";
    public String appsBlock = "";
    /** The subset the "pick popular" button placed; "reset auto" clears these. */
    public String autoAllow = "";
    public String autoBlock = "";

    /** Virtual adapter MAC; empty = generated once at the first connect. */
    public String innerMac = "";
    /** true = fresh random MAC per connect (the old engine behaviour, TO-15). */
    public boolean randomMacPerConnect = false;

    /** Dead channel watchdog, per profile: a tunnel that stays CONNECTED and
     *  receives not a single byte for {@code deadWindowSec} is dead (the hub
     *  keeps a session it no longer feeds). Recovery is a reconnect, at most
     *  once per {@code deadCooldownSec} and at most {@code deadMaxHeals} times
     *  per dead streak; after that the app says so instead of looping. */
    public static final int DEAD_WINDOW_SEC_DEFAULT = 45;
    public static final int DEAD_COOLDOWN_SEC_DEFAULT = 120;
    public static final int DEAD_MAX_HEALS_DEFAULT = 2;
    public int deadWindowSec = DEAD_WINDOW_SEC_DEFAULT;
    public int deadCooldownSec = DEAD_COOLDOWN_SEC_DEFAULT;
    public int deadMaxHeals = DEAD_MAX_HEALS_DEFAULT;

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

    /* ---- Server authentication (T1) ---- */

    /** No server certificate check (the historical behaviour: TLS, but the
     *  peer is whoever answers). Kept so an old profile does not silently
     *  change its trust model. */
    public static final int TLS_NONE = 0;
    /** Verify the chain against the trust anchors and the name/IP against the
     *  certificate (SAN). Needs an engine release that implements it. */
    public static final int TLS_VERIFY = 1;
    /** Accept the server only when the SHA-256 of its certificate matches
     *  {@link #tlsPin}: an explicit out-of-band pin, the normal choice for a
     *  self-signed home hub. */
    public static final int TLS_PIN = 2;

    /** TLS_NONE / TLS_VERIFY / TLS_PIN. */
    public int tlsMode = TLS_VERIFY;
    /** SHA-256 of the server certificate, hex, "AA:BB:..." or bare hex. */
    public String tlsPin = "";

    /** true = only the VPN subnet goes through the tunnel, everything else uses
     *  the device's own internet (split tunnel). false = full tunnel.
     *  Legacy view of {@link #routingMode}: kept so old pages/tools and old
     *  profiles keep working (TO-18). */
    public boolean splitTunnel = true;
    /** VPN subnet in CIDR form, used in split-tunnel mode. */
    public String splitNet = "10.10.7.0/24";

    /** {@code splitTunnel} re-derived from the routing mode. */
    public boolean isSplitTunnel() {
        return routingMode == ROUTE_ONLY;
    }

    /* ---- MAC helpers (TO-14..TO-16) ---- */

    /** Locally administered, unicast MAC in "5E:E6:18:7F:E9:09" form. */
    public static String generateMac() {
        byte[] b = new byte[6];
        new java.security.SecureRandom().nextBytes(b);
        b[0] = (byte) ((b[0] & 0xFC) | 0x02);
        return macToString(b);
    }

    public static String macToString(byte[] m) {
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < m.length; i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(String.format(java.util.Locale.US, "%02X", m[i] & 0xFF));
        }
        return sb.toString();
    }

    /** Tolerant parser: "5e:e6:...", "5E-E6-...", null when unusable. */
    public static byte[] macToBytes(String s) {
        if (s == null) {
            return null;
        }
        String hex = s.trim().replace(":", "").replace("-", "");
        if (hex.length() != 12) {
            return null;
        }
        byte[] out = new byte[6];
        try {
            for (int i = 0; i < 6; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
        } catch (Exception e) {
            return null;
        }
        return out;
    }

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
                + " dns=" + (dns.isEmpty() ? "<auto>" : dns)
                + " routing=" + routingModeName(routingMode)
                + " inc4=[" + include4 + "] exc4=[" + exclude4 + "]"
                + " appMode=" + appModeName(appMode)
                + " ipv6=" + ipv6 + " mac=" + (randomMacPerConnect ? "random" : "stable")
                + (innerMac.isEmpty() ? "" : "(" + innerMac + ")")
                + " deadChannel=" + deadWindowSec + "s/" + deadCooldownSec + "s/" + deadMaxHeals;
    }

    /** "all" / "only" / "except" — for logs and the MCP state. */
    public static String routingModeName(int m) {
        switch (m) {
            case ROUTE_ONLY: return "only";
            case ROUTE_EXCEPT: return "except";
            default: return "all";
        }
    }

    public static String appModeName(int m) {
        switch (m) {
            case APP_ALLOW: return "allow";
            case APP_BLOCK: return "block";
            default: return "off";
        }
    }
}
