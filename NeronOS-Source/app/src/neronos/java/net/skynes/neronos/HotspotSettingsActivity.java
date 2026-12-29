package net.skynes.neronos;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;
import com.f2p.neron.classes.device.HandsService;
import net.skynes.neronos.bridge.BridgePolicy;

public final class HotspotSettingsActivity extends Activity {
    private boolean fresh() {
        return !getSystemService(KeyguardManager.class).isKeyguardLocked()
                && BridgePolicy.freshConfirmation(getIntent().getLongExtra("issued", -1), SystemClock.elapsedRealtime());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String name = getIntent().getStringExtra("name");
        String band = getIntent().getStringExtra("band");
        if (state != null || !fresh() || (name == null) == (band == null)
                || (name != null ? !HotspotTools.validName(name) : !java.util.Set.of("2.4", "5", "dual").contains(band))) {
            finish();
            return;
        }
        var dialog = new AlertDialog.Builder(this).setTitle(name != null ? "Изменить имя точки доступа?" : "Открыть выбор диапазона?")
                .setMessage(name != null ? "Новое имя: «" + name + "». Проверьте его и нажмите ОК в настройках. Устройства могут отключиться."
                        : bandMessage(band))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Открыть настройки", (source, which) -> {
                    if (fresh()) openSettings(this, name, band);
                }).setOnDismissListener(source -> finish()).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    static String bandMessage(String band) {
        return "Запрошено: " + (band.equals("dual") ? "2,4 и 5" : "только " + band.replace('.', ','))
                + " ГГц. Выберите режим в настройках, если он доступен. Устройства могут отключиться.";
    }

    static void openSettings(Activity owner, String name, String band) {
        try {
            owner.startActivity(new Intent().setClassName("com.android.settings", "com.android.settings.Settings$WifiTetherSettingsActivity"));
            HandsService.prepareHotspotSettings(owner.getApplicationContext(), name, band);
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(owner, "Настройки точки доступа недоступны.", Toast.LENGTH_LONG).show();
        }
    }
}
