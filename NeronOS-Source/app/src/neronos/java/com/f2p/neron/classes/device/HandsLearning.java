package com.f2p.neron.classes.device;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class HandsLearning {
    private final List<String> steps = new ArrayList<>();
    private final List<String> screens = new ArrayList<>();
    private String previousNavigation;
    private String lastScreen;
    private final Set<String> previousIds = new HashSet<>();
    private final JsonObject fields = new JsonObject();
    private String revision;
    private boolean stopped, previewed, filled;

    void stop() {
        steps.clear();
        screens.clear();
        previousNavigation = null;
        lastScreen = null;
        fields.entrySet().clear();
        previousIds.clear();
        revision = null;
        stopped = true;
        previewed = filled = false;
    }

    void pin(HandsService.Session session) {
        if (stopped || revision != null) return;
        try { revision = HandsScenario.revision(session.service, session.target); }
        catch (Exception missing) { stop(); }
    }

    private void add(String step) {
        if (stopped) return;
        if (steps.size() >= 12 || !HandsScenario.safe(step, 192)) { stop(); return; }
        steps.add(step);
        previewed = false;
    }

    private boolean unique(HandsTree tree, String id) {
        return id.matches("[A-Za-z_][A-Za-z0-9_]{0,127}") && tree.unique(id, false) >= 0;
    }

    void tap(HandsTree before, int index) {
        if (stopped) return;
        var item = before.snapshot.items().get(index);
        String label = item.text().isEmpty() ? item.description() : item.text();
        if (!previousIds.isEmpty() || item.edit() || !unique(before, item.id()) || !HandsScenario.safe(label, 128)) {
            stop();
            return;
        }
        add("tap:" + item.id() + ":" + label);
        if (stopped) return;
        if (!screens.isEmpty()) screens.set(screens.size() - 1, previousNavigation);
        previousNavigation = HandsRecipe.navigation(before);
        screens.add(HandsRecipe.fingerprint(before));
        lastScreen = before.text;
        for (var row : before.snapshot.items()) previousIds.add(row.id());
    }

    void observe(HandsTree tree) {
        if (previousIds.isEmpty()) return;
        for (var item : tree.snapshot.items()) {
            String id = item.id();
            if (!previousIds.contains(id) && unique(tree, id)) {
                previousIds.clear();
                add("wait:" + id);
                if (!stopped) HandsFields.remember(fields, steps.size() - 1, tree, id);
                return;
            }
        }
    }

    void fill(HandsTree before, HandsTree after, String input) {
        if (stopped) return;
        if (after != null && !filled && previousIds.isEmpty() && HandsScenario.safe(input, 256)) {
            for (var item : before.snapshot.items()) {
                if (!item.focused() || !item.edit() || !item.enabled() || !item.text().isEmpty() || !unique(before, item.id())) continue;
                int field = after.unique(item.id(), false);
                if (field >= 0 && after.snapshot.items().get(field).text().equals(input)) {
                    add("fill:" + item.id());
                    if (!stopped) HandsFields.remember(fields, steps.size() - 1, before, item.id());
                    filled = true;
                    return;
                }
            }
        }
        stop();
    }

    void fields(HandsTree tree, List<String> keys) {
        observe(tree);
        if (!previousIds.isEmpty()) { stop(); return; }
        for (String key : keys) {
            add("read:" + key);
            if (!stopped) HandsFields.remember(fields, steps.size() - 1, tree, key);
        }
    }

    List<String> steps() { return List.copyOf(steps); }

    HandsRecipe.Draft recipe(String phrase, String target) {
        if (!previewed || !status().equals("candidate") || filled || screens.isEmpty()) return null;
        var actions = steps.stream().filter(step -> !step.startsWith("read:")).toList();
        return new HandsRecipe.Draft(phrase, target, revision, actions, List.copyOf(screens), lastScreen);
    }

    String status() {
        if (stopped) return "reset_required";
        if (!previousIds.isEmpty()) return "awaiting_marker";
        return steps.isEmpty() ? "empty" : "candidate";
    }

    JsonObject manage(HandsService.Session session, JSONObject args) throws Exception {
        String op = args.optString("operation");
        if (!Set.of("reset", "preview", "learn").contains(op))
            return HandsScenario.manage(session.service, session.scope, session.target, session.grant, args);
        if (!(args.opt("steps") instanceof JSONArray supplied) || supplied.length() != 0
                || !(args.opt("name") instanceof String name) || (!op.equals("learn") && !name.isEmpty())
                || !session.grant.equals(RemoteAccess.fullGrant(session.service))) return HandsScenario.status("blocked");
        if (op.equals("reset")) {
            stop();
            stopped = false;
            return HandsScenario.status("reset");
        }
        if (!status().equals("candidate")) return HandsScenario.status(status());
        if (!HandsScenario.revision(session.service, session.target).equals(revision)) {
            stop();
            return HandsScenario.status("app_changed");
        }
        if (op.equals("preview")) {
            var result = HandsScenario.status("candidate");
            var rows = new JsonArray();
            steps().forEach(rows::add);
            result.add("steps", rows);
            previewed = true;
            return result;
        }
        if (!previewed) return HandsScenario.status("preview_required");
        var save = new JSONObject().put("operation", "save").put("name", name).put("steps", new JSONArray(steps));
        var result = HandsScenario.manage(session.service, session.scope, session.target, session.grant, save, fields);
        if (result.get("status").getAsString().equals("saved")) { stop(); stopped = false; }
        return result;
    }
}
