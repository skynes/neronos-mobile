package net.skynes.neronos;

import com.f2p.neron.R;
import com.google.gson.JsonObject;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;

import static net.skynes.neronos.HomeScenes.*;

final class HomePresets {
    private static final String API = "https://api.github.com/repositories/1513754409/";
    private static final String CACHE = "workshop_v1";
    private static final String PRIVATE = "workshop_no_publish";
    private static final String CHECKED = "workshop_checked";
    private static final String PREFIX = "preset.";
    private static final int MAX_BYTES = 32768;
    private static final int MAX_PERSONAL_BYTES = 1024 * 1024;
    private static final int PERSONAL_PAGE = 12;
    private static final Set<String> PUBLIC_FIELDS = Set.of("text", "sport", "x", "y", "w", "h", "z", "action",
            "sources", "state", "interactions");

    private static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    static boolean automatic(Context context) {
        return !prefs(context).getBoolean(PRIVATE, false);
    }

    static void automatic(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(PRIVATE, !enabled).apply();
    }

    private static boolean playable(JsonObject preset) {
        for (var entry : preset.getAsJsonObject("layers").entrySet()) {
            var layer = entry.getValue().getAsJsonObject();
            if ("ball".equals(str(layer, "sport", "")) || "play".equals(str(layer, "action", ""))) return true;
        }
        return false;
    }

    static String checkWorkshop(Context context, BooleanSupplier allowed) {
        long age = System.currentTimeMillis() - prefs(context).getLong(CHECKED, 0);
        if (age >= 0 && age < 300_000) return "cached";
        try {
            String status = str(HomeWorkshop.refresh(context, allowed, HomePresets::fetch), "status", "");
            if (status.equals("done") || status.equals("current")) {
                prefs(context).edit().putLong(CHECKED, System.currentTimeMillis()).apply();
                return "online";
            }
        } catch (IOException | RuntimeException unavailable) { return "offline"; }
        return "offline";
    }

