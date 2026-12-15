package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * LOG-2/LOG-4: turns the excerpt shown in the log dialog into a file and a share
 * intent.
 *
 * <p>The file is exactly what the dialog shows (the tail plus the crash block,
 * or the same text with the masking rules applied) behind a five-line header
 * that is never masked: without the model, the version and the API level a
 * report says nothing, and masking them would be theatre.
 *
 * <p>Older exports are deleted when the dialog opens, not when a new file is
 * written: a share cancelled halfway must not leave debris in the cache.
 */
final class LogExport {

    private LogExport() {
    }

    /** Deletes previous exports (LOG-4); called when the log dialog opens. */
    static void clearOld(Context c) {
        File[] old = LogProvider.dir(c).listFiles();
        if (old == null) {
            return;
        }
        for (File f : old) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    /**
     * Builds the export text: header, then the body as shown (markers stripped,
     * masked when {@code obfuscate}). Returns null when there is nothing to
     * export.
     */
    static String build(Context c, String body, boolean empty, boolean obfuscate) {
        if (empty || body == null || body.length() == 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(header(c, obfuscate)).append('\n');
        String[] lines = body.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            // LOG-4/LOG-7: the marker is internal markup and never leaves the
            // device, with or without the checkbox
            sb.append(obfuscate ? LogOb.maskLine(line) : LogOb.stripMark(line));
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** Five lines: app + flavor, device, Android, time, obfuscated. Never masked. */
    static String header(Context c, boolean obfuscated) {
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
        return "# zigEther " + version(c) + " (" + flavor(c) + ")\n"
                + "# device: " + device() + "\n"
                + "# android: API " + Build.VERSION.SDK_INT
                + " (Android " + Build.VERSION.RELEASE + ")\n"
                + "# taken: " + when + "\n"
                + "# obfuscated: " + (obfuscated ? "yes" : "no");
    }

    /** Writes {@code text} to cacheDir/logs and returns the file, or null. */
    static File write(Context c, String text) {
        if (text == null || text.length() == 0) {
            return null;
        }
        File dir = LogProvider.dir(c);
        if (!dir.exists() && !dir.mkdirs()) {
            LogSink.w("LogExport", "cannot create " + dir);
            return null;
        }
        String name = "zigEther-log-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
                .format(new Date()) + ".txt";
        File f = new File(dir, name);
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            return f;
        } catch (Exception e) {
            LogSink.w("LogExport", "cannot write the export: " + e);
            return null;
        }
    }

    /** {@code ACTION_SEND} with a read grant for one URI and nothing else. */
    static Intent share(Context c, File f) {
        Uri uri = LogProvider.uriFor(c, f.getName());
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.putExtra(Intent.EXTRA_SUBJECT, f.getName());
        send.putExtra(Intent.EXTRA_TITLE, f.getName());
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return send;
    }

    static String version(Context c) {
        try {
            return "v" + c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "v?";
        }
    }

    /** modern/legacy without BuildConfig: the legacy flavor carries its own id. */
    static String flavor(Context c) {
        return c.getPackageName().endsWith(".legacy") ? "legacy" : "modern";
    }

    static String device() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (model.toLowerCase(Locale.US).startsWith(maker.toLowerCase(Locale.US))) {
            return model;
        }
        return maker.isEmpty() ? model : maker + " " + model;
    }
}
