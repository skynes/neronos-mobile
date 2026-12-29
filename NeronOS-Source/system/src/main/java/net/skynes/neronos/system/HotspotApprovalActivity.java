package net.skynes.neronos.system;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.net.TetheringManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;
import net.skynes.neronos.bridge.BridgePolicy;

public final class HotspotApprovalActivity extends Activity {
    private boolean fresh() {
        return !getSystemService(KeyguardManager.class).isKeyguardLocked()
                && BridgePolicy.freshConfirmation(getIntent().getLongExtra("issued", -1), SystemClock.elapsedRealtime());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null || !fresh()) { finish(); return; }
        String operation = getIntent().getStringExtra("operation");
        if (operation == null) { finish(); return; }
        String title = switch (operation) {
            case "start" -> "Включить раздачу Wi-Fi?";
            case "stop" -> "Остановить раздачу Wi-Fi?";
            case "password" -> "Открыть смену пароля точки доступа?";
            default -> null;
        };
        if (title == null) { finish(); return; }
        getWindow().setHideOverlayWindows(true);
        var dialog = new AlertDialog.Builder(this).setTitle(title)
                .setMessage(switch (operation) {
                    case "start" -> "Используются текущие настройки точки доступа. Выход через VPN не гарантирован.";
                    case "stop" -> "Все клиенты точки доступа потеряют соединение.";
                    default -> "В настройках выберите «Пароль точки доступа». Введите новый пароль только там. Клиентам потребуется переподключение.";
                })
                .setOnCancelListener(source -> finish())
                .setNegativeButton(android.R.string.cancel, (source, which) -> finish())
                .setPositiveButton(android.R.string.ok, (source, which) -> {
                    if (!fresh()) {
                        Toast.makeText(this, "Время подтверждения истекло.", Toast.LENGTH_SHORT).show();
                        finish();
                        return;
                    }
                    if (operation.equals("password") || Build.VERSION.SDK_INT < 36) settings();
                    else toggle(operation.equals("start"));
                }).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    @android.annotation.TargetApi(36)
    private void toggle(boolean enabled) {
        var manager = getSystemService(TetheringManager.class);
        if (manager == null) { settings(); return; }
        var request = new TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build();
        try {
            if (enabled) {
                manager.startTethering(request, getMainExecutor(), new TetheringManager.StartTetheringCallback() {
                    @Override public void onTetheringStarted() { accepted(); }
                    @Override public void onTetheringFailed(int error) { fallback(); }
                });
            } else {
                manager.stopTethering(request, getMainExecutor(), new TetheringManager.StopTetheringCallback() {
                    @Override public void onStopTetheringSucceeded() { accepted(); }
                    @Override public void onStopTetheringFailed(int error) { fallback(); }
                });
            }
            getWindow().getDecorView().postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) accepted();
            }, 10000);
        } catch (SecurityException | IllegalStateException | IllegalArgumentException refused) { fallback(); }
    }

    private void accepted() {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, "Проверьте состояние раздачи командой «Проверь раздачу».", Toast.LENGTH_LONG).show();
        finish();
    }

    private void fallback() {
        if (isFinishing() || isDestroyed() || !fresh()) { finish(); return; }
        Toast.makeText(this, "Android не выполнил запрос. Проверьте переключатель в настройках.", Toast.LENGTH_LONG).show();
        settings();
    }

    private void settings() {
        try {
            startActivity(new Intent().setClassName("com.android.settings", "com.android.settings.Settings$WifiTetherSettingsActivity"));
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            try { startActivity(new Intent("android.settings.TETHER_SETTINGS").setPackage("com.android.settings")); }
            catch (android.content.ActivityNotFoundException | SecurityException missing) {
                Toast.makeText(this, "Настройки раздачи недоступны.", Toast.LENGTH_LONG).show();
            }
        }
        finish();
    }
}