    private static String content(InputStream stream) throws IOException {
        byte[] data = stream.readNBytes(MAX_BYTES + 1);
        check(data.length <= MAX_BYTES);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void title(String value) {
        check(!value.isBlank() && value.length() <= 40 && !value.matches("(?s).*[\\p{Cc}\\p{Cf}].*"));
    }

    static JsonObject validateCatalog(String raw) {
        check(raw.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES);
        var catalog = parse(raw);
        check(catalog.keySet().equals(Set.of("format", "revision", "presets")) && catalog.get("format").toString().equals("1"));
        check(catalog.get("revision").toString().matches("[1-9][0-9]{0,8}"));
        var presets = catalog.getAsJsonObject("presets");
        check(presets.size() > 0 && presets.size() <= 16);
        validatePresets(presets);
        return catalog;
    }

    static void validatePresets(JsonObject presets) {
        for (var entry : presets.entrySet()) {
            String key = entry.getKey();
            check(key.matches("[a-z][a-z0-9_]{0,23}") && !key.startsWith("local_") && !key.equals("constructor") && !key.equals("prototype"));
            var page = entry.getValue().getAsJsonObject();
            var book = args("active", "home");
            var scenes = new JsonObject();
            scenes.add("home", page);
            book.add("scenes", scenes);
            title(str(page, "title", ""));
            var layers = layers(book);
            check(layers.size() > 0);
            for (var item : layers.entrySet()) {
                var layer = item.getValue().getAsJsonObject();
                check(PUBLIC_FIELDS.containsAll(layer.keySet()));
                check(layer.has("sport") || layer.has("text"));
                check(Set.of("none", "play").contains(str(layer, "action", "none")));
                if (layer.has("state")) {
                    var state = layer.getAsJsonObject("state");
                    check(state.size() == 1 && state.has("stars") && state.get("stars").toString().equals("0"));
                }
                if (layer.has("interactions")) for (var target : layer.getAsJsonArray("interactions"))
                    check(target.getAsString().equals("@mascot") || layers.has(target.getAsString()));
            }
            validate(book);
        }
    }

    static JsonObject catalog(Context context) throws IOException {
        JsonObject bundled;
        try (var stream = context.getResources().openRawResource(R.raw.home_presets)) {
            bundled = validateCatalog(content(stream));
        }
        String saved = prefs(context).getString(CACHE, null);
        if (saved != null) {
            try {
                var cached = validateCatalog(saved);
                if (num(cached, "revision", 0) > num(bundled, "revision", 0)) return cached;
            } catch (RuntimeException invalid) { return bundled; }
        }
        return bundled;
    }

    private static String fetch(String path) throws IOException {
        var connection = (HttpsURLConnection) new URL(API + path).openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", path.startsWith("contents/") ? "application/vnd.github.raw+json" : "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "Neron-Workshop/1");
            int status = connection.getResponseCode();
            if (status == 404 && path.startsWith("contents/catalog/v2/index.json?")) return null;
            if (status != 200) throw new IOException();
            try (var stream = connection.getInputStream()) { return content(stream); }
        } finally { connection.disconnect(); }
    }

    static JsonObject install(Context context, String raw, BooleanSupplier allowed) throws IOException {
        var next = validateCatalog(raw);
        synchronized (HomeScenes.class) {
            var previous = catalog(context);
            int revision = num(next, "revision", 0);
            if (!allowed.getAsBoolean()) return result("blocked");
            if (revision <= num(previous, "revision", 0)) return result(previous.equals(next) ? "current" : "revision_conflict");
            prefs(context).edit().putString(CACHE, raw).apply();
            var reply = result("done");
            reply.addProperty("revision", revision);
            return reply;
        }
    }

    static JsonObject local(Context context, String desk, String action, String value) {
        var request = args("desk", desk);
        request.addProperty("action", action);
        request.addProperty("value", value);
        return call(context, request, () -> true);
    }

    static JsonObject call(Context context, JsonObject request, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return result("blocked");
        try {
            String action = str(request, "action", "");
            String value = str(request, "value", "").trim();
            if (action.equals("private") && value.isEmpty()) {
                automatic(context, false);
                return result("done");
            }
            if (action.equals("refresh")) return HomeWorkshop.refresh(context, allowed, HomePresets::fetch);
            boolean discover = action.equals("discover");
            boolean listing = action.equals("list");
            boolean games = discover && (value.equals("games") || value.startsWith("games:"));
            boolean more = (listing || discover) && value.matches("(page|games):[1-9][0-9]{0,8}:[1-9][0-9]{0,8}");
            boolean personal = listing && value.matches("mine:[1-9][0-9]{0,5}");
            if ((discover || listing) && !more && !personal && !value.isEmpty() && !(games && value.equals("games"))) return result("invalid_input");
            if (listing && value.startsWith("games:")) return result("invalid_input");
            String source = discover && !more ? checkWorkshop(context, allowed) : null;
            int number = more ? Integer.parseInt(value.split(":")[2]) : 1;
            var snapshot = HomeWorkshop.current(context);
            if (more) {
                if (snapshot == null || snapshot.revision() != Integer.parseInt(value.split(":")[1])) return result("revision_conflict");
                source = HomeWorkshop.load(context, snapshot, number, allowed, HomePresets::fetch);
                if (!Set.of("online", "cached").contains(source)) return result(source);
            }
            synchronized (HomeScenes.class) {
                var book = read(context);
                if (!discover && !action.equals("list") && !active(book).equals(str(request, "desk", ""))) return result("scene_changed");
                var store = prefs(context);
                if (!java.util.Objects.equals(snapshot, HomeWorkshop.current(context))) return result("revision_conflict");
                var mine = new java.util.TreeMap<String, String>();
                if (!discover) for (var entry : store.getAll().entrySet()) {
                    if (entry.getKey().startsWith(PREFIX)) mine.put(entry.getKey().substring(PREFIX.length()), (String) entry.getValue());
                }
                var response = result("done");
                response.addProperty("active", active(book));
                if (!allowed.getAsBoolean()) return result("blocked");
                switch (action) {
                    case "discover", "list" -> {
                        var titles = new JsonObject();
                        int personalPage = personal ? Integer.parseInt(value.substring(5)) : 1;
                        if (listing && number == 1) {
                            mine.entrySet().stream().skip((long) (personalPage - 1) * PERSONAL_PAGE).limit(PERSONAL_PAGE)
                                    .forEach(entry -> titles.add(entry.getKey(), parse(entry.getValue()).get("title")));
                            if (mine.size() > personalPage * PERSONAL_PAGE) response.addProperty("nextMine", "mine:" + (personalPage + 1));
                            if (personalPage > 1) response.addProperty("previousMine", personalPage == 2 ? "" : "mine:" + (personalPage - 1));
                        }
                        var legacy = snapshot == null ? catalog(context) : null;
                        var shared = snapshot == null ? legacy.getAsJsonObject("presets") : HomeWorkshop.cached(context, snapshot, number);
                        if (!personal) for (var entry : shared.entrySet()) {
                            var page = entry.getValue().getAsJsonObject();
                            if (!games || playable(page)) titles.add(entry.getKey(), page.get("title"));
                        }
                        if (!personal && snapshot != null) {
                            String prefix = (games ? "games:" : "page:") + snapshot.revision() + ":";
                            if (number < snapshot.pages()) response.addProperty("next", prefix + (number + 1));
                            if (number > 1) response.addProperty("previous", prefix + (number - 1));
                            response.addProperty("page", number);
                            response.addProperty("pages", snapshot.pages());
                        }
                        if (discover) response.addProperty("source", source);
                        response.add("presets", titles);
                        response.addProperty("revision", snapshot == null ? num(legacy, "revision", 0) : snapshot.revision());
                        if (temporary(book)) response.add(SCENARIO, book.get(SCENARIO));
                    }
                    case "save" -> {
                        if (!temporary(book)) return result("no_scenario");
                        title(value);
                        var page = current(book).deepCopy();
                        page.addProperty("title", value);
                        check(layers(book).size() > 0);
                        for (var item : layers(book).entrySet()) {
                            var layer = item.getValue().getAsJsonObject();
                            if (deviceOnly(layer) || layer.has("until")) return result("not_portable");
                        }
                        String key = "local_" + UUID.randomUUID().toString().substring(0, 18);
                        check(!mine.containsKey(key));
                        check(page.toString().length() <= 46000);
                        long occupied = mine.values().stream().mapToLong(raw -> raw.getBytes(StandardCharsets.UTF_8).length).sum();
                        if (occupied + page.toString().getBytes(StandardCharsets.UTF_8).length > MAX_PERSONAL_BYTES) return result("library_full");
                        if (!allowed.getAsBoolean()) return result("blocked");
                        store.edit().putString(PREFIX + key, page.toString()).apply();
                        response.addProperty("id", key);
                    }
                    case "start" -> {
                        var page = mine.containsKey(value) ? parse(mine.get(value)) : snapshot == null
                                ? catalog(context).getAsJsonObject("presets").getAsJsonObject(value) : HomeWorkshop.find(context, snapshot, value);
                        if (page == null) return result("not_found");
                        var patch = page.deepCopy();
                        patch.addProperty(SCENARIO, "custom");
                        return scenario(context, book, patch, allowed, false);
                    }
                    case "remove" -> {
                        if (!mine.containsKey(value)) return result("not_found");
                        store.edit().remove(PREFIX + value).apply();
                    }
                    default -> { return result("invalid_input"); }
                }
                return response;
            }
        } catch (IOException unavailable) { return result("unavailable"); }
        catch (RuntimeException invalid) { return result("invalid_input"); }
    }
}
