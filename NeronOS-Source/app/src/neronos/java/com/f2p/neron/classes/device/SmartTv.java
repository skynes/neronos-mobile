package com.f2p.neron.classes.device;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

final class SmartTv {
    record Link(String pin, String token) {}
    record Pairing(Link link, String mac) {}
    private static final Map<String, String> SAMSUNG = Map.ofEntries(
            Map.entry("up", "UP"), Map.entry("down", "DOWN"), Map.entry("left", "LEFT"), Map.entry("right", "RIGHT"),
            Map.entry("ok", "ENTER"), Map.entry("back", "RETURN"), Map.entry("home", "HOME"), Map.entry("menu", "MENU"),
            Map.entry("volume_up", "VOLUP"), Map.entry("volume_down", "VOLDOWN"), Map.entry("mute_toggle", "MUTE"),
            Map.entry("channel_up", "CHUP"), Map.entry("channel_down", "CHDOWN"), Map.entry("input", "SOURCE"),
            Map.entry("play", "PLAY"), Map.entry("pause", "PAUSE"), Map.entry("stop", "STOP"),
            Map.entry("rewind", "REWIND"), Map.entry("fast_forward", "FF"), Map.entry("power_off", "POWEROFF"));
    private static final Map<String, String> LG = Map.ofEntries(
            Map.entry("up", "UP"), Map.entry("down", "DOWN"), Map.entry("left", "LEFT"), Map.entry("right", "RIGHT"),
            Map.entry("ok", "ENTER"), Map.entry("back", "BACK"), Map.entry("home", "HOME"), Map.entry("menu", "MENU"),
            Map.entry("volume_up", "VOLUMEUP"), Map.entry("volume_down", "VOLUMEDOWN"), Map.entry("mute_toggle", "MUTE"),
            Map.entry("channel_up", "CHANNELUP"), Map.entry("channel_down", "CHANNELDOWN"), Map.entry("input", "INPUT_HUB"),
            Map.entry("play", "PLAY"), Map.entry("pause", "PAUSE"), Map.entry("stop", "STOP"),
            Map.entry("rewind", "REWIND"), Map.entry("fast_forward", "FASTFORWARD"));
    private static final Map<String, String> SERVICES = Map.of(
            "volume_up", "audio/volumeUp", "volume_down", "audio/volumeDown", "channel_up", "tv/channelUp",
            "channel_down", "tv/channelDown", "power_off", "system/turnOff", "status", "com.webos.service.tvpower/power/getPowerState");

    static String samsungKey(String key) {
        var params = new JsonObject();
        params.addProperty("Cmd", "Click");
        params.addProperty("DataOfCmd", "KEY_" + key);
        params.addProperty("Option", "false");
        params.addProperty("TypeOfRemote", "SendRemoteKey");
        var request = new JsonObject();
        request.addProperty("method", "ms.remote.control");
        request.add("params", params);
        return request.toString();
    }

    static String register(String token) {
        var manifest = new JsonObject();
        manifest.addProperty("manifestVersion", 1);
        manifest.addProperty("appVersion", "1.0");
        var permissions = new JsonArray();
        for (String permission : List.of("CONTROL_AUDIO", "CONTROL_INPUT_TV", "CONTROL_POWER", "READ_POWER_STATE",
                "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_MOUSE_AND_KEYBOARD", "CONTROL_INPUT_JOYSTICK", "READ_NETWORK_STATE")) permissions.add(permission);
        manifest.add("permissions", permissions);
        var payload = new JsonObject();
        payload.addProperty("pairingType", "PROMPT");
        payload.addProperty("forcePairing", false);
        if (token != null) payload.addProperty("client-key", token);
        payload.add("manifest", manifest);
        var request = new JsonObject();
        request.addProperty("id", "register_1");
        request.addProperty("type", "register");
        request.add("payload", payload);
        return request.toString();
    }

    private static String text(JsonObject item, String field) {
        return item != null && item.has(field) && item.get(field).isJsonPrimitive() ? item.get(field).getAsString() : "";
    }

    static String accept(JsonObject reply, boolean lg, boolean pairing) throws IOException {
        String event = text(reply, lg ? "type" : "event");
        if (event.equals("error") || event.equals("ms.channel.unauthorized") || event.equals("ms.channel.timeOut")) throw new IOException();
        if (!event.equals(lg ? "registered" : "ms.channel.connect")) return null;
        String token = text(reply.getAsJsonObject(lg ? "payload" : "data"), lg ? "client-key" : "token");
        if (token.length() > 512 || pairing && token.isBlank()) throw new IOException();
        return token;
    }

    private static TvSocket connect(TvRemote.Found target, Link link, BooleanSupplier allowed) throws Exception {
        boolean lg = target.protocol().equals("lg");
        String path = lg ? "/" : "/api/v2/channels/samsung.remote.control?name=TmVyb25PUw%3D%3D";
        if (!lg && link != null) path += "&token=" + URLEncoder.encode(link.token, StandardCharsets.UTF_8.name());
        if (!allowed.getAsBoolean()) throw new IOException();
        return new TvSocket(target.network(), target.address(), lg ? 3001 : 8002, path, link == null ? null : link.pin, link == null);
    }

    private static Link authenticate(TvSocket socket, boolean lg, Link link, BooleanSupplier allowed) throws IOException {
        if (!allowed.getAsBoolean()) throw new IOException();
        if (lg) socket.send(register(link == null ? null : link.token));
        for (int count = 0; count < 16; count++) {
            String token = accept(socket.receive(), lg, link == null);
            if (!allowed.getAsBoolean()) throw new IOException();
            if (token != null) return new Link(socket.pin, token);
        }
        throw new IOException();
    }

