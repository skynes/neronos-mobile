package net.skynes.neronos;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import com.f2p.neron.R;
import com.google.gson.JsonObject;
import net.skynes.neronos.avatar.MirrorScene;

import java.util.Map;

import static net.skynes.neronos.HomeScenes.*;

final class Basketball {
    static void add(JsonObject layers) {
        if (layers.has("ball") || layers.has("hoop")) throw new IllegalArgumentException();
        layers.add("ball", parse("""
                {"sport":"ball","x":12,"y":77,"w":17,"h":11,"z":6,"interactions":["hoop","@mascot"]}
                """));
        layers.add("hoop", parse("""
                {"sport":"hoop","x":60,"y":5,"w":34,"h":18,"z":3,"interactions":["ball"]}
                """));
    }

    static boolean preset(JsonObject layers) {
        return layers.has("ball") && layers.has("hoop") && "ball".equals(str(layers.getAsJsonObject("ball"), "sport", ""))
                && "hoop".equals(str(layers.getAsJsonObject("hoop"), "sport", ""));
    }

    private final HomeStage stage;
    private final MirrorScene dragon;
    private final Runnable frame = this::animate;
    private Ball ball;
    private Hoop hoop;
    private BallRelay relay;
    private boolean court, teamShot;
    private JsonObject original;
    private boolean paired, teammate, dragging, intercept, scored;
    private long last, passStart;
    private float speedX, speedY, angle, passX, passY;

    Basketball(HomeStage stage, MirrorScene dragon) {
        this.stage = stage;
        this.dragon = dragon;
    }

    void clear() {
        cancelPass();
        stage.removeCallbacks(frame);
        if (ball != null) ball.release();
        ball = null;
        hoop = null;
        original = null;
        dragging = intercept = scored = paired = teammate = false;
        last = passStart = 0;
        speedX = speedY = angle = 0;
    }

    void bind(JsonObject layers, Map<String, View> views) {
        String ballKey = null, hoopKey = null;
        for (var entry : views.entrySet()) {
            if (entry.getValue() instanceof Ball) ballKey = entry.getKey();
            if (entry.getValue() instanceof Hoop) hoopKey = entry.getKey();
        }
        var source = ballKey == null ? null : layers.getAsJsonObject(ballKey);
        if (source == null || ball != views.get(ballKey) || !source.equals(original)) {
            clear();
            if (source == null) return;
            original = source;
            ball = (Ball) views.get(ballKey);
            ball.setTranslationX(0);
            ball.setTranslationY(0);
            ball.invalidate();
        }
        ball.setClickable(touchable(source));
        Hoop next = hoopKey == null ? null : (Hoop) views.get(hoopKey);
        if (hoop != next) cancelPass();
        hoop = next;
        court = "ball".equals(ballKey) && "hoop".equals(hoopKey) && preset(layers);
        var target = hoop == null ? null : layers.getAsJsonObject(hoopKey);
        paired = hoop != null && permits(source, hoopKey) && permits(target, ballKey)
                && deviceOnly(source) == deviceOnly(target);
        teammate = permits(source, "@mascot");
    }

    private float handX() { return dragon.handX() - ((View) ball.getParent()).getX(); }
    private float handY() { return dragon.handY() - ((View) ball.getParent()).getY(); }
    private float gravity() { return stage.areaHeight() * 2.65f; }

    void pass() {
        if (ball == null || dragging || !teammate || !dragon.playing() || ball.getWidth() == 0) return;
        cancelPass();
        passStart = SystemClock.uptimeMillis();
        passX = ball.centerX();
        passY = ball.centerY();
        speedX = speedY = 0;
        intercept = false;
        dragon.interact("catch", dragon.handX() + stage.areaWidth() * .17f, dragon.handY() - stage.areaWidth() * .16f);
        start();
    }

    private void start() {
        last = SystemClock.uptimeMillis();
        stage.removeCallbacks(frame);
        stage.postOnAnimation(frame);
    }

    private void cancelPass() {
        if (relay != null) relay.close();
        relay = null;
        passStart = 0;
        teamShot = false;
    }

    private boolean canRelay() {
        return court && paired && teammate && ball.isClickable() && dragon.teamReady();
    }

    private void teamPass() {
        cancelPass();
        relay = BallRelay.open(SystemClock.uptimeMillis());
        if (relay == null) {
            pass();
            return;
        }
        passX = ball.centerX();
        passY = ball.centerY();
        speedX = speedY = 0;
        intercept = false;
        scored = true;
        dragon.rally(false);
        start();
    }

