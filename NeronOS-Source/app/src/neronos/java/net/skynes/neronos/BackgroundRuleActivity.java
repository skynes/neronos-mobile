package net.skynes.neronos;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;

import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Owner-facing creation and management screen for bounded background rules. */
public final class BackgroundRuleActivity extends AppCompatActivity {
    private EditText id;
    private Spinner trigger;
    private EditText delay;
    private TimePicker dailyTime;
    private EditText minBattery;
    private EditText quietStart;
    private EditText quietEnd;
    private EditText dailyStepLimit;
    private CheckBox chargingOnly;
    private TextView dailyStepUsage;
    private TextView status;
    private LinearLayout rules;
    private final Map<BackgroundRuleApi.Command, CheckBox> commands =
            new EnumMap<>(BackgroundRuleApi.Command.class);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.background_rules_title);
        setContentView(buildView());
        trigger.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                                int position, long itemId) {
                delay.setVisibility(position == 0 ? View.VISIBLE : View.GONE);
                dailyTime.setVisibility(position == 1 ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        renderRules();
    }

    @Override protected void onResume() {
        super.onResume();
        if (rules != null) renderRules();
        renderDailyStepUsage();
    }

    private View buildView() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(20));
        scroll.addView(root);

        TextView title = text(R.string.background_rules_title, 24);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(52)));
        root.addView(text(R.string.background_rules_info, 14), params(0, 0, 12));

        id = field(R.string.background_rule_id_hint);
        root.addView(id, params(0, 52, 8));

        trigger = new Spinner(this);
        trigger.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{getString(R.string.background_trigger_once),
                        getString(R.string.background_trigger_daily),
                        getString(R.string.background_trigger_wifi)}));
        root.addView(trigger, params(0, 52, 8));

        delay = field(R.string.background_delay_hint);
        delay.setText("60");
        root.addView(delay, params(0, 52, 8));

        dailyTime = new TimePicker(this);
        dailyTime.setIs24HourView(true);
        dailyTime.setVisibility(View.GONE);
        root.addView(dailyTime, params(0, 96, 8));

        root.addView(text(R.string.background_commands, 16), params(0, 36, 4));
        for (BackgroundRuleApi.Command command : BackgroundRuleApi.Command.values()) {
            CheckBox check = new CheckBox(this);
            check.setText(commandLabel(command));
            commands.put(command, check);
            root.addView(check, params(0, 48, 0));
        }

        minBattery = field(R.string.background_min_battery_hint);
        root.addView(minBattery, params(0, 52, 8));
        quietStart = field(R.string.background_quiet_start_hint);
        root.addView(quietStart, params(0, 52, 4));
        quietEnd = field(R.string.background_quiet_end_hint);
        root.addView(quietEnd, params(0, 52, 8));

        dailyStepLimit = field(R.string.background_step_limit_hint);
        dailyStepLimit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        dailyStepLimit.setText(String.valueOf(BackgroundRuleApi.dailyStepLimit(this)));
        root.addView(dailyStepLimit, params(0, 52, 4));
        chargingOnly = new CheckBox(this);
        chargingOnly.setText(R.string.background_charging_only);
        chargingOnly.setChecked(BackgroundRuleApi.chargingOnly(this));
        root.addView(chargingOnly, params(0, 48, 4));
        root.addView(text(R.string.background_charging_info, 13), params(0, 0, 8));
        Button saveBudget = new Button(this);
        saveBudget.setText(R.string.background_step_limit_save);
        saveBudget.setOnClickListener(v -> saveBackgroundPolicy());
        root.addView(saveBudget, params(0, 48, 8));
        dailyStepUsage = text("", 13);
        root.addView(dailyStepUsage, params(0, 0, 10));
        renderDailyStepUsage();

        Button create = new Button(this);
        create.setText(R.string.background_create);
        create.setOnClickListener(v -> createRule());
        root.addView(create, params(0, 52, 8));

        status = text(R.string.background_ready, 14);
        root.addView(status, params(0, 0, 12));
        Button revoke = new Button(this);
        revoke.setText(R.string.background_revoke_all);
        revoke.setOnClickListener(v -> confirmRevokeAll());
        root.addView(revoke, params(0, 52, 12));
        root.addView(text(R.string.background_existing, 20), params(0, 44, 4));
        rules = new LinearLayout(this);
        rules.setOrientation(LinearLayout.VERTICAL);
        root.addView(rules, new LinearLayout.LayoutParams(-1, -2));
        return scroll;
    }

    private void createRule() {
        List<BackgroundRuleApi.Command> selected = new ArrayList<>();
        for (var entry : commands.entrySet()) if (entry.getValue().isChecked()) selected.add(entry.getKey());
        if (selected.isEmpty()) {
            status.setText(R.string.background_select_command);
            return;
        }
        String ruleId = id.getText().toString().trim();
        int selectedTrigger = trigger.getSelectedItemPosition();
        BackgroundRuleApi.RuleSpec spec;
        try {
            if (selectedTrigger == 0) {
                int minutes = Integer.parseInt(delay.getText().toString().trim());
                if (minutes < 1 || minutes > 7 * 24 * 60) throw new IllegalArgumentException();
                spec = BackgroundRuleApi.RuleSpec.once(ruleId,
                        System.currentTimeMillis() + minutes * 60_000L, selected);
            } else if (selectedTrigger == 1) {
                spec = BackgroundRuleApi.RuleSpec.daily(ruleId, dailyTime.getHour(),
                        dailyTime.getMinute(), selected);
            } else {
                spec = BackgroundRuleApi.RuleSpec.wifi(ruleId, selected);
            }
            spec = spec.withConstraints(parseBattery(), parseMinute(quietStart), parseMinute(quietEnd));
        } catch (RuntimeException invalid) {
            status.setText(R.string.background_invalid_form);
            return;
        }
        BackgroundRuleApi.Result result = BackgroundRuleApi.create(this, spec);
        status.setText(result == BackgroundRuleApi.Result.CREATED
                ? R.string.background_created : R.string.background_create_failed);
        if (result == BackgroundRuleApi.Result.CREATED) {
            id.setText("");
            for (CheckBox check : commands.values()) check.setChecked(false);
            renderRules();
        }
    }

    private void renderRules() {
        rules.removeAllViews();
        var scheduled = com.f2p.neron.classes.device.AgentJobs.local(this, "nos_schedule_list", new com.google.gson.JsonObject());
        if (scheduled.has("tasks")) for (var item : scheduled.getAsJsonArray("tasks")) {
            var task = item.getAsJsonObject();
            rules.addView(text(LocalSchedule.describe(task), 15), params(0, 0, 4));
            var actions = new LinearLayout(this);
            String state = task.get("state").getAsString();
            if (state.equals("scheduled") || state.equals("paused"))
                actions.addView(scheduleButton(task, state.equals("paused") ? "resume" : "pause"), new LinearLayout.LayoutParams(0, dp(48), 1));
            actions.addView(scheduleButton(task, "cancel"), new LinearLayout.LayoutParams(0, dp(48), 1));
            rules.addView(actions, params(0, 48, 12));
        }
        List<BackgroundRuleApi.RuleInfo> items = BackgroundRuleApi.list(this);
        if (items.isEmpty() && rules.getChildCount() == 0) {
            rules.addView(text(R.string.background_empty, 14), params(0, 0, 8));
            return;
        }
        DateFormat date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT,
                Locale.getDefault());
        for (BackgroundRuleApi.RuleInfo info : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(8), dp(12), dp(8));
            TextView summary = text(formatRule(info, date), 15);
            card.addView(summary, params(0, 0, 4));
            LinearLayout actions = new LinearLayout(this);
            Button toggle = new Button(this);
            toggle.setText(info.enabled() ? R.string.background_stop : R.string.background_resume);
            toggle.setOnClickListener(v -> {
                if (info.enabled()) BackgroundRuleApi.stop(this, info.id());
                else BackgroundRuleApi.resume(this, info.id());
                renderRules();
            });
            Button delete = new Button(this);
            delete.setText(R.string.background_delete);
            delete.setOnClickListener(v -> {
                BackgroundRuleApi.delete(this, info.id());
                renderRules();
            });
            actions.addView(toggle, new LinearLayout.LayoutParams(0, dp(48), 1));
            LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(0, dp(48), 1);
            deleteParams.setMarginStart(dp(8));
            actions.addView(delete, deleteParams);
            card.addView(actions, params(0, 52, 0));
            rules.addView(card, params(0, 0, 8));
        }
    }

    private void confirmRevokeAll() {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.background_revoke_title)
                .setMessage(R.string.background_revoke_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.background_revoke_confirm, (dialog, which) -> {
                    BackgroundRuleApi.Result result = BackgroundRuleApi.revokeAll(this);
                    status.setText(result == BackgroundRuleApi.Result.REVOKED
                            ? R.string.background_revoke_done : R.string.background_create_failed);
                    renderRules();
                })
                .show();
    }

    private Button scheduleButton(com.google.gson.JsonObject task, String operation) {
        Button button = new Button(this);
        button.setText(switch (operation) {
            case "pause" -> R.string.background_stop;
            case "resume" -> R.string.background_resume;
            default -> R.string.background_delete;
        });
        button.setOnClickListener(view -> {
            var args = new com.google.gson.JsonObject();
            args.addProperty("id", task.get("id").getAsString());
            args.addProperty("operation", operation);
            status.setText(new LocalSchedule("nos_schedule_manage", args).execute(this));
            renderRules();
        });
        return button;
    }

    private void saveBackgroundPolicy() {
        try {
            int limit = Integer.parseInt(dailyStepLimit.getText().toString().trim());
            BackgroundRuleApi.Result result = BackgroundRuleApi.setBackgroundPolicy(
                    this, limit, chargingOnly.isChecked());
            status.setText(result == BackgroundRuleApi.Result.POLICY_SAVED
                    ? R.string.background_policy_saved : R.string.background_invalid_form);
            renderDailyStepUsage();
        } catch (NumberFormatException invalid) {
            status.setText(R.string.background_invalid_form);
        }
    }

    private void renderDailyStepUsage() {
        if (dailyStepUsage != null) dailyStepUsage.setText(getString(R.string.background_step_limit_usage,
                BackgroundRuleApi.dailyStepsUsed(this), BackgroundRuleApi.dailyStepLimit(this)));
    }

    private String formatRule(BackgroundRuleApi.RuleInfo info, DateFormat date) {
        String when = switch (info.trigger()) {
            case ONCE -> date.format(new Date(info.atMillis()));
            case DAILY -> getString(R.string.background_daily_at, info.hour(), info.minute());
            case WIFI_CONNECTED -> getString(R.string.background_wifi_event);
        };
        StringBuilder commandText = new StringBuilder();
        for (var command : info.commands()) {
            if (commandText.length() > 0) commandText.append(", ");
            commandText.append(commandLabel(command));
        }
        return getString(info.enabled() ? R.string.background_rule_item : R.string.background_rule_item_stopped,
                info.id(), when, commandText.toString(), info.minBatteryPercent());
    }

    private int parseBattery() {
        String value = minBattery.getText().toString().trim();
        if (value.isEmpty()) return -1;
        int parsed = Integer.parseInt(value);
        if (parsed < 0 || parsed > 100) throw new IllegalArgumentException();
        return parsed;
    }

    private int parseMinute(EditText field) {
        String value = field.getText().toString().trim();
        if (value.isEmpty()) return -1;
        String[] pieces = value.split(":", -1);
        if (pieces.length != 2) throw new IllegalArgumentException();
        int hour = Integer.parseInt(pieces[0]);
        int minute = Integer.parseInt(pieces[1]);
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) throw new IllegalArgumentException();
        return hour * 60 + minute;
    }

    private String commandLabel(BackgroundRuleApi.Command command) {
        return getString(switch (command) {
            case BATTERY -> R.string.background_command_battery;
            case TIME -> R.string.background_command_time;
            case DATE -> R.string.background_command_date;
            case STORAGE -> R.string.background_command_storage;
        });
    }

    private EditText field(int hint) {
        EditText result = new EditText(this);
        result.setSingleLine(true);
        result.setHint(hint);
        return result;
    }

    private TextView text(int value, int size) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextSize(size);
        return result;
    }

    private TextView text(String value, int size) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextSize(size);
        return result;
    }

    private LinearLayout.LayoutParams params(int width, int height, int bottom) {
        LinearLayout.LayoutParams result = new LinearLayout.LayoutParams(width == 0 ? -1 : width,
                height == 0 ? -2 : dp(height));
        result.bottomMargin = dp(bottom);
        return result;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
