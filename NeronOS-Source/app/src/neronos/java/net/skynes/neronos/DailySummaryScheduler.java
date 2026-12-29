package net.skynes.neronos;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.util.Calendar;

final class DailySummaryScheduler {
    static final String ACTION = "net.skynes.neronos.DAILY_SUMMARY";
    private static final String PREFS = "daily-summary-v1";
    private static final String ENABLED = "enabled";
    private static final int HOUR = 20;

    private DailySummaryScheduler() {}

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, false);
    }

    static boolean setEnabled(Context context, boolean enabled) {
        Context app = context.getApplicationContext();
        if (enabled && !notificationsAvailable(app)) return false;
        if (enabled) TaskArchive.enable(app, true);
        if (!app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(ENABLED, enabled).commit()) return false;
        if (enabled) schedule(app);
        else {
            cancel(app);
            TaskArchive.clearDailySummary(app);
        }
        return true;
    }

    static void restore(Context context) {
        if (!enabled(context)) return;
        if (!TaskArchive.enabled(context) || !notificationsAvailable(context)) {
            setEnabled(context, false);
            return;
        }
        schedule(context);
    }

    static long nextAt(long now) {
        Calendar next = Calendar.getInstance();
        next.setTimeInMillis(now);
        next.set(Calendar.HOUR_OF_DAY, HOUR);
        next.set(Calendar.MINUTE, 0);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        if (next.getTimeInMillis() <= now) next.add(Calendar.DAY_OF_YEAR, 1);
        return next.getTimeInMillis();
    }

    private static void schedule(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms != null) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                nextAt(System.currentTimeMillis()), pending(context));
    }

    static void scheduleNext(Context context) {
        if (enabled(context) && TaskArchive.enabled(context) && notificationsAvailable(context)) schedule(context);
        else if (enabled(context)) setEnabled(context, false);
        else cancel(context);
    }

    static boolean notificationsAvailable(Context context) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return false;
        var channel = manager.getNotificationChannel(DailySummaryReceiver.CHANNEL);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private static void cancel(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms != null) alarms.cancel(pending(context));
    }

    private static PendingIntent pending(Context context) {
        Intent intent = new Intent(context, DailySummaryReceiver.class).setAction(ACTION);
        return PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
