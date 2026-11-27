package io.github.dimasm61.zigether;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One place that turns a field map into the saved profile.
 *
 * <p>The web page ({@link ConfigServer}) and the MCP tool
 * {@code zigether_set_profile} both go through here: the contract is the
 * web-form keys (camelCase, booleans as "on"/"", ipMode as "static"/"dhcp"),
 * so a tool cannot drift away from the page. Missing key = keep the value the
 * profile already had; an empty password = keep the saved one.
 */
final class ProfileForm {

    private static final String TAG = "ProfileForm";

    private ProfileForm() {
    }

    /** Saves the fields present in {@code f}; returns the profile now in effect. */
    static Profile save(Context app, Map<String, String> f) {
        Profile old = Profile.load(app);
        Profile p = new Profile();
        p.language = LocaleHelper.isValid(f.get("language")) ? f.get("language") : old.language;
        p.name = def(trimToEmpty(f.get("name")), old.name);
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
        // cert paths are managed by the app (uploads land in filesDir), the page
        // only says that files were sent
        p.certPath = old.certPath;
        p.keyPath = old.keyPath;
        // The page reads the two PEM files with FileReader and posts their text,
        // so no multipart parsing is needed and it works in old browsers too.
        if (f.containsKey("certPem") && f.get("certPem").contains("BEGIN CERTIFICATE")) {
            String saved = writePem(app, "client-cert.pem", f.get("certPem"));
            if (saved != null) {
                p.certPath = saved;
            }
        }
        if (f.containsKey("keyPem") && f.get("keyPem").contains("PRIVATE KEY")) {
            String saved = writePem(app, "client-key.pem", f.get("keyPem"));
            if (saved != null) {
                p.keyPath = saved;
            }
        }
        p.halfDuplex = flag(f, "halfDuplex", old.halfDuplex);
        p.compress = flag(f, "compress", old.compress);
        // the box on the page is labelled "no UDP acceleration"
        p.udpAccel = f.containsKey("noUdp") ? !on(f.get("noUdp")) : old.udpAccel;
        p.reconnect = flag(f, "reconnect", old.reconnect);
        p.autoconnect = flag(f, "autoconnect", old.autoconnect);
        p.benchServer = flag(f, "benchServer", old.benchServer);
        p.splitTunnel = flag(f, "splitTunnel", old.splitTunnel);
        p.splitNet = def(trimToEmpty(f.get("splitNet")), old.splitNet);
        p.wasConnected = old.wasConnected;
        p.svc1 = f.containsKey("svc1") ? trimToEmpty(f.get("svc1")) : old.svc1;
        p.svc2 = f.containsKey("svc2") ? trimToEmpty(f.get("svc2")) : old.svc2;
        p.svc3 = f.containsKey("svc3") ? trimToEmpty(f.get("svc3")) : old.svc3;
        if (p.halfDuplex && p.maxConn < 2) {
            p.maxConn = 2;   // half duplex needs two TCP channels, see Profile
        }
        p.save(app);
        LogSink.i(TAG, "saved " + p.describe());
        return p;
    }

    /** Profile as tool/page output: every field except the password. */
    static Map<String, Object> visible(Profile p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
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
        m.put("svc1", p.svc1);
        m.put("svc2", p.svc2);
        m.put("svc3", p.svc3);
        m.put("language", p.language);
        return m;
    }

    /** Writes a PEM into filesDir/certs; returns the path or null on failure. */
    private static String writePem(Context app, String name, String pem) {
        try {
            File dir = new File(app.getFilesDir(), "certs");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return null;
            }
            File out = new File(dir, name);
            FileOutputStream os = new FileOutputStream(out);
            try {
                os.write(pem.getBytes("UTF-8"));
            } finally {
                os.close();
            }
            LogSink.i(TAG, "pem saved: " + out.getName() + " (" + out.length() + " B)");
            return out.getAbsolutePath();
        } catch (Exception e) {
            LogSink.e(TAG, "pem save failed", e);
            return null;
        }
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
