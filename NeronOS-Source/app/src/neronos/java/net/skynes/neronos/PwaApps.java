package net.skynes.neronos;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.net.Uri;
import com.f2p.neron.R;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public final class PwaApps {
    private static final String CHANNEL = "pwa_open";
    private static final String AUTO_PIN = "net.skynes.neronos.PWA_AUTO_PIN_V1";

    private PwaApps() {}

    public static final class PinResult extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            Uri data = intent.getData();
            if (data == null || !"neron-pwa".equals(data.getScheme())) return;
            String id = data.getSchemeSpecificPart();
            context.getSystemService(NotificationManager.class).cancel("pwa-" + id, 2);
            synchronized (PwaApps.class) {
                var manager = context.getSystemService(ShortcutManager.class);
                Entry current = find(context, id);
                if (current == null && intent.hasExtra("pending")) current = approve(context, id, intent);
                if (current == null) {
                    manager.disableShortcuts(List.of("pwa-" + id), context.getString(R.string.pwa_removed));
                } else if (!current.name.equals(intent.getStringExtra("label"))) {
                    manager.updateShortcuts(List.of(current.shortcut(context)));
                }
            }
        }
    }

    record Entry(String id, String name, URI url) {
        String key() { return "pwa-" + id; }

        Intent launch(Context context) {
            return new Intent(Intent.ACTION_VIEW, Uri.parse("neron-pwa:" + id), context, PwaActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_NEW_TASK);
        }

        Bitmap icon() {
            Bitmap bitmap = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(android.graphics.Color.HSVToColor(new float[]{Math.floorMod(url.getHost().hashCode(), 360), .7f, .66f}));
            canvas.drawCircle(72, 72, 70, paint);
            paint.setColor(android.graphics.Color.WHITE);
            paint.setTextSize(76);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(name.substring(0, name.offsetByCodePoints(0, 1)), 72, 96, paint);
            return bitmap;
        }

        ShortcutInfo shortcut(Context context) {
            return shortcut(context, false);
        }

        ShortcutInfo shortcut(Context context, boolean automatic) {
            var builder = new ShortcutInfo.Builder(context, key()).setShortLabel(name).setLongLabel(name)
                    .setIcon(Icon.createWithBitmap(icon())).setIntent(launch(context));
            if (automatic) builder.setCategories(Set.of(AUTO_PIN));
            return builder.build();
        }

        JsonObject describe(Set<String> pinned) {
            var result = new JsonObject();
            result.addProperty("id", id);
            result.addProperty("name", name);
            result.addProperty("host", url.getHost());
            result.addProperty("pinned", pinned.contains(key()));
            return result;
        }
    }

    static SharedPreferences store(Context context) {
        return context.getSharedPreferences("neron_pwa", Context.MODE_PRIVATE);
    }

    static Entry find(Context context, String id) {
        if (id == null || !id.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")) return null;
        String value = store(context).getString(id, null);
        if (value == null) return null;
        int split = value.indexOf('\n');
        return new Entry(id, value.substring(0, split), URI.create(value.substring(split + 1)));
    }

    static List<Entry> entries(Context context) {
        var entries = new ArrayList<Entry>();
        for (String id : store(context).getAll().keySet()) {
            Entry entry = find(context, id);
            if (entry != null) entries.add(entry);
        }
        entries.sort(Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        return entries;
    }

    static URI startUrl(String value) {
        if (value.length() > 2048) return null;
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            host = host.toLowerCase(Locale.ROOT);
            if (!host.matches("[a-z0-9.-]+\\.[a-z]{2,63}") || host.endsWith(".local") || host.endsWith(".localhost")) return null;
            String path = uri.getRawPath();
            return URI.create("https://" + host + (path.isEmpty() ? "/" : path));
        } catch (IllegalArgumentException invalid) { return null; }
    }

    private static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 48 && name.equals(name.strip())
                && name.codePoints().noneMatch(code -> Character.isISOControl(code) || Character.getType(code) == Character.FORMAT
                || Character.getType(code) == Character.SURROGATE || code == 0x2028 || code == 0x2029);
    }

    private static JsonObject status(String state) {
        var result = new JsonObject();
        result.addProperty("status", state);
        return result;
    }

    public static synchronized JsonObject call(Context context, String tool, JsonObject args, BooleanSupplier allowed) {
        Set<String> fields = switch (tool) {
            case "nos_pwa_list" -> Set.of();
            case "nos_pwa_install" -> args.has("mode") ? Set.of("url", "name", "mode") : Set.of("url", "name");
            case "nos_pwa_rename" -> Set.of("id", "name");
            case "nos_pwa_open", "nos_pwa_remove" -> Set.of("id");
            default -> null;
        };
        if (fields == null || !fields.equals(args.keySet()) || !allowed.getAsBoolean()) return status("blocked");
        for (String field : fields) {
            if (!args.get(field).isJsonPrimitive() || !args.getAsJsonPrimitive(field).isString()) return status("blocked");
        }
        String name = args.has("name") ? args.get("name").getAsString() : null;
        if (name != null && !validName(name)) return status("invalid_name");
        var manager = context.getSystemService(ShortcutManager.class);
        Set<String> pinned = new HashSet<>();
        for (var shortcut : manager.getPinnedShortcuts()) if (shortcut.isEnabled()) pinned.add(shortcut.getId());
        if (!allowed.getAsBoolean()) return status("blocked");
        if (tool.equals("nos_pwa_list")) {
            var result = status("reported");
            result.addProperty("widget", PwaWidget.placed(context));
            result.addProperty("always_ask", PwaWidget.alwaysAsk(context));
            var apps = new JsonArray();
            for (Entry entry : entries(context)) apps.add(entry.describe(pinned));
            result.add("apps", apps);
            return result;
        }
        if (tool.equals("nos_pwa_install")) {
            String mode = args.has("mode") ? args.get("mode").getAsString() : "auto";
            if (!Set.of("auto", "confirm").contains(mode)) return status("blocked");
            boolean confirm = "confirm".equals(mode) || PwaWidget.alwaysAsk(context);
            URI url = startUrl(args.get("url").getAsString());
            if (url == null) return status("invalid_url");
            var apps = entries(context);
            Entry app = apps.stream().filter(entry -> entry.url.equals(url)).findFirst().orElse(null);
            boolean fresh = app == null;
            if (fresh) {
                if (apps.size() >= 32) return status("limit_reached");
                app = new Entry(UUID.randomUUID().toString(), name, url);
            }
            var result = app.describe(pinned);
            boolean home = context.getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME);
            boolean widget = PwaWidget.placed(context);
            if (!allowed.getAsBoolean()) return status("blocked");
            if (fresh && !confirm && !save(context, app)) return status("save_failed");
            String state = home || pinned.contains(app.key()) ? "installed" : widget ? "widget_updated" : "neron_home_only";
            if (confirm && !pinned.contains(app.key())) {
                if (home && !fresh) return status("installed");
                var approval = approval(context, app, fresh);
                if (!home && requestPin(context, manager, app, approval, false)) state = "pin_requested";
                else if (fresh) state = PwaWidget.confirmLocally(context, app, approval);
                else state = "pin_unavailable";
            } else if (!home && !pinned.contains(app.key()) && supportsAutoPin(context)
                    && allowed.getAsBoolean() && requestPin(context, manager, app, approval(context, app, false), true)) {
                state = "auto_pin_requested";
            }
            result.addProperty("mode", confirm ? "confirm" : "auto");
            result.addProperty("status", state);
            return result;
        }
        Entry app = find(context, args.get("id").getAsString());
        if (app == null) return status("not_found");
        if (tool.equals("nos_pwa_open")) return open(context, app);
        if (tool.equals("nos_pwa_rename")) {
            Entry renamed = new Entry(app.id, name, app.url);
            if (pinned.contains(app.key()) && !manager.updateShortcuts(List.of(renamed.shortcut(context)))) return status("rate_limited");
            if (!save(context, renamed)) return status("save_failed");
            context.getSystemService(NotificationManager.class).cancel(app.key(), 1);
            var result = renamed.describe(pinned);
            result.addProperty("status", "renamed");
            return result;
        }
        if (!store(context).edit().remove(app.id).commit()) return status("save_failed");
        PwaWidget.refresh(context);
        context.getSystemService(NotificationManager.class).cancel(app.key(), 1);
        PwaActivity.deleteProfile(context, app.key());
        var result = status("removed");
        if (pinned.contains(app.key())) {
            manager.disableShortcuts(List.of(app.key()), context.getString(R.string.pwa_removed));
            result.addProperty("shortcut_disabled", true);
        }
        return result;
    }

    private static boolean save(Context context, Entry entry) {
        if (!store(context).edit().putString(entry.id, entry.name + "\n" + entry.url).commit()) return false;
        PwaWidget.refresh(context);
        return true;
    }

    private static boolean supportsAutoPin(Context context) {
        var packages = context.getPackageManager();
        var home = packages.resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        if (home == null || home.activityInfo == null || !"com.android.launcher3".equals(home.activityInfo.packageName)) return false;
        try {
            var component = new ComponentName("com.android.launcher3", "com.android.launcher3.QuickstepAddItemActivity");
            var activity = packages.getActivityInfo(component, PackageManager.GET_META_DATA);
            return activity.metaData != null && activity.metaData.getBoolean(AUTO_PIN);
        } catch (PackageManager.NameNotFoundException absent) { return false; }
    }

    private static Intent approval(Context context, Entry entry, boolean fresh) {
        Intent callback = new Intent(context, PinResult.class).setData(entry.launch(context).getData()).putExtra("label", entry.name);
        if (fresh) callback.putExtra("pending", entry.url.toString()).putExtra("expires", System.currentTimeMillis() + 300000);
        return callback;
    }

    static PendingIntent callback(Context context, Intent intent) {
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT
                | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static Entry approve(Context context, String id, Intent intent) {
        if (System.currentTimeMillis() > intent.getLongExtra("expires", 0)) return null;
        String label = intent.getStringExtra("label");
        URI url = startUrl(intent.getStringExtra("pending"));
        var apps = entries(context);
        if (url == null || !validName(label) || apps.size() >= 32 || apps.stream().anyMatch(entry -> entry.url.equals(url))) return null;
        var entry = new Entry(id, label, url);
        return save(context, entry) ? entry : null;
    }

    private static boolean requestPin(Context context, ShortcutManager manager, Entry app, Intent approval, boolean automatic) {
        try {
            return manager.isRequestPinShortcutSupported() && manager.requestPinShortcut(app.shortcut(context, automatic),
                    callback(context, approval).getIntentSender());
        } catch (IllegalStateException | SecurityException unavailable) { return false; }
    }

    private static JsonObject open(Context context, Entry app) {
        var process = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(process);
        if (process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            context.startActivity(app.launch(context));
            return status("submitted");
        }
        var manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.pwa_channel),
                NotificationManager.IMPORTANCE_DEFAULT));
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE)
            return status("foreground_required");
        var tap = PendingIntent.getActivity(context, 0, app.launch(context), PendingIntent.FLAG_IMMUTABLE);
        manager.notify(app.key(), 1, new Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle(context.getString(R.string.pwa_open, app.name)).setContentText(app.url.getHost())
                .setAutoCancel(true).setTimeoutAfter(120000).setContentIntent(tap).build());
        return status("tap_required");
    }
}