    private void relayFrame(long now) {
        var previous = relay.phase();
        relay.advance(now);
        var phase = relay.phase();
        if (phase == BallRelay.Phase.shoot) {
            cancelPass();
            teamShot = true;
            dragon.rally(false);
            shoot();
            return;
        }
        boolean second = phase == BallRelay.Phase.toCompanion || phase == BallRelay.Phase.companion;
        if (phase != previous && phase == BallRelay.Phase.toCompanion) {
            passX = ball.centerX();
            passY = ball.centerY();
            dragon.rally(true);
        }
        View parent = (View) ball.getParent();
        float targetX = second ? dragon.companionHandX() - parent.getX() : handX();
        float targetY = second ? dragon.companionHandY() - parent.getY() : handY();
        float progress = phase == BallRelay.Phase.primary || phase == BallRelay.Phase.companion ? 1 : relay.progress(now);
        float arc = stage.areaHeight() * .32f * progress * (1 - progress);
        ball.place(passX + (targetX - passX) * progress, passY + (targetY - passY) * progress - arc);
    }

    private void shoot() {
        float targetX = paired ? hoop.centerX() : stage.areaWidth() * .8f;
        float targetY = paired ? hoop.rim() : stage.widgetTop() + stage.areaHeight() * .35f;
        float peak = Math.max(stage.widgetTop() + ball.radius(), Math.min(targetY, ball.centerY()) - stage.areaHeight() * .09f);
        float up = (float) Math.sqrt(2 * Math.max(0, ball.centerY() - peak) / gravity());
        float down = (float) Math.sqrt(2 * Math.max(0, targetY - peak) / gravity());
        speedX = (targetX - ball.centerX()) / Math.max(.25f, up + down);
        speedY = -gravity() * up;
        scored = false;
        if (!teamShot) dragon.interact("play", dragon.handX(), dragon.handY());
    }

    private void animate() {
        if (stepFrame(SystemClock.uptimeMillis())) stage.postOnAnimation(frame);
    }

    boolean stepFrame(long now) {
        if (ball == null || dragging || !stage.hasWindowFocus() || !stage.isShown() || ball.getWidth() == 0) {
            cancelPass();
            return false;
        }
        float elapsed = Math.min(.05f, (now - last) / 1000f);
        last = now;
        if (relay != null && !canRelay()) cancelPass();
        if (relay != null) {
            relayFrame(now);
        } else if (passStart != 0 && teammate && dragon.playing()) {
            float progress = Math.min(1, (now - passStart) / 260f);
            ball.place(passX + (handX() - passX) * progress, passY + (handY() - passY) * progress);
            if (now - passStart >= 650) {
                passStart = 0;
                shoot();
            }
        } else {
            passStart = 0;
            while (elapsed > 0) {
                float step = Math.min(.006f, elapsed);
                if (!advance(step)) return false;
                elapsed -= step;
            }
        }
        return true;
    }

    static boolean basket(float from, float to, float rim, float offset, float halfWidth, float radius) {
        return from < rim && to >= rim && Math.abs(offset) + radius <= halfWidth;
    }

    private boolean advance(float step) {
        float radius = ball.radius(), floor = stage.widgetTop() + stage.areaHeight() - radius;
        float left = ball.centerX() + speedX * step;
        float before = ball.centerY();
        float top = before + (speedY + gravity() * step / 2) * step;
        speedY += gravity() * step;
        if (left < radius || left > stage.areaWidth() - radius) speedX *= -.74f;
        if (top < stage.widgetTop() + radius) speedY = Math.abs(speedY) * .7f;
        if (top >= floor) {
            speedY *= -.62f;
            speedX *= .82f;
            if (Math.abs(speedY) < stage.dp(32)) speedY = 0;
        }
        if (paired && hoop.getWidth() > 0) {
            float offset = left - hoop.centerX(), height = top - hoop.rim();
            float edge = offset - Math.copySign(hoop.halfWidth(), offset);
            float distance = (float) Math.hypot(edge, height);
            if (!scored && basket(before, top, hoop.rim(), offset, hoop.halfWidth(), radius)) {
                scored = true;
                intercept = false;
                hoop.score();
                if (teamShot && canRelay()) dragon.celebrate();
            } else if (distance > 0 && distance < radius + stage.dp(2)) {
                float impact = (edge * speedX + height * speedY) / distance;
                if (impact < 0) {
                    speedX -= 1.7f * impact * edge / distance;
                    speedY -= 1.7f * impact * height / distance;
                }
            }
        }
        angle += speedX * step * 45 / radius;
        ball.place(left, top);
        if (intercept && teammate && dragon.playing() && Math.hypot(left - handX(), top - handY()) < radius * 1.6f) {
            intercept = false;
            if (Math.hypot(speedX, speedY) < stage.areaHeight() * 1.35f) {
                pass();
                return false;
            }
            speedX = Math.copySign(stage.areaWidth() * .85f, left - handX());
            speedY = -stage.areaHeight() * 1.22f;
            dragon.interact("play", dragon.handX(), dragon.handY());
        }
        return top < floor || speedY != 0 || Math.abs(speedX) > stage.dp(6);
    }

