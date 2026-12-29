package net.skynes.neronos;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Bounded package metadata and user-app lifecycle operations. */
public final class AppOperations {
    private AppOperations() {}


    public static boolean automaticAllowed(Context context) {
        try {
            var service = SystemLink.INSTANCE.operations();
            return service != null && service.automaticAppLifecycle();
        } catch (android.os.RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    static JsonObject info(Context context, String packageName) throws IOException {
        PackageManager pm = context.getPackageManager();
        try {
            PackageInfo packageInfo = pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS);
            ApplicationInfo app = packageInfo.applicationInfo;
            if (app == null) throw new IOException("application missing");
            JsonObject result = new JsonObject();
            result.addProperty("package", packageName);
            result.addProperty("label", AppCatalog.cleanLabel(String.valueOf(app.loadLabel(pm)), app, pm));
            result.addProperty("version_name", packageInfo.versionName == null ? "" : packageInfo.versionName);
            result.addProperty("version_code", packageInfo.getLongVersionCode());
            result.addProperty("first_install_time_ms", packageInfo.firstInstallTime);
            result.addProperty("last_update_time_ms", packageInfo.lastUpdateTime);
            result.addProperty("enabled", app.enabled);
            result.addProperty("system", (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            result.addProperty("uid", app.uid);
            result.addProperty("target_sdk", app.targetSdkVersion);
            Intent launch = pm.getLaunchIntentForPackage(packageName);
            result.addProperty("launchable", launch != null && launch.getComponent() != null);
            if (launch != null && launch.getComponent() != null) {
                result.addProperty("launch_activity", launch.getComponent().flattenToShortString());
            } else {
                result.add("launch_activity", JsonNull.INSTANCE);
            }
            String installer = null;
            try { installer = pm.getInstallSourceInfo(packageName).getInstallingPackageName(); }
            catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
            if (installer == null || installer.isBlank()) result.add("installer_package", JsonNull.INSTANCE);
            else result.addProperty("installer_package", installer);
            AppUsage.Info usage = AppUsage.forPackage(context, packageName);
            result.addProperty("usage_access", AppUsage.hasAccess(context));
            if (usage == null) {
                result.add("last_used_time_ms", JsonNull.INSTANCE);
                result.add("foreground_time_ms_30d", JsonNull.INSTANCE);
            } else {
                if (usage.lastUsedMs() > 0) result.addProperty("last_used_time_ms", usage.lastUsedMs());
                else result.add("last_used_time_ms", JsonNull.INSTANCE);
                result.addProperty("foreground_time_ms_30d", usage.foregroundMs());
            }
            return result;
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException("package not installed");
        }
    }

    public static JsonObject remote(Context context, String name, JsonObject args, BooleanSupplier active) {
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        var target = args.get("package");
        if (args.size() != 1 || target == null || !target.isJsonPrimitive() || !target.getAsJsonPrimitive().isString()
                || !("nos_app_start".equals(name) || "nos_app_stop".equals(name))) return result;
        String packageName = target.getAsString();
        if (packageName.length() > 255 || !packageName.matches("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")
                || protectedPackage(context, packageName) || packageName.startsWith("net.skynes.neronos.")
                || !active.getAsBoolean() || !automaticAllowed(context)) return result;
        try {
            var info = context.getPackageManager().getApplicationInfo(packageName, 0);
            if (!info.enabled || (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0)
                return result;
            boolean launch = name.equals("nos_app_start");
            if (launch) start(context, packageName, active); else stop(context, packageName, active);
            result.addProperty("status", launch ? "dispatched" : "background_processes_requested");
            result.addProperty("privileged_force_stop", false);
        } catch (PackageManager.NameNotFoundException | IOException | RuntimeException denied) {
            return result;
        }
        return result;
    }

    static JsonObject start(Context context, String packageName) throws IOException {
        return start(context, packageName, () -> true);
    }

    private static JsonObject start(Context context, String packageName, BooleanSupplier active) throws IOException {
        if (!automaticAllowed(context) || protectedPackage(context, packageName)) throw new IOException("owner confirmation required");
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null || launch.getComponent() == null || !packageName.equals(launch.getComponent().getPackageName()))
            throw new IOException("application is not launchable");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            if (!active.getAsBoolean() || !automaticAllowed(context)) throw new IOException("revoked");
            context.startActivity(launch);
        } catch (RuntimeException unavailable) {
            throw new IOException("cannot start application", unavailable);
        }
        JsonObject result = new JsonObject();
        result.addProperty("package", packageName);
        result.addProperty("activity", launch.getComponent().flattenToShortString());
        result.addProperty("phase", "started");
        return result;
    }


    private static boolean protectedPackage(Context context, String packageName) {
        return packageName.equals(context.getPackageName())
                || packageName.equals("android")
                || packageName.equals("com.android.systemui")
                || packageName.equals("net.skynes.neronos.system")
                || packageName.equals("com.android.permissioncontroller");
    }

    static JsonObject stop(Context context, String packageName) throws IOException {
        return stop(context, packageName, () -> true);
    }

    private static JsonObject stop(Context context, String packageName, BooleanSupplier active) throws IOException {
        if (!automaticAllowed(context)) throw new IOException("owner confirmation required");
        if (protectedPackage(context, packageName)) throw new IOException("protected package");
        try {
            context.getPackageManager().getApplicationInfo(packageName, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException("package not installed");
        }
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) throw new IOException("activity manager unavailable");
        if (!active.getAsBoolean() || !automaticAllowed(context)) throw new IOException("revoked");
        manager.killBackgroundProcesses(packageName);
        JsonObject result = new JsonObject();
        result.addProperty("package", packageName);
        result.addProperty("phase", "background_processes_requested");
        result.addProperty("memory_reclamation_requested", true);
        result.addProperty("privileged_force_stop", false);
        return result;
    }
}
