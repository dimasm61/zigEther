package io.github.dimasm61.zigether;

import android.app.Activity;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.QwertyKeyListener;
import android.text.method.TextKeyListener;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The profile form as a compact grid: a small caption above every field, a pale
 * example inside an empty one, and a history button glued to the six fields
 * whose values are worth re-using.
 *
 * <p>Built in code rather than in XML because the column count is part of the
 * layout contract (README 5): five cells per row on TV, tablet and phone
 * landscape, two on a phone in portrait. One tree, one set of view ids, one
 * dirty-check for the whole form.
 */
final class FormGrid {

    /** Certificate pickers are owned by the activity (file chooser). */
    interface Host {
        void onPickCert(boolean isCert);

        /** Called on every keystroke in the name field (Save enable + spinner). */
        void onFormChanged();

        /** Opens the Extended parameters screen (TO-1). */
        void onOpenExtended();
    }

    private static final int FIELD_H = 34;

    private static final int[] AUTH_MODES = {
            Profile.AUTH_ANONYMOUS, Profile.AUTH_PASSWORD, Profile.AUTH_CERT};

    private final Activity a;
    private final boolean tv;
    private final boolean narrow;
    private final Host host;
    private final LinearLayout root;
    private final List<HistoryButton> historyButtons = new ArrayList<HistoryButton>();

    EditText etName, etServer, etPort, etUser, etPass, etHub;
    EditText etStaticIp, etStaticMask, etStaticGw, etDns, etMaxConn, etMtu;
    RadioGroup rgIpMode;
    RadioButton rbDhcp, rbStatic;
    CheckBox cbHalf, cbCompress, cbUdp, cbReconnect, cbAutoconnect;
    Spinner spAuth;
    TextView tvAuthHint, tvCert, tvKey, tvNameError;
    View rowCert, containerTunnel;
    Button btnTunnel, btnExtended;
    TextView tvExtSummary;

    private boolean locked;

    private static final class HistoryButton {
        Button button;
        String key;
        EditText primary;
        EditText port;      // only the server field pairs a host with a port
    }

