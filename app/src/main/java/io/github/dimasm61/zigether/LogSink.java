package io.github.dimasm61.zigether;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Log sink: logcat + filesDir/softether.log (rotated once at 512 KB).
 *
 * <p>The TV has no adb, so the file is the only durable diagnostic trail; the UI
 * has a "log" dialog that reads it back and exports it as a file (LOG-2..LOG-5).
 *
 * <p>Two rules decide what reaches the file (LOG-1):
 * <ul>
 *   <li>{@link #d} is debug: written only while the global {@code verbose} flag
 *       is on, so a heartbeat every two seconds cannot push the history out of
 *       a 512 KB file;</li>
 *   <li>{@link #sec}/{@link #secW}/{@link #secE} and every engine line are
 *       written with the {@code @>} marker - they carry the server address, the
 *       hub, the login or the MAC, and the export masks a marked line first and
 *       then checks it (LOG-7).</li>
 * </ul>
 * logcat is never filtered: it is the adb channel.
 */
public final class LogSink {

    private static final String TAG = "SoftEther";
    private static final long MAX_BYTES = 512 * 1024;
    private static final Object LOCK = new Object();
    private static final SimpleDateFormat TS = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    /** In-memory tail for the MCP tool: file reads would need no permission but
     *  are rate-limited by the flash; an agent polling logs must not touch it. */
    private static final int TAIL_MAX = 200;
    private static final ArrayDeque<String> TAIL = new ArrayDeque<String>();

    private static File file;
    /** Application context, only used to localize the few strings the log dialog shows. */
    private static Context appCtx;
    /** LOG-1: DEBUG and engine L3 reach the file only while this is on. */
    private static volatile boolean verbose;
    /** Guards the debug marker check against its own warning line. */
    private static final ThreadLocal<Boolean> CHECKING = new ThreadLocal<Boolean>();

    private static String s(int id, Object... args) {
        Context c = appCtx;
        return c != null ? c.getString(id, args) : "";
    }

    private LogSink() {
    }

    public static void init(Context ctx) {
        appCtx = ctx.getApplicationContext();
        if (file != null) {
            return;
        }
        synchronized (LOCK) {
            if (file == null) {
                file = new File(ctx.getFilesDir(), "softether.log");
                // read straight from the prefs: AppPrefs.ensureInit() calls back
                // into init(), so going through AppPrefs here would be a cycle
                verbose = appCtx.getSharedPreferences(AppPrefs.PREFS, Context.MODE_PRIVATE)
                        .getBoolean(AppPrefs.KEY_LOG_VERBOSE, false);
            }
        }
    }

    public static File file() {
        return file;
    }

    /** LOG-1: the global verbose flag, applied at once. */
    static void setVerbose(boolean on) {
        verbose = on;
    }

    static boolean verbose() {
        return verbose;
    }

    /** Called from native threads (libsoftether std.log). */
    static void nativeLog(int level, String msg) {
        int prio;
        switch (level) {
            case 0: prio = Log.ERROR; break;
            case 1: prio = Log.WARN; break;
            case 2: prio = Log.INFO; break;
            default: prio = Log.DEBUG; break;
        }
        Log.println(prio, "libsoftether", msg);
        if (level >= 3 && !verbose) {
            return;
        }
        write(true, "L" + level + " " + msg, false);
    }

    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        write(false, "I/" + tag + ": " + msg);
    }

    public static void w(String tag, String msg) {
        Log.w(tag, msg);
        write(false, "W/" + tag + ": " + msg);
    }

    public static void e(String tag, String msg) {
        Log.e(tag, msg);
        write(false, "E/" + tag + ": " + msg);
    }

    public static void e(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        write(false, "E/" + tag + ": " + msg + " :: " + t);
    }

    /** Debug level: file only while verbose is on (LOG-1). */
    public static void d(String tag, String msg) {
        Log.d(tag, msg);
        if (!verbose) {
            return;
        }
        write(false, "D/" + tag + ": " + msg);
    }

    /** A line that carries profile data, an address or a MAC (LOG-7). */
    public static void sec(String tag, String msg) {
        Log.i(tag, msg);
        write(true, "I/" + tag + ": " + msg);
    }

    public static void secW(String tag, String msg) {
        Log.w(tag, msg);
        write(true, "W/" + tag + ": " + msg);
    }

    public static void secE(String tag, String msg) {
        Log.e(tag, msg);
        write(true, "E/" + tag + ": " + msg);
    }

    public static void secE(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        write(true, "E/" + tag + ": " + msg + " :: " + t);
    }

    private static void write(boolean marked, String line) {
        write(marked, line, true);
    }

    /**
     * @param marked  the line carries profile data or an address
     * @param fromCode the marker was set deliberately by our code (engine lines
     *                 are all marked and are not checked for "nothing to mask")
     */
    private static void write(boolean marked, String line, boolean fromCode) {
        if (file == null) {
            return;
        }
        checkMarker(marked, fromCode, line);
        String stamp;
        synchronized (TS) {
            stamp = TS.format(new Date());
        }
        String row = (marked ? LogOb.MARK + " " : "") + stamp + " " + line + "\n";
        // the marker is on-device information: the MCP tail is a reader channel
        // like logcat, so it gets the line without it
        synchronized (TAIL) {
            if (TAIL.size() >= TAIL_MAX) {
                TAIL.removeFirst();
            }
            TAIL.addLast(stamp + " " + line);
        }
        append(row);
    }

    /**
     * LOG-7, debug builds only: a sensitive message that was written without
     * the marker, and a marked line with nothing to mask, are both reported -
     * this is what keeps the marking honest when a message changes.
     */
    private static void checkMarker(boolean marked, boolean fromCode, String line) {
        if (!isDebuggable() || Boolean.TRUE.equals(CHECKING.get())) {
            return;
        }
        boolean sensitive = LogOb.looksSensitive(line);
        if (marked && fromCode && !sensitive) {
            warn("marked line has nothing sensitive: " + line);
        } else if (!marked && sensitive) {
            warn("unmarked sensitive line: " + line);
        }
    }

    private static boolean isDebuggable() {
        try {
            Context c = appCtx;
            return c != null && (c.getApplicationInfo().flags
                    & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The check's own line: no marker, no recursion. */
    private static void warn(String msg) {
        CHECKING.set(Boolean.TRUE);
        try {
            Log.w("LogSink", msg);
            write(false, "W/LogSink: " + msg);
        } finally {
            CHECKING.remove();
        }
    }

    /** Multi-line block for the file only (crash reports): no per-line timestamps and
     *  no MCP tail entry, so a forty-frame stack does not flood the panel. */
    public static void raw(String text) {
        if (text == null || text.length() == 0 || file == null) {
            return;
        }
        append(text.endsWith("\n") ? text : text + "\n");
    }

    private static void append(String data) {
        File f = file;
        if (f == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                if (f.length() > MAX_BYTES) {
                    File old = new File(f.getParentFile(), "softether.log.1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(old);
                }
                FileOutputStream out = new FileOutputStream(f, true);
                try {
                    out.write(data.getBytes("UTF-8"));
                } finally {
                    out.close();
                }
            } catch (Exception ignored) {
                // never let logging break the tunnel
            }
        }
    }

    /** True when the in-memory tail holds at least one line (crash reports attach it as context). */
    public static boolean hasTail() {
        synchronized (TAIL) {
            return !TAIL.isEmpty();
        }
    }

    /** In-memory tail, newest last: what the MCP tool returns. */
    public static String tail(int maxLines) {
        int n = Math.max(1, Math.min(maxLines, TAIL_MAX));
        List<String> copy;
        synchronized (TAIL) {
            copy = new ArrayList<String>(TAIL);
        }
        int from = Math.max(0, copy.size() - n);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < copy.size(); i++) {
            sb.append(copy.get(i)).append('\n');
        }
        return sb.length() == 0 ? s(R.string.log_empty) : sb.toString();
    }

    /** Tail of the log, newest last. */
    public static String read(int maxLines) {
        File f = file;
        if (f == null || !f.exists()) {
            return s(R.string.log_empty);
        }
        synchronized (LOCK) {
            try {
                long len = f.length();
                long from = Math.max(0, len - 64 * 1024);
                RandomAccessFile raf = new RandomAccessFile(f, "r");
                try {
                    raf.seek(from);
                    byte[] buf = new byte[(int) (len - from)];
                    raf.readFully(buf);
                    String[] lines = new String(buf, "UTF-8").split("\n");
                    int start = Math.max(0, lines.length - maxLines);
                    StringBuilder sb = new StringBuilder();
                    for (int i = start; i < lines.length; i++) {
                        sb.append(lines[i]).append('\n');
                    }
                    return sb.length() == 0 ? s(R.string.log_empty) : sb.toString();
                } finally {
                    raf.close();
                }
            } catch (Exception e) {
                return s(R.string.log_read_error, String.valueOf(e));
            }
        }
    }

    public static void clear() {
        File f = file;
        if (f != null) {
            synchronized (LOCK) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
