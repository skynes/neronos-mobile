package net.skynes.neronos.system;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import net.skynes.neronos.bridge.ApkRelease;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.INeronSystemV2;
import net.skynes.neronos.bridge.IOwnUpdateGrant;
import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

final class OwnInstaller {
    static final String GRANT = "own_apk_updates";

    static boolean allowed(Context context) {
        return RootDiagnostics.authoritySettingsSupported(context) && ExternalInstaller.packageInstallAllowed(context)
                && context.getSharedPreferences(RootDiagnostics.STORE, Context.MODE_PRIVATE).getBoolean(GRANT, false);
    }

    private static boolean signedBy(PackageInfo info, String certificate) throws Exception {
        if (info == null || info.signingInfo == null || info.signingInfo.hasMultipleSigners()) return false;
        var history = info.signingInfo.getSigningCertificateHistory();
        return history != null && history.length == 1 && certificate.equals(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(history[0].toByteArray())));
    }

    private static ApkRelease verify(Context context, byte[] manifest) throws Exception {
        var manager = context.getPackageManager();
        var release = ApkRelease.trusted(manifest, Build.DEVICE, Build.HOST, Build.VERSION.INCREMENTAL,
                INeronSystemV2.PROTOCOL, manager.getPackageInfo(BridgePolicy.CLIENT, 0).getLongVersionCode(),
                manager.getPackageInfo(BridgePolicy.SYSTEM, 0).getLongVersionCode());
        if (!signedBy(manager.getPackageInfo(release.name(), PackageManager.GET_SIGNING_CERTIFICATES),
                release.certificate())) throw new SecurityException();
        return release;
    }

    static synchronized boolean install(Context context, ParcelFileDescriptor source, byte[] manifest,
                                        PendingIntent result, IOwnUpdateGrant grant) {
        File copy = null;
        try {
            if (!allowed(context) || !grant.active()) return false;
            var release = verify(context, manifest);
            if (source.getStatSize() != release.size()) return false;
            copy = File.createTempFile("own-release-", ".apk", context.getCacheDir());
            var hash = MessageDigest.getInstance("SHA-256");
            try (var input = new ParcelFileDescriptor.AutoCloseInputStream(source);
                 var output = new FileOutputStream(copy)) {
                byte[] buffer = new byte[65536];
                long total = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    total += count;
                    if (total > release.size()) return false;
                    hash.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
                if (total != release.size() || !release.digest().equals(HexFormat.of().formatHex(hash.digest()))) return false;
            }
            var candidate = context.getPackageManager().getPackageArchiveInfo(copy.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (!signedBy(candidate, release.certificate()) || !release.name().equals(candidate.packageName)
                    || candidate.getLongVersionCode() != release.version()) return false;
            try (var apk = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)) {
                return ExternalInstaller.submit(context, apk, release.name(), release.digest(), result, true, () -> {
                    try { return grant.active() && allowed(context) && release.equals(verify(context, manifest)); }
                    catch (Exception denied) { return false; }
                });
            }
        } catch (Exception denied) { return false; }
        finally { if (copy != null) copy.delete(); }
    }
}
