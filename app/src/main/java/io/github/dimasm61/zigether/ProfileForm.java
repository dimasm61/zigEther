package io.github.dimasm61.zigether;

import android.content.Context;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One place that turns a field map into a saved profile.
 *
 * <p>The web page ({@link ConfigServer}) and the MCP tools
 * ({@code zigether_set_profile}, {@code zigether_profiles}) all go through
 * here: the contract is the web-form keys (camelCase, booleans as
 * "on"/"true", ipMode as "static"/"dhcp"), so a tool cannot drift away from the
 * page. Missing key = keep the value the profile already had; an empty password
 * = keep the saved one.
 */
final class ProfileForm {

    private static final String TAG = "ProfileForm";

    private ProfileForm() {
    }

    /** Saves into the active profile. */
    static Profile save(Context app, Map<String, String> f) {
        return save(app, Profiles.activeId(app), f);
    }

    /**
     * Saves the fields present in {@code f} into {@code profileId}; returns the
     * profile now in effect. The name is validated here as well: an invalid or
     * duplicate name leaves the old one in place and reports it as an error
     * message, so a tool cannot create two profiles with one certificate
     * directory.
     */
    static Profile save(Context app, String profileId, Map<String, String> f) {
        Profile old = Profiles.load(app, profileId);
        Profile p = new Profile();
        p.id = old.id;
        p.tlsMode = old.tlsMode;
        if (f.containsKey("tlsMode")) {
            String mode = trimToEmpty(f.get("tlsMode"));
            if ("verify".equals(mode)) p.tlsMode = Profile.TLS_VERIFY;
            else if ("pin".equals(mode)) p.tlsMode = Profile.TLS_PIN;
            else if ("off".equals(mode)) p.tlsMode = Profile.TLS_NONE;
            else throw new IllegalArgumentException("Invalid server authentication mode");
        }
        String rawPin = f.containsKey("tlsPin") ? trimToEmpty(f.get("tlsPin")) : old.tlsPin;
        String digest = ServerTrust.pin(rawPin);
        if (digest == null && (p.tlsMode == Profile.TLS_PIN || !rawPin.isEmpty())) {
            throw new IllegalArgumentException(app.getString(R.string.tls_bad_pin));
        }
        p.tlsPin = digest == null ? "" : digest;
        String wantName = trimToEmpty(f.get("name"));
        if (!wantName.isEmpty()) {
            p.name = Profiles.validateName(app, old.id, wantName) == 0 ? wantName : old.name;
        } else {
            p.name = old.name;
        }
        p.server = f.containsKey("server") ? trimToEmpty(f.get("server")) : old.server;
        p.port = clamp(parseInt(f.get("port"), old.port), 1, 65535);
        p.user = f.containsKey("user") ? trimToEmpty(f.get("user")) : old.user;
        String pass = f.get("password");
        // neither the page nor a tool ever receives the saved password:
        // an empty field means "keep it"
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
        // Remote interfaces never import identity files. Only the local editor replaces them.
        p.certPath = old.certPath;
        p.keyPath = old.keyPath;
        p.halfDuplex = flag(f, "halfDuplex", old.halfDuplex);
        p.compress = flag(f, "compress", old.compress);
        // "udpAccel" is the positive field; "noUdp" is the old inverted one and
        // still accepted so an older page/agent keeps working
        if (f.containsKey("udpAccel")) {
            p.udpAccel = on(f.get("udpAccel"));
        } else if (f.containsKey("noUdp")) {
            p.udpAccel = !on(f.get("noUdp"));
        } else {
            p.udpAccel = old.udpAccel;
        }
        p.reconnect = flag(f, "reconnect", old.reconnect);
        p.autoconnect = flag(f, "autoconnect", old.autoconnect);
        p.splitTunnel = flag(f, "splitTunnel", old.splitTunnel);
        p.splitNet = def(trimToEmpty(f.get("splitNet")), old.splitNet);
        applyExtended(f, old, p);
        if (p.halfDuplex && p.maxConn < 2) {
            p.maxConn = 2;   // half duplex needs two TCP channels, see Profile
        }
        if (!Profiles.saveIfCurrent(app, p, old.storedRevision)) {
            throw new IllegalArgumentException("Profile write failed; reload and retry");
        }
        LogSink.sec(TAG, "saved " + p.describe());
        return p;
    }

    /** Profile as tool/page output: every field except the password. */
    static Map<String, Object> visible(Profile p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", p.id);
        m.put("name", p.name);
        m.put("server", p.server);
        m.put("port", p.port);
        m.put("user", p.user);
        m.put("password_set", p.password != null && !p.password.isEmpty());
        m.put("hub", p.hub);
        m.put("ipMode", p.ipMode == Profile.IP_STATIC ? "static" : "dhcp");
        m.put("staticIp", p.staticIp);
        m.put("staticMask", p.staticMask);
        m.put("staticGw", p.staticGw);
        m.put("maxConn", p.maxConn);
        m.put("halfDuplex", p.halfDuplex);
        m.put("compress", p.compress);
        m.put("udpAccel", p.udpAccel);
        // kept for older agents/pages that only know the inverted field
        m.put("noUdp", !p.udpAccel);
        m.put("reconnect", p.reconnect);
        m.put("mtu", p.mtu);
        m.put("dns", p.dns);
        m.put("autoconnect", p.autoconnect);
        m.put("splitTunnel", p.splitTunnel);
        m.put("splitNet", p.splitNet);
        m.put("authMode", p.authMode);
        m.put("certPath", p.certPath);
        m.put("keyPath", p.keyPath);
        m.putAll(extendedVisible(p));
        return m;
    }

