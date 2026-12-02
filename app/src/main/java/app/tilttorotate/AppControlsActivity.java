package app.tilttorotate;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import app.tilttorotate.RotationPreferences.AppRule;

public final class AppControlsActivity extends Activity {
    private record InstalledApp(String packageName, String label) {}

    private RotationPreferences preferences;
    private Button detection;
    private EditText search;
    private CheckBox pausedOnly;
    private ArrayAdapter<String> rows;
    private List<InstalledApp> apps = new ArrayList<>();
    private final List<InstalledApp> displayedApps = new ArrayList<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener rulesChanged = (values, key) -> {
        if (RotationPreferences.PORTRAIT_ONLY_APPS.equals(key)
                || (key != null && key.startsWith(RotationPreferences.APP_RULE_PREFIX))) {
            updateRows();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = new RotationPreferences(this);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(getColor(R.color.screen_background));
        content.setPadding(dp(20), dp(12), dp(20), dp(12));
        content.setFocusableInTouchMode(true);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left + dp(20), safe.top + dp(12), safe.right + dp(20), safe.bottom + dp(12));
            }
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button back = new Button(this);
        back.setText(R.string.back);
        back.setAllCaps(false);
        back.setOnClickListener(view -> finish());
        header.addView(back);
        TextView title = new TextView(this);
        title.setText(R.string.app_controls);
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(12), 0, 0, 0);
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        header.addView(title);
        content.addView(header);

        detection = new Button(this);
        detection.setAllCaps(false);
        detection.setOnClickListener(view -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (ActivityNotFoundException unavailable) {
                Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
        content.addView(detection);

        TextView detectionHint = new TextView(this);
        detectionHint.setText(R.string.app_detection_hint);
        content.addView(detectionHint);

        TextView ruleHint = new TextView(this);
        ruleHint.setText(R.string.app_rule_hint);
        ruleHint.setPadding(0, dp(8), 0, dp(4));
        content.addView(ruleHint);

        search = new EditText(this);
        search.setHint(R.string.search_apps);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateRows(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        content.addView(search);

        pausedOnly = new CheckBox(this);
        pausedOnly.setText(R.string.show_paused_apps);
        pausedOnly.setMinHeight(dp(48));
        pausedOnly.setOnCheckedChangeListener((view, checked) -> updateRows());
        content.addView(pausedOnly);

        rows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        ListView list = new ListView(this);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> chooseRule(displayedApps.get(position)));
        content.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        TextView empty = new TextView(this);
        empty.setText(R.string.no_matching_apps);
        content.addView(empty);
        list.setEmptyView(empty);
        setContentView(content);
        content.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        detection.setText(AppWindowService.isConnected() ? R.string.app_detection_enabled : R.string.app_detection_enable);
        apps = installedApps();
        updateRows();
        preferences.values.registerOnSharedPreferenceChangeListener(rulesChanged);
    }

    @Override
    protected void onPause() {
        preferences.values.unregisterOnSharedPreferenceChangeListener(rulesChanged);
        super.onPause();
    }

    private List<InstalledApp> installedApps() {
        PackageManager packages = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, InstalledApp> byPackage = new LinkedHashMap<>();
        for (ResolveInfo activity : packages.queryIntentActivities(launcher, 0)) {
            String packageName = activity.activityInfo.packageName;
            if (!byPackage.containsKey(packageName) && !getPackageName().equals(packageName)) {
                String label = activity.activityInfo.applicationInfo.loadLabel(packages).toString();
                byPackage.put(packageName, new InstalledApp(packageName, label));
            }
        }
        List<InstalledApp> installed = new ArrayList<>(byPackage.values());
        installed.sort(Comparator.comparing(InstalledApp::label, String.CASE_INSENSITIVE_ORDER));
        return installed;
    }

    private void updateRows() {
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        displayedApps.clear();
        rows.setNotifyOnChange(false);
        rows.clear();
        for (InstalledApp app : apps) {
            AppRule rule = preferences.appRule(app.packageName());
            boolean detectedPortrait = rule == AppRule.AUTOMATIC && preferences.isAutomaticallyPaused(app.packageName());
            if ((pausedOnly.isChecked() && rule != AppRule.OFF && !detectedPortrait)
                    || (!app.label().toLowerCase(Locale.ROOT).contains(query) && !app.packageName().contains(query))) {
                continue;
            }
            displayedApps.add(app);
            int ruleLabel = detectedPortrait ? R.string.app_rule_portrait_only : rule.label;
            rows.add(getString(R.string.setting_selection, app.label(), getString(ruleLabel)));
        }
        rows.notifyDataSetChanged();
    }

    private void chooseRule(InstalledApp app) {
        AppRule[] rules = AppRule.values();
        String[] labels = new String[rules.length];
        for (int index = 0; index < rules.length; index++) {
            labels[index] = getString(rules[index].label);
        }
        new AlertDialog.Builder(this)
                .setTitle(app.label())
                .setSingleChoiceItems(labels, preferences.appRule(app.packageName()).ordinal(), (dialog, index) -> {
                    preferences.setAppRule(app.packageName(), rules[index]);
                    dialog.dismiss();
                })
                .setNeutralButton(R.string.shortcut_create, (dialog, which) -> chooseShortcutOptions(app))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void chooseShortcutOptions(InstalledApp app) {
        ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
        if (!shortcuts.isRequestPinShortcutSupported()) {
            Toast.makeText(this, R.string.shortcut_launcher_unsupported, Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(12));
        TextView intro = new TextView(this);
        intro.setText(R.string.shortcut_description);
        form.addView(intro);

        EditText label = new EditText(this);
        label.setSingleLine(true);
        label.setHint(R.string.shortcut_name);
        label.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        label.setText(getString(R.string.shortcut_default_name, app.label()));
        form.addView(label);

        CheckBox usb = shortcutOption(form, R.string.shortcut_usb);
        CheckBox wireless = shortcutOption(form, R.string.shortcut_wireless);
        wireless.setEnabled(Build.VERSION.SDK_INT >= 30);
        CheckBox accessibility = shortcutOption(form, R.string.shortcut_accessibility);
        CheckBox usbSecurity = shortcutOption(form, R.string.shortcut_usb_security_manual);
        TextView hint = new TextView(this);
        hint.setText(R.string.shortcut_restore_hint);
        form.addView(hint);
        if (!ShortcutSettings.canChangeSettings(this)) {
            Button setup = new Button(this);
            setup.setText(R.string.shortcut_permission_setup);
            setup.setAllCaps(false);
            setup.setOnClickListener(view -> ShortcutPermissionGuide.show(this));
            form.addView(setup);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(app.label())
                .setView(scroll)
                .setPositiveButton(R.string.shortcut_pin, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int options = 0;
            if (usb.isChecked()) options |= ShortcutSettings.USB;
            if (wireless.isChecked()) options |= ShortcutSettings.WIRELESS;
            if (accessibility.isChecked()) options |= ShortcutSettings.ACCESSIBILITY;
            if (usbSecurity.isChecked()) options |= ShortcutSettings.USB_SECURITY;
            String title = label.getText().toString().trim();
            if (title.isEmpty()) {
                label.setError(getString(R.string.shortcut_name));
            } else if (options == 0) {
                Toast.makeText(this, R.string.shortcut_choose_setting, Toast.LENGTH_SHORT).show();
            } else if (pinShortcut(shortcuts, app, title, options)) {
                dialog.dismiss();
            }
        });
    }

    private CheckBox shortcutOption(LinearLayout form, int title) {
        CheckBox option = new CheckBox(this);
        option.setText(title);
        option.setMinHeight(dp(48));
        form.addView(option);
        return option;
    }

    private boolean pinShortcut(ShortcutManager shortcuts, InstalledApp app, String title, int options) {
        try {
            Drawable appIcon = getPackageManager().getApplicationIcon(app.packageName());
            int size = Math.min(192, shortcuts.getIconMaxWidth());
            Bitmap icon = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            appIcon.setBounds(0, 0, size, size);
            appIcon.draw(new Canvas(icon));
            Intent launch = new Intent(this, ShortcutLaunchActivity.class).setAction(Intent.ACTION_VIEW)
                    .putExtra(ShortcutSettings.TARGET, app.packageName())
                    .putExtra(ShortcutSettings.OPTIONS, options);
            ShortcutInfo shortcut = new ShortcutInfo.Builder(this, UUID.randomUUID().toString())
                    .setShortLabel(title)
                    .setIcon(Icon.createWithBitmap(icon))
                    .setIntent(launch)
                    .build();
            if (shortcuts.requestPinShortcut(shortcut, null)) {
                return true;
            }
        } catch (PackageManager.NameNotFoundException unavailable) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show();
            return false;
        }
        Toast.makeText(this, R.string.shortcut_launcher_unsupported, Toast.LENGTH_LONG).show();
        return false;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
