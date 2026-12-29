package net.skynes.neronos;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.OsRegistrationJob;
import net.skynes.neronos.bridge.ApkRelease;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.INeronSystemV2;
import net.skynes.neronos.bridge.IOwnUpdateGrant;
import java.io.IOException;
import com.f2p.neron.classes.device.OsUpdates;
import com.f2p.neron.classes.device.UpdateChannel;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class OwnUpdateJob extends JobService {
    enum Mode {
        MANUAL, CONFIRM, AUTO, NOTIFY;

        static Mode request(int jobId, boolean automatic) {
            return request(jobId, automatic, false);
        }

        static Mode request(int jobId, boolean automatic, boolean notice) {
            if (notice) {
                if (jobId != 1 || automatic) throw new SecurityException();
                return NOTIFY;
            }
            if (jobId == 2 && !automatic) return MANUAL;
            if (jobId != 1) throw new SecurityException();
            return automatic ? AUTO : CONFIRM;
        }

        boolean permitted(boolean canConfirm, boolean systemGrant) {
            return this != NOTIFY && (this == AUTO ? systemGrant : canConfirm);
        }

        boolean noticeOnly(boolean granted) {
            return this == NOTIFY || this != MANUAL && !granted;
        }

        boolean current(String token, String pending, boolean stopped) {
            return !stopped && token != null && !token.isEmpty() && token.equals(pending);
        }
    }
    private static final String CHANNEL = "neron-own-apk";
    private Thread running;
    private JobParameters activeJob;
    private JobParameters waiting;

    static boolean available(Context context) {
        return OsRegistrationJob.owner(context) && "husky".equals(Build.DEVICE);
    }

    static Mode mode(Context context) {
        var job = context.getSystemService(JobScheduler.class).forNamespace(CHANNEL).getPendingJob(1);
        if (job == null) return Mode.MANUAL;
        return Mode.request(1, job.getExtras().getBoolean("auto"), job.getExtras().getBoolean("notify"));
    }

    public static void ensureChecks(Context context) {
        if (!available(context) || context.getSharedPreferences(CHANNEL, MODE_PRIVATE).getBoolean("manual", false)) return;
        try {
            if (mode(context) == Mode.MANUAL) schedule(context, Mode.NOTIFY, false);
        } catch (IllegalStateException | SecurityException unavailable) { return; }
    }

    static void clearNotice(Context context) {
        context.getSystemService(NotificationManager.class).cancel(CHANNEL, 1);
    }

    private void notifyAvailable(ApkRelease release) {
        var manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.neron_updates),
                NotificationManager.IMPORTANCE_DEFAULT));
        if (!manager.areNotificationsEnabled()) return;
        var open = new Intent(this, AppManagerActivity.class).putExtra("showUpdates", true);
        var tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String name = BridgePolicy.CLIENT.equals(release.name()) ? "NeronClient" : "NeronSystem";
        manager.notify(CHANNEL, 1, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(getString(R.string.neron_updates))
                .setContentText(getString(R.string.own_update_available, name)).setContentIntent(tap)
                .setOnlyAlertOnce(true).setAutoCancel(true).setTimeoutAfter(TimeUnit.HOURS.toMillis(24)).build());
    }

    static boolean supportsChannelInstaller(long systemVersion) {
        return systemVersion >= 22;
    }

    private static boolean channelGrant(Context context, INeronSystemV2 service)
            throws PackageManager.NameNotFoundException, android.os.RemoteException {
        return supportsChannelInstaller(context.getPackageManager().getPackageInfo(BridgePolicy.SYSTEM, 0).getLongVersionCode())
                && service.ownUpdateAllowed();
    }

    static boolean authorized(Context context) {
        try {
            var service = SystemLink.INSTANCE.operations();
            return service != null && SystemLink.INSTANCE.trusted(context) && channelGrant(context, service);
        } catch (PackageManager.NameNotFoundException | android.os.RemoteException | RuntimeException unavailable) { return false; }
    }

    static boolean schedule(Context context, Mode selected, boolean once) {
        if (!available(context)) return false;
        var scheduler = context.getSystemService(JobScheduler.class).forNamespace(CHANNEL);
        if (!once && selected == Mode.MANUAL) {
            context.getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("manual", true).apply();
            scheduler.cancelAll();
            clearNotice(context);
            return true;
        }
        if (!once && selected != Mode.AUTO && mode(context) == Mode.AUTO) scheduler.cancel(1);
        var requested = once ? Mode.MANUAL : selected;
        boolean automatic = requested == Mode.AUTO;
        if (requested != Mode.NOTIFY && !requested.permitted(canConfirm(context), automatic && authorized(context))) return false;
        var extras = new android.os.PersistableBundle();
        extras.putBoolean("auto", automatic);
        extras.putBoolean("notify", requested == Mode.NOTIFY);
        extras.putString("token", java.util.UUID.randomUUID().toString());
        var job = new JobInfo.Builder(once ? 2 : 1, new ComponentName(context, OwnUpdateJob.class))
                .setExtras(extras).setRequiredNetworkType(once || requested == Mode.NOTIFY
                        ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true);
        if (!once) job.setPersisted(true).setPeriodic(TimeUnit.HOURS.toMillis(6));
        if (scheduler.schedule(job.build()) != JobScheduler.RESULT_SUCCESS) return false;
        if (!once) {
            scheduler.cancel(2);
            context.getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().remove("manual").apply();
            clearNotice(context);
        }
        return true;
    }

    private static boolean canConfirm(Context context) {
        return context.getPackageManager().canRequestPackageInstalls()
                && context.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (!available(this)) return false;
        if (running != null) {
            if (activeJob.getJobId() == params.getJobId() || waiting != null) return false;
            waiting = params;
            return true;
        }
        start(params);
        return true;
    }

    private void start(JobParameters params) {
        activeJob = params;
        running = new Thread(() -> {
            Thread task = Thread.currentThread();
            try { update(params); }
            catch (Exception unavailable) {
                if (!task.isInterrupted()) AppOperationJournal.record(this, "update", getPackageName(),
                        "error", unavailable.getClass().getSimpleName());
            } finally {
                getMainExecutor().execute(() -> {
                    if (running != task) return;
                    jobFinished(params, false);
                    advance();
                });
            }
        }, CHANNEL);
        running.start();
    }

    private void advance() {
        activeJob = null;
        running = null;
        if (waiting != null) {
            var next = waiting;
            waiting = null;
            start(next);
        }
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (waiting != null && waiting.getJobId() == params.getJobId()) waiting = null;
        if (activeJob != null && activeJob.getJobId() == params.getJobId()) {
            running.interrupt();
            advance();
        }
        return false;
    }

    private record Offer(ApkRelease release, byte[] manifest, OsUpdates.ApkSource source) {}

    private Offer offer(int protocol) throws Exception {
        var manager = getPackageManager();
        var source = new OsUpdates.ApkSource(this);
        var connection = source.release();
        try {
            if (connection.getResponseCode() == 204) return null;
            if (connection.getResponseCode() != 200) throw new IOException();
            try (var input = connection.getInputStream()) {
                byte[] bytes = input.readNBytes(1025);
                var release = ApkRelease.trusted(bytes,
                        Build.DEVICE, Build.HOST, Build.VERSION.INCREMENTAL, protocol,
                        manager.getPackageInfo(BridgePolicy.CLIENT, 0).getLongVersionCode(),
                        manager.getPackageInfo(BridgePolicy.SYSTEM, 0).getLongVersionCode());
                if (!release.channel().equals(UpdateChannel.current(this).id)) throw new SecurityException();
                var installed = manager.getPackageInfo(release.name(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (!AppPackageOperations.digests(installed).equals(List.of(release.certificate()))) throw new SecurityException();
                return new Offer(release, bytes, source);
            }
        } finally { connection.disconnect(); }
    }

    private boolean current(JobParameters params, Thread worker) {
        var job = getSystemService(JobScheduler.class).forNamespace(CHANNEL).getPendingJob(params.getJobId());
        String token = params.getExtras().getString("token");
        var mode = Mode.request(params.getJobId(), params.getExtras().getBoolean("auto"), params.getExtras().getBoolean("notify"));
        return job != null && mode == Mode.request(job.getId(), job.getExtras().getBoolean("auto"), job.getExtras().getBoolean("notify"))
                && mode.current(token, job.getExtras().getString("token"), worker.isInterrupted());
    }

    private void requireConsent(JobParameters params) {
        if (params.getExtras().getBoolean("notify") || !current(params, Thread.currentThread()) || !available(this)
                || !SystemLink.INSTANCE.trusted(this) || (!params.getExtras().getBoolean("auto") && !canConfirm(this)))
            throw new SecurityException();
    }

    private void checkNotice(JobParameters params) throws Exception {
        if (!current(params, Thread.currentThread())) return;
        var offered = offer(BridgeV2.PROTOCOL);
        if (!current(params, Thread.currentThread())) return;
        if (offered == null) clearNotice(this);
        else if (offered.release().channel().equals(UpdateChannel.current(this).id)) notifyAvailable(offered.release());
    }

    private void update(JobParameters params) throws Exception {
        var mode = Mode.request(params.getJobId(), params.getExtras().getBoolean("auto"), params.getExtras().getBoolean("notify"));
        if (mode != Mode.AUTO && mode.noticeOnly(mode == Mode.CONFIRM && canConfirm(this))) {
            checkNotice(params);
            return;
        }
        requireConsent(params);
        var target = new ComponentName(BridgePolicy.SYSTEM, BridgePolicy.SERVICE);
        var ready = new CompletableFuture<INeronSystemV2>();
        var binding = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (target.equals(name)) ready.complete(INeronSystemV2.Stub.asInterface(binder));
            }
            @Override public void onServiceDisconnected(ComponentName name) { ready.cancel(false); }
        };
        if (!bindService(new Intent(BridgeV2.ACTION_BIND).setComponent(target), binding, BIND_AUTO_CREATE)) throw new IOException();
        try {
            var service = ready.get(10, TimeUnit.SECONDS);
            boolean automatic = mode == Mode.AUTO;
            if (automatic && mode.noticeOnly(channelGrant(this, service))) {
                checkNotice(params);
                return;
            }
            var offered = offer(service.getProtocol());
            if (offered == null) {
                if (params.getJobId() == 2) AppOperationJournal.record(this, "update", getPackageName(), "done", "no update");
                return;
            }
            var release = offered.release();
            String name = release.name();
            String id = CHANNEL + "-" + release.digest();
            try (var input = offered.source().download(release.digest(), release.size())) {
                var file = AppPackageOperations.copyToCache(this, input);
                try {
                    if (file.length() != release.size() || !release.digest().equals(AppPackageOperations.digest(file)))
                        throw new SecurityException();
                    var apk = getPackageManager().getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
                    if (apk == null || !name.equals(apk.packageName) || apk.getLongVersionCode() != release.version()
                            || !AppPackageOperations.digests(apk).equals(List.of(release.certificate()))) throw new SecurityException();
                    var callback = new Intent(this, AppInstallResultReceiver.class).setAction(id).setPackage(getPackageName())
                            .putExtra(AppInstallResultReceiver.EXTRA_PACKAGE, name).putExtra("version", release.version())
                            .putExtra("signers", release.certificate()).putExtra("peerStore", true);
                    AppPackageOperations.BeforeCommit guard = () -> {
                        var latest = offer(service.getProtocol());
                        if (latest == null || !java.util.Arrays.equals(offered.manifest(), latest.manifest())) throw new SecurityException();
                        if (!release.channel().equals(UpdateChannel.current(this).id)) throw new SecurityException();
                        requireConsent(params);
                    };
                    if (!automatic) {
                        AppPackageOperations.confirmInstall(this, file, name, callback, guard);
                    } else {
                        guard.check();
                        var result = android.app.PendingIntent.getBroadcast(this, id.hashCode(), callback,
                                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_MUTABLE);
                        Thread worker = Thread.currentThread();
                        var grant = new IOwnUpdateGrant.Stub() {
                            @Override public boolean active() {
                                long identity = android.os.Binder.clearCallingIdentity();
                                try { return current(params, worker) && release.channel().equals(UpdateChannel.current(OwnUpdateJob.this).id); }
                                finally { android.os.Binder.restoreCallingIdentity(identity); }
                            }
                        };
                        try (var descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
                            if (!service.installOwnUpdate(descriptor, offered.manifest(), result, grant)) throw new SecurityException();
                        }
                    }
                } finally { file.delete(); }
            }
        } finally { unbindService(binding); }
    }
}
