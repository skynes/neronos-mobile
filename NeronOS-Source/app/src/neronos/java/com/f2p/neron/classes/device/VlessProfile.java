package com.f2p.neron.classes.device;

import com.google.gson.Gson;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class VlessProfile {
    static final int MTU = 1400;
    static final String CHECK_URL = "https://connectivitycheck.gstatic.com/generate_204";
    private static final Set<String> OPTIONS = Set.of("type", "security", "encryption", "flow", "sni", "fp",
            "pbk", "sid", "spx", "alpn", "host", "path", "serviceName", "mode", "headerType", "allowInsecure", "pcs");

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    static Map<String, Object> outbound(String link) {
        require(link.length() <= 4096 && link.startsWith("vless://") && !link.substring(8).contains("://"));
        URI uri = URI.create(link);
        String id = uri.getRawUserInfo();
        require(id != null && id.matches("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"));
        String server = uri.getHost();
        require(server != null && !server.contains("%") && uri.getPort() > 0 && uri.getPort() <= 65535
                && Set.of("", "/").contains(uri.getRawPath()) && uri.getRawQuery() != null);
        if (server.startsWith("[")) server = server.substring(1, server.length() - 1);
        var options = new HashMap<String, String>();
        for (String pair : uri.getRawQuery().split("&", -1)) {
            String[] parts = pair.split("=", 2);
            require(parts.length == 2 && OPTIONS.contains(parts[0]));
            String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
            require(value.chars().noneMatch(Character::isISOControl) && options.put(parts[0], value) == null);
        }
        String security = options.getOrDefault("security", "");
        String network = options.getOrDefault("type", "tcp");
        if (network.equals("raw")) network = "tcp";
        String flow = options.getOrDefault("flow", "");
        require(Set.of("tls", "reality").contains(security) && Set.of("tcp", "ws", "grpc", "xhttp").contains(network)
                && options.getOrDefault("encryption", "none").equals("none")
                && options.getOrDefault("headerType", "none").equals("none")
                && Set.of("false", "0").contains(options.getOrDefault("allowInsecure", "0"))
                && (flow.isEmpty() || (network.equals("tcp") && flow.equals("xtls-rprx-vision"))));
        var transport = new HashMap<String, Object>();
        transport.put("network", network);
        transport.put("security", security);
        var settings = new HashMap<String, Object>();
        String sni = options.getOrDefault("sni", server);
        require(!sni.isBlank() && sni.matches("[A-Za-z0-9.:-]{1,253}"));
        settings.put("serverName", sni);
        String fingerprint = options.getOrDefault("fp", "chrome");
        require(Set.of("chrome", "firefox", "safari", "ios", "android", "edge", "random", "randomized").contains(fingerprint));
        settings.put("fingerprint", fingerprint);
        if (security.equals("reality")) {
            String key = options.getOrDefault("pbk", "");
            String shortId = options.getOrDefault("sid", "");
            require(key.matches("[A-Za-z0-9_-]{43}") && shortId.matches("(?i)(?:[0-9a-f]{2}){0,8}"));
            settings.put("publicKey", key);
            settings.put("shortId", shortId);
            settings.put("spiderX", options.getOrDefault("spx", "/"));
        } else if (options.containsKey("alpn")) {
            settings.put("alpn", options.get("alpn").split(","));
        }
        if (options.containsKey("pcs")) {
            require(security.equals("tls"));
            String[] pins = options.get("pcs").split(",", -1);
            for (int index = 0; index < pins.length; index++) {
                String pin = pins[index].strip();
                require(pin.matches("(?i)(?:[0-9a-f]{64}|(?:[0-9a-f]{2}:){31}[0-9a-f]{2})"));
                pins[index] = pin.replace(":", "");
            }
            settings.put("pinnedPeerCertSha256", String.join(",", pins));
        }
        transport.put(security + "Settings", settings);
        if (network.equals("xhttp")) {
            String mode = options.getOrDefault("mode", "auto");
            require(Set.of("auto", "stream-one", "stream-up", "packet-up").contains(mode));
            transport.put("xhttpSettings", Map.of("host", options.getOrDefault("host", sni),
                    "path", options.getOrDefault("path", "/"), "mode", mode));
        } else if (network.equals("ws")) {
            transport.put("wsSettings", Map.of("host", options.getOrDefault("host", sni), "path", options.getOrDefault("path", "/")));
        } else if (network.equals("grpc")) {
            String mode = options.getOrDefault("mode", "gun");
            require(Set.of("gun", "multi").contains(mode));
            transport.put("grpcSettings", Map.of("serviceName", options.getOrDefault("serviceName", ""), "multiMode", mode.equals("multi")));
        }
        var user = Map.of("id", id, "encryption", "none", "flow", flow);
        var peer = Map.of("address", server, "port", uri.getPort(), "users", List.of(user));
        return Map.of("protocol", "vless", "settings", Map.of("vnext", List.of(peer)), "streamSettings", transport);
    }

    static String config(String link) {
        return config(List.of(outbound(link)), "best");
    }

    static String config(List<Map<String, Object>> nodes, String mode) {
        require(!nodes.isEmpty() && nodes.size() <= 8 && Set.of("probe", "best", "leastPing", "random").contains(mode));
        boolean probe = mode.equals("probe");
        boolean balanced = !probe && !mode.equals("best");
        var config = new HashMap<String, Object>();
        config.put("log", Map.of("loglevel", "none"));
        if (!probe) config.put("inbounds", List.of(Map.of("protocol", "tun", "settings", Map.of("MTU", MTU))));
        var outputs = new java.util.ArrayList<Map<String, Object>>();
        if (balanced) {
            outputs.add(Map.of("protocol", "blackhole", "tag", "offline"));
            var balancer = Map.of("tag", "pool", "selector", List.of("node-"), "fallbackTag", "offline",
                    "strategy", Map.of("type", mode));
            config.put("routing", Map.of("balancers", List.of(balancer), "rules",
                    List.of(Map.of("type", "field", "network", "tcp,udp", "balancerTag", "pool"))));
        }
        for (int index = 0; index < nodes.size(); index++) {
            var output = new HashMap<>(nodes.get(index));
            output.put("tag", "node-" + index);
            outputs.add(output);
            if (mode.equals("best")) break;
        }
        config.put("outbounds", outputs);
        if (probe || balanced) config.put("burstObservatory", Map.of("subjectSelector", probe ? List.of() : List.of("node-"),
                "pingConfig", Map.of("destination", CHECK_URL,
                        "interval", "30s", "sampling", 1, "timeout", "5s", "httpMethod", "HEAD")));
        return new Gson().toJson(config);
    }
}
