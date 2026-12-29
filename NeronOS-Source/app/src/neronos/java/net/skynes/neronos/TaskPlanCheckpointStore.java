package net.skynes.neronos;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Collections;

/** Small durable checkpoint store for bounded plans; it never persists free-form arguments or text. */
final class TaskPlanCheckpointStore {
    private static final String PREFS = "task-plan-checkpoints-v1";
    private static final String PREFIX = "plan.";
    private static final int VERSION = 1;

    private TaskPlanCheckpointStore() {}

    static boolean save(Context context, String id, TaskPlan plan) {
        return save(context, id, plan, null);
    }

    static boolean save(Context context, String id, TaskPlan plan, BackgroundRuleStore.Rule rule) {
        if (context == null || !validId(id) || plan == null) return false;
        try {
            TaskPlan.Checkpoint checkpoint = plan.checkpoint();
            JSONObject value = new JSONObject();
            value.put("version", VERSION);
            value.put("cursor", checkpoint.cursor());
            JSONArray commands = new JSONArray();
            JSONArray states = new JSONArray();
            for (int i = 0; i < checkpoint.commands().size(); i++) {
                commands.put(checkpoint.commands().get(i).name());
                states.put(checkpoint.states().get(i).name());
            }
            value.put("commands", commands);
            value.put("states", states);
            if (rule != null) {
                value.put("trigger", rule.trigger().name());
                value.put("at", rule.at());
                value.put("min_battery", rule.minBatteryPercent());
                value.put("quiet_start", rule.quietStartMinute());
                value.put("quiet_end", rule.quietEndMinute());
            }
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(PREFIX + id, value.toString()).commit();
        } catch (Exception ignored) {
            return false;
        }
    }

    static TaskPlan load(Context context, String id) {
        if (context == null || !validId(id)) return null;
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREFIX + id, null);
        if (raw == null) return null;
        try {
            JSONObject value = new JSONObject(raw);
            if (value.optInt("version", -1) != VERSION) return null;
            JSONArray commands = value.getJSONArray("commands");
            JSONArray states = value.getJSONArray("states");
            if (commands.length() == 0 || commands.length() != states.length()
                    || commands.length() > 16) return null;
            List<LocalCommand> decodedCommands = new ArrayList<>();
            List<TaskPlan.State> decodedStates = new ArrayList<>();
            for (int i = 0; i < commands.length(); i++) {
                decodedCommands.add(LocalCommand.valueOf(commands.getString(i)));
                decodedStates.add(TaskPlan.State.valueOf(states.getString(i)));
            }
            return TaskPlan.restore(new TaskPlan.Checkpoint(decodedCommands, decodedStates,
                    value.getInt("cursor")));
        } catch (Exception ignored) {
            return null;
        }
    }

    static BackgroundRuleStore.Rule rule(Context context, String id, TaskPlan plan) {
        if (context == null || !validId(id) || plan == null) return null;
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREFIX + id, null);
        try {
            JSONObject value = raw == null ? new JSONObject() : new JSONObject(raw);
            BackgroundRuleStore.Trigger trigger = BackgroundRuleStore.Trigger.valueOf(
                    value.optString("trigger", BackgroundRuleStore.Trigger.NETWORK_CONNECTED.name()));
            long at = value.optLong("at", trigger == BackgroundRuleStore.Trigger.NETWORK_CONNECTED ? 0 : 0);
            int minBattery = value.optInt("min_battery", -1);
            int quietStart = value.optInt("quiet_start", -1);
            int quietEnd = value.optInt("quiet_end", -1);
            return new BackgroundRuleStore.Rule(id, trigger, at, plan.checkpoint().commands(),
                    minBattery, quietStart, quietEnd);
        } catch (Exception ignored) {
            return new BackgroundRuleStore.Rule(id, BackgroundRuleStore.Trigger.NETWORK_CONNECTED,
                    0, plan.checkpoint().commands());
        }
    }

    static List<String> activeIds(Context context) {
        if (context == null) return List.of();
        List<String> ids = new ArrayList<>();
        for (String key : context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().keySet()) {
            if (!key.startsWith(PREFIX)) continue;
            String id = key.substring(PREFIX.length());
            if (validId(id)) {
                TaskPlan plan = load(context, id);
                if (plan != null && plan.active()) ids.add(id);
            }
        }
        Collections.sort(ids);
        return List.copyOf(ids);
    }

    static boolean clear(Context context, String id) {
        if (context == null || !validId(id)) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(PREFIX + id).commit();
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_-]{1,64}");
    }
}
