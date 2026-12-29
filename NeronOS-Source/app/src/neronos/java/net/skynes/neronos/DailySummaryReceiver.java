package net.skynes.neronos;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.f2p.neron.R;

public final class DailySummaryReceiver extends BroadcastReceiver {
    static final String CHANNEL = "neron.daily-summary.v1";
    private static final int NOTIFICATION_ID = 0x4e525344;

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())
                || Intent.ACTION_TIME_CHANGED.equals(intent.getAction())
                || Intent.ACTION_TIMEZONE_CHANGED.equals(intent.getAction())) {
            DailySummaryScheduler.restore(context);
            return;
        }
        if (!DailySummaryScheduler.ACTION.equals(intent.getAction())) return;
        DailySummaryScheduler.scheduleNext(context);
        if (!DailySummaryScheduler.enabled(context) || !TaskArchive.enabled(context)) return;
        PendingResult pending = goAsync();
        TaskArchive.loadDailySummary(context, System.currentTimeMillis(), counts -> {
            try {
                if (DailySummaryScheduler.enabled(context) && TaskArchive.enabled(context)) {
                    post(context, counts);
                }
            } finally {
                pending.finish();
            }
        }, pending::finish);
    }

    private static void post(Context context, DailySummary.Counts counts) {
        if (!DailySummaryScheduler.notificationsAvailable(context)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.daily_summary_channel), NotificationManager.IMPORTANCE_DEFAULT));
        }
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_neron_alarm)
                .setContentTitle(context.getString(R.string.daily_summary_title))
                .setContentText(context.getString(R.string.daily_summary_body,
                        counts.total(), counts.completed(), counts.needsAttention()))
                .setAutoCancel(true)
                .build();
        manager.notify(NOTIFICATION_ID, notification);
    }
}
