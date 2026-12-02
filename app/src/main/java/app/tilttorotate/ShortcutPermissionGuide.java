package app.tilttorotate;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Build;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

final class ShortcutPermissionGuide {
    private ShortcutPermissionGuide() {}

    static AlertDialog show(Activity activity) {
        String command = "adb shell pm grant " + activity.getPackageName() + " "
                + Manifest.permission.WRITE_SECURE_SETTINGS;

        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padding, padding, padding, padding);

        TextView status = addText(content, 0);
        status.setTextSize(18);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Runnable refresh = () -> status.setText(ShortcutSettings.canChangeSettings(activity)
                ? R.string.shortcut_permission_granted : R.string.shortcut_permission_missing);
        refresh.run();

        addText(content, padding / 2).setText(R.string.shortcut_permission_steps);
        TextView commandText = addText(content, padding / 2);
        commandText.setPadding(padding / 2, padding / 2, padding / 2, padding / 2);
        commandText.setBackgroundColor(activity.getColor(R.color.panel));
        commandText.setTypeface(Typeface.MONOSPACE);
        commandText.setText(command);
        addText(content, padding / 2).setText(R.string.shortcut_permission_verify);
        addText(content, padding / 2).setText(R.string.shortcut_permission_hyperos);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        AlertDialog guide = new AlertDialog.Builder(activity)
                .setTitle(R.string.shortcut_permission_setup)
                .setView(scroll)
                .setNegativeButton(R.string.shortcut_permission_done, null)
                .setNeutralButton(R.string.shortcut_copy_command, null)
                .setPositiveButton(R.string.shortcut_check_permission, null)
                .show();
        guide.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> refresh.run());
        guide.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.shortcut_adb_command), command));
            if (Build.VERSION.SDK_INT < 33) {
                Toast.makeText(activity, R.string.shortcut_command_copied, Toast.LENGTH_SHORT).show();
            }
        });
        return guide;
    }

    private static TextView addText(LinearLayout content, int topMargin) {
        TextView text = new TextView(content.getContext());
        text.setTextSize(14);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = topMargin;
        content.addView(text, params);
        return text;
    }
}
