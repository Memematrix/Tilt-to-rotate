package app.tilttorotate;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.view.animation.PathInterpolator;

final class RotationGlyph extends Drawable {
    private static final long START_HOLD_MS = 216;
    private static final long TURN_MS = 480;
    private static final long END_HOLD_MS = 504;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler;
    private ValueAnimator animator;
    private final Runnable beginCycle = this::beginCycle;
    private final Runnable startTurn = this::startTurn;
    private final float startAngle;
    private final float turn;
    private float angle;
    private boolean animating;

    RotationGlyph(Handler handler, boolean displayLandscape, int displayRotation, int heldRotation) {
        this.handler = handler;
        int delta = (heldRotation - displayRotation + 4) % 4;
        turn = delta == 3 ? 90f : -90f * delta;
        boolean naturallyLandscape = displayLandscape == (displayRotation % 2 == 0);
        float currentPose = (naturallyLandscape ? 90f : 0f) - 90f * displayRotation;
        // Draw in the locked display's coordinates so the held view shows the actual turn.
        startAngle = currentPose - turn;
        angle = startAngle;
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(1.45f);
    }

    void startAnimation() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            showTargetPose();
            return;
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(TURN_MS);
        animator.setInterpolator(new PathInterpolator(0.2f, 0f, 0.1f, 1f));
        animator.addUpdateListener(frame -> setAngle(startAngle + turn * frame.getAnimatedFraction()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (animating) {
                    handler.postDelayed(beginCycle, scaledHold(END_HOLD_MS));
                }
            }
        });
        animating = true;
        beginCycle();
    }

    void showTargetPose() {
        setAngle(startAngle + turn);
    }

    void stopAnimation() {
        if (animator == null) {
            return;
        }
        animating = false;
        handler.removeCallbacks(beginCycle);
        handler.removeCallbacks(startTurn);
        animator.cancel();
    }

    private void beginCycle() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            animating = false;
            showTargetPose();
            return;
        }
        // Leave the animator stopped while either pose is still.
        setAngle(startAngle);
        handler.postDelayed(startTurn, scaledHold(START_HOLD_MS));
    }

    private void startTurn() {
        animator.start();
    }

    private long scaledHold(long millis) {
        return Build.VERSION.SDK_INT >= 33 ? Math.round(millis * ValueAnimator.getDurationScale()) : millis;
    }

    private void setAngle(float nextAngle) {
        if (angle != nextAngle) {
            angle = nextAngle;
            invalidateSelf();
        }
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
        canvas.rotate(angle, 12, 12);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(6.5f, 2.5f, 17.5f, 21.5f, 2.4f, 2.4f, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(12, 5.7f, 0.9f, paint);
        canvas.restore();
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public int getIntrinsicWidth() {
        return 24;
    }

    @Override
    public int getIntrinsicHeight() {
        return 24;
    }
}
