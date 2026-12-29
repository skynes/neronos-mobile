package net.skynes.neronos;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class PhoneToolRegistry {
    private static final Set<LocalCommand> READ_ONLY = EnumSet.of(
            LocalCommand.TIME, LocalCommand.DATE, LocalCommand.BATTERY, LocalCommand.STORAGE);
    private static final Map<LocalCommand, LocalToolCallParser.Kind> modes = new EnumMap<>(LocalCommand.class);
    private static final Map<LocalCommand, String> names = new EnumMap<>(LocalCommand.class);
    private static final Map<String, JsonObject> tools = load();

    private PhoneToolRegistry() {}

    private static Map<String, JsonObject> load() {
        Map<String, JsonObject> entries = new LinkedHashMap<>();
        try (var stream = PhoneToolRegistry.class.getResourceAsStream("/neronos-tools.json")) {
            if (stream == null) throw new IllegalStateException("Missing phone tool registry");
            JsonObject registry = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            if (registry.get("version").getAsInt() != 1) throw new IllegalStateException("Invalid registry version");
            for (JsonElement item : registry.getAsJsonArray("tools")) {
                JsonObject tool = item.getAsJsonObject();
                if (tool.get("mode").getAsString().equals("preview")) continue;
                String name = tool.get("name").getAsString();
                if (entries.put(name, tool) != null) throw new IllegalStateException(name);
                if (!tool.has("commands")) continue;
                var kind = switch (tool.get("mode").getAsString()) {
                    case "read" -> LocalToolCallParser.Kind.COMMAND;
                    case "proposal" -> LocalToolCallParser.Kind.PROPOSAL;
                    default -> throw new IllegalStateException(name);
                };
                for (var mapping : tool.getAsJsonObject("commands").entrySet()) {
                    LocalCommand command = LocalCommand.valueOf(mapping.getValue().getAsString());
                    if (READ_ONLY.contains(command) != (kind == LocalToolCallParser.Kind.COMMAND)
                            || modes.put(command, kind) != null) throw new IllegalStateException(name);
                    names.put(command, name);
                }
            }
            return entries;
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    static LocalToolCallParser.Kind mode(LocalCommand command) {
        return modes.getOrDefault(command, LocalToolCallParser.Kind.INVALID);
    }

    static String name(LocalCommand command) { return names.getOrDefault(command, "unknown"); }

    static boolean known(String name) { return tools.containsKey(name); }

    static LocalCommand resolve(String name, JsonObject arguments) {
        JsonObject tool = tools.get(name);
        if (tool == null || !tool.has("commands")) return LocalCommand.UNKNOWN;
        JsonObject fields = tool.getAsJsonObject("inputSchema").getAsJsonObject("properties");
        if (!fields.keySet().equals(arguments.keySet())) return LocalCommand.UNKNOWN;
        String key = "default";
        if (fields.size() == 1) {
            String field = fields.keySet().iterator().next();
            JsonObject schema = fields.getAsJsonObject(field);
            JsonElement value = arguments.get(field);
            if (!value.isJsonPrimitive()) return LocalCommand.UNKNOWN;
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            boolean valid = switch (schema.get("type").getAsString()) {
                case "boolean" -> primitive.isBoolean();
                case "string" -> primitive.isString();
                case "integer" -> primitive.isNumber() && primitive.getAsString().matches("[0-9]+");
                default -> false;
            };
            if (!valid || (schema.has("enum") && !schema.getAsJsonArray("enum").contains(value))) {
                return LocalCommand.UNKNOWN;
            }
            key = primitive.getAsString();
        } else if (fields.size() != 0) return LocalCommand.UNKNOWN;
        JsonElement command = tool.getAsJsonObject("commands").get(key);
        return command == null ? LocalCommand.UNKNOWN : LocalCommand.valueOf(command.getAsString());
    }

    static boolean accepts(String name, JsonObject arguments, boolean proposals) {
        JsonObject tool = tools.get(name);
        if (tool == null || tool.has("commands") || (!proposals && !tool.get("mode").getAsString().equals("read"))) return false;
        JsonObject fields = tool.getAsJsonObject("inputSchema").getAsJsonObject("properties");
        if (!fields.keySet().equals(arguments.keySet())) return false;
        for (var field : fields.entrySet()) {
            if (name.equals("nos_exec_write") && field.getKey().equals("text")) {
                var value = arguments.get("text");
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return false;
                String text = value.getAsString();
                if (text.isEmpty() || text.length() > 4096 || text.indexOf(0) >= 0
                        || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) return false;
                continue;
            }
            if (!valid(field.getValue().getAsJsonObject(), arguments.get(field.getKey()))) return false;
        }
        if (name.equals("nos_hotspot_rename")) {
            return arguments.get("name").getAsString().getBytes(StandardCharsets.UTF_8).length <= 32;
        }
        if (name.equals("nos_aod_layout")) {
            var kinds = new java.util.HashSet<String>();
            for (String row : arguments.get("rows").getAsString().split(";")) {
                if (!kinds.add(row.split(":", 2)[0])) return false;
            }
        }
        if (name.equals("nos_exec")) {
            var args = arguments.getAsJsonArray("args");
            String option = args.isEmpty() ? "" : args.get(0).getAsString();
            return switch (arguments.get("program").getAsString()) {
                case "df" -> option.isEmpty() || option.equals("-h");
                case "uname" -> option.isEmpty() || option.equals("-m") || option.equals("-r");
                case "getconf" -> option.equals("PAGE_SIZE") || option.equals("_NPROCESSORS_ONLN");
                case "id" -> option.equals("-u");
                default -> args.isEmpty();
            };
        }
        return true;
    }

    private static boolean valid(JsonObject schema, JsonElement value) {
        if (schema.get("type").getAsString().equals("array")) {
            if (!value.isJsonArray()) return false;
            var items = value.getAsJsonArray();
            if (items.size() > schema.get("maxItems").getAsInt()
                    || schema.has("minItems") && items.size() < schema.get("minItems").getAsInt()) return false;
            var seen = new java.util.HashSet<JsonElement>();
            for (var item : items) if (!seen.add(item) || !valid(schema.getAsJsonObject("items"), item)) return false;
            return true;
        }
        if (!value.isJsonPrimitive()) return false;
        var primitive = value.getAsJsonPrimitive();
        if (schema.get("type").getAsString().equals("boolean")) return primitive.isBoolean();
        String text = primitive.getAsString();
        if (schema.get("type").getAsString().equals("integer")) {
            return primitive.isNumber() && text.matches("[0-9]{1,4}")
                    && primitive.getAsInt() >= schema.get("minimum").getAsInt()
                    && primitive.getAsInt() <= schema.get("maximum").getAsInt();
        }
        return primitive.isString() && (!schema.has("enum") || schema.getAsJsonArray("enum").contains(value))
                && (!schema.has("pattern") || text.matches(schema.get("pattern").getAsString()))
                && (!schema.has("maxLength") || !text.isEmpty() && text.equals(text.strip())
                && !Character.isSpaceChar(text.codePointAt(0)) && !Character.isSpaceChar(text.codePointBefore(text.length()))
                && text.codePointCount(0, text.length()) <= schema.get("maxLength").getAsInt()
                && StandardCharsets.UTF_8.newEncoder().canEncode(text));
    }

    static com.google.gson.JsonArray catalog(boolean proposals, boolean powerGestures) {
        var result = new com.google.gson.JsonArray();
        for (var tool : tools.values()) {
            if (!powerGestures && tool.get("name").getAsString().startsWith("nos_power_gestures_")) continue;
            if (!proposals && !tool.get("mode").getAsString().equals("read")) continue;
            var item = new JsonObject();
            item.add("name", tool.get("name"));
            item.add("mode", tool.get("mode"));
            result.add(item);
        }
        return result;
    }

    static String prompt(boolean proposals) {
        return prompt(proposals, true);
    }

    static String prompt(boolean proposals, boolean powerGestures) {
        StringBuilder catalog = new StringBuilder();
        for (JsonObject tool : tools.values()) {
            if (!powerGestures && tool.get("name").getAsString().startsWith("nos_power_gestures_")) continue;
            String mode = tool.get("mode").getAsString();
            if (!proposals && !mode.equals("read")) continue;
            catalog.append('\n').append(mode).append(' ').append(tool.get("name").getAsString()).append(" {");
            for (var field : tool.getAsJsonObject("inputSchema").getAsJsonObject("properties").entrySet()) {
                if (catalog.charAt(catalog.length() - 1) != '{') catalog.append(',');
                JsonObject schema = field.getValue().getAsJsonObject();
                catalog.append(field.getKey()).append(':').append(schema.has("enum")
                        ? schema.get("enum").toString() : schema.get("type").getAsString());
            }
            catalog.append("} ").append(tool.get("description").getAsString());
        }
        return catalog.toString();
    }
}
