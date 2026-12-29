package net.skynes.neronos.avatar;

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.os.PowerManager;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import androidx.core.content.res.ResourcesCompat;

import com.f2p.neron.BuildConfig;
import com.f2p.neron.R;

import net.skynes.neronos.voice.LocalSpeaker;

/** A screen-local, output-only view. It never opens an audio input or owns a conversation. */
public final class CompanionScene extends View implements LocalSpeaker.Playback {
    private final AvatarState state = new AvatarState();
    private final Runnable nextFrame = this::invalidate;
    private final ValueAnimator.DurationScaleChangeListener scaleChanged = scale -> post(this::refresh);
    private AvatarRenderer renderer;
    private MirrorPlayback mirror;
    private boolean firstVisit = true;
    private Drawable fallback;
    private boolean visible;
    private boolean saving;
    private SharedPreferences placement;
    private float downX, origin;
    private boolean dragging;
    private final BroadcastReceiver energy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { updatePower(); }
    };

    private void updatePower() {
        saving = getContext().getSystemService(PowerManager.class).isPowerSaveMode();
        if (saving) {
            resetDrag();
            cancel();
        }
        refresh();
    }

    public void enableHomeDrag(SharedPreferences preferences) {
        placement = preferences;
        View track = (View) getParent();
        track.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!dragging) setX(travel() * placement.getFloat("dragon_position", 0.5f));
        });
    }

    private int travel() { return Math.max(0, ((View) getParent()).getWidth() - getWidth()); }

    private void resetDrag() {
        if (dragging) {
            setX(Math.max(0, Math.min(travel(), origin)));
            getParent().requestDisallowInterceptTouchEvent(false);
            dragging = false;
        }
        setPressed(false);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (placement == null || !isEnabled()) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                downX = event.getRawX();
                origin = getX();
                dragging = false;
                setPressed(true);
            }
            case MotionEvent.ACTION_MOVE -> {
                float delta = event.getRawX() - downX;
                if (!dragging && Math.abs(delta) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    setPressed(false);
                }
                if (dragging) {
                    setX(Math.max(0, Math.min(travel(), origin + delta)));
                    return true;
                }
            }
            case MotionEvent.ACTION_CANCEL -> resetDrag();
            case MotionEvent.ACTION_UP -> {
                setPressed(false);
                if (dragging) {
                    dragging = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (travel() > 0) placement.edit().putFloat("dragon_position", getX() / travel()).apply();
                } else if (event.getX() >= 0 && event.getX() < getWidth()
                        && event.getY() >= 0 && event.getY() < getHeight()) {
                    performClick();
                }
            }
        }
        return true;
    }

    public CompanionScene(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
    }

    @Override public boolean performClick() {
        if (!isEnabled()) return false;
        super.performClick();
        if (mirror != null) mirror.tap();
        gesture(AvatarState.Gesture.WAVE);
        return true;
    }

    private void refresh() {
        boolean interactive = !saving && state.mode() == AvatarState.Mode.IDLE && ValueAnimator.areAnimatorsEnabled()
                && fallback == null;
        if (!interactive) resetDrag();
        setEnabled(interactive);
        setImportantForAccessibility(interactive ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        invalidate();
    }

    public void mode(AvatarState.Mode mode) {
        if (mode == state.mode()) return;
        state.mode(mode, SystemClock.uptimeMillis());
        if (mirror != null) mirror.mode(mode);
        refresh();
    }

    public void gesture(AvatarState.Gesture gesture) {
        if (saving || !ValueAnimator.areAnimatorsEnabled()) return;
        state.gesture(gesture, SystemClock.uptimeMillis());
        invalidate();
    }

    public void cancel() {
        if (mirror != null) mirror.stop();
        state.cancel();
        invalidate();
    }

    @Override public void started() {
        if (mirror != null && state.mode() == AvatarState.Mode.IDLE) mirror.started();
        state.speechStarted(SystemClock.uptimeMillis());
        invalidate();
    }

    @Override public void word(CharSequence text, int start, int end) {
        state.word(text, start, end, SystemClock.uptimeMillis());
        invalidate();
    }

    @Override public void ended() {
        if (mirror != null) mirror.ended();
        state.speechEnded();
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().registerReceiver(energy, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                Context.RECEIVER_NOT_EXPORTED);
        updatePower();
        if (BuildConfig.MASCOT_RUNTIME) {
            mirror = new MirrorPlayback(state.mode(), firstVisit, getContext());
            firstVisit = false;
        }
        ValueAnimator.registerDurationScaleChangeListener(scaleChanged);
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        resetDrag();
        getContext().unregisterReceiver(energy);
        if (mirror != null) {
            mirror.close();
            mirror = null;
        }
        ValueAnimator.unregisterDurationScaleChangeListener(scaleChanged);
        removeCallbacks(nextFrame);
        state.cancel();
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        if (visible) invalidate();
        else {
            removeCallbacks(nextFrame);
            if (mirror != null) mirror.stop();
            state.cancel();
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) invalidate();
        else cancel();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        removeCallbacks(nextFrame);
        if (fallback == null) {
            int saved = canvas.save();
            try {
                if (renderer == null) renderer = new AvatarRenderer();
                boolean animate = !saving && visible && hasWindowFocus() && ValueAnimator.areAnimatorsEnabled()
                        && state.mode() != AvatarState.Mode.PAUSED;
                long now = SystemClock.uptimeMillis();
                AvatarState.Pose pose = state.pose(now, animate);
                MirrorPlayback.Phone phone = animate && mirror != null ? mirror.frame(now) : null;
                renderer.draw(canvas, getWidth(), getHeight(), pose, phone);
                // Only a visible draw schedules another frame. No animator runs behind a closed screen.
                if (animate) postOnAnimationDelayed(nextFrame, state.active(now) || phone != null ? 25 : 58);
                return;
            } catch (RuntimeException failed) {
                Log.w("CompanionScene", "Using static dragon", failed);
                fallback = ResourcesCompat.getDrawable(getResources(), R.drawable.logo, getContext().getTheme());
                refresh();
            } finally {
                canvas.restoreToCount(saved);
            }
        }
        int size = Math.min(getWidth(), getHeight());
        int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
        fallback.setBounds(left, top, left + size, top + size);
        fallback.draw(canvas);
    }
}
