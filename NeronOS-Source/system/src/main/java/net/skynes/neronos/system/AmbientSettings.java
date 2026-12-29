package net.skynes.neronos.system;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import net.skynes.neronos.bridge.NeronAmbient;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Map;

final class AmbientSettings {
    private static final Map<String, String> SWITCHES = Map.of(
            "enabled", "doze_always_on", "double_line", "lockscreen_use_double_line_clock",
            "pickup", "doze_pulse_on_pick_up", "tap", "doze_tap_gesture",
            "double_tap", "doze_pulse_on_double_tap", "pulse", "doze_enabled",
            "notifications", "lock_screen_show_notifications");

    private AmbientSettings() {}

    private static boolean resource(Context context, String key) {
        int id = context.getResources().getIdentifier(key, "bool", "android");
        return id != 0 && context.getResources().getBoolean(id);
    }

    static boolean valid(String change) {
        if (change == null || change.length() > 300) return false;
        String[] parts = change.split("=", 2);
        if (parts.length != 2) return false;
        if (SWITCHES.containsKey(parts[0])) return parts[1].matches("on|off");
        if (parts[0].matches("bottom_start|bottom_end")) return parts[1].matches("camera|flashlight|none");
        return NeronAmbient.validChange(parts[0], parts[1]);
    }

    private static String current(Context context) {
        return Settings.Secure.getString(context.getContentResolver(), NeronAmbient.CONFIG);
    }

    static String read(Context context) {
        try {
            JSONObject result = new JSONObject();
            result.put("available", resource(context, "config_dozeAlwaysOnDisplayAvailable"));
            result.put("customize_ui", context.checkSelfPermission("android.permission.CUSTOMIZE_SYSTEM_UI")
                    == PackageManager.PERMISSION_GRANTED);
            for (var entry : SWITCHES.entrySet()) {
                int value = Settings.Secure.getInt(context.getContentResolver(), entry.getValue(), -1);
                if (value < 0 && entry.getKey().equals("enabled")) {
                    value = resource(context, "config_dozeAlwaysOnEnabled") ? 1 : 0;
                }
                result.put(entry.getKey(), value < 0 ? JSONObject.NULL : value == 1);
            }
            String[] config = NeronAmbient.config(current(context));
            for (int index = 0; index < config.length; index++) result.put(NeronAmbient.FIELDS.get(index), config[index]);
            return result.toString();
        } catch (JSONException invalid) {
            return null;
        }
    }

    static String notice(Context context, String change) {
        if (change.equals("enabled=on")) return context.getString(R.string.ambient_enable);
        if (change.equals("enabled=off")) return context.getString(R.string.ambient_disable);
        String field = change.split("=", 2)[0];
        return NeronAmbient.isLayout(field) ? context.getString(R.string.ambient_preview, field)
                : context.getString(R.string.ambient_notice, change);
    }

    static void preview(Context context, LinearLayout body, String change) {
        String[] parts = change.split("=", 2);
        if (!NeronAmbient.isLayout(parts[0])) return;
        boolean charging = parts[0].equals("charging");
        boolean conditional = parts[1].contains(":active:") || parts[1].contains(":idle:") || parts[1].contains("progress:");
        for (String state : conditional ? new String[]{"idle", "working:2:5"} : new String[]{"idle"}) {
            View sample = new View(context) {
                @Override protected void onDraw(Canvas canvas) {
                    canvas.drawColor(android.graphics.Color.BLACK);
                    NeronAmbient.draw(canvas, getWidth(), getHeight(), getResources().getDisplayMetrics().density * .6f,
                            parts[1], state, 76, charging, true);
                }
            };
            body.addView(sample, LinearLayout.LayoutParams.MATCH_PARENT,
                    Math.round(context.getResources().getDisplayMetrics().density * (conditional ? 160 : 230)));
        }
    }

    private static boolean shortcut(Context context, String slot, String item) {
        if (context.checkSelfPermission("android.permission.CUSTOMIZE_SYSTEM_UI") != PackageManager.PERMISSION_GRANTED) return false;
        var resolver = context.getContentResolver();
        var uri = android.net.Uri.parse("content://com.android.systemui.customization/lockscreen_quickaffordance/selections");
        try {
            if (item.equals("none")) resolver.delete(uri, null, new String[]{slot});
            else {
                android.content.ContentValues selection = new android.content.ContentValues();
                selection.put("slot_id", slot);
                selection.put("affordance_id", item);
                if (resolver.insert(uri, selection) == null) return false;
            }
            try (var cursor = resolver.query(uri, null, null, null, null)) {
                if (cursor == null) return false;
                int slotIndex = cursor.getColumnIndexOrThrow("slot_id");
                int itemIndex = cursor.getColumnIndexOrThrow("affordance_id");
                while (cursor.moveToNext()) {
                    if (slot.equals(cursor.getString(slotIndex))) return item.equals(cursor.getString(itemIndex));
                }
                return item.equals("none");
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static synchronized boolean apply(Context context, String change) {
        if (!valid(change) || !NeronSystemService.canRename(context)) return false;
        String[] parts = change.split("=", 2);
        if (parts[0].startsWith("bottom_")) return shortcut(context, parts[0], parts[1]);
        String key = SWITCHES.get(parts[0]);
        String value;
        if (key != null) {
            if (parts[0].equals("enabled") && !resource(context, "config_dozeAlwaysOnDisplayAvailable")) return false;
            value = parts[1].equals("on") ? "1" : "0";
        } else {
            key = NeronAmbient.CONFIG;
            value = NeronAmbient.edit(current(context), parts[0], parts[1]);
            if (value == null) return false;
        }
        var resolver = context.getContentResolver();
        return Settings.Secure.putString(resolver, key, value) && value.equals(Settings.Secure.getString(resolver, key));
    }
}
