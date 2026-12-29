package com.f2p.neron.classes.device;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.f2p.neron.classes.device.HandsScenario.status;

final class HandsRecipe {
    private static final String STORE = "hands_recipes_v1";
    private static final long COOLDOWN = 60_000L;

    record Draft(String phrase, String target, String revision, List<String> steps, List<String> screens, String lastScreen) {}

    static String phrase(String raw) {
        if (!HandsScenario.safe(raw, 96)) return "";
        String text = raw.toLowerCase(Locale.ROOT).replaceAll(" +", " ")
                .replaceFirst("^(нерон|neron),? ", "").replaceFirst("[.!]$", "");
        return text.matches("[\\p{L}0-9]+(?:[ -][\\p{L}0-9]+)*") ? text : "";
    }

    static String fingerprint(HandsTree tree) {
        return fingerprint(tree, false);
    }

    static String navigation(HandsTree tree) { return "nav2:" + fingerprint(tree, true); }

    static boolean matches(HandsTree tree, JSONArray screens, int index) {
        String expected = screens.optString(index);
        if (expected.startsWith("nav2:")) return index < screens.length() - 1 && expected.equals(navigation(tree));
        return expected.equals(fingerprint(tree));
    }

    private static String fingerprint(HandsTree tree, boolean navigation) {
        var rows = new JSONArray();
        for (var item : tree.snapshot.items()) {
            String text = item.text();
            if (navigation && !item.click() && !item.edit() && item.description().isEmpty()
                    && item.role().startsWith("android.widget.TextClock:")
                    && text.matches("(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?")) text = "#clock";
            rows.put(new JSONArray().put(item.id()).put(text).put(item.description()).put(item.role())
                    .put(item.parent()).put(item.enabled()).put(item.selected()).put(item.checked()));
        }
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(rows.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(bytes, Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    private static boolean authorized(JSONObject data) {
        var background = data.optJSONObject("background");
        return background != null && background.has("authorization");
    }

    static void removeAuthorized(Context app) {
        var prefs = store(app);
        var editor = prefs.edit();
        for (var entry : prefs.getAll().entrySet()) {
            try {
                if (authorized(new JSONObject(entry.getValue().toString()))) editor.remove(entry.getKey());
            } catch (org.json.JSONException invalid) { continue; }
        }
        editor.commit();
    }

    static void clear(Context context) {
        RecipeHandoff.cancel(null);
        store(context).edit().clear().commit();
        RecipeCompatibility.clear(context);
    }

    static JsonObject manage(Context context, String scope, String grant, String operation, String phrase, Draft draft) throws Exception {
        return manage(context, scope, grant, operation, phrase, draft, null);
    }

    static JsonObject manage(Context context, String scope, String grant, String operation, String phrase, Draft draft,
                             RecipeProvider.Offer offer) throws Exception {
        return manage(context, scope, grant, operation, phrase, draft, offer, -1);
    }

    static JsonObject manage(Context context, String scope, String grant, String operation, String phrase, Draft draft,
                             RecipeProvider.Offer offer, int isolatedUid) throws Exception {
        return manage(context, scope, grant, operation, phrase, draft, offer, isolatedUid, null);
    }

    static JsonObject manage(Context context, String scope, String grant, String operation, String phrase, Draft draft,
                             RecipeProvider.Offer offer, int isolatedUid, String handoffScreen) throws Exception {
        synchronized (RemoteAccess.class) {
            if (grant == null || !grant.equals(RemoteAccess.fullGrant(context))) return status("blocked");
            var prefs = store(context);
            String prefix = scope + "/";
            if (operation.equals("list") && phrase.isEmpty()) {
                var entries = new JsonArray();
                for (var entry : prefs.getAll().entrySet()) {
                    if (!entry.getKey().startsWith(prefix)) continue;
                    var data = new JSONObject((String) entry.getValue());
                    var row = new JsonObject();
                    row.addProperty("phrase", entry.getKey().substring(prefix.length()));
                    row.addProperty("app", data.getString("target"));
                    row.addProperty("suspended", data.optBoolean("pending"));
                    row.addProperty("background", data.has("background") || data.has("isolatedUid"));
                    row.addProperty("isolated", data.has("isolatedUid"));
                    row.addProperty("mode", mode(data));
                    entries.add(row);
                }
                var result = status("listed");
                result.add("recipes", entries);
                return result;
            }
            if (phrase.isEmpty() || !phrase.equals(phrase(phrase))) return status("blocked");
            String key = prefix + phrase;
            if (operation.equals("delete")) {
                if (!prefs.contains(key)) return status("recipe_missing");
                RecipeHandoff.cancel(key);
                return status(prefs.edit().remove(key).commit() ? "deleted" : "storage_error");
            }
            if (!operation.equals("save") || draft == null || !phrase.equals(draft.phrase)) return status("blocked");
            if (prefs.contains(key)) return status("name_exists");
            if (prefs.getAll().size() >= 32) return status("recipe_limit");
            if (!draft.revision.equals(HandsScenario.revision(context, draft.target))) return status("app_changed");
            var data = new JSONObject().put("target", draft.target).put("revision", draft.revision)
                    .put("steps", new JSONArray(draft.steps)).put("screens", new JSONArray(draft.screens));
            if (offer != null && offer.authorization() != null) {
                if (!offer.authorization().equals(NeronAuth.current(context)) || !draft.steps.isEmpty()
                        || !draft.screens.isEmpty() || isolatedUid != -1 || handoffScreen != null) return status("blocked");
            } else if (draft.steps.isEmpty()) return status("blocked");
            if (offer != null) data.put("background", offer.approval());
            if (handoffScreen != null) {
                if (isolatedUid < 10000 || handoffScreen.isBlank()) return status("blocked");
                data.put("handoffScreen", handoffScreen);
            }
            if (isolatedUid != -1) {
                if (offer != null || isolatedUid < 10000 || context.getPackageManager().getPackageUid(draft.target, 0) != isolatedUid)
                    return status("blocked");
                data.put("isolatedUid", isolatedUid);
            }
            return status(prefs.edit().putString(key, data.toString()).commit() ? "saved" : "storage_error");
        }
    }

    static JsonObject run(HandsService service, String scope, String grant, String phrase, BooleanSupplier allowed) throws Exception {
        return execute(service, service, scope, grant, phrase, allowed);
    }

    static JsonObject background(Context app, String scope, JsonObject args, BooleanSupplier active) {
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null || !active.getAsBoolean() || !scope.matches("[a-f0-9]{64}") || args == null || args.size() != 1
                || !args.has("phrase") || !args.get("phrase").isJsonPrimitive() || !args.getAsJsonPrimitive("phrase").isString())
            return status("blocked");
        String command = phrase(args.get("phrase").getAsString());
        if (command.isEmpty()) return status("blocked");
        try { return execute(app, null, scope, grant, command, active); }
        catch (Exception unavailable) { return status("unknown"); }
    }

    private static String mode(JSONObject data) {
        if (authorized(data)) return "neron_auth";
        return data.has("handoffScreen") ? "assisted" : data.has("isolatedUid") ? "isolated"
                : data.has("background") ? "delegated" : "visible";
    }

    private static void transferred(Context app, String scope, String key, String pending) {
        synchronized (RemoteAccess.class) {
            var prefs = store(app);
            if (!pending.equals(prefs.getString(key, null))) return;
            try {
                var data = new JSONObject(pending);
                data.remove("attempt");
                data.put("pending", false).put("until", System.currentTimeMillis() + COOLDOWN);
                if (prefs.edit().putString(key, data.toString()).commit())
                    RecipeCompatibility.record(app, scope, data.getString("target"), data.getString("revision"),
                            "assisted", status("transferred"));
            } catch (org.json.JSONException invalid) { return; }
        }
    }

    private static JsonObject execute(Context app, HandsService service, String scope, String grant, String phrase,
                                      BooleanSupplier allowed) throws Exception {
        var prefs = store(app);
        String key = scope + "/" + phrase;
        String original = prefs.getString(key, null);
        if (original == null) return status("recipe_missing");
        var data = new JSONObject(original);
        boolean auth = authorized(data);
        if (auth && (service != null || data.has("isolatedUid"))) return status("background_only");
        if (data.has("handoffScreen") && (service != null || !data.has("isolatedUid"))) return status("background_only");
        if (RecipeHandoff.busy()) return status("busy");
        if (service == null && data.has("background") == data.has("isolatedUid")) return status("background_not_approved");
        if (data.optBoolean("pending")) return status("review_required");
        if (data.optLong("until") > System.currentTimeMillis()) return status("cooldown");
        String target = data.getString("target"), revision = data.getString("revision");
        if (target.equals(app.getPackageName()) || !revision.equals(HandsScenario.revision(app, target)))
            return status("app_changed");
        if (data.has("isolatedUid") && app.getPackageManager().getPackageUid(target, 0) != data.getInt("isolatedUid"))
            return status("app_changed");
        var plan = HandsScenario.parse(data.getJSONArray("steps"));
        var screens = data.getJSONArray("screens");
        if (auth) {
            if (screens.length() != 0 || data.getJSONArray("steps").length() != 0) return status("blocked");
        } else if (plan == null || plan.input() || screens.length() * 2 != plan.steps().size()) return status("blocked");
        for (int index = 0; index < screens.length(); index++) {
            if (!plan.steps().get(index * 2).op().equals("tap") || !plan.steps().get(index * 2 + 1).op().equals("wait"))
                return status("blocked");
        }
        String pending = data.put("pending", true).put("attempt", java.util.UUID.randomUUID().toString()).toString();
        synchronized (RemoteAccess.class) {
            if (!grant.equals(RemoteAccess.fullGrant(app)) || !original.equals(prefs.getString(key, null))) return status("blocked");
            if (!prefs.edit().putString(key, pending).commit()) return status("storage_error");
        }
        JsonObject result = status("unknown");
        try {
            BooleanSupplier valid = () -> {
                try {
                    return pending.equals(prefs.getString(key, null)) && grant.equals(RemoteAccess.fullGrant(app))
                            && revision.equals(HandsScenario.revision(app, target));
                } catch (Exception unavailable) { return false; }
            };
            BooleanSupplier live = () -> allowed.getAsBoolean() && valid.getAsBoolean();
            if (service != null) result = service.playRecipe(scope, target, grant, allowed, plan, screens, valid);
            else if (data.has("isolatedUid")) {
                var request = data.has("handoffScreen") ? new RecipeHandoff.Request(key, data.getString("handoffScreen"),
                        valid, () -> transferred(app, scope, key, pending)) : null;
                result = HandsService.playIsolated(target, data.getInt("isolatedUid"), revision, plan, screens, live, request);
            }
            else result = RecipeProvider.repeat(app, target, data.getJSONObject("background"), live);
        } finally {
            synchronized (RemoteAccess.class) {
                if (pending.equals(prefs.getString(key, null))) {
                    String outcome = result.get("status").getAsString();
                    if (outcome.equals("completed") || outcome.equals("done")) {
                        data.remove("attempt");
                        data.put("pending", false).put("until", System.currentTimeMillis() + COOLDOWN);
                        prefs.edit().putString(key, data.toString()).commit();
                    } else if (!outcome.equals("unknown") && !outcome.equals("owner_required")
                            && (!result.has("dispatched") || result.get("dispatched").getAsInt() == 0)) {
                        prefs.edit().putString(key, original).commit();
                    } else result.addProperty("suspended", true);
                    RecipeCompatibility.record(app, scope, target, revision,
                            service != null ? "visible" : mode(data), result);
                }
            }
        }
        return result;
    }

    static JsonObject replay(HandsScenario.Plan plan, JSONArray screens, HandsTree initial,
                             Supplier<HandsTree> read, HandsScenario.Action click) {
        class Guard implements HandsScenario.Action {
            int next;
            boolean changed;
            @Override public boolean marker(HandsTree tree, String key) { return tree.unique(key, false) >= 0; }
            @Override public boolean unchanged(HandsTree previous, HandsTree fresh) {
                if (previous.snapshot.equals(fresh.snapshot)) return true;
                return next < screens.length() - 1 && screens.optString(next).startsWith("nav2:")
                        && previous.snapshot.window() == fresh.snapshot.window() && previous.bounds.equals(fresh.bounds)
                        && matches(previous, screens, next) && matches(fresh, screens, next);
            }
            @Override
            public boolean perform(HandsTree tree, int index, boolean fill) {
                if (fill || !matches(tree, screens, next)) {
                    changed = true;
                    return false;
                }
                next++;
                return click.perform(tree, index, false);
            }
        }
        var guard = new Guard();
        var result = HandsScenario.run(plan, initial, "", read, guard);
        if (guard.changed) result.addProperty("status", "screen_changed");
        return result;
    }
}
