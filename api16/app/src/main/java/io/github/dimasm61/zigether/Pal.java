package io.github.dimasm61.zigether;

import android.content.Context;
import android.util.TypedValue;

/**
 * Reads a palette slot ({@code ?attr/pal_*}) from the current theme.
 *
 * <p>Screens that build their views in code cannot use layout attribute
 * references, so they ask the theme instead of hardcoding a shade — that is
 * what makes the e-ink palette reach the diagnostics screen too.
 */
final class Pal {

    private Pal() {
    }

    static int c(Context ctx, int attr) {
        TypedValue v = new TypedValue();
        if (ctx.getTheme().resolveAttribute(attr, v, true)) {
            return v.data;
        }
        return 0xFF000000;
    }
}
