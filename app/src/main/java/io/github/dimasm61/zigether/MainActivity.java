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
 * Overview: which profile is selected, what the live tunnel is doing, what
 * policy it applies, and the two actions (connect / edit).
 *
 * <p>This screen carries no editable field on purpose. The form lives in
 * {@link ProfileEditorActivity}, which opens one profile by id and saving
 * there does not connect. Keeping the two apart is what makes "unsaved",
 * "selected" and "actually connected" three different things on screen.
 *
 * <p>Three fixed zones (header with the profile selector, the action row, the
 * status card) never scroll; below them are the policy summary lines and, on a
 * tablet in landscape, the session event pane.
 */
public class MainActivity extends Activity {

    private static final int REQ_VPN = 1;
    private static final int REQ_NOTIFY = 4;
    /** The editor returns here after Save (or when the user backs out). */
    private static final int REQ_EDITOR = 6;
    private static final String TAG = "MainActivity";

    /** true on Android TV: landscape, D-pad, our own on-screen pads. */
    private boolean tv;
    private boolean narrow;

    private Spinner spProfile;
    /** Label + spinner, moved between the header and the portrait row. */
    private LinearLayout profileBox;
    private ProfileAdapter profileAdapter;
    private Button btnPower, btnSave, btnDelete;
    /** The profile card: one value per fact, the label is the row's left column. */
    private TextView tvIp, tvGw, tvRoutes, tvApps, tvServer, tvHub;
    private TextView tvStatus, tvDetail, tvTraffic, tvSession, tvMcp, tvLockHint, tvEvents;
    /** PAR-15: the app filter did not apply as stored - said out loud, not only in the log. */
    private TextView tvFilterWarn;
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
        if (savedInstanceState != null) consentCommand = savedInstanceState.getParcelable("consentCommand");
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
        // UI-23/UI-24: on API 35+ the window is edge-to-edge by force, so the
        // header, the bottom rows and the keyboard insets are handled here
        Insets.apply(this, findViewById(R.id.main_page), findViewById(R.id.main_header),
                (ScrollView) findViewById(R.id.main_scroll));
        Insets.followFocusWhenShrunk(this);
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
        tvFilterWarn = (TextView) findViewById(R.id.tv_filter_warn);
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
        buildHome();
        applyPaneLayout();

        // one button, two meanings: the label says what pressing it will do
        btnPower.setOnClickListener(v -> {
            // B2: the action follows the label, not the raw tunnel state.
            // "Disconnect" belongs to the profile the tunnel runs for; for any
            // other profile on screen the button starts a connect, and
            // requestConnect() asks before replacing the live tunnel (PROF-12).
            if (showingLiveProfile()) {
                startService(new Intent(this, SeVpnService.class)
                        .setAction(SeVpnService.ACTION_DISCONNECT).putExtra("owner", shownId));
                handler.postDelayed(this::renderStatus, 300);
            } else {
                requestConnect();
            }
        });
        // the second action of the overview: change the profile, in its own screen
        btnSave.setOnClickListener(v -> openEditor());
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
        resolveAutomation(getIntent());
        maybeDispatchExtras();
        if (savedInstanceState == null) startAutoconnectProfile();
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

    /**
     * Switching the overview from A to B only changes what is shown: the draft
     * lives in the editor now, so there is nothing to save or throw away here.
     */
    private void askSwitch(final String target) {
        applySwitch(target);
    }

    /** Cancel/back in the switch dialog: the spinner must not lie about the profile. */
    private void restoreSpinner() {
        refreshProfileSpinner();
        if (tv && spProfile != null) {
            spProfile.requestFocus();
        }
    }

    private void applySwitch(String id) {
        if (!Profiles.setActive(this, id)) { restoreSpinner(); toast(getString(R.string.web_err_save)); return; }
        shownId = id;
        refreshSummary();
        refreshProfileSpinner();
        LogSink.i(TAG, "switched to profile " + id);
    }

    private void addProfile() {
        createProfile();
    }

    private void createProfile() {
        Profile p = Profiles.create(this);
        if (p == null) { toast(getString(R.string.web_err_save)); return; }
        shownId = p.id;
        refreshSummary();
        refreshProfileSpinner();
        toast(getString(R.string.toast_profile_created, p.name));
        // a fresh profile has nothing to connect to yet: go straight to its editor
        openEditor();
    }

