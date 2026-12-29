package com.f2p.neron.classes.device;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.function.BooleanSupplier;
import static com.f2p.neron.classes.device.HandsScenario.status;

final class RecipeCompatibility {
    private static final String STORE = "hands_compatibility_v1";
    record Entry(int uid, String revision, String mode, String reason) {
        boolean eligible() { return reason.equals("candidate"); }
    }

    static Entry entry(Context context, String target) throws Exception {
        var pm = context.getPackageManager();
        var info = pm.getPackageInfo(target, 0);
        var launch = pm.getLaunchIntentForPackage(target);
        var component = launch == null ? null : launch.getComponent();
        var activity = component != null && target.equals(component.getPackageName()) ? pm.getActivityInfo(component, 0) : null;
        String mode = activity == null ? "none" : switch (activity.launchMode) {
            case ActivityInfo.LAUNCH_MULTIPLE -> "standard";
            case ActivityInfo.LAUNCH_SINGLE_TOP -> "single_top";
            case ActivityInfo.LAUNCH_SINGLE_TASK -> "single_task";
            default -> "unsupported";
        };
        String reason = "candidate";
        if (target.equals(context.getPackageName()) || target.equals(StudioTools.PACKAGE)) reason = "excluded";
        else if ((info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) reason = "system_app";
        else if (info.sharedUserId != null) reason = "shared_uid";
        else if (activity == null || !activity.enabled || !info.applicationInfo.enabled) reason = "no_launcher";
        else if (!activity.exported || activity.permission != null || activity.applicationInfo.uid != info.applicationInfo.uid)
            reason = "restricted_entry";
        else if (mode.equals("unsupported")) reason = "unsupported_launch";
        return new Entry(info.applicationInfo.uid, HandsScenario.revision(context, target), mode, reason);
    }

    static JsonObject inspect(Context context, String scope, JsonObject args, BooleanSupplier active) {
        String grant = RemoteAccess.fullGrant(context);
        if (grant == null || !active.getAsBoolean() || !scope.matches("[a-f0-9]{64}")
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked() || args.size() != 1
                || !args.has("app") || !args.get("app").isJsonPrimitive() || !args.getAsJsonPrimitive("app").isString())
            return status("blocked");
        String target = args.get("app").getAsString();
        if (target.length() > 255 || !target.matches("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z][a-zA-Z0-9_]*)+")) return status("blocked");
        try {
            var entry = entry(context, target);
            String readiness = entry.eligible() ? RecipeDisplay.probe(context, target, entry) : entry.reason();
            var answer = status("inspected");
            answer.addProperty("app", target);
            answer.addProperty("versionCode", entry.revision().split(":")[0]);
            answer.addProperty("launchMode", entry.mode());
            answer.addProperty("requiresColdStart", entry.mode().equals("single_task"));
            answer.addProperty("isolation", readiness);
            answer.addProperty("providerDeclared", RecipeProvider.declared(context, target));
            answer.addProperty("accessibilityConnected", HandsService.available());
            answer.addProperty("notificationsEnabled", context.getSystemService(NotificationManager.class).areNotificationsEnabled());
            if (!active.getAsBoolean() || context.getSystemService(KeyguardManager.class).isKeyguardLocked()
                    || !entry.equals(entry(context, target))) return status("blocked");
            synchronized (RemoteAccess.class) {
                if (!grant.equals(RemoteAccess.fullGrant(context))) return status("blocked");
                var profile = profile(context, scope, target, entry.revision());
                profile.addProperty("launchMode", entry.mode());
                profile.addProperty("isolation", readiness);
                var snapshot = HandsService.recent(scope, target);
                if (snapshot != null) observe(profile, snapshot);
                save(context, scope, target, profile);
                for (String key : new String[]{"ui", "lastRun"}) if (profile.has(key)) answer.add(key, profile.get(key));
                return answer;
            }
        } catch (PackageManager.NameNotFoundException missing) { return status("not_installed"); }
        catch (Exception unavailable) { return status("unavailable"); }
    }

    private static void observe(JsonObject profile, HandsTree.Snapshot snapshot) {
        var ui = new JsonObject();
        var items = snapshot.items();
        ui.addProperty("elements", items.size());
        ui.addProperty("fields", items.stream().filter(HandsTree.Item::edit).count());
        ui.addProperty("buttons", items.stream().filter(HandsTree.Item::click).count());
        ui.addProperty("recordableButtons", items.stream().filter(item -> item.click() && item.enabled() && !item.edit()
                && (!item.text().isEmpty() || !item.description().isEmpty()) && item.id().matches("[A-Za-z_][A-Za-z0-9_]{0,127}")
                && items.stream().filter(other -> item.id().equals(other.id())).count() == 1).count());
        ui.addProperty("observedAt", System.currentTimeMillis());
        profile.add("ui", ui);
    }

    static void record(Context context, String scope, String target, String revision, String mode, JsonObject result) {
        var profile = profile(context, scope, target, revision);
        var run = new JsonObject();
        run.addProperty("mode", mode);
        run.addProperty("at", System.currentTimeMillis());
        for (String key : new String[]{"status", "step", "dispatched", "suspended"}) if (result.has(key)) run.add(key, result.get(key));
        profile.add("lastRun", run);
        save(context, scope, target, profile);
    }

    private static JsonObject profile(Context context, String scope, String target, String revision) {
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        var data = JsonParser.parseString(prefs.getString(scope + "/" + target, "{}")).getAsJsonObject();
        if (data.has("revision") && revision.equals(data.get("revision").getAsString())) return data;
        var fresh = new JsonObject();
        fresh.addProperty("revision", revision);
        return fresh;
    }

    private static void save(Context context, String scope, String target, JsonObject profile) {
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        String key = scope + "/" + target;
        if (prefs.contains(key) || prefs.getAll().size() < 128) prefs.edit().putString(key, profile.toString()).apply();
    }

    static void clear(Context context) { context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().commit(); }
}
