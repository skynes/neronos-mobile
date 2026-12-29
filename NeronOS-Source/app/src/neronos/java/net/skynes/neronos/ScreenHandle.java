package net.skynes.neronos;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import com.f2p.neron.R;
import net.skynes.neronos.vision.VisionProvider;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CompletableFuture;

public final class ScreenHandle implements AutoCloseable {
    private static ScreenHandle active;
    public interface Capture { Bitmap window(int id) throws Exception; }
    private final AccessibilityService service;
    private final Capture capture;
    private final WindowManager windows;
    private final View strip;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver mode = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { update(); }
    };
    private final Runnable hold = this::ask;
    private float startX, startY;
    private boolean armed, released, closed;
    private int generation;
    private VisionProvider.Frame pending;
    private final Runnable settle = () -> { released = true; launch(); };
    private int target = -1;

    public ScreenHandle(AccessibilityService service, Capture capture) {
        this.service = service;
        this.capture = capture;
        windows = service.getSystemService(WindowManager.class);
        strip = new View(service);
        strip.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        strip.setOnTouchListener(this::touch);
        service.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("navigation_mode"), false, mode);
        active = this;
        update();
    }

    private void update() {
        if (closed) return;
        boolean gestures = Settings.Secure.getInt(service.getContentResolver(), "navigation_mode", 0) == 2;
        if (!gestures) {
            cancel();
            if (strip.getParent() != null) windows.removeViewImmediate(strip);
        } else if (strip.getParent() == null) {
            float density = service.getResources().getDisplayMetrics().density;
            var params = new WindowManager.LayoutParams(Math.round(108 * density), Math.round(18 * density),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            params.setFitInsetsTypes(0);
            params.setTitle("NeronScreenHandle");
            try { windows.addView(strip, params); }
            catch (WindowManager.BadTokenException | SecurityException unavailable) { close(); }
        }
    }

    private int focused() {
        if (closed || !service.getSystemService(PowerManager.class).isInteractive()
                || service.getSystemService(KeyguardManager.class).isKeyguardLocked()) return -1;
        for (var window : service.getWindows()) {
            if (window.isFocused() && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return window.getId();
        }
        return -1;
    }

    private boolean touch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancel();
                startX = event.getRawX();
                startY = event.getRawY();
                target = focused();
                if (target >= 0) main.postDelayed(hold, Math.max(500, ViewConfiguration.getLongPressTimeout()));
            }
            case MotionEvent.ACTION_MOVE -> {
                if (Math.hypot(event.getRawX() - startX, event.getRawY() - startY)
                        > ViewConfiguration.get(service).getScaledTouchSlop()) cancel();
            }
            case MotionEvent.ACTION_UP -> {
                main.removeCallbacks(hold);
                if (armed) main.postDelayed(settle, 180);
            }
            default -> cancel();
        }
        return true;
    }

    static void voiceScreen(java.util.function.Consumer<VisionProvider.Frame> receive) {
        ScreenHandle handle = active;
        int id = handle == null ? -1 : handle.focused();
        if (id < 0) { receive.accept(null); return; }
        CompletableFuture.supplyAsync(() -> handle.prepare(id)).whenCompleteAsync((frame, error) -> {
            if (handle.focused() == id) receive.accept(frame);
            else {
                if (frame != null) frame.close();
                receive.accept(null);
            }
        }, handle.service.getMainExecutor());
    }

    private void ask() {
        int id = target;
        int request = generation;
        if (id < 0 || focused() != id) return;
        armed = true;
        strip.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        CompletableFuture.supplyAsync(() -> prepare(id)).whenCompleteAsync((frame, error) -> {
            if (request != generation || focused() != id) {
                if (frame != null) frame.close();
            } else if (frame == null) {
                cancel();
                Toast.makeText(service, R.string.screen_blocked, Toast.LENGTH_SHORT).show();
            } else {
                pending = frame;
                ScreenMesh.play(service, windows);
                launch();
            }
        }, service.getMainExecutor());
    }

    private void launch() {
        if (!released || pending == null) return;
        if (focused() != target) { cancel(); return; }
        var intent = new Intent(service, AssistantActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        service.startActivity(DragonThread.transfer(intent, pending));
        pending = null;
        cancel();
    }

    private void cancel() {
        generation++;
        main.removeCallbacks(hold);
        main.removeCallbacks(settle);
        released = armed = false;
        if (pending != null) pending.close();
        pending = null;
    }

    private VisionProvider.Frame prepare(int id) {
        try {
            Bitmap bitmap = capture.window(id);
            if (bitmap == null) return null;
            try {
                var regions = regions(id, bitmap);
                var bytes = new ByteArrayOutputStream();
                for (int quality : new int[]{92, 78, 55, 35}) {
                    bytes.reset();
                    if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= 524288) {
                        var frame = new VisionProvider.Frame(java.util.UUID.randomUUID(), bitmap, bytes.toByteArray(), regions);
                        bitmap = null;
                        return frame;
                    }
                }
                return VisionProvider.prepare(bytes.toByteArray(), 0);
            } finally { if (bitmap != null) bitmap.recycle(); }
        } catch (Exception unavailable) { return null; }
    }

    private java.util.List<VisionProvider.Region> regions(int id, Bitmap bitmap) {
        var result = new java.util.ArrayList<VisionProvider.Region>();
        try {
            var root = service.getRootInActiveWindow();
            if (root == null || root.getWindowId() != id) return result;
            var window = root.getWindow();
            if (window == null) return result;
            var bounds = new android.graphics.Rect();
            window.getBoundsInScreen(bounds);
            if (bounds.width() != bitmap.getWidth() || bounds.height() != bitmap.getHeight()) return result;
            var queue = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
            queue.add(root);
            int budget = 300;
            while (!queue.isEmpty() && result.size() < 80) {
                var node = queue.remove();
                if (node.isPassword() || node.isEditable() || node.getWindowId() != id) continue;
                for (int index = 0; index < node.getChildCount() && budget > 0; index++, budget--) {
                    var child = node.getChild(index);
                    if (child != null) queue.add(child);
                }
                if (!node.isVisibleToUser() || node.getChildCount() != 0 || android.text.TextUtils.isEmpty(node.getText())) continue;
                var box = new android.graphics.Rect();
                node.getBoundsInScreen(box);
                if (!bounds.contains(box) || box.width() < 5 || box.height() < 5 || box.height() > bounds.height() / 3) continue;
                box.offset(-bounds.left, -bounds.top);
                result.add(new VisionProvider.Region(box.left, box.top, box.right, box.bottom));
            }
        } catch (RuntimeException unavailable) { return java.util.List.of(); }
        result.sort(java.util.Comparator.comparingInt(VisionProvider.Region::top).thenComparingInt(VisionProvider.Region::left));
        return java.util.List.copyOf(result);
    }

    @Override public void close() {
        if (active == this) active = null;
        closed = true;
        cancel();
        service.getContentResolver().unregisterContentObserver(mode);
        if (strip.getParent() != null) windows.removeViewImmediate(strip);
    }
}
