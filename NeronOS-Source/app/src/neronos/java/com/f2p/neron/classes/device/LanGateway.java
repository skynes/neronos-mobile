package com.f2p.neron.classes.device;

import android.content.Context;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import net.skynes.neronos.McpJournal;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LanGateway {
    private final Context app;
    private final String scope;
    private final BooleanSupplier active;
    private final PhoneGateway gateway;

    public LanGateway(Context app, String scope, BooleanSupplier connected) {
        this.app = app;
        this.scope = scope;
        var level = RemoteAccess.level(app);
        active = () -> connected.getAsBoolean() && OsPlatform.owner(app) && RemoteAccess.enabled(app)
                && RemoteAccess.level(app) == level;
        gateway = new PhoneGateway(app, null, new OsRegistration.Reader() {
            @Override public JsonObject read(String capability) throws IOException {
                return OsWorkerService.read(app, capability);
            }
            @Override public JsonObject inspect(String capability, String selection) throws IOException {
                if (capability.startsWith("hands.")) return HandsService.execute(app, capability, selection, active);
                return RemoteInspection.read(app, capability, selection);
            }
        }, active, new McpJournal.Session());
    }

    public JSONArray tools() throws Exception {
        if (!active.getAsBoolean()) throw new IOException();
        return new JSONArray(PhoneGateway.tools(app).toString());
    }

    public JSONObject call(String name, JSONObject arguments) throws Exception {
        if (!active.getAsBoolean()) throw new IOException();
        var args = arguments == null ? new JsonObject() : JsonParser.parseString(arguments.toString()).getAsJsonObject();
        for (var entry : PhoneGateway.tools(app)) {
            var tool = entry.getAsJsonObject();
            if (!name.equals(tool.get("name").getAsString())) continue;
            if (!accepts(tool.getAsJsonObject("inputSchema"), args)) break;
            var input = new JsonObject();
            input.addProperty("name", name);
            input.addProperty("scope", scope);
            input.add("arguments", args);
            var result = gateway.invoke(input, McpJournal.Source.LAN);
            if (result == null || !active.getAsBoolean()) throw new IOException();
            if (result.has("status")) return new JSONObject(result.toString());
            return new JSONObject().put("status", "done").put("data", new JSONObject(result.toString()));
        }
        try (var log = new McpJournal(app, McpJournal.Source.LAN, "unknown", scope.substring(0, 32))) {
            log.status("invalid_input");
        }
        return null;
    }

    static boolean accepts(JsonObject schema, JsonObject args) {
        var fields = schema.getAsJsonObject("properties");
        if (schema.has("required")) for (var key : schema.getAsJsonArray("required")) {
            if (!args.has(key.getAsString())) return false;
        }
        for (var key : args.keySet()) {
            if (!fields.has(key) || !valid(fields.getAsJsonObject(key), args.get(key))) return false;
        }
        return true;
    }

    private static boolean valid(JsonObject field, JsonElement value) {
        String type = field.get("type").getAsString();
        if (type.equals("array")) {
            if (!value.isJsonArray()) return false;
            var items = value.getAsJsonArray();
            if (items.size() < field.get("minItems").getAsInt() || items.size() > field.get("maxItems").getAsInt()) return false;
            var seen = new java.util.HashSet<JsonElement>();
            for (var item : items) {
                if (field.has("uniqueItems") && field.get("uniqueItems").getAsBoolean() && !seen.add(item)) return false;
                if (!valid(field.getAsJsonObject("items"), item)) return false;
            }
            return true;
        }
        if (!value.isJsonPrimitive() || field.has("enum") && !field.getAsJsonArray("enum").contains(value)) return false;
        var primitive = value.getAsJsonPrimitive();
        if (type.equals("boolean")) return primitive.isBoolean();
        String text = primitive.getAsString();
        if (type.equals("integer")) {
            if (!primitive.isNumber() || !text.matches("-?[0-9]{1,16}")) return false;
            long number = Long.parseLong(text);
            return (!field.has("minimum") || number >= field.get("minimum").getAsLong())
                    && (!field.has("maximum") || number <= field.get("maximum").getAsLong());
        }
        if (!type.equals("string") || !primitive.isString() || text.indexOf(0) >= 0) return false;
        int length = text.codePointCount(0, text.length());
        return (!field.has("minLength") || length >= field.get("minLength").getAsInt())
                && (!field.has("maxLength") || length <= field.get("maxLength").getAsInt())
                && (!field.has("format") || field.get("format").getAsString().equals("uuid")
                && text.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
                && (!field.has("pattern") || Pattern.compile(field.get("pattern").getAsString()).matcher(text).find());
    }
}
