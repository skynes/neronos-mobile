package com.f2p.neron.classes.device;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.function.BooleanSupplier;

final class SettingsForward extends BroadcastReceiver implements AutoCloseable {
    private static final String SETTINGS = "com.android.settings";
    private static final String TITLE = "android:id/title";
    private static final String ACTION = "net.skynes.neronos.FORWARD_PROBE";
    private static final String SWITCH = "neron_forward_gesture";
    private static final String QUERY = "net.skynes.neronos.FORWARD_QUERY";
    private final AccessibilityService service;
    private final BooleanSupplier idle;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WindowManager windows;
    private final Runnable expire = this::clear;
    private final Runnable prepare = this::arm;
    private int detail = -1;
    private final Runnable readScreen = () -> inspect(detail);
    private final Runnable checkFocus = this::checkFocus;
    private final float density;
    private int home = -1;
    private String destination;
    private String pending;
    private View edge;
    private View highlight;
    private ForwardGuide guide;
    private ForwardEdges edges;
    private boolean ready;
    private int originalEvents;
    private final Runnable refresh = this::refreshGuide;
    private final Runnable verifyFocus = () -> {
        if (focusedRoot() == null) stop();
        else if (guide != null) refreshGuide();
    };
    private final Runnable hide = this::hideHighlight;
    private float startX, startY;
    private boolean systemMode;
    private final ForwardTicket tickets = new ForwardTicket();
    private long lastQueryDown = -1;
    private final ContentObserver switchObserver = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) { syncMode(); }
    };
    private final BroadcastReceiver queryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!systemMode || !QUERY.equals(intent.getAction())) return;
            query(intent.getExtras());
        }
    };

    private final ResultReceiver directQuery = new ResultReceiver(handler) {
        @Override protected void onReceiveResult(int code, Bundle request) {
            if (code == 1 && systemMode) query(request);
        }
    };

    void dump(java.io.PrintWriter writer) {
        writer.println("neronForwardMode=" + systemMode);
        writer.println("neronForwardTracking=" + (guide != null || home >= 0));
    }

    static void mark(String event) {
        if (!android.os.Trace.isEnabled()) return;
        android.os.Trace.beginSection(event);
        android.os.Trace.endSection();
    }

    private void query(Bundle request) {
        if (request == null) return;
        ResultReceiver reply = request.getParcelable("reply", ResultReceiver.class);
        long down = request.getLong("down", -1);
        long age = SystemClock.uptimeMillis() - down;
        if (reply == null || down <= lastQueryDown || age < 0 || age > 500) {
            mark("Neron.Forward.staleRequest");
            return;
        }
        lastQueryDown = down;
        tickets.cancel();
        AccessibilityNodeInfo target;
        android.os.Trace.beginSection("Neron.Forward.resolve");
        try {
            target = systemTarget();
        } finally {
            android.os.Trace.endSection();
        }
        Bundle answer = new Bundle();
        answer.putParcelable("query", directQuery);
        if (target != null) {
            long ticket = tickets.issue(SystemClock.elapsedRealtime());
            answer.putParcelable("commit", new ResultReceiver(handler) {
                @Override protected void onReceiveResult(int code, Bundle ignored) {
                    if (code != 1 || !systemMode || !tickets.consume(ticket, SystemClock.elapsedRealtime())
                            || !enabled()) {
                        mark("Neron.Forward.invalidTicket");
                        return;
                    }
                    boolean dispatched = false;
                    if (guide != null) {
                        var candidate = locate();
                        if (candidate != null && target.equals(candidate.node())) dispatched = guide.replay(candidate);
                    } else {
                        var current = row();
                        if (target.equals(current) && current.refresh() && current.isVisibleToUser()
                                && current.isEnabled() && current.isClickable() && !current.isCheckable()) {
                            clear();
                            dispatched = current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        }
                    }
                    mark(dispatched ? "Neron.Forward.dispatched" : "Neron.Forward.rejected");
                }
            });
        }
        reply.send(1, answer);
    }

    private AccessibilityNodeInfo systemTarget() {
        if (guide == null) return home >= 0 ? row() : null;
        var candidate = locate();
        return candidate == null ? null : candidate.node();
    }

    private boolean enabled() {
        try {
            return Settings.Secure.getInt(service.getContentResolver(), SWITCH, 0) == 1;
        } catch (SecurityException inaccessible) {
            return false;
        }
    }

    private void syncMode() {
        stop();
        systemMode = enabled();
        if (systemMode) startFocused();
    }

    private void startFocused() {
        if (!systemMode || guide != null || home >= 0) return;
        var root = focusedRoot();
        if (root == null) return;
        String owner = String.valueOf(root.getPackageName());
        if (SETTINGS.equals(owner) && homepage(root)) home = root.getWindowId();
        else if (owner.equals("com.whatsapp") || owner.equals("com.android.deskclock")) {
            startGuide(owner, true);
            refreshGuide();
        }
    }

    private void startGuide(String owner, boolean automatic) {
        guide = new ForwardGuide(owner, automatic);
        var info = service.getServiceInfo();
        originalEvents = info.eventTypes;
        info.eventTypes |= AccessibilityEvent.TYPE_VIEW_CLICKED | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        service.setServiceInfo(info);
    }

    SettingsForward(AccessibilityService service, BooleanSupplier idle) {
        this.service = service;
        this.idle = idle;
        windows = service.getSystemService(WindowManager.class);
        density = service.getResources().getDisplayMetrics().density;
        service.registerReceiver(this, new IntentFilter(ACTION), "android.permission.DUMP", null,
                Context.RECEIVER_EXPORTED);
        service.registerReceiver(queryReceiver, new IntentFilter(QUERY), "android.permission.STATUS_BAR_SERVICE",
                handler, Context.RECEIVER_EXPORTED);
        service.getContentResolver().registerContentObserver(Settings.Secure.getUriFor(SWITCH), false, switchObserver);
        syncMode();
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction()) || systemMode) return;
        stop();
        if (!intent.getBooleanExtra("enable", false)) return;
        boolean automatic = intent.getBooleanExtra("auto", false);
        if (automatic || intent.getBooleanExtra("guide", false)) {
            var root = focusedRoot();
            String owner = root == null ? "" : String.valueOf(root.getPackageName());
            if (owner.isBlank() || owner.equals("android") || owner.equals("com.android.systemui")
                    || owner.endsWith(".permissioncontroller") || owner.equals(service.getPackageName())) {
                setResultData("Open a regular application first");
                return;
            }
            if (automatic && !owner.equals("com.whatsapp") && !owner.equals("com.android.deskclock")) {
                setResultData("No verified routes in this app");
                return;
            }
            startGuide(owner, automatic);
            handler.postDelayed(this::stop, 600_000);
            refreshGuide();
            if (guide != null && automatic) {
                edges = new ForwardEdges(service, this::prepareForward,
                        this::goBack, this::goForward);
                try {
                    edges.open();
                } catch (WindowManager.BadTokenException | SecurityException unavailable) {
                    stop();
                }
            }
            setResultData(guide == null ? "Unsupported screen" : automatic ? "Auto, current app, 10 min"
                    : "Guide only, current app, 10 min");
            return;
        }
        var root = active();
        if (!homepage(root)) {
            setResultData("Open Settings home first");
            return;
        }
        home = root.getWindowId();
        handler.postDelayed(this::stop, 600_000);
        setResultData("Settings only, 10 min");
    }

    private AccessibilityNodeInfo active() {
        var root = focusedRoot();
        return root != null && SETTINGS.equals(String.valueOf(root.getPackageName())) ? root : null;
    }

    private AccessibilityNodeInfo focusedRoot() {
        if (!idle.getAsBoolean() || service.getSystemService(KeyguardManager.class).isDeviceLocked()
                || !service.getSystemService(PowerManager.class).isInteractive()) return null;
        var root = service.getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) return null;
        var window = root.getWindow();
        return window != null && window.isFocused() && window.isActive() && window.getDisplayId() == 0
                && window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ? root : null;
    }

    private static boolean homepage(AccessibilityNodeInfo root) {
        return root != null && root.findAccessibilityNodeInfosByViewId(SETTINGS + ":id/settings_homepage_container").size() == 1;
    }

    private void checkFocus() {
        var root = active();
        if (root == null || (root.getWindowId() != home && root.getWindowId() != detail)) {
            mark("Neron.Forward.focusChanged");
            stop();
        } else if (root.getWindowId() == home && destination != null && edge == null) {
            arm();
        }
    }

    void window(AccessibilityEvent event) {
        if (systemMode && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            tickets.cancel();
            String owner = String.valueOf(event.getPackageName());
            if (!owner.equals("android") && !owner.equals("com.android.systemui")
                    && !owner.equals(service.getPackageName()) && !keyboard(owner)) {
                if ((guide != null && !guide.owner.equals(owner)) || (home >= 0 && !SETTINGS.equals(owner))) stop();
                if (guide == null && home < 0 && (SETTINGS.equals(owner) || owner.equals("com.whatsapp")
                        || owner.equals("com.android.deskclock"))) {
                    startFocused();
                    if (guide == null && home < 0) handler.postDelayed(this::startFocused, 250);
                }
            }
        }
        if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED) tickets.cancel();
        if (guide != null) {
            guideEvent(event);
            return;
        }
        if (home < 0 || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (!SETTINGS.equals(String.valueOf(event.getPackageName()))) {
            String owner = String.valueOf(event.getPackageName());
            if (service.getPackageName().equals(owner) || "com.android.systemui".equals(owner)
                    || "android".equals(owner)) {
                handler.removeCallbacks(checkFocus);
                handler.postDelayed(checkFocus, 500);
                return;
            }
            mark("Neron.Forward.otherWindow");
            stop();
            return;
        }
        String screen = String.valueOf(event.getClassName());
        if (!screen.startsWith(SETTINGS + ".")) return;
        int window = event.getWindowId();
        if (screen.equals(SETTINGS + ".SubSettings")) {
            clear();
            detail = window;
            handler.postDelayed(readScreen, systemMode ? 180 : 450);
        } else if (screen.equals(SETTINGS + ".homepage.SettingsHomepageActivity") && window == home) {
            handler.removeCallbacks(readScreen);
            handler.removeCallbacks(prepare);
            if (destination != null && edge == null) handler.postDelayed(prepare, 350);
        } else {
            mark("Neron.Forward.differentPage");
            clear();
        }
    }

    private void inspect(int window) {
        var root = active();
        if (root == null || root.getWindowId() != window || window == home) return;
        var labels = root.findAccessibilityNodeInfosByViewId(TITLE).stream()
                .map(node -> String.valueOf(node.getText())).toList();
        destination = ForwardRoute.identify(labels);
        if (pending != null) {
            mark(pending.equals(destination) ? "Neron.Forward.verified" : "Neron.Forward.mismatch");
            pending = null;
        }
        if (destination != null) {
            mark("Neron.Forward.visited");
            handler.postDelayed(expire, 60_000);
        }
    }

    private AccessibilityNodeInfo row() {
        var root = active();
        if (destination == null || !homepage(root) || root.getWindowId() != home) return null;
        AccessibilityNodeInfo match = null;
        for (var title : root.findAccessibilityNodeInfosByViewId(TITLE)) {
            if (!destination.equals(String.valueOf(title.getText()))) continue;
            if (match != null || !title.isVisibleToUser() || !title.isEnabled()) return null;
            var frame = title.getParent();
            if (frame == null || !(SETTINGS + ":id/text_frame").equals(frame.getViewIdResourceName())) return null;
            match = frame.getParent();
            if (match == null || !match.isClickable() || !match.isEnabled() || !match.isVisibleToUser()
                    || match.isCheckable() || !SETTINGS.equals(String.valueOf(match.getPackageName()))
                    || !"android.widget.LinearLayout".equals(String.valueOf(match.getClassName()))
                    || match.findAccessibilityNodeInfosByViewId(TITLE).size() != 1) return null;
            var list = match.getParent();
            if (list == null || !(SETTINGS + ":id/recycler_view").equals(list.getViewIdResourceName())) return null;
        }
        return match;
    }

    private void arm() {
        if (systemMode) return;
        if (edge != null || row() == null) return;
        showEdge();
    }

    private void showEdge() {
        if (edge != null) return;
        var params = new WindowManager.LayoutParams(Math.round(16 * density), Math.round(160 * density),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        params.setTitle("NeronForward");
        var view = new View(service);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        view.addOnLayoutChangeListener((source, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                source.setSystemGestureExclusionRects(List.of(new Rect(0, 0, source.getWidth(), source.getHeight()))));
        view.setOnTouchListener((source, event) -> swipe(event));
        try {
            windows.addView(view, params);
            edge = view;
            mark("Neron.Forward.armed");
        } catch (WindowManager.BadTokenException | SecurityException unavailable) {
            clear();
        }
    }

    private boolean swipe(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                startX = event.getRawX();
                startY = event.getRawY();
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> startX = Float.NaN;
            case MotionEvent.ACTION_UP -> {
                if (ForwardRoute.swipe((startX - event.getRawX()) / density, (event.getRawY() - startY) / density,
                        event.getEventTime() - event.getDownTime())) {
                    if (guide != null) {
                        var candidate = locate();
                        clear();
                        if (candidate != null) highlight(candidate.bounds());
                        return true;
                    }
                    var target = row();
                    String expected = destination;
                    clear();
                    if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        pending = expected;
                        mark("Neron.Forward.probeClick");
                    }
                }
            }
        }
        return true;
    }

    private boolean keyboard(String owner) {
        String input = Settings.Secure.getString(service.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        var keyboard = input == null ? null : ComponentName.unflattenFromString(input);
        return keyboard != null && owner.equals(keyboard.getPackageName());
    }

    private void guideEvent(AccessibilityEvent event) {
        int type = event.getEventType();
        String owner = String.valueOf(event.getPackageName());
        if (!guide.owner.equals(owner)) {
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
            if (!owner.equals("android") && !owner.equals("com.android.systemui")
                    && !owner.equals(service.getPackageName()) && !keyboard(owner)) {
                stop();
                return;
            }
        } else if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            clear();
            hideHighlight();
            mark(guide.click(event) ? "Neron.Forward.candidate" : "Neron.Forward.noUniqueSource");
        } else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            clear();
            hideHighlight();
            guide.screen(event);
        } else if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) handler.removeCallbacks(refresh);
        if (!handler.hasCallbacks(refresh)) {
            boolean transition = guide.automatic && guide.owner.equals(owner)
                    && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            handler.postDelayed(refresh, transition ? 180 : 500);
        }
    }

    private void goBack() {
        var root = focusedRoot();
        if (guide != null && root != null && guide.owner.equals(String.valueOf(root.getPackageName()))) {
            ready = false;
            guide.captureHeader(root);
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        }
    }

    private boolean prepareForward() {
        if (guide == null || !guide.automatic) return false;
        ready = locate() != null;
        return ready && guide != null && guide.available();
    }

    private void goForward() {
        if (!ready || guide == null || !guide.automatic) return;
        ready = false;
        var candidate = locate();
        if (guide != null && guide.replay(candidate)) mark("Neron.Forward.probeDispatched");
    }

    private ForwardGuide.Target locate() {
        var root = focusedRoot();
        if (root == null && (edges != null || systemMode)) {
            if (!handler.hasCallbacks(verifyFocus)) handler.postDelayed(verifyFocus, 350);
            return null;
        }
        if (root != null && guide.owner.equals(String.valueOf(root.getPackageName()))) {
            try {
                return guide.scan(root);
            } catch (IllegalStateException unavailable) {
                mark("Neron.Forward.unavailableScreen");
            }
        }
        stop();
        return null;
    }

    private void refreshGuide() {
        if (guide == null) return;
        var candidate = locate();
        if (guide != null && guide.automatic) {
            if (!ready && candidate != null) mark("Neron.Forward.autoReady");
            ready = candidate != null;
        } else if (candidate == null) clear();
        else if (edge == null && highlight == null) {
            showEdge();
            handler.postDelayed(expire, 30_000);
        }
    }

    private void highlight(Rect bounds) {
        hideHighlight();
        var params = new WindowManager.LayoutParams(bounds.width(), bounds.height(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        params.setTitle("NeronForwardHint");
        params.setFitInsetsTypes(0);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = bounds.left;
        params.y = bounds.top;
        var outline = new GradientDrawable();
        outline.setStroke(Math.round(3 * density), 0xff4285f4);
        outline.setCornerRadius(14 * density);
        var view = new View(service);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        view.setBackground(outline);
        try {
            windows.addView(view, params);
            highlight = view;
            handler.postDelayed(hide, 2500);
            mark("Neron.Forward.hint");
        } catch (WindowManager.BadTokenException | SecurityException unavailable) {
            stop();
        }
    }

    private void hideHighlight() {
        handler.removeCallbacks(hide);
        if (highlight != null) windows.removeView(highlight);
        highlight = null;
    }

    private void clear() {
        ready = false;
        handler.removeCallbacks(checkFocus);
        handler.removeCallbacks(readScreen);
        handler.removeCallbacks(prepare);
        handler.removeCallbacks(expire);
        destination = null;
        if (edge != null) windows.removeView(edge);
        edge = null;
    }

    void stop() {
        tickets.cancel();
        handler.removeCallbacksAndMessages(null);
        if (edges != null) edges.close();
        edges = null;
        hideHighlight();
        if (guide != null) {
            guide = null;
            var info = service.getServiceInfo();
            if (info != null) {
                info.eventTypes = originalEvents;
                service.setServiceInfo(info);
            }
            mark("Neron.Forward.stopped");
        }
        home = -1;
        pending = null;
        clear();
    }

    @Override public void close() {
        systemMode = false;
        service.getContentResolver().unregisterContentObserver(switchObserver);
        service.unregisterReceiver(queryReceiver);
        stop();
        service.unregisterReceiver(this);
    }
}
