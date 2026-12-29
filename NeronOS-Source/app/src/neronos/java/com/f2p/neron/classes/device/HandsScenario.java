package com.f2p.neron.classes.device;

import android.content.Context;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class HandsScenario {
    static final String STORE = "hands_scenarios_v1";
    record Step(String op, String key, String label) {}
    record Plan(List<Step> steps, String source, boolean input) {}
    interface Action {
        boolean perform(HandsTree tree, int index, boolean fill);
        default boolean unchanged(HandsTree previous, HandsTree fresh) { return fresh.snapshot.equals(previous.snapshot); }
        default boolean marker(HandsTree tree, String key) { return tree.contains(key); }
    }

    static JsonObject status(String value) {
        var result = new JsonObject();
        result.addProperty("status", value);
        return result;
    }

    static boolean safe(String value, int limit) {
        return value.length() <= limit && !value.isBlank() && value.equals(value.strip())
                && value.codePoints().noneMatch(point -> Character.isISOControl(point) || Character.getType(point) == Character.FORMAT
                || Character.getType(point) == Character.LINE_SEPARATOR || Character.getType(point) == Character.PARAGRAPH_SEPARATOR);
    }

    static Plan parse(JSONArray raw) {
        if (raw.length() < 1 || raw.length() > 12) return null;
        var steps = new ArrayList<Step>();
        boolean input = false, needsWait = false;
        for (int index = 0; index < raw.length(); index++) {
            if (!(raw.opt(index) instanceof String line) || !safe(line, 192)) return null;
            String[] parts = line.split(":", 3);
            if (parts.length < 2 || !safe(parts[1], 128)) return null;
            String op = parts[0];
            if (needsWait && !op.equals("wait")) return null;
            needsWait = false;
            if (!op.equals("wait") && !parts[1].matches("[A-Za-z_][A-Za-z0-9_]{0,127}")) return null;
            if (op.equals("tap") || op.equals("check")) {
                if (parts.length != 3 || !safe(parts[2], 128)) return null;
                if (op.equals("tap")) { needsWait = true; }
            } else {
                if (parts.length != 2) return null;
                if (op.equals("fill") && !input) { input = true; }
                else if (!op.equals("read") && !op.equals("wait")) return null;
            }
            steps.add(new Step(op, parts[1], parts.length == 3 ? parts[2] : ""));
        }
        return needsWait ? null : new Plan(List.copyOf(steps), raw.toString(), input);
    }

    static String revision(Context context, String target) throws Exception {
        var info = context.getPackageManager().getPackageInfo(target, 0);
        return info.getLongVersionCode() + ":" + info.firstInstallTime + ":" + info.lastUpdateTime;
    }

    static JsonObject manage(Context context, String scope, String target, String grant, JSONObject args) throws Exception {
        return manage(context, scope, target, grant, args, new JsonObject());
    }

    static JsonObject manage(Context context, String scope, String target, String grant, JSONObject args, JsonObject fields) throws Exception {
        synchronized (RemoteAccess.class) {
            return edit(context, scope, target, grant, args, fields);
        }
    }

    private static JsonObject edit(Context context, String scope, String target, String grant, JSONObject args, JsonObject fields) throws Exception {
        if (!grant.equals(RemoteAccess.fullGrant(context)) || !(args.opt("operation") instanceof String op)
                || !(args.opt("name") instanceof String name) || !(args.opt("steps") instanceof JSONArray steps)) return status("blocked");
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        String prefix = scope + "/" + target + "/";
        if (!op.equals("save") && steps.length() != 0) return status("blocked");
        if (op.equals("list") && name.isEmpty()) {
            var names = new JsonArray();
            for (String key : prefs.getAll().keySet()) if (key.startsWith(prefix)) names.add(key.substring(prefix.length()));
            var result = status("listed");
            result.add("names", names);
            return result;
        }
        if (!name.matches("[a-z][a-z0-9_]{0,31}")) return status("blocked");
        String key = prefix + name;
        if (op.equals("save")) {
            if (parse(steps) == null) return status("invalid_steps");
            if (prefs.contains(key)) return status("name_exists");
            if (prefs.getAll().size() >= 64) return status("scenario_limit");
            String data = new JSONObject().put("revision", revision(context, target)).put("steps", steps)
                    .put("fields", new JSONObject(fields.toString())).toString();
            return status(prefs.edit().putString(key, data).commit() ? "saved" : "storage_error");
        }
        if (!prefs.contains(key)) return status("scenario_missing");
        if (op.equals("delete")) return status(prefs.edit().remove(key).commit() ? "deleted" : "storage_error");
        if (!op.equals("show")) return status("blocked");
        var data = new JSONObject(prefs.getString(key, ""));
        var result = status(data.getString("revision").equals(revision(context, target)) ? "ready" : "app_changed");
        result.add("steps", com.google.gson.JsonParser.parseString(data.getJSONArray("steps").toString()));
        return result;
    }

    static boolean updatable(String previous, String current) {
        String[] before = previous.split(":", -1), after = current.split(":", -1);
        try {
            return before.length == 3 && after.length == 3 && before[1].equals(after[1])
                    && Long.parseLong(before[1]) > 0 && Long.parseLong(after[0]) >= Long.parseLong(before[0])
                    && Long.parseLong(after[2]) >= Long.parseLong(before[2]);
        } catch (NumberFormatException invalid) { return false; }
    }

    static JsonObject runSaved(Context context, String scope, String target, String grant, String name, String input,
                               HandsTree initial, BooleanSupplier live, Supplier<HandsTree> read, Action action) throws Exception {
        if (!name.matches("[a-z][a-z0-9_]{0,31}") || !grant.equals(RemoteAccess.fullGrant(context))) return status("blocked");
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        String key = scope + "/" + target + "/" + name;
        String original = prefs.getString(key, null);
        if (original == null) return status("scenario_missing");
        var data = new JSONObject(original);
        String previous = data.getString("revision"), current = revision(context, target);
        boolean repairing = !previous.equals(current);
        if (repairing && !updatable(previous, current)) return status("app_changed");
        var steps = data.getJSONArray("steps");
        var plan = parse(steps);
        if (plan == null || (plan.input ? !safe(input, 256) : !input.isEmpty())) return status("blocked");
        BooleanSupplier valid = () -> {
            try {
                return live.getAsBoolean() && grant.equals(RemoteAccess.fullGrant(context))
                        && original.equals(prefs.getString(key, null)) && current.equals(revision(context, target));
            } catch (Exception unavailable) { return false; }
        };
        var fields = com.google.gson.JsonParser.parseString(data.optString("fields", "{}")).getAsJsonObject();
        int known = fields.size();
        var result = run(plan, initial, input, () -> valid.getAsBoolean() ? read.get() : null,
                (tree, index, fill) -> valid.getAsBoolean() && action.perform(tree, index, fill), repairing ? steps : null, fields);
        if (!repairing && fields.size() == known) return result;
        if (repairing) result.addProperty("repaired", false);
        if (!result.get("status").getAsString().equals("completed")) return result;
        synchronized (RemoteAccess.class) {
            if (!valid.getAsBoolean()) {
                result.remove("values");
                result.addProperty("status", "unknown");
                return result;
            }
            String updated = data.put("revision", current).put("fields", new JSONObject(fields.toString())).toString();
            boolean saved = prefs.edit().putString(key, updated).commit();
            if (repairing) result.addProperty("repaired", saved);
        }
        return result;
    }

    private static int replacement(HandsTree tree, Step step) {
        int found = -1;
        var items = tree.snapshot.items();
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            if (step.key.equals(item.id())) return -1;
            if (!step.label.equals(item.text()) && !step.label.equals(item.description())) continue;
            if (found >= 0 || item.edit() || !item.enabled() || !item.id().matches("[A-Za-z_][A-Za-z0-9_]{0,127}")
                    || tree.unique(item.id(), false) != index) return -1;
            found = index;
        }
        return found;
    }

    static JsonObject run(Plan plan, HandsTree initial, String input, Supplier<HandsTree> read, Action action) {
        return run(plan, initial, input, read, action, null, new JsonObject());
    }

    private static JsonObject run(Plan plan, HandsTree initial, String input, Supplier<HandsTree> read, Action action,
                                  JSONArray repairs, JsonObject fields) {
        var result = status("stopped");
        var values = new JsonArray();
        long deadline = System.nanoTime() + 5_500_000_000L;
        HandsTree current = initial;
        HandsTree beforeTap = null;
        int dispatched = 0;
        result.addProperty("dispatched", 0);
        try {
            for (int index = 0; index < plan.steps.size(); index++) {
                result.addProperty("step", index + 1);
                Step step = plan.steps.get(index);
                boolean wait = step.op.equals("wait"), fill = step.op.equals("fill");
                Step next = index + 1 < plan.steps.size() ? plan.steps.get(index + 1) : null;
                boolean fieldMarker = wait && next != null && next.key.equals(step.key)
                        && (next.op.equals("read") || next.op.equals("fill"));
                var hint = fields.get(Integer.toString(index));
                String signature = hint == null ? null : hint.getAsString();
                String key = step.key;
                long until = Math.min(deadline, System.nanoTime() + 1_500_000_000L);
                boolean sent = false;
                while (true) {
                    var fresh = read.get();
                    if (fresh == null) return result;
                    if (System.nanoTime() >= until) {
                        if (repairs != null && wait && (signature != null || fieldMarker))
                            HandsFields.clarify(result, fresh, fieldMarker ? next : step, signature);
                        return result;
                    }
                    if (!wait && !sent && !action.unchanged(current, fresh)) return result;
                    current = fresh;
                    if (repairs != null && signature != null && !sent && step.label.isEmpty()) {
                        int match = HandsFields.resolve(fresh, step.key, signature);
                        if (match < 0) {
                            if (wait) { Thread.sleep(60); continue; }
                            HandsFields.clarify(result, fresh, step, signature);
                            return result;
                        }
                        key = fresh.snapshot.items().get(match).id();
                        if (wait && beforeTap != null && beforeTap.contains(key)) return result;
                        if (!key.equals(step.key)) {
                            repairs.put(index, step.op + ":" + key);
                            if (parse(repairs) == null) return result;
                        }
                    }
                    if (wait) {
                        if (action.marker(fresh, key)) {
                            if (hint == null && fieldMarker) HandsFields.remember(fields, index, fresh, key);
                            beforeTap = null;
                            break;
                        }
                    } else {
                        int field = fresh.unique(key, false);
                        if (field < 0 && repairs != null && !step.label.isEmpty()) {
                            field = replacement(fresh, step);
                            if (field < 0) return result;
                            repairs.put(index, step.op + ":" + fresh.snapshot.items().get(field).id() + ":" + step.label);
                            if (parse(repairs) == null) return result;
                        }
                        if (field < 0) {
                            if (repairs != null && !sent) HandsFields.clarify(result, fresh, step, signature);
                            return result;
                        }
                        if (hint == null && !sent && step.label.isEmpty()) HandsFields.remember(fields, index, fresh, key);
                        var item = fresh.snapshot.items().get(field);
                        if (step.op.equals("read")) {
                            var value = new JsonObject();
                            fresh.describe(value, List.of(item));
                            values.add(value.getAsJsonArray("elements").get(0));
                            break;
                        }
                        if (fill && sent) {
                            if (item.text().equals(input)) break;
                            if (!item.text().isEmpty()) return result;
                        } else {
                            if (fill) {
                                if (!item.enabled() || !item.edit() || !item.text().isEmpty()) return result;
                            } else {
                                if (!item.text().equals(step.label) && !item.description().equals(step.label)) return result;
                                if (step.op.equals("check")) break;
                                if (!item.enabled() || !item.click() || fresh.contains(plan.steps.get(index + 1).key)) return result;
                                var marker = fields.get(Integer.toString(index + 1));
                                if (repairs != null && marker != null && HandsFields.resolve(fresh,
                                        plan.steps.get(index + 1).key, marker.getAsString()) >= 0) return result;
                                beforeTap = fresh;
                            }
                            result.addProperty("status", "unknown");
                            if (!action.perform(fresh, field, fill)) return result;
                            result.addProperty("dispatched", ++dispatched);
                            result.addProperty("status", "stopped");
                            sent = true;
                            if (!fill) break;
                        }
                    }
                    Thread.sleep(60);
                }
            }
            result.addProperty("status", "completed");
            result.add("values", values);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (org.json.JSONException | RuntimeException unavailable) { result.addProperty("status", "unknown"); }
        return result;
    }
}
