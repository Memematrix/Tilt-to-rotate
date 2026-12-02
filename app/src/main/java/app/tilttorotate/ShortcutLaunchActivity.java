package app.tilttorotate;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.widget.Toast;

public final class ShortcutLaunchActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable openWhenReady = this::openWhenReady;
    private ShortcutSettings settings;
    private String packageName;
    private Intent target;
    private int options;
    private long deadline;
    private boolean started;
    private boolean waitingToLaunch;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = new ShortcutSettings(this);
        packageName = getIntent().getStringExtra(ShortcutSettings.TARGET);
        options = getIntent().getIntExtra(ShortcutSettings.OPTIONS, 0);
        if (packageName == null || packageName.equals(getPackageName())) {
            finish();
            return;
        }
        target = getPackageManager().getLaunchIntentForPackage(packageName);
        if (target == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing() || started) {
            return;
        }
        started = true;
        if (!checkSettingsPermission()) {
            return;
        }
        if ((options & ShortcutSettings.USB_SECURITY) != 0) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.shortcut_usb_security)
                    .setMessage(R.string.shortcut_usb_security_prompt)
                    .setNeutralButton(R.string.shortcut_open_developer_settings, (dialog, which) -> openDeveloperOptions())
                    .setPositiveButton(R.string.shortcut_open_app, (dialog, which) -> prepareLaunch())
                    .setNegativeButton(android.R.string.cancel, (dialog, which) -> finish())
                    .setCancelable(false)
                    .show();
        } else {
            prepareLaunch();
        }
    }

    private void openDeveloperOptions() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            started = false;
        } catch (ActivityNotFoundException unavailable) {
            showError(R.string.settings_unavailable);
        }
    }

    private boolean checkSettingsPermission() {
        if ((options & ShortcutSettings.AUTOMATIC) == 0 || ShortcutSettings.canChangeSettings(this)) {
            return true;
        }
        ShortcutPermissionGuide.show(this).setOnDismissListener(dialog -> finish());
        return false;
    }

    private void prepareLaunch() {
        if (!checkSettingsPermission()) {
            return;
        }
        if ((options & ShortcutSettings.AUTOMATIC) != 0) {
            if (!ForegroundActivity.hasUsageAccess(this)) {
                showError(R.string.shortcut_usage_needed);
                return;
            }
            if (!settings.pause(packageName, options)) {
                cancelLaunch(R.string.shortcut_change_failed);
                return;
            }
            if (settings.target() != null) {
                try {
                    startForegroundService(new Intent(this, ShortcutRestoreService.class));
                } catch (IllegalStateException | SecurityException unavailable) {
                    cancelLaunch(R.string.shortcut_change_failed);
                    return;
                }
            }
        }
        waitingToLaunch = true;
        deadline = SystemClock.uptimeMillis() + 3_000;
        handler.postDelayed(openWhenReady, settings.target() == null ? 0 : 250);
    }

    private void openWhenReady() {
        if (settings.hasPausedAccessibility() && !getSystemService(AccessibilityManager.class)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).isEmpty()) {
            if (SystemClock.uptimeMillis() >= deadline) {
                cancelLaunch(R.string.shortcut_change_failed);
            } else {
                handler.postDelayed(openWhenReady, 100);
            }
            return;
        }
        waitingToLaunch = false;
        try {
            startActivity(target);
            finish();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            cancelLaunch(R.string.shortcut_app_missing);
        }
    }

    private void cancelLaunch(int message) {
        waitingToLaunch = false;
        if (!settings.restore()) {
            showError(R.string.shortcut_restore_failed);
            return;
        }
        stopService(new Intent(this, ShortcutRestoreService.class));
        showError(message);
    }

    private void showError(int message) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.shortcut_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (waitingToLaunch) {
            handler.removeCallbacks(openWhenReady);
            settings.restore();
            stopService(new Intent(this, ShortcutRestoreService.class));
            finish();
        }
    }
}
