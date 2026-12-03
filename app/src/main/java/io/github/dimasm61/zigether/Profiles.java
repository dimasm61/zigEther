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
            "autoconnect", "authMode", "certPath", "keyPath", "splitTunnel", "splitNet",
            "routingMode", "include4", "exclude4",
            "ipv6", "ipv6Dhcp", "ipv6Addr", "ipv6Prefix", "ipv6Gw", "ipv6Dns1", "ipv6Dns2",
            "ipv6RouteMode", "include6", "exclude6",
            "appMode", "appsAllow", "appsBlock", "autoAllow", "autoBlock",
            "innerMac", "randomMacPerConnect",
            "deadWindowSec", "deadCooldownSec", "deadMaxHeals"};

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
            LogSink.w("Profiles", "activeId fallback: id=" + id + " list=" + list);   // TEMP DEBUG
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
        loadExtended(p, s, id);
        return p;
    }

    /**
     * Extended fields (TO-18): a profile saved before the Extended screen exists
     * migrates from the two legacy keys — splitTunnel=true becomes
     * "only listed" + the old splitNet, false becomes "all traffic".
     */
    private static void loadExtended(Profile p, SharedPreferences s, String id) {
        boolean fresh = s.contains(id + ".routingMode");
        p.routingMode = s.getInt(id + ".routingMode",
                p.splitTunnel ? Profile.ROUTE_ONLY : Profile.ROUTE_ALL);
        p.include4 = orEmpty(s.getString(id + ".include4",
                p.splitTunnel ? p.splitNet : ""));
        p.exclude4 = orEmpty(s.getString(id + ".exclude4", ""));
        p.ipv6 = s.getBoolean(id + ".ipv6", false);
        p.ipv6Dhcp = s.getBoolean(id + ".ipv6Dhcp", true);
        p.ipv6Addr = orEmpty(s.getString(id + ".ipv6Addr", ""));
        p.ipv6Prefix = s.getInt(id + ".ipv6Prefix", 64);
        p.ipv6Gw = orEmpty(s.getString(id + ".ipv6Gw", ""));
        p.ipv6Dns1 = orEmpty(s.getString(id + ".ipv6Dns1", ""));
        p.ipv6Dns2 = orEmpty(s.getString(id + ".ipv6Dns2", ""));
        p.ipv6RouteMode = s.getInt(id + ".ipv6RouteMode", Profile.ROUTE_ALL);
        p.include6 = orEmpty(s.getString(id + ".include6", ""));
        p.exclude6 = orEmpty(s.getString(id + ".exclude6", ""));
        p.appMode = s.getInt(id + ".appMode", Profile.APP_OFF);
        p.appsAllow = orEmpty(s.getString(id + ".appsAllow", ""));
        p.appsBlock = orEmpty(s.getString(id + ".appsBlock", ""));
        p.autoAllow = orEmpty(s.getString(id + ".autoAllow", ""));
        p.autoBlock = orEmpty(s.getString(id + ".autoBlock", ""));
        p.innerMac = orEmpty(s.getString(id + ".innerMac", ""));
        p.randomMacPerConnect = s.getBoolean(id + ".randomMacPerConnect", false);
        p.deadWindowSec = Math.max(10, Math.min(600,
                s.getInt(id + ".deadWindowSec", Profile.DEAD_WINDOW_SEC_DEFAULT)));
        p.deadCooldownSec = Math.max(10, Math.min(1800,
                s.getInt(id + ".deadCooldownSec", Profile.DEAD_COOLDOWN_SEC_DEFAULT)));
        p.deadMaxHeals = Math.max(1, Math.min(10,
                s.getInt(id + ".deadMaxHeals", Profile.DEAD_MAX_HEALS_DEFAULT)));
        if (!fresh) {
            // keep the legacy pair truthful for old readers
            p.splitTunnel = p.routingMode == Profile.ROUTE_ONLY;
            p.splitNet = p.include4.isEmpty() ? p.splitNet : p.include4;
        }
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
        saveExtended(e, p);
        e.commit();
        ensureCertDir(c, p.name);
        // field histories are filled by the one place that stores a profile,
        // so the form, the page and an agent all feed the same lists
        remember(c, p);
    }

    /** Extended fields (TO-3) plus the legacy pair kept in sync (TO-18). */
    private static void saveExtended(SharedPreferences.Editor e, Profile p) {
        e.putInt(p.id + ".routingMode", p.routingMode);
        e.putString(p.id + ".include4", p.include4);
        e.putString(p.id + ".exclude4", p.exclude4);
        e.putBoolean(p.id + ".ipv6", p.ipv6);
        e.putBoolean(p.id + ".ipv6Dhcp", p.ipv6Dhcp);
        e.putString(p.id + ".ipv6Addr", p.ipv6Addr);
        e.putInt(p.id + ".ipv6Prefix", p.ipv6Prefix);
        e.putString(p.id + ".ipv6Gw", p.ipv6Gw);
        e.putString(p.id + ".ipv6Dns1", p.ipv6Dns1);
        e.putString(p.id + ".ipv6Dns2", p.ipv6Dns2);
        e.putInt(p.id + ".ipv6RouteMode", p.ipv6RouteMode);
        e.putString(p.id + ".include6", p.include6);
        e.putString(p.id + ".exclude6", p.exclude6);
        e.putInt(p.id + ".appMode", p.appMode);
        e.putString(p.id + ".appsAllow", p.appsAllow);
        e.putString(p.id + ".appsBlock", p.appsBlock);
        e.putString(p.id + ".autoAllow", p.autoAllow);
        e.putString(p.id + ".autoBlock", p.autoBlock);
        e.putString(p.id + ".innerMac", p.innerMac);
        e.putBoolean(p.id + ".randomMacPerConnect", p.randomMacPerConnect);
        e.putInt(p.id + ".deadWindowSec", p.deadWindowSec);
        e.putInt(p.id + ".deadCooldownSec", p.deadCooldownSec);
        e.putInt(p.id + ".deadMaxHeals", p.deadMaxHeals);
        // the legacy pair follows the routing mode, so a page/tool from before
        // the Extended screen still reads what the profile really does
        e.putBoolean(p.id + ".splitTunnel", p.routingMode == Profile.ROUTE_ONLY);
        e.putString(p.id + ".splitNet", p.include4.isEmpty() ? "10.10.7.0/24" : p.include4);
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

    /**
     * Creates the profile and makes it active; the name is already unique.
     * The extended settings (routing, IPv6, apps, MAC) carry over from the
     * active profile — "same setup, different server" (TO-17); the connection
     * fields stay empty and autoconnect is off (PROF-11).
     */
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
        copyExtended(load(c, activeId(c)), p);
        // The dead-channel numbers are a tuning knob, not part of "the same
        // network" set: a new profile starts from the defaults, while Duplicate
        // (PROF-16) keeps the source's values on purpose.
        p.deadWindowSec = Profile.DEAD_WINDOW_SEC_DEFAULT;
        p.deadCooldownSec = Profile.DEAD_COOLDOWN_SEC_DEFAULT;
        p.deadMaxHeals = Profile.DEAD_MAX_HEALS_DEFAULT;
        save(c, p);
        setActive(c, id);
        LogSink.i("Profiles", "created " + id + " (" + p.name + ")");
        return p;
    }

    /** Copies exactly the extended block: routing, IPv6, apps, MAC (TO-17). */
    static void copyExtended(Profile src, Profile dst) {
        dst.routingMode = src.routingMode;
        dst.include4 = src.include4;
        dst.exclude4 = src.exclude4;
        dst.ipv6 = src.ipv6;
        dst.ipv6Dhcp = src.ipv6Dhcp;
        dst.ipv6Addr = src.ipv6Addr;
        dst.ipv6Prefix = src.ipv6Prefix;
        dst.ipv6Gw = src.ipv6Gw;
        dst.ipv6Dns1 = src.ipv6Dns1;
        dst.ipv6Dns2 = src.ipv6Dns2;
        dst.ipv6RouteMode = src.ipv6RouteMode;
        dst.include6 = src.include6;
        dst.exclude6 = src.exclude6;
        dst.appMode = src.appMode;
        dst.appsAllow = src.appsAllow;
        dst.appsBlock = src.appsBlock;
        dst.autoAllow = src.autoAllow;
        dst.autoBlock = src.autoBlock;
        dst.innerMac = src.innerMac;
        dst.randomMacPerConnect = src.randomMacPerConnect;
        dst.deadWindowSec = src.deadWindowSec;
        dst.deadCooldownSec = src.deadCooldownSec;
        dst.deadMaxHeals = src.deadMaxHeals;
    }

    /**
     * Full copy of a profile (PROF-15..PROF-18): every field, certificates
     * included; a new id/name, autoconnect off, positioned right after the
     * source and made active. Returns the copy.
     */
    static Profile duplicate(Context c, String srcId) {
        AppPrefs.ensureInit(c);
        Profile src = load(c, srcId);
        Profile p = new Profile();
        copyExtended(src, p);
        p.id = nextFreeId(c);
        int n = 1;
        while (n <= MAX && nameTaken(c, "profile-" + n)) {
            n++;
        }
        p.name = "profile-" + n;
        p.autoconnect = false;           // PROF-11: the copy must not steal the flag
        p.certPath = "";
        p.keyPath = "";
        // insert right after the source, then save (save() appends only when missing)
        List<String> order = ids(c);
        int at = order.indexOf(srcId);
        order.add(at < 0 ? order.size() : at + 1, p.id);
        sp(c).edit().putString(KEY_ORDER, join(order)).commit();
        save(c, p);
        copyCertDir(c, src.name, p.name);
        if (!src.certPath.isEmpty() && certFile(c, p.name).isFile()) {
            p.certPath = certFile(c, p.name).getAbsolutePath();
        }
        if (!src.keyPath.isEmpty() && keyFile(c, p.name).isFile()) {
            p.keyPath = keyFile(c, p.name).getAbsolutePath();
        }
        if (!p.certPath.isEmpty() || !p.keyPath.isEmpty()) {
            save(c, p);
        }
        p = load(c, p.id);
        setActive(c, p.id);
        LogSink.i("Profiles", "duplicated " + srcId + " -> " + p.id + " (" + p.name + ")");
        return p;
    }

    private static boolean nameTaken(Context c, String name) {
        for (String id : ids(c)) {
            if (load(c, id).name.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** Certificates belong to the copy as well (PROF-15/D7); sources stay untouched. */
    private static void copyCertDir(Context c, String srcName, String dstName) {
        File from = certDir(c, srcName);
        if (!from.isDirectory()) {
            return;
        }
        File to = ensureCertDir(c, dstName);
        File[] kids = from.listFiles();
        if (kids == null) {
            return;
        }
        for (File k : kids) {
            File out = new File(to, k.getName());
            try (java.io.FileInputStream in = new java.io.FileInputStream(k);
                 java.io.FileOutputStream os = new java.io.FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
            } catch (Exception e) {
                LogSink.w("Profiles", "copy cert " + k + " -> " + out + ": " + e);
            }
        }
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
