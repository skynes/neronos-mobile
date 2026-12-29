package net.skynes.neronos.voice;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.widget.Toast;

import com.f2p.neron.R;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

public final class VoiceLanguages implements AutoCloseable {
    private static final String BASE = "https://raw.githubusercontent.com/dkaraush/tinyasr/"
            + "39021c5372df3d311c9968583c60331e03ab097b/models/";
    private final Activity owner;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private volatile int generation;

    public VoiceLanguages(Activity owner, Runnable changed) {
        this.owner = owner;
        this.changed = changed;
    }

    public static String selected(Context context) {
        String saved = context.getSharedPreferences("offline_voice", 0).getString("language", "");
        if (TinyModel.languages().contains(saved)) return saved;
        String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
        return switch (language) {
            case "en", "uk" -> language;
            default -> "ru";
        };
    }

    public String label(String tag) {
        Locale locale = Locale.forLanguageTag(tag.split("[-_]")[0]);
        String name = locale.getDisplayLanguage(locale);
        return name + " · " + tag;
    }

    public void show() {
        List<String> tags = List.copyOf(TinyModel.languages());
        String[] labels = tags.stream().map(this::label).toArray(String[]::new);
        dialog = new AlertDialog.Builder(owner).setTitle(R.string.local_language)
                .setSingleChoiceItems(labels, tags.indexOf(selected(owner)), (picker, index) -> {
                    picker.dismiss();
                    String tag = tags.get(index);
                    TinyModel model = TinyModel.forLanguage(tag);
                    if (model.bundled()) select(tag);
                    else prepare(tag, false);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void select(String tag) {
        owner.getSharedPreferences("offline_voice", 0).edit().putString("language", tag).apply();
        changed.run();
    }

    private void prepare(String tag, boolean download) {
        int token = ++generation;
        TinyModel model = TinyModel.forLanguage(tag);
        dialog = new AlertDialog.Builder(owner).setTitle(label(tag))
                .setMessage(download ? R.string.voice_downloading : R.string.voice_verifying)
                .setNegativeButton(android.R.string.cancel, (window, which) -> cancel())
                .setOnCancelListener(window -> cancel()).show();
        worker.execute(() -> {
            try {
                if (download) download(model, token);
                else TinyFiles.ensure(owner, model, () -> token == generation);
                finish(token, () -> select(tag));
            } catch (CancellationException ignored) {
            } catch (IOException | RuntimeException failure) {
                finish(token, () -> {
                    if (download) Toast.makeText(owner, R.string.voice_download_failed, Toast.LENGTH_LONG).show();
                    else confirm(tag, model);
                });
            }
        });
    }

    private void finish(int token, Runnable action) {
        owner.runOnUiThread(() -> {
            if (token != generation || owner.isFinishing() || owner.isDestroyed()) return;
            dialog.dismiss();
            action.run();
        });
    }

    private void confirm(String tag, TinyModel model) {
        dialog = new AlertDialog.Builder(owner).setTitle(label(tag))
                .setMessage(owner.getString(R.string.voice_download, (model.compressed() + 999999) / 1000000))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (window, which) -> prepare(tag, true)).show();
    }

    private void download(TinyModel model, int token) throws IOException {
        if (token != generation) return;
        HttpsURLConnection connection = (HttpsURLConnection) new URL(BASE + model.file() + ".gz").openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > model.compressed()) {
                throw new IOException("Unexpected TinyASR response");
            }
            try (InputStream input = new FilterInputStream(connection.getInputStream()) {
                private int remaining = model.compressed();

                @Override public int read(byte[] buffer, int offset, int count) throws IOException {
                    if (token != generation) throw new CancellationException();
                    if (remaining == 0) return -1;
                    int read = super.read(buffer, offset, Math.min(count, remaining));
                    if (read > 0) remaining -= read;
                    return read;
                }
            }) {
                TinyFiles.install(input, TinyFiles.path(owner, model), model, () -> token == generation);
            }
        } finally {
            connection.disconnect();
        }
    }

    public void cancel() {
        generation++;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    @Override public void close() {
        cancel();
        worker.shutdownNow();
    }
}
