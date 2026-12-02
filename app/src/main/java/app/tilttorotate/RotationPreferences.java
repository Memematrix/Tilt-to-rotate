package app.tilttorotate;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Surface;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

final class RotationPreferences {
    static final String LOW_POWER_MODE = "low_power_mode";
    static final String APP_RULE_PREFIX = "app_rule_";
    static final String PORTRAIT_ONLY_APPS = "portrait_only_apps";
    private static final String ALLOW_UPSIDE_DOWN = "allow_upside_down";
    private static final String BUTTON_SIZE = "button_size";
    private static final String SHOW_DURATION = "show_duration";
    private static final int[] SIZE_DP = {40, 48, 60};
    static final int[] DURATION_SECONDS = {3, 5, 8};
    private static final int DEFAULT_CHOICE = 1;
    final SharedPreferences values;

    RotationPreferences(Context context) {
        values = context.getSharedPreferences("rotation_preferences", Context.MODE_PRIVATE);
    }

    boolean lowPowerMode() {
        return values.getBoolean(LOW_POWER_MODE, false);
    }

    void setLowPowerMode(boolean enabled) {
        values.edit().putBoolean(LOW_POWER_MODE, enabled).apply();
    }

    AppRule appRule(String packageName) {
        return switch (values.getString(APP_RULE_PREFIX + packageName, "")) {
            case "ON" -> AppRule.ON;
            case "OFF" -> AppRule.OFF;
            default -> AppRule.AUTOMATIC;
        };
    }

    void setAppRule(String packageName, AppRule rule) {
        SharedPreferences.Editor editor = values.edit();
        if (rule == AppRule.AUTOMATIC) {
            editor.remove(APP_RULE_PREFIX + packageName);
        } else {
            editor.putString(APP_RULE_PREFIX + packageName, rule.name());
        }
        editor.apply();
    }

    boolean isAutomaticallyPaused(String packageName) {
        return values.getStringSet(PORTRAIT_ONLY_APPS, Collections.emptySet()).contains(packageName);
    }

    void setPortraitOnlyApp(String packageName, boolean portraitOnly) {
        Set<String> knownApps = values.getStringSet(PORTRAIT_ONLY_APPS, Collections.emptySet());
        if (knownApps.contains(packageName) == portraitOnly) {
            return;
        }
        Set<String> updatedApps = new HashSet<>(knownApps);
        if (portraitOnly) {
            updatedApps.add(packageName);
        } else {
            updatedApps.remove(packageName);
        }
        values.edit().putStringSet(PORTRAIT_ONLY_APPS, updatedApps).apply();
    }

    enum AppRule {
        AUTOMATIC(R.string.app_rule_automatic),
        ON(R.string.app_rule_on),
        OFF(R.string.app_rule_off);

        final int label;

        AppRule(int label) {
            this.label = label;
        }
    }

    boolean allowsUpsideDown() {
        return values.getBoolean(ALLOW_UPSIDE_DOWN, true);
    }

    void setAllowsUpsideDown(boolean allowed) {
        values.edit().putBoolean(ALLOW_UPSIDE_DOWN, allowed).apply();
    }

    boolean allows(Orientation orientation) {
        return orientation != Orientation.UPSIDE_DOWN || allowsUpsideDown();
    }

    int sizeChoice() {
        return choice(BUTTON_SIZE, SIZE_DP.length);
    }

    void setSizeChoice(int index) {
        values.edit().putInt(BUTTON_SIZE, index).apply();
    }

    int sizeDp() {
        return SIZE_DP[sizeChoice()];
    }

    int durationChoice() {
        return choice(SHOW_DURATION, DURATION_SECONDS.length);
    }

    void setDurationChoice(int index) {
        values.edit().putInt(SHOW_DURATION, index).apply();
    }

    long durationMillis() {
        return DURATION_SECONDS[durationChoice()] * 1_000L;
    }

    private int choice(String key, int count) {
        int index = values.getInt(key, DEFAULT_CHOICE);
        return index >= 0 && index < count ? index : DEFAULT_CHOICE;
    }

    Corner selectedCorner(Orientation orientation) {
        String selected = values.getString(orientation.preferenceKey(), null);
        for (Corner corner : Corner.values()) {
            if (corner.name().equals(selected)) {
                return corner;
            }
        }
        return null;
    }

    void setCorner(Orientation orientation, Corner corner) {
        SharedPreferences.Editor editor = values.edit();
        if (corner == null) {
            editor.remove(orientation.preferenceKey());
        } else {
            editor.putString(orientation.preferenceKey(), corner.name());
        }
        editor.apply();
    }

    Corner displayCorner(Orientation orientation, int turn) {
        Corner heldCorner = selectedCorner(orientation);
        if (heldCorner == null) {
            heldCorner = switch (turn) {
                case Surface.ROTATION_90 -> orientation.landscape ? Corner.TOP_RIGHT : Corner.BOTTOM_RIGHT;
                case Surface.ROTATION_180, Surface.ROTATION_270 ->
                        orientation.landscape ? Corner.TOP_LEFT : Corner.BOTTOM_RIGHT;
                default -> Corner.BOTTOM_RIGHT;
            };
        }
        return heldCorner.inDisplayCoordinates(turn);
    }

    enum Orientation {
        PORTRAIT(R.string.orientation_portrait, false),
        LANDSCAPE_CAMERA_LEFT(R.string.orientation_landscape_left, true),
        LANDSCAPE_CAMERA_RIGHT(R.string.orientation_landscape_right, true),
        UPSIDE_DOWN(R.string.orientation_upside_down, false);

        final int label;
        final boolean landscape;

        Orientation(int label, boolean landscape) {
            this.label = label;
            this.landscape = landscape;
        }

        static Orientation fromRotation(boolean landscape, int rotation) {
            if (landscape) {
                return rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_180
                        ? LANDSCAPE_CAMERA_LEFT : LANDSCAPE_CAMERA_RIGHT;
            }
            return rotation == Surface.ROTATION_180 || rotation == Surface.ROTATION_270
                    ? UPSIDE_DOWN : PORTRAIT;
        }

        private String preferenceKey() {
            return "corner_" + name();
        }
    }

    enum Corner {
        TOP_LEFT(R.string.corner_top_left, false, false),
        TOP_RIGHT(R.string.corner_top_right, true, false),
        BOTTOM_LEFT(R.string.corner_bottom_left, false, true),
        BOTTOM_RIGHT(R.string.corner_bottom_right, true, true);

        final int label;
        final boolean right;
        final boolean bottom;

        Corner(int label, boolean right, boolean bottom) {
            this.label = label;
            this.right = right;
            this.bottom = bottom;
        }

        private Corner inDisplayCoordinates(int turn) {
            // Map the corner from the held view back to the still-locked display.
            return switch (turn) {
                case Surface.ROTATION_90 -> fromEdges(!bottom, right);
                case Surface.ROTATION_180 -> fromEdges(!right, !bottom);
                case Surface.ROTATION_270 -> fromEdges(bottom, !right);
                default -> this;
            };
        }

        private static Corner fromEdges(boolean right, boolean bottom) {
            if (bottom) {
                return right ? BOTTOM_RIGHT : BOTTOM_LEFT;
            }
            return right ? TOP_RIGHT : TOP_LEFT;
        }
    }
}
