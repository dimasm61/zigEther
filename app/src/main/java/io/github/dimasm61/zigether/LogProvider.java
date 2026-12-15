package io.github.dimasm61.zigether;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * LOG-4: hands an exported log file to the system chooser.
 *
 * <p>{@code androidx} is not a dependency here, so this is the project's own
 * {@code ContentProvider} instead of {@code FileProvider}. It serves one
 * directory ({@code cacheDir/logs}) and nothing else: a name with a separator,
 * {@code ..} or an absolute path is refused, and the resolved file is checked
 * against the canonical directory after resolution, so a symlink cannot walk
 * out either.
 *
 * <p>{@code exported="false"} plus a per-URI grant: only the app the user
 * picked in the chooser can read the file, and only while the grant lives.
 */
public class LogProvider extends ContentProvider {

    /** The manifest authority is {@code ${applicationId}.logs} (legacy has its own id). */
    public static final String SUFFIX = ".logs";
    private static final String PATH = "log";

    static String authority(Context c) {
        return c.getPackageName() + SUFFIX;
    }

    /** {@code content://<pkg>.logs/log/<file name>}. */
    static Uri uriFor(Context c, String name) {
        return new Uri.Builder().scheme("content").authority(authority(c))
                .appendPath(PATH).appendPath(name).build();
    }

    static File dir(Context c) {
        return new File(c.getCacheDir(), "logs");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (uri == null || uri.getPathSegments().size() != 2
                || !PATH.equals(uri.getPathSegments().get(0))) {
            throw new FileNotFoundException("bad uri: " + uri);
        }
        String name = uri.getPathSegments().get(1);
        if (name == null || name.isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.contains("..") || name.startsWith(".")) {
            throw new FileNotFoundException("bad name: " + name);
        }
        Context c = getContext();
        if (c == null) {
            throw new FileNotFoundException("no context");
        }
        try {
            File base = dir(c).getCanonicalFile();
            File f = new File(base, name).getCanonicalFile();
            if (!f.getParentFile().equals(base) || !f.isFile()) {
                throw new FileNotFoundException("outside the export dir: " + name);
            }
            return f;
        } catch (java.io.IOException e) {
            throw new FileNotFoundException("cannot resolve " + name + ": " + e);
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && mode.contains("w")) {
            throw new FileNotFoundException("read only");
        }
        File f = resolve(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** What the chooser and the receiving app show: the name and the size. */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        File f;
        try {
            f = resolve(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = f.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = f.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "text/plain";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
}
