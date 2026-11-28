package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;

import java.util.List;

/**
 * The history list behind the six field buttons (and the diagnostics rows).
 *
 * <p>It opens only from the button - never on focus or on typing: a dropdown
 * that appears by itself steals the D-pad on TV and covers the form on a
 * phone. The list gets the focus, OK applies, BACK closes.
 */
final class HistoryPopup {

    interface Pick {
        void onPick(String value);
    }

    private HistoryPopup() {
    }

    static void show(Activity a, String title, List<String> items, final Pick cb) {
        if (items == null || items.isEmpty()) {
            return;
        }
        final String[] values = items.toArray(new String[0]);
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setItems(values, (d, which) -> cb.onPick(values[which]))
                .setNegativeButton(R.string.action_close, null)
                .show();
    }
}
