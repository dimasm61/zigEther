package io.github.dimasm61.zigether;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Diagnostics screen: ping and the peer-to-peer link test.
 *
 * <p>Two things live here that are easy to get wrong elsewhere:
 * <ul>
 *   <li><b>Addresses are an editable combo</b> - the last {@link #HISTORY_MAX}
 *       values typed here (one shared list for all three fields) are offered as
 *       a dropdown and stored the moment they are typed, not when TEST is
 *       pressed.</li>
 *   <li><b>The bench listener is opt-in</b> - port {@link SpeedTest#PORT} is
 *       only opened while the checkbox says so, because it is reachable by
 *       anyone inside the VPN.</li>
 * </ul>
 */
public class DiagnosticsActivity extends Activity {

    private static final String TAG = "Diagnostics";
    private static final int HISTORY_MAX = 10;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AutoCompleteTextView[] hosts;
    private TextView[] pingOut;
    private android.widget.Button[] pingBtn;
    private TextView tvHint;
    /** The ROM refuses ICMP from app uids: ping is not a usable probe here. */
    private boolean noIcmp;
    private TextView[] testOut;
    private TextView tvState;
    private TextView tvChannel;
    private TextView tvResults;
    private CheckBox cbBench;
    private ArrayAdapter<String> comboAdapter;
    private final List<String> history = new ArrayList<>();
    private boolean tv;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemePref.wrap(LocaleHelper.wrapCurrent(base)));
    }

    /** Palette slot of the current theme (safe inside inner classes too). */
    private int pc(int attr) {
        return Pal.c(this, attr);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemePref.themeId(this));
        super.onCreate(savedInstanceState);
        LogSink.init(this);
        tv = isTelevision();
        setContentView(build());
        loadValues();
        handler.post(tick);
        probeIcmp();
    }

    // ------------------------------------------------------------------ ui

    private View build() {
        final boolean twoPane = !tv && isTablet() && isLandscape();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pc(R.attr.pal_bg));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (twoPane) {
            body.addView(buildResultsPane(), new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        ScrollView scroll = new ScrollView(this);
        body.addView(scroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, twoPane ? 2f : 1f));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(14));
        scroll.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.diag_title);
        title.setTextColor(pc(R.attr.pal_text));
        title.setTextSize(18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvState = new TextView(this);
        tvState.setTextColor(pc(R.attr.pal_text_disabled));
        tvState.setTextSize(13);
        head.addView(tvState);
        root.addView(head, match());

        TextView hint = new TextView(this);
        tvHint = hint;
        hint.setText(R.string.diag_hint);
        hint.setTextColor(pc(R.attr.pal_text_dim));
        hint.setTextSize(12);
        hint.setPadding(0, dp(4), 0, dp(4));
        root.addView(hint, match());

        tvChannel = new TextView(this);
        tvChannel.setTextColor(pc(R.attr.pal_accent));
        tvChannel.setTextSize(12);
        tvChannel.setPadding(0, 0, 0, dp(8));
        root.addView(tvChannel, match());

        // ---- three address rows
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(10), dp(10), dp(10), dp(10));
        root.addView(card, match());

        hosts = new AutoCompleteTextView[3];
        pingOut = new TextView[3];
        pingBtn = new android.widget.Button[3];
        testOut = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(3), 0, dp(3));

            AutoCompleteTextView host = new AutoCompleteTextView(this);
            host.setHint(getString(i == 0 ? R.string.hint_service1
                    : i == 1 ? R.string.hint_service2 : R.string.hint_service3));
            host.setTextColor(pc(R.attr.pal_text));
            host.setHintTextColor(pc(R.attr.pal_text_faint));
            host.setTextSize(14);
            host.setSingleLine(true);
            host.setThreshold(1);
            host.setBackgroundResource(R.drawable.field_bg);
            host.setPadding(dp(8), dp(8), dp(8), dp(8));
            host.setFocusableInTouchMode(true);
            host.setOnClickListener(v -> host.showDropDown());
            host.setOnFocusChangeListener((v, has) -> {
                if (has && !history.isEmpty()) {
                    host.showDropDown();
                }
            });
            host.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    // stored immediately: the user may never press TEST
                    scheduleSave();
                }
            });
            if (tv) {
                FieldMode.bind(host, getString(R.string.diag_host_title), FieldMode.HOST, 60);
            } else {
                FieldMode.bindTouch(host,
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            }
            hosts[i] = host;
            row.addView(host, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            android.widget.Button pingButton =
                    smallButton(R.string.action_ping, v -> ping(idx));
            pingBtn[i] = pingButton;
            row.addView(pingButton);
            row.addView(smallButton(R.string.action_test, v -> test(idx)));
            card.addView(row, match());

            LinearLayout outs = new LinearLayout(this);
            outs.setOrientation(LinearLayout.HORIZONTAL);
            TextView pingText = new TextView(this);
            pingText.setTextColor(pc(R.attr.pal_text_dim));
            pingText.setTextSize(12);
            pingText.setText("—");
            pingText.setPadding(dp(2), 0, 0, dp(6));
            outs.addView(pingText, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView testText = new TextView(this);
            testText.setTextColor(pc(R.attr.pal_text_dim));
            testText.setTextSize(12);
            testText.setPadding(0, 0, dp(2), dp(6));
            outs.addView(testText, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
            pingOut[i] = pingText;
            testOut[i] = testText;
            card.addView(outs, match());
        }

        // ---- bench listener toggle
        cbBench = new CheckBox(this);
        cbBench.setText(getString(R.string.diag_bench, SpeedTest.PORT));
        cbBench.setTextColor(pc(R.attr.pal_text_alt));
        cbBench.setTextSize(13);
        cbBench.setPadding(0, dp(10), 0, 0);
        cbBench.setChecked(Profile.load(this).benchServer);
        cbBench.setOnCheckedChangeListener((v, checked) -> {
            // saved on every change, restored on the next start (see SeVpnService)
            Profile p = Profile.load(this);
            p.benchServer = checked;
            p.save(this);
            if (checked) {
                SpeedTest.ensureServer(getApplicationContext());
            } else {
                SpeedTest.stopServer();
            }
            LogSink.i(TAG, "bench listener -> " + checked);
        });
        root.addView(cbBench, match());

        TextView benchHint = new TextView(this);
        benchHint.setText(R.string.diag_bench_hint);
        benchHint.setTextColor(pc(R.attr.pal_text_faint));
        benchHint.setTextSize(11);
        root.addView(benchHint, match());

        if (!twoPane) {
            root.addView(buildResultsPane(), match());
        }

        TextView foot = new TextView(this);
        foot.setText(R.string.diag_foot);
        foot.setTextColor(pc(R.attr.pal_text_faint));
        foot.setTextSize(11);
        foot.setPadding(0, dp(10), 0, dp(6));
        root.addView(foot, match());

        Button close = new Button(this);
        close.setText(R.string.action_close);
        close.setTextSize(14);
        close.setTextColor(getResources().getColor(R.color.btn_text));
        close.setBackgroundResource(R.drawable.btn_bg);
        close.setOnClickListener(v -> finish());
        root.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        return page;
    }

    /** Ping needs a raw ICMP socket; some 4.x ROMs deny it to apps outright. */
    private void probeIcmp() {
        new Thread(() -> {
            final boolean allowed = Diag.icmpAllowed();
            if (allowed) {
                return;
            }
            runOnUiThread(this::applyNoIcmp);
        }, "icmp-probe").start();
    }

    private void applyNoIcmp() {
        noIcmp = true;
        if (tvHint != null) {
            tvHint.setText(R.string.diag_icmp_blocked);
            tvHint.setTextColor(pc(R.attr.pal_warn));
        }
        for (int i = 0; i < 3; i++) {
            if (pingBtn[i] != null) {
                pingBtn[i].setEnabled(false);
                pingBtn[i].setAlpha(0.4f);
            }
            if (pingOut[i] != null) {
                pingOut[i].setText(R.string.ping_unavailable);
                pingOut[i].setTextColor(pc(R.attr.pal_text_disabled));
            }
        }
    }

    /** Card with the running log of pings and tests (left column on tablets). */
    private View buildResultsPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setBackgroundResource(R.drawable.card_bg);
        pane.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(dp(8), dp(12), 0, dp(14));
        pane.setLayoutParams(lp);

        TextView label = new TextView(this);
        label.setText(R.string.diag_results);
        label.setTextColor(pc(R.attr.pal_text_dim));
        label.setTextSize(12);
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pane.addView(label, match());

        ScrollView scroll = new ScrollView(this);
        tvResults = new TextView(this);
        tvResults.setText(R.string.diag_no_results);
        tvResults.setTextColor(pc(R.attr.pal_text_dim));
        tvResults.setTextSize(11);
        tvResults.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvResults.setTextIsSelectable(true);
        tvResults.setPadding(0, dp(6), 0, 0);
        scroll.addView(tvResults, match());
        pane.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return pane;
    }

    private Button smallButton(int textRes, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(textRes);
        b.setTextSize(13);
        b.setTextColor(getResources().getColor(R.color.btn_text));
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(dp(6), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean isTablet() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    // ------------------------------------------------------------------ logic

    private void loadValues() {
        Profile p = Profile.load(this);
        loadHistory(p.diagHistory);
        comboAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_dropdown_item_1line, history);
        hosts[0].setText(p.svc1);
        hosts[1].setText(p.svc2);
        hosts[2].setText(p.svc3);
        for (AutoCompleteTextView h : hosts) {
            h.setAdapter(comboAdapter);
        }
        showChannel(p);
    }

    private void loadHistory(String packed) {
        history.clear();
        if (packed == null || packed.isEmpty()) {
            return;
        }
        for (String s : packed.split(";")) {
            String v = s.trim();
            if (!v.isEmpty() && !history.contains(v) && history.size() < HISTORY_MAX) {
                history.add(v);
            }
        }
    }

    private void showChannel(Profile p) {
        if (p.testAt == 0 || p.testDownBps == 0) {
            tvChannel.setText(R.string.channel_never);
            return;
        }
        long age = (System.currentTimeMillis() - p.testAt) / 1000;
        String when = age < 60 ? getString(R.string.ago_now)
                : age < 3600 ? getString(R.string.ago_min, (int) (age / 60))
                : getString(R.string.ago_hour, (int) (age / 3600));
        tvChannel.setText(getString(R.string.channel_line,
                Units.speed(this, p.testDownBps), Units.speed(this, p.testUpBps), when));
    }

    private void scheduleSave() {
        handler.removeCallbacks(saveTask);
        handler.postDelayed(saveTask, 500);
    }

    private final Runnable saveTask = this::saveValues;

    private void saveValues() {
        Profile p = Profile.load(this);
        p.svc1 = hosts[0].getText().toString().trim();
        p.svc2 = hosts[1].getText().toString().trim();
        p.svc3 = hosts[2].getText().toString().trim();
        for (String v : new String[]{p.svc1, p.svc2, p.svc3}) {
            if (!v.isEmpty()) {
                remember(p, v);
            }
        }
        p.diagHistory = packHistory(p.diagHistory);
        p.save(this);
    }

    /** Newest first, no duplicates, at most HISTORY_MAX entries. */
    private void remember(Profile p, String value) {
        loadHistory(p.diagHistory);
        history.remove(value);
        history.add(0, value);
        while (history.size() > HISTORY_MAX) {
            history.remove(history.size() - 1);
        }
        if (comboAdapter != null) {
            comboAdapter.notifyDataSetChanged();
        }
    }

    private String packHistory(String previous) {
        if (history.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < history.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(history.get(i));
        }
        return sb.toString();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            int st = SeVpnService.sState;
            int color;
            String label;
            switch (st) {
                case SeVpnService.STATE_CONNECTED:
                    label = getString(R.string.status_connected);
                    color = pc(R.attr.pal_ok);
                    break;
                case SeVpnService.STATE_RECONNECTING:
                    label = getString(R.string.status_connecting);
                    color = pc(R.attr.pal_warn);
                    break;
                case SeVpnService.STATE_CONNECTING:
                    label = getString(R.string.status_connecting);
                    color = pc(R.attr.pal_warn);
                    break;
                case SeVpnService.STATE_ERROR:
                    label = getString(R.string.status_error);
                    color = pc(R.attr.pal_err);
                    break;
                default:
                    label = getString(R.string.status_disconnected);
                    color = pc(R.attr.pal_text_disabled);
                    break;
            }
            tvState.setText(label);
            tvState.setTextColor(color);
            if (!isFinishing()) {
                handler.postDelayed(this, 1000);
            }
        }
    };

    private void ping(final int i) {
        if (noIcmp) {
            return;
        }
        final String host = hosts[i].getText().toString().trim();
        saveValues();
        if (host.isEmpty()) {
            setResult(pingOut[i], "—", pc(R.attr.pal_text_disabled));
            return;
        }
        setResult(pingOut[i], "…", pc(R.attr.pal_warn));
        new Thread(() -> {
            final int rtt = Diag.ping(host);
            final String txt = Diag.pingText(DiagnosticsActivity.this, rtt);
            LogSink.i(TAG, "ping " + host + " -> " + txt);
            runOnUiThread(() -> {
                setResult(pingOut[i], txt, Diag.pingOk(rtt) ? pc(R.attr.pal_ok) : pc(R.attr.pal_err));
                addResult(host + "  ping: " + txt);
            });
        }, "diag-ping").start();
    }

    private void test(final int i) {
        final String host = hosts[i].getText().toString().trim();
        saveValues();
        if (host.isEmpty()) {
            setResult(testOut[i], "", pc(R.attr.pal_text_disabled));
            return;
        }
        setResult(testOut[i], getString(R.string.test_running, SpeedTest.BYTES / 1048576),
                pc(R.attr.pal_warn));
        new Thread(() -> {
            final SpeedTest.Result r = SpeedTest.run(host);
            final String txt = Diag.testText(DiagnosticsActivity.this, r);
            if (r.ok && r.txMs > 0 && r.rxMs > 0) {
                Profile p = Profile.load(this);
                p.testUpBps = r.txBytes * 8000 / r.txMs;
                p.testDownBps = r.rxBytes * 8000 / r.rxMs;
                p.testAt = System.currentTimeMillis();
                p.save(this);
            }
            runOnUiThread(() -> {
                setResult(testOut[i], txt, Diag.testOk(r) ? pc(R.attr.pal_ok) : pc(R.attr.pal_err));
                addResult(host + "  test: " + txt);
                showChannel(Profile.load(DiagnosticsActivity.this));
            });
        }, "diag-test").start();
    }

    /** Appends one line to the results pane (newest at the bottom). */
    private void addResult(String line) {
        if (tvResults == null) {
            return;
        }
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date());
        String prev = tvResults.getText().toString();
        if (prev.equals(getString(R.string.diag_no_results)) || prev.isEmpty()) {
            prev = "";
        }
        String all = prev + stamp + "  " + line + "\n";
        // keep the pane bounded: the last ~40 lines are plenty
        String[] lines = all.split("\n");
        if (lines.length > 40) {
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 40; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            all = sb.toString();
        }
        tvResults.setText(all);
    }

    private void setResult(TextView v, String text, int color) {
        v.setText(text);
        v.setTextColor(color == pc(R.attr.pal_text_disabled) ? Color.LTGRAY : color);
    }

    @Override
    protected void onPause() {
        saveValues();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(saveTask);
        super.onDestroy();
    }

    private boolean isTelevision() {
        android.app.UiModeManager umm =
                (android.app.UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null && umm.getCurrentModeType()
                == Configuration.UI_MODE_TYPE_TELEVISION;
    }
}
