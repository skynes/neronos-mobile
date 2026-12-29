package net.skynes.neronos;

import com.f2p.neron.R;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class ChatProgress extends WebSocketListener {
    interface Sink {
        void update(int label, String description);
        default void percent(int value) {}
    }

    static int percent(JsonObject data) {
        for (String key : java.util.List.of("progress_percent", "percent")) {
            var value = data.get(key);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) continue;
            double number = value.getAsDouble();
            if (number >= 0 && number <= 100) return (int) Math.round(number);
        }
        return -1;
    }

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).retryOnConnectionFailure(false).build();
    private final String chat, reply;
    private final Sink sink;
    private String token;

    ChatProgress(JsonObject body, String cookie, Sink sink) {
        chat = body.get("chat_id").getAsString();
        reply = body.get("id").getAsString();
        token = cookie.substring("token=".length());
        this.sink = sink;
    }

    WebSocket connect(PhoneTrace trace) {
        var request = new Request.Builder().url(NeronAccountChat.ORIGIN + "/ws/socket.io/?EIO=4&transport=websocket").build();
        return CLIENT.newWebSocket(trace.tag(request, "progress"), this);
    }

    @Override public void onMessage(WebSocket socket, String text) {
        if (text.equals("2")) { socket.send("3"); return; }
        if (text.startsWith("0{") && token != null) {
            var auth = new JsonObject();
            auth.addProperty("token", token);
            token = null;
            socket.send("40" + auth);
            return;
        }
        event(text);
    }

    void event(String text) {
        if (!text.startsWith("42[") || text.length() > 65536) return;
        try {
            var packet = JsonParser.parseString(text.substring(2)).getAsJsonArray();
            if (packet.size() < 2 || !"events".equals(packet.get(0).getAsString())) return;
            var envelope = packet.get(1).getAsJsonObject();
            if (!chat.equals(envelope.get("chat_id").getAsString()) || !reply.equals(envelope.get("message_id").getAsString())
                    || flag(envelope, "internal")) return;
            var event = envelope.getAsJsonObject("data");
            if (!"status".equals(event.get("type").getAsString())) return;
            var data = event.getAsJsonObject("data");
            if (flag(data, "hidden")) return;
            if (flag(data, "done")) { sink.percent(-1); sink.update(R.string.dragon_waiting, null); return; }
            int percent = percent(data);
            if (percent >= 0) sink.percent(percent);
            String action = data.has("action") ? data.get("action").getAsString() : "";
            int label = switch (action) {
                case "web_search", "web_search_queries_generated" -> R.string.dragon_web;
                case "knowledge_search" -> R.string.dragon_knowledge;
                default -> 0;
            };
            if (label != 0) sink.update(label, null);
            else if (data.has("description") && data.get("description").isJsonPrimitive()) {
                String description = data.get("description").getAsString().strip();
                if (!description.isEmpty() && description.length() <= 160 && !description.contains("<")) {
                    sink.update(0, description.replace('\n', ' '));
                }
            }
        } catch (RuntimeException malformed) { return; }
    }

    private static boolean flag(JsonObject object, String key) {
        return object.has(key) && object.get(key).getAsBoolean();
    }

    @Override public void onClosing(WebSocket socket, int code, String reason) { socket.close(1000, null); }
}
