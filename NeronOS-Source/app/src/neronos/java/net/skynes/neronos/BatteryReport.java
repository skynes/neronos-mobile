package net.skynes.neronos;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public final class BatteryReport {
    public static JsonObject read(JsonObject args) {
        if (!PhoneToolRegistry.accepts("nos_device_battery_usage", args, false)) throw new IllegalArgumentException();
        int hours = args.get("hours").getAsInt();
        int ago = args.get("end_hours_ago").getAsInt();
        if (hours + ago > 168 || hours == 0 && ago != 0) throw new IllegalArgumentException();
        String report = SystemLink.INSTANCE.readBatteryUsage(hours, ago, args.get("offset").getAsInt());
        if (report != null) return JsonParser.parseString(report).getAsJsonObject();
        var result = new JsonObject();
        result.addProperty("status", "unavailable");
        return result;
    }
}
