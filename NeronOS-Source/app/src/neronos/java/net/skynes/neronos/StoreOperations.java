package net.skynes.neronos;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import com.f2p.neron.R;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class StoreOperations {
    static final AppSearch CATALOG = new AppSearch(AppSearch::read);
    private static final String HISTORY = "store_install_requests";
    private static final LinkedHashMap<String, Candidate> candidates = new LinkedHashMap<>();
    private record Candidate(AppSearch.Item item, long created, String scope) {}

    static synchronized String remember(AppSearch.Item item) {
        return remember(item, null);
    }

    private static synchronized String remember(AppSearch.Item item, String scope) {
        while (candidates.size() >= 96) candidates.remove(candidates.keySet().iterator().next());
        String id = UUID.randomUUID().toString();
        candidates.put(id, new Candidate(item, System.nanoTime(), scope));
        return id;
    }

    static synchronized AppSearch.Item take(String id) throws IOException {
        return take(id, null);
    }

    static synchronized AppSearch.Item take(String id, String scope) throws IOException {
        Candidate candidate = candidates.get(id);
        if (candidate == null || !java.util.Objects.equals(candidate.scope(), scope)) throw new IOException();
        candidates.remove(id);
        if (System.nanoTime() - candidate.created() > 300_000_000_000L) throw new IOException("Expired candidate");
        return candidate.item();
    }

    static JsonObject search(AppSearch.Query query) throws InterruptedException {
        return search(query, null);
    }

    static JsonObject search(AppSearch.Query query, String scope) throws InterruptedException {
        var found = scope == null ? CATALOG.search(query) : CATALOG.search(query, 3500);
        var result = new JsonObject();
        var items = new JsonArray();
        for (var item : found.items()) {
            var row = new JsonObject();
            row.addProperty("candidate_ref", remember(item, scope));
            if (scope != null) row.addProperty("downloadable", item.backgroundApk());
            row.addProperty("source", item.source());
            row.addProperty("title", item.title());
            row.addProperty("route", item.route().name().toLowerCase(java.util.Locale.ROOT));
            if (item.packageName() != null) row.addProperty("package", item.packageName());
            if (item.route() == AppSearch.Route.GITHUB) row.addProperty("repository", item.location());
            items.add(row);
        }
        result.add("items", items);
        var failed = new JsonArray();
        found.unavailable().forEach(failed::add);
        result.add("unavailable", failed);
        return result;
    }

    static void waitForStore(Context context, String id, String store, String target) {
        if (AppSearch.gallerySearch(store, target)) update(context, id, "", "external_search");
        else update(context, id, target, ApkRequest.GALLERY.equals(store) ? "waiting_appgallery" : "waiting_store");
    }

    static synchronized void update(Context context, String id, String name, String state) {
        if (id == null || name == null) return;
        var prefs = context.getSharedPreferences(HISTORY, Context.MODE_PRIVATE);
        var entry = new JsonObject();
        entry.addProperty("request_id", id);
        entry.addProperty("package", name);
        entry.addProperty("state", state);
        entry.addProperty("time", System.currentTimeMillis());
        var editor = prefs.edit();
        var entries = prefs.getAll();
        if (!entries.containsKey(id) && entries.size() >= 32) {
            entries.entrySet().stream().min(Comparator.comparingLong(value -> JsonParser.parseString(
                    value.getValue().toString()).getAsJsonObject().get("time").getAsLong())).ifPresent(old -> editor.remove(old.getKey()));
        }
        editor.putString(id, entry.toString()).apply();
    }

    static synchronized void cancelDownload(Context context, String id) {
        try {
            var entry = status(context, id);
            if ("downloading".equals(entry.get("state").getAsString())) {
                update(context, id, entry.get("package").getAsString(), "cancelled");
            }
        } catch (IOException missing) { }
    }

    static synchronized JsonObject status(Context context, String id) throws IOException {
        var raw = context.getSharedPreferences(HISTORY, Context.MODE_PRIVATE).getString(id, null);
        if (raw == null) throw new IOException("Unknown installation");
        var entry = JsonParser.parseString(raw).getAsJsonObject();
        long age = System.currentTimeMillis() - entry.remove("time").getAsLong();
        String name = entry.get("package").getAsString();
        String state = entry.get("state").getAsString();
        if (state.equals("downloading") || state.equals("pending_confirmation") || state.equals("submitted") || state.equals("waiting_store") || state.equals("waiting_appgallery")) {
            if (age < 0 || age > 1800000) {
                entry.addProperty("state", "expired");
            } else if (state.equals("waiting_store") || state.equals("waiting_appgallery")) {
                try {
                    var pm = context.getPackageManager();
                    var info = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES);
                    String installer = state.equals("waiting_store") ? ApkRequest.STORE : ApkRequest.GALLERY;
                    if (installer.equals(pm.getInstallSourceInfo(name).getInstallingPackageName())
                            && !AppPackageOperations.digests(info).isEmpty() && info.getLongVersionCode() > 0) {
                        update(context, id, name, "installed");
                        entry.addProperty("state", "installed");
                        AppOperationJournal.record(context, "install", name, "done", installer + " " + info.getLongVersionCode());
                    }
                } catch (PackageManager.NameNotFoundException | SecurityException unavailable) { }
            }
        }
        return entry;
    }

    static int install(Activity activity, AppSearch.Item item, String id, BooleanSupplier active) {
        try {
            if (!active.getAsBoolean() || !activity.hasWindowFocus()) throw new IOException();
            if (item.packageName() != null) {
                try {
                    var info = activity.getPackageManager().getPackageInfo(item.packageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                    if (!AppPackageOperations.digests(info).isEmpty()) {
                        update(activity, id, item.packageName(), "already_installed");
                        return R.string.store_already;
                    }
                } catch (PackageManager.NameNotFoundException absent) { }
            }
            if (item.route() == AppSearch.Route.WEB && item.requiredStore() == null) {
                if (item.source().equals("appgallery")) {
                    String address = "market://search?q=" + Uri.encode(item.title());
                    var market = new Intent(Intent.ACTION_VIEW, Uri.parse(address)).setPackage(ApkRequest.GALLERY);
                    if (market.resolveActivity(activity.getPackageManager()) != null) {
                        activity.startActivity(market);
                        update(activity, id, "", "external_search");
                        return R.string.store_external;
                    }
                }
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(item.location())));
                update(activity, id, "", "external_search");
                return R.string.store_external;
            }
            var request = CATALOG.resolve(item);
            return AgentInstaller.run(activity, request, null, null, active, id);
        } catch (RuntimeException | IOException error) {
            update(activity, id, item.packageName() == null ? "" : item.packageName(), "failed");
            return R.string.apk_failed;
        }
    }
}
