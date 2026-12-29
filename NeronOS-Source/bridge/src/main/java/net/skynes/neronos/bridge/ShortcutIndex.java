package net.skynes.neronos.bridge;

import android.content.pm.LauncherApps;
import android.os.Process;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

public final class ShortcutIndex {
    public static final int PAGE = 12;
    public static final String BROKER = "broker.";
    private static final int FLAGS = LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
            | LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC | LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
            | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED_BY_ANY_LAUNCHER;
    record Row(String token, String app, String label, String rawId) {}

    private ShortcutIndex() {}

    static Row row(String app, String rawId, long changed, String title, boolean broker) {
        String label = title.replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        if (label.isEmpty()) label = app;
        String key = app.length() + ":" + app + rawId.length() + ":" + rawId + ":" + changed + ":" + label;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            String token = (broker ? BROKER : "android.") + Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            return new Row(token, app, label.substring(0, label.offsetByCodePoints(0, Math.min(80, label.codePointCount(0, label.length())))), rawId);
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static List<Row> rows(LauncherApps launcher, boolean broker) {
        if (launcher == null || !launcher.hasShortcutHostPermission()) return null;
        var user = Process.myUserHandle();
        var found = launcher.getShortcuts(new LauncherApps.ShortcutQuery().setQueryFlags(FLAGS), user);
        if (found == null) return null;
        var rows = new ArrayList<Row>();
        for (var item : found) {
            if (!item.isEnabled() || !user.equals(item.getUserHandle())) continue;
            var label = item.getShortLabel();
            rows.add(row(item.getPackage(), item.getId(), item.getLastChangedTimestamp(), label == null ? "" : label.toString(), broker));
        }
        return rows;
    }

    public static String[] list(LauncherApps launcher, String query, int offset, boolean broker) {
        if (query == null || query.length() > 80 || offset < 0 || offset > 100000) return null;
        var rows = rows(launcher, broker);
        return rows == null ? null : page(rows, query, offset);
    }

    static String[] page(List<Row> rows, String query, int offset) {
        String filter = query.strip().toLowerCase(Locale.ROOT);
        return rows.stream().filter(item -> (item.app + " " + item.label + " " + item.token).toLowerCase(Locale.ROOT).contains(filter))
                .sorted(Comparator.comparing(Row::app).thenComparing(Row::token)).skip(offset).limit(PAGE + 1)
                .flatMap(item -> java.util.stream.Stream.of(item.token, item.app, item.label)).toArray(String[]::new);
    }

    public static boolean start(LauncherApps launcher, String token, boolean broker, BooleanSupplier allowed) {
        if (token == null || !token.matches(broker ? "broker\\.[a-zA-Z0-9_-]{43}" : "android\\.[a-zA-Z0-9_-]{43}")) return false;
        var rows = rows(launcher, broker);
        if (rows == null) return false;
        for (var item : rows) {
            if (!item.token.equals(token)) continue;
            if (!allowed.getAsBoolean()) return false;
            launcher.startShortcut(item.app, item.rawId, null, null, Process.myUserHandle());
            return true;
        }
        return false;
    }
}
