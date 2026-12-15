package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The settings screen: five rows of the same shape - name, current value, ">".
 *
 * <p>It replaced the gear dialog that had collected a language spinner, a
 * diagnostics button and the version line: same-meaning things looked
 * different and MCP/log were header buttons with their own state. Every row
 * here is a 48 dp card with the chevron on the right; only Metrics toggles in
 * place, the rest open a list, a dialog or a screen.
 */
public class SettingsActivity extends Activity {

    private static final String TAG = "Settings";

    private LinearLayout rows;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemePref.wrap(LocaleHelper.wrapCurrent(base)));
    }

    private int pc(int attr) {
        return Pal.c(this, attr);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemePref.themeId(this));
        super.onCreate(savedInstanceState);
        LogSink.init(this);
        AppPrefs.ensureInit(this);
        setContentView(build());
    }

    private View build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pc(R.attr.pal_bg));

        // ---- header: title on the left, version on the right
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(pc(R.attr.pal_pane));
        head.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextColor(pc(R.attr.pal_text));
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ver = new TextView(this);
        ver.setText(versionLine());
        ver.setTextColor(pc(R.attr.pal_text_faint));
        ver.setTextSize(11);
        head.addView(ver);
        page.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(10), dp(8), dp(10), dp(10));
        scroll.addView(rows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rows.addView(row(R.string.settings_language,
                LocaleHelper.labels(this)[LocaleHelper.indexOf(LocaleHelper.current(this))],
                true, v -> pickLanguage()));
        rows.addView(row(R.string.action_log, null, true, v -> showLog()));
        rows.addView(row(R.string.settings_row_diagnostics, null, true,
                v -> startActivity(new Intent(this, DiagnosticsActivity.class))));
        rows.addView(row(R.string.settings_row_mcp, mcpSubtitle(), true,
                v -> startActivity(new Intent(this, McpActivity.class))));
        rows.addView(metricsRow());
        tvMetricsState = new TextView(this);
        tvMetricsState.setTextSize(11);
        tvMetricsState.setPadding(dp(6), dp(6), dp(6), 0);
        rows.addView(tvMetricsState, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        renderMetricsState();

        TextView about = new TextView(this);
        about.setText(getString(R.string.settings_about) + ": "
                + getString(R.string.settings_about_text) + " \u00b7 " + engineLine());
        about.setTextColor(pc(R.attr.pal_text_faint));
        about.setTextSize(11);
        about.setPadding(dp(6), dp(12), dp(6), 0);
        rows.addView(about);

        // a glyph instead of an icon: one less asset, the same meaning on a remote
        TextView back = new TextView(this);
        back.setText("\u2039 " + getString(R.string.action_close));
        back.setTextSize(15);
        back.setTextColor(pc(R.attr.pal_text_value));
        back.setBackgroundResource(R.drawable.btn_bg);
        back.setGravity(Gravity.CENTER);
        back.setFocusable(true);
        back.setClickable(true);
        back.setOnClickListener(v -> finish());
        // UI-21: a third of the screen width - the WRAP_CONTENT strip was hard
        // to hit on a 480dp phone and with a TV remote
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                getResources().getDisplayMetrics().widthPixels / 3, dp(42));
        blp.topMargin = dp(14);
        blp.leftMargin = dp(6);
        rows.addView(back, blp);
        // UI-23/UI-24: bars and the keyboard are ours to handle from API 35
        Insets.apply(this, page, head, scroll);
        return page;
    }

    /** One settings row: name (left), value (middle), chevron (right). */
    private View row(int nameRes, String value, boolean chevron, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.card_row_bg);
        row.setPadding(dp(12), 0, dp(12), 0);
        row.setMinimumHeight(dp(48));
        row.setFocusable(true);
        row.setClickable(true);
        if (click != null) {
            row.setOnClickListener(click);
        }
        TextView name = new TextView(this);
        name.setText(nameRes);
        name.setTextColor(pc(R.attr.pal_text));
        name.setTextSize(14);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value != null && !value.isEmpty()) {
            TextView v = new TextView(this);
            v.setText(value);
            v.setTextColor(pc(R.attr.pal_text_dim));
            v.setTextSize(12);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            v.setPadding(dp(8), 0, dp(8), 0);
            row.addView(v);
        }
        if (chevron) {
            TextView chev = new TextView(this);
            chev.setText("\u203A");
            chev.setTextColor(pc(R.attr.pal_text_faint));
            chev.setTextSize(18);
            chev.setPadding(dp(6), 0, 0, 0);
            row.addView(chev);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    /** Metrics is a switch that acts at once, so it has no chevron. */
    private View metricsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.card_row_bg);
        row.setPadding(dp(12), 0, dp(12), 0);
        TextView name = new TextView(this);
        name.setText(R.string.settings_row_metrics);
        name.setTextColor(pc(R.attr.pal_text));
        name.setTextSize(14);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final CheckBox cb = new CheckBox(this);
        cb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cb.setChecked(AppPrefs.metrics(this));
        cb.setContentDescription(getString(R.string.settings_row_metrics));
        cb.setOnCheckedChangeListener((v, on) -> {
            AppPrefs.setMetrics(this, on);
            if (on) {
                MetricsServer.start(this);
            } else {
                MetricsServer.stop();
            }
            renderMetricsState();
            LogSink.i(TAG, "metrics -> " + on);
        });
        row.addView(cb);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView tvMetricsState;

    /** The line under the list: which port the metrics answer on, or that it is off. */
    private void renderMetricsState() {
        if (tvMetricsState == null) {
            return;
        }
        boolean on = AppPrefs.metrics(this);
        tvMetricsState.setTextColor(pc(on ? R.attr.pal_text_dim : R.attr.pal_text_faint));
        tvMetricsState.setText(on
                ? getString(R.string.metrics_state_on, MetricsServer.PORT)
                : getString(R.string.metrics_state_off));
    }

    private String mcpSubtitle() {
        int left = McpServer.windowLeftSec();
        if (left > 0) {
            return getString(R.string.mcp_short) + " " + (left / 60) + ":"
                    + String.format(java.util.Locale.US, "%02d", left % 60);
        }
        return McpServer.atStart(this) ? getString(R.string.mcp_state_meta)
                : getString(R.string.settings_value_off);
    }

    private void pickLanguage() {
        final String[] names = LocaleHelper.labels(this);
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_language)
                .setItems(names, (d, which) -> {
                    String code = LocaleHelper.codeAt(which);
                    AppPrefs.setLang(this, code);
                    LogSink.i(TAG, "ui language -> " + code);
                    recreate();
                })
                .setNegativeButton(R.string.action_close, null)
                .show();
    }

    /** The open Log dialog; Close clears it from the bottom button row. */
    private Dialog logDialog;
    /** True when the last {@link #logBody()} found nothing (LOG-5: read on click). */
    private boolean lastLogEmpty;

    /**
     * The log dialog (LOG-1, LOG-2, LOG-5): the verbose switch at the top, the
     * tail, then two button rows - Clear | Copy | Share and Close across the
     * bottom. Copy and Share read the log at the moment they are pressed, so a
     * Clear followed by Copy copies the empty log instead of the snapshot taken
     * when the dialog opened.
     */
    private void showLog() {
        LogExport.clearOld(this);
        TextView tv = new TextView(this);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(pc(R.attr.pal_text_alt));
        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
        // own layout: the log field stretches to the buttons pinned at the
        // very bottom (owner's note on U4), the framework panel cannot do that
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));
        // the alert wraps its custom view otherwise: weight-1 child would
        // collapse and the buttons would stick to the title instead of the bottom
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText(R.string.log_title);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(pc(R.attr.pal_text));
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // LOG-1: the threshold switch, global, applies at once
        CheckBox cbVerbose = new CheckBox(this);
        cbVerbose.setText(R.string.log_verbose);
        cbVerbose.setTextSize(12);
        cbVerbose.setTextColor(pc(R.attr.pal_text_alt));
        cbVerbose.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cbVerbose.setChecked(AppPrefs.logVerbose(this));
        cbVerbose.setContentDescription(getString(R.string.log_verbose));
        root.addView(cbVerbose, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tv.setText(logBody());
        tv.setFocusable(true);
        tv.setMovementMethod(new ScrollingMovementMethod());
        final ScrollView sv = new ScrollView(this);
        sv.addView(tv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setBackgroundColor(pc(R.attr.pal_field_disabled));
        // scrollbars stay visible while the log is scrollable, not fade out
        sv.setScrollbarFadingEnabled(false);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = dp(6);
        root.addView(sv, svLp);

        final Runnable refresh = () -> tv.setText(logBody());
        cbVerbose.setOnCheckedChangeListener((v, on) -> {
            AppPrefs.setLogVerbose(this, on);
            LogSink.i(TAG, "verbose " + (on ? "on" : "off"));
            refresh.run();
        });

        // row 1: three equal thirds; row 2: Close across the whole width
        int gap = dp(4);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnClear = logButton(R.string.action_clear, v -> {
            LogSink.clear();
            Crash.clear();
            refresh.run();
        });
        Button btnCopy = logButton(R.string.action_copy, v -> copyLog(logBody(), lastLogEmpty));
        Button btnShare = logButton(R.string.log_share, v -> askShare());
        row1.addView(btnClear, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp2.leftMargin = gap;
        row1.addView(btnCopy, lp2);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp3.leftMargin = gap;
        row1.addView(btnShare, lp3);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = dp(8);
        root.addView(row1, btnRowLp);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(logButton(R.string.action_close, v -> logDialog.dismiss()),
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = gap;
        root.addView(row2, row2Lp);

        // plain Dialog: the AlertDialog frame wraps its custom view, so the
        // weight-1 log field would never stretch to the bottom button row
        logDialog = new Dialog(this);
        logDialog.setTitle(getString(R.string.log_title));
        logDialog.setContentView(root,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        logDialog.show();
        Window w = logDialog.getWindow();
        if (w != null) {
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.82f),
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.78f));
        }
        sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        tv.requestFocus();
    }

    /** Tail plus the crash block, recomputed on every call (LOG-5). */
    private String logBody() {
        String tail = LogSink.read(600);
        String crash = Crash.read(120);
        lastLogEmpty = tail.equals(getString(R.string.log_empty)) && crash.length() == 0;
        return lastLogEmpty ? tail
                : crash.length() == 0 ? tail
                : tail + "\n==== crash reports ====\n" + crash;
    }

    /**
     * LOG-2: the modal in front of every export. The checkbox is on at each
     * open and its state is never remembered - "unchecked once, forgotten, and
     * the log went out with the addresses" is the failure this avoids.
     */
    private void askShare() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), 0);
        final CheckBox cb = new CheckBox(this);
        cb.setText(R.string.log_share_obf);
        cb.setTextSize(13);
        cb.setTextColor(pc(R.attr.pal_text));
        cb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cb.setChecked(true);
        box.addView(cb);
        TextView note = new TextView(this);
        note.setText(R.string.log_share_note);
        note.setTextSize(11);
        note.setTextColor(pc(R.attr.pal_text_dim));
        note.setPadding(dp(2), 0, dp(2), dp(8));
        box.addView(note);
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_share_title)
                .setView(box)
                .setPositiveButton(R.string.log_share_go, (d, w) -> doShare(cb.isChecked()))
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /** LOG-2/LOG-4: mask (maybe), write the file, hand it to the chooser. */
    private void doShare(boolean obfuscate) {
        String export = LogExport.build(this, logBody(), lastLogEmpty, obfuscate);
        if (export == null) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        java.io.File f = LogExport.write(this, export);
        if (f == null) {
            dialog(getString(R.string.log_share_failed));
            return;
        }
        LogSink.i(TAG, "log exported: " + f.getName() + ", obfuscated=" + obfuscate);
        try {
            startActivity(Intent.createChooser(LogExport.share(this, f),
                    getString(R.string.log_share_title)));
        } catch (Throwable t) {
            LogSink.e(TAG, "chooser failed", t);
            dialog(getString(R.string.log_share_failed));
        }
    }

    private void dialog(String msg) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    /** One flat button of the log dialog row. */
    private Button logButton(int textRes, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(textRes);
        // mixed case, not all caps: "ПОДЕЛИТЬСЯ" in a third of an 82%-wide
        // dialog wraps to two lines on a 1080px phone, "Поделиться" fits
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setTextColor(pc(R.attr.pal_accent_soft));
        b.setOnClickListener(l);
        return b;
    }

    /** UI-22: an empty log never touches the clipboard, it only says so. */
    private void copyLog(String text, boolean empty) {
        if (empty || text.length() == 0) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("zigEther log", text));
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            LogSink.w(TAG, "clipboard: " + t);
        }
    }

    private String versionLine() {
        String v = "?";
        try {
            v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        return "v" + v;
    }

    private String engineLine() {
        try {
            return "libsoftether " + SeNative.version();
        } catch (Throwable t) {
            return getString(R.string.version_native_missing, String.valueOf(t));
        }
    }

    private boolean focusGiven;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || focusGiven || rows == null) {
            return;
        }
        focusGiven = true;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View v = rows.getChildAt(i);
            if (v.isFocusable()) {
                v.requestFocus();
                return;
            }
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}