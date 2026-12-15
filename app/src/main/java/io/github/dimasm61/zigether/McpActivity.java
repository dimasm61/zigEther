package io.github.dimasm61.zigether;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP for an agent: the pairing form and, once a session is running, the
 * session window.
 *
 * <p>Two states in one screen on purpose - the user comes here to see "who is
 * being let in", and after pairing wants to watch what the agent does. The form
 * shows the listener address, the hosts that asked for a key in the last 20
 * seconds, and the session length; the window shows the agent's address, its
 * action log and the extend/finish buttons. Closing the window keeps the
 * session alive (the status line counts down); finishing stops it.
 *
 * <p>How the address reaches the agent depends on the device: a TV has no
 * keyboard and no clipboard, so the whole left third of the screen is the QR
 * code; a phone or tablet shows the address with a "copy" button instead.
 */
public class McpActivity extends Activity {

    private static final String TAG = "McpActivity";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private CheckBox cbAllow;
    private TextView tvAddr, tvInfo, tvAgent, tvLog, tvHint, reqTitle, durTitle, tvQrHint;
    private ImageView ivQr;
    private LinearLayout boxRequests, boxSession;
    private RadioGroup rgRequests, rgDuration;
    private Button btnStart, btnExtend5, btnExtend15, btnExtend30, btnFinish, btnClose, btnCopy;
    /** IP currently selected in the access-request list. */
    private String pickedIp = "";
    private List<String> shownReqs = new ArrayList<String>();
    private boolean extendBeeped;
    private ToneGenerator tone;
    private boolean tv;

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
        tv = isTelevision();
        setContentView(build());
    }

    @Override
    protected void onResume() {
        super.onResume();
        McpServer.setWindowVisible(true);
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        McpServer.setWindowVisible(false);
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (tone != null) {
            try {
                tone.release();
            } catch (Throwable ignored) {
            }
            tone = null;
        }
        super.onDestroy();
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
        title.setText(R.string.mcp_title);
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

        // The address label is built here and attached either to the TV QR pane
        // or to the copy row - buildQrPane() must not be the one creating it.
        tvAddr = new TextView(this);
        tvAddr.setTextSize(13);
        tvAddr.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvAddr.setTextColor(pc(R.attr.pal_text_alt));
        tvAddr.setTextIsSelectable(false);

        // TV: the QR code owns the left third, the form sits on the right.
        // Touch devices: one column, the address comes with a copy button.
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        if (tv) {
            body.addView(buildQrPane(), new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        ScrollView scroll = new ScrollView(this);
        body.addView(scroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, tv ? 2f : 1f));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(12));
        scroll.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- master switch
        cbAllow = new CheckBox(this);
        cbAllow.setText(R.string.mcp_allow);
        cbAllow.setTextColor(pc(R.attr.pal_text));
        cbAllow.setTextSize(14);
        cbAllow.setButtonDrawable(getResources().getDrawable(R.drawable.sel_check));
        cbAllow.setChecked(McpServer.atStart(this));
        cbAllow.setOnCheckedChangeListener((v, on) -> {
            McpServer.applyAtStart(this, on);
            render();
        });
        root.addView(cbAllow, wrap());

        // ---- address: copy on touch devices, the QR pane covers the TV
        if (!tv) {
            LinearLayout addrRow = new LinearLayout(this);
            addrRow.setOrientation(LinearLayout.HORIZONTAL);
            addrRow.setGravity(Gravity.CENTER_VERTICAL);
            addrRow.addView(tvAddr, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            btnCopy = new Button(this);
            btnCopy.setText(R.string.action_copy);
            btnCopy.setAllCaps(false);
            btnCopy.setTextSize(12);
            btnCopy.setBackgroundResource(R.drawable.btn_bg);
            btnCopy.setTextColor(pc(R.attr.pal_text_value));
            btnCopy.setOnClickListener(v -> copyAddress());
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            clp.leftMargin = dp(6);
            addrRow.addView(btnCopy, clp);
            root.addView(addrRow, wrap());
        }

        tvInfo = new TextView(this);
        tvInfo.setTextSize(11);
        tvInfo.setTextColor(pc(R.attr.pal_text_dim));
        tvInfo.setPadding(0, dp(6), 0, dp(6));
        root.addView(tvInfo, wrap());

        // ---- access requests
        reqTitle = new TextView(this);
        reqTitle.setText(R.string.mcp_requests_title);
        reqTitle.setTextSize(12);
        reqTitle.setTextColor(pc(R.attr.pal_text_dim));
        reqTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(reqTitle, wrap());
        boxRequests = new LinearLayout(this);
        boxRequests.setOrientation(LinearLayout.VERTICAL);
        boxRequests.setBackgroundResource(R.drawable.card_bg);
        boxRequests.setPadding(dp(8), dp(6), dp(8), dp(6));
        root.addView(boxRequests, wrap());

        tvHint = new TextView(this);
        tvHint.setTextSize(11);
        tvHint.setTextColor(pc(R.attr.pal_text_dim2));
        tvHint.setPadding(0, dp(4), 0, dp(6));
        root.addView(tvHint, wrap());

        // ---- session length
        durTitle = new TextView(this);
        durTitle.setText(R.string.mcp_duration_title);
        durTitle.setTextSize(12);
        durTitle.setTextColor(pc(R.attr.pal_text_dim));
        durTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(durTitle, wrap());
        rgDuration = new RadioGroup(this);
        rgDuration.setOrientation(RadioGroup.HORIZONTAL);
        addDuration(rgDuration, R.id.rb_mcp_minutes_5, McpServer.MINUTES_5);
        addDuration(rgDuration, R.id.rb_mcp_minutes_15, McpServer.MINUTES_15);
        addDuration(rgDuration, R.id.rb_mcp_minutes_30, McpServer.MINUTES_30);
        rgDuration.check(rgDuration.getChildAt(0).getId());
        root.addView(rgDuration, wrap());

        btnStart = new Button(this);
        btnStart.setText(R.string.mcp_start_session);
        btnStart.setAllCaps(false);
        btnStart.setTextSize(14);
        btnStart.setBackgroundResource(R.drawable.btn_bg);
        btnStart.setTextColor(pc(R.attr.pal_text_value));
        btnStart.setOnClickListener(v -> {
            if (pickedIp.isEmpty()) {
                return;
            }
            int minutes = minutes();
            McpServer.beginSession(this, pickedIp, minutes);
            LogSink.sec(TAG, "session started for " + pickedIp + ", " + minutes + " min");
            render();
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        slp.topMargin = dp(8);
        root.addView(btnStart, slp);

        // ---- live session window
        boxSession = new LinearLayout(this);
        boxSession.setOrientation(LinearLayout.VERTICAL);
        boxSession.setBackgroundResource(R.drawable.card_bg);
        boxSession.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams sessionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sessionLp.topMargin = dp(10);
        root.addView(boxSession, sessionLp);

        tvAgent = new TextView(this);
        tvAgent.setTextSize(13);
        tvAgent.setTextColor(pc(R.attr.pal_text));
        boxSession.addView(tvAgent, wrap());

        TextView logTitle = new TextView(this);
        logTitle.setText(R.string.mcp_action_log);
        logTitle.setTextSize(12);
        logTitle.setTextColor(pc(R.attr.pal_text_dim));
        boxSession.addView(logTitle, wrap());

        tvLog = new TextView(this);
        tvLog.setTextSize(11);
        tvLog.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvLog.setTextColor(pc(R.attr.pal_text_dim2));
        tvLog.setMinLines(4);
        ScrollView logScroll = new ScrollView(this);
        logScroll.addView(tvLog, wrap());
        boxSession.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));

        LinearLayout ext = new LinearLayout(this);
        ext.setOrientation(LinearLayout.HORIZONTAL);
        btnExtend5 = extendButton(McpServer.MINUTES_5);
        btnExtend15 = extendButton(McpServer.MINUTES_15);
        btnExtend30 = extendButton(McpServer.MINUTES_30);
        ext.addView(btnExtend5, new LinearLayout.LayoutParams(0, dp(40), 1f));
        LinearLayout.LayoutParams e10 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        e10.leftMargin = dp(4);
        ext.addView(btnExtend15, e10);
        LinearLayout.LayoutParams e15 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        e15.leftMargin = dp(4);
        ext.addView(btnExtend30, e15);
        LinearLayout.LayoutParams extLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        extLp.topMargin = dp(6);
        boxSession.addView(ext, extLp);

        LinearLayout end = new LinearLayout(this);
        end.setOrientation(LinearLayout.HORIZONTAL);
        btnFinish = new Button(this);
        btnFinish.setText(R.string.mcp_finish);
        btnFinish.setAllCaps(false);
        btnFinish.setTextSize(13);
        btnFinish.setBackgroundResource(R.drawable.btn_bg);
        btnFinish.setTextColor(pc(R.attr.pal_err));
        btnFinish.setOnClickListener(v -> {
            McpServer.closeWindow("user");
            LogSink.i(TAG, "session finished by the user");
            render();
        });
        btnClose = new Button(this);
        btnClose.setText(R.string.mcp_close_window);
        btnClose.setAllCaps(false);
        btnClose.setTextSize(13);
        btnClose.setBackgroundResource(R.drawable.btn_bg);
        btnClose.setTextColor(pc(R.attr.pal_text_value));
        btnClose.setOnClickListener(v -> finish());
        end.addView(btnFinish, new LinearLayout.LayoutParams(0, dp(40), 1f));
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        clp2.leftMargin = dp(4);
        end.addView(btnClose, clp2);
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        endLp.topMargin = dp(6);
        boxSession.addView(end, endLp);

        render();
        Insets.apply(this, page, head, scroll);
        return page;
    }

    /** TV left pane: a big QR code with the address printed under it. */
    private View buildQrPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setGravity(Gravity.CENTER_HORIZONTAL);
        pane.setBackgroundColor(pc(R.attr.pal_pane));
        pane.setPadding(dp(16), dp(16), dp(8), dp(16));

        TextView head = new TextView(this);
        head.setText(R.string.mcp_qr_hint);
        head.setTextSize(12);
        head.setTextColor(pc(R.attr.pal_text_dim));
        head.setGravity(Gravity.CENTER);
        pane.addView(head, wrap());

        ivQr = new ImageView(this);
        ivQr.setBackgroundColor(0xFFFFFFFF);
        ivQr.setPadding(dp(10), dp(10), dp(10), dp(10));
        int side = Math.min(dp(280),
                Math.max(dp(150), getResources().getDisplayMetrics().widthPixels / 3 - dp(40)));
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(side, side);
        qlp.topMargin = dp(10);
        pane.addView(ivQr, qlp);

        tvQrHint = new TextView(this);
        tvQrHint.setTextSize(11);
        tvQrHint.setTextColor(pc(R.attr.pal_text_faint));
        tvQrHint.setGravity(Gravity.CENTER);
        tvQrHint.setPadding(0, dp(8), 0, dp(4));
        pane.addView(tvQrHint, wrap());

        tvAddr.setGravity(Gravity.CENTER);
        tvAddr.setTextSize(12);
        pane.addView(tvAddr, wrap());
        return pane;
    }

    private void copyAddress() {
        String url = currentUrl();
        if (url == null) {
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("zigEther MCP", url));
            Toast.makeText(this, R.string.mcp_copied, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            LogSink.w(TAG, "clipboard: " + t);
        }
    }

    /** The URL an agent should be given; null while the listener is down. */
    private String currentUrl() {
        String ip = ConfigServer.localIpv4();
        int port = McpServer.port();
        if (ip == null || port == 0) {
            return null;
        }
        return "http://" + ip + ":" + port + "/mcp";
    }

    private void addDuration(RadioGroup group, int id, int minutes) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setTag(minutes);
        rb.setText(getString(R.string.mcp_minutes, minutes));
        rb.setTextSize(13);
        rb.setTextColor(pc(R.attr.pal_text_alt));
        rb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_radio));
        group.addView(rb, new RadioGroup.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private int minutes() {
        View selected = rgDuration == null ? null
                : rgDuration.findViewById(rgDuration.getCheckedRadioButtonId());
        if (selected != null) {
            return (Integer) selected.getTag();
        }
        return McpServer.MINUTES_5;
    }

    private Button extendButton(final int minutes) {
        Button b = new Button(this);
        b.setText(getString(R.string.extend_by, minutes));
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setTextColor(pc(R.attr.pal_text_value));
        b.setOnClickListener(v -> {
            McpServer.extend(minutes);
            McpServer.clearExtendRequest();
            extendBeeped = false;
            render();
        });
        return b;
    }

    // ------------------------------------------------------------- rendering

    private boolean sessionLive() {
        return McpServer.windowLeftSec() > 0;
    }

    private void render() {
        boolean live = sessionLive();
        String url = currentUrl();
        if (url == null) {
            tvAddr.setText(getString(R.string.mcp_listener_off));
            if (ivQr != null) {
                ivQr.setImageDrawable(null);
            }
            if (tvQrHint != null) {
                tvQrHint.setText("");
            }
        } else {
            tvAddr.setText(url);
            if (tvQrHint != null) {
                tvQrHint.setText(R.string.mcp_qr_scan);
            }
            if (ivQr != null) {
                try {
                    ivQr.setImageBitmap(Qr.render(url, ivQr.getLayoutParams().width));
                } catch (Throwable t) {
                    ivQr.setImageDrawable(null);
                }
            }
        }
        if (btnCopy != null) {
            btnCopy.setEnabled(url != null);
            btnCopy.setAlpha(url != null ? 1f : 0.4f);
        }
        tvInfo.setText(R.string.mcp_info);

        boxSession.setVisibility(live ? View.VISIBLE : View.GONE);
        boxRequests.setVisibility(live ? View.GONE : View.VISIBLE);
        reqTitle.setVisibility(live ? View.GONE : View.VISIBLE);
        durTitle.setVisibility(live ? View.GONE : View.VISIBLE);
        rgDuration.setVisibility(live ? View.GONE : View.VISIBLE);
        btnStart.setVisibility(live ? View.GONE : View.VISIBLE);
        tvHint.setVisibility(live ? View.GONE : View.VISIBLE);

        if (live) {
            String paired = McpServer.pairedIp();
            tvAgent.setText(getString(R.string.mcp_agent_line,
                    paired == null || paired.isEmpty() ? getString(R.string.mcp_any_host) : paired,
                    (McpServer.windowLeftSec() / 60) + ":"
                            + String.format(java.util.Locale.US, "%02d",
                            McpServer.windowLeftSec() % 60)));
            List<String> log = McpServer.actionLog();
            StringBuilder sb = new StringBuilder();
            for (String line : log) {
                sb.append(line).append('\n');
            }
            tvLog.setText(sb.length() == 0 ? getString(R.string.mcp_log_empty) : sb.toString());
            // an agent that asked for more time must be seen without reading the log
            if (McpServer.extendRequested()) {
                if (!extendBeeped) {
                    extendBeeped = true;
                    beep();
                }
                if (btnExtend5 != null) {
                    btnExtend5.requestFocus();
                }
                tvAgent.setText(getString(R.string.mcp_extend_asked));
            }
            return;
        }

        // ---- no session: the access-request list
        List<String> reqs = McpServer.pairRequests();
        if (reqs.isEmpty()) {
            tvHint.setText(R.string.mcp_waiting_agent);
            tvHint.setTextColor(pc(R.attr.pal_text_dim2));
            pickedIp = "";
        } else {
            tvHint.setText(R.string.mcp_pick_host);
            tvHint.setTextColor(pc(R.attr.pal_text_dim));
            if (pickedIp.isEmpty() || !reqs.contains(pickedIp)) {
                pickedIp = reqs.get(0);
            }
        }
        if (!reqs.equals(shownReqs)) {
            shownReqs = new ArrayList<String>(reqs);
            boxRequests.removeAllViews();
            if (!reqs.isEmpty()) {
                rgRequests = new RadioGroup(this);
                rgRequests.setOrientation(RadioGroup.VERTICAL);
                for (String ipReq : reqs) {
                    RadioButton rb = new RadioButton(this);
                    rb.setText(ipReq);
                    rb.setTextSize(13);
                    rb.setTextColor(pc(R.attr.pal_text_alt));
                    rb.setButtonDrawable(getResources().getDrawable(R.drawable.sel_radio));
                    rb.setChecked(ipReq.equals(pickedIp));
                    rb.setTag(ipReq);
                    rb.setOnClickListener(v -> pickedIp = String.valueOf(v.getTag()));
                    rgRequests.addView(rb, new RadioGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                boxRequests.addView(rgRequests, wrap());
            }
        }
        boolean canStart = !pickedIp.isEmpty() && McpServer.atStart(this);
        btnStart.setEnabled(canStart);
        btnStart.setAlpha(canStart ? 1f : 0.45f);
        if (!McpServer.atStart(this)) {
            tvHint.setText(R.string.mcp_enable_first);
            tvHint.setTextColor(pc(R.attr.pal_warn));
        }
    }

    private void beep() {
        try {
            if (tone == null) {
                tone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80);
            }
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300);
        } catch (Throwable t) {
            LogSink.w(TAG, "no tone: " + t);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    private boolean isTelevision() {
        android.app.UiModeManager umm =
                (android.app.UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return umm != null && umm.getCurrentModeType()
                == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}