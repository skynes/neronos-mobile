package com.f2p.neron.classes.device;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.Set;

final class RemoteInspection {
    private static final Set<String> KEYS = Set.of("brightness", "auto_brightness", "rotation", "screen_timeout_ms",
            "media_volume", "media_volume_max", "wifi", "power_save", "dnd");

    static JsonObject read(Context context, String capability, String selection) throws IOException {
        var level = RemoteAccess.level(context);
        if (!RemoteAccess.enabled(context)) throw new IOException();
        var data = new JsonObject();
        switch (capability) {
            case "device.info" -> {
                data.addProperty("model", Build.MODEL);
                data.addProperty("release", Build.VERSION.RELEASE);
                data.addProperty("sdk", Build.VERSION.SDK_INT);
                data.addProperty("build", Build.ID);
            }
            case "device.name" -> data.addProperty("name", Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME));
            case "worker.status" -> {
                data.addProperty("access_level", level.name());
                data.addProperty("write_settings", Settings.System.canWrite(context));
                data.addProperty("remote_access", true);
                data.addProperty("connected", true);
            }
            case "network.status" -> {
                var manager = context.getSystemService(ConnectivityManager.class);
                var network = manager.getActiveNetwork();
                var caps = network == null ? null : manager.getNetworkCapabilities(network);
                String transport = network == null ? "none" : caps == null ? "unknown"
                        : caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "vpn"
                        : caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                        : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular"
                        : caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet" : "other";
                data.addProperty("transport", transport);
                data.addProperty("validated", caps == null ? null : caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                data.addProperty("timestamp_ms", System.currentTimeMillis());
            }
            case "settings.read" -> {
                if (selection == null) throw new IOException();
                var values = new JsonObject();
                for (String key : selection.split(",", -1)) {
                    if (!KEYS.contains(key) || values.has(key)) throw new IOException();
                    values.add(key, JsonNull.INSTANCE);
                    try { setting(context, values, key); }
                    catch (Settings.SettingNotFoundException | SecurityException unavailable) { continue; }
                }
                data.add("values", values);
                data.addProperty("timestamp_ms", System.currentTimeMillis());
            }
            case "messenger.status" -> {
                String target = "wechat".equals(selection) ? "com.tencent.mm"
                        : "whatsapp".equals(selection) ? "com.whatsapp" : null;
                if (target == null) throw new IOException();
                if (level != RemoteAccess.Level.EXTENDED && level != RemoteAccess.Level.FULL) {
                    data.addProperty("status", "blocked");
                } else {
                    data.addProperty("app", selection);
                    data.addProperty("launchable", context.getPackageManager().getLaunchIntentForPackage(target) != null);
                }
            }
            default -> throw new IOException();
        }
        if (!RemoteAccess.enabled(context) || RemoteAccess.level(context) != level) throw new IOException();
        return data;
    }

    private static void setting(Context context, JsonObject values, String key) throws Settings.SettingNotFoundException {
        var resolver = context.getContentResolver();
        switch (key) {
            case "brightness" -> values.addProperty(key, Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS));
            case "auto_brightness" -> values.addProperty(key, Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
                    == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            case "rotation" -> values.addProperty(key, Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION) == 1);
            case "screen_timeout_ms" -> values.addProperty(key, Settings.System.getInt(resolver, Settings.System.SCREEN_OFF_TIMEOUT));
            case "media_volume", "media_volume_max" -> {
                var audio = context.getSystemService(AudioManager.class);
                if (audio != null) values.addProperty(key, key.equals("media_volume") ? audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        : audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            }
            case "wifi" -> {
                var wifi = context.getApplicationContext().getSystemService(WifiManager.class);
                if (wifi != null) values.addProperty(key, wifi.isWifiEnabled());
            }
            case "power_save" -> values.addProperty(key, context.getSystemService(PowerManager.class).isPowerSaveMode());
            case "dnd" -> {
                int filter = context.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
                if (filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) values.addProperty(key, filter != NotificationManager.INTERRUPTION_FILTER_ALL);
            }
        }
    }
}
