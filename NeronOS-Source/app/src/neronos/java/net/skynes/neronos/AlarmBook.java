package net.skynes.neronos;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import com.f2p.neron.R;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Single-process, immutable one-shot alarms. Only already approved instants are recoverable. */
final class AlarmBook {
    enum Access { READY, NOTIFICATIONS, CHANNEL, EXACT }
    enum Result { SAVED, DUPLICATE, PAST, FAILED }
    static final String CHANNEL = "neron.alarms.v1";
    static final String FIRE = "net.skynes.neronos.ALARM.";
    static final String DISMISS = "net.skynes.neronos.SILENCE.";
    private static final long MAX_DELAY_MS = 120_000;
    private final Context app;
    private final AlarmManager alarms;
    private final NotificationManager notifications;
    private final SharedPreferences store;

    AlarmBook(Context context) {
        app = context.getApplicationContext();
        alarms = app.getSystemService(AlarmManager.class);
        notifications = app.getSystemService(NotificationManager.class);
        store = app.getSharedPreferences("approved-alarms-v1", Context.MODE_PRIVATE);
    }

    void createChannel() {
        if (notifications.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, app.getString(R.string.alarm_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        channel.enableVibration(true);
        notifications.createNotificationChannel(channel);
    }

    Access access() {
        if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                || !notifications.areNotificationsEnabled()) return Access.NOTIFICATIONS;
        NotificationChannel channel = notifications.getNotificationChannel(CHANNEL);
        if (channel == null || channel.getImportance() < NotificationManager.IMPORTANCE_DEFAULT
                || channel.getSound() == null) return Access.CHANNEL;
        return alarms.canScheduleExactAlarms() ? Access.READY : Access.EXACT;
    }

    List<Long> entries() {
        List<Long> times = new ArrayList<>();
        for (String key : store.getAll().keySet()) {
            try {
                times.add(Long.parseLong(key));
            } catch (NumberFormatException ignored) {
                // Unknown metadata can never create an alarm.
            }
        }
        times.sort(Comparator.naturalOrder());
        return times;
    }

    private PendingIntent broadcast(String prefix, long millis) {
        Intent intent = new Intent(app, AlarmReceiver.class).setAction(prefix + millis);
        return PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent show() {
        return PendingIntent.getActivity(app, 0, new Intent(app, AlarmActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
    }

    private boolean schedule(long millis) {
        try {
            alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(millis, show()), broadcast(FIRE, millis));
            return true;
        } catch (RuntimeException denied) {
            return false;
        }
    }

    Result add(long millis) {
        if (millis <= System.currentTimeMillis()) return Result.PAST;
        if (access() != Access.READY) return Result.FAILED;
        String key = Long.toString(millis);
        if (store.contains(key)) return Result.DUPLICATE;
        if (!store.edit().putBoolean(key, true).commit()) {
            store.edit().remove(key).apply();
            return Result.FAILED;
        }
        if (schedule(millis)) return Result.SAVED;
        store.edit().remove(key).apply();
        return Result.FAILED;
    }

    boolean remove(long millis) {
        String key = Long.toString(millis);
        if (!store.contains(key) || !store.edit().remove(key).commit()) return false;
        alarms.cancel(broadcast(FIRE, millis));
        return true;
    }

    /** Boot recovery starts after the first unlock. Expired alarms are never replayed. */
    boolean restore() {
        boolean ok = true;
        for (long time : entries()) {
            if (time <= System.currentTimeMillis()) {
                // A just-fired broadcast may still be waiting on the same main looper.
                if (System.currentTimeMillis() - time > MAX_DELAY_MS) store.edit().remove(Long.toString(time)).apply();
            } else if (access() != Access.READY || !schedule(time)) {
                ok = false;
            }
        }
        return ok;
    }

    void dismiss(long millis) { notifications.cancel(Long.toString(millis), 1); }

    void fire(long millis) {
        String key = Long.toString(millis);
        long delay = System.currentTimeMillis() - millis;
        if (delay < -1000 || !store.contains(key)) return;
        // Claim before notifying. A duplicate, cancelled or very late broadcast must stay silent.
        if (!store.edit().remove(key).commit() || delay > MAX_DELAY_MS || access() != Access.READY) return;
        Notification notification = new Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_neron_alarm)
                .setContentTitle(app.getString(R.string.alarm_channel))
                .setContentText(app.getString(R.string.alarm_ringing))
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(show()).setAutoCancel(true)
                .setTimeoutAfter(MAX_DELAY_MS)
                .addAction(new Notification.Action.Builder(null, app.getString(R.string.alarm_stop),
                        broadcast(DISMISS, millis)).build())
                .build();
        notification.flags |= Notification.FLAG_INSISTENT;
        try {
            if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                notifications.notify(key, 1, notification);
            }
        } catch (SecurityException ignored) {
            // The user may revoke notifications after scheduling.
        }
    }
}
