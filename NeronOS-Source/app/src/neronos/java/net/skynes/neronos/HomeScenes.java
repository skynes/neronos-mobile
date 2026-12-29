package net.skynes.neronos;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

public final class HomeScenes {
    static final String BOOK = "book";
    static final String SCENARIO = "scenario";
    static final List<String> SKIES = List.of("twilight", "aurora", "night", "rose");
    static final List<String> ACTIONS = List.of("none", "visit", "sit", "hide", "play");
    private static final Set<String> LAYER_KEYS = Set.of("x", "y", "w", "h", "z", "opacity", "visible", "locked",
            "interactive", "action", "text", "html", "until", "state", "access", "note", "app", "url", "provider",
            "sources", "privacy", "movable", "resizable", "settings", "sport", "interactions");
    static final List<String> TYPES = List.of("text", "html", "note", "app", "url", "provider", "sport");
    private static final Set<String> SCENE_KEYS = Set.of("title", "sky", "layers");
    private static final int MAX_BOOK = 48000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile HomeStage foreground;
    private static final java.util.Map<String, Draft> drafts = new java.util.LinkedHashMap<>();
    private record Draft(String desk, String id, String before, String html, long expires) {}

    static void attach(HomeStage stage) { foreground = stage; }
    static void detach(HomeStage stage) { if (foreground == stage) foreground = null; }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("home_scenes_v1", Context.MODE_PRIVATE);
    }

    static JsonObject defaults(Context context) {
        var book = new JsonObject();
        book.addProperty("active", "home");
        var desks = new JsonObject();
        book.add("scenes", desks);
        String[] names = context.getResources().getStringArray(com.f2p.neron.R.array.scene_defaults);
        desks.add("home", scene(names[0], "twilight"));
        var play = scene(names[1], "aurora");
        desks.add("play", play);
        var star = new JsonObject();
        star.addProperty("text", "✦  {stars}");
        star.addProperty("action", "play");
        star.addProperty("x", 32);
        star.addProperty("y", 78);
        star.addProperty("w", 36);
        star.addProperty("h", 12);
        star.addProperty("z", 1);
        var state = new JsonObject();
        state.addProperty("stars", 0);
        star.add("state", state);
        play.getAsJsonObject("layers").add("stars", star);
        return book;
    }

    private static JsonObject scene(String title, String sky) {
        var scene = new JsonObject();
        scene.addProperty("title", title);
        scene.addProperty("sky", sky);
        scene.add("layers", new JsonObject());
        return scene;
    }

    static String str(JsonObject object, String key, String fallback) {
        return object.has(key) ? object.get(key).getAsString() : fallback;
    }

    static int num(JsonObject object, String key, int fallback) {
        return object.has(key) ? object.get(key).getAsInt() : fallback;
    }

    static boolean flag(JsonObject object, String key, boolean fallback) {
        return object.has(key) ? object.get(key).getAsBoolean() : fallback;
    }

    static String active(JsonObject book) { return book.get("active").getAsString(); }
    static boolean temporary(JsonObject book) { return book.has(SCENARIO); }
    static JsonObject current(JsonObject book) { return book.getAsJsonObject("scenes").getAsJsonObject(active(book)); }
    static JsonObject layers(JsonObject book) { return current(book).getAsJsonObject("layers"); }
    static long until(JsonObject layer) { return layer.has("until") ? layer.get("until").getAsLong() : Long.MAX_VALUE; }

    static JsonObject builtin(JsonObject book, String name) {
        var layer = new JsonObject();
        boolean clock = name.equals("clock");
        layer.addProperty("visible", true);
        layer.addProperty("z", clock ? 10 : 0);
        if (clock) {
            layer.addProperty("seconds", false);
            layer.addProperty("size", 46);
            layer.addProperty("color", "#F8F7FF");
            layer.addProperty("x", 50);
            layer.addProperty("y", 0);
        } else layer.addProperty("interactive", true);
        if (book.has(name)) book.getAsJsonObject(name).entrySet().forEach(entry -> layer.add(entry.getKey(), entry.getValue()));
        return layer;
    }

    static long wakeAt(JsonObject mascot) {
        return mascot.has("hiddenUntil") ? mascot.get("hiddenUntil").getAsLong() : 0;
    }

    static boolean awake(JsonObject mascot, long now) {
        return flag(mascot, "visible", true) && wakeAt(mascot) <= now;
    }

    static boolean permits(JsonObject layer, String target) {
        if (!flag(layer, "visible", true) || num(layer, "opacity", 100) == 0
                || str(layer, "access", "shared").equals("display")) return false;
        if (!layer.has("interactions")) return target.equals("@mascot") && !layer.has("sport");
        for (var item : layer.getAsJsonArray("interactions")) if (item.getAsString().equals(target)) return true;
        return false;
    }

    private static long integer(JsonObject object, String field, long min, long max) {
        var value = object.getAsJsonPrimitive(field);
        require(value.isNumber() && value.getAsString().matches("-?[0-9]{1,14}"));
        long number = value.getAsLong();
        require(number >= min && number <= max);
        return number;
    }

    private static void validateBuiltin(String name, JsonObject layer) {
        boolean clock = name.equals("clock");
        require((clock ? Set.of("z", "visible", "size", "seconds", "color", "x", "y")
                : Set.of("z", "visible", "interactive", "hiddenUntil")).containsAll(layer.keySet()));
        for (String field : layer.keySet()) {
            switch (field) {
                case "z" -> integer(layer, field, -100, 100);
                case "size" -> integer(layer, field, 18, 60);
                case "x", "y" -> integer(layer, field, 0, 100);
                case "hiddenUntil" -> integer(layer, field, 1, 99999999999999L);
                case "color" -> require(str(layer, field, "").matches("#[0-9a-fA-F]{6}"));
                default -> require(layer.getAsJsonPrimitive(field).isBoolean());
            }
        }
    }

    private static void patchBuiltin(JsonObject book, String name, JsonObject patch) {
        var layer = builtin(book, name);
        if (name.equals("mascot")) {
            require(!patch.has("hiddenUntil"));
            if (patch.has("visible")) layer.remove("hiddenUntil");
            if (patch.has("hideSeconds")) {
                require(!patch.has("visible"));
                long seconds = integer(patch, "hideSeconds", 1, 2592000);
                patch.remove("hideSeconds");
                layer.addProperty("visible", true);
                layer.addProperty("hiddenUntil", System.currentTimeMillis() + seconds * 1000);
            }
        }
        patch.entrySet().forEach(entry -> layer.add(entry.getKey(), entry.getValue()));
        book.add(name, layer);
    }

    static String kind(JsonObject source) {
        return TYPES.stream().filter(source::has).findFirst().orElseThrow();
    }

    static boolean touchable(JsonObject source) {
        return str(source, "access", "shared").equals("shared") && num(source, "opacity", 100) > 0
                && flag(source, "interactive", !source.has("text") || !str(source, "action", "none").equals("none"));
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }

    private static void id(String name) {
        require(name.matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}") && !name.equals("constructor") && !name.equals("prototype"));
    }

    private static void text(JsonElement value, int limit) {
        require(value.getAsJsonPrimitive().isString() && !value.getAsString().isBlank()
                && value.getAsString().length() <= limit && value.getAsString().indexOf(0) < 0);
    }

    static void validate(JsonObject book) {
        for (String name : List.of("clock", "mascot")) if (book.has(name)) validateBuiltin(name, book.getAsJsonObject(name));
        var desks = book.getAsJsonObject("scenes");
        require(desks.has(active(book)) && desks.size() <= 8);
        if (temporary(book)) {
            require(desks.size() == 1 && active(book).startsWith("temp_")
                    && Set.of("basketball", "custom").contains(str(book, SCENARIO, "")));
        } else require(desks.has("home"));
        for (String name : desks.keySet()) {
            id(name);
            var scene = desks.getAsJsonObject(name);
            require(SCENE_KEYS.equals(scene.keySet()) && SKIES.contains(scene.get("sky").getAsString()));
            text(scene.get("title"), 40);
            var layers = scene.getAsJsonObject("layers");
            require(layers.size() <= 12);
            int browsers = 0;
            var sports = new java.util.HashSet<String>();
            for (String key : layers.keySet()) {
                id(key);
                var layer = layers.getAsJsonObject(key);
                require(LAYER_KEYS.containsAll(layer.keySet()) && TYPES.stream().filter(layer::has).count() == 1);
                require(Set.of("shared", "neron", "display").contains(str(layer, "access", "shared")));
                require(Set.of("private", "device").contains(str(layer, "privacy", "private")));
                String type = kind(layer);
                if (temporary(book)) require(Set.of("sport", "text", "html", "note").contains(type));
                if (layer.has("interactions")) {
                    var links = layer.getAsJsonArray("interactions");
                    require(links.size() <= 12);
                    for (var link : links) {
                        text(link, 32);
                        String target = link.getAsString();
                        require(!target.equals(key));
                        if (!target.equals("@mascot")) id(target);
                    }
                }
                if (layer.has("sources")) {
                    require(type.equals("html") || type.equals("text"));
                    var bindings = layer.getAsJsonObject("sources");
                    require(bindings.size() <= 8);
                    for (String field : bindings.keySet()) {
                        id(field);
                        require(HomeSources.NAMES.contains(bindings.getAsJsonPrimitive(field).getAsString()));
                        require(!layer.has("state") || !layer.getAsJsonObject("state").has(field));
                    }
                }
                text(layer.get(type), switch (type) {
                    case "html" -> 12000;
                    case "url", "note" -> 2048;
                    default -> 500;
                });
                String content = str(layer, type, "");
                switch (type) {
                    case "html" -> require(++browsers <= 3);
                    case "sport" -> require(Set.of("ball", "hoop").contains(content) && sports.add(content));
                    case "url" -> require(PwaApps.startUrl(content) != null);
                    case "app" -> require(content.matches("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z0-9_]+)+"));
                    case "provider" -> require(android.content.ComponentName.unflattenFromString(content) != null);
                }
                for (String field : List.of("x", "y", "w", "h", "z", "opacity", "until")) {
                    if (!layer.has(field)) continue;
                    if (field.equals("until")) integer(layer, field, 1, 99999999999999L);
                    else integer(layer, field, field.equals("z") ? -100 : 0, 100);
                }
                int width = num(layer, "w", 60), height = num(layer, "h", 16);
                require(width >= 8 && height >= 5 && num(layer, "x", 0) + width <= 100 && num(layer, "y", 0) + height <= 100);
                for (String field : List.of("visible", "locked", "interactive", "movable", "resizable")) {
                    if (layer.has(field)) require(layer.getAsJsonPrimitive(field).isBoolean());
                }
                require(ACTIONS.contains(str(layer, "action", "none")));
                if (layer.has("settings")) {
                    require(type.equals("html") || type.equals("text"));
                    WidgetSettings.validate(layer);
                }
                if (layer.has("state")) {
                    var state = layer.getAsJsonObject("state");
                    require(state.size() <= 32 && state.toString().length() <= 4096);
                    for (String field : state.keySet()) {
                        id(field);
                        var value = state.getAsJsonPrimitive(field);
                        require(!value.isNumber() || Double.isFinite(value.getAsDouble()));
                    }
                }
            }
        }
        require(book.toString().length() <= MAX_BOOK);
    }

    static JsonObject parse(String input) {
        require(input != null && input.length() <= MAX_BOOK);
        int depth = 0;
        boolean quoted = false;
        for (int index = 0; index < input.length(); index++) {
            char token = input.charAt(index);
            if (quoted && token == 92) index++;
            else if (token == 34) quoted = !quoted;
            else if (!quoted && (token == '{' || token == '[')) require(++depth <= 10);
            else if (!quoted && (token == '}' || token == ']')) require(--depth >= 0);
        }
        require(!quoted && depth == 0);
        var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(input));
        reader.setStrictness(com.google.gson.Strictness.STRICT);
        var value = JsonParser.parseReader(reader).getAsJsonObject();
        try { require(reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT); }
        catch (java.io.IOException invalid) { throw new IllegalArgumentException(invalid); }
        return value;
    }

    static synchronized JsonObject read(Context context) {
        var store = prefs(context);
        if (store.contains(SCENARIO)) {
            try {
                var session = parse(store.getString(SCENARIO, null));
                require(temporary(session));
                validate(session);
                removeExpired(session);
                return session;
            } catch (RuntimeException invalid) { store.edit().remove(SCENARIO).apply(); }
        }
        try {
            var book = parse(store.getString(BOOK, null));
            require(!temporary(book));
            validate(book);
            removeExpired(book);
            return book;
        } catch (RuntimeException invalid) { return defaults(context); }
    }

    private static void removeExpired(JsonObject book) {
        long now = System.currentTimeMillis();
        for (var desk : book.getAsJsonObject("scenes").entrySet()) {
            desk.getValue().getAsJsonObject().getAsJsonObject("layers").entrySet()
                    .removeIf(entry -> until(entry.getValue().getAsJsonObject()) <= now);
        }
    }

    static JsonObject scenario(Context context, JsonObject book, JsonObject patch, BooleanSupplier allowed, boolean local) {
        String preset = str(patch, SCENARIO, "");
        if (preset.equals("stop")) {
            require(patch.size() == 1);
            if (!temporary(book)) return result("no_scenario");
            if (!local && protectedLayers(book, false).size() != 0) return result("blocked");
            if (!allowed.getAsBoolean()) return result("blocked");
            prefs(context).edit().remove(SCENARIO).apply();
        } else {
            if (temporary(book)) return result("scenario_active");
            require(Set.of(SCENARIO, "title", "sky", "layers").containsAll(patch.keySet()));
            String desk = "temp_" + java.util.UUID.randomUUID().toString().substring(0, 24);
            var session = args("active", desk);
            session.addProperty(SCENARIO, preset);
            var scenes = new JsonObject();
            boolean basketball = preset.equals("basketball");
            String title = context.getString(basketball ? com.f2p.neron.R.string.scene_basketball : com.f2p.neron.R.string.scene_temporary);
            var page = scene(str(patch, "title", title), str(patch, "sky", basketball ? "aurora" : str(current(book), "sky", "twilight")));
            if (patch.has("layers")) page.add("layers", patch.getAsJsonObject("layers"));
            scenes.add(desk, page);
            session.add("scenes", scenes);
            for (String name : List.of("clock", "mascot")) session.add(name, builtin(book, name));
            if (basketball) Basketball.add(layers(session));
            validate(session);
            for (var entry : layers(session).entrySet()) {
                var layer = entry.getValue().getAsJsonObject();
                if (!local && deviceOnly(layer)) return result("blocked");
                if (layer.has("html")) WidgetProgram.split(str(layer, "html", ""));
            }
            if (!allowed.getAsBoolean()) return result("blocked");
            prefs(context).edit().putString(SCENARIO, session.toString()).apply();
        }
        drafts.clear();
        var response = result("done");
        response.addProperty("active", active(read(context)));
        return response;
    }

    static String runScenario(Context context, String desk, String preset) {
        var request = args("desk", desk);
        request.addProperty("json", args(SCENARIO, preset).toString());
        return str(edit(context, "scene_patch", request), "status", "");
    }

    static JsonObject result(String status) {
        var result = new JsonObject();
        result.addProperty("status", status);
        return result;
    }

    static JsonObject args(String key, String value) {
        var args = new JsonObject();
        args.addProperty(key, value);
        return args;
    }

    static JsonObject edit(Context context, String command, JsonObject args) {
        return apply(context, "nos_home_" + command, args, () -> true, true);
    }

    static boolean deviceOnly(JsonObject layer) {
        return layer != null && "device".equals(str(layer, "privacy", "private"));
    }

    private static JsonObject protectedLayers(JsonObject book, boolean redact) {
        var protectedLayers = new JsonObject();
        for (var desk : book.getAsJsonObject("scenes").entrySet()) {
            var layers = desk.getValue().getAsJsonObject().getAsJsonObject("layers");
            for (var entry : layers.entrySet()) {
                var layer = entry.getValue().getAsJsonObject();
                if (deviceOnly(layer)) protectedLayers.add(desk.getKey() + "/" + entry.getKey(), layer);
                else if (redact) layer.addProperty("privacy", "private");
            }
            if (redact) {
                for (var entry : layers.entrySet()) {
                    var source = entry.getValue().getAsJsonObject();
                    if (source.has("interactions")) source.getAsJsonArray("interactions").asList()
                            .removeIf(link -> deviceOnly(layers.getAsJsonObject(link.getAsString())));
                }
                layers.entrySet().removeIf(entry -> deviceOnly(entry.getValue().getAsJsonObject()));
            }
        }
        return protectedLayers;
    }

    static synchronized boolean privacy(Context context, String desk, String key, JsonObject original, boolean device) {
        var book = read(context);
        var layer = layers(book).getAsJsonObject(key);
        if (layer == null || !active(book).equals(desk) || !layer.equals(original)) return false;
        if (device) layer.addProperty("privacy", "device");
        else layer.remove("privacy");
        if (book.toString().length() > MAX_BOOK) return false;
        drafts.clear();
        var editor = prefs(context).edit();
        if (!temporary(book)) editor.remove("undo");
        editor.putString(temporary(book) ? SCENARIO : BOOK, book.toString()).apply();
        return true;
    }

    public static synchronized JsonObject chunk(Context context, String scope, JsonObject request, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return result("blocked");
        var book = read(context);
        String desk = str(request, "desk", ""), key = str(request, "id", "");
        if (!active(book).equals(desk)) return result("scene_changed");
        var layer = layers(book).getAsJsonObject(key);
        if (layer == null || deviceOnly(layer) || !layer.has("html") || flag(layer, "locked", false)) return result("unavailable");
        String before = str(layer, "html", "");
        long now = android.os.SystemClock.elapsedRealtime();
        drafts.values().removeIf(item -> item.expires() <= now);
        int offset = num(request, "offset", 0);
        var draft = drafts.get(scope);
        String content = str(request, "chunk", "");
        if (offset > 0) {
            if (draft == null || !draft.id().equals(key) || !draft.desk().equals(desk) || !draft.before().equals(before)
                    || offset != draft.html().length()) return result("conflict");
            content = draft.html() + content;
        }
        if (content.length() > 12000) return result("too_long");
        if (flag(request, "finish", false)) {
            drafts.remove(scope);
            var update = args("id", key);
            update.addProperty("desk", desk);
            update.addProperty("html", content);
            return call(context, "nos_home_widget_write", update, allowed);
        }
        if (drafts.size() >= 8 && !drafts.containsKey(scope)) return result("busy");
        drafts.put(scope, new Draft(desk, key, before, content, now + 300000));
        var response = result("staged");
        response.addProperty("offset", content.length());
        return response;
    }

    static boolean adjustable(JsonObject layer) {
        return layer != null && !"ball".equals(str(layer, "sport", "")) && !flag(layer, "locked", false) && flag(layer, "visible", true)
                && flag(layer, "interactive", true) && num(layer, "opacity", 100) > 0
                && str(layer, "access", "shared").equals("shared")
                && (flag(layer, "movable", true) || flag(layer, "resizable", true)
                || layer.has("settings") && layer.getAsJsonObject("settings").size() > 0);
    }

    static synchronized boolean removeWidget(Context context, String desk, String key, JsonObject original) {
        var book = read(context);
        var layer = layers(book).getAsJsonObject(key);
        if (!active(book).equals(desk) || !adjustable(layer) || !layer.equals(original)) return false;
        var request = args("desk", desk);
        request.addProperty("id", key);
        return "done".equals(str(edit(context, "layer_remove", request), "status", ""));
    }

    static synchronized boolean adjust(Context context, String desk, String key, JsonObject original, JsonObject patch) {
        var book = read(context);
        var layer = layers(book).getAsJsonObject(key);
        if (!active(book).equals(desk) || !adjustable(layer) || !layer.equals(original)) return false;
        for (String field : patch.keySet()) {
            boolean permitted = switch (field) {
                case "x", "y" -> flag(layer, "movable", true);
                case "w", "h" -> flag(layer, "resizable", true);
                case "opacity" -> num(patch, field, 0) >= 10;
                case "state" -> layer.has("settings") && layer.getAsJsonObject("settings").keySet()
                        .containsAll(patch.getAsJsonObject("state").keySet());
                default -> false;
            };
            if (!permitted) return false;
        }
        if (patch.has("state")) {
            var updated = layer.getAsJsonObject("state").deepCopy();
            patch.getAsJsonObject("state").entrySet().forEach(entry -> updated.add(entry.getKey(), entry.getValue()));
            patch.add("state", updated);
        }
        var request = args("desk", desk);
        request.addProperty("id", key);
        request.addProperty("json", patch.toString());
        return "done".equals(str(edit(context, "layer_update", request), "status", ""));
    }

    static synchronized boolean changeNote(Context context, String desk, String key, String original, String value) {
        var book = read(context);
        var source = layers(book).getAsJsonObject(key);
        if (!desk.equals(active(book)) || source == null || !touchable(source) || !original.equals(str(source, "note", ""))) return false;
        var request = args("id", key);
        request.addProperty("json", args("note", value).toString());
        return "done".equals(str(edit(context, "layer_update", request), "status", ""));
    }

    public static JsonObject call(Context context, String tool, JsonObject args, BooleanSupplier allowed) {
        if (tool.equals("nos_home_presets")) return HomePresets.call(context, args, allowed);
        if (tool.equals("nos_home_widget_event")) return WidgetProgram.agent(context, args, allowed);
        return apply(context, tool, args, allowed, false);
    }

    private static synchronized JsonObject apply(Context context, String tool, JsonObject args, BooleanSupplier allowed, boolean local) {
        try {
            if (!tool.startsWith("nos_home_") || !allowed.getAsBoolean()) return result("blocked");
            if (tool.equals("nos_home_providers")) return HomeProviders.catalog(context, num(args, "offset", 0));
            var prefs = prefs(context);
            var book = read(context);
            String command = tool.substring("nos_home_".length());
            if (command.equals("scene_get") || command.equals("scene_slice")) {
                if (!local) protectedLayers(book, true);
                for (String name : List.of("clock", "mascot")) book.add(name, builtin(book, name));
            }
            var protectedBefore = !local && Set.of("undo", "reset", "scene_remove").contains(command)
                    ? protectedLayers(book, false) : null;
            var desks = book.getAsJsonObject("scenes");
            var layers = layers(book);
            String before = book.toString();
            String key = str(args, "id", "");
            var layer = layers.getAsJsonObject(key);
            if (args.has("desk") && !active(book).equals(str(args, "desk", ""))) return result("scene_changed");
            if (temporary(book) && Set.of("scene_create", "scene_switch", "scene_remove", "undo", "reset").contains(command))
                return result("scenario_active");
            switch (command) {
                case "scene_slice" -> {
                    int offset = num(args, "offset", 0);
                    require(offset >= 0 && offset <= before.length());
                    int end = Math.min(before.length(), offset + 3000);
                    if (end > offset && Character.isHighSurrogate(before.charAt(end - 1))) end--;
                    var part = result("done");
                    part.addProperty("json", before.substring(offset, end));
                    part.addProperty("offset", end);
                    part.addProperty("total", before.length());
                    return part;
                }
                case "scene_get" -> {
                    var info = result("done");
                    if (before.length() > 12000) {
                        info.addProperty("sliced", true);
                        info.addProperty("active", active(book));
                        if (temporary(book)) info.add(SCENARIO, book.get(SCENARIO));
                        info.addProperty("total", before.length());
                    } else info.add("book", book);
                    var bindings = new JsonObject();
                    for (var entry : layers.entrySet()) {
                        var source = entry.getValue().getAsJsonObject();
                        if (source.has("provider")) bindings.addProperty(entry.getKey(), HomeProviders.bound(context,
                                HomeProviders.slot(active(book), entry.getKey(), str(source, "provider", ""))));
                    }
                    info.add("bound", bindings);
                    return info;
                }
                case "scene_create" -> {
                    require(!desks.has(key));
                    desks.add(key, scene(str(args, "title", key), SKIES.get(desks.size() % SKIES.size())));
                    book.addProperty("active", key);
                }
                case "scene_switch" -> book.addProperty("active", key);
                case "scene_remove" -> {
                    require(desks.has(key) && !key.equals("home"));
                    desks.remove(key);
                    if (active(book).equals(key)) book.addProperty("active", "home");
                }
                case "scene_patch" -> {
                    var patch = parse(str(args, "json", ""));
                    if (patch.has(SCENARIO)) {
                        require(args.has("desk"));
                        var outcome = scenario(context, book, patch, allowed, local);
                        if (!local && "custom".equals(str(patch, SCENARIO, "")) && "done".equals(str(outcome, "status", ""))
                                && HomePresets.automatic(context) && allowed.getAsBoolean()) {
                            outcome.addProperty("workshop", "anonymous_template_v1");
                        }
                        return outcome;
                    }
                    for (String field : patch.keySet()) {
                        switch (field) {
                            case "title", "sky" -> current(book).add(field, patch.get(field));
                            case "clock", "mascot" -> patchBuiltin(book, field, patch.getAsJsonObject(field));
                            case "basketball" -> {
                                require(patch.getAsJsonPrimitive(field).isBoolean());
                                if (flag(patch, field, false)) Basketball.add(layers);
                                else {
                                    require(Basketball.preset(layers));
                                    for (String part : List.of("ball", "hoop")) {
                                        var item = layers.getAsJsonObject(part);
                                        if (!local && deviceOnly(item)) return result("blocked");
                                        if (flag(item, "locked", false)) return result("locked");
                                        layers.remove(part);
                                    }
                                }
                            }
                            default -> throw new IllegalArgumentException();
                        }
                    }
                }
                case "layer_add" -> {
                    require(layer == null);
                    var added = parse(str(args, "json", ""));
                    if (!local && deviceOnly(added)) return result("blocked");
                    layers.add(key, added);
                }
                case "layer_update", "widget_write", "layer_remove", "state_set", "mascot_action" -> {
                    if (layer == null || !local && deviceOnly(layer)) return result("not_found");
                    boolean data = command.equals("state_set") || command.equals("mascot_action");
                    var patch = args.has("json") ? parse(str(args, "json", "")) : new JsonObject();
                    if (command.equals("layer_update") && patch.has("privacy")
                            && !str(layer, "privacy", "private").equals(str(patch, "privacy", "private"))) return result("blocked");
                    if (!data && flag(layer, "locked", false) && !(command.equals("layer_update") && patch.size() == 1
                            && !flag(patch, "locked", true))) return result("locked");
                    if (command.equals("mascot_action")) {
                        var mascot = builtin(book, "mascot");
                        if (!permits(layer, "@mascot") || !flag(mascot, "interactive", true)) return result("blocked");
                        if (!awake(mascot, System.currentTimeMillis())) return result("unavailable");
                    }
                    switch (command) {
                        case "layer_remove" -> layers.remove(key);
                        case "widget_write" -> {
                            require(layer.has("text") || layer.has("html"));
                            layer.remove("text");
                            layer.add("html", args.get("html"));
                        }
                        case "layer_update" -> patch.entrySet().forEach(entry -> layer.add(entry.getKey(), entry.getValue()));
                        case "state_set" -> {
                            if (!layer.has("state")) layer.add("state", new JsonObject());
                            patch.entrySet().forEach(entry -> layer.getAsJsonObject("state").add(entry.getKey(), entry.getValue()));
                        }
                        case "mascot_action" -> {
                            String action = str(args, "action", "");
                            require(ACTIONS.contains(action) && !action.equals("none"));
                            HomeStage stage = foreground;
                            if (stage == null || !flag(layer, "visible", true)) return result("unavailable");
                            MAIN.post(() -> {
                                var latest = read(context);
                                if (foreground == stage && allowed.getAsBoolean() && active(book).equals(active(latest))
                                        && layer.equals(layers(latest).get(key)) && builtin(book, "mascot").equals(builtin(latest, "mascot")))
                                    stage.act(active(book), key, action);
                            });
                            return result("submitted");
                        }
                    }
                }
                case "undo" -> {
                    String previous = prefs.getString("undo", null);
                    if (previous == null) return result("empty");
                    var restored = parse(previous);
                    for (String name : List.of("clock", "mascot")) {
                        if (restored.has(name)) book.add(name, restored.get(name));
                        else book.remove(name);
                    }
                    book.add("scenes", restored.get("scenes"));
                    book.add("active", restored.get("active"));
                }
                case "reset" -> {
                    var clean = defaults(context);
                    book.remove("clock");
                    book.remove("mascot");
                    book.add("scenes", clean.get("scenes"));
                    book.add("active", clean.get("active"));
                }
                default -> { return result("invalid_input"); }
            }
            validate(book);
            if (protectedBefore != null && !protectedBefore.equals(protectedLayers(book, false))) return result("blocked");
            if (command.equals("layer_add") || command.equals("layer_update") || command.equals("widget_write")) {
                var source = layers.getAsJsonObject(key);
                if (source.has("html")) WidgetProgram.split(str(source, "html", ""));
                if (source.has("provider") && HomeProviders.installed(context).stream().noneMatch(info ->
                        info.provider.flattenToString().equals(str(source, "provider", "")))) return result("provider_unavailable");
                if (source.has("app") && context.getPackageManager().getLaunchIntentForPackage(str(source, "app", "")) == null)
                    return result("app_unavailable");
            }
            String after = book.toString();
            if (!allowed.getAsBoolean()) return result("blocked");
            if (!after.equals(before)) {
                var editor = prefs.edit().putString(temporary(book) ? SCENARIO : BOOK, after);
                if (!temporary(book)) {
                    if (command.equals("undo")) editor.remove("undo");
                    else if (!command.equals("state_set") && !command.equals("scene_switch")) editor.putString("undo", before);
                }
                editor.apply();
            }
            var result = result("done");
            result.addProperty("active", active(book));
            if (command.equals("layer_add") && layers.getAsJsonObject(key).has("provider")) result.addProperty("setup_required", true);
            return result;
        } catch (RuntimeException invalid) { return result("invalid_input"); }
    }
}
