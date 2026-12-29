package net.skynes.neronos.system;

import android.content.Context;
import android.os.UserHandle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

final class BatteryUsage {
    private static final long HOUR = 3600000L;
    private static final int PAGE = 8;
    private record Drain(int uid, double mah, Object consumer) {}

    private static Number number(Object source, String method) throws ReflectiveOperationException {
        return (Number) source.getClass().getMethod(method).invoke(source);
    }

    private static AutoCloseable query(Object manager, long start, long end) throws Exception {
        var type = Class.forName("android.os.BatteryUsageStatsQuery$Builder");
        Object builder = type.getConstructor().newInstance();
        if (end == 0) type.getMethod("includeBatteryHistory").invoke(builder);
        else type.getMethod("monotonicTimeRange", long.class, long.class).invoke(builder, start, end);
        Object request = type.getMethod("build").invoke(builder);
        return (AutoCloseable) manager.getClass().getMethod("getBatteryUsageStats", request.getClass()).invoke(manager, request);
    }

    private static long monotonicNow(Object stats) throws Exception {
        var iterator = (Iterator<?>) stats.getClass().getMethod("iterateBatteryStatsHistory").invoke(stats);
        try (var closeable = (AutoCloseable) iterator) {
            Object last = null;
            while (iterator.hasNext()) last = iterator.next();
            if (last == null) return -1;
            long wall = last.getClass().getField("currentTime").getLong(last);
            if (wall <= 0) return -1;
            return last.getClass().getField("time").getLong(last) + (System.currentTimeMillis() - wall);
        }
    }

    private static JSONArray components(Object consumer) throws Exception {
        var type = consumer.getClass();
        var power = type.getMethod("getConsumedPower", int.class);
        var duration = type.getMethod("getUsageDurationMillis", int.class);
        var name = type.getMethod("getPowerComponentName", int.class);
        var rows = new JSONArray();
        for (int component : (int[]) type.getMethod("getPowerComponentIds").invoke(consumer)) {
            double mah = (double) power.invoke(consumer, component);
            long millis = (long) duration.invoke(consumer, component);
            String label = (String) name.invoke(consumer, component);
            if (label == null || label.isBlank()) label = "component_" + component;
            if (mah != 0 || millis != 0) rows.put(new JSONObject().put("component", label)
                    .put("mah", mah).put("duration_ms", millis));
        }
        return rows;
    }

    private static String report(Context context, Object stats, int offset) throws Exception {
        var device = stats.getClass().getMethod("getAggregateBatteryConsumer", int.class).invoke(stats, 0);
        var drains = new ArrayList<Drain>();
        for (Object consumer : (Iterable<?>) stats.getClass().getMethod("getUidBatteryConsumers").invoke(stats)) {
            int uid = number(consumer, "getUid").intValue();
            double mah = number(consumer, "getConsumedPower").doubleValue();
            if (UserHandle.getUserHandleForUid(uid).equals(android.os.Process.myUserHandle()) && mah != 0)
                drains.add(new Drain(uid, mah, consumer));
        }
        drains.sort(Comparator.comparingDouble(Drain::mah).reversed().thenComparingInt(Drain::uid));
        var apps = new JSONArray();
        for (int index = offset; index < Math.min(offset + PAGE, drains.size()); index++) {
            var drain = drains.get(index);
            String[] packages = context.getPackageManager().getPackagesForUid(drain.uid());
            apps.put(new JSONObject().put("uid", drain.uid()).put("mah", drain.mah())
                    .put("packages", packages == null ? new JSONArray() : new JSONArray(packages))
                    .put("components", components(drain.consumer())));
        }
        return new JSONObject().put("start_ms", number(stats, "getStatsStartTimestamp"))
                .put("end_ms", number(stats, "getStatsEndTimestamp"))
                .put("discharge_percent", number(stats, "getDischargePercentage"))
                .put("discharge_ms", number(stats, "getDischargeDurationMs"))
                .put("capacity_mah", number(stats, "getBatteryCapacity"))
                .put("total_mah", number(stats, "getConsumedPower"))
                .put("components", components(device)).put("uid_count", drains.size())
                .put("offset", offset).put("consumers", apps).toString();
    }

    static String read(Context context, int hours, int ago, int offset) {
        if (hours < 0 || hours > 168 || ago < 0 || ago > 168 - hours || hours == 0 && ago != 0
                || offset < 0 || offset > 9999) return null;
        Object manager = context.getSystemService("batterystats");
        try (var session = query(manager, 0, 0)) {
            if (hours == 0) return report(context, session, offset);
            long end = monotonicNow(session) - ago * HOUR;
            long start = end - hours * HOUR;
            if (start < 0) return null;
            try (var interval = query(manager, start, end)) {
                if (number(interval, "getStatsDuration").longValue() != hours * HOUR) return null;
                return report(context, interval, offset);
            }
        } catch (Exception unavailable) {
            android.util.Log.w("NeronBattery", "Battery usage unavailable", unavailable);
            return null;
        }
    }
}
