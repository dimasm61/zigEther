package io.github.dimasm61.zigether;

import java.io.*;

/** Never overwrite a credential: publish a new path only after the stream has closed. */
final class PemFiles {
    static final int LIMIT = 1024 * 1024;

    static File stage(File dir, InputStream input) throws IOException {
        if (input == null) throw new IOException("missing provider stream");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("missing directory");
        File file = File.createTempFile("pem-", ".pem", dir);
        boolean complete = false;
        try {
            try (FileOutputStream out = new FileOutputStream(file)) {
                byte[] buf = new byte[8192];
                int total = 0, n;
                while ((n = input.read(buf)) != -1) {
                    if (n == 0 || (total += n) > LIMIT) throw new IOException("invalid PEM size");
                    out.write(buf, 0, n);
                }
                if (total == 0) throw new IOException("empty PEM");
                out.getFD().sync();
            }
            complete = true;
            return file;
        } finally { if (!complete) file.delete(); }
    }

    static String copy(File dir, String path) throws IOException {
        if (path.isEmpty()) return "";
        try (FileInputStream in = new FileInputStream(path)) {
            return stage(dir, in).getAbsolutePath();
        }
    }
}
