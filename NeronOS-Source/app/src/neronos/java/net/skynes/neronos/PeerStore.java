package net.skynes.neronos;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class PeerStore {
    private static final String WAIMAI = "com.sankuai.meituan.takeoutnew";
    private static final String WAIMAI_SIGNER = "73a611c3a01dc6e11388873daeee1e556ad9e5768e5c222055f508a24c3a8215";
    private static final LinkedHashMap<String, PeerStore> requests = new LinkedHashMap<>();
    private static final java.util.concurrent.ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final String id = UUID.randomUUID().toString();
    private final String scope;
    private final AppSearch.Item item;
    private final long expires = SystemClock.elapsedRealtime() + 600000;
    private File apk;
    private String digest, signers;
    private long version;
    private boolean downloading = true;

    private PeerStore(String scope, AppSearch.Item item) {
        this.scope = scope;
        this.item = item;
    }

    private static JsonObject state(String status) {
        var result = new JsonObject();
        result.addProperty("status", status);
        return result;
    }

    public static JsonObject call(Context context, String scope, String name, JsonObject args, BooleanSupplier active) {
        if (!active.getAsBoolean()) return state("blocked");
        Context app = context.getApplicationContext();
        try {
            if (name.equals("nos_store_sources")) {
                var result = new JsonObject();
                var sources = new JsonArray();
                AppSearch.SOURCES.forEach(sources::add);
                result.add("sources", sources);
                return result;
            }
            if (name.equals("nos_store_search")) {
                var query = new AppSearch.Query(args.get("query").getAsString(), args.get("source").getAsString(), false);
                return StoreOperations.search(query, scope);
            }
            if (name.equals("nos_store_download")) return start(app, scope, args.get("candidate_ref").getAsString(), active);
            PeerStore request;
            synchronized (requests) { request = requests.get(args.get("request_id").getAsString()); }
            if (request == null || !request.scope.equals(scope)) return state("unknown");
            if (name.equals("nos_store_app_install")) request.install(app, active);
            return request.status(app);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return state("cancelled");
        } catch (IOException | RuntimeException invalid) { return state("blocked"); }
    }

    private static JsonObject start(Context app, String scope, String ref, BooleanSupplier active) throws IOException {
        synchronized (requests) {
            for (var previous : requests.values()) if (previous.staging()) return state("busy");
            var item = StoreOperations.take(ref, scope);
            if (!item.backgroundApk() || item.packageName().startsWith("net.skynes.neronos")) return state("unsupported");
            var request = new PeerStore(scope, item);
            while (requests.size() >= 32) requests.remove(requests.keySet().iterator().next());
            requests.put(request.id, request);
            StoreOperations.update(app, request.id, item.packageName(), "downloading");
            worker.execute(() -> request.download(app, active));
            worker.schedule(() -> request.expire(app), 10, TimeUnit.MINUTES);
            return request.status(app);
        }
    }

    private synchronized boolean staging() { return downloading || apk != null; }

    private synchronized void expire(Context app) {
        if (apk == null) return;
        apk.delete();
        apk = null;
        StoreOperations.update(app, id, item.packageName(), "expired");
    }

    private void download(Context app, BooleanSupplier active) {
        File copy = null;
        try {
            var request = StoreOperations.CATALOG.resolve(item);
            if (!item.packageName().equals(request.expected()) || request.target() != null || !active.getAsBoolean()) throw new IOException();
            copy = AgentInstaller.download(app, request);
            var pm = app.getPackageManager();
            var info = pm.getPackageArchiveInfo(copy.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (info == null || info.applicationInfo == null || !item.packageName().equals(info.packageName)
                    || info.getLongVersionCode() <= 0 || AppPackageOperations.digests(info).isEmpty()) throw new IOException();
            String hash = AppPackageOperations.digest(copy);
            if (!request.acceptsSigners(AppPackageOperations.digests(info))) throw new IOException();
            String certificates = String.join(",", AppPackageOperations.digests(info));
            if (request.digest() != null && !hash.equals(request.digest())
                    || WAIMAI.equals(info.packageName) && !WAIMAI_SIGNER.equals(certificates)) throw new IOException();
            try {
                pm.getPackageInfo(info.packageName, 0);
                if (!AppPackageOperations.sameSigner(pm, info.packageName, info)) throw new IOException();
            } catch (PackageManager.NameNotFoundException absent) { }
            synchronized (this) {
                if (!active.getAsBoolean() || SystemClock.elapsedRealtime() >= expires) throw new IOException();
                digest = hash;
                version = info.getLongVersionCode();
                signers = certificates;
                apk = copy;
                copy = null;
                StoreOperations.update(app, id, item.packageName(), "downloaded");
            }
        } catch (Exception failure) {
            StoreOperations.update(app, id, item.packageName(), "failed");
        } finally {
            if (copy != null) copy.delete();
            synchronized (this) { downloading = false; }
        }
    }

    private synchronized void install(Context app, BooleanSupplier active) {
        if (apk == null) return;
        if (SystemClock.elapsedRealtime() >= expires) { expire(app); return; }
        String name = item.packageName();
        try {
            var pm = app.getPackageManager();
            if (!active.getAsBoolean() || !digest.equals(AppPackageOperations.digest(apk))) throw new IOException();
            try {
                PackageInfo installed = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES);
                if (!signers.equals(String.join(",", AppPackageOperations.digests(installed)))) throw new IOException();
                if (installed.getLongVersionCode() >= version) {
                    StoreOperations.update(app, id, name, "already_installed");
                    return;
                }
            } catch (PackageManager.NameNotFoundException absent) { }
            if (AgentInstaller.needsSourcePermission(app)) {
                StoreOperations.update(app, id, name, "permission_denied");
                return;
            }
            var callback = new Intent(app, AppInstallResultReceiver.class).setAction(id).setPackage(app.getPackageName())
                    .putExtra(AppInstallResultReceiver.EXTRA_PACKAGE, name).putExtra("version", version)
                    .putExtra("signers", signers).putExtra("peerStore", true);
            if (!active.getAsBoolean()) throw new IOException();
            StoreOperations.update(app, id, name, "submitted");
            boolean automatic = AgentInstaller.submitPeer(app, apk, name, digest, callback, active);
            AppOperationJournal.record(app, "install", name, "requested", automatic ? "Full Access" : "Ask");
        } catch (Exception failed) {
            StoreOperations.update(app, id, name, "failed");
        } finally {
            apk.delete();
            apk = null;
        }
    }

    private synchronized JsonObject status(Context app) throws IOException {
        if (SystemClock.elapsedRealtime() >= expires) expire(app);
        var data = StoreOperations.status(app, id);
        if (digest != null) {
            data.addProperty("version_code", version);
            data.addProperty("sha256", digest);
            data.addProperty("signers", signers);
        }
        String phase = data.get("state").getAsString();
        var result = state(phase.equals("installed") ? "done" : phase);
        result.add("data", data);
        return result;
    }
}
