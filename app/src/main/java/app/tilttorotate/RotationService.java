package app.tilttorotate;

import android.animation.ObjectAnimator;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Toast;

import java.util.HashSet;
import java.util.Set;

import app.tilttorotate.RotationPreferences.AppRule;
import app.tilttorotate.RotationPreferences.Corner;
import app.tilttorotate.RotationPreferences.Orientation;

public final class RotationService extends Service {
    private static final String ACTION_STOP = "app.tilttorotate.STOP";
    private static final String CHANNEL_ID = "rotation_suggestions";
    private static final int NOTIFICATION_ID = 1;
    private static final int NO_ROTATION = -1;
    private static final int STANDARD_SAMPLE_US = 350_000;
    private static final int LOW_POWER_SAMPLE_US = 500_000;
    private static final long VISIBLE_SUGGESTION_CHECK_MS = 250;
    private static final long DETECTED_SUGGESTION_CHECK_MS = 1_000;
    private static final long ROTATION_ATTEMPT_CHECK_MS = 120;
    private static final long ROTATION_CHECK_MIN_MS = 230;
    private static final long ROTATION_CHECK_MAX_MS = 800;
    private static final String PREVIOUS_ROTATION = "previous_rotation";
    private static final String REQUESTED_ROTATION = "requested_rotation";

    private static final Set<Runnable> stateListeners = new HashSet<>();
    private static boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private DisplayManager displays;
    private PowerManager power;
    private KeyguardManager keyguard;
    private ForegroundActivity foreground;
    private SharedPreferences rotationJournal;
    private RotationPreferences preferences;
    private OrientationEventListener orientation;
    private ComponentName detectedActivity;
    private boolean observingWindows;
    private final Set<String> reviewedPortraitApps = new HashSet<>();
    private int orientationSampleUs;
    private boolean listening;
    private int pendingRotation = NO_ROTATION;
    private int stableRotation = NO_ROTATION;
    private int lastOfferedRotation = NO_ROTATION;
    private FrameLayout suggestionWindow;
    private ImageButton suggestion;
    private GradientDrawable suggestionCircle;
    private ComponentName suggestionActivity;
    private int suggestionDisplayRotation;
    private RotationGlyph glyph;
    private ObjectAnimator rejectionAnimation;
    private RotationAttempt rotationAttempt;
    private WindowManager overlayManager;
    private Context overlayContext;

    private final Runnable settleRotation = () -> {
        stableRotation = pendingRotation;
        lastOfferedRotation = NO_ROTATION;
        refreshSuggestion();
    };
    private final Runnable expireSuggestion = this::hideSuggestion;
    private final Runnable checkSuggestion = this::checkForegroundAndRotation;
    private final Runnable foregroundChanged = this::onForegroundChanged;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesChanged = (values, key) -> {
        if (RotationPreferences.LOW_POWER_MODE.equals(key)) {
            stopMonitoring();
            refreshMonitoring();
            return;
        }
        if (RotationPreferences.PORTRAIT_ONLY_APPS.equals(key)) {
            return;
        }
        hideSuggestion();
        lastOfferedRotation = NO_ROTATION;
        if (key != null && key.startsWith(RotationPreferences.APP_RULE_PREFIX)) {
            refreshMonitoring();
        }
        refreshSuggestion();
    };

    private record RotationAttempt(int target, long startedAt) {}

