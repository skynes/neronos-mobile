package com.f2p.neron.classes.device;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.TreeSet;

final class HandsFields {
    private static boolean resource(String id) {
        return id.matches("[A-Za-z_][A-Za-z0-9_]{0,127}");
    }

    private static String signature(HandsTree tree, int index) {
        var items = tree.snapshot.items();
        var field = items.get(index);
        if (field.parent() < 0 || !resource(field.id()) || !field.enabled()
                || !field.role().matches("[A-Za-z_$][A-Za-z0-9_.$]{0,127}:[0-9]+:(true|false):(true|false):(true|false)")) return null;
        String parent = items.get(field.parent()).id();
        if (!resource(parent) || tree.unique(parent, false) != field.parent() || tree.unique(field.id(), false) != index) return null;
        var peers = new TreeSet<String>();
        for (int other = 0; other < items.size(); other++) {
            var sibling = items.get(other);
            if (other == index || sibling.parent() != field.parent()) continue;
            if (sibling.role().equals(field.role())) return null;
            if (resource(sibling.id()) && tree.unique(sibling.id(), false) == other) peers.add(sibling.id());
            if (peers.size() > 8) return null;
        }
        return peers.isEmpty() ? null : parent + "|" + field.role() + "|" + String.join(",", peers);
    }

    static void remember(JsonObject fields, int step, HandsTree tree, String id) {
        int index = tree.unique(id, false);
        if (index < 0) return;
        String signature = signature(tree, index);
        if (signature != null) fields.addProperty(Integer.toString(step), signature);
    }

    static int resolve(HandsTree tree, String id, String signature) {
        var items = tree.snapshot.items();
        String[] parts = signature.split("\\|", -1);
        if (parts.length != 3) return -1;
        int parent = tree.unique(parts[0], false);
        if (parent < 0) return -1;
        int found = -1;
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            if (item.parent() == parent && item.role().equals(parts[1])) {
                if (found >= 0) return -1;
                found = index;
            } else if (id.equals(item.id())) return -1;
        }
        return found >= 0 && signature.equals(signature(tree, found)) ? found : -1;
    }

    static String contactType(String role) {
        String[] parts = role.split(":");
        if (parts.length != 5 || !parts[2].equals("true")) return "";
        try {
            int type = Integer.parseInt(parts[1]);
            int category = type & android.text.InputType.TYPE_MASK_CLASS;
            if (category == android.text.InputType.TYPE_CLASS_PHONE) return "phone";
            int variation = type & android.text.InputType.TYPE_MASK_VARIATION;
            if (category == android.text.InputType.TYPE_CLASS_TEXT && (variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) return "email";
        } catch (NumberFormatException invalid) { return ""; }
        return "";
    }

    static void clarify(JsonObject result, HandsTree tree, HandsScenario.Step step, String signature) {
        var context = new JsonObject();
        context.addProperty("next", "ask_owner_before_relearning");
        context.addProperty("reason", signature == null ? "no_saved_structure" : "structure_not_unique_or_changed");
        context.addProperty("operation", step.op());
        context.addProperty("previousId", step.key());
        if (signature != null) {
            context.addProperty("previousStructure", signature);
            String[] parts = signature.split("\\|", -1);
            if (parts.length == 3) context.addProperty("previousType", contactType(parts[1]));
        }
        var candidates = new JsonArray();
        var items = tree.snapshot.items();
        for (var item : items) {
            if (!item.enabled() || !resource(item.id()) || (step.op().equals("fill") && !item.edit())) continue;
            if (candidates.size() == 8) {
                context.addProperty("truncated", true);
                break;
            }
            var candidate = new JsonObject();
            candidate.addProperty("id", item.id());
            candidate.addProperty("editable", item.edit());
            String type = contactType(item.role());
            if (!type.isEmpty()) candidate.addProperty("fieldType", type);
            if (item.parent() >= 0 && resource(items.get(item.parent()).id()))
                candidate.addProperty("container", items.get(item.parent()).id());
            candidates.add(candidate);
        }
        context.add("candidates", candidates);
        result.add("needsClarification", context);
    }
}