    /**
     * Extended fields (TO-18): routing mode + both subnet lists, the IPv6
     * block, per-app mode and counts, MAC mode. The routing mode is the source
     * of truth; splitTunnel/splitNet above remain the legacy view of it.
     */
    static Map<String, Object> extendedVisible(Profile p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("routingMode", Profile.routingModeName(p.routingMode));
        m.put("include4", p.include4);
        m.put("exclude4", p.exclude4);
        m.put("ipv6", p.ipv6);
        m.put("appMode", Profile.appModeName(p.appMode));
        m.put("appCountAllow", NetLists.splitPackages(p.appsAllow).size());
        m.put("appCountBlock", NetLists.splitPackages(p.appsBlock).size());
        m.put("randomMacPerConnect", p.randomMacPerConnect);
        m.put("tlsMode", SeVpnService.tlsModeName(p.tlsMode));
        m.put("tlsPinSet", p.tlsPin != null && !p.tlsPin.isEmpty());
        m.put("tlsPin", p.tlsPin);
        m.put("innerMac", p.innerMac);
        m.put("deadWindowSec", p.deadWindowSec);
        m.put("deadCooldownSec", p.deadCooldownSec);
        m.put("deadMaxHeals", p.deadMaxHeals);
        return m;
    }

    /**
     * Extended keys of the web form / MCP tools (TO-18): routingMode as
     * "all"/"only"/"except" (splitTunnel=true still maps to "only"), include4 /
     * exclude4 CIDR lists, ipv6 on/off, appMode "off"/"allow"/"block",
     * appsAllow / appsBlock package lists, randomMacPerConnect.
     */
    private static void applyExtended(Map<String, String> f, Profile old, Profile p) {
        if (f.containsKey("routingMode")) {
            String m = trimToEmpty(f.get("routingMode"));
            if ("only".equals(m)) {
                p.routingMode = Profile.ROUTE_ONLY;
            } else if ("except".equals(m)) {
                p.routingMode = Profile.ROUTE_EXCEPT;
            } else if ("all".equals(m)) {
                p.routingMode = Profile.ROUTE_ALL;
            } else {
                p.routingMode = old.routingMode;
            }
        } else if (f.containsKey("splitTunnel")) {
            // legacy callers toggle the split with the old checkbox
            p.routingMode = on(f.get("splitTunnel"))
                    ? Profile.ROUTE_ONLY
                    : (old.routingMode == Profile.ROUTE_EXCEPT
                            ? Profile.ROUTE_EXCEPT : Profile.ROUTE_ALL);
        } else {
            p.routingMode = old.routingMode;
        }
        if (f.containsKey("include4")) {
            p.include4 = trimToEmpty(f.get("include4"));
        } else if (f.containsKey("splitNet") && p.routingMode == Profile.ROUTE_ONLY) {
            p.include4 = trimToEmpty(f.get("splitNet"));
        } else {
            p.include4 = old.include4;
        }
        p.exclude4 = f.containsKey("exclude4") ? trimToEmpty(f.get("exclude4")) : old.exclude4;
        if (f.containsKey("ipv6")) {
            p.ipv6 = on(f.get("ipv6"));
        } else {
            p.ipv6 = old.ipv6;
        }
        if (f.containsKey("appMode")) {
            String m = trimToEmpty(f.get("appMode"));
            if ("allow".equals(m)) {
                p.appMode = Profile.APP_ALLOW;
            } else if ("block".equals(m)) {
                p.appMode = Profile.APP_BLOCK;
            } else if ("off".equals(m)) {
                p.appMode = Profile.APP_OFF;
            } else {
                p.appMode = old.appMode;
            }
        } else {
            p.appMode = old.appMode;
        }
        if (f.containsKey("appsAllow")) {
            p.appsAllow = trimToEmpty(f.get("appsAllow"));
            p.autoAllow = "";   // a hand-set list has no auto-placed subset
        } else {
            p.appsAllow = old.appsAllow;
        }
        if (f.containsKey("appsBlock")) {
            p.appsBlock = trimToEmpty(f.get("appsBlock"));
            p.autoBlock = "";
        } else {
            p.appsBlock = old.appsBlock;
        }
        if (f.containsKey("randomMacPerConnect")) {
            p.randomMacPerConnect = on(f.get("randomMacPerConnect"));
        } else {
            p.randomMacPerConnect = old.randomMacPerConnect;
        }
        // The page's "New MAC" button: the server generates, the page stores it
        // in the form and sends it with the next save; an unusable value keeps
        // the old one (the same tolerant parser the native form uses).
        if (f.containsKey("innerMac")) {
            byte[] mac = Profile.macToBytes(f.get("innerMac"));
            p.innerMac = mac != null ? Profile.macToString(mac) : old.innerMac;
        } else {
            p.innerMac = old.innerMac;
        }

        // Dead channel watchdog (LIFE-12/13): window / cooldown in seconds,
        // attempts per dead streak. Clamped so a typo cannot disable the check.
        p.deadWindowSec = clamp(parseInt(f.get("deadWindowSec"), old.deadWindowSec), 10, 600);
        p.deadCooldownSec = clamp(parseInt(f.get("deadCooldownSec"), old.deadCooldownSec), 10, 1800);
        p.deadMaxHeals = clamp(parseInt(f.get("deadMaxHeals"), old.deadMaxHeals), 1, 10);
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
}