package net.skynes.neronos;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class AgentChat {
    enum Action {
        BATTERY("battery|заряд\\p{L}*|батаре\\p{L}*"), STORAGE("storage|free space|места|памяти"),
        TIME("time|время|времени|час"), DATE("date|дата|число"),
        LIGHT_ON("flashlight|torch|фонар\\p{L}*"), LIGHT_OFF("flashlight|torch|фонар\\p{L}*"),
        APPS("apps|applications|приложени\\p{L}*"), ALARM("alarms?|будильник\\p{L}*");

        private final Pattern subject;

        Action(String words) {
            subject = Pattern.compile("(?<![\\p{L}\\d_])(?:" + words + ")(?![\\p{L}\\d_])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }

        static Action direct(String text) {
            String normalized = LocalCommand.normalizeCommand(text);
            if (normalized.matches("(?:выключи|выключить|отключи|отключить|погаси|погасить) (?:фонарик|фонарь|фонари)")) return LIGHT_OFF;
            if (normalized.matches("(?:включи|включить|зажги) (?:фонарик|фонарь)")) return LIGHT_ON;
            return switch (normalized) {
                case "battery", "battery level", "check battery", "заряд батареи" -> BATTERY;
                case "free storage", "free space" -> STORAGE;
                case "what time is it" -> TIME;
                case "today's date" -> DATE;
                case "turn on the flashlight", "flashlight on" -> LIGHT_ON;
                case "turn off the flashlight", "flashlight off" -> LIGHT_OFF;
                case "open apps" -> APPS;
                case "open alarms" -> ALARM;
                default -> named(LocalCommand.parse(text).name());
            };
        }

        private static Action named(String name) {
            for (Action action : values()) if (action.name().equals(name)) return action;
            return null;
        }

        static Action proposal(String question, String reply) {
            Action action = reply.startsWith("PHONE:") ? named(reply.substring(6).trim()) : null;
            return action != null && action.subject.matcher(question).find() ? action : null;
        }
    }

    static String instructions(String question) {
        StringBuilder available = new StringBuilder();
        for (Action action : Action.values()) {
            if (action.subject.matcher(question).find()) available.append(" PHONE:").append(action.name());
        }
        String normal = "You are Neron. Answer the question briefly in the user's language.";
        if (available.length() == 0) return normal;
        return normal + " Only for a request to operate this phone, reply with one exact action for owner approval:"
                + available + ". Never claim it was executed.";
    }

    static LocalCommand quickCommand(String text) {
        if (text == null || text.length() > 120) return null;
        String normalized = LocalCommand.normalizeCommand(text).replaceFirst("^пожалуйста,? ", "")
                .replaceFirst(",? пожалуйста$", "");
        Action action = switch (normalized) {
            case "который сейчас час", "сколько время", "какое сейчас время", "время сейчас", "скажи время" -> Action.TIME;
            case "какая дата", "какое число", "какая сегодня дата", "what is today's date" -> Action.DATE;
            case "какой заряд батареи", "сколько заряда осталось", "сколько процентов заряда", "заряд телефона" -> Action.BATTERY;
            default -> Action.direct(normalized);
        };
        if (action == null) return null;
        return switch (action) {
            case TIME, DATE, BATTERY, STORAGE -> LocalCommand.valueOf(action.name());
            case LIGHT_ON, LIGHT_OFF -> text.strip().endsWith("?") ? null : LocalCommand.valueOf(action.name());
            default -> null;
        };
    }

    static LocalCommand quickSetting(String text) {
        if (text == null || text.length() > 120 || text.strip().endsWith("?")) return null;
        String normalized = LocalCommand.normalizeCommand(text.replace('‑', '-'))
                .replaceFirst("^пожалуйста,? ", "").replaceFirst(",? пожалуйста$", "")
                .replaceFirst(" на (этом )?телефоне$", "")
                .replaceFirst("^отключи ", "выключи ");
        LocalCommand command = LocalCommand.parseNormalized(normalized);
        return switch (command) {
            case WIFI_ON, WIFI_OFF, BLUETOOTH_ON, BLUETOOTH_OFF -> command;
            default -> null;
        };
    }

    private AgentChat() {}

    static String visibleReply(String raw) {
        String text = raw.strip();
        while (text.startsWith("<think>")) {
            int end = text.indexOf("</think>");
            if (end < 0) return "";
            text = text.substring(end + 8).strip();
        }
        return text;
    }

    static JsonObject request(String session, String text) {
        return request(session, text, "neron-agent");
    }

    static JsonObject freeRequest(String session, String text) {
        return request(session, text, null);
    }

    private static JsonObject request(String session, String text, String model) {
        return request(session, text, model, model == null && session == null ? ScheduledAi.SYSTEM : instructions(text));
    }

    private static JsonObject request(String session, String text, String model, String system) {
        JsonObject message = new JsonObject();
        message.addProperty("role", "user");
        message.addProperty("content", system + "\n\nUser: " + text);
        JsonArray messages = new JsonArray();
        messages.add(message);
        JsonObject body = new JsonObject();
        if (model != null) body.addProperty("model", model);
        if ("neron-agent".equals(model)) body.addProperty("session", session);
        body.addProperty("stream", false);
        body.add("messages", messages);
        return body;
    }

    static String answer(String json) {
        var content = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("choices")
                .get(0).getAsJsonObject().getAsJsonObject("message").getAsJsonPrimitive("content");
        if (!content.isString()) throw new IllegalArgumentException();
        return content.getAsString();
    }

    static final class CloudCall implements NeronAccountChat.Transport, NeronAccountChat.Reader {
        private static final String G4F_AUTO_ENDPOINT = "https://g4f.space/v1/chat/completions";
        private final boolean free;
        final PhoneTrace trace;
        private volatile HttpsURLConnection connection;
        private volatile boolean cancelled;
        private Runnable uploaded;
        private CommandTiming timing;

        void timing(CommandTiming timing) { this.timing = timing; }
        private ChatProgress.Sink progress;
        private int readTimeout = 120_000;
        private volatile okhttp3.WebSocket events;

        void onProgress(ChatProgress.Sink sink) { progress = sink; }

        void allowLongReply() { readTimeout = 600_000; }

        void onUploaded(Runnable callback) { uploaded = callback; }

        String jobStatus(String cookie, UUID chat, UUID job) throws IOException {
            if (free) throw new SecurityException();
            return send(NeronAccountChat.ORIGIN + "/api/neron/v1/me/chats/" + chat + "/agent-jobs/" + job, cookie, null, "job_status");
        }

        CloudCall() { this(PhoneTrace.Source.CHAT); }

        CloudCall(PhoneTrace.Source source) {
            free = false;
            trace = new PhoneTrace(source);
        }

        CloudCall(boolean free) {
            this.free = free;
            trace = free ? null : new PhoneTrace(PhoneTrace.Source.CHAT);
        }

        void cancel() {
            cancelled = true;
            HttpsURLConnection current = connection;
            if (current != null) current.disconnect();
            var stream = events;
            if (stream != null) stream.cancel();
        }

        String sendFree(String session, String text) throws IOException {
            if (!free) throw new IllegalStateException();
            return answer(send(G4F_AUTO_ENDPOINT, null, freeRequest(session, text), null));
        }

        @Override public String post(NeronAccountChat.Route route, String cookie, JsonObject body) throws IOException {
            if (free || cookie == null) throw new SecurityException();
            if (route != NeronAccountChat.Route.REPLY || progress == null || cancelled) return send(route.url, cookie, body, route.operation);
            try {
                if (cookie.startsWith("token=")) {
                    try { events = new ChatProgress(body, cookie, progress).connect(trace); }
                    catch (RuntimeException unavailable) { events = null; }
                }
                return send(route.url, cookie, body, route.operation);
            } finally {
                var stream = events;
                events = null;
                if (stream != null) stream.cancel();
            }
        }

        String scheduled(String system, String text) throws IOException {
            if (!free) throw new IllegalStateException();
            return answer(send(G4F_AUTO_ENDPOINT, null, request(null, text, null, system), null));
        }

        @Override public String get(String cookie, UUID chat, int page) throws IOException {
            if (free || cookie == null || page < 1) throw new SecurityException();
            String path = chat == null ? "list?include_pinned=true&include_folders=true&page=" + page : chat.toString();
            return send(NeronAccountChat.ORIGIN + "/api/v1/chats/" + path, cookie, null, "history");
        }

        private String send(String url, String cookie, JsonObject body, String operation) throws IOException {
            if (cancelled) throw new IOException();
            URL endpoint = new URL(url);
            HttpsURLConnection http = (HttpsURLConnection) endpoint.openConnection();
            if (timing != null) timing.mark("http_start operation=" + operation);
            connection = http;
            try {
                http.setInstanceFollowRedirects(false);
                http.setUseCaches(false);
                http.setConnectTimeout(15_000);
                boolean jobRequest = url.startsWith(NeronAccountChat.ORIGIN + "/api/neron/v1/me/chats/");
                http.setReadTimeout(jobRequest ? 15_000 : NeronAccountChat.Route.REPLY.url.equals(url) ? readTimeout : 120_000);
                http.setRequestMethod(body == null ? "GET" : "POST");
                if (jobRequest) http.setRequestProperty("Authorization", "Bearer " + cookie.substring("token=".length()));
                else if (!free) http.setRequestProperty("Cookie", cookie);
                http.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (free) http.setRequestProperty("X-Request-Id", UUID.randomUUID().toString());
                else trace.headers(operation, http::setRequestProperty);
                if (body != null) {
                    byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                    http.setDoOutput(true);
                    http.setFixedLengthStreamingMode(payload.length);
                    if (cancelled) throw new IOException();
                    try (var output = http.getOutputStream()) { output.write(payload); }
                    if (!cancelled && uploaded != null && NeronAccountChat.Route.REPLY.url.equals(url)) uploaded.run();
                }
                if (cancelled) throw new IOException();
                int status = http.getResponseCode();
                if (timing != null) timing.mark("http_response operation=" + operation + " status=" + status);
                if (status == 401 || status == 403) throw new SecurityException();
                if (status != 200) {
                    throw new IOException("HTTP " + status);
                }
                try (var input = http.getInputStream()) {
                    int limit = body == null ? 8388608 : 524288;
                    byte[] bytes = input.readNBytes(limit + 1);
                    if (bytes.length > limit) throw new IOException();
                    return new String(bytes, StandardCharsets.UTF_8);
                }
            } catch (IOException | RuntimeException failure) {
                if (timing != null) timing.mark("http_failed operation=" + operation + " reason=" + failure.getClass().getSimpleName());
                throw failure;
            } finally {
                connection = null;
                http.disconnect();
            }
        }
    }
}
