package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/**
 * UI language in one place: the known codes, the pref that stores the choice,
 * and the way a locale is applied to a Context.
 *
 * <p>To add a language: drop {@code res/values-<code>/strings.xml} next to the
 * English one, add a {@code lang_name_<code>} string, and append the code to
 * {@link #CODES} in the same order as {@link #LABELS}. Nothing else changes -
 * every string in the app is resolved through the resource system.
 */
final class LocaleHelper {

    /** English is the base language: values/strings.xml is already English. */
    static final String DEFAULT = "en";

    /** Supported codes, in the order they appear in the settings list. */
    static final String[] CODES = {
            "en", "ru", "pt", "es", "fa", "ko", "ja",
            "zh", "zh-rTW", "fil", "id", "vi", "th", "hi"};

    /** Native names, same order as {@link #CODES}. */
    private static final int[] LABELS = {
            R.string.lang_name_en, R.string.lang_name_ru,
            R.string.lang_name_pt, R.string.lang_name_es,
            R.string.lang_name_fa, R.string.lang_name_ko,
            R.string.lang_name_ja, R.string.lang_name_zh,
            R.string.lang_name_zh_tw, R.string.lang_name_fil,
            R.string.lang_name_id, R.string.lang_name_vi,
            R.string.lang_name_th, R.string.lang_name_hi,
    };

    private LocaleHelper() {
    }

    static String current(Context ctx) {
        // the language is app-wide (AppPrefs), not part of a connection profile
        String code = AppPrefs.lang(ctx);
        return isValid(code) ? code : DEFAULT;
    }

    static boolean isValid(String code) {
        if (code == null) {
            return false;
        }
        for (String c : CODES) {
            if (c.equals(code)) {
                return true;
            }
        }
        return false;
    }

    static int indexOf(String code) {
        String want = isValid(code) ? code : DEFAULT;
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(want)) {
                return i;
            }
        }
        return 0;
    }

    static String codeAt(int index) {
        return (index >= 0 && index < CODES.length) ? CODES[index] : DEFAULT;
    }

    /** Native language names, in {@link #CODES} order (already localized). */
    static String[] labels(Context ctx) {
        String[] out = new String[CODES.length];
        for (int i = 0; i < CODES.length; i++) {
            out[i] = ctx.getString(LABELS[i]);
        }
        return out;
    }

    /** A Context whose resources resolve to {@code code}; never null. */
    static Context wrap(Context base, String code) {
        String want = isValid(code) ? code : DEFAULT;
        Locale locale;
        int dash = want.indexOf("-r");
        if (dash > 0) {
            locale = new Locale(want.substring(0, dash), want.substring(dash + 2));
        } else {
            locale = new Locale(want);
        }
        Locale.setDefault(locale);
        Configuration conf = new Configuration(base.getResources().getConfiguration());
        conf.setLocale(locale);
        return base.createConfigurationContext(conf);
    }

    static Context wrapCurrent(Context base) {
        return wrap(base, current(base));
    }
}
