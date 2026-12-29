package net.skynes.neronos.bridge;

import android.content.ContentResolver;
import android.provider.Settings;

import java.util.List;

public final class PowerGestures {
    public static final String DOUBLE = "neron_power_double";
    public static final String TRIPLE = "neron_power_triple";
    public static final List<String> ACTIONS = List.of("none", "camera", "flashlight", "assistant", "wallet");

    private PowerGestures() {}

    public static String key(int presses) {
        return switch (presses) {
            case 2 -> DOUBLE;
            case 3 -> TRIPLE;
            default -> throw new IllegalArgumentException("Not a configurable power gesture");
        };
    }

    public static boolean valid(String change) {
        return change != null && (change.startsWith("double=") || change.startsWith("triple="))
                && ACTIONS.contains(change.substring(7));
    }

    static String resolve(int presses, String selected, boolean enabled, int original) {
        if (presses != 2 && presses != 3) return "none";
        if (selected != null) return ACTIONS.contains(selected) ? selected : "none";
        if (presses == 3 || !enabled) return "none";
        return switch (original) {
            case 0 -> "camera";
            case 1 -> "wallet";
            default -> "none";
        };
    }

    public static String read(ContentResolver resolver, int presses) {
        String selected = Settings.Secure.getString(resolver, key(presses));
        if (selected != null || presses == 3) return resolve(presses, selected, false, 0);
        return resolve(2, null,
                Settings.Secure.getInt(resolver, "double_tap_power_button_gesture_enabled", 1) == 1,
                Settings.Secure.getInt(resolver, "double_tap_power_button_gesture", 0));
    }

    public static boolean write(ContentResolver resolver, int presses, String action) {
        return (presses == 2 || presses == 3) && action != null && ACTIONS.contains(action)
                && Settings.Secure.putString(resolver, key(presses), action)
                && action.equals(Settings.Secure.getString(resolver, key(presses)));
    }
}
