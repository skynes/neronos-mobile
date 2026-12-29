package com.f2p.neron.classes.device;

import android.content.Context;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.function.BooleanSupplier;
import net.skynes.neronos.SystemLink;
import net.skynes.neronos.bridge.WifiPolicy;

final class WifiTools {
    private static String text(JsonObject args, String key) {
        var field = args.get(key);
        return field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isString() ? field.getAsString() : null;
    }

    static boolean valid(String name, JsonObject args) {
        if (name.equals("nos_wifi_status")) return args.size() == 0;
        if (!WifiPolicy.validSsid(text(args, "ssid"))) return false;
        if (name.equals("nos_wifi_connect_request")) return args.size() == 1;
        return name.equals("nos_wifi_connect") && args.size() == 2 && WifiPolicy.validPassword(text(args, "password"));
    }

    static JsonObject call(Context app, String name, JsonObject args, BooleanSupplier active) {
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        boolean read = name.equals("nos_wifi_status");
        String grant = read ? RemoteAccess.handsGrant(app) : RemoteAccess.fullGrant(app);
        BooleanSupplier allowed = () -> grant != null && grant.equals(read ? RemoteAccess.handsGrant(app) : RemoteAccess.fullGrant(app))
                && active.getAsBoolean();
        if (!valid(name, args) || !allowed.getAsBoolean()) return result;
        if (name.equals("nos_wifi_connect_request")) {
            result.addProperty("status", WifiPromptActivity.request(app, text(args, "ssid"), allowed));
            return result;
        }
        String raw = read ? SystemLink.INSTANCE.readWifi() : SystemLink.INSTANCE.connectWifi(text(args, "ssid"), text(args, "password"), allowed);
        if (!allowed.getAsBoolean()) return result;
        if (raw != null) return JsonParser.parseString(raw).getAsJsonObject();
        result.addProperty("status", "unknown");
        return result;
    }
}
