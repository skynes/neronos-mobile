package net.skynes.neronos.system;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;
import android.os.UserManager;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.ApkPolicy;
import java.io.IOException;
import java.security.MessageDigest;

final class ExternalInstaller {
    static final String GRANT = "external_apk";

    static boolean allowed(Context context, boolean automatic) {
        var prefs = context.getSharedPreferences(RootDiagnostics.STORE, Context.MODE_PRIVATE);
        return ApkPolicy.permits(available(context), prefs.getString("level", ""), prefs.getBoolean(GRANT, false), automatic);
    }

    private static boolean available(Context context) {
        return RootDiagnostics.supported(context) && packageInstallAllowed(context);
    }

    static boolean packageInstallAllowed(Context context) {
        var users = context.getSystemService(UserManager.class);
        return users != null
                && !users.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS)
                && !users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                && !users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
                && context.checkSelfPermission(android.Manifest.permission.INSTALL_PACKAGES) == PackageManager.PERMISSION_GRANTED;
    }

    static synchronized boolean install(Context context, ParcelFileDescriptor apk, String name,
                                        String digest, PendingIntent result, boolean automatic) throws IOException {
        if (!allowed(context, automatic) || apk == null || name == null || name.isBlank() || name.startsWith(BridgePolicy.CLIENT)
                || digest == null || !digest.matches("[0-9a-f]{64}")) return false;
        return submit(context, apk, name, digest, result, automatic, () -> allowed(context, automatic));
    }

    static boolean submit(Context context, ParcelFileDescriptor apk, String name, String digest, PendingIntent result,
                          boolean automatic, java.util.function.BooleanSupplier authorized) throws IOException {
        long size = apk.getStatSize();
        if (size <= 0 || size > 512L * 1024 * 1024) return false;
        var installer = context.getPackageManager().getPackageInstaller();
        var params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(name);
        params.setSize(size);
        params.setRequireUserAction(automatic ? PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                : PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int sessionId = installer.createSession(params);
        boolean committed = false;
        try (var session = installer.openSession(sessionId)) {
            var hash = MessageDigest.getInstance("SHA-256");
            try (var input = new ParcelFileDescriptor.AutoCloseInputStream(apk);
                 var output = session.openWrite("base.apk", 0, size)) {
                byte[] buffer = new byte[65536];
                long total = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    total += count;
                    if (total > size) return false;
                    output.write(buffer, 0, count);
                    hash.update(buffer, 0, count);
                }
                if (total != size || !digest.equals(java.util.HexFormat.of().formatHex(hash.digest()))) return false;
                session.fsync(output);
            }
            if (!authorized.getAsBoolean()) return false;
            session.commit(result.getIntentSender());
            committed = true;
            return true;
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            return false;
        } finally {
            if (!committed) installer.abandonSession(sessionId);
        }
    }
}
