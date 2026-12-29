package net.skynes.neronos;

import android.content.Context;
import android.content.Intent;
import net.skynes.neronos.bridge.BridgePolicy;

final class AmbientEvents {
    private AmbientEvents() {}

    static void send(Context context, String state) {
        publish(context, new Intent().putExtra("state", state));
    }

    static void step(Context context, TaskPlan plan) {
        publish(context, new Intent().putExtra("state", "working").putExtra("step", plan.index() + 1)
                .putExtra("total", plan.snapshot().size()));
    }

    static void weather(Context context, long time, int degrees) {
        var cache = HomeScenes.prefs(context).edit();
        if (time > 0) cache.putLong(HomeSources.WEATHER_TIME, time).putInt(HomeSources.WEATHER_C, degrees);
        else cache.remove(HomeSources.WEATHER_TIME).remove(HomeSources.WEATHER_C);
        cache.apply();
        publish(context, new Intent().putExtra("state", "weather").putExtra("time", time).putExtra("degrees", degrees));
    }

    private static void publish(Context context, Intent event) {
        if ((context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) return;
        try {
            context.sendBroadcast(event.setClassName(BridgePolicy.SYSTEM, BridgePolicy.SYSTEM + ".AmbientReceiver"));
        } catch (SecurityException unavailable) {
            return;
        }
    }
}
