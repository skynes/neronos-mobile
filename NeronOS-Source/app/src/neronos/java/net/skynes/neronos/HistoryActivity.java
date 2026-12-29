package net.skynes.neronos;

import android.os.Bundle;
import android.Manifest;
import android.content.pm.PackageManager;
import android.view.WindowInsets;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

public final class HistoryActivity extends AppCompatActivity {
    private static final int DAILY_SUMMARY_PERMISSION_REQUEST = 2401;
    private TextView items;
    private CheckBox historyEnabled;
    private CheckBox dailySummary;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_history);
        findViewById(R.id.history_root).setOnApplyWindowInsetsListener((v, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        items = findViewById(R.id.history_items);
        historyEnabled = findViewById(R.id.history_enabled);
        dailySummary = findViewById(R.id.history_daily_summary);
        DailySummaryScheduler.restore(this);
        historyEnabled.setChecked(TaskArchive.enabled(this));
        dailySummary.setChecked(DailySummaryScheduler.enabled(this) && TaskArchive.enabled(this));
        historyEnabled.setOnCheckedChangeListener((button, checked) -> {
            TaskArchive.enable(this, checked);
            if (!checked && dailySummary.isChecked()) dailySummary.setChecked(false);
        });
        dailySummary.setOnCheckedChangeListener((button, checked) -> onDailySummaryChanged(checked));
        findViewById(R.id.history_back).setOnClickListener(v -> finish());
        findViewById(R.id.history_sessions).setOnClickListener(new AgentSessions(this));
        findViewById(R.id.history_clear).setOnClickListener(v ->
                new AlertDialog.Builder(this).setTitle(R.string.history_confirm)
                        .setMessage(R.string.history_effect)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.history_clear, (d, i) -> TaskArchive.clear(this, () -> {
                            if (isDestroyed()) return;
                            setResult(RESULT_OK);
                            render(List.of());
                        })).show());
        TaskArchive.load(this, this::render);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != DAILY_SUMMARY_PERMISSION_REQUEST) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            setDailySummaryChecked(true);
            onDailySummaryChanged(true);
        }
    }

    private void setDailySummaryChecked(boolean checked) {
        if (dailySummary.isChecked() == checked) return;
        dailySummary.setOnCheckedChangeListener(null);
        dailySummary.setChecked(checked);
        dailySummary.setOnCheckedChangeListener((button, enabled) -> onDailySummaryChanged(enabled));
    }

    private void onDailySummaryChanged(boolean checked) {
        if (checked && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            setDailySummaryChecked(false);
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    DAILY_SUMMARY_PERMISSION_REQUEST);
            return;
        }
        if (checked && !historyEnabled.isChecked()) historyEnabled.setChecked(true);
        if (!DailySummaryScheduler.setEnabled(this, checked)) setDailySummaryChecked(false);
    }

    private void render(List<TaskJournal.Event> events) {
        if (isDestroyed()) return;
        DateFormat time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
        StringBuilder lines = new StringBuilder();
        for (var event : events) {
            if (lines.length() > 0) lines.append("\n\n");
            lines.append(time.format(new Date(event.time()))).append("  ·  ")
                    .append(getString(switch (event.source()) {
                        case VOICE -> R.string.local_voice;
                        case BUTTON -> R.string.history_manual;
                        case TEXT -> R.string.history_text;
                        case TRUSTED_WEB -> R.string.history_web;
                        case SERVER -> R.string.history_server;
                    })).append('\n')
                    .append(getString(TaskLabels.action(event.action()))).append("  ·  ")
                    .append(getString(TaskLabels.outcome(event.result())));
        }
        if (lines.length() == 0) items.setText(R.string.history_empty);
        else items.setText(lines);
    }
}
