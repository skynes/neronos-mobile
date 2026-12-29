package net.skynes.neronos;

import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.f2p.neron.BuildConfig;
import com.f2p.neron.R;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static net.skynes.neronos.VoiceCheck.Phase;

/** The guided mode uses the same mic, recognizer, native tools and confirmations as a normal turn. */
final class VoiceCheckPanel {
    public static final class Session extends ViewModel {
        final VoiceCheck check = new VoiceCheck();
        String export;
    }

    private final AppCompatActivity host;
    private final Session session;
    private final ActivityResultLauncher<String> document;
    private final TextView title, prompt, help;
    private final ProgressBar progress;
    final VoiceCheck check;

    VoiceCheckPanel(AppCompatActivity host) {
        this.host = host;
        session = new ViewModelProvider(host).get(Session.class);
        check = session.check;
        title = host.findViewById(R.id.check_title);
        prompt = host.findViewById(R.id.check_prompt);
        help = host.findViewById(R.id.check_help);
        progress = host.findViewById(R.id.check_progress);
        progress.setMax(VoiceCheck.STEPS.size());
        document = host.registerForActivityResult(new ActivityResultContracts.CreateDocument("text/plain"), this::write);
        host.findViewById(R.id.check_export).setOnClickListener(v -> export());
    }

    void render(VoiceCheck.Conditions conditions, boolean busy, boolean hasClip) {
        Phase phase = check.phase();
        boolean setup = phase == Phase.SETUP;
        boolean summary = phase == Phase.SUMMARY;
        visible(R.id.local_normal, !check.open());
        visible(R.id.check_panel, check.open());
        visible(R.id.local_speak, !check.open() || phase == Phase.READY || phase == Phase.CAPTURE);
        visible(R.id.local_route, !summary);
        visible(R.id.local_meter, !summary);
        if (!check.open()) return;
        visible(R.id.check_prepare, setup);
        visible(R.id.check_camera, setup && !conditions.camera());
        visible(R.id.check_exit, (setup && !busy) || summary);
        visible(R.id.check_vote, phase == Phase.REVIEW);
        visible(R.id.check_export, summary);
        visible(R.id.check_progress, !setup);
        progress.setProgress(check.completed());
        if (setup) {
            title.setText(R.string.check_open);
            prompt.setText(R.string.check_preflight);
            help.setText(host.getString(R.string.check_requirements, mark(conditions.usb()),
                    mark(conditions.played()), mark(conditions.offline()), mark(conditions.camera()),
                    mark(conditions.voice())));
            enable(R.id.check_record, !busy && conditions.usb());
            enable(R.id.check_play, !busy && hasClip);
            enable(R.id.check_camera, !busy);
            enable(R.id.check_start, !busy && conditions.ready());
        } else if (summary) {
            title.setText(check.interruption() != null ? R.string.check_interrupted
                    : check.targetReached() ? R.string.check_success : R.string.check_below);
            prompt.setText(host.getString(R.string.check_score, check.correct(), VoiceCheck.STEPS.size()));
            StringBuilder details = new StringBuilder();
            for (VoiceCheck.Row row : check.results()) {
                details.append(row.number()).append("  ·  ")
                        .append(host.getString(reason(row.result())));
                if (row.decodeMs() >= 0) {
                    details.append("  ·  ").append(host.getString(R.string.check_ms, row.decodeMs()));
                }
                details.append('\n');
            }
            if (check.interruption() != null) {
                details.append(host.getString(reason(check.interruption()))).append('\n');
            }
            help.setText(details.append('\n').append(host.getString(R.string.check_notes)));
        } else {
            title.setText(host.getString(R.string.check_step, check.completed() + 1,
                    VoiceCheck.STEPS.size(), check.correct()));
            prompt.setText(host.getString(R.string.check_phrase, check.next().phrase()));
            help.setText(switch (phase) {
                case READY -> check.next().action() == LocalCommand.APPS
                        ? R.string.check_picker : R.string.check_next;
                case REVIEW -> R.string.check_review;
                case SPEECH -> R.string.check_speaking;
                default -> R.string.check_in_progress;
            });
        }
    }

    private static int reason(VoiceCheck.Result result) {
        return switch (result) {
            case VERIFIED -> R.string.check_confirmed;
            case NOT_VERIFIED -> R.string.check_unconfirmed;
            case MISMATCH -> R.string.check_mismatch_short;
            case CAPTURE_ERROR -> R.string.check_no_record;
            case TOOL_ERROR -> R.string.check_no_result;
            case NO_SPEECH -> R.string.check_no_speech;
            case EXPIRED -> R.string.local_expired;
            case DENIED -> R.string.local_denied;
            case STOPPED -> R.string.local_cancelled;
            case NETWORK_CHANGED -> R.string.check_network_changed;
            case USB_CHANGED -> R.string.local_disconnected;
            case BACKGROUND -> R.string.check_background;
        };
    }

    private static String mark(boolean ok) { return ok ? "✓" : "○"; }

    private void visible(int id, boolean show) {
        host.findViewById(id).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void enable(int id, boolean enabled) {
        View view = host.findViewById(id);
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.45f);
    }

    private void export() {
        if (session.export != null || check.phase() != Phase.SUMMARY) return;
        session.export = check.report(BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT);
        try {
            document.launch("NeronOS-D07.txt");
        } catch (ActivityNotFoundException | SecurityException e) {
            session.export = null;
            Toast.makeText(host, R.string.check_save_error, Toast.LENGTH_SHORT).show();
        }
    }

    private void write(Uri uri) {
        String report = session.export;
        session.export = null;
        if (uri == null || report == null) return;
        var context = host.getApplicationContext();
        new Thread(() -> {
            int message;
            try (OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException();
                output.write(report.getBytes(StandardCharsets.UTF_8));
                message = R.string.check_saved;
            } catch (IOException | RuntimeException e) {
                message = R.string.check_save_error;
            }
            int result = message;
            context.getMainExecutor().execute(() -> Toast.makeText(context, result, Toast.LENGTH_SHORT).show());
        }, "voice-check-report").start();
    }
}
