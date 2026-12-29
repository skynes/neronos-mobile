package net.skynes.neronos;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.os.UserHandle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The user-visible application catalog. It deliberately contains only launcher-visible
 * activities; hidden packages are not presented as if they were launchable applications.
 */
public final class AppCatalog {
    enum Origin { SYSTEM, UPDATED_SYSTEM, USER }

    public record Entry(String packageName, String activityName, String label, Origin origin, boolean enabled) {
        ComponentName component() { return new ComponentName(packageName, activityName); }

        String displayLabel() { return label + " · " + packageName; }
    }

    private AppCatalog() {}

    public static List<Entry> load(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, Entry> unique = new LinkedHashMap<>();
        try {
            LauncherApps launcher = context.getSystemService(LauncherApps.class);
            if (launcher != null) {
                UserHandle user = android.os.Process.myUserHandle();
                for (LauncherActivityInfo info : launcher.getActivityList(null, user)) {
                    ApplicationInfo app = info.getApplicationInfo();
                    if (app == null || !app.enabled) continue;
                    ComponentName component = info.getComponentName();
                    add(unique, app, component.getClassName(), String.valueOf(info.getLabel()), pm);
                }
            }
        } catch (RuntimeException unavailable) {
            // A restricted profile or an old launcher can reject LauncherApps. The PM
            // query below is still a supported, visible fallback.
            unique.clear();
        }
        if (unique.isEmpty()) {
            try {
                var query = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                        .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
                for (var resolve : pm.queryIntentActivities(query, PackageManager.MATCH_ALL)) {
                    ActivityInfo activity = resolve.activityInfo;
                    if (activity == null || activity.applicationInfo == null || !activity.exported) continue;
                    add(unique, activity.applicationInfo, activity.name,
                            String.valueOf(resolve.loadLabel(pm)), pm);
                }
            } catch (RuntimeException unavailable) {
                unique.clear();
            }
        }
        List<Entry> result = new ArrayList<>(unique.values());
        result.sort(Comparator.comparing((Entry e) -> e.label().toLowerCase(Locale.ROOT))
                .thenComparing(Entry::packageName));
        return result;
    }

    private static void add(Map<String, Entry> unique, ApplicationInfo app, String activity,
                            String label, PackageManager pm) {
        if (app.packageName == null || activity == null || !app.enabled) return;
        String cleanLabel = cleanLabel(label, app, pm);
        Origin origin = (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                ? Origin.UPDATED_SYSTEM
                : (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? Origin.SYSTEM : Origin.USER;
        unique.putIfAbsent(app.packageName, new Entry(app.packageName, activity, cleanLabel, origin, app.enabled));
    }

    public static boolean matches(Entry entry, String query) {
        if (entry == null) return false;
        String needle = cleanQuery(query);
        return needle.isEmpty()
                || entry.label().toLowerCase(Locale.ROOT).contains(needle)
                || entry.packageName().toLowerCase(Locale.ROOT).contains(needle);
    }

    static String cleanQuery(String query) {
        return query == null ? "" : query.replaceAll("[\\p{Cc}\\p{Cf}]", " ")
                .trim().toLowerCase(Locale.ROOT);
    }

    static String cleanLabel(String label, ApplicationInfo app, PackageManager pm) {
        String clean = label == null ? "" : label.replaceAll("[\\p{Cc}\\p{Cf}]", " ")
                .trim();
        if (clean.isEmpty() && app != null) {
            CharSequence fallback = app.loadLabel(pm);
            clean = fallback == null ? "" : fallback.toString();
        }
        return clean.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
    }

    static String originLabel(Origin origin) {
        return switch (origin) {
            case SYSTEM -> "system";
            case UPDATED_SYSTEM -> "updated system";
            case USER -> "user";
        };
    }
}


