package com.f2p.neron.classes.device;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import org.json.JSONObject;

final class HandsTree {
    static final int NODE_LIMIT = 2048;
    static final class LimitExceeded extends IllegalStateException {}
    static final class ProtectedField extends IllegalStateException {}
    record Item(String id, String text, String description, Rect rect, boolean click, boolean edit,
                boolean focused, boolean checked, boolean selected, boolean enabled, int parent, String role) {
        boolean matches(String selector) {
            return !selector.isEmpty() && (selector.equals(id) || selector.equals(text) || selector.equals(description));
        }
    }
    record Snapshot(int window, Rect bounds, List<Item> items, List<Integer> owners) {
        boolean sameHomeMenu(Snapshot next) {
            if (window != next.window || !bounds.equals(next.bounds) || !owners.equals(next.owners)
                    || items.size() != next.items.size()) return false;
            boolean menu = false;
            for (int index = 0; index < items.size(); index++) {
                Item old = items.get(index), current = next.items.get(index);
                if (old.id.equals("mirror_menu")) menu = true;
                if (old.equals(current)) continue;
                if (old.click || old.edit || owners.get(index) != -1
                        || !(old.id.equals("mirror_clock") || old.id.isEmpty() && old.role.startsWith("android.widget.TextView:"))
                        || !clock(old.text) || !clock(current.text)) return false;
                String description = old.description.equals(old.text) ? current.text : old.description;
                if (!current.equals(new Item(old.id, current.text, description, old.rect, old.click, old.edit,
                        old.focused, old.checked, old.selected, old.enabled, old.parent, old.role))) return false;
            }
            return menu;
        }

        private static boolean clock(String value) {
            return value.matches("(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?");
        }
    }
    private record Pending(AccessibilityNodeInfo node, int parent, int group, boolean listChild, int owner) {}
    private final java.util.Map<Item, Integer> groups = new java.util.IdentityHashMap<>();
    final Snapshot snapshot;
    final AccessibilityNodeInfo root;
    final Rect bounds;
    final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    final String text;

    private static String string(CharSequence value) { return value == null ? "" : value.toString(); }

    HandsTree(AccessibilityNodeInfo root, Rect bounds, String target) {
        this(root, bounds, target, NODE_LIMIT);
    }

    HandsTree(AccessibilityNodeInfo root, Rect bounds, String target, int nodeLimit) {
        this(root, bounds, target, nodeLimit, false);
    }

    HandsTree(AccessibilityNodeInfo root, Rect bounds, String target, int nodeLimit, boolean bridgeContainers) {
        this.root = root;
        this.bounds = bounds;
        var items = new ArrayList<Item>();
        var queue = new ArrayDeque<Pending>();
        var owners = new ArrayList<Integer>();
        queue.add(new Pending(root, -1, 0, false, -1));
        var labels = new StringBuilder();
        int visited = 0;
        while (!queue.isEmpty()) {
            var pending = queue.remove();
            var node = pending.node();
            boolean samePackage = node.getPackageName() != null && target.contentEquals(node.getPackageName());
            int group = samePackage ? pending.group() : 0;
            int owner = samePackage && node.isVisibleToUser() && node.isEnabled() && !node.isScrollable() ? pending.owner() : -1;
            int parent = bridgeContainers && samePackage ? pending.parent() : -1;
            if (node.isPassword()) throw new ProtectedField();
            if (++visited > nodeLimit || node.getChildCount() > nodeLimit - visited - queue.size())
                throw new LimitExceeded();
            if (node.isVisibleToUser() && samePackage) {
                String label = string(node.getText()), description = string(node.getContentDescription());
                String value = label.isEmpty() ? description : label;
                if (!value.isEmpty() && labels.length() + value.length() < 4000) labels.append(value).append('\n');
                String id = string(node.getViewIdResourceName());
                id = id.substring(id.lastIndexOf('/') + 1);
                Rect rect = new Rect();
                node.getBoundsInScreen(rect);
                if (rect.intersect(bounds)) {
                    if (node.getChildCount() > 0 && !node.isScrollable() && rect.height() < bounds.height() * 3 / 4
                            && (pending.listChild() || node.getCollectionItemInfo() != null || group == 0 && node.isClickable()))
                        group = visited;
                    if (!value.isEmpty() || !id.isEmpty() || node.isClickable() || node.isEditable()) {
                        parent = items.size();
                        String role = string(node.getClassName()) + ":" + node.getInputType() + ":" + node.isEditable()
                                + ":" + node.isClickable() + ":" + node.isCheckable();
                        items.add(new Item(id, label, description, rect, node.isClickable(), node.isEditable(),
                                node.isFocused(), node.isChecked(), node.isSelected(), node.isEnabled(), pending.parent(), role));
                        nodes.add(node);
                        if (node.isClickable() || node.isEditable()) owner = node.isEnabled() && !node.isEditable() ? parent : -1;
                        owners.add(owner);
                        if (group != 0) groups.put(items.get(parent), group);
                    }
                }
            }
            for (int index = 0; index < node.getChildCount(); index++) {
                var child = node.getChild(index);
                if (child != null) queue.add(new Pending(child, parent, group, node.isScrollable() || node.getCollectionInfo() != null, owner));
            }
        }
        snapshot = new Snapshot(root.getWindowId(), bounds, items, owners);
        text = labels.toString();
    }

