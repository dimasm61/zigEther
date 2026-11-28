package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * On-screen TEXT keypad for TV remotes (hostname / login / password entry).
 *
 * <p>The TV's system IME either does not open from the remote (Sony: OK on a
 * text field does nothing) or takes over the whole screen. This pad is drawn
 * by the app instead: a full QWERTY with a latching shift layer - together
 * the two layers cover 92 of 94 printable ASCII characters.
 *
 * <p>Layout (base / shift), one character per key:
 * <pre>
 *  1..0 - =              ! @ # $ % ^ &amp; * ( ) _ +
 *  q w e r t y u i o p ⌫  Q W E R T Y U I O P ⌫
 *  a s d f g h j k l ; '  A S D F G H J K L : "
 *  z x c v b n m , . /    Z X C V B N M &lt; &gt; ?
 *  ⇧   [пробел]   [OK]
 * </pre>
 * Not covered (rarely needed for DNS/login/password): ` and []{}+=~\|.
 */
final class TextPad {

    /** Base layer, one row per string (⇧/⌫ and the bottom row are added separately). */
    private static final String[] ROWS_BASE = {
            "1234567890-=",
            "qwertyuiop",
            "asdfghjkl;'",
            "zxcvbnm,./",
    };

    /** Shift layer for the same rows (row length must match ROWS_BASE). */
    private static final String[] ROWS_SHIFT = {
            "!@#$%^&*()_+",
            "QWERTYUIOP",
            "ASDFGHJKL:\"",
            "ZXCVBNM<>?",
    };

    interface OnText {
        void onText(String value);
    }

    private TextPad() {
    }

    static void show(final Activity activity, String title, String initial,
                     final boolean password, final OnText done) {
        android.widget.LinearLayout root = new android.widget.LinearLayout(activity);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        int p = dp(activity, 7);
        root.setPadding(p, p, p, p);

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(title);
        tvTitle.setTextColor(0xFF90A4AE);
        tvTitle.setTextSize(13);
        root.addView(tvTitle);

        final TextView tvValue = new TextView(activity);
        tvValue.setBackgroundResource(R.drawable.field_bg);
        tvValue.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvValue.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tvValue.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
        tvValue.setTextColor(0xFF4DD0E1);
        tvValue.setTextSize(15);
        root.addView(tvValue, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 36)));

        final StringBuilder sb = new StringBuilder(initial == null ? "" : initial);
        final boolean[] shift = {false}; // latching layer; the ⇧ key toggles it
        final AlertDialog[] holder = new AlertDialog[1];

        // wider keys than before (+10% dialog): 33dp tall, 3dp gaps
        android.widget.LinearLayout.LayoutParams keyLp = new android.widget.LinearLayout.LayoutParams(
                0, dp(activity, 33), 1f);
        keyLp.setMargins(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));

        final Button[] shiftKey = new Button[1];
        final java.util.List<Button> gridButtons = new java.util.ArrayList<>();
        final java.util.List<int[]> gridPos = new java.util.ArrayList<>();

        // the four character rows; labels follow the active layer
        for (int r = 0; r < ROWS_BASE.length; r++) {
            final int row = r;
            android.widget.LinearLayout rl = new android.widget.LinearLayout(activity);
            rl.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            String keys = ROWS_BASE[r];
            if (r == 1) {
                keys += "⌫"; // backspace sits at the end of the home row
            }
            for (int i = 0; i < keys.length(); i++) {
                final String k = keys.substring(i, i + 1);
                final int idx = i;
                final Button b = mkKey(activity);
                b.setText(k);
                if ("⌫".equals(k)) {
                    b.setOnClickListener(v -> {
                        if (sb.length() > 0) {
                            sb.deleteCharAt(sb.length() - 1);
                        }
                        apply(tvValue, sb, password);
                    });
                } else {
                    b.setOnClickListener(v -> {
                        String c = shift[0]
                                ? ROWS_SHIFT[row].substring(idx, idx + 1)
                                : k;
                        sb.append(c);
                        apply(tvValue, sb, password);
                    });
                }
                b.setTag(new Object[] {row, idx});
                gridButtons.add(b);
                gridPos.add(new int[] {row, idx});
                rl.addView(b, keyLp);
            }
            root.addView(rl);
        }

        // ⇧ key: latching toggle, relabels the whole grid
        android.widget.LinearLayout bottom = new android.widget.LinearLayout(activity);
        bottom.setOrientation(android.widget.LinearLayout.HORIZONTAL);

        Button sh = mkKey(activity);
        sh.setText("⇧");
        sh.setTextColor(shift[0] ? 0xFF101418 : 0xFFECEFF1);
        sh.setOnClickListener(v -> {
            shift[0] = !shift[0];
            for (int gi = 0; gi < gridButtons.size(); gi++) {
                int[] pos = gridPos.get(gi);
                String layer = shift[0] ? ROWS_SHIFT[pos[0]] : ROWS_BASE[pos[0]];
                // row 1 carries an extra ⌫ key past the end of the string -
                // leave it alone instead of substring()-ing out of bounds
                if (pos[1] < layer.length()) {
                    gridButtons.get(gi).setText(layer.substring(pos[1], pos[1] + 1));
                }
            }
            sh.setTextColor(shift[0] ? 0xFF4DD0E1 : 0xFFECEFF1);
        });
        shiftKey[0] = sh;
        bottom.addView(sh, keyLp);

        Button space = mkKey(activity);
        android.widget.LinearLayout.LayoutParams spaceLp =
                new android.widget.LinearLayout.LayoutParams(0, dp(activity, 33), 4f);
        spaceLp.setMargins(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));
        space.setText(activity.getString(R.string.pad_space));
        space.setOnClickListener(v -> {
            sb.append(' ');
            apply(tvValue, sb, password);
        });
        bottom.addView(space, spaceLp);

        Button ok = mkKey(activity);
        android.widget.LinearLayout.LayoutParams okLp =
                new android.widget.LinearLayout.LayoutParams(0, dp(activity, 33), 2f);
        okLp.setMargins(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));
        ok.setText("OK");
        ok.setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            done.onText(sb.toString());
        });
        bottom.addView(ok, okLp);
        root.addView(bottom);

        AlertDialog dlg = new AlertDialog.Builder(activity)
                .setView(root)
                .create();
        holder[0] = dlg;

        try {
            dlg.show();
        } catch (Throwable t) {
            LogSink.e("TextPad", "show failed", t);
            return;
        }
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            float d = activity.getResources().getDisplayMetrics().density;
            int maxW = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.62f);
            w.setLayout(Math.min((int) (500 * d), maxW),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        // focus the value line first: arrows immediately move into the key grid
        dlg.getWindow().getDecorView().post(() -> {
            tvValue.setFocusable(true);
            tvValue.setFocusableInTouchMode(true);
            tvValue.requestFocus();
        });
        // BACK deletes the last character (like a real keyboard), and only a
        // pad without any text left lets BACK through to close the dialog.
        dlg.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || keyCode != KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (sb.length() > 0) {
                sb.deleteCharAt(sb.length() - 1);
                apply(tvValue, sb, password);
                return true;
            }
            return false; // empty value: BACK closes the pad
        });
    }

    private static Button mkKey(Activity a) {
        Button b = new Button(a);
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setTextColor(0xFFECEFF1);
        b.setTextSize(14);
        b.setIncludeFontPadding(false);
        b.setPadding(0, 0, 0, 0);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setFocusableInTouchMode(true);
        return b;
    }

    private static void apply(TextView tvValue, StringBuilder sb, boolean password) {
        if (password) {
            // dots of the right count without exposing the characters
            char[] dots = new char[sb.length()];
            java.util.Arrays.fill(dots, '●');
            tvValue.setText(new String(dots));
        } else {
            tvValue.setText(sb.toString());
        }
    }

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }
}
