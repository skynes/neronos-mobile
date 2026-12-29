package net.skynes.neronos;

import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;

import java.util.function.Consumer;

/** One post-request observation. Only a matching mode on the broker-selected camera is proof. */
final class TorchCheck implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CameraManager cameras;
    private CameraManager.TorchCallback pending;
    private Runnable timeout;

    TorchCheck(CameraManager cameras) { this.cameras = cameras; }

    boolean waiting() { return pending != null; }

    void observe(String cameraId, boolean expected, Consumer<Boolean> completion) {
        close();
        CameraManager.TorchCallback callback = new CameraManager.TorchCallback() {
            @Override public void onTorchModeChanged(String id, boolean enabled) {
                if (matches(cameraId, expected, id, enabled)) finish(this, true, completion);
            }
        };
        pending = callback;
        timeout = () -> finish(callback, false, completion);
        main.postDelayed(timeout, 2500);
        try {
            // Android immediately reports the current state to a newly registered callback.
            cameras.registerTorchCallback(callback, main);
        } catch (RuntimeException unavailable) {
            finish(callback, false, completion);
        }
    }

    static boolean matches(String requested, boolean expected, String camera, boolean enabled) {
        return requested != null && requested.equals(camera) && expected == enabled;
    }

    private void finish(CameraManager.TorchCallback source, boolean confirmed, Consumer<Boolean> done) {
        if (source != pending) return;
        close();
        done.accept(confirmed);
    }

    @Override public void close() {
        if (pending == null) return;
        CameraManager.TorchCallback old = pending;
        pending = null;
        main.removeCallbacks(timeout);
        timeout = null;
        try {
            cameras.unregisterTorchCallback(old);
        } catch (RuntimeException ignored) {
            // A camera service restart may already have removed the callback.
        }
    }
}
