package net.skynes.neronos;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** Owner-facing API for creating and controlling bounded background rules. */
public final class BackgroundRuleApi {
    public enum Trigger { ONCE, DAILY, WIFI_CONNECTED }
    public enum Command { BATTERY, TIME, DATE, STORAGE }
    public enum Result {
        CREATED, INVALID, REJECTED, NOT_FOUND, STOPPED, RESUMED, DELETED, REVOKED,
        BUDGET_SAVED, POLICY_SAVED
    }

    public record RuleSpec(String id, Trigger trigger, long atMillis, int hour, int minute,
                           List<Command> commands, int minBatteryPercent,
                           int quietStartMinute, int quietEndMinute) {
        public RuleSpec {
            commands = commands == null ? List.of() : List.copyOf(commands);
        }

        public static RuleSpec once(String id, long atMillis, List<Command> commands) {
            return new RuleSpec(id, Trigger.ONCE, atMillis, -1, -1, commands, -1, -1, -1);
        }

        public static RuleSpec daily(String id, int hour, int minute, List<Command> commands) {
            return new RuleSpec(id, Trigger.DAILY, 0, hour, minute, commands, -1, -1, -1);
        }

        public static RuleSpec wifi(String id, List<Command> commands) {
            return new RuleSpec(id, Trigger.WIFI_CONNECTED, 0, -1, -1, commands, -1, -1, -1);
        }

        public RuleSpec withConstraints(int minBatteryPercent, int quietStartMinute, int quietEndMinute) {
            return new RuleSpec(id, trigger, atMillis, hour, minute, commands,
                    minBatteryPercent, quietStartMinute, quietEndMinute);
        }
    }

    public record RuleInfo(String id, Trigger trigger, long atMillis, int hour, int minute,
                           List<Command> commands, int minBatteryPercent,
                           int quietStartMinute, int quietEndMinute, boolean enabled) {}

    private BackgroundRuleApi() {}

    public static Result create(Context context, RuleSpec spec) {
        if (context == null || spec == null || !valid(spec)) return Result.INVALID;
        List<LocalCommand> commands = new ArrayList<>();
        for (Command command : spec.commands()) commands.add(toLocal(command));
        BackgroundRuleStore.Rule rule;
        try {
            rule = switch (spec.trigger()) {
                case ONCE -> new BackgroundRuleStore.Rule(spec.id(), BackgroundRuleStore.Trigger.TIME,
                        spec.atMillis(), commands, spec.minBatteryPercent(),
                        spec.quietStartMinute(), spec.quietEndMinute());
                case DAILY -> new BackgroundRuleStore.Rule(spec.id(), BackgroundRuleStore.Trigger.DAILY_TIME,
                        nextDaily(spec.hour(), spec.minute()), commands, spec.minBatteryPercent(),
                        spec.quietStartMinute(), spec.quietEndMinute());
                case WIFI_CONNECTED -> new BackgroundRuleStore.Rule(spec.id(),
                        BackgroundRuleStore.Trigger.WIFI_CONNECTED, 0, commands,
                        spec.minBatteryPercent(), spec.quietStartMinute(), spec.quietEndMinute());
            };
        } catch (IllegalArgumentException invalid) {
            return Result.INVALID;
        }
        return BackgroundRuleStore.add(context, rule) ? Result.CREATED : Result.REJECTED;
    }

    public static List<RuleInfo> list(Context context) {
        if (context == null) return List.of();
        List<RuleInfo> result = new ArrayList<>();
        for (BackgroundRuleStore.Rule rule : BackgroundRuleStore.read(context)) {
            result.add(info(rule));
        }
        return List.copyOf(result);
    }

    public static Result stop(Context context, String id) {
        if (context == null || id == null) return Result.INVALID;
        return BackgroundRuleStore.stop(context, id) ? Result.STOPPED : Result.NOT_FOUND;
    }

    public static Result resume(Context context, String id) {
        if (context == null || id == null) return Result.INVALID;
        return BackgroundRuleStore.resume(context, id) ? Result.RESUMED : Result.NOT_FOUND;
    }

    public static Result delete(Context context, String id) {
        if (context == null || id == null) return Result.INVALID;
        return BackgroundRuleStore.remove(context, id) ? Result.DELETED : Result.NOT_FOUND;
    }

    public static Result revokeAll(Context context) {
        if (context == null) return Result.INVALID;
        com.f2p.neron.classes.device.AgentJobs.revoke(context);
        return BackgroundRuleStore.revokeAll(context) ? Result.REVOKED : Result.REJECTED;
    }

