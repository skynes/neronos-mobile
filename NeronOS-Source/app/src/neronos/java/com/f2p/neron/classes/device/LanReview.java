package com.f2p.neron.classes.device;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import com.f2p.neron.R;
import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.skynes.neronos.WorkerApprovalActivity;

final class LanReview {
    private static final int NOTICE = 47022;
    private static LanReview current;
    private final String id = UUID.randomUUID().toString();
    private final String scope, step;
    private final long expires = SystemClock.elapsedRealtime() + 60000;
    private BooleanSupplier active;
    private String status = "pending_confirmation";

    private LanReview(String scope, String step, BooleanSupplier active) {
        this.scope = scope;
        this.step = step;
        this.active = active;
    }

    private boolean pending() {
        if (active != null && (SystemClock.elapsedRealtime() >= expires || !active.getAsBoolean())) finish("expired");
        return active != null;
    }

    private void finish(String phase) {
        active = null;
        status = phase;
    }

    private static JsonObject result(String status) {
        var result = new JsonObject();
        result.addProperty("status", status);
        return result;
    }

    static synchronized JsonObject offer(Context app, String scope, String step, BooleanSupplier active) {
        if (!active.getAsBoolean()) return result("blocked");
        if (current != null && current.pending()) return result("busy");
        var request = new LanReview(scope, step, active);
        var intent = new Intent(app, WorkerApprovalActivity.class).setAction("lan:" + request.id);
        var tap = PendingIntent.getActivity(app, NOTICE, intent, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        var notice = new Notification.Builder(app, "neronos.lan").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(app.getString(R.string.lan_title)).setVisibility(Notification.VISIBILITY_SECRET)
                .setContentText(app.getString(R.string.os_worker_review, app.getString(WorkerApprovalActivity.label(step))))
                .setContentIntent(tap).setTimeoutAfter(60000).build();
        app.getSystemService(NotificationManager.class).notify(NOTICE, notice);
        current = request;
        var result = result(request.status);
        result.addProperty("request_id", request.id);
        return result;
    }

    static boolean matches(String action) { return action != null && action.startsWith("lan:"); }

    static synchronized String review(String action) {
        return current != null && ("lan:" + current.id).equals(action) && current.pending() ? current.step : null;
    }

    static synchronized void decline(Context app, String action) {
        if (review(action) == null) return;
        current.finish("denied");
        app.getSystemService(NotificationManager.class).cancel(NOTICE);
    }

    static synchronized OsWorkerService.Completion claim(Context app, String action) {
        if (review(action) == null) return null;
        var request = current;
        request.finish("submitted");
        app.getSystemService(NotificationManager.class).cancel(NOTICE);
        return phase -> {
            synchronized (LanReview.class) {
                if (request.status.equals("submitted")) request.finish(phase);
            }
        };
    }

    static synchronized JsonObject query(Context app, String scope, String id, boolean cancel) {
        if (current == null || !current.scope.equals(scope) || !current.id.equals(id)) return result("unknown");
        if (current.pending() && cancel) {
            current.finish("cancelled");
            app.getSystemService(NotificationManager.class).cancel(NOTICE);
        }
        return result(current.status);
    }
}
