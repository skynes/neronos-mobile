package net.skynes.neronos;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.view.WindowManager;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.camera.view.PreviewView;

import com.f2p.neron.R;

import net.skynes.neronos.vision.CameraCapture;
import net.skynes.neronos.vision.VisionProvider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executor;

final class DragonPhotos implements AutoCloseable {
    private final DragonChatActivity host;
    private final Executor worker;
    private final ActivityResultLauncher<PickVisualMediaRequest> picker;
    private final ActivityResultLauncher<String> permission;
    private AlertDialog viewfinder;
    private CameraCapture capture;
    private int generation;

    DragonPhotos(DragonChatActivity host, Executor worker) {
        this.host = host;
        this.worker = worker;
        permission = host.registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            host.external(false);
            host.message(granted ? R.string.talk_granted : R.string.talk_denied);
        });
        picker = host.registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
            host.external(false);
            if (uri != null) host.whenFocused(() -> load(uri));
        });
    }

    void requestMic() { permission.launch(Manifest.permission.RECORD_AUDIO); }

    void choose() {
        host.external(true);
        picker.launch(new PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
    }

    private void load(Uri uri) {
        int token = ++generation;
        host.message(R.string.dragon_loading);
        worker.execute(() -> {
            try {
                Bitmap pixels = ImageDecoder.decodeBitmap(ImageDecoder.createSource(host.getContentResolver(), uri),
                        (decoder, info, source) -> {
                            var size = info.getSize();
                            int edge = Math.max(size.getWidth(), size.getHeight());
                            if (edge > 16384) throw new IllegalArgumentException();
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            decoder.setTargetSampleSize(Math.max(1, edge / 1024));
                        });
                var encoded = new ByteArrayOutputStream();
                try {
                    if (!pixels.compress(Bitmap.CompressFormat.JPEG, 94, encoded)) throw new IOException();
                } finally { pixels.recycle(); }
                byte[] raw = encoded.toByteArray();
                try {
                    var frame = VisionProvider.prepare(raw, 0);
                    host.runOnUiThread(() -> {
                        if (token == generation) host.attach(frame);
                        else frame.close();
                    });
                } finally { Arrays.fill(raw, (byte) 0); }
            } catch (IOException | RuntimeException failure) {
                host.runOnUiThread(() -> { if (token == generation) host.message(R.string.dragon_no_photo); });
            }
        });
    }

    void camera() {
        if (host.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            host.external(true);
            permission.launch(Manifest.permission.CAMERA);
            return;
        }
        var preview = new PreviewView(host);
        viewfinder = new AlertDialog.Builder(host).setView(preview)
                .setPositiveButton(R.string.dragon_camera, null).setNegativeButton(android.R.string.cancel, null).create();
        viewfinder.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        viewfinder.setOnDismissListener(dialog -> close());
        viewfinder.show();
        var shutter = viewfinder.getButton(AlertDialog.BUTTON_POSITIVE);
        shutter.setEnabled(false);
        shutter.setOnClickListener(view -> capture.take());
        capture = new CameraCapture(preview, new CameraCapture.Listener() {
            @Override public void ready(boolean enabled) { shutter.setEnabled(enabled); }
            @Override public void captured(VisionProvider.Frame frame) { close(); host.attach(frame); }
            @Override public void failed() { close(); host.message(R.string.dragon_no_photo); }
        });
        capture.start(host);
    }

    @Override public void close() {
        generation++;
        if (capture != null) capture.close();
        if (viewfinder != null) {
            viewfinder.setOnDismissListener(null);
            viewfinder.dismiss();
        }
        capture = null;
        viewfinder = null;
    }
}
