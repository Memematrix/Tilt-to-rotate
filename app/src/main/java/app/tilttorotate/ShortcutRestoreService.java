package app.tilttorotate;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

public final class ShortcutRestoreService extends Service {
    private static final String CHANNEL = "shortcut_restore";
    private static final String RESTORE = "app.tilttorotate.RESTORE_SHORTCUT_SETTINGS";
    private static final int NOTIFICATION = 2;
    private static final long CHECK_MS = 1_000;
    private static final long OPEN_TIMEOUT_MS = 15_000;
    private static final long EXIT_DELAY_MS = 1_500;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable check = this::checkForeground;
    private ForegroundActivity foreground;
    private ShortcutSettings settings;
    private PowerManager power;
    private KeyguardManager keyguard;
    private long startedAt;
    private long exitedAt;

    @Override
    public void onCreate() {
        super.onCreate();
        foreground = new ForegroundActivity(this);
        settings = new ShortcutSettings(this);
        power = getSystemService(PowerManager.class);
        keyguard = getSystemService(KeyguardManager.class);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (settings.target() == null || (intent != null && RESTORE.equals(intent.getAction()))) {
            restoreAndStop();
            return START_NOT_STICKY;
        }
        Notification notification = makeNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION, notification);
        }
        startedAt = SystemClock.uptimeMillis();
        exitedAt = 0;
        handler.removeCallbacks(check);
        handler.postDelayed(check, CHECK_MS);
        return START_STICKY;
    }

    private void checkForeground() {
        String target = settings.target();
        if (target == null || !ForegroundActivity.hasUsageAccess(this)) {
            restoreAndStop();
            return;
        }
        if (power.isInteractive() && !keyguard.isKeyguardLocked()) {
            long now = SystemClock.uptimeMillis();
            ComponentName activity = foreground.current();
            if (activity != null && target.equals(activity.getPackageName())) {
                if (!settings.targetOpened()) {
                    settings.markTargetOpened();
                }
                exitedAt = 0;
            } else if (settings.targetOpened() && activity != null) {
                if (exitedAt == 0) {
                    exitedAt = now;
                } else if (now - exitedAt >= EXIT_DELAY_MS) {
                    restoreAndStop();
                    return;
                }
            } else if (!settings.targetOpened() && now - startedAt >= OPEN_TIMEOUT_MS) {
                restoreAndStop();
                return;
            } else {
                exitedAt = 0;
            }
        } else {
            exitedAt = 0;
        }
        handler.postDelayed(check, CHECK_MS);
    }

    private Notification makeNotification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.shortcut_notification_title), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent restore = PendingIntent.getService(this, 0,
                new Intent(this, ShortcutRestoreService.class).setAction(RESTORE), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_rotate)
                .setContentTitle(getString(R.string.shortcut_notification_title))
                .setContentText(getString(R.string.shortcut_notification_text))
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, getString(R.string.shortcut_restore), restore).build())
                .build();
    }

    private void restoreAndStop() {
        settings.restore();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(check);
        super.onDestroy();
    }
}
