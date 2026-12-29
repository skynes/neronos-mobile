package com.f2p.neron.classes.device;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class OtaProofProvider extends ContentProvider {
    private static final String UPDATER = "org.lineageos.updater";
    private static final java.util.concurrent.ExecutorService REQUESTS = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.ExecutorService DOWNLOADS = java.util.concurrent.Executors.newFixedThreadPool(2);
    private static final Semaphore SLOTS = new Semaphore(2);

    @Override public boolean onCreate() { return true; }

    private android.content.Context trustedCaller() {
        var context = getContext();
        if (context == null
                || !"husky".equals(Build.DEVICE) || !UpdateChannel.supportsOta(Build.HOST)
                || !UPDATER.equals(getCallingPackage())) {
            throw new SecurityException();
        }
        context.enforceCallingPermission("android.permission.RECOVERY", "System Updater required");
        var manager = context.getPackageManager();
        try {
            var updater = manager.getApplicationInfo(UPDATER, 0);
            String[] packages = manager.getPackagesForUid(updater.uid);
            if (updater.uid != Binder.getCallingUid() || packages == null || packages.length != 1
                    || (updater.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != ApplicationInfo.FLAG_SYSTEM
                    || manager.checkSignatures(UPDATER, "android") != PackageManager.SIGNATURE_MATCH) {
                throw new SecurityException();
            }
        } catch (PackageManager.NameNotFoundException missing) { throw new SecurityException(); }
        return context;
    }

    @Override public Bundle call(String method, String resource, Bundle extras) {
        var context = trustedCaller();
        if (!"ota-public-v1".equals(method) || extras != null || resource == null
                || !resource.matches("ota/(feed|[0-9a-f]{64}\\.zip)")) throw new SecurityException();
        var task = REQUESTS.submit(() -> {
            var reply = new Bundle();
            var request = OsUpdates.prepare(context, false);
            reply.putString("inventory", request.inventory());
            reply.putString("origin", request.origin());
            reply.putBoolean("sealed", OsReplica.select(context, request) != null);
            return reply;
        });
        try {
            return task.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
            return null;
        } finally { task.cancel(true); }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        var context = trustedCaller();
        if (!"r".equals(mode) || !uri.toString().matches("content://net\\.skynes\\.neronos\\.ota/sealed/(feed|[a-f0-9]{64}/[1-9][0-9]{0,9}/(?:0|[1-9][0-9]{0,9}))")) {
            throw new SecurityException();
        }
        var parts = uri.getPathSegments();
        var artifact = parts.size() == 2 ? null : new SealedUpdateStream.Artifact("ota", parts.get(1),
                Long.parseLong(parts.get(2)), Long.parseLong(parts.get(3)));
        if (!SLOTS.tryAcquire()) throw new FileNotFoundException();
        try {
            var pipe = ParcelFileDescriptor.createReliablePipe();
            try {
                DOWNLOADS.execute(() -> {
                    var output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
                    try {
                        var replica = OsReplica.select(context, OsUpdates.prepare(context, false));
                        if (replica == null) throw new IOException();
                        if (artifact == null) {
                            var feed = replica.feed(context, false);
                            try {
                                if (feed.getResponseCode() != 200) throw new IOException();
                                try (var input = feed.getInputStream()) {
                                    byte[] body = input.readNBytes(65537);
                                    if (body.length == 0 || body.length > 65536) throw new IOException();
                                    output.write(body);
                                }
                            } finally { feed.disconnect(); }
                        } else {
                            try (var input = replica.download(context, artifact)) { input.transferTo(output); }
                        }
                    } catch (Exception unavailable) {
                        try { pipe[1].closeWithError("Update unavailable"); } catch (IOException ignored) {}
                    } finally {
                        try { output.close(); } catch (IOException ignored) {}
                        SLOTS.release();
                    }
                });
                return pipe[0];
            } catch (RuntimeException unavailable) {
                try { pipe[0].close(); } finally { pipe[1].close(); }
                throw unavailable;
            }
        } catch (IOException | RuntimeException unavailable) {
            SLOTS.release();
            throw new FileNotFoundException();
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { throw new SecurityException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new SecurityException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new SecurityException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new SecurityException(); }
}
