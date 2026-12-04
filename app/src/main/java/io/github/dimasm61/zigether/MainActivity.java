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
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The one screen of the client: profile selector, connection actions, status
 * line and the connection form.
 *
 * <p>Three fixed zones (header with the profile selector, the action row, the
 * status card) never scroll; everything below them is the form grid
 * ({@link FormGrid}). A connected profile is read-only - the lock has to hold
 * for the app and for the agent alike, or the tunnel keeps running with
 * settings nobody can reproduce.
 */
public class MainActivity extends Activity implements FormGrid.Host {

    private static final int REQ_VPN = 1;
    private static final int REQ_CERT = 2;
    private static final int REQ_KEY = 3;
    private static final int REQ_NOTIFY = 4;
    private static final int REQ_EXTENDED = 5;
    private static final String TAG = "MainActivity";

    /** true on Android TV: landscape, D-pad, our own on-screen pads. */
    private boolean tv;
    private boolean narrow;

    private FormGrid form;
    private Spinner spProfile;
    /** Label + spinner, moved between the header and the portrait row. */
    private LinearLayout profileBox;
    private ProfileAdapter profileAdapter;
    private Button btnPower, btnSave, btnDelete;
    private TextView tvStatus, tvDetail, tvTraffic, tvSession, tvMcp, tvLockHint, tvEvents;
    private View panelEvents, containerForm;
    private ViewGroup slotInline, slotBelow;