    public static boolean reserve(Context context) {
        return BackgroundRuleStore.reserveDailySteps(context, 1);
    }

    public static boolean defer(Context context) {
        return chargingOnly(context) && !BackgroundRuleStore.isExternallyPowered(context);
    }

    public static String readMetric(Context context, String action) {
        return readMetric(context, action, new McpJournal.Session());
    }

    public static String readMetric(Context context, String action, McpJournal.Session trace) {
        LocalCommand command = switch (action) {
            case "time" -> LocalCommand.TIME;
            case "date" -> LocalCommand.DATE;
            case "battery" -> LocalCommand.BATTERY;
            case "storage" -> LocalCommand.STORAGE;
            default -> throw new IllegalArgumentException();
        };
        return LocalTools.executeTool(context, java.util.UUID.randomUUID(), command, McpJournal.Source.SCHEDULED, trace).text();
    }

    public static int dailyStepLimit(Context context) {
        return BackgroundRuleStore.dailyStepLimit(context);
    }

    public static int dailyStepsUsed(Context context) {
        return BackgroundRuleStore.dailyStepsUsed(context);
    }

    public static Result setDailyStepLimit(Context context, int limit) {
        if (context == null || limit < 0 || limit > BackgroundRuleStore.MAX_DAILY_STEP_LIMIT) {
            return Result.INVALID;
        }
        return BackgroundRuleStore.setDailyStepLimit(context, limit)
                ? Result.BUDGET_SAVED : Result.REJECTED;
    }

    public static boolean chargingOnly(Context context) {
        return BackgroundRuleStore.chargingOnly(context);
    }

    public static Result setBackgroundPolicy(Context context, int limit, boolean chargingOnly) {
        if (context == null || limit < 0 || limit > BackgroundRuleStore.MAX_DAILY_STEP_LIMIT) {
            return Result.INVALID;
        }
        return BackgroundRuleStore.setBackgroundPolicy(context, limit, chargingOnly)
                ? Result.POLICY_SAVED : Result.REJECTED;
    }

    private static boolean valid(RuleSpec spec) {
        if (spec.id() == null || !spec.id().matches("[A-Za-z0-9_-]{1,64}")
                || spec.trigger() == null || spec.commands().isEmpty() || spec.commands().size() > 16
                || spec.commands().stream().anyMatch(command -> command == null)) return false;
        if (spec.minBatteryPercent() < -1 || spec.minBatteryPercent() > 100) return false;
        if (spec.quietStartMinute() < -1 || spec.quietStartMinute() > 1439
                || spec.quietEndMinute() < -1 || spec.quietEndMinute() > 1439
                || (spec.quietStartMinute() == -1) != (spec.quietEndMinute() == -1)) return false;
        return switch (spec.trigger()) {
            case ONCE -> spec.atMillis() > System.currentTimeMillis();
            case DAILY -> spec.hour() >= 0 && spec.hour() < 24 && spec.minute() >= 0 && spec.minute() < 60;
            case WIFI_CONNECTED -> true;
        };
    }

    private static RuleInfo info(BackgroundRuleStore.Rule rule) {
        List<Command> commands = new ArrayList<>();
        for (LocalCommand command : rule.commands()) commands.add(Command.valueOf(command.name()));
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.setTimeInMillis(rule.at());
        return new RuleInfo(rule.id(), switch (rule.trigger()) {
            case TIME -> Trigger.ONCE;
            case DAILY_TIME -> Trigger.DAILY;
            case NETWORK_CONNECTED -> Trigger.WIFI_CONNECTED;
            case WIFI_CONNECTED -> Trigger.WIFI_CONNECTED;
        }, rule.at(), calendar.get(java.util.Calendar.HOUR_OF_DAY),
                calendar.get(java.util.Calendar.MINUTE), List.copyOf(commands),
                rule.minBatteryPercent(), rule.quietStartMinute(), rule.quietEndMinute(), rule.enabled());
    }

    private static LocalCommand toLocal(Command command) {
        return LocalCommand.valueOf(command.name());
    }

    private static long nextDaily(int hour, int minute) {
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.set(java.util.Calendar.HOUR_OF_DAY, hour);
        calendar.set(java.util.Calendar.MINUTE, minute);
        calendar.set(java.util.Calendar.SECOND, 0);
        calendar.set(java.util.Calendar.MILLISECOND, 0);
        if (calendar.getTimeInMillis() <= System.currentTimeMillis()) calendar.add(java.util.Calendar.DATE, 1);
        return calendar.getTimeInMillis();
    }
}
