package net.skynes.neronos;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.BatteryManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Bounded rules. Only explicitly safe, read-only commands may run unattended. */
final class BackgroundRuleStore {
    static final String FIRE = "net.skynes.neronos.BACKGROUND_RULE.";
    private static final String PREFS = "background-rules-v1";
    private static final String RULES = "rules";
    private static final String DAILY_STEP_LIMIT = "daily_step_limit";
    private static final String DAILY_STEP_DAY = "daily_step_day";
    private static final String DAILY_STEP_USED = "daily_step_used";
    private static final int LIMIT = 32;
    private static final String CHARGING_ONLY = "charging_only";
    static final String POLICY_CHANGED = "net.skynes.neronos.BACKGROUND_POLICY_CHANGED";
    private static final int MAX_COMMANDS = 16;
    static final int DEFAULT_DAILY_STEP_LIMIT = 40;
    static final int MAX_DAILY_STEP_LIMIT = 500;

    enum Trigger { TIME, DAILY_TIME, NETWORK_CONNECTED, WIFI_CONNECTED }

    static final class Rule {
        private final String id;
        private final Trigger trigger;
        private final long at;
        private final List<LocalCommand> commands;
        private final int minBatteryPercent;
        private final int quietStartMinute;
        private final int quietEndMinute;
        private final boolean enabled;

        Rule(String id, Trigger trigger, long at, LocalCommand command) {
            this(id, trigger, at, List.of(command), -1, -1, -1, true);
        }

        Rule(String id, Trigger trigger, long at, LocalCommand command,
             int minBatteryPercent, int quietStartMinute, int quietEndMinute) {
            this(id, trigger, at, List.of(command), minBatteryPercent,
                    quietStartMinute, quietEndMinute, true);
        }

        Rule(String id, Trigger trigger, long at, List<LocalCommand> commands) {
            this(id, trigger, at, commands, -1, -1, -1, true);
        }

        Rule(String id, Trigger trigger, long at, List<LocalCommand> commands,
             int minBatteryPercent, int quietStartMinute, int quietEndMinute) {
            this(id, trigger, at, commands, minBatteryPercent, quietStartMinute, quietEndMinute, true);
        }

        Rule(String id, Trigger trigger, long at, List<LocalCommand> commands,
             int minBatteryPercent, int quietStartMinute, int quietEndMinute, boolean enabled) {
            if (trigger == null) throw new IllegalArgumentException("trigger");
            if (commands == null || commands.isEmpty() || commands.size() > MAX_COMMANDS
                    || commands.stream().anyMatch(command -> command == null)) {
                throw new IllegalArgumentException("commands");
            }
            if (minBatteryPercent < -1 || minBatteryPercent > 100) {
                throw new IllegalArgumentException("battery");
            }
            if (quietStartMinute < -1 || quietStartMinute > 1439
                    || quietEndMinute < -1 || quietEndMinute > 1439
                    || (quietStartMinute == -1) != (quietEndMinute == -1)) {
                throw new IllegalArgumentException("quiet hours");
            }
            this.id = id;
            this.trigger = trigger;
            this.at = at;
            this.commands = List.copyOf(commands);
            this.minBatteryPercent = minBatteryPercent;
            this.quietStartMinute = quietStartMinute;
            this.quietEndMinute = quietEndMinute;
            this.enabled = enabled;
        }

        Rule(String id, long at, LocalCommand command) {
            this(id, Trigger.TIME, at, command);
        }

        static Rule daily(String id, int hour, int minute, LocalCommand command) {
            return new Rule(id, Trigger.DAILY_TIME,
                    nextDaily(hour, minute, System.currentTimeMillis()), command);
        }

        static Rule daily(String id, int hour, int minute, List<LocalCommand> commands) {
            return new Rule(id, Trigger.DAILY_TIME,
                    nextDaily(hour, minute, System.currentTimeMillis()), commands);
        }

        static Rule network(String id, LocalCommand command) {
            return new Rule(id, Trigger.NETWORK_CONNECTED, 0, command);
        }

        static Rule network(String id, List<LocalCommand> commands) {
            return new Rule(id, Trigger.NETWORK_CONNECTED, 0, commands);
        }

        static Rule wifi(String id, List<LocalCommand> commands) {
            return new Rule(id, Trigger.WIFI_CONNECTED, 0, commands);
        }

