package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public final class WifiPromptActivity extends Activity {
    private record Request(String token, String ssid, long expires, BooleanSupplier allowed) {}
    private static Request pending;

    static Intent settings(String ssid) {
        return new Intent(Settings.ACTION_WIFI_SETTINGS).setPackage("com.android.settings")
                .putExtra("wifi_start_connect_ssid", ssid);
    }

    static synchronized String request(Context context, String ssid, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return "blocked";
        var process = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(process);
        if (process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            context.startActivity(settings(ssid).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return "settings_requested";
        }
        if (!OsWorkerService.visible(context)) return "notifications_disabled";
        String token = UUID.randomUUID().toString();
        pending = new Request(token, ssid, SystemClock.elapsedRealtime() + 60000, allowed);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> take(token), 60000);
        var tap = PendingIntent.getActivity(context, 0, new Intent(context, WifiPromptActivity.class).setAction(token),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        var notice = new Notification.Builder(context, OsWorkerService.CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Подключение к Wi-Fi")
                .setContentText("Открыть настройки Android для сети «" + ssid + "»").setContentIntent(tap)
                .setVisibility(Notification.VISIBILITY_SECRET).setTimeoutAfter(60000).setAutoCancel(true).build();
        context.getSystemService(NotificationManager.class).notify("wifi_connect", 1, notice);
        return "pending_user_action";
    }

    private static synchronized Request take(String token) {
        if (pending == null || !pending.token().equals(token)) return null;
        var request = pending;
        pending = null;
        return request;
    }

    @Override protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        try {
            var request = take(getIntent().getAction());
            if (request != null && request.expires() > SystemClock.elapsedRealtime()
                    && !getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()
                    && request.allowed().getAsBoolean()) startActivity(settings(request.ssid()));
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            android.widget.Toast.makeText(this, "Настройки Wi-Fi недоступны", android.widget.Toast.LENGTH_SHORT).show();
        } finally { finish(); }
    }
}
