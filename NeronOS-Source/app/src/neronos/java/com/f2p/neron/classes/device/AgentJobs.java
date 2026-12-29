package com.f2p.neron.classes.device;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.PersistableBundle;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import net.skynes.neronos.BackgroundRuleApi;
import net.skynes.neronos.McpJournal;
import net.skynes.neronos.ScheduledAi;

public final class AgentJobs extends JobService {
    private static final String STORE = "neron-agent-jobs";
    private static final Gson JSON = new Gson();
    private static final int LIMIT = 24;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final HashMap<Integer, Future<?>> running = new HashMap<>();

    private static final class Task {
        String id, grant, scope, action, schedule, result, trace;
        long next, last;
        int job;
        boolean paused;

        JsonObject view(boolean full) {
            var data = new JsonObject();
            boolean preview = !full && ScheduledAi.matches(action);
            data.addProperty("id", id);
            data.addProperty("action", preview ? action.substring(0, action.indexOf(':') + 1) : action);
            data.addProperty("schedule", schedule);
            data.addProperty("state", paused ? "paused" : next > 0 ? "scheduled" : "running".equals(result) ? "running" : "finished");
            if (next > 0 && !paused) data.addProperty("next_at", Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
            if (last > 0) data.addProperty("last_at", Instant.ofEpochMilli(last).toString());
            if (result != null) data.addProperty("result", preview && result.startsWith("answer: ") ? "answer_ready" : result);
            if (full && trace != null) data.addProperty("tool_log", trace);
            return data;
        }
    }

