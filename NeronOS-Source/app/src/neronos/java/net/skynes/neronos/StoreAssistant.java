package net.skynes.neronos;

import android.accessibilityservice.AccessibilityService;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.concurrent.atomic.AtomicReference;

public final class StoreAssistant extends AccessibilityService {
    private record Request(String store, String target, String title, long deadline) {}
    private static final AtomicReference<Request> pending = new AtomicReference<>();
    private static volatile boolean connected;

    static void request(String store, String target, String title) {
        pending.set(connected ? new Request(store, target, title, SystemClock.elapsedRealtime() + 30000) : null);
    }

    static void cancel() { pending.set(null); }
    static boolean available() { return connected; }
    @Override protected void onServiceConnected() { connected = true; }
    @Override public void onInterrupt() { cancel(); }
    @Override public void onDestroy() { connected = false; cancel(); super.onDestroy(); }

    private static boolean visible(AccessibilityNodeInfo node, String store) {
        return node != null && store.equals(String.valueOf(node.getPackageName()))
                && !node.isPassword() && !node.isEditable() && node.isVisibleToUser();
    }

    private static boolean matches(AccessibilityNodeInfo group, Request request) {
        String expected = request.title() == null || request.title().isBlank() ? request.target() : request.title();
        return group.findAccessibilityNodeInfosByText(expected).stream()
                .filter(node -> visible(node, request.store()) && expected.equals(String.valueOf(node.getText())))
                .limit(2).count() == 1;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        var request = pending.get();
        if (request == null) return;
        if (SystemClock.elapsedRealtime() > request.deadline() || !request.store().equals(String.valueOf(event.getPackageName()))) {
            pending.compareAndSet(request, null);
            return;
        }
        var root = getRootInActiveWindow();
        if (!visible(root, request.store()) || root.getWindowId() != event.getWindowId()) return;
        AccessibilityNodeInfo install = null;
        for (String label : new String[]{"Установить", "Install", "安装"}) {
            for (var node : root.findAccessibilityNodeInfosByText(label)) {
                if (!visible(node, request.store()) || !label.equalsIgnoreCase(String.valueOf(node.getText()))) continue;
                if (install != null || !node.isClickable() || !node.isEnabled()) return;
                install = node;
            }
        }
        if (install == null || !matches(root, request)) return;
        var group = install.getParent();
        for (int depth = 0; depth < 3 && visible(group, request.store()) && !group.equals(root); depth++) {
            if (group.getCollectionInfo() != null || group.isScrollable()) return;
            if (matches(group, request)) {
                if (install.refresh() && visible(install, request.store()) && install.isEnabled()
                        && String.valueOf(install.getText()).matches("(?iu)установить|install|安装")
                        && pending.compareAndSet(request, null)) install.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                return;
            }
            group = group.getParent();
        }
    }
}
