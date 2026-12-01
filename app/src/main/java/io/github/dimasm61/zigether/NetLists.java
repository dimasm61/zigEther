package io.github.dimasm61.zigether;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * CIDR list parsing and prefix arithmetic for the Extended routing modes.
 *
 * <p>Lists live as the text the user typed ("10.10.7.0/24, 192.168.5.0/24"):
 * entries are separated by commas and/or whitespace. "Except listed" on
 * API 21-32 cannot call excludeRoute, so the complement of the exclude list is
 * carved out of 0.0.0.0/0 by binary splitting — every listed prefix is
 * subtracted from the covering one — capped at {@link #MAX_PREFIXES}.
 */
final class NetLists {

    /** Cap for the prefix complement on API < 33 (TO-8). */
    static final int MAX_PREFIXES = 64;

    private NetLists() {
    }

    /** One parsed entry: network address (host order) and prefix length. */
    static final class Cidr {
        final int network;
        final int prefix;

        Cidr(int network, int prefix) {
            this.network = network;
            this.prefix = prefix;
        }
    }

    /**
     * Parses the list text; invalid entries are reported via {@code bad} (a
     * returned list the caller can highlight) and skipped. A bare address
     * ("10.10.7.5") counts as /32.
     */
    static List<Cidr> parse(String text, List<String> bad) {
        List<Cidr> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        for (String token : text.split("[,\\s]+")) {
            if (token.isEmpty()) {
                continue;
            }
            String addr = token;
            int prefix = 32;
            int slash = token.indexOf('/');
            if (slash >= 0) {
                addr = token.substring(0, slash);
                try {
                    prefix = Integer.parseInt(token.substring(slash + 1).trim());
                } catch (Exception e) {
                    if (bad != null) {
                        bad.add(token);
                    }
                    continue;
                }
                if (prefix < 0 || prefix > 32) {
                    if (bad != null) {
                        bad.add(token);
                    }
                    continue;
                }
            }
            int raw = SeVpnService.ipToInt(addr);
            if (raw == 0) {
                if (bad != null) {
                    bad.add(token);
                }
                continue;
            }
            int mask = prefix == 0 ? 0 : (int) (0xFFFFFFFFL << (32 - prefix));
            out.add(new Cidr(raw & mask, prefix));
        }
        return out;
    }

    /** True when the parsed list is empty or every entry was invalid. */
    static boolean empty(String text) {
        return parse(text, null).isEmpty();
    }

    /** True when any entry of {@code list} overlaps the given CIDR. */
    static boolean overlaps(List<Cidr> list, int network, int prefix) {
        for (Cidr c : list) {
            if (c.prefix < prefix) {
                int mask = c.prefix == 0 ? 0 : (int) (0xFFFFFFFFL << (32 - c.prefix));
                if ((network & mask) == (c.network & mask)) {
                    return true;
                }
            } else {
                int mask = prefix == 0 ? 0 : (int) (0xFFFFFFFFL << (32 - prefix));
                if ((c.network & mask) == (network & mask)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The complement of {@code excluded} inside 0.0.0.0/0: every prefix that
     * stays in the tunnel. Complements larger than {@link #MAX_PREFIXES}
     * return null (the caller logs and refuses the split).
     */
    static List<Cidr> complement(List<Cidr> excluded) {
        List<Cidr> gaps = new ArrayList<>();
        gaps.add(new Cidr(0, 0));
        for (Cidr ex : excluded) {
            List<Cidr> next = new ArrayList<>();
            for (Cidr g : gaps) {
                subtract(g, ex, next);
            }
            gaps = next;
            if (gaps.size() > MAX_PREFIXES) {
                return null;
            }
        }
        return gaps;
    }

    /** Splits {@code gap} around {@code hole} and appends the remains to out. */
    private static void subtract(Cidr gap, Cidr hole, List<Cidr> out) {
        // disjoint: hole outside gap (compare the masked network of the hole
        // against the gap range)
        int holeNet = hole.network & maskOf(hole.prefix);
        int gapMask = maskOf(gap.prefix);
        if ((holeNet & gapMask) != (gap.network & gapMask) || hole.prefix < gap.prefix) {
            // hole is either fully outside, or bigger than the gap (gap is
            // inside the hole -> gap disappears)
            if (hole.prefix < gap.prefix
                    && (gap.network & maskOf(hole.prefix)) == (holeNet & maskOf(hole.prefix))) {
                return; // the whole gap is swallowed
            }
            out.add(gap);
            return;
        }
        if (hole.prefix == gap.prefix) {
            return; // exact match: nothing remains
        }
        // split the gap in half and recurse into the half containing the hole
        int childPrefix = gap.prefix + 1;
        int bit = 1 << (32 - childPrefix);
        int lowNet = gap.network;
        int highNet = gap.network | bit;
        boolean holeInLow = (holeNet & bit) == 0;
        Cidr keep = holeInLow ? new Cidr(highNet, childPrefix) : new Cidr(lowNet, childPrefix);
        out.add(keep);
        subtract(new Cidr(holeInLow ? lowNet : highNet, childPrefix), hole, out);
    }

    private static int maskOf(int prefix) {
        return prefix == 0 ? 0 : (int) (0xFFFFFFFFL << (32 - prefix));
    }

    /** "a.b, c.d e.f" -> [a.b, c.d, e.f] (comma and/or whitespace separated). */
    static java.util.List<String> splitPackages(String text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) {
            return out;
        }
        for (String t : text.split("[,\\s]+")) {
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /** "10.10.7.0/24" for logs. */
    static String fmt(Cidr c) {
        return String.format(Locale.US, "%s/%d", SeVpnService.ipString(c.network), c.prefix);
    }
}
