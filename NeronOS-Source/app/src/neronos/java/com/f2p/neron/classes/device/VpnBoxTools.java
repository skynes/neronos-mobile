package com.f2p.neron.classes.device;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;

public final class VpnBoxTools {
    private static final int NOTICE = 49321;
    private record Action(String grant, String key, String url, boolean share, long expires, String id) {}
    private static volatile Action pending;

    static void clear() { pending = null; }

    private static JsonObject result(String status) {
        var response = new JsonObject();
        response.addProperty("status", status);
        return response;
    }

    private static boolean unlocked(Context app) {
        return !app.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    public static final class Open extends Activity {
        @Override protected void onCreate(android.os.Bundle saved) {
            super.onCreate(saved);
            var action = pending;
            try {
                if (action == null || !action.id().equals(getIntent().getAction()) || !unlocked(this)
                        || !action.grant().equals(RemoteAccess.fullGrant(this)) || SystemClock.elapsedRealtime() >= action.expires()
                        || !action.key().equals(VpnBoxSource.key(action.grant()))) return;
                pending = null;
                startActivity(action.share() ? Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, action.url()), "Поделиться доступом VPNBOX")
                        : new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(action.url())).addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (android.content.ActivityNotFoundException missing) {
                android.widget.Toast.makeText(this, "Нет приложения для открытия ссылки", android.widget.Toast.LENGTH_LONG).show();
            } finally { finish(); }
        }
    }

