package net.skynes.neronos;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.BatteryManager;

import com.f2p.neron.R;

import java.util.UUID;

import static com.f2p.neron.classes.capabilities.PolicyEngine.Source;
import static net.skynes.neronos.TaskJournal.Action;
import static net.skynes.neronos.TaskJournal.Outcome;

/** Shared, bounded execution path for time and network background rules. */
final class BackgroundRuleExecutor {
    enum Resolution { RETRY, COMPLETE, CANCEL }

    private BackgroundRuleExecutor() {}

    static void restoreInterrupted(Context context) {
        for (String id : TaskPlanCheckpointStore.activeIds(context)) {
            TaskPlan plan = TaskPlanCheckpointStore.load(context, id);
            if (plan == null || plan.current() == null) continue;
            if (plan.markUnknown() && !TaskPlanCheckpointStore.save(context, id, plan,
                    TaskPlanCheckpointStore.rule(context, id, plan))) continue;
            if (plan.current().state() == TaskPlan.State.UNKNOWN) notifyRecovery(context, id, plan);
        }
    }

    static void execute(Context context, BackgroundRuleStore.Rule rule) {
        String checkpointId = rule.id();
        TaskPlan previous = TaskPlanCheckpointStore.load(context, checkpointId);
        if (previous != null && previous.active()) {
            if (previous.current() != null && previous.current().state() == TaskPlan.State.RUNNING) {
                previous.markUnknown();
                TaskPlanCheckpointStore.save(context, checkpointId, previous, rule);
            }
            notifyRecovery(context, checkpointId, previous);
            return;
        }

        TaskPlan plan = TaskPlan.of(rule.commands());
        if (!plan.start() || !TaskPlanCheckpointStore.save(context, checkpointId, plan, rule)) {
            record(context, rule.command(), Outcome.ERROR);
            AmbientEvents.send(context, "error");
            notifyResult(context, rule.id(), context.getString(R.string.local_failure));
            return;
        }
        runPlan(context, rule, plan);
    }

    static boolean resolve(Context context, String checkpointId, Resolution resolution) {
        TaskPlan plan = TaskPlanCheckpointStore.load(context, checkpointId);
        if (plan == null || !plan.active() || plan.current() == null
                || plan.current().state() != TaskPlan.State.UNKNOWN || resolution == null) return false;
        BackgroundRuleStore.Rule rule = TaskPlanCheckpointStore.rule(context, checkpointId, plan);
        LocalCommand command = plan.current().command();
        if (!plan.recover(TaskPlan.Recovery.valueOf(resolution.name()))) return false;
        if (!TaskPlanCheckpointStore.save(context, checkpointId, plan, rule)) return false;
        if (resolution == Resolution.CANCEL) {
            record(context, command, Outcome.CANCELLED);
            AmbientEvents.send(context, "idle");
            notifyResult(context, checkpointId, context.getString(R.string.background_recovery_cancelled));
            return true;
        }
        if (resolution == Resolution.COMPLETE && plan.done()) {
            record(context, command, Outcome.DONE);
            AmbientEvents.send(context, "done");
            notifyResult(context, checkpointId, context.getString(R.string.background_recovery_completed));
            return true;
        }
        runPlan(context, rule, plan);
        return true;
    }

