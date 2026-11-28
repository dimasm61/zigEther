package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The profile store: up to {@link #MAX} connection profiles in one
 * {@code SharedPreferences} file, plus the certificate directory that belongs
 * to each of them.
 *
 * <pre>
 * order  = "p1;p2"      ids in creation order
 * active = "p1"         the profile the UI shows
 * p1.name / p1.server / ...   fields below, prefixed with the id
 * </pre>
 *
 * <p>Everything that used to read {@code Profile.load(ctx)} now names the
 * profile it means: the UI works with {@link #active(Context)}, the VPN service
 * remembers the id it connected with ({@code SeVpnService.sProfileId}), and the
 * MCP tools / web page take an explicit {@code profile} argument.
 */
final class Profiles {

    static final String PREFS = "profiles";
    static final int MAX = 5;

    private static final String KEY_ORDER = "order";
    private static final String KEY_ACTIVE = "active";

    /** The stored per-profile fields; the same names the old flat prefs used. */
    private static final String[] KEYS = {
            "name", "server", "port", "user", "password", "hub",
            "ipMode", "staticIp", "staticMask", "staticGw",
            "maxConn", "halfDuplex", "compress", "udpAccel", "reconnect", "mtu", "dns",
            "autoconnect", "authMode", "certPath", "keyPath", "splitTunnel", "splitNet"};

    private Profiles() {
    }

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ ids

    static List<String> ids(Context c) {
        AppPrefs.ensureInit(c);
        String packed = sp(c).getString(KEY_ORDER, "");
        List<String> out = new ArrayList<String>();
        if (packed == null || packed.isEmpty()) {
            return out;
        }
        for (String s : packed.split(";")) {
            String id = s.trim();
            if (!id.isEmpty() && !out.contains(id) && out.size() < MAX) {
                out.add(id);
            }
        }
        return out;
    }

    static int count(Context c) {
        return ids(c).size();
    }

    static String activeId(Context c) {
        List<String> list = ids(c);
        if (list.isEmpty()) {
            // cannot happen after ensureInit(), but a store wiped by hand
            // must not crash every screen
            seedFirstProfile(c.getApplicationContext());
            list = ids(c);
            if (list.isEmpty()) {
                return "";
            }
        }
        String id = sp(c).getString(KEY_ACTIVE, "");
        if (id == null || !list.contains(id)) {
            id = list.get(0);
            sp(c).edit().putString(KEY_ACTIVE, id).apply();
        }
        return id;
    }

    static void setActive(Context c, String id) {
        if (ids(c).contains(id)) {
            sp(c).edit().putString(KEY_ACTIVE, id).apply();
        }
    }

    // ---------------------------------------------------------------- load

    static Profile active(Context c) {
        return load(c, activeId(c));
    }

    static Profile load(Context c, String id) {
        AppPrefs.ensureInit(c);
        Profile p = new Profile();
        p.id = id == null ? "" : id;
        SharedPreferences s = sp(c);
        p.name = s.getString(id + ".name", "profile-1");
        p.server = s.getString(id + ".server", "");
        p.port = s.getInt(id + ".port", 443);
        p.user = s.getString(id + ".user", "");
        p.password = s.getString(id + ".password", "");
        p.hub = s.getString(id + ".hub", "VPN");
        p.ipMode = s.getInt(id + ".ipMode", Profile.IP_DHCP);
        p.staticIp = s.getString(id + ".staticIp", "");
        p.staticMask = s.getString(id + ".staticMask", "255.255.255.0");
        p.staticGw = s.getString(id + ".staticGw", "");
        p.maxConn = s.getInt(id + ".maxConn", 1);
        p.halfDuplex = s.getBoolean(id + ".halfDuplex", false);
        p.compress = s.getBoolean(id + ".compress", false);
        p.udpAccel = s.getBoolean(id + ".udpAccel", false);
        p.reconnect = s.getBoolean(id + ".reconnect", true);
        p.mtu = s.getInt(id + ".mtu", 1500);
        p.dns = s.getString(id + ".dns", "");
        p.autoconnect = s.getBoolean(id + ".autoconnect", false);
        p.authMode = s.getInt(id + ".authMode", Profile.AUTH_PASSWORD);
        p.certPath = orEmpty(s.getString(id + ".certPath", ""));
        p.keyPath = orEmpty(s.getString(id + ".keyPath", ""));
        p.splitTunnel = s.getBoolean(id + ".splitTunnel", true);
        p.splitNet = s.getString(id + ".splitNet", "10.10.7.0/24");
        return p;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    // ---------------------------------------------------------------- save

    /**
     * Writes the profile under its id. A changed name moves the certificate
     * directory ({@code files/certs/<name>}) and rewrites the stored PEM paths,
     * so a rename cannot orphan or overwrite another profile's certificates.
     */
    static void save(Context c, Profile p) {
        AppPrefs.ensureInit(c);
        if (p.id == null || p.id.isEmpty()) {
            p.id = nextFreeId(c);
        }
        String oldName = sp(c).getString(p.id + ".name", null);
        List<String> order = ids(c);
        if (!order.contains(p.id)) {
            order.add(p.id);
            sp(c).edit().putString(KEY_ORDER, join(order)).apply();
        }
        if (oldName != null && !oldName.equals(p.name)) {
            moveCerts(c, oldName, p.name);
            p.certPath = remap(c, p.certPath, oldName, p.name);
            p.keyPath = remap(c, p.keyPath, oldName, p.name);
        }
        SharedPreferences.Editor e = sp(c).edit();
        e.putString(p.id + ".name", p.name);
        e.putString(p.id + ".server", p.server);
        e.putInt(p.id + ".port", p.port);
        e.putString(p.id + ".user", p.user);
        e.putString(p.id + ".password", p.password);
        e.putString(p.id + ".hub", p.hub);
        e.putInt(p.id + ".ipMode", p.ipMode);
        e.putString(p.id + ".staticIp", p.staticIp);
        e.putString(p.id + ".staticMask", p.staticMask);
        e.putString(p.id + ".staticGw", p.staticGw);
        e.putInt(p.id + ".maxConn", p.maxConn);
        e.putBoolean(p.id + ".halfDuplex", p.halfDuplex);
        e.putBoolean(p.id + ".compress", p.compress);
        e.putBoolean(p.id + ".udpAccel", p.udpAccel);
        e.putBoolean(p.id + ".reconnect", p.reconnect);
        e.putInt(p.id + ".mtu", p.mtu);
        e.putString(p.id + ".dns", p.dns);
        e.putBoolean(p.id + ".autoconnect", p.autoconnect);
        e.putInt(p.id + ".authMode", p.authMode);
        e.putString(p.id + ".certPath", p.certPath);
        e.putString(p.id + ".keyPath", p.keyPath);
        e.putBoolean(p.id + ".splitTunnel", p.splitTunnel);
        e.putString(p.id + ".splitNet", p.splitNet);
        e.commit();
        ensureCertDir(c, p.name);
        // field histories are filled by the one place that stores a profile,
        // so the form, the page and an agent all feed the same lists
        remember(c, p);
    }

    private static void remember(Context c, Profile p) {
        if (p.server != null && !p.server.isEmpty()) {
            AppPrefs.remember(c, AppPrefs.H_SERVER, p.server + ":" + p.port);
        }
        AppPrefs.remember(c, AppPrefs.H_HUB, p.hub);
        AppPrefs.remember(c, AppPrefs.H_IP, p.staticIp);
        AppPrefs.remember(c, AppPrefs.H_MASK, p.staticMask);
        AppPrefs.remember(c, AppPrefs.H_GW, p.staticGw);
        AppPrefs.remember(c, AppPrefs.H_DNS, p.dns);
    }

    private static String remap(Context c, String path, String oldName, String newName) {
        if (path == null || path.isEmpty()) {
            return path == null ? "" : path;
        }
        File f = new File(path);
        File parent = f.getParentFile();
        if (parent != null && oldName != null && oldName.equals(parent.getName())) {
            File moved = new File(certDir(c, newName), f.getName());
            return moved.getAbsolutePath();
        }
        return path;
    }

    /** Creates the profile and makes it active; the name is already unique. */
    static Profile create(Context c) {
        AppPrefs.ensureInit(c);
        List<String> order = ids(c);
        String id = nextFreeId(c);
        int n = 1;
        while (n <= MAX && order.contains("p" + n)) {
            n++;
        }
        Profile p = new Profile();
        p.id = id;
        p.name = "profile-" + n;
        p.autoconnect = false;
        save(c, p);
        setActive(c, id);
        LogSink.i("Profiles", "created " + id + " (" + p.name + ")");
        return p;
    }

    private static String nextFreeId(Context c) {
        List<String> order = ids(c);
        for (int i = 1; i <= MAX; i++) {
            if (!order.contains("p" + i)) {
                return "p" + i;
            }
        }
        return order.isEmpty() ? "p1" : order.get(order.size() - 1);
    }

    /**
     * Removes the profile, its fields and its certificate directory. The last
     * profile is not removed: it is reset to an empty {@code profile-1}.
     */
    static void delete(Context c, String id) {
        AppPrefs.ensureInit(c);
        List<String> order = ids(c);
        int at = order.indexOf(id);
        Profile gone = load(c, id);
        deleteRecursive(certDir(c, gone.name));
        SharedPreferences.Editor e = sp(c).edit();
        for (Map.Entry<String, ?> en : sp(c).getAll().entrySet()) {
            String k = en.getKey();
            if (k.startsWith(id + ".")) {
                e.remove(k);
            }
        }
        order.remove(id);
        e.putString(KEY_ORDER, join(order));
        if (order.isEmpty()) {
            e.putString(KEY_ACTIVE, "");
            e.commit();
            seedFirstProfile(c.getApplicationContext());
            LogSink.i("Profiles", "deleted " + id + " (was the last one, reset to profile-1)");
            return;
        }
        String next = order.get(Math.min(at < 0 ? 0 : at, order.size() - 1));
        e.putString(KEY_ACTIVE, next);
        e.commit();
        LogSink.i("Profiles", "deleted " + id + ", active " + next);
    }

    /** Reset path: one empty profile called profile-1. */
    static void seedFirstProfile(Context c) {
        SharedPreferences s = sp(c);
        Profile p = new Profile();
        p.id = "p1";
        p.name = "profile-1";
        p.autoconnect = false;
        SharedPreferences.Editor e = s.edit();
        e.putString(KEY_ORDER, "p1");
        e.putString(KEY_ACTIVE, "p1");
        e.putString("p1.name", p.name);
        e.commit();
        // an empty profile: every other field falls back to its default
        save(c, p);
    }

    // --------------------------------------------------------------- names

    static boolean isValidName(String name) {
        if (name == null || name.isEmpty() || name.length() > 12) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
            if (!ok) {
                return false;
            }
        }
        char first = name.charAt(0);
        return first != '-';
    }

    /**
     * 0 when the name can be saved, otherwise the string resource that says
     * why. One rule for the form, the web page and the MCP tools.
     */
    static int validateName(Context c, String selfId, String name) {
        if (!isValidName(name)) {
            return R.string.prof_name_bad;
        }
        for (String id : ids(c)) {
            if (!id.equals(selfId) && name.equals(load(c, id).name)) {
                return R.string.prof_name_taken;
            }
        }
        return 0;
    }

    // ----------------------------------------------------------- autoconnect

    /** Only one profile may carry the flag; enabling it clears the others. */
    static void setAutoconnect(Context c, String id) {
        AppPrefs.ensureInit(c);
        for (String other : ids(c)) {
            if (!other.equals(id)) {
                Profile p = load(c, other);
                if (p.autoconnect) {
                    p.autoconnect = false;
                    save(c, p);
                }
            }
        }
        Profile p = load(c, id);
        if (!p.autoconnect) {
            p.autoconnect = true;
            save(c, p);
        }
    }

    /** The profile that should come up at boot, or null. */
    static Profile autoconnect(Context c) {
        for (String id : ids(c)) {
            Profile p = load(c, id);
            if (p.autoconnect) {
                return p;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- certs

    static File certsRoot(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "certs");
    }

    static File certDir(Context c, String profileName) {
        return new File(certsRoot(c), profileName);
    }

    static File certFile(Context c, String profileName) {
        return new File(certDir(c, profileName), "client-cert.pem");
    }

    static File keyFile(Context c, String profileName) {
        return new File(certDir(c, profileName), "client-key.pem");
    }

    static File ensureCertDir(Context c, String profileName) {
        File dir = certDir(c, profileName);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            LogSink.w("Profiles", "cannot create " + dir);
        }
        return dir;
    }

    /** A profile created with a name that still has old certificates starts clean. */
    static void clearCertDir(Context c, String profileName) {
        deleteRecursive(certDir(c, profileName));
    }

    static void moveCerts(Context c, String oldName, String newName) {
        if (oldName == null || newName == null || oldName.equals(newName)) {
            return;
        }
        File from = certDir(c, oldName);
        if (!from.isDirectory()) {
            return;
        }
        File to = certDir(c, newName);
        deleteRecursive(to);
        if (!from.renameTo(to)) {
            LogSink.w("Profiles", "cannot move " + from + " -> " + to);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteRecursive(k);
            }
        }
        // noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    /** The stored keys, for diagnostics and the MCP "profiles" listing. */
    static String[] keys() {
        return KEYS.clone();
    }
}
