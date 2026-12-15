package io.github.dimasm61.zigether;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import java.util.List;

/**
 * UI-20/UI-27: the IME "Next" key walks the form, and it can never kill the app.
 *
 * <p>Until this existed the chain was only {@code imeOptions=actionNext} plus
 * {@code nextFocusForwardId}, and the framework answered "Next" with
 * {@code focusSearch(FOCUS_FORWARD)}. On Android 15 that throws
 * {@code IllegalStateException: focus search returned a view that wasn't able
 * to take focus!} as soon as the next view in the chain is switched off (the
 * static trio while DHCP is selected) or lives in a collapsed panel - and the
 * exception is thrown inside the framework, before any of our code runs, so
 * catching it was never an option. Three crashes on one phone, each closing the
 * app in the middle of typing a password.
 *
 * <p>So the field itself decides: our listener looks at the actual state at the
 * moment the key is pressed ({@code isEnabled() && isShown()}), skips what
 * cannot take focus, and closes the keyboard when the chain ends. The
 * {@code imeOptions} and {@code nextFocusForwardId} stay as hints for the key
 * label and for the D-pad.
 */
final class ImeChain {

    private ImeChain() {
    }

    /** Installs the listener on every field in visual order; TV is skipped. */
    static void install(Activity a, List<EditText> chain) {
        if (chain == null || chain.isEmpty()) {
            return;
        }
        for (int i = 0; i < chain.size(); i++) {
            final EditText et = chain.get(i);
            if (et == null) {
                continue;
            }
            if (i == chain.size() - 1) {
                et.setImeOptions(EditorInfo.IME_ACTION_DONE);
            } else {
                et.setImeOptions(EditorInfo.IME_ACTION_NEXT);
                EditText next = chain.get(i + 1);
                if (next != null && next.getId() != View.NO_ID) {
                    et.setNextFocusForwardId(next.getId());
                }
            }
            et.setOnEditorActionListener((v, actionId, event) -> {
                switch (actionId) {
                    case EditorInfo.IME_ACTION_NEXT:
                    case EditorInfo.IME_ACTION_DONE:
                    case EditorInfo.IME_ACTION_GO:
                    case EditorInfo.IME_ACTION_SEND:
                        return moveForward(a, chain, et);
                    default:
                        return false;
                }
            });
        }
    }

    /**
     * @return always true: the framework must not run its own focus search, which
     *         is the thing that throws
     */
    private static boolean moveForward(Activity a, List<EditText> chain, EditText from) {
        int start = chain.indexOf(from);
        for (int i = start + 1; i < chain.size(); i++) {
            EditText next = chain.get(i);
            // disabled (static address on DHCP, password on anonymous auth) and
            // hidden (the collapsed tunnel panel) fields are skipped
            if (next != null && next.isEnabled() && next.isShown()) {
                next.requestFocus();
                return true;
            }
        }
        hideKeyboard(a, from);
        return true;
    }

    static void hideKeyboard(Activity a, View v) {
        try {
            InputMethodManager imm = (InputMethodManager)
                    a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
            // a keyboard that refuses to hide is not worth a crash
        }
    }
}
