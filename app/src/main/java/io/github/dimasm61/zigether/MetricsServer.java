package io.github.dimasm61.zigether;

import android.content.Context;
import android.os.Debug;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Prometheus exposition endpoint for an agent or a monitoring box on the same
 * LAN: one accept thread, plain text on {@code GET /metrics}.
 *
 * <p>Off by default and only alive while the settings box is ticked: the port
 * has no authentication and answers anyone in RFC1918, exactly like MCP.
 * Counters live in {@link SeVpnService} and never reset, so a scrape can rate()
 * them; the session figures (rx/tx of the live tunnel) are deliberately not
 * exported - they go back to zero on every connect.
 */
final class MetricsServer {

    /** 9701-9703 are MCP, 9801-9899 the QR page: 9710 is next to MCP and free. */
    static final int PORT = 9710;
    private static final String TAG = "Metrics";
    private static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    /** What /metrics exports; the MCP tool description names the same list. */
    static final String[] METRIC_NAMES = {
            "zigether_up", "zigether_tunnel_state", "zigether_reconnects_total",
            "zigether_dead_channel_heals_total",
            "zigether_dead_channel_giveups_total",
            "zigether_errors_total", "zigether_rx_bytes_total", "zigether_tx_bytes_total",
            "zigether_process_resident_bytes", "zigether_process_cpu_seconds_total"};

    private static volatile MetricsServer sCurrent;
    private static volatile String sLastError = "";

    private final Context app;
    private final ServerSocket socket;
    private volatile boolean stopped;
    private Thread acceptThread;

    private MetricsServer(Context app, ServerSocket socket) {
        this.app = app;
        this.socket = socket;
    }

