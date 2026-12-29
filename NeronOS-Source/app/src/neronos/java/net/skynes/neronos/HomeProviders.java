package net.skynes.neronos;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Process;
import android.util.SizeF;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.f2p.neron.R;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.List;

import static net.skynes.neronos.HomeScenes.*;

final class HomeProviders {
    private static final int BIND = 6810, CONFIGURE = 6811;
    private static final String PENDING = "pending";
    private final HomeActivity activity;
    private final AppWidgetHost host;
    private final AppWidgetManager manager;
    private final SharedPreferences bindings;
    private final Runnable refresh;

    HomeProviders(HomeActivity activity, Runnable refresh) {
        this.activity = activity;
        this.refresh = refresh;
        host = new AppWidgetHost(activity, 1801);
        manager = AppWidgetManager.getInstance(activity);
        bindings = store(activity);
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("home_widget_ids", Context.MODE_PRIVATE);
    }

    static List<AppWidgetProviderInfo> installed(Context context) {
        return AppWidgetManager.getInstance(context).getInstalledProvidersForProfile(Process.myUserHandle()).stream()
                .filter(info -> (info.widgetCategory & AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN) != 0
                        && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER) == 0).toList();
    }

    static JsonObject catalog(Context context, int offset) {
        var result = result("done");
        var items = new JsonArray();
        var providers = installed(context);
        for (var info : providers.stream().skip(offset).limit(12).toList()) {
            var item = args("provider", info.provider.flattenToString());
            item.addProperty("label", info.loadLabel(context.getPackageManager()));
            item.addProperty("min_width_px", info.minWidth);
            item.addProperty("min_height_px", info.minHeight);
            items.add(item);
        }
        result.add("widgets", items);
        result.addProperty("total", providers.size());
        return result;
    }

    static String slot(String desk, String key, String provider) { return desk + ":" + key + ":" + provider; }

    static boolean bound(Context context, String slot) {
        int number = store(context).getInt(slot, 0);
        if (number <= 0) return false;
        var info = AppWidgetManager.getInstance(context).getAppWidgetInfo(number);
        return info != null && slot.endsWith(":" + info.provider.flattenToString());
    }

    void start() {
        try { host.startListening(); } catch (RuntimeException unavailable) { }
    }

    void stop() {
        try { host.stopListening(); } catch (RuntimeException unavailable) { }
    }

    void prune(JsonObject book) {
        if (bindings.getAll().isEmpty()) return;
        var used = new HashSet<String>();
        for (var scene : book.getAsJsonObject("scenes").entrySet()) {
            for (var entry : scene.getValue().getAsJsonObject().getAsJsonObject("layers").entrySet()) {
                var layer = entry.getValue().getAsJsonObject();
                if (layer.has("provider")) used.add(slot(scene.getKey(), entry.getKey(), str(layer, "provider", "")));
            }
        }
        for (var entry : bindings.getAll().entrySet()) {
            if (entry.getKey().contains(":") && !used.contains(entry.getKey())) {
                release((Integer) entry.getValue());
                bindings.edit().remove(entry.getKey()).apply();
            }
        }
    }

    private void release(int number) {
        if (number > 0) try { host.deleteAppWidgetId(number); } catch (RuntimeException unavailable) { }
    }

    private void begin(String slot, ComponentName provider) {
        if (bindings.contains(PENDING)) complete(BIND, false);
        try {
            int number = host.allocateAppWidgetId();
            bindings.edit().putInt(PENDING, number).putString("slot", slot).apply();
            if (manager.bindAppWidgetIdIfAllowed(number, provider)) complete(BIND, true);
            else activity.startActivityForResult(new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, number)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, Process.myUserHandle()), BIND);
        } catch (RuntimeException unavailable) { complete(BIND, false); }
    }

    void complete(int request, boolean success) {
        if (request != BIND && request != CONFIGURE) return;
        int number = bindings.getInt(PENDING, 0);
        String slot = bindings.getString("slot", "");
        if (number <= 0) return;
        try {
            var info = success ? manager.getAppWidgetInfo(number) : null;
            if (info != null && slot.endsWith(":" + info.provider.flattenToString())) {
                if (request == BIND && info.configure != null
                        && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0) {
                    host.startAppWidgetConfigureActivityForResult(activity, number, 0, CONFIGURE, null);
                    return;
                }
                release(bindings.getInt(slot, 0));
                bindings.edit().putInt(slot, number).remove(PENDING).remove("slot").apply();
                refresh.run();
                return;
            }
        } catch (Exception unavailable) { Toast.makeText(activity, R.string.scene_failed, Toast.LENGTH_SHORT).show(); }
        release(number);
        bindings.edit().remove(PENDING).remove("slot").apply();
    }

    final class Tile extends FrameLayout {
        private boolean interactive;
        private final String slot;
        private int number = -1;

        Tile(String slot) {
            super(activity);
            this.slot = slot;
        }

        void update(boolean enabled) {
            int current = bindings.getInt(slot, 0);
            interactive = enabled || current == 0;
            setImportantForAccessibility(interactive ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setDescendantFocusability(interactive ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
            if (number == current) return;
            number = current;
            removeAllViews();
            String component = slot.substring(slot.lastIndexOf(':') + 1);
            try {
                if (bound(activity, slot)) {
                    var widget = host.createView(activity, number, manager.getAppWidgetInfo(number));
                    widget.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                        float density = getResources().getDisplayMetrics().density;
                        if (right <= left || bottom <= top) return;
                        try {
                            widget.updateAppWidgetSize(new Bundle(), List.of(new SizeF((right - left) / density, (bottom - top) / density)));
                        } catch (RuntimeException unavailable) { }
                    });
                    addView(widget, -1, -1);
                    return;
                }
            } catch (RuntimeException unavailable) { }
            var setup = new Button(activity);
            setup.setText(activity.getString(R.string.scene_bind) + " · " + component.split("/")[0]);
            setup.setOnClickListener(view -> begin(slot, ComponentName.unflattenFromString(component)));
            addView(setup, -1, -1);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            return interactive && super.dispatchTouchEvent(event);
        }
    }
}
