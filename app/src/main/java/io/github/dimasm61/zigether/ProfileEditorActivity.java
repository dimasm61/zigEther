package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The editor: one profile, opened by id, with the detailed form.
 *
 * <p>Separate from {@link MainActivity} on purpose. The overview answers "what
 * is selected, what is running, connect"; this screen answers "what is in this
 * profile" and nothing else: no profile selector, no connect, no live address.
 * Saving here writes the profile once and returns to the overview - it never
 * starts a tunnel.
 *
 * <p>One draft per stable id. A nested screen (Extended parameters, the PEM
 * picker) brings its changes back into the draft instead of writing storage
 * behind the user's back, and leaving with unsaved changes asks first.
 */
public class ProfileEditorActivity extends Activity implements FormGrid.Host {

    private static final int REQ_EXTENDED = 1;
    private static final int REQ_CERT = 2;
    private static final int REQ_KEY = 3;
    private static final String TAG = "ProfileEditor";

    private String id = "";
    private boolean tv;
    private boolean locked;
    private FormGrid form;
    private static final class Draft {
        Profile baseline, values;
        long revision;
        java.io.File cert, key;
        boolean extendedDirty;
    }
    private Draft draft;
    private boolean importing, destroyed;
    private final android.os.Handler handler = new android.os.Handler();
    private final Runnable observe = new Runnable() {
        public void run() { refreshLock(); handler.postDelayed(this, 500); }
    };

    private void refreshLock() {
        boolean now = Profiles.live(id);
        if (form != null && locked != now) {
            locked = now;
            form.setLocked(now);
            tvLock.setVisibility(now ? View.VISIBLE : View.GONE);
            onFormChanged();
        }
    }

    @Override protected void onResume() { super.onResume(); if (draft != null) observe.run(); }
    @Override protected void onPause() { handler.removeCallbacks(observe); super.onPause(); }
    @Override public Object onRetainNonConfigurationInstance() {
        if (draft != null) form.store(draft.values);
        return draft;
    }
    @Override protected void onDestroy() {
        destroyed = true;
        if (draft != null && !isChangingConfigurations()) {
            if (draft.cert != null) draft.cert.delete();
            if (draft.key != null) draft.key.delete();
        }
        super.onDestroy();
    }
    private TextView tvTitle, tvLock, tvError;
    private Button btnSave, btnBack;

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
        tv = isTelevision();
        id = getIntent() != null ? getIntent().getStringExtra("profile") : null;
        if (id == null || id.isEmpty()) {
            id = Profiles.activeId(this);
        }
        draft = (Draft) getLastNonConfigurationInstance();
        if (draft == null) {
            // Never adopt picker/Extended results belonging to a killed process's revision.
            if (savedInstanceState != null || !Profiles.ids(this).contains(id)) { finish(); return; }
            draft = new Draft();
            synchronized (Profiles.class) {
                draft.revision = Profiles.revision(this, id);
                draft.baseline = Profiles.load(this, id);
                draft.values = draft.baseline.snapshot();
            }
        }
        locked = Profiles.live(id);