    private static void runPlan(Context context, BackgroundRuleStore.Rule rule, TaskPlan plan) {
        if (!plan.active() || plan.current() == null) return;
        if (!allowedNow(context, rule)) {
            failCurrentStep(context, rule, plan);
            notifyResult(context, rule.id(), context.getString(R.string.local_failure));
            return;
        }
        int reservedSteps = (int) plan.snapshot().stream()
                .filter(step -> step.state() == TaskPlan.State.PENDING
                        || step.state() == TaskPlan.State.RUNNING)
                .count();
        if (!BackgroundRuleStore.reserveDailySteps(context, reservedSteps)) {
            failCurrentStep(context, rule, plan);
            notifyResult(context, rule.id(), context.getString(R.string.background_budget_exceeded));
            return;
        }
        StringBuilder summary = new StringBuilder();
        boolean requested = false;
        while (plan.active() && plan.current() != null) {
            if (!allowedNow(context, rule)) {
                LocalCommand command = plan.current().command();
                plan.finish(false);
                TaskPlanCheckpointStore.save(context, rule.id(), plan, rule);
                record(context, command, Outcome.DENIED);
                AmbientEvents.send(context, "error");
                notifyResult(context, rule.id(), context.getString(R.string.local_failure));
                return;
            }

            LocalCommand command = plan.current().command();
            AmbientEvents.step(context, plan);
            LocalTools.Reply reply = LocalTools.execute(context, UUID.randomUUID(), command);
            requested |= reply.outcome() == Outcome.REQUESTED;
            boolean success = reply.outcome() == Outcome.DONE || reply.outcome() == Outcome.REQUESTED;
            plan.finish(success);
            TaskPlanCheckpointStore.save(context, rule.id(), plan, rule);
            record(context, command, reply.outcome());
            if (reply.text() != null && !reply.text().isBlank()) {
                if (summary.length() > 0) summary.append('\n');
                summary.append(reply.text());
            }
            if (!success) {
                AmbientEvents.send(context, "error");
                notifyResult(context, rule.id(), summary.length() == 0
                        ? context.getString(R.string.local_failure) : summary.toString());
                return;
            }
        }
        AmbientEvents.send(context, requested ? "idle" : "done");
        notifyResult(context, rule.id(), summary.length() == 0
                ? context.getString(R.string.local_failure) : summary.toString());
    }

    private static void failCurrentStep(Context context, BackgroundRuleStore.Rule rule, TaskPlan plan) {
        AmbientEvents.send(context, "error");
        LocalCommand command = plan.current().command();
        plan.finish(false);
        TaskPlanCheckpointStore.save(context, rule.id(), plan, rule);
        record(context, command, Outcome.DENIED);
    }

    private static void record(Context context, LocalCommand command, Outcome outcome) {
        TaskArchive.record(context, new TaskJournal.Event(UUID.randomUUID(), System.currentTimeMillis(),
                Action.valueOf(command.name()), outcome, Source.BUTTON));
    }

    private static boolean allowedNow(Context context, BackgroundRuleStore.Rule rule) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        int minute = now.get(java.util.Calendar.HOUR_OF_DAY) * 60
                + now.get(java.util.Calendar.MINUTE);
        BatteryManager battery = context.getSystemService(BatteryManager.class);
        int level = battery == null ? -1
                : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return BackgroundRuleStore.allowedAt(rule, minute, level);
    }

    private static void notifyRecovery(Context context, String id, TaskPlan plan) {
        AmbientEvents.send(context, "waiting");
        AlarmBook book = new AlarmBook(context);
        book.createChannel();
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification.Builder builder = new Notification.Builder(context, AlarmBook.CHANNEL)
                .setSmallIcon(R.drawable.ic_neron_alarm)
                .setContentTitle(context.getString(R.string.background_recovery_title))
                .setContentText(context.getString(R.string.background_recovery_message,
                        plan.current() == null ? id : plan.current().command().name()))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, requestCode(id),
                        new Intent(context, BackgroundRecoveryActivity.class).putExtra("id", id),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        builder.addAction(action(context, id, Resolution.RETRY, R.string.background_retry));
        builder.addAction(action(context, id, Resolution.COMPLETE, R.string.background_mark_done));
        builder.addAction(action(context, id, Resolution.CANCEL, R.string.background_cancel));
        manager.notify("background-unknown-" + id, 3, builder.build());
    }

    private static Notification.Action action(Context context, String id, Resolution resolution, int label) {
        Intent intent = new Intent(context, BackgroundRecoveryReceiver.class)
                .putExtra("id", id).putExtra("resolution", resolution.name());
        PendingIntent pending = PendingIntent.getBroadcast(context,
                requestCode(id) + resolution.ordinal() + 1, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Action.Builder(null, context.getString(label), pending).build();
    }

    private static void notifyResult(Context context, String id, String text) {
        AlarmBook book = new AlarmBook(context);
        book.createChannel();
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification notification = new Notification.Builder(context, AlarmBook.CHANNEL)
                .setSmallIcon(R.drawable.ic_neron_alarm)
                .setContentTitle(context.getString(R.string.alarm_channel))
                .setContentText(text)
                .setAutoCancel(true)
                .build();
        manager.notify("background-" + id, 2, notification);
    }

    private static int requestCode(String id) {
        return id.hashCode() & 0x7fffffff;
    }
}
