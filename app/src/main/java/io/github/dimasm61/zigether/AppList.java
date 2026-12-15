package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The list of apps a per-app filter can name - one source for the phone screen
 * and for the MCP tool (PAR-13/PAR-14).
 *
 * <p>Since Android 11 the package manager hides other apps unless the manifest
 * declares what the app needs to see; the {@code <queries>} block for
 * MAIN/LAUNCHER is that declaration, so this list holds the apps with a
 * launcher icon (plus whatever else the system keeps visible to us, e.g. a
 * preinstalled app of the same signature). Packages without a launcher entry
 * are not in it: that is the platform limit, not a bug, and the picker says so
 * on screen.
 *
 * <p>Our own package is always inside the tunnel (PAR-4) and is not a choosable
 * row, so it is excluded from the list and reported separately by the callers.
 */
final class AppList {

    private AppList() {
    }

    static final class Item {
        final String pkg;
        final String label;
        final boolean system;

        Item(String pkg, String label, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.system = system;
        }
    }

    /** Every installable app the system lets us see, ours excluded, by label. */
    static List<Item> items(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ApplicationInfo> installed =
                pm.getInstalledApplications(PackageManager.GET_DISABLED_COMPONENTS);
        List<Item> out = new ArrayList<Item>();
        for (ApplicationInfo ai : installed) {
            if (ai.packageName.equals(c.getPackageName())) {
                continue;
            }
            String label;
            try {
                label = pm.getApplicationLabel(ai).toString();
            } catch (Exception e) {
                label = ai.packageName;
            }
            out.add(new Item(ai.packageName, label,
                    (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0));
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                int byLabel = a.label.toLowerCase(Locale.US)
                        .compareTo(b.label.toLowerCase(Locale.US));
                return byLabel != 0 ? byLabel : a.pkg.compareTo(b.pkg);
            }
        });
        return out;
    }

    /** Count of user apps and of system apps in the list. */
    static int[] counts(List<Item> items) {
        int user = 0;
        int system = 0;
        for (Item it : items) {
            if (it.system) {
                system++;
            } else {
                user++;
            }
        }
        return new int[]{user, system};
    }

    /** Packages from {@code text} that this device does not have (or cannot see). */
    static List<String> missing(List<Item> items, String text) {
        List<String> have = new ArrayList<String>();
        for (Item it : items) {
            have.add(it.pkg);
        }
        List<String> out = new ArrayList<String>();
        for (String pkg : NetLists.splitPackages(text)) {
            if (!have.contains(pkg) && !out.contains(pkg)) {
                out.add(pkg);
            }
        }
        return out;
    }
}