    /** Duplicate with the dirty-form modal (PROF-4); cancel creates nothing. */
    private void askDuplicate(final String id) {
        doDuplicate(id);
    }

    private void doDuplicate(String id) {
        String srcName = Profiles.load(this, id).name;
        Profile p = Profiles.duplicate(this, id);
        if (p == null) { toast(getString(R.string.web_err_save)); return; }
        shownId = p.id;
        refreshSummary();
        refreshProfileSpinner();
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
        boolean live = SeVpnService.busy() && id.equals(SeVpnService.profileId());
        if (live) {
            startService(new Intent(this, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_DISCONNECT).putExtra("owner", id));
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
        if (!Profiles.delete(this, id)) { toast(getString(R.string.web_err_save)); return; }
        shownId = Profiles.activeId(this);
        refreshSummary();
        refreshProfileSpinner();
        toast(getString(R.string.toast_profile_deleted));
    }

    // --------------------------------------------------------------- overview

    /**
     * The main screen answers two questions - what is selected and what is
     * running - and offers the two actions. Everything editable lives in
     * {@link ProfileEditorActivity}: the form and the overview used to share
     * one screen, which is exactly what made "unsaved", "selected" and
     * "actually connected" look like one state.
     */
    private void buildHome() {
        LinearLayout host = (LinearLayout) findViewById(R.id.form_host);
        host.removeAllViews();
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        // the header row of the form grid used the same inset: match it, or the
        // text starts at the very edge of the screen
        block.setPadding(dp(10), 0, dp(10), 0);
        block.addView(sectionCaption(R.string.home_sec_policy));
        tvIp = addFactRow(block, R.string.row_ip);
        tvGw = addFactRow(block, R.string.row_gw);
        tvRoutes = addFactRow(block, R.string.row_routes);
        tvApps = addFactRow(block, R.string.row_apps);
        tvServer = addFactRow(block, R.string.row_server);
        tvHub = addFactRow(block, R.string.row_hub);
        host.addView(block);

        // B5: the keyboard filler must stay below the content, not above it
        View scroller = findViewById(R.id.main_scroll);
        if (scroller instanceof ViewGroup && ((ViewGroup) scroller).getChildCount() > 0) {
            View inner = ((ViewGroup) scroller).getChildAt(0);
            if (inner instanceof ViewGroup) {
                Insets.keepFillerLast((ViewGroup) inner);
            }
        }
        shownId = Profiles.activeId(this);
        refreshSummary();
        seenRevision = ConfigServer.revision();
        seenLangVersion = ConfigServer.langVersion();
    }

    private TextView sectionCaption(int res) {
        TextView t = new TextView(this);
        t.setText(res);
        t.setTextSize(11);
        t.setTextColor(pc(R.attr.pal_text_dim));
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(2);
        t.setLayoutParams(lp);
        return t;
    }

    /**
     * One "Label : value" row of the profile card. The label column is a fixed
     * width so the colons line up; the value wraps and is the only thing that
     * changes when the profile or the tunnel changes.
     */
    private TextView addFactRow(LinearLayout parent, int labelRes) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(2);
        row.setLayoutParams(rlp);

        TextView key = new TextView(this);
        // the colon ends the left column, so the colons of every row line up
        key.setText(getString(labelRes) + ":");
        key.setTextSize(12);
        key.setTextColor(pc(R.attr.pal_text_dim));
        key.setGravity(android.view.Gravity.END);
        key.setPadding(0, 0, dp(6), 0);
        row.addView(key, new LinearLayout.LayoutParams(dp(62),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView val = new TextView(this);
        val.setTextSize(12);
        val.setTextColor(pc(R.attr.pal_text_alt));
        val.setLineSpacing(0, 1.1f);
        row.addView(val, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return val;
    }

    /**
     * Reads the saved profile and says what it means in the user's terms:
     * which networks go through the tunnel, which apps, and where it connects.
     * Nothing here is editable - a tap on "Edit" opens the real form.
     */
    private void refreshSummary() {
        fillCard(Profiles.load(this, shownId));
        renderStatus();
    }

    /**
     * The profile card is split in two halves by nature: routes, apps, server
     * and hub come from the saved profile, while the address and the gateway
     * only exist while the tunnel is up. So it is filled both when the screen
     * is built and whenever the tunnel state changes.
     */
    private void fillCard(Profile p) {
        if (tvIp == null) {
            return;
        }
        tvIp.setText(ipValue(p));
        tvGw.setText(gatewayValue(p));
        tvRoutes.setText(routesValue(p));
        tvApps.setText(appsValue(p));
        tvServer.setText(serverValue(p));
        tvHub.setText(p.hub == null ? "" : p.hub);
    }

    /**
     * True when the tunnel has an address to show. Unlike {@link #tunnelUp()}
     * this excludes CONNECTING: the address is not assigned yet, and an empty
     * value is the honest thing to render.
     */
    private static boolean tunnelConnected(Profile p) {
        return SeVpnService.sState == SeVpnService.STATE_CONNECTED
                && p.id != null && p.id.equals(SeVpnService.profileId());
    }

    /**
     * "DHCP, 192.168.30.10/24" while the tunnel is up, "Static, 10.10.8.30/24"
     * for a fixed address, and an empty value when the address is not known
     * yet - a DHCP profile that is not connected has nothing to show.
     */
    private String ipValue(Profile p) {
        if (p.ipMode == Profile.IP_STATIC) {
            String addr = p.staticIp == null ? "" : p.staticIp.trim();
            if (addr.isEmpty()) {
                return "";
            }
            return getString(R.string.val_static) + ", " + addr
                    + "/" + prefixOf(p.staticMask);
        }
        if (!tunnelConnected(p) || SeVpnService.sIp == null || SeVpnService.sIp.isEmpty()) {
            return "";
        }
        int prefix = SeVpnService.sPrefix > 0 && SeVpnService.sPrefix <= 32
                ? SeVpnService.sPrefix : 24;
        return getString(R.string.val_dhcp) + ", " + SeVpnService.sIp + "/" + prefix;
    }

    private String gatewayValue(Profile p) {
        if (p.ipMode == Profile.IP_STATIC) {
            return p.staticGw == null ? "" : p.staticGw.trim();
        }
        if (!tunnelConnected(p)) {
            return "";
        }
        return SeVpnService.sGw == null ? "" : SeVpnService.sGw;
    }

    private String routesValue(Profile p) {
        if (tunnelConnected(p)) return android.text.TextUtils.join(", ", SeVpnService.sRoutes);
        String v;
        if (p.routingMode == Profile.ROUTE_ONLY) {
            String list = p.include4 == null ? "" : p.include4.trim();
            v = list.isEmpty() ? "—" : list;
        } else if (p.routingMode == Profile.ROUTE_EXCEPT) {
            String list = p.exclude4 == null ? "" : p.exclude4.trim();
            v = list.isEmpty() ? getString(R.string.val_all_ipv4)
                    : getString(R.string.val_all_except, list);
        } else {
            v = getString(R.string.val_all_ipv4);
        }
        return v;
    }

    /**
     * App names, not counts: the filter is a list of apps the user picked, and
     * "3" says nothing about which three. Long lists stop at three names plus
     * the remainder.
     */
    private String appsValue(Profile p) {
        if (android.os.Build.VERSION.SDK_INT < 21) {
            return getString(R.string.home_apps_unsupported);
        }
        boolean allow = p.appMode == Profile.APP_ALLOW;
        boolean block = p.appMode == Profile.APP_BLOCK;
        if (!allow && !block) {
            return getString(R.string.val_no_filter);
        }
        java.util.List<String> pkgs = NetLists.splitPackages(allow ? p.appsAllow : p.appsBlock);
        if (pkgs.isEmpty()) {
            return getString(R.string.val_no_filter);
        }
        StringBuilder names = new StringBuilder();
        int shown = 0;
        for (String pkg : pkgs) {
            if (shown >= 3) {
                break;
            }
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(appLabel(pkg));
            shown++;
        }
        if (pkgs.size() > shown) {
            names.append(getString(R.string.val_more, pkgs.size() - shown));
        }
        return block ? getString(R.string.val_all_except, names.toString()) : names.toString();
    }

    private String appLabel(String pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    private String serverValue(Profile p) {
        String host = p.server == null ? "" : p.server.trim();
        if (host.isEmpty()) {
            return "";
        }
        String tls = getString(SeVpnService.trustLabel(p));
        return host + ":" + p.port + " (" + tls + ")";
    }

    /** Dotted mask to a prefix length; anything unexpected reads as /24. */
    private static int prefixOf(String mask) {
        if (mask == null) {
            return 24;
        }
        int bits = 0;
        String[] parts = mask.trim().split("\\.");
        if (parts.length != 4) {
            return 24;
        }
        for (String part : parts) {
            int b;
            try {
                b = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return 24;
            }
            if (b < 0 || b > 255) {
                return 24;
            }
            for (int i = 7; i >= 0; i--) {
                if ((b & (1 << i)) != 0) {
                    bits++;
                }
            }
        }
        return bits == 0 ? 24 : bits;
    }

    /** Opens the editor for the profile on screen; saving there is not connecting. */
    private void openEditor() {
        Intent i = new Intent(this, ProfileEditorActivity.class);
        i.putExtra("profile", shownId);
        startActivityForResult(i, REQ_EDITOR);
    }

    // ---------------------------------------------------------------- connect

    /** The visible profile is the one the running tunnel belongs to. */
    /** True while the tunnel exists or is being brought up. */
    private boolean tunnelUp() {
        int st = SeVpnService.sState;
        return st == SeVpnService.STATE_CONNECTED || st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_RECONNECTING;
    }

    /** True when the profile on screen is the one the live tunnel belongs to. */
    private boolean showingLiveProfile() {
        return tunnelUp() && shownId != null && shownId.equals(SeVpnService.profileId());
    }

    private boolean isLocked() {
        return SeVpnService.busy() && shownId.equals(SeVpnService.profileId());
    }

    /** Connect the saved snapshot the user validated, even across a consent dialog. */
    private void requestConnect() {
        final Profile p = Profiles.load(this, shownId);
        // The overview connects what is *saved*. An empty or unnamed profile is
        // not an error to report here but a form to fill: send the user there.
        if (p.server == null || p.server.trim().isEmpty()) {
            new AlertDialog.Builder(this)
                    .setMessage(R.string.dlg_need_setup)
                    .setPositiveButton(R.string.action_edit, (d, w) -> openEditor())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
            return;
        }
        if (Profiles.validateName(this, p.id, p.name) != 0) {
            new AlertDialog.Builder(this)
                    .setMessage(R.string.dlg_bad_name)
                    .setPositiveButton(R.string.action_edit, (d, w) -> openEditor())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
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
        final String owner = SeVpnService.profileId();
        if (SeVpnService.busy() && !p.id.equals(owner)) {
            final Profile live = Profiles.load(this, owner);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.dlg_other_connected_title)
                    .setMessage(getString(R.string.dlg_other_connected_text,
                            live.name, p.name))
                    .setPositiveButton(R.string.action_yes, (d, w) -> startConnect(p, owner))
                    .setNegativeButton(R.string.action_no, null)
                    .show();
            return;
        }
        startConnect(p, null);
    }

    private void startConnect(Profile p, String replace) {
        Intent command = SeVpnService.connectIntent(this, p.id, p.storedRevision, replace);
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            LogSink.i(TAG, "requesting VPN permission");
            consentCommand = command;
            startActivityForResult(prep, REQ_VPN);
            return;
        }
        startService(command);
        handler.postDelayed(this::renderStatus, 300);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_EDITOR) {
            // the editor saved (or the user backed out): the overview re-reads
            // the stored profile, the draft never leaks into this screen
            refreshProfileSpinner();
            refreshSummary();
            return;
        }
        if (requestCode == REQ_VPN) {
            Intent command = consentCommand;
            consentCommand = null;
            if (resultCode == RESULT_OK) {
                if (command != null) startService(command);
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
        startService(SeVpnService.connectIntent(this, p.id, p.storedRevision, null));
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
            String liveId = SeVpnService.profileId();
            if (liveId == null || liveId.isEmpty()) {
                liveId = shownId;
            }
            String name = Profiles.load(this, liveId).name;
            tvStatus.setText(getString(R.string.status_line_profiled, label, name));
        } else {
            tvStatus.setText(label);
        }
        tvStatus.setTextColor(color);
        if (st != lastCardState) {
            lastCardState = st;
            fillCard(Profiles.load(this, shownId));
        }
        // The address, gateway and DNS now live in the profile card: this line
        // keeps only what belongs to the session, and the full detail text is
        // still shown whenever it matters (errors, hints, connecting).
        tvDetail.setText(st == SeVpnService.STATE_CONNECTED ? "" : SeVpnService.sDetail);

        if (st == SeVpnService.STATE_CONNECTED) {
            long rxSpeed = SeVpnService.sRxSpeed;
            long txSpeed = SeVpnService.sTxSpeed;
            tvTraffic.setText(rxSpeed < 1000 && txSpeed < 1000 ? ""
                    : "\u2193 " + Units.speed(this, rxSpeed)
                    + "   \u2191 " + Units.speed(this, txSpeed));
            tvSession.setText(getString(R.string.session_line,
                    Units.bytes(this, SeVpnService.sRx),
                    Units.bytes(this, SeVpnService.sTx)));
        } else {
            tvTraffic.setText("");
            tvSession.setText("");
        }
        // B5: the event pane belongs to the session, not to the CONNECTED
        // state. It used to update only while a tunnel was up, so the first
        // failed connect left it empty (or showing the previous session's
        // lines). Refresh on every state change, and once a second while the
        // tunnel is up so fresh lines keep arriving.
        if (panelEvents != null && panelEvents.getVisibility() == View.VISIBLE
                && tvEvents != null && (st != lastPanelState || st == SeVpnService.STATE_CONNECTED)) {
            lastPanelState = st;
            tvEvents.setText(LogSink.read(60));
        }

        boolean busy = st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_DISCONNECTING;
        boolean locked = isLocked();
        // B2: the label and the action both follow one rule - "Disconnect"
        // belongs to the profile the tunnel runs for. With another profile on
        // screen the button offers a connect, and requestConnect() asks before
        // it replaces the live tunnel (PROF-12).
        Profile shown = Profiles.load(this, shownId);
        boolean configured = shown.server != null && !shown.server.trim().isEmpty();
        // The profile name belongs in the action only where the button is wide
        // enough to hold it: on a phone the same name is one line below, so the
        // button keeps the plain verb instead of clipping mid-word.
        boolean wide = tv || getResources().getConfiguration().smallestScreenWidthDp >= 600;
        if (showingLiveProfile()) {
            btnPower.setText(wide
                    ? getString(R.string.action_disconnect_named, shown.name)
                    : getString(R.string.action_disconnect));
        } else if (configured) {
            btnPower.setText(wide
                    ? getString(R.string.action_connect_named, shown.name)
                    : getString(R.string.action_connect));
        } else {
            btnPower.setText(R.string.action_setup_profile);
        }
        btnPower.setEnabled(!busy);
        // "Edit" is always available: a live profile opens read-only, and the
        // reason is written on that screen - the tunnel is never dropped to edit.
        btnSave.setText(R.string.action_edit);
        btnSave.setEnabled(true);
        btnSave.setAlpha(1f);
        btnDelete.setEnabled(!locked);
        btnDelete.setAlpha(locked ? 0.4f : 1f);
        tvLockHint.setVisibility(View.GONE);
        renderFilterWarning();
        if (tv && !btnPower.isEnabled() && btnPower.isFocused()) {
            btnSave.requestFocus();
        }
        renderMcpLine();
    }

    /**
     * PAR-15: the service counted the per-app entries that did not make it into
     * the filter (invisible to PackageManager, or the whole filter threw). The
     * tunnel stays up - a tunnel without a filter is still useful - but the user
     * must see that the setting did not take effect.
     */
    private void renderFilterWarning() {
        if (tvFilterWarn == null) {
            return;
        }
        int dropped = SeVpnService.sFilterDropped;
        int total = SeVpnService.sFilterTotal;
        String line = null;
        if (SeVpnService.sFilterFailed) {
            // B4: the filter was refused as a whole; "N of N" read as if only
            // a part of the list had been lost
            line = getString(R.string.app_filter_failed);
        } else if (dropped > 0 && total > 0) {
            // the count of entries that did NOT make it, not the remainder
            line = getString(R.string.app_filter_warn, dropped, total);
        }

        tvFilterWarn.setVisibility(line == null ? View.GONE : View.VISIBLE);
        if (line != null) {
            tvFilterWarn.setText(line);
        }
    }

    /** Last tunnel state the tablet event pane was rendered for (B5). */
    private int lastPanelState = -1;
    private Intent consentCommand;

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putParcelable("consentCommand", consentCommand);
    }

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
            refreshSummary();
            refreshProfileSpinner();
            return;
        }
        int rev = ConfigServer.revision();
        if (rev != seenRevision) {
            seenRevision = rev;
            refreshSummary();
            toast(getString(R.string.toast_updated));
            LogSink.i(TAG, "overview refreshed after an external change, revision " + rev);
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
        // The overview has one primary action: focus it, so the first OK on a
        // remote does the obvious thing. The request must be posted - at this
        // point the view tree is measured but not laid out yet, and an
        // immediate requestFocus() silently loses to the first focusable view
        // (the profile spinner), which then swallows DPAD_CENTER as "open list".
        btnPower.post(() -> {
            if (!btnPower.requestFocus()) {
                LogSink.i(TAG, "dpad: the power button refused focus");
            }
        });
    }

    /**
     * T4: automation hooks are opt-in.
     *
     * <p>The activity is exported (a launcher), so extras can come from any app
     * on the device. Opening the QR listener or starting a diagnostics run must
     * therefore be an explicit decision by the owner: a debug build, or a
     * release build where {@code --ez automation on} was passed once and is
     * written to the settings. {@code --ez automation off} revokes it again.
     */
    /** Tunnel state the profile card was filled for (address appears on connect). */
    private int lastCardState = -1;
    private boolean automationAllowed;

    /** Resolves the automation extras once per delivered intent. */
    private void resolveAutomation(Intent intent) {
        automationAllowed = evaluateAutomation(intent);
    }

    private boolean evaluateAutomation(Intent intent) {
        if (intent == null) {
            return false;
        }
        // Exported launch intents are not evidence of local consent.
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    /** {@code am start ... --ez qr true} / {@code --ez diag true} for scripted runs. */
    /** Reads the current intent and opens whatever screen it asks for. */
    private void maybeDispatchExtras() {
        resolveAutomation(getIntent());
        maybeOpenQr(getIntent());
    }

    private void maybeOpenQr(Intent intent) {
        if (intent == null) {
            return;
        }
        boolean automation = automationAllowed;
        if (!automation && (intent.getBooleanExtra("qr", false)
                || intent.getBooleanExtra("diag", false))) {
            LogSink.w(TAG, "automation extras ignored: debug build required");
        }
        // Automation hook (QR-12): works on every form factor; the visible
        // QR button itself stays TV-only (UI-12). Only when hooks are allowed.
        if (automation && intent.getBooleanExtra("qr", false)) {
            intent.removeExtra("qr");
            startActivity(new Intent(this, QrActivity.class));
        }
        if (automation && intent.getBooleanExtra("diag", false)) {
            intent.removeExtra("diag");
            startActivity(new Intent(this, DiagnosticsActivity.class));
        }
        // The two nested screens are not exported (correctly), so a scripted
        // run reaches them through the same opt-in gate as the other hooks.
        if (automation && intent.getBooleanExtra("editor", false)) {
            intent.removeExtra("editor");
            openEditor();
        }
        if (automation && intent.getBooleanExtra("extended", false)) {
            intent.removeExtra("extended");
            Intent ext = new Intent(this, ExtendedParamsActivity.class);
            ext.putExtra("profile", shownId);
            startActivity(ext);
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
        // a second `am start` lands here, not in onCreate: keep the test hooks
        // (and the QR page) working when the screen is already up
        maybeDispatchExtras();
        handleAutoTest(intent);
    }

    /**
     * Headless link test for scripted runs:
     * {@code am start -n <pkg>/.MainActivity --es autotest 10.10.8.102}
     */
    private void handleAutoTest(Intent intent) {
        // T4: a test that runs through the user's tunnel is a network action:
        // it needs the same explicit opt-in as the other hooks.
        if (!automationAllowed) {
            return;
        }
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
            // The home card already shows the last failure; full logs belong in Diagnostics.
            panelEvents.setVisibility(View.GONE);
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