package net.skynes.neronos;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.TetheringInterface;
import android.net.TetheringManager;
import android.provider.Settings;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;

public final class PhoneHealth {
    private static final long MB = 1024L * 1024;
    record Temporary(File file, long size, long modified) {}
    private static volatile List<String> wifiInterfaces;

    @androidx.annotation.RequiresApi(36)
    static void observeTethering(Context context) {
        var manager = context.getSystemService(TetheringManager.class);
        if (manager == null) return;
        try {
            manager.registerTetheringEventCallback(context.getMainExecutor(), new TetheringManager.TetheringEventCallback() {
                @Override public void onTetheredInterfacesChanged(java.util.Set<TetheringInterface> interfaces) {
                    wifiInterfaces = interfaces.stream().filter(item -> item.getType() == TetheringManager.TETHERING_WIFI)
                            .map(TetheringInterface::getInterface).distinct().toList();
                }
            });
        } catch (SecurityException | IllegalStateException unavailable) {
            wifiInterfaces = null;
        }
    }

    static void hotspotMetrics(JsonObject data, List<String> interfaces, java.util.function.ToLongFunction<String> rx,
                               java.util.function.ToLongFunction<String> tx) {
        if (interfaces == null) return;
        data.addProperty("wifi_tethered", !interfaces.isEmpty());
        if (interfaces.isEmpty()) {
            data.addProperty("connected_clients", 0);
            return;
        }
        if (interfaces.size() != 1 || interfaces.get(0).isBlank()) return;
        try {
            long fromClients = rx.applyAsLong(interfaces.get(0));
            long toClients = tx.applyAsLong(interfaces.get(0));
            if (fromClients < 0 || toClients < 0 || (fromClients == 0 && toClients == 0)) return;
            data.addProperty("from_clients_bytes", fromClients);
            data.addProperty("to_clients_bytes", toClients);
        } catch (RuntimeException unavailable) { return; }
    }

    private static int vpnSharing(Context context) {
        try {
            return Settings.Secure.getInt(context.getContentResolver(), "tethering_allow_vpn_upstreams", -1);
        } catch (SecurityException unavailable) {
            return -1;
        }
    }

    static String request(String text) {
        return switch (LocalCommand.normalizeCommand(text)) {
            case "проверь телефон", "диагностика телефона", "проверь систему", "diagnose phone" -> "all";
            case "почему телефон тормозит", "телефон тормозит", "проверь оперативную память", "check memory" -> "performance";
            case "почему разряжается батарея", "проверь аккумулятор", "почему телефон греется", "battery health" -> "battery";
            case "проверь интернет", "нет интернета", "интернет не работает", "check internet" -> "network";
            case "проверь раздачу", "статус раздачи", "проверь точку доступа", "check hotspot" -> "network";
            case "трафик раздачи", "сколько раздал", "сколько трафика раздал", "hotspot usage" -> "network";
            case "что занимает место", "проверь хранилище", "check storage" -> "storage";
            case "проверь нерон", "самодиагностика", "check neron" -> "neron";
            case "очисти временные apk", "очисти кеш установщика", "clean installer cache" -> "repair";
            default -> null;
        };
    }