        ScrollView scroller = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(8), dp(10), dp(12));
        scroller.addView(root);

        // header: "Editing: <name>" and one way back that does not Save
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tvTitle = new TextView(this);
        tvTitle.setTextSize(15);
        tvTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(pc(R.attr.pal_text));
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(tvTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnBack = new Button(this);
        btnBack.setText(R.string.action_close);
        btnBack.setAllCaps(false);
        btnBack.setTextSize(12);
        btnBack.setBackgroundResource(R.drawable.btn_bg);
        btnBack.setTextColor(pc(R.attr.pal_text_value));
        btnBack.setOnClickListener(v -> attemptClose());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(90), dp(34));
        head.addView(btnBack, blp);
        root.addView(head);

        // why the fields are greyed out - said on the screen, not in a log
        tvLock = new TextView(this);
        tvLock.setTextSize(11);
        tvLock.setTextColor(pc(R.attr.pal_warn));
        tvLock.setText(R.string.editor_locked);
        tvLock.setVisibility(locked ? View.VISIBLE : View.GONE);
        root.addView(tvLock);

        form = new FormGrid(this, tv, !tv
                && getResources().getConfiguration().smallestScreenWidthDp < 600
                && getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT, this);
        root.addView(form.build(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvError = new TextView(this);
        tvError.setTextSize(11);
        tvError.setTextColor(pc(R.attr.pal_err));
        tvError.setVisibility(View.GONE);
        root.addView(tvError);

        btnSave = new Button(this);
        btnSave.setText(R.string.action_save);
        btnSave.setAllCaps(false);
        btnSave.setBackgroundResource(R.drawable.btn_bg);
        btnSave.setTextColor(pc(R.attr.pal_text_value));
        btnSave.setTextSize(13);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        slp.topMargin = dp(10);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(v -> {
            if (save()) {
                toast(getString(R.string.toast_saved));
                finish();
            }
        });
        root.addView(btnSave);

        TextView applies = new TextView(this);
        applies.setTextSize(10);
        applies.setTextColor(pc(R.attr.pal_text_dim2));
        applies.setText(R.string.editor_save_hint);
        root.addView(applies);

        setContentView(scroller);
        Insets.apply(this, scroller, null, scroller);
        // the soft keyboard must shrink the scroll view, not cover the field
        if (!tv) {
            getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        Profile p = draft.values;
        tvTitle.setText(getString(R.string.editor_title, p.name));
        form.load(p);
        form.setLocked(locked);
        onFormChanged();
        if (tv) {
            // On a remote, focus must land on a button, never on a text field:
            // focusing a field pulls up the on-screen keyboard and the D-pad
            // starts walking the keyboard instead of the form. Save is the
            // bottom of the form, UP walks the controls, OK on a field opens
            // the keyboard exactly when the user asked for it.
            btnSave.post(() -> {
                if (!btnSave.requestFocus()) {
                    LogSink.i(TAG, "dpad: save refused focus");
                }
            });
        }
    }

    /** @return false when the name is unusable or the profile is live. */
    private boolean save() {
        hideError();
        refreshLock();
        if (importing) return false;
        if (locked) {
            showError(getString(R.string.editor_locked));
            return false;
        }
        if (!form.checkName(id)) {
            showError(getString(R.string.dlg_bad_name));
            if (form.etName != null) {
                form.etName.requestFocus();
            }
            return false;
        }
        Profile cur = draft.values.snapshot();
        form.store(cur);
        if (!Profiles.commitDraft(this, cur, draft.revision, draft.cert, draft.key)) {
            showError(getString(Profiles.live(id) ? R.string.editor_locked : R.string.web_err_save));
            return false;
        }
        LogSink.i(TAG, "saved profile " + id);
        return true;
    }

    /** Back with unsaved edits asks; without them it is a plain exit. */
    private void attemptClose() {
        if (!importing && !draft.extendedDirty && !form.differs(draft.baseline)) {
            finish();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_dirty_title)
                .setMessage(R.string.editor_dirty_text)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    if (save()) {
                        finish();
                    }
                })
                .setNeutralButton(R.string.dlg_discard_and_switch, (d, w) -> finish())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @Override
    public void onBackPressed() {
        attemptClose();
    }

    // ------------------------------------------------------------- FormGrid.Host

    @Override
    public void onFormChanged() {
        if (btnSave == null || form == null) return;
        boolean ok = form.checkName(id) && !locked && !importing;
        btnSave.setEnabled(ok);
        btnSave.setAlpha(ok ? 1f : 0.4f);
    }

    @Override
    public void onOpenExtended() {
        refreshLock();
        if (locked) return;
        Intent i = new Intent(this, ExtendedParamsActivity.class);
        Profile block = new Profile(); // no credentials or server identity in the Intent
        Profiles.copyExtended(draft.values, block);
        i.putExtra("extended", block);
        i.putExtra("revision", draft.revision);
        i.putExtra("profile", id);
        startActivityForResult(i, REQ_EXTENDED);
    }

    /**
     * UI-17/B3: autostart is written at once and on its own. It changes nothing
     * about a running tunnel, so a locked profile may still toggle it.
     */
    @Override
    public void onAutoconnectToggled(boolean on) {
        synchronized (Profiles.class) {
            if (!Profiles.ids(this).contains(id) || Profiles.revision(this, id) != draft.revision) {
                form.setAutoconnectSilently(draft.baseline.autoconnect);
                showError(getString(R.string.web_err_save));
                return;
            }
            Profile cur = Profiles.load(this, id);
            if (cur.autoconnect == on) return;
            cur.autoconnect = on;
            if (!Profiles.save(this, cur)) {
                form.setAutoconnectSilently(!on);
                showError(getString(R.string.web_err_save)); return;
            }
            draft.values.autoconnect = draft.baseline.autoconnect = on;
            draft.revision = Profiles.revision(this, id);
        }
        LogSink.i(TAG, "autoconnect " + on + " for " + id);
    }

    @Override
    public void onPickCert(boolean isCert) {
        refreshLock();
        if (importing) return;
        if (locked) {
            showError(getString(R.string.editor_locked));
            return;
        }
        Intent i = new Intent(android.os.Build.VERSION.SDK_INT >= 19
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, isCert ? REQ_CERT : REQ_KEY);
        } catch (Throwable t) {
            showError(getString(R.string.cert_pick_failed));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_EXTENDED) {
            if (resultCode == RESULT_OK && data != null && !Profiles.live(id) && draft != null
                    && Profiles.revision(this, id) == draft.revision) {
                Profile block = (Profile) data.getSerializableExtra("extended");
                if (block != null) {
                    Profiles.copyExtended(block, draft.values);
                    draft.extendedDirty = true;
                    form.adoptExtended(draft.values);
                }
            }
            return;
        }
        if (requestCode == REQ_CERT || requestCode == REQ_KEY) {
            if (resultCode == RESULT_OK) {
                onPemPicked(requestCode, data);
            }
        }
    }

    /**
     * Copies the picked PEM next to the profile. The path lands in the profile
     * on Save: a picked file must not replace the live certificate by itself.
     */
    private void onPemPicked(int requestCode, Intent data) {
        if (data == null || data.getData() == null) {
            return;
        }
        if (draft == null || Profiles.live(id) || importing) {
            if (draft != null) showError(getString(R.string.editor_locked));
            return;
        }
        final boolean isCert = requestCode == REQ_CERT;
        final android.net.Uri uri = data.getData();
        importing = true;
        onFormChanged();
        new Thread(() -> {
            java.io.File staged = null;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                staged = PemFiles.stage(getCacheDir(), in);
            } catch (Exception failed) {
                if (staged != null) staged.delete();
                staged = null;
            }
            final java.io.File result = staged;
            runOnUiThread(() -> {
                importing = false;
                if (destroyed || isFinishing() || Profiles.live(id)
                        || Profiles.revision(this, id) != draft.revision || result == null) {
                    if (result != null) result.delete();
                    if (!destroyed && !isFinishing()) {
                        refreshLock();
                        showError(getString(locked ? R.string.editor_locked : R.string.cert_pick_failed));
                        onFormChanged();
                    }
                    return;
                }
                java.io.File previous = isCert ? draft.cert : draft.key;
                if (previous != null) previous.delete();
                if (isCert) draft.cert = result; else draft.key = result;
                form.setCertPath(isCert, result.getAbsolutePath());
                onFormChanged();
                toast(getString(R.string.editor_pem_picked));
            });
        }, "pem-import").start();
    }

    // ------------------------------------------------------------------- misc

    private void showError(String msg) {
        tvError.setText(msg);
        tvError.setVisibility(View.VISIBLE);
    }

    private void hideError() {
        if (tvError != null) {
            tvError.setVisibility(View.GONE);
        }
    }

    private void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private boolean isTelevision() {
        return getPackageManager().hasSystemFeature("android.software.leanback")
                || getPackageManager().hasSystemFeature("android.hardware.type.television");
    }
}
