package net.skynes.neronos;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Fixed, reviewed catalog of app-store installers and their source links. */
final class StoreCatalog {
    record Entry(String id, String name, String packageName, String homepage, String sourceUrl,
                 String apkUrl, String resolver, boolean installable, String reason) {}

    private static final Map<String, Entry> ENTRIES = load();

    private StoreCatalog() {}

    private static Map<String, Entry> load() {
        Map<String, Entry> result = new LinkedHashMap<>();
        try (var stream = StoreCatalog.class.getResourceAsStream("/neronos-stores.json")) {
            if (stream == null) throw new IllegalStateException("Missing store catalog");
            JsonObject root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            if (root.get("version").getAsInt() != 1) throw new IllegalStateException("Invalid store catalog version");
            for (JsonElement item : root.getAsJsonArray("stores")) {
                JsonObject value = item.getAsJsonObject();
                Entry entry = new Entry(
                        value.get("id").getAsString(),
                        value.get("name").getAsString(),
                        value.get("package").getAsString(),
                        value.get("homepage").getAsString(),
                        value.get("sourceUrl").getAsString(),
                        value.get("apkUrl").getAsString(),
                        optional(value, "resolver"),
                        value.get("installable").getAsBoolean(),
                        optional(value, "reason"));
                if (entry.id().isBlank() || result.put(entry.id(), entry) != null) {
                    throw new IllegalStateException("Invalid store entry");
                }
            }
            return result;
        } catch (IOException | RuntimeException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String optional(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    static Entry get(String id) {
        return ENTRIES.get(id);
    }

    static JsonArray list() {
        JsonArray result = new JsonArray();
        for (Entry entry : ENTRIES.values()) {
            JsonObject item = new JsonObject();
            item.addProperty("id", entry.id());
            item.addProperty("name", entry.name());
            item.addProperty("package", entry.packageName());
            item.addProperty("homepage", entry.homepage());
            item.addProperty("source_url", entry.sourceUrl());
            item.addProperty("apk_url", entry.apkUrl());
            item.addProperty("installable", entry.installable());
            if (!entry.reason().isEmpty()) item.addProperty("reason", entry.reason());
            result.add(item);
        }
        return result;
    }
}
