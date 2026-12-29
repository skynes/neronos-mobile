package net.skynes.neronos.avatar;

/** One foreground scene. Time is monotonic milliseconds, independent of the display frame rate. */
public final class AvatarState {
    public enum Mode { IDLE, LISTENING, THINKING, CONFIRM, PAUSED }
    public enum Gesture {
        WAVE(1600), NOD(640), LAUGH(1450);
        final int duration;
        Gesture(int duration) { this.duration = duration; }
    }

    record Pose(float breath, float eyes, float gazeX, float gazeY, float tilt, float lift,
                float wave, float laugh, float jaw, boolean round, boolean paused) {}

    private Mode mode = Mode.IDLE;
    private Gesture gesture;
    private long changed, gestureAt;
    private float previousX, previousY, previousTilt, previousLift;
    private long speechAt = -1, wordAt = -1;
    private int wordDuration;
    private boolean round;
    private long glanceUntil;
    private float glanceX, glanceY;

    void glance(float horizontal, float vertical, long now) {
        float distance = Math.max(1, (float) Math.hypot(horizontal, vertical));
        glanceX = horizontal / distance;
        glanceY = vertical / distance;
        glanceUntil = now + 1050;
    }

    public Mode mode() { return mode; }

    void mode(Mode next, long now) {
        if (next == mode) return;
        Pose current = pose(now, true);
        previousX = current.gazeX;
        previousY = current.gazeY;
        previousTilt = current.tilt;
        previousLift = current.lift;
        changed = now;
        mode = next;
        cancel();
    }

    void gesture(Gesture next, long now) {
        if (mode != Mode.IDLE || (next == Gesture.LAUGH && speechAt >= 0)) return;
        gesture = next;
        gestureAt = now;
    }

    void speechStarted(long now) {
        if (mode != Mode.IDLE) return;
        if (gesture == Gesture.LAUGH) gesture = null;
        speechAt = now;
        wordAt = -1;
        round = false;
    }

    // Android supplies word boundaries on some engines. Only retain a shape and a bounded duration.
    void word(CharSequence text, int start, int end, long now) {
        if (speechAt < 0 || start < 0 || end <= start || end > text.length()) return;
        wordAt = now;
        wordDuration = Math.min(520, 90 + 48 * (end - start));
        round = false;
        for (int i = start; i < end; i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if ("оуёюou".indexOf(c) >= 0) { round = true; break; }
            if ("аеиыэяaeiy".indexOf(c) >= 0) break;
        }
    }

    void speechEnded() { speechAt = wordAt = -1; round = false; }

    void cancel() {
        glanceUntil = 0;
        speechEnded();
        gesture = null;
    }

    private boolean gesturing(long now) {
        return gesture != null && now - gestureAt < gesture.duration;
    }

    boolean active(long now) {
        return speechAt >= 0 || gesturing(now) || now - changed < 310;
    }

    private static float ease(float fraction) {
        float t = Math.max(0, Math.min(1, fraction));
        return t * t * (3 - 2 * t);
    }

    private static float sin(double phase) { return (float) Math.sin(phase); }

    Pose pose(long now, boolean animate) {
        if (mode == Mode.PAUSED) return new Pose(0, 0, 0, 0, 0, -2, 0, 0, 0, false, true);
        float breath = animate ? sin(now * 0.00155) : 0;
        float eyes = 1, x = 0, y = 0, tilt = 0, lift = 0, wave = 0, laugh = 0, jaw = 0;
        if (animate) {
            long blink = now % 9800;
            eyes = ease(Math.min(Math.abs(blink - 3400), Math.abs(blink - 9130)) / 100f);
        }
        switch (mode) {
            case THINKING -> { x = 0.85f; y = -0.8f; tilt = -7; }
            case CONFIRM -> { y = 0.9f; tilt = 5; }
            case LISTENING -> { lift = 3; tilt = -4; }
            case IDLE -> {
                if (animate && speechAt < 0) {
                    // Glance aside briefly, then hold eye contact.
                    long cycle = now % 13400;
                    x = (cycle < 6700 ? -0.7f : 0.65f) * ease((900 - Math.abs(cycle % 6700 - 5250)) / 380f);
                    if (now < glanceUntil) {
                        float weight = ease((glanceUntil - now) / 240f);
                        x = glanceX * weight;
                        y = glanceY * weight;
                    }
                }
            }
            default -> {}
        }
        if (animate) {
            float blend = ease((now - changed) / 310f);
            x = previousX + (x - previousX) * blend;
            y = previousY + (y - previousY) * blend;
            tilt = previousTilt + (tilt - previousTilt) * blend;
            lift = previousLift + (lift - previousLift) * blend;
            if (gesturing(now)) {
                float t = (now - gestureAt) / (float) gesture.duration;
                float weight = ease(Math.min(t, 1 - t) * 4);
                switch (gesture) {
                    case WAVE -> {
                        wave = weight * (108 + 15 * sin(t * 6 * Math.PI));
                        tilt += weight * 5;
                        x *= 1 - weight;
                    }
                    case NOD -> lift -= 6 * sin(Math.PI * t) * weight;
                    case LAUGH -> {
                        laugh = weight * (0.72f + 0.28f * sin(t * 8 * Math.PI));
                        lift += laugh * 6;
                        tilt -= weight * 6;
                        eyes *= 1 - weight;
                        jaw = laugh;
                    }
                }
            }
            if (speechAt >= 0) {
                // With no range events use a quiet motion confined to actual playback.
                if (wordAt < 0) jaw = 0.34f + 0.19f * sin((now - speechAt) * 0.029);
                else {
                    long age = now - wordAt;
                    jaw = (0.63f + 0.26f * sin(age * 0.033)) * ease((wordDuration - age) / 95f);
                }
            }
        }
        return new Pose(breath, eyes, x, y, tilt, lift, wave, laugh, jaw, round && animate, false);
    }
}
