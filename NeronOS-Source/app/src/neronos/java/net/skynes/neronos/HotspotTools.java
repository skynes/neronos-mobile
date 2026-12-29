package net.skynes.neronos;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.skynes.neronos.bridge.BridgePolicy;

public final class HotspotTools {
    private HotspotTools() {}

    static String requestedBand(String text) {
        return switch (LocalCommand.normalizeCommand(text).replace(',', '.')) {
            case "раздача 2.4", "раздача 2.4 ггц", "переключи раздачу на 2.4 ггц", "hotspot 2.4" -> "2.4";
            case "раздача 5", "раздача 5 ггц", "переключи раздачу на 5 ггц", "hotspot 5" -> "5";
            case "раздача 2.4 и 5 ггц", "раздача 2.4/5", "двухдиапазонная раздача", "hotspot dual" -> "dual";
            default -> null;
        };
    }

    private static final java.util.regex.Pattern RENAME = java.util.regex.Pattern.compile(
            "(?iu)^(?:нерон,? +)?(?:переименуй (?:точку доступа|раздачу) в|(?:измени|смени) (?:имя|название) (?:точки доступа|раздачи) на|rename hotspot to) ++(.++)$");

    static String requestedName(String text) {
        var match = RENAME.matcher(text.strip());
        if (!match.matches()) return null;
        String name = match.group(1);
        if ((name.startsWith("«") && name.endsWith("»")) || (name.startsWith("\"") && name.endsWith("\"") && name.length() >= 2))
            name = name.substring(1, name.length() - 1);
        return name;
    }

    public static boolean validName(String name) {
        if (name == null) return false;
        var args = new JsonObject();
        args.addProperty("name", name);
        return PhoneToolRegistry.accepts("nos_hotspot_rename", args, true);
    }

    static String command(String text) {
        return switch (LocalCommand.normalizeCommand(text)) {
            case "сколько устройств подключено", "сколько устройств подключено к раздаче", "кто подключен к раздаче",
                    "клиенты раздачи", "hotspot clients" -> "clients";
            case "включи раздачу", "запусти раздачу", "включи точку доступа", "start hotspot" -> "start";
            case "выключи раздачу", "останови раздачу", "выключи точку доступа", "stop hotspot" -> "stop";
            case "смени пароль раздачи", "измени пароль раздачи", "смени пароль точки доступа", "change hotspot password" -> "password";
            default -> null;
        };
    }

    static Intent prompt(Context context, String operation, String id) {
        var intent = new Intent().setClassName(BridgePolicy.SYSTEM, BridgePolicy.SYSTEM + ".HotspotApprovalActivity")
                .setAction(id).putExtra("operation", operation).putExtra("issued", SystemClock.elapsedRealtime());
        if (!SystemLink.INSTANCE.trusted(context) || context.getPackageManager().resolveActivity(intent, 0) == null)
            throw new IllegalStateException("Hotspot broker unavailable");
        return intent;
    }

    public static JsonObject call(Context context, String name, JsonObject args, Consumer<PendingIntent> approval) {
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        if (!PhoneToolRegistry.accepts(name, args, approval != null)) return result;
        if (name.equals("nos_hotspot_status")) {
            var network = PhoneHealth.diagnose(context, "network");
            var data = new JsonObject();
            for (String key : List.of("wifi_tethered", "vpn", "tethering_vpn_allowed", "connected_clients",
                    "from_clients_bytes", "to_clients_bytes")) {
                if (network.has(key)) data.add(key, network.get(key));
            }
            result.addProperty("status", data.size() == 0 ? "unknown" : "done");
            result.add("data", data);
            return result;
        }
        String operation = switch (name) {
            case "nos_hotspot_set" -> args.get("enabled").getAsBoolean() ? "start" : "stop";
            case "nos_hotspot_password_change" -> "password";
            case "nos_hotspot_rename" -> "rename";
            case "nos_hotspot_band_set" -> "band";
            default -> null;
        };
        if (operation == null || approval == null) return result;
        String id = "hotspot-" + UUID.randomUUID();
        try {
            Intent intent;
            if (operation.equals("rename") || operation.equals("band")) {
                String field = operation.equals("rename") ? "name" : "band";
                intent = new Intent(context, HotspotSettingsActivity.class).setAction(id)
                        .putExtra(field, args.get(field).getAsString()).putExtra("issued", SystemClock.elapsedRealtime());
            } else intent = prompt(context, operation, id);
            approval.accept(PendingIntent.getActivity(context, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
        } catch (RuntimeException unavailable) { return result; }
        result.addProperty("status", "pending_confirmation");
        result.addProperty("request_id", id);
        return result;
    }
}
