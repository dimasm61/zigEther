package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * On-screen numeric keypad for TV remotes.
 *
 * <p>There is no way to type digits with a TV remote but there is a system
 * keyboard that (a) covers the whole screen, (b) happily accepts letters into
 * an IP-address field. So every number-like field opens this dialog instead:
 * 12 big keys, D-pad friendly, digits only.
 *
 * <p>Modes:
 * <ul>
 *   <li>{@link #MODE_NUMBER} - digits only, capped at {@code maxLen};</li>
 *   <li>{@link #MODE_IP} - dotted quad, each octet auto-clamped to 0..255 and
 *       the dot is inserted automatically after the third digit;</li>
 *   <li>{@link #MODE_CIDR} - dotted quad plus {@code /prefix} (0..32).</li>
 * </ul>
 */
final class NumPad {

    static final int MODE_NUMBER = 0;
    static final int MODE_IP = 1;
    static final int MODE_CIDR = 2;

    /**
     * FieldMode value -> pad mode. Fields with dots/slashes used to fall into
     * MODE_NUMBER, which dropped them: the CIDR and IP modes were written but
     * never reachable from the form, so a subnet could not be typed with the
     * remote at all.
     */
    static int modeOf(int fieldMode) {
        switch (fieldMode) {
            case FieldMode.IP:
                return MODE_IP;
            case FieldMode.CIDR:
                return MODE_CIDR;
            default:
                return MODE_NUMBER;
        }
    }

    interface OnValue {
        void onValue(String value);
    }

    private NumPad() {
    }

    static void show(final Activity activity, String title, String initial,
                     final int mode, final int maxLen, final OnValue done) {
        View root = LayoutInflater.from(activity)
                .inflate(R.layout.dialog_numpad, null, false);

        final TextView tvTitle = (TextView) root.findViewById(R.id.np_title);
        final TextView tvValue = (TextView) root.findViewById(R.id.np_value);
        final Button bDot = (Button) root.findViewById(R.id.np_dot);
        final Button bSlash = (Button) root.findViewById(R.id.np_slash);

        tvTitle.setText(title);
        bDot.setVisibility(mode == MODE_NUMBER ? View.GONE : View.VISIBLE);
        bSlash.setVisibility(mode == MODE_CIDR ? View.VISIBLE : View.GONE);

        final StringBuilder sb = new StringBuilder(initial == null ? "" : initial.trim());
        // keep only characters this mode allows (a profile may be edited by hand)
        for (int i = sb.length() - 1; i >= 0; i--) {
            char c = sb.charAt(i);
            boolean okChar = Character.isDigit(c)
                    || (c == '.' && mode != MODE_NUMBER)
                    || (c == '/' && mode == MODE_CIDR);
            if (!okChar) {
                sb.deleteCharAt(i);
            }
        }
        tvValue.setText(sb.toString());

        final int max = maxLen <= 0 ? 32 : maxLen;

        View.OnClickListener digit = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addDigit(sb, ((Button) v).getText().charAt(0), mode, max);
                tvValue.setText(sb.toString());
            }
        };
        int[] ids = {R.id.np_0, R.id.np_1, R.id.np_2, R.id.np_3, R.id.np_4,
                R.id.np_5, R.id.np_6, R.id.np_7, R.id.np_8, R.id.np_9};
        for (int id : ids) {
            root.findViewById(id).setOnClickListener(digit);
        }

        bDot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addDot(sb, mode);
                tvValue.setText(sb.toString());
            }
        });

        bSlash.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addSlash(sb);
                tvValue.setText(sb.toString());
            }
        });

        View back = root.findViewById(R.id.np_back);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sb.length() > 0) {
                    sb.deleteCharAt(sb.length() - 1);
                }
                tvValue.setText(sb.toString());
            }
        });
        back.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                sb.setLength(0);
                tvValue.setText("");
                return true;
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(activity)
                .setView(root)
                .create();

        root.findViewById(R.id.np_clear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sb.setLength(0);
                tvValue.setText("");
            }
        });
        root.findViewById(R.id.np_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String value = sb.toString();
                String err = invalidReason(activity, value, mode);
                if (err != null) {
                    // keep the pad open: the value has to be retyped, and a
                    // centered dialog with OK is the only thing that survives
                    // being read from the sofa
                    new AlertDialog.Builder(activity)
                            .setMessage(err)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    return;
                }
                dlg.dismiss();
                done.onValue(value);
            }
        });

        dlg.show();
        // comfortable size on a TV: never wider than 60% of the screen
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            float d = activity.getResources().getDisplayMetrics().density;
            int maxW = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.6f);
            w.setLayout(Math.min((int) (400 * d), maxW),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        // OK is focused first: the common case is "value is already right".
        // Posted on the decor view because the dialog window only exists after show().
        dlg.getWindow().getDecorView().post(new Runnable() {
            @Override
            public void run() {
                View ok = root.findViewById(R.id.np_ok);
                if (ok != null) {
                    ok.requestFocus();
                }
            }
        });
    }

    // ---------------------------------------------------------------- logic

    /** Localized complaint for a value the mode cannot accept, or null. */
    private static String invalidReason(Activity a, String value, int mode) {
        String v = value.trim();
        if (v.isEmpty()) {
            // an empty field is legitimate: it means "use the default"
            return null;
        }
        if (mode == MODE_IP) {
            return isIpv4(v) ? null : a.getString(R.string.pad_err_ip);
        }
        if (mode == MODE_CIDR) {
            int slash = v.indexOf('/');
            String addr = slash >= 0 ? v.substring(0, slash) : v;
            if (!isIpv4(addr)) {
                return a.getString(R.string.pad_err_cidr);
            }
            if (slash >= 0) {
                String p = v.substring(slash + 1);
                try {
                    int prefix = Integer.parseInt(p);
                    if (prefix < 0 || prefix > 32) {
                        return a.getString(R.string.pad_err_cidr);
                    }
                } catch (Exception e) {
                    return a.getString(R.string.pad_err_cidr);
                }
            }
            return null;
        }
        return null;
    }

    /** "10.10.8.40" - four octets, each 0..255, no empty or long part. */
    static boolean isIpv4(String s) {
        String[] parts = s.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) {
                    return false;
                }
            }
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    /**
     * Applies one keystroke to {@code value} and returns the new value. Used by
     * the field itself so that a hardware keyboard (or a remote with a numeric
     * block) can type into the field without opening the system IME.
     *
     * @param ch a digit, '.', '/' or '\b' (backspace)
     */
    static String press(String value, char ch, int mode, int maxLen) {
        StringBuilder sb = new StringBuilder(value == null ? "" : value);
        if (ch == '\b') {
            if (sb.length() > 0) {
                sb.deleteCharAt(sb.length() - 1);
            }
        } else if (ch == '.') {
            addDot(sb, mode);
        } else if (ch == '/') {
            addSlash(sb);
        } else if (ch >= '0' && ch <= '9') {
            addDigit(sb, ch, mode, maxLen <= 0 ? 32 : maxLen);
        }
        return sb.toString();
    }

    private static void addDigit(StringBuilder sb, char d, int mode, int max) {
        if (mode == MODE_NUMBER) {
            if (sb.length() >= max) {
                return;
            }
            if (sb.length() == 1 && sb.charAt(0) == '0') {
                sb.setLength(0);
            }
            sb.append(d);
            return;
        }

        int slash = sb.indexOf("/");
        if (slash >= 0) {
            // prefix part of a /24 style address: 0..32
            String prefix = sb.substring(slash + 1);
            if (prefix.length() >= 2) {
                return;
            }
            String next = prefix + d;
            if (Integer.parseInt(next) > 32) {
                return;
            }
            sb.append(d);
            return;
        }

        int dot = sb.lastIndexOf(".");
        String octet = sb.substring(dot + 1);
        if (octet.length() >= 3 || (octet.length() == 2 && Integer.parseInt(octet + d) > 255)) {
            // auto-advance to the next octet
            if (dotCount(sb) >= 3) {
                return;
            }
            sb.append('.').append(d);
            return;
        }
        if (octet.equals("0")) {
            sb.setCharAt(sb.length() - 1, d);
            return;
        }
        if (Integer.parseInt(octet + d) > 255) {
            return;
        }
        sb.append(d);
    }

    private static void addDot(StringBuilder sb, int mode) {
        if (sb.indexOf("/") >= 0) {
            return;
        }
        if (dotCount(sb) >= 3) {
            return;
        }
        if (sb.length() == 0) {
            sb.append("0.");
            return;
        }
        if (sb.charAt(sb.length() - 1) == '.') {
            return;
        }
        if (mode == MODE_CIDR) {
            // nothing special: "/" is a separate key
        }
        sb.append('.');
    }

    private static void addSlash(StringBuilder sb) {
        if (sb.indexOf("/") >= 0 || sb.length() == 0) {
            return;
        }
        if (sb.charAt(sb.length() - 1) == '.') {
            return;
        }
        sb.append('/');
    }

    private static int dotCount(StringBuilder sb) {
        int n = 0;
        for (int i = 0; i < sb.length(); i++) {
            if (sb.charAt(i) == '.') {
                n++;
            }
        }
        return n;
    }
}