    static synchronized MetricsServer start(Context any) {
        Context app = any.getApplicationContext();
        MetricsServer cur = sCurrent;
        if (cur != null && cur.isRunning()) {
            AppPrefs.setMetrics(app, true);
            return cur;
        }
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(PORT), 4);
            ss.setSoTimeout(2000);
            MetricsServer m = new MetricsServer(app, ss);
            sCurrent = m;
            sLastError = "";
            AppPrefs.setMetrics(app, true);
            m.startAccept();
            LogSink.i(TAG, "listening on " + PORT + "/metrics");
            return m;
        } catch (IOException e) {
            sLastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            LogSink.e(TAG, "cannot bind " + PORT, e);
            return null;
        }
    }

    /** Why the last start failed, or an empty string; for the MCP answer. */
    static String lastError() {
        String e = sLastError;
        return e == null ? "" : e;
    }

    static synchronized void stop() {
        MetricsServer m = sCurrent;
        sCurrent = null;
        if (m != null) {
            m.close();
        }
    }

    static boolean running() {
        MetricsServer m = sCurrent;
        return m != null && m.isRunning();
    }

    static int port() {
        return PORT;
    }

    /** Where an agent should look, or null when the endpoint is off. */
    static String url(Context c) {
        if (!running()) {
            return null;
        }
        String ip = ConfigServer.localIpv4();
        return ip == null ? null : "http://" + ip + ":" + PORT + "/metrics";
    }

    boolean isRunning() {
        return !stopped && socket != null && !socket.isClosed();
    }

    private void close() {
        stopped = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        pool.close();
        LogSink.i(TAG, "closed");
    }

    private final ReqPool pool = new ReqPool("metrics-req");

    private void startAccept() {
        acceptThread = new Thread(() -> {
            while (!stopped) {
                Socket s = null;
                try {
                    s = socket.accept();
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (IOException e) {
                    if (!stopped) {
                        LogSink.w(TAG, "accept: " + e);
                    }
                    return;
                }
                final Socket sock = s;
                pool.submit(sock, () -> handle(sock));
            }
        }, "metrics-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void handle(Socket s) {
        SeVpnService svc = SeVpnService.current();
        if (svc != null) {
            try {
                svc.protect(s);   // never answer through the tunnel we feed
            } catch (Throwable ignored) {
            }
        }
        try {
            s.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            int q = path.indexOf('?');
            if (q >= 0) {
                path = path.substring(0, q);
            }
            if (!isAllowedClient(s)) {
                write(out, 403, "text/plain; charset=utf-8", "forbidden\n");
                return;
            }
            if (!"/metrics".equals(path) && !"/metrics/".equals(path)) {
                write(out, 404, "text/plain; charset=utf-8", "use /metrics\n");
                return;
            }
            write(out, 200, CONTENT_TYPE, exposition(app));
        } catch (Exception e) {
            LogSink.w(TAG, "request: " + e);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** LAN only, same rule as MCP and the page. */
    private static boolean isAllowedClient(Socket s) {
        InetAddress a = s.getInetAddress();
        if (a == null) {
            return false;
        }
        if (a.isLoopbackAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b == null || b.length != 4) {
            return false;
        }
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        return first == 10
                || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31);
    }

    // ------------------------------------------------------------- exposition

    /** The whole document; one place, so the MCP description can name the metrics. */
    static String exposition(Context c) {
        String id = SeVpnService.profileId();
        String profile = id == null || id.isEmpty()
                ? Profiles.active(c).name : Profiles.load(c, id).name;
        StringBuilder sb = new StringBuilder(1024);
        sb.append("# HELP zigether_up 1 while the client process is running\n");
        sb.append("# TYPE zigether_up gauge\n");
        sb.append("zigether_up 1\n");

        sb.append("# HELP zigether_tunnel_state Tunnel state as 0/1 per state label\n");
        sb.append("# TYPE zigether_tunnel_state gauge\n");
        int st = SeVpnService.sState;
        String[] names = {"idle", "connecting", "connected", "error",
                "disconnecting", "reconnecting"};
        int[] values = {SeVpnService.STATE_IDLE, SeVpnService.STATE_CONNECTING,
                SeVpnService.STATE_CONNECTED, SeVpnService.STATE_ERROR,
                SeVpnService.STATE_DISCONNECTING, SeVpnService.STATE_RECONNECTING};
        for (int i = 0; i < names.length; i++) {
            sb.append("zigether_tunnel_state{profile=\"").append(esc(profile))
                    .append("\",state=\"").append(names[i]).append("\"} ")
                    .append(st == values[i] ? 1 : 0).append('\n');
        }

        counter(sb, "zigether_reconnects_total",
                "Automatic reconnects since the process started",
                profile, SeVpnService.sReconnectsTotal);
        counter(sb, "zigether_dead_channel_heals_total",
                "Tunnels recovered from \"CONNECTED but no inbound traffic\"",
                profile, SeVpnService.sDeadChannelHealsTotal);
        counter(sb, "zigether_dead_channel_giveups_total",
                "Dead channels the app stopped recovering (reconnects did not help)",
                profile, SeVpnService.sDeadChannelGiveupsTotal);
        counter(sb, "zigether_errors_total",
                "Failed connection attempts since the process started",
                profile, SeVpnService.sErrorsTotal);
        counter(sb, "zigether_rx_bytes_total",
                "Bytes received through the tunnel since the process started",
                profile, SeVpnService.sRxTotal);
        counter(sb, "zigether_tx_bytes_total",
                "Bytes sent through the tunnel since the process started",
                profile, SeVpnService.sTxTotal);

        sb.append("# HELP zigether_process_resident_bytes Process RSS\n");
        sb.append("# TYPE zigether_process_resident_bytes gauge\n");
        sb.append("zigether_process_resident_bytes ").append(processRssBytes()).append('\n');
        sb.append("# HELP zigether_process_cpu_seconds_total Process CPU time\n");
        sb.append("# TYPE zigether_process_cpu_seconds_total counter\n");
        sb.append("zigether_process_cpu_seconds_total ")
                .append(String.format(java.util.Locale.US, "%.2f", processCpuSeconds())).append('\n');
        return sb.toString();
    }

    private static void counter(StringBuilder sb, String name, String help,
                                String profile, long value) {
        sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
        sb.append("# TYPE ").append(name).append(" counter\n");
        sb.append(name).append("{profile=\"").append(esc(profile)).append("\"} ")
                .append(value).append('\n');
    }

    private static long processRssBytes() {
        try {
            Debug.MemoryInfo mi = new Debug.MemoryInfo();
            Debug.getMemoryInfo(mi);
            return mi.getTotalPss() * 1024L;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * utime+stime from /proc/self/stat. USER_HZ is 100 on every Android/Linux
     * build we support; a different value would only scale the number, not lie
     * about its growth.
     */
    private static double processCpuSeconds() {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/self/stat"));
            String line = r.readLine();
            if (line == null) {
                return 0;
            }
            int close = line.lastIndexOf(')');
            String[] f = line.substring(close + 2).split(" ");
            long utime = Long.parseLong(f[11]);
            long stime = Long.parseLong(f[12]);
            return (utime + stime) / 100.0;
        } catch (Exception e) {
            return 0;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void write(OutputStream out, int code, String type, String body)
            throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Error") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') {
                    sb.setLength(len - 1);
                }
                return sb.toString();
            }
            sb.append((char) c);
            if (sb.length() > 4096) {
                throw new IOException("header line too long");
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }
}