    private final ContentObserver autoRotateObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            refreshWindowSubscription();
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshWindowSubscription();
        }
    };

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {}

        @Override
        public void onDisplayRemoved(int displayId) {}

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                refreshSuggestion();
            }
        }
    };

    static boolean isRunning() {
        return running;
    }

    static void addStateListener(Runnable listener) {
        stateListeners.add(listener);
    }

    static void removeStateListener(Runnable listener) {
        stateListeners.remove(listener);
    }

    static boolean isAutoRotateEnabled(Context context) {
        return Settings.System.getInt(
                context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) != 0;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        displays = getSystemService(DisplayManager.class);
        power = getSystemService(PowerManager.class);
        keyguard = getSystemService(KeyguardManager.class);
        foreground = new ForegroundActivity(this);
        rotationJournal = getSharedPreferences("rotation_journal", MODE_PRIVATE);
        preferences = new RotationPreferences(this);
        preferences.values.registerOnSharedPreferenceChangeListener(preferencesChanged);
        restoreUnconfirmedRotation();
        configureOrientationListener();

        IntentFilter screenEvents = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        screenEvents.addAction(Intent.ACTION_SCREEN_ON);
        screenEvents.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, screenEvents, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, screenEvents);
        }
        getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, autoRotateObserver);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification notification = makeNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        if (!hasPermissions() || !orientation.canDetectOrientation()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        setRunning(true);
        refreshWindowSubscription();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        observeWindows(false);
        preferences.values.unregisterOnSharedPreferenceChangeListener(preferencesChanged);
        stopMonitoring();
        getContentResolver().unregisterContentObserver(autoRotateObserver);
        unregisterReceiver(screenReceiver);
        stopForeground(STOP_FOREGROUND_REMOVE);
        setRunning(false);
        super.onDestroy();
    }

    private Notification makeNotification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW));

        int immutable = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), immutable);
        Intent stopIntent = new Intent(this, RotationService.class).setAction(ACTION_STOP);
        PendingIntent stop = PendingIntent.getService(this, 0, stopIntent, immutable);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_rotate)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notification_text))
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stop).build())
                .build();
    }

    private void setRunning(boolean value) {
        running = value;
        for (Runnable listener : stateListeners) {
            listener.run();
        }
    }

    private boolean hasPermissions() {
        return Settings.canDrawOverlays(this) && Settings.System.canWrite(this)
                && ForegroundActivity.hasUsageAccess(this);
    }

    private void configureOrientationListener() {
        orientationSampleUs = preferences.lowPowerMode() ? LOW_POWER_SAMPLE_US : STANDARD_SAMPLE_US;
        orientation = new OrientationEventListener(this, orientationSampleUs) {
            @Override
            public void onOrientationChanged(int degrees) {
                trackOrientation(degrees);
            }
        };
    }

    private void refreshWindowSubscription() {
        observeWindows(running && power.isInteractive() && !keyguard.isKeyguardLocked() && !isAutoRotateEnabled(this));
        onForegroundChanged();
    }

    private void observeWindows(boolean observe) {
        if (observingWindows == observe) {
            return;
        }
        observingWindows = observe;
        if (observe) {
            AppWindowService.addListener(foregroundChanged);
        } else {
            AppWindowService.removeListener(foregroundChanged);
        }
    }

    private void onForegroundChanged() {
        if (!running) {
            return;
        }
        if (observingWindows && AppWindowService.isConnected() && power.isInteractive() && !keyguard.isKeyguardLocked()) {
            detectedActivity = AppWindowService.currentActivity();
            if (detectedActivity == null) {
                detectedActivity = foreground.current();
            }
            if (suggestionActivity != null && !suggestionActivity.equals(detectedActivity)) {
                hideSuggestion();
                lastOfferedRotation = NO_ROTATION;
            }
        } else {
            detectedActivity = null;
        }
        refreshMonitoring();
        if (suggestion != null && rotationAttempt == null) {
            handler.removeCallbacks(checkSuggestion);
            scheduleSuggestionCheck();
        }
        refreshSuggestion();
    }

    private boolean canMonitorDetectedActivity() {
        if (detectedActivity == null || foreground.isHome(detectedActivity)) {
            return false;
        }
        String packageName = detectedActivity.getPackageName();
        return switch (preferences.appRule(packageName)) {
            case OFF -> false;
            case ON -> true;
            case AUTOMATIC -> {
                boolean portraitOnly = foreground.isPortraitOnly(detectedActivity);
                if (portraitOnly && reviewedPortraitApps.add(packageName)
                        && foreground.isPortraitOnlyApp(packageName)) {
                    preferences.setPortraitOnlyApp(packageName, true);
                } else if (!portraitOnly && preferences.isAutomaticallyPaused(packageName)) {
                    reviewedPortraitApps.remove(packageName);
                    preferences.setPortraitOnlyApp(packageName, false);
                }
                // Use the current activity declaration so app updates and mixed-mode apps can rotate.
                yield !portraitOnly;
            }
        };
    }

    private void refreshMonitoring() {
        if (!running) {
            return;
        }
        if (!hasPermissions()) {
            stopMonitoring();
            stopSelf();
        } else if (!power.isInteractive() || keyguard.isKeyguardLocked() || isAutoRotateEnabled(this)
                || (AppWindowService.isConnected() && !canMonitorDetectedActivity())) {
            stopMonitoring();
        } else if (!listening) {
            configureOrientationListener();
            listening = true;
            if (Build.VERSION.SDK_INT >= 36) {
                displays.registerDisplayListener(getMainExecutor(),
                        DisplayManager.EVENT_TYPE_DISPLAY_CHANGED, displayListener);
            } else {
                displays.registerDisplayListener(displayListener, handler);
            }
            orientation.enable();
        }
    }

    private void stopMonitoring() {
        if (listening) {
            listening = false;
            orientation.disable();
            displays.unregisterDisplayListener(displayListener);
        }
        handler.removeCallbacks(settleRotation);
        pendingRotation = NO_ROTATION;
        stableRotation = NO_ROTATION;
        lastOfferedRotation = NO_ROTATION;
        hideSuggestion();
    }

    private void trackOrientation(int degrees) {
        if (!listening) {
            return;
        }
        int candidate = NO_ROTATION;
        if (degrees != OrientationEventListener.ORIENTATION_UNKNOWN) {
            int quadrant = (degrees + 45) / 90;
            if (Math.abs(degrees - quadrant * 90) <= 30) {
                // Sensor degrees run in the opposite direction from Surface rotation constants.
                candidate = (4 - quadrant) % 4;
            }
        }
        if (candidate == pendingRotation) {
            return;
        }
        handler.removeCallbacks(settleRotation);
        pendingRotation = candidate;
        if (candidate == NO_ROTATION) {
            // Keep the last offer when the phone is flat or between two orientations.
            hideSuggestion();
        } else if (candidate != stableRotation) {
            hideSuggestion();
            // Give the sensor time to report a correction before offering the new rotation.
            handler.postDelayed(settleRotation, orientationSampleUs / 1_000L + 25);
        } else {
            refreshSuggestion();
        }
    }

    private void refreshSuggestion() {
        if (!listening || rotationAttempt != null || stableRotation == NO_ROTATION
                || stableRotation != pendingRotation) {
            return;
        }
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null || !power.isInteractive() || keyguard.isKeyguardLocked() || isAutoRotateEnabled(this)) {
            hideSuggestion();
            return;
        }
        int currentRotation = display.getRotation();
        if (currentRotation == stableRotation) {
            hideSuggestion();
            lastOfferedRotation = NO_ROTATION;
        } else if (lastOfferedRotation != stableRotation) {
            boolean currentLandscape = isDisplayLandscape(display);
            boolean targetLandscape = currentLandscape ^ ((currentRotation - stableRotation) % 2 != 0);
            Orientation targetOrientation = Orientation.fromRotation(targetLandscape, stableRotation);
            if (!preferences.allows(targetOrientation)) {
                return;
            }
            ComponentName activity = foreground.current();
            if (activity != null && canOfferForApp(activity) && foreground.canSuggest(activity, targetLandscape)) {
                showSuggestion(display, activity, currentRotation, stableRotation, currentLandscape, targetOrientation);
            }
        }
    }

    private boolean canOfferForApp(ComponentName activity) {
        AppRule rule = preferences.appRule(activity.getPackageName());
        return rule != AppRule.OFF && (rule == AppRule.ON || !AppWindowService.isConnected()
                || !foreground.isPortraitOnly(activity));
    }

    private void showSuggestion(Display display, ComponentName activity, int currentRotation,
                                int target, boolean currentLandscape, Orientation targetOrientation) {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        if (overlayContext == null) {
            Context displayContext = createDisplayContext(display);
            overlayContext = Build.VERSION.SDK_INT >= 30
                    ? displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                    : displayContext;
            overlayManager = overlayContext.getSystemService(WindowManager.class);
        }
        ImageButton button = new ImageButton(overlayContext);
        int label = switch (targetOrientation) {
            case UPSIDE_DOWN -> R.string.rotate_to_upside_down;
            case PORTRAIT -> R.string.rotate_to_portrait;
            default -> currentLandscape ? R.string.rotate : R.string.rotate_to_landscape;
        };
        button.setContentDescription(getString(label));
        button.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        button.setTooltipText(getString(label));
        boolean animateSuggestion = !preferences.lowPowerMode();
        RotationGlyph icon = new RotationGlyph(handler, currentLandscape, currentRotation, target);
        if (!animateSuggestion) {
            icon.showTargetPose();
        }
        button.setImageDrawable(icon);
        button.setScaleType(ImageView.ScaleType.FIT_XY);
        int sizeDp = preferences.sizeDp();
        int diameter = dp(sizeDp);
        int touchSize = Math.max(dp(48), diameter);
        int inset = (touchSize - diameter) / 2;
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xFF202124);
        circle.setStroke(dp(1), 0xFF6D7078);
        RippleDrawable background = new RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), circle, null);
        button.setBackground(inset == 0 ? background : new InsetDrawable(background, inset));
        int padding = inset + dp(sizeDp * 11f / 48);
        button.setPadding(padding, padding, padding, padding);
        button.setOnClickListener(view -> applyRotation(target));

        FrameLayout frame = new FrameLayout(overlayContext);
        frame.setClipChildren(false);
        frame.addView(button, new FrameLayout.LayoutParams(touchSize, touchSize, Gravity.CENTER));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                touchSize + dp(12), touchSize, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        int turn = (target - currentRotation + 4) % 4;
        Corner corner = preferences.displayCorner(targetOrientation, turn);
        positionSuggestion(params, corner.right, corner.bottom);
        params.setTitle("Tilt to Rotate suggestion");
        lastOfferedRotation = target;
        try {
            overlayManager.addView(frame, params);
            suggestionWindow = frame;
            suggestion = button;
            glyph = icon;
            suggestionCircle = circle;
            suggestionActivity = activity;
            suggestionDisplayRotation = currentRotation;
            if (animateSuggestion) {
                button.setAlpha(0f);
                button.setScaleX(0.82f);
                button.setScaleY(0.82f);
                button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start();
                glyph.startAnimation();
            }
            handler.postDelayed(expireSuggestion, preferences.durationMillis());
            scheduleSuggestionCheck();
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException | SecurityException denied) {
            if (!Settings.canDrawOverlays(this)) {
                stopSelf();
            }
        }
    }

    @SuppressLint("RtlHardcoded") // Coordinates refer to the display's physical edges.
    private void positionSuggestion(WindowManager.LayoutParams params, boolean atRight, boolean atBottom) {
        int horizontalMargin = dp(6);
        int verticalMargin = dp(12);
        if (Build.VERSION.SDK_INT < 30) {
            params.gravity = (atBottom ? Gravity.BOTTOM : Gravity.TOP)
                    | (atRight ? Gravity.RIGHT : Gravity.LEFT);
            params.x = horizontalMargin;
            params.y = verticalMargin;
            return;
        }
        WindowMetrics metrics = overlayManager.getMaximumWindowMetrics();
        Rect bounds = metrics.getBounds();
        Insets insets = metrics.getWindowInsets().getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        params.setFitInsetsTypes(0);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.x = atRight
                ? Math.max(insets.left, bounds.width() - insets.right - params.width - horizontalMargin)
                : insets.left + horizontalMargin;
        params.y = atBottom
                ? Math.max(insets.top, bounds.height() - insets.bottom - params.height - verticalMargin)
                : insets.top + verticalMargin;
    }

    private void hideSuggestion() {
        if (rotationAttempt != null) {
            rotationAttempt = null;
            restoreUnconfirmedRotation();
        }
        handler.removeCallbacks(expireSuggestion);
        handler.removeCallbacks(checkSuggestion);
        if (suggestion == null) {
            return;
        }
        suggestion.animate().cancel();
        glyph.stopAnimation();
        if (rejectionAnimation != null) {
            rejectionAnimation.cancel();
            rejectionAnimation = null;
        }
        overlayManager.removeViewImmediate(suggestionWindow);
        suggestionWindow = null;
        suggestion = null;
        glyph = null;
        suggestionCircle = null;
        suggestionActivity = null;
    }

    private void applyRotation(int target) {
        if (rotationAttempt != null || suggestion == null) {
            return;
        }
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        ComponentName activity = foreground.current();
        if (!listening || pendingRotation != target || isAutoRotateEnabled(this) || display == null
                || !power.isInteractive() || keyguard.isKeyguardLocked() || !suggestionActivity.equals(activity)
                || !canOfferForApp(activity)) {
            hideSuggestion();
            return;
        }
        int current = display.getRotation();
        if (current == target || current != suggestionDisplayRotation) {
            hideSuggestion();
            return;
        }
        boolean targetLandscape = isDisplayLandscape(display) ^ ((current - target) % 2 != 0);
        if (!preferences.allows(Orientation.fromRotation(targetLandscape, target))) {
            hideSuggestion();
            return;
        }
        if (!foreground.canSuggest(activity, targetLandscape)) {
            showRotationBlocked();
            return;
        }
        if (!restoreUnconfirmedRotation()) {
            Toast.makeText(this, R.string.rotation_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        int previous = Settings.System.getInt(getContentResolver(), Settings.System.USER_ROTATION, current);
        // Persist the original preference before trying a system-wide write so a service restart can undo it.
        if (!rotationJournal.edit().putInt(PREVIOUS_ROTATION, previous)
                .putInt(REQUESTED_ROTATION, target).commit()) {
            Toast.makeText(this, R.string.rotation_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (Settings.System.putInt(getContentResolver(), Settings.System.USER_ROTATION, target)) {
                rotationAttempt = new RotationAttempt(target, SystemClock.uptimeMillis());
                suggestion.setClickable(false);
                handler.removeCallbacks(expireSuggestion);
                handler.removeCallbacks(checkSuggestion);
                handler.postDelayed(checkSuggestion, ROTATION_ATTEMPT_CHECK_MS);
                return;
            }
        } catch (SecurityException denied) {
            refreshMonitoring();
        }
        restoreUnconfirmedRotation();
        Toast.makeText(this, R.string.rotation_failed, Toast.LENGTH_SHORT).show();
    }

    private void checkForegroundAndRotation() {
        if (suggestion == null) {
            return;
        }
        ComponentName activity = foreground.current();
        if (rotationAttempt == null) {
            if (!suggestionActivity.equals(activity)) {
                hideSuggestion();
            }
        } else {
            checkRotationAttempt(activity);
        }
        scheduleSuggestionCheck();
    }

    private void scheduleSuggestionCheck() {
        if (suggestion == null) {
            return;
        }
        long interval = ROTATION_ATTEMPT_CHECK_MS;
        if (rotationAttempt == null) {
            // App-switch events already dismiss the overlay. Keep a slower check for missed events.
            interval = suggestionActivity.equals(AppWindowService.currentActivity())
                    ? DETECTED_SUGGESTION_CHECK_MS : VISIBLE_SUGGESTION_CHECK_MS;
        }
        handler.postDelayed(checkSuggestion, interval);
    }

    @SuppressLint("ApplySharedPref") // Confirming rotation must also clear the recovery record on disk.
    private void checkRotationAttempt(ComponentName activity) {
        boolean sameActivity = suggestionActivity.equals(activity);
        if ((activity != null && !sameActivity) || isAutoRotateEnabled(this)) {
            hideSuggestion();
            return;
        }
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        long elapsed = SystemClock.uptimeMillis() - rotationAttempt.startedAt();
        int target = rotationAttempt.target();
        int current = display == null ? NO_ROTATION : display.getRotation();
        if (elapsed >= ROTATION_CHECK_MIN_MS && sameActivity && current == target) {
            rotationJournal.edit().clear().commit();
            rotationAttempt = null;
            hideSuggestion();
            lastOfferedRotation = NO_ROTATION;
        } else if (elapsed >= ROTATION_CHECK_MAX_MS) {
            rotationAttempt = null;
            boolean restored = restoreUnconfirmedRotation();
            if (!sameActivity || !restored) {
                hideSuggestion();
                return;
            }
            showRotationBlocked();
        }
    }

    private boolean restoreUnconfirmedRotation() {
        int target = rotationJournal.getInt(REQUESTED_ROTATION, NO_ROTATION);
        if (target == NO_ROTATION) {
            return true;
        }
        int previous = rotationJournal.getInt(PREVIOUS_ROTATION, NO_ROTATION);
        try {
            int selected = Settings.System.getInt(getContentResolver(), Settings.System.USER_ROTATION, NO_ROTATION);
            if (previous != NO_ROTATION && selected == target
                    && !Settings.System.putInt(getContentResolver(), Settings.System.USER_ROTATION, previous)) {
                return false;
            }
        } catch (SecurityException denied) {
            return false;
        }
        return rotationJournal.edit().clear().commit();
    }

    private void showRotationBlocked() {
        suggestion.setClickable(false);
        suggestionCircle.setStroke(dp(2), 0xFFFF5A61);
        suggestion.setContentDescription(getString(R.string.rotation_blocked));
        rejectionAnimation = ObjectAnimator.ofFloat(suggestion, View.TRANSLATION_X,
                0, -dp(5), dp(5), -dp(4), dp(3), 0);
        rejectionAnimation.setDuration(340);
        rejectionAnimation.start();
        handler.removeCallbacks(expireSuggestion);
        handler.postDelayed(expireSuggestion, 1_050);
    }

    private boolean isDisplayLandscape(Display display) {
        return createDisplayContext(display).getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    private int dp(float value) {
        return Math.round(value * overlayContext.getResources().getDisplayMetrics().density);
    }
}
