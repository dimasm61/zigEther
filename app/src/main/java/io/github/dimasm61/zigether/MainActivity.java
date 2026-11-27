package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_VPN = 1;
    private static final int REQ_CERT = 2;
    private static final int REQ_KEY = 3;
    private static final int REQ_NOTIFY = 4;
    private static final String TAG = "MainActivity";

    // FieldMode: NUM = NumPad, TEXT/HOST = TextPad (DNS-имена!)

    private EditText etName, etServer, etPort, etUser, etPass, etHub, etMaxConn, etMtu, etDns;
    private EditText etStaticIp, etStaticMask, etStaticGw;
    private RadioGroup rgIpMode;
    private RadioButton rbDhcp, rbStatic;
    private CheckBox cbHalf, cbCompress, cbDisableUdp, cbReconnect, cbAutoconnect, cbSplit;
    private EditText etSplitNet;
    private TextView tvSplitHint;
    /** Set once the platform note moved the split switch to "on, locked". */
    private boolean platformNoteShown;
    private TextView tvStatus, tvDetail, tvTraffic, tvSession, tvVersion;
    private Button btnConnect, btnDisconnect;
    private Spinner spAuth;
    private TextView tvAuthHint, tvCert, tvKey, tvEvents;
    private View rowCert, containerTunnel, panelEvents, containerForm;

    /** true on Android TV: landscape, D-pad, our own on-screen pads. */
    private boolean tv;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean focusAssigned;
    /** {@link ConfigServer#revision()} the form was built from. */
    private int seenRevision;
    /** {@link ConfigServer#langVersion()} this activity was built with. */
    private int seenLangVersion;

    /** Every getString() in this activity resolves to the chosen language. */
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
        // Debug builds only: a bench run can prove the crash trail end to end
        //   adb shell am start -n <pkg>/.MainActivity --ez crash_test true
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("crash_test", false)) {
            throw new RuntimeException("crash drill: deliberate uncaught exception (debug build)");
        }
        tv = isTelevision();
        boolean tablet = !tv
                && getResources().getConfiguration().smallestScreenWidthDp >= 600;
        setContentView(tv ? R.layout.activity_main_tv
                : tablet ? R.layout.activity_main_tablet : R.layout.activity_main_phone);
        if (!tv) {
            // the soft keyboard must shrink the scroll view, not cover the field
            getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        // The link test listens on a fixed port, so it is opt-in: the checkbox
        // lives on the diagnostics screen (Profile.benchServer).
        if (Profile.load(this).benchServer) {
            SpeedTest.ensureServer(getApplicationContext());
        }

        etName = (EditText) findViewById(R.id.et_name);
        etServer = (EditText) findViewById(R.id.et_server);
        etPort = (EditText) findViewById(R.id.et_port);
        etUser = (EditText) findViewById(R.id.et_user);
        etPass = (EditText) findViewById(R.id.et_pass);
        etHub = (EditText) findViewById(R.id.et_hub);
        etMaxConn = (EditText) findViewById(R.id.et_maxconn);
        etMtu = (EditText) findViewById(R.id.et_mtu);
        etDns = (EditText) findViewById(R.id.et_dns);
        etStaticIp = (EditText) findViewById(R.id.et_static_ip);
        etStaticMask = (EditText) findViewById(R.id.et_static_mask);
        etStaticGw = (EditText) findViewById(R.id.et_static_gw);
        rgIpMode = (RadioGroup) findViewById(R.id.rg_ipmode);
        rbDhcp = (RadioButton) findViewById(R.id.rb_dhcp);
        rbStatic = (RadioButton) findViewById(R.id.rb_static);
        cbHalf = (CheckBox) findViewById(R.id.cb_half);
        cbCompress = (CheckBox) findViewById(R.id.cb_compress);
        cbDisableUdp = (CheckBox) findViewById(R.id.cb_noudp);
        cbReconnect = (CheckBox) findViewById(R.id.cb_reconnect);
        cbAutoconnect = (CheckBox) findViewById(R.id.cb_autoconnect);
        cbSplit = (CheckBox) findViewById(R.id.cb_split);
        tvSplitHint = (TextView) findViewById(R.id.tv_split_hint);
        etSplitNet = (EditText) findViewById(R.id.et_splitnet);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        tvDetail = (TextView) findViewById(R.id.tv_detail);
        tvTraffic = (TextView) findViewById(R.id.tv_traffic);
        tvSession = (TextView) findViewById(R.id.tv_session);
        tvVersion = (TextView) findViewById(R.id.tv_version);
        btnConnect = (Button) findViewById(R.id.btn_connect);
        btnDisconnect = (Button) findViewById(R.id.btn_disconnect);
        spAuth = (Spinner) findViewById(R.id.sp_auth);
        tvAuthHint = (TextView) findViewById(R.id.tv_auth_hint);
        tvCert = (TextView) findViewById(R.id.tv_cert);
        tvKey = (TextView) findViewById(R.id.tv_key);
        tvEvents = (TextView) findViewById(R.id.tv_events);
        rowCert = findViewById(R.id.row_cert);
        containerTunnel = findViewById(R.id.container_tunnel);
        panelEvents = findViewById(R.id.panel_events);
        containerForm = findViewById(R.id.container_form);
        setupAuthUi();
        findViewById(R.id.btn_tunnel).setOnClickListener(v -> toggleTunnel());
        findViewById(R.id.btn_pick_cert).setOnClickListener(v -> pickPem(true));
        findViewById(R.id.btn_pick_key).setOnClickListener(v -> pickPem(false));
        applyPaneLayout();

        etPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        if (tv) {
            // TV: numbers -> NumPad, text/hostnames -> TextPad. The system IME is
            // never summoned there (it covers the screen or does not open at all).
            FieldMode.bind(etPort, getString(R.string.pad_title_port), FieldMode.NUM, 5);
            FieldMode.bind(etMaxConn, getString(R.string.pad_title_tcp), FieldMode.NUM, 2);
            FieldMode.bind(etMtu, "MTU", FieldMode.NUM, 4);
            FieldMode.bind(etStaticIp, getString(R.string.pad_title_static_ip), FieldMode.IP, 15);
            FieldMode.bind(etStaticMask, getString(R.string.pad_title_mask), FieldMode.IP, 15);
            FieldMode.bind(etStaticGw, getString(R.string.pad_title_gateway), FieldMode.IP, 15);
            FieldMode.bind(etDns, getString(R.string.pad_title_dns), FieldMode.HOST, 60);
            FieldMode.bind(etSplitNet, getString(R.string.pad_title_splitnet), FieldMode.CIDR, 18);
            bindText(etServer, getString(R.string.pad_title_server), false, 120);
            bindText(etUser, getString(R.string.pad_title_login), false, 60);
            bindText(etPass, getString(R.string.pad_title_password), true, 60);
            bindText(etHub, getString(R.string.pad_title_hub), false, 60);
            bindText(etName, getString(R.string.pad_title_profile), false, 60);
        } else {
            // phone / tablet: the system keyboard is the right tool here
            bindTouchFields();
            // ...but the first EditText must not grab focus on launch, otherwise
            // the IME covers half the form before the user touched anything
            View root = findViewById(android.R.id.content);
            root.setFocusableInTouchMode(true);
            root.requestFocus();
        }

        loadForm(Profile.load(this));
        seenRevision = ConfigServer.revision();
        seenLangVersion = ConfigServer.langVersion();

        // Automation / shortcut hook: `am start -n <pkg>/.MainActivity --ez qr true`
        // opens the "set up from the phone" session directly. The QR screen
        // itself stays unexported - only this already-exported activity can.
        maybeOpenQr(getIntent());

        rgIpMode.setOnCheckedChangeListener((group, checkedId) -> applyIpModeUi());
        applyIpModeUi();
        cbHalf.setOnCheckedChangeListener((v, checked) -> {
            if (checked && parseInt(text(etMaxConn, "1"), 1, 1, 32) < 2) {
                // half connection puts TX and RX on separate TCP connections; with a
                // single one the data path is dead (tunnel up, nothing flows)
                etMaxConn.setText("2");
            }
        });
        cbSplit.setOnCheckedChangeListener((v, checked) -> applySplitUi());
        applySplitUi();

        btnConnect.setOnClickListener(v -> requestConnect());
        btnDisconnect.setOnClickListener(v -> {
            saveForm();
            startService(new Intent(this, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_DISCONNECT));
            handler.postDelayed(this::renderStatus, 300);
        });
        findViewById(R.id.btn_save).setOnClickListener(v -> {
            saveForm();
            toast(getString(R.string.toast_saved));
        });
        btnMcp = (Button) findViewById(R.id.btn_mcp);
        if (btnMcp != null) {
            btnMcp.setOnClickListener(v -> showMcp());
        }
        // The listener is opt-in: no port is opened unless the user asked for it
        // in the settings, or an activation window needs it.
        if (McpServer.atStart(this)) {
            try {
                McpServer.start(this);
            } catch (java.io.IOException e) {
                LogSink.e(TAG, "MCP listener failed", e);
            }
        }
        findViewById(R.id.btn_log).setOnClickListener(v -> showLog());
        android.widget.ImageButton btnTheme =
                (android.widget.ImageButton) findViewById(R.id.btn_theme);
        // the icon shows the mode the button switches TO
        btnTheme.setImageResource(ThemePref.isDark(this)
                ? R.drawable.ic_sun : R.drawable.ic_moon);
        btnTheme.setOnClickListener(v -> {
            ThemePref.toggle(this);
            recreate();
        });
        findViewById(R.id.btn_settings).setOnClickListener(v -> showSettings());
        // QR / "set up from the phone" is a TV-only affordance: with a remote there is no
        // keyboard, on a phone or tablet the system keyboard is the right tool and the tile
        // only adds a button that can be hit by accident. The layouts no longer carry it
        // outside the TV one; this guard covers a layout that does.
        View qrButton = findViewById(R.id.btn_qr);
        if (qrButton != null) {
            if (tv) {
                qrButton.setOnClickListener(v -> startActivity(new Intent(this, QrActivity.class)));
            } else {
                qrButton.setVisibility(View.GONE);
            }
        }

        final String kind = tv ? getString(R.string.kind_tv)
                : getString(getResources().getConfiguration().smallestScreenWidthDp >= 600
                        ? R.string.kind_tablet : R.string.kind_phone);
        try {
            tvVersion.setText("libsoftether " + SeNative.version()
                    + " · zigEther · "
                    // Process.is64Bit() is API 23; everything else here is 32-bit
                    + ((Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit())
                            ? "arm64-v8a" : "armeabi-v7a")
                    + " · " + kind);
        } catch (Throwable t) {
            LogSink.e(TAG, "native load failed", t);
            tvVersion.setText(getString(R.string.version_native_missing, String.valueOf(t)));
        }

        // Android 13+: ask once at start-up, never in the middle of the connect
        // flow. Two system dialogs back to back race here: the notification
        // request dismisses the VPN consent dialog and the user gets
        // "VPN permission was not granted" on a fresh install.
        if (needsNotificationPermission()) {
            requestNotificationPermission();
        }

        // "autoconnect if it was connected when the device was switched off".
        // Only when there is no live session: opening the form (or tapping the
        // notification) must never start a second client on top of a working
        // tunnel - that used to churn Connected -> Connecting -> Connected and
        // occasionally broke the tunnel.
        Profile p = Profile.load(this);
        if (SeVpnService.busy()) {
            LogSink.i(TAG, "session already " + SeVpnService.stateName(SeVpnService.sState)
                    + ", autoconnect skipped");
        } else if (p.wasConnected && p.autoconnect && VpnService.prepare(this) == null) {
            LogSink.i(TAG, "autoconnect on app start");
            startService(new Intent(this, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_CONNECT));
        }

        handleAutoTest(getIntent());
        handler.post(pollTask);
    }


    /**
     * Headless link test for scripted runs:
     * {@code adb shell am start -n <pkg>/.MainActivity --es autotest 10.10.8.102}
     * Waits for the tunnel and logs one AUTOTEST line with the numbers.
     */
    private void handleAutoTest(Intent intent) {
        final String host = intent == null ? null : intent.getStringExtra("autotest");
        if (host == null || host.trim().isEmpty()) {
            return;
        }
        LogSink.i(TAG, "autotest requested for " + host);
        new Thread(() -> {
            for (int i = 0; i < 120 && SeVpnService.sState != SeVpnService.STATE_CONNECTED; i++) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                }
            }
            if (SeVpnService.sState != SeVpnService.STATE_CONNECTED) {
                LogSink.i(TAG, "AUTOTEST " + host + " skip: no tunnel");
                return;
            }
            SpeedTest.Result r = SpeedTest.run(host.trim());
            LogSink.i(TAG, "AUTOTEST " + host + " " + r.logLine());
        }, "autotest").start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutoTest(intent);
        maybeOpenQr(intent);
    }

    /**
     * A remote has no pointer: without an initial focus the first D-pad press
     * does nothing at all. The window is not focused yet in onCreate(), so the
     * focus has to be set from here.
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!tv || !hasFocus || focusAssigned) {
            return;
        }
        focusAssigned = true;
        Profile p = Profile.load(this);
        View first = (p.server == null || p.server.trim().isEmpty()) ? etServer : btnConnect;
        first.requestFocus();
    }

    /** See the call in {@link #onCreate}: {@code --ez qr true} opens the session. */
    private void maybeOpenQr(Intent intent) {
        if (intent == null) {
            return;
        }
        // QR/ConfigServer is a TV-only affordance (the remote has no keyboard).
        // Phones and tablets ignore the hook even when adb fires it.
        if (tv && intent.getBooleanExtra("qr", false)) {
            intent.removeExtra("qr");
            startActivity(new Intent(this, QrActivity.class));
        }
        if (intent.getBooleanExtra("diag", false)) {
            intent.removeExtra("diag");
            startActivity(new Intent(this, DiagnosticsActivity.class));
        }
    }

    // ---------------------------------------------------------------- auth ui

    /** Spinner position -> Profile.authMode. Radius/NT is password auth. */
    private static final int[] AUTH_MODES = {
            Profile.AUTH_ANONYMOUS, Profile.AUTH_PASSWORD, Profile.AUTH_CERT};

    private static int authIndex(int mode) {
        for (int i = 0; i < AUTH_MODES.length; i++) {
            if (AUTH_MODES[i] == mode) {
                return i;
            }
        }
        return 1;
    }

    private void setupAuthUi() {
        String[] labels = {
                getString(R.string.auth_anonymous),
                getString(R.string.auth_standard),
                getString(R.string.auth_cert)};
        ArrayAdapter<String> ad = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spAuth.setAdapter(ad);
        spAuth.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                applyAuthUi();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    /** The three modes show different fields: that is the whole point of the list. */
    private void applyAuthUi() {
        int mode = AUTH_MODES[Math.max(0, spAuth.getSelectedItemPosition())];
        boolean anon = mode == Profile.AUTH_ANONYMOUS;
        boolean cert = mode == Profile.AUTH_CERT;
        rowCert.setVisibility(cert ? View.VISIBLE : View.GONE);
        etPass.setEnabled(!anon && !cert);
        etPass.setAlpha(anon || cert ? 0.45f : 1f);
        tvAuthHint.setText(anon ? R.string.auth_hint_anonymous
                : cert ? R.string.auth_hint_cert : R.string.auth_hint_standard);
        etUser.setHint(anon ? R.string.hint_login_anon : R.string.hint_login);
    }

    private void showCertNames(Profile p) {
        tvCert.setText(p.certPath == null || p.certPath.isEmpty()
                ? getString(R.string.cert_none) : new java.io.File(p.certPath).getName());
        tvKey.setText(p.keyPath == null || p.keyPath.isEmpty()
                ? getString(R.string.cert_none) : new java.io.File(p.keyPath).getName());
    }

    /** Certificate / key picker: copies the chosen PEM into filesDir/certs. */
    private void pickPem(final boolean isCert) {
        // ACTION_OPEN_DOCUMENT only exists from API 19: on 4.2 the picker
        // would throw ActivityNotFoundException and the user could never
        // choose a client certificate.
        Intent i = new Intent(Build.VERSION.SDK_INT >= 19
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, isCert ? REQ_CERT : REQ_KEY);
        } catch (Throwable t) {
            dialog(getString(R.string.cert_pick_failed));
        }
    }

    private void onPemPicked(int requestCode, Intent data) {
        if (data == null || data.getData() == null) {
            return;
        }
        boolean isCert = requestCode == REQ_CERT;
        String name = isCert ? "client-cert.pem" : "client-key.pem";
        java.io.File dir = new java.io.File(getFilesDir(), "certs");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            dialog(getString(R.string.cert_pick_failed));
            return;
        }
        java.io.File out = new java.io.File(dir, name);
        try (java.io.InputStream in = getContentResolver().openInputStream(data.getData());
             java.io.OutputStream os = new java.io.FileOutputStream(out)) {
            if (in == null) {
                throw new java.io.IOException("no stream");
            }
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        } catch (Exception e) {
            LogSink.e(TAG, "cert import failed", e);
            dialog(getString(R.string.cert_pick_failed));
            return;
        }
        Profile p = Profile.load(this);
        if (isCert) {
            p.certPath = out.getAbsolutePath();
        } else {
            p.keyPath = out.getAbsolutePath();
        }
        p.save(this);
        showCertNames(p);
        toast(getString(R.string.toast_saved));
    }

    private void toggleTunnel() {
        boolean show = containerTunnel.getVisibility() != View.VISIBLE;
        containerTunnel.setVisibility(show ? View.VISIBLE : View.GONE);
        final View btn = findViewById(R.id.btn_tunnel);
        if (btn instanceof Button) {
            // explicit state: the label alone was too easy to miss, especially
            // when the revealed panel sits below the fold
            ((Button) btn).setText((show ? getString(R.string.btn_tunnel_hide)
                    : getString(R.string.btn_tunnel)) + (show ? " \u25B4" : " \u25BE"));
        }
        if (show) {
            // The panel opens *below* the button: without moving the screen the
            // tap looks like it did nothing (seen on a phone, 2026-11-25).
            final View panel = containerTunnel;
            panel.post(() -> {
                View scroller = panel;
                while (scroller.getParent() instanceof View
                        && !(scroller.getParent() instanceof android.widget.ScrollView)) {
                    scroller = (View) scroller.getParent();
                }
                if (scroller.getParent() instanceof android.widget.ScrollView) {
                    ((android.widget.ScrollView) scroller.getParent())
                            .smoothScrollTo(0, btn.getTop());
                }
            });
        }
    }

    /**
     * Tablet landscape has room for the event pane on the left and keeps the
     * form at a comfortable width on the right; portrait uses the whole width.
     */
    private void applyPaneLayout() {
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean tablet = getResources().getConfiguration().smallestScreenWidthDp >= 600;
        if (panelEvents != null) {
            panelEvents.setVisibility(tablet && land ? View.VISIBLE : View.GONE);
        }
        if (containerForm == null) {
            return;   // phone / TV layouts have a single pane
        }
        int width = getResources().getDisplayMetrics().widthPixels;
        android.view.ViewGroup.LayoutParams lp = containerForm.getLayoutParams();
        if (tablet && land) {
            lp.width = Math.min((int) (width * 0.62f), dp(760));
        } else {
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
        }
        containerForm.setLayoutParams(lp);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /**
     * The activity declares configChanges for orientation, so rotation does not
     * recreate it: the two-pane decision has to be redone by hand.
     */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        applyPaneLayout();
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncFromProfile();
    }

    /**
     * The phone page (and the diagnostics screen) writes the same prefs, so the
     * form on the TV is refreshed when something changed behind its back. A
     * language switch has to rebuild the activity: every label is a resource.
     */
    private void syncFromProfile() {
        if (ConfigServer.langVersion() != seenLangVersion) {
            seenLangVersion = ConfigServer.langVersion();
            LogSink.i(TAG, "language changed from the web page, rebuilding");
            recreate();
            return;
        }
        int rev = ConfigServer.revision();
        if (rev != seenRevision) {
            seenRevision = rev;
            loadForm(Profile.load(this));
            applyIpModeUi();
            applySplitUi();
            toast(getString(R.string.toast_updated));
            LogSink.i(TAG, "form reloaded after a web change, revision " + rev);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollTask);
        super.onDestroy();
    }

    /** MCP entry point in the header: label carries the window countdown. */
    private Button btnMcp;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            renderStatus();
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * Numeric/IP field wired to {@link FieldMode}: no system IME, the remote's
     * OK opens our own pad; digits from a numeric remote type directly.
     */
    private void bindPad(final EditText et, final String title, final int mode, final int maxLen) {
        FieldMode.bind(et, title, FieldMode.NUM, maxLen);
    }

    /**
     * Text field (server, login, password, hub, profile name): OK opens our
     * own {@link TextPad} - the TV IME does not open from the remote. The
     * field itself stays non-editable; everything goes through the pad.
     */
    private void bindText(final EditText et, final String title,
                          final boolean password, final int maxLen) {
        et.setInputType(InputType.TYPE_NULL);
        // hardware-keyboard input only; TYPE_NULL keeps the system IME hidden
        et.setKeyListener(new android.text.method.QwertyKeyListener(
                android.text.method.TextKeyListener.Capitalize.NONE, false));
        et.setCursorVisible(false);
        et.setFocusable(true);
        // touch mode (a stray tap on the pad) must not freeze D-pad focus
        et.setFocusableInTouchMode(true);
        et.setClickable(true);
        et.setLongClickable(false);
        final Runnable open = () -> TextPad.show(this, title,
                et.getText().toString(), password, value -> et.setText(value));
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
            // adb "input keyevent 67" (and hardware keyboards): the qwerty
            // listener alone does not see DEL from the shell - delete here.
            if (keyCode == KeyEvent.KEYCODE_DEL) {
                android.text.Editable ed = et.getEditableText();
                int pos = et.getSelectionEnd();
                if (ed != null && pos > 0) {
                    ed.delete(pos - 1, pos);
                    et.setSelection(pos - 1);
                }
                return true;
            }
            return false;
        });
    }

    private void openPad(final EditText et, String title, int mode, int maxLen) {
        NumPad.show(this, title, et.getText().toString(), mode, maxLen,
                value -> et.setText(value));
    }

    // ------------------------------------------------------------------ ui

    private void renderStatus() {
        int st = SeVpnService.sState;
        String label;
        int color;
        switch (st) {
            case SeVpnService.STATE_CONNECTED:
                label = getString(R.string.status_connected);
                color = pc(R.attr.pal_ok);
                break;
            case SeVpnService.STATE_CONNECTING:
                label = getString(R.string.status_connecting);
                color = pc(R.attr.pal_warn);
                break;
            case SeVpnService.STATE_ERROR:
                label = getString(R.string.status_error);
                color = pc(R.attr.pal_err);
                break;
            case SeVpnService.STATE_DISCONNECTING:
                label = getString(R.string.status_disconnecting);
                color = pc(R.attr.pal_warn);
                break;
            default:
                label = getString(R.string.status_disconnected);
                color = pc(R.attr.pal_text_disabled);
                break;
        }
        tvStatus.setText(label);
        tvStatus.setTextColor(color);
        if (!platformNoteShown && PlatformNotes.forcesFullTunnel(this)) {
            platformNoteShown = true;
            applySplitUi();
        }
        if (st == SeVpnService.STATE_CONNECTED) {
            // Volume since connect in КиБ/МиБ; the live throughput in Мбит/с goes on
            // the detail line - mixing them in one "50.2 MB" was the bug
            long rxSpeed = SeVpnService.sRxSpeed;
            long txSpeed = SeVpnService.sTxSpeed;
            // Three different numbers, three different labels:
            //   tvDetail  - state as reported by the service
            //   tvTraffic - throughput right now (bit/s, resets to 0 when idle)
            //   tvSession - accumulated traffic of this session
            tvDetail.setText(SeVpnService.sDetail);
            if (rxSpeed < 1000 && txSpeed < 1000) {
                tvTraffic.setText("");
            } else {
                tvTraffic.setText("↓ " + Units.speed(this, rxSpeed)
                        + "   ↑ " + Units.speed(this, txSpeed));
            }
            tvSession.setText(getString(R.string.session_line,
                    Units.bytes(this, SeVpnService.sRx),
                    Units.bytes(this, SeVpnService.sTx)));
            if (panelEvents != null && panelEvents.getVisibility() == View.VISIBLE
                    && tvEvents != null) {
                tvEvents.setText(LogSink.read(60));
            }
        } else {
            tvDetail.setText(SeVpnService.sDetail);
            tvTraffic.setText("");
            if (tvSession != null) {
                tvSession.setText("");
            }
        }
        boolean busy = st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_DISCONNECTING;
        btnConnect.setEnabled(!busy && st != SeVpnService.STATE_CONNECTED);
        btnDisconnect.setEnabled(st == SeVpnService.STATE_CONNECTED || busy);
        // a disabled view loses focus: without this the remote "presses" nothing
        if (!btnConnect.isEnabled() && btnConnect.isFocused()) {
            btnDisconnect.requestFocus();
        } else if (!btnDisconnect.isEnabled() && btnDisconnect.isFocused()) {
            btnConnect.requestFocus();
        }
        renderMcpButton();
    }

    /** Header label: "MCP" / "MCP 4:37" plus a dot once an agent called a tool. */
    private void renderMcpButton() {
        if (btnMcp == null) {
            return;
        }
        int left = McpServer.windowLeftSec();
        boolean up = McpServer.current() != null;
        boolean agent = McpServer.agentLastCallAt() > 0;
        String label = getString(R.string.mcp_short);
        if (left > 0) {
            label += " " + (left / 60) + ":" + String.format(java.util.Locale.US, "%02d", left % 60);
        }
        if (agent) {
            label += " \u2022";
        }
        btnMcp.setText(label);
        btnMcp.setTextColor(left > 0 ? pc(R.attr.pal_accent_soft) : up ? pc(R.attr.pal_text_dim) : pc(R.attr.pal_text_faint));
    }

    private static String mmss(int sec) {
        return (sec / 60) + ":" + String.format(java.util.Locale.US, "%02d", sec % 60);
    }

    /**
     * MCP dialog: state, endpoint, key, the start-up checkbox and the two
     * activation windows. Landing here is the only way to open execution.
     */
    private void showMcp() {
        final float dp = getResources().getDisplayMetrics().density;
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (18 * dp), (int) (8 * dp), (int) (18 * dp), 0);

        final TextView status = new TextView(this);
        status.setTextSize(13);
        status.setTypeface(android.graphics.Typeface.MONOSPACE);
        status.setTextColor(pc(R.attr.pal_text_alt));
        status.setTextIsSelectable(true);   // the key can be copied
        box.addView(status);

        final CheckBox cb = new CheckBox(this);
        cb.setText(R.string.mcp_start_checkbox);
        cb.setTextColor(pc(R.attr.pal_text));
        cb.setChecked(McpServer.atStart(this));
        cb.setOnCheckedChangeListener((v, on) -> {
            McpServer.applyAtStart(this, on);
            updateMcpStatus(status);
        });
        box.addView(cb);

        Button stop = new Button(this);
        stop.setText(R.string.mcp_stop);
        stop.setOnClickListener(v -> {
            McpServer.closeWindow("user");
            updateMcpStatus(status);
            renderMcpButton();
        });
        box.addView(stop);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.mcp_title)
                .setView(box)
                .setPositiveButton(R.string.mcp_activate_5, (d, w) -> {
                    McpServer.openWindow(this, McpServer.MINUTES_5);
                    updateMcpStatus(status);
                    renderMcpButton();
                })
                .setNeutralButton(R.string.mcp_activate_10, (d, w) -> {
                    McpServer.openWindow(this, McpServer.MINUTES_10);
                    updateMcpStatus(status);
                    renderMcpButton();
                })
                .setNegativeButton(R.string.action_close, null)
                .create();
        dlg.show();
        updateMcpStatus(status);
        // live countdown while the dialog is on screen
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dlg.isShowing()) {
                    return;
                }
                updateMcpStatus(status);
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(tick, 1000);
    }

    private void updateMcpStatus(TextView tv) {
        StringBuilder sb = new StringBuilder();
        int left = McpServer.windowLeftSec();
        boolean up = McpServer.current() != null;
        if (!up) {
            sb.append(getString(R.string.mcp_state_off));
        } else if (left <= 0) {
            sb.append(getString(R.string.mcp_state_meta));
        } else {
            sb.append(getString(R.string.mcp_state_active, mmss(left)));
        }
        sb.append('\n');
        if (up) {
            String ip = ConfigServer.localIpv4();
            int port = McpServer.port();
            sb.append(getString(R.string.mcp_url_line,
                    ip == null ? "http://<ip>:" + port + "/mcp"
                            : "http://" + ip + ":" + port + "/mcp")).append('\n');
            String key = McpServer.sessionKey();
            if (!key.isEmpty()) {
                sb.append(getString(R.string.mcp_key_line, key)).append('\n');
            }
        }
        long at = McpServer.agentLastCallAt();
        if (at > 0) {
            sb.append(getString(R.string.mcp_agent_seen,
                    android.text.format.DateFormat.format("HH:mm:ss", at),
                    McpServer.agentLastTool(),
                    McpServer.agentLastFrom()));
        } else {
            sb.append(getString(R.string.mcp_agent_none));
        }
        sb.append('\n').append(getString(R.string.mcp_hint));
        tv.setText(sb.toString());
    }

    private void applySplitUi() {
        boolean split = cbSplit.isChecked();
        // Some ROMs put a default route into the tun no matter what we ask for:
        // then the switch is a lie, so it is locked on and explained.
        boolean forced = PlatformNotes.forcesFullTunnel(this);
        if (forced && !split) {
            cbSplit.setChecked(true);      // re-enters through the listener
            return;
        }
        cbSplit.setEnabled(!forced);
        cbSplit.setAlpha(forced ? 0.5f : 1f);
        etSplitNet.setEnabled(split && !forced);
        etSplitNet.setAlpha((split && !forced) ? 1f : 0.4f);
        if (tvSplitHint != null) {
            tvSplitHint.setText(forced ? R.string.platform_full_tunnel
                    : R.string.hint_splitnet);
            tvSplitHint.setTextColor(pc(forced ? R.attr.pal_warn : R.attr.pal_text_dim2));
        }
    }

    private void applyIpModeUi() {
        boolean isStatic = rbStatic.isChecked();
        etStaticIp.setEnabled(isStatic);
        etStaticMask.setEnabled(isStatic);
        etStaticGw.setEnabled(isStatic);
        etStaticIp.setAlpha(isStatic ? 1f : 0.4f);
        etStaticMask.setAlpha(isStatic ? 1f : 0.4f);
        etStaticGw.setAlpha(isStatic ? 1f : 0.4f);
    }

    private void loadForm(Profile p) {
        etName.setText(p.name);
        etServer.setText(p.server);
        etPort.setText(String.valueOf(p.port));
        etUser.setText(p.user);
        etPass.setText(p.password);
        etHub.setText(p.hub);
        rbStatic.setChecked(p.ipMode == Profile.IP_STATIC);
        rbDhcp.setChecked(p.ipMode != Profile.IP_STATIC);
        etStaticIp.setText(p.staticIp);
        etStaticMask.setText(p.staticMask);
        etStaticGw.setText(p.staticGw);
        etMaxConn.setText(String.valueOf(p.maxConn));
        etMtu.setText(String.valueOf(p.mtu));
        etDns.setText(p.dns);
        cbHalf.setChecked(p.halfDuplex);
        cbCompress.setChecked(p.compress);
        cbDisableUdp.setChecked(!p.udpAccel);
        cbReconnect.setChecked(p.reconnect);
        cbAutoconnect.setChecked(p.autoconnect);
        cbSplit.setChecked(p.splitTunnel);
        etSplitNet.setText(p.splitNet);
        spAuth.setSelection(authIndex(p.authMode));
        applyAuthUi();
        showCertNames(p);
    }

    private void saveForm() {
        Profile p = Profile.load(this);
        p.name = text(etName, "VPN");
        p.server = text(etServer, "");
        p.port = parseInt(text(etPort, "443"), 443, 1, 65535);
        p.user = text(etUser, "");
        p.password = text(etPass, "");
        p.hub = text(etHub, "VPN");
        p.ipMode = rbStatic.isChecked() ? Profile.IP_STATIC : Profile.IP_DHCP;
        p.staticIp = text(etStaticIp, "");
        p.staticMask = text(etStaticMask, "255.255.255.0");
        p.staticGw = text(etStaticGw, "");
        p.maxConn = parseInt(text(etMaxConn, "1"), 1, 1, 32);
        p.mtu = parseInt(text(etMtu, "1500"), 1500, 576, 1500);
        p.dns = text(etDns, "");
        p.halfDuplex = cbHalf.isChecked();
        p.compress = cbCompress.isChecked();
        p.udpAccel = !cbDisableUdp.isChecked();
        p.reconnect = cbReconnect.isChecked();
        p.autoconnect = cbAutoconnect.isChecked();
        p.splitTunnel = cbSplit.isChecked();
        p.splitNet = text(etSplitNet, "10.10.7.0/24");
        p.authMode = AUTH_MODES[Math.max(0, spAuth.getSelectedItemPosition())];
        p.save(this);
    }

    private void requestConnect() {
        saveForm();
        Profile p = Profile.load(this);
        if (p.server.trim().isEmpty()) {
            dialog(getString(R.string.dlg_need_server));
            return;
        }
        if (p.halfDuplex && p.maxConn < 2) {
            dialog(getString(R.string.dlg_half_duplex));
            return;
        }
        if (p.ipMode == Profile.IP_STATIC && SeVpnService.ipToInt(p.staticIp) == 0) {
            dialog(getString(R.string.dlg_need_static_ip));
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            LogSink.i(TAG, "requesting VPN permission");
            startActivityForResult(prep, REQ_VPN);
            return;
        }
        startService(new Intent(this, SeVpnService.class)
                .setAction(SeVpnService.ACTION_CONNECT));
        handler.postDelayed(this::renderStatus, 300);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CERT || requestCode == REQ_KEY) {
            if (resultCode == RESULT_OK) {
                onPemPicked(requestCode, data);
            }
            return;
        }
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                startService(new Intent(this, SeVpnService.class)
                        .setAction(SeVpnService.ACTION_CONNECT));
            } else {
                dialog(getString(R.string.dlg_vpn_denied));
            }
        }
    }

    /** Android 13+: without it the ongoing notification is invisible (tunnel still works). */
    @android.annotation.TargetApi(33)
    private void requestNotificationPermission() {
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
    }

    private boolean needsNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            return false;
        }
        return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Android TV / Google TV: landscape, D-pad, our own pads instead of the IME. */
    private boolean isTelevision() {
        UiModeManager umm = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null
                && umm.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
    }

    /** Phone/tablet bindings: plain EditText, system keyboard, no pads. */
    private void bindTouchFields() {
        FieldMode.bindTouch(etPort, InputType.TYPE_CLASS_NUMBER);
        FieldMode.bindTouch(etMaxConn, InputType.TYPE_CLASS_NUMBER);
        FieldMode.bindTouch(etMtu, InputType.TYPE_CLASS_NUMBER);
        // IP / mask / gateway / CIDR: plain text on purpose. The numeric IME
        // (TYPE_CLASS_PHONE) has no '.' or '/' key on most skins, so these
        // values were impossible to type on a phone.
        int dotted = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        FieldMode.bindTouch(etStaticIp, dotted);
        FieldMode.bindTouch(etStaticMask, dotted);
        FieldMode.bindTouch(etStaticGw, dotted);
        FieldMode.bindTouch(etSplitNet, dotted);
        int uri = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
        FieldMode.bindTouch(etDns, uri);
        FieldMode.bindTouch(etServer, uri);
        FieldMode.bindTouch(etUser, InputType.TYPE_CLASS_TEXT);
        FieldMode.bindTouch(etPass,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        FieldMode.bindTouch(etHub, InputType.TYPE_CLASS_TEXT);
        FieldMode.bindTouch(etName, InputType.TYPE_CLASS_TEXT);
    }

    /**
     * Settings form behind the gear button: language dropdown (applies at once)
     * plus the about line. Adding a language = add values-<code>/strings.xml and
     * one entry in LocaleHelper.CODES/LABELS.
     */
    private void showSettings() {
        final float dp = getResources().getDisplayMetrics().density;
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (18 * dp), (int) (10 * dp), (int) (18 * dp), 0);

        final TextView label = new TextView(this);
        label.setText(R.string.settings_section_interface);
        label.setTextColor(pc(R.attr.pal_text_dim));
        label.setTextSize(13);
        box.addView(label);

        final TextView langLabel = new TextView(this);
        langLabel.setText(R.string.settings_language);
        langLabel.setTextColor(pc(R.attr.pal_text));
        langLabel.setTextSize(15);
        langLabel.setPadding(0, (int) (8 * dp), 0, (int) (4 * dp));
        box.addView(langLabel);

        final String[] names = LocaleHelper.labels(this);
        final Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, names) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(pc(R.attr.pal_text));
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextColor(pc(R.attr.pal_text));
                tv.setBackgroundColor(pc(R.attr.pal_field));
                tv.setPadding((int) (12 * dp), (int) (10 * dp), (int) (12 * dp), (int) (10 * dp));
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(LocaleHelper.indexOf(LocaleHelper.current(this)));
        box.addView(spinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ping / link test live on their own screen now
        final Button diag = new Button(this);
        diag.setText(R.string.diag_open);
        diag.setTextSize(14);
        diag.setTextColor(getResources().getColor(R.color.btn_text));
        diag.setBackgroundResource(R.drawable.btn_bg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (42 * dp));
        dlp.topMargin = (int) (12 * dp);
        box.addView(diag, dlp);

        final TextView about = new TextView(this);
        String ver;
        try {
            ver = SeNative.version();
        } catch (Throwable t) {
            ver = "?";
        }
        about.setText(getString(R.string.settings_about) + ": "
                + getString(R.string.settings_about_text) + " " + ver);
        about.setTextColor(0xFF78909C);
        about.setTextSize(12);
        about.setPadding(0, (int) (14 * dp), 0, 0);
        box.addView(about);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.settings_title)
                .setView(box)
                .setPositiveButton(R.string.action_ok, (d, w) -> {
                    String code = LocaleHelper.codeAt(spinner.getSelectedItemPosition());
                    if (!code.equals(LocaleHelper.current(MainActivity.this))) {
                        Profile p = Profile.load(MainActivity.this);
                        p.language = code;
                        p.save(MainActivity.this);
                        LogSink.i(TAG, "ui language -> " + code);
                        recreate();
                    }
                })
                .setNegativeButton(R.string.action_close, null)
                .create();
        diag.setOnClickListener(v -> {
            dlg.dismiss();
            startActivity(new Intent(this, DiagnosticsActivity.class));
        });
        dlg.show();
    }

    private void showLog() {
        final TextView tv = new TextView(this);
        tv.setTextSize(13);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextColor(pc(R.attr.pal_text_alt));
        tv.setPadding(20, 20, 20, 20);
        String tail = LogSink.read(600);
        String crash = Crash.read(120);
        tv.setText(crash.length() == 0 ? tail : tail + "\n==== crash reports ====\n" + crash);
        tv.setFocusable(true);          // lets the D-pad scroll the log
        tv.setMovementMethod(new ScrollingMovementMethod());

        ScrollView sv = new ScrollView(this);
        sv.addView(tv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setBackgroundColor(pc(R.attr.pal_field_disabled));
        // start at the newest lines: scroll the container, not the text view — scrolling
        // the text view by its full height lands past the last line and shows a blank page
        sv.post(() -> sv.fullScroll(android.view.View.FOCUS_DOWN));

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.log_title)
                .setView(sv)
                .setPositiveButton(R.string.action_close, null)
                .setNeutralButton(R.string.action_clear, (d, w) -> {
                    LogSink.clear();
                    Crash.clear();
                })
                .create();
        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.8f),
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.75f));
        }
        tv.requestFocus();
    }

    private void dialog(String msg) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private static String text(EditText et, String def) {
        String s = et.getText().toString().trim();
        return s.isEmpty() ? def : s;
    }

    private static int parseInt(String s, int def, int min, int max) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }
}