    FormGrid(Activity a, boolean tv, boolean narrow, Host host) {
        this.a = a;
        this.tv = tv;
        this.narrow = narrow;
        this.host = host;
        this.root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(2), dp(8), dp(4));
    }

    // ------------------------------------------------------------------ build

    View build() {
        if (narrow) {
            buildNarrow();
        } else {
            buildWide();
        }
        applyImeOrder();
        syncAuthUi();
        syncIpModeUi();
        syncTunnelLabel(false);
        refreshHistory();
        return root;
    }

    /**
     * UI-20: the IME "Next" action follows this explicit chain instead of the
     * directional focus search, which skipped a field sitting in the same row
     * to the right. The order is the visual one, top to bottom, left to right,
     * and is identical in buildWide() and buildNarrow(); the tunnel numbers
     * close the chain with actionDone. TV is excluded: there the fields never
     * show the system IME (bindTextPad), so the D-pad order stays untouched.
     */
    private void applyImeOrder() {
        if (tv) {
            return;
        }
        List<EditText> chain = new ArrayList<EditText>();
        for (EditText et : new EditText[]{etName, etServer, etPort, etHub, etUser, etPass,
                etStaticIp, etStaticMask, etStaticGw, etDns, etMaxConn, etMtu}) {
            if (et != null) {
                chain.add(et);
            }
        }
        for (int i = 0; i < chain.size(); i++) {
            EditText et = chain.get(i);
            if (i == chain.size() - 1) {
                et.setImeOptions(EditorInfo.IME_ACTION_DONE);
            } else {
                et.setImeOptions(EditorInfo.IME_ACTION_NEXT);
                et.setNextFocusForwardId(chain.get(i + 1).getId());
            }
        }
    }

    /** README 5 - landscape TV/tablet/phone: up to five cells per row. */
    private void buildWide() {
        addRow(nameCell(1),
                cellCaption(R.string.hint_server_short, serverRow(), 2),
                cellCaption(R.string.hint_hub, historyField(AppPrefs.H_HUB,
                        etHub = text(R.id.et_hub, R.string.pad_title_hub, "VPN", 32)), 1));

        addRow(cellCaption(R.string.lbl_auth, authBlock(), 1),
                cellCaption(R.string.hint_login, etUser = text(R.id.et_user,
                        R.string.pad_title_login, "", 60), 1),
                cellCaption(R.string.hint_password, passBlock(), 1));

        rowCert = addRow(cellCaption(R.string.lbl_auth_cert, certBlock(), 3));
        rowCert.setVisibility(View.GONE);

        addRow(cellCaption(0, cbAutoconnect = check(R.id.cb_autoconnect,
                        R.string.cb_autoconnect), 1),
                cellCaption(0, cbReconnect = check(R.id.cb_reconnect, R.string.cb_reconnect), 1),
                cellCaption(0, ipModeBlock(), 1));

        addRow(cellCaption(R.string.hint_ip, historyField(AppPrefs.H_IP,
                        etStaticIp = ipField(R.id.et_static_ip)), 1),
                cellCaption(R.string.hint_mask, historyField(AppPrefs.H_MASK,
                        etStaticMask = ipField(R.id.et_static_mask)), 1),
                cellCaption(R.string.hint_gateway, historyField(AppPrefs.H_GW,
                        etStaticGw = ipField(R.id.et_static_gw)), 1),
                cellCaption(R.string.hint_dns_auto, historyField(AppPrefs.H_DNS,
                        etDns = text(R.id.et_dns, R.string.pad_title_dns, "", 60)), 1));

        addRow(cellCaption(0, tunnelToggle(), 4));
    }

    /** Phone portrait: two cells per row, the address pair on its own line. */
    private void buildNarrow() {
        addRow(nameCell(1));
        addRow(cellCaption(R.string.hint_server_short, serverRow(), 1));
        addRow(cellCaption(R.string.hint_hub, historyField(AppPrefs.H_HUB,
                etHub = text(R.id.et_hub, R.string.pad_title_hub, "VPN", 32)), 1));
        addRow(cellCaption(R.string.lbl_auth, authBlock(), 1));
        addRow(cellCaption(R.string.hint_login, etUser = text(R.id.et_user,
                        R.string.pad_title_login, "", 60), 1),
                cellCaption(R.string.hint_password, passBlock(), 1));
        rowCert = addRow(cellCaption(R.string.lbl_auth_cert, certBlock(), 2));
        rowCert.setVisibility(View.GONE);
        addRow(cellCaption(0, cbAutoconnect = check(R.id.cb_autoconnect,
                        R.string.cb_autoconnect), 1),
                cellCaption(0, cbReconnect = check(R.id.cb_reconnect, R.string.cb_reconnect), 1));
        addRow(cellCaption(R.string.lbl_mode, ipModeBlock(), 1));
        addRow(cellCaption(R.string.hint_ip, historyField(AppPrefs.H_IP,
                        etStaticIp = ipField(R.id.et_static_ip)), 1),
                cellCaption(R.string.hint_mask, historyField(AppPrefs.H_MASK,
                        etStaticMask = ipField(R.id.et_static_mask)), 1));
        addRow(cellCaption(R.string.hint_gateway, historyField(AppPrefs.H_GW,
                        etStaticGw = ipField(R.id.et_static_gw)), 1),
                cellCaption(R.string.hint_dns_auto, historyField(AppPrefs.H_DNS,
                        etDns = text(R.id.et_dns, R.string.pad_title_dns, "", 60)), 1));
        addRow(cellCaption(0, tunnelToggle(), 2));
    }

    // --------------------------------------------------------------- blocks

    /** Profile name: the field plus its "already exists / bad characters" line. */
    private View nameCell(int weight) {
        etName = text(R.id.et_name, R.string.pad_title_profile, "profile-1", 12);
        tvNameError = new TextView(a);
        tvNameError.setTextSize(10);
        tvNameError.setTextColor(Pal.c(a, R.attr.pal_err));
        tvNameError.setVisibility(View.GONE);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(etName, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        col.addView(tvNameError, wrap());
        etName.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                host.onFormChanged();
            }
        });
        return cellCaption(R.string.hint_profile_name, col, weight);
    }

    private View serverRow() {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        etServer = text(R.id.et_server, R.string.pad_title_server, "", 120);
        row.addView(etServer, new LinearLayout.LayoutParams(0, dp(FIELD_H), 1f));
        etPort = text(R.id.et_port, R.string.pad_title_port, "", 5);
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (tv) {
            FieldMode.bind(etPort, a.getString(R.string.pad_title_port), FieldMode.NUM, 5);
        } else {
            FieldMode.bindTouch(etPort, InputType.TYPE_CLASS_NUMBER);
        }
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(50), dp(FIELD_H));
        plp.leftMargin = dp(4);
        row.addView(etPort, plp);
        HistoryButton hb = historyButton(AppPrefs.H_SERVER, etServer, etPort);
        row.addView(hb.button, historyLp());
        return row;
    }

    private View authBlock() {
        spAuth = new Spinner(a);
        spAuth.setId(R.id.sp_auth);
        String[] labels = {
                a.getString(R.string.auth_anonymous),
                a.getString(R.string.auth_standard),
                a.getString(R.string.auth_cert)};
        ArrayAdapter<String> ad = new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spAuth.setAdapter(ad);
        spAuth.setBackgroundResource(R.drawable.field_bg);
        spAuth.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        spAuth.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                syncAuthUi();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(spAuth, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        tvAuthHint = new TextView(a);
        tvAuthHint.setTextSize(10);
        tvAuthHint.setTextColor(Pal.c(a, R.attr.pal_text_dim3));
        tvAuthHint.setSingleLine(true);
        tvAuthHint.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvAuthHint, wrap());
        return col;
    }

    private View passBlock() {
        etPass = text(R.id.et_pass, R.string.pad_title_password, "", 60);
        if (tv) {
            etPass.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            return etPass;
        }
        // phones/tablets: the eye toggles visibility (README 5); TV has no pointer
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(etPass, new LinearLayout.LayoutParams(0, dp(FIELD_H), 1f));
        final TextView eye = new TextView(a);
        eye.setBackgroundResource(R.drawable.field_bg);
        eye.setText("\u25C9");
        eye.setTextColor(Pal.c(a, R.attr.pal_text_value));
        eye.setTextSize(12);
        eye.setGravity(Gravity.CENTER);
        eye.setContentDescription(a.getString(R.string.eye_toggle));
        eye.setFocusable(true);
        eye.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(32), dp(FIELD_H));
        lp.leftMargin = dp(4);
        row.addView(eye, lp);
        final boolean[] shown = {false};
        eye.setOnClickListener(v -> {
            shown[0] = !shown[0];
            int sel = etPass.getSelectionEnd();
            etPass.setInputType(shown[0]
                    ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            etPass.setSelection(Math.max(0, Math.min(sel, etPass.getText().length())));
        });
        return row;
    }

    private View certBlock() {
        tvCert = new TextView(a);
        tvCert.setTextSize(10);
        tvCert.setTextColor(Pal.c(a, R.attr.pal_text_dim2));
        tvCert.setText(R.string.cert_none);
        tvKey = new TextView(a);
        tvKey.setTextSize(10);
        tvKey.setTextColor(Pal.c(a, R.attr.pal_text_dim2));
        tvKey.setText(R.string.cert_none);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button cert = smallButton(R.string.btn_cert_choose_short, v -> host.onPickCert(true));
        Button key = smallButton(R.string.btn_key_choose_short, v -> host.onPickCert(false));
        row.addView(cert, new LinearLayout.LayoutParams(0, dp(FIELD_H), 1f));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, dp(FIELD_H), 1f);
        klp.leftMargin = dp(4);
        row.addView(key, klp);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        col.addView(tvCert, wrap());
        col.addView(tvKey, wrap());
        return col;
    }

    private View ipModeBlock() {
        rgIpMode = new RadioGroup(a);
        rgIpMode.setId(R.id.rg_ipmode);
        rgIpMode.setOrientation(RadioGroup.HORIZONTAL);
        rbDhcp = radio(R.id.rb_dhcp, R.string.rb_dhcp);
        rbStatic = radio(R.id.rb_static, R.string.rb_static);
        rgIpMode.addView(rbDhcp, new RadioGroup.LayoutParams(0, dp(FIELD_H), 1f));
        rgIpMode.addView(rbStatic, new RadioGroup.LayoutParams(0, dp(FIELD_H), 1f));
        rgIpMode.setOnCheckedChangeListener((g, id) -> syncIpModeUi());
        return rgIpMode;
    }

    private View tunnelToggle() {
        btnTunnel = new Button(a);
        btnTunnel.setId(R.id.btn_tunnel);
        btnTunnel.setBackgroundResource(R.drawable.btn_bg);
        btnTunnel.setAllCaps(false);
        btnTunnel.setTextSize(12);
        btnTunnel.setTextColor(Pal.c(a, R.attr.pal_text_value));
        btnTunnel.setText(R.string.btn_tunnel);
        btnTunnel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        btnTunnel.setOnClickListener(v -> {
            boolean show = containerTunnel.getVisibility() != View.VISIBLE;
            containerTunnel.setVisibility(show ? View.VISIBLE : View.GONE);
            syncTunnelLabel(show);
            if (show) {
                // the panel opens *below* the button: without moving the screen the
                // rest of it stays under the fold and the tap looks like it did nothing
                final View btn = btnTunnel;
                final View panel = containerTunnel;
                panel.post(() -> {
                    View scroller = panel;
                    while (scroller.getParent() instanceof View
                            && !(scroller.getParent() instanceof ScrollView)) {
                        scroller = (View) scroller.getParent();
                    }
                    if (scroller.getParent() instanceof ScrollView) {
                        // a bit past the button: the last line of the panel sits at
                        // the very bottom edge otherwise
                        int extra = (int) (a.getResources().getDisplayMetrics().density * 56);
                        ((ScrollView) scroller.getParent()).smoothScrollTo(0, btn.getTop() + extra);
                    }
                });
            }
        });
        containerTunnel = tunnelPanel();

        // Extended parameters (TO-1): its own screen, the form only carries the
        // button and the one-line summary (TO-2)
        btnExtended = new Button(a);
        btnExtended.setId(R.id.btn_extended);
        btnExtended.setBackgroundResource(R.drawable.btn_bg);
        btnExtended.setAllCaps(false);
        btnExtended.setTextSize(12);
        btnExtended.setTextColor(Pal.c(a, R.attr.pal_accent_soft));
        btnExtended.setText(R.string.btn_extended);
        btnExtended.setOnClickListener(v -> host.onOpenExtended());
        tvExtSummary = new TextView(a);
        tvExtSummary.setTextSize(10);
        tvExtSummary.setTextColor(Pal.c(a, R.attr.pal_text_dim2));
        tvExtSummary.setSingleLine(false);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(btnTunnel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        col.addView(containerTunnel, wrap());
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H));
        elp.topMargin = dp(4);
        col.addView(btnExtended, elp);
        col.addView(tvExtSummary, wrap());
        return col;
    }

    /**
     * Hidden panel: everything that is not needed to get connected - transport
     * numbers, the three switches and routing. Collapsing it must leave the
     * screen with just the address and authentication.
     */
    private View tunnelPanel() {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setVisibility(View.GONE);

        LinearLayout num = new LinearLayout(a);
        num.setOrientation(LinearLayout.HORIZONTAL);
        etMaxConn = numberField(R.id.et_maxconn, R.string.pad_title_tcp, 2);
        etMtu = numberField(R.id.et_mtu, R.string.hint_mtu, 4);
        num.addView(cellCaption(R.string.hint_tcp_conn, etMaxConn, 1));
        num.addView(cellCaption(R.string.hint_mtu, etMtu, 1));
        num.addView(cellCaption(0, emptyCell(), 1));
        num.addView(cellCaption(0, emptyCell(), 1));
        col.addView(num, wrap());

        cbHalf = check(R.id.cb_half, R.string.cb_half);
        cbCompress = check(R.id.cb_compress, R.string.cb_compress);
        cbUdp = check(R.id.cb_udp, R.string.cb_udp);
        if (narrow) {
            LinearLayout first = new LinearLayout(a);
            first.setOrientation(LinearLayout.HORIZONTAL);
            first.addView(cellCaption(0, cbHalf, 1));
            first.addView(cellCaption(0, cbCompress, 1));
            col.addView(first, wrap());
            LinearLayout second = new LinearLayout(a);
            second.setOrientation(LinearLayout.HORIZONTAL);
            second.addView(cellCaption(0, cbUdp, 1));
            second.addView(cellCaption(0, emptyCell(), 1));
            col.addView(second, wrap());
        } else {
            LinearLayout switches = new LinearLayout(a);
            switches.setOrientation(LinearLayout.HORIZONTAL);
            switches.addView(cellCaption(0, cbHalf, 1));
            switches.addView(cellCaption(0, cbCompress, 1));
            switches.addView(cellCaption(0, cbUdp, 1));
            switches.addView(cellCaption(0, emptyCell(), 1));
            col.addView(switches, wrap());
        }
        return col;
    }

    // ---------------------------------------------------------------- fields

    private EditText text(int id, int titleRes, String hint, int maxLen) {
        EditText et = new EditText(a);
        if (id != 0) {
            et.setId(id);
        }
        et.setHint(hint);
        et.setTextSize(13);
        et.setSingleLine(true);
        et.setBackgroundResource(R.drawable.field_bg);
        et.setTextColor(Pal.c(a, R.attr.pal_text));
        et.setHintTextColor(Pal.c(a, R.attr.pal_text_dim3));
        et.setPadding(dp(6), 0, dp(6), 0);
        et.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(FIELD_H)));
        if (maxLen > 0) {
            et.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter.LengthFilter(maxLen)});
        }
        if (tv) {
            bindTextPad(et, a.getString(titleRes), titleRes == R.string.pad_title_password);
        } else {
            int type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            if (titleRes == R.string.pad_title_password) {
                type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
            } else if (titleRes == R.string.pad_title_server
                    || titleRes == R.string.pad_title_dns) {
                type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
            }
            FieldMode.bindTouch(et, type);
        }
        return et;
    }

    private EditText ipField(int id) {
        EditText et = text(id, R.string.pad_title_static_ip, "", 15);
        if (tv) {
            FieldMode.bind(et, a.getString(R.string.pad_title_static_ip), FieldMode.IP, 15);
        } else {
            FieldMode.bindTouch(et, InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
        return et;
    }

    private EditText numberField(int id, int titleRes, int maxLen) {
        EditText et = text(id, titleRes, "", maxLen);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (tv) {
            FieldMode.bind(et, a.getString(titleRes), FieldMode.NUM, maxLen);
        } else {
            FieldMode.bindTouch(et, InputType.TYPE_CLASS_NUMBER);
        }
        return et;
    }

    private CheckBox check(int id, int textRes) {
        CheckBox cb = new CheckBox(a);
        cb.setId(id);
        cb.setText(textRes);
        cb.setTextSize(12);
        cb.setTextColor(Pal.c(a, R.attr.pal_text_alt));
        cb.setButtonDrawable(a.getResources().getDrawable(R.drawable.sel_check));
        cb.setMinHeight(dp(FIELD_H));
        cb.setPadding(0, 0, 0, 0);
        cb.setTextSize(narrow ? 11 : 12);
        return cb;
    }

    private RadioButton radio(int id, int textRes) {
        RadioButton rb = new RadioButton(a);
        rb.setId(id);
        rb.setText(textRes);
        rb.setTextSize(12);
        rb.setTextColor(Pal.c(a, R.attr.pal_text_alt));
        rb.setButtonDrawable(a.getResources().getDrawable(R.drawable.sel_radio));
        return rb;
    }

    private Button smallButton(int textRes, View.OnClickListener l) {
        Button b = new Button(a);
        b.setText(textRes);
        b.setTextSize(11);
        b.setAllCaps(false);
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setTextColor(Pal.c(a, R.attr.pal_text_value));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setOnClickListener(l);
        return b;
    }

    // --------------------------------------------------------------- history

    private View historyField(String key, EditText et) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(et, new LinearLayout.LayoutParams(0, dp(FIELD_H), 1f));
        row.addView(historyButton(key, et, null).button, historyLp());
        return row;
    }

    private HistoryButton historyButton(String key, EditText primary, EditText port) {
        HistoryButton hb = new HistoryButton();
        hb.key = key;
        hb.primary = primary;
        hb.port = port;
        Button b = new Button(a);
        b.setText("\u25BE");
        b.setTextSize(14);
        b.setTextColor(Pal.c(a, R.attr.pal_text_value));
        b.setBackgroundResource(R.drawable.field_bg);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setContentDescription(a.getString(R.string.history_button));
        b.setOnClickListener(v -> openHistory(hb));
        hb.button = b;
        historyButtons.add(hb);
        return hb;
    }

    private LinearLayout.LayoutParams historyLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(FIELD_H));
        lp.leftMargin = dp(3);
        return lp;
    }

    private void openHistory(final HistoryButton hb) {
        final List<String> items = AppPrefs.history(a, hb.key);
        if (items.isEmpty()) {
            return;
        }
        HistoryPopup.show(a, a.getString(R.string.history_title), items, value -> {
            if (hb.port != null) {
                // server entries are host:port pairs - put the port back in its field
                int colon = value.lastIndexOf(':');
                if (colon > 0 && colon < value.length() - 1
                        && value.indexOf(':') == colon) {
                    hb.primary.setText(value.substring(0, colon));
                    hb.port.setText(value.substring(colon + 1));
                    return;
                }
            }
            hb.primary.setText(value);
        });
    }

    /** A history button with nothing to show stays disabled, not hidden. */
    void refreshHistory() {
        for (HistoryButton hb : historyButtons) {
            boolean has = !AppPrefs.history(a, hb.key).isEmpty();
            boolean historyFieldDisabled = isIpHistory(hb.key) && !rbStatic.isChecked();
            hb.button.setEnabled(has && !locked && !historyFieldDisabled);
            hb.button.setAlpha(has ? 1f : 0.4f);
        }
    }

    private static boolean isIpHistory(String key) {
        return AppPrefs.H_IP.equals(key) || AppPrefs.H_MASK.equals(key)
                || AppPrefs.H_GW.equals(key);
    }

    // ----------------------------------------------------------- load/store

    void load(Profile p) {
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
        cbUdp.setChecked(p.udpAccel);
        cbReconnect.setChecked(p.reconnect);
        cbAutoconnect.setChecked(p.autoconnect);
        spAuth.setSelection(authIndex(p.authMode));
        showCertNames(p);
        setExtendedSummary(extendedSummary(a, p));
        syncAuthUi();
        syncIpModeUi();
        refreshHistory();
    }

    void store(Profile p) {
        p.name = val(etName);
        p.server = val(etServer);
        p.port = parseInt(val(etPort), 443, 1, 65535);
        p.user = val(etUser);
        p.password = val(etPass);
        p.hub = val(etHub).isEmpty() ? "VPN" : val(etHub);
        p.ipMode = rbStatic.isChecked() ? Profile.IP_STATIC : Profile.IP_DHCP;
        p.staticIp = val(etStaticIp);
        p.staticMask = val(etStaticMask).isEmpty() ? "255.255.255.0" : val(etStaticMask);
        p.staticGw = val(etStaticGw);
        p.maxConn = parseInt(val(etMaxConn), 1, 1, 32);
        p.mtu = parseInt(val(etMtu), 1500, 576, 1500);
        p.dns = val(etDns);
        p.halfDuplex = cbHalf.isChecked();
        p.compress = cbCompress.isChecked();
        p.udpAccel = cbUdp.isChecked();
        p.reconnect = cbReconnect.isChecked();
        p.autoconnect = cbAutoconnect.isChecked();
        p.authMode = AUTH_MODES[Math.max(0, spAuth.getSelectedItemPosition())];
    }

    /** True when the form holds values the profile does not (unsaved edits). */
    boolean differs(Profile p) {
        Profile t = new Profile();
        t.id = p.id;
        store(t);
        return !t.name.equals(p.name) || !t.server.equals(p.server) || t.port != p.port
                || !t.user.equals(p.user) || !t.password.equals(p.password)
                || !t.hub.equals(p.hub) || t.ipMode != p.ipMode
                || !t.staticIp.equals(p.staticIp) || !t.staticMask.equals(p.staticMask)
                || !t.staticGw.equals(p.staticGw) || t.maxConn != p.maxConn
                || t.mtu != p.mtu || !t.dns.equals(p.dns)
                || t.halfDuplex != p.halfDuplex || t.compress != p.compress
                || t.udpAccel != p.udpAccel || t.reconnect != p.reconnect
                || t.autoconnect != p.autoconnect || t.authMode != p.authMode;
    }

    /** Locked while the connected profile is on screen: no field may change. */
    void setLocked(boolean locked) {
        this.locked = locked;
        // a disabled ViewGroup still lets its children react: the radios are
        // listed one by one, not through rgIpMode
        View[] all = {etName, etServer, etPort, etUser, etPass, etHub, etStaticIp,
                etStaticMask, etStaticGw, etDns, etMaxConn, etMtu,
                rgIpMode, rbDhcp, rbStatic,
                cbHalf, cbCompress, cbUdp, cbReconnect, cbAutoconnect,
                spAuth, btnTunnel, btnExtended};
        for (View v : all) {
            if (v != null) {
                v.setEnabled(!locked);
                v.setAlpha(locked ? 0.45f : 1f);
            }
        }
        // conditional fields and the history buttons keep their own enable rules
        syncAuthUi();
        syncIpModeUi();
        refreshHistory();
        if (locked) {
            View focused = a.getCurrentFocus();
            if (focused != null && !focused.isEnabled()) {
                focused.clearFocus();
            }
        }
    }

    // ------------------------------------------------------------ name check

    /** Red field + caption when the name is unusable; Save stays disabled. */
    boolean checkName(String selfId) {
        int err = Profiles.validateName(a, selfId, val(etName));
        etName.setBackgroundResource(err == 0 ? R.drawable.field_bg : R.drawable.field_bg_err);
        tvNameError.setVisibility(err == 0 ? View.GONE : View.VISIBLE);
        if (err != 0) {
            tvNameError.setText(err);
        }
        return err == 0;
    }

    String nameValue() {
        return val(etName);
    }

    void showCertNames(Profile p) {
        if (tvCert == null || tvKey == null) {
            return;
        }
        tvCert.setText(p.certPath == null || p.certPath.isEmpty()
                ? a.getString(R.string.cert_none) : new java.io.File(p.certPath).getName());
        tvKey.setText(p.keyPath == null || p.keyPath.isEmpty()
                ? a.getString(R.string.cert_none) : new java.io.File(p.keyPath).getName());
    }

    // ------------------------------------------------------------ ui sync

    private void syncAuthUi() {
        int mode = AUTH_MODES[Math.max(0, spAuth == null ? 1 : spAuth.getSelectedItemPosition())];
        boolean anon = mode == Profile.AUTH_ANONYMOUS;
        boolean cert = mode == Profile.AUTH_CERT;
        if (rowCert != null) {
            rowCert.setVisibility(cert ? View.VISIBLE : View.GONE);
        }
        if (etPass != null) {
            etPass.setEnabled(!anon && !cert && !locked);
            etPass.setAlpha(anon || cert ? 0.45f : 1f);
        }
        if (etUser != null) {
            etUser.setHint(anon ? R.string.hint_login_anon : R.string.hint_login);
        }
        if (tvAuthHint != null) {
            tvAuthHint.setText(anon ? R.string.auth_hint_anonymous
                    : cert ? R.string.auth_hint_cert : R.string.auth_hint_standard);
        }
    }

    private void syncIpModeUi() {
        boolean isStatic = rbStatic != null && rbStatic.isChecked();
        EditText[] ipFields = {etStaticIp, etStaticMask, etStaticGw};
        for (EditText et : ipFields) {
            if (et != null) {
                et.setEnabled(isStatic && !locked);
                et.setAlpha(isStatic ? 1f : 0.4f);
            }
        }
        refreshHistory();
    }

    /** One line under the Extended button: what is actually configured (TO-2). */
    static String extendedSummary(android.content.Context c, Profile p) {
        String routing;
        switch (p.routingMode) {
            case Profile.ROUTE_ONLY:
                routing = c.getString(R.string.sum_routing_only,
                        NetLists.parse(p.include4, null).size());
                break;
            case Profile.ROUTE_EXCEPT:
                routing = c.getString(R.string.sum_routing_except,
                        NetLists.parse(p.exclude4, null).size());
                break;
            default:
                routing = c.getString(R.string.sum_routing_all);
        }
        String apps;
        if (!perAppSupported()) {
            apps = c.getString(R.string.sum_apps_off);
        } else {
            switch (p.appMode) {
                case Profile.APP_ALLOW:
                    apps = c.getString(R.string.sum_apps_only,
                            NetLists.splitPackages(p.appsAllow).size());
                    break;
                case Profile.APP_BLOCK:
                    apps = c.getString(R.string.sum_apps_except,
                            NetLists.splitPackages(p.appsBlock).size());
                    break;
                default:
                    apps = c.getString(R.string.sum_apps_off);
            }
        }
        return routing + " · "
                + c.getString(p.ipv6 ? R.string.sum_ipv6_on : R.string.sum_ipv6_off) + " · "
                + apps + " · "
                + c.getString(p.randomMacPerConnect
                        ? R.string.sum_mac_random : R.string.sum_mac_stable);
    }

    /** Per-app needs addAllowedApplication: API 21+ (PAR-8/legacy rule). */
    static boolean perAppSupported() {
        return android.os.Build.VERSION.SDK_INT >= 21;
    }

    void setExtendedSummary(String text) {
        if (tvExtSummary != null) {
            tvExtSummary.setText(text);
        }
    }

    private void syncTunnelLabel(boolean show) {
        if (btnTunnel != null) {
            btnTunnel.setText((show ? a.getString(R.string.btn_tunnel_hide)
                    : a.getString(R.string.btn_tunnel)) + (show ? " \u25B4" : " \u25BE"));
        }
    }

    // -------------------------------------------------------------- helpers

    private View cellCaption(int labelRes, View body, int weight) {
        LinearLayout cell = new LinearLayout(a);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(3), dp(1), dp(3), dp(1));
        if (labelRes != 0) {
            TextView cap = new TextView(a);
            cap.setText(labelRes);
            cap.setTextSize(10);
            cap.setTextColor(Pal.c(a, R.attr.pal_text_dim2));
            cap.setSingleLine(true);
            cap.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(cap, wrap());
        }
        // a single field carries its own height (FIELD_H); a composite row wraps
        int bodyHeight = body.getLayoutParams() != null
                && body.getLayoutParams().height > 0
                ? body.getLayoutParams().height : ViewGroup.LayoutParams.WRAP_CONTENT;
        cell.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, bodyHeight));
        cell.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight));
        return cell;
    }

    private View addRow(View... cells) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        for (View c : cells) {
            if (c != null) {
                row.addView(c);
            }
        }
        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private View emptyCell() {
        return new View(a);
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    private static int authIndex(int mode) {
        for (int i = 0; i < AUTH_MODES.length; i++) {
            if (AUTH_MODES[i] == mode) {
                return i;
            }
        }
        return 1;
    }

    private static String val(EditText et) {
        return et == null ? "" : et.getText().toString().trim();
    }

    private static int parseInt(String s, int def, int min, int max) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }

    /** TV: OK on the field opens our own pad; the system IME never appears. */
    private void bindTextPad(final EditText et, final String title, final boolean password) {
        et.setKeyListener(new QwertyKeyListener(TextKeyListener.Capitalize.NONE, false));
        // The key listener sets a text input type behind our back, and an editable
        // field on a TV pulls up the system IME - which then eats the remote: no
        // spinner, no pad. Keep the field non-editable instead.
        if (Build.VERSION.SDK_INT >= 21) {
            et.setShowSoftInputOnFocus(false);
        } else {
            et.setInputType(InputType.TYPE_NULL);
        }
        et.setCursorVisible(false);
        et.setFocusable(true);
        et.setFocusableInTouchMode(true);
        et.setClickable(true);
        et.setLongClickable(false);
        // OK arrives twice (key listener + the click the EditText performs on key-up),
        // and two pads on top of each other cancel each other out: debounce it
        final long[] lastOpen = {0};
        final Runnable open = () -> {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastOpen[0] < 400) {
                return;
            }
            lastOpen[0] = now;
            TextPad.show(a, title, et.getText().toString(), password, value -> et.setText(value));
        };
        et.setOnClickListener(v -> open.run());
        et.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                // a dialog shown from inside key dispatch is added before the
                // activity window settles and the system drops it: post it
                v.post(open);
                return true;
            }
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
}
