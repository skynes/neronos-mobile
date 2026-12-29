package net.skynes.neronos;

import android.content.Context;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static net.skynes.neronos.HomeScenes.*;

final class HomeWorkshop {
    private static final String INDEX = "workshop_v2_index";
    private static final String PAGE = "workshop_v2_page_";
    private static final int SIZE = 8;

    interface Reader {
        String get(String path) throws IOException;
    }

    record Snapshot(int revision, int count, String sha) {
        int pages() { return (count - 1) / SIZE + 1; }
        String path(int page) { return "contents/catalog/v2/" + page + ".json?ref=" + sha; }
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    private static int positive(JsonObject data, String name) {
        check(data.get(name).toString().matches("[1-9][0-9]{0,8}"));
        return data.get(name).getAsInt();
    }

    private static Snapshot snapshot(JsonObject index, String sha) {
        check(sha.matches("[0-9a-f]{40}") && index.keySet().equals(Set.of("format", "revision", "count", "pageSize")));
        check(positive(index, "format") == 2 && positive(index, "pageSize") == SIZE);
        return new Snapshot(positive(index, "revision"), positive(index, "count"), sha);
    }

    static Snapshot current(Context context) {
        String raw = prefs(context).getString(INDEX, null);
        if (raw == null) return null;
        var index = parse(raw);
        return snapshot(index, index.remove("sha").getAsString());
    }

    static JsonObject validatePage(Snapshot version, int number, String raw) {
        check(number > 0 && number <= version.pages() && raw.getBytes(StandardCharsets.UTF_8).length <= 32768);
        var page = parse(raw);
        check(page.keySet().equals(Set.of("format", "page", "presets")) && positive(page, "format") == 2
                && positive(page, "page") == number);
        var presets = page.getAsJsonObject("presets");
        check(presets.size() == Math.min(SIZE, version.count - (number - 1) * SIZE));
        HomePresets.validatePresets(presets);
        return presets;
    }

    static JsonObject refresh(Context context, BooleanSupplier allowed, Reader reader) throws IOException {
        if (!allowed.getAsBoolean()) return result("blocked");
        String sha = str(parse(reader.get("git/ref/heads/main")).getAsJsonObject("object"), "sha", "");
        check(sha.matches("[0-9a-f]{40}"));
        String raw = reader.get("contents/catalog/v2/index.json?ref=" + sha);
        if (raw == null) {
            if (current(context) != null) return result("revision_conflict");
            return HomePresets.install(context, reader.get("contents/catalog.json?ref=" + sha), allowed);
        }
        var index = parse(raw);
        var version = snapshot(index, sha);
        var before = current(context);
        if (before != null && before.equals(version)) return result("current");
        String first = reader.get(version.path(1));
        validatePage(version, 1, first);
        synchronized (HomeScenes.class) {
            if (!allowed.getAsBoolean()) return result("blocked");
            var previous = current(context);
            if (previous != null && version.revision <= previous.revision) {
                boolean same = version.revision == previous.revision && version.count == previous.count
                        && first.equals(prefs(context).getString(PAGE + 1, null));
                return result(same ? "current" : "revision_conflict");
            }
            if (previous == null && version.revision < num(HomePresets.catalog(context), "revision", 0)) return result("revision_conflict");
            index.addProperty("sha", sha);
            var store = prefs(context);
            var editor = store.edit();
            for (String key : store.getAll().keySet()) if (key.startsWith(PAGE)) editor.remove(key);
            editor.putString(INDEX, index.toString()).putString(PAGE + 1, first).apply();
            var reply = result("done");
            reply.addProperty("revision", version.revision);
            return reply;
        }
    }

    static String load(Context context, Snapshot version, int number, BooleanSupplier allowed, Reader reader) throws IOException {
        check(number > 0 && number <= version.pages());
        if (!allowed.getAsBoolean()) return "blocked";
        if (prefs(context).contains(PAGE + number)) return "cached";
        String raw = reader.get(version.path(number));
        var page = validatePage(version, number, raw);
        synchronized (HomeScenes.class) {
            if (!allowed.getAsBoolean()) return "blocked";
            if (!version.equals(current(context))) return "revision_conflict";
            var store = prefs(context);
            var editor = store.edit();
            for (var entry : store.getAll().entrySet()) {
                if (!entry.getKey().startsWith(PAGE)) continue;
                int cached = Integer.parseInt(entry.getKey().substring(PAGE.length()));
                if (cached == number) continue;
                var saved = parse((String) entry.getValue()).getAsJsonObject("presets");
                check(java.util.Collections.disjoint(saved.keySet(), page.keySet()));
                if (cached != 1 && Math.abs(number - cached) > 1) editor.remove(entry.getKey());
            }
            editor.putString(PAGE + number, raw).apply();
        }
        return "online";
    }

    static JsonObject cached(Context context, Snapshot version, int number) {
        return validatePage(version, number, prefs(context).getString(PAGE + number, ""));
    }

    static JsonObject find(Context context, Snapshot version, String id) {
        for (var entry : prefs(context).getAll().entrySet()) {
            if (!entry.getKey().startsWith(PAGE)) continue;
            int number = Integer.parseInt(entry.getKey().substring(PAGE.length()));
            var found = validatePage(version, number, (String) entry.getValue()).getAsJsonObject(id);
            if (found != null) return found;
        }
        return null;
    }
}
