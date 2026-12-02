package app.tilttorotate;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageEventsQuery;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

final class ForegroundActivity {
    private static final long INITIAL_LOOKBACK_MS = 30_000;
    private static final long MAX_LOOKBACK_MS = 24 * 60 * 60 * 1_000;
    private static final long EVENT_OVERLAP_MS = 2_000;

    private final Context context;
    private final UsageStatsManager usage;
    private final PackageManager packages;
    private final Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
    private ComponentName foreground;
    private long scannedAt;
    private long latestActivityEvent;

    ForegroundActivity(Context context) {
        this.context = context;
        usage = context.getSystemService(UsageStatsManager.class);
        packages = context.getPackageManager();
    }

    static boolean hasUsageAccess(Context context) {
        AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
        if (Build.VERSION.SDK_INT >= 29) {
            return appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName()) == AppOpsManager.MODE_ALLOWED;
        }
        return appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), context.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    ComponentName current() {
        if (!hasUsageAccess(context)) {
            foreground = null;
            scannedAt = 0;
            latestActivityEvent = 0;
            return null;
        }
        long now = System.currentTimeMillis();
        if (scannedAt == 0 || now < scannedAt) {
            foreground = null;
            latestActivityEvent = 0;
            scan(now - INITIAL_LOOKBACK_MS, now);
            if (latestActivityEvent == 0) {
                scan(now - MAX_LOOKBACK_MS, now);
            }
        } else {
            scan(scannedAt - EVENT_OVERLAP_MS, now);
        }
        scannedAt = now;
        return foreground;
    }

    private void scan(long start, long end) {
        UsageEvents events;
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                events = usage.queryEvents(new UsageEventsQuery.Builder(start, end)
                        .setEventTypes(UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED)
                        .build());
            } else {
                events = usage.queryEvents(start, end);
            }
        } catch (SecurityException permissionRevoked) {
            foreground = null;
            return;
        }
        if (events == null) {
            foreground = null;
            return;
        }
        UsageEvents.Event event = new UsageEvents.Event();
        while (events.getNextEvent(event)) {
            int type = event.getEventType();
            if (event.getTimeStamp() < latestActivityEvent
                    || (type != UsageEvents.Event.ACTIVITY_RESUMED && type != UsageEvents.Event.ACTIVITY_PAUSED)
                    || event.getPackageName() == null || event.getClassName() == null) {
                continue;
            }
            latestActivityEvent = event.getTimeStamp();
            ComponentName activity = ComponentName.createRelative(event.getPackageName(), event.getClassName());
            if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                foreground = activity;
            } else if (activity.equals(foreground)) {
                foreground = null;
            }
        }
    }

    boolean canSuggest(ComponentName activity, boolean targetLandscape) {
        if (activity == null || isHome(activity)) {
            return false;
        }
        ActivityInfo info = activityInfo(activity);
        if (info == null) {
            return false;
        }
        return switch (info.screenOrientation) {
            case ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                 ActivityInfo.SCREEN_ORIENTATION_USER,
                 ActivityInfo.SCREEN_ORIENTATION_FULL_USER -> true;
            case ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> targetLandscape;
            case ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> !targetLandscape;
            default -> false;
        };
    }

    boolean isHome(ComponentName activity) {
        return packages.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY).stream()
                .anyMatch(homeActivity -> activity.getPackageName().equals(homeActivity.activityInfo.packageName));
    }

    ActivityInfo activityInfo(ComponentName activity) {
        try {
            return packages.getActivityInfo(activity, 0);
        } catch (PackageManager.NameNotFoundException unavailable) {
            return null;
        }
    }

    boolean isPortraitOnly(ComponentName activity) {
        ActivityInfo info = activityInfo(activity);
        return info != null && isPortraitOnly(info);
    }

    boolean isPortraitOnlyApp(String packageName) {
        try {
            ActivityInfo[] activities = packages.getPackageInfo(packageName, PackageManager.GET_ACTIVITIES).activities;
            if (activities == null) {
                return false;
            }
            boolean foundPortrait = false;
            for (ActivityInfo activity : activities) {
                if (activity.enabled) {
                    if (!isPortraitOnly(activity)) {
                        return false;
                    }
                    foundPortrait = true;
                }
            }
            return foundPortrait;
        } catch (PackageManager.NameNotFoundException unavailable) {
            return false;
        }
    }

    private static boolean isPortraitOnly(ActivityInfo info) {
        return switch (info.screenOrientation) {
            case ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                 ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
                 ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
                 ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> true;
            default -> false;
        };
    }
}
