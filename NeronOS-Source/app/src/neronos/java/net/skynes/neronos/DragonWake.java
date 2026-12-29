package net.skynes.neronos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.View;

final class DragonWake extends View {
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bezel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final Path dent = new Path();
    private final float density = getResources().getDisplayMetrics().density;
    private final Vibrator motor;
    private final VibrationAttributes touch = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH);
    private SweepGradient spectrum;
    private long start, ready;
    private boolean listening, vibrating, processing;
    private float volume, peak;

    private final int accent;

    DragonWake(Context context, int accent) {
        super(context);
        this.accent = accent;
        motor = context.getSystemService(Vibrator.class);
        light.setStyle(Paint.Style.STROKE);
        bezel.setColor(0xff000000);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void begin(long availableMillis) {
        start = SystemClock.uptimeMillis();
        ready = 0;
        peak = volume = 0;
        listening = false;
        invalidate();
        vibrating = availableMillis > 0 && motor != null && motor.hasVibrator() && isHapticFeedbackEnabled()
                && Settings.System.getInt(getContext().getContentResolver(), Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0;
        if (vibrating && motor.hasAmplitudeControl()) {
            long[] timings = new long[64];
            int[] amplitudes = new int[timings.length];
            int count = 0;
            while (availableMillis > 0 && count < timings.length) {
                boolean beat = count % 2 == 0;
                long duration = Math.min(availableMillis, Math.min(44, 20 + count * 2));
                timings[count] = duration;
                amplitudes[count] = beat ? Math.min(44, 10 + count * 3) : 0;
                availableMillis -= duration;
                count++;
            }
            motor.vibrate(VibrationEffect.createWaveform(java.util.Arrays.copyOf(timings, count),
                    java.util.Arrays.copyOf(amplitudes, count), -1), touch);
        }
    }

    void hearing() {
        if (listening) return;
        listening = true;
        ready = SystemClock.uptimeMillis();
        if (vibrating) {
            if (motor.hasAmplitudeControl()) {
                motor.vibrate(VibrationEffect.createWaveform(new long[]{12, 16, 14}, new int[]{46, 64, 22}, -1), touch);
            } else performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        }
        invalidate();
    }

    void level(int value) { peak = Math.min(1f, Math.max(0f, (value - 15) / 55f)); }

    void processing(boolean enabled) {
        if (processing == enabled) return;
        processing = enabled;
        invalidate();
    }

    void stop() {
        if (vibrating) motor.cancel();
        vibrating = listening = false;
        start = 0;
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        float hue = hsv[0];
        int[] colors = new int[8];
        colors[0] = colors[7] = accent;
        hsv[2] = Math.max(.85f, hsv[2]);
        for (int index = 1; index < 7; index++) {
            hsv[0] = (hue + 360f * index / 7) % 360f;
            colors[index] = Color.HSVToColor(hsv);
        }
        spectrum = new SweepGradient(width / 2f, height / 2f, colors, null);
        light.setShader(spectrum);
        glow.setShader(new RadialGradient(0, 0, 1, accent, accent & 0x00ffffff, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        long now = SystemClock.uptimeMillis();
        if (processing) {
            float pulse = animate ? (float) Math.sin(now / 430f) : 0;
            int layer = canvas.save();
            canvas.translate(getWidth() * (.5f + .22f * pulse), getHeight());
            canvas.scale(getWidth() * .66f, density * (75 + 15 * pulse));
            glow.setAlpha(102);
            canvas.drawCircle(0, 0, 1, glow);
            canvas.restoreToCount(layer);
            if (animate) postInvalidateOnAnimation();
            return;
        }
        if (start == 0 || spectrum == null) return;
        float elapsed = animate ? now - start : 1200;
        float width = getWidth(), height = getHeight(), center = height * .32f;
        float burst = Math.max(0, 1 - elapsed / 920f);
        if (!listening && burst == 0) return;
        volume += (peak - volume) * .16f;
        float breath = listening && animate ? .5f + .5f * (float) Math.sin((now - ready) / 380f) : 0;
        float energy = Math.max(burst, listening ? .22f + .14f * breath + .48f * volume : 0);
        matrix.setRotate(animate ? -30f + elapsed * .024f + 85f * (1 - burst * burst) : 0, width / 2, height / 2);
        spectrum.setLocalMatrix(matrix);
        int saved = canvas.save();
        if (elapsed < 490) {
            float spread = Math.min(1, .065f + elapsed / 480f);
            dent.rewind();
            dent.addCircle(width, center, spread * (float) Math.hypot(width, height), Path.Direction.CW);
            canvas.clipPath(dent);
        }
        for (int layer = 12; layer > 0; layer--) {
            light.setStrokeWidth(density * (layer == 1 ? 3.5f : layer * (2.6f + 3f * energy)));
            light.setAlpha((int) ((layer == 1 ? 228 : 32 - 2 * layer) * energy));
            canvas.drawRoundRect(0, 0, width, height, 33 * density, 33 * density, light);
        }
        canvas.restoreToCount(saved);
        if (elapsed < 385) {
            float depth = density * 6 * (1 - elapsed / 385f);
            float span = density * 51;
            dent.rewind();
            dent.moveTo(width, center - span);
            dent.cubicTo(width, center - span * .6f, width - depth, center - span * .65f, width - depth, center - span * .34f);
            dent.lineTo(width - depth, center + span * .34f);
            dent.cubicTo(width - depth, center + span * .65f, width, center + span * .6f, width, center + span);
            dent.close();
            canvas.drawPath(dent, bezel);
        }
        if (animate) postInvalidateOnAnimation();
    }
}