    static boolean https(String value) {
        try {
            var uri = java.net.URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null && value.length() <= 4096;
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private static JsonObject offer(Context app, String grant, String key, String url, boolean share) {
        if (!https(url)) return result("invalid_input");
        var manager = app.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return result("permission_denied");
        manager.createNotificationChannel(new NotificationChannel("vpnbox", "VPNBOX", NotificationManager.IMPORTANCE_DEFAULT));
        var id = java.util.UUID.randomUUID().toString();
        pending = new Action(grant, key, url, share, SystemClock.elapsedRealtime() + 300000, id);
        var tap = PendingIntent.getActivity(app, NOTICE, new Intent(app, Open.class).setAction(id), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        manager.notify(NOTICE, new Notification.Builder(app, "vpnbox").setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("VPNBOX").setContentText(share ? "Выберите получателя доступа" : "Открыть страницу оплаты: " + java.net.URI.create(url).getHost())
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(tap).setTimeoutAfter(300000).build());
        return result("pending_confirmation");
    }

    private static JsonObject request(HttpsURLConnection connection, String key, JsonObject body) throws IOException {
        try {
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-vpnbox-user-key", key);
            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var stream = connection.getOutputStream()) { stream.write(bytes); }
            }
            if (connection.getResponseCode() / 100 != 2) throw new IOException();
            try (var stream = connection.getInputStream()) {
                byte[] bytes = stream.readNBytes(1048577);
                if (bytes.length > 1048576) throw new IOException();
                return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        } finally { connection.disconnect(); }
    }

    private static JsonObject fields(JsonObject input, String... names) {
        var output = new JsonObject();
        for (String name : names) {
            var value = input.get(name);
            if (value != null && value.isJsonPrimitive() && value.getAsString().length() <= 256
                    && !value.getAsString().contains("://")) output.add(name, value);
        }
        return output;
    }

    static JsonObject summary(String action, JsonObject data) {
        var response = result("done");
        if (action.equals("get_profile")) response.add("profile", fields(data, "account_id", "registered_at", "language", "source"));
        if (action.equals("get_access") || action.equals("get_profile")) {
            response.add("access", fields(action.equals("get_access") ? data : data.getAsJsonObject("access"),
                    "active", "until", "remaining_seconds", "plan_id", "payment_status", "type"));
        } else {
            boolean plans = action.equals("list_plans");
            var items = new JsonArray();
            for (var item : data.getAsJsonArray(plans ? "items" : "servers")) {
                if (items.size() == 50) break;
                items.add(plans ? fields(item.getAsJsonObject(), "id", "name", "price", "currency", "period_days", "lifetime", "sale_percent")
                        : fields(item.getAsJsonObject(), "id", "_id", "server_id", "country_code", "country", "protocol", "type", "locked"));
            }
            response.add("items", items);
            if (!plans && data.has("pagination") && data.get("pagination").isJsonObject())
                response.add("pagination", fields(data.getAsJsonObject("pagination"), "has_more", "next_cursor", "total"));
        }
        return response;
    }

    private static String token(JsonObject args, String field, String pattern) {
        var value = args.get(field).getAsString();
        if (!value.matches(pattern)) throw new IllegalArgumentException();
        return value;
    }

    public static JsonObject call(Context app, String name, JsonObject args, BooleanSupplier active) {
        String grant = RemoteAccess.fullGrant(app);
        BooleanSupplier allowed = () -> grant != null && active.getAsBoolean() && unlocked(app) && grant.equals(RemoteAccess.fullGrant(app));
        if (!allowed.getAsBoolean() || !name.startsWith("nos_vpnbox_")) return result("blocked");
        String action = name.substring("nos_vpnbox_".length());
        if (action.equals("order_personal_server")) {
            var order = result("done");
            order.addProperty("url", "https://t.me/vpnbox_robot?start=server");
            return order;
        }
        var state = VpnBoxSource.ensure(app, grant, allowed, action.equals("register"));
        if (!state.status().equals("done") || action.equals("register")) return result(state.status());
        String key = VpnBoxSource.key(grant);
        if (key == null || !allowed.getAsBoolean()) return result("blocked");
        try {
            JsonObject body = new JsonObject();
            JsonObject data;
            switch (action) {
                case "get_profile", "get_access", "list_plans" -> data = request(VpnBoxSource.open("api/v1/mcp/" + action.substring(action.indexOf('_') + 1)), key, null);
                case "create_payment" -> {
                    body.addProperty("plan_id", token(args, "plan_id", "[A-Za-z0-9_.-]{1,80}"));
                    body.addProperty("idempotency_key", token(args, "idempotency_key", "[A-Za-z0-9_-]{1,160}"));
                    data = request(VpnBoxSource.open("api/v1/mcp/checkout"), key, body);
                }
                case "report_server", "add_server" -> {
                    boolean add = action.equals("add_server");
                    if (add) {
                        body.addProperty("key", key);
                        body.addProperty("device_id", "mcp");
                        body.addProperty("type", "link");
                        body.addProperty("link", token(args, "link", "[a-zA-Z0-9+.-]{1,32}://[^\\s]{1,8157}"));
                    } else {
                        body.addProperty("server_id", token(args, "server_id", "[a-zA-Z0-9_-]{1,128}"));
                        int time = args.get("time_ms").getAsBigDecimal().intValueExact();
                        if (time < -1 || time > 9999) return result("invalid_input");
                        body.addProperty("time", time);
                    }
                    var connection = VpnBoxSource.open(key + (add ? "/add" : ""), true);
                    connection.setRequestProperty("x-vpnbox-mcp-action", action);
                    if (add) connection.setRequestProperty("app_agent", "vpnbox-client-mcp/0.1.0");
                    data = request(connection, key, body);
                }
                case "find_servers", "get_config", "share_access" -> {
                    boolean share = action.equals("share_access");
                    var connection = VpnBoxSource.open(key + ".json");
                    connection.setRequestProperty("x-vpnbox-mcp-action", action);
                    connection.setRequestProperty("x-vpnbox-mcp-limit", share ? "300" : "50");
                    connection.setRequestProperty("x-vpnbox-mcp-include-locked", String.valueOf(share || args.get("include_locked").getAsBoolean()));
                    if (!share) {
                        for (String field : Set.of("countries", "protocols", "tags", "cursor")) {
                            String value = token(args, field, "[a-zA-Z0-9_.,-]{0,256}");
                            if (!value.isEmpty()) connection.setRequestProperty("x-vpnbox-mcp-" + field, value);
                        }
                        String search = args.get("search").getAsString().strip();
                        if (search.length() > 160) return result("invalid_input");
                        if (!search.isEmpty()) {
                            if (!request(VpnBoxSource.open("api/v1/mcp/access"), key, null).get("active").getAsBoolean()) return result("premium_required");
                            if (!allowed.getAsBoolean() || !key.equals(VpnBoxSource.key(grant))) return result("blocked");
                            connection.setRequestProperty("x-vpnbox-mcp-search", android.net.Uri.encode(search));
                        }
                    }
                    data = request(connection, key, null);
                }
                default -> { return result("blocked"); }
            }
            if (!allowed.getAsBoolean() || !key.equals(VpnBoxSource.key(grant))) return result("blocked");
            if (action.equals("share_access")) {
                var matcher = java.util.regex.Pattern.compile("https://\\S+").matcher(data.get("share").getAsString());
                String url = "";
                while (matcher.find()) url = matcher.group();
                return offer(app, grant, key, url, true);
            }
            if (action.equals("create_payment")) return offer(app, grant, key, data.get("payment_url").getAsString(), false);
            if (action.equals("add_server") || action.equals("report_server")) return result("submitted");
            return summary(action, data);
        } catch (IOException | RuntimeException failure) { return result("source_unavailable"); }
    }
}
