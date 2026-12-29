package net.skynes.neronos.vision;

import android.graphics.ImageFormat;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.CameraController;
import androidx.camera.view.LifecycleCameraController;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.Observer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground-only CameraX preview. Never writes to MediaStore, cache or a third-party camera app. */
public final class CameraCapture implements AutoCloseable {
    public interface Listener {
        void ready(boolean streaming);
        void captured(VisionProvider.Frame frame);
        void failed();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final PreviewView view;
    private final Listener listener;
    private final LifecycleCameraController controller;
    private final ExecutorService processor = Executors.newSingleThreadExecutor();
    private boolean closed, taking, ready;
    private final Runnable timeout = this::fail;
    private final Observer<PreviewView.StreamState> observer = this::stream;

    public CameraCapture(PreviewView view, Listener listener) {
        this.view = view;
        this.listener = listener;
        controller = new LifecycleCameraController(view.getContext());
    }

    public void start(LifecycleOwner owner) {
        try {
            controller.setEnabledUseCases(CameraController.IMAGE_CAPTURE);
            controller.setImageCaptureFlashMode(ImageCapture.FLASH_MODE_OFF);
            view.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
            view.setScaleType(PreviewView.ScaleType.FIT_CENTER);
            view.setController(controller);
            controller.bindToLifecycle(owner);
            main.postDelayed(timeout, 12_000);
            view.getPreviewStreamState().observe(owner, observer);
        } catch (RuntimeException unavailable) {
            fail();
        }
    }

    private void stream(PreviewView.StreamState state) {
        if (closed || taking) return;
        ready = state == PreviewView.StreamState.STREAMING;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, ready ? 60_000 : 12_000);
        listener.ready(ready);
    }

    public void take() {
        if (closed || !ready || taking) return;
        taking = true;
        listener.ready(false);
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 12_000);
        try {
            controller.takePicture(view.getContext().getMainExecutor(), new ImageCapture.OnImageCapturedCallback() {
                @Override public void onError(@NonNull ImageCaptureException error) { fail(); }

                @Override public void onCaptureSuccess(@NonNull ImageProxy image) {
                    try (image) {
                        if (closed) return;
                        if (image.getFormat() != ImageFormat.JPEG) { fail(); return; }
                        ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                        if (buffer.remaining() > 24 * 1024 * 1024) { fail(); return; }
                        byte[] raw = new byte[buffer.remaining()];
                        buffer.get(raw);
                        int rotation = image.getImageInfo().getRotationDegrees();
                        controller.unbind();
                        processor.execute(() -> prepare(raw, rotation));
                    } catch (RuntimeException invalid) {
                        fail();
                    }
                }
            });
        } catch (RuntimeException unavailable) {
            fail();
        }
    }

    private void prepare(byte[] raw, int rotation) {
        try {
            var frame = VisionProvider.prepare(raw, rotation);
            main.post(() -> {
                if (closed) frame.close();
                else {
                    close();
                    listener.captured(frame);
                }
            });
        } catch (RuntimeException invalid) {
            main.post(this::fail);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private void fail() {
        if (closed) return;
        close();
        listener.failed();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        view.getPreviewStreamState().removeObserver(observer);
        view.setController(null);
        controller.unbind();
        processor.shutdown();
    }
}
