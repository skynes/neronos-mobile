package net.skynes.neronos;

import android.content.SharedPreferences;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;

final class HomeSources {
    static final Set<String> NAMES = Set.of("time", "clock", "date", "battery", "charging", "online", "weatherC");
    static final String WEATHER_TIME = "weather_time";
    static final String WEATHER_C = "weather_c";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private int battery = -1;
    private Boolean charging, online;

    void status(int battery, Boolean charging, Boolean online) {
        this.battery = battery;
        this.charging = charging;
        this.online = online;
    }

    static long interval(JsonObject layer) {
        long interval = 0;
        for (var entry : layer.getAsJsonObject("sources").entrySet()) {
            switch (entry.getValue().getAsString()) {
                case "clock" -> { return 1000; }
                case "time", "date", "weatherC" -> interval = 60000;
            }
        }
        return interval;
    }

    JsonObject resolve(JsonObject layer, SharedPreferences store, long now) {
        var data = layer.has("state") ? layer.getAsJsonObject("state").deepCopy() : new JsonObject();
        if (!layer.has("sources")) return data;
        var local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault());
        for (var entry : layer.getAsJsonObject("sources").entrySet()) {
            String field = entry.getKey();
            switch (entry.getValue().getAsString()) {
                case "clock" -> data.addProperty(field, CLOCK.format(local));
                case "time" -> data.addProperty(field, TIME.format(local));
                case "date" -> data.addProperty(field, local.toLocalDate().toString());
                case "battery" -> { if (battery >= 0) data.addProperty(field, battery); }
                case "charging" -> { if (charging != null) data.addProperty(field, charging); }
                case "online" -> { if (online != null) data.addProperty(field, online); }
                case "weatherC" -> {
                    long time = store.getLong(WEATHER_TIME, 0);
                    if (time > 0 && time <= now && now - time < 10800000 && store.contains(WEATHER_C))
                        data.addProperty(field, store.getInt(WEATHER_C, 0));
                }
            }
            if (!data.has(field)) data.addProperty(field, "—");
        }
        return data;
    }
}
