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
 * The TV has no adb, so the file is the only durable diagnostic trail; the UI
 * has a "log" dialog that reads it back.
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
            }
        }
    }

    public static File file() {
        return file;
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
        write("L" + level + " " + msg);
    }

    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        write("I/" + tag + ": " + msg);
    }

    public static void w(String tag, String msg) {
        Log.w(tag, msg);
        write("W/" + tag + ": " + msg);
    }

    public static void e(String tag, String msg) {
        Log.e(tag, msg);
        write("E/" + tag + ": " + msg);
    }

    public static void e(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        write("E/" + tag + ": " + msg + " :: " + t);
    }

    private static void write(String line) {
        if (file == null) {
            return;
        }
        String row;
        synchronized (TS) {
            row = TS.format(new Date()) + " " + line + "\n";
        }
        synchronized (TAIL) {
            if (TAIL.size() >= TAIL_MAX) {
                TAIL.removeFirst();
            }
            TAIL.addLast(row.trim());
        }
        append(row);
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
