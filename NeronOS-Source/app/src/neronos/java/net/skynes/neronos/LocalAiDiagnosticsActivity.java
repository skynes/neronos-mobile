package net.skynes.neronos;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.BuildConfig;
import com.f2p.neron.R;

import net.skynes.neronos.localai.LocalBenchmark;
import net.skynes.neronos.localai.LocalBenchmarkRun;
import net.skynes.neronos.localai.LocalModelStore;
import net.skynes.neronos.localai.LocalModelCatalog;
import net.skynes.neronos.localai.LocalModelPreferences;
import net.skynes.neronos.localai.LocalModelSpec;
import net.skynes.neronos.localai.LocalResourceGuard;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** On-device diagnostics; benchmark is explicit and never runs during ordinary chat. */
public final class LocalAiDiagnosticsActivity extends AppCompatActivity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private LocalModelStore store;
    private SharedPreferences results;
    private List<LocalModelSpec> models;
    private Spinner spinner;
    private TextView status, details, output, score, raw;
    private View card, compare;
    private ProgressBar progress;
    private Button run, cancel;
    private boolean running;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_local_ai_diagnostics);
        findViewById(R.id.local_ai_diagnostics_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left + 22, bars.top + 22, bars.right + 22, bars.bottom + 22);
            return insets;
        });
        store = new LocalModelStore(this);
        results = getSharedPreferences(LocalBenchmark.PROFILE, MODE_PRIVATE);
        models = LocalModelCatalog.all();
        spinner = findViewById(R.id.local_ai_diagnostics_spinner);
        status = findViewById(R.id.local_ai_diagnostics_status);
        details = findViewById(R.id.local_ai_diagnostics_details);
        output = findViewById(R.id.local_ai_diagnostics_output);
        card = findViewById(R.id.local_ai_card);
        score = findViewById(R.id.local_ai_score);
        raw = findViewById(R.id.local_ai_raw);
        compare = findViewById(R.id.local_ai_compare);
        compare.setOnClickListener(view -> compareReport());
        findViewById(R.id.local_ai_share).setOnClickListener(view -> shareReport());
        findViewById(R.id.local_ai_more).setOnClickListener(view ->
                raw.setVisibility(raw.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        progress = findViewById(R.id.local_ai_diagnostics_progress);
        run = findViewById(R.id.local_ai_diagnostics_run);
        cancel = findViewById(R.id.local_ai_diagnostics_cancel);
        spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                models.stream().map(LocalModelSpec::displayName).toArray(String[]::new)));
        int selected = models.indexOf(LocalModelPreferences.selected(this));
        spinner.setSelection(Math.max(0, selected), false);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (!running) refresh();
            }
        });
        findViewById(R.id.local_ai_diagnostics_back).setOnClickListener(v -> finish());
        run.setOnClickListener(v -> startBenchmark());
        cancel.setOnClickListener(v -> cancelBenchmark());
        refresh();
    }

    private LocalModelSpec selected() {
        int position = Math.max(0, Math.min(spinner.getSelectedItemPosition(), models.size() - 1));
        return models.get(position);
    }

    private void refresh() {
        if (spinner == null) return;
        LocalModelSpec spec = selected();
        boolean installed = store.isInstalled(spec);
        LocalResourceGuard.Check check = LocalResourceGuard.check(this, spec);
        details.setText(getString(R.string.local_ai_diagnostics_details,
                spec.displayName(), installed ? getString(R.string.local_models_installed)
                        : getString(R.string.local_models_not_installed),
                formatBytes(check.availableBytes()), formatBytes(check.requiredBytes())));
        boolean available = BuildConfig.LOCAL_AI_RUNTIME && installed && check.allowed();
        run.setEnabled(available);
        cancel.setVisibility(View.GONE);
        showLast(spec);
        if (!BuildConfig.LOCAL_AI_RUNTIME) status.setText(R.string.local_models_runtime_disabled);
        else if (!installed) status.setText(R.string.local_ai_diagnostics_not_installed);
        else if (!check.allowed()) status.setText(getString(R.string.local_ai_diagnostics_blocked, check.reason().name()));
        else status.setText(R.string.local_ai_diagnostics_ready);
    }

    private void startBenchmark() {
        if (running) return;
        refresh();
        if (!run.isEnabled()) return;
        LocalModelSpec spec = selected();
        stopped.set(false);
        running = true;
        spinner.setEnabled(false);
        run.setEnabled(false);
        card.setVisibility(View.GONE);
        cancel.setVisibility(View.VISIBLE);
        cancel.setEnabled(true);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        progress.setKeepScreenOn(true);
        status.setText(R.string.local_ai_diagnostics_loading);
        io.execute(() -> {
            try {
                var result = LocalBenchmarkRun.run(getApplicationContext(), spec, stopped::get,
                        step -> runOnUiThread(() -> showProgress(step)));
                runOnUiThread(() -> finishRun(spec, result, null));
            } catch (Exception error) {
                runOnUiThread(() -> finishRun(spec, null, error));
            }
        });
    }

    private void showProgress(int step) {
        if (stopped.get() || isDestroyed()) return;
        progress.setIndeterminate(false);
        progress.setMax(LocalBenchmarkRun.STEPS);
        progress.setProgress(step);
        if (step == 0) status.setText(R.string.bench_warmup);
        else if (step <= LocalBenchmark.RUNS) status.setText(getString(R.string.bench_speed, step, LocalBenchmark.RUNS));
        else status.setText(getString(R.string.bench_quality, step - LocalBenchmark.RUNS, LocalBenchmarkRun.QUALITY_COUNT));
    }

    private void finishRun(LocalModelSpec spec, LocalBenchmarkRun.Result result, Exception error) {
        if (isDestroyed() || isFinishing()) return;
        running = false;
        progress.setKeepScreenOn(false);
        progress.setVisibility(View.GONE);
        spinner.setEnabled(true);
        if (!stopped.get() && result != null) saveResult(spec, result);
        refresh();
        if (stopped.get()) status.setText(R.string.local_ai_diagnostics_cancelled);
        else if (error != null) status.setText(getString(R.string.local_ai_diagnostics_failed,
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
        else {
            status.setText(R.string.local_ai_diagnostics_done);
            card.post(() -> card.requestRectangleOnScreen(new android.graphics.Rect(0, 0, card.getWidth(), card.getHeight())));
        }
    }

    private void cancelBenchmark() {
        if (!running) return;
        stopped.set(true);
        cancel.setEnabled(false);
        status.setText(R.string.bench_stopping);
    }

    private void saveResult(LocalModelSpec spec, LocalBenchmarkRun.Result result) {
        LocalBenchmark speed = result.speed();
        var report = result.telemetry();
        boolean powered = report.before().charging();
        String division = LocalBenchmark.division(spec, powered);
        String key = spec.sha256Lower();
        SharedPreferences.Editor edit = results.edit();
        String ranking;
        if (result.eligible()) {
            long best = Math.max(results.getLong(division, 0), speed.score());
            edit.putLong(division, best);
            ranking = getString(R.string.bench_best, best);
        } else {
            int reason = result.powerChanged() || result.powerSaver() ? R.string.bench_power
                    : !speed.stable() ? R.string.bench_variation : R.string.bench_heat;
            ranking = getString(R.string.bench_unranked, getString(reason));
        }
        String summary = getString(R.string.bench_summary, Build.MODEL, getString(powered ? R.string.bench_ac : R.string.bench_bat),
                speed.promptRate(), speed.decodeRate(), speed.spreadPercent(), result.logic(), result.intents());
        String metrics = getString(R.string.bench_metrics, result.loadMs(), report.durationMs(),
                formatBytes(report.peakProcessPssKb() * 1024L), formatBytes(report.minAvailableRamBytes()),
                report.before().batteryPercent(), report.after().batteryPercent(), report.maxThermalStatus());
        String data = metrics + "\n" + speed.measurements().replace(',', '\n')
                + "\n\nNeron Bench · " + LocalBenchmark.PROFILE + " · llama.cpp Android ce045362"
                + "\n" + spec.displayName() + "\nSHA-256 " + key + "\nAndroid " + Build.VERSION.RELEASE
                + " · NeronClient " + BuildConfig.VERSION_NAME + "\n" + result.system();
        edit.putLong(key + ".score", speed.score()).putLong(key + ".date", System.currentTimeMillis())
                .putString(key + ".summary", ranking + "\n" + summary).putString(key + ".data", data)
                .putString(key + ".division", result.eligible() ? division : "")
                .putString(key + ".code", result.eligible() ? division + ":" + speed.measurements() : "").apply();
    }

    private void showLast(LocalModelSpec spec) {
        String key = spec.sha256Lower();
        boolean present = results.contains(key + ".score");
        card.setVisibility(present ? View.VISIBLE : View.GONE);
        if (!present) return;
        score.setText(getString(R.string.bench_score, results.getLong(key + ".score", 0)));
        String date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(new java.util.Date(results.getLong(key + ".date", 0)));
        output.setText(date + " · " + LocalBenchmark.PROFILE + "\n" + results.getString(key + ".summary", ""));
        raw.setText(results.getString(key + ".data", ""));
        raw.setVisibility(View.GONE);
        compare.setVisibility(results.getString(key + ".code", "").isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void shareReport() {
        String code = results.getString(selected().sha256Lower() + ".code", "");
        String text = "Neron Bench · " + selected().displayName() + "\n" + score.getText() + "\n" + output.getText()
                + "\n\n" + raw.getText() + "\n" + code;
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text), getString(R.string.bench_share)));
    }

    private void compareReport() {
        String key = selected().sha256Lower();
        String division = results.getString(key + ".division", "");
        EditText input = new EditText(this);
        input.setMaxLines(5);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4097)});
        new AlertDialog.Builder(this).setTitle(R.string.bench_compare).setMessage(R.string.bench_paste)
                .setView(input).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.bench_compare, (dialog, which) -> {
                    String message;
                    try {
                        long theirs = LocalBenchmark.parseChallenge(input.getText().toString(), division).score();
                        long ours = results.getLong(key + ".score", 0);
                        message = getString(R.string.bench_duel, ours, theirs, ours - theirs);
                    } catch (IllegalArgumentException invalid) {
                        message = getString(R.string.bench_mismatch);
                    }
                    new AlertDialog.Builder(this).setMessage(message).setPositiveButton(android.R.string.ok, null).show();
                }).show();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L * 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0);
    }

    @Override protected void onStop() {
        cancelBenchmark();
        super.onStop();
    }

    @Override protected void onDestroy() {
        stopped.set(true);
        io.shutdown();
        super.onDestroy();
    }
}
