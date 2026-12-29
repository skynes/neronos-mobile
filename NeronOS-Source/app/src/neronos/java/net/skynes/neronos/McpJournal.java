package net.skynes.neronos;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class McpJournal implements AutoCloseable {
    public enum Source { WORKER, PEER, BACKGROUND, LAN, LOCAL_CHAT, LOCAL_VOICE, AGENT_CHAT, SCHEDULED }
    private static final int LIMIT = 512;
    private static final int RECENT = 24;
    private static final int OPEN_LIMIT = 16;
    private static volatile int generation;
    private static final String STORE = "mcp_calls_v1";
    private static final String SALT = UUID.randomUUID().toString();
    private static final Set<String> SUCCESS = Set.of("done", "ok", "completed", "reported", "listed", "created",
            "observed", "active", "closed", "verified", "reset", "already_connected", "already_set", "already_installed",
            "connected", "disconnected", "started", "saved", "forgotten_locally", "installed", "applied", "sent",
            "updated", "unchanged", "validated", "renamed");
    private static final Set<String> PENDING = Set.of("pending_confirmation", "pending_execution", "awaiting_local_input",
            "submitted", "dispatched", "downloading", "waiting_store", "waiting_appgallery", "external_search", "queued", "running",
            "starting", "stopping", "consent_required");
    private static final Set<String> FAILURE = Set.of("exception", "failed", "blocked", "denied", "unavailable", "busy",
            "cancelled", "timeout", "expired", "not_found", "invalid_input", "unsupported", "not_ready", "permission_denied",
            "wifi_disabled", "network_not_visible", "save_failed", "unsupported_security", "invalid_config", "probe_failed",
            "engine_unavailable", "update_failed", "stale_frame", "stale_state", "no_unique_target", "no_unique_field",
            "accessibility_required", "window_unavailable", "frame_too_large", "isolation_unavailable", "scenario_missing",
            "schedule_failed", "stopped", "unknown", "start_failed", "network_unavailable", "other_vpn_active", "not_running",
            "source_unavailable", "registration_rate_limited", "no_new_nodes", "no_healthy_nodes",
            "probe_required", "nodes_failed", "pinned_routes", "kept_previous", "test_required", "secret_unavailable");

    public static final class Session {
        private String id = UUID.randomUUID().toString();
        private String agent;
        private int step;
        private int epoch = generation;
        private long first, last;

        private void resume(Context context, long now, long time) {
            var entries = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getAll();
            for (var row : entries.values()) {
                if (!(row instanceof String json) || !json.contains(agent)) continue;
                try {
                    var saved = JsonParser.parseString(json).getAsJsonObject();
                    if (!saved.has("agent") || !agent.equals(saved.get("agent").getAsString())) continue;
                    int number = saved.get("step").getAsInt();
                    if (number <= step) continue;
                    long gap = Math.max(0, time - saved.get("time_ms").getAsLong());
                    first = now - saved.get("offset_ms").getAsLong() - gap;
                    id = saved.get("session").getAsString();
                    step = number;
                } catch (RuntimeException malformed) {}
            }
        }

        private void start(Context context, JsonObject event, long now) {
            if (epoch != generation) {
                epoch = generation;
                id = UUID.randomUUID().toString();
                step = 0;
            }
            if (agent != null) {
                if (step == 0) resume(context, now, event.get("time_ms").getAsLong());
                event.addProperty("agent", agent);
            }
            if (step == 0) first = now;
            event.addProperty("session", id);
            event.addProperty("step", ++step);
            event.addProperty("offset_ms", now - first);
        }
    }

    public static final class RemoteSessions {
        private final LinkedHashMap<String, Session> chats = new LinkedHashMap<>();
        private final LinkedHashMap<String, Session> agents = new LinkedHashMap<>();

        public synchronized Session forAgent(String tag) {
            if (tag == null || !tag.matches("[a-f0-9]{32}")) return null;
            var session = agents.remove(tag);
            if (session == null) {
                session = new Session();
                session.agent = UUID.nameUUIDFromBytes(tag.getBytes(StandardCharsets.US_ASCII)).toString();
            }
            if (agents.size() >= 64) agents.remove(agents.keySet().iterator().next());
            agents.put(tag, session);
            return session;
        }

        public synchronized Session forScope(String scope) {
            if (scope == null || !scope.matches("[a-f0-9]{64}")) return new Session();
            return recent(scope);
        }

        public synchronized Session forCall(String agentSession, String chatTag, String scope, Session legacy) {
            var agent = forAgent(agentSession);
            if (agent != null) return agent;
            if (validChatTag(chatTag)) return recent(chatTag);
            return legacy != null ? legacy : forScope(scope);
        }

        private Session recent(String scope) {
            long now = SystemClock.elapsedRealtime();
            var session = chats.remove(scope);
            if (session == null || now - session.last >= 15 * 60_000L) session = new Session();
            session.last = now;
            if (chats.size() >= 64) chats.remove(chats.keySet().iterator().next());
            chats.put(scope, session);
            return session;
        }
    }

    private final Context context;
    private final JsonObject event = new JsonObject();
    private final long started;
    private final int epoch;
    private String openKey, openRow;
    private String status = "exception";

    private static boolean validChatTag(String tag) {
        return tag != null && tag.matches("[a-f0-9]{16}");
    }

    public McpJournal(Context context, Source source, String tool, String scope) {
        this(context, source, tool, scope, new Session());
    }

    public McpJournal(Context context, Source source, String tool, String scope, Session session) {
        this(context, source, tool, scope, session, null);
    }

    public McpJournal(Context context, Source source, String tool, String scope, Session session, String chatTag) {
        this.context = context;
        event.addProperty("source", source.name());
        event.addProperty("tool", tool);
        if (validChatTag(chatTag)) event.addProperty("chat", chatTag);
        if (scope != null && scope.matches(source == Source.LAN ? "[a-f0-9]{32}" : "[a-f0-9]{64}")) {
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest((SALT + scope).getBytes(StandardCharsets.UTF_8));
                event.addProperty("caller", android.util.Base64.encodeToString(hash, 0, 9,
                        android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE));
            } catch (java.security.NoSuchAlgorithmException unavailable) {}
        }
        synchronized (McpJournal.class) {
            epoch = generation;
            event.addProperty("time_ms", System.currentTimeMillis());
            try {
                session.start(context, event, SystemClock.elapsedRealtime());
                var store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
                int slot = store.getInt("opening", 0);
                openKey = "open" + slot;
                openRow = event.toString();
                store.edit().putString(openKey, openRow).putInt("opening", (slot + 1) % OPEN_LIMIT).apply();
            } catch (RuntimeException unavailable) {}
        }
        started = SystemClock.elapsedRealtime();
    }

    public void status(String value) {
        String tool = event.get("tool").getAsString();
        if (tool.equals("nos_vpn_status") && Set.of("running", "stopped", "starting", "stopping", "start_failed").contains(value)
                || tool.equals("nos_vpn_disconnect") && value.equals("stopped")) value = "done";
        status = SUCCESS.contains(value) || PENDING.contains(value) || FAILURE.contains(value) ? value : "unclassified";
    }

    public JsonObject result(JsonObject result) {
        if (result == null) return null;
        var value = result.get("status");
        if (value == null) status("done");
        else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) status(value.getAsString());
        else status("unknown");
        if (status.equals("done") && event.get("tool").getAsString().equals("nos_exec")
                && result.has("data") && result.get("data").isJsonObject()) {
            var data = result.getAsJsonObject("data");
            if (new com.google.gson.JsonPrimitive(true).equals(data.get("timed_out"))) status("timeout");
            else if (data.has("exit_code") && !new com.google.gson.JsonPrimitive(0).equals(data.get("exit_code"))) status("failed");
        }
        return result;
    }

    @Override public void close() {
        event.addProperty("duration_ms", SystemClock.elapsedRealtime() - started);
        event.addProperty("status", status);
        if (SUCCESS.contains(status) || FAILURE.contains(status)) event.addProperty("success", SUCCESS.contains(status));
        try {
            synchronized (McpJournal.class) {
                if (epoch != generation) return;
                var store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
                int next = store.getInt("next", 0);
                var edit = store.edit().putString("call" + next, event.toString()).putInt("next", (next + 1) % LIMIT);
                if (openRow != null && openRow.equals(store.getString(openKey, null))) edit.remove(openKey);
                if (Looper.getMainLooper().isCurrentThread()) edit.apply();
                else edit.commit();
            }
        } catch (RuntimeException unavailable) {}
    }

    static synchronized boolean clear(Context context) {
        generation++;
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    record Step(int number, long time, long offset, long duration, String source, String caller, String chat, String tool,
                String status, boolean failed, boolean backend) {}

    record Trace(String id, List<Step> steps) {
        String chat() {
            for (var step : steps) if (validChatTag(step.chat())) return step.chat();
            return null;
        }
        boolean partial() { return steps.get(steps.size() - 1).number() != steps.size(); }
        long lastTime() { return steps.get(steps.size() - 1).time(); }
        long span() {
            return steps.stream().mapToLong(step -> step.offset() + Math.max(0, step.duration())).max().orElse(0)
                    - steps.get(0).offset();
        }
    }

    static List<Trace> sessions(Context context) {
        var groups = new HashMap<String, ArrayList<Step>>();
        var entries = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getAll();
        for (var row : entries.values()) {
            if (!(row instanceof String json)) continue;
            try {
                var event = JsonParser.parseString(json).getAsJsonObject();
                if (!event.has("session") || event.get("session").getAsString().length() != 36) continue;
                var step = new Step(event.get("step").getAsInt(), event.get("time_ms").getAsLong(),
                        event.get("offset_ms").getAsLong(), event.has("duration_ms") ? event.get("duration_ms").getAsLong() : -1,
                        event.get("source").getAsString(), event.has("caller") ? event.get("caller").getAsString() : null,
                        event.has("chat") ? event.get("chat").getAsString() : null,
                        event.get("tool").getAsString(),
                        event.has("status") ? event.get("status").getAsString() : null,
                        event.has("success") && !event.get("success").getAsBoolean(), event.has("agent"));
                groups.computeIfAbsent(event.get("session").getAsString(), ignored -> new ArrayList<>()).add(step);
            } catch (RuntimeException malformed) {}
        }
        var traces = new ArrayList<Trace>();
        groups.forEach((id, steps) -> {
            steps.sort(Comparator.comparingInt(Step::number));
            traces.add(new Trace(id, steps));
        });
        traces.sort(Comparator.comparingLong(Trace::lastTime).reversed());
        return traces;
    }

    private static final class Stats {
        final String name;
        final ArrayList<Long> durations = new ArrayList<>();
        int succeeded, failed, pending;
        long total;
        String lastError;

        Stats(String name) { this.name = name; }

        void add(JsonObject event) {
            long duration = event.get("duration_ms").getAsLong();
            total += duration;
            durations.add(duration);
            if (event.has("success")) {
                if (event.get("success").getAsBoolean()) succeeded++;
                else {
                    failed++;
                    if (lastError == null) lastError = event.get("status").getAsString();
                }
            } else if (PENDING.contains(event.get("status").getAsString())) pending++;
        }

        JsonObject summary() {
            durations.sort(null);
            int count = durations.size();
            var data = new JsonObject();
            data.addProperty("tool", name);
            data.addProperty("count", count);
            data.addProperty("succeeded", succeeded);
            data.addProperty("failed", failed);
            data.addProperty("pending", pending);
            data.addProperty("unclassified", count - succeeded - failed - pending);
            data.addProperty("avg_ms", Math.round((double) total / count));
            data.addProperty("p95_ms", durations.get((95 * count - 1) / 100));
            data.addProperty("max_ms", durations.get(count - 1));
            if (lastError != null) data.addProperty("last_error", lastError);
            return data;
        }
    }

    static JsonObject snapshot(Context context) {
        var tools = new HashMap<String, Stats>();
        var recent = new JsonArray();
        var report = new JsonObject();
        long since = Long.MAX_VALUE;
        int count = 0;
        try {
            var entries = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getAll();
            int next = entries.get("next") instanceof Integer index ? index : 0;
            for (int offset = 1; offset <= LIMIT; offset++) {
                Object row = entries.get("call" + ((next + LIMIT - offset) % LIMIT));
                if (!(row instanceof String json)) continue;
                var event = JsonParser.parseString(json).getAsJsonObject();
                since = Math.min(since, event.get("time_ms").getAsLong());
                tools.computeIfAbsent(event.get("tool").getAsString(), Stats::new).add(event);
                if (count++ < RECENT) {
                    var safe = new JsonObject();
                    for (String field : List.of("time_ms", "duration_ms", "tool", "source", "caller", "status", "success")) {
                        if (event.has(field)) safe.add(field, event.get(field));
                    }
                    recent.add(safe);
                }
            }
        } catch (RuntimeException unavailable) { return null; }
        report.addProperty("count", count);
        if (count > 0) report.addProperty("since_ms", since);
        var summary = new JsonArray();
        tools.values().stream().sorted(Comparator.comparingInt((Stats stats) -> -stats.durations.size())
                .thenComparing(stats -> stats.name)).forEach(stats -> summary.add(stats.summary()));
        report.add("tools", summary);
        report.add("recent", recent);
        return report;
    }
}
