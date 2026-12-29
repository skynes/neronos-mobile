package com.f2p.neron.classes.device;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import com.google.gson.JsonObject;
import net.skynes.neronos.bridge.SimPolicy;
import net.skynes.neronos.bridge.SimProvision;
import net.skynes.neronos.SystemLink;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class SimRequest {
    static final String PENDING = "pending_user_action";
    static final String RUNNING = "submitted";
    static final long TIMEOUT = 120000;
    private static SimRequest current;
    final String id = UUID.randomUUID().toString();
    final long created = SystemClock.elapsedRealtime();
    final String scope, name, title;
    final JsonObject args, profile;
    final BooleanSupplier authorized;
    volatile String state = PENDING;

    private SimRequest(String scope, String name, JsonObject args, JsonObject profile, String title, BooleanSupplier authorized) {
        this.scope = scope;
        this.name = name;
        this.args = args.deepCopy();
        this.profile = profile;
        this.title = title;
        this.authorized = authorized;
    }

    static JsonObject target(JsonObject args, JsonObject snapshot) {
        var value = args.get("subscription_id");
        if (args.size() != 1 || value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[1-9][0-9]{0,9}") || value.getAsLong() >= Integer.MAX_VALUE) return null;
        JsonObject found = null;
        for (var entry : snapshot.getAsJsonArray("profiles")) {
            if (!value.equals(entry.getAsJsonObject().get("subscription_id"))) continue;
            if (found != null) return null;
            found = entry.getAsJsonObject();
        }
        return found;
    }

    static SimRequest prepare(String scope, String name, JsonObject args, JsonObject snapshot, BooleanSupplier authorized) {
        if (!name.equals("nos_sim_data_request") && !snapshot.get("euicc_enabled").getAsBoolean()) return null;
        if (name.equals(SimPolicy.INSTALL)) {
            if (args.size() != 0 || !snapshot.has("system_esim_write")) return null;
            return new SimRequest(scope, name, args, null, "Скачать и включить новую eSIM", authorized);
        }
        if (name.equals("nos_esim_setup_request") || name.equals("nos_esim_download_request")) {
            if (args.size() != 0) return null;
            return new SimRequest(scope, name, args, null, name.equals("nos_esim_setup_request")
                    ? "Добавить eSIM в настройках" : "Скачать eSIM без включения", authorized);
        }
        var selector = args.deepCopy();
        if (name.equals("nos_esim_rename_request")) {
            var label = selector.remove("nickname");
            if (label == null || !label.isJsonPrimitive() || !label.getAsJsonPrimitive().isString()
                    || !SimPolicy.validNickname(label.getAsString())) return null;
        }
        var profile = target(selector, snapshot);
        if (profile == null) return null;
        boolean esim = profile.get("esim").getAsBoolean();
        boolean active = profile.get("active").getAsBoolean();
        if (!esim && !name.equals("nos_sim_data_request")) return null;
        String action = switch (name) {
            case "nos_sim_data_request" -> active ? "Выбрать для интернета" : "Включить и выбрать для интернета";
            case "nos_esim_enable_request" -> active ? null : "Включить";
            case "nos_esim_disable_request" -> active ? "Отключить без удаления" : null;
            case "nos_esim_delete_request" -> active ? null : "Удалить без возможности отмены";
            case "nos_esim_rename_request" -> "Переименовать в «" + args.get("nickname").getAsString() + "»";
            default -> null;
        };
        if (action == null) return null;
        String title = action + ": " + (esim ? "eSIM " : "SIM ") + profile.get("subscription_id").getAsInt()
                + (profile.has("carrier") ? " · " + profile.get("carrier").getAsString() : "");
        return new SimRequest(scope, name, args, profile, title, authorized);
    }

    static SubscriptionInfo managed(Context app, int identifier) {
        try {
            var available = app.getSystemService(SubscriptionManager.class).getAccessibleSubscriptionInfoList();
            if (available != null) for (var info : available) {
                if (info.isEmbedded() && info.getSubscriptionId() == identifier && info.getCardId() >= 0) return info;
            }
        } catch (RuntimeException unavailable) { return null; }
        return null;
    }

    boolean useSystem(JsonObject snapshot) {
        if (name.equals(SimPolicy.INSTALL)) return snapshot.has("system_esim_write");
        if (profile == null) return false;
        if (SimPolicy.edit(name) && (!snapshot.has("system_esim_edit")
                || !snapshot.get("system_esim_edit").getAsBoolean())) return false;
        if (name.equals(SimPolicy.DELETE) && (!snapshot.has("system_esim_delete")
                || !snapshot.get("system_esim_delete").getAsBoolean())) return false;
        return SimPolicy.allowed(name, profile.get("subscription_id").getAsInt(), profile.get("esim").getAsBoolean(),
                profile.get("active").getAsBoolean(), snapshot.has("system_esim_write") && snapshot.get("system_esim_write").getAsBoolean(),
                snapshot.has("system_data_switch") && snapshot.get("system_data_switch").getAsBoolean());
    }

    static JsonObject describe(Context app, JsonObject snapshot) {
        for (var entry : snapshot.getAsJsonArray("profiles")) {
            var profile = entry.getAsJsonObject();
            if (profile.get("esim").getAsBoolean()) profile.addProperty("carrier_manageable",
                    managed(app, profile.get("subscription_id").getAsInt()) != null);
        }
        var network = app.getSystemService(ConnectivityManager.class);
        var caps = network.getNetworkCapabilities(network.getActiveNetwork());
        if (caps != null) {
            snapshot.addProperty("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            snapshot.addProperty("transport", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "vpn"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular" : "other");
        }
        return snapshot;
    }

    private static JsonObject result(String status) {
        var value = new JsonObject();
        value.addProperty("status", status);
        return value;
    }

    static final java.util.Set<String> JOBS = java.util.Set.of("nos_esim_provision", "nos_esim_job_status",
            "nos_sim_roaming", "nos_sim_limit", "nos_sim_warning", "nos_sim_usage", "nos_esim_prepare_provision",
            "nos_esim_prepare_change", "nos_esim_disable", "nos_esim_delete");

    private static boolean positive(JsonObject args, String key) {
        var field = args.get(key);
        return field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isNumber()
                && field.getAsString().matches("[1-9][0-9]{0,15}") && field.getAsLong() <= 9007199254740991L;
    }

    static boolean validProvision(String scope, String name, JsonObject args) {
        if (!JOBS.contains(name) || !scope.matches("[a-f0-9]{64}")) return false;
        if (args.has("subscription_id")) {
            var target = args.get("subscription_id");
            if (!target.isJsonPrimitive() || !target.getAsJsonPrimitive().isNumber() || !target.getAsString().matches("[1-9][0-9]{0,9}")
                    || target.getAsLong() >= Integer.MAX_VALUE) return false;
            if (name.equals("nos_sim_usage")) return args.size() == 3 && positive(args, "start_ms") && positive(args, "end_ms")
                    && args.get("start_ms").getAsLong() < args.get("end_ms").getAsLong();
            if (args.size() != 2) return false;
            if (name.equals("nos_sim_roaming")) return args.has("enabled") && args.get("enabled").isJsonPrimitive()
                    && args.getAsJsonPrimitive("enabled").isBoolean();
            if (name.equals("nos_sim_limit") || name.equals("nos_sim_warning")) return positive(args, "bytes")
                    || args.has("bytes") && args.get("bytes").toString().equals("-1");
            boolean prepare = name.equals("nos_esim_prepare_change");
            var field = args.get(prepare ? "action" : "request_id");
            if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) return false;
            return prepare ? java.util.Set.of("disable", "delete").contains(field.getAsString())
                    : (name.equals("nos_esim_disable") || name.equals("nos_esim_delete")) && SimProvision.validRequest(scope, field.getAsString());
        }
        boolean prepare = name.equals("nos_esim_prepare_provision");
        if (!prepare && !name.equals("nos_esim_job_status") && !name.equals("nos_esim_provision")) return false;
        if (!args.keySet().equals(prepare ? java.util.Set.of("nickname", "roaming") : java.util.Set.of("request_id"))) return false;
        for (String key : args.keySet()) {
            var field = args.get(key);
            if (!field.isJsonPrimitive() || !(key.equals("roaming") ? field.getAsJsonPrimitive().isBoolean()
                    : field.getAsJsonPrimitive().isString())) return false;
        }
        return prepare ? SimPolicy.validNickname(args.get("nickname").getAsString())
                : SimProvision.validRequest(scope, args.get("request_id").getAsString());
    }

    static synchronized JsonObject provision(Context app, String scope, String name, JsonObject args, BooleanSupplier active) {
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null || !active.getAsBoolean() || !validProvision(scope, name, args)) return result("blocked");
        String id = args.has("request_id") ? args.get("request_id").getAsString() : null;
        try {
            scope = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((scope + ":" + grant).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException unavailable) { return result("blocked"); }
        String raw;
        if (name.equals("nos_esim_job_status")) raw = SystemLink.INSTANCE.esimProgress(scope, id);
        else {
            if (current != null) {
                current.expire();
                if (RUNNING.equals(current.state) || PENDING.equals(current.state)) return result("busy");
            }
            BooleanSupplier allowed = () -> grant.equals(RemoteAccess.fullGrant(app)) && active.getAsBoolean();
            if (name.startsWith("nos_sim_")) {
                long value = args.has("enabled") ? (args.get("enabled").getAsBoolean() ? 1 : 0)
                        : args.get(args.has("bytes") ? "bytes" : "start_ms").getAsLong();
                raw = SystemLink.INSTANCE.simTraffic(args.get("subscription_id").getAsInt(), name.substring(8), value,
                        args.has("end_ms") ? args.get("end_ms").getAsLong() : 0, allowed);
            } else if (name.equals("nos_esim_prepare_provision")) {
                String snapshot = SystemLink.INSTANCE.readSimStatus();
                if (snapshot == null || !allowed.getAsBoolean() || !"ready".equals(com.google.gson.JsonParser.parseString(snapshot)
                        .getAsJsonObject().get("system_esim_provision").getAsString())) return result("not_ready");
                return EsimInput.prepare(scope, grant, args.get("nickname").getAsString(), args.get("roaming").getAsBoolean());
            } else if (name.equals("nos_esim_provision")) {
                var input = EsimInput.consume(scope, grant, id);
                if (input == null) return result("secret_unavailable");
                raw = SystemLink.INSTANCE.provisionEsim(scope, id, input.code, input.nickname, input.roaming, allowed);
            } else {
                String action = id == null ? args.get("action").getAsString() : name.substring("nos_esim_".length());
                raw = SystemLink.INSTANCE.changeEsim(scope, id, action, args.get("subscription_id").getAsInt(), allowed);
            }
        }
        if (!grant.equals(RemoteAccess.fullGrant(app)) || !active.getAsBoolean()) return result("blocked");
        var response = raw == null ? result("unknown") : com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
        if (id != null) response.addProperty("request_id", id);
        return response;
    }

    private void expire() {
        long elapsed = SystemClock.elapsedRealtime() - created;
        if (PENDING.equals(state) && elapsed >= TIMEOUT) state = "expired";
        if (RUNNING.equals(state) && elapsed >= 600000) state = "unknown";
    }

    static synchronized JsonObject post(Context app, String scope, String name, JsonObject args, JsonObject snapshot, BooleanSupplier authorized) {
        var request = prepare(scope, name, args, snapshot, authorized);
        if (request == null || !authorized.getAsBoolean()) return result("blocked");
        if (current != null) {
            current.expire();
            if (RUNNING.equals(current.state) || PENDING.equals(current.state)) return result("busy");
        }
        var intent = new Intent(app, SimApprovalActivity.class).setAction(request.id);
        var tap = PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        var notice = new Notification.Builder(app, OsWorkerService.CHANNEL).setContentTitle(request.title)
                .setContentText("Откройте для проверки. Связь может прерваться.")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentIntent(tap)
                .setVisibility(Notification.VISIBILITY_SECRET).setTimeoutAfter(TIMEOUT).setAutoCancel(true).build();
        app.getSystemService(NotificationManager.class).notify("sim", 1, notice);
        current = request;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            synchronized (SimRequest.class) {
                if (current == request) current = null;
            }
        }, 600000);
        var response = result(PENDING);
        response.addProperty("request_id", request.id);
        if (name.equals("nos_sim_data_request")) response.addProperty("requires_activation", !request.profile.get("active").getAsBoolean());
        return response;
    }

    static synchronized JsonObject query(Context app, String scope, JsonObject args, boolean cancel) {
        var key = args.get("request_id");
        if (current == null || !current.scope.equals(scope) || key == null || !key.isJsonPrimitive()
                || !key.getAsJsonPrimitive().isString() || !current.id.equals(key.getAsString())) return result("unknown");
        current.expire();
        if (cancel && PENDING.equals(current.state)) {
            current.state = "cancelled";
            app.getSystemService(NotificationManager.class).cancel("sim", 1);
        }
        return result(current.state);
    }

    static synchronized SimRequest pending(String id) {
        if (current == null || !current.id.equals(id)) return null;
        current.expire();
        return PENDING.equals(current.state) ? current : null;
    }

    boolean transition(String from, String to) {
        synchronized (SimRequest.class) {
            expire();
            if (current != this || !state.equals(from)) return false;
            state = to;
            return true;
        }
    }
}