    static List<Temporary> stale(File cache, long now) {
        var result = new ArrayList<Temporary>();
        File[] files = cache.listFiles();
        if (files == null) throw new IllegalStateException("Cache unavailable");
        for (File file : files) {
            if (!file.getName().matches("neron-app-[0-9]+\\.apk")
                    || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            long modified = file.lastModified();
            if (modified > 0 && modified < now - 86_400_000L) result.add(new Temporary(file, file.length(), modified));
        }
        return result;
    }

    static int clean(File cache, List<Temporary> approved, long now) {
        var allowed = new java.util.HashSet<>(approved);
        int deleted = 0;
        for (var item : stale(cache, now)) {
            if (allowed.contains(item) && item.file().delete() && !item.file().exists()) deleted++;
        }
        return deleted;
    }

    public static JsonObject supportSnapshot(Context context) {
        var data = diagnose(context, "all");
        var report = new JsonObject();
        report.addProperty("schema", 1);
        report.addProperty("captured_ms", System.currentTimeMillis());
        report.addProperty("sdk", android.os.Build.VERSION.SDK_INT);
        report.addProperty("client_code", com.f2p.neron.BuildConfig.VERSION_CODE);
        report.addProperty("client_version", com.f2p.neron.BuildConfig.VERSION_NAME);
        report.addProperty("model", android.os.Build.MODEL);
        report.addProperty("device", android.os.Build.DEVICE);
        report.addProperty("build", android.os.Build.ID);
        report.addProperty("release", android.os.Build.VERSION.RELEASE);
        report.addProperty("security_patch", android.os.Build.VERSION.SECURITY_PATCH);
        try {
            var info = context.getPackageManager().getPackageInfo("net.skynes.neronos.system", 0);
            report.addProperty("system_code", info.getLongVersionCode());
            report.addProperty("system_version", info.versionName);
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {}
        for (String key : new String[]{"cpu_count", "ram_available_mb", "ram_total_mb", "low_ram", "uptime_ms",
                "thermal_status", "saver", "battery_percent", "charging", "battery_temp_deci_c", "battery_health",
                "storage_free_mb", "storage_total_mb", "connected", "validated", "wifi", "vpn", "metered", "bridge", "mcp"}) {
            if (data.has(key)) report.add(key, data.get(key));
        }
        var exits = new com.google.gson.JsonArray();
        for (var exit : context.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(context.getPackageName(), 0, 10)) {
            var row = new JsonObject();
            row.addProperty("time_ms", exit.getTimestamp());
            row.addProperty("reason", exit.getReason());
            row.addProperty("importance", exit.getImportance());
            row.addProperty("pss_kb", exit.getPss());
            row.addProperty("rss_kb", exit.getRss());
            exits.add(row);
        }
        report.add("exits", exits);
        return report;
    }

    private static void cycles(JsonObject data, Intent state) {
        int count = state.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1);
        if (count >= 0) data.addProperty("cycle_count", count);
    }

    public static JsonObject batteryHealth(Context context) {
        var data = new JsonObject();
        var manager = context.getSystemService(BatteryManager.class);
        data.addProperty("charging", manager.isCharging());
        int percent = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (percent >= 0 && percent <= 100) data.addProperty("level_percent", percent);
        int charge = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        if (charge >= 0) data.addProperty("remaining_uah", charge);
        int current = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        if (current != Integer.MIN_VALUE) data.addProperty("current_ua", current);
        int average = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
        if (average != Integer.MIN_VALUE) data.addProperty("average_current_ua", average);
        Intent state = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state == null) return data;
        cycles(data, state);
        int full = state.getIntExtra("android.os.extra.MAXIMUM_CAPACITY", -1);
        int design = state.getIntExtra("android.os.extra.DESIGN_CAPACITY", -1);
        if (full > 0) data.addProperty("full_capacity_uah", full);
        if (design > 0) data.addProperty("design_capacity_uah", design);
        if (full > 0 && design > 0) data.addProperty("full_to_design_percent", Math.round(1000.0 * full / design) / 10.0);
        int voltage = state.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
        if (voltage > 0) data.addProperty("voltage_mv", voltage);
        int temperature = state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        if (temperature != Integer.MIN_VALUE) data.addProperty("temperature_c", temperature / 10.0);
        data.addProperty("source", switch (state.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)) {
            case 0 -> "unplugged";
            case BatteryManager.BATTERY_PLUGGED_AC -> "ac";
            case BatteryManager.BATTERY_PLUGGED_USB -> "usb";
            case BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless";
            case BatteryManager.BATTERY_PLUGGED_DOCK -> "dock";
            default -> "unknown";
        });
        data.addProperty("health", switch (state.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            case BatteryManager.BATTERY_HEALTH_GOOD -> "good";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat";
            case BatteryManager.BATTERY_HEALTH_DEAD -> "dead";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage";
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure";
            case BatteryManager.BATTERY_HEALTH_COLD -> "cold";
            default -> "unknown";
        });
        return data;
    }

    static JsonObject diagnose(Context context, String scope) {
        var data = new JsonObject();
        data.addProperty("scope", scope);
        boolean all = scope.equals("all");
        if (all || scope.equals("performance")) {
            var memory = new ActivityManager.MemoryInfo();
            context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
            data.addProperty("cpu_count", Runtime.getRuntime().availableProcessors());
            data.addProperty("ram_available_mb", memory.availMem / MB);
            data.addProperty("ram_total_mb", memory.totalMem / MB);
            data.addProperty("low_ram", memory.lowMemory);
            data.addProperty("uptime_ms", SystemClock.elapsedRealtime());
        }
        if (all || scope.equals("performance") || scope.equals("battery")) {
            var power = context.getSystemService(PowerManager.class);
            data.addProperty("thermal_status", power.getCurrentThermalStatus());
            data.addProperty("saver", power.isPowerSaveMode());
        }
        if (all || scope.equals("battery")) {
            var battery = context.getSystemService(BatteryManager.class);
            int percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (percent >= 0 && percent <= 100) data.addProperty("battery_percent", percent);
            data.addProperty("charging", battery.isCharging());
            Intent state = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (state != null) cycles(data, state);
            if (state != null && state.hasExtra(BatteryManager.EXTRA_TEMPERATURE))
                data.addProperty("battery_temp_deci_c", state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0));
            if (state != null && state.hasExtra(BatteryManager.EXTRA_HEALTH))
                data.addProperty("battery_health", state.getIntExtra(BatteryManager.EXTRA_HEALTH, 0));
        }
        if (all || scope.equals("storage")) {
            File cache = context.getCacheDir();
            data.addProperty("storage_free_mb", cache.getUsableSpace() / MB);
            data.addProperty("storage_total_mb", cache.getTotalSpace() / MB);
            var stale = stale(cache, System.currentTimeMillis());
            data.addProperty("stale_apks", stale.size());
            data.addProperty("stale_bytes", stale.stream().mapToLong(Temporary::size).sum());
        }
        if (all || scope.equals("network")) {
            var network = context.getSystemService(ConnectivityManager.class);
            var active = network.getActiveNetwork();
            var caps = active == null ? null : network.getNetworkCapabilities(active);
            data.addProperty("connected", active != null);
            hotspotMetrics(data, wifiInterfaces, android.net.TrafficStats::getRxBytes, android.net.TrafficStats::getTxBytes);
            int allowed = vpnSharing(context);
            if (allowed == 0 || allowed == 1) data.addProperty("tethering_vpn_allowed", allowed == 1);
            if (caps != null) {
                data.addProperty("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                data.addProperty("wifi", caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
                data.addProperty("vpn", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
                data.addProperty("metered", network.isActiveNetworkMetered());
            }
        }
        if (all || scope.equals("neron")) {
            var calls = McpJournal.snapshot(context);
            if (calls != null) data.add("mcp", calls);
            var service = SystemLink.INSTANCE.operations();
            data.addProperty("bridge", service != null && service.asBinder().isBinderAlive());
            data.addProperty("termux_trusted", RuntimeComponent.TERMUX.state(context.getPackageManager()) == RuntimeComponent.State.TRUSTED);
        }
        return data;
    }

    static String report(JsonObject data) {
        var lines = new ArrayList<String>();
        if (data.has("cpu_count")) lines.add("CPU: " + data.get("cpu_count") + " · RAM: " + data.get("ram_available_mb")
                + " / " + data.get("ram_total_mb") + " MiB свободно" + (data.get("low_ram").getAsBoolean() ? ". Android сообщает о нехватке памяти." : ""));
        if (data.has("thermal_status")) lines.add("Тепловая нагрузка: " + data.get("thermal_status") + "/6. Энергосбережение: "
                + (data.get("saver").getAsBoolean() ? "вкл." : "выкл."));
        if (data.has("charging")) lines.add("Батарея: " + (data.has("battery_percent") ? data.get("battery_percent") + "%" : "заряд неизвестен")
                + (data.has("cycle_count") ? ", циклов: " + data.get("cycle_count") : "")
                + (data.has("battery_temp_deci_c") ? ", " + data.get("battery_temp_deci_c").getAsInt() / 10.0 + " °C" : "")
                + (data.get("charging").getAsBoolean() ? ", заряжается." : ", не заряжается.") + " Это снимок, а не история расхода.");
        if (data.has("storage_free_mb")) lines.add("Хранилище: " + data.get("storage_free_mb") + " / " + data.get("storage_total_mb")
                + " MiB свободно. Старых временных APK: " + data.get("stale_apks") + ".");
        if (data.has("connected")) lines.add(!data.get("connected").getAsBoolean() ? "Нет активной сети. Проверьте Wi-Fi и мобильные данные."
                : data.has("validated") && data.get("validated").getAsBoolean() ? "Android подтверждает доступ в интернет." : "Сеть есть, доступ в интернет не подтверждён.");
        if (data.has("connected")) {
            lines.add("Раздача Wi-Fi: " + state(data, "wifi_tethered") + ". VPN телефона: " + state(data, "vpn")
                    + ". Разрешение VPN для раздачи: " + state(data, "tethering_vpn_allowed") + ". Маршрут клиентов не проверен.");
            if (data.has("wifi_tethered") && data.get("wifi_tethered").getAsBoolean()) {
                if (data.has("to_clients_bytes")) {
                    lines.add("С момента создания интерфейса: клиентам " + bytes(data, "to_clients_bytes")
                            + ", от клиентов " + bytes(data, "from_clients_bytes") + ". Это не расход по устройствам.");
                } else lines.add("Счётчики точки недоступны.");
                lines.add("Для проверки числа устройств: «Сколько устройств подключено?»");
            }
        }
        if (data.has("bridge")) lines.add("NeronSystem: " + (data.get("bridge").getAsBoolean() ? "подключён" : "нет соединения")
                + ". Termux: " + (data.get("termux_trusted").getAsBoolean() ? "подпись проверена" : "не подтверждён") + ".");
        if (data.has("mcp")) {
            var calls = data.getAsJsonObject("mcp");
            var clock = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM);
            lines.add("MCP: " + calls.get("count") + " вызовов в журнале (до 512)"
                    + (calls.has("since_ms") ? " с " + clock.format(new java.util.Date(calls.get("since_ms").getAsLong())) : "") + ".");
            for (var item : calls.getAsJsonArray("tools")) {
                var tool = item.getAsJsonObject();
                lines.add(tool.get("tool").getAsString() + " × " + tool.get("count") + ": успешно " + tool.get("succeeded")
                        + ", ошибок " + tool.get("failed") + (tool.has("last_error") ? " (" + tool.get("last_error").getAsString() + ")" : "")
                        + ", в ожидании " + tool.get("pending") + ", без оценки " + tool.get("unclassified")
                        + ", среднее / p95 / максимум: " + tool.get("avg_ms")
                        + " / " + tool.get("p95_ms") + " / " + tool.get("max_ms") + " мс");
            }
            var recent = calls.getAsJsonArray("recent");
            if (recent.size() > 0) lines.add("Последние вызовы:");
            for (int index = 0; index < Math.min(5, recent.size()); index++) {
                var event = recent.get(index).getAsJsonObject();
                lines.add(clock.format(new java.util.Date(event.get("time_ms").getAsLong())) + " · " + event.get("source").getAsString()
                        + (event.has("caller") ? " #" + event.get("caller").getAsString() : "") + " · " + event.get("tool").getAsString()
                        + " · " + event.get("duration_ms") + " мс · " + event.get("status").getAsString());
            }
        }
        return String.join("\n", lines);
    }

    private static String bytes(JsonObject data, String key) {
        long value = data.get(key).getAsLong();
        if (value < 1024) return value + " Б";
        if (value < 1048576) return String.format(java.util.Locale.ROOT, "%.1f КиБ", value / 1024.0);
        return String.format(java.util.Locale.ROOT, "%.2f МиБ", value / 1048576.0);
    }

    private static String state(JsonObject data, String key) {
        return !data.has(key) ? "неизвестно" : data.get(key).getAsBoolean() ? "вкл" : "выкл";
    }
}
