package app.tilttorotate;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.util.LinkedHashSet;
import java.util.Set;

final class ShortcutSettings {
    static final String TARGET = "target_package";
    static final String OPTIONS = "shortcut_options";
    static final int USB = 1;
    static final int WIRELESS = 2;
    static final int ACCESSIBILITY = 4;
    static final int USB_SECURITY = 8;
    static final int AUTOMATIC = USB | WIRELESS | ACCESSIBILITY;

    private static final String WIRELESS_DEBUGGING = "adb_wifi_enabled";
    private static final String PAUSED = "paused_settings";
    private static final String SERVICES = "paused_services";
    private static final String OPENED = "target_opened";

    private final ContentResolver resolver;
    private final SharedPreferences journal;

    ShortcutSettings(Context context) {
        resolver = context.getContentResolver();
        journal = context.getSharedPreferences("shortcut_restore", Context.MODE_PRIVATE);
    }

    static boolean canChangeSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    String target() {
        return journal.getString(TARGET, null);
    }

    boolean targetOpened() {
        return journal.getBoolean(OPENED, false);
    }

    void markTargetOpened() {
        journal.edit().putBoolean(OPENED, true).apply();
    }

    boolean pause(String packageName, int options) {
        try {
            if (!restore()) {
                return false;
            }
            int paused = 0;
            if ((options & USB) != 0 && isOn(Settings.Global.ADB_ENABLED)) {
                paused |= USB;
            }
            if ((options & WIRELESS) != 0 && isOn(WIRELESS_DEBUGGING)) {
                paused |= WIRELESS;
            }
            String services = (options & ACCESSIBILITY) != 0 ? enabledServices() : "";
            if (!services.isEmpty()) {
                paused |= ACCESSIBILITY;
            }
            if (paused == 0) {
                return true;
            }
            // Record the original state before changing any system settings.
            if (!journal.edit().putString(TARGET, packageName).putInt(PAUSED, paused)
                    .putString(SERVICES, services).putBoolean(OPENED, false).commit()) {
                return false;
            }
            boolean changed = true;
            if ((paused & ACCESSIBILITY) != 0) {
                changed = writeServices("");
            }
            if ((paused & WIRELESS) != 0) {
                changed &= writeDebugging(WIRELESS_DEBUGGING, false);
            }
            if ((paused & USB) != 0) {
                changed &= writeDebugging(Settings.Global.ADB_ENABLED, false);
            }
            return changed;
        } catch (SecurityException denied) {
            return false;
        }
    }

    boolean restore() {
        int paused = journal.getInt(PAUSED, 0);
        if (paused == 0) {
            return true;
        }
        int remaining = paused;
        try {
            if ((paused & USB) != 0 && writeDebugging(Settings.Global.ADB_ENABLED, true)) {
                remaining &= ~USB;
            }
            if ((paused & WIRELESS) != 0 && writeDebugging(WIRELESS_DEBUGGING, true)) {
                remaining &= ~WIRELESS;
            }
            if ((paused & ACCESSIBILITY) != 0) {
                Set<String> enabled = new LinkedHashSet<>();
                addServices(enabled, enabledServices());
                addServices(enabled, journal.getString(SERVICES, ""));
                if (writeServices(String.join(":", enabled))) {
                    remaining &= ~ACCESSIBILITY;
                }
            }
        } catch (SecurityException denied) {
            // Keep any unfinished changes available for recovery.
        }
        return remaining == 0 ? journal.edit().clear().commit()
                : recordRemaining(remaining);
    }

    private boolean recordRemaining(int remaining) {
        journal.edit().putInt(PAUSED, remaining).commit();
        return false;
    }

    boolean hasPausedAccessibility() {
        return (journal.getInt(PAUSED, 0) & ACCESSIBILITY) != 0;
    }

    private String enabledServices() {
        String services = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return services == null ? "" : services;
    }

    private static void addServices(Set<String> services, String encoded) {
        for (String service : encoded.split(":")) {
            if (!service.isEmpty()) {
                services.add(service);
            }
        }
    }

    private boolean writeServices(String services) {
        return Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services)
                && services.equals(enabledServices());
    }

    private boolean isOn(String key) {
        return Settings.Global.getInt(resolver, key, 0) > 0;
    }

    private boolean writeDebugging(String key, boolean enabled) {
        return Settings.Global.putInt(resolver, key, enabled ? 1 : 0) && isOn(key) == enabled;
    }
}
