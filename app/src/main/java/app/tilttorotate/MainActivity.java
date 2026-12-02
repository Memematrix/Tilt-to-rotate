package app.tilttorotate;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import app.tilttorotate.RotationPreferences.Corner;
import app.tilttorotate.RotationPreferences.Orientation;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

public final class MainActivity extends Activity {
    private TextView status;
    private Button overlayPermission;
    private Button writePermission;
    private Button usagePermission;
    private Button toggle;
    private Button restoreShortcut;
    private RotationPreferences preferences;

    private final Runnable serviceState = this::refreshControls;

    private final ContentObserver rotationSetting = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            refreshControls();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = new RotationPreferences(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.screen_background));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(32), dp(24), dp(24));
        scroll.addView(content);

        TextView title = text(R.string.app_name, 34, R.color.primary_text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        addRow(content, title, 0);
        addRow(content, text(R.string.intro, 17, R.color.secondary_text), 8);

        status = text(R.string.ready, 16, R.color.primary_text);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setBackground(roundedBackground(R.color.panel, 16));
        status.setPadding(dp(16), dp(14), dp(16), dp(14));
        addRow(content, status, 28);

        overlayPermission = button(false);
        overlayPermission.setOnClickListener(view -> openPermission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
        addRow(content, overlayPermission, 16);

        writePermission = button(false);
        writePermission.setOnClickListener(view -> openPermission(Settings.ACTION_MANAGE_WRITE_SETTINGS));
        addRow(content, writePermission, 8);

        usagePermission = button(false);
        usagePermission.setOnClickListener(view -> openPermission(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        addRow(content, usagePermission, 8);
        addRow(content, text(R.string.usage_explanation, 14, R.color.secondary_text), 8);

        toggle = button(true);
        toggle.setOnClickListener(view -> toggleSuggestions());
        addRow(content, toggle, 24);

        Button appControls = button(false);
        appControls.setText(R.string.app_controls);
        appControls.setOnClickListener(view -> startActivity(new Intent(this, AppControlsActivity.class)));
        addRow(content, appControls, 12);

        Button shortcutSetup = button(false);
        shortcutSetup.setText(R.string.shortcut_permission_setup);
        shortcutSetup.setOnClickListener(view -> ShortcutPermissionGuide.show(this));
        addRow(content, shortcutSetup, 8);

        restoreShortcut = button(false);
        restoreShortcut.setText(R.string.shortcut_restore);
        restoreShortcut.setOnClickListener(view -> {
            if (new ShortcutSettings(this).restore()) {
                stopService(new Intent(this, ShortcutRestoreService.class));
                refreshControls();
            } else {
                Toast.makeText(this, R.string.shortcut_restore_failed, Toast.LENGTH_LONG).show();
            }
        });
        addRow(content, restoreShortcut, 8);

        addRotationOptions(content);
        setContentView(scroll);
    }

    private void addRotationOptions(LinearLayout content) {
        addSwitch(content, R.string.low_power_mode, preferences.lowPowerMode(),
                (view, checked) -> preferences.setLowPowerMode(checked));
        addRow(content, text(R.string.low_power_hint, 14, R.color.secondary_text), 8);

        addPicker(content, R.string.button_size, new String[]{
                getString(R.string.size_small), getString(R.string.size_medium), getString(R.string.size_large)
        }, preferences::sizeChoice, preferences::setSizeChoice, 24);

        int[] seconds = RotationPreferences.DURATION_SECONDS;
        String[] durations = new String[seconds.length];
        for (int index = 0; index < seconds.length; index++) {
            durations[index] = getResources().getQuantityString(R.plurals.duration_seconds, seconds[index], seconds[index]);
        }
        addPicker(content, R.string.show_duration, durations,
                preferences::durationChoice, preferences::setDurationChoice, 8);

        addSwitch(content, R.string.allow_upside_down, preferences.allowsUpsideDown(),
                (view, checked) -> preferences.setAllowsUpsideDown(checked));

        TextView heading = text(R.string.button_position, 22, R.color.primary_text);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) {
            heading.setAccessibilityHeading(true);
        }
        addRow(content, heading, 24);
        addRow(content, text(R.string.button_position_hint, 14, R.color.secondary_text), 4);
        Corner[] corners = Corner.values();
        String[] choices = new String[corners.length + 1];
        choices[0] = getString(R.string.corner_default);
        for (int index = 0; index < corners.length; index++) {
            choices[index + 1] = getString(corners[index].label);
        }
        for (Orientation orientation : Orientation.values()) {
            addPicker(content, orientation.label, choices, () -> {
                Corner selected = preferences.selectedCorner(orientation);
                return selected == null ? 0 : selected.ordinal() + 1;
            }, index -> preferences.setCorner(orientation, index == 0 ? null : corners[index - 1]), 8);
        }
    }

    private void addSwitch(LinearLayout content, int title, boolean checked,
                           CompoundButton.OnCheckedChangeListener onChange) {
        Switch setting = new Switch(this);
        setting.setText(title);
        setting.setTextSize(16);
        setting.setTextColor(getColor(R.color.primary_text));
        setting.setMinHeight(dp(52));
        setting.setPadding(dp(14), dp(8), dp(14), dp(8));
        setting.setSwitchPadding(dp(12));
        setting.setBackground(roundedBackground(R.color.panel, 14));
        setting.setChecked(checked);
        setting.setOnCheckedChangeListener(onChange);
        addRow(content, setting, 24);
    }

    private void addPicker(LinearLayout content, int title, String[] options,
                           IntSupplier selected, IntConsumer select, int topMargin) {
        Button picker = button(false);
        picker.setText(getString(R.string.setting_selection, getString(title), options[selected.getAsInt()]));
        picker.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, selected.getAsInt(), (dialog, index) -> {
                    select.accept(index);
                    picker.setText(getString(R.string.setting_selection, getString(title), options[index]));
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        addRow(content, picker, topMargin);
    }

    @Override
    protected void onStart() {
        super.onStart();
        RotationService.addStateListener(serviceState);
        getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, rotationSetting);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshControls();
    }

    @Override
    protected void onStop() {
        getContentResolver().unregisterContentObserver(rotationSetting);
        RotationService.removeStateListener(serviceState);
        super.onStop();
    }

    private void refreshControls() {
        boolean canOverlay = Settings.canDrawOverlays(this);
        boolean canWrite = Settings.System.canWrite(this);
        boolean canCheckForeground = ForegroundActivity.hasUsageAccess(this);
        boolean ready = canOverlay && canWrite && canCheckForeground;
        boolean running = RotationService.isRunning();
        overlayPermission.setText(canOverlay ? R.string.overlay_granted : R.string.overlay_permission);
        writePermission.setText(canWrite ? R.string.write_granted : R.string.write_permission);
        usagePermission.setText(canCheckForeground ? R.string.usage_granted : R.string.usage_permission);
        toggle.setText(running ? R.string.stop : R.string.start);
        toggle.setEnabled(running || ready);
        toggle.setAlpha(toggle.isEnabled() ? 1f : 0.5f);
        restoreShortcut.setVisibility(new ShortcutSettings(this).target() == null ? View.GONE : View.VISIBLE);

        if (!ready) {
            status.setText(R.string.permissions_missing);
        } else if (RotationService.isAutoRotateEnabled(this)) {
            status.setText(R.string.auto_on);
        } else {
            status.setText(running ? R.string.active : R.string.ready);
        }
    }

    private void openPermission(String action) {
        Intent intent = new Intent(action, Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            try {
                startActivity(new Intent(action));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void toggleSuggestions() {
        Intent intent = new Intent(this, RotationService.class);
        if (RotationService.isRunning()) {
            stopService(intent);
            return;
        }
        if (!Settings.canDrawOverlays(this) || !Settings.System.canWrite(this)
                || !ForegroundActivity.hasUsageAccess(this)) {
            refreshControls();
            return;
        }

        OrientationEventListener sensor = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int degrees) {}
        };
        if (!sensor.canDetectOrientation()) {
            Toast.makeText(this, R.string.sensor_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            startForegroundService(intent);
        } catch (IllegalStateException | SecurityException unavailable) {
            Toast.makeText(this, R.string.start_failed, Toast.LENGTH_LONG).show();
            return;
        }

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("asked_for_notifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_for_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private TextView text(int label, int size, int color) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(getColor(color));
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    private Button button(boolean primary) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setTextSize(16);
        view.setTextColor(getColor(primary ? R.color.on_accent : R.color.accent));
        view.setMinimumHeight(dp(52));
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(
                ColorStateList.valueOf(primary ? 0x33FFFFFF : 0x22284BB5),
                roundedBackground(primary ? R.color.accent : R.color.panel, 14), null));
        return view;
    }

    private GradientDrawable roundedBackground(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(getColor(color));
        background.setCornerRadius(dp(radius));
        return background;
    }

    private void addRow(LinearLayout content, View view, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMargin);
        content.addView(view, params);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
