package net.skynes.neronos;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Validates a selected APK before handing it to Android's own package confirmation UI. */
final class AppPackageOperations {
    // PackageInstaller streams the APK through our cache. Keep the user-visible path bounded
    // so a malicious document provider cannot make the manager consume unbounded storage.
    private static final long MAX_APK_BYTES = 512L * 1024L * 1024L;

    record Check(boolean accepted, String packageName, String label, String reason, String digest) {
        Check(boolean accepted, String packageName, String label, String reason) {
            this(accepted, packageName, label, reason, "");
        }
    }

    private AppPackageOperations() {}

    static Check checkTrustedApk(Context context, Uri uri) {
        if (uri == null) return new Check(false, "", "", "no file selected");
        File copy = null;
        try {
            copy = copyToCache(context, uri);
            PackageManager pm = context.getPackageManager();
            if (copy.length() <= 0 || copy.length() > MAX_APK_BYTES) {
                return new Check(false, "", "", "APK size is outside the allowed limit");
            }
            PackageInfo candidate = pm.getPackageArchiveInfo(copy.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            if (candidate == null || candidate.applicationInfo == null || candidate.packageName == null
                    || candidate.packageName.isBlank()) {
                return new Check(false, "", "", "not an APK");
            }
            String label = archiveLabel(candidate, pm);
            if (!sameSigner(pm, context.getPackageName(), candidate)) {
                return new Check(false, candidate.packageName, label, "signer is not trusted", digest(copy));
            }
            String versionIssue = versionIssue(pm, candidate);
            if (versionIssue != null) {
                return new Check(false, candidate.packageName, label, versionIssue);
            }
            return new Check(true, candidate.packageName, label, "trusted signer", digest(copy));
        } catch (RuntimeException | java.io.IOException unavailable) {
            return new Check(false, "", "", "cannot read APK");
        } finally {
            if (copy != null) copy.delete();
        }
    }

    static boolean sameSigner(PackageManager pm, String installedPackage, PackageInfo archive) {
        try {
            PackageInfo installed = pm.getPackageInfo(installedPackage, PackageManager.GET_SIGNING_CERTIFICATES);
            return !digests(installed).isEmpty() && digests(installed).equals(digests(archive));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static String digest(File apk) throws java.io.IOException {
        try (FileInputStream input = new FileInputStream(apk)) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
            return hex(hash.digest());
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new java.io.IOException(unavailable);
        }
    }

    static void install(Context context, Uri uri, Check approved) throws Exception {
        if (approved == null || !approved.accepted()) throw new SecurityException();
        installCopy(context, copyToCache(context, uri), null, approved);
    }

    static void installComponent(Context context, RuntimeComponent component) throws Exception {
        if (!com.f2p.neron.classes.device.OsRegistrationJob.owner(context)) throw new SecurityException();
        installCopy(context, copyToCache(context, Uri.fromFile(component.file())), component, null);
    }

    private static void installCopy(Context context, File copy, RuntimeComponent component, Check approved) throws Exception {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo candidate = pm.getPackageArchiveInfo(copy.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            if (candidate == null || candidate.applicationInfo == null
                    || !(component == null ? approved.packageName().equals(candidate.packageName)
                    && approved.digest().equals(digest(copy)) && sameSigner(pm, context.getPackageName(), candidate)
                    : component.accepts(candidate.packageName, digests(candidate), copy))) {
                throw new SecurityException("untrusted APK");
            }
            String versionIssue = versionIssue(pm, candidate);
            if (versionIssue != null) throw new IllegalArgumentException(versionIssue);
            Intent result = new Intent(context, AppInstallResultReceiver.class)
                    .setPackage(context.getPackageName())
                    .putExtra(AppInstallResultReceiver.EXTRA_PACKAGE, candidate.packageName);
            confirmInstall(context, copy, candidate.packageName, result);
        } finally {
            copy.delete();
        }
    }

    static void confirmInstall(Context context, File copy, String packageName, Intent result) throws Exception {
        confirmInstall(context, copy, packageName, result, () -> {});
    }

    interface BeforeCommit { void check() throws Exception; }

    static void confirmInstall(Context context, File copy, String packageName, Intent result, BeforeCommit guard) throws Exception {
        PackageInstaller.Session session = null;
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        int sessionId = -1;
        String stage = "create";
        try {
            long size = copy.length();
            if (size <= 0 || size > MAX_APK_BYTES) throw new java.io.IOException("Invalid APK size");
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(packageName);
            params.setInstallReason(PackageManager.INSTALL_REASON_USER);
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            params.setSize(size);
            sessionId = installer.createSession(params);
            stage = "open";
            session = installer.openSession(sessionId);
            try (InputStream input = new FileInputStream(copy);
                 OutputStream output = session.openWrite("base.apk", 0, size)) {
                stage = "write";
                byte[] buffer = new byte[65536];
                long copied = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    copied += count;
                    if (copied > size) throw new java.io.IOException("APK grew during staging");
                    output.write(buffer, 0, count);
                }
                if (copied != size) throw new java.io.IOException("Incomplete APK");
                stage = "sync";
                session.fsync(output);
            }
            stage = "callback";
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE;
            PendingIntent callback = PendingIntent.getBroadcast(context, sessionId, result, flags);
            stage = "commit";
            guard.check();
            session.commit(callback.getIntentSender());
        } catch (Exception failure) {
            android.util.Log.w("NeronInstaller", stage + ": " + failure.getClass().getSimpleName());
            if (sessionId >= 0) {
                try { installer.abandonSession(sessionId); } catch (RuntimeException ignored) {}
            }
            throw failure;
        } finally {
            if (session != null) session.close();
        }
    }

    static File copyToCache(Context context, Uri uri) throws java.io.IOException {
        try (var source = context.getContentResolver().openInputStream(uri)) {
            return copyToCache(context, source);
        }
    }

    static File copyToCache(Context context, InputStream source) throws java.io.IOException {
        File file = File.createTempFile("neron-app-", ".apk", context.getCacheDir());
        try (InputStream input = source) {
            if (input == null) throw new java.io.IOException("empty source");
            try (OutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[8192];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                    if (total > MAX_APK_BYTES) {
                        throw new java.io.IOException("APK size is outside the allowed limit");
                    }
                    output.write(buffer, 0, count);
                }
            }
        } catch (Exception failure) {
            file.delete();
            throw failure;
        }
        return file;
    }

