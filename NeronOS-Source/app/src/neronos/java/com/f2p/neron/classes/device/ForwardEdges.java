package com.f2p.neron.classes.device;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

import java.util.List;
import java.util.function.BooleanSupplier;

final class ForwardEdges implements AutoCloseable {
    private final Context context;
    private final WindowManager windows;
    private final float density;
    private final BooleanSupplier available;
    private final Runnable back, forward;
    private View left, right, arrow;

    ForwardEdges(Context context, BooleanSupplier available, Runnable back, Runnable forward) {
        this.context = context;
        this.available = available;
        this.back = back;
        this.forward = forward;
        windows = context.getSystemService(WindowManager.class);
        density = context.getResources().getDisplayMetrics().density;
    }

    void open() {
        left = add(false);
        right = add(true);
    }

    private int dp(int value) { return Math.round(value * density); }

    private View add(boolean next) {
        var insets = windows.getCurrentWindowMetrics().getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures());
        int width = Math.max(dp(16), Math.min(dp(32), next ? insets.right : insets.left));
        var params = new WindowManager.LayoutParams(width, dp(200),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.CENTER_VERTICAL | (next ? Gravity.RIGHT : Gravity.LEFT);
        params.setTitle(next ? "NeronForward" : "NeronBack");
        var view = new View(context) {
            private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                float center = next ? getWidth() - dp(1) : dp(1);
                marker.setColor(0x99263e42);
                marker.setStrokeWidth(dp(2));
                canvas.drawLine(center, 0, center, getHeight(), marker);
                marker.setColor(0xffc0dadd);
                marker.setStrokeWidth(dp(1));
                canvas.drawLine(center, 0, center, getHeight(), marker);
            }
        };
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        view.addOnLayoutChangeListener((source, x1, y1, x2, y2, oldX1, oldY1, oldX2, oldY2) ->
                source.setSystemGestureExclusionRects(List.of(new Rect(0, 0, source.getWidth(), source.getHeight()))));
        view.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private boolean tracking;

            @Override public boolean onTouch(View source, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    startX = event.getRawX();
                    startY = event.getRawY();
                    tracking = !next || available.getAsBoolean();
                    SettingsForward.mark("Neron.Forward.probeEdge");
                    return true;
                }
                float distance = (event.getRawX() - startX) * (next ? -1 : 1) / density;
                float vertical = (event.getRawY() - startY) / density;
                long time = event.getEventTime() - event.getDownTime();
                if (event.getPointerCount() != 1 || event.getActionMasked() == MotionEvent.ACTION_CANCEL) tracking = false;
                boolean commit = tracking && ForwardRoute.swipe(distance, vertical, time);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    tracking = false;
                    hide();
                    if (commit) (next ? forward : back).run();
                } else if (tracking && distance >= 12 && Math.abs(vertical) < distance && time <= 450) {
                    show(next, startY);
                } else hide();
                return true;
            }
        });
        windows.addView(view, params);
        return view;
    }

    private void show(boolean next, float touchY) {
        if (arrow != null) return;
        var params = new WindowManager.LayoutParams(dp(48), dp(48),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        params.setTitle("NeronDirection");
        params.setFitInsetsTypes(0);
        params.gravity = Gravity.TOP | (next ? Gravity.RIGHT : Gravity.LEFT);
        params.x = dp(14);
        params.y = Math.max(0, Math.round(touchY) - dp(118));
        var paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        var chevron = new Path();
        chevron.moveTo(next ? 20 : 28, 15);
        chevron.lineTo(next ? 28 : 20, 24);
        chevron.lineTo(next ? 20 : 28, 33);
        var indicator = new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                canvas.scale(density, density);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xff263e42);
                canvas.drawCircle(24, 24, 24, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(3.5f);
                paint.setColor(0xffc0dadd);
                canvas.drawPath(chevron, paint);
            }
        };
        indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        try {
            windows.addView(indicator, params);
            arrow = indicator;
        } catch (WindowManager.BadTokenException | SecurityException unavailable) {
            hide();
        }
    }

    private void hide() {
        if (arrow != null) windows.removeView(arrow);
        arrow = null;
    }

    @Override public void close() {
        hide();
        if (left != null) windows.removeView(left);
        if (right != null) windows.removeView(right);
        left = right = null;
    }
}