    void layout(JsonObject result) {
        var rows = new JsonArray();
        int budget = 12000;
        for (var item : snapshot.items) {
            String label = item.text.isEmpty() ? item.description : item.text;
            if (label.isBlank()) continue;
            var row = new JsonObject();
            put(row, "text", label);
            position(row, item);
            budget -= row.toString().length() + 1;
            if (budget < 0 || rows.size() == 200) {
                result.addProperty("truncated", true);
                break;
            }
            rows.add(row);
        }
        result.add("lines", rows);
        if (!result.has("truncated")) result.add("products", HandsProducts.extract(rows, bounds.width()));
    }

    private void position(JsonObject row, Item item) {
        row.addProperty("x", item.rect.centerX() - bounds.left);
        row.addProperty("y", item.rect.centerY() - bounds.top);
        if (groups.containsKey(item)) row.addProperty("group", groups.get(item));
    }

    int tapTarget(String selector) {
        int found = -1;
        for (int index = 0; index < snapshot.items.size(); index++) {
            var label = snapshot.items.get(index);
            if (!label.matches(selector)) continue;
            if (!label.enabled) return -1;
            int target = label.click ? index : snapshot.owners.get(index);
            if (target < 0 || found >= 0 && found != target) return -1;
            if (target != index) {
                var button = snapshot.items.get(target);
                if (label.edit || !(selector.equals(label.text) || selector.equals(label.description))
                        || !button.rect.contains(label.rect) || button.rect.height() > bounds.height() / 4
                        || !button.text.isBlank() && !button.text.equals(selector)
                        || !button.description.isBlank() && !button.description.equals(selector)) return -1;
                for (int sibling = 0; sibling < snapshot.items.size(); sibling++) {
                    if (snapshot.owners.get(sibling) != target || sibling == target || sibling == index) continue;
                    var other = snapshot.items.get(sibling);
                    if ((!other.text.isBlank() || !other.description.isBlank()) && !other.matches(selector)) return -1;
                }
            }
            found = target;
        }
        return found;
    }

    boolean effect(JSONObject args) throws Exception {
        var expected = args.optJSONArray("expected");
        if (expected != null) for (int index = 0; index < expected.length(); index++) {
            String label = expected.getString(index);
            if (label.isBlank() || !contains(label)) return false;
        }
        var cart = args.optJSONArray("cart");
        if (cart == null) return expected != null && expected.length() > 0;
        String title = cart.getString(0), count = cart.getString(1), price = cart.getString(2);
        if (!count.matches("[xX×]?[1-9][0-9]?") || !price.matches("[¥￥][0-9]+([.][0-9]{1,2})?")) return false;
        var names = snapshot.items.stream().filter(item -> item.text.equals(title)).toList();
        if (names.size() != 1) return false;
        var group = groups.get(names.get(0));
        if (group == null) return false;
        var members = snapshot.items.stream().filter(item -> group.equals(groups.get(item))).toList();
        if (members.stream().filter(item -> item.text.equals(count)).count() != 1) return false;
        if (members.stream().filter(item -> item.text.matches("[¥￥].*")).count() == 1
                && members.stream().anyMatch(item -> item.text.equals(price))) return true;
        var layout = new JsonObject();
        layout(layout);
        if (!layout.has("products")) return false;
        for (var entry : layout.getAsJsonArray("products")) {
            var product = entry.getAsJsonObject();
            if (product.get("group").getAsInt() == group && product.get("title").getAsString().equals(title)
                    && product.get("price").getAsString().equals(price)) return true;
        }
        return false;
    }

    boolean ready(String mode) {
        if (mode.equals("window")) return true;
        for (var item : snapshot.items) {
            String value = item.text.isBlank() ? item.description : item.text;
            if (mode.equals("products")) {
                if (value.matches(".*[¥￥] *[0-9].*")) return true;
                if (value.matches("[¥￥]") && snapshot.items.stream().anyMatch(other -> other.text.matches("[0-9]{1,5}")
                        && Math.abs(other.rect.centerY() - item.rect.centerY()) <= bounds.width() / 60
                        && other.rect.centerX() > item.rect.centerX() && other.rect.centerX() - item.rect.centerX() < bounds.width() / 8)) return true;
            } else if (!item.edit && value.codePoints().anyMatch(Character::isLetterOrDigit)
                    && !value.matches("(?i)(loading|加载中|正在加载|请稍候)[.…。 ]*")) return true;
        }
        return false;
    }

    int onlyInput() {
        int found = -1;
        for (int index = 0; index < nodes.size(); index++) {
            var item = snapshot.items.get(index);
            if (!item.edit || !item.enabled) continue;
            if (found >= 0) return -1;
            found = index;
        }
        return found;
    }

