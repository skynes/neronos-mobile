package net.skynes.neronos;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import com.f2p.neron.R;
import net.skynes.neronos.bridge.INeronSystemV2;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

final class AgentInstaller {
    private static boolean requiresConfirmation(Context context) throws PackageManager.NameNotFoundException {
        var pm = context.getPackageManager();
        String system = net.skynes.neronos.bridge.BridgePolicy.SYSTEM;
        var info = pm.getPackageInfo(system, 0);
        if (pm.checkSignatures(context.getPackageName(), system) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Untrusted NeronSystem");
        }
        return info.getLongVersionCode() == 3 || pm.checkPermission(android.Manifest.permission.INSTALL_PACKAGES,
                system) != PackageManager.PERMISSION_GRANTED;
    }

    static boolean needsSourcePermission(Context context) {
        try {
            return !context.getPackageManager().canRequestPackageInstalls()
                    && (requiresConfirmation(context) || automatic());
        } catch (PackageManager.NameNotFoundException | SecurityException missing) {
            return false;
        }
    }

    static boolean submit(Context context, File copy, String name, String digest, Intent result) throws Exception {
        return submit(context, copy, name, digest, result, null, () -> true);
    }

    private static boolean submit(Context context, File copy, String name, String digest, Intent result,
                                  INeronSystemV2 background, java.util.function.BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) throw new IOException();
        if (requiresConfirmation(context) || ApkRequest.ALIPAY.equals(name)) {
            if (background != null) throw new IOException("Automatic installation unavailable");
            AppPackageOperations.confirmInstall(context, copy, name, result, () -> {
                if (!active.getAsBoolean()) throw new IOException();
            });
            return false;
        }
        var callback = PendingIntent.getBroadcast(context, 0, result, PendingIntent.FLAG_MUTABLE);
        try (var descriptor = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)) {
            SystemLink.ServiceCall<Boolean> install = service -> submitBound(service, descriptor, name, digest, callback,
                    background != null, context.getPackageManager()::canRequestPackageInstalls, active);
            Boolean submitted = background == null ? SystemLink.INSTANCE.withService(install) : install.invoke(background);
            if (submitted == null) {
                callback.cancel();
                throw new IOException("external installer rejected APK");
            }
            return submitted;
        }
    }

    static Boolean submitBound(INeronSystemV2 service, ParcelFileDescriptor descriptor, String name, String digest,
                               PendingIntent callback, boolean background, java.util.function.BooleanSupplier sourceAllowed,
                               java.util.function.BooleanSupplier active) throws android.os.RemoteException {
        boolean automatic = service.automaticApkInstall();
        if (automatic && !sourceAllowed.getAsBoolean()) return null;
        if ((background && !automatic) || Thread.currentThread().isInterrupted() || !active.getAsBoolean()) return null;
        if (!service.installExternalApk(descriptor, name, digest, callback, automatic)) return null;
        return automatic;
    }

    static boolean submitPeer(Context context, File copy, String name, String digest, Intent result,
                              java.util.function.BooleanSupplier active) throws Exception {
        return submit(context, copy, name, digest, result, null, active);
    }

    static boolean automatic() {
        try {
            var service = SystemLink.INSTANCE.operations();
            return service != null && service.automaticApkInstall();
        } catch (android.os.RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    static void openStore(Context context, String store, String target, String title) {
        String prefix = AppSearch.gallerySearch(store, target) ? "market://search?q="
                : ApkRequest.GALLERY.equals(store) ? "market://details?id=" : "rustore://apps.rustore.ru/app/";
        var card = new Intent(Intent.ACTION_VIEW, Uri.parse(prefix + Uri.encode(target)))
                .setPackage(store).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        StoreAssistant.request(store, target, title);
        try { context.startActivity(card); }
        catch (RuntimeException error) { StoreAssistant.cancel(); throw error; }
    }

    static int run(Activity activity, ApkRequest request, Uri local, String selectedDigest,
                   java.util.function.BooleanSupplier active) {
        return run(activity, request, local, selectedDigest, active, UUID.randomUUID().toString());
    }

    static int run(Activity activity, ApkRequest request, Uri local, String selectedDigest,
                   java.util.function.BooleanSupplier active, String id) {
        return install(activity, request, local, selectedDigest, active, id, null);
    }

    static void runBackground(Context context, ApkRequest request, String id, INeronSystemV2 service) throws IOException {
        if (service == null || request.target() != null || request.expected() == null) throw new IOException();
        install(context, request, null, null, () -> !Thread.currentThread().isInterrupted(), id, service);
    }

    private static int install(Context context, ApkRequest request, Uri local, String selectedDigest,
                               java.util.function.BooleanSupplier active, String id, INeronSystemV2 background) {
        File copy = null;
        String name = request != null && request.expected() != null ? request.expected() : "";
        try {
            var pm = context.getPackageManager();
            String target = request == null ? null : request.target();
            if (!active.getAsBoolean()) throw new IOException();
            if (target != null && pm.getLaunchIntentForPackage(request.expected()) != null) {
                openStore(context, request.expected(), target, request.title());
                StoreOperations.waitForStore(context, id, request.expected(), target);
                return R.string.apk_card;
            }
            copy = local != null ? AppPackageOperations.copyToCache(context, local) : download(context, request);
            var candidate = pm.getPackageArchiveInfo(copy.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (candidate == null || candidate.applicationInfo == null || AppPackageOperations.digests(candidate).isEmpty()) {
                throw new IOException();
            }
            name = candidate.packageName;
            if (request != null && !request.acceptsSigners(AppPackageOperations.digests(candidate))) throw new IOException();
            if (request != null && request.expected() != null && !name.equals(request.expected())) throw new IOException();
            if (AppPackageOperations.versionIssue(pm, candidate) != null) throw new IOException();
            String digest = AppPackageOperations.digest(copy);
            if (request != null && request.digest() != null && !digest.equals(request.digest())) throw new IOException();
            if (local != null && !digest.equals(selectedDigest) || !active.getAsBoolean()) throw new IOException();
            if (Thread.currentThread().isInterrupted() || background == null && (!(context instanceof Activity activity)
                    || activity.isFinishing() || activity.isDestroyed() || local == null && !activity.hasWindowFocus())) throw new IOException();
            var result = new Intent(context, AppInstallResultReceiver.class)
                    .setAction(id).setPackage(context.getPackageName())
                    .putExtra(AppInstallResultReceiver.EXTRA_PACKAGE, name)
                    .putExtra("version", candidate.getLongVersionCode())
                    .putExtra("signers", String.join(",", AppPackageOperations.digests(candidate)))
                    .putExtra("storeTitle", request == null ? null : request.title())
                    .putExtra("storeTarget", target == null ? "" : target);
            StoreOperations.update(context, id, target == null ? name : target, "submitted");
            boolean automatic = submit(context, copy, name, digest, result, background, active);
            AppOperationJournal.record(context, "install", name, "requested", automatic ? "Full Access" : "Ask");
            return R.string.apk_submitted;
        } catch (Exception unavailable) {
            if (background != null && Thread.currentThread().isInterrupted()) {
                StoreOperations.cancelDownload(context, id);
                return R.string.talk_cancelled;
            }
            StoreOperations.update(context, id, name, "failed");
            AppOperationJournal.record(context, "install", name, "rejected", "external APK unavailable");
            return R.string.apk_failed;
        } finally {
            if (copy != null) copy.delete();
        }
    }

    static File download(Context context, ApkRequest request) throws IOException {
        String address = request.address();
        boolean resolving = address == null;
        if (resolving) address = "https://www.rustore.ru/instruction";
        for (int attempt = 0; attempt < 7 && ApkRequest.secure(address); attempt++) {
            var uri = URI.create(address);
            var connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    address = uri.resolve(connection.getHeaderField("Location")).toString();
                    continue;
                }
                if (status != 200) throw new IOException();
                try (var stream = connection.getInputStream()) {
                    if (!resolving) return AppPackageOperations.copyToCache(context, stream);
                    address = ApkRequest.release(new String(stream.readNBytes(2097152), StandardCharsets.UTF_8));
                    resolving = false;
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException();
    }
}
