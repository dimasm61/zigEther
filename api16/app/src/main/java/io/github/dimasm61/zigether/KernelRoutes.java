package io.github.dimasm61.zigether;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The kernel's IPv4 main table via {@code /proc/net/route} — readable without
 * root on 4.x/5.x, closed for apps on Android 10+.
 *
 * <p>Rows are {iface, destination, gateway, mask}. The file prints each address
 * as a little-endian hex word ({@code 0005A8C0} = 192.168.5.0).
 */
final class KernelRoutes {

    private KernelRoutes() {
    }

    static List<String[]> read() {
        List<String[]> out = new ArrayList<String[]>();
        try {
            BufferedReader in = new BufferedReader(new FileReader("/proc/net/route"));
            try {
                in.readLine();                       // header
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.trim().split("\\s+");
                    if (f.length < 8) {
                        continue;
                    }
                    out.add(new String[]{f[0], hexToIp(f[1]), hexToIp(f[2]), hexToIp(f[7])});
                }
            } finally {
                in.close();
            }
        } catch (Exception e) {
            LogSink.w("KernelRoutes", "read /proc/net/route: " + e);
        }
        return out;
    }

    private static String hexToIp(String hex) {
        try {
            long v = Long.parseLong(hex, 16);
            return String.format(Locale.US, "%d.%d.%d.%d",
                    v & 0xFF, (v >> 8) & 0xFF, (v >> 16) & 0xFF, (v >> 24) & 0xFF);
        } catch (Exception e) {
            return "0.0.0.0";
        }
    }

    static int prefix(String dottedMask) {
        try {
            int bits = 0;
            for (String part : dottedMask.split("\\.")) {
                bits += Integer.bitCount(Integer.parseInt(part));
            }
            return bits;
        } catch (Exception e) {
            return 32;
        }
    }

    /** Interface names a VpnService tun shows up as on this platform. */
    static boolean isTunnel(String iface) {
        return iface != null && (iface.startsWith("tun") || iface.startsWith("ppp")
                || iface.startsWith("vpn"));
    }
}
