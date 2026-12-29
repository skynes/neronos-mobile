package com.f2p.neron.classes.device;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import java.util.List;
import java.util.Set;
import java.util.UUID;

record XrayDraft(String json, String strategy, String config, String ticket) {
    static XrayDraft initial(List<VpnPool.Node> nodes) {
        var template = JsonParser.parseString(VlessProfile.config(nodes.stream().map(VpnPool.Node::outbound).toList(), "leastPing")).getAsJsonObject();
        for (var item : template.getAsJsonArray("outbounds")) {
            var outbound = item.getAsJsonObject();
            outbound.remove("settings");
            outbound.remove("streamSettings");
        }
        return new XrayDraft(template.toString(), "leastPing", null, null);
    }

    XrayDraft checked(String validated) {
        return new XrayDraft(json, strategy, validated, UUID.randomUUID().toString());
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    private static String string(JsonObject object, String key) {
        require(object.getAsJsonPrimitive(key).isString());
        return object.get(key).getAsString();
    }

    static XrayDraft edit(List<VpnPool.Node> nodes, String input) {
        require(input.length() <= 8192);
        try {
            var parser = new GsonBuilder().setStrictness(Strictness.STRICT).create();
            var source = parser.fromJson(input, JsonObject.class);
            var safe = JsonParser.parseString(initial(nodes).json()).getAsJsonObject();
            var routing = source.getAsJsonObject("routing");
            var target = safe.getAsJsonObject("routing");
            String mode = string(routing.getAsJsonArray("balancers").get(0).getAsJsonObject().getAsJsonObject("strategy"), "type");
            require(Set.of("leastPing", "random").contains(mode));
            target.getAsJsonArray("balancers").get(0).getAsJsonObject().getAsJsonObject("strategy").addProperty("type", mode);
            String interval = string(source.getAsJsonObject("burstObservatory").getAsJsonObject("pingConfig"), "interval");
            require(Set.of("15s", "30s", "60s", "120s").contains(interval));
            safe.getAsJsonObject("burstObservatory").getAsJsonObject("pingConfig").addProperty("interval", interval);
            var rules = routing.getAsJsonArray("rules");
            require(rules.size() >= 1 && rules.size() <= 17);
            var fallback = target.getAsJsonArray("rules").remove(0);
            for (int index = 0; index < rules.size() - 1; index++) {
                var rule = rules.get(index).getAsJsonObject();
                require(Set.of("type", "network", "port", "domain", "outboundTag").containsAll(rule.keySet()));
                require(string(rule, "type").equals("field"));
                require(Set.of("tcp", "udp", "tcp,udp").contains(string(rule, "network")));
                String tag = string(rule, "outboundTag");
                require(tag.equals("offline") || tag.matches("node-[0-" + (nodes.size() - 1) + "]"));
                if (rule.has("port")) {
                    String port = string(rule, "port");
                    require(port.matches("[1-9][0-9]{0,4}") && Integer.parseInt(port) <= 65535);
                }
                if (rule.has("domain")) {
                    var domains = rule.getAsJsonArray("domain");
                    require(!domains.isEmpty() && domains.size() <= 16);
                    for (var domain : domains) require(domain.getAsJsonPrimitive().isString()
                            && domain.getAsString().matches("(?:domain|full):[a-zA-Z0-9.-]{1,253}"));
                }
                target.getAsJsonArray("rules").add(rule);
            }
            target.getAsJsonArray("rules").add(fallback);
            require(safe.equals(source));
            return new XrayDraft(safe.toString(), mode, null, null);
        } catch (RuntimeException malformed) { throw new IllegalArgumentException(); }
    }

    String expand(List<VpnPool.Node> nodes) {
        var output = JsonParser.parseString(json).getAsJsonObject();
        var generated = JsonParser.parseString(VlessProfile.config(nodes.stream().map(VpnPool.Node::outbound).toList(), strategy)).getAsJsonObject();
        output.add("outbounds", generated.get("outbounds"));
        return output.toString();
    }
}
