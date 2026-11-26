package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Crash trail: an uncaught exception is appended to {@code filesDir/crash.log} and
 * mirrored into the normal log stream, so the "app has stopped / OK" dialog on a
 * unit without adb (e-ink reader, TV) still leaves a stack behind.
 *
 * <p>Why a separate file: {@code softether.log} rotates at 512 KB and is full of
 * per-second statistics, so a crash from last night can be gone by morning. The
 * crash file is small, rotates at 256 KB and is shown in the Log dialog below the
 * normal tail.</p>
 */
public final class Crash {

    private static final String TAG = "Crash";
    private static final String FILE = "crash.log";
    private static final long MAX_BYTES = 256 * 1024;
    /** How many log lines to attach as "what happened right before". */
    private static final int CONTEXT_LINES = 25;

    private static final SimpleDateFormat TS =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private static boolean installed;

    private Crash() {
    }

    /**
     * Installs the handler once per process. Safe to call from an activity, the
     * service or the Application; the previous handler is always chained, so the
     * system dialog and the process death behave exactly as before.
     */
    public static synchronized void install(Context ctx) {
        LogSink.init(ctx);
        if (installed) {
            return;
        }
        installed = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    record(app, t, e);
                } catch (Throwable ignored) {
                    // a diagnostic must never replace the crash itself
                }
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    /** Builds the report, mirrors it into the log stream and appends it to crash.log. */
    static void record(Context app, Thread t, Throwable e) {
        StringBuilder sb = new StringBuilder(4096);
        synchronized (TS) {
            sb.append("==== crash ").append(TS.format(new Date()));
        }
        sb.append("  thread=").append(t == null ? "?" : t.getName())
                .append("  v").append(version(app))
                .append("  API ").append(Build.VERSION.SDK_INT)
                .append(' ').append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append('\n');
        sb.append(Log.getStackTraceString(e));
        if (LogSink.hasTail()) {
            String before = LogSink.tail(CONTEXT_LINES);
            sb.append("---- log tail before the crash ----\n").append(before);
        }
        sb.append('\n');

        // one line into the live stream (logcat, the Log dialog, the MCP tail)...
        LogSink.e(TAG, "uncaught in " + (t == null ? "?" : t.getName()) + ": " + e);
        // ...and the whole block into the durable file only.
        LogSink.raw(sb.toString());
        append(app, sb.toString());
    }

    private static String version(Context app) {
        try {
            String v = app.getPackageManager()
                    .getPackageInfo(app.getPackageName(), 0).versionName;
            return v == null ? "?" : v;
        } catch (PackageManager.NameNotFoundException ex) {
            return "?";
        } catch (RuntimeException ex) {
            return "?";
        }
    }

    private static void append(Context app, String block) {
        File f = new File(app.getFilesDir(), FILE);
        synchronized (Crash.class) {
            try {
                if (f.length() > MAX_BYTES) {
                    File old = new File(f.getParentFile(), FILE + ".1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(old);
                }
                FileOutputStream out = new FileOutputStream(f, true);
                try {
                    out.write(block.getBytes("UTF-8"));
                } finally {
                    out.close();
                }
            } catch (Exception ignored) {
                // storage full or read-only: the live log line is all we get
            }
        }
    }

    /** Last {@code maxLines} lines of the crash file, oldest first; "" when there is none. */
    public static String read(int maxLines) {
        File f = file();
        if (f == null || !f.exists() || f.length() == 0) {
            return "";
        }
        synchronized (Crash.class) {
            try {
                long len = f.length();
                long from = Math.max(0, len - 128 * 1024);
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
                    return sb.toString();
                } finally {
                    raf.close();
                }
            } catch (Exception e) {
                return "";
            }
        }
    }

    /** How many crash blocks the file holds (0 when there is none). */
    public static int count() {
        String all = read(100000);
        int n = 0;
        int i = 0;
        while ((i = all.indexOf("==== crash ", i)) >= 0) {
            n++;
            i += 6;
        }
        return n;
    }

    public static void clear() {
        File f = file();
        if (f == null) {
            return;
        }
        synchronized (Crash.class) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            new File(f.getParentFile(), FILE + ".1").delete();
        }
    }

    private static File file() {
        File base = LogSink.file();
        if (base == null || base.getParentFile() == null) {
            return null;
        }
        return new File(base.getParentFile(), FILE);
    }
}