        String id() { return id; }
        Trigger trigger() { return trigger; }
        long at() { return at; }
        LocalCommand command() { return commands.get(0); }
        List<LocalCommand> commands() { return commands; }
        int minBatteryPercent() { return minBatteryPercent; }
        int quietStartMinute() { return quietStartMinute; }
        int quietEndMinute() { return quietEndMinute; }
        boolean enabled() { return enabled; }

        Rule withConstraints(int minBatteryPercent, int quietStartMinute, int quietEndMinute) {
            return new Rule(id, trigger, at, commands, minBatteryPercent,
                    quietStartMinute, quietEndMinute, enabled);
        }

        Rule withEnabled(boolean enabled) {
            return new Rule(id, trigger, at, commands, minBatteryPercent,
                    quietStartMinute, quietEndMinute, enabled);
        }
    }

    private BackgroundRuleStore() {}

    static synchronized boolean add(Context context, Rule rule) {
        if (rule == null || !valid(rule)) return false;
        if (isTimed(rule) && rule.at() <= System.currentTimeMillis()) return false;
        List<Rule> rules = read(context);
        if (rules.size() >= LIMIT || rules.stream().anyMatch(existing -> existing.id().equals(rule.id()))) return false;
        rules.add(rule);
        if (!write(context, rules)) return false;
        if (schedule(context, rule)) return true;
        rules.removeIf(existing -> existing.id().equals(rule.id()));
        write(context, rules);
        return false;
    }

    static synchronized Rule find(Context context, String id) {
        if (id == null) return null;
        return read(context).stream().filter(rule -> id.equals(rule.id())).findFirst().orElse(null);
    }

    static synchronized boolean stop(Context context, String id) {
        Rule found = find(context, id);
        if (found == null || !found.enabled()) return false;
        boolean replaced = replace(context, found, found.withEnabled(false));
        if (!replaced) return false;
        if (isTimed(found)) cancelTime(context, id);
        if (isNetworkTrigger(found.trigger()) && !hasNetworkRule(read(context))) cancelNetwork(context);
        return true;
    }

    static synchronized boolean resume(Context context, String id) {
        Rule found = find(context, id);
        if (found == null || found.enabled()) return false;
        Rule resumed = found.withEnabled(true);
        if (found.trigger() == Trigger.DAILY_TIME && found.at() <= System.currentTimeMillis()) {
            resumed = new Rule(found.id(), found.trigger(), nextDaily(found.at(), System.currentTimeMillis()),
                    found.commands(), found.minBatteryPercent(), found.quietStartMinute(),
                    found.quietEndMinute(), true);
        }
        if (!writeReplacement(context, found, resumed)) return false;
        if (schedule(context, resumed)) return true;
        replace(context, resumed, found);
        return false;
    }

    static synchronized boolean remove(Context context, String id) {
        List<Rule> rules = read(context);
        Rule removed = null;
        for (Rule rule : rules) {
            if (rule.id().equals(id)) {
                removed = rule;
                break;
            }
        }
        if (removed == null) return false;
        rules.remove(removed);
        if (removed.enabled() && isTimed(removed)) cancelTime(context, id);
        if (removed.enabled() && isNetworkTrigger(removed.trigger())
                && !hasNetworkRule(rules)) cancelNetwork(context);
        return write(context, rules);
    }

    static synchronized boolean revokeAll(Context context) {
        List<Rule> rules = read(context);
        if (!write(context, List.of())) return false;
        for (Rule rule : rules) {
            if (isTimed(rule)) cancelTime(context, rule.id());
        }
        cancelNetwork(context);
        return true;
    }

    static synchronized boolean setDailyStepLimit(Context context, int limit) {
        if (context == null || limit < 0 || limit > MAX_DAILY_STEP_LIMIT) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(DAILY_STEP_LIMIT, limit).commit();
    }

    static synchronized boolean setBackgroundPolicy(Context context, int dailyLimit,
                                                     boolean chargingOnly) {
        if (context == null || dailyLimit < 0 || dailyLimit > MAX_DAILY_STEP_LIMIT) return false;
        boolean saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(DAILY_STEP_LIMIT, dailyLimit)
                .putBoolean(CHARGING_ONLY, chargingOnly)
                .commit();
        if (!saved) return false;
        if (hasNetworkRule(read(context))) scheduleNetwork(context);
        else cancelNetwork(context);
        context.sendBroadcast(new Intent(context, BackgroundRuleReceiver.class)
                .setAction(POLICY_CHANGED));
        return true;
    }

