package net.skynes.neronos;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;

public final class RepairActivity extends Activity {
    private boolean unlocked() {
        return !getSystemService(KeyguardManager.class).isKeyguardLocked()
                && net.skynes.neronos.bridge.BridgePolicy.freshConfirmation(
                        getIntent().getLongExtra("issued", -1), SystemClock.elapsedRealtime());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!unlocked()) { finish(); return; }
        try {
            var approved = PhoneHealth.stale(getCacheDir(), System.currentTimeMillis());
            if (approved.isEmpty()) { notifyOwner("Старых временных APK нет."); return; }
            long bytes = approved.stream().mapToLong(PhoneHealth.Temporary::size).sum();
            var dialog = new AlertDialog.Builder(this).setTitle("Очистить кеш установщика Нерона?")
                    .setMessage("Только временные копии APK старше суток: " + approved.size() + " шт., " + bytes + " байт. Установленные приложения не изменятся.")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (source, which) -> {
                        if (!unlocked()) { notifyOwner("Время подтверждения истекло."); return; }
                        try {
                            int removed = PhoneHealth.clean(getCacheDir(), approved, System.currentTimeMillis());
                            int left = PhoneHealth.stale(getCacheDir(), System.currentTimeMillis()).size();
                            notifyOwner("Удалено: " + removed + ". Осталось старых копий: " + left);
                        } catch (RuntimeException failure) { notifyOwner("Не удалось проверить результат очистки."); }
                    }).setOnDismissListener(source -> finish()).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        } catch (RuntimeException failure) { notifyOwner("Кеш недоступен."); }
    }

    private void notifyOwner(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        finish();
    }
}
