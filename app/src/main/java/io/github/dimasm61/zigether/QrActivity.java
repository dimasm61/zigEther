package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The QR screen: starts the one-shot configuration server, shows the random
 * URL both as a QR code and as text, counts the session down and shuts the
 * server down when the phone presses "Завершить" (or when the 5 minutes run
 * out). Closing the screen also closes the session - there is no way to leave
 * the page listening in the background.
 */
public class QrActivity extends Activity {

    private static final String TAG = "QrActivity";

    private ConfigServer server;
    private ImageView qrView;
    private TextView tvUrl, tvLeft, tvHint, tvTitle;
    private Button btnAgain, btnClose;
    /** T3: explicit opt-in for sending the hub password over plain HTTP. */
    private android.widget.CheckBox cbSecrets;
    private boolean settingSecrets;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean ended;
    private boolean portrait;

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
        seenLangVersion = ConfigServer.langVersion();
        setContentView(R.layout.activity_qr);
        // the QR has to stay readable while the user fiddles with the phone
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Insets.apply(this, findViewById(R.id.qr_root), null, null);
        qrView = (ImageView) findViewById(R.id.iv_qr);
        tvUrl = (TextView) findViewById(R.id.tv_qr_url);
        tvLeft = (TextView) findViewById(R.id.tv_qr_left);
        tvHint = (TextView) findViewById(R.id.tv_qr_hint);
        tvTitle = (TextView) findViewById(R.id.tv_qr_title);
        btnAgain = (Button) findViewById(R.id.btn_qr_again);
        btnClose = (Button) findViewById(R.id.btn_qr_close);

