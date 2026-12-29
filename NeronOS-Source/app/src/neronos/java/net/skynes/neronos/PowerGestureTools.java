package net.skynes.neronos;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;

import com.google.gson.JsonObject;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.PowerGestures;

import java.util.UUID;
import java.util.function.Consumer;

public final class PowerGestureTools {
    private PowerGestureTools() {}

    public static boolean available(Context context) {
        if (context == null) return false;
        var packages = context.getPackageManager();
        try {
            return packages.checkPermission("android.permission.WRITE_SECURE_SETTINGS", BridgePolicy.SYSTEM)
                    == PackageManager.PERMISSION_GRANTED
                    && packages.getPackageInfo(BridgePolicy.SYSTEM, 0).getLongVersionCode() >= 16
                    && SystemLink.INSTANCE.trusted(context);
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    public static JsonObject call(Context context, String name, JsonObject args, Consumer<PendingIntent> approval) {
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        if (!PhoneToolRegistry.accepts(name, args, approval != null) || !available(context)) return result;
        if (name.equals("nos_power_gestures_get")) {
            String[] actions = SystemLink.INSTANCE.readPowerGestures();
            if (actions == null || actions.length != 2 || !PowerGestures.valid("double=" + actions[0])
                    || !PowerGestures.valid("triple=" + actions[1])) return result;
            var data = new JsonObject();
            data.addProperty("double", actions[0]);
            data.addProperty("triple", actions[1]);
            result.addProperty("status", "done");
            result.add("data", data);
        } else if (name.equals("nos_power_gestures_set") && approval != null) {
            String id = "power-" + UUID.randomUUID();
            String change = args.get("gesture").getAsString() + "=" + args.get("action").getAsString();
            var pending = SystemLink.INSTANCE.requestPowerGesture(id, change);
            if (pending == null || !id.equals(pending.requestId()) || pending.operation() != BridgeV2.OP_POWER_GESTURE
                    || pending.status() != BridgeV2.PENDING_CONFIRMATION || pending.confirmation() == null
                    || !BridgePolicy.SYSTEM.equals(pending.confirmation().getCreatorPackage())) return result;
            approval.accept(pending.confirmation());
            result.addProperty("status", "pending_confirmation");
            result.addProperty("request_id", id);
        }
        return result;
    }
}
