package net.skynes.neronos;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.f2p.neron.R;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class HomeTasks {
    private static final int LIMIT = 6;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ScheduledExecutorService WORK = Executors.newScheduledThreadPool(LIMIT);
    private static final ArrayList<Task> ACTIVE = new ArrayList<>();
    private static final ArrayList<Runnable> OBSERVERS = new ArrayList<>();

    static void observe(Runnable callback) { OBSERVERS.add(callback); }
    static void forget(Runnable callback) { OBSERVERS.remove(callback); }

    static List<Task> active() {
        return ACTIVE.stream().filter(task -> !task.thread.account.changed()).toList();
    }

    static int overall(List<Task> tasks) {
        if (tasks.isEmpty()) return 100;
        int total = 0;
        for (var task : tasks) {
            if (task.percent < 0) return -1;
            total += task.percent;
        }
        return Math.round((float) total / tasks.size());
    }

    static Task register(DragonThread thread, String text, boolean photo) {
        if (ACTIVE.size() >= LIMIT) return null;
        var task = new Task(thread, text, photo);
        ACTIVE.add(task);
        task.changed();
        return task;
    }

    static Task start(DragonThread thread, String text, byte[] photo, CommandTiming timing) {
        var task = register(thread, text, photo != null);
        if (task == null) {
            timing.mark("home_limit");
            return null;
        }
        task.timing = timing;
        task.call.timing(timing);
        byte[] image = photo == null ? null : photo.clone();
        WORK.execute(() -> task.send(image));
        return task;
    }

    static UUID jobId(String response) {
        try {
            var receipt = JsonParser.parseString(response).getAsJsonObject();
            if (receipt.has("backgroundJobId")) return UUID.fromString(receipt.get("backgroundJobId").getAsString());
            var metadata = receipt.getAsJsonObject("neron");
            if (metadata != null && metadata.has("backgroundJob"))
                return UUID.fromString(metadata.getAsJsonObject("backgroundJob").get("id").getAsString());
        } catch (RuntimeException malformed) { return null; }
        return null;
    }

    static int jobPercent(JsonObject job) {
        if (!job.has("plan") || !job.get("plan").isJsonObject()) return -1;
        var progress = job.getAsJsonObject("plan").get("progress");
        return progress != null && progress.isJsonObject() ? ChatProgress.percent(progress.getAsJsonObject()) : -1;
    }

    static String jobAnswer(JsonObject job, boolean waiting) {
        var payload = job.get(waiting ? "awaitingUser" : "result");
        if (payload == null || !payload.isJsonObject()) return "";
        var value = payload.getAsJsonObject().get(waiting ? "content" : "reply");
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? AgentChat.visibleReply(value.getAsString()) : "";
    }

    static final class Task implements ChatProgress.Sink {
        final DragonThread thread;
        final String question;
        final boolean photo;
        final AgentChat.CloudCall call = new AgentChat.CloudCall(PhoneTrace.Source.HOME);
        volatile boolean finished;
        int percent = -1, error;
        private int label;
        private String description;
        private UUID job;
        private CommandTiming timing;
        Runnable observer;

        Task(DragonThread thread, String question, boolean photo) {
            this.thread = thread;
            this.question = question;
            this.photo = photo;
            label = photo ? R.string.dragon_uploading : R.string.dragon_sending;
            call.allowLongReply();
            call.onProgress(this);
            call.onUploaded(() -> {
                timing.mark("uploaded");
                update(R.string.dragon_waiting, null);
            });
        }

        String status(Context context) {
            String text = label == 0 ? description : context.getString(label);
            return percent < 0 ? text : context.getString(R.string.home_task_percent, percent, text);
        }

        private void changed() {
            if (observer != null) observer.run();
            for (var listener : List.copyOf(OBSERVERS)) listener.run();
        }

        @Override public void update(int resource, String text) {
            MAIN.post(() -> {
                if (finished) return;
                label = resource;
                description = text;
                changed();
            });
        }

        @Override public void percent(int value) {
            MAIN.post(() -> {
                if (finished || percent == value) return;
                percent = value;
                changed();
            });
        }

        private void send(byte[] image) {
            try {
                String answer = thread.account.send((route, cookie, body) -> {
                    String result = call.post(route, cookie, body);
                    if (route == NeronAccountChat.Route.REPLY) job = jobId(result);
                    return result;
                }, question, image, true);
                if (job == null) complete(answer, 0);
                else poll(0);
            } catch (SecurityException denied) { complete(null, R.string.agent_auth); }
            catch (Exception | LinkageError failure) {
                timing.mark("home_failed reason=" + failure.getClass().getSimpleName());
                complete(null, R.string.dragon_failed);
            }
            finally { if (image != null) Arrays.fill(image, (byte) 0); }
        }

        private void poll(int attempts) {
            if (finished) return;
            try {
                var snapshot = thread.account.jobStatus(call, job);
                String status = snapshot.get("status").getAsString();
                switch (status) {
                    case "queued", "running", "resuming", "settling", "supervisor_pausing", "waiting_children" -> {
                        int progress = jobPercent(snapshot);
                        update(status.equals("queued") ? R.string.home_task_queued : R.string.home_task_running, null);
                        percent(progress);
                        WORK.schedule(() -> poll(0), 5, TimeUnit.SECONDS);
                    }
                    case "completed", "awaiting_user" -> {
                        String answer = jobAnswer(snapshot, status.equals("awaiting_user"));
                        complete(answer.isEmpty() ? null : answer, answer.isEmpty() ? R.string.home_task_check_chat : 0);
                    }
                    case "cancelled" -> complete(null, R.string.talk_cancelled);
                    default -> complete(null, R.string.home_task_check_chat);
                }
            } catch (SecurityException denied) { complete(null, R.string.agent_auth); }
            catch (Exception failure) {
                if (finished) return;
                if (attempts >= 3) { complete(null, R.string.home_task_check_chat); return; }
                timing.mark("poll_retry reason=" + failure.getClass().getSimpleName());
                update(R.string.home_task_reconnecting, null);
                WORK.schedule(() -> poll(attempts + 1), 5L << attempts, TimeUnit.SECONDS);
            }
        }

        void cancel() {
            if (finished) return;
            call.cancel();
            finish(null, R.string.talk_cancelled);
        }

        private void complete(String answer, int problem) { MAIN.post(() -> finish(answer, problem)); }

        void finish(String answer, int problem) {
            if (finished) return;
            finished = true;
            ACTIVE.remove(this);
            error = thread.account.changed() ? R.string.agent_auth : problem;
            if (timing != null) timing.mark(error == 0 ? "answer" : error == R.string.talk_cancelled ? "cancelled"
                    : error == R.string.agent_auth ? "auth_failed" : "home_no_answer");
            if (error == 0) thread.turns.add(new DragonThread.Turn(question, photo, answer));
            changed();
            observer = null;
        }
    }
}
