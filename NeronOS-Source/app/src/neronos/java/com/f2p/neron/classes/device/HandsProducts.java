package com.f2p.neron.classes.device;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

final class HandsProducts {
    private record Label(int group, int left, int top, String text) {}
    private static final Pattern PRICE = Pattern.compile("[0-9]{1,5}(?:[.][0-9]{1,2})?");
    private static final Pattern PART = Pattern.compile("[0-9.]+");

    static JsonArray extract(JsonArray lines, int width) {
        var labels = new ArrayList<Label>();
        var marks = new ArrayList<Label>();
        for (var entry : lines) {
            var row = entry.getAsJsonObject();
            var label = new Label(row.has("group") ? row.get("group").getAsInt() : 0, row.get("x").getAsInt(), row.get("y").getAsInt(), row.get("text").getAsString().strip());
            labels.add(label);
            if (label.text.startsWith("¥") || label.text.startsWith("￥")) marks.add(label);
        }
        labels.sort(Comparator.comparingInt(Label::left));
        var products = new JsonArray();
        int tolerance = Math.max(3, width / 90);
        for (var mark : marks) {
            var peers = marks.stream().filter(other -> other.group == mark.group && Math.abs(other.top - mark.top) <= tolerance).toList();
            if (labels.stream().anyMatch(label -> label.group == mark.group && Math.abs(label.top - mark.top) <= tolerance
                    && (label.text.contains("起送") || label.text.contains("配送") || label.text.contains("月售")))) continue;
            int distance = peers.stream().filter(other -> other != mark).mapToInt(other -> Math.abs(other.left - mark.left)).min().orElse(0);
            boolean vertical = peers.size() == 1 || distance < width / 4 && peers.size() == 2 && peers.stream().anyMatch(peer -> peer.text.length() > 1);
            if (vertical && peers.stream().anyMatch(peer -> peer.left < mark.left)) continue;
            int pitch = vertical ? width / 2 : distance;
            if (!vertical && mark.group == 0 || pitch < width / 10 || pitch > width / 2) continue;
            var title = vertical ? verticalTitle(labels, mark, width) : title(labels, mark, pitch, tolerance);
            if (title == null) continue;
            if (!vertical && peers.stream().noneMatch(peer -> peer != mark && title(labels, peer, pitch, tolerance) != null)) continue;
            var price = new StringBuilder(mark.text.substring(1).strip());
            int last = mark.left;
            for (var label : labels) {
                if (label.group != mark.group || label.left <= mark.left || Math.abs(label.top - mark.top) > tolerance) continue;
                if (label.left - mark.left > pitch * 2 / 3 || label.left - last > pitch / 4 || !PART.matcher(label.text).matches()) break;
                price.append(label.text);
                last = label.left;
            }
            if (!PRICE.matcher(price).matches()) continue;
            var product = new JsonObject();
            product.addProperty("group", mark.group);
            product.addProperty("title", title.text);
            product.addProperty("price", "¥" + price);
            product.addProperty("x", title.left);
            product.addProperty("y", title.top);
            products.add(product);
            if (products.size() == 24) break;
        }
        return products;
    }

    private static Label verticalTitle(List<Label> labels, Label mark, int width) {
        Label found = null;
        for (var label : labels) {
            int above = mark.top - label.top;
            if (label.group != mark.group || above < width / 22 || above > width / 4
                    || label.left < mark.left - width / 12 || label.left > mark.left + width / 3) continue;
            String text = label.text.substring(label.text.lastIndexOf('\ufffc') + 1).strip();
            if (text.length() < 3 || text.length() > 100 || text.codePoints().noneMatch(Character::isLetter)
                    || text.matches(".*(起送|配送|月售|好评|回头客|门店|即送|减免|折扣|包装费|购物车|合计|已售|[¥￥%]|[0-9]km|店[）)]?$).*")) continue;
            if (label.group == 0 && !text.contains("【") && !text.contains("+")) continue;
            if (found != null) return null;
            found = new Label(label.group, label.left, label.top, text);
        }
        return found;
    }

    private static Label title(List<Label> labels, Label mark, int pitch, int tolerance) {
        Label found = null;
        for (var label : labels) {
            int offset = label.left - mark.left;
            int above = mark.top - label.top;
            if (label.group != mark.group || offset < -tolerance || offset > pitch * 3 / 4
                    || above <= tolerance || above > pitch * 2 / 5 || label.text.length() > 100
                    || label.text.codePoints().noneMatch(Character::isLetter)) continue;
            if (found != null) return null;
            found = label;
        }
        return found;
    }
}