    static boolean chargingOnly(Context context) {
        return context != null && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(CHARGING_ONLY, false);
    }

    static boolean shouldDeferForCharging(boolean chargingOnly, boolean externallyPowered) {
        return chargingOnly && !externallyPowered;
    }

    static boolean isExternallyPowered(Context context) {
        if (context == null) return false;
        Intent battery = context.registerReceiver(null,
                new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    static synchronized boolean shouldDeferForCharging(Context context, String id, long at) {
        if (!chargingOnly(context)) return false;
        Rule rule = find(context, id);
        return rule != null && rule.at() == at && isTimed(rule)
                && shouldDeferForCharging(true, isExternallyPowered(context));
    }

    static synchronized List<Rule> dueTimed(Context context, long now) {
        return read(context).stream()
                .filter(rule -> rule.enabled() && isTimed(rule) && rule.at() <= now)
                .toList();
    }

    static synchronized int dailyStepLimit(Context context) {
        if (context == null) return DEFAULT_DAILY_STEP_LIMIT;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(DAILY_STEP_LIMIT, DEFAULT_DAILY_STEP_LIMIT);
    }

    static synchronized int dailyStepsUsed(Context context) {
        if (context == null) return 0;
        android.content.SharedPreferences preferences =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String today = localDayKey(System.currentTimeMillis());
        if (!today.equals(preferences.getString(DAILY_STEP_DAY, ""))) return 0;
        return Math.max(0, preferences.getInt(DAILY_STEP_USED, 0));
    }

    static synchronized boolean reserveDailySteps(Context context, int steps) {
        if (context == null || steps < 1) return false;
        android.content.SharedPreferences preferences =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String today = localDayKey(System.currentTimeMillis());
        int used = today.equals(preferences.getString(DAILY_STEP_DAY, ""))
                ? Math.max(0, preferences.getInt(DAILY_STEP_USED, 0)) : 0;
        int limit = preferences.getInt(DAILY_STEP_LIMIT, DEFAULT_DAILY_STEP_LIMIT);
        if (!canReserveDailySteps(used, steps, limit)) return false;
        return preferences.edit().putString(DAILY_STEP_DAY, today)
                .putInt(DAILY_STEP_USED, used + steps).commit();
    }

    static boolean canReserveDailySteps(int used, int requested, int limit) {
        return used >= 0 && requested > 0 && limit >= 0 && used <= limit
                && requested <= limit - used;
    }

    private static String localDayKey(long timestamp) {
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.setTimeInMillis(timestamp);
        return calendar.get(java.util.Calendar.YEAR) + "-"
                + calendar.get(java.util.Calendar.DAY_OF_YEAR);
    }

    static synchronized List<Rule> read(Context context) {
        List<Rule> result = new ArrayList<>();
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RULES, "[]");
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                try {
                    Trigger trigger = Trigger.valueOf(item.optString("trigger", Trigger.TIME.name()));
                    long at = item.optLong("at", isNetworkTrigger(trigger) ? 0 : -1);
                    JSONArray encoded = item.optJSONArray("commands");
                    List<LocalCommand> commands = new ArrayList<>();
                    if (encoded == null) {
                        commands.add(LocalCommand.valueOf(item.getString("command")));
                    } else {
                        for (int j = 0; j < encoded.length(); j++) {
                            commands.add(LocalCommand.valueOf(encoded.getString(j)));
                        }
                    }
                    result.add(new Rule(item.getString("id"), trigger, at, commands,
                            item.optInt("min_battery", -1), item.optInt("quiet_start", -1),
                            item.optInt("quiet_end", -1), item.optBoolean("enabled", true)));
                } catch (RuntimeException ignored) {}
            }
        } catch (Exception ignored) {}
        return result;
    }

    static synchronized void restore(Context context) {
        long now = System.currentTimeMillis();
        List<Rule> keep = new ArrayList<>();
        boolean network = false;
        for (Rule rule : read(context)) {
            if (!rule.enabled()) {
                keep.add(rule);
            } else if (isNetworkTrigger(rule.trigger())) {
                keep.add(rule);
                network = true;
            } else if (isTimed(rule)) {
                Rule scheduled = rule;
                if (rule.trigger() == Trigger.DAILY_TIME && rule.at() <= now) {
                    if (shouldDeferForCharging(chargingOnly(context), isExternallyPowered(context))) {
                        keep.add(rule);
                        continue;
                    }
                    scheduled = new Rule(rule.id(), rule.trigger(), nextDaily(rule.at(), now), rule.commands(),
                            rule.minBatteryPercent(), rule.quietStartMinute(), rule.quietEndMinute(), true);
                } else if (rule.trigger() == Trigger.TIME && rule.at() <= now) {
                    if (shouldDeferForCharging(chargingOnly(context), isExternallyPowered(context))) {
                        keep.add(rule);
                        continue;
                    }
                    continue;
                }
                keep.add(scheduled);
                scheduleTime(context, scheduled);
            }
        }
        write(context, keep);
        if (network) scheduleNetwork(context);
        else cancelNetwork(context);
    }

    static synchronized Rule claim(Context context, String id, long at) {
        List<Rule> rules = read(context);
        Rule found = null;
        for (Rule rule : rules) {
            if (rule.enabled() && isTimed(rule) && rule.id().equals(id) && rule.at() == at) {
                found = rule;
                break;
            }
        }
        if (found == null) return null;
        if (shouldDeferForCharging(chargingOnly(context), isExternallyPowered(context))) return null;
        rules.remove(found);
        if (found.trigger() == Trigger.DAILY_TIME) {
            Rule next = new Rule(found.id(), found.trigger(),
                    nextDaily(found.at(), System.currentTimeMillis()), found.commands(),
                    found.minBatteryPercent(), found.quietStartMinute(), found.quietEndMinute(), true);
            rules.add(next);
            if (!write(context, rules)) return null;
            scheduleTime(context, next);
            return found;
        }
        if (!write(context, rules)) return null;
        cancelTime(context, id);
        return found;
    }

    /** Claims every currently pending enabled network rule before any command is executed. */
    static synchronized List<Rule> claimNetwork(Context context) {
        List<Rule> rules = read(context);
        List<Rule> claimed = new ArrayList<>();
        if (shouldDeferForCharging(chargingOnly(context), isExternallyPowered(context))) {
            return List.of();
        }
        for (Rule rule : rules) {
            if (!rule.enabled() || !isNetworkTrigger(rule.trigger())) continue;
            if (rule.trigger() == Trigger.NETWORK_CONNECTED || isWifiConnected(context)) claimed.add(rule);
        }
        if (claimed.isEmpty()) return List.of();
        rules.removeIf(rule -> claimed.stream().anyMatch(claimedRule -> claimedRule.id().equals(rule.id())));
        if (!write(context, rules)) return List.of();
        cancelNetwork(context);
        return List.copyOf(claimed);
    }

    static boolean allowedAt(Rule rule, int minuteOfDay, int batteryPercent) {
        if (rule.minBatteryPercent() >= 0
                && (batteryPercent < 0 || batteryPercent < rule.minBatteryPercent())) return false;
        return !inQuietHours(minuteOfDay, rule.quietStartMinute(), rule.quietEndMinute());
    }

    static boolean inQuietHours(int minuteOfDay, int start, int end) {
        if (start < 0 || end < 0) return false;
        if (start == end) return true;
        return start < end ? minuteOfDay >= start && minuteOfDay < end
                : minuteOfDay >= start || minuteOfDay < end;
    }

    static boolean isSafe(LocalCommand command) {
        return command == LocalCommand.BATTERY || command == LocalCommand.TIME
                || command == LocalCommand.DATE || command == LocalCommand.STORAGE;
    }

    private static boolean valid(Rule rule) {
        return rule.id() != null && rule.id().matches("[A-Za-z0-9_-]{1,64}")
                && !rule.commands().isEmpty() && rule.commands().size() <= MAX_COMMANDS
                && rule.commands().stream().allMatch(BackgroundRuleStore::isSafe)
                && (isNetworkTrigger(rule.trigger()) && rule.at() == 0
                || isTimed(rule) && rule.at() > 0);
    }

    private static boolean write(Context context, List<Rule> rules) {
        try {
            JSONArray array = new JSONArray();
            for (Rule rule : rules) {
                JSONObject item = new JSONObject();
                item.put("id", rule.id());
                item.put("trigger", rule.trigger().name());
                item.put("at", rule.at());
                item.put("command", rule.command().name());
                JSONArray commands = new JSONArray();
                for (LocalCommand command : rule.commands()) commands.put(command.name());
                item.put("commands", commands);
                item.put("min_battery", rule.minBatteryPercent());
                item.put("quiet_start", rule.quietStartMinute());
                item.put("quiet_end", rule.quietEndMinute());
                item.put("enabled", rule.enabled());
                array.put(item);
            }
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(RULES, array.toString()).commit();
        } catch (Exception ignored) { return false; }
    }

    private static boolean replace(Context context, Rule oldRule, Rule replacement) {
        List<Rule> rules = read(context);
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).id().equals(oldRule.id())) {
                rules.set(i, replacement);
                return write(context, rules);
            }
        }
        return false;
    }

    private static boolean writeReplacement(Context context, Rule oldRule, Rule replacement) {
        return replace(context, oldRule, replacement);
    }

    private static boolean schedule(Context context, Rule rule) {
        return isNetworkTrigger(rule.trigger())
                ? scheduleNetwork(context) : scheduleTime(context, rule);
    }

    private static boolean scheduleTime(Context context, Rule rule) {
        return scheduleTime(context, rule, rule.at());
    }

    private static boolean scheduleTime(Context context, Rule rule, long fireAt) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms == null) return false;
        try {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending(context, rule));
            return true;
        } catch (RuntimeException denied) { return false; }
    }

    private static boolean scheduleNetwork(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return false;
        JobInfo info = new JobInfo.Builder(BackgroundNetworkJobService.JOB_ID,
                new ComponentName(context, BackgroundNetworkJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setRequiresCharging(chargingOnly(context))
                .setPersisted(true)
                .build();
        try {
            return jobs.schedule(info) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException denied) { return false; }
    }

    private static void cancelTime(Context context, String id) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms != null) alarms.cancel(pending(context,
                new Rule(id, Trigger.TIME, 0, LocalCommand.BATTERY)));
    }

    private static void cancelNetwork(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs != null) jobs.cancel(BackgroundNetworkJobService.JOB_ID);
    }

    private static boolean isTimed(Rule rule) {
        return rule.trigger() == Trigger.TIME || rule.trigger() == Trigger.DAILY_TIME;
    }

    private static long nextDaily(int hour, int minute, long now) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return -1;
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.setTimeInMillis(now);
        calendar.set(java.util.Calendar.HOUR_OF_DAY, hour);
        calendar.set(java.util.Calendar.MINUTE, minute);
        calendar.set(java.util.Calendar.SECOND, 0);
        calendar.set(java.util.Calendar.MILLISECOND, 0);
        if (calendar.getTimeInMillis() <= now) calendar.add(java.util.Calendar.DATE, 1);
        return calendar.getTimeInMillis();
    }

    private static long nextDaily(long previous, long now) {
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.setTimeInMillis(previous);
        return nextDaily(calendar.get(java.util.Calendar.HOUR_OF_DAY),
                calendar.get(java.util.Calendar.MINUTE), now);
    }

    static boolean hasPendingNetwork(Context context) {
        return read(context).stream().anyMatch(rule -> rule.enabled() && isNetworkTrigger(rule.trigger()));
    }

    private static boolean hasNetworkRule(List<Rule> rules) {
        return rules.stream().anyMatch(rule -> rule.enabled() && isNetworkTrigger(rule.trigger()));
    }

    private static boolean isNetworkTrigger(Trigger trigger) {
        return trigger == Trigger.NETWORK_CONNECTED || trigger == Trigger.WIFI_CONNECTED;
    }

    static boolean isWifiConnected(Context context) {
        android.net.ConnectivityManager connectivity =
                context.getSystemService(android.net.ConnectivityManager.class);
        if (connectivity == null) return false;
        android.net.Network network = connectivity.getActiveNetwork();
        android.net.NetworkCapabilities capabilities = network == null
                ? null : connectivity.getNetworkCapabilities(network);
        return capabilities != null
                && capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI);
    }

    private static PendingIntent pending(Context context, Rule rule) {
        Intent intent = new Intent(context, BackgroundRuleReceiver.class).setAction(FIRE + rule.id())
                .setData(Uri.parse("neron://background/" + rule.id()))
                .putExtra("id", rule.id()).putExtra("at", rule.at());
        return PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