        stackForPortrait();
        addSecretsToggle();
        btnAgain.setOnClickListener(v -> startSession());
        btnClose.setOnClickListener(v -> finish());
        ConfigServer live = ConfigServer.current();
        if (live != null && live.remainingSec() > 0) {
            settingSecrets = true;
            cbSecrets.setChecked(live.allowsSecrets());
            settingSecrets = false;
            // Recreated (the phone switched the language): keep the very session
            // the phone already has open - a new one would change the port and
            // the token, and the page would 404 on the next tap.
            LogSink.i(TAG, "keeping the live session after recreate");
            server = live;
            ended = false;
            showSession();
        } else {
            startSession();
        }
        handler.post(tick);
    }

    private void startSession() {
        stopSession();
        ended = false;
        btnAgain.setVisibility(View.GONE);
        tvTitle.setText(R.string.qr_title);
        tvUrl.setText("");
        qrView.setImageDrawable(null);
        qrView.setVisibility(View.INVISIBLE);
        try {
            server = ConfigServer.start(this, this::onSessionEnded,
                    cbSecrets != null && cbSecrets.isChecked());
        } catch (Exception e) {
            LogSink.e(TAG, "cannot start the configuration server", e);
            server = null;
            dialog(getString(R.string.qr_error_start, String.valueOf(e.getMessage())));
            return;
        }
        showSession();
    }

    /** Paints the URL and the QR for the session in {@link #server}. */
    private void showSession() {
        if (server == null) {
            return;
        }
        String url = server.url();
        if (url == null) {
            stopSession();
            dialog(getString(R.string.qr_error_no_ip));
            return;
        }
        tvTitle.setText(R.string.qr_title);
        btnAgain.setVisibility(View.GONE);
        tvUrl.setText(url);
        // a fixed 340dp square is taller than a phone screen: size it to what
        // is actually available, the TV gets a much bigger symbol this way
        int px = qrSidePx();
        ViewGroup.LayoutParams lp = qrView.getLayoutParams();
        lp.width = px;
        lp.height = px;
        qrView.setLayoutParams(lp);
        qrView.setImageBitmap(Qr.render(url, px));
        qrView.setVisibility(View.VISIBLE);
        // T2: the URL *is* the secret - the token in its path authorises every
        // write. Diagnostics may name the session and the port, never the path.
        LogSink.i(TAG, "session " + server.shortId() + " listening on port " + server.port()
                + ", " + server.remainingSec() + " s left");
        render();
    }

    /**
     * T3: the password and a client certificate normally stay on the device.
     * This switch exists for the one case the QR screen is for - configuring
     * the TV without typing on a remote - and it says out loud what it costs:
     * the value travels over plain HTTP inside the local network. Changing it
     * starts a new session (new port, new token), never mutates a live one.
     */
    private void addSecretsToggle() {
        // qr_text is the ScrollView, its single child is the column - a direct
        // cast to LinearLayout crashed the screen on the first run.
        View shell = findViewById(R.id.qr_text);
        if (!(shell instanceof ViewGroup) || tvHint == null) {
            return;
        }
        ViewGroup scroll = (ViewGroup) shell;
        if (scroll.getChildCount() == 0 || !(scroll.getChildAt(0) instanceof ViewGroup)) {
            return;
        }
        ViewGroup col = (ViewGroup) scroll.getChildAt(0);
        cbSecrets = new android.widget.CheckBox(this);
        cbSecrets.setText(R.string.qr_allow_secrets);
        cbSecrets.setTextSize(11);
        cbSecrets.setTextColor(pc(R.attr.pal_text_dim));
        cbSecrets.setChecked(false);
        cbSecrets.setOnCheckedChangeListener((b, on) -> {
            if (settingSecrets) {
                return;
            }
            LogSink.i(TAG, "secrets over HTTP " + (on ? "allowed" : "refused")
                    + " for the next session");
            startSession();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        int idx = col.indexOfChild(tvHint);
        if (idx >= 0) {
            col.addView(cbSecrets, idx + 1, lp);
        } else {
            col.addView(cbSecrets, lp);
        }
    }

    private void onSessionEnded(String reason) {
        LogSink.i(TAG, "session ended: " + reason);
        ended = true;
        boolean timeout = "timeout".equals(reason);
        if (timeout) {
            tvLeft.setText("");
            tvTitle.setText(R.string.qr_expired);
            tvHint.setText(R.string.qr_expired_hint);
            qrView.setVisibility(View.INVISIBLE);
            tvUrl.setText("");
            btnAgain.setVisibility(View.VISIBLE);
            btnAgain.requestFocus();
        } else {
            // finished from the phone: nothing more to do here
            toast(getString(R.string.qr_done_toast));
            finish();
        }
    }

    private void stopSession() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    private int seenLangVersion;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing()) {
                if (ConfigServer.langVersion() != seenLangVersion) {
                    // the phone switched the language while this sheet is up:
                    // rebuild so the caption and the hint match the form behind
                    seenLangVersion = ConfigServer.langVersion();
                    recreate();
                    return;
                }
                render();
                handler.postDelayed(this, 1000);
            }
        }
    };

    private void render() {
        if (ended) {
            return;
        }
        ConfigServer s = server;
        if (s == null || !s.isRunning()) {
            tvLeft.setText("");
            return;
        }
        int left = s.remainingSec();
        int min = left / 60;
        int sec = left % 60;
        tvLeft.setText(getString(R.string.qr_left, min, sec));
        tvLeft.setTextColor(left < 60 ? pc(R.attr.pal_err) : pc(R.attr.pal_accent));
        btnClose.setText(R.string.action_close);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        // A recreate (the phone switched the language) must not kill the session:
        // the phone already has that port and token open. Only a real exit stops
        // the listener, and then the new instance never sees a live server.
        if (isFinishing() || !isChangingConfigurations()) {
            stopSession();
        }
        super.onDestroy();
    }

    /**
     * A phone held upright has no room for a side-by-side layout: the QR gets
     * the full width on top and the text scrolls under it. Landscape (TV, or a
     * phone on its side) keeps the two-column version from the XML.
     */
    private void stackForPortrait() {
        if (getResources().getConfiguration().orientation
                != Configuration.ORIENTATION_PORTRAIT) {
            return;
        }
        LinearLayout root = (LinearLayout) findViewById(R.id.qr_root);
        View text = findViewById(R.id.qr_text);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) text.getLayoutParams();
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.weight = 0;
        lp.leftMargin = 0;
        lp.topMargin = dp(12);
        text.setLayoutParams(lp);
        portrait = true;
    }

    /** Largest square that fits: half the width next to the text, or most of it. */
    private int qrSidePx() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (portrait) {
            int side = Math.min((int) (dm.widthPixels * 0.78f),
                    (int) (dm.heightPixels * 0.45f));
            return Math.max(side, dp(140));
        }
        int pad = dp(18) * 2 + dp(12);
        int byWidth = (int) (dm.widthPixels * 0.46f);
        int byHeight = dm.heightPixels - pad;
        int side = Math.min(byWidth, byHeight);
        return Math.max(side, dp(140));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void dialog(String msg) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }
}