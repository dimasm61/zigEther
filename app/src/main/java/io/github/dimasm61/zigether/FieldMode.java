package io.github.dimasm61.zigether;

import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;

/**
 * How a field is edited from a TV remote.
 *
 * <ul>
 *   <li>{@link #NUM} - digits only, opens {@link NumPad} (port, MTU, maxConn);
 *       remote digit keys also type straight into the field.</li>
 *   <li>{@link #TEXT} - free text (hostnames!), opens {@link TextPad}.</li>
 *   <li>{@link #HOST} - hostname or IP: opens {@link TextPad} (punctuation
 *       needed for DNS names), digits still type directly from the remote.</li>
 *   <li>{@link #IP} - dotted quad (static IP/mask/gateway): opens
 *       {@link NumPad} in MODE_IP, which could not be typed with
 *       {@link #NUM} - that one keeps the digits only and silently ate the
 *       dots.</li>
 *   <li>{@link #CIDR} - dotted quad plus /prefix (VPN subnet): {@link NumPad}
 *       in MODE_CIDR (dot and slash keys).</li>
 * </ul>
 *
 * The system IME is never summoned: on TV it covers the screen, hijacks the
 * D-pad and (on the Bravia) does not open from the remote at all.
 */
final class FieldMode {

    static final int NUM = 0;
    static final int TEXT = 1;
    static final int HOST = 2;
    /** Dotted quad, edited with {@link NumPad} MODE_IP. */
    static final int IP = 3;
    /** Dotted quad plus /prefix, edited with {@link NumPad} MODE_CIDR. */
    static final int CIDR = 4;

    /** Fields whose value carries dots (or a slash) belong to the NumPad. */
    static boolean usesNumPad(int mode) {
        return mode == NUM || mode == IP || mode == CIDR;
    }

    private FieldMode() {
    }

    /**
     * Phone/tablet: the system keyboard is the right tool there, so the field
     * is bound as a normal EditText and no pad is ever opened. The custom pads
     * stay a TV-only thing ({@link #bind}).
     */
    static void bindTouch(final EditText et, final int inputType) {
        et.setInputType(inputType);
        et.setCursorVisible(true);
        et.setFocusable(true);
        et.setFocusableInTouchMode(true);
        et.setOnClickListener(null);
        et.setOnKeyListener(null);
    }

    static void bind(final EditText et, final String title, final int mode, final int maxLen) {
        et.setInputType(android.text.InputType.TYPE_NULL);
        // NUM: no key listener at all. TEXT/HOST: a qwerty listener serves
        // hardware keyboards (and adb input text) only - TYPE_NULL keeps the
        // system IME from ever appearing on TV.
        et.setKeyListener(usesNumPad(mode) ? null
                : new android.text.method.QwertyKeyListener(
                        android.text.method.TextKeyListener.Capitalize.NONE, false));
        et.setCursorVisible(false);
        et.setFocusable(true);
        // touch mode (a stray tap on the pad) must not freeze D-pad focus:
        // in touch mode only focusableInTouchMode views can take focus
        et.setFocusableInTouchMode(true);
        et.setClickable(true);
        et.setLongClickable(false);
        final Runnable open = new Runnable() {
            @Override
            public void run() {
                if (usesNumPad(mode)) {
                    NumPad.show((android.app.Activity) et.getContext(), title,
                            et.getText().toString(), NumPad.modeOf(mode), maxLen,
                            value -> et.setText(value));
                } else {
                    TextPad.show((android.app.Activity) et.getContext(), title,
                            et.getText().toString(), false, value -> et.setText(value));
                }
            }
        };
        et.setOnClickListener(v -> open.run());
        et.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                open.run();
                return true;
            }
            // hardware keyboard / remote with a numeric block: digits type
            // right into the field (every mode but TEXT takes them)
            if (mode == TEXT) {
                return false;
            }
            char ch = 0;
            if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
                ch = (char) ('0' + keyCode - KeyEvent.KEYCODE_0);
            } else if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
                ch = (char) ('0' + keyCode - KeyEvent.KEYCODE_NUMPAD_0);
            } else if (keyCode == KeyEvent.KEYCODE_DEL) {
                ch = '\b';
            } else if (mode == HOST) {
                if (keyCode == KeyEvent.KEYCODE_PERIOD || keyCode == KeyEvent.KEYCODE_NUMPAD_DOT) {
                    ch = '.';
                } else if (keyCode == KeyEvent.KEYCODE_SLASH) {
                    ch = '/';
                } else if (keyCode == KeyEvent.KEYCODE_MINUS) {
                    ch = '-';
                }
            } else if (mode == IP || mode == CIDR) {
                // punctuation the remote cannot type as such: only the pads
                // open by OK, a hardware keyboard types straight in
                if (keyCode == KeyEvent.KEYCODE_PERIOD || keyCode == KeyEvent.KEYCODE_NUMPAD_DOT) {
                    ch = '.';
                } else if (mode == CIDR
                        && (keyCode == KeyEvent.KEYCODE_SLASH
                            || keyCode == KeyEvent.KEYCODE_NUMPAD_DIVIDE)) {
                    ch = '/';
                }
            }
            if (ch != 0) {
                String cur = et.getText().toString();
                String next = ch == '\b'
                        ? (cur.isEmpty() ? cur : cur.substring(0, cur.length() - 1))
                        : (maxLen > 0 && cur.length() >= maxLen ? cur : cur + ch);
                et.setText(next);
                return true;
            }
            return false;
        });
    }
}
