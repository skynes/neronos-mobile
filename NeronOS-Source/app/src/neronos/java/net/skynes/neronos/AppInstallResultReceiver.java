package net.skynes.neronos;

import android.app.PendingIntent;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import com.f2p.neron.R;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;

/** Receives both the install result and the system's required confirmation step. */
public final class AppInstallResultReceiver extends BroadcastReceiver {
    static final String EXTRA_PACKAGE = "net.skynes.neronos.extra.PACKAGE";

    @Override public void onReceive(Context context, Intent intent) {
        String packageName = intent.getStringExtra(EXTRA_PACKAGE);
        String id = intent.hasExtra("signers") ? intent.getAction() : null;
        String target = intent.getStringExtra("storeTarget");
        String requested = target == null || target.isEmpty() ? packageName : target;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        boolean peer = id != null && intent.getBooleanExtra("peerStore", false);
        if (peer) context.getSystemService(NotificationManager.class).cancel(id, 1);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            StoreOperations.update(context, id, requested, "pending_confirmation");
            AppOperationJournal.record(context, "install", packageName, "pending", "system confirmation");
            Bundle extras = intent.getExtras();
            Intent prompt = extras == null ? null
                    : extras.getParcelable(Intent.EXTRA_INTENT, Intent.class);
            if (prompt != null) {
                prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    if (peer) {
                        var manager = context.getSystemService(NotificationManager.class);
                        String channel = "neron.apk.confirm";
                        manager.createNotificationChannel(new NotificationChannel(channel,
                                context.getString(R.string.app_manager_install), NotificationManager.IMPORTANCE_HIGH));
                        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(channel).getImportance()
                                == NotificationManager.IMPORTANCE_NONE) throw new IllegalStateException();
                        var tap = PendingIntent.getActivity(context, id.hashCode(), prompt,
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                        manager.notify(id, 1, new Notification.Builder(context, channel)
                                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                                .setContentTitle(context.getString(R.string.app_manager_install))
                                .setContentText(packageName).setContentIntent(tap).setAutoCancel(true)
                                .setVisibility(Notification.VISIBILITY_PRIVATE).setTimeoutAfter(1800000).build());
                        return;
                    }
                    context.startActivity(prompt);
                    return;
                } catch (RuntimeException unavailable) {
                    AppOperationJournal.record(context, "install", packageName,
                            "error", "confirmation unavailable");
                }
            }
            StoreOperations.update(context, id, requested, "failed");
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            if (intent.hasExtra("signers")) {
                try {
                    var installed = context.getPackageManager().getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
                    if (installed.getLongVersionCode() != intent.getLongExtra("version", -1)
                            || !String.join(",", AppPackageOperations.digests(installed)).equals(intent.getStringExtra("signers"))) {
                        throw new SecurityException();
                    }
                } catch (PackageManager.NameNotFoundException | RuntimeException error) {
                    StoreOperations.update(context, id, requested, "unverified");
                    AppOperationJournal.record(context, "install", packageName, "error", "cannot verify installed APK");
                    return;
                }
                if ((ApkRequest.STORE.equals(packageName) || ApkRequest.GALLERY.equals(packageName)) && target != null && !target.isEmpty()) {
                    try {
                        AgentInstaller.openStore(context, packageName, target, intent.getStringExtra("storeTitle"));
                        StoreOperations.waitForStore(context, id, packageName, target);
                    }
                    catch (RuntimeException unavailable) {
                        StoreOperations.update(context, id, target, "failed");
                        AppOperationJournal.record(context, "open", target, "error", "store unavailable");
                    }
                } else {
                    StoreOperations.update(context, id, packageName, "installed");
                }
            }
            AppOperationJournal.record(context, "install", packageName, "done", "confirmed");
        } else {
            StoreOperations.update(context, id, requested,
                    status == PackageInstaller.STATUS_FAILURE_ABORTED ? "cancelled" : "failed");
            String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            AppOperationJournal.record(context, "install", packageName, "rejected",
                    detail == null ? "installer rejected" : detail);
        }
    }
}
