package net.skynes.neronos;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;

import com.f2p.neron.classes.device.OsRegistrationJob;

final class HomeRecovery {
    private static final long WINDOW = 120_000;
    private static final String STORE = "home_recovery";

    static boolean failedLaunch(int reason, long started, long exited, long now) {
        return started > 0 && exited >= started && exited <= now && now - started <= WINDOW
                && exited - started <= 30_000 && (reason == ApplicationExitInfo.REASON_CRASH
                || reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR);
    }

    static boolean shouldYield(Activity activity) {
        if (!activity.getIntent().hasCategory(Intent.CATEGORY_HOME) || !OsRegistrationJob.inRom(activity)) return false;
        var store = activity.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long started = store.getLong("started", 0);
        int failures = 0;
        if (started > 0 && now >= started && now - started <= WINDOW) {
            try {
                var manager = activity.getSystemService(ActivityManager.class);
                for (var exit : manager.getHistoricalProcessExitReasons(activity.getPackageName(), 0, 8)) {
                    if (!activity.getPackageName().equals(exit.getProcessName())) continue;
                    if (failedLaunch(exit.getReason(), started, exit.getTimestamp(), now)) {
                        failures = store.getInt("failures", 0) + 1;
                    }
                    break;
                }
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
        boolean saved = store.edit().putLong("started", now).putInt("failures", failures).commit();
        return saved && failures > 3;
    }

    private static ComponentName entry(Context context) {
        return new ComponentName(context, "net.skynes.neronos.HomeEntry");
    }

    static void yieldToLauncher(Activity activity) {
        var manager = activity.getPackageManager();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        var alternate = manager.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY).stream()
                .filter(info -> !info.activityInfo.packageName.equals(activity.getPackageName()))
                .filter(info -> !info.activityInfo.packageName.equals("com.android.settings"))
                .filter(info -> (info.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0)
                .findFirst();
        if (alternate.isPresent()) {
            var info = alternate.get().activityInfo;
            try {
                activity.startActivity(home.setClassName(info.packageName, info.name));
                manager.setComponentEnabledSetting(entry(activity), PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
                return;
            } catch (RuntimeException unavailable) { }
        }
        activity.startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
    }

    static void restore(Context context) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().apply();
        var manager = context.getPackageManager();
        if (manager.getComponentEnabledSetting(entry(context)) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
            manager.setComponentEnabledSetting(entry(context), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP);
        }
    }
}
