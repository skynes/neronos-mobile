package com.f2p.neron.classes.device;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Set;

record PhoneToolPolicy(boolean locked, boolean peerOnly, boolean statusOnly) {
    private static final Set<String> FLAGS = Set.of("locked", "peerOnly", "statusOnly");
    private static final Set<String> STATES = Set.of("done", "failed", "denied", "busy", "submitted", "already_connected",
            "saved_not_selected", "save_failed", "unsupported_security", "network_not_visible", "wifi_disabled",
            "permission_denied", "blocked", "unknown");

    JsonObject filter(JsonObject result) {
        if (!statusOnly) return result;
        var output = new JsonObject();
        var state = result.get("status");
        output.addProperty("status", state != null && state.isJsonPrimitive() && STATES.contains(state.getAsString())
                ? state.getAsString() : "unknown");
        return output;
    }

    static PhoneToolPolicy parse(JsonObject tool) {
        var policy = new JsonObject();
        if (tool.has("x-neron")) {
            if (!tool.get("x-neron").isJsonObject()) return null;
            policy = tool.getAsJsonObject("x-neron");
            if (!new JsonPrimitive(1).equals(policy.get("version"))) return null;
            for (String key : policy.keySet()) {
                if (key.equals("version")) continue;
                if (!FLAGS.contains(key) || !policy.get(key).isJsonPrimitive() || !policy.getAsJsonPrimitive(key).isBoolean()) return null;
            }
        }
        boolean secret = false;
        var properties = tool.getAsJsonObject("inputSchema").getAsJsonObject("properties");
        for (String key : properties.keySet()) {
            var field = properties.getAsJsonObject(key);
            if (key.equals("activation_code")) return null;
            secret |= key.equals("password") || field.has("writeOnly") || field.has("items") && field.getAsJsonObject("items").has("writeOnly");
        }
        String name = tool.get("name").getAsString();
        boolean locked = new JsonPrimitive(true).equals(policy.get("locked"));
        if (locked && (name.endsWith("_request") || name.startsWith("nos_hands_") || name.startsWith("nos_action_"))) return null;
        return new PhoneToolPolicy(locked, secret || new JsonPrimitive(true).equals(policy.get("peerOnly")),
                secret || new JsonPrimitive(true).equals(policy.get("statusOnly")));
    }
}
