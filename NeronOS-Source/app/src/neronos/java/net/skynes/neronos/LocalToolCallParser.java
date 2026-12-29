package net.skynes.neronos;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;

/** Strict, non-executing parser for the local model's first tool protocol. */
final class LocalToolCallParser {
    enum Kind { ANSWER, COMMAND, PROPOSAL, TOOL, INVALID }
    record Parsed(Kind kind, String text, LocalCommand command, JsonObject arguments) {
        Parsed(Kind kind, String text, LocalCommand command) { this(kind, text, command, null); }
    }

    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private LocalToolCallParser() {}

    static Parsed parse(String raw) {
        if (raw == null || raw.isBlank()) return new Parsed(Kind.INVALID, "", LocalCommand.UNKNOWN);
        String json = unwrap(raw.trim());
        try {
            JsonElement element = JSON.fromJson(json, JsonElement.class);
            if (element == null || !element.isJsonObject()) return invalid(raw);
            JsonObject object = element.getAsJsonObject();
            if (object.has("name")) {
                if (!object.get("name").isJsonPrimitive() || !object.getAsJsonPrimitive("name").isString()
                        || !only(object, "name", "arguments") || !object.has("arguments")
                        || !object.get("arguments").isJsonObject()) return invalid(raw);
                String tool = object.get("name").getAsString();
                JsonObject arguments = object.getAsJsonObject("arguments");
                if (PhoneToolRegistry.accepts(tool, arguments, true)) {
                    return new Parsed(Kind.TOOL, tool, LocalCommand.UNKNOWN, arguments);
                }
                LocalCommand command = PhoneToolRegistry.resolve(object.get("name").getAsString(),
                        object.getAsJsonObject("arguments"));
                return command == LocalCommand.UNKNOWN ? invalid(raw)
                        : new Parsed(PhoneToolRegistry.mode(command), "", command);
            }
            String kind = string(object, "kind");
            if ("answer".equals(kind)) {
                if (!only(object, "kind", "text")) return invalid(raw);
                String text = string(object, "text");
                return text.isBlank() ? invalid(raw) : new Parsed(Kind.ANSWER, text, LocalCommand.UNKNOWN);
            }
            if (!("command".equals(kind) || "proposal".equals(kind))
                    || !only(object, "kind", "command", "text")) return invalid(raw);
            String name = string(object, "command");
            LocalCommand command;
            try {
                command = LocalCommand.valueOf(name.toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                return invalid(raw);
            }
            if ("command".equals(kind) && PhoneToolRegistry.mode(command) == Kind.COMMAND) {
                return new Parsed(Kind.COMMAND, string(object, "text"), command);
            }
            if ("proposal".equals(kind) && PhoneToolRegistry.mode(command) == Kind.PROPOSAL) {
                return new Parsed(Kind.PROPOSAL, string(object, "text"), command);
            }
            // Mutations presented as ordinary commands are never executable.
            return invalid(raw);
        } catch (RuntimeException malformed) {
            return invalid(raw);
        }
    }

    private static String unwrap(String raw) {
        String cleaned = raw.trim();
        // Qwen3 may emit a reasoning block before the final tool object even
        // when the prompt asks for JSON-only output. Reasoning is never passed
        // to the JSON parser or displayed as an executed action.
        while (true) {
            int opening = cleaned.indexOf("<think>");
            if (opening < 0) break;
            int closing = cleaned.indexOf("</think>", opening + 7);
            if (closing < 0) return "";
            cleaned = (cleaned.substring(0, opening) + cleaned.substring(closing + 8)).trim();
        }
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            int closing = cleaned.lastIndexOf("```");
            if (firstNewline >= 0 && closing > firstNewline) {
                cleaned = cleaned.substring(firstNewline + 1, closing).trim();
            }
        }
        return cleaned;
    }

    private static boolean only(JsonObject object, String... allowed) {
        for (String key : object.keySet()) {
            boolean found = false;
            for (String candidate : allowed) if (candidate.equals(key)) { found = true; break; }
            if (!found) return false;
        }
        return true;
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString().trim() : "";
    }

    private static Parsed invalid(String raw) { return new Parsed(Kind.INVALID, raw, LocalCommand.UNKNOWN); }
}

