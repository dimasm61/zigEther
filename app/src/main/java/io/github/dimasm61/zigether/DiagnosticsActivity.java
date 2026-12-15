package io.github.dimasm61.zigether;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Diagnostics: three address rows (host + port + history), each with its own
 * ping and curl buttons, and the transfer benchmark below them.
 *
 * <p>Everything here is app-wide, not part of a profile: the same three targets
 * are useful with any hub. The port belongs to curl only - ping always gets the
 * bare host, so a URL pasted into the field cannot break the ICMP probe. When a
 * scheme is missing, curl tries https (3 s) and then http, which is what a
 * home service on 8080 needs.
 */
public class DiagnosticsActivity extends Activity {

    private static final String TAG = "Diagnostics";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final EditText[] hosts = new EditText[3];
    private final EditText[] ports = new EditText[3];
    private final TextView[] results = new TextView[3];
    private final Button[] pingButtons = new Button[3];
    private final Button[] curlButtons = new Button[3];

    private TextView tvHint, tvResults, tvBenchResult;
    private LinearLayout rowsBox, benchPanel;
    private CheckBox cbBench;
    private EditText etBenchTarget;
    private Button btnBench;
    private boolean tv;
    private boolean twoPane;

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
        AppPrefs.seedDiagnostics(this);
        tv = isTelevision();
        twoPane = !tv && isTablet() && !isPortrait();
        setContentView(build());
        loadValues();
    }

    // ------------------------------------------------------------------ build

    private View build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pc(R.attr.pal_bg));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(pc(R.attr.pal_pane));
        head.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = new TextView(this);
        title.setText(R.string.diag_title);
        title.setTextColor(pc(R.attr.pal_text));
        title.setTextSize(20);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView back = new TextView(this);
        back.setText("\u2039 " + getString(R.string.action_close));
        back.setTextSize(14);
        back.setTextColor(pc(R.attr.pal_text_value));
        back.setBackgroundResource(R.drawable.btn_bg);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        back.setFocusable(true);
        back.setClickable(true);
        back.setOnClickListener(v -> finish());
        head.addView(back);
        page.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
        root.setPadding(dp(12), dp(8), dp(12), dp(12));
        scroll.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvHint = new TextView(this);
        tvHint.setText(R.string.diag_hint);
        tvHint.setTextColor(pc(R.attr.pal_text_dim));
        tvHint.setTextSize(11);
        root.addView(tvHint, wrap());

        rowsBox = new LinearLayout(this);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(rowsBox, wrap());
        for (int i = 0; i < 3; i++) {
            rowsBox.addView(buildRow(i), wrap());
        }

        root.addView(buildBenchBlock(), wrap());

        // UI-20/UI-27: IME "Next" in visual order (host, port, row by row, then
        // the benchmark target) with our own listener - the benchmark target is
        // disabled until the listener is on, and the framework's focus search
        // throws (and kills the app) on exactly that. TV never shows the system
        // IME, so the chain is not installed there.
        if (!tv) {
            hosts[0].setId(R.id.et_diag_host_1);
            ports[0].setId(R.id.et_diag_port_1);
            hosts[1].setId(R.id.et_diag_host_2);
            ports[1].setId(R.id.et_diag_port_2);
            hosts[2].setId(R.id.et_diag_host_3);
            ports[2].setId(R.id.et_diag_port_3);
            etBenchTarget.setId(R.id.et_diag_bench_target);
            java.util.List<EditText> chain = new java.util.ArrayList<>();
            for (int i = 0; i < 3; i++) {
                chain.add(hosts[i]);
                chain.add(ports[i]);
            }
            chain.add(etBenchTarget);
            ImeChain.install(this, chain);
        }

        TextView foot = new TextView(this);
        foot.setText(R.string.diag_foot);
        foot.setTextColor(pc(R.attr.pal_text_faint));
        foot.setTextSize(10);
        foot.setPadding(0, dp(8), 0, 0);
        root.addView(foot, wrap());

        // UI-26: after scrolling down to the benchmark the hand is at the
        // bottom and the header Close is out of sight - so there is one here
        // too, same shape as the settings screen's close button (UI-21)
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        TextView close = new TextView(this);
        close.setText("\u2039 " + getString(R.string.action_close));
        close.setTextSize(15);
        close.setTextColor(pc(R.attr.pal_text_value));
        close.setBackgroundResource(R.drawable.btn_bg);
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setClickable(true);
        close.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                getResources().getDisplayMetrics().widthPixels / 3, dp(42));
        clp.leftMargin = dp(6);
        bottom.addView(close, clp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(6);
        page.addView(bottom, blp);

        Insets.apply(this, page, head, scroll);
        Insets.followFocusWhenShrunk(this);
        return page;
    }

    /** [host ............][port][v]  /  result  /  [ping][curl] */
    private View buildRow(final int i) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        card.setLayoutParams(lp);

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        final EditText host = new EditText(this);
        host.setHint(i == 0 ? R.string.diag_hint_service : R.string.diag_hint_addr);
        host.setTextSize(13);
        host.setSingleLine(true);
        host.setBackgroundResource(R.drawable.field_bg);
        host.setTextColor(pc(R.attr.pal_text));
        host.setHintTextColor(pc(R.attr.pal_text_dim3));
        host.setPadding(dp(6), 0, dp(6), 0);
        if (tv) {
            FieldMode.bind(host, getString(R.string.diag_host_title), FieldMode.HOST, 80);
        } else {
            FieldMode.bindTouch(host,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        line.addView(host, new LinearLayout.LayoutParams(0, dp(38), 1f));

        final EditText port = new EditText(this);
        port.setTextSize(13);
        port.setSingleLine(true);
        port.setHint(R.string.diag_port_hint);
        port.setBackgroundResource(R.drawable.field_bg);
        port.setTextColor(pc(R.attr.pal_text));
        port.setHintTextColor(pc(R.attr.pal_text_dim3));
        port.setPadding(dp(6), 0, dp(6), 0);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (tv) {
            FieldMode.bind(port, getString(R.string.diag_port_title), FieldMode.NUM, 5);
        } else {
            FieldMode.bindTouch(port, InputType.TYPE_CLASS_NUMBER);
        }
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(56), dp(38));
        plp.leftMargin = dp(4);
        line.addView(port, plp);

        final Button hist = new Button(this);
        hist.setText("\u25BE");
        hist.setTextSize(12);
        hist.setTextColor(pc(R.attr.pal_text_value));
        hist.setBackgroundResource(R.drawable.field_bg);
        hist.setMinWidth(0);
        hist.setMinimumWidth(0);
        hist.setPadding(0, 0, 0, 0);
        hist.setContentDescription(getString(R.string.history_button));
        hist.setOnClickListener(v -> openHistory(host, port));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(30), dp(38));
        hlp.leftMargin = dp(3);
        line.addView(hist, hlp);
        card.addView(line, wrap());

        final TextView result = new TextView(this);
        result.setTextSize(11);
        result.setTextColor(pc(R.attr.pal_text_dim));
        result.setMinLines(1);
        result.setMaxLines(3);
        result.setPadding(dp(2), dp(3), dp(2), dp(3));
        result.setTextIsSelectable(true);
        card.addView(result, wrap());

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        final Button ping = new Button(this);
        ping.setText(R.string.action_ping);
        ping.setAllCaps(false);
        ping.setTextSize(12);
        ping.setBackgroundResource(R.drawable.btn_bg);
        ping.setTextColor(pc(R.attr.pal_text_value));
        ping.setOnClickListener(v -> doPing(i));
        final Button curl = new Button(this);
        curl.setText(R.string.action_curl);
        curl.setAllCaps(false);
        curl.setTextSize(12);
        curl.setBackgroundResource(R.drawable.btn_bg);
        curl.setTextColor(pc(R.attr.pal_text_value));
        curl.setOnClickListener(v -> doCurl(i));
        buttons.addView(ping, new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        clp.leftMargin = dp(4);
        buttons.addView(curl, clp);
        card.addView(buttons, wrap());

        hosts[i] = host;
        ports[i] = port;
        results[i] = result;
        pingButtons[i] = ping;
        curlButtons[i] = curl;
        // two-pane mode writes everything into the left log, row blocks stay tucked away
        result.setVisibility(twoPane ? View.GONE : View.VISIBLE);
        return card;
    }

    /** Benchmark: opt-in listener, target address, hint, result, start. */
    private View buildBenchBlock() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(R.string.bench_title);
        title.setTextSize(12);
        title.setTextColor(pc(R.attr.pal_text_dim));
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(title, wrap());

        cbBench = new CheckBox(this);
        cbBench.setText(getString(R.string.bench_allow, SpeedTest.PORT));
        cbBench.setTextSize(13);
        cbBench.setTextColor(pc(R.attr.pal_text_alt));
        cbBench.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cbBench.setChecked(AppPrefs.benchServer(this));
        cbBench.setOnCheckedChangeListener((v, on) -> {
            AppPrefs.setBenchServer(this, on);
            if (on) {
                SpeedTest.ensureServer(getApplicationContext());
            } else {
                SpeedTest.stopServer();
            }
            renderBenchEnabled();
            LogSink.i(TAG, "bench listener -> " + on);
        });
        card.addView(cbBench, wrap());

        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        etBenchTarget = new EditText(this);
        etBenchTarget.setTextSize(13);
        etBenchTarget.setHint(R.string.bench_target_hint);
        etBenchTarget.setSingleLine(true);
        etBenchTarget.setBackgroundResource(R.drawable.field_bg);
        etBenchTarget.setTextColor(pc(R.attr.pal_text));
        etBenchTarget.setHintTextColor(pc(R.attr.pal_text_dim3));
        etBenchTarget.setPadding(dp(6), 0, dp(6), 0);
        if (tv) {
            FieldMode.bind(etBenchTarget, getString(R.string.bench_target), FieldMode.HOST, 40);
        } else {
            FieldMode.bindTouch(etBenchTarget,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        LinearLayout targetCol = new LinearLayout(this);
        targetCol.setOrientation(LinearLayout.VERTICAL);
        TextView targetCap = new TextView(this);
        targetCap.setText(R.string.bench_target);
        targetCap.setTextSize(10);
        targetCap.setTextColor(pc(R.attr.pal_text_dim2));
        targetCol.addView(targetCap, wrap());
        targetCol.addView(etBenchTarget, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
        targetRow.addView(targetCol, new LinearLayout.LayoutParams(0, dp(58), 1f));
        final Button hist = new Button(this);
        hist.setText("\u25BE");
        hist.setTextSize(12);
        hist.setTextColor(pc(R.attr.pal_text_value));
        hist.setBackgroundResource(R.drawable.field_bg);
        hist.setMinWidth(0);
        hist.setMinimumWidth(0);
        hist.setPadding(0, 0, 0, 0);
        hist.setContentDescription(getString(R.string.history_button));
        hist.setOnClickListener(v -> {
            List<String> items = AppPrefs.history(this, AppPrefs.H_BENCH);
            HistoryPopup.show(this, getString(R.string.history_title), items,
                    value -> etBenchTarget.setText(value));
        });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(30), dp(38));
        hlp.leftMargin = dp(3);
        targetRow.addView(hist, hlp);
        card.addView(targetRow, wrap());

        TextView note = new TextView(this);
        note.setText(R.string.bench_note);
        note.setTextSize(10);
        note.setTextColor(pc(R.attr.pal_text_faint));
        card.addView(note, wrap());

        tvBenchResult = new TextView(this);
        tvBenchResult.setTextSize(11);
        tvBenchResult.setTextColor(pc(R.attr.pal_text_dim));
        tvBenchResult.setPadding(0, dp(4), 0, dp(4));
        card.addView(tvBenchResult, wrap());

        btnBench = new Button(this);
        btnBench.setText(R.string.bench_start);
        btnBench.setAllCaps(false);
        btnBench.setTextSize(13);
        btnBench.setBackgroundResource(R.drawable.btn_bg);
        btnBench.setTextColor(pc(R.attr.pal_text_value));
        btnBench.setOnClickListener(v -> runBench());
        card.addView(btnBench, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        benchPanel = card;
        return card;
    }

    private View buildResultsPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setBackgroundResource(R.drawable.card_bg);
        pane.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(dp(10), dp(8), 0, dp(12));
        pane.setLayoutParams(lp);
        TextView label = new TextView(this);
        label.setText(R.string.diag_results);
        label.setTextColor(pc(R.attr.pal_text_dim));
        label.setTextSize(12);
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pane.addView(label, wrap());
        ScrollView scroll = new ScrollView(this);
        tvResults = new TextView(this);
        tvResults.setText(R.string.diag_no_results);
        tvResults.setTextColor(pc(R.attr.pal_text_dim));
        tvResults.setTextSize(11);
        tvResults.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvResults.setTextIsSelectable(true);
        tvResults.setPadding(0, dp(6), 0, 0);
        scroll.addView(tvResults, wrap());
        pane.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return pane;
    }

    // ------------------------------------------------------------------ logic

    private void loadValues() {
        for (int i = 0; i < 3; i++) {
            hosts[i].setText(AppPrefs.diagHost(this, i));
            ports[i].setText(AppPrefs.diagPort(this, i));
            final int idx = i;
            hosts[i].addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void afterTextChanged(android.text.Editable s) {
                    AppPrefs.setDiagHost(DiagnosticsActivity.this, idx, s.toString());
                }
            });
            ports[i].addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void afterTextChanged(android.text.Editable s) {
                    AppPrefs.setDiagPort(DiagnosticsActivity.this, idx, s.toString());
                }
            });
        }
        etBenchTarget.setText(AppPrefs.benchTarget(this));
        renderBenchEnabled();
        renderChannel();
        probeIcmp();
    }

    /** The target field and the start button only matter with the flag on. */
    private void renderBenchEnabled() {
        boolean on = cbBench.isChecked();
        etBenchTarget.setEnabled(on);
        etBenchTarget.setAlpha(on ? 1f : 0.45f);
        btnBench.setEnabled(on);
        btnBench.setAlpha(on ? 1f : 0.4f);
    }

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
        tvHint.setText(R.string.diag_icmp_blocked);
        tvHint.setTextColor(pc(R.attr.pal_warn));
        for (int i = 0; i < 3; i++) {
            if (pingButtons[i] != null) {
                pingButtons[i].setEnabled(false);
                pingButtons[i].setAlpha(0.4f);
            }
            if (results[i] != null) {
                results[i].setText(R.string.ping_unavailable);
                results[i].setTextColor(pc(R.attr.pal_text_disabled));
            }
        }
    }

    private void openHistory(final EditText host, final EditText port) {
        List<String> items = AppPrefs.history(this, AppPrefs.H_DIAG);
        HistoryPopup.show(this, getString(R.string.history_title), items, value -> {
            int colon = value.lastIndexOf(':');
            if (colon > 0 && value.indexOf(':') == colon) {
                host.setText(value.substring(0, colon));
                port.setText(value.substring(colon + 1));
            } else {
                host.setText(value);
            }
        });
    }

    private void rememberPair(String host, String port) {
        if (host == null || host.trim().isEmpty()) {
            return;
        }
        AppPrefs.remember(this, AppPrefs.H_DIAG, port == null || port.trim().isEmpty()
                ? host.trim() : host.trim() + ":" + port.trim());
    }

    private void doPing(final int i) {
        final String typed = hosts[i].getText().toString().trim();
        final String port = ports[i].getText().toString().trim();
        rememberPair(typed, port);
        final String host = HttpProbe.hostOnly(typed);
        if (host.isEmpty()) {
            show(i, getString(R.string.diag_need_host), pc(R.attr.pal_text_disabled));
            return;
        }
        show(i, "\u2026", pc(R.attr.pal_warn));
        new Thread(() -> {
            final int rtt = Diag.ping(host);
            final String txt = Diag.pingText(DiagnosticsActivity.this, rtt);
            LogSink.sec(TAG, "ping " + host + " -> " + txt);
            runOnUiThread(() -> {
                show(i, txt, Diag.pingOk(rtt) ? pc(R.attr.pal_ok) : pc(R.attr.pal_err));
                addResult(host + "  ping: " + txt);
            });
        }, "diag-ping").start();
    }

    private void doCurl(final int i) {
        final String host = hosts[i].getText().toString().trim();
        final String port = ports[i].getText().toString().trim();
        rememberPair(host, port);
        if (host.isEmpty()) {
            show(i, getString(R.string.diag_need_host), pc(R.attr.pal_text_disabled));
            return;
        }
        show(i, "\u2026", pc(R.attr.pal_warn));
        new Thread(() -> {
            final HttpProbe.Result r = HttpProbe.curl(host, port, 3000);
            final String txt = r.ok
                    ? r.status + " \u00b7 " + r.ms + " ms \u00b7 " + r.bytes + " B\n"
                        + r.url + "\n" + firstLine(r.body)
                    : r.line(DiagnosticsActivity.this) + "\n"
                        + (r.url == null ? "" : r.url);
            LogSink.sec(TAG, "curl " + host + ":" + port + " -> " + txt.replace('\n', ' '));
            runOnUiThread(() -> {
                show(i, txt, r.ok ? pc(R.attr.pal_ok) : pc(R.attr.pal_err));
                addResult(host + (port.isEmpty() ? "" : ":" + port) + "  curl: "
                        + txt.replace('\n', ' '));
            });
        }, "diag-curl").start();
    }

    private static String firstLine(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        int nl = body.indexOf('\n');
        String line = nl > 0 ? body.substring(0, nl) : body;
        return line.length() > 120 ? line.substring(0, 120) + "\u2026" : line;
    }

    private void runBench() {
        final String target = etBenchTarget.getText().toString().trim();
        AppPrefs.setBenchTarget(this, target);
        AppPrefs.remember(this, AppPrefs.H_BENCH, target);
        if (target.isEmpty()) {
            tvBenchResult.setText(R.string.bench_need_target);
            tvBenchResult.setTextColor(pc(R.attr.pal_err));
            return;
        }
        if (!Diag.tunnelUp()) {
            tvBenchResult.setText(R.string.bench_need_tunnel);
            tvBenchResult.setTextColor(pc(R.attr.pal_err));
            return;
        }
        tvBenchResult.setText(getString(R.string.test_running, SpeedTest.BYTES / 1048576));
        tvBenchResult.setTextColor(pc(R.attr.pal_warn));
        btnBench.setEnabled(false);
        new Thread(() -> {
            final SpeedTest.Result r = SpeedTest.run(target);
            if (r.ok && r.txMs > 0 && r.rxMs > 0) {
                AppPrefs.setBenchResult(DiagnosticsActivity.this,
                        r.rxBytes * 8000 / r.rxMs, r.txBytes * 8000 / r.txMs);
            }
            final String txt = Diag.testText(DiagnosticsActivity.this, r);
            runOnUiThread(() -> {
                tvBenchResult.setText(txt);
                tvBenchResult.setTextColor(Diag.testOk(r)
                        ? pc(R.attr.pal_ok) : pc(R.attr.pal_err));
                btnBench.setEnabled(cbBench.isChecked());
                addResult(target + "  bench: " + txt);
                renderChannel();
            });
        }, "diag-bench").start();
    }

    private void renderChannel() {
        if (tvHint == null) {
            return;
        }
        long at = AppPrefs.benchAt(this);
        long down = AppPrefs.benchDownBps(this);
        long up = AppPrefs.benchUpBps(this);
        if (at == 0 || down == 0) {
            return;
        }
        long age = (System.currentTimeMillis() - at) / 1000;
        String when = age < 60 ? getString(R.string.ago_now)
                : age < 3600 ? getString(R.string.ago_min, (int) (age / 60))
                : getString(R.string.ago_hour, (int) (age / 3600));
        tvBenchResult.setText(getString(R.string.channel_line,
                Units.speed(this, down), Units.speed(this, up), when));
    }

    private void show(int i, String text, int color) {
        if (twoPane) {
            addResult(text);
            return;
        }
        results[i].setText(text);
        results[i].setTextColor(color);
    }

    /** Appends one line to the results pane (two-pane layouts only). */
    private void addResult(String line) {
        if (tvResults == null) {
            return;
        }
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date());
        String prev = tvResults.getText().toString();
        if (prev.equals(getString(R.string.diag_no_results))) {
            prev = "";
        }
        String all = prev + stamp + "  " + line + "\n";
        String[] lines = all.split("\n");
        if (lines.length > 60) {
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 60; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            all = sb.toString();
        }
        tvResults.setText(all);
        View parent = (View) tvResults.getParent();
        if (parent instanceof ScrollView) {
            final ScrollView sv = (ScrollView) parent;
            sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        }
    }

    @Override
    protected void onPause() {
        for (int i = 0; i < 3; i++) {
            AppPrefs.setDiagHost(this, i, hosts[i] == null ? ""
                    : hosts[i].getText().toString());
            AppPrefs.setDiagPort(this, i, ports[i] == null ? ""
                    : ports[i].getText().toString());
        }
        if (etBenchTarget != null) {
            AppPrefs.setBenchTarget(this, etBenchTarget.getText().toString());
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean isPortrait() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
    }

    private boolean isTablet() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private boolean isTelevision() {
        android.app.UiModeManager umm =
                (android.app.UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null && umm.getCurrentModeType()
                == Configuration.UI_MODE_TYPE_TELEVISION;
    }
}