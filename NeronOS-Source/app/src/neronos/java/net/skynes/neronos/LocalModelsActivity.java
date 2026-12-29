package net.skynes.neronos;

import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.BuildConfig;
import com.f2p.neron.R;

import net.skynes.neronos.localai.LocalModelStore;
import net.skynes.neronos.localai.LocalModelCatalog;
import net.skynes.neronos.localai.LocalModelPreferences;
import net.skynes.neronos.localai.LocalModelSpec;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Model selection and explicit private download screen for the local AI runtime. */
public final class LocalModelsActivity extends AppCompatActivity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private LocalModelStore store;
    private List<LocalModelSpec> models;
    private Spinner spinner;
    private TextView details, status;
    private ProgressBar progress;
    private Button download, verify, delete, cancel;
    private boolean changing;
    private final AtomicBoolean cancelRequested = new AtomicBoolean();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_local_models);
        findViewById(R.id.local_models_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left + 22, bars.top + 22, bars.right + 22, bars.bottom + 22);
            return insets;
        });
        store = new LocalModelStore(this);
        android.widget.CheckBox fallback = findViewById(R.id.hands_cloud_free);
        fallback.setChecked(HandsAdvisor.enabled(this));
        fallback.setOnCheckedChangeListener((button, checked) -> HandsAdvisor.enable(this, checked));
        models = LocalModelCatalog.all();
        spinner = findViewById(R.id.local_models_spinner);
        details = findViewById(R.id.local_models_details);
        status = findViewById(R.id.local_models_status);
        progress = findViewById(R.id.local_models_progress);
        download = findViewById(R.id.local_models_download);
        verify = findViewById(R.id.local_models_verify);
        delete = findViewById(R.id.local_models_delete);
        cancel = findViewById(R.id.local_models_cancel);

        String[] labels = models.stream().map(LocalModelSpec::displayName).toArray(String[]::new);
        spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        int selected = models.indexOf(LocalModelPreferences.selected(this));
        spinner.setSelection(Math.max(0, selected), false);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (!changing) {
                    LocalModelPreferences.select(LocalModelsActivity.this, models.get(position));
                    refresh();
                }
            }
        });
        findViewById(R.id.local_models_back).setOnClickListener(v -> finish());
        download.setOnClickListener(v -> {
            if (store.isInstalled(selected())) verifySelected();
            else downloadSelected();
        });
        verify.setOnClickListener(v -> verifySelected());
        delete.setOnClickListener(v -> deleteSelected());
        cancel.setOnClickListener(v -> cancelDownload());
        findViewById(R.id.local_models_diagnostics).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, LocalAiDiagnosticsActivity.class)));
        findViewById(R.id.local_models_memory).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, LocalMemoryActivity.class)));
        refresh();
    }

    private LocalModelSpec selected() {
        int position = spinner.getSelectedItemPosition();
        return models.get(Math.max(0, Math.min(position, models.size() - 1)));
    }

    private void refresh() {
        if (spinner == null || models.isEmpty()) return;
        LocalModelSpec spec = selected();
        boolean installed = store.isInstalled(spec);
        details.setText(getString(R.string.local_models_details, spec.minRamGb(), spec.contextTokens(),
                formatBytes(spec.sizeBytes()), installed ? getString(R.string.local_models_installed)
                        : getString(R.string.local_models_not_installed)));
        spinner.setEnabled(!changing);
        delete.setEnabled(installed && !changing);
        verify.setEnabled(installed && !changing);
        download.setEnabled(!changing);
        cancel.setVisibility(changing ? View.VISIBLE : View.GONE);
        download.setText(installed ? R.string.local_models_verified : R.string.local_models_download);
        if (!BuildConfig.LOCAL_AI_RUNTIME) {
            status.setText(R.string.local_models_runtime_disabled);
        } else if (!installed) {
            status.setText(R.string.local_models_ready_to_download);
        } else {
            status.setText(R.string.local_models_ready);
        }
    }

    private void verifySelected() {
        if (changing) return;
        LocalModelSpec spec = selected();
        changing = true;
        cancelRequested.set(false);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        refresh();
        status.setText(R.string.local_models_verifying);
        io.execute(() -> {
            try {
                store.verifyInstalled(spec);
                runOnUiThread(() -> {
                    changing = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                    status.setText(R.string.local_models_verified_result);
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    changing = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                    status.setText(getString(R.string.local_models_failed, error.getMessage()));
                });
            }
        });
    }

    private void downloadSelected() {
        if (changing) return;
        LocalModelSpec spec = selected();
        changing = true;
        cancelRequested.set(false);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        refresh();
        status.setText(R.string.local_models_downloading);
        download.setEnabled(false);
        delete.setEnabled(false);
        io.execute(() -> {
            try {
                store.install(spec, new LocalModelStore.Progress() {
                    @Override public boolean isCancelled() { return cancelRequested.get() || Thread.currentThread().isInterrupted(); }
                    @Override public void onProgress(long downloaded, long total) {
                        runOnUiThread(() -> {
                            if (total > 0) {
                                progress.setIndeterminate(false);
                                progress.setProgress((int) Math.min(100, downloaded * 100 / total));
                            }
                            status.setText(getString(R.string.local_models_progress,
                                    formatBytes(downloaded), formatBytes(total)));
                        });
                    }
                });
                runOnUiThread(() -> {
                    changing = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                    status.setText(R.string.local_models_downloaded);
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    changing = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                    if (cancelRequested.get()) status.setText(R.string.local_models_cancelled);
                    else status.setText(getString(R.string.local_models_failed, error.getMessage()));
                });
            }
        });
    }

    private void cancelDownload() {
        if (!changing) return;
        cancelRequested.set(true);
        status.setText(R.string.local_models_cancelling);
    }

    private void deleteSelected() {
        if (changing) return;
        LocalModelSpec spec = selected();
        if (store.delete(spec)) {
            status.setText(R.string.local_models_deleted);
            refresh();
        } else {
            status.setText(R.string.local_models_delete_failed);
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L * 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
        return String.format(java.util.Locale.ROOT, "%.2f GiB", bytes / 1073741824.0);
    }

    @Override protected void onDestroy() {
        cancelRequested.set(true);
        io.shutdownNow();
        super.onDestroy();
    }
}

