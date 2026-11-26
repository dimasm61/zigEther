package io.github.dimasm61.zigether;

import android.content.Context;

import java.util.List;

/**
 * What the platform does to our routing regardless of what we asked for.
 *
 * <p>Some ROMs ignore the route list handed to {@code VpnService.Builder} and
 * install a default route into the tun anyway, so a "split" profile silently
 * becomes a full tunnel: LAN still works (its /24 beats the default), the
 * internet dies because the hub does not route it. That is a platform
 * property, not a user setting, so it is remembered per device and the split
 * switch is disabled with an explanation instead of pretending to work.
 *
 * <p>Detection is done on the kernel table after the tunnel is up (a /0 or /1
 * route on the tun while the profile asked for a single subnet). The API level
 * is only a fallback: {@code addRoute} exists since API 14 and 4.2.2 handles it
 * correctly, while this 4.4.2 ROM does not — so the version number alone would
 * be wrong in both directions.
 */
final class PlatformNotes {

    private static final String PREFS = "platform";
    private static final String KEY_FULL_TUNNEL = "forces_full_tunnel";

    private PlatformNotes() {
    }

    /** True when this device was seen turning a split profile into a full tunnel. */
    static boolean forcesFullTunnel(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_FULL_TUNNEL, false);
    }

    static void setForcesFullTunnel(Context c, boolean value) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_FULL_TUNNEL, value).apply();
    }

    /**
     * Looks at the live kernel table: a route of /0 or /1 on the tunnel
     * interface while we asked for a narrower prefix means the platform
     * overrode us.
     */
    static boolean kernelRoutesEverything(Context c, String splitCidr) {
        int asked = 32;
        if (splitCidr != null) {
            int slash = splitCidr.indexOf('/');
            if (slash > 0 && slash + 1 < splitCidr.length()) {
                try {
                    asked = Integer.parseInt(splitCidr.substring(slash + 1).trim());
                } catch (Exception ignored) {
                    asked = 32;
                }
            }
        }
        if (asked <= 1) {
            return false;                      // a default route was what we wanted
        }
        List<String[]> rows = KernelRoutes.read();
        for (String[] row : rows) {
            if (!KernelRoutes.isTunnel(row[0])) {
                continue;
            }
            if (KernelRoutes.prefix(row[3]) <= 1) {
                return true;
            }
        }
        return false;
    }
}
