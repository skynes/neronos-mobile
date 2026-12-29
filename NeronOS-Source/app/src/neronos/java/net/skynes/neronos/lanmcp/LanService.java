package net.skynes.neronos.lanmcp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.lifecycle.MutableLiveData;
import com.f2p.neron.R;

public final class LanService extends Service {
    static final String START = "lan.start", ROTATE = "lan.rotate", STOP = "lan.stop";
    static final MutableLiveData<String> state = new MutableLiveData<>(null);
    private static final String CHANNEL = "neronos.lan";
    private static final int NOTICE = 47021;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reconnect = this::open;
    private LanSession session;
    private String wifiToken;
    private LanReturn returnPath;
    private Network currentNetwork;
    static boolean routed;
    private boolean enabled;

    @Override protected void dump(java.io.FileDescriptor descriptor, java.io.PrintWriter writer, String[] args) {
        if (!"userdebug".equals(android.os.Build.TYPE)) return;
        writer.println("neronLanEnabled=" + enabled);
        writer.println("neronLanSession=" + (session != null));
        writer.println("neronLanRouted=" + routed);
    }
    static int mode = R.id.lan_wifi;

    static int message(boolean ready) {
        if (mode == R.id.lan_wifi) return ready ? R.string.lan_active : R.string.lan_wait;
        if (!ready) return R.string.lan_usb_start;
        return mode == R.id.lan_adb ? R.string.lan_adb : R.string.lan_accessory;
    }
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) TrustedPc.cancel();
            if (mode == R.id.lan_accessory) disable();
            else if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && session != null) session.disconnect();
        }
    };
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onLost(Network lost) {
            if (enabled && mode == R.id.lan_wifi && lost.equals(currentNetwork)) {
                currentNetwork = null;
                reset();
            }
        }
        @Override public void onAvailable(Network available) {
            currentNetwork = available;
            if (enabled && mode == R.id.lan_wifi) refreshNetwork();
        }
        @Override public void onLinkPropertiesChanged(Network changed, android.net.LinkProperties properties) {
            if (enabled && mode == R.id.lan_wifi && changed.equals(currentNetwork)) refreshNetwork();
        }
    };

    private void refreshNetwork() {
        if (session != null && session.onCurrentWifi()) return;
        reset();
        main.postDelayed(reconnect, 300);
    }

    static boolean visible(Context context) {
        if (!com.f2p.neron.classes.device.RemoteAccess.enabled(context)) return false;
        var notifications = context.getSystemService(NotificationManager.class);
        var channel = notifications.getNotificationChannel(CHANNEL);
        return notifications.areNotificationsEnabled() && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.lan_title), NotificationManager.IMPORTANCE_LOW));
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(android.hardware.usb.UsbManager.ACTION_USB_ACCESSORY_DETACHED);
        registerReceiver(screen, filter, RECEIVER_NOT_EXPORTED);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network, main);
    }

    private Notification notice(int message) {
        var settings = PendingIntent.getActivity(this, 0, new Intent(this, LanActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        var stop = PendingIntent.getService(this, 0, new Intent(this, LanService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.neron_controls)
                .setContentTitle(getString(R.string.lan_title)).setContentText(getString(message))
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(settings)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(null, getString(R.string.lan_disable), stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action) || !visible(this) || (!START.equals(action) && !(enabled && ROTATE.equals(action)))) {
            disable();
            return START_NOT_STICKY;
        }
        if (!enabled) {
            mode = intent.getIntExtra("mode", R.id.lan_wifi);
            routed = mode == R.id.lan_wifi && intent.getBooleanExtra("routed", false);
            startForeground(NOTICE, notice(message(false)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            enabled = true;
        }
        if (ROTATE.equals(action)) {
            wifiToken = null;
            reset();
        }
        if (session == null) open();
        return START_NOT_STICKY;
    }

    private void reset() {
        TrustedPc.cancel();
        main.removeCallbacks(reconnect);
        if (session != null) session.stop();
        session = null;
        state.setValue(enabled ? "" : null);
        if (enabled) getSystemService(NotificationManager.class).notify(NOTICE, notice(message(false)));
    }

    private void open() {
        if (!enabled || session != null) return;
        if (!visible(this)) { disable(); return; }
        main.removeCallbacks(reconnect);
        if (mode == R.id.lan_wifi && wifiToken == null) {
            wifiToken = LanSession.newToken();
            returnPath = routed ? new LanReturn() : null;
        }
        var current = new LanSession(getApplicationContext(), mode, wifiToken, routed, returnPath);
        session = current;
        state.setValue("");
        new Thread(() -> {
            try (current) {
                current.serve(code -> main.post(() -> {
                    if (session != current) return;
                    state.setValue(code);
                    getSystemService(NotificationManager.class).notify(NOTICE, notice(message(true)));
                }));
            } catch (Exception failure) {
                android.util.Log.w("NeronLan", failure.getClass().getSimpleName());
            } finally {
                main.post(() -> {
                    if (session != current) return;
                    if (mode == R.id.lan_accessory) { disable(); return; }
                    reset();
                    main.postDelayed(reconnect, 15000);
                });
            }
        }, "neron-lan").start();
    }

    private void disable() {
        enabled = false;
        returnPath = null;
        wifiToken = null;
        routed = false;
        reset();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        enabled = false;
        returnPath = null;
        wifiToken = null;
        routed = false;
        reset();
        unregisterReceiver(screen);
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        super.onDestroy();
    }
}
