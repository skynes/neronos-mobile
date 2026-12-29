package net.skynes.neronos.repair;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static net.skynes.neronos.repair.RepairController.Action;

public final class RepairActivity extends Activity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private RepairController controller;
    private TextView status;
    private Button button;
    private static final int ENTER = 101, EXIT = 102;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(28 * getResources().getDisplayMetrics().density);
        layout.setPadding(inset, inset * 3, inset, inset);
        TextView heading = new TextView(this);
        heading.setText(R.string.title);
        heading.setTextSize(28);
        layout.addView(heading);
        status = new TextView(this);
        status.setTextSize(17);
        status.setPadding(0, inset, 0, inset);
        status.setText(R.string.wait);
        layout.addView(status);
        button = new Button(this);
        button.setFilterTouchesWhenObscured(true);
        button.setVisibility(Button.GONE);
        layout.addView(button);
        setContentView(layout);
        runChecked(() -> {
            RepairPlatform platform = new RepairPlatform(this);
            controller = new RepairController(platform);
            if (!platform.labEnabled()) {
                runOnUiThread(() -> showAction(Action.BLOCKED));
                return;
            }
            if (platform.running() && !platform.guestActive()) platform.prepareGuest();
            Action action = controller.available();
            runOnUiThread(() -> showAction(action));
        });
    }

    private void showAction(Action action) {
        if (action == Action.BLOCKED) {
            status.setText(getResources().getBoolean(R.bool.lab_entry) ? R.string.blocked : R.string.lab);
            return;
        }
        boolean enter = action == Action.ENTER;
        status.setText(enter ? R.string.prepare : R.string.active);
        button.setText(enter ? R.string.enter : R.string.exit);
        button.setVisibility(Button.VISIBLE);
        button.setOnClickListener(view -> {
            button.setEnabled(false);
            runChecked(() -> {
                if (!controller.request(action)) throw new IllegalStateException();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !hasWindowFocus()) return;
                    Intent prompt = new Intent(enter ? KeyguardManager.ACTION_PREPARE_REPAIR_MODE_DEVICE_CREDENTIAL
                            : KeyguardManager.ACTION_CONFIRM_REPAIR_MODE_DEVICE_CREDENTIAL);
                    prompt.setClassName("com.android.settings", "com.android.settings.password.ConfirmDeviceCredentialActivity");
                    try {
                        startActivityForResult(prompt, enter ? ENTER : EXIT);
                    } catch (RuntimeException failure) {
                        status.setText(R.string.failed);
                    }
                });
            });
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ENTER && request != EXIT) return;
        status.setText(R.string.wait);
        runChecked(() -> {
            if (!controller.confirm(request == ENTER ? Action.ENTER : Action.EXIT,
                    result == RESULT_OK && data != null)) throw new IllegalStateException();
        });
    }

    private void runChecked(Runnable task) {
        WORK.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException failure) {
                runOnUiThread(() -> status.setText(R.string.failed));
            }
        });
    }
}
