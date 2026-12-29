package net.skynes.neronos;

final class BackTapDetector {
    private long previous, candidate, quietUntil, blockedUntil;
    private float lastX, lastY, lastZ;

    boolean sample(long millis, float axisX, float axisY, float axisZ) {
        float lateral = Math.abs(axisX - lastX) + Math.abs(axisY - lastY);
        float impulse = Math.abs(axisZ - lastZ);
        long gap = millis - previous;
        lastX = axisX;
        lastY = axisY;
        lastZ = axisZ;
        previous = millis;
        if (gap <= 0 || gap > 60) {
            candidate = 0;
            quietUntil = millis + 100;
            return false;
        }
        if (millis < blockedUntil) return false;
        boolean quiet = millis >= quietUntil;
        if (lateral > 2.5f || impulse > 2.5f) quietUntil = millis + 70;
        if (!quiet || impulse < 4.5f || impulse < lateral * 1.25f) return false;
        long interval = millis - candidate;
        if (candidate != 0 && interval >= 140 && interval <= 450) {
            candidate = 0;
            blockedUntil = millis + 1000;
            return true;
        }
        candidate = millis;
        return false;
    }
}
