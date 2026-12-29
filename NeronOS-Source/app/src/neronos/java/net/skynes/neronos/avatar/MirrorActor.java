package net.skynes.neronos.avatar;

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

final class MirrorActor extends View {
    private final SharedPreferences positions;
    private final String id;
    private final boolean companion;
    private boolean paired;
    private float homeX, homeY;
    private final AvatarRenderer renderer = new AvatarRenderer();
    private final AvatarState avatar = new AvatarState();
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path star = new Path();
    private final Runnable frame = this::invalidate;
    private final ValueAnimator.DurationScaleChangeListener animations = scale -> post(this::refresh);
    private final BroadcastReceiver battery = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };
    private final int slop;
    private boolean visible, moving, held, dragging, touchedDragon, behindQuestion;
    private boolean present = true, interactive = true;
    private float centerX, centerY, size, downX, downY, startX, startY, targetX, targetY;
    private long flight, lastFrame, nextTrip;
    private java.util.function.IntConsumer turn;
    private java.util.function.BiPredicate<Float, Float> behind;
    private java.util.function.BiPredicate<Float, Float> drop;
    private Runnable explore;
    private MirrorActor partner;

    void partner(MirrorActor actor) { partner = actor; }

    void react(AvatarState.Gesture gesture) {
        if (!playing()) return;
        long now = SystemClock.uptimeMillis();
        if (partner != null && partner.playing()) avatar.glance(partner.centerX - centerX, partner.centerY - centerY, now);
        avatar.gesture(gesture, now);
        nextTrip = now + 14000;
        invalidate();
    }
    private String trick = "";

    public void setDesks(java.util.function.IntConsumer turn, java.util.function.BiPredicate<Float, Float> behind,
                         java.util.function.BiPredicate<Float, Float> drop, Runnable explore) {
        this.turn = turn;
        this.behind = behind;
        this.drop = drop;
        this.explore = explore;
    }

    public void cross(int direction) {
        if (!moving || getWidth() == 0) return;
        held = false;
        centerX = direction > 0 ? -size * .26f : getWidth() + size * .26f;
        visit(homeX, homeY);
        trick = "cross";
    }

    public void interact(String action, float left, float top) {
        if (!moving) return;
        visit(left, action.equals("sit") ? top - size * .31f : top);
        trick = action;
        avatar.gesture(action.equals("play") ? AvatarState.Gesture.LAUGH : AvatarState.Gesture.WAVE, flight);
    }

    MirrorActor(Context context, SharedPreferences positions, boolean companion) {
        super(context);
        this.positions = positions;
        this.companion = companion;
        id = companion ? "companion" : "primary";
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
        star.moveTo(0, -1);
        star.quadTo(.12f, -.12f, .82f, 0);
        star.quadTo(.12f, .12f, 0, 1);
        star.quadTo(-.12f, .12f, -.82f, 0);
        star.quadTo(-.12f, -.12f, 0, -1);
        star.close();
    }


    public void setLayer(boolean present, boolean interactive) {
        if (this.present == present && this.interactive == interactive) return;
        this.present = present;
        this.interactive = interactive;
        held = touchedDragon = false;
        setImportantForAccessibility(present && interactive ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO);
        refresh();
    }

    public boolean participates() { return present && interactive; }
    public boolean playing() { return getVisibility() == VISIBLE && participates() && moving && !held; }
    public float handX() { return centerX - size * .19f; }
    public float handY() { return centerY + size * .18f; }

    public void setPaused(boolean paused) {
        avatar.mode(paused ? AvatarState.Mode.PAUSED : AvatarState.Mode.IDLE, SystemClock.uptimeMillis());
        refresh();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().registerReceiver(battery, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED);
        ValueAnimator.registerDurationScaleChangeListener(animations);
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        ValueAnimator.unregisterDurationScaleChangeListener(animations);
        getContext().unregisterReceiver(battery);
        removeCallbacks(frame);
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean shown) {
        super.onVisibilityAggregated(shown);
        visible = shown;
        refresh();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        refresh();
    }

    public void behindQuestion(boolean value) {
        behindQuestion = value;
        refresh();
    }

    private void refresh() {
        boolean animate = present && visible && (hasWindowFocus() || behindQuestion) && ValueAnimator.areAnimatorsEnabled()
                && !getContext().getSystemService(PowerManager.class).isPowerSaveMode()
                && avatar.mode() != AvatarState.Mode.PAUSED;
        if (moving != animate) {
            moving = animate;
            held = dragging = false;
            flight = 0;
            lastFrame = SystemClock.uptimeMillis();
            nextTrip = lastFrame + (companion ? 21000 : 14000);
            if (animate) avatar.gesture(AvatarState.Gesture.WAVE, lastFrame);
            else avatar.cancel();
        }
        removeCallbacks(frame);
        invalidate();
    }

    void setPaired(boolean value) {
        if (paired == value) return;
        paired = value;
        place(getWidth(), getHeight());
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        place(width, height);
    }

    private void place(int width, int height) {
        size = Math.min(width * .89f, height * .57f) * (companion ? .43f : paired ? .76f : 1f);
        float horizontal = companion ? .76f : paired ? .38f : .5f;
        homeX = centerX = clamp(width * positions.getFloat(id + ".x", horizontal), width);
        homeY = centerY = clamp(height * positions.getFloat(id + ".y", companion ? .63f : .47f), height);
        flight = 0;
    }

    private float clamp(float value, int extent) {
        float margin = size * .38f;
        return Math.max(margin, Math.min(extent - margin, value));
    }

    private void anchor(float left, float top) {
        homeX = clamp(left, getWidth());
        homeY = clamp(top, getHeight());
        flight = 0;
        positions.edit().putFloat(id + ".x", homeX / getWidth()).putFloat(id + ".y", homeY / getHeight()).apply();
    }

    private void visit(float left, float top) {
        trick = "";
        flight = SystemClock.uptimeMillis();
        targetX = Math.max(0, Math.min(getWidth(), left));
        targetY = Math.max(0, Math.min(getHeight(), top));
        nextTrip = flight + 23500;
        invalidate();
    }

    @Override public boolean performClick() {
        super.performClick();
        if (moving && interactive) {
            if (companion || touchedDragon) {
                react(AvatarState.Gesture.LAUGH);
                if (partner != null) partner.react(AvatarState.Gesture.NOD);
            }
            else visit(downX, downY);
        }
        return true;
    }

    public boolean covers(float left, float top) {
        return participates() && Math.hypot(centerX - left, centerY - top) < size * .36f;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float deltaX = event.getX() - downX, deltaY = event.getY() - downY;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                downX = event.getX();
                downY = event.getY();
                startX = centerX;
                startY = centerY;
                touchedDragon = covers(downX, downY);
                if (companion && !touchedDragon) return false;
                if (!touchedDragon && behind != null && behind.test(downX, downY)) return false;
                held = moving && touchedDragon;
                dragging = false;
            }
            case MotionEvent.ACTION_MOVE -> {
                dragging |= Math.hypot(deltaX, deltaY) > slop;
                if (held && dragging) visit(startX + deltaX, startY + deltaY);
            }
            case MotionEvent.ACTION_UP -> {
                held = false;
                if (!dragging) performClick();
                else if (touchedDragon && moving && drop != null && drop.test(event.getX(), event.getY())) return true;
                else if (turn != null && Math.abs(deltaX) > Math.max(6 * slop, 1.4f * Math.abs(deltaY))
                        && (!touchedDragon || event.getX() < getWidth() * .08f || event.getX() > getWidth() * .92f)) {
                    turn.accept((deltaX < 0) != touchedDragon ? 1 : -1);
                }
                else if (moving && touchedDragon && dragging) anchor(startX + deltaX, startY + deltaY);
                else if (moving && participates()) visit(event.getX(), event.getY());
            }
            case MotionEvent.ACTION_CANCEL -> { held = dragging = false; flight = 0; }
        }
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        removeCallbacks(frame);
        if (!present) return;
        long now = SystemClock.uptimeMillis();
        float time = moving ? now % 120000 / 1000f + (companion ? 2.4f : 0) : 0;
        if (moving && !held && now >= nextTrip) {
            visit(centerX < getWidth() * .5f ? getWidth() : 0, getHeight() * .39f);
            if (interactive && explore != null) explore.run();
        }
        long age = now - flight;
        boolean visiting = moving && flight != 0 && age < 2750;
        float destinationX = homeX + size * .057f * (float) Math.sin(time * Math.PI / 6);
        float destinationY = homeY + size * .045f * (float) Math.sin(time * Math.PI / 2);
        if ((held && dragging) || (visiting && age < (trick.equals("sit") || trick.equals("hide") ? 2100 : 880))) {
            destinationX = targetX;
            destinationY = targetY;
            if (trick.equals("cross")) destinationY -= size * .17f * (float) Math.sin(age * Math.PI / 880);
        }
        float step = moving ? 1 - (float) Math.exp(-Math.min(80, now - lastFrame) / (held ? 52f : 190f)) : 1;
        lastFrame = now;
        centerX += (destinationX - centerX) * step;
        centerY += (destinationY - centerY) * step;
        float tilt = Math.max(-13, Math.min(13, (destinationX - centerX) * 45 / size));
        canvas.save();
        canvas.translate(centerX, centerY);
        if (visiting && trick.equals("hide")) {
            float scale = 1 - .85f * Math.min(1, Math.min(age, 2750 - age) / 600f);
            canvas.scale(scale, scale);
        }
        canvas.rotate(tilt);
        canvas.translate(-size / 2, -size / 2);
        float flap = moving ? (float) Math.sin(time * Math.PI * 3) * (visiting ? 13 : 5) : 0;
        renderer.draw(canvas, (int) size, (int) size, avatar.pose(now, moving), null, true, flap);
        canvas.restore();
        if (visiting && (trick.isEmpty() || trick.equals("play"))) {
            float side = targetX < getWidth() / 2f ? -1 : 1;
            float amount = Math.min(1, Math.max(0, (age - 400) / 350f));
            float sparkX = targetX + amount * (centerX + side * size * .19f - targetX);
            float sparkY = targetY + amount * (centerY + size * .21f - targetY);
            float radius = size * .085f * Math.min(1, (2750 - age) / 600f);
            canvas.save();
            canvas.translate(sparkX, sparkY);
            canvas.scale(radius, radius);
            light.setColor(0x42ffc976);
            canvas.drawCircle(0, 0, 1.2f, light);
            light.setColor(0xffffeda8);
            canvas.drawPath(star, light);
            canvas.restore();
        }
        if (moving) postOnAnimationDelayed(frame, visiting || held ? 16 : 40);
    }
}