    static long next(String schedule, long now, long previous, ZoneId zone) {
        if (schedule.matches("daily:(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
            var clock = LocalTime.parse(schedule.substring(6));
            var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
            var fire = date.atTime(clock).atZone(zone);
            if (fire.toInstant().toEpochMilli() <= now) fire = date.plusDays(1).atTime(clock).atZone(zone);
            return fire.toInstant().toEpochMilli();
        }
        if (!schedule.matches("(?:after|every):[1-9][0-9]{0,4}")) throw new IllegalArgumentException();
        long minutes = Long.parseLong(schedule.substring(6));
        boolean repeat = schedule.startsWith("every:");
        if (minutes > 43200 || repeat && minutes < 15) throw new IllegalArgumentException();
        long period = minutes * 60000;
        if (previous == 0) return now + period;
        if (!repeat) return 0;
        return previous + (Math.max(0, now - previous) / period + 1) * period;
    }

    static boolean validAction(String action) {
        return ScheduledAi.valid(action) || Set.of("vpn_repair", "vpn_status", "battery", "storage").contains(action)
                || action.startsWith("remind:") && action.length() <= 147 && !action.substring(7).isBlank()
                && !action.contains("://") && action.chars().noneMatch(Character::isISOControl);
    }

    private static SharedPreferences store(Context app) { return app.getSharedPreferences(STORE, MODE_PRIVATE); }
    private static JobScheduler jobs(Context app) { return app.getSystemService(JobScheduler.class).forNamespace(STORE); }
    private static Task read(Context app, String id) { return JSON.fromJson(store(app).getString(id, null), Task.class); }
    private static boolean save(Context app, Task task) { return store(app).edit().putString(task.id, JSON.toJson(task)).commit(); }

    private static boolean arm(Context app, Task task) {
        int old = task.job;
        task.job = 0;
        if (!task.paused && task.next > 0) {
            var extras = new PersistableBundle();
            extras.putString("task", task.id);
            int id = store(app).getInt("serial", 0) + 1;
            if (!store(app).edit().putInt("serial", id).commit()) return false;
            long delay = Math.max(0, task.next - System.currentTimeMillis());
            var builder = new JobInfo.Builder(id, new ComponentName(app, AgentJobs.class))
                    .setPersisted(true).setExtras(extras).setMinimumLatency(delay);
            if (BackgroundRuleApi.chargingOnly(app)) builder.setRequiresCharging(true);
            else builder.setOverrideDeadline(delay + 300000);
            if (jobs(app).schedule(builder.build()) != JobScheduler.RESULT_SUCCESS) return false;
            task.job = id;
        }
        if (!save(app, task)) {
            if (task.job != 0) jobs(app).cancel(task.job);
            return false;
        }
        if (old != 0) jobs(app).cancel(old);
        return true;
    }

    public static void revoke(Context app) {
        synchronized (RemoteAccess.class) {
            if (store(app).getAll().isEmpty()) return;
            jobs(app).cancelAll();
            store(app).edit().clear().commit();
        }
    }

    public static void restore(Context app, boolean clockChanged) {
        synchronized (RemoteAccess.class) {
            String grant = RemoteAccess.fullGrant(app);
            if (grant == null) return;
            for (String id : store(app).getAll().keySet()) {
                if (id.equals("serial")) continue;
                Task task = read(app, id);
                if (task == null || !grant.equals(task.grant) || task.paused || task.next == 0) continue;
                if (clockChanged && task.schedule.startsWith("daily:")) task.next = next(task.schedule, System.currentTimeMillis(), 0, ZoneId.systemDefault());
                if (!arm(app, task)) {
                    task.paused = true;
                    task.result = "schedule_failed";
                    save(app, task);
                }
            }
        }
    }

    private static JsonObject status(String value) {
        var data = new JsonObject();
        data.addProperty("status", value);
        return data;
    }

    private static String text(JsonObject args, String key) {
        var value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
        return value.getAsString();
    }

    public static JsonObject local(Context app, String name, JsonObject args) {
        return call(app, "local", name, args);
    }

    static JsonObject call(Context app, String scope, String name, JsonObject args) {
        synchronized (RemoteAccess.class) {
            String grant = RemoteAccess.fullGrant(app);
            if (grant == null || app.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) return status("blocked");
            try {
                boolean owner = scope.equals("local");
                if (name.equals("nos_schedule_list")) {
                    var response = status("ok");
                    var tasks = new JsonArray();
                    for (String id : store(app).getAll().keySet()) {
                        if (id.equals("serial")) continue;
                        Task task = read(app, id);
                        if (task != null && grant.equals(task.grant) && (owner || scope.equals(task.scope))) tasks.add(task.view(owner));
                    }
                    response.add("tasks", tasks);
                    return response;
                }
                if (name.equals("nos_schedule_create")) {
                    Task task = new Task();
                    task.action = text(args, "action");
                    task.schedule = text(args, "schedule");
                    if (!validAction(task.action) || task.action.startsWith("vpn_") && !NeronVpnService.available()) return status("invalid_action");
                    task.next = next(task.schedule, System.currentTimeMillis(), 0, ZoneId.systemDefault());
                    task.scope = scope;
                    task.grant = grant;
                    task.id = UUID.randomUUID().toString().substring(0, 8);
                    if (store(app).getAll().size() >= LIMIT + 1 || store(app).contains(task.id)) return status("limit");
                    if (!arm(app, task)) return status("schedule_failed");
                    var response = status("created");
                    response.add("task", task.view(true));
                    return response;
                }
                if (!name.equals("nos_schedule_manage")) return status("blocked");
                String id = text(args, "id");
                if (!id.matches("[a-f0-9]{8}")) return status("not_found");
                Task task = read(app, id);
                if (task == null || !grant.equals(task.grant) || !owner && !scope.equals(task.scope)) return status("not_found");
                String op = text(args, "operation");
                if (op.equals("result")) {
                    var response = status("ok");
                    response.add("task", task.view(true));
                    return response;
                }
                if (op.equals("cancel")) {
                    if (!store(app).edit().remove(id).commit()) return status("failed");
                    if (task.job != 0) jobs(app).cancel(task.job);
                    return status("cancelled");
                }
                if (!Set.of("pause", "resume").contains(op) || task.next == 0) return status("invalid_operation");
                task.paused = op.equals("pause");
                if (!task.paused && task.next <= System.currentTimeMillis() && !task.schedule.startsWith("after:"))
                    task.next = next(task.schedule, System.currentTimeMillis(), task.next, ZoneId.systemDefault());
                if (!arm(app, task)) return status("schedule_failed");
                return status(task.paused ? "paused" : "resumed");
            } catch (IllegalArgumentException invalid) { return status("invalid_input"); }
            catch (RuntimeException unavailable) { return status("schedule_failed"); }
        }
    }

    private void runTask(JobParameters params, long started) {
        String id = params.getExtras().getString("task");
        Task task;
        synchronized (RemoteAccess.class) {
            task = read(this, id);
            if (task == null || task.paused || task.job != params.getJobId() || !task.grant.equals(RemoteAccess.fullGrant(this))) return;
            long now = System.currentTimeMillis();
            if (task.next > now || BackgroundRuleApi.defer(this)) {
                task.job = 0;
                arm(this, task);
                return;
            }
            task.last = now;
            task.result = "running";
            task.trace = null;
            task.next = next(task.schedule, now, task.next, ZoneId.systemDefault());
            task.job = 0;
            if (!arm(this, task)) {
                task.paused = true;
                task.result = "schedule_failed";
                save(this, task);
                return;
            }
        }
        BooleanSupplier allowed = () -> {
            synchronized (RemoteAccess.class) {
                Task current = read(this, id);
                return !Thread.currentThread().isInterrupted() && current != null && !current.paused && current.last == task.last
                        && task.grant.equals(RemoteAccess.fullGrant(this));
            }
        };
        long prepared = System.nanoTime();
        String result;
        try {
            result = !allowed.getAsBoolean() ? "cancelled" : !BackgroundRuleApi.reserve(this) ? "budget_exceeded" : execute(task, allowed);
        } catch (RuntimeException | LinkageError failure) { result = "failed"; }
        long executed = System.nanoTime();
        synchronized (RemoteAccess.class) {
            Task current = read(this, id);
            if (current != null && current.last == task.last) {
                current.result = allowed.getAsBoolean() ? result : "cancelled";
                save(this, current);
            }
        }
        if (task.action.startsWith("agent_local:")) android.util.Log.i("NeronJobTime",
                "queue_arm_ms=" + (prepared - started) / 1_000_000 + " execute_ms=" + (executed - prepared) / 1_000_000
                        + " finish_ms=" + (System.nanoTime() - executed) / 1_000_000);
    }

    private String execute(Task task, BooleanSupplier allowed) {
        var trace = new McpJournal.Session();
        if (ScheduledAi.matches(task.action)) return ScheduledAi.run(this, task.action, allowed, (name, active) -> {
            long before = System.nanoTime();
            String observation = invoke(task, name, active, trace);
            long observed = System.nanoTime();
            synchronized (RemoteAccess.class) {
                if (!allowed.getAsBoolean()) return "cancelled";
                Task current = read(this, task.id);
                current.trace = (current.trace == null ? "" : current.trace + "\n") + name + ": " + observation;
                if (!save(this, current)) throw new IllegalStateException();
            }
            if (task.action.startsWith("agent_local:")) android.util.Log.i("NeronJobTime",
                    "tool_ms=" + (observed - before) / 1_000_000 + " trace_ms=" + (System.nanoTime() - observed) / 1_000_000);
            return observation;
        });
        if (task.action.startsWith("remind:")) {
            var notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(STORE, "Задачи агента", NotificationManager.IMPORTANCE_DEFAULT));
            if (!notifications.areNotificationsEnabled() || notifications.getNotificationChannel(STORE).getImportance() == NotificationManager.IMPORTANCE_NONE) return "notifications_disabled";
            if (!allowed.getAsBoolean()) return "cancelled";
            notifications.notify(task.id, 1, new Notification.Builder(this, STORE).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Напоминание агента").setContentText(task.action.substring(7)).setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).build());
            return "notified";
        }
        return invoke(task, task.action, allowed, trace);
    }

    private String invoke(Task task, String name, BooleanSupplier allowed, McpJournal.Session trace) {
        if (!allowed.getAsBoolean()) return "cancelled";
        if (name.equals("vpn_repair")) {
            var args = new JsonObject();
            args.add("links", new JsonArray());
            try (var log = new McpJournal(this, McpJournal.Source.SCHEDULED, "nos_vpn_repair", task.scope, trace)) {
                var report = log.result(VpnPool.call(this, task.scope, "nos_vpn_repair", args, allowed));
                report.remove("observations");
                return report.toString();
            }
        }
        if (name.equals("vpn_status")) {
            try (var log = new McpJournal(this, McpJournal.Source.SCHEDULED, "nos_vpn_status", task.scope, trace)) {
                return log.result(NeronVpnService.status()).get("status").getAsString();
            }
        }
        return BackgroundRuleApi.readMetric(ScheduledAi.metricContext(this, task.action), name, trace);
    }

    @Override public boolean onStartJob(JobParameters params) {
        long started = System.nanoTime();
        running.put(params.getJobId(), worker.submit(() -> {
            try { runTask(params, started); }
            finally { getMainExecutor().execute(() -> { if (running.remove(params.getJobId()) != null) jobFinished(params, false); }); }
        }));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        var future = running.remove(params.getJobId());
        if (future != null) future.cancel(true);
        return true;
    }

    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