    private static String normalized(String value) {
        String mac = value.trim().replace('-', ':').toUpperCase(Locale.ROOT);
        if (mac.matches("[0-9A-F]{12}")) mac = mac.replaceAll("(..)(?!$)", "$1:");
        if (mac.equals("02:00:00:00:00:00")) return "";
        try { TvRemote.magic(mac); return mac; }
        catch (IllegalArgumentException invalid) { return ""; }
    }

    static String wakeMac(JsonObject info, boolean lg, String host) {
        if (!lg) {
            if (!info.has("device") || !info.get("device").isJsonObject()) return "";
            var device = info.getAsJsonObject("device");
            String ip = text(device, "ip");
            if (!ip.isEmpty() && !ip.equals(host)) return "";
            return switch (text(device, "networkType").toLowerCase(Locale.ROOT)) {
                case "wireless", "wifi" -> normalized(text(device, "wifiMac"));
                case "wired", "ethernet" -> normalized(text(device, "ethernetMac"));
                default -> "";
            };
        }
        var candidates = new HashSet<String>();
        var connected = new HashSet<String>();
        for (String field : List.of("wiredInfo", "wifiInfo")) {
            if (!info.has(field) || !info.get(field).isJsonObject()) continue;
            var adapter = info.getAsJsonObject(field);
            String ip = text(adapter, "ipAddress");
            if (ip.isEmpty()) ip = text(adapter, "ip");
            String mac = normalized(text(adapter, "macAddress"));
            if (!ip.isEmpty() && ip.equals(host)) return mac;
            if (!ip.isEmpty() || mac.isEmpty()) continue;
            String state = text(adapter, "state");
            String active = text(adapter, "connected");
            if (state.equalsIgnoreCase("connected") || active.equals("true")) connected.add(mac);
            else if (state.isEmpty() && active.isEmpty()) candidates.add(mac);
        }
        if (!connected.isEmpty()) return connected.size() == 1 ? connected.iterator().next() : "";
        return candidates.size() == 1 ? candidates.iterator().next() : "";
    }

    static Pairing pair(TvRemote.Found target, BooleanSupplier allowed) throws Exception {
        try (var socket = connect(target, null, allowed)) {
            boolean lg = target.protocol().equals("lg");
            var link = authenticate(socket, lg, null, allowed);
            String mac = "";
            if (allowed.getAsBoolean()) {
                try {
                    socket.finishPairing();
                    var info = lg ? request(socket, "com.webos.service.connectionmanager/getinfo")
                            : TvSocket.samsungInfo(target.network(), target.address(), link.pin);
                    mac = wakeMac(info, lg, target.address().getHostAddress());
                } catch (Exception unavailable) { mac = ""; }
            }
            return new Pairing(link, mac);
        }
    }

    private static JsonObject request(TvSocket socket, String service) throws IOException {
        socket.send("{\"type\":\"request\",\"id\":\"cmd_1\",\"uri\":\"ssap://" + service + "\",\"payload\":{}}");
        for (int count = 0; count < 8; count++) {
            var response = socket.receive();
            if (!text(response, "id").equals("cmd_1")) continue;
            if (!text(response, "type").equals("response")) throw new IOException();
            var payload = response.getAsJsonObject("payload");
            if (payload == null || text(payload, "returnValue").equals("false")) throw new IOException();
            return payload;
        }
        throw new IOException();
    }

    static String pointer(String url, String host) throws IOException {
        URI uri = URI.create(url);
        if (!"wss".equals(uri.getScheme()) || !host.equals(uri.getHost()) || uri.getPort() != 3001
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() != null
                || !uri.getRawPath().matches("/[A-Za-z0-9_./-]{1,512}")) throw new IOException();
        return uri.getRawPath();
    }

    static List<String> keys(boolean lg, String action) {
        if (action.matches("[0-9]{1,4}")) return Arrays.asList(action.split(""));
        String key = (lg ? LG : SAMSUNG).get(action);
        return key == null ? List.of() : List.of(key);
    }

    static TvWire.Reply control(TvRemote.Found target, Link link, String action, BooleanSupplier allowed) throws Exception {
        boolean lg = target.protocol().equals("lg");
        if (action.equals("power_on")) return new TvWire.Reply("unsupported", null);
        try (var socket = connect(target, link, allowed)) {
            authenticate(socket, lg, link, allowed);
            if (!allowed.getAsBoolean()) return new TvWire.Reply("blocked", null);
            if (lg && SERVICES.containsKey(action)) {
                var payload = request(socket, SERVICES.get(action));
                if (action.equals("status")) {
                    String state = text(payload, "state");
                    if (state.isEmpty()) return new TvWire.Reply("unknown", null);
                    return new TvWire.Reply("reported", state.equalsIgnoreCase("Active") || state.equalsIgnoreCase("Screen Off"));
                }
                return new TvWire.Reply("sent", null);
            }
            if (action.equals("status")) return new TvWire.Reply("connected", null);
            var keys = keys(lg, action);
            if (keys.isEmpty()) return new TvWire.Reply("unsupported", null);
            try (var pointer = lg ? new TvSocket(target.network(), target.address(), 3001,
                    pointer(text(request(socket, "com.webos.service.networkinput/getPointerInputSocket"), "socketPath"),
                            target.address().getHostAddress()), link.pin, false) : null) {
                for (String key : keys) {
                    if (!allowed.getAsBoolean()) return new TvWire.Reply("blocked", null);
                    if (lg) pointer.send("type:button\nname:" + key + "\n\n");
                    else socket.send(samsungKey(key));
                    if (keys.size() > 1) Thread.sleep(180);
                }
            }
            return new TvWire.Reply("sent", null);
        }
    }
}
