package net.skynes.neronos;

import android.Manifest;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;
import com.f2p.neron.classes.capabilities.ApprovalStore;
import com.f2p.neron.classes.capabilities.PolicyEngine.Operation;
import com.f2p.neron.classes.capabilities.PolicyEngine.Scope;
import com.f2p.neron.classes.capabilities.PolicyEngine.Source;
import com.f2p.neron.classes.capabilities.PolicyEngine.Step;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.List;
import java.util.UUID;

/** Only the final tap here schedules an alarm. Navigation and permission grants never do. */
public final class AlarmActivity extends AppCompatActivity {
    private static final String MINUTE = "minute", DAY = "date";
    private static final String TASK = "task", SOURCE = "source", USED = "draftUsed";
    private final ApprovalStore approvals = new ApprovalStore(SystemClock::elapsedRealtime);
    private Scope scope;
    private LocalTurn draftTurn;
    private AlarmBook book;
    private LocalDate date;
    private LocalTime time;
    private ZonedDateTime preview;
    private Button clock, day, access, confirm;
    private TextView detail, status;
    private LinearLayout rows;
    private AlertDialog approval;
    private final Runnable expire = () -> {
        if (approval != null) {
            approval.dismiss();
            status.setText(R.string.local_expired);
        }
    };
    private final ActivityResultLauncher<String> permission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> render());

    static Intent draft(Context context, AlarmTime alarm, LocalTurn turn) {
        Intent intent = new Intent(context, AlarmActivity.class);
        intent.putExtra(TASK, turn.id()).putExtra(SOURCE, turn.source());
        if (alarm != null) {
            intent.putExtra(MINUTE, alarm.time().toSecondOfDay() / 60);
            intent.putExtra(DAY, alarm.dateAt(ZonedDateTime.now()).toEpochDay());
        }
        return intent;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_alarms);
        findViewById(R.id.alarm_root).setOnApplyWindowInsetsListener((v, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        book = new AlarmBook(this);
        book.createChannel();
        scope = LocalTurn.newScope(this);
        UUID task = getIntent().getSerializableExtra(TASK, UUID.class);
        Source source = getIntent().getSerializableExtra(SOURCE, Source.class);
        if (task != null && (state == null || !state.getBoolean(USED))
                && (source == Source.VOICE || source == Source.TEXT || source == Source.BUTTON)) {
            draftTurn = new LocalTurn(scope, source, task);
        }
        ZonedDateTime initial = ZonedDateTime.now().plusMinutes(5);
        int minute = state == null ? getIntent().getIntExtra(MINUTE, initial.toLocalTime().toSecondOfDay() / 60)
                : state.getInt(MINUTE);
        time = LocalTime.ofSecondOfDay(minute * 60L);
        date = LocalDate.ofEpochDay(state == null ? getIntent().getLongExtra(DAY, initial.toLocalDate().toEpochDay())
                : state.getLong(DAY));
        clock = findViewById(R.id.alarm_time);
        day = findViewById(R.id.alarm_day);
        access = findViewById(R.id.alarm_access);
        confirm = findViewById(R.id.alarm_add);
        status = findViewById(R.id.alarm_status);
        rows = findViewById(R.id.alarm_rows);
        detail = findViewById(R.id.alarm_preview);
        findViewById(R.id.alarm_back).setOnClickListener(v -> finish());
        clock.setOnClickListener(v -> new TimePickerDialog(this, (dialog, hour, minuteOfHour) -> {
            time = LocalTime.of(hour, minuteOfHour);
            status.setText("");
            render();
        }, time.getHour(), time.getMinute(), true).show());
        day.setOnClickListener(v -> {
            LocalDate today = LocalDate.now();
            date = date.equals(today) ? today.plusDays(1) : today;
            status.setText("");
            render();
        });
        access.setOnClickListener(v -> requestAccess());
        confirm.setOnClickListener(v -> ask(preview, false));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt(MINUTE, time.toSecondOfDay() / 60);
        out.putLong(DAY, date.toEpochDay());
        out.putBoolean(USED, draftTurn == null);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!book.restore()) status.setText(R.string.alarm_restore);
        else if (getString(R.string.alarm_restore).contentEquals(status.getText())) status.setText("");
        render();
    }

    @Override protected void onPause() {
        approvals.revoke();
        if (approval != null) approval.dismiss();
        super.onPause();
    }

    private void requestAccess() {
        try {
            switch (book.access()) {
                case EXACT -> startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getPackageName())));
                case NOTIFICATIONS -> {
                    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            && !getPreferences(MODE_PRIVATE).getBoolean("requested", false)) {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("requested", true).apply();
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS);
                    } else {
                        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                    }
                }
                case CHANNEL -> startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                        .putExtra(Settings.EXTRA_CHANNEL_ID, AlarmBook.CHANNEL));
                case READY -> render();
            }
        } catch (ActivityNotFoundException | SecurityException error) {
            status.setText(R.string.home_unavailable);
        }
    }

    private Step alarmStep(LocalTurn turn, UUID call, ZonedDateTime target, boolean remove) {
        return turn.step(2, call, remove ? Operation.REMOVE_ALARM : Operation.SET_ALARM,
                AlarmBook.CHANNEL, target.toString());
    }

    private boolean validTarget(ZonedDateTime target, boolean remove) {
        ZonedDateTime now = ZonedDateTime.now();
        // A stored instant remains unambiguous even during a clock overlap in a new zone.
        return remove ? target.getZone().equals(now.getZone()) && target.isAfter(now)
                : AlarmTime.stillValid(target, now) && target.equals(preview);
    }

    private void ask(ZonedDateTime target, boolean remove) {
        if (approval != null || !hasWindowFocus()) return;
        if (!validTarget(target, remove)) {
            status.setText(R.string.alarm_review);
            render();
            return;
        }
        LocalTurn turn = !remove && draftTurn != null ? draftTurn
                : new LocalTurn(scope, Source.BUTTON, UUID.randomUUID());
        UUID call = UUID.randomUUID();
        approval = new AlertDialog.Builder(this)
                .setTitle(remove ? R.string.alarm_remove_question : R.string.alarm_question)
                .setMessage(getString(remove ? R.string.alarm_remove_when : R.string.alarm_once, format(target)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(remove ? R.string.alarm_remove : R.string.alarm_confirm, (dialog, which) -> {
                    if (dialog != approval || !approval.isShowing() || isFinishing()) return;
                    if (!validTarget(target, remove)) {
                        status.setText(R.string.alarm_review);
                    } else if (!approvals.consume(alarmStep(turn, call, target, remove))) {
                        status.setText(R.string.local_expired);
                    } else if (remove) {
                        boolean removed = book.remove(target.toInstant().toEpochMilli());
                        TaskArchive.recordAlarm(this, turn, TaskJournal.Action.ALARM_CANCEL, removed);
                        status.setText(removed ? R.string.alarm_removed : R.string.alarm_failed);
                    } else {
                        draftTurn = null;
                        AlarmBook.Result result = book.add(target.toInstant().toEpochMilli());
                        TaskArchive.recordAlarm(this, turn, TaskJournal.Action.ALARM_SET, result == AlarmBook.Result.SAVED);
                        status.setText(switch (result) {
                            case SAVED -> R.string.alarm_saved;
                            case DUPLICATE -> R.string.alarm_duplicate;
                            case PAST -> R.string.alarm_past;
                            case FAILED -> R.string.alarm_failed;
                        });
                    }
                    render();
                }).show();
        approvals.present(List.of(alarmStep(turn, call, target, remove)));
        approval.setOnDismissListener(dialog -> {
            approvals.revoke();
            status.removeCallbacks(expire);
            approval = null;
        });
        status.postDelayed(expire, TaskJournal.APPROVAL_MS);
    }

    private String format(ZonedDateTime value) {
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(value)
                + "  ·  " + DateTimeFormatter.ofPattern("HH:mm").format(value)
                + "\n" + value.getZone().getId() + " (UTC" + value.getOffset() + ")";
    }

    private void render() {
        ZonedDateTime now = ZonedDateTime.now();
        preview = AlarmTime.resolve(date, time, now.getZone());
        clock.setText(DateTimeFormatter.ofPattern("HH:mm").format(time));
        day.setText(date.equals(now.toLocalDate()) ? R.string.alarm_today
                : date.equals(now.toLocalDate().plusDays(1)) ? R.string.alarm_tomorrow : R.string.alarm_review);
        boolean valid = AlarmTime.stillValid(preview, now);
        if (preview == null) detail.setText(R.string.alarm_dst);
        else if (!valid) detail.setText(R.string.alarm_past);
        else detail.setText(format(preview));
        AlarmBook.Access needed = book.access();
        access.setVisibility(needed == AlarmBook.Access.READY ? View.GONE : View.VISIBLE);
        access.setText(switch (needed) {
            case EXACT -> R.string.alarm_exact_access;
            case CHANNEL -> R.string.alarm_channel_access;
            case NOTIFICATIONS, READY -> R.string.alarm_allow;
        });
        confirm.setEnabled(valid && needed == AlarmBook.Access.READY);
        confirm.setAlpha(confirm.isEnabled() ? 1 : 0.45f);
        rows.removeAllViews();
        for (long millis : book.entries()) {
            if (millis <= System.currentTimeMillis()) continue;
            ZonedDateTime moment = java.time.Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
            View row = getLayoutInflater().inflate(R.layout.neron_alarm_row, rows, false);
            ((TextView) row.findViewById(R.id.alarm_when)).setText(format(moment));
            row.findViewById(R.id.alarm_remove).setOnClickListener(v -> ask(moment, true));
            rows.addView(row);
        }
        findViewById(R.id.alarm_empty).setVisibility(rows.getChildCount() == 0 ? View.VISIBLE : View.GONE);
    }
}