    private static String archiveLabel(PackageInfo info, PackageManager pm) {
        if (info == null || info.applicationInfo == null) return "";
        CharSequence label = info.applicationInfo.loadLabel(pm);
        return AppCatalog.cleanLabel(label == null ? "" : label.toString(), info.applicationInfo, pm);
    }

    static String versionIssue(PackageManager pm, PackageInfo candidate) {
        try {
            PackageInfo installed = pm.getPackageInfo(candidate.packageName, 0);
            long incoming = candidate.getLongVersionCode();
            long current = installed.getLongVersionCode();
            return incoming <= current ? "APK update requires a higher version" : null;
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        } catch (RuntimeException unavailable) {
            return "cannot compare installed version";
        }
    }

    static List<String> digests(PackageInfo info) {
        List<String> result = new ArrayList<>();
        if (info == null || info.signingInfo == null) return result;
        var signers = info.signingInfo.hasMultipleSigners()
                ? info.signingInfo.getApkContentsSigners() : info.signingInfo.getSigningCertificateHistory();
        if (signers == null) return result;
        for (var signer : signers) {
            try {
                result.add(hex(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())));
            } catch (Exception ignored) {}
        }
        result.sort(String::compareTo);
        return result;
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format("%02x", value & 0xff));
        return out.toString();
    }
}
