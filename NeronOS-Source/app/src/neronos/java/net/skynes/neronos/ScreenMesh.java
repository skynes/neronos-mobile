package net.skynes.neronos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;
import android.view.WindowManager;

final class ScreenMesh extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float unit = getResources().getDisplayMetrics().density;
    private float progress;

    private ScreenMesh(Context context) { super(context); }

    static void play(Context context, WindowManager windows) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        var mesh = new ScreenMesh(context);
        var params = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        params.setFitInsetsTypes(0);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setTitle("NeronScreenMesh");
        try { windows.addView(mesh, params); }
        catch (WindowManager.BadTokenException | SecurityException unavailable) { return; }
        var pulse = ValueAnimator.ofFloat(0, 1);
        pulse.setDuration(1250);
        pulse.addUpdateListener(animation -> {
            mesh.progress = animation.getAnimatedFraction();
            mesh.invalidate();
            if (mesh.progress >= 1 && mesh.getParent() != null) windows.removeView(mesh);
        });
        pulse.start();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        ink.setShader(new LinearGradient(0, height, width, 0,
                new int[]{0xff43f6ea, 0xff649aff, 0xffcb87ff, 0xffffb8de}, null, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        float width = getWidth(), height = getHeight(), step = 19 * unit;
        float wave = height * (1.12f - progress * 1.34f);
        float fade = Math.min(1, (1 - progress) * 4);
        ink.setStyle(Paint.Style.FILL);
        for (float row = height; row > 0; row -= step) {
            float strength = Math.max(0, 1 - Math.abs(row - wave) / (height * .32f));
            ink.setAlpha((int) (fade * (38 + 198 * strength)));
            for (float column = width / 2 % step; column < width; column += step) {
                canvas.drawCircle(column, row, unit * (.65f + strength), ink);
            }
        }
        ink.setStyle(Paint.Style.STROKE);
        for (int layer = 9; layer > 0; layer--) {
            float inset = 3 * unit;
            ink.setStrokeWidth(layer * 3 * unit);
            ink.setAlpha((int) (fade * (layer == 1 ? 230 : 13)));
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, 30 * unit, 30 * unit, ink);
        }
    }
}
