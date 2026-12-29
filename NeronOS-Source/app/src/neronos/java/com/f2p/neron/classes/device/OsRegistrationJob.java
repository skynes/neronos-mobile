package com.f2p.neron.classes.device;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import com.f2p.neron.BuildConfig;

/** A single deferred registration or offline logout. No periodic polling, no microphone. */
public final class OsRegistrationJob extends JobService {
    private static final int ID = 0x4e4f53;
    private static final int WATCH_NAME = ID + 1;
    private volatile int generation;

    public static boolean inRom(Context context) { return OsPlatform.inRom(context); }
    public static boolean owner(Context context) { return OsPlatform.owner(context); }

    public static void schedule(Context context) {
        schedule(context, false);
    }

    static void schedule(Context context, boolean changed) {
        if (!OsPlatform.owner(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        JobInfo job = new JobInfo.Builder(ID, new ComponentName(context, OsRegistrationJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
        try {
            if (scheduler.getPendingJob(WATCH_NAME) == null) watch(context, scheduler);
            if (!changed && scheduler.getPendingJob(ID) != null) return;
            scheduler.schedule(job);
        } catch (IllegalStateException | SecurityException unavailable) {
            // A rejected job must not break Home. The next boot, update or account refresh can retry.
        }
    }

    private static void watch(Context context, JobScheduler scheduler) {
        var uri = android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.DEVICE_NAME);
        scheduler.schedule(new JobInfo.Builder(WATCH_NAME, new ComponentName(context, OsRegistrationJob.class))
                .addTriggerContentUri(new JobInfo.TriggerContentUri(uri, 0))
                .setTriggerContentUpdateDelay(1000).setTriggerContentMaxDelay(5000).build());
    }

    public static final class Boot extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
                net.skynes.neronos.OwnUpdateJob.ensureChecks(context);
                schedule(context);
            }
            boolean cloudUpdate = !OsPlatform.LOCAL && Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction());
            boolean localBoot = OsPlatform.LOCAL && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction());
            if (!(cloudUpdate || localBoot) || !OsPlatform.owner(context) || !OsWorkerService.visible(context)) return;
            Context app = context.getApplicationContext();
            PendingResult pending = goAsync();
            OsPlatform.WORKER.execute(() -> {
                OsRegistration.State stored = null;
                try { stored = OsPlatform.client(app).cached(); }
                catch (java.io.IOException unavailable) { stored = null; }
                OsRegistration.State linked = stored;
                app.getMainExecutor().execute(() -> {
                    try {
                        if (localBoot) OsWorkerService.restore(app, linked);
                        else if (linked != null && linked.linked()) OsWorkerService.start(app, linked);
                    }
                    finally { if (pending != null) pending.finish(); }
                });
            });
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (!OsPlatform.owner(this)) return false;
        if (params.getJobId() == WATCH_NAME) {
            schedule(this, true);
            try { watch(this, getSystemService(JobScheduler.class)); }
            catch (IllegalStateException | SecurityException unavailable) { return false; }
            return false;
        }
        int ticket = ++generation;
        com.f2p.neron.classes.StartupRegion.prepare(success -> {
            if (ticket != generation) return;
            if (success) syncProfile(params, ticket);
            else getMainExecutor().execute(() -> {
                if (ticket == generation) jobFinished(params, true);
            });
        });
        return true;
    }

    private void syncProfile(JobParameters params, int ticket) {
        OsPlatform.WORKER.execute(() -> {
            boolean retry = false;
            try {
                var client = OsPlatform.client(this, () -> generation == ticket);
                var versions = getSharedPreferences("os-profile", MODE_PRIVATE);
                String key = OsPlatform.LOCAL ? "localVersion" : "cloudVersion";
                boolean updated = !BuildConfig.VERSION_NAME.equals(versions.getString(key, null));
                if (updated) client.refreshAppVersion();
                client.syncProfile();
                if (updated) versions.edit().putString(key, BuildConfig.VERSION_NAME).apply();
            } catch (OsRegistration.Rejected error) {
                retry = !error.conflict;
            } catch (Exception unavailable) {
                retry = true;
            }
            boolean reschedule = retry;
            getMainExecutor().execute(() -> {
                if (ticket == generation) jobFinished(params, reschedule);
            });
        });
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (params.getJobId() == WATCH_NAME) return true;
        generation++;
        return true;
    }
}
