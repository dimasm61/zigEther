package io.github.dimasm61.zigether;

import android.content.Context;

import java.util.Locale;

/**
 * Number formatting in one place, so a unit never lies and never stays in one
 * language: volume uses binary units (KiB/MiB/GiB), throughput uses bit/s.
 */
final class Units {

    private Units() {
    }

    /** Traffic volume: 1024-based, hence КиБ/МиБ/ГиБ in every language. */
    static String bytes(Context ctx, long bytes) {
        if (bytes < 1024) {
            return ctx.getString(R.string.bytes_b, bytes);
        }
        if (bytes < 1024 * 1024) {
            return ctx.getString(R.string.bytes_kib, bytes / 1024);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return ctx.getString(R.string.bytes_mib, bytes / 1048576.0);
        }
        return ctx.getString(R.string.bytes_gib, bytes / 1073741824.0);
    }

    /** Throughput in bit/s (kilobit/megabit above 10^6). */
    static String speed(Context ctx, long bitsPerSec) {
        if (bitsPerSec < 1000) {
            return ctx.getString(R.string.speed_bit, bitsPerSec);
        }
        if (bitsPerSec < 1000000) {
            return ctx.getString(R.string.speed_kbit, bitsPerSec / 1000);
        }
        return ctx.getString(R.string.speed_mbit, bitsPerSec / 1000000.0);
    }

    /** Locale-independent helper for logs. */
    static String plain(long value) {
        return String.format(Locale.US, "%d", value);
    }
}
