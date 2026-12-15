package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * App-wide settings that do not belong to a connection profile: UI language,
 * the diagnostics rows and their history, field histories, the benchmark
 * listener and the metrics switch.
 *
 * <p>Lives in its own {@code SharedPreferences} file ("app") so a profile
 * switch cannot change the language or wipe the histories. The one-time
 * cleanup of the pre-2.0 layout also hangs off this class
 * ({@link #ensureInit(Context)}), so every entry point gets the same state.
 */
final class AppPrefs {

    static final String PREFS = "app";
    private static final String KEY_VERSION = "v2Initialized";
    /** LOG-1: global log threshold switch; read by LogSink on init. */
    static final String KEY_LOG_VERBOSE = "logVerbose";

    /** Field-history keys: one list each, newest first, at most {@link #HISTORY_MAX}. */
    static final String H_SERVER = "server";
    static final String H_HUB = "hub";
    static final String H_IP = "static_ip";
    static final String H_MASK = "mask";
    static final String H_GW = "gateway";
    static final String H_DNS = "dns";
    static final String H_DIAG = "diag";
    static final String H_BENCH = "bench_target";

    static final int HISTORY_MAX = 10;

    private static boolean sIniting;
    private static volatile boolean sReady;

    private AppPrefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * First start of this layout: the pre-2.0 data (one profile in
     * {@code softether_tv}, MCP prefs, the flat {@code certs/} directory) is
     * dropped instead of migrated - it is a development build, and a migration
     * would have to guess which profile a certificate belongs to.
     */
    static void ensureInit(Context c) {
        if (sReady) return;
        synchronized (Profiles.class) {
            if (sReady || sIniting) return;
            sIniting = true;
            try {
                Context app = c.getApplicationContext();
                SharedPreferences p = sp(app);
                if (!p.getBoolean(KEY_VERSION, false)) {
                    LogSink.init(app);
                    app.getSharedPreferences("softether_tv", Context.MODE_PRIVATE).edit().clear().commit();
                    app.getSharedPreferences("mcp", Context.MODE_PRIVATE).edit().clear().commit();
                    app.getSharedPreferences(Profiles.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
                    deleteRecursive(Profiles.certsRoot(app));
                    if (!Profiles.seedFirstProfile(app) || !p.edit().putBoolean(KEY_VERSION, true).commit())
                        throw new IllegalStateException("cannot initialize profile store");
                }
                if (!p.getBoolean("idPemPaths", false)) {
                    if (Profiles.migratePemPaths(app)) p.edit().putBoolean("idPemPaths", true).apply();
                    else LogSink.w("Profiles", "PEM migration incomplete; retry on next launch");
                }
                sReady = true;
            } finally { sIniting = false; }
        }
    }

    private static void deleteRecursive(java.io.File f) {
        try {
            if (f == null || !f.exists()) {
                return;
            }
            java.io.File[] kids = f.listFiles();
            if (kids != null) {
                for (java.io.File k : kids) {
                    deleteRecursive(k);
                }
            }
            // noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Exception e) {
            LogSink.w("AppPrefs", "cannot delete " + f + ": " + e);
        }
    }

    // -------------------------------------------------------------- language

    static String lang(Context c) {
        ensureInit(c);
        return sp(c).getString("language", LocaleHelper.DEFAULT);
    }

    static void setLang(Context c, String code) {
        sp(c).edit().putString("language", code).apply();
    }

    // ------------------------------------------------------------- benchmark

    static boolean benchServer(Context c) {
        ensureInit(c);
        return sp(c).getBoolean("benchServer", false);
    }

    /**
     * T4: whether an externally launched intent may drive the app (QR listener,
     * diagnostics, an autotest through the live tunnel). Off by default: the
     * exported launcher must not act on extras somebody else put there. Turned
     * on explicitly with {@code am start ... --ez automation on}, which is a
     * visible, persistent decision the owner can revoke the same way.
     */
    static boolean automation(Context c) {
        ensureInit(c);
        return sp(c).getBoolean("automation", false);
    }

    static void setAutomation(Context c, boolean on) {
        sp(c).edit().putBoolean("automation", on).apply();
    }

    static void setBenchServer(Context c, boolean on) {
        sp(c).edit().putBoolean("benchServer", on).apply();
    }

    static String benchTarget(Context c) {
        ensureInit(c);
        return sp(c).getString("benchTarget", "");
    }

    static void setBenchTarget(Context c, String v) {
        sp(c).edit().putString("benchTarget", v == null ? "" : v).apply();
    }

    static long benchDownBps(Context c) {
        return sp(c).getLong("benchDown", 0);
    }

    static long benchUpBps(Context c) {
        return sp(c).getLong("benchUp", 0);
    }

    static long benchAt(Context c) {
        return sp(c).getLong("benchAt", 0);
    }

    static void setBenchResult(Context c, long down, long up) {
        sp(c).edit().putLong("benchDown", down).putLong("benchUp", up)
                .putLong("benchAt", System.currentTimeMillis()).apply();
    }

    // -------------------------------------------------------------- metrics

    static boolean metrics(Context c) {
        ensureInit(c);
        return sp(c).getBoolean("metrics", false);
    }

    static void setMetrics(Context c, boolean on) {
        sp(c).edit().putBoolean("metrics", on).apply();
    }

    // -------------------------------------------------------------- verbose

    /** LOG-1: global (not per profile), off by default, survives a restart. */
    static boolean logVerbose(Context c) {
        ensureInit(c);
        return sp(c).getBoolean(KEY_LOG_VERBOSE, false);
    }

    static void setLogVerbose(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_LOG_VERBOSE, on).apply();
        LogSink.setVerbose(on);
    }

    // ----------------------------------------------------------- diagnostics

    /** One of the three diagnostics rows: host (with optional scheme/path). */
    static String diagHost(Context c, int i) {
        ensureInit(c);
        return sp(c).getString("diag" + i, "");
    }

    static void setDiagHost(Context c, int i, String v) {
        sp(c).edit().putString("diag" + i, v == null ? "" : v).apply();
    }

    /** Port of the same row: used by curl only, ping takes the host. */
    static String diagPort(Context c, int i) {
        ensureInit(c);
        return sp(c).getString("diagPort" + i, "");
    }

    static void setDiagPort(Context c, int i, String v) {
        sp(c).edit().putString("diagPort" + i, v == null ? "" : v).apply();
    }

    private static boolean diagSeeded(Context c) {
        return sp(c).getBoolean("diagSeeded", false);
    }

    /** First run fills the three rows: hint-only, 8.8.8.8, google.com. */
    static void seedDiagnostics(Context c) {
        ensureInit(c);
        if (diagSeeded(c)) {
            return;
        }
        setDiagHost(c, 1, "8.8.8.8");
        setDiagHost(c, 2, "google.com");
        sp(c).edit().putBoolean("diagSeeded", true).apply();
    }

    // ------------------------------------------------------- field histories

    static List<String> history(Context c, String key) {
        ensureInit(c);
        String packed = sp(c).getString("hist_" + key, "");
        List<String> out = new ArrayList<String>();
        if (packed == null || packed.isEmpty()) {
            return out;
        }
        for (String s : packed.split("\n")) {
            String v = s.trim();
            if (!v.isEmpty() && !out.contains(v) && out.size() < HISTORY_MAX) {
                out.add(v);
            }
        }
        return out;
    }

    /** Newest first, no duplicates, bounded - the rule for every field. */
    static void remember(Context c, String key, String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) {
            return;
        }
        List<String> list = history(c, key);
        list.remove(v);
        list.add(0, v);
        while (list.size() > HISTORY_MAX) {
            list.remove(list.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(list.get(i));
        }
        sp(c).edit().putString("hist_" + key, sb.toString()).apply();
    }
}