    /** Profile id the form currently shows (the active one). */
    private String shownId = "";
    /** Set while the spinner is updated from code, so no listener runs. */
    private boolean spinnerGuard;
    /** Data shown on screen was replaced by the web page or an agent. */
    private int seenRevision;
    private int seenLangVersion;
    /** Language this activity was built with: a change in Settings rebuilds it. */
    private String seenLang = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean focusAssigned;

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
        // Debug builds only: a bench run can prove the crash trail end to end
        //   adb shell am start -n <pkg>/.MainActivity --ez crash_test true
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("crash_test", false)) {
            throw new RuntimeException("crash drill: deliberate uncaught exception (debug build)");
        }
        tv = isTelevision();
        boolean tablet = !tv
                && getResources().getConfiguration().smallestScreenWidthDp >= 600;
        narrow = !tv && !tablet && isPortrait();
        setContentView(tv ? R.layout.activity_main_tv
                : tablet ? R.layout.activity_main_tablet : R.layout.activity_main_phone);
        if (!tv) {
            // the soft keyboard must shrink the scroll view, not cover the field
            getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } else {
            // a TV has no usable IME: never let one open and steal the D-pad
            getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        if (AppPrefs.benchServer(this)) {
            SpeedTest.ensureServer(getApplicationContext());
        }

        tvStatus = (TextView) findViewById(R.id.tv_status);
        tvDetail = (TextView) findViewById(R.id.tv_detail);
        tvTraffic = (TextView) findViewById(R.id.tv_traffic);
        tvSession = (TextView) findViewById(R.id.tv_session);
        tvMcp = (TextView) findViewById(R.id.tv_mcp);
        tvLockHint = (TextView) findViewById(R.id.tv_lock_hint);
        tvEvents = (TextView) findViewById(R.id.tv_events);
        panelEvents = findViewById(R.id.panel_events);
        containerForm = findViewById(R.id.form_container);
        slotInline = (ViewGroup) findViewById(R.id.slot_profile_inline);
        slotBelow = (ViewGroup) findViewById(R.id.slot_profile_below);
        btnPower = (Button) findViewById(R.id.btn_power);
        btnSave = (Button) findViewById(R.id.btn_save);
        btnDelete = (Button) findViewById(R.id.btn_delete);

        seenLang = LocaleHelper.current(this);
        buildProfileSpinner();
        buildForm();
        applyPaneLayout();

        // one button, two meanings: the label says what pressing it will do
        btnPower.setOnClickListener(v -> {
            if (tunnelUp()) {
                startService(new Intent(this, SeVpnService.class)
                        .setAction(SeVpnService.ACTION_DISCONNECT));
                handler.postDelayed(this::renderStatus, 300);
            } else {
                requestConnect();
            }
        });
        btnSave.setOnClickListener(v -> {
            if (saveForm()) {
                toast(getString(R.string.toast_saved));
            }
        });
        btnDelete.setOnClickListener(v -> confirmDelete());

        // The MCP listener is opt-in: no port is opened unless the user asked
        // for it on the settings screen.
        if (McpServer.atStart(this)) {
            try {
                McpServer.start(this);
            } catch (java.io.IOException e) {
                LogSink.e(TAG, "MCP listener failed", e);
            }
        }
        android.widget.ImageButton btnTheme =
                (android.widget.ImageButton) findViewById(R.id.btn_theme);
        btnTheme.setImageResource(ThemePref.isDark(this)
                ? R.drawable.ic_sun : R.drawable.ic_moon);
        btnTheme.setOnClickListener(v -> {
            ThemePref.toggle(this);
            recreate();
        });
        findViewById(R.id.btn_settings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        View qrButton = findViewById(R.id.btn_qr);
        if (qrButton != null) {
            if (tv) {
                qrButton.setOnClickListener(v -> startActivity(new Intent(this, QrActivity.class)));
            } else {
                qrButton.setVisibility(View.GONE);
            }
        }

        if (needsNotificationPermission()) {
            requestNotificationPermission();
        }
        maybeOpenQr(getIntent());
        startAutoconnectProfile();
        handleAutoTest(getIntent());
        handler.post(pollTask);
    }

    // --------------------------------------------------------------- profiles

    private void buildProfileSpinner() {
        spProfile = new Spinner(this);
        spProfile.setId(R.id.sp_profile);
        spProfile.setBackgroundResource(R.drawable.field_bg);
        spProfile.setPadding(dp(6), 0, dp(6), 0);
        profileAdapter = new ProfileAdapter();
        spProfile.setAdapter(profileAdapter);
        final TextView cap = new TextView(this);
        cap.setText(R.string.profile_label);
        cap.setTextSize(11);
        cap.setTextColor(pc(R.attr.pal_text_dim));
        cap.setSingleLine(true);
        profileBox = new LinearLayout(this);
        profileBox.setOrientation(LinearLayout.HORIZONTAL);
        profileBox.setGravity(android.view.Gravity.CENTER_VERTICAL);
        profileBox.addView(cap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        slp.leftMargin = dp(6);
        profileBox.addView(spProfile, slp);
        spProfile.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                // the spinner fires a callback for the initial layout before
                // the form knows which profile it shows (shownId is empty);
                // treating that as a user switch always re-activated the
                // first profile and stomped the stored active one
                if (spinnerGuard || shownId == null || shownId.isEmpty()) {
                    return;
                }
                List<String> ids = Profiles.ids(MainActivity.this);
                if (pos < ids.size() && ids.get(pos).equals(shownId)) {
                    // a layout artifact (re-parenting resets the selection):
                    // the row that is already on screen is not a user switch
                    return;
                }
                int n = ids.size();
                if (pos == n && profileAdapter.duplicateEnabled()) {
                    // the "Duplicate profile" row (PROF-15)
                    snapSpinnerBack();
                    askDuplicate(shownId);
                } else if (pos >= n) {
                    // the "+ ADD NEW PROFILE" entry (or a disabled duplicate at the limit)
                    snapSpinnerBack();
                    if (pos == n && !profileAdapter.duplicateEnabled()) {
                        // no-op on purpose
                    } else {
                        addProfile();
                    }
                } else if (!ids.get(pos).equals(shownId)) {
                    String target = ids.get(pos);
                    snapSpinnerBack();
                    askSwitch(target);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        refreshProfileSpinner();
    }

    /** Adapter: one row per profile, the active one ticked, then "+ add". */
    private final class ProfileAdapter extends ArrayAdapter<String> {
        ProfileAdapter() {
            super(MainActivity.this, android.R.layout.simple_spinner_item, new ArrayList<String>());
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        }

        void rebuild() {
            clear();
            for (String id : Profiles.ids(MainActivity.this)) {
                add(Profiles.load(MainActivity.this, id).name);
            }
            // "Duplicate profile" sits first, above "+ ADD NEW PROFILE" (PROF-15)
            add(getString(R.string.profile_duplicate));
            if (Profiles.count(MainActivity.this) < Profiles.MAX) {
                add(getString(R.string.profile_add));
            }
            notifyDataSetChanged();
        }

        int profileCount() {
            return Profiles.ids(MainActivity.this).size();
        }

        /** Duplicate row is a no-op at the 5-profile limit (PROF-15). */
        boolean duplicateEnabled() {
            return profileCount() < Profiles.MAX;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView v = (TextView) super.getView(position, convertView, parent);
            v.setTextColor(pc(R.attr.pal_text));
            v.setTextSize(13);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            v.setPadding(dp(6), 0, dp(6), 0);
            return v;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            TextView v = (TextView) super.getDropDownView(position, convertView, parent);
            int n = profileCount();
            boolean isDuplicate = position == n;
            boolean isAdd = position > n;
            if (isDuplicate) {
                v.setText("⎘ " + v.getText());
                boolean ok = duplicateEnabled();
                v.setTextColor(pc(ok ? R.attr.pal_accent_soft : R.attr.pal_text_disabled));
            } else if (isAdd) {
                v.setTextColor(pc(R.attr.pal_accent_soft));
            } else {
                boolean active = Profiles.ids(MainActivity.this).get(position).equals(shownId);
                v.setText((active ? "\u2713 " : "   ") + v.getText());
            }
            return v;
        }
    }

    /** Puts the spinner back on the profile the form is showing, without events. */
    private void snapSpinnerBack() {
        if (spProfile == null || profileAdapter == null) {
            return;
        }
        List<String> ids = Profiles.ids(this);
        int pos = ids.indexOf(shownId);
        spinnerGuard = true;
        spProfile.setSelection(pos < 0 ? 0 : pos, false);
        spinnerGuard = false;
    }

    private void refreshProfileSpinner() {
        if (spProfile == null) {
            return;
        }
        spinnerGuard = true;
        profileAdapter.rebuild();
        int pos = 0;
        List<String> ids = Profiles.ids(this);
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i).equals(shownId)) {
                pos = i;
            }
        }
        spProfile.setSelection(pos, false);
        spinnerGuard = false;
    }

    // ----------------------------------------------------------------- switch

    private void askSwitch(final String target) {
        Profile cur = Profiles.load(this, shownId);
        LogSink.w(TAG, "askSwitch target=" + target + " shownId=" + shownId
                + " differs=" + form.differs(cur));   // TEMP DEBUG
        if (!form.differs(cur)) {
            applySwitch(target);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_dirty_title)
                .setMessage(R.string.dlg_dirty_text)
                .setPositiveButton(R.string.dlg_save_and_switch, (d, w) -> {
                    if (!saveForm()) {
                        restoreSpinner();
                        return;
                    }
                    applySwitch(target);
                })
                .setNeutralButton(R.string.dlg_discard_and_switch, (d, w) -> applySwitch(target))
                .setNegativeButton(R.string.action_cancel, (d, w) -> restoreSpinner())
                .setCancelable(true)
                .setOnCancelListener(d -> restoreSpinner())
                .show();
    }

    /** Cancel/back in the switch dialog: the spinner must not lie about the profile. */
    private void restoreSpinner() {
        refreshProfileSpinner();
        if (tv && spProfile != null) {
            spProfile.requestFocus();
        }
    }

    private void applySwitch(String id) {
        Profiles.setActive(this, id);
        shownId = id;
        loadForm(Profiles.load(this, id));
        refreshProfileSpinner();
        renderStatus();
        LogSink.i(TAG, "switched to profile " + id);
    }

    private void addProfile() {
        Profile cur = Profiles.load(this, shownId);
        if (form.differs(cur)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dlg_dirty_title)
                    .setMessage(R.string.dlg_dirty_text)
                    .setPositiveButton(R.string.dlg_save_and_switch, (d, w) -> {
                        if (saveForm()) {
                            createProfile();
                        } else {
                            restoreSpinner();
                        }
                    })
                    .setNeutralButton(R.string.dlg_discard_and_switch, (d, w) -> createProfile())
                    .setNegativeButton(R.string.action_cancel, (d, w) -> restoreSpinner())
                    .setOnCancelListener(d -> restoreSpinner())
                    .show();
            return;
        }
        createProfile();
    }

    private void createProfile() {
        Profile p = Profiles.create(this);
        shownId = p.id;
        loadForm(p);
        refreshProfileSpinner();
        renderStatus();
        toast(getString(R.string.toast_profile_created, p.name));
    }

    /** Duplicate with the dirty-form modal (PROF-4); cancel creates nothing. */
    private void askDuplicate(final String id) {
        Profile cur = Profiles.load(this, id);
        if (form.differs(cur)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dlg_dirty_title)
                    .setMessage(R.string.dlg_dirty_text)
                    .setPositiveButton(R.string.dlg_save_and_switch, (d, w) -> {
                        if (saveForm()) {
                            doDuplicate(id);
                        } else {
                            restoreSpinner();
                        }
                    })
                    .setNeutralButton(R.string.dlg_discard_and_switch, (d, w) -> doDuplicate(id))
                    .setNegativeButton(R.string.action_cancel, (d, w) -> restoreSpinner())
                    .setOnCancelListener(d -> restoreSpinner())
                    .show();
            return;
        }
        doDuplicate(id);
    }

    private void doDuplicate(String id) {
        String srcName = Profiles.load(this, id).name;
        Profile p = Profiles.duplicate(this, id);
        shownId = p.id;
        loadForm(p);
        refreshProfileSpinner();
        renderStatus();
        toast(getString(R.string.toast_duplicated, p.name, srcName));
    }

    private void confirmDelete() {
        final Profile p = Profiles.load(this, shownId);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_delete_title)
                .setMessage(getString(R.string.dlg_delete_text, p.name))
                .setPositiveButton(R.string.action_delete, (d, w) -> deleteProfile(p.id))
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dlg.show();
        // a remote must not be one OK press away from deleting a profile
        if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }
    }

    private void deleteProfile(final String id) {
        boolean live = SeVpnService.busy() && id.equals(SeVpnService.sProfileId);
        if (live) {
            startService(new Intent(this, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_DISCONNECT));
            waitIdleThenDelete(id, 0);
            return;
        }
        doDelete(id);
    }

    /** Deleting a live profile means disconnecting first; wait for the service. */
    private void waitIdleThenDelete(final String id, final int attempt) {
        if (attempt > 40) {          // ~8 s: give up and delete anyway
            LogSink.w(TAG, "delete: service still busy, deleting " + id);
            doDelete(id);
            return;
        }
        int st = SeVpnService.sState;
        if (st != SeVpnService.STATE_IDLE && st != SeVpnService.STATE_ERROR) {
            handler.postDelayed(() -> waitIdleThenDelete(id, attempt + 1), 200);
            return;
        }
        doDelete(id);
    }

    private void doDelete(String id) {
        Profiles.delete(this, id);
        shownId = Profiles.activeId(this);
        loadForm(Profiles.load(this, shownId));
        refreshProfileSpinner();
        renderStatus();
        toast(getString(R.string.toast_profile_deleted));
    }

    // ------------------------------------------------------------------- form

    private void buildForm() {
        form = new FormGrid(this, tv,
                !tv && getResources().getConfiguration().smallestScreenWidthDp < 600
                        && isPortrait(), this);
        LinearLayout host = (LinearLayout) findViewById(R.id.form_host);
        host.addView(form.build(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        shownId = Profiles.activeId(this);
        LogSink.w(TAG, "buildForm shownId=" + shownId + " name=" + Profiles.load(this, shownId).name);   // TEMP DEBUG
        loadForm(Profiles.load(this, shownId));
        seenRevision = ConfigServer.revision();
        seenLangVersion = ConfigServer.langVersion();
    }

    private void loadForm(Profile p) {
        form.load(p);
        renderStatus();
    }

    /** @return false when the name is unusable, the profile is locked, etc. */
    private boolean saveForm() {
        Profile cur = Profiles.load(this, shownId);
        if (isLocked()) {
            return false;
        }
        if (!form.checkName(shownId)) {
            return false;
        }
        form.store(cur);
        cur.save(this);
        if (cur.autoconnect) {
            Profiles.setAutoconnect(this, cur.id);
        }
        Profiles.setActive(this, shownId);
        SeVpnService.clearPending();
        pendingProfile = null;
        // the save just fed the field histories: the arrows must become usable now
        form.refreshHistory();
        return true;
    }

    @Override
    public void onFormChanged() {
        boolean ok = form.checkName(shownId);
        boolean locked = isLocked();
        btnSave.setEnabled(ok && !locked);
        btnSave.setAlpha(ok && !locked ? 1f : 0.4f);
    }

    @Override
    public void onOpenExtended() {
        Intent i = new Intent(this, ExtendedParamsActivity.class);
        i.putExtra("profile", shownId);
        startActivityForResult(i, REQ_EXTENDED);
    }

    @Override
    public void onPickCert(boolean isCert) {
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
        Profile p = Profiles.load(this, shownId);
        java.io.File dir = Profiles.ensureCertDir(this, p.name);
        java.io.File out = new java.io.File(dir, isCert ? "client-cert.pem" : "client-key.pem");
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
        if (isCert) {
            p.certPath = out.getAbsolutePath();
        } else {
            p.keyPath = out.getAbsolutePath();
        }
        p.save(this);
        form.showCertNames(p);
        toast(getString(R.string.toast_saved));
    }

    // ---------------------------------------------------------------- connect

    /** The visible profile is the one the running tunnel belongs to. */
    /** True while the tunnel exists or is being brought up. */
    private boolean tunnelUp() {
        int st = SeVpnService.sState;
        return st == SeVpnService.STATE_CONNECTED || st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_RECONNECTING;
    }

    private boolean isLocked() {
        return SeVpnService.busy() && shownId.equals(SeVpnService.sProfileId);
    }

    /**
     * Connect with what is on screen. The profile is NOT saved up front: the
     * form values go to the service as a pending profile and land in storage
     * only when the tunnel really comes up, so a typo in the server name or a
     * rejected password does not replace the working settings.
     */
    private void requestConnect() {
        if (!form.checkName(shownId)) {
            dialog(getString(R.string.dlg_bad_name));
            return;
        }
        final Profile p = Profiles.load(this, shownId);
        form.store(p);                       // in memory only
        pendingProfile = p;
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
        if (SeVpnService.busy() && !shownId.equals(SeVpnService.sProfileId)) {
            final Profile live = Profiles.load(this,
                    SeVpnService.sProfileId.isEmpty()
                            ? Profiles.activeId(this) : SeVpnService.sProfileId);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dlg_other_connected_title)
                    .setMessage(getString(R.string.dlg_other_connected_text,
                            live.name, p.name))
                    .setPositiveButton(R.string.action_yes, (d, w) -> startConnect())
                    .setNegativeButton(R.string.action_no, null)
                    .show();
            return;
        }
        startConnect();
    }

    private void startConnect() {
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            LogSink.i(TAG, "requesting VPN permission");
            startActivityForResult(prep, REQ_VPN);
            return;
        }
        if (pendingProfile == null) {
            pendingProfile = Profiles.load(this, shownId);
        }
        SeVpnService.sProfileId = shownId;
        SeVpnService.setPending(pendingProfile);
        startService(new Intent(this, SeVpnService.class)
                .setAction(SeVpnService.ACTION_CONNECT));
        handler.postDelayed(this::renderStatus, 300);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_EXTENDED) {
            // the Extended screen saved the profile itself: reload and refresh
            // the summary line under the button
            loadForm(Profiles.load(this, shownId));
            return;
        }
        if (requestCode == REQ_CERT || requestCode == REQ_KEY) {
            if (resultCode == RESULT_OK) {
                onPemPicked(requestCode, data);
            }
            return;
        }
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                startConnect();
            } else {
                dialog(getString(R.string.dlg_vpn_denied));
            }
        }
    }

    /**
     * Only the profile with the autoconnect flag comes up on start; without one
     * nothing is started (the old "was connected when we stopped" rule is gone:
     * it made the app fight a tunnel the user had just closed).
     */
    private void startAutoconnectProfile() {
        Profile p = Profiles.autoconnect(this);
        if (p == null) {
            return;
        }
        if (SeVpnService.busy()) {
            LogSink.i(TAG, "session already "
                    + SeVpnService.stateName(SeVpnService.sState) + ", autoconnect skipped");
            return;
        }
        if (VpnService.prepare(this) != null) {
            return;
        }
        LogSink.i(TAG, "autoconnect profile " + p.id + " (" + p.name + ")");
        SeVpnService.sProfileId = p.id;
        startService(new Intent(this, SeVpnService.class)
                .setAction(SeVpnService.ACTION_CONNECT));
    }

    // ------------------------------------------------------------------ status

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            renderStatus();
            syncFromProfile();
            handler.postDelayed(this, 1000);
        }
    };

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
        if (st == SeVpnService.STATE_CONNECTED || st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_RECONNECTING || st == SeVpnService.STATE_DISCONNECTING) {
            String liveId = SeVpnService.sProfileId;
            if (liveId == null || liveId.isEmpty()) {
                liveId = shownId;
            }
            String name = Profiles.load(this, liveId).name;
            tvStatus.setText(getString(R.string.status_line_profiled, label, name));
        } else {
            tvStatus.setText(label);
        }
        tvStatus.setTextColor(color);
        tvDetail.setText(SeVpnService.sDetail);

        if (st == SeVpnService.STATE_CONNECTED) {
            long rxSpeed = SeVpnService.sRxSpeed;
            long txSpeed = SeVpnService.sTxSpeed;
            tvTraffic.setText(rxSpeed < 1000 && txSpeed < 1000 ? ""
                    : "\u2193 " + Units.speed(this, rxSpeed)
                    + "   \u2191 " + Units.speed(this, txSpeed));
            tvSession.setText(getString(R.string.session_line,
                    Units.bytes(this, SeVpnService.sRx),
                    Units.bytes(this, SeVpnService.sTx)));
            if (panelEvents != null && panelEvents.getVisibility() == View.VISIBLE
                    && tvEvents != null) {
                tvEvents.setText(LogSink.read(60));
            }
        } else {
            tvTraffic.setText("");
            tvSession.setText("");
        }

        boolean busy = st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_DISCONNECTING;
        boolean locked = isLocked();
        boolean up = st == SeVpnService.STATE_CONNECTED
                || st == SeVpnService.STATE_RECONNECTING;
        btnPower.setText(up ? R.string.action_disconnect : R.string.action_connect);
        btnPower.setEnabled(!busy);
        boolean nameOk = form.checkName(shownId);
        btnSave.setEnabled(!locked && nameOk);
        btnSave.setAlpha(!locked && nameOk ? 1f : 0.4f);
        btnDelete.setEnabled(!locked);
        btnDelete.setAlpha(locked ? 0.4f : 1f);
        tvLockHint.setVisibility(locked ? View.VISIBLE : View.GONE);
        tvLockHint.setText(R.string.lock_hint);
        if (locked != formLocked) {
            formLocked = locked;
            form.setLocked(locked);
            // a disabled button cannot keep the focus: hand it to the power button
            if (locked && tv) {
                btnPower.requestFocus();
            }
        }
        if (tv && !btnPower.isEnabled() && btnPower.isFocused()) {
            btnSave.requestFocus();
        }
        renderMcpLine();
    }

    private boolean formLocked;
    /** Values the connect attempt carries; saved by the service once it is up. */
    private Profile pendingProfile;

    /** "MCP 3:12 •" while a session is alive - the agent is in control. */
    private void renderMcpLine() {
        if (tvMcp == null) {
            return;
        }
        int left = McpServer.windowLeftSec();
        boolean agent = McpServer.agentLastCallAt() > 0;
        if (left <= 0) {
            tvMcp.setText("");
            return;
        }
        String s = getString(R.string.mcp_short) + " " + mmss(left);
        if (agent) {
            s += " \u2022";
        }
        tvMcp.setText(s);
    }

    private static String mmss(int sec) {
        return (sec / 60) + ":" + String.format(java.util.Locale.US, "%02d", sec % 60);
    }

    // -------------------------------------------------------------- sync rules

    /** The page or an agent changed the profile under the open form. */
    private void syncFromProfile() {
        if (ConfigServer.langVersion() != seenLangVersion) {
            seenLangVersion = ConfigServer.langVersion();
            recreate();
            return;
        }
        String active = Profiles.activeId(this);
        if (!active.equals(shownId)) {
            // the page switched profiles: follow it, the tunnel keeps its own
            shownId = active;
            loadForm(Profiles.load(this, active));
            refreshProfileSpinner();
            return;
        }
        int rev = ConfigServer.revision();
        if (rev != seenRevision) {
            seenRevision = rev;
            Profile p = Profiles.load(this, shownId);
            loadForm(p);
            toast(getString(R.string.toast_updated));
            LogSink.i(TAG, "form reloaded after an external change, revision " + rev);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // the language lives in Settings now: coming back from it with a new one
        // has to rebuild every label, not just the form values
        if (!LocaleHelper.current(this).equals(seenLang)) {
            seenLang = LocaleHelper.current(this);
            recreate();
            return;
        }
        if (form != null) {
            form.refreshHistory();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollTask);
        super.onDestroy();
    }

    // -------------------------------------------------------------------- misc

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!tv || !hasFocus || focusAssigned) {
            return;
        }
        focusAssigned = true;
        Profile p = Profiles.load(this, shownId);
        View first = (p.server == null || p.server.trim().isEmpty())
                ? (form == null ? null : form.etServer) : btnPower;
        if (first != null) {
            first.requestFocus();
        }
    }

    /** {@code am start ... --ez qr true} / {@code --ez diag true} for scripted runs. */
    private void maybeOpenQr(Intent intent) {
        if (intent == null) {
            return;
        }
        // Automation hook (QR-12): works on every form factor; the visible
        // QR button itself stays TV-only (UI-12).
        if (intent.getBooleanExtra("qr", false)) {
            intent.removeExtra("qr");
            startActivity(new Intent(this, QrActivity.class));
        }
        if (intent.getBooleanExtra("diag", false)) {
            intent.removeExtra("diag");
            startActivity(new Intent(this, DiagnosticsActivity.class));
        }
        if (intent.getBooleanExtra("settings", false)) {
            intent.removeExtra("settings");
            startActivity(new Intent(this, SettingsActivity.class));
        }
        if (intent.getBooleanExtra("mcp", false)) {
            intent.removeExtra("mcp");
            startActivity(new Intent(this, McpActivity.class));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutoTest(intent);
        maybeOpenQr(intent);
    }

    /**
     * Headless link test for scripted runs:
     * {@code am start -n <pkg>/.MainActivity --es autotest 10.10.8.102}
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

    /**
     * Tablet landscape keeps the event pane on the left and the form on the
     * right; portrait uses the full width. A phone in portrait gets the
     * two-column form and the profile row under the header.
     */
    private void applyPaneLayout() {
        boolean land = !isPortrait();
        boolean tablet = !tv
                && getResources().getConfiguration().smallestScreenWidthDp >= 600;
        if (panelEvents != null) {
            panelEvents.setVisibility(tablet && land ? View.VISIBLE : View.GONE);
        }
        // profile selector: inline in the header when there is width, its own row in portrait
        if (slotInline != null && slotBelow != null && profileBox != null) {
            ViewGroup parent = (ViewGroup) profileBox.getParent();
            if (parent != null) {
                parent.removeView(profileBox);
            }
            // re-parenting resets the spinner selection and its callback would
            // fire with position 0 = "user picked the first profile": hold the
            // guard and re-select the shown profile once the callback settles
            spinnerGuard = true;
            if (land) {
                slotBelow.setVisibility(View.GONE);
                slotInline.setVisibility(View.VISIBLE);
                int w = Math.min(dp(240),
                        Math.max(dp(150), getResources().getDisplayMetrics().widthPixels / 4));
                slotInline.addView(profileBox, new LinearLayout.LayoutParams(
                        w, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                slotInline.setVisibility(View.GONE);
                slotBelow.setVisibility(View.VISIBLE);
                slotBelow.addView(profileBox, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            handler.post(() -> {
                int pos = Profiles.ids(this).indexOf(shownId);
                if (pos >= 0) {
                    spProfile.setSelection(pos, false);
                }
                handler.postDelayed(() -> spinnerGuard = false, 300);
            });
        }
        if (containerForm == null) {
            return;
        }
        int width = getResources().getDisplayMetrics().widthPixels;
        ViewGroup.LayoutParams lp = containerForm.getLayoutParams();
        if (tablet && land) {
            lp.width = Math.min((int) (width * 0.62f), dp(760));
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        }
        containerForm.setLayoutParams(lp);
    }

    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        boolean wasNarrow = narrow;
        narrow = !tv && getResources().getConfiguration().smallestScreenWidthDp < 600
                && isPortrait();
        if (wasNarrow != narrow) {
            // two columns or five: the grid has to be rebuilt, not re-broken
            recreate();
            return;
        }
        applyPaneLayout();
    }

    private boolean isPortrait() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean isTelevision() {
        UiModeManager umm = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null
                && umm.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
    }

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

    private void dialog(String msg) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