    boolean contains(String selector) {
        return selector.isEmpty() || snapshot.items.stream().anyMatch(item -> item.matches(selector));
    }

    int unique(String selector, boolean button) {
        int found = -1;
        for (int index = 0; index < snapshot.items.size(); index++) {
            Item item = snapshot.items.get(index);
            if (button ? item.enabled && item.click && item.matches(selector) : !selector.isEmpty() && selector.equals(item.id)) {
                if (found >= 0) return -1;
                found = index;
            }
        }
        return found;
    }

    private static void put(JsonObject row, String key, String value) {
        if (!value.isEmpty()) row.addProperty(key, value.length() <= 256 ? value : value.substring(0, value.offsetByCodePoints(0, 128)) + "…");
    }

    List<Item> find(String query, String role) {
        String needle = query.strip().toLowerCase(Locale.ROOT);
        var matches = new ArrayList<Item>();
        for (Item item : snapshot.items) {
            if (role.equals("button") && !(item.enabled && item.click)) continue;
            if (role.equals("input") && !(item.enabled && item.edit)) continue;
            if (item.id.toLowerCase(Locale.ROOT).contains(needle) || item.text.toLowerCase(Locale.ROOT).contains(needle)
                    || item.description.toLowerCase(Locale.ROOT).contains(needle)) matches.add(item);
        }
        return matches;
    }

    void describe(JsonObject result, List<Item> items) {
        result.addProperty("total", snapshot.items.size());
        result.addProperty("matches", items.size());
        result.addProperty("width", bounds.width());
        result.addProperty("height", bounds.height());
        var rows = new JsonArray();
        int budget = 12000;
        for (Item item : items) {
            var row = new JsonObject();
            put(row, "id", item.id);
            put(row, "text", item.text);
            put(row, "desc", item.description);
            position(row, item);
            if (item.enabled && item.click) row.addProperty("tap", true);
            else if (item.enabled && !item.text.isBlank() && tapTarget(item.text) >= 0) row.addProperty("parentTap", true);
            if (item.enabled && item.edit) row.addProperty("editable", true);
            if (item.focused) row.addProperty("focused", true);
            if (item.checked) row.addProperty("checked", true);
            if (item.selected) row.addProperty("selected", true);
            budget -= row.toString().length() + 1;
            if (budget < 0 || rows.size() == 120) break;
            rows.add(row);
        }
        result.add("elements", rows);
        result.addProperty("truncated", rows.size() != items.size());
    }

    record Outcome(String status, int dispatched, HandsTree tree) {}

    Outcome batch(JSONObject args, Supplier<HandsTree> read, BiPredicate<HandsTree, Integer> click) throws Exception {
        var selectors = args.getJSONArray("selectors");
        var expected = args.getJSONArray("expected");
        String guard = args.getString("guard_id");
        int count = selectors.length();
        if (count < 1 || count > 12 || count != expected.length() || unique(guard, false) < 0)
            return new Outcome("invalid_batch", 0, this);
        var buttons = new ArrayList<Item>();
        for (int index = 0; index < count; index++) {
            if (!(selectors.get(index) instanceof String selector) || !(expected.get(index) instanceof String value)
                    || selector.length() > 128 || value.length() > 256 || unique(selector, true) < 0)
                return new Outcome("invalid_batch", 0, this);
            buttons.add(snapshot.items.get(unique(selector, true)));
        }
        long deadline = SystemClock.elapsedRealtime() + 3400;
        HandsTree current = this;
        int sent = 0;
        try {
            while (sent < count) {
                var fresh = read.get();
                if (fresh == null || !current.snapshot.equals(fresh.snapshot)) return new Outcome("state_changed", sent, fresh);
                int button = fresh.unique(selectors.getString(sent), true);
                if (button < 0 || !buttons.get(sent).equals(fresh.snapshot.items.get(button)) || SystemClock.elapsedRealtime() >= deadline)
                    return new Outcome("stopped", sent, fresh);
                String prior = fresh.snapshot.items.get(fresh.unique(guard, false)).text;
                String wanted = expected.getString(sent);
                if (wanted.equals(prior)) return new Outcome("unchanged_guard", sent, fresh);
                if (!click.test(fresh, button)) return new Outcome("unknown", sent, null);
                sent++;
                long until = Math.min(deadline, SystemClock.elapsedRealtime() + 650);
                do {
                    Thread.sleep(45);
                    current = read.get();
                    if (current == null || current.snapshot.window != snapshot.window || !bounds.equals(current.bounds))
                        return new Outcome("window_changed", sent, null);
                    int field = current.unique(guard, false);
                    if (field < 0) return new Outcome("guard_missing", sent, current);
                    String actual = current.snapshot.items.get(field).text;
                    if (wanted.equals(actual)) break;
                    if (!prior.equals(actual)) return new Outcome("state_changed", sent, current);
                    if (SystemClock.elapsedRealtime() >= until) return new Outcome("timeout", sent, current);
                } while (true);
            }
            return new Outcome("matched", sent, current);
        } catch (Exception uncertain) { return new Outcome("unknown", sent, null); }
    }
}
