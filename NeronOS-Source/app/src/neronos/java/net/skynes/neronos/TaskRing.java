package net.skynes.neronos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

final class TaskRing extends TextView {
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int accent;
    private int target = -1;
    private float sweep = 95;
    private ValueAnimator transition;

    TaskRing(Context context, int color) {
        super(context);
        accent = color;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        setGravity(Gravity.CENTER);
        setIncludeFontPadding(false);
        setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        setTextColor(color);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    boolean motion() {
        return ValueAnimator.areAnimatorsEnabled() && !getContext().getSystemService(PowerManager.class).isPowerSaveMode();
    }

    void progress(int percent) {
        if (target == percent) return;
        if (transition != null) transition.cancel();
        target = percent;
        float next = percent < 0 ? 95 : 3.6f * percent;
        if (percent < 0 || !isShown() || !motion()) {
            sweep = next;
            invalidate();
            return;
        }
        transition = ValueAnimator.ofFloat(sweep, next).setDuration(270);
        transition.addUpdateListener(animation -> {
            sweep = (float) animation.getAnimatedValue();
            invalidate();
        });
        transition.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (transition != null) transition.end();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        float diameter = Math.min(getWidth(), getHeight());
        float radius = diameter * .413f;
        float centerX = getWidth() / 2f, centerY = getHeight() / 2f;
        stroke.setStrokeWidth(diameter * .062f);
        stroke.setColor(ColorUtils.setAlphaComponent(accent, 50));
        canvas.drawCircle(centerX, centerY, radius, stroke);
        stroke.setColor(accent);
        float angle = -90;
        if (target < 0 && motion()) {
            angle += SystemClock.uptimeMillis() % 1400 * (360f / 1400);
            postInvalidateOnAnimation();
        }
        canvas.drawArc(centerX - radius, centerY - radius, centerX + radius, centerY + radius, angle, sweep, false, stroke);
        super.onDraw(canvas);
    }
}
