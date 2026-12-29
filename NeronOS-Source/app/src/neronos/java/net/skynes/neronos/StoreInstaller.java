package net.skynes.neronos;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

/** Downloads one reviewed store APK and submits it to the existing external installer policy. */
final class StoreInstaller {
    private static final int MAX_REDIRECTS = 7;
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 30000;

    private StoreInstaller() {}

    static StoreCatalog.Entry submit(Context context, String id, String requestId) throws Exception {
        StoreCatalog.Entry store = StoreCatalog.get(id);
        if (store == null || !store.installable()) throw new IOException("store is not installable");
        if (store.packageName().isBlank()) throw new IOException("store package is missing");
        File copy = download(context, store);
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo candidate = pm.getPackageArchiveInfo(copy.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            if (candidate == null || candidate.applicationInfo == null
                    || !store.packageName().equals(candidate.packageName) || AppPackageOperations.digests(candidate).isEmpty()) {
                throw new SecurityException("unexpected store package");
            }
            String versionIssue = AppPackageOperations.versionIssue(pm, candidate);
            if (versionIssue != null) throw new IllegalArgumentException(versionIssue);
            String digest = AppPackageOperations.digest(copy);
            Intent result = new Intent(context, AppInstallResultReceiver.class)
                    .setAction(requestId).setPackage(context.getPackageName())
                    .putExtra(AppInstallResultReceiver.EXTRA_PACKAGE, candidate.packageName)
                    .putExtra("version", candidate.getLongVersionCode())
                    .putExtra("signers", String.join(",", AppPackageOperations.digests(candidate)));
            StoreOperations.update(context, requestId, candidate.packageName, "submitted");
            boolean automatic;
            try {
                automatic = AgentInstaller.submit(context, copy, candidate.packageName, digest, result);
            } catch (Exception failure) {
                StoreOperations.update(context, requestId, candidate.packageName, "failed");
                throw failure;
            }
            AppOperationJournal.record(context, "install", candidate.packageName, "requested",
                    automatic ? "store catalog / Full Access" : "store catalog / Ask");
            return store;
        } finally {
            copy.delete();
        }
    }

    private static File download(Context context, StoreCatalog.Entry store) throws IOException {
        String address = store.apkUrl();
        boolean resolvePage = "rustore_instruction".equals(store.resolver());
        if (resolvePage) address = store.sourceUrl();
        for (int attempt = 0; attempt < MAX_REDIRECTS && ApkRequest.secure(address); attempt++) {
            URI uri = URI.create(address);
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "NeronOS Store Installer");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) throw new IOException("redirect without location");
                    address = uri.resolve(location).toString();
                    continue;
                }
                if (status != HttpsURLConnection.HTTP_OK) throw new IOException("download HTTP " + status);
                if (resolvePage) {
                    String html = new String(connection.getInputStream().readNBytes(2 * 1024 * 1024),
                            StandardCharsets.UTF_8);
                    address = ApkRequest.release(html);
                    resolvePage = false;
                    continue;
                }
                return AppPackageOperations.copyToCache(context, connection.getInputStream());
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("store APK URL unavailable");
    }
}