    final class Ball extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RadialGradient gradient;
        private VelocityTracker tracker;
        private float fingerX, fingerY, originX, originY;

        Ball() {
            super(stage.getContext());
            setContentDescription(getContext().getString(R.string.scene_ball));
        }

        float radius() { return Math.min(getWidth(), getHeight()) * .46f; }
        float centerX() { return getX() + getWidth() / 2f; }
        float centerY() { return getY() + getHeight() / 2f; }

        void place(float left, float top) {
            float radius = radius();
            setX(Math.max(radius, Math.min(stage.areaWidth() - radius, left)) - getWidth() / 2f);
            setY(stage.widgetTop() + Math.max(radius, Math.min(stage.areaHeight() - radius, top - stage.widgetTop())) - getHeight() / 2f);
            invalidate();
        }

        void release() {
            if (tracker != null) tracker.recycle();
            tracker = null;
        }

        @Override public boolean performClick() {
            super.performClick();
            if (this != ball || !isClickable()) return false;
            if (canRelay()) teamPass();
            else if (teammate && dragon.playing()) pass();
            else {
                cancelPass();
                scored = false;
                speedX = 0;
                speedY = -stage.areaHeight() * 1.15f;
                start();
            }
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (this != ball || !isClickable()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                release();
                tracker = VelocityTracker.obtain();
                stage.removeCallbacks(frame);
                cancelPass();
                dragging = true;
                intercept = scored = false;
                fingerX = event.getRawX();
                fingerY = event.getRawY();
                originX = centerX();
                originY = centerY();
            }
            if (tracker == null) return false;
            var raw = MotionEvent.obtain(event);
            raw.setLocation(event.getRawX(), event.getRawY());
            tracker.addMovement(raw);
            raw.recycle();
            float horizontal = event.getRawX() - fingerX, vertical = event.getRawY() - fingerY;
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) place(originX + horizontal, originY + vertical);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                dragging = false;
                tracker.computeCurrentVelocity(1000, stage.areaHeight() * 2.8f);
                intercept = action == MotionEvent.ACTION_UP;
                speedX = intercept ? tracker.getXVelocity() : 0;
                speedY = intercept ? tracker.getYVelocity() : 0;
                release();
                if (intercept && Math.hypot(horizontal, vertical) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) performClick();
                else start();
            }
            return true;
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            gradient = new RadialGradient(-.36f, -.48f, 1.6f, new int[]{0xffffcc70, 0xffff772e, 0xff9d3020}, null, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            canvas.scale(radius(), radius());
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(gradient);
            canvas.drawCircle(0, 0, 1, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.058f);
            paint.setColor(0xff542232);
            canvas.rotate(angle - 22);
            canvas.drawCircle(0, 0, 1, paint);
            canvas.drawLine(-1, 0, 1, 0, paint);
            canvas.drawLine(0, -1, 0, 1, paint);
            canvas.drawArc(-1.89f, -1, -.35f, 1, -61, 122, false, paint);
            canvas.drawArc(.35f, -1, 1.89f, 1, 119, 122, false, paint);
        }
    }

    final class Hoop extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int points;

        Hoop() {
            super(stage.getContext());
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setStrokeCap(Paint.Cap.ROUND);
            setContentDescription(getContext().getString(R.string.scene_hoop, 0));
        }

        float centerX() { return getX() + getWidth() / 2f; }
        float halfWidth() { return getWidth() * .34f; }
        float rim() { return getY() + getHeight() * .54f; }

        void score() {
            points += 2;
            setContentDescription(getContext().getString(R.string.scene_hoop, points));
            performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.scale(getWidth() / 100f, getHeight() / 100f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xbb161b40);
            canvas.drawRoundRect(2, 2, 98, 61, 10, 10, paint);
            paint.setColor(0xfff7f2ff);
            paint.setTextSize(24);
            canvas.drawText(String.valueOf(points), 50, 34, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            canvas.drawRoundRect(2, 2, 98, 61, 10, 10, paint);
            paint.setColor(0xdab7eaff);
            for (int index = 0; index <= 6; index++) {
                float start = 16 + index * 68f / 6;
                canvas.drawLine(start, 55, 42 + index * 5, 95, paint);
                canvas.drawLine(start, 55, 28 + index * 5, 95, paint);
            }
            canvas.drawLine(28, 95, 72, 95, paint);
            paint.setColor(0xffff8041);
            paint.setStrokeWidth(5);
            canvas.drawOval(16, 48, 84, 60, paint);
        }
    }
}
