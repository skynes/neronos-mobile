package com.f2p.neron.classes.device;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.BooleanSupplier;

final class TvPairing {
    private record Candidate(String scope, String grant, TvRemote.Found found, long expires) {}
    private static final Map<String, Candidate> choices = new HashMap<>();
    private static TvPairing pending;
    final String id = UUID.randomUUID().toString();
    final TvRemote.Found target;
    private final String scope, grant;
    private final BooleanSupplier active;
    private final long expires = SystemClock.elapsedRealtime() + 120000;
    private volatile String state = "pending_user_action";
    private String tvId;

    private TvPairing(Candidate item, BooleanSupplier active) {
        target = item.found;
        scope = item.scope;
        grant = item.grant;
        this.active = active;
    }

    boolean valid() {
        return (state.equals("pending_user_action") || state.equals("pairing")) && expires > SystemClock.elapsedRealtime() && active.getAsBoolean();
    }

    static synchronized TvPairing take(String token) {
        if (pending == null || !pending.id.equals(token) || !pending.state.equals("pending_user_action") || !pending.valid()) return null;
        pending.state = "pairing";
        return pending;
    }

    synchronized boolean finish(String result, String device) {
        if (!valid()) return false;
        tvId = device;
        state = result;
        return true;
    }

    private static JsonObject status(String value) {
        var result = new JsonObject();
        result.addProperty("status", value);
        return result;
    }

    static JsonObject call(Context app, String scope, String tool, JsonObject args, BooleanSupplier session) {
        String grant = RemoteAccess.fullGrant(app);
        BooleanSupplier active = () -> grant != null && grant.equals(RemoteAccess.fullGrant(app)) && session.getAsBoolean();
        if (!active.getAsBoolean()) return status("blocked");
        if (tool.equals("nos_tv_discover") && args.size() == 0) {
            List<TvRemote.Found> devices;
            try { devices = new TvRemote(app).discover(); }
            catch (Exception unavailable) { return status("unavailable"); }
            if (!active.getAsBoolean()) return status("blocked");
            var result = status("reported");
            var list = new JsonArray();
            synchronized (TvPairing.class) {
                long now = SystemClock.elapsedRealtime();
                choices.values().removeIf(item -> item.scope.equals(scope) || item.expires <= now);
                for (var target : devices) {
                    if (choices.size() >= 64) break;
                    String token = UUID.randomUUID().toString();
                    choices.put(token, new Candidate(scope, grant, target, now + 120000));
                    var item = new JsonObject();
                    item.addProperty("candidate_id", token);
                    item.addProperty("name", target.name());
                    item.addProperty("platform", target.protocol());
                    list.add(item);
                }
            }
            result.add("devices", list);
            return result;
        }
        if (tool.equals("nos_tv_reconnect")) {
            if (args.size() != 2 || !args.has("candidate_id") || !args.has("tv_id")) return status("blocked");
            for (var entry : args.entrySet()) if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) return status("blocked");
            Candidate choice;
            synchronized (TvPairing.class) { choice = choices.get(args.get("candidate_id").getAsString()); }
            if (choice == null || !choice.scope.equals(scope) || !choice.grant.equals(grant)
                    || choice.expires <= SystemClock.elapsedRealtime()) return status("rediscover");
            return status(new TvRemote(app).reconnect(args.get("tv_id").getAsString(), choice.found, active));
        }
        var field = args.get(tool.equals("nos_tv_pair") ? "candidate_id" : "request_id");
        if (args.size() != 1 || field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) return status("blocked");
        String token = field.getAsString();
        synchronized (TvPairing.class) {
            if (tool.equals("nos_tv_pair")) {
                var choice = choices.get(token);
                if (choice == null || !choice.scope.equals(scope) || !choice.grant.equals(grant)
                        || choice.expires <= SystemClock.elapsedRealtime()) return status("rediscover");
                if (pending != null && pending.valid()) return status("busy");
                if (!OsWorkerService.visible(app)) return status("notifications_disabled");
                var request = new TvPairing(choice, active);
                var intent = new Intent(app, TvActivity.class).setAction(request.id);
                var tap = PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                var note = new Notification.Builder(app, OsWorkerService.CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Нерон · подключить телевизор?").setContentText("Проверьте телевизор и разрешите управление")
                        .setContentIntent(tap).setAutoCancel(true).setVisibility(Notification.VISIBILITY_SECRET).setTimeoutAfter(120000).build();
                pending = request;
                choices.remove(token);
                app.getSystemService(NotificationManager.class).notify("tv_pair", 1, note);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    synchronized (TvPairing.class) { if (pending == request) pending = null; }
                }, 180000);
                var result = status(request.state);
                result.addProperty("request_id", request.id);
                return result;
            }
            if (pending == null || !pending.scope.equals(scope) || !pending.grant.equals(grant) || !pending.id.equals(token)) return status("not_found");
            synchronized (pending) {
                if (tool.equals("nos_tv_pair_cancel") && pending.finish("cancelled", null))
                    app.getSystemService(NotificationManager.class).cancel("tv_pair", 1);
                if ((pending.state.equals("pending_user_action") || pending.state.equals("pairing")) && !pending.valid()) return status("expired");
                var result = status(pending.state);
                if (pending.tvId != null) result.addProperty("tv_id", pending.tvId);
                return result;
            }
        }
    }
}
