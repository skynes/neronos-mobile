package com.f2p.neron.classes.device;

import android.app.BroadcastOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.f2p.neron.R;
import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import static com.f2p.neron.classes.device.HandsScenario.status;

final class RecipeDisplay {
    private static final String ACTION = "net.skynes.neronos.RECIPE_DISPLAY_V2";
    private static final String CHANNEL = "neron_recipe_display";
    private static final int NOTICE = 64202;
    private static final int OPEN = IBinder.FIRST_CALL_TRANSACTION, WINDOW = OPEN + 1, CLOSE = OPEN + 2;
    private static final int PROBE = OPEN + 3, PARK = OPEN + 4, TAKE = OPEN + 5;
    private final HandsService service;
    private final String target;
    private final BooleanSupplier valid;
    private final RecipeHandoff.Request handoff;
    private final long deadline = SystemClock.elapsedRealtime() + 11000;
    private volatile boolean stopped;
    private IBinder lease;
    private int display;
    private String reason;

    RecipeDisplay(HandsService service, String target, BooleanSupplier valid) {
        this(service, target, valid, null);
    }

    RecipeDisplay(HandsService service, String target, BooleanSupplier valid, RecipeHandoff.Request handoff) {
        this.handoff = handoff;
        this.service = service;
        this.target = target;
        this.valid = valid;
    }

    private static IBinder connect(Context context) throws Exception {
        var result = new CompletableFuture<IBinder>();
        var extras = new Bundle();
        extras.putBinder("owner", new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                return code == OPEN && getCallingUid() == Process.SYSTEM_UID && result.complete(data.readStrongBinder());
            }
        });
        context.sendBroadcast(new Intent(ACTION).setPackage("android").putExtras(extras)
                        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY | Intent.FLAG_RECEIVER_FOREGROUND),
                null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        return result.get(1200, TimeUnit.MILLISECONDS);
    }

    static int offer(Context context, String target) {
        try {
            var entry = RecipeCompatibility.entry(context, target);
            return entry.eligible() && connect(context) != null ? entry.uid() : -1;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return -1; }
        catch (Exception unavailable) { return -1; }
    }

    static String probe(Context context, String target, RecipeCompatibility.Entry entry) {
        try {
            var broker = connect(context);
            if (broker == null) return "broker_unavailable";
            int result = transact(broker, PROBE, target, entry.uid(), entry.revision());
            return result == 1 ? "candidate" : failure(result);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return "closed"; }
        catch (Exception unavailable) { return "broker_unavailable"; }
    }

    static String failure(int result) {
        return switch (result) {
            case -2 -> "existing_task";
            case -3 -> "protected_window";
            case -4 -> "task_changed";
            case -5 -> "obscured";
            case -6 -> "busy";
            default -> "isolation_unavailable";
        };
    }

    void stop() { stopped = true; }

    private boolean live() {
        return !stopped && SystemClock.elapsedRealtime() < deadline && valid.getAsBoolean();
    }

    private int call(int code, int uid, String revision) {
        return transact(lease, code, target, uid, revision);
    }

    private static int transact(IBinder lease, int code, String target, int uid, String revision) {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            if (code == OPEN || code == PROBE) {
                data.writeString(target);
                data.writeInt(uid);
                data.writeString(revision);
            } else if (code == PARK) data.writeInt(uid);
            if (lease.transact(code, data, reply, 0) && reply.dataAvail() == 4) return reply.readInt();
        } catch (RemoteException | RuntimeException unavailable) { return -1; }
        finally { data.recycle(); reply.recycle(); }
        return -1;
    }

    private int window() {
        if (display <= 0 || !live()) return -1;
        int encoded = call(WINDOW, 0, null);
        if (encoded < 0) { reason = failure(encoded); stop(); }
        return encoded <= 0 ? -1 : encoded - 1;
    }

    static boolean matches(AccessibilityWindowInfo window, int display, int id) {
        return display > 0 && id >= 0 && window != null && window.getDisplayId() == display && window.getId() == id
                && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && window.isFocused();
    }

    private HandsTree read() {
        int id = window();
        if (id < 0) return null;
        service.clearCache();
        var windows = service.getWindowsOnAllDisplays().get(display);
        if (windows == null || windows.size() != 1 || !matches(windows.get(0), display, id)) return null;
        var root = windows.get(0).getRoot();
        if (root == null || root.getWindowId() != id || !target.contentEquals(root.getPackageName())) return null;
        var bounds = new Rect();
        windows.get(0).getBoundsInScreen(bounds);
        var tree = new HandsTree(root, bounds, target);
        return window() == id ? tree : null;
    }

    private boolean click(HandsTree tree, int index, boolean fill) {
        var node = tree.nodes.get(index);
        int id = tree.snapshot.window();
        return !fill && id >= 0 && node.getWindowId() == id && target.contentEquals(node.getPackageName())
                && window() == id && live() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    JsonObject play(int uid, String revision, HandsScenario.Plan plan, JSONArray screens) throws Exception {
        IBinder broker;
        try { broker = connect(service); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return status("closed"); }
        catch (Exception unavailable) { return status("isolation_unavailable"); }
        return play(broker, uid, revision, plan, screens);
    }

    JsonObject play(IBinder broker, int uid, String revision, HandsScenario.Plan plan, JSONArray screens) throws Exception {
        if (broker == null || lease != null || !live()) return status("blocked");
        lease = broker;
        var manager = service.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Neron Recipes", NotificationManager.IMPORTANCE_LOW));
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE)
            return status("notification_required");
        String action = ACTION + ".STOP." + UUID.randomUUID();
        var receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { stop(); }
        };
        var cancel = PendingIntent.getBroadcast(service, NOTICE, new Intent(action).setPackage(service.getPackageName()),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        service.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        boolean parked = false;
        try {
            manager.notify(NOTICE, new Notification.Builder(service, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(service.getString(R.string.hands_recipe_running)).setOngoing(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setTimeoutAfter(12000)
                    .addAction(new Notification.Action.Builder(null, service.getString(R.string.hands_recipe_stop), cancel).build()).build());
            if (!live()) return status("blocked");
            display = call(OPEN, uid, revision);
            if (display <= 0) return status(failure(display));
            long startUntil = SystemClock.elapsedRealtime() + 3500;
            while (live() && SystemClock.elapsedRealtime() < startUntil) {
                var initial = read();
                if (initial != null && HandsRecipe.matches(initial, screens, 0)) {
                    var result = HandsRecipe.replay(plan, screens, initial, this::read, this::click);
                    if (handoff != null && result.get("status").getAsString().equals("completed")) {
                        var end = read();
                        if (end != null && handoff.screen().equals(HandsRecipe.fingerprint(end))
                                && live() && call(PARK, end.snapshot.window(), null) == 1 && live()) {
                            parked = RecipeHandoff.offer(service, CHANNEL, handoff,
                                    () -> !stopped && call(TAKE, 0, null) == 1, () -> call(CLOSE, 0, null));
                        }
                        result.addProperty("status", parked ? "owner_required" : "handoff_unavailable");
                    }
                    if (reason != null && !result.get("status").getAsString().equals("unknown")) result.addProperty("status", reason);
                    return result;
                }
                Thread.sleep(100);
            }
            return status(reason != null ? reason : live() ? "screen_changed" : "closed");
        } finally {
            if (!parked) call(CLOSE, 0, null);
            service.unregisterReceiver(receiver);
            cancel.cancel();
            manager.cancel(NOTICE);
        }
    }
}
