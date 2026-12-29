package net.skynes.neronos;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.app.AppOpsManager;
import android.content.Context;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Best-effort usage information. It never treats missing Usage Access as zero usage. */
final class AppUsage {
    record Info(long foregroundMs, long lastUsedMs) {
        String summary() {
            if (foregroundMs <= 0 && lastUsedMs <= 0) return "usage unavailable";
            long minutes = Math.max(0, foregroundMs / 60_000L);
            return minutes + " min today";
        }
    }

    private AppUsage() {}

    static boolean hasAccess(Context context) {
        try {
            AppOpsManager ops = context.getSystemService(AppOpsManager.class);
            return ops != null && ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), context.getPackageName()) == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
    static Info forPackage(Context context, String packageName) {
        if (!hasAccess(context)) return null;
        UsageStatsManager manager = context.getSystemService(UsageStatsManager.class);
        if (manager == null) return null;
        long end = System.currentTimeMillis();
        long start = end - 30L * 24L * 60L * 60L * 1000L;
        try {
            List<UsageStats> stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end);
            long foreground = 0;
            long last = 0;
            for (UsageStats stat : stats) {
                if (!packageName.equals(stat.getPackageName())) continue;
                foreground += Math.max(0, stat.getTotalTimeInForeground());
                last = Math.max(last, stat.getLastTimeUsed());
            }
            return new Info(foreground, last);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static Map<String, Info> today(Context context) {
        Map<String, Info> result = new HashMap<>();
        UsageStatsManager manager = context.getSystemService(UsageStatsManager.class);
        if (manager == null || !hasAccess(context)) return result;
        long end = System.currentTimeMillis();
        long start = end - 24L * 60L * 60L * 1000L;
        try {
            List<UsageStats> stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end);
            for (UsageStats stat : stats) {
                if (stat.getPackageName() == null) continue;
                result.put(stat.getPackageName(), new Info(stat.getTotalTimeInForeground(), stat.getLastTimeUsed()));
            }
        } catch (RuntimeException ignored) {}
        return result;
    }

    static String activePackage(Context context) {
        UsageStatsManager manager = context.getSystemService(UsageStatsManager.class);
        if (manager == null || !hasAccess(context)) return null;
        long end = System.currentTimeMillis();
        UsageEvents events;
        try {
            events = manager.queryEvents(end - 15L * 60L * 1000L, end);
        } catch (RuntimeException unavailable) {
            return null;
        }
        UsageEvents.Event event = new UsageEvents.Event();
        String current = null;
        long currentTime = -1;
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED
                    && event.getTimeStamp() >= currentTime) {
                current = event.getPackageName();
                currentTime = event.getTimeStamp();
            }
        }
        return current;
    }
}
