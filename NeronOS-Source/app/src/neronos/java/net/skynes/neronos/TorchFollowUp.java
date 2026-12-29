package net.skynes.neronos;

import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

final class TorchFollowUp extends CameraManager.TorchCallback {
    private static final long WINDOW_MS = 120_000;
    private static TorchFollowUp current;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expire = this::close;
    private final long deadline = SystemClock.elapsedRealtime() + WINDOW_MS;
    private final CameraManager cameras;
    private final String camera;
    private boolean enabled;

    private TorchFollowUp(CameraManager cameras, String camera) {
        this.cameras = cameras;
        this.camera = camera;
    }

    static void watch(CameraManager cameras, String camera) {
        clear();
        if (cameras == null || camera == null) return;
        var next = new TorchFollowUp(cameras, camera);
        current = next;
        next.main.postDelayed(next.expire, WINDOW_MS);
        try {
            cameras.registerTorchCallback(next, next.main);
        } catch (RuntimeException unavailable) {
            next.close();
        }
    }

    static boolean consume(String text) {
        boolean match = current != null && current.enabled && SystemClock.elapsedRealtime() < current.deadline
                && text != null && text.length() <= 80 && !text.strip().endsWith("?")
                && LocalCommand.normalizeCommand(text).matches("(?:пожалуйста,? )?(?:выключи|выключить|отключи|погаси|выруби|выключи его|turn it off|switch it off)(?:,? пожалуйста)?");
        clear();
        return match;
    }

    static void clear() {
        if (current != null) current.close();
    }

    @Override public void onTorchModeChanged(String id, boolean on) {
        if (!camera.equals(id)) return;
        if (on) enabled = true;
        else close();
    }

    @Override public void onTorchModeUnavailable(String id) {
        if (camera.equals(id)) close();
    }

    private void close() {
        if (current != this) return;
        current = null;
        main.removeCallbacks(expire);
        try { cameras.unregisterTorchCallback(this); } catch (RuntimeException ignored) { }
    }
}
