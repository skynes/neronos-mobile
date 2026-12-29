package net.skynes.neronos.avatar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import java.util.Random;

public final class MirrorSky extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

    public MirrorSky(Context context, AttributeSet attrs) { super(context, attrs); }

    private void light(Canvas canvas, float centerX, float centerY, float radius, int color) {
        paint.setShader(new RadialGradient(centerX, centerY, radius, color, color & 0xffffff, Shader.TileMode.CLAMP));
        canvas.drawCircle(centerX, centerY, radius, paint);
        paint.setShader(null);
    }

    @Override protected void onDraw(Canvas canvas) {
        int width = getWidth(), height = getHeight();
        float unit = Math.min(width, height) / 400f;
        var random = new Random(7217);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                new int[]{0xff090a23, 0xff191951, 0xff543999, 0xffb174c7, 0xffffb9ac, 0xff4c427f, 0xff090d28},
                new float[]{0, .28f, .54f, .68f, .745f, .75f, 1}, Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);
        paint.setShader(null);
        light(canvas, .15f * width, .4f * height, unit * 240, 0x604e66df);
        light(canvas, .83f * width, .53f * height, unit * 230, 0x58983ed6);
        for (int star = 0; star < 340; star++) {
            float left = random.nextFloat() * width, top = random.nextFloat() * height * .71f;
            paint.setColor((random.nextInt(160) + 40) << 24 | 0xebeaff);
            canvas.drawCircle(left, top, (.23f + random.nextFloat() * .62f) * unit, paint);
            if (star % 24 == 0) {
                canvas.drawOval(left - .55f * unit, top - 4 * unit, left + .55f * unit, top + 4 * unit, paint);
                canvas.drawOval(left - 3 * unit, top - .5f * unit, left + 3 * unit, top + .5f * unit, paint);
            }
        }
        float moonX = .77f * width, moonY = .235f * height;
        light(canvas, moonX, moonY, 78 * unit, 0x70afa2ff);
        canvas.save();
        canvas.translate(moonX, moonY);
        canvas.scale(unit, unit);
        var moon = new Path();
        moon.moveTo(-5, -19);
        moon.cubicTo(-15, 4, 6, 15, 20, 5);
        moon.cubicTo(10, 33, -34, 16, -19, -10);
        moon.quadTo(-14, -17, -5, -19);
        paint.setColor(0xfffff0df);
        canvas.drawPath(moon, paint);
        canvas.restore();
        float horizon = .746f * height;
        for (int layer = 0; layer < 3; layer++) {
            var ridge = new Path();
            ridge.moveTo(0, horizon);
            for (int step = 0; step <= 100; step++) {
                float fraction = step / 100f;
                float line = (float) (Math.abs(fraction - .55) * 80 + 13 * Math.sin(fraction * 17 + layer * 4)
                        + 5 * Math.sin(fraction * 44 + layer) + random.nextFloat() * 5 + 28 - layer * 13);
                ridge.lineTo(width * fraction, horizon - Math.max(0, line) * unit);
            }
            ridge.lineTo(width, horizon);
            ridge.close();
            paint.setColor(layer == 0 ? 0xff8a59a2 : layer == 1 ? 0xff583981 : 0xff30245e);
            canvas.drawPath(ridge, paint);
        }
        for (int ripple = 0; ripple < 180; ripple++) {
            float depth = random.nextFloat();
            float middle = width * (.5f + (random.nextFloat() - .5f) * (.14f + depth * .66f));
            float top = horizon + depth * depth * height * .25f;
            float length = (1 + random.nextFloat() * 14) * unit;
            paint.setColor(((int) (105 * (1 - depth))) << 24 | 0xffafea);
            canvas.drawOval(middle - length, top, middle + length, top + unit, paint);
        }
        for (int side : new int[]{-1, 1}) {
            canvas.save();
            if (side < 0) { canvas.translate(width, 0); canvas.scale(-1, 1); }
            paint.setColor(0xff101232);
            for (int tree = 0; tree < 48; tree++) {
                float fraction = random.nextFloat();
                float left = width * .32f * fraction;
                float base = horizon + (20 + fraction * 33) * unit;
                float size = (14 + (1 - fraction) * random.nextFloat() * 86) * unit;
                var pine = new Path();
                pine.moveTo(left, base - size);
                pine.lineTo(left - size * .14f, base);
                pine.lineTo(left + size * .14f, base);
                pine.close();
                canvas.drawPath(pine, paint);
            }
            var shore = new Path();
            shore.moveTo(0, horizon);
            shore.quadTo(.18f * width, horizon + 46 * unit, .4f * width, horizon + 56 * unit);
            shore.lineTo(0, horizon + 62 * unit);
            shore.close();
            canvas.drawPath(shore, paint);
            canvas.restore();
        }
    }
}
