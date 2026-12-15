package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Extended parameters (TO-1..TO-16): routing modes, per-app membership, the
 * IPv6 block and the adapter MAC - one screen, everything stored in the
 * profile. A separate screen rather than a dialog: on a TV and on a 360dp
 * phone a dialog does not fit, and the sections need scroll + D-pad order.
 *
 * <p>Save is explicit: the screen validates (TO-7 empty "only" list, PAR-8
 * empty allow list), stores via {@link Profiles}, and when the saved profile
 * owns the live tunnel offers an immediate reconnect (PAR-9). Fields changed
 * here apply on the next connect - the screen never tears a tunnel down by
 * itself.
 */
public class ExtendedParamsActivity extends Activity {

    private static final int REQ_APPS = 1;
    private static final String TAG = "Extended";

    private boolean tv;
    private Profile p;
    private boolean nestedDraft;
    private long openedRevision;
    /** What the live tunnel was built with (snapshot at open), for PAR-9. */
    private int liveRoutingMode, liveAppMode;
    private String liveInclude4, liveExclude4, liveAppsAllow, liveAppsBlock;

    private RadioGroup rgRouting, rgApps;
    private EditText etInc4, etExc4;
    private TextView tvInc4, tvExc4, tvAppsCount, tvMac, tvErr, tvAppsHint;
    private CheckBox cbIpv6, cbMacRandom;
    private LinearLayout blockIpv6;
    private EditText etIpv6Addr, etIpv6Prefix, etIpv6Gw, etIpv6Dns1, etIpv6Dns2,
            etInc6, etExc6;
    private TextView tvIpv6Note;
    /** Dead channel recovery: window, cooldown, attempts per dead streak. */
    private EditText etDeadWindow, etDeadCooldown, etDeadHeals;
    /** T1: how the server certificate is checked. */
    private RadioGroup rgTls;
    private EditText etTlsPin;
    private TextView tvTlsNote;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemePref.wrap(LocaleHelper.wrapCurrent(base)));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemePref.themeId(this));
        super.onCreate(savedInstanceState);
        LogSink.init(this);
        tv = isTelevision();
        String id = getIntent() != null ? getIntent().getStringExtra("profile") : null;
        if (id == null) id = Profiles.activeId(this);
        if (!Profiles.ids(this).contains(id)) { finish(); return; }
        Profile block = (Profile) getIntent().getSerializableExtra("extended");
        nestedDraft = block != null;
        Profile retained = (Profile) getLastNonConfigurationInstance();
        if (savedInstanceState != null && retained == null) { finish(); return; }
        p = retained != null ? retained : nestedDraft ? block : Profiles.load(this, id);
        p.id = id;
        openedRevision = nestedDraft ? getIntent().getLongExtra("revision", -1L) : p.storedRevision;
        rememberLive();

        ScrollView scroller = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(8), dp(10), dp(12));
        scroller.addView(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_routing)));
        buildRouting(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_apps)));
        buildApps(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_ipv6)));
        buildIpv6(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_tls)));
        buildTls(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_identity)));
        buildIdentity(root);

        root.addView(sectionTitle(getString(R.string.ext_sec_dead)));
        buildDeadChannel(root);

        tvErr = new TextView(this);
        tvErr.setTextSize(11);
        tvErr.setTextColor(Pal.c(this, R.attr.pal_err));
        tvErr.setVisibility(View.GONE);
        root.addView(tvErr);

        Button btnSave = new Button(this);
        btnSave.setText(R.string.action_save);
        btnSave.setAllCaps(false);
        btnSave.setBackgroundResource(R.drawable.btn_bg);
        btnSave.setTextColor(Pal.c(this, R.attr.pal_text_value));
        btnSave.setTextSize(13);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        slp.topMargin = dp(12);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(v -> save());
        root.addView(btnSave);

        TextView applies = caption();
        applies.setText(R.string.ext_applies);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(4);
        applies.setLayoutParams(alp);
        root.addView(applies);

        setContentView(scroller);
        Insets.apply(this, scroller, null, scroller);
        load();
        syncUi();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        if (p != null && rgTls != null) store();
        return p;
    }

    private void rememberLive() {
        liveRoutingMode = p.routingMode;
        liveAppMode = p.appMode;
        liveInclude4 = p.include4;
        liveExclude4 = p.exclude4;
        liveAppsAllow = p.appsAllow;
        liveAppsBlock = p.appsBlock;
    }

    /** True when the saved settings differ from what the live tunnel runs with. */
    private boolean changedForLiveTunnel() {
        return SeVpnService.busy() && p.id.equals(SeVpnService.profileId())
                && (p.routingMode != liveRoutingMode
                || !p.include4.equals(liveInclude4) || !p.exclude4.equals(liveExclude4)
                || p.appMode != liveAppMode
                || !p.appsAllow.equals(liveAppsAllow) || !p.appsBlock.equals(liveAppsBlock));
    }

    // ------------------------------------------------------------- sections

    private TextView sectionTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(Pal.c(this, R.attr.pal_text_dim));
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(2);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView caption() {
        TextView t = new TextView(this);
        t.setTextSize(10);
        t.setTextColor(Pal.c(this, R.attr.pal_text_dim2));
        return t;
    }

    private LinearLayout cell(View body, int weight) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(2), dp(1), dp(2), dp(1));
        cell.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cell.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight));
        return cell;
    }

    private LinearLayout row(View... cells) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        for (View c : cells) {
            row.addView(c);
        }
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private LinearLayout column(View... views) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        for (View v : views) {
            col.addView(v, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return col;
    }

    private EditText listField() {
        EditText et = new EditText(this);
        et.setTextSize(13);
        et.setSingleLine(true);
        et.setBackgroundResource(R.drawable.field_bg);
        et.setTextColor(Pal.c(this, R.attr.pal_text));
        et.setHintTextColor(Pal.c(this, R.attr.pal_text_dim3));
        et.setPadding(dp(6), 0, dp(6), 0);
        et.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(400)});
        if (tv) {
            FieldMode.bind(et, getString(R.string.pad_title_splitnet), FieldMode.CIDR, 400);
        } else {
            FieldMode.bindTouch(et, InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
        et.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        return et;
    }

    private CheckBox check(String text) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setTextSize(12);
        cb.setTextColor(Pal.c(this, R.attr.pal_text_alt));
        cb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cb.setMinHeight(dp(34));
        cb.setPadding(0, 0, 0, 0);
        return cb;
    }

    private RadioButton radio(String text) {
        RadioButton rb = new RadioButton(this);
        rb.setText(text);
        rb.setTextSize(12);
        rb.setTextColor(Pal.c(this, R.attr.pal_text_alt));
        rb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_radio));
        return rb;
    }

    private void buildRouting(LinearLayout root) {
        rgRouting = new RadioGroup(this);
        rgRouting.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbAll = radio(getString(R.string.ext_route_all));
        RadioButton rbOnly = radio(getString(R.string.ext_route_only));
        RadioButton rbExcept = radio(getString(R.string.ext_route_except));
        rgRouting.addView(rbAll, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgRouting.addView(rbOnly, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgRouting.addView(rbExcept, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rbAll.setId(R.id.rb_route_all);
        rbOnly.setId(R.id.rb_route_only);
        rbExcept.setId(R.id.rb_route_except);
        rgRouting.setOnCheckedChangeListener((g, i) -> syncUi());
        root.addView(rgRouting);

        tvInc4 = caption();
        tvInc4.setText(R.string.ext_inc4_label);
        etInc4 = listField();
        etInc4.setHint(R.string.ext_inc4_hint);
        tvExc4 = caption();
        tvExc4.setText(R.string.ext_exc4_label);
        etExc4 = listField();
        etExc4.setHint(R.string.ext_exc4_hint);

        TextView example = caption();
        example.setText(R.string.ext_list_example);

        root.addView(column(tvInc4, etInc4, tvExc4, etExc4, example));

        // known ROM quirk: the split was requested but the ROM routes everything
        if (PlatformNotes.forcesFullTunnel(this)) {
            TextView forced = caption();
            forced.setText(R.string.platform_full_tunnel);
            forced.setTextColor(Pal.c(this, R.attr.pal_warn));
            root.addView(forced);
        }
    }

    private void buildApps(LinearLayout root) {
        rgApps = new RadioGroup(this);
        rgApps.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbOff = radio(getString(R.string.ext_apps_off));
        RadioButton rbAllow = radio(getString(R.string.ext_apps_only));
        RadioButton rbBlock = radio(getString(R.string.ext_apps_except));
        rbOff.setId(R.id.rb_apps_off);
        rbAllow.setId(R.id.rb_apps_allow);
        rbBlock.setId(R.id.rb_apps_block);
        rgApps.addView(rbOff, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgApps.addView(rbAllow, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgApps.addView(rbBlock, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgApps.setOnCheckedChangeListener((g, i) -> syncUi());
        root.addView(rgApps);

        tvAppsCount = caption();

        Button btnApps = new Button(this);
        btnApps.setText(R.string.ext_pick_apps);
        btnApps.setAllCaps(false);
        btnApps.setTextSize(12);
        btnApps.setBackgroundResource(R.drawable.btn_bg);
        btnApps.setTextColor(Pal.c(this, R.attr.pal_text_value));
        btnApps.setOnClickListener(v -> openPicker());
        root.addView(btnApps, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        tvAppsHint = caption();
        tvAppsHint.setText(R.string.ext_apps_hint);
        root.addView(column(tvAppsCount, tvAppsHint));
    }

    private void buildIpv6(LinearLayout root) {
        cbIpv6 = check(getString(R.string.ext_ipv6_toggle));
        cbIpv6.setOnCheckedChangeListener((v, on) -> syncUi());
        root.addView(cbIpv6);

        tvIpv6Note = caption();
        tvIpv6Note.setText(R.string.ext_ipv6_engine_note);
        tvIpv6Note.setTextColor(Pal.c(this, R.attr.pal_warn));
        root.addView(tvIpv6Note);

        etIpv6Addr = v6Field(R.string.hint_ip);
        etIpv6Prefix = v6Field(R.string.ext_ipv6_prefix_hint);
        etIpv6Prefix.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (tv) {
            FieldMode.bind(etIpv6Prefix, getString(R.string.ext_ipv6_prefix_hint),
                    FieldMode.NUM, 3);
        } else {
            FieldMode.bindTouch(etIpv6Prefix, InputType.TYPE_CLASS_NUMBER);
        }
        etIpv6Gw = v6Field(R.string.hint_gateway);
        etIpv6Dns1 = v6Field(R.string.ext_ipv6_dns1_hint);
        etIpv6Dns2 = v6Field(R.string.ext_ipv6_dns2_hint);
        etInc6 = v6Field(R.string.ext_inc6_hint);
        etExc6 = v6Field(R.string.ext_exc6_hint);

        blockIpv6 = column(etIpv6Addr, etIpv6Prefix, etIpv6Gw,
                etIpv6Dns1, etIpv6Dns2, etInc6, etExc6);
        for (EditText et : ipv6Fields()) {
            et.setEnabled(false);   // no engine FFI yet (TO-11): stored, not applied
            et.setAlpha(0.4f);
        }
        blockIpv6.setVisibility(View.GONE);
        root.addView(blockIpv6);
    }

    /** One disabled-for-now IPv6 field (TO-11: engine release pending). */
    private EditText v6Field(int hint) {
        EditText et = listField();
        et.setHint(hint);
        return et;
    }

    private EditText[] ipv6Fields() {
        return new EditText[]{etIpv6Addr, etIpv6Prefix, etIpv6Gw, etIpv6Dns1, etIpv6Dns2,
                etInc6, etExc6};
    }

    /**
     * T1: server authentication. Encryption alone says nothing about *who*
     * answers, so the profile decides how the peer is proven: nothing (the
     * historical behaviour), the CA chain plus the name/IP from the profile,
     * or one pinned SHA-256 fingerprint of the server certificate - the normal
     * choice for a self-signed home hub.
     */
    private void buildTls(LinearLayout root) {
        rgTls = new RadioGroup(this);
        rgTls.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbOff = radio(getString(R.string.ext_tls_off));
        rbOff.setId(R.id.rb_tls_off);
        RadioButton rbVerify = radio(getString(R.string.ext_tls_verify));
        rbVerify.setId(R.id.rb_tls_verify);
        RadioButton rbPin = radio(getString(R.string.ext_tls_pin));
        rbPin.setId(R.id.rb_tls_pin);
        rgTls.addView(rbOff, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgTls.addView(rbVerify, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgTls.addView(rbPin, new RadioGroup.LayoutParams(0, dp(34), 1f));
        rgTls.setOnCheckedChangeListener((g, id) -> syncTlsUi());
        root.addView(rgTls);

        etTlsPin = listField();
        etTlsPin.setHint(R.string.ext_tls_pin_hint);

        root.addView(column(cap(getString(R.string.ext_tls_pin)), etTlsPin));

        tvTlsNote = caption();
        root.addView(tvTlsNote);
    }

    private void syncTlsUi() {
        if (rgTls == null || etTlsPin == null) {
            return;
        }
        boolean pin = rgTls.getCheckedRadioButtonId() == R.id.rb_tls_pin;
        etTlsPin.setEnabled(pin);
        etTlsPin.setAlpha(pin ? 1f : 0.4f);
        boolean capable = SeNative.supportsTlsTrust();
        if (!capable) {
            // no silent degradation: the switch exists, the engine cannot honour it
            tvTlsNote.setText(R.string.ext_tls_engine_old);
            tvTlsNote.setTextColor(Pal.c(this, R.attr.pal_warn));
        } else if (rgTls.getCheckedRadioButtonId() == R.id.rb_tls_off) {
            tvTlsNote.setText(R.string.ext_tls_off_hint);
            tvTlsNote.setTextColor(Pal.c(this, R.attr.pal_text_dim2));
        } else {
            tvTlsNote.setText(R.string.ext_tls_hint);
            tvTlsNote.setTextColor(Pal.c(this, R.attr.pal_text_dim2));
        }
    }

    private void buildIdentity(LinearLayout root) {
        cbMacRandom = check(getString(R.string.ext_mac_random));
        root.addView(cbMacRandom);

        tvMac = caption();
        root.addView(tvMac);

        Button btnNewMac = new Button(this);
        btnNewMac.setText(R.string.ext_mac_new);
        btnNewMac.setAllCaps(false);
        btnNewMac.setTextSize(12);
        btnNewMac.setBackgroundResource(R.drawable.btn_bg);
        btnNewMac.setTextColor(Pal.c(this, R.attr.pal_text_value));
        btnNewMac.setOnClickListener(v -> {
            p.innerMac = Profile.generateMac();
            renderMac();
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        mlp.topMargin = dp(2);
        btnNewMac.setLayoutParams(mlp);
        root.addView(btnNewMac);
    }

    /**
     * Dead channel recovery (LIFE-12/13): a tunnel that stays connected and
     * receives nothing for {@code window} seconds is reconnected, no more often
     * than every {@code cooldown}, at most {@code attempts} times per streak.
     * Three numbers, one row - the same moment a person tunes a profile.
     */
    private void buildDeadChannel(LinearLayout root) {
        etDeadWindow = numberField();
        etDeadCooldown = numberField();
        etDeadHeals = numberField();
        root.addView(row(
                cell(column(cap(getString(R.string.ext_dead_window)), etDeadWindow), 1),
                cell(column(cap(getString(R.string.ext_dead_cooldown)), etDeadCooldown), 1),
                cell(column(cap(getString(R.string.ext_dead_heals)), etDeadHeals), 1)));
        TextView hint = caption();
        hint.setText(R.string.ext_dead_hint);
        root.addView(hint);
    }

    /** A short numeric field; on the TV it opens the NumPad like the other numbers. */
    private EditText numberField() {
        EditText et = listField();
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(4)});
        if (tv) {
            FieldMode.bind(et, getString(R.string.ext_sec_dead), FieldMode.NUM, 4);
        }
        return et;
    }

    private TextView cap(String s) {
        TextView t = caption();
        t.setText(s);
        return t;
    }

    private static int num(EditText et, int fallback, int lo, int hi) {
        try {
            int v = Integer.parseInt(et.getText().toString().trim());
            return Math.max(lo, Math.min(hi, v));
        } catch (Exception e) {
            return fallback;
        }
    }

    // ---------------------------------------------------------- load / store

    private void load() {
        rgRouting.check(p.routingMode == Profile.ROUTE_ONLY ? R.id.rb_route_only
                : p.routingMode == Profile.ROUTE_EXCEPT ? R.id.rb_route_except : R.id.rb_route_all);
        etInc4.setText(p.include4);
        etExc4.setText(p.exclude4);
        rgApps.check(p.appMode == Profile.APP_ALLOW ? R.id.rb_apps_allow
                : p.appMode == Profile.APP_BLOCK ? R.id.rb_apps_block : R.id.rb_apps_off);
        cbIpv6.setChecked(p.ipv6);
        etIpv6Addr.setText(p.ipv6Addr);
        etIpv6Prefix.setText(String.valueOf(p.ipv6Prefix));
        etIpv6Gw.setText(p.ipv6Gw);
        etIpv6Dns1.setText(p.ipv6Dns1);
        etIpv6Dns2.setText(p.ipv6Dns2);
        etInc6.setText(p.include6);
        etExc6.setText(p.exclude6);
        rgTls.check(p.tlsMode == Profile.TLS_VERIFY ? R.id.rb_tls_verify
                : p.tlsMode == Profile.TLS_PIN ? R.id.rb_tls_pin : R.id.rb_tls_off);
        etTlsPin.setText(p.tlsPin);
        cbMacRandom.setChecked(p.randomMacPerConnect);
        renderMac();
        etDeadWindow.setText(String.valueOf(p.deadWindowSec));
        etDeadCooldown.setText(String.valueOf(p.deadCooldownSec));
        etDeadHeals.setText(String.valueOf(p.deadMaxHeals));
    }

    /** Reads the widgets into {@link #p} without touching storage. */
    private void store() {
        int route = rgRouting.getCheckedRadioButtonId();
        p.routingMode = route == R.id.rb_route_only ? Profile.ROUTE_ONLY
                : route == R.id.rb_route_except ? Profile.ROUTE_EXCEPT : Profile.ROUTE_ALL;
        p.include4 = etInc4.getText().toString().trim();
        p.exclude4 = etExc4.getText().toString().trim();
        int apps = rgApps.getCheckedRadioButtonId();
        p.appMode = apps == R.id.rb_apps_allow ? Profile.APP_ALLOW
                : apps == R.id.rb_apps_block ? Profile.APP_BLOCK : Profile.APP_OFF;
        p.ipv6 = cbIpv6.isChecked();
        p.ipv6Addr = etIpv6Addr.getText().toString().trim();
        try {
            p.ipv6Prefix = Math.max(0, Math.min(128,
                    Integer.parseInt(etIpv6Prefix.getText().toString().trim())));
        } catch (Exception e) {
            p.ipv6Prefix = 64;
        }
        p.ipv6Gw = etIpv6Gw.getText().toString().trim();
        p.ipv6Dns1 = etIpv6Dns1.getText().toString().trim();
        p.ipv6Dns2 = etIpv6Dns2.getText().toString().trim();
        p.include6 = etInc6.getText().toString().trim();
        p.exclude6 = etExc6.getText().toString().trim();
        p.randomMacPerConnect = cbMacRandom.isChecked();
        int tls = rgTls.getCheckedRadioButtonId();
        p.tlsMode = tls == R.id.rb_tls_verify ? Profile.TLS_VERIFY
                : tls == R.id.rb_tls_pin ? Profile.TLS_PIN : Profile.TLS_NONE;
        String rawPin = etTlsPin.getText().toString().trim();
        String pin = ServerTrust.pin(rawPin);
        p.tlsPin = pin != null ? pin : rawPin;
        p.deadWindowSec = num(etDeadWindow, p.deadWindowSec, 10, 600);
        p.deadCooldownSec = num(etDeadCooldown, p.deadCooldownSec, 10, 1800);
        p.deadMaxHeals = num(etDeadHeals, p.deadMaxHeals, 1, 10);
    }

    private void renderMac() {
        String mac = p.innerMac.isEmpty() ? getString(R.string.ext_mac_none) : p.innerMac;
        tvMac.setText(getString(R.string.ext_mac_current, mac));
    }

    // ------------------------------------------------------------------ sync

    private void syncUi() {
        int route = rgRouting.getCheckedRadioButtonId();
        boolean only = route == R.id.rb_route_only;
        boolean except = route == R.id.rb_route_except;
        etInc4.setEnabled(only);
        etInc4.setAlpha(only ? 1f : 0.4f);
        tvInc4.setTextColor(Pal.c(this, only ? R.attr.pal_text_dim2 : R.attr.pal_text_dim3));
        etExc4.setEnabled(except);
        etExc4.setAlpha(except ? 1f : 0.4f);
        tvExc4.setTextColor(Pal.c(this, except ? R.attr.pal_text_dim2 : R.attr.pal_text_dim3));

        if (rgApps != null) {
            int apps = rgApps.getCheckedRadioButtonId();
            if (apps == R.id.rb_apps_allow) {
                tvAppsCount.setText(getString(R.string.ext_apps_chosen,
                        NetLists.splitPackages(p.appsAllow).size()));
                tvAppsCount.setVisibility(View.VISIBLE);
            } else if (apps == R.id.rb_apps_block) {
                tvAppsCount.setText(getString(R.string.ext_apps_chosen,
                        NetLists.splitPackages(p.appsBlock).size()));
                tvAppsCount.setVisibility(View.VISIBLE);
            } else {
                tvAppsCount.setVisibility(View.GONE);
            }
        }
        blockIpv6.setVisibility(cbIpv6.isChecked() ? View.VISIBLE : View.GONE);
        syncTlsUi();
    }

    private void openPicker() {
        store();
        Intent i = new Intent(this, AppPickerActivity.class);
        i.putExtra("mode", p.appMode == Profile.APP_BLOCK ? "block" : "allow");
        i.putExtra("allow", p.appsAllow);
        i.putExtra("block", p.appsBlock);
        i.putExtra("autoAllow", p.autoAllow);
        i.putExtra("autoBlock", p.autoBlock);
        startActivityForResult(i, REQ_APPS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_APPS && resultCode == RESULT_OK && data != null) {
            p.appsAllow = data.getStringExtra("allow");
            p.appsBlock = data.getStringExtra("block");
            p.autoAllow = data.getStringExtra("autoAllow");
            p.autoBlock = data.getStringExtra("autoBlock");
            syncUi();
        }
    }

    // ------------------------------------------------------------------ save

    private void save() {
        store();
        if (p.tlsMode == Profile.TLS_PIN && ServerTrust.pin(p.tlsPin) == null) {
            etTlsPin.requestFocus();
            showErr(getString(R.string.tls_bad_pin));
            return;
        }
        List<String> bad = new ArrayList<>();
        List<NetLists.Cidr> inc = NetLists.parse(p.include4, bad);
        List<NetLists.Cidr> exc = NetLists.parse(p.exclude4, bad);
        etInc4.setBackgroundResource(bad.isEmpty()
                ? R.drawable.field_bg : R.drawable.field_bg_err);
        etExc4.setBackgroundResource(bad.isEmpty()
                ? R.drawable.field_bg : R.drawable.field_bg_err);

        if (p.routingMode == Profile.ROUTE_ONLY && inc.isEmpty()) {
            showErr(getString(R.string.ext_err_empty_only));
            return;
        }
        if (p.appMode == Profile.APP_ALLOW
                && NetLists.splitPackages(p.appsAllow).isEmpty()) {
            showErr(getString(R.string.ext_err_empty_allow));
            return;
        }
        if (!bad.isEmpty()) {
            showErr(getString(R.string.ext_err_bad_cidr,
                    android.text.TextUtils.join(", ", bad)));
            return;
        }
        hideErr();
        synchronized (Profiles.class) {
            if (!Profiles.ids(this).contains(p.id) || Profiles.revision(this, p.id) != openedRevision) {
                showErr(getString(R.string.web_err_save)); return;
            }
            if (nestedDraft) {
                if (Profiles.live(p.id)) { showErr(getString(R.string.editor_locked)); return; }
                setResult(RESULT_OK, new Intent().putExtra("extended", p));
                finish();
                return;
            }
            // Standalone Extended may edit the live profile and offer reconnect below.
            if (!Profiles.save(this, p)) { showErr(getString(R.string.web_err_save)); return; }
        }
        LogSink.i(TAG, "extended saved: " + p.describe());
        offerReconnect();
    }

    /** PAR-9: changed routing/apps for the live tunnel -> reconnect now / later. */
    private void offerReconnect() {
        if (!changedForLiveTunnel()) {
            done();
            return;
        }
        final Intent command = SeVpnService.connectIntent(this, p.id, p.storedRevision, p.id);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ext_reconnect_title)
                .setMessage(R.string.ext_reconnect_text)
                .setPositiveButton(R.string.ext_reconnect_now, (d, w) -> {
                    startService(command);
                    done();
                })
                .setNegativeButton(R.string.ext_reconnect_later, (d, w) -> done())
                .setCancelable(false)
                .show();
    }

    private void done() {
        setResult(RESULT_OK);
        finish();
    }

    private void showErr(String msg) {
        tvErr.setText(msg);
        tvErr.setVisibility(View.VISIBLE);
    }

    private void hideErr() {
        tvErr.setVisibility(View.GONE);
    }

    // ---------------------------------------------------------------- helpers

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean isTelevision() {
        UiModeManager umm = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null
                && umm.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
    }
}