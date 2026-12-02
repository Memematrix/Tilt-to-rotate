package app.tilttorotate;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

public final class AppWindowService extends AccessibilityService {
    private static final Set<Runnable> listeners = new HashSet<>();
    private static AppWindowService connectedService;
    private static ComponentName currentActivity;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ForegroundActivity foreground;
    private final Runnable reconcile = () -> {
        ComponentName activity = foreground.current();
        if (!Objects.equals(currentActivity, activity)) {
            publish(activity);
        }
    };

    static boolean isConnected() {
        return connectedService != null;
    }

    static ComponentName currentActivity() {
        return currentActivity;
    }

    static void addListener(Runnable listener) {
        listeners.add(listener);
        if (connectedService != null) {
            connectedService.updateSubscription();
        }
    }

    static void removeListener(Runnable listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) {
            currentActivity = null;
            if (connectedService != null) {
                connectedService.handler.removeCallbacks(connectedService.reconcile);
                connectedService.updateSubscription();
            }
        }
    }

    @Override
    protected void onServiceConnected() {
        foreground = new ForegroundActivity(this);
        connectedService = this;
        updateSubscription();
        publish(null);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (listeners.isEmpty() || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null || event.getClassName() == null
                || event.getClassName().length() == 0) {
            return;
        }
        ComponentName activity = ComponentName.createRelative(
                event.getPackageName().toString(), event.getClassName().toString());
        if (activity.equals(currentActivity)) {
            return;
        }
        if (foreground.activityInfo(activity) != null) {
            handler.removeCallbacks(reconcile);
            publish(activity);
        } else if (currentActivity == null || !activity.getPackageName().equals(currentActivity.getPackageName())) {
            // A dialog can emit a window event without an activity class. Check Usage Access once after it settles.
            handler.removeCallbacks(reconcile);
            handler.postDelayed(reconcile, 100);
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        handler.removeCallbacks(reconcile);
        connectedService = null;
        publish(null);
        super.onDestroy();
    }

    private void updateSubscription() {
        AccessibilityServiceInfo info = getServiceInfo();
        int events = listeners.isEmpty() ? 0 : AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        if (info != null && info.eventTypes != events) {
            info.eventTypes = events;
            setServiceInfo(info);
        }
    }

    private void publish(ComponentName activity) {
        if (listeners.isEmpty()) {
            return;
        }
        currentActivity = activity;
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
