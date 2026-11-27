package io.github.dimasm61.zigether;

import android.graphics.Bitmap;

import io.github.dimasm61.zigether.qr.QrCode;

/**
 * Renders a QR code into a bitmap. A 40-byte URL at ECC level M fits in a
 * version-3 symbol (29 modules), so a 4-module quiet zone is enough for every
 * scanner to lock on, and the scale is chosen to fill the view exactly.
 */
final class Qr {

    private static final int QUIET_ZONE = 4;

    private Qr() {
    }

    static Bitmap render(String text, int targetPx) {
        QrCode qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM);
        int modules = qr.size;
        int total = modules + QUIET_ZONE * 2;
        int scale = Math.max(2, targetPx / total);
        int dim = total * scale;
        int[] px = new int[dim * dim];
        for (int i = 0; i < px.length; i++) {
            px[i] = 0xFFFFFFFF;   // quiet zone and light modules
        }
        for (int y = 0; y < modules; y++) {
            for (int x = 0; x < modules; x++) {
                if (!qr.getModule(x, y)) {
                    continue;
                }
                int x0 = (x + QUIET_ZONE) * scale;
                int y0 = (y + QUIET_ZONE) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (y0 + dy) * dim + x0;
                    for (int dx = 0; dx < scale; dx++) {
                        px[row + dx] = 0xFF000000;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
        bmp.setPixels(px, 0, dim, 0, 0, dim, dim);
        return bmp;
    }
}
