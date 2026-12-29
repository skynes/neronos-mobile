package net.skynes.neronos;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.OsRegistrationJob;
import com.f2p.neron.classes.device.OsMediaDelivery;

public final class RuntimeActivity extends AppCompatActivity {
    private static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    private static final String SETUP = "pkg install -y proot-distro && "
            + "echo 'e8aec582d9747d2837a39db4c7b4a443b1e28562159b1ad600f6237f25b83900  /product/etc/neron/rootfs.tar.gz' | sha256sum -c - && "
            + "proot-distro install /product/etc/neron/rootfs.tar.gz --name neron && "
            + "proot-distro login neron -- /bin/sh -ec 'test $(dpkg --print-architecture) = arm64 && mkdir -p /root/workspace && apt --version'";
    private static final String LOGIN = "proot-distro login neron";
    private LinearLayout body;
    private boolean installing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!OsRegistrationJob.owner(this)) { finish(); return; }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundResource(R.drawable.neron_backdrop);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (body == null) return;
        body.removeAllViews();
        text(R.string.runtime_setup_title, 23);
        text(R.string.runtime_why, 15);
        button(getString(R.string.runtime_permissions), () -> settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS));
        text(R.string.runtime_packages, 15);
        for (RuntimeComponent component : RuntimeComponent.values()) {
            var state = component.state(getPackageManager());
            int label = switch (state) {
                case TRUSTED -> R.string.runtime_installed;
                case CONFLICT -> R.string.runtime_conflict;
                case MISSING -> R.string.runtime_install;
            };
            Button action = button(getString(label, component.title), () -> install(component));
            action.setEnabled(state == RuntimeComponent.State.MISSING && component.file().isFile());
        }
        if (RuntimeComponent.TERMUX.state(getPackageManager()) == RuntimeComponent.State.TRUSTED) {
            text(R.string.runtime_debian, 16);
            button(getString(R.string.runtime_setup), () -> preview(SETUP));
            button(getString(R.string.runtime_login), () -> preview(LOGIN));
            text(R.string.runtime_access, 14);
        }
        text(R.string.os_media_title, 16);
        var status = new TextView(this);
        status.setTextColor(android.graphics.Color.WHITE);
        body.addView(status);
        OsMediaDelivery.checkInbox(this);
        status.post(new Runnable() {
            @Override public void run() {
                if (!status.isAttachedToWindow() || isFinishing() || isDestroyed()) return;
                var state = OsMediaDelivery.state(RuntimeActivity.this);
                status.setText(switch (state) {
                    case INSTALLED -> R.string.os_media_staged;
                    case MISSING -> R.string.os_media_missing;
                    case REJECTED -> R.string.os_media_rejected;
                    case RECEIVING, VERIFYING -> R.string.os_media_verifying;
                });
                if (state == OsMediaDelivery.State.RECEIVING || state == OsMediaDelivery.State.VERIFYING) {
                    status.postDelayed(() -> {
                        if (!status.isAttachedToWindow()) return;
                        OsMediaDelivery.checkInbox(RuntimeActivity.this);
                        status.postDelayed(this, 250);
                    }, 750);
                }
            }
        });
        button(getString(android.R.string.ok), this::finish);
    }

    private void text(int resource, int size) {
        TextView label = new TextView(this);
        label.setText(resource);
        label.setTextSize(size);
        label.setTextColor(android.graphics.Color.WHITE);
        label.setPadding(0, 24, 0, 16);
        body.addView(label);
    }

    private Button button(String label, Runnable handler) {
        Button action = new Button(this);
        action.setText(label);
        action.setAllCaps(false);
        action.setFilterTouchesWhenObscured(true);
        action.setOnClickListener(view -> {
            try { handler.run(); }
            catch (RuntimeException unavailable) { failed(); }
        });
        body.addView(action);
        return action;
    }

    private void settings(String action) {
        startActivity(new Intent(action, Uri.fromParts("package", getPackageName(), null)));
    }

    private void install(RuntimeComponent component) {
        if (installing) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            settings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            return;
        }
        installing = true;
        Toast.makeText(this, R.string.runtime_verifying, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try { AppPackageOperations.installComponent(getApplicationContext(), component); }
            catch (Exception failure) { runOnUiThread(this::failed); }
            finally { runOnUiThread(() -> installing = false); }
        }, "verify-component").start();
    }

    private void preview(String command) {
        var dialog = new AlertDialog.Builder(this).setTitle("Debian 12 · ARM64").setMessage(command)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.runtime_copy, (unused, which) -> {
                    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Debian", command));
                    Intent terminal = getPackageManager().getLaunchIntentForPackage("com.termux");
                    if (terminal != null) startActivity(terminal);
                    else failed();
                });
        if (checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            dialog.setNeutralButton(R.string.runtime_run, (unused, which) -> runInTerminal(command));
        }
        dialog.show();
    }

    private void runInTerminal(String command) {
        if (RuntimeComponent.TERMUX.state(getPackageManager()) != RuntimeComponent.State.TRUSTED) return;
        try {
            Intent request = new Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", getPackageManager().getApplicationInfo("com.termux", 0).dataDir
                        + "/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", command})
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
            if (startService(request) == null) failed();
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { failed(); }
    }

    private void failed() {
        Toast.makeText(this, R.string.runtime_failed, Toast.LENGTH_LONG).show();
    }

}
