package io.github.dimasm61.zigether;

import android.content.Context;

/**
 * One place for the two "is the tunnel actually useful?" probes, so the TV
 * screen, the diagnostics form and the phone web page all report the same
 * numbers in the same words.
 */
final class Diag {

    /** {@link #ping(String)} result when there is no tunnel at all. */
    static final int NO_TUNNEL = -100;

    /** Cached answer to "may this ROM send ICMP from an app at all?". */
    private static volatile Boolean icmpAllowed;

    private Diag() {
    }

    /**
     * Some 4.x ROMs deny the ping socket to app uids, so every ICMP probe
     * fails with "denied" no matter what the network does (the 4.2.2 reader
     * does; 6.0.1 does not). Probe loopback once: it needs no routing, so a
     * denial here is the platform, not the tunnel.
     */
    static boolean icmpAllowed() {
        Boolean cached = icmpAllowed;
        if (cached == null) {
            cached = Boolean.valueOf(SeNative.ping("127.0.0.1", 300) != -2);
            icmpAllowed = cached;
        }
        return cached.booleanValue();
    }

    static boolean tunnelUp() {
        return SeVpnService.sState == SeVpnService.STATE_CONNECTED;
    }

    /** ICMP echo from inside the tunnel; blocking, call from a worker. */
    static int ping(String host) {
        if (!tunnelUp()) {
            return NO_TUNNEL;
        }
        return SeNative.ping(host, 2000);
    }

    /** Localized text for a {@link #ping(String)} result. */
    static String pingText(Context c, int rtt) {
        if (rtt == NO_TUNNEL) {
            return c.getString(R.string.ping_no_vpn);
        }
        if (rtt >= 0) {
            return c.getString(R.string.unit_ms, rtt);
        }
        switch (rtt) {
            case -4:
                return c.getString(R.string.ping_no_reply);
            case -2:
                return c.getString(R.string.ping_icmp_denied);
            case -1:
                return c.getString(R.string.ping_bad_addr);
            default:
                return c.getString(R.string.ping_error, rtt);
        }
    }

    static boolean pingOk(int rtt) {
        return rtt >= 0;
    }

    /** Localized one-line summary of a link test. */
    static String testText(Context c, SpeedTest.Result r) {
        if (!r.ok) {
            String detail;
            if ("timeout".equals(r.errorCode)) {
                detail = c.getString(R.string.err_timeout, r.errorSec);
            } else if ("port_closed".equals(r.errorCode)) {
                // the usual cause is not a firewall: the peer runs our client
                // with the bench listener off (it is off by default)
                detail = c.getString(R.string.err_port_closed_hint, r.errorPort);
            } else if (SpeedTest.Result.NO_TUNNEL.equals(r.errorCode)) {
                detail = c.getString(R.string.ping_no_vpn);
            } else {
                detail = String.valueOf(r.errorDetail);
            }
            return c.getString(R.string.test_error, detail);
        }
        String crc = (r.txCrcOk && r.rxCrcOk)
                ? c.getString(R.string.test_crc_ok) : c.getString(R.string.test_crc_bad);
        return c.getString(R.string.test_result,
                c.getString(R.string.unit_mib, r.txBytes / 1048576.0),
                c.getString(R.string.unit_sec, r.txMs / 1000.0),
                c.getString(R.string.unit_mib, r.rxBytes / 1048576.0),
                c.getString(R.string.unit_sec, r.rxMs / 1000.0),
                Units.speed(c, (r.txBytes + r.rxBytes) * 8L / Math.max(1L, r.txMs + r.rxMs) * 1000L),
                crc);
    }

    static boolean testOk(SpeedTest.Result r) {
        return r.ok && r.txCrcOk && r.rxCrcOk;
    }
}
