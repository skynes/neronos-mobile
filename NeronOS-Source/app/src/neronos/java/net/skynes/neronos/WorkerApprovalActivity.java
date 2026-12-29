package net.skynes.neronos;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.f2p.neron.R;
import com.f2p.neron.classes.device.OsWorkerService;

public final class WorkerApprovalActivity extends Activity {
    private String request;
    private boolean active;
    private boolean decided;

    private static LocalCommand command(String step) {
        return switch (step) {
            case "volume.step:up" -> LocalCommand.VOLUME_UP;
            case "volume.step:down" -> LocalCommand.VOLUME_DOWN;
            case "brightness.step:up" -> LocalCommand.BRIGHTNESS_UP;
            case "brightness.step:down" -> LocalCommand.BRIGHTNESS_DOWN;
            case "rotation.set:on" -> LocalCommand.ROTATION_ON;
            case "rotation.set:off" -> LocalCommand.ROTATION_OFF;
            case "screen_timeout.set:60000" -> LocalCommand.TIMEOUT_SHORT;
            default -> throw new IllegalArgumentException();
        };
    }

    public static int label(String step) {
        if (step.equals("screen_timeout.set:60000")) return R.string.os_worker_timeout;
        return TaskLabels.action(TaskJournal.Action.valueOf(command(step).name()));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        request = getIntent().getAction();
        String step = OsWorkerService.review(request);
        if (saved != null || step == null) { finish(); return; }
        setTitle(R.string.os_worker_title);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(20 * getResources().getDisplayMetrics().density);
        panel.setPadding(margin, margin, margin, margin);
        TextView message = new TextView(this);
        message.setText(getString(R.string.os_worker_question, getString(label(step))));
        panel.addView(message);
        Button allow = new Button(this, null, 0, R.style.NeronAlertPrimary);
        allow.setText(R.string.os_worker_allow);
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnClickListener(view -> {
            if (decided || !focused()) return;
            decided = true;
            allow.setEnabled(false);
            message.setText(R.string.os_busy);
            OsWorkerService.decide(this, request, this::focused, completion -> {
                if (completion == null) { if (active) message.setText(R.string.os_worker_expired); return; }
                LocalCommand action = command(step);
                if (action == LocalCommand.VOLUME_UP || action == LocalCommand.VOLUME_DOWN) {
                    var reply = SettingsOperations.volume(this, action == LocalCommand.VOLUME_UP);
                    message.setText(reply.text());
                    completion.finish(phase(reply.outcome()));
                } else {
                    SettingsOperations.open(this, action, this::focused, result -> {
                        if (active) message.setText(result.message());
                        if (result.outcome() == TaskJournal.Outcome.CHOOSER) {
                            verify(getApplicationContext(), action, result.expectedValue(), completion);
                        } else if (result.message() == R.string.control_brightness_unchanged) {
                            completion.finish("failed");
                        } else completion.finish(phase(result.outcome()));
                    }, true);
                }
            });
        });
        panel.addView(allow);
        Button cancel = new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(view -> finish());
        panel.addView(cancel);
        setContentView(panel);
        panel.postDelayed(new Runnable() {
            @Override public void run() {
                if (decided || !active) return;
                if (OsWorkerService.review(request) == null) {
                    allow.setEnabled(false);
                    message.setText(R.string.os_worker_expired);
                } else panel.postDelayed(this, 500);
            }
        }, 500);
    }

    private static String phase(TaskJournal.Outcome outcome) {
        return switch (outcome) {
            case DONE -> "done";
            case DENIED, REJECTED, CANCELLED -> "denied";
            case ERROR -> "failed";
            default -> "unknown";
        };
    }

    static boolean matches(Context app, LocalCommand action, Integer expected) {
        if (action == LocalCommand.TIMEOUT_SHORT) {
            return Settings.System.getInt(app.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, -1) == 60000;
        }
        var result = SettingsOperations.observe(app, action, expected);
        return result != null && result.outcome() == TaskJournal.Outcome.DONE;
    }

    private static void verify(Context app, LocalCommand action, Integer expected, OsWorkerService.Completion completion) {
        Handler main = new Handler(Looper.getMainLooper());
        long until = android.os.SystemClock.elapsedRealtime() + 45000;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (android.os.SystemClock.elapsedRealtime() >= until) completion.finish("unknown");
                    else if (matches(app, action, expected)) completion.finish("done");
                    else main.postDelayed(this, 500);
                } catch (SecurityException unavailable) {
                    completion.finish("unknown");
                }
            }
        }, 500);
    }

    private boolean focused() { return active && SettingsOperations.foreground(this); }

    @Override protected void onResume() {
        super.onResume();
        active = true;
    }

    @Override protected void onPause() {
        active = false;
        if (!decided) OsWorkerService.decline(this, request);
        finish();
        super.onPause();
    }
}
