package com.f2p.neron.classes.device;

import android.accessibilityservice.AccessibilityService;
import net.skynes.neronos.HandsAdvisor;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.f2p.neron.R;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.skynes.neronos.AppCatalog;
import net.skynes.neronos.ScreenOcr;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

public final class HandsService extends AccessibilityService {
    private static final String CHANNEL = "neron_hands";
    private static final int NOTICE = 64201;
    private static final long MINUTE = 60_000L;
    private static final long CAPTURE_INTERVAL_MS = 350;
    private volatile long lastCaptureMs;
    private static final Handler timer = new Handler(Looper.getMainLooper());
    private static volatile HandsService connected;
    private static volatile Session current;
    private static volatile RecipeDisplay isolated;
    private final BroadcastReceiver lockReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (forward != null) forward.stop();
            end(current);
        }
    };

    static final class Session {
        final String token = UUID.randomUUID().toString();
        final String scope, target, grant;
        final boolean attach;
        final boolean control;
        final HandsService service;
        final BooleanSupplier allowed;
        final Runnable timeout = () -> end(this);
        volatile long expires = SystemClock.elapsedRealtime() + 2 * MINUTE;
        volatile boolean active;
        volatile boolean released;
        boolean reusable;
        volatile Frame frame;
        volatile Observation observation;
        private ScreenOcr.History history;
        private int historyWindow;
        private long historyUntil;
        private final Runnable forget = this::forgetRows;

        synchronized void forgetRows() {
            timer.removeCallbacks(forget);
            history = null;
        }

        synchronized ScreenOcr.History takeRows(int window) {
            var previous = historyWindow == window && SystemClock.elapsedRealtime() < historyUntil ? history : null;
            forgetRows();
            return previous != null ? previous : new ScreenOcr.History();
        }

        synchronized void keepRows(int window, ScreenOcr.History rows) {
            if (released || current != this) return;
            historyWindow = window;
            historyUntil = SystemClock.elapsedRealtime() + 10000;
            history = rows;
            timer.postDelayed(forget, 10000);
        }
        final HandsLearning learning = new HandsLearning();
        final Navigation navigation = new Navigation();
        volatile HandsRecipe.Draft review;
        volatile RecipeProvider.Offer backgroundOffer;
        volatile int isolatedUid = -1;
        volatile String handoffScreen;
        volatile HandsAdvisor advisor;
        void clearAdvice() {
            var previous = advisor;
            advisor = null;
            if (previous != null) previous.close();
        }
        final HashMap<String, List<String>> readSkills = new HashMap<>();
        final AtomicBoolean running = new AtomicBoolean();
        Session(HandsService service, String scope, String target, boolean attach, BooleanSupplier allowed) {
            this.service = service;
            this.scope = scope;
            this.target = target;
            this.attach = attach;
            this.allowed = allowed;
            grant = RemoteAccess.handsGrant(service);
            control = RemoteAccess.level(service) == RemoteAccess.Level.FULL;
        }
        String label() {
            var manager = service.getPackageManager();
            try {
                var info = manager.getApplicationInfo(target, 0);
                String name = shortLabel(info.loadLabel(manager).toString());
                if (!name.isEmpty() && !name.equals(target)) return name + " (" + target + ")";
            } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) { return target; }
            return target;
        }
        boolean live() { return !released && valid(); }
        boolean valid() {
            return !AccessActivity.reviewing() && !SimApprovalActivity.reviewing && current == this && service == connected && SystemClock.elapsedRealtime() < expires
                    && grant != null && grant.equals(RemoteAccess.handsGrant(service)) && allowed.getAsBoolean()
                    && !service.getSystemService(KeyguardManager.class).isKeyguardLocked();
        }
        void schedule() {
            timer.removeCallbacks(timeout);
            long remaining = Math.max(1, expires - SystemClock.elapsedRealtime());
            timer.postDelayed(timeout, remaining);
            if (control) return;
            var manager = service.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Neron Hands", NotificationManager.IMPORTANCE_DEFAULT));
            if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) throw new IllegalStateException();
            var intent = new Intent(service, HandsConsent.class).putExtra("token", token).setAction(token);
            var action = PendingIntent.getActivity(service, NOTICE, intent, PendingIntent.FLAG_IMMUTABLE);
            manager.notify(NOTICE, new Notification.Builder(service, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Neron Hands").setContentIntent(action).setOngoing(true).setOnlyAlertOnce(true)
                    .setContentText(service.getString(released ? R.string.hands_retained :
                            active ? R.string.hands_active : R.string.hands_request, label()))
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setTimeoutAfter(remaining).build());
        }
    }

    private record Frame(String id, int window, Rect bounds, Bitmap bitmap, long time, int width, int height, HandsTree.Snapshot snapshot) {}
    private record Observation(String id, HandsTree.Snapshot snapshot, long time) {}
    static boolean available() { return connected != null; }
    static HandsTree.Snapshot recent(String scope, String target) {
        var session = current;
        if (session == null || !session.control || !scope.equals(session.scope) || !target.equals(session.target)
                || !session.live()) return null;
        var observation = session.observation;
        return observation != null && SystemClock.elapsedRealtime() - observation.time() < 30000 ? observation.snapshot() : null;
    }
    @Override public void onCreate() {
        super.onCreate();
        registerReceiver(lockReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
    }
    private net.skynes.neronos.ScreenHandle handle;
    private net.skynes.neronos.QuickTap quickTap;
    private SettingsForward forward;
    @Override protected void dump(java.io.FileDescriptor descriptor, java.io.PrintWriter writer, String[] args) {
        if (!"userdebug".equals(android.os.Build.TYPE)) return;
        writer.println("neronHandsConnected=" + (this == connected));
        writer.println("neronHandsSession=" + (current != null));
        writer.println("neronHandsIsolated=" + (isolated != null));
        if (forward != null) forward.dump(writer);
    }
    @Override protected void onServiceConnected() {
        reset();
        connected = this;
        if (handle == null) handle = new net.skynes.neronos.ScreenHandle(this, this::capture);
        if (quickTap == null) quickTap = new net.skynes.neronos.QuickTap(this);
        if (forward == null) forward = new SettingsForward(this, () -> current == null && isolated == null);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (forward != null) forward.window(event);
    }
    @Override public void onInterrupt() {
        if (forward != null) forward.stop();
        reset();
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) ScreenOcr.releaseModel();
    }
    @Override public void onDestroy() {
        ScreenOcr.releaseModel();
        if (forward != null) forward.close();
        if (handle != null) handle.close();
        if (quickTap != null) quickTap.close();
        unregisterReceiver(lockReceiver);
        if (connected == this) { connected = null; reset(); }
        super.onDestroy();
    }

    static synchronized void end(Session session) {
        if (session == null || current != session) return;
        current = null;
        session.forgetRows();
        session.clearAdvice();
        timer.removeCallbacks(session.timeout);
        session.frame = null;
        session.observation = null;
        if (!session.control) session.service.getSystemService(NotificationManager.class).cancel(NOTICE);
    }
    static synchronized void reset() {
        end(current);
        if (isolated != null) isolated.stop();
        RecipeHandoff.cancel(null);
    }
    static Session pending(String token) {
        Session session = current;
        return session != null && session.token.equals(token) && session.valid() ? session : null;
    }
    static synchronized void approve(Context context, Session session, int minutes) {
        if (!session.live() || session.active || session.control || (minutes != 2 && minutes != 30 && minutes != 60)) return;
        start(context, session, SystemClock.elapsedRealtime() + minutes * MINUTE, minutes != 2);
    }

    private static boolean start(Context context, Session session, long expires, boolean reusable) {
        try {
            var intent = session.attach ? null : context.getPackageManager().getLaunchIntentForPackage(session.target);
            if ((!session.attach && (intent == null || intent.getComponent() == null || !session.target.equals(intent.getComponent().getPackageName())))
                    || !session.live() || expires <= SystemClock.elapsedRealtime()) {
                end(session);
                return false;
            }
            session.expires = expires;
            session.reusable = reusable;
            session.active = true;
            session.schedule();
            if (intent != null) context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException failure) { end(session); return false; }
    }

    private static synchronized void close(Session session) {
        if (session != current) return;
        if (!session.reusable || !session.live()) { end(session); return; }
        session.released = true;
        session.forgetRows();
        session.navigation.clear();
        session.frame = null;
        session.observation = null;
        try { session.schedule(); } catch (RuntimeException failure) { end(session); }
    }

    private static JsonObject state(String status) {
        var data = new JsonObject();
        data.addProperty("status", status);
        return data;
    }

    private static String shortLabel(String value) {
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(80, clean.codePointCount(0, clean.length()))));
    }

    private static JsonObject apps(Context context, JSONObject args) throws Exception {
        String query = args.getString("query");
        int offset = args.getInt("offset");
        if (query.length() > 100 || offset < 0 || offset > 100000) return state("blocked");
        var result = state("listed");
        var items = new JsonArray();
        int matched = 0;
        for (var entry : AppCatalog.load(context)) {
            if (!AppCatalog.matches(entry, query) || matched++ < offset) continue;
            if (items.size() == 12) {
                result.addProperty("next_offset", offset + items.size());
                break;
            }
            var item = new JsonObject();
            item.addProperty("label", shortLabel(entry.label()));
            item.addProperty("package", entry.packageName());
            items.add(item);
        }
        result.add("apps", items);
        return result;
    }

    private static synchronized JsonObject open(HandsService service, String scope, JSONObject args, BooleanSupplier allowed) throws Exception {
        if (current != null && current.review != null && current.live()) return state("pending_confirmation");
        if (isolated != null || RecipeHandoff.busy()) return state("busy");
        String app = args.getString("app");
        boolean attach = app.equals("@current");
        String target = switch (app) {
            case "wechat" -> "com.tencent.mm";
            case "whatsapp" -> "com.whatsapp";
            case "@current" -> {
                var window = service.focusedApplication();
                var root = window == null ? null : window.getRoot();
                yield root == null || root.getPackageName() == null ? null : root.getPackageName().toString();
            }
            default -> app;
        };
        if (target == null) return state("window_unavailable");
        if (StudioTools.PACKAGE.equals(target)) return state("blocked");
        if (target.length() > 255 || !target.matches("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")) return state("blocked");
        if (!attach && service.getPackageManager().getLaunchIntentForPackage(target) == null) return state("window_unavailable");
        var next = new Session(service, scope, target, attach, allowed);
        Session previous = current;
        boolean same = previous != null && previous.valid() && previous.scope.equals(scope)
                && previous.target.equals(next.target) && previous.grant.equals(next.grant);
        if (previous != null && !previous.released && previous.valid()) {
            if (!same) return state("busy");
            return state(previous.active ? "active" : "pending_confirmation");
        }
        boolean resume = same && previous.released && previous.reusable;
        if (resume) timer.removeCallbacks(previous.timeout);
        else end(previous);
        current = next;
        try {
            if (!next.live()) { end(next); return state("blocked"); }
            if (next.control || resume) {
                long until = next.control ? SystemClock.elapsedRealtime() + 30 * MINUTE : previous.expires;
                return state(start(service, next, until, !next.control) ? "active" : "window_unavailable");
            }
            next.schedule();
            return state("pending_confirmation");
        } catch (RuntimeException failure) { end(next); throw failure; }
    }

    private static JsonObject authorize(HandsService service, String scope, JSONObject args, BooleanSupplier allowed) throws Exception {
        if (args.length() != 3 || !(args.opt("app") instanceof String target) || !(args.opt("phrase") instanceof String raw)
                || target.length() > 255 || !target.matches("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")
                || target.equals(service.getPackageName()) || target.equals(StudioTools.PACKAGE)) return state("blocked");
        String phrase = HandsRecipe.phrase(raw);
        if (phrase.isEmpty()) return state("invalid_phrase");
        String authorization = NeronAuth.current(service);
        if (authorization == null) return state("auth_required");
        var next = new Session(service, scope, target, false, allowed);
        String revision = HandsScenario.revision(service, target);
        var offer = RecipeProvider.preview(service, target, authorization);
        if (offer == null) return state("auth_unsupported");
        if (!authorization.equals(NeronAuth.current(service)) || !revision.equals(HandsScenario.revision(service, target)))
            return state("blocked");
        synchronized (HandsService.class) {
            if (isolated != null || RecipeHandoff.busy() || current != null && current.live()) return state("busy");
            end(current);
            next.review = new HandsRecipe.Draft(phrase, target, revision, java.util.List.of(), java.util.List.of(), "");
            next.backgroundOffer = offer;
            next.active = true;
            current = next;
            if (!next.control || !next.live()) { end(next); return state("blocked"); }
            next.schedule();
        }
        try {
            service.startActivity(new Intent(service, HandsConsent.class).putExtra("token", next.token)
                    .putExtra("recipe", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return state("pending_confirmation");
        } catch (RuntimeException unavailable) { end(next); return state("blocked"); }
    }

    static JsonObject execute(Context context, String capability, String selection, BooleanSupplier allowed) {
        android.os.Trace.beginSection("Neron.Hands.execute");
        try {
            return executeRequest(context, capability, selection, allowed);
        } finally {
            android.os.Trace.endSection();
        }
    }

    private static JsonObject executeRequest(Context context, String capability, String selection, BooleanSupplier allowed) {
        if (AccessActivity.reviewing() || SimApprovalActivity.reviewing || HandsConsent.reviewingRecipe) return state("blocked");
        try {
            var args = new JSONObject(selection);
            String scope = args.getString("scope");
            if (!scope.matches("[a-f0-9]{64}") || !allowed.getAsBoolean()
                    || RemoteAccess.handsGrant(context) == null) return state("blocked");
            if (context.getSystemService(KeyguardManager.class).isKeyguardLocked()) return state("blocked");
            if (capability.equals("hands.apps")) return apps(context, args);
            boolean opening = capability.equals("hands.open") || capability.equals("hands.launch");
            if (opening && !"visible".equals(args.getString("mode"))) return state("isolation_unavailable");
            HandsService service = connected;
            if (service == null) return state("accessibility_required");
            if (capability.equals("hands.authorize")) return authorize(service, scope, args, allowed);
            Session session = current;
            if (session != null && !session.valid()) { end(session); session = null; }
            if (capability.equals("hands.recipe")) {
                String grant = RemoteAccess.fullGrant(context);
                if (grant == null || !(args.opt("operation") instanceof String operation)
                        || !(args.opt("phrase") instanceof String raw) || args.length() != 3) return state("blocked");
                String phrase = HandsRecipe.phrase(raw);
                if (operation.equals("list") && raw.isEmpty() || operation.equals("delete") && !phrase.isEmpty())
                    return HandsRecipe.manage(context, scope, grant, operation, phrase, null);
                if (phrase.isEmpty()) return state("invalid_phrase");
                if (operation.equals("run")) return HandsRecipe.run(service, scope, grant, phrase, allowed);
                if (!operation.equals("save") && !operation.equals("prepare")) return state("blocked");
            }
            if (RecipeHandoff.busy()) return state("busy");
            if (opening) {
                var result = open(service, scope, args, allowed);
                if (!capability.equals("hands.launch") || !result.get("status").getAsString().equals("active")) return result;
                Session opened = current;
                if (opened == null || !opened.scope.equals(scope) || !opened.active || !opened.running.compareAndSet(false, true))
                    return state("busy");
                try {
                    HandsTree.Snapshot previousHome = null;
                    for (int attempt = 0; attempt < 6 && opened.live(); attempt++) {
                        if (attempt > 0) Thread.sleep(100);
                        var tree = service.window(opened);
                        if (tree == null || tree.snapshot.items().isEmpty()) { previousHome = null; continue; }
                        if (opened.target.equals(service.getPackageName()) && tree.tapTarget("mirror_menu") >= 0
                                && (previousHome == null || !previousHome.sameHomeMenu(tree.snapshot))) {
                            previousHome = tree.snapshot;
                            continue;
                        }
                        return service.describe(opened, tree, "active");
                    }
                    return opened.live() ? result : state("closed");
                } finally { opened.running.set(false); }
            }
            if (session == null || session.released) return state("closed");
            if (!session.scope.equals(scope)) return state("busy");
            if (capability.equals("hands.close")) { close(session); return state("closed"); }
            if (session.review != null) return state("pending_confirmation");
            if (!session.active) return state("pending_confirmation");
            if (capability.equals("hands.status")) {
                var result = state("active");
                var advisor = session.advisor;
                if (advisor != null && session.control && session.live()) result.add("fieldAdvice", advisor.status());
                return result;
            }
            if (!session.running.compareAndSet(false, true)) return state("busy");
            try {
                session.clearAdvice();
                var result = service.command(session, capability, args);
                if (session.control && !capability.equals("hands.scenario") && !capability.equals("hands.recipe")) {
                    String status = result.get("status").getAsString();
                    if (!status.equals("observed") && !status.equals("dispatched")) session.learning.stop();
                    if (reportsLearning(capability)) result.addProperty("learning", session.learning.status());
                }
                return result;
            }
            finally { session.running.set(false); }
        } catch (Exception unavailable) { return state("window_unavailable"); }
    }

    private JsonObject command(Session session, String capability, JSONObject args) {
        boolean attempted = false;
        try {
            if (capability.equals("hands.recipe")) {
                if (!session.control || !session.live() || session.target.equals(getPackageName())
                        || getPackageManager().getLaunchIntentForPackage(session.target) == null) return state("blocked");
                var draft = session.learning.recipe(HandsRecipe.phrase(args.getString("phrase")), session.target);
                if (draft == null) return state("preview_taps_required");
                if (!draft.revision().equals(HandsScenario.revision(this, session.target))) return state("app_changed");
                boolean assisted = args.getString("operation").equals("prepare");
                session.backgroundOffer = assisted ? null : RecipeProvider.preview(this, session.target);
                session.isolatedUid = session.backgroundOffer == null ? RecipeDisplay.offer(this, session.target) : -1;
                if (assisted) {
                    if (session.isolatedUid < 10000) return state("isolation_unavailable");
                    var end = window(session);
                    String marker = draft.steps().get(draft.steps().size() - 1);
                    if (end == null || !marker.startsWith("wait:") || end.unique(marker.substring(5), false) < 0)
                        return state("screen_changed");
                    session.handoffScreen = HandsRecipe.fingerprint(end);
                }
                if (!session.live()) return state("blocked");
                session.review = draft;
                session.learning.stop();
                session.frame = null;
                session.observation = null;
                startActivity(new Intent(this, HandsConsent.class).putExtra("token", session.token)
                        .putExtra("recipe", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return state("pending_confirmation");
            }
            if (capability.equals("hands.scenario")) {
                if (!session.control || !session.live()) return state("blocked");
                if (args.optString("operation").equals("save") && args.optJSONArray("steps") != null) {
                    var plan = HandsScenario.parse(args.optJSONArray("steps"));
                    var fields = new JsonObject();
                    var tree = window(session);
                    if (tree != null && plan != null) {
                        for (int index = 0; index < plan.steps().size(); index++) {
                            var step = plan.steps().get(index);
                            if (step.op().equals("tap") || step.op().equals("wait")) break;
                            if (step.op().equals("read") || step.op().equals("fill"))
                                HandsFields.remember(fields, index, tree, step.key());
                        }
                    }
                    return HandsScenario.manage(this, session.scope, session.target, session.grant, args, fields);
                }
                return session.learning.manage(session, args);
            }
            if (capability.equals("hands.run")) {
                session.learning.stop();
                return runScenario(session, args);
            }
            if (capability.equals("hands.ocr")) return readWindow(session, args);
            if (capability.equals("hands.wait")) {
                session.frame = null;
                session.observation = null;
                int timeout = args.getInt("timeout_ms");
                String selector = args.getString("selector");
                int stable = args.optInt("stable_ms", 0);
                int minimum = args.optInt("min_items", 0);
                if (minimum < 0 || minimum > HandsTree.NODE_LIMIT) return state("blocked");
                String readyMode = args.optString("ready", stable > 0 && selector.isEmpty() ? "content" : "window");
                if (!Set.of("content", "window", "products").contains(readyMode) || timeout < 0 || timeout > 5000 || selector.length() > 128 || stable < 0 || stable > Math.min(timeout, 800)) return state("blocked");
                HandsTree.Snapshot previousSnapshot = null;
                long since = 0;
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
                do {
                    var tree = window(session);
                    if (!session.live()) return state("blocked");
                    if (tree != null && tree.contains(selector) && tree.snapshot.items().size() >= minimum
                            && tree.ready(readyMode) && (stable == 0 || !tree.snapshot.items().isEmpty())) {
                        if (!tree.snapshot.equals(previousSnapshot)) since = System.nanoTime();
                        previousSnapshot = tree.snapshot;
                        if (System.nanoTime() - since >= TimeUnit.MILLISECONDS.toNanos(stable)) {
                            var ready = describe(session, tree, "observed");
                            ready.addProperty("ready", readyMode);
                            if (stable > 0 && ready.has("state")) ready.addProperty("stable", true);
                            return ready;
                        }
                    } else previousSnapshot = null;
                    if (System.nanoTime() >= until) return state("timeout");
                    Thread.sleep(80);
                } while (true);
            }
            HandsTree before = window(session);
            if (before == null) return state("window_unavailable");
            if (session.control) session.learning.observe(before);
            if (capability.equals("hands.elements")) return describe(session, before, "observed");
            if (capability.equals("hands.find") || capability.equals("hands.fields")) {
                session.frame = null;
                session.observation = null;
                if (capability.equals("hands.fields")) return fields(session, before, args);
                if (!(args.opt("query") instanceof String query) || query.length() > 128
                        || !(args.opt("role") instanceof String role) || !Set.of("any", "button", "input").contains(role))
                    return state("blocked");
                return describe(session, before, "observed", before.find(query, role));
            }
            if (capability.equals("hands.read")) {
                var result = state("observed");
                result.addProperty("text", before.text);
                return session.live() ? result : state("blocked");
            }
            boolean observe = capability.equals("hands.observe") || capability.equals("hands.screenshot");
            Frame previous = session.frame;
            if (!observe && !session.control) return state("blocked");
            boolean verify = args.has("expected") || args.has("cart");
            if (verify && before.effect(args)) return state("already_visible");
            Observation token = session.observation;
            session.observation = null;
            if (capability.equals("hands.tap_text") || capability.equals("hands.type") || capability.equals("hands.batch")) {
                if (token == null || !token.id.equals(args.optString("state")) || SystemClock.elapsedRealtime() - token.time > 30000)
                    return state("stale_state");
                if (!token.snapshot.equals(before.snapshot) && !(session.target.equals(getPackageName())
                        && capability.equals("hands.tap_text") && args.optString("selector").equals("mirror_menu")
                        && token.snapshot.sameHomeMenu(before.snapshot))) return state("stale_state");
                attempted = true;
                if (capability.equals("hands.batch")) {
                    var outcome = before.batch(args, () -> window(session), (tree, index) -> click(session, tree, index));
                    var result = describe(session, outcome.tree(), outcome.status());
                    result.addProperty("dispatched", outcome.dispatched());
                    return result;
                }
                session.learning.pin(session);
                boolean typing = capability.equals("hands.type");
                if (!typing) {
                    int index = before.tapTarget(args.getString("selector"));
                    if (index < 0) return state("no_unique_target");
                    if (!click(session, before, index)) return state("unknown");
                    session.learning.tap(before, index);
                } else return typeAndVerify(session, before, args.getString("text"), true, args.optBoolean("autofocus", false));
                if (verify) return verifyEffect(session, args);
                Thread.sleep(160);
                var updated = window(session);
                return describe(session, updated, "dispatched");
            }
            if (!observe && (previous == null || !previous.id.equals(args.optString("frame"))
                    || SystemClock.elapsedRealtime() - previous.time > 30000)) return state("stale_frame");
            session.frame = null;
            int windowId = before.root.getWindowId();
            var throttled = new AtomicBoolean();
            Bitmap image = capture(windowId, throttled);
            if (observe && throttled.get()) {
                Thread.sleep(400);
                var currentWindow = window(session);
                if (currentWindow == null || currentWindow.root.getWindowId() != windowId
                        || !currentWindow.bounds.equals(before.bounds)) return state("window_unavailable");
                image = capture(windowId);
            }
            HandsTree after = window(session);
            if (image == null || after == null || after.root.getWindowId() != before.root.getWindowId()
                    || !after.bounds.equals(before.bounds) || image.getWidth() != after.bounds.width()
                    || image.getHeight() != after.bounds.height()) return state("window_unavailable");
            if (observe) {
                int longest = Math.max(image.getWidth(), image.getHeight());
                Bitmap preview = capability.equals("hands.observe") && longest > 960 ? Bitmap.createScaledBitmap(image,
                        Math.max(1, image.getWidth() * 960 / longest), Math.max(1, image.getHeight() * 960 / longest), true) : image;
                Frame frame = new Frame(UUID.randomUUID().toString(), after.root.getWindowId(), after.bounds, image,
                        SystemClock.elapsedRealtime(), preview.getWidth(), preview.getHeight(),
                        before.snapshot.equals(after.snapshot) ? after.snapshot : null);
                var result = frameResult(preview, frame.id, capability.equals("hands.observe") ? after.text : null);
                if (!result.has("jpeg")) return result;
                if (!session.live()) return state("blocked");
                session.frame = frame;
                return result;
            }
            if (previous.window != after.root.getWindowId() || !previous.bounds.equals(after.bounds) || !session.live()) return state("stale_frame");
            if (verify && after.effect(args)) return state("already_visible");
            boolean changed = !previous.bitmap.sameAs(image);
            if (changed && !allowAnimation(capability, args, previous.snapshot, before, after)) return state("stale_frame");
            if (changed && capability.equals("hands.tap")) {
                int pointX = scale(args.getInt("x"), previous.width, after.bounds.width());
                int pointY = scale(args.getInt("y"), previous.height, after.bounds.height());
                int target = animationTarget(after, previous.bitmap, image, pointX, pointY);
                if (target < 0) return state("stale_frame");
                attempted = true;
                session.learning.stop();
                if (!click(session, after, target)) return state("unknown");
                return verify ? verifyEffect(session, args) : state("dispatched");
            }
            boolean combined = capability.equals("hands.act_observe");
            if (combined) {
                String action = args.getString("action");
                var points = args.getJSONArray("points");
                int size = switch (action) { case "tap" -> 2; case "swipe" -> 4; case "back" -> 0; default -> -1; };
                if (points.length() != size) return state("blocked");
                String[] keys = {"x", "y", "end_x", "end_y"};
                for (int index = 0; index < size; index++) args.put(keys[index], points.getInt(index));
                capability = "hands." + action;
            }
            for (String key : new String[]{"x", "y", "end_x", "end_y"}) {
                if (!args.has(key)) continue;
                boolean horizontal = key.endsWith("x");
                int point = scale(args.getInt(key), horizontal ? previous.width : previous.height,
                        horizontal ? after.bounds.width() : after.bounds.height());
                if (point < 0) return state("blocked");
                args.put(key, point);
            }
            if (changed) {
                if (!animationSwipe(after, previous.bitmap, image, args.getInt("x"), args.getInt("y"),
                        args.getInt("end_x"), args.getInt("end_y"))) return state("stale_frame");
                var fresh = window(session);
                if (fresh == null || !after.snapshot.equals(fresh.snapshot)
                        || SystemClock.elapsedRealtime() - previous.time > 30000) return state("stale_frame");
                after = fresh;
            }
            attempted = true;
            session.learning.stop();
            if (capability.equals("hands.input")) return typeAndVerify(session, after, args.getString("text"), false, false);
            if (!perform(session, after, capability, args, changed)) return state("blocked");
            if (verify) return verifyEffect(session, args);
            return combined ? afterAction(session) : state("dispatched");
        } catch (HandsTree.LimitExceeded tooLarge) {
            return state(attempted ? "unknown" : "tree_limit");
        } catch (HandsTree.ProtectedField protectedField) {
            return state(attempted ? "unknown" : "protected_field");
        } catch (Exception unavailable) { return state(attempted ? "unknown" : "window_unavailable"); }
    }

    private JsonObject verifyEffect(Session session, JSONObject args) throws Exception {
        long end = SystemClock.elapsedRealtime() + 2400;
        HandsTree.Snapshot last = null;
        while (session.live() && SystemClock.elapsedRealtime() < end) {
            Thread.sleep(120);
            var tree = window(session);
            if (tree == null || !tree.effect(args)) { last = null; continue; }
            if (tree.snapshot.equals(last)) {
                var result = describe(session, tree, "dispatched");
                if (result.has("state")) result.addProperty("verified", true);
                return result;
            }
            last = tree.snapshot;
        }
        var result = state("effect_unverified");
        result.addProperty("verified", false);
        result.addProperty("retry", false);
        return result;
    }

    static boolean allowAnimation(String capability, JSONObject args, HandsTree.Snapshot original,
                                  HandsTree before, HandsTree after) {
        return Boolean.TRUE.equals(args.opt("allow_animation"))
                && (capability.equals("hands.tap") || capability.equals("hands.swipe"))
                && before.snapshot.equals(original) && before.snapshot.equals(after.snapshot);
    }

    static int animationTarget(HandsTree tree, Bitmap previous, Bitmap current, int pointX, int pointY) {
        int target = -1;
        for (int index = 0; index < tree.nodes.size(); index++) {
            var item = tree.snapshot.items().get(index);
            if (!item.click() || !item.rect().contains(tree.bounds.left + pointX, tree.bounds.top + pointY)) continue;
            if (target >= 0 || !item.enabled() || item.edit() || item.rect().height() > tree.bounds.height() / 4
                    || item.text().isBlank() && item.description().isBlank()) return -1;
            target = index;
        }
        if (target < 0) return -1;
        var area = new Rect(tree.snapshot.items().get(target).rect());
        area.offset(-tree.bounds.left, -tree.bounds.top);
        return unchangedArea(previous, current, area) ? target : -1;
    }

    static boolean animationSwipe(HandsTree tree, Bitmap previous, Bitmap current,
                                  int startX, int startY, int endX, int endY) {
        int width = tree.bounds.width(), height = tree.bounds.height();
        var area = new Rect(Math.min(startX, endX), Math.min(startY, endY),
                Math.max(startX, endX) + 1, Math.max(startY, endY) + 1);
        int margin = animationMargin(width);
        if (!new Rect(0, 0, width, height).contains(area) || current.getWidth() != width
                || current.getHeight() != height || Math.max(area.width(), area.height()) <= 2 * margin) return false;
        var guarded = new Rect(area);
        guarded.offset(tree.bounds.left, tree.bounds.top);
        guarded.inset(-margin, -margin);
        var start = new Rect(startX, startY, startX + 1, startY + 1);
        start.offset(tree.bounds.left, tree.bounds.top);
        start.inset(-margin, -margin);
        if (tree.nodes.isEmpty()) return false;
        for (int index = 0; index < tree.nodes.size(); index++) {
            var item = tree.snapshot.items().get(index);
            if (!Rect.intersects(guarded, item.rect())) continue;
            var node = tree.nodes.get(index);
            if (item.edit() || node.isCheckable() || node.isLongClickable()
                    || item.click() && (Rect.intersects(start, item.rect())
                    || item.text().isBlank() && item.description().isBlank())) return false;
            String labels = item.id() + " " + item.text() + " " + item.description();
            if (DANGEROUS.matcher(labels).find()) return false;
        }
        return unchangedArea(previous, current, area);
    }

    private static final java.util.regex.Pattern DANGEROUS = java.util.regex.Pattern.compile(
            "(?iu)支付|付款|结算|下单|提交|购买|确认|删除|发送|转账|授权|加入购物车|立即买"
            + "|pay|checkout|place.order|buy|submit|confirm|delete|send|transfer|authorize|add.to.cart"
            + "|оплат|заказ|купить|подтверд|удал|отправ|перевести|в корзину");

    private static int animationMargin(int width) { return Math.max(12, width / 24); }

    private static boolean unchangedArea(Bitmap previous, Bitmap current, Rect area) {
        if (previous.getWidth() != current.getWidth() || previous.getHeight() != current.getHeight()) return false;
        int margin = animationMargin(current.getWidth());
        area.inset(-margin, -margin);
        if (!area.intersect(0, 0, current.getWidth(), current.getHeight())) return false;
        int[] original = new int[area.width()];
        int[] fresh = new int[area.width()];
        for (int row = area.top; row < area.bottom; row++) {
            previous.getPixels(original, 0, area.width(), area.left, row, area.width(), 1);
            current.getPixels(fresh, 0, area.width(), area.left, row, area.width(), 1);
            if (!java.util.Arrays.equals(original, fresh)) return false;
        }
        return true;
    }

    static int scale(int point, int size, int original) {
        return point < 0 || point >= size ? -1 : (int) ((point + 0.5) * original / size);
    }

    private JsonObject afterAction(Session session) throws InterruptedException {
        Thread.sleep(160);
        return describe(session, window(session), "dispatched");
    }

    static JsonObject playIsolated(String target, int uid, String revision, HandsScenario.Plan plan,
                                   org.json.JSONArray screens, BooleanSupplier valid, RecipeHandoff.Request handoff) throws Exception {
        RecipeDisplay run;
        synchronized (HandsService.class) {
            if (connected == null) return state("accessibility_required");
            if (AccessActivity.reviewing() || isolated != null || RecipeHandoff.busy() || (current != null && current.live()) || SimApprovalActivity.reviewing
                    || HandsConsent.reviewingRecipe) return state("busy");
            end(current);
            isolated = run = new RecipeDisplay(connected, target, valid, handoff);
        }
        try { return run.play(uid, revision, plan, screens); }
        finally { synchronized (HandsService.class) { isolated = null; } }
    }

    JsonObject playRecipe(String scope, String target, String grant, BooleanSupplier allowed, HandsScenario.Plan plan,
                          org.json.JSONArray screens, BooleanSupplier valid) throws Exception {
        Session session;
        synchronized (HandsService.class) {
            if (current != null && current.live()) return state("busy");
            if (!valid.getAsBoolean()) return state("blocked");
            var opened = open(this, scope, new JSONObject().put("app", target), allowed);
            if (!opened.get("status").getAsString().equals("active")) return opened;
            session = current;
            if (!session.control || !grant.equals(session.grant) || !session.running.compareAndSet(false, true)) {
                end(session);
                return state("blocked");
            }
        }
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (session.live() && valid.getAsBoolean() && System.nanoTime() < deadline) {
                var initial = window(session);
                if (initial != null && HandsRecipe.matches(initial, screens, 0)) {
                    return HandsRecipe.replay(plan, screens, initial, () -> valid.getAsBoolean() ? window(session) : null,
                            (tree, index, fill) -> valid.getAsBoolean() && click(session, tree, index));
                }
                Thread.sleep(100);
            }
            return state(session.live() ? "screen_changed" : "closed");
        } finally { end(session); }
    }

    private JsonObject runScenario(Session session, JSONObject args) throws Exception {
        if (!session.control || !session.grant.equals(RemoteAccess.fullGrant(this)) || session.target.equals(getPackageName())
                || !(args.opt("name") instanceof String name) || !(args.opt("input") instanceof String input)
                || !(args.opt("state") instanceof String stateId)) return state("blocked");
        var token = session.observation;
        if (token == null || !token.id.equals(stateId) || SystemClock.elapsedRealtime() - token.time > 30000)
            return state("stale_state");
        session.observation = null;
        session.frame = null;
        var initial = window(session);
        if (initial == null || !token.snapshot.equals(initial.snapshot)) return state("stale_state");
        var result = HandsScenario.runSaved(this, session.scope, session.target, session.grant, name, input,
                initial, session::live, () -> window(session), (tree, index, fill) -> {
            if (!fill) return click(session, tree, index);
            var extras = new Bundle();
            extras.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, input);
            return unobscured(tree, tree.snapshot.items().get(index).rect()) && session.live()
                    && tree.nodes.get(index).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, extras);
        });
        if (session.live() && result.has("needsClarification") && result.get("status").getAsString().equals("stopped")) {
            var advisor = new HandsAdvisor();
            session.advisor = advisor;
            if (advisor.start(getApplicationContext(), result.getAsJsonObject("needsClarification"),
                    () -> session.advisor == advisor && session.live() && session.grant.equals(RemoteAccess.fullGrant(this)))) {
                result.add("fieldAdvice", advisor.status());
                result.addProperty("checkAdviceWith", "nos_hands_status");
            } else session.clearAdvice();
        }
        return session.live() ? result : state("closed");
    }

    private JsonObject fields(Session session, HandsTree tree, JSONObject args) {
        if (!(args.opt("name") instanceof String name) || !name.matches("[a-z][a-z0-9_]{0,31}")
                || !(args.opt("ids") instanceof org.json.JSONArray ids) || ids.length() > 8) return state("blocked");
        var keys = session.readSkills.get(name);
        if (ids.length() > 0) {
            if (keys == null && session.readSkills.size() >= 12) return state("skill_limit");
            keys = new ArrayList<>();
            for (int index = 0; index < ids.length(); index++) {
                if (!(ids.opt(index) instanceof String key) || !key.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")
                        || keys.contains(key)) return state("blocked");
                keys.add(key);
            }
        }
        if (keys == null) return state("skill_missing");
        var rows = new ArrayList<HandsTree.Item>();
        for (String key : keys) {
            int index = tree.unique(key, false);
            if (index < 0) return state("no_unique_field");
            rows.add(tree.snapshot.items().get(index));
        }
        var result = state("observed");
        tree.describe(result, rows);
        if (!session.live()) return state("blocked");
        if (ids.length() > 0) session.readSkills.put(name, keys);
        if (session.control) {
            session.learning.pin(session);
            session.learning.fields(tree, keys);
        }
        return result;
    }

    static final class Navigation {
        private final HashMap<String, String> previous = new HashMap<>();
        private long seen;
        private int window;

        private static String role(String label) {
            return switch (label) {
                case "搜索", "Search", "Поиск" -> "search";
                case "返回", "Back", "Назад" -> "back";
                case "购物车", "Cart", "Корзина" -> "cart";
                default -> "";
            };
        }

        synchronized void clear() { previous.clear(); }

        synchronized JsonObject observe(HandsTree tree, long now) {
            var hints = new JsonObject();
            if (tree == null) {
                previous.clear();
                return hints;
            }
            if (window != tree.snapshot.window() || now < seen || now - seen > 30000) previous.clear();
            window = tree.snapshot.window();
            seen = now;
            var current = new HashMap<String, String>();
            var items = tree.snapshot.items();
            for (int index = 0; index < items.size(); index++) {
                var item = items.get(index);
                String label = item.text().isBlank() ? item.description() : item.text();
                String role = role(label);
                if (!item.description().isBlank() && !label.equals(item.description())) {
                    current.put(role, "");
                    current.put(role(item.description()), "");
                    continue;
                }
                if (role.isEmpty()) continue;
                if (current.containsKey(role) || item.edit() || tree.tapTarget(label) < 0) {
                    current.put(role, "");
                    continue;
                }
                String selector = item.id().equals(role) && tree.tapTarget(role) == index ? role : label;
                current.put(role, selector);
            }
            current.values().removeIf(String::isEmpty);
            current.forEach((role, selector) -> {
                if (selector.equals(previous.get(role))) hints.addProperty(role, selector);
            });
            previous.clear();
            previous.putAll(current);
            return hints;
        }
    }

    static JsonObject frameResult(Bitmap preview, String id, String text) {
        var bytes = new ByteArrayOutputStream();
        for (int quality : new int[]{78, 55, 32}) {
            bytes.reset();
            if (!preview.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) return state("window_unavailable");
            if (bytes.size() <= 340000) break;
        }
        if (bytes.size() > 340000) return state("frame_too_large");
        var result = state("observed");
        result.addProperty("frame", id);
        result.addProperty("width", preview.getWidth());
        result.addProperty("height", preview.getHeight());
        if (text != null) result.addProperty("text", text);
        result.addProperty("jpeg", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP));
        return result;
    }

    static boolean reportsLearning(String capability) {
        return switch (capability) {
            case "hands.observe", "hands.screenshot", "hands.read", "hands.tap", "hands.swipe", "hands.input", "hands.back" -> false;
            default -> true;
        };
    }

    private JsonObject describe(Session session, HandsTree tree, String status) {
        return describe(session, tree, status, tree == null ? null : tree.snapshot.items());
    }

    private JsonObject describe(Session session, HandsTree tree, String status, List<HandsTree.Item> rows) {
        var result = state(status);
        session.frame = null;
        session.observation = null;
        var hints = session.control ? session.navigation.observe(tree, SystemClock.elapsedRealtime()) : null;
        if (tree != null) {
            if (session.control) session.learning.observe(tree);
            tree.describe(result, rows);
            if (hints != null && hints.size() > 0) result.add("navigationHints", hints);
            result.addProperty("package", session.target);
            var token = new Observation(UUID.randomUUID().toString(), tree.snapshot, SystemClock.elapsedRealtime());
            session.observation = token;
            result.addProperty("state", token.id);
        }
        return session.live() ? result : state("blocked");
    }

    private boolean click(Session session, HandsTree tree, int index) {
        var item = tree.snapshot.items().get(index);
        return session.control && unobscured(tree, item.rect()) && session.live()
                && tree.nodes.get(index).performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static boolean hotspotNameLabel(CharSequence label) {
        return "Hotspot name".equals(String.valueOf(label)) || "Название точки доступа".equals(String.valueOf(label))
                || "Имя точки доступа".equals(String.valueOf(label));
    }

    private AccessibilityNodeInfo hotspotSettingsRoot() {
        if (current != null || connected != this || getSystemService(KeyguardManager.class).isKeyguardLocked()) return null;
        clearCache();
        var screen = focusedApplication();
        var root = screen == null ? null : screen.getRoot();
        return root != null && "com.android.settings".contentEquals(root.getPackageName()) ? root : null;
    }

    private boolean openHotspotRow(boolean rename) {
        var root = hotspotSettingsRoot();
        if (root == null) return false;
        var titles = root.findAccessibilityNodeInfosByViewId("android:id/title");
        var names = titles.stream().filter(title -> title.isVisibleToUser() && (rename ? hotspotNameLabel(title.getText())
                : java.util.Set.of("Speed & compatibility", "Скорость и совместимость").contains(String.valueOf(title.getText())))).toList();
        if (names.size() != 1) return false;
        var parent = names.get(0).getParent();
        var row = parent == null ? null : parent.getParent();
        if (!rename && row != null && !row.isClickable()) row = row.getParent();
        return row != null && row.isClickable() && row.isEnabled() && row.isVisibleToUser()
                && "android.widget.LinearLayout".contentEquals(row.getClassName())
                && "com.android.settings".contentEquals(row.getPackageName())
                && row.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private boolean fillNameEditor(String name) {
        var root = hotspotSettingsRoot();
        if (root == null) return false;
        var labels = root.findAccessibilityNodeInfosByViewId("com.android.settings:id/alertTitle");
        var fields = root.findAccessibilityNodeInfosByViewId("android:id/edit");
        if (labels.size() != 1 || !labels.get(0).isVisibleToUser() || !hotspotNameLabel(labels.get(0).getText())
                || fields.size() != 1) return false;
        var field = fields.get(0);
        if (!field.isVisibleToUser() || !field.isEditable() || field.isPassword() || !field.isEnabled()
                || !"com.android.settings".contentEquals(field.getPackageName())) return false;
        var text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name);
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text) && field.refresh() && name.equals(String.valueOf(field.getText()));
    }

    static String bandValue(String title) {
        return switch (title.replace(',', '.').replace('\u00a0', ' ')) {
            case "2.4 GHz", "2.4 ГГц" -> "2.4";
            case "5 GHz", "5 ГГц" -> "5";
            case "2.4 and 5 GHz", "2.4 и 5 ГГц" -> "dual";
            default -> null;
        };
    }

    private boolean describeBand(String band) {
        var root = hotspotSettingsRoot();
        if (root == null) return false;
        boolean recognized = false;
        for (var title : root.findAccessibilityNodeInfosByViewId("android:id/title")) {
            String value = bandValue(String.valueOf(title.getText()));
            if (!title.isVisibleToUser() || value == null) continue;
            recognized = true;
            if (!band.equals(value)) continue;
            String message = title.isEnabled() ? "Выберите «" + title.getText() + "» в настройках." : "Этот диапазон недоступен.";
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
            return true;
        }
        if (recognized) android.widget.Toast.makeText(this, "Запрошенного режима нет в списке. Диапазон не изменён.", android.widget.Toast.LENGTH_LONG).show();
        return recognized;
    }

    public static void prepareHotspotSettings(Context app, String name, String band) {
        if ((name == null) == (band == null)) return;
        if (name != null && !net.skynes.neronos.HotspotTools.validName(name)) return;
        if (band != null && !java.util.Set.of("2.4", "5", "dual").contains(band)) return;
        var service = connected;
        long deadline = SystemClock.elapsedRealtime() + 4000;
        Runnable manual = () -> android.widget.Toast.makeText(app,
                name == null ? "Проверьте доступные режимы в разделе «Скорость и совместимость»."
                        : "Выберите «Название точки доступа» и введите «" + name + "» вручную.", android.widget.Toast.LENGTH_LONG).show();
        if (service == null || current != null) { manual.run(); return; }
        timer.postDelayed(() -> {
            try {
                if (SystemClock.elapsedRealtime() > deadline || !service.openHotspotRow(name != null)) { manual.run(); return; }
            } catch (RuntimeException unavailable) { manual.run(); return; }
            timer.postDelayed(() -> {
                try {
                    if (SystemClock.elapsedRealtime() <= deadline && (name != null ? service.fillNameEditor(name) : service.describeBand(band))) return;
                } catch (RuntimeException unavailable) { manual.run(); return; }
                manual.run();
            }, 700);
        }, 1000);
    }

    static Integer parseHotspotCount(String title, String summary) {
        String label = title.replace('‑', '-').replace('–', '-');
        if (!label.equals("Wi-Fi hotspot") && !label.equals("Точка доступа Wi-Fi")) return null;
        String text = summary.replace('\u00a0', ' ').strip();
        var match = java.util.regex.Pattern.compile("(?:([0-9]{1,3}) devices? connected|Подключено устройств: ([0-9]{1,3})|Подключено ([0-9]{1,3}) устройств(?:о|а)?)").matcher(text);
        if (!match.matches()) return null;
        for (int index = 1; index <= match.groupCount(); index++) {
            if (match.group(index) == null) continue;
            int count = Integer.parseInt(match.group(index));
            return count <= 255 ? count : null;
        }
        return null;
    }

    private Integer visibleHotspotCount() {
        if (getSystemService(KeyguardManager.class).isKeyguardLocked()) return null;
        clearCache();
        var screen = focusedApplication();
        var root = screen == null ? null : screen.getRoot();
        if (root == null || !"com.android.settings".contentEquals(root.getPackageName())) return null;
        for (var title : root.findAccessibilityNodeInfosByViewId("android:id/title")) {
            if (!title.isVisibleToUser() || title.getText() == null) continue;
            var row = title.getParent();
            if (row == null || row.getChildCount() != 2) continue;
            var summary = row.getChild(1);
            if (summary == null || !summary.isVisibleToUser() || summary.isPassword() || summary.getText() == null
                    || !"android:id/summary".equals(summary.getViewIdResourceName())) continue;
            Integer count = parseHotspotCount(title.getText().toString(), summary.getText().toString());
            if (count != null) return count;
        }
        return null;
    }

    static Integer hotspotCount(String scope) {
        Session session = current;
        if (session == null || !session.active || !session.scope.equals(scope) || !session.target.equals("com.android.settings")
                || !session.live() || !session.running.compareAndSet(false, true)) return null;
        try {
            Integer count = session.service.visibleHotspotCount();
            return session.live() ? count : null;
        } catch (RuntimeException unavailable) { return null; }
        finally { session.running.set(false); }
    }

    public static void showHotspotCount(net.skynes.neronos.AgentChatActivity owner, java.util.function.Consumer<String> reply) {
        if (!owner.hasWindowFocus() || current != null || connected == null) {
            reply.accept("Для чтения числа клиентов нужны свободная служба Hands и открытый экран раздачи.");
            return;
        }
        var service = connected;
        try {
            owner.startActivity(new Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"));
        } catch (RuntimeException unavailable) { reply.accept("Настройки раздачи недоступны."); return; }
        timer.postDelayed(() -> {
            if (owner.isDestroyed() || owner.isFinishing() || service != connected || current != null) return;
            Integer count;
            try { count = service.visibleHotspotCount(); }
            catch (RuntimeException unavailable) { count = null; }
            String message = count == null ? "Android не показал число клиентов раздачи."
                    : "Подключено устройств к точке Wi-Fi: " + count + ". Имена недоступны.";
            reply.accept(message);
            android.widget.Toast.makeText(owner, message, android.widget.Toast.LENGTH_LONG).show();
        }, 1500);
    }

    private AccessibilityWindowInfo focusedApplication() {
        var displays = getWindowsOnAllDisplays();
        var windows = displays == null ? null : displays.get(Display.DEFAULT_DISPLAY);
        if (windows == null) return null;
        for (var window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && window.isFocused() && window.isActive()) return window;
        }
        return null;
    }

    static Rect region(JSONObject args, int width, int height) {
        if (!args.has("region")) return new Rect(0, 0, width, height);
        var box = args.optJSONArray("region");
        if (!Set.of("pixels", "photo", "document").contains(args.optString("mode")) || box == null || box.length() != 4
                || !(box.opt(0) instanceof Integer left) || !(box.opt(1) instanceof Integer top)
                || !(box.opt(2) instanceof Integer wide) || !(box.opt(3) instanceof Integer tall)
                || left < 0 || top < 0 || wide <= 0 || tall <= 0 || left > width - wide || top > height - tall) return null;
        return new Rect(left, top, left + wide, top + tall);
    }

    private JsonObject readWindow(Session session, JSONObject args) throws Exception {
        long started = SystemClock.elapsedRealtime();
        if (!session.control || !(args.opt("mode") instanceof String mode)
                || !Set.of("auto", "pixels", "photo", "document").contains(mode)) return state("blocked");
        session.frame = null;
        session.observation = null;
        var before = window(session);
        if (before == null || !session.live()) return state("window_unavailable");
        var box = region(args, before.bounds.width(), before.bounds.height());
        if (box == null) return state("blocked");
        var result = state("observed");
        result.addProperty("width", before.bounds.width());
        result.addProperty("height", before.bounds.height());
        if (mode.equals("auto") && !before.text.isBlank()) {
            result.addProperty("source", "accessibility");
            result.addProperty("text", before.text);
            before.layout(result);
            return session.live() ? result : state("blocked");
        }
        long captureStart = SystemClock.elapsedRealtime();
        int windowId = before.root.getWindowId();
        var rowsCache = session.takeRows(windowId);
        var hardware = captureForOcr(session, windowId);
        if (hardware == null) return state("window_unavailable");
        if (hardware.getWidth() != before.bounds.width() || hardware.getHeight() != before.bounds.height()) {
            hardware.recycle();
            return state("window_unavailable");
        }
        var copy = new CompletableFuture<Bitmap>();
        CompletableFuture.runAsync(() -> {
            try {
                var bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false);
                if (!copy.complete(bitmap) && bitmap != null) bitmap.recycle();
            }
            catch (RuntimeException failure) { copy.complete(null); }
            finally { hardware.recycle(); }
        });
        HandsTree captured;
        try { captured = window(session); }
        catch (RuntimeException failure) {
            copy.thenAccept(bitmap -> { if (bitmap != null) bitmap.recycle(); });
            throw failure;
        }
        var image = awaitBitmap(copy);
        long captureEnd = SystemClock.elapsedRealtime();
        if (image == null) return state("window_unavailable");
        boolean handedOff = false;
        long ocrStart, ocrEnd;
        ScreenOcr.Reading reading;
        try {
            if (!session.live()) return state("blocked");
            if (captured == null || !before.snapshot.equals(captured.snapshot)) return state("screen_changed");
            var crop = Bitmap.createBitmap(image, box.left, box.top, box.width(), box.height());
            if (crop != image) image.recycle();
            handedOff = true;
            boolean document = mode.equals("photo") || mode.equals("document");
            ocrStart = SystemClock.elapsedRealtime();
            reading = ScreenOcr.readAndRecycleWindow(this, crop, document, document && !args.has("region"), mode.equals("photo"), rowsCache);
            ocrEnd = SystemClock.elapsedRealtime();
        } catch (java.util.concurrent.TimeoutException timeout) {
            return state("ocr_timeout");
        } catch (java.util.concurrent.ExecutionException failed) {
            return state("ocr_unavailable");
        } finally {
            if (!handedOff) image.recycle();
        }
        var after = window(session);
        if (!session.live()) return state("blocked");
        if (after == null || !before.snapshot.equals(after.snapshot)) return state("screen_changed");
        result.addProperty("source", "ocr");
        result.addProperty("confidence", reading.confidence());
        result.addProperty("engine", reading.engine());
        if (mode.equals("document") || mode.equals("photo")) {
            session.keepRows(windowId, rowsCache);
            result.addProperty("reusedLines", rowsCache.reusedLines());
        }
        var timing = new JsonObject();
        timing.addProperty("capture", captureEnd - captureStart);
        timing.addProperty("recognition", ocrEnd - ocrStart);
        timing.addProperty("windowChecksAndCrop", captureStart - started + ocrStart - captureEnd + SystemClock.elapsedRealtime() - ocrEnd);
        result.add("timingMs", timing);
        result.addProperty("needsVision", reading.needsVision());
        var area = reading.area();
        var region = new com.google.gson.JsonArray();
        for (int value : new int[]{box.left + area.left, box.top + area.top, area.width(), area.height()}) region.add(value);
        result.add("region", region);
        if (reading.preview() != null) result.addProperty("visionJpeg", reading.preview());
        var rows = new com.google.gson.JsonArray();
        var text = new StringBuilder();
        for (var line : reading.lines()) {
            text.append(line.text()).append('\n');
            var row = new JsonObject();
            row.addProperty("text", line.text());
            row.addProperty("x", box.left + line.centerX());
            row.addProperty("y", box.top + line.centerY());
            rows.add(row);
        }
        result.add("lines", rows);
        result.addProperty("text", text.toString());
        return result;
    }

    private HandsTree window(Session session) {
        if (!session.live()) return null;
        clearCache();
        var window = focusedApplication();
        if (window != null) {
            var root = window.getRoot();
            if (root == null || !session.target.contentEquals(root.getPackageName())) return null;
            Rect bounds = new Rect();
            window.getBoundsInScreen(bounds);
            return new HandsTree(root, bounds, session.target);
        }
        return null;
    }

    static long captureDelay(long last, long now) {
        return last == 0 ? 0 : Math.max(0, CAPTURE_INTERVAL_MS - (now - last));
    }

    private Bitmap captureForOcr(Session session, int windowId) throws Exception {
        long delay = captureDelay(lastCaptureMs, SystemClock.elapsedRealtime());
        if (delay > 0) Thread.sleep(delay);
        if (!session.live()) return null;
        var throttled = new AtomicBoolean();
        var bitmap = capture(windowId, throttled, true);
        if (!throttled.get()) return bitmap;
        Thread.sleep(CAPTURE_INTERVAL_MS);
        var retry = window(session);
        if (retry == null || retry.root.getWindowId() != windowId || !session.live()) return null;
        return capture(windowId, null, true);
    }

    private Bitmap capture(int windowId) throws Exception {
        return capture(windowId, null);
    }

    private Bitmap capture(int windowId, AtomicBoolean throttled) throws Exception {
        return capture(windowId, throttled, false);
    }

    private Bitmap capture(int windowId, AtomicBoolean throttled, boolean hardwareOnly) throws Exception {
        var future = new CompletableFuture<Bitmap>();
        lastCaptureMs = SystemClock.elapsedRealtime();
        takeScreenshotOfWindow(windowId, Runnable::run, new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult result) {
                try (var buffer = result.getHardwareBuffer()) {
                    Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                    if (hardware == null) { future.complete(null); return; }
                    if (hardwareOnly) {
                        if (!future.complete(hardware)) hardware.recycle();
                        return;
                    }
                    try {
                        var bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false);
                        if (!future.complete(bitmap) && bitmap != null) bitmap.recycle();
                    }
                    finally { hardware.recycle(); }
                } catch (RuntimeException failure) { future.complete(null); }
            }
            @Override public void onFailure(int error) {
                if (throttled != null && error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) throttled.set(true);
                future.complete(null);
            }
        });
        return awaitBitmap(future);
    }

    private static Bitmap awaitBitmap(CompletableFuture<Bitmap> future) throws Exception {
        try { return future.get(1200, TimeUnit.MILLISECONDS); }
        catch (InterruptedException | java.util.concurrent.TimeoutException failure) {
            if (!future.cancel(false)) future.thenAccept(bitmap -> { if (bitmap != null) bitmap.recycle(); });
            throw failure;
        }
    }

    static boolean verified(HandsTree before, HandsTree after, AccessibilityNodeInfo field, String text) {
        if (after == null || before.snapshot.window() != after.snapshot.window() || !before.bounds.equals(after.bounds)) return false;
        int index = after.nodes.indexOf(field);
        if (index < 0) return false;
        var item = after.snapshot.items().get(index);
        return item.edit() && item.focused() && item.text().equals(text);
    }

    private JsonObject typeAndVerify(Session session, HandsTree before, String text, boolean describe, boolean autofocus) throws Exception {
        session.frame = null;
        session.observation = null;
        if (!session.control || text.isEmpty() || text.length() > 512 || text.chars().anyMatch(Character::isISOControl)) return state("blocked");
        var field = before.root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        boolean acquired = field == null && autofocus;
        if (acquired) {
            int index = before.onlyInput();
            if (index < 0) return state("no_unique_input");
            var candidate = before.nodes.get(index);
            var original = before.snapshot.items().get(index);
            if (!unobscured(before, original.rect()) || !session.live()) return state("blocked");
            if (candidate.isFocusable()) {
                if (!candidate.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return state("focus_unavailable");
            } else if (!candidate.isClickable() || !"android.widget.EditText".contentEquals(candidate.getClassName())
                    || !click(session, before, index)) return state("focus_unavailable");
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800);
            do {
                var fresh = window(session);
                if (fresh == null || fresh.snapshot.window() != before.snapshot.window() || !fresh.bounds.equals(before.bounds)) return state("screen_changed");
                int current = fresh.onlyInput();
                if (current < 0 || !candidate.equals(fresh.nodes.get(current))) return state("screen_changed");
                var item = fresh.snapshot.items().get(current);
                if (!item.id().equals(original.id()) || !item.role().equals(original.role())
                        || !item.text().equals(original.text()) && !(candidate.isShowingHintText() && item.text().isEmpty())) return state("screen_changed");
                if (item.focused()) {
                    before = fresh;
                    field = fresh.nodes.get(current);
                    break;
                }
                if (System.nanoTime() >= deadline) return state("focus_unavailable");
                Thread.sleep(60);
            } while (true);
        }
        if (field == null || !field.isEnabled() || !field.isEditable() || !field.isVisibleToUser() || field.isPassword()
                || !session.target.contentEquals(field.getPackageName())) return state("blocked");
        Bundle extras = new Bundle();
        extras.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        Rect rect = new Rect();
        field.getBoundsInScreen(rect);
        if (!rect.intersect(before.bounds) || !unobscured(before, rect) || !session.live()) return state("blocked");
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, extras)) return state("unknown");
        Thread.sleep(160);
        var updated = window(session);
        if (!session.live() || !verified(before, updated, field, text)) return state("input_unverified");
        if (describe) session.learning.fill(before, updated, text);
        var result = describe ? describe(session, updated, "dispatched") : state("dispatched");
        if (!session.live()) return state("blocked");
        result.addProperty("verified", true);
        if (acquired) result.addProperty("autofocused", true);
        return result;
    }

    private boolean perform(Session session, HandsTree window, String capability, JSONObject args, boolean animatedSwipe) throws Exception {
        if (!session.live() || !session.control) return false;
        if (capability.equals("hands.back")) {
            var focused = getRootInActiveWindow();
            return focused != null && focused.getWindowId() == window.root.getWindowId()
                    && session.live() && performGlobalAction(GLOBAL_ACTION_BACK);
        }
        boolean swipe = capability.equals("hands.swipe");
        if (!swipe && !capability.equals("hands.tap")) return false;
        Rect bounds = window.bounds;
        int startX = args.getInt("x") + bounds.left, startY = args.getInt("y") + bounds.top;
        int endX = swipe ? args.getInt("end_x") + bounds.left : startX;
        int endY = swipe ? args.getInt("end_y") + bounds.top : startY;
        if (!bounds.contains(startX, startY) || !bounds.contains(endX, endY)) return false;
        Rect pathBounds = new Rect(Math.min(startX, endX), Math.min(startY, endY), Math.max(startX, endX) + 1, Math.max(startY, endY) + 1);
        if (animatedSwipe) {
            int margin = animationMargin(bounds.width());
            pathBounds.inset(-margin, -margin);
            if (!pathBounds.intersect(bounds)) return false;
        }
        if (!unobscured(window, pathBounds)) return false;
        var path = new Path();
        path.moveTo(startX, startY);
        if (swipe) path.lineTo(endX, endY);
        var gesture = new GestureDescription.Builder().setDisplayId(Display.DEFAULT_DISPLAY)
                .addStroke(new GestureDescription.StrokeDescription(path, 0, swipe ? 380 : 60)).build();
        var completed = new CompletableFuture<Boolean>();
        if (!session.live() || !dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gesture) { completed.complete(true); }
            @Override public void onCancelled(GestureDescription gesture) { completed.complete(false); }
        }, timer)) return false;
        if (!completed.get(1100, TimeUnit.MILLISECONDS)) throw new IllegalStateException();
        return true;
    }

    private boolean unobscured(HandsTree window, Rect pathBounds) {
        for (var other : getWindows()) {
            if (other.getId() == window.root.getWindowId()) {
                return other.isActive() && other.isFocused();
            }
            Rect overlay = new Rect();
            other.getBoundsInScreen(overlay);
            if (Rect.intersects(pathBounds, overlay)) return false;
        }
        return false;
    }
}
