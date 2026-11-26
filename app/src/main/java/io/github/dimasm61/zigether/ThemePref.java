package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;

/**
 * UI theme: light or dark, with an e-ink aware default.
 *
 * <p>The palette is selected by the {@code night} resource qualifier
 * ({@code values/} = light, {@code values-night/} = dark). {@link #wrap(Context)}
 * rewrites the UI-mode bit in the activity configuration, which is the
 * pre-AppCompat way of doing this and works from API 17.
 *
 * <p>Default: e-ink readers get the light high-contrast scheme (their panels
 * have no grey ramp, so a dark UI is a black slab), everything else keeps the
 * dark TV look. The header button flips it and remembers the choice.
 */
final class ThemePref {

    private static final String PREFS = "ui";
    private static final String KEY_DARK = "dark";

    /** Cached e-ink detection; null until the first call. */
    private static Boolean eink;

    private ThemePref() {
    }

    static boolean isDark(Context c) {
        Boolean forced = forced(c);
        return forced != null ? forced : !isEInk(c);
    }

    /** Saved user choice, or null while the app is on the automatic default. */
    static Boolean forced(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.contains(KEY_DARK) ? Boolean.valueOf(sp.getBoolean(KEY_DARK, true)) : null;
    }

    static void toggle(Context c) {
        boolean next = !isDark(c);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_DARK, next).apply();
    }

    /**
     * Theme resource for the current mode. Light and dark palettes are the
     * normal ones; e-ink panels get a third, grey-ramp-free palette on top of
     * dark so that labels stay readable on a black background.
     */
    static int themeId(Context c) {
        if (!isDark(c)) {
            return R.style.AppTheme;
        }
        return isEInk(c) ? R.style.AppTheme_Eink : R.style.AppTheme_Dark;
    }

    /** Activity context whose resources resolve against the wanted theme. */
    static Context wrap(Context base) {
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        int ui = cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK;
        cfg.uiMode = ui | (isDark(base) ? Configuration.UI_MODE_NIGHT_YES
                                        : Configuration.UI_MODE_NIGHT_NO);
        return base.createConfigurationContext(cfg);
    }

    // ------------------------------------------------------------ detection

    /** Vendor/family names of the e-ink hardware we know about. */
    private static final String[] EINK_NAMES = {
            "boeye", "boyue", "onyx", "boox", "kobo", "remarkable", "supernote",
            "pocketbook", "meebook", "likebook", "tolino", "reinkstone",
    };

    /** Properties that only e-ink firmware sets. */
    private static final String[] EINK_PROPS = {
            "ro.boeye.customer", "persist.boeye.auto.refresh", "ro.boeye.desktop",
            "ro.onyx.device", "ro.onyx.model", "ro.onyx.sdk", "persist.onyx.device",
            "ro.eink.mode", "persist.sys.eink", "ro.epd.version", "persist.epd.mode",
            "ro.rockchip.epd",
    };

    /** Vendor launchers/readers that ship on e-ink devices. */
    private static final String[] EINK_PACKAGES = {
            "com.boyue.boyuelauncher", "boeye.reader.bicp", "com.boeye.reader.docreader",
            "com.onyx", "com.onyx.android", "org.kobo", "com.kobo",
    };

    static boolean isEInk(Context c) {
        if (eink == null) {
            eink = Boolean.valueOf(detectEInk(c));
        }
        return eink.booleanValue();
    }

    private static boolean detectEInk(Context c) {
        // 1. vendor strings in Build
        String[] names = {Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.DEVICE, Build.PRODUCT};
        for (String n : names) {
            String s = n == null ? "" : n.toLowerCase(java.util.Locale.US);
            for (String k : EINK_NAMES) {
                if (s.contains(k)) {
                    return true;
                }
            }
        }
        // 2. firmware properties
        for (String p : EINK_PROPS) {
            String v = prop(p);
            if (v != null && v.length() > 0) {
                return true;
            }
        }
        String chars = prop("ro.build.characteristics");
        if (chars != null) {
            String s = chars.toLowerCase(java.util.Locale.US);
            if (s.contains("eink") || s.contains("epd")) {
                return true;
            }
        }
        // 3. vendor packages
        for (String p : EINK_PACKAGES) {
            try {
                c.getPackageManager().getPackageInfo(p, 0);
                return true;
            } catch (Throwable ignored) {
                // not installed
            }
        }
        // 4. last resort: an e-ink panel refreshes far slower than an LCD/TV
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null
                    && wm.getDefaultDisplay().getRefreshRate() < 25f) {
                return true;
            }
        } catch (Throwable ignored) {
            // no display service: not e-ink then
        }
        return false;
    }

    /** android.os.SystemProperties#get — hidden, but readable on 4.x/5.x. */
    private static String prop(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = cls.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
