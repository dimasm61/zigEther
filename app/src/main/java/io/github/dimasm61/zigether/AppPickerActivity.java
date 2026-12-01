package io.github.dimasm61.zigether;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Per-app picker (PAR-6): every installable app, search by label and package,
 * "Show system apps" off by default, the popular-apps preset and its reset.
 * One list at a time - the mode ("only chosen" / "except chosen") is picked on
 * the Extended screen and passed in; both lists keep living in the profile.
 *
 * <p>Invariant PAR-4: our own package is pinned to the tunnel, so it is shown
 * as a locked row and never enters either list.
 */
public class AppPickerActivity extends Activity {

    private static final String TAG = "AppPicker";

    private String[] preset;
    private final List<AppRow> rows = new ArrayList<>();
    private final List<AppRow> shown = new ArrayList<>();
    private final Set<String> chosen = new HashSet<>();
    private final Set<String> auto = new HashSet<>();
    private boolean editingAllow;

    private ListView list;
    private EditText etSearch;
    private CheckBox cbSystem;
    private TextView tvCounter;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemePref.wrap(LocaleHelper.wrapCurrent(base)));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(ThemePref.themeId(this));
        super.onCreate(savedInstanceState);
        LogSink.init(this);
        preset = getResources().getStringArray(R.array.preset_popular_apps);
        editingAllow = !"block".equals(getIntent().getStringExtra("mode"));
        // PAR-10: packages that vanished from the device must not survive
        chosen.addAll(NetLists.splitPackages(clean(
                getIntent().getStringExtra(editingAllow ? "allow" : "block"))));
        auto.addAll(NetLists.splitPackages(clean(
                getIntent().getStringExtra(editingAllow ? "autoAllow" : "autoBlock"))));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView title = new TextView(this);
        title.setText(getString(R.string.ext_pick_title,
                getString(editingAllow
                        ? R.string.ext_apps_only : R.string.ext_apps_except)));
        title.setTextSize(14);
        title.setTextColor(Pal.c(this, R.attr.pal_text));
        root.addView(title);

        // PAR-4: our own package stays inside the tunnel no matter what
        TextView self = caption();
        self.setText(getString(R.string.ext_pick_self));
        self.setTextColor(Pal.c(this, R.attr.pal_text_dim3));
        root.addView(self);

        etSearch = new EditText(this);
        etSearch.setHint(R.string.ext_pick_search);
        etSearch.setTextSize(13);
        etSearch.setSingleLine(true);
        etSearch.setBackgroundResource(R.drawable.field_bg);
        etSearch.setTextColor(Pal.c(this, R.attr.pal_text));
        etSearch.setHintTextColor(Pal.c(this, R.attr.pal_text_dim3));
        etSearch.setPadding(dp(6), 0, dp(6), 0);
        root.addView(etSearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        cbSystem = new CheckBox(this);
        cbSystem.setText(R.string.ext_pick_system);
        cbSystem.setTextSize(12);
        cbSystem.setTextColor(Pal.c(this, R.attr.pal_text_alt));
        cbSystem.setOnCheckedChangeListener((v, on) -> filter());
        root.addView(cbSystem);

        tvCounter = caption();
        root.addView(tvCounter);

        list = new ListView(this);
        list.setChoiceMode(ListView.CHOICE_MODE_NONE);
        list.setDivider(null);
        adapter = new PickerAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            AppRow r = shown.get(pos);
            if (r.pkg.equals(getPackageName())) {
                return;   // pinned
            }
            if (chosen.contains(r.pkg)) {
                chosen.remove(r.pkg);
                auto.remove(r.pkg);
            } else {
                chosen.add(r.pkg);
            }
            adapter.notifyDataSetChanged();
            updateCounter();
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        llp.topMargin = dp(4);
        root.addView(list, llp);

        root.addView(buildButtons());

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }

            @Override public void afterTextChanged(Editable s) {
                filter();
            }
        });
        setContentView(root);
        reloadApps();
        filter();
    }

    private PickerAdapter adapter;

    /** Packages from the profile that are really installed (PAR-10 hygiene). */
    private String clean(String text) {
        return SeVpnService.dropUninstalled(this, text);
    }

    private TextView caption() {
        TextView t = new TextView(this);
        t.setTextSize(10);
        t.setTextColor(Pal.c(this, R.attr.pal_text_dim2));
        return t;
    }

    private View buildButtons() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button popular = smallButton(R.string.ext_pick_popular, v -> pickPopular());
        Button reset = smallButton(R.string.ext_pick_reset_auto, v -> resetAuto());
        row.addView(popular, new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        rlp.leftMargin = dp(4);
        row.addView(reset, rlp);
        Button done = smallButton(R.string.action_save, v -> finishWithResult());
        done.setTextColor(Pal.c(this, R.attr.pal_accent_soft));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        dlp.leftMargin = dp(4);
        row.addView(done, dlp);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private Button smallButton(int textRes, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(textRes);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setBackgroundResource(R.drawable.btn_bg);
        b.setTextColor(Pal.c(this, R.attr.pal_text_value));
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setOnClickListener(l);
        return b;
    }

    private void reloadApps() {
        PackageManager pm = getPackageManager();
        List<ApplicationInfo> installed =
                pm.getInstalledApplications(PackageManager.GET_DISABLED_COMPONENTS);
        TreeSet<String> sorted = new TreeSet<>();
        for (ApplicationInfo ai : installed) {
            if (ai.packageName.equals(getPackageName())) {
                continue;
            }
            String label;
            try {
                label = pm.getApplicationLabel(ai).toString();
            } catch (Exception e) {
                label = ai.packageName;
            }
            boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            sorted.add(label + "\n" + ai.packageName + "\n" + (system ? "1" : "0"));
        }
        rows.clear();
        for (String line : sorted) {
            String[] f = line.split("\n");
            rows.add(new AppRow(f[1], f[0], "1".equals(f[2])));
        }
    }

    private void filter() {
        String q = etSearch.getText().toString().trim().toLowerCase();
        shown.clear();
        for (AppRow r : rows) {
            if (!cbSystem.isChecked() && r.system) {
                continue;
            }
            if (!q.isEmpty() && !r.label.toLowerCase().contains(q)
                    && !r.pkg.toLowerCase().contains(q)) {
                continue;
            }
            shown.add(r);
        }
        adapter.notifyDataSetChanged();
        updateCounter();
    }

    private void updateCounter() {
        tvCounter.setText(getString(R.string.ext_pick_counter, shown.size(), chosen.size()));
    }

    /** PAR-7: mark the installed subset of the preset; user picks stay. */
    private void pickPopular() {
        int added = 0;
        for (AppRow r : shown) {
            if (inPreset(r.pkg) && !chosen.contains(r.pkg)) {
                chosen.add(r.pkg);
                auto.add(r.pkg);
                added++;
            }
        }
        adapter.notifyDataSetChanged();
        updateCounter();
        LogSink.i(TAG, "preset: " + added + " apps marked");
    }

    private boolean inPreset(String pkg) {
        for (String p : preset) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    /** PAR-7: clear exactly the preset-placed marks, hands stay. */
    private void resetAuto() {
        chosen.removeAll(auto);
        auto.clear();
        adapter.notifyDataSetChanged();
        updateCounter();
    }

    private void finishWithResult() {
        if (editingAllow && chosen.isEmpty()) {
            // PAR-8: "only chosen" with an empty list = nothing but the app
            // itself inside the tunnel - refuse with a modal
            new AlertDialog.Builder(this)
                    .setMessage(R.string.ext_err_empty_allow)
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        Intent out = new Intent();
        out.putExtra("allow", editingAllow ? join(chosen)
                : getIntent().getStringExtra("allow"));
        out.putExtra("block", editingAllow ? getIntent().getStringExtra("block")
                : join(chosen));
        out.putExtra("autoAllow", editingAllow ? join(auto)
                : getIntent().getStringExtra("autoAllow"));
        out.putExtra("autoBlock", editingAllow ? getIntent().getStringExtra("autoBlock")
                : join(auto));
        setResult(RESULT_OK, out);
        finish();
    }

    private static String join(Set<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        return sb.toString();
    }

    private static final class AppRow {
        final String pkg;
        final String label;
        final boolean system;

        AppRow(String pkg, String label, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.system = system;
        }
    }

    private final class PickerAdapter extends android.widget.BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            AppRow r = shown.get(position);
            android.widget.CheckedTextView v = (android.widget.CheckedTextView) convertView;
            if (v == null) {
                v = new android.widget.CheckedTextView(AppPickerActivity.this);
                v.setBackgroundResource(R.drawable.field_bg);
                v.setTextSize(13);
                v.setTextColor(Pal.c(AppPickerActivity.this, R.attr.pal_text));
                v.setCheckMarkDrawable(getResources().getDrawable(
                        android.R.drawable.checkbox_off_background));
                v.setPadding(dp(8), dp(8), dp(8), dp(8));
                v.setMinHeight(dp(40));
            }
            v.setText(r.label + "\n" + r.pkg);
            v.setChecked(chosen.contains(r.pkg));
            return v;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
